package com.petnest.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 微信订阅消息渠道：未启用或未绑定 openid 时跳过；启用后网络/接口失败会进入重试队列。 */
@Component
public class WeixinSubscribeSender implements NotificationExternalSender {
    private final JdbcTemplate db;
    private final Environment env;
    private final ObjectMapper json;
    private final Clock clock;
    private volatile String cachedToken;
    private volatile long cachedTokenExpiresAt;

    public WeixinSubscribeSender(JdbcTemplate db, Environment env, ObjectMapper json, Clock clock) {
        this.db = db; this.env = env; this.json = json; this.clock = clock;
    }

    @Override
    public String channel() { return "WEIXIN"; }

    @Override
    public SendResult send(String recipientType, long recipientId, Map<String, Object> payload) {
        if (!Boolean.parseBoolean(env.getProperty("petnest.notification.weixin.enabled", "false"))) {
            return SendResult.skipped("CHANNEL_DISABLED");
        }
        String appId = text(env.getProperty("petnest.notification.weixin.app-id"));
        String secret = text(env.getProperty("petnest.notification.weixin.app-secret"));
        String templateId = text(env.getProperty("petnest.notification.weixin.template-id"));
        if (appId == null || secret == null || templateId == null) return SendResult.skipped("CHANNEL_NOT_CONFIGURED");
        if (!"OWNER".equals(recipientType)) return SendResult.skipped("UNSUPPORTED_RECIPIENT");
        String openid = null;
        var rows = db.queryForList("select external_subject from pn_owner where id=? and active=true", recipientId);
        if (!rows.isEmpty() && rows.get(0).get("external_subject") != null) openid = text(rows.get(0).get("external_subject").toString());
        if (openid == null) return SendResult.skipped("NO_RECIPIENT_BINDING");
        String baseUrl = text(env.getProperty("petnest.notification.weixin.base-url"));
        if (baseUrl == null) baseUrl = "https://api.weixin.qq.com";
        if (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        int timeoutMs = env.getProperty("petnest.notification.weixin.timeout-ms", Integer.class, 3000);
        timeoutMs = Math.max(500, Math.min(timeoutMs, 10000));
        try {
            String token = accessToken(baseUrl, appId, secret, timeoutMs);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("thing1", Map.of("value", trim(String.valueOf(payload.getOrDefault("title", "宠栖智联")), 20)));
            data.put("thing2", Map.of("value", trim(String.valueOf(payload.getOrDefault("body", "您有一条新通知")), 20)));
            String state = text(env.getProperty("petnest.notification.weixin.state"));
            if (state == null) state = "developer";
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("touser", openid);
            body.put("template_id", templateId);
            body.put("page", "pages/home/home");
            body.put("miniprogram_state", state);
            body.put("lang", "zh_CN");
            body.put("data", data);
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/cgi-bin/message/subscribe/send?access_token="
                            + URLEncoder.encode(token, StandardCharsets.UTF_8)))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode root = json.readTree(response.body());
            int errcode = root.path("errcode").asInt(-1);
            if (response.statusCode() == 200 && errcode == 0) return SendResult.sent();
            return SendResult.failed("WECHAT_" + errcode + ":" + root.path("errmsg").asText(""));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return SendResult.failed("WECHAT_INTERRUPTED");
        } catch (Exception e) {
            return SendResult.failed("WECHAT_ERROR:" + e.getClass().getSimpleName());
        }
    }

    private String accessToken(String baseUrl, String appId, String secret, int timeoutMs) throws Exception {
        long nowSeconds = clock.instant().getEpochSecond();
        if (cachedToken != null && nowSeconds < cachedTokenExpiresAt - 60) return cachedToken;
        String url = baseUrl + "/cgi-bin/token?grant_type=client_credential&appid="
                + URLEncoder.encode(appId, StandardCharsets.UTF_8) + "&secret=" + URLEncoder.encode(secret, StandardCharsets.UTF_8);
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMs)).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(timeoutMs)).GET().build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonNode root = json.readTree(response.body());
        String token = root.path("access_token").asText(null);
        if (response.statusCode() != 200 || token == null || token.isBlank()) {
            throw new IllegalStateException("token_" + root.path("errcode").asInt(-1));
        }
        cachedToken = token;
        cachedTokenExpiresAt = nowSeconds + Math.max(120, root.path("expires_in").asLong(7200));
        return token;
    }

    private static String text(String value) {
        if (value == null) return null;
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String trim(String value, int max) {
        if (value == null) return "";
        String text = value.strip();
        return text.length() <= max ? text : text.substring(0, max);
    }
}
