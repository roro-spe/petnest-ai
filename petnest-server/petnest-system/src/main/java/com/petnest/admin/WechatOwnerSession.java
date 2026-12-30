package com.petnest.admin;

import java.util.Map;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** Provider implementations exchange both single-use codes on the server and must never log them. */
interface WechatIdentityProvider {
    record Identity(String subject, String phone) {}
    Identity exchange(String code, String phoneCode) throws WechatUnavailableException;
}
class WechatUnavailableException extends RuntimeException {}

@Configuration
class WechatProviderConfiguration {
    @Bean @ConditionalOnMissingBean(WechatIdentityProvider.class)
    WechatIdentityProvider wechatProvider(@Value("${WX_APP_ID:}") String appId,
            @Value("${WX_APP_SECRET:}") String secret, ObjectMapper json) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        return (code, phoneCode) -> {
            if (appId.isBlank() || secret.isBlank()) throw new WechatUnavailableException();
            try {
                String credentials = "appid=" + enc(appId) + "&secret=" + enc(secret);
                JsonNode session = read(client, json, HttpRequest.newBuilder(URI.create(
                        "https://api.weixin.qq.com/sns/jscode2session?" + credentials + "&js_code=" + enc(code) + "&grant_type=authorization_code"))
                        .timeout(Duration.ofSeconds(8)).GET().build());
                if (!session.hasNonNull("openid")) throw new WechatUnavailableException();
                JsonNode access = read(client, json, HttpRequest.newBuilder(URI.create(
                        "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&" + credentials))
                        .timeout(Duration.ofSeconds(8)).GET().build());
                if (!access.hasNonNull("access_token")) throw new WechatUnavailableException();
                JsonNode phone = read(client, json, HttpRequest.newBuilder(URI.create(
                        "https://api.weixin.qq.com/wxa/business/getuserphonenumber?access_token=" + enc(access.path("access_token").asText())))
                        .timeout(Duration.ofSeconds(8)).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("code", phoneCode)))).build());
                String number = phone.path("phone_info").path("phoneNumber").asText("");
                if (number.isBlank()) throw new WechatUnavailableException();
                return new WechatIdentityProvider.Identity(session.path("openid").asText(), number);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); throw new WechatUnavailableException();
            } catch (java.io.IOException | IllegalArgumentException e) { throw new WechatUnavailableException(); }
        };
    }
    private static String enc(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static JsonNode read(HttpClient client, ObjectMapper json, HttpRequest request)
            throws java.io.IOException, InterruptedException {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new WechatUnavailableException();
        return json.readTree(response.body());
    }
}

@RestController
@Profile("prod & !demo")
class WechatOwnerSession {
    private final WechatIdentityProvider provider;
    private final JdbcTemplate jdbc;
    private final SessionTokens sessions;
    WechatOwnerSession(WechatIdentityProvider provider, JdbcTemplate jdbc, SessionTokens sessions) {
        this.provider = provider; this.jdbc = jdbc; this.sessions = sessions;
    }
    record Request(String code, String phoneCode) {}
    private record OwnerBinding(long id, String username, String externalSubject, String authSource) {}
    @PostMapping("/api/v1/auth/owner/wechat")
    ResponseEntity<?> login(@RequestBody Request request) {
        if (request.code() == null || request.code().isBlank() || request.code().length() > 256 ||
                request.phoneCode() == null || request.phoneCode().isBlank() || request.phoneCode().length() > 256)
            return ResponseEntity.unprocessableEntity().build();
        try {
            var identity = provider.exchange(request.code(), request.phoneCode());
            if (identity == null || identity.subject() == null || identity.subject().isBlank() ||
                    identity.phone() == null || identity.phone().isBlank()) return ResponseEntity.status(401).build();
            // 手机号已由微信 getuserphonenumber 验证：按手机号定位唯一启用主人，再把本次 openid 绑定到 external_subject。
            var owners = jdbc.query("""
                SELECT o.id, a.username, o.external_subject, o.auth_source
                FROM pn_owner o JOIN pn_account a ON a.id=o.account_id
                WHERE o.phone=? AND o.active=TRUE AND a.enabled=TRUE AND a.account_type='OWNER'
                """, (r, i) -> new OwnerBinding(r.getLong("id"), r.getString("username"),
                        r.getString("external_subject"), r.getString("auth_source")), identity.phone());
            if (owners.size() != 1) return ResponseEntity.status(401).build();
            var owner = owners.get(0);
            long ownerId = owner.id();
            String username = owner.username();
            String existingSubject = owner.externalSubject();
            boolean sameSubject = identity.subject().equals(existingSubject);
            boolean boundToWechat = "WECHAT".equals(owner.authSource());
            // 已有非空绑定且不是本次 openid：拒绝，防止被另一微信顶绑。
            if (!sameSubject && existingSubject != null && !existingSubject.isBlank()) return ResponseEntity.status(401).build();
            if (!sameSubject || !boundToWechat) {
                // 同一 openid 已绑定其他 WECHAT 主人时拒绝，避免唯一键冲突且语义上属于顶绑。
                Long clash = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM pn_owner WHERE auth_source='WECHAT' AND external_subject=? AND id<>?
                    """, Long.class, identity.subject(), ownerId);
                if (clash != null && clash > 0) return ResponseEntity.status(401).build();
                jdbc.update("UPDATE pn_owner SET external_subject=?, auth_source='WECHAT' WHERE id=?",
                        identity.subject(), ownerId);
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                    "token", sessions.issue(username), "expiresIn", SessionTokens.LIFETIME.toSeconds()));
        } catch (WechatUnavailableException | org.springframework.dao.DataAccessException e) {
            return ResponseEntity.status(503).build();
        }
    }
}
