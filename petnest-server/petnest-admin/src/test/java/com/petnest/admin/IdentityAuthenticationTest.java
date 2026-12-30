package com.petnest.admin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class IdentityAuthenticationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired MockMvc mvc;
    @MockitoBean SessionTokens sessions;
    @BeforeEach void setup() {
        when(sessions.resolve("fixture-token")).thenReturn("auth-fixture");
        when(sessions.issue("auth-fixture")).thenReturn("fixture-token");
        jdbc.update("delete from pn_account where username = ?", "auth-fixture");
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values (?,?,?,?)", "auth-fixture", encoder.encode("fixture-only"), "测试员工", "STAFF");
    }
    @Test void menuRequiresStaffAndPermission() throws Exception {
        mvc.perform(get("/api/v1/staff/menu").header("Authorization", "Bearer fixture-token")).andExpect(status().isForbidden());
        jdbc.update("insert into pn_role (code,name) values (?,?)", "role-fixture", "测试角色");
        jdbc.update("insert into pn_permission (code,name) values (?,?)", "staff:dashboard:view", "工作台");
        jdbc.update("insert into pn_account_role (account_id,role_id) select a.id,r.id from pn_account a,pn_role r where a.username=? and r.code=?", "auth-fixture", "role-fixture");
        jdbc.update("insert into pn_role_permission (role_id,permission_id) select r.id,p.id from pn_role r,pn_permission p where r.code=? and p.code=?", "role-fixture", "staff:dashboard:view");
        mvc.perform(get("/api/v1/staff/menu").header("Authorization", "Bearer fixture-token")).andExpect(status().isOk()).andExpect(jsonPath("$[0].code").value("dashboard"));
        mvc.perform(get("/api/v1/staff/routers").header("Authorization", "Bearer fixture-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].children[0].meta.petnestSection").value("workspace"))
                .andExpect(jsonPath("$[0].children[1]").doesNotExist());
        jdbc.update("insert into pn_permission (code,name) values (?,?)", "staff:order:manage", "订单管理");
        jdbc.update("insert into pn_role_permission (role_id,permission_id) select r.id,p.id from pn_role r,pn_permission p where r.code=? and p.code=?", "role-fixture", "staff:order:manage");
        mvc.perform(get("/api/v1/staff/routers").header("Authorization", "Bearer fixture-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].children[1].meta.petnestSection").value("booking"));
        jdbc.update("update pn_account set account_type=? where username=?", "OWNER", "auth-fixture");
        mvc.perform(get("/api/v1/staff/menu").header("Authorization", "Bearer fixture-token")).andExpect(status().isForbidden());
        jdbc.update("delete from pn_account_role where account_id in (select id from pn_account where username=?)", "auth-fixture");
        jdbc.update("delete from pn_role_permission where role_id in (select id from pn_role where code=?)", "role-fixture");
        jdbc.update("delete from pn_permission where code=?", "staff:dashboard:view");
        jdbc.update("delete from pn_permission where code=?", "staff:order:manage");
        jdbc.update("delete from pn_role where code=?", "role-fixture");
    }
    @Test void rejectsBadPassword() throws Exception {
        mvc.perform(post("/api/v1/auth/staff/login").contentType("application/json")
                .content("""
                        {"username":"auth-fixture","password":"wrong"}
                        """)).andExpect(status().isUnauthorized());
    }
    @Test void issuesAndRevokesSession() throws Exception {
        mvc.perform(post("/api/v1/auth/staff/login").contentType("application/json")
                .content("""
                        {"username":"auth-fixture","password":"fixture-only"}
                        """)).andExpect(status().isOk()).andExpect(jsonPath("$.token").value("fixture-token"));
        mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer fixture-token"))
                .andExpect(status().isNoContent());
        verify(sessions).revoke("fixture-token");
    }
    @Test void acceptsValidCredentials() throws Exception {
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer fixture-token")).andExpect(status().isOk()).andExpect(jsonPath("$.username").value("auth-fixture"));
    }
}


