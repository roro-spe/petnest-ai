package com.petnest.admin;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/**
 * 演示环境专用的模拟设备控制与测试事件注入。正式环境不注册这些路由，
 * 真实设备只能经 HUAWEI_IOT AMQP 适配器进入统一接入流程。
 */
@RestController
@Profile("demo & !prod")
public class IotDemoController {
    private final IotDeviceService devices;
    private final TelemetryService telemetry;
    private final JdbcTemplate db;

    public IotDemoController(IotDeviceService devices, TelemetryService telemetry, JdbcTemplate db) {
        this.devices = devices;
        this.telemetry = telemetry;
        this.db = db;
    }

    public record ScenarioRequest(String scenario, String deviceId) {}
    public record DemoEvent(String source, String deviceId, String eventId, String metric, BigDecimal value, String unit, String sampleAt) {}

    private long actor(Authentication auth) {
        var rows = db.queryForList("select id from pn_account where username=? and enabled=true", Long.class, auth.getName());
        if (rows.isEmpty()) throw IotSupport.fail(401, "UNAUTHORIZED");
        return rows.get(0);
    }

    private ResponseEntity<?> ok(Object body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }

    @PostMapping("/api/v1/staff/demo/scenarios")
    public ResponseEntity<?> scenario(Authentication auth, @RequestBody ScenarioRequest request) {
        Long deviceId = null;
        if (request.deviceId() != null && !request.deviceId().isBlank()) {
            try {
                deviceId = Long.parseLong(request.deviceId());
            } catch (NumberFormatException e) {
                throw IotSupport.fail(422, "INVALID_SCENARIO");
            }
        }
        var ids = devices.setScenario(request.scenario(), deviceId, actor(auth));
        var out = new LinkedHashMap<String, Object>();
        out.put("scenario", request.scenario());
        out.put("deviceIds", ids);
        return ok(out);
    }

    @PostMapping("/api/v1/staff/demo/telemetry")
    public ResponseEntity<?> telemetry(Authentication auth, @RequestBody DemoEvent request) {
        String source = request.source() == null || request.source().isBlank() ? "SIMULATED" : request.source();
        // 演示注入只能模拟模拟设备；真实来源只能由正式 AMQP 链路进入，避免伪造“真实数据”。
        if (!"SIMULATED".equals(source)) throw IotSupport.fail(422, "SOURCE_MISMATCH");
        var result = telemetry.ingest(new IotEvent("SIMULATED", request.deviceId(), request.eventId(), request.metric(),
                request.value(), request.unit(), IotSupport.instant(request.sampleAt())));
        var out = new LinkedHashMap<String, Object>();
        out.put("accepted", true);
        out.put("duplicate", result.duplicate());
        out.put("externalId", result.externalId());
        out.put("eventId", result.eventId());
        out.put("metric", result.metric());
        return ok(out);
    }

    @ExceptionHandler(BookingService.Failure.class)
    public ResponseEntity<?> failure(BookingService.Failure e) {
        return ResponseEntity.status(e.status).cacheControl(CacheControl.noStore()).body(Map.of("code", e.code));
    }
}
