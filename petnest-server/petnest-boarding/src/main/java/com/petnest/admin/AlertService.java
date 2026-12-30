package com.petnest.admin;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * P7 阈值告警：规则配置、定时评估、冷却与确认处理。
 * 评估只读数据库事实，按 sample_at 取最新样本；延迟/乱序旧样本不会成为最新值，
 * 且开启告警必须满足新鲜窗口与连续命中，因此迟到旧数据不会触发实时告警。
 */
@Service
public class AlertService {
    private static final Logger log = LoggerFactory.getLogger(AlertService.class);
    private static final Pattern RULE_CODE = Pattern.compile("[A-Za-z0-9_-]{1,32}");
    private static final String AFFECTED_ORDERS = """
            select o.id,o.order_no,o.owner_id,o.pet_id,p.name pet_name,s.code slot_code,a.display_name owner_name
            from pn_order o join pn_pet p on p.id=o.pet_id join pn_slot s on s.id=o.slot_id
            join pn_owner ow on ow.id=o.owner_id join pn_account a on a.id=ow.account_id
            where o.status in ('CHECKED_IN','CHECKED_OUT')
              and o.check_in_at<=? and (o.check_out_at is null or o.check_out_at>?)
              and exists (
                select 1 from pn_device_binding b
                where b.device_id=? and b.valid_from<=? and (b.valid_to is null or b.valid_to>?)
                  and ((b.target_type='ROOM' and b.target_id=o.check_in_room_id)
                    or (b.target_type='SLOT' and b.target_id=o.slot_id))
              )
            """;

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final long freshnessMs;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationService notifications;

    public AlertService(JdbcTemplate db, TransactionTemplate tx, Clock clock,
            @Value("${petnest.iot.alert-freshness-ms:120000}") long freshnessMs) {
        this.db = db;
        this.tx = tx;
        this.clock = clock;
        this.freshnessMs = freshnessMs;
    }

    public record RuleInput(String code, String name, String metric, BigDecimal threshold,
            Integer consecutiveCount, Integer cooldownSeconds) {}

