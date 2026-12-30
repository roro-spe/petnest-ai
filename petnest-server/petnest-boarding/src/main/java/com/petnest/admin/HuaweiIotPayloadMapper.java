package com.petnest.admin;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

/**
 * 将华为云 IoTDA 属性上报消息转换为统一 IotEvent。
 * 支持 IoTDA AMQP 推送格式（notify_data.header/body.services[].properties）以及本项目的统一事件 JSON；
 * 事件时间支持 IoTDA 紧凑 UTC（yyyyMMdd'T'HHmmss'Z'）与 ISO-8601，缺失/非法时回退接收时刻。
 * 事件 ID 由内容确定性生成，重连重投相同消息不会产生重复遥测。
 */
@Component
public class HuaweiIotPayloadMapper {
    private static final DateTimeFormatter COMPACT_UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private final ObjectMapper json;

    public HuaweiIotPayloadMapper(ObjectMapper json) { this.json = json; }

    public List<IotEvent> map(String content, Instant receivedAt) {
        if (content == null || content.isBlank()) return List.of();
        try {
            JsonNode root = json.readTree(content);
            if (root.has("notify_data")) return mapNotify(root, receivedAt);
            return mapUnified(root, receivedAt);
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<IotEvent> mapNotify(JsonNode root, Instant receivedAt) {
        JsonNode notify = root.path("notify_data");
        String deviceId = text(notify.path("header").path("device_id"));
        if (deviceId == null || deviceId.isBlank()) return List.of();
        JsonNode services = notify.path("body").path("services");
        if (!services.isArray()) return List.of();
        var events = new ArrayList<IotEvent>();
        for (JsonNode service : services) {
            String eventTime = text(service.path("event_time"));
            Instant sampleAt = parseEventTime(eventTime);
            if (sampleAt == null) sampleAt = receivedAt;
            String serviceId = text(service.path("service_id"));
            JsonNode properties = service.path("properties");
            if (!properties.isObject()) continue;
            var fields = properties.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String metric = field.getKey().toLowerCase(Locale.ROOT);
                if (!IotSupport.validMetric(metric)) continue;
                BigDecimal value = decimal(field.getValue());
                if (value == null) continue;
                String unit = IotSupport.UNITS.get(metric);
                String eventId = "hw-" + digest(deviceId + "|" + serviceId + "|" + eventTime + "|" + metric + "|" + value.toPlainString());
                events.add(new IotEvent("HUAWEI_IOT", deviceId, eventId, metric, value, unit, sampleAt));
            }
        }
        return events;
    }

    private List<IotEvent> mapUnified(JsonNode root, Instant receivedAt) {
        if (!root.isObject()) return List.of();
        String deviceId = text(root.path("deviceId"));
        if (deviceId == null || deviceId.isBlank()) deviceId = text(root.path("externalId"));
        String metric = text(root.path("metric"));
        BigDecimal value = decimal(root.path("value"));
        if (deviceId == null || deviceId.isBlank() || !IotSupport.validMetric(metric) || value == null) return List.of();
        Instant sampleAt = parseEventTime(text(root.path("sampleAt")));
        if (sampleAt == null) sampleAt = receivedAt;
        String eventId = text(root.path("eventId"));
        if (eventId == null || eventId.isBlank()) eventId = "hw-" + digest(deviceId + "|" + metric + "|" + value.toPlainString());
        String unit = IotSupport.canonicalUnit(metric, text(root.path("unit")));
        if (unit == null) unit = IotSupport.UNITS.get(metric);
        return List.of(new IotEvent("HUAWEI_IOT", deviceId, eventId, metric, value, unit, sampleAt));
    }

    private static String text(JsonNode node) { return node == null || node.isMissingNode() || node.isNull() ? null : node.asText(); }

    private static BigDecimal decimal(JsonNode node) {
        if (node == null || node.isNull()) return null;
        try {
            if (node.isNumber()) return node.decimalValue();
            String text = node.asText();
            return text == null || text.isBlank() ? null : new BigDecimal(text.strip());
        } catch (RuntimeException e) {
            return null;
        }
    }

    static Instant parseEventTime(String text) {
        if (text == null || text.isBlank()) return null;
        String value = text.strip();
        try { return LocalDateTime.parse(value, COMPACT_UTC).toInstant(ZoneOffset.UTC); } catch (RuntimeException ignored) {}
        try { return Instant.parse(value); } catch (RuntimeException ignored) {}
        try { return OffsetDateTime.parse(value).toInstant(); } catch (RuntimeException ignored) {}
        try { return LocalDateTime.parse(value).toInstant(ZoneOffset.UTC); } catch (RuntimeException ignored) {}
        return null;
    }

    private static String digest(String input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 32);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
