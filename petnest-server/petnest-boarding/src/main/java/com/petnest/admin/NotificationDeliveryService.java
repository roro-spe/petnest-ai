package com.petnest.admin;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 通知多渠道投递：站内落库、SSE 实时推送、微信订阅消息，并记录失败重试历史。 */
@Service
public class NotificationDeliveryService {
    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryService.class);
    public static final Set<String> CHANNELS = Set.of("IN_APP", "SSE", "WEIXIN");
    public static final Set<String> STATUSES = Set.of("PENDING", "SENT", "FAILED", "SKIPPED", "DEAD");
    private final JdbcTemplate db;
    private final Clock clock;
    private final SseNotificationHub hub;
    private final Map<String, NotificationExternalSender> senders;
    private final int maxAttempts;
    private final long retryBaseSeconds;

    @Autowired
    public NotificationDeliveryService(JdbcTemplate db, Clock clock, SseNotificationHub hub,
            List<NotificationExternalSender> senders,
            @Value("${petnest.notification.delivery.max-attempts:5}") int maxAttempts,
            @Value("${petnest.notification.delivery.retry-base-seconds:60}") long retryBaseSeconds) {
        this.db = db;
        this.clock = clock;
        this.hub = hub;
        var map = new LinkedHashMap<String, NotificationExternalSender>();
        if (senders != null) for (var sender : senders) map.put(sender.channel(), sender);
        this.senders = Collections.unmodifiableMap(map);
        this.maxAttempts = maxAttempts < 1 ? 5 : Math.min(maxAttempts, 20);
        this.retryBaseSeconds = retryBaseSeconds < 1 ? 60 : retryBaseSeconds;
    }

    public NotificationDeliveryService(JdbcTemplate db, Clock clock, SseNotificationHub hub, List<NotificationExternalSender> senders) {
        this(db, clock, hub, senders, 5, 60);
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant().truncatedTo(ChronoUnit.SECONDS));
    }

    public SseEmitter subscribe(String recipientType, long recipientId) {
        return hub.subscribe(recipientType, recipientId);
    }

    /** 通知落库后立即写入三条投递记录：站内 SENT、SSE 在线推送或跳过、微信订阅消息发送或进入重试。 */
    public void onCreated(long notificationId, String recipientType, long recipientId, Map<String, Object> payload) {
        Timestamp ts = now();
        insertDelivery(notificationId, "IN_APP", "SENT", 1, null, null, ts, ts);
        boolean pushed = false;
        try {
            pushed = hub.publish(recipientType, recipientId, payload);
        } catch (RuntimeException e) {
            log.warn("SSE publish failed: {}", e.getClass().getSimpleName());
        }
        insertDelivery(notificationId, "SSE", pushed ? "SENT" : "SKIPPED", 1, null,
                pushed ? null : "NO_SSE_CONNECTION", pushed ? ts : null, ts);
        long weixinDeliveryId = insertPending(notificationId, "WEIXIN", ts);
        attemptExternal(weixinDeliveryId, "WEIXIN", recipientType, recipientId, payload, 0, ts);
    }

    private long insertDelivery(long notificationId, String channel, String status, int attempts, Timestamp nextAttemptAt,
            String error, Timestamp sentAt, Timestamp ts) {
        long id = insertRow(notificationId, channel, status, attempts, nextAttemptAt, truncate(error, 300), sentAt, ts);
        if (attempts > 0) logAttempt(id, attempts, status, error, ts);
        return id;
    }

    private long insertPending(long notificationId, String channel, Timestamp ts) {
        return insertRow(notificationId, channel, "PENDING", 0, null, null, null, ts);
    }

    private long insertRow(long notificationId, String channel, String status, int attempts, Timestamp nextAttemptAt,
            String error, Timestamp sentAt, Timestamp ts) {
        var keys = new GeneratedKeyHolder();
        db.update(c -> {
            PreparedStatement ps = c.prepareStatement("""
                    insert into pn_notification_delivery(notification_id,channel,status,attempts,next_attempt_at,last_error,sent_at,created_at,updated_at)
                    values(?,?,?,?,?,?,?,?,?)
                    """, new String[]{"id"});
            ps.setLong(1, notificationId);
            ps.setString(2, channel);
            ps.setString(3, status);
            ps.setInt(4, attempts);
            ps.setTimestamp(5, nextAttemptAt);
            ps.setString(6, error);
            ps.setTimestamp(7, sentAt);
            ps.setTimestamp(8, ts);
            ps.setTimestamp(9, ts);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    private void logAttempt(long deliveryId, int attemptNo, String status, String error, Timestamp ts) {
        String attemptStatus = "SENT".equals(status) ? "SENT" : ("SKIPPED".equals(status) ? "SKIPPED" : "FAILED");
        db.update("insert into pn_notification_delivery_attempt(delivery_id,attempt_no,status,error,attempted_at) values(?,?,?,?,?)",
                deliveryId, attemptNo, attemptStatus, truncate(error, 300), ts);
    }

    private String attemptExternal(long deliveryId, String channel, String recipientType, long recipientId,
            Map<String, Object> payload, int previousAttempts, Timestamp ts) {
        int attemptNo = previousAttempts + 1;
        NotificationExternalSender sender = senders.get(channel);
        NotificationExternalSender.SendResult result;
        if (sender == null) {
            result = NotificationExternalSender.SendResult.skipped("CHANNEL_NOT_CONFIGURED");
        } else {
            try {
                result = sender.send(recipientType, recipientId, payload);
                if (result == null) result = NotificationExternalSender.SendResult.failed("EMPTY_RESPONSE");
            } catch (RuntimeException e) {
                result = NotificationExternalSender.SendResult.failed("SENDER_ERROR:" + e.getClass().getSimpleName());
            }
        }
        String rawStatus = result.status() == null ? "FAILED" : result.status();
        String error = truncate(result.error(), 300);
        String finalStatus;
        Timestamp sentAt = null;
        Timestamp nextAttemptAt = null;
        if ("SENT".equals(rawStatus)) {
            finalStatus = "SENT";
            error = null;
            sentAt = ts;
        } else if ("SKIPPED".equals(rawStatus)) {
            finalStatus = "SKIPPED";
            if (error == null) error = "SKIPPED";
        } else {
            if (error == null || error.isBlank()) error = "SEND_FAILED";
            if (attemptNo >= maxAttempts) {
                finalStatus = "DEAD";
            } else {
                finalStatus = "FAILED";
                nextAttemptAt = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.SECONDS)
                        .plusSeconds(retryDelaySeconds(attemptNo)));
            }
        }
        db.update("""
                update pn_notification_delivery
                set status=?, attempts=?, next_attempt_at=?, last_error=?, sent_at=?, updated_at=?
                where id=?
                """, finalStatus, attemptNo, nextAttemptAt, error, sentAt, ts, deliveryId);
        logAttempt(deliveryId, attemptNo, finalStatus, error, ts);
        return finalStatus;
    }

    long retryDelaySeconds(int attemptNo) {
        long multiplier = 1L << Math.min(Math.max(attemptNo - 1, 0), 10);
        return Math.min(retryBaseSeconds * multiplier, 3600L);
    }

    /** 重试到期的失败投递；达到最大尝试次数后标记为 DEAD。 */
    public Map<String, Object> retryDue() {
        Timestamp ts = now();
        var rows = db.queryForList("""
                select d.id delivery_id,d.channel,d.attempts,d.notification_id,
                       n.recipient_type,n.recipient_id,n.event_key,n.kind,n.title,n.body,n.order_id
                from pn_notification_delivery d join pn_notification n on n.id=d.notification_id
                where d.status='FAILED' and d.next_attempt_at is not null and d.next_attempt_at<=?
                order by d.id limit 50
                """, ts);
        int retried = 0, sent = 0, failed = 0, skipped = 0, dead = 0;
        for (var row : rows) {
            retried++;
            long deliveryId = ((Number) row.get("delivery_id")).longValue();
            String channel = String.valueOf(row.get("channel"));
            int previousAttempts = ((Number) row.get("attempts")).intValue();
            String recipientType = String.valueOf(row.get("recipient_type"));
            long recipientId = ((Number) row.get("recipient_id")).longValue();
            var payload = new LinkedHashMap<String, Object>();
            payload.put("id", row.get("notification_id").toString());
            payload.put("eventKey", row.get("event_key"));
            payload.put("kind", row.get("kind"));
            payload.put("title", row.get("title"));
            payload.put("body", row.get("body"));
            payload.put("orderId", row.get("order_id") == null ? null : row.get("order_id").toString());
            String status = attemptExternal(deliveryId, channel, recipientType, recipientId, payload, previousAttempts, ts);
            switch (status) {
                case "SENT" -> sent++;
                case "SKIPPED" -> skipped++;
                case "DEAD" -> dead++;
                default -> failed++;
            }
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("retried", retried);
        out.put("sent", sent);
        out.put("failed", failed);
        out.put("skipped", skipped);
        out.put("dead", dead);
        return out;
    }

    /** 管理端查看通知投递与重试记录。 */
    public Map<String, Object> listDeliveries(String status, String channel, int page, int size) {
        if (page < 1 || page > 1000 || size < 1 || size > 100) throw new BookingService.Failure(422, "INVALID_REQUEST");
        String statusFilter = status == null || status.isBlank() ? null : status.strip().toUpperCase(Locale.ROOT);
        String channelFilter = channel == null || channel.isBlank() ? null : channel.strip().toUpperCase(Locale.ROOT);
        if (statusFilter != null && !STATUSES.contains(statusFilter)) throw new BookingService.Failure(422, "INVALID_REQUEST");
        if (channelFilter != null && !CHANNELS.contains(channelFilter)) throw new BookingService.Failure(422, "INVALID_REQUEST");
        var where = new StringBuilder(" where 1=1");
        var params = new ArrayList<Object>();
        if (statusFilter != null) { where.append(" and d.status=?"); params.add(statusFilter); }
        if (channelFilter != null) { where.append(" and d.channel=?"); params.add(channelFilter); }
        Long total = db.queryForObject("select count(*) from pn_notification_delivery d" + where, Long.class, params.toArray());
        var listParams = new ArrayList<>(params);
        listParams.add(size);
        listParams.add((long) (page - 1) * size);
        var rows = db.queryForList("""
                select d.id,d.notification_id,d.channel,d.status,d.attempts,d.next_attempt_at,d.last_error,d.sent_at,
                       d.created_at,d.updated_at,n.recipient_type,n.recipient_id,n.event_key,n.kind,n.title,n.order_id
                from pn_notification_delivery d join pn_notification n on n.id=d.notification_id
                """ + where + " order by d.id desc limit ? offset ?", listParams.toArray());
        var items = new ArrayList<Map<String, Object>>();
        for (var row : rows) {
            var item = new LinkedHashMap<String, Object>();
            item.put("id", row.get("id").toString());
            item.put("notificationId", row.get("notification_id").toString());
            item.put("eventKey", row.get("event_key"));
            item.put("kind", row.get("kind"));
            item.put("title", row.get("title"));
            item.put("recipientType", row.get("recipient_type"));
            item.put("recipientId", row.get("recipient_id").toString());
            item.put("orderId", row.get("order_id") == null ? null : row.get("order_id").toString());
            item.put("channel", row.get("channel"));
            item.put("status", row.get("status"));
            item.put("attempts", ((Number) row.get("attempts")).intValue());
            item.put("lastError", row.get("last_error"));
            item.put("nextAttemptAt", iso(row.get("next_attempt_at")));
            item.put("sentAt", iso(row.get("sent_at")));
            item.put("createdAt", iso(row.get("created_at")));
            item.put("updatedAt", iso(row.get("updated_at")));
            var history = new ArrayList<Map<String, Object>>();
            for (var attempt : db.queryForList(
                    "select attempt_no,status,error,attempted_at from pn_notification_delivery_attempt where delivery_id=? order by attempt_no, id",
                    row.get("id"))) {
                var h = new LinkedHashMap<String, Object>();
                h.put("attemptNo", ((Number) attempt.get("attempt_no")).intValue());
                h.put("status", attempt.get("status"));
                h.put("error", attempt.get("error"));
                h.put("attemptedAt", iso(attempt.get("attempted_at")));
                history.add(h);
            }
            item.put("history", history);
            items.add(item);
        }
        var summary = new LinkedHashMap<String, Object>();
        for (String key : List.of("PENDING", "SENT", "FAILED", "SKIPPED", "DEAD")) summary.put(key, 0L);
        for (var row : db.queryForList("select status,count(*) cnt from pn_notification_delivery group by status")) {
            summary.put(String.valueOf(row.get("status")), ((Number) row.get("cnt")).longValue());
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("page", page);
        out.put("size", size);
        out.put("total", total == null ? 0L : total);
        out.put("summary", summary);
        out.put("items", items);
        return out;
    }

    private static String iso(Object value) {
        return value == null ? null : ((Timestamp) value).toInstant().toString();
    }

    private static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
