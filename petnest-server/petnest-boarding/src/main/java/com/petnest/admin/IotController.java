package com.petnest.admin;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** P7 管理端设备/告警接口与订单环境数据接口。 */
@RestController
public class IotController {
    private final IotDeviceService devices;
    private final AlertService alerts;
    private final IotEnvironmentService environment;
    private final JdbcTemplate db;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private IotAmqpListener amqpListener;

    public IotController(IotDeviceService devices, AlertService alerts, IotEnvironmentService environment, JdbcTemplate db) {
        this.devices = devices;
        this.alerts = alerts;
        this.environment = environment;
        this.db = db;
    }

    public record DeviceRequest(String externalId, String name, String source) {}
    public record BindingRequest(String targetType, String targetId, String validFrom, String validTo, String note) {}
    public record RuleRequest(String code, String name, String metric, java.math.BigDecimal threshold,
            Integer consecutiveCount, Integer cooldownSeconds) {}
    public record AckRequest(Long version, String note) {}

    private long actor(Authentication auth) {
        var rows = db.queryForList("select id from pn_account where username=? and enabled=true", Long.class, auth.getName());
        if (rows.isEmpty()) throw IotSupport.fail(401, "UNAUTHORIZED");
        return rows.get(0);
    }

    private ResponseEntity<?> ok(Object body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
    private ResponseEntity<?> created(Object body) { return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(body); }

    @GetMapping("/api/v1/staff/devices")
    public ResponseEntity<?> devices() {
        var body = devices.listing();
        body.put("amqpListener", amqpListener == null
                ? Map.of("state", "DISABLED", "attempts", 0) : amqpListener.status());
        return ok(body);
    }

    @PostMapping("/api/v1/staff/devices")
    public ResponseEntity<?> createDevice(Authentication auth, @RequestBody DeviceRequest request) {
        return created(devices.create(new IotDeviceService.DeviceInput(request.externalId(), request.name(), request.source()), actor(auth)));
    }

    @PostMapping("/api/v1/staff/devices/{id}/bindings")
    public ResponseEntity<?> bind(Authentication auth, @PathVariable long id, @RequestBody BindingRequest request) {
        if (request.targetId() == null || request.targetId().isBlank()) throw IotSupport.fail(422, "INVALID_BINDING");
        long targetId;
        try {
            targetId = Long.parseLong(request.targetId());
        } catch (NumberFormatException e) {
            throw IotSupport.fail(422, "INVALID_BINDING");
        }
        Instant from = IotSupport.instant(request.validFrom());
        Instant to = request.validTo() == null || request.validTo().isBlank() ? null : IotSupport.instant(request.validTo());
        if (from == null || (request.validTo() != null && !request.validTo().isBlank() && to == null))
            throw IotSupport.fail(422, "INVALID_BINDING");
        return created(devices.bind(id, request.targetType(), targetId, from, to, request.note(), actor(auth)));
    }

    @GetMapping("/api/v1/staff/alert-rules")
    public ResponseEntity<?> rules() { return ok(alerts.rules()); }

    @PostMapping("/api/v1/staff/alert-rules")
    public ResponseEntity<?> createRule(Authentication auth, @RequestBody RuleRequest request) {
        return created(alerts.createRule(new AlertService.RuleInput(request.code(), request.name(), request.metric(),
                request.threshold(), request.consecutiveCount(), request.cooldownSeconds()), actor(auth)));
    }

    @GetMapping("/api/v1/staff/alerts")
    public ResponseEntity<?> alerts(@RequestParam(required = false) String state, @RequestParam(required = false) String deviceId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        Long device = null;
        if (deviceId != null && !deviceId.isBlank()) {
            try {
                device = Long.parseLong(deviceId);
            } catch (NumberFormatException e) {
                throw IotSupport.fail(422, "INVALID_REQUEST");
            }
        }
        return ok(alerts.alerts(state, device, page, size));
    }

    @GetMapping("/api/v1/staff/alerts/{id}")
    public ResponseEntity<?> alert(@PathVariable long id) {
        return ok(alerts.alert(id));
    }

    @PostMapping("/api/v1/staff/alerts/{id}/ack")
    public ResponseEntity<?> ack(Authentication auth, @PathVariable long id, @RequestBody AckRequest request) {
        return ok(alerts.ack(id, request.version(), request.note(), actor(auth)));
    }

    @GetMapping({"/api/v1/owner/orders/{id}/environment", "/api/v1/staff/orders/{id}/environment"})
    public ResponseEntity<?> environment(HttpServletRequest request, Authentication auth, @PathVariable long id,
            @RequestParam String metric, @RequestParam String from, @RequestParam String to) {
        boolean staff = request.getRequestURI().startsWith("/api/v1/staff/");
        Long scope = null;
        if (!staff) {
            var owners = db.queryForList("""
                    select o.id from pn_owner o join pn_account a on a.id=o.account_id
                    where a.username=? and a.enabled=true and o.active=true and a.account_type='OWNER'
                    """, Long.class, auth.getName());
            if (owners.isEmpty()) throw IotSupport.fail(404, "NOT_FOUND");
            scope = owners.get(0);
        }
        Instant fromInstant = IotSupport.instant(from);
        Instant toInstant = IotSupport.instant(to);
        if (fromInstant == null || toInstant == null) throw IotSupport.fail(422, "INVALID_DATE_RANGE");
        return ok(environment.query(id, scope, metric, fromInstant, toInstant));
    }

    @ExceptionHandler(BookingService.Failure.class)
    public ResponseEntity<?> failure(BookingService.Failure e) {
        return ResponseEntity.status(e.status).cacheControl(CacheControl.noStore()).body(Map.of("code", e.code));
    }
}
