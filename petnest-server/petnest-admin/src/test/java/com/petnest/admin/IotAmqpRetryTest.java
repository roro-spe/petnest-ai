package com.petnest.admin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import jakarta.jms.Connection;
import jakarta.jms.Destination;
import jakarta.jms.JMSException;
import jakarta.jms.MessageConsumer;
import jakarta.jms.Session;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class IotAmqpRetryTest {
    private MockEnvironment env() {
        var env = new MockEnvironment();
        env.setActiveProfiles("prod");
        env.setProperty("IOT_AMQP_URL", "amqps://127.0.0.1:1");
        env.setProperty("IOT_AMQP_ACCESS_KEY", "test-access");
        env.setProperty("IOT_AMQP_ACCESS_CODE", "test-code");
        env.setProperty("IOT_AMQP_QUEUE", "local-test-queue");
        return env;
    }

    @Test
    void backoffIsBoundedAndExponential() {
        assertEquals(3, IotAmqpListener.retryDelaySeconds(1, 3));
        assertEquals(6, IotAmqpListener.retryDelaySeconds(2, 3));
        assertEquals(12, IotAmqpListener.retryDelaySeconds(3, 3));
        assertEquals(24, IotAmqpListener.retryDelaySeconds(4, 3));
        assertEquals(48, IotAmqpListener.retryDelaySeconds(5, 3));
        assertEquals(60, IotAmqpListener.retryDelaySeconds(6, 3));
        assertEquals(60, IotAmqpListener.retryDelaySeconds(10, 3));
        assertEquals(0, IotAmqpListener.retryDelaySeconds(1, 0));
    }

    @Test
    void connectionUrlRequiresTlsAndKeepsFailover() {
        var url = IotAmqpListener.connectionUrl("amqps://example.test:5671");
        assertTrue(url.startsWith("failover:(amqps://example.test:5671?"));
        assertTrue(url.contains("failover.startupMaxReconnectAttempts=1"));
        assertTrue(url.contains("amqp.saslMechanisms=PLAIN"));
        assertThrows(IllegalArgumentException.class, () -> IotAmqpListener.connectionUrl("amqp://example.test:5672"));
    }

    @Test
    void successfulConnectKeepsSingleConsumer() throws Exception {
        var conn = mock(Connection.class);
        var session = mock(Session.class);
        var consumer = mock(MessageConsumer.class);
        when(conn.createSession(false, Session.CLIENT_ACKNOWLEDGE)).thenReturn(session);
        when(session.createConsumer(any(Destination.class))).thenReturn(consumer);
        var opens = new AtomicInteger();
        var listener = new IotAmqpListener(env(), mock(TelemetryService.class), mock(HuaweiIotPayloadMapper.class),
                () -> { opens.incrementAndGet(); return conn; }, 1);
        try {
            listener.run(null);
            var status = listener.status();
            assertEquals("CONNECTED", status.get("state"));
            assertEquals(0, status.get("attempts"));
            assertNotNull(status.get("lastConnectedAt"));
            assertNull(status.get("lastMessageAt"));
            listener.run(null);
            assertEquals(1, opens.get());
            assertEquals("CONNECTED", listener.status().get("state"));
        } finally {
            listener.destroy();
        }
        assertEquals("STOPPED", listener.status().get("state"));
        verify(conn, times(1)).start();
    }

    @Test
    void ackedMessageUpdatesLastMessageAt() throws Exception {
        var conn = mock(Connection.class);
        var session = mock(Session.class);
        var consumer = mock(MessageConsumer.class);
        var telemetry = mock(TelemetryService.class);
        var mapper = mock(HuaweiIotPayloadMapper.class);
        when(conn.createSession(false, Session.CLIENT_ACKNOWLEDGE)).thenReturn(session);
        when(session.createConsumer(any(Destination.class))).thenReturn(consumer);
        var listener = new IotAmqpListener(env(), telemetry, mapper, () -> conn, 1);
        try {
            listener.run(null);
            var captor = org.mockito.ArgumentCaptor.forClass(jakarta.jms.MessageListener.class);
            verify(consumer).setMessageListener(captor.capture());
            var message = mock(jakarta.jms.BytesMessage.class);
            when(message.getBody(byte[].class)).thenReturn("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            when(mapper.map(anyString(), any())).thenReturn(java.util.List.of(
                    new IotEvent("HUAWEI_IOT", "device-1", "event-1", "temperature",
                            new java.math.BigDecimal("25.0"), "°C", java.time.Instant.now())));
            captor.getValue().onMessage(message);
            verify(telemetry).ingest(any(IotEvent.class));
            verify(message).acknowledge();
            assertNotNull(listener.status().get("lastMessageAt"));
        } finally {
            listener.destroy();
        }
    }

    @Test
    void runtimeConnectionExceptionReconnectsWithNewConsumer() throws Exception {
        var conn1 = mock(Connection.class);
        var conn2 = mock(Connection.class);
        for (var conn : new Connection[]{conn1, conn2}) {
            var session = mock(Session.class);
            var consumer = mock(MessageConsumer.class);
            when(conn.createSession(false, Session.CLIENT_ACKNOWLEDGE)).thenReturn(session);
            when(session.createConsumer(any(Destination.class))).thenReturn(consumer);
        }
        var opens = new AtomicInteger();
        var listener = new IotAmqpListener(env(), mock(TelemetryService.class), mock(HuaweiIotPayloadMapper.class),
                () -> opens.incrementAndGet() == 1 ? conn1 : conn2, 1);
        try {
            listener.run(null);
            assertEquals("CONNECTED", listener.status().get("state"));
            var captor = org.mockito.ArgumentCaptor.forClass(jakarta.jms.ExceptionListener.class);
            verify(conn1).setExceptionListener(captor.capture());
            captor.getValue().onException(new JMSException("connection lost"));
            assertEquals("RETRYING", listener.status().get("state"));
            long deadline = System.currentTimeMillis() + 4000;
            while (System.currentTimeMillis() < deadline && !(opens.get() >= 2 && "CONNECTED".equals(listener.status().get("state")))) {
                Thread.sleep(100);
            }
            assertTrue(opens.get() >= 2);
            assertEquals("CONNECTED", listener.status().get("state"));
            verify(conn1).close();
            verify(conn2, times(1)).start();
        } finally {
            listener.destroy();
        }
    }

    @Test
    void initialFailureRetriesWithBackoffAndStopsOnDestroy() throws Exception {
        var opens = new AtomicInteger();
        var listener = new IotAmqpListener(env(), mock(TelemetryService.class), mock(HuaweiIotPayloadMapper.class),
                () -> { opens.incrementAndGet(); throw new JMSException("refused"); }, 1);
        try {
            listener.run(null);
            var first = listener.status();
            assertEquals("RETRYING", first.get("state"));
            assertEquals(1, first.get("attempts"));
            assertEquals("JMSException", first.get("lastError"));
            assertNotNull(first.get("nextRetryAt"));
            long deadline = System.currentTimeMillis() + 4000;
            while (System.currentTimeMillis() < deadline && ((Integer) listener.status().get("attempts")) < 2) {
                Thread.sleep(100);
            }
            assertTrue(((Integer) listener.status().get("attempts")) >= 2);
            assertTrue(opens.get() >= 2);
        } finally {
            listener.destroy();
        }
        assertEquals("STOPPED", listener.status().get("state"));
        int afterDestroy = opens.get();
        Thread.sleep(1300);
        assertEquals(afterDestroy, opens.get(), "destroy must cancel pending retry");
    }

    @Test
    void missingConfigStaysDisabledAndBadDesktopTargetRejected() {
        var empty = new MockEnvironment();
        empty.setActiveProfiles("prod");
        var disabled = new IotAmqpListener(empty, mock(TelemetryService.class), mock(HuaweiIotPayloadMapper.class));
        disabled.run(null);
        assertEquals("DISABLED", disabled.status().get("state"));
        disabled.destroy();
        assertEquals("DISABLED", disabled.status().get("state"));

        var demo = env();
        demo.setActiveProfiles("demo", "desktop-iot");
        var connector = mock(IotAmqpListener.Connector.class);
        var listener = new IotAmqpListener(demo, mock(TelemetryService.class),
                mock(HuaweiIotPayloadMapper.class), connector, 1);
        try {
            assertThrows(IllegalStateException.class, () -> listener.run(null));
            verifyNoInteractions(connector);
        } finally {
            listener.destroy();
        }
    }

    @Test
    void desktopUsesConfiguredQueueAndRejectsMessagesFromOtherDevices() throws Exception {
        var env = env();
        env.setActiveProfiles("demo", "desktop-iot");
        env.setProperty("petnest.iot.amqp.desktop-allowed-url", env.getRequiredProperty("IOT_AMQP_URL"));
        env.setProperty("petnest.iot.amqp.desktop-allowed-queue", env.getRequiredProperty("IOT_AMQP_QUEUE"));
        env.setProperty("petnest.iot.amqp.desktop-allowed-device", "allowed-device");
        var conn = mock(Connection.class);
        var session = mock(Session.class);
        var consumer = mock(MessageConsumer.class);
        var telemetry = mock(TelemetryService.class);
        var mapper = mock(HuaweiIotPayloadMapper.class);
        when(conn.createSession(false, Session.CLIENT_ACKNOWLEDGE)).thenReturn(session);
        when(session.createConsumer(any(Destination.class))).thenReturn(consumer);
        var listener = new IotAmqpListener(env, telemetry, mapper, () -> conn, 1);
        try {
            listener.run(null);
            verify(session).createConsumer(new org.apache.qpid.jms.JmsQueue("local-test-queue"));
            var captor = org.mockito.ArgumentCaptor.forClass(jakarta.jms.MessageListener.class);
            verify(consumer).setMessageListener(captor.capture());
            var message = mock(jakarta.jms.Message.class);
            when(message.getBody(String.class)).thenReturn("{}");
            var unexpected = new IotEvent("HUAWEI_IOT", "other-device", "event-1", "temperature",
                    new java.math.BigDecimal("25.0"), "°C", java.time.Instant.now());
            var allowed = new IotEvent("HUAWEI_IOT", "allowed-device", "event-2", "temperature",
                    new java.math.BigDecimal("25.0"), "°C", java.time.Instant.now());
            when(mapper.map(anyString(), any())).thenReturn(java.util.List.of(allowed, unexpected))
                    .thenReturn(java.util.List.of(allowed));

            captor.getValue().onMessage(message);
            verifyNoInteractions(telemetry);
            captor.getValue().onMessage(message);
            verify(telemetry).ingest(allowed);
            verify(message, times(2)).acknowledge();
        } finally {
            listener.destroy();
        }
    }
}
