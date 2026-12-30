package com.petnest.admin;

import java.time.Clock;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** D3 自动归档：按留存天数定期把过期遥测归档到 pn_telemetry_archive 并从在线表移除。 */
@Component
@ConditionalOnProperty(name = "petnest.iot.retention.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class TelemetryRetentionScheduler {
    private static final Logger log = LoggerFactory.getLogger(TelemetryRetentionScheduler.class);
    private final TelemetryRetentionService retention;
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final int days;
    private final String heartbeatKey;

    public TelemetryRetentionScheduler(TelemetryRetentionService retention, StringRedisTemplate redis, Clock clock,
            @Value("${petnest.iot.retention.days:90}") int days,
            @Value("${petnest.session.namespace:local}") String namespace) {
        this.retention = retention;
        this.redis = redis;
        this.clock = clock;
        this.days = days >= 30 && days <= 3650 ? days : 90;
        this.heartbeatKey = "petnest:" + namespace + ":runtime:iot:retention";
    }

    @Scheduled(cron = "${petnest.iot.retention.cron:0 30 3 * * *}", zone = "Asia/Shanghai")
    public void runDaily() {
        try {
            runNow();
        } catch (RuntimeException e) {
            log.warn("Telemetry auto archive failed: {}", e.getClass().getSimpleName());
        }
    }

    public Map<String, Object> runNow() {
        Map<String, Object> result = retention.purge(days);
        log.info("Telemetry auto archive (days={}): archived={}, deleted={}", days, result.get("archived"), result.get("deleted"));
        try {
            if (redis != null) redis.opsForValue().set(heartbeatKey, Long.toString(clock.millis()));
        } catch (RuntimeException e) {
            log.warn("Cannot write telemetry retention heartbeat: {}", e.getClass().getSimpleName());
        }
        return result;
    }
}
