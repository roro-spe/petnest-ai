package com.petnest.admin;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

/** D1 站内消息中心：按收件人与事件去重，记录已读时间，并触发多渠道投递与重试记录。 */
@Service
public class NotificationService {
    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private final JdbcTemplate db;
    private final Clock clock;
    private final NotificationDeliveryService deliveries;

    public NotificationService(JdbcTemplate db, Clock clock, NotificationDeliveryService deliveries) {
        this.db = db;
        this.clock = clock;
        this.deliveries = deliveries;
    }

    private Timestamp now() { return Timestamp.from(clock.instant().truncatedTo(ChronoUnit.SECONDS)); }

    public void notifyOwner(long ownerId, String eventKey, String kind, String title, String body, Long orderId) {
        if (ownerId < 1) return;
        notify("OWNER", ownerId, eventKey, kind, title, body, orderId);
    }

    public void notifyStaff(String eventKey, String kind, String title, String body, Long orderId) {
        for (Long accountId : db.queryForList("select id from pn_account where account_type='STAFF' and enabled=true order by id", Long.class)) {
            notify("STAFF", accountId, eventKey, kind, title, body, orderId);
        }
    }

    public void notify(String recipientType, long recipientId, String eventKey, String kind, String title, String body, Long orderId) {
        if (eventKey == null || eventKey.length() > 128 || title == null || title.isBlank() || title.length() > 120
                || (body != null && body.length() > 500)) {
            log.warn("Skip invalid notification event");
            return;
        }
        Timestamp createdAt = now();
        try {
            var keys = new GeneratedKeyHolder();
            db.update(c -> {
                PreparedStatement ps = c.prepareStatement("""
                        insert into pn_notification(recipient_type,recipient_id,event_key,kind,title,body,order_id,created_at)
                        values(?,?,?,?,?,?,?,?)
                        """, new String[]{"id"});
                ps.setString(1, recipientType);
                ps.setLong(2, recipientId);
                ps.setString(3, eventKey);
                ps.setString(4, kind);
                ps.setString(5, title);
                ps.setString(6, body);
                ps.setObject(7, orderId);
                ps.setTimestamp(8, createdAt);
                return ps;
            }, keys);
            long notificationId = keys.getKey().longValue();
            if (deliveries != null) {
                var payload = new LinkedHashMap<String, Object>();
                payload.put("id", String.valueOf(notificationId));
                payload.put("eventKey", eventKey);
                payload.put("kind", kind);
                payload.put("title", title);
                payload.put("body", body);
                payload.put("orderId", orderId == null ? null : orderId.toString());
                payload.put("target", target(kind, orderId));
                payload.put("createdAt", createdAt.toInstant().toString());
                try {
                    deliveries.onCreated(notificationId, recipientType, recipientId, payload);
                } catch (RuntimeException e) {
                    log.warn("Notification delivery dispatch failed: {}", e.getClass().getSimpleName());
                }
            }
        } catch (DuplicateKeyException ignored) {
            // 同一事件同一收件人只保留一条。
        }
    }

    public Map<String, Object> list(String recipientType, long recipientId, int page, int size, boolean unreadOnly) {
        if (page < 1 || page > 1000 || size < 1 || size > 50) throw new BookingService.Failure(422, "INVALID_REQUEST");
        String where = " where recipient_type=? and recipient_id=?" + (unreadOnly ? " and read_at is null" : "");
        long total = db.queryForObject("select count(*) from pn_notification" + where, Long.class, recipientType, recipientId);
        long unread = db.queryForObject("select count(*) from pn_notification where recipient_type=? and recipient_id=? and read_at is null", Long.class, recipientType, recipientId);
        var items = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList("select * from pn_notification" + where + " order by id desc limit ? offset ?",
                recipientType, recipientId, size, (page - 1) * size)) {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", row.get("id").toString());
            m.put("kind", row.get("kind"));
            m.put("title", row.get("title"));
            m.put("body", row.get("body"));
            m.put("orderId", row.get("order_id") == null ? null : row.get("order_id").toString());
            m.put("target", target(row.get("kind") == null ? null : row.get("kind").toString(), row.get("order_id")));
            m.put("read", row.get("read_at") != null);
            m.put("readAt", row.get("read_at") == null ? null : ((Timestamp) row.get("read_at")).toInstant().toString());
            m.put("createdAt", ((Timestamp) row.get("created_at")).toInstant().toString());
            items.add(m);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("page", page);
        out.put("size", size);
        out.put("total", total);
        out.put("unread", unread);
        out.put("items", items);
        return out;
    }

    /** 前端按 target 决定跳转：订单页、照护页或设备页。 */
    private String target(String kind, Object orderId) {
        if (kind == null) return orderId == null ? null : "ORDER";
        return switch (kind) {
            case "BOOKING", "STAY", "DEPARTURE" -> "ORDER";
            case "REPORT", "CARE", "CARE_DUE" -> "CARE";
            case "ALERT" -> "DEVICES";
            case "INCIDENT_DUE" -> "INCIDENT";
            case "HEALTH" -> "HEALTH";
            default -> orderId == null ? null : "ORDER";
        };
    }

    public long unreadCount(String recipientType, long recipientId) {
        Long count = db.queryForObject("select count(*) from pn_notification where recipient_type=? and recipient_id=? and read_at is null",
                Long.class, recipientType, recipientId);
        return count == null ? 0L : count;
    }

    public Map<String, Object> markRead(String recipientType, long recipientId, long id) {
        var rows = db.queryForList("select * from pn_notification where id=? and recipient_type=? and recipient_id=?", id, recipientType, recipientId);
        if (rows.isEmpty()) throw new BookingService.Failure(404, "NOT_FOUND");
        if (rows.get(0).get("read_at") == null) {
            db.update("update pn_notification set read_at=? where id=? and recipient_type=? and recipient_id=?", now(), id, recipientType, recipientId);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("id", String.valueOf(id));
        out.put("read", true);
        return out;
    }

    public Map<String, Object> markAllRead(String recipientType, long recipientId) {
        int updated = db.update("update pn_notification set read_at=? where recipient_type=? and recipient_id=? and read_at is null",
                now(), recipientType, recipientId);
        return Map.of("updated", updated);
    }
}
