package com.petnest.admin;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class NotificationController {
    private final NotificationService notifications;
    private final NotificationDeliveryService deliveries;
    private final JdbcTemplate db;

    public NotificationController(NotificationService notifications, NotificationDeliveryService deliveries, JdbcTemplate db) {
        this.notifications = notifications;
        this.deliveries = deliveries;
        this.db = db;
    }

    private boolean staff(HttpServletRequest r) { return r.getRequestURI().startsWith("/api/v1/staff/"); }
    private long owner(Authentication a) {
        var rows = db.queryForList("select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username=? and a.enabled=true and o.active=true", Long.class, a.getName());
        if (rows.isEmpty()) throw new BookingService.Failure(404, "NOT_FOUND");
        return rows.get(0);
    }
    private long staffAccount(Authentication a) {
        var rows = db.queryForList("select id from pn_account where username=? and account_type='STAFF' and enabled=true", Long.class, a.getName());
        if (rows.isEmpty()) throw new BookingService.Failure(404, "NOT_FOUND");
        return rows.get(0);
    }

    private long recipient(HttpServletRequest req, Authentication auth) { return staff(req) ? staffAccount(auth) : owner(auth); }
    private String type(HttpServletRequest req) { return staff(req) ? "STAFF" : "OWNER"; }

    @GetMapping({"/api/v1/owner/notifications", "/api/v1/staff/notifications"})
    public ResponseEntity<?> list(HttpServletRequest req, Authentication auth,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                notifications.list(type(req), recipient(req, auth), page, size, unreadOnly));
    }

    @GetMapping({"/api/v1/owner/notifications/unread-count", "/api/v1/staff/notifications/unread-count"})
    public ResponseEntity<?> unreadCount(HttpServletRequest req, Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                Map.of("unread", notifications.unreadCount(type(req), recipient(req, auth))));
    }

    @GetMapping({"/api/v1/owner/notifications/stream", "/api/v1/staff/notifications/stream"})
    public SseEmitter stream(HttpServletRequest req, Authentication auth) {
        return deliveries.subscribe(type(req), recipient(req, auth));
    }

    @GetMapping("/api/v1/staff/notifications/deliveries")
    public ResponseEntity<?> deliveryRecords(@RequestParam(required = false) String status,
            @RequestParam(required = false) String channel,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                deliveries.listDeliveries(status, channel, page, size));
    }

    @PostMapping({"/api/v1/owner/notifications/{id}/read", "/api/v1/staff/notifications/{id}/read"})
    public ResponseEntity<?> read(HttpServletRequest req, Authentication auth, @PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                notifications.markRead(type(req), recipient(req, auth), id));
    }

    @PostMapping({"/api/v1/owner/notifications/read-all", "/api/v1/staff/notifications/read-all"})
    public ResponseEntity<?> readAll(HttpServletRequest req, Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                notifications.markAllRead(type(req), recipient(req, auth)));
    }

    @ExceptionHandler(BookingService.Failure.class)
    public ResponseEntity<?> failure(BookingService.Failure e) { return ResponseEntity.status(e.status).body(Map.of("code", e.code)); }
}
