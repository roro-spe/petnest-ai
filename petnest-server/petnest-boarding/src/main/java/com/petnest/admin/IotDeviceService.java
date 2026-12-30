package com.petnest.admin;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** P7 设备登记、位置绑定与演示场景控制；绑定历史保留，现场数据只按有交集的绑定归属。 */
@Service
public class IotDeviceService {
    static final Set<String> SOURCES = Set.of("SIMULATED", "HUAWEI_IOT");
    static final Set<String> SCENARIOS = new LinkedHashSet<>(List.of("normal", "highTemperature", "recover", "stopReporting"));
    static final Pattern EXTERNAL_ID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Environment env;
    private final TelemetryService telemetry;
    private final long offlineAfterMs;

    public IotDeviceService(JdbcTemplate db, TransactionTemplate tx, Clock clock, Environment env,
            TelemetryService telemetry, @Value("${petnest.iot.offline-after-ms:60000}") long offlineAfterMs) {
        this.db = db;
        this.tx = tx;
        this.clock = clock;
        this.env = env;
        this.telemetry = telemetry;
        this.offlineAfterMs = offlineAfterMs;
    }

    public record DeviceInput(String externalId, String name, String source) {}

    Map<Long, Map<String, Object>> slotEnvironments(Collection<Long> slotIds) {
        if (slotIds.isEmpty()) return Map.of();
        Instant now = clock.instant();
        var bindings = new NamedParameterJdbcTemplate(db).queryForList("""
                select s.id slot_id,b.id binding_id,b.device_id,b.valid_from,b.valid_to,d.enabled,
                    exists(select 1 from pn_alert_event e where e.device_id=b.device_id and e.state='OPEN') has_open_alert
                from pn_slot s join pn_device_binding b on
                  ((b.target_type='SLOT' and b.target_id=s.id) or (b.target_type='ROOM' and b.target_id=s.room_id))
                join pn_device d on d.id=b.device_id
                where s.id in (:slotIds) and b.valid_from<=:now and (b.valid_to is null or b.valid_to>:now)
                order by case when b.target_type='SLOT' then 0 else 1 end,b.valid_from desc,b.id desc
                """, Map.of("slotIds", slotIds, "now", Timestamp.from(now)));
        var bySlot = new HashMap<Long, Map<String, Object>>();
        var byBinding = new HashMap<Long, Map<String, Object>>();
        for (var row : bindings) {
            long slotId = ((Number) row.get("slot_id")).longValue();
            long bindingId = ((Number) row.get("binding_id")).longValue();
            bySlot.computeIfAbsent(slotId, ignored ->
                    byBinding.computeIfAbsent(bindingId, key -> slotEnvironment(row, now)));
        }
        Map<String, Object> unbound = environmentView(false, false, null, null, false);
        for (long slotId : slotIds) bySlot.putIfAbsent(slotId, unbound);
        return bySlot;
    }

    private Map<String, Object> slotEnvironment(Map<String, Object> binding, Instant now) {
        long deviceId = ((Number) binding.get("device_id")).longValue();
        Timestamp validFrom = (Timestamp) binding.get("valid_from");
        Timestamp validTo = (Timestamp) binding.get("valid_to");
        Instant lastReport = telemetry.lastReportAt(deviceId);
        boolean online = Boolean.TRUE.equals(binding.get("enabled"))
                && lastReport != null && !lastReport.isBefore(now.minusMillis(offlineAfterMs));
        var temperature = currentBindingSample(deviceId, IotSupport.TEMPERATURE, validFrom, validTo);
        var humidity = currentBindingSample(deviceId, IotSupport.HUMIDITY, validFrom, validTo);
        Object openAlert = binding.get("has_open_alert");
        boolean hasOpenAlert = Boolean.TRUE.equals(openAlert) || (openAlert instanceof Number n && n.intValue() != 0);
        return environmentView(true, online, temperature, humidity, hasOpenAlert);
    }

    private IotLatest currentBindingSample(long deviceId, String metric, Timestamp from, Timestamp to) {
        var sample = telemetry.latest(deviceId, metric);
        if (sample == null || (!sample.sampleAt().isBefore(from.toInstant())
                && (to == null || sample.sampleAt().isBefore(to.toInstant())))) return sample;
        // Redis 的设备级最新值可能属于前一绑定，或来自已校验并提前上报的下一绑定。
        var rows = db.queryForList("""
                select reading_value,unit,sample_at,received_at,source,event_id from pn_telemetry
                where device_id=? and metric=? and sample_at>=? and (? is null or sample_at<?)
                order by sample_at desc,id desc limit 1
                """, deviceId, metric, from, to, to);
        if (rows.isEmpty()) return null;
        var row = rows.get(0);
        return new IotLatest((java.math.BigDecimal) row.get("reading_value"), row.get("unit").toString(),
                IotSupport.instant(row.get("sample_at")), IotSupport.instant(row.get("received_at")),
                row.get("source").toString(), row.get("event_id").toString());
    }

