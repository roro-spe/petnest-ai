package com.petnest.admin;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 最新值存 Redis（普通字符串，按设备与指标分隔）。使用 Lua 原子比较时间戳，
 * 保证乱序/迟到消息只进入历史库，不会把缓存中的更新值回退。
 */
@Component
public class RedisIotLatestStore implements IotLatestStore {
    private static final DefaultRedisScript<Long> UPDATE = new DefaultRedisScript<>("""
            local current = redis.call('GET', KEYS[1])
            if current then
              local ok, value = pcall(cjson.decode, current)
              if ok and type(value) == 'table' and value.sampleMs then
                local oldSample = tonumber(value.sampleMs)
                local oldReceived = tonumber(value.receivedMs)
                if oldSample and tonumber(ARGV[2]) < oldSample then return 0 end
                if oldSample == tonumber(ARGV[2]) and oldReceived and tonumber(ARGV[3]) < oldReceived then return 0 end
              end
            end
            redis.call('SET', KEYS[1], ARGV[1])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final String prefix;

    public RedisIotLatestStore(StringRedisTemplate redis, ObjectMapper json,
            @Value("${petnest.session.namespace:local}") String namespace) {
        this.redis = redis;
        this.json = json;
        this.prefix = "petnest:" + namespace + ":iot:latest:";
    }

    private String key(long deviceId, String metric) { return prefix + deviceId + ":" + metric; }

    @Override
    public void update(long deviceId, String metric, IotLatest latest) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("value", latest.value());
        payload.put("unit", latest.unit());
        payload.put("sampleAt", latest.sampleAt().toString());
        payload.put("sampleMs", latest.sampleAt().toEpochMilli());
        payload.put("receivedAt", latest.receivedAt().toString());
        payload.put("receivedMs", latest.receivedAt().toEpochMilli());
        payload.put("source", latest.source());
        payload.put("eventId", latest.eventId());
        try {
            redis.execute(UPDATE, List.of(key(deviceId, metric)), json.writeValueAsString(payload),
                    Long.toString(latest.sampleAt().toEpochMilli()), Long.toString(latest.receivedAt().toEpochMilli()));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public IotLatest get(long deviceId, String metric) {
        String value = redis.opsForValue().get(key(deviceId, metric));
        if (value == null) return null;
        try {
            var node = json.readTree(value);
            if (!node.hasNonNull("value") || !node.hasNonNull("sampleAt") || !node.hasNonNull("receivedAt"))
                return null;
            return new IotLatest(new BigDecimal(node.get("value").asText()), node.path("unit").asText(),
                    Instant.parse(node.get("sampleAt").asText()), Instant.parse(node.get("receivedAt").asText()),
                    node.path("source").asText(), node.path("eventId").asText());
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            return null;
        }
    }
}
