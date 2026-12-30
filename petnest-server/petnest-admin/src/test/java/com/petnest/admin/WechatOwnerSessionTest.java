package com.petnest.admin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("prod")
@Transactional
class WechatOwnerSessionTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean WechatIdentityProvider provider;
    @MockitoBean SessionTokens sessions;

    @Test void requiresCodesAndOnlyIssuesForRegisteredEnabledOwner() throws Exception {
        mvc.perform(post("/api/v1/auth/owner/wechat").contentType("application/json").content("{}"))
                .andExpect(status().isUnprocessableEntity());
        when(provider.exchange("code", "phone-code")).thenReturn(new WechatIdentityProvider.Identity("wx-subject", "13800000000"));
        String body = "{\"code\":\"code\",\"phoneCode\":\"phone-code\"}";
        mvc.perform(post("/api/v1/auth/owner/wechat").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values ('wx-test','x','主人','OWNER')");
        jdbc.update("insert into pn_owner (account_id,auth_source,external_subject,phone) select id,'WECHAT','wx-subject','13800000000' from pn_account where username='wx-test'");
        when(sessions.issue("wx-test")).thenReturn("test-token");
        mvc.perform(post("/api/v1/auth/owner/wechat").contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.token").value("test-token"))
                .andExpect(jsonPath("$.expiresIn").value(SessionTokens.LIFETIME.toSeconds()));
        jdbc.update("update pn_account set enabled=false where username='wx-test'");
        mvc.perform(post("/api/v1/auth/owner/wechat").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        when(provider.exchange("code", "phone-code")).thenThrow(new WechatUnavailableException());
        mvc.perform(post("/api/v1/auth/owner/wechat").contentType("application/json").content(body)).andExpect(status().isServiceUnavailable());
    }

    @Test void firstLoginBindsOpenidAndAuthSourceForRegisteredOwnerWithMatchingPhone() throws Exception {
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values ('wx-local','x','本地主人','OWNER')");
        jdbc.update("insert into pn_owner (account_id,auth_source,external_subject,phone) select id,'LOCAL','','13900000000' from pn_account where username='wx-local'");
        when(provider.exchange("local-code", "local-phone")).thenReturn(new WechatIdentityProvider.Identity("openid-local", "13900000000"));
        when(sessions.issue("wx-local")).thenReturn("local-token");
        String body = "{\"code\":\"local-code\",\"phoneCode\":\"local-phone\"}";
        mvc.perform(post("/api/v1/auth/owner/wechat").contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.token").value("local-token"));
        var row = jdbc.queryForMap("select external_subject,auth_source from pn_owner where phone='13900000000'");
        assertEquals("openid-local", row.get("external_subject"));
        assertEquals("WECHAT", row.get("auth_source"));
        // 再次登录同一 openid 保持绑定，仍可签发 token。
        mvc.perform(post("/api/v1/auth/owner/wechat").contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.token").value("local-token"));
    }

    @Test void rejectsMismatchedOpenidWithoutOverwritingExistingBinding() throws Exception {
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values ('wx-bound','x','已绑定主人','OWNER')");
        jdbc.update("insert into pn_owner (account_id,auth_source,external_subject,phone) select id,'WECHAT','openid-original','13700000000' from pn_account where username='wx-bound'");
        when(provider.exchange("other-code", "other-phone")).thenReturn(new WechatIdentityProvider.Identity("openid-other", "13700000000"));
        String body = "{\"code\":\"other-code\",\"phoneCode\":\"other-phone\"}";
        mvc.perform(post("/api/v1/auth/owner/wechat").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        var row = jdbc.queryForMap("select external_subject,auth_source from pn_owner where phone='13700000000'");
        assertEquals("openid-original", row.get("external_subject"));
        assertEquals("WECHAT", row.get("auth_source"));
        verify(sessions, never()).issue("wx-bound");
    }
}
