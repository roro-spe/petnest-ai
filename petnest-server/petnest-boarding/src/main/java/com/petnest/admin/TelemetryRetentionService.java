package com.petnest.admin;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** D3 遥测留存：预览与按留存天数归档清理，供管理端手动操作与自动归档任务共用。 */
@Service
public class TelemetryRetentionService {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;

    public TelemetryRetentionService(JdbcTemplate db, TransactionTemplate tx, Clock clock) {
        this.db = db;
        this.tx = tx;
        this.clock = clock;
    }

    private int validDays(Integer days) {
        if (days == null || days < 30 || days > 3650) throw new BookingService.Failure(422, "INVALID_REQUEST");
        return days;
    }

    private Timestamp cutoff(int days) {
        return Timestamp.from(clock.instant().minus(days, ChronoUnit.DAYS));
    }

    public Map<String, Object> retention(int days) {
        if (days < 30 || days > 3650) throw new BookingService.Failure(422, "INVALID_REQUEST");
        Timestamp cutoff = cutoff(days);
        var out = new LinkedHashMap<String, Object>();
        out.put("days", days);
        out.put("cutoff", cutoff.toInstant().toString());
        out.put("eligibleCount", db.queryForObject("select count(*) from pn_telemetry where sample_at<?", Long.class, cutoff));
        out.put("archivedCount", db.queryForObject("select count(*) from pn_telemetry_archive", Long.class));
        var range = db.queryForMap("select min(sample_at) oldest, max(sample_at) newest from pn_telemetry");
        out.put("oldest", range.get("oldest") == null ? null : ((Timestamp) range.get("oldest")).toInstant().toString());
        out.put("newest", range.get("newest") == null ? null : ((Timestamp) range.get("newest")).toInstant().toString());
        var previewRows = db.queryForList("""
                select t.device_id, d.name device_name, t.metric, count(*) sample_count,
                       min(t.sample_at) oldest, max(t.sample_at) newest
                from pn_telemetry t left join pn_device d on d.id=t.device_id
                where t.sample_at<? group by t.device_id, d.name, t.metric
                order by count(*) desc, t.device_id, t.metric
                """, cutoff);
        var preview = new ArrayList<Map<String, Object>>();
        for (var row : previewRows) {
            var item = new LinkedHashMap<String, Object>();
            item.put("deviceId", String.valueOf(row.get("device_id")));
            item.put("deviceName", row.get("device_name"));
            item.put("metric", row.get("metric"));
            item.put("count", ((Number) row.get("sample_count")).longValue());
            item.put("oldest", IotSupport.iso(row.get("oldest")));
            item.put("newest", IotSupport.iso(row.get("newest")));
            preview.add(item);
        }
        out.put("preview", preview);
        return out;
    }

    public Map<String, Object> purge(Integer days) {
        int valid = validDays(days);
        Timestamp cutoff = cutoff(valid);
        var result = tx.execute(status -> {
            long eligible = db.queryForObject("select count(*) from pn_telemetry where sample_at<?", Long.class, cutoff);
            if (eligible == 0) return Map.<String, Object>of("archived", 0L, "deleted", 0L, "cutoff", cutoff.toInstant().toString());
            int archived = db.update("""
                    insert into pn_telemetry_archive(id,device_id,event_id,metric,sample_at,received_at,reading_value,unit,source,archived_at)
                    select t.id,t.device_id,t.event_id,t.metric,t.sample_at,t.received_at,t.reading_value,t.unit,t.source,?
                    from pn_telemetry t where t.sample_at<? and not exists (select 1 from pn_telemetry_archive a where a.id=t.id)
                    """, Timestamp.from(clock.instant().truncatedTo(ChronoUnit.SECONDS)), cutoff);
            int deleted = db.update("delete from pn_telemetry where sample_at<?", cutoff);
            var out = new LinkedHashMap<String, Object>();
            out.put("archived", archived);
            out.put("deleted", deleted);
            out.put("cutoff", cutoff.toInstant().toString());
            return out;
        });
        return result == null ? Map.of() : result;
    }
}
