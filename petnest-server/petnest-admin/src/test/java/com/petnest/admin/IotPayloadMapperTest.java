package com.petnest.admin;

import java.time.Instant;
import java.util.List;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IotPayloadMapperTest {
    private final HuaweiIotPayloadMapper mapper = new HuaweiIotPayloadMapper(new ObjectMapper());

    @Test
    void desktopRejectsOtherQueuesAndEndpointsBeforeConnecting() {
        var env = new org.springframework.mock.env.MockEnvironment();
        env.setActiveProfiles("demo", "desktop-iot");
        env.setProperty("petnest.iot.amqp.desktop-allowed-url", "amqps://desktop.example.test:5671");
        env.setProperty("petnest.iot.amqp.desktop-allowed-queue", "desktop-test-queue");
        env.setProperty("petnest.iot.amqp.desktop-allowed-device", "desktop-test-device");
        env.setProperty("IOT_AMQP_URL", "amqps://desktop.example.test:5671");
        env.setProperty("IOT_AMQP_QUEUE", "wrong-queue");
        var listener = new IotAmqpListener(env, null, mapper);
        assertThrows(IllegalStateException.class, () -> listener.run(null));
        env.setProperty("IOT_AMQP_QUEUE", "desktop-test-queue");
        env.setProperty("IOT_AMQP_URL", "amqps://other.invalid:5671");
        assertThrows(IllegalStateException.class, () -> listener.run(null));
        listener.destroy();
    }

    @Test
    void mapsHuaweiPropertyReportAndKeepsDeterministicEventId() {
        String payload = """
                {"resource":"device.property","event":"report","notify_data":{"header":{"device_id":"hw-device-1","product_id":"p1"},
                "body":{"services":[{"service_id":"Env","event_time":"20261216T060000Z","properties":{"temperature":24.5,"humidity":55}}]}}}
                """;
        Instant received = Instant.parse("2026-12-16T06:00:05Z");
        List<IotEvent> events = mapper.map(payload, received);
        assertEquals(2, events.size());
        var temperature = events.stream().filter(e -> e.metric().equals("temperature")).findFirst().orElseThrow();
        assertEquals("HUAWEI_IOT", temperature.source());
        assertEquals("hw-device-1", temperature.externalId());
        assertEquals("C", temperature.unit());
        assertEquals(0, new java.math.BigDecimal("24.50").compareTo(temperature.value()));
        assertEquals(Instant.parse("2026-12-16T06:00:00Z"), temperature.sampleAt());
        // 重连重投同一内容生成相同 eventId，交由遥测唯一约束去重。
        List<IotEvent> again = mapper.map(payload, Instant.parse("2026-12-16T06:01:00Z"));
        assertEquals(temperature.eventId(), again.stream().filter(e -> e.metric().equals("temperature")).findFirst().orElseThrow().eventId());
        assertTrue(temperature.eventId().matches("[A-Za-z0-9._:-]{1,128}"));
    }

    @Test
    void acceptsUnifiedEventAndIgnoresUnknownPayloads() {
        var event = mapper.map("""
                {"deviceId":"hw-2","eventId":"bridge-1","metric":"humidity","value":42.5,"unit":"%RH","sampleAt":"2026-12-16T06:00:00+08:00"}
                """, Instant.parse("2026-12-16T06:00:05Z"));
        assertEquals(1, event.size());
        assertEquals("HUAWEI_IOT", event.get(0).source());
        assertEquals("bridge-1", event.get(0).eventId());
        assertEquals("%", event.get(0).unit());
        assertTrue(mapper.map("not-json", Instant.now()).isEmpty());
        assertTrue(mapper.map("{\"notify_data\":{\"header\":{},\"body\":{}}}", Instant.now()).isEmpty());
        assertTrue(mapper.map("{\"deviceId\":\"hw\",\"metric\":\"battery\",\"value\":1}", Instant.now()).isEmpty());
    }

    @Test
    void buildsFailoverAmqpUrlForHuaweiAndRejectsInvalidScheme() {
        String url = IotAmqpListener.connectionUrl("amqps://iot.example.com:5671");
        assertTrue(url.startsWith("failover:(amqps://iot.example.com:5671?"));
        assertTrue(url.contains("amqp.saslMechanisms=PLAIN"));
        assertTrue(url.contains("failover.reconnectDelay=3000"));
        assertThrows(IllegalArgumentException.class, () -> IotAmqpListener.connectionUrl("http://example.com"));
        assertThrows(IllegalArgumentException.class, () -> IotAmqpListener.connectionUrl("amqp://example.com"));
    }
}