    private Map<String, Object> environmentView(boolean bound, boolean online, IotLatest temperature,
            IotLatest humidity, boolean openAlert) {
        Instant sampleAt = temperature == null ? null : temperature.sampleAt();
        if (humidity != null && (sampleAt == null || humidity.sampleAt().isAfter(sampleAt))) sampleAt = humidity.sampleAt();
        var view = new LinkedHashMap<String, Object>();
        view.put("deviceBound", bound);
        view.put("deviceOnline", online);
        view.put("temperature", temperature == null ? null : temperature.value());
        view.put("humidity", humidity == null ? null : humidity.value());
        view.put("sampleAt", IotSupport.iso(sampleAt));
        view.put("hasOpenAlert", openAlert);
        return view;
    }

    public Map<String, Object> create(DeviceInput input, long actor) {
        if (input == null || input.externalId() == null || !EXTERNAL_ID.matcher(input.externalId()).matches()
                || input.name() == null || input.name().isBlank() || input.name().length() > 64
                || input.source() == null || !SOURCES.contains(input.source()))
            throw IotSupport.fail(422, "INVALID_DEVICE");
        try {
            long id = tx.execute(status -> {
                var key = new GeneratedKeyHolder();
                db.update(connection -> {
                    var sql = connection.prepareStatement("insert into pn_device(external_id,name,source,enabled,created_by) values(?,?,?,true,?)", new String[]{"id"});
                    sql.setString(1, input.externalId());
                    sql.setString(2, input.name().strip());
                    sql.setString(3, input.source());
                    sql.setLong(4, actor);
                    return sql;
                }, key);
                long device = key.getKey().longValue();
                if ("SIMULATED".equals(input.source()))
                    db.update("insert into pn_device_sim_state(device_id,scenario,updated_by,updated_at) values(?,'normal',?,?)",
                            device, actor, Timestamp.from(clock.instant()));
                return device;
            });
            var out = new LinkedHashMap<String, Object>();
            out.put("id", Long.toString(id));
            out.put("externalId", input.externalId());
            out.put("name", input.name().strip());
            out.put("source", input.source());
            out.put("enabled", true);
            if ("SIMULATED".equals(input.source())) out.put("scenario", "normal");
            return out;
        } catch (DuplicateKeyException e) {
            throw IotSupport.fail(409, "DEVICE_CONFLICT");
        }
    }

    public Map<String, Object> bind(long deviceId, String targetType, long targetId, Instant validFrom, Instant validTo,
            String note, long actor) {
        // MySQL TIMESTAMP 只保存到秒。绑定区间是区间比较与 CHECK 约束的依据，必须在比较/写入前统一到秒，
        // 否则“同一秒但不同毫秒”的两个起点会被误判为先开后闭，自动截止产生 valid_to == valid_from 触发约束错误。
        Instant from = validFrom == null ? null : validFrom.truncatedTo(ChronoUnit.SECONDS);
        Instant to = validTo == null ? null : validTo.truncatedTo(ChronoUnit.SECONDS);
        if (deviceId < 1 || targetId < 1 || targetType == null || !List.of("ROOM", "SLOT").contains(targetType)
                || from == null || (to != null && !to.isAfter(from))
                || (note != null && note.length() > 200))
            throw IotSupport.fail(422, "INVALID_BINDING");
        return tx.execute(status -> {
            var devices = db.queryForList("select id,enabled from pn_device where id=? for update", deviceId);
            if (devices.isEmpty()) throw IotSupport.fail(404, "NOT_FOUND");
            validateTarget(targetType, targetId);
            var existing = db.queryForList("select id,valid_from,valid_to from pn_device_binding where device_id=? order by valid_from,id for update", deviceId);
            for (var row : existing) {
                Instant oldFrom = ((Timestamp) row.get("valid_from")).toInstant();
                Instant oldTo = row.get("valid_to") == null ? null : ((Timestamp) row.get("valid_to")).toInstant();
                boolean overlaps = (to == null || oldFrom.isBefore(to)) && (oldTo == null || oldTo.isAfter(from));
                if (!overlaps) continue;
                // 重新绑定位置时，旧的开放绑定在新起点截止，保留历史；闭合绑定或起点更晚的绑定不允许被覆盖。
                if (oldTo == null && oldFrom.isBefore(from)) {
                    db.update("update pn_device_binding set valid_to=? where id=?", Timestamp.from(from), row.get("id"));
                } else {
                    throw IotSupport.fail(409, "BINDING_CONFLICT");
                }
            }
            var key = new GeneratedKeyHolder();
            db.update(connection -> {
                var sql = connection.prepareStatement("insert into pn_device_binding(device_id,target_type,target_id,valid_from,valid_to,note,created_by) values(?,?,?,?,?,?,?)", new String[]{"id"});
                sql.setLong(1, deviceId);
                sql.setString(2, targetType);
                sql.setLong(3, targetId);
                sql.setTimestamp(4, Timestamp.from(from));
                sql.setTimestamp(5, to == null ? null : Timestamp.from(to));
                sql.setString(6, note);
                sql.setLong(7, actor);
                return sql;
            }, key);
            long bindingId = key.getKey().longValue();
            var out = bindingView(bindingId);
            if (out == null) throw IotSupport.fail(404, "NOT_FOUND");
            return out;
        });
    }

