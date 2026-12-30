package com.petnest.admin;

import java.util.*;
import java.time.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.Authentication;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@Import(ChatServiceTest.TimeConfig.class)
class ChatServiceTest {
    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary Clock fixtureClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
    }
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired BookingService booking;
    @Autowired Clock clock;
    @Autowired ObjectMapper json;
    StayServiceTest f;
    CareService care;
    SessionTokens tokens;
    MockHttpServletRequest req;
    Authentication auth;

    @BeforeEach
    void setup() {
        f = new StayServiceTest();
        f.db = db; f.tx = tx; f.booking = booking;
        f.setup();
        care = new CareService(db, tx, booking, Clock.systemUTC());
        tokens = mock(SessionTokens.class);
        when(tokens.fingerprint(anyString())).thenAnswer(a -> booking.hash(a.getArgument(0)));
        req = new MockHttpServletRequest();
        req.setRequestURI("/api/v1/owner/chat/messages");
        auth = authentication(db.queryForObject("select username from pn_account where id=?", String.class, f.actor));
    }

    Authentication authentication(String username) {
        return UsernamePasswordAuthenticationToken.authenticated(username, null, List.of(new SimpleGrantedAuthority("ACCOUNT_OWNER")));
    }

    ChatService.Message message(String session, String text, String pet, String order) {
        return new ChatService.Message(session, text, pet, null, null, null, order, null);
    }

    ChatService demoService(MockEnvironment env) {
        var config = new AiProviders(env, json);
        var jobs = new AiWorkflow(care, config, json);
        return new ChatService(care, jobs, config, new KnowledgeService(care, mock(KnowledgeVectors.class), config),
                new BookingController(db, booking, f.stays, clock), new CareController(care, db, env, jobs), json, tokens);
    }

    ChatService selfBuiltService(AiProviders config, KnowledgeService knowledge) {
        var env = new MockEnvironment();
        env.setActiveProfiles("prod");
        var jobs = new AiWorkflow(care, mock(AiProvider.class), json);
        return new ChatService(care, jobs, config, knowledge, new BookingController(db, booking, f.stays, clock),
                new CareController(care, db, env, jobs), json, tokens);
    }

    AiProviders selfBuiltConfig() {
        AiProviders config = mock(AiProviders.class);
        when(config.demo()).thenReturn(false);
        when(config.vectorKnowledge()).thenReturn(false);
        when(config.knowledgeMode()).thenReturn("LOCAL_KEYWORD");
        return config;
    }

    @Test
    void multiTurnFreshInventoryOwnershipAndLoginIsolation() {
        var env = new MockEnvironment();
        env.setActiveProfiles("demo");
        var chat = demoService(env);
        var first = chat.send(auth, req, "login-a", "first", message(null, "我想问大型犬房", String.valueOf(f.pet), null));
        String session = first.get("conversationId").toString();
        String dates = f.day.plusDays(20) + " 至 " + f.day.plusDays(22);
        var second = chat.send(auth, req, "login-a", "second", message(session, dates, null, null));
        assertTrue(json.valueToTree(second).path("answer").path("result").isArray());
        assertTrue(json.valueToTree(second).path("answer").path("result").size() > 0);
        long order = booking.create(f.actor, f.owner, f.pet, f.slot, f.day.plusDays(20), f.day.plusDays(22), "book-chat");
        var fresh = chat.send(auth, req, "login-a", "third", message(session, "还有房吗", null, null));
        assertEquals(0, json.valueToTree(fresh).path("answer").path("result").size());
        assertEquals(fresh, chat.send(auth, req, "login-a", "third", message(session, "还有房吗", null, null)));
        f.fails("NOT_FOUND", () -> chat.history(auth, booking.hash("new-login"), session));
        var other = new StayServiceTest();
        other.db = db; other.tx = tx; other.booking = booking;
        other.setup();
        var otherAuth = authentication(db.queryForObject("select username from pn_account where id=?", String.class, other.actor));
        f.fails("NOT_FOUND", () -> chat.history(otherAuth, booking.hash("login-a"), session));
        f.fails("NOT_FOUND", () -> chat.tool(otherAuth, req, "readMyOrder", Map.of("orderId", String.valueOf(order), "ownerId", String.valueOf(f.owner))));
        f.fails("UNKNOWN_TOOL", () -> chat.tool(auth, req, "cancelOrder", Map.of("orderId", String.valueOf(order))));
        assertEquals("RESERVED", f.state(order));
    }

    @Test
    void selfBuiltPolicyAnswerUsesBackendCitationsAndConversationHistory() {
        AiProviders config = selfBuiltConfig();
        when(config.generate(eq("CHAT"), any())).thenReturn(json.valueToTree(Map.of("answer", "可在“我的订单”中取消尚未入住的预订。")));
        var knowledge = new KnowledgeService(care, mock(KnowledgeVectors.class), config);
        var chat = selfBuiltService(config, knowledge);

        var first = chat.send(auth, req, "login", "self-policy-1", message(null, "如何退订？", null, null));
        assertEquals("SPRING_AI", first.get("source"));
        assertEquals("可在“我的订单”中取消尚未入住的预订。", json.valueToTree(first).path("answer").path("text").asText());
        assertTrue(json.valueToTree(first).path("citations").size() > 0);
        String session = first.get("conversationId").toString();

        var second = chat.send(auth, req, "login", "self-policy-2", message(session, "那接送时间呢？", null, null));
        assertEquals("SPRING_AI", second.get("source"));
        assertTrue(json.valueToTree(second).path("citations").toString().contains("pickup"));

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(config, times(2)).generate(eq("CHAT"), captor.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> firstInput = (Map<String, Object>) captor.getAllValues().get(0);
        @SuppressWarnings("unchecked")
        Map<String, Object> secondInput = (Map<String, Object>) captor.getAllValues().get(1);
        assertTrue(firstInput.get("citations").toString().contains("cancellation"));
        assertTrue(((List<?>) firstInput.get("history")).isEmpty());
        assertTrue(secondInput.get("citations").toString().contains("pickup"));
        assertTrue(((List<?>) secondInput.get("history")).size() == 1);
        assertTrue(secondInput.get("history").toString().contains("如何退订"));
        assertFalse(first.toString().contains("DIFY"));
        assertFalse(second.toString().contains("DIFY"));
    }

    @Test
    void selfBuiltNoEvidenceAndProviderFailureRetry() {
        AiProviders config = selfBuiltConfig();
        when(config.generate(eq("CHAT"), any()))
                .thenThrow(CareService.fail(503, "PROVIDER_UNAVAILABLE"))
                .thenReturn(json.valueToTree(Map.of("answer", "自建客服恢复后的回答")));
        var knowledge = new KnowledgeService(care, mock(KnowledgeVectors.class), config);
        var chat = selfBuiltService(config, knowledge);

        var noEvidence = chat.send(auth, req, "login", "self-nodata", message(null, "火星天气预报", null, null));
        assertEquals("NO_EVIDENCE", noEvidence.get("source"));
        assertEquals(0, json.valueToTree(noEvidence).path("citations").size());
        verify(config, never()).generate(eq("CHAT"), any());

        var body = message(null, "如何退订？", null, null);
        var error = assertThrows(BookingService.Failure.class, () -> chat.send(auth, req, "login", "self-retry", body));
        assertEquals("PROVIDER_UNAVAILABLE", error.code);
        assertEquals(0, db.queryForObject("select count(*) from pn_chat_message where request_key='self-retry'", Integer.class));
        assertEquals("FAILED", db.queryForObject("select state from pn_ai_job where actor_id=? and operation='CHAT' and request_key='self-retry'", String.class, f.actor));

        var retry = chat.send(auth, req, "login", "self-retry", body);
        assertEquals("SPRING_AI", retry.get("source"));
        assertEquals("自建客服恢复后的回答", json.valueToTree(retry).path("answer").path("text").asText());
        assertEquals(1, db.queryForObject("select count(*) from pn_chat_message where request_key='self-retry'", Integer.class));
        assertEquals("SUCCEEDED", db.queryForObject("select state from pn_ai_job where actor_id=? and operation='CHAT' and request_key='self-retry'", String.class, f.actor));
    }

    @Test
    void structuredAnswersStayBackendAndDoNotCallModel() {
        AiProviders config = selfBuiltConfig();
        var knowledge = new KnowledgeService(care, mock(KnowledgeVectors.class), config);
        var chat = selfBuiltService(config, knowledge);
        long order = f.book(f.day, f.day.plusDays(2));
        var result = chat.send(auth, req, "login", "self-order", new ChatService.Message(null, "我的订单", null, null, null, "readMyOrder", String.valueOf(order), null));
        assertEquals("BACKEND", result.get("source"));
        assertEquals("已查询本人数据，请查看结果。", json.valueToTree(result).path("answer").path("text").asText());
        assertFalse(json.valueToTree(result).path("answer").path("result").path("orderNo").asText().isBlank());
        verify(config, never()).generate(anyString(), any());
    }
}
