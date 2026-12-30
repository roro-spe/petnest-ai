package com.petnest.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

/** 订阅消息渠道：落地页指向首页、版本状态可配置且默认 developer。 */
@SpringBootTest
@Transactional
class WeixinSubscribeSenderTest {
    @Autowired JdbcTemplate db;

    @Test
    void sendUsesHomePageAndConfigurableState() throws Exception {
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','订阅主人','OWNER')", "p1-sub-" + tag);
        long account = db.queryForObject("select id from pn_account where username=?", Long.class, "p1-sub-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'WECHAT',?)", account, "openid-" + tag);
        long owner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, account);

        var lastBody = new AtomicReference<String>();
        var lastPath = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/cgi-bin/token", exchange -> respond(exchange, "{\"access_token\":\"tok\",\"expires_in\":7200}"));
        server.createContext("/cgi-bin/message/subscribe/send", exchange -> {
            lastPath.set(exchange.getRequestURI().toString());
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, "{\"errcode\":0,\"errmsg\":\"ok\"}");
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var json = new ObjectMapper();
            var clock = Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC);
            var env = new MockEnvironment()
                    .withProperty("petnest.notification.weixin.enabled", "true")
                    .withProperty("petnest.notification.weixin.app-id", "wx0000000000000000")
                    .withProperty("petnest.notification.weixin.app-secret", "test-secret")
                    .withProperty("petnest.notification.weixin.template-id", "tpl-1")
                    .withProperty("petnest.notification.weixin.base-url", base)
                    .withProperty("petnest.notification.weixin.state", "trial");
            var payload = Map.<String, Object>of("title", "环境告警", "body", "温度超过阈值");
            var result = new WeixinSubscribeSender(db, env, json, clock).send("OWNER", owner, payload);
            assertEquals("SENT", result.status());
            assertTrue(lastPath.get().contains("access_token=tok"));
            var sent = json.readTree(lastBody.get());
            assertEquals("openid-" + tag, sent.path("touser").asText());
            assertEquals("tpl-1", sent.path("template_id").asText());
            assertEquals("pages/home/home", sent.path("page").asText());
            assertEquals("trial", sent.path("miniprogram_state").asText());
            assertEquals("环境告警", sent.path("data").path("thing1").path("value").asText());
            assertEquals("温度超过阈值", sent.path("data").path("thing2").path("value").asText());

            // 未配置 state 时默认 developer。
            var defaultEnv = new MockEnvironment()
                    .withProperty("petnest.notification.weixin.enabled", "true")
                    .withProperty("petnest.notification.weixin.app-id", "wx0000000000000000")
                    .withProperty("petnest.notification.weixin.app-secret", "test-secret")
                    .withProperty("petnest.notification.weixin.template-id", "tpl-1")
                    .withProperty("petnest.notification.weixin.base-url", base);
            var defaultResult = new WeixinSubscribeSender(db, defaultEnv, json, clock).send("OWNER", owner, payload);
            assertEquals("SENT", defaultResult.status());
            assertEquals("developer", json.readTree(lastBody.get()).path("miniprogram_state").asText());
        } finally {
            server.stop(0);
        }
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