    private void validateTarget(String targetType, long targetId) {
        if ("SLOT".equals(targetType)) {
            var rows = db.queryForList("select s.enabled,r.active from pn_slot s join pn_room r on r.id=s.room_id where s.id=?", targetId);
            if (rows.isEmpty() || !Boolean.TRUE.equals(rows.get(0).get("enabled")) || !Boolean.TRUE.equals(rows.get(0).get("active")))
                throw IotSupport.fail(422, "INVALID_TARGET");
        } else {
            var rows = db.queryForList("select active from pn_room where id=?", targetId);
            if (rows.isEmpty() || !Boolean.TRUE.equals(rows.get(0).get("active")))
                throw IotSupport.fail(422, "INVALID_TARGET");
        }
    }

    private Map<String, Object> bindingView(long bindingId) {
        var rows = db.queryForList("select id,device_id,target_type,target_id,valid_from,valid_to,note from pn_device_binding where id=?", bindingId);
        if (rows.isEmpty()) return null;
        var row = rows.get(0);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", row.get("id").toString());
        out.put("deviceId", row.get("device_id").toString());
        out.put("targetType", row.get("target_type"));
        out.put("targetId", row.get("target_id").toString());
        var target = targetDetails(row.get("target_type").toString(), ((Number) row.get("target_id")).longValue());
        out.put("targetCode", target.get("code"));
        out.put("targetName", target.get("name"));
        out.put("roomName", target.get("roomName"));
        out.put("validFrom", IotSupport.iso(row.get("valid_from")));
        out.put("validTo", IotSupport.iso(row.get("valid_to")));
        out.put("note", row.get("note"));
        return out;
    }

    private Map<String, Object> targetDetails(String targetType, long targetId) {
        var out = new LinkedHashMap<String, Object>();
        if ("SLOT".equals(targetType)) {
            var rows = db.queryForList("select s.code,r.name room_name from pn_slot s join pn_room r on r.id=s.room_id where s.id=?", targetId);
            if (!rows.isEmpty()) {
                out.put("code", rows.get(0).get("code"));
                out.put("name", rows.get(0).get("code"));
                out.put("roomName", rows.get(0).get("room_name"));
            }
        } else {
            var rows = db.queryForList("select code,name from pn_room where id=?", targetId);
            if (!rows.isEmpty()) {
                out.put("code", rows.get(0).get("code"));
                out.put("name", rows.get(0).get("name"));
                out.put("roomName", rows.get(0).get("name"));
            }
        }
        return out;
    }

    /** 演示场景：仅模拟设备可切换；持久化后重启继续生效。真实设备永远不接受模拟场景。 */
    public List<String> setScenario(String scenario, Long deviceId, long actor) {
        if (scenario == null || !SCENARIOS.contains(scenario)) throw IotSupport.fail(422, "INVALID_SCENARIO");
        return tx.execute(status -> {
            List<Long> targets = new ArrayList<>();
            if (deviceId != null) {
                var rows = db.queryForList("select source,enabled from pn_device where id=?", deviceId);
                if (rows.isEmpty()) throw IotSupport.fail(404, "NOT_FOUND");
                if (!"SIMULATED".equals(rows.get(0).get("source"))) throw IotSupport.fail(422, "NOT_SIMULATED");
                if (!Boolean.TRUE.equals(rows.get(0).get("enabled"))) throw IotSupport.fail(409, "DEVICE_DISABLED");
                targets.add(deviceId);
            } else {
                targets.addAll(db.queryForList("select id from pn_device where source='SIMULATED' and enabled=true order by id", Long.class));
                if (targets.isEmpty()) throw IotSupport.fail(422, "NO_SIMULATED_DEVICE");
            }
            for (long target : targets) {
                var exists = db.queryForList("select device_id from pn_device_sim_state where device_id=? for update", target);
                if (exists.isEmpty())
                    db.update("insert into pn_device_sim_state(device_id,scenario,updated_by,updated_at) values(?,?,?,?)",
                            target, scenario, actor, Timestamp.from(clock.instant()));
                else
                    db.update("update pn_device_sim_state set scenario=?,updated_by=?,updated_at=? where device_id=?",
                            scenario, actor, Timestamp.from(clock.instant()), target);
            }
            return targets.stream().map(String::valueOf).toList();
        });
    }