    public List<Map<String, Object>> rules() {
        var out = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList("select * from pn_alert_rule order by id")) out.add(ruleView(row));
        return out;
    }

    private Map<String, Object> ruleView(Map<String, Object> row) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", row.get("id").toString());
        out.put("code", row.get("code"));
        out.put("name", row.get("name"));
        out.put("metric", row.get("metric"));
        out.put("threshold", row.get("threshold"));
        out.put("consecutiveCount", ((Number) row.get("consecutive_count")).intValue());
        out.put("cooldownSeconds", ((Number) row.get("cooldown_seconds")).intValue());
        out.put("enabled", Boolean.TRUE.equals(row.get("enabled")));
        return out;
    }

    public Map<String, Object> createRule(RuleInput input, long actor) {
        if (input == null || input.code() == null || !RULE_CODE.matcher(input.code()).matches()
                || input.name() == null || input.name().isBlank() || input.name().length() > 64
                || !IotSupport.validMetric(input.metric()) || input.threshold() == null
                || input.consecutiveCount() == null || input.consecutiveCount() < 1 || input.consecutiveCount() > 20
                || input.cooldownSeconds() == null || input.cooldownSeconds() < 0 || input.cooldownSeconds() > 86400)
            throw IotSupport.fail(422, "INVALID_RULE");
        BigDecimal threshold;
        try {
            threshold = IotSupport.normalizeValue(input.metric(), input.threshold());
        } catch (BookingService.Failure e) {
            throw IotSupport.fail(422, "INVALID_RULE");
        }
        try {
            long id = tx.execute(status -> {
                var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
                db.update(connection -> {
                    var sql = connection.prepareStatement("""
                            insert into pn_alert_rule(code,name,metric,threshold,consecutive_count,cooldown_seconds,enabled,created_by)
                            values(?,?,?,?,?,?,true,?)
                            """, new String[]{"id"});
                    sql.setString(1, input.code());
                    sql.setString(2, input.name().strip());
                    sql.setString(3, input.metric());
                    sql.setBigDecimal(4, threshold);
                    sql.setInt(5, input.consecutiveCount());
                    sql.setInt(6, input.cooldownSeconds());
                    sql.setLong(7, actor);
                    return sql;
                }, key);
                return key.getKey().longValue();
            });
            return ruleView(db.queryForMap("select * from pn_alert_rule where id=?", id));
        } catch (DuplicateKeyException e) {
            throw IotSupport.fail(409, "RULE_CONFLICT");
        }
    }

    /** 定时评估入口；单条规则/设备失败不阻断其他记录，错误日志不含原始遥测内容。 */
    public void evaluate() {
        Instant now = clock.instant();
        var rules = db.queryForList("select * from pn_alert_rule where enabled=true order by id");
        var devices = db.queryForList("select id from pn_device where enabled=true order by id", Long.class);
        for (var rule : rules) {
            for (long deviceId : devices) {
                try {
                    evaluatePair(rule, deviceId, now);
                } catch (RuntimeException e) {
                    log.warn("IoT alert evaluation skipped rule={} device={} ({})", rule.get("id"), deviceId, e.getClass().getSimpleName());
                }
            }
        }
    }

    private void evaluatePair(Map<String, Object> rule, long deviceId, Instant now) {
        long ruleId = ((Number) rule.get("id")).longValue();
        String metric = rule.get("metric").toString();
        BigDecimal threshold = (BigDecimal) rule.get("threshold");
        int consecutive = ((Number) rule.get("consecutive_count")).intValue();
        int cooldown = ((Number) rule.get("cooldown_seconds")).intValue();
        tx.executeWithoutResult(status -> {
            var openRows = db.queryForList("select id from pn_alert_event where rule_id=? and device_id=? and state='OPEN' for update", ruleId, deviceId);
            var latestRows = db.queryForList("""
                    select reading_value,sample_at,source from pn_telemetry
                    where device_id=? and metric=? order by sample_at desc,id desc limit 1
                    """, deviceId, metric);
            if (latestRows.isEmpty()) return;
            var latest = latestRows.get(0);
            BigDecimal latestValue = (BigDecimal) latest.get("reading_value");
            Instant latestSampleAt = ((Timestamp) latest.get("sample_at")).toInstant();
            if (!openRows.isEmpty()) {
                if (latestValue.compareTo(threshold) <= 0) {
                    long eventId = ((Number) openRows.get(0).get("id")).longValue();
                    int updated = db.update("""
                            update pn_alert_event set state='CLOSED',closed_at=?,close_reason='RECOVERED',open_marker=null,version=version+1
                            where id=? and state='OPEN'
                            """, Timestamp.from(now), eventId);
                    if (updated == 1 && notifications != null) {
                        String deviceName = db.queryForObject("select name from pn_device where id=?", String.class, deviceId);
                        String recovery = "设备 " + deviceName + " (#" + deviceId + ") 的 " + metric
                                + " 已恢复至 " + latestValue.toPlainString() + "，阈值 " + threshold.toPlainString() + "。";
                        String eventKey = "ALERT_RECOVERED:" + eventId;
                        notifications.notifyStaff(eventKey, "ALERT", "环境告警已恢复", recovery, null);
                        notifyAffectedOwners(eventKey, deviceId, now, "宠物环境已恢复正常", recovery);
                    }
                }
                return;
            }
            Instant freshnessCutoff = now.minusMillis(freshnessMs);
            if (latestSampleAt.isBefore(freshnessCutoff)) return;
            var lastClosed = db.queryForList("""
                    select closed_at from pn_alert_event where rule_id=? and device_id=? and state='CLOSED'
                    order by closed_at desc,id desc limit 1
                    """, ruleId, deviceId);
            if (!lastClosed.isEmpty() && lastClosed.get(0).get("closed_at") != null) {
                Instant closedAt = ((Timestamp) lastClosed.get(0).get("closed_at")).toInstant();
                if (now.isBefore(closedAt.plusSeconds(cooldown))) return;
            }
            // 连续命中要求全部样本都在新鲜窗口内，且按 sample_at 排序的最近 N 条全部高于阈值。
            var recent = db.queryForList("""
                    select reading_value,sample_at from pn_telemetry where device_id=? and metric=?
                    order by sample_at desc,id desc limit ?
                    """, deviceId, metric, consecutive);
            if (recent.size() < consecutive) return;
            for (var sample : recent) {
                BigDecimal value = (BigDecimal) sample.get("reading_value");
                Instant sampleAt = ((Timestamp) sample.get("sample_at")).toInstant();
                if (value.compareTo(threshold) <= 0 || sampleAt.isBefore(freshnessCutoff)) return;
            }
            db.update("""
                    insert into pn_alert_event(rule_id,device_id,metric,source,threshold,opened_value,state,open_marker,opened_at,version)
                    values(?,?,?,?,?,?,'OPEN',?,?,0)
                    """, ruleId, deviceId, metric, latest.get("source"), threshold, latestValue,
                    ruleId + ":" + deviceId, Timestamp.from(now));
            if (notifications != null) {
                Long eventId = db.queryForObject("select id from pn_alert_event where rule_id=? and device_id=? and state='OPEN'", Long.class, ruleId, deviceId);
                if (eventId != null) {
                    notifications.notifyStaff("ALERT_OPENED:" + eventId, "ALERT", "环境告警",
                            "设备 #" + deviceId + " 的 " + metric + " 超过阈值 " + threshold + "，请及时处理。", null);
                    try {
                        notifyAffectedOwners("ALERT_OPENED:" + eventId, deviceId, now, "环境告警",
                                "您的宠物所在环境出现异常（设备 #" + deviceId + " 的 " + metric
                                        + " 超过阈值 " + threshold + "），工作人员正在处理。");
                    } catch (RuntimeException e) {
                        log.warn("IoT alert owner notification skipped event={} device={} ({})", eventId, deviceId, e.getClass().getSimpleName());
                    }
                }
            }
        });
    }

    private List<Map<String, Object>> affectedOrders(long deviceId, Timestamp at, boolean currentlyInHouse) {
        String activeOnly = currentlyInHouse ? " and o.status='CHECKED_IN'" : "";
        return db.queryForList(AFFECTED_ORDERS + activeOnly + " order by o.id", at, at, deviceId, at, at);
    }

    /** 精确匹配通知发生时的房位及设备绑定。同一主人多单取订单 ID 最小的一单。 */
    private void notifyAffectedOwners(String eventKey, long deviceId, Instant now, String title, String body) {
        var ownerOrders = new LinkedHashMap<Long, Long>();
        for (var order : affectedOrders(deviceId, Timestamp.from(now), true)) {
            ownerOrders.putIfAbsent(((Number) order.get("owner_id")).longValue(), ((Number) order.get("id")).longValue());
        }
        ownerOrders.forEach((ownerId, orderId) ->
                notifications.notifyOwner(ownerId, eventKey + ":" + ownerId, "ALERT", title, body, orderId));
    }

    void requireAffectedOrder(long alertEventId, long orderId) {
        var events = db.queryForList("select device_id,opened_at from pn_alert_event where id=?", alertEventId);
        if (events.isEmpty()) throw IotSupport.fail(404, "NOT_FOUND");
        var event = events.get(0);
        var matching = db.queryForList(AFFECTED_ORDERS + " and o.id=?",
                event.get("opened_at"), event.get("opened_at"), event.get("device_id"),
                event.get("opened_at"), event.get("opened_at"), orderId);
        if (matching.isEmpty()) throw IotSupport.fail(422, "ALERT_ORDER_MISMATCH");
    }

    private List<Map<String, Object>> affectedOrderViews(Map<String, Object> event) {
        var affected = affectedOrders(((Number) event.get("device_id")).longValue(), (Timestamp) event.get("opened_at"), false);
        if (affected.isEmpty()) return List.of();
        var incidents = new LinkedHashMap<String, String>();
        for (var row : db.queryForList("""
                select id,order_id from pn_care_incident where alert_event_id=?
                order by case when status='CLOSED' then 1 else 0 end,id desc
                """, event.get("id"))) {
            incidents.putIfAbsent(row.get("order_id").toString(), row.get("id").toString());
        }
        return affected.stream().<Map<String, Object>>map(order -> {
            var view = new LinkedHashMap<String, Object>();
            String orderId = order.get("id").toString();
            view.put("orderId", orderId);
            view.put("orderNo", order.get("order_no"));
            view.put("petId", order.get("pet_id").toString());
            view.put("petName", order.get("pet_name"));
            view.put("slotCode", order.get("slot_code"));
            view.put("ownerName", order.get("owner_name"));
            view.put("linkedIncidentId", incidents.get(orderId));
            return view;
        }).toList();
    }

    public Map<String, Object> alerts(String state, Long deviceId, int page, int size) {
        if (page < 1 || page > 1000 || size < 1 || size > 50) throw IotSupport.fail(422, "INVALID_REQUEST");
        if (state != null && !state.isBlank() && !List.of("OPEN", "CLOSED").contains(state)) throw IotSupport.fail(422, "INVALID_REQUEST");
        if (deviceId != null && deviceId < 1) throw IotSupport.fail(422, "INVALID_REQUEST");
        StringBuilder where = new StringBuilder(" where 1=1");
        var args = new ArrayList<Object>();
        if (state != null && !state.isBlank()) { where.append(" and e.state=?"); args.add(state); }
        if (deviceId != null) { where.append(" and e.device_id=?"); args.add(deviceId); }
        long total = db.queryForObject("select count(*) from pn_alert_event e" + where, Long.class, args.toArray());
        var pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((page - 1) * size);
        var items = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList("""
                select e.*,r.code rule_code,r.name rule_name,d.name device_name,d.external_id,a.display_name acknowledged_by_name
                from pn_alert_event e join pn_alert_rule r on r.id=e.rule_id join pn_device d on d.id=e.device_id
                left join pn_account a on a.id=e.acknowledged_by
                """ + where + " order by e.opened_at desc,e.id desc limit ? offset ?", pageArgs.toArray())) items.add(alertView(row));
        var out = new LinkedHashMap<String, Object>();
        out.put("page", page);
        out.put("size", size);
        out.put("total", total);
        out.put("items", items);
        return out;
    }

    private Map<String, Object> alertView(Map<String, Object> row) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", row.get("id").toString());
        out.put("ruleId", row.get("rule_id").toString());
        out.put("ruleCode", row.get("rule_code"));
        out.put("ruleName", row.get("rule_name"));
        out.put("deviceId", row.get("device_id").toString());
        out.put("deviceName", row.get("device_name"));
        out.put("externalId", row.get("external_id"));
        out.put("metric", row.get("metric"));
        out.put("source", row.get("source"));
        out.put("threshold", row.get("threshold"));
        out.put("openedValue", row.get("opened_value"));
        out.put("state", row.get("state"));
        out.put("openedAt", IotSupport.iso(row.get("opened_at")));
        out.put("closedAt", IotSupport.iso(row.get("closed_at")));
        out.put("closeReason", row.get("close_reason"));
        boolean acknowledged = row.get("acknowledged_at") != null || row.get("acknowledged_by") != null;
        out.put("acknowledged", acknowledged);
        out.put("acknowledgedBy", row.get("acknowledged_by") == null ? null : row.get("acknowledged_by").toString());
        out.put("acknowledgedByName", row.get("acknowledged_by_name"));
        out.put("acknowledgedAt", IotSupport.iso(row.get("acknowledged_at")));
        out.put("ackNote", row.get("ack_note"));
        out.put("version", row.get("version"));
        out.put("affectedOrders", affectedOrderViews(row));
        return out;
    }

    public Map<String, Object> alert(long id) {
        var rows = db.queryForList("""
                select e.*,r.code rule_code,r.name rule_name,d.name device_name,d.external_id,a.display_name acknowledged_by_name
                from pn_alert_event e join pn_alert_rule r on r.id=e.rule_id join pn_device d on d.id=e.device_id
                left join pn_account a on a.id=e.acknowledged_by where e.id=?
                """, id);
        if (rows.isEmpty()) throw IotSupport.fail(404, "NOT_FOUND");
        return alertView(rows.get(0));
    }

    /** 确认处理只记录处理人/时间/意见，不关闭异常；恢复仍必须由低于阈值的读数完成。 */
    public Map<String, Object> ack(long id, Long version, String note, long actor) {
        if (version == null || version < 0 || note == null || note.isBlank() || note.length() > 500)
            throw IotSupport.fail(422, "INVALID_REQUEST");
        tx.executeWithoutResult(status -> {
            var rows = db.queryForList("select id,version,state,acknowledged_at from pn_alert_event where id=? for update", id);
            if (rows.isEmpty()) throw IotSupport.fail(404, "NOT_FOUND");
            var row = rows.get(0);
            if (((Number) row.get("version")).longValue() != version) throw IotSupport.fail(409, "VERSION_CONFLICT");
            if (row.get("acknowledged_at") != null) throw IotSupport.fail(409, "ALREADY_ACKNOWLEDGED");
            db.update("update pn_alert_event set acknowledged_by=?,acknowledged_at=?,ack_note=?,version=version+1 where id=?",
                    actor, Timestamp.from(clock.instant()), note.strip(), id);
        });
        return alert(id);
    }
}
