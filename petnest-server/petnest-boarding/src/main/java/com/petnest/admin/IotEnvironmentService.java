package com.petnest.admin;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 订单实际在住、历史设备绑定和查询时间使用半开区间。房间级数据以入住快照为准。 */
@Service
public class IotEnvironmentService {
    static final int MAX_POINTS = 5000;
    private final JdbcTemplate db;
    private final Clock clock;

    public IotEnvironmentService(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    public record DailySummary(boolean hasData, long sampleCount, BigDecimal avgTemperature,
                               BigDecimal minTemperature, BigDecimal maxTemperature, BigDecimal avgHumidity,
                               long alertCount, String status) {}

    private record Stay(long orderId, long ownerId, long slotId, Long snapshotRoom, Instant start, Instant end) {}
    private record Window(Stay stay, Instant start, Instant end, Instant now, List<Long> gaps) {
        boolean empty() {
            return start == null || end == null || !start.isBefore(end);
        }

        Object[] args() {
            long room = stay.snapshotRoom() == null || !gaps.isEmpty() ? -1L : stay.snapshotRoom();
            return new Object[]{Timestamp.from(start), Timestamp.from(end),
                    stay.slotId(), room, stay.orderId(), Timestamp.from(now)};
        }
    }

    private Stay stay(long orderId, Instant now) {
        var orders = db.queryForList("""
                select o.owner_id,o.slot_id,o.check_in_at,o.check_out_at,o.check_in_room_id
                from pn_order o where o.id=?
                """, orderId);
        if (orders.isEmpty()) throw IotSupport.fail(404, "NOT_FOUND");
        var order = orders.get(0);
        Number snapshot = (Number) order.get("check_in_room_id");
        var checkedIn = (Timestamp) order.get("check_in_at");
        var checkedOut = (Timestamp) order.get("check_out_at");
        return new Stay(orderId, ((Number) order.get("owner_id")).longValue(),
                ((Number) order.get("slot_id")).longValue(), snapshot == null ? null : snapshot.longValue(),
                checkedIn == null ? null : checkedIn.toInstant(),
                checkedIn == null ? null : checkedOut == null ? now : checkedOut.toInstant());
    }

    private Window window(Stay stay, Instant from, Instant to, Instant now) {
        Instant start = stay.start() == null ? null : from.isAfter(stay.start()) ? from : stay.start();
        Instant end = stay.end() == null ? null : to.isBefore(stay.end()) ? to : stay.end();
        if (start == null || end == null || !start.isBefore(end)) return new Window(stay, start, end, now, List.of());

        // 未知房间的重叠旧单使请求窗口内的房间级数据无法核验。
        var gaps = db.queryForList("""
                select o.id from pn_order o
                where o.id<>? and o.check_in_room_id is null and o.status in ('CHECKED_IN','CHECKED_OUT')
                  and o.check_in_at < ? and (o.check_out_at is null or o.check_out_at > ?)
                order by o.id
                """, Long.class, stay.orderId(), Timestamp.from(to), Timestamp.from(from));
        return new Window(stay, start, end, now, gaps);
    }

    // at 仅接收服务内部 SQL 列名。EXISTS 避免重叠绑定导致重复计数。
    private String eligibleAt(String at) {
        return """
               exists (
                 select 1 from pn_device_binding b where b.device_id=t.device_id
                   and b.valid_from<=%1$s and (b.valid_to is null or b.valid_to>%1$s)
                   and (
                     (b.target_type='SLOT' and b.target_id=?)
                     or (b.target_type='ROOM' and b.target_id=? and not exists (
                       select 1 from pn_order o
                       where o.id<>? and o.check_in_room_id=b.target_id and o.status in ('CHECKED_IN','CHECKED_OUT')
                         and o.check_in_at<=%1$s and coalesce(o.check_out_at,?)>%1$s
                     ))
                   )
               )
               """.formatted(at);
    }

    private String samples(String metrics) {
        String selected = "t.device_id,t.id,t.metric,t.sample_at,t.reading_value,t.unit,t.source";
        String condition = " where " + metrics + " and t.sample_at>=? and t.sample_at<? and " + eligibleAt("t.sample_at");
        // 归档保留原主键，恢复分配新主键。同业务唯一键优先取在线记录。
        return "select " + selected + " from pn_telemetry t" + condition
                + " union all select " + selected + " from pn_telemetry_archive t" + condition + """
                and not exists (
                  select 1 from pn_telemetry h
                  where h.device_id=t.device_id and h.event_id=t.event_id and h.metric=t.metric
                )
                and not exists (
                  select 1 from pn_telemetry_archive a
                  where a.device_id=t.device_id and a.event_id=t.event_id and a.metric=t.metric and a.id<t.id
                )
                """;
    }

    private ArrayList<Object> sampleArgs(Window w, String metric) {
        var oneTable = new ArrayList<Object>();
        if (metric != null) oneTable.add(metric);
        oneTable.addAll(List.of(w.args()));
        var both = new ArrayList<>(oneTable);
        both.addAll(oneTable);
        return both;
    }

    public DailySummary dailySummary(long orderId, LocalDate date) {
        Instant dayStart = date.atStartOfDay(CareService.ZONE).toInstant();
        Instant dayEnd = date.plusDays(1).atStartOfDay(CareService.ZONE).toInstant();
        Instant now = clock.instant();
        Window w = window(stay(orderId, now), dayStart, dayEnd, now);
        if (w.empty()) return new DailySummary(false, 0, null, null, null, null, 0, "NO_DATA");

        var aggregate = db.queryForMap("""
                select count(*) sample_count,
                       avg(case when m.metric='temperature' then m.reading_value end) avg_temperature,
                       min(case when m.metric='temperature' then m.reading_value end) min_temperature,
                       max(case when m.metric='temperature' then m.reading_value end) max_temperature,
                       avg(case when m.metric='humidity' then m.reading_value end) avg_humidity
                from (
                """ + samples("t.metric in ('temperature','humidity')") + ") m", sampleArgs(w, null).toArray());
        long sampleCount = ((Number) aggregate.get("sample_count")).longValue();
        long alertCount = db.queryForObject("""
                select count(*) from pn_alert_event t
                where t.opened_at>=? and t.opened_at<? and
                """ + eligibleAt("t.opened_at"), Long.class, w.args());
        return new DailySummary(sampleCount > 0, sampleCount, (BigDecimal) aggregate.get("avg_temperature"),
                (BigDecimal) aggregate.get("min_temperature"), (BigDecimal) aggregate.get("max_temperature"),
                (BigDecimal) aggregate.get("avg_humidity"), alertCount,
                sampleCount == 0 ? "NO_DATA" : alertCount > 0 ? "ALERTED" : "NORMAL");
    }

    public Map<String, Object> query(long orderId, Long ownerScope, String metric, Instant from, Instant to) {
        if (!IotSupport.validMetric(metric)) throw IotSupport.fail(422, "INVALID_REQUEST");
        if (from == null || to == null || !from.isBefore(to) || Duration.between(from, to).compareTo(Duration.ofDays(7)) > 0)
            throw IotSupport.fail(422, "INVALID_DATE_RANGE");
        Instant now = clock.instant();
        var stay = stay(orderId, now);
        if (ownerScope != null && ownerScope != stay.ownerId()) throw IotSupport.fail(404, "NOT_FOUND");
        var w = window(stay, from, to, now);

        var out = new LinkedHashMap<String, Object>();
        out.put("orderId", Long.toString(orderId));
        out.put("metric", metric);
        out.put("unit", IotSupport.UNITS.get(metric));
        out.put("from", IotSupport.iso(from));
        out.put("to", IotSupport.iso(to));
        out.put("stayFrom", IotSupport.iso(stay.start()));
        out.put("stayTo", IotSupport.iso(stay.end()));
        out.put("snapshotRoom", stay.snapshotRoom() == null ? null : Long.toString(stay.snapshotRoom()));
        var ruleThresholds = db.queryForList("select threshold from pn_alert_rule where metric=? and enabled=true order by id limit 1", metric);
        out.put("threshold", ruleThresholds.isEmpty() ? null : ruleThresholds.get(0).get("threshold"));
        var points = new ArrayList<Map<String, Object>>();
        var sources = new LinkedHashSet<String>();
        boolean truncated = false;
        String status;
        if (w.empty()) {
            status = "NOT_IN_STAY";
        } else {
            var args = sampleArgs(w, metric);
            args.add(MAX_POINTS + 1);
            var rows = db.queryForList("""
                    select m.sample_at,m.reading_value,m.unit,m.source,d.name device_name
                    from (
                    """ + samples("t.metric=?") + """
                    ) m join pn_device d on d.id=m.device_id
                    order by m.sample_at asc,m.id asc,m.device_id asc limit ?
                    """, args.toArray());
            if (rows.size() > MAX_POINTS) {
                rows = rows.subList(0, MAX_POINTS);
                truncated = true;
            }
            for (var row : rows) {
                Instant sampleAt = ((Timestamp) row.get("sample_at")).toInstant();
                var point = new LinkedHashMap<String, Object>();
                point.put("sampleAt", IotSupport.iso(sampleAt));
                point.put("value", row.get("reading_value"));
                point.put("unit", row.get("unit"));
                point.put("source", row.get("source"));
                point.put("deviceName", row.get("device_name"));
                points.add(point);
                sources.add(row.get("source").toString());
            }
            status = points.isEmpty() ? "NO_DATA" : "OK";
        }
        out.put("status", status);
        out.put("points", points);
        out.put("sources", new ArrayList<>(sources));
        out.put("truncated", truncated);
        out.put("roomSnapshotGaps", w.gaps());
        return out;
    }
}
