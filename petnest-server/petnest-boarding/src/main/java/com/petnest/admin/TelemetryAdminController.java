package com.petnest.admin;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

/** D3：管理端历史趋势（样本来源/缺测提示）与遥测归档留存。 */
@RestController
public class TelemetryAdminController {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final TelemetryRetentionService retentionService;
    private final long gapMs;

    public TelemetryAdminController(JdbcTemplate db, TransactionTemplate tx, TelemetryRetentionService retentionService,
            @Value("${petnest.iot.trend-gap-ms:120000}") long gapMs) {
        this.db = db;
        this.tx = tx;
        this.retentionService = retentionService;
        this.gapMs = gapMs > 0 ? gapMs : 120000;
    }

    private BookingService.Failure fail(int status, String code) { return new BookingService.Failure(status, code); }

    @GetMapping("/api/v1/staff/devices/{id}/trend")
    public ResponseEntity<?> trend(@PathVariable long id, @RequestParam String metric,
            @RequestParam String from, @RequestParam String to,
            @RequestParam(defaultValue = "1000") int limit) {
        if (!IotSupport.validMetric(metric)) throw fail(422, "INVALID_REQUEST");
        Instant start = IotSupport.instant(from), end = IotSupport.instant(to);
        if (start == null || end == null || !end.isAfter(start) || Duration.between(start, end).toDays() > 31) {
            throw fail(422, "INVALID_DATE_RANGE");
        }
        if (limit < 1 || limit > 5000) throw fail(422, "INVALID_REQUEST");
        var devices = db.queryForList("select id,name,source from pn_device where id=?", id);
        if (devices.isEmpty()) throw fail(404, "NOT_FOUND");
        var rows = db.queryForList("""
                select sample_at,received_at,reading_value,unit,source from pn_telemetry
                where device_id=? and metric=? and sample_at>=? and sample_at<? order by sample_at,id limit ?
                """, id, metric, Timestamp.from(start), Timestamp.from(end), limit + 1);
        boolean truncated = rows.size() > limit;
        if (truncated) rows = rows.subList(0, limit);
        var points = new ArrayList<Map<String, Object>>();
        Set<String> sources = new LinkedHashSet<>();
        BigDecimal min = null, max = null, sum = BigDecimal.ZERO;
        Instant prev = null;
        var gaps = new ArrayList<Map<String, Object>>();
        long missingCount = 0;
        for (var row : rows) {
            Instant sampleAt = ((Timestamp) row.get("sample_at")).toInstant();
            BigDecimal value = (BigDecimal) row.get("reading_value");
            sources.add(row.get("source").toString());
            if (min == null || value.compareTo(min) < 0) min = value;
            if (max == null || value.compareTo(max) > 0) max = value;
            sum = sum.add(value);
            if (prev != null && Duration.between(prev, sampleAt).toMillis() > gapMs) {
                missingCount++;
                if (gaps.size() < 50) {
                    var gap = new LinkedHashMap<String, Object>();
                    gap.put("from", prev.toString());
                    gap.put("to", sampleAt.toString());
                    gap.put("minutes", Duration.between(prev, sampleAt).toMinutes());
                    gaps.add(gap);
                }
            }
            prev = sampleAt;
            var p = new LinkedHashMap<String, Object>();
            p.put("sampleAt", sampleAt.toString());
            p.put("receivedAt", ((Timestamp) row.get("received_at")).toInstant().toString());
            p.put("value", value);
            p.put("unit", row.get("unit"));
            p.put("source", row.get("source"));
            points.add(p);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("deviceId", String.valueOf(id));
        out.put("deviceName", devices.get(0).get("name"));
        out.put("deviceSource", devices.get(0).get("source"));
        out.put("metric", metric);
        out.put("from", start.toString());
        out.put("to", end.toString());
        out.put("count", points.size());
        out.put("truncated", truncated);
        out.put("sources", new ArrayList<>(sources));
        out.put("min", min);
        out.put("max", max);
        out.put("avg", rows.isEmpty() ? null : sum.divide(BigDecimal.valueOf(rows.size()), 3, java.math.RoundingMode.HALF_UP));
        out.put("gapThresholdMs", gapMs);
        out.put("missingGapCount", missingCount);
        out.put("gaps", gaps);
        out.put("points", points);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }

    @GetMapping("/api/v1/staff/iot/retention")
    public ResponseEntity<?> retention(@RequestParam(defaultValue = "90") int days) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(retentionService.retention(days));
    }