    /** 管理端设备页：当前读数、状态、绑定与可选目标。 */
    public Map<String, Object> listing() {
        Instant now = clock.instant();
        var devices = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList("select id,external_id,name,source,enabled from pn_device order by id")) {
            long id = ((Number) row.get("id")).longValue();
            String source = row.get("source").toString();
            boolean enabled = Boolean.TRUE.equals(row.get("enabled"));
            var device = new LinkedHashMap<String, Object>();
            device.put("id", Long.toString(id));
            device.put("externalId", row.get("external_id"));
            device.put("name", row.get("name"));
            device.put("source", source);
            device.put("enabled", enabled);
            Instant lastReport = telemetry.lastReportAt(id);
            String status = !enabled ? "DISABLED" : lastReport == null ? "NO_DATA"
                    : lastReport.isBefore(now.minusMillis(offlineAfterMs)) ? "OFFLINE" : "ONLINE";
            device.put("status", status);
            device.put("lastReportAt", IotSupport.iso(lastReport));

            var latest = new LinkedHashMap<String, Object>();
            for (String metric : IotSupport.METRICS) {
                IotLatest value = telemetry.latest(id, metric);
                if (value == null) {
                    latest.put(metric, null);
                } else {
                    var item = new LinkedHashMap<String, Object>();
                    item.put("value", value.value());
                    item.put("unit", value.unit());
                    item.put("sampleAt", IotSupport.iso(value.sampleAt()));
                    item.put("receivedAt", IotSupport.iso(value.receivedAt()));
                    item.put("source", value.source());
                    latest.put(metric, item);
                }
            }
            device.put("latest", latest);

            var bindingRows = db.queryForList("""
                    select id,target_type,target_id,valid_from,valid_to from pn_device_binding
                    where device_id=? and valid_from<=? and (valid_to is null or valid_to>?)
                    order by valid_from desc,id desc limit 1
                    """, id, Timestamp.from(now), Timestamp.from(now));
            if (bindingRows.isEmpty()) {
                device.put("binding", null);
            } else {
                var rowB = bindingRows.get(0);
                var binding = new LinkedHashMap<String, Object>();
                binding.put("id", rowB.get("id").toString());
                binding.put("targetType", rowB.get("target_type"));
                binding.put("targetId", rowB.get("target_id").toString());
                var target = targetDetails(rowB.get("target_type").toString(), ((Number) rowB.get("target_id")).longValue());
                binding.put("targetCode", target.get("code"));
                binding.put("targetName", target.get("name"));
                binding.put("roomName", target.get("roomName"));
                binding.put("validFrom", IotSupport.iso(rowB.get("valid_from")));
                binding.put("validTo", IotSupport.iso(rowB.get("valid_to")));
                device.put("binding", binding);
            }
            if ("SIMULATED".equals(source)) {
                var scenario = db.queryForList("select scenario from pn_device_sim_state where device_id=?", String.class, id);
                device.put("scenario", scenario.isEmpty() ? "normal" : scenario.get(0));
            } else {
                device.put("scenario", null);
            }
            devices.add(device);
        }

        var out = new LinkedHashMap<String, Object>();
        out.put("mode", env.acceptsProfiles(Profiles.of("demo & !prod")) ? "demo" : "prod");
        out.put("offlineAfterSeconds", offlineAfterMs / 1000);
        out.put("devices", devices);
        var rooms = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList("""
                select r.id,r.code,r.name,t.name room_type_name from pn_room r
                join pn_room_type t on t.id=r.room_type_id where r.active=true order by r.id
                """)) {
            var room = new LinkedHashMap<String, Object>();
            room.put("id", row.get("id").toString());
            room.put("code", row.get("code"));
            room.put("name", row.get("name"));
            room.put("roomTypeName", row.get("room_type_name"));
            room.put("active", true);
            rooms.add(room);
        }
        var slots = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList("""
                select s.id,s.code,s.room_id,r.name room_name,t.name room_type_name from pn_slot s
                join pn_room r on r.id=s.room_id join pn_room_type t on t.id=r.room_type_id
                where s.enabled=true and r.active=true and t.active=true order by s.id
                """)) {
            var slot = new LinkedHashMap<String, Object>();
            slot.put("id", row.get("id").toString());
            slot.put("code", row.get("code"));
            slot.put("roomId", row.get("room_id").toString());
            slot.put("roomName", row.get("room_name"));
            slot.put("roomTypeName", row.get("room_type_name"));
            slot.put("enabled", true);
            slots.add(slot);
        }
        out.put("rooms", rooms);
        out.put("slots", slots);
        return out;
    }
}
