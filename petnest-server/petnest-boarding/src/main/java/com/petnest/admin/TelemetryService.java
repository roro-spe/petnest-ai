package com.petnest.admin;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 统一遥测接入：校验设备与绑定、按 eventId 去重、持久化历史并更新最新值缓存。
 * 告警评估与订单环境查询均读取数据库事实；最新值优先读取 Redis。
 */
@Service
public class TelemetryService {
    static final Pattern EVENT_ID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    static final Duration FUTURE_TOLERANCE = Duration.ofMinutes(5);
    static final Duration HISTORY_LIMIT = Duration.ofDays(30);

    private final JdbcTemplate db;
    private final IotLatestStore latestStore;
    private final Clock clock;

    public TelemetryService(JdbcTemplate db, IotLatestStore latestStore, Clock clock) {
        this.db = db;
        this.latestStore = latestStore;
        this.clock = clock;
    }

    public record IngestResult(boolean duplicate, long deviceId, String externalId, String eventId, String metric) {}

    public IngestResult ingest(IotEvent event) {
        if (event == null || event.source() == null || !List.of("SIMULATED", "HUAWEI_IOT").contains(event.source())
                || event.externalId() == null || event.externalId().isBlank() || event.externalId().length() > 128
                || event.eventId() == null || !EVENT_ID.matcher(event.eventId()).matches()
                || event.metric() == null || event.sampleAt() == null)
            throw IotSupport.fail(422, "INVALID_TELEMETRY");
        String unit = IotSupport.canonicalUnit(event.metric(), event.unit());
        if (unit == null) throw IotSupport.fail(422, "INVALID_TELEMETRY");
        BigDecimal value = IotSupport.normalizeValue(event.metric(), event.value());
        // MySQL TIMESTAMP 只保存到秒；在写入、绑定比较、Redis 最新值与告警/环境查询前统一到秒，
        // 避免毫秒四舍五入把样本推到下一秒（例如入住前样本被算进在住区间）。
        Instant sampleAt = event.sampleAt().truncatedTo(ChronoUnit.SECONDS);
        Instant now = clock.instant();
        if (sampleAt.isAfter(now.plus(FUTURE_TOLERANCE)) || sampleAt.isBefore(now.minus(HISTORY_LIMIT)))
            throw IotSupport.fail(422, "INVALID_TELEMETRY");

        List<Long> exact = db.queryForList("select id from pn_device where source=? and external_id=?",
                Long.class, event.source(), event.externalId());
        if (exact.isEmpty()) {
            if (db.queryForObject("select count(*) from pn_device where external_id=?", Long.class, event.externalId()) > 0)
                throw IotSupport.fail(422, "SOURCE_MISMATCH");
            throw IotSupport.fail(404, "NOT_FOUND");
        }
        long deviceId = exact.get(0);
        if (!Boolean.TRUE.equals(db.queryForObject("select enabled from pn_device where id=?", Boolean.class, deviceId)))
            throw IotSupport.fail(409, "DEVICE_DISABLED");
        // 绑定必须在采样时刻有效；没有有效绑定的数据不属于任何房间/房位，不能落库造成串用。
        long bindings = db.queryForObject("""
                select count(*) from pn_device_binding
                where device_id=? and valid_from<=? and (valid_to is null or valid_to>?)
                """, Long.class, deviceId, Timestamp.from(sampleAt), Timestamp.from(sampleAt));
        if (bindings == 0) throw IotSupport.fail(409, "DEVICE_UNBOUND");

        Instant receivedAt = now;
        boolean duplicate = false;
        try {
            db.update("insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source) values(?,?,?,?,?,?,?,?)",
                    deviceId, event.eventId(), event.metric(), Timestamp.from(sampleAt), Timestamp.from(receivedAt),
                    value, unit, event.source());
        } catch (DuplicateKeyException e) {
            duplicate = true;
        }
        IotLatest effective;
        if (duplicate) {
            // 重投只用于治愈可能缺失的缓存；使用已落库内容，不接受同一 eventId 携带不同内容覆盖。
            var stored = db.queryForMap("select reading_value,unit,sample_at,received_at,source,event_id from pn_telemetry where device_id=? and event_id=? and metric=?",
                    deviceId, event.eventId(), event.metric());
            effective = new IotLatest((BigDecimal) stored.get("reading_value"), stored.get("unit").toString(),
                    ((Timestamp) stored.get("sample_at")).toInstant(), ((Timestamp) stored.get("received_at")).toInstant(),
                    stored.get("source").toString(), stored.get("event_id").toString());
        } else {
            effective = new IotLatest(value, unit, sampleAt, receivedAt, event.source(), event.eventId());
        }
        try {
            latestStore.update(deviceId, event.metric(), effective);
        } catch (DataAccessException e) {
            // 数据库事实已经写入；返回 503 让发送方按同一 eventId 重试，重试会补齐最新值缓存。
            throw IotSupport.fail(503, "CACHE_UNAVAILABLE");
        }
        return new IngestResult(duplicate, deviceId, event.externalId(), event.eventId(), event.metric());
    }

    /** 最新值优先读取 Redis；缓存缺失时回查历史库，避免 Redis 重启后把已有数据误报为缺测。 */
    public IotLatest latest(long deviceId, String metric) {
        try {
            IotLatest cached = latestStore.get(deviceId, metric);
            if (cached != null) return cached;
        } catch (DataAccessException ignored) {
            // 缓存不可用时仍允许读取历史库，不把数据库已有值当成缺失。
        }
        return latestFromDb(deviceId, metric);
    }

    public IotLatest latestFromDb(long deviceId, String metric) {
        var rows = db.queryForList("""
                select reading_value,unit,sample_at,received_at,source,event_id from pn_telemetry
                where device_id=? and metric=? order by sample_at desc, id desc limit 1
                """, deviceId, metric);
        if (rows.isEmpty()) return null;
        var row = rows.get(0);
        return new IotLatest((BigDecimal) row.get("reading_value"), row.get("unit").toString(),
                ((Timestamp) row.get("sample_at")).toInstant(), ((Timestamp) row.get("received_at")).toInstant(),
                row.get("source").toString(), row.get("event_id").toString());
    }

    public Instant lastReportAt(long deviceId) {
        Timestamp value = db.queryForObject("select max(received_at) from pn_telemetry where device_id=?", Timestamp.class, deviceId);
        return value == null ? null : value.toInstant();
    }
}