    @GetMapping("/api/v1/staff/iot/archive")
    public ResponseEntity<?> archive(@RequestParam(required = false) Long deviceId,
            @RequestParam(required = false) String metric,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (page < 1 || page > 1000 || size < 1 || size > 100) throw fail(422, "INVALID_REQUEST");
        String metricFilter = metric == null || metric.isBlank() ? null : metric.strip();
        if (metricFilter != null && !IotSupport.validMetric(metricFilter)) throw fail(422, "INVALID_REQUEST");
        Instant start = null, end = null;
        if (from != null && !from.isBlank()) {
            start = IotSupport.instant(from);
            if (start == null) throw fail(422, "INVALID_DATE_RANGE");
        }
        if (to != null && !to.isBlank()) {
            end = IotSupport.instant(to);
            if (end == null) throw fail(422, "INVALID_DATE_RANGE");
        }
        if (start != null && end != null && !end.isAfter(start)) throw fail(422, "INVALID_DATE_RANGE");
        var where = new StringBuilder(" where 1=1");
        var params = new ArrayList<Object>();
        if (deviceId != null) { where.append(" and a.device_id=?"); params.add(deviceId); }
        if (metricFilter != null) { where.append(" and a.metric=?"); params.add(metricFilter); }
        if (start != null) { where.append(" and a.sample_at>=?"); params.add(Timestamp.from(start)); }
        if (end != null) { where.append(" and a.sample_at<=?"); params.add(Timestamp.from(end)); }
        long total = db.queryForObject("select count(*) from pn_telemetry_archive a" + where, Long.class, params.toArray());
        var listParams = new ArrayList<Object>(params);
        listParams.add(size);
        listParams.add((long) (page - 1) * size);
        var rows = db.queryForList("""
                select a.id,a.device_id,d.name device_name,a.event_id,a.metric,a.sample_at,a.received_at,
                       a.reading_value,a.unit,a.source,a.archived_at
                from pn_telemetry_archive a left join pn_device d on d.id=a.device_id
                """ + where + " order by a.sample_at desc, a.id desc limit ? offset ?", listParams.toArray());
        var items = new ArrayList<Map<String, Object>>();
        for (var row : rows) {
            var item = new LinkedHashMap<String, Object>();
            item.put("id", ((Number) row.get("id")).longValue());
            item.put("deviceId", String.valueOf(row.get("device_id")));
            item.put("deviceName", row.get("device_name"));
            item.put("eventId", row.get("event_id"));
            item.put("metric", row.get("metric"));
            item.put("sampleAt", IotSupport.iso(row.get("sample_at")));
            item.put("receivedAt", IotSupport.iso(row.get("received_at")));
            item.put("value", row.get("reading_value"));
            item.put("unit", row.get("unit"));
            item.put("source", row.get("source"));
            item.put("archivedAt", IotSupport.iso(row.get("archived_at")));
            items.add(item);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("page", page);
        out.put("size", size);
        out.put("total", total);
        out.put("items", items);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }

    public record RestoreBody(List<Long> ids) {}

    @PostMapping("/api/v1/staff/iot/archive/restore")
    public ResponseEntity<?> restore(@RequestBody RestoreBody body) {
        if (body == null || body.ids() == null || body.ids().isEmpty() || body.ids().size() > 500) {
            throw fail(422, "INVALID_REQUEST");
        }
        var ids = new LinkedHashSet<Long>();
        for (Long id : body.ids()) {
            if (id == null || id <= 0) throw fail(422, "INVALID_REQUEST");
            ids.add(id);
        }
        var result = tx.execute(status -> {
            long restored = 0, skipped = 0;
            for (Long id : ids) {
                var rows = db.queryForList("""
                        select device_id,event_id,metric,sample_at,received_at,reading_value,unit,source
                        from pn_telemetry_archive where id=?
                        """, id);
                if (rows.isEmpty()) { skipped++; continue; }
                var row = rows.get(0);
                long deviceId = ((Number) row.get("device_id")).longValue();
                String eventId = (String) row.get("event_id");
                String metric = (String) row.get("metric");
                boolean hasDevice = db.queryForObject("select count(*) from pn_device where id=?", Integer.class, deviceId) > 0;
                boolean exists = db.queryForObject(
                        "select count(*) from pn_telemetry where device_id=? and event_id=? and metric=?",
                        Integer.class, deviceId, eventId, metric) > 0;
                if (!hasDevice || exists) { skipped++; continue; }
                db.update("""
                        insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source)
                        values(?,?,?,?,?,?,?,?)
                        """, deviceId, eventId, metric, row.get("sample_at"), row.get("received_at"),
                        row.get("reading_value"), row.get("unit"), row.get("source"));
                db.update("delete from pn_telemetry_archive where id=?", id);
                restored++;
            }
            var out = new LinkedHashMap<String, Object>();
            out.put("restored", restored);
            out.put("skipped", skipped);
            out.put("archivedCount", db.queryForObject("select count(*) from pn_telemetry_archive", Long.class));
            return out;
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    public record PurgeBody(Integer days) {}

    @PostMapping("/api/v1/staff/iot/retention/purge")
    public ResponseEntity<?> purge(@RequestBody PurgeBody body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(retentionService.purge(body == null ? null : body.days()));
    }

    @ExceptionHandler(BookingService.Failure.class)
    public ResponseEntity<?> failure(BookingService.Failure e) { return ResponseEntity.status(e.status).body(Map.of("code", e.code)); }
}
