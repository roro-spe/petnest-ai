package com.petnest.admin;

import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 告警评估调度：demo 与 prod 都运行，只读取数据库中的真实/模拟遥测。
 * 每次运行都会写入 Redis 心跳，用于验证任务已启用且在重启后继续推进；每次只按最新样本与规则评估。
 */
@Component
@ConditionalOnProperty(name = "petnest.iot.alert.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class IotAlertScheduler {
    private static final Logger log = LoggerFactory.getLogger(IotAlertScheduler.class);
    private final AlertService alerts;
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final String heartbeatKey;

    public IotAlertScheduler(AlertService alerts, StringRedisTemplate redis, Clock clock,
            @Value("${petnest.session.namespace:local}") String namespace) {
        this.alerts = alerts;
        this.redis = redis;
        this.clock = clock;
        this.heartbeatKey = "petnest:" + namespace + ":runtime:iot:alert";
    }

    @Scheduled(initialDelayString = "${petnest.iot.alert.initial-delay-ms:3000}",
            fixedDelayString = "${petnest.iot.alert.interval-ms:5000}")
    public void evaluate() {
        try {
            alerts.evaluate();
        } catch (RuntimeException e) {
            log.warn("IoT alert evaluation failed: {}", e.getClass().getSimpleName());
        } finally {
            try {
                redis.opsForValue().set(heartbeatKey, Long.toString(clock.millis()));
            } catch (RuntimeException e) {
                log.warn("Cannot write IoT alert heartbeat: {}", e.getClass().getSimpleName());
            }
        }
    }
}
