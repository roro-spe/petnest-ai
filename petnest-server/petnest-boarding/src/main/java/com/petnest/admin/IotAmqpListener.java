package com.petnest.admin;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import jakarta.jms.Connection;
import jakarta.jms.ExceptionListener;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.Session;
import org.apache.qpid.jms.JmsConnection;
import org.apache.qpid.jms.JmsConnectionExtensions;
import org.apache.qpid.jms.JmsConnectionFactory;
import org.apache.qpid.jms.JmsQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 华为云 IoTDA AMQP 1.0 订阅客户端。桌面测试环境仅允许专用实例、队列及设备。
 * 缺配置时只记录未启用，不自动降级到模拟数据。消息转换为统一 IotEvent 后进入同一去重/缓存/告警链路。
 * 只读连接测试独立使用 QueueBrowser，不启动生产消费者。
 */
@Component
@Profile({"prod & !demo", "demo & desktop-iot & !prod"})
@ConditionalOnProperty(name = "petnest.iot.amqp.enabled", havingValue = "true", matchIfMissing = true)
public class IotAmqpListener implements ApplicationRunner, DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(IotAmqpListener.class);
    private static final long RETRY_BASE_SECONDS = 3;
    private static final long RETRY_MAX_SECONDS = 60;

    @FunctionalInterface
    interface Connector {
        Connection open() throws Exception;
    }

    private record ConnectionSettings(String url, String accessKey, String accessCode, String queue) {}

    private final Environment env;
    private final TelemetryService telemetry;
    private final HuaweiIotPayloadMapper mapper;
    private final Connector connector;
    private final long retryBaseSeconds;
    private final ScheduledExecutorService retry = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "petnest-iot-amqp-retry");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean connecting = new AtomicBoolean();
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicInteger attempts = new AtomicInteger();
    private volatile Connection connection;
    private volatile String state = "DISABLED";
    private volatile Instant lastConnectedAt;
    private volatile Instant lastMessageAt;
    private volatile Instant nextRetryAt;
    private volatile String lastError;
    private final boolean desktop;
    private final String desktopAllowedDevice;

    @org.springframework.beans.factory.annotation.Autowired
    public IotAmqpListener(Environment env, TelemetryService telemetry, HuaweiIotPayloadMapper mapper) {
        this(env, telemetry, mapper, null, RETRY_BASE_SECONDS);
    }

    IotAmqpListener(Environment env, TelemetryService telemetry, HuaweiIotPayloadMapper mapper,
            Connector connector, long retryBaseSeconds) {
        this.env = env;
        this.telemetry = telemetry;
        this.mapper = mapper;
        this.connector = connector;
        this.retryBaseSeconds = retryBaseSeconds < 0 ? 0 : retryBaseSeconds;
        this.desktop = env.matchesProfiles("demo");
        this.desktopAllowedDevice = env.getProperty("petnest.iot.amqp.desktop-allowed-device", "");
    }

    static String connectionUrl(String url) {
        String base = url == null ? "" : url.strip();
        if (!base.startsWith("amqps://"))
            throw new IllegalArgumentException("IOT_AMQP_URL must start with amqps://");
        String separator = base.contains("?") ? "&" : "?";
        return "failover:(" + base + separator + "amqp.vhost=default&amqp.idleTimeout=30000&amqp.saslMechanisms=PLAIN)"
                + "?jms.prefetchPolicy.queuePrefetch=20&jms.clientID=" + UUID.randomUUID()
                + "&failover.startupMaxReconnectAttempts=1&failover.reconnectDelay=3000&failover.maxReconnectDelay=30000";
    }

    static JmsConnectionFactory factory(String url) {
        var factory = new JmsConnectionFactory(connectionUrl(url));
        factory.setExtension(JmsConnectionExtensions.USERNAME_OVERRIDE.toString(),
                (connection, uri) -> ((JmsConnection) connection).getUsername() + "|timestamp=" + System.currentTimeMillis());
        factory.setConnectTimeout(10000);
        factory.setRequestTimeout(10000);
        return factory;
    }

    /** 首次连接失败使用受控指数退避，3 秒起、最长 60 秒。 */
    static long retryDelaySeconds(int attempt, long baseSeconds) {
        long base = baseSeconds <= 0 ? 0 : baseSeconds;
        long delay = base;
        for (int i = 1; i < attempt && delay < RETRY_MAX_SECONDS; i++) delay *= 2;
        return Math.min(delay, RETRY_MAX_SECONDS);
    }

    @Override
    public void run(ApplicationArguments args) {
        String url = env.getProperty("IOT_AMQP_URL", "");
        String accessKey = env.getProperty("IOT_AMQP_ACCESS_KEY", "");
        String accessCode = env.getProperty("IOT_AMQP_ACCESS_CODE", "");
        String queue = env.getProperty("IOT_AMQP_QUEUE", "");
        if (desktop && (desktopAllowedDevice.isBlank() || queue.isBlank()
                || !queue.equals(env.getProperty("petnest.iot.amqp.desktop-allowed-queue", ""))
                || !url.startsWith("amqps://")
                || !url.equals(env.getProperty("petnest.iot.amqp.desktop-allowed-url", "")))) {
            throw new IllegalStateException("桌面 IoTDA 测试目标不匹配");
        }
        if (url.isBlank() || accessKey.isBlank() || accessCode.isBlank() || queue.isBlank()) {
            log.warn("IoTDA AMQP 未配置（IOT_AMQP_URL/IOT_AMQP_ACCESS_KEY/IOT_AMQP_ACCESS_CODE/IOT_AMQP_QUEUE），跳过正式设备监听");
            return;
        }
        connectNow(new ConnectionSettings(url, accessKey, accessCode, queue));
    }

    private void connectNow(ConnectionSettings settings) {
        if (stopping.get() || !connecting.compareAndSet(false, true)) return;
        Connection candidate = null;
        try {
            if (connection != null) {
                state = "CONNECTED";
                return;
            }
            state = "CONNECTING";
            candidate = connector != null ? connector.open()
                    : factory(settings.url()).createConnection("accessKey=" + settings.accessKey(), settings.accessCode());
            if (stopping.get()) {
                closeQuietly(candidate);
                candidate = null;
                return;
            }
            var session = candidate.createSession(false, Session.CLIENT_ACKNOWLEDGE);
            var consumer = session.createConsumer(new JmsQueue(settings.queue()));
            consumer.setMessageListener(message -> process(session, message));
            candidate.setExceptionListener(error -> onConnectionException(error, settings));
            connection = candidate;
            candidate.start();
            attempts.set(0);
            state = "CONNECTED";
            lastConnectedAt = Instant.now();
            nextRetryAt = null;
            lastError = null;
            log.info("IoTDA AMQP 设备监听已启动，queue={}", settings.queue());
        } catch (Exception e) {
            closeQuietly(candidate);
            if (candidate != null && candidate == connection) connection = null;
            onConnectFailure(e, settings);
        } finally {
            connecting.set(false);
        }
    }

    private void onConnectFailure(Throwable error, ConnectionSettings settings) {
        if (stopping.get()) return;
        int attempt = attempts.incrementAndGet();
        long delay = retryDelaySeconds(attempt, retryBaseSeconds);
        state = "RETRYING";
        lastError = error.getClass().getSimpleName();
        nextRetryAt = delay > 0 ? Instant.now().plusSeconds(delay) : Instant.now();
        log.warn("IoTDA AMQP 连接初始化失败（第 {} 次）: {}，{} 秒后重试",
                attempt, lastError, delay);
        scheduleRetry(delay, settings);
    }

    private void onConnectionException(Throwable error, ConnectionSettings settings) {
        if (stopping.get()) return;
        Connection old = connection;
        connection = null;
        if (old == null) return;
        closeQuietly(old);
        int attempt = attempts.incrementAndGet();
        long delay = retryDelaySeconds(attempt, retryBaseSeconds);
        state = "RETRYING";
        lastError = error.getClass().getSimpleName();
        nextRetryAt = delay > 0 ? Instant.now().plusSeconds(delay) : Instant.now();
        log.warn("IoTDA AMQP 连接异常（第 {} 次）: {}，{} 秒后重连",
                attempt, lastError, delay);
        scheduleRetry(delay, settings);
    }

    private void scheduleRetry(long delaySeconds, ConnectionSettings settings) {
        if (stopping.get()) return;
        try {
            retry.schedule(() -> {
                if (stopping.get()) return;
                nextRetryAt = null;
                connectNow(settings);
            }, delaySeconds, TimeUnit.SECONDS);
        } catch (RejectedExecutionException ignored) {
            // 上下文正在关闭。
        }
    }

    private void closeQuietly(Connection target) {
        if (target == null) return;
        try {
            target.close();
        } catch (JMSException e) {
            log.warn("IoTDA AMQP 关闭异常: {}", e.getClass().getSimpleName());
        }
    }

    public Map<String, Object> status() {
        var out = new LinkedHashMap<String, Object>();
        out.put("state", state);
        out.put("attempts", attempts.get());
        out.put("lastConnectedAt", IotSupport.iso(lastConnectedAt));
        out.put("lastMessageAt", IotSupport.iso(lastMessageAt));
        out.put("nextRetryAt", IotSupport.iso(nextRetryAt));
        out.put("lastError", lastError);
        return out;
    }

    private void process(Session session, Message message) {
        try {
            String body = message instanceof jakarta.jms.BytesMessage
                    ? new String(message.getBody(byte[].class), java.nio.charset.StandardCharsets.UTF_8)
                    : message.getBody(String.class);
            List<IotEvent> events = mapper.map(body, Instant.now());
            if (desktop && events.stream().anyMatch(event ->
                    !desktopAllowedDevice.equals(event.externalId()))) {
                log.warn("忽略非 PetNest 测试设备消息");
                message.acknowledge();
                return;
            }
            if (events.isEmpty()) {
                log.warn("IoTDA AMQP 消息无法映射为已知指标，已忽略");
                message.acknowledge();
                return;
            }
            for (IotEvent event : events) telemetry.ingest(event);
            message.acknowledge();
            lastMessageAt = Instant.now();
        } catch (BookingService.Failure e) {
            // 口径错误/未登记设备等永久错误确认丢弃；缓存或服务端临时故障不确认，交由重投与去重。
            if (e.status >= 500) {
                recover(session);
                log.warn("IoTDA AMQP 消息暂存失败，等待重投: {}", e.code);
                return;
            }
            log.warn("IoTDA AMQP 消息被拒绝并丢弃: {}", e.code);
            try { message.acknowledge(); } catch (JMSException ignored) {}
        } catch (Exception e) {
            recover(session);
            log.warn("IoTDA AMQP 消息处理失败，等待重投: {}", e.getClass().getSimpleName());
        }
    }

    private void recover(Session session) {
        // CLIENT_ACKNOWLEDGE 会累计确认，先恢复当前会话，避免后续消息将失败的投递一起确认。
        try { session.recover(); }
        catch (JMSException e) { log.warn("IoTDA 会话恢复失败: {}", e.getClass().getSimpleName()); }
    }

    @Override
    public void destroy() {
        stopping.set(true);
        retry.shutdownNow();
        Connection old = connection;
        connection = null;
        if (old != null) {
            try {
                old.close();
                log.info("IoTDA AMQP 连接已关闭");
            } catch (JMSException e) {
                log.warn("IoTDA AMQP 关闭异常: {}", e.getClass().getSimpleName());
            }
        }
        if (!"DISABLED".equals(state)) state = "STOPPED";
    }
}
