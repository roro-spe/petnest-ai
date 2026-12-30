package com.petnest.admin;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * demo 专用模拟上报器：按设备当前场景每 20 秒（可配置）生成温湿度事件，
 * 与正式 AMQP 走同一个 TelemetryService 接入、去重和缓存流程；prod 不注册本组件。
 */
@Component
@Profile("demo & !prod")
@ConditionalOnProperty(name = "petnest.iot.simulator.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class IotSimulator {
    private static final Logger log = LoggerFactory.getLogger(IotSimulator.class);
    private final JdbcTemplate db;
    private final TelemetryService telemetry;
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final String heartbeatKey;

    public IotSimulator(JdbcTemplate db, TelemetryService telemetry, StringRedisTemplate redis, Clock clock,
            @Value("${petnest.session.namespace:local}") String namespace) {
        this.db = db;
        this.telemetry = telemetry;
        this.redis = redis;
        this.clock = clock;
        this.heartbeatKey = "petnest:" + namespace + ":runtime:iot:simulator";
    }

    @Scheduled(initialDelayString = "${petnest.iot.simulator.initial-delay-ms:3000}",
            fixedDelayString = "${petnest.iot.simulator.interval-ms:20000}")
    public void tick() {
        try {
            Instant now = clock.instant();
            var devices = db.queryForList("""
                    select d.id,d.external_id,s.scenario from pn_device d
                    join pn_device_sim_state s on s.device_id=d.id
                    where d.source='SIMULATED' and d.enabled=true and s.scenario<>'stopReporting'
                      and exists(select 1 from pn_device_binding b where b.device_id=d.id
                        and b.valid_from<=? and (b.valid_to is null or b.valid_to>?))
                    order by d.id
                    """, Timestamp.from(now), Timestamp.from(now));
            for (var device : devices) {
                boolean high = "highTemperature".equals(device.get("scenario"));
                send(device.get("external_id").toString(), "temperature", high ? "30.5" : "24.0", "C", now);
                send(device.get("external_id").toString(), "humidity", "55.0", "%", now);
            }
        } catch (RuntimeException e) {
            log.warn("IoT simulator tick failed: {}", e.getClass().getSimpleName());
        } finally {
            try {
                redis.opsForValue().set(heartbeatKey, Long.toString(clock.millis()));
            } catch (RuntimeException e) {
                log.warn("Cannot write IoT simulator heartbeat: {}", e.getClass().getSimpleName());
            }
        }
    }

    private void send(String externalId, String metric, String value, String unit, Instant now) {
        try {
            telemetry.ingest(new IotEvent("SIMULATED", externalId, "sim-" + UUID.randomUUID(), metric,
                    new BigDecimal(value), unit, now));
        } catch (RuntimeException e) {
            // 设备解绑/停用或缓存短暂不可用都让下一次 tick 自然重试，不记录原始数据。
            log.debug("Simulated telemetry skipped for {} {}: {}", externalId, metric,
                    e instanceof BookingService.Failure f ? f.code : e.getClass().getSimpleName());
        }
    }
}
