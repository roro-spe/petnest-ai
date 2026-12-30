package com.petnest.admin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/** P7 设备遥测的指标、单位、数值范围与时间格式约定。 */
final class IotSupport {
    static final String TEMPERATURE = "temperature";
    static final String HUMIDITY = "humidity";
    static final List<String> METRICS = List.of(TEMPERATURE, HUMIDITY);
    static final Map<String, String> UNITS = Map.of(TEMPERATURE, "C", HUMIDITY, "%");

    private IotSupport() {}

    static BookingService.Failure fail(int status, String code) { return new BookingService.Failure(status, code); }

    static boolean validMetric(String metric) { return metric != null && METRICS.contains(metric); }

    static String canonicalUnit(String metric, String unit) {
        if (!validMetric(metric) || unit == null || unit.isBlank()) return UNITS.get(metric);
        String normalized = unit.strip();
        if (TEMPERATURE.equals(metric)) {
            if (normalized.equalsIgnoreCase("C") || normalized.equals("°C") || normalized.equalsIgnoreCase("℃")) return "C";
        } else if (normalized.equals("%") || normalized.equalsIgnoreCase("%RH")) {
            return "%";
        }
        return null;
    }

    /** 统一保留两位小数并校验量程；0 是合法读数，不能被当作缺失。 */
    static BigDecimal normalizeValue(String metric, BigDecimal value) {
        if (!validMetric(metric) || value == null) throw fail(422, "INVALID_TELEMETRY");
        BigDecimal normalized = value.setScale(2, RoundingMode.HALF_UP);
        if (TEMPERATURE.equals(metric)) {
            if (normalized.compareTo(new BigDecimal("-50.00")) < 0 || normalized.compareTo(new BigDecimal("100.00")) > 0)
                throw fail(422, "INVALID_TELEMETRY");
        } else if (normalized.compareTo(BigDecimal.ZERO) < 0 || normalized.compareTo(new BigDecimal("100.00")) > 0) {
            throw fail(422, "INVALID_TELEMETRY");
        }
        return normalized;
    }

    /** 支持 ISO-8601 的 Z 或带偏移时刻；无法解析返回 null，由调用方给出明确 422。 */
    static Instant instant(String value) {
        if (value == null || value.isBlank()) return null;
        String text = value.strip();
        try {
            return Instant.parse(text);
        } catch (RuntimeException ignored) {
            try { return OffsetDateTime.parse(text).toInstant(); } catch (RuntimeException ignoredAgain) { return null; }
        }
    }

    static Timestamp timestamp(Instant value) { return value == null ? null : Timestamp.from(value); }

    static Instant instant(Object value) {
        if (value == null) return null;
        if (value instanceof Instant i) return i;
        if (value instanceof Timestamp t) return t.toInstant();
        return instant(value.toString());
    }

    static String iso(Instant value) { return value == null ? null : value.toString(); }

    static String iso(Object value) {
        Instant instant = instant(value);
        return instant == null ? null : instant.toString();
    }
}
