package com.petnest.admin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class StaffPetsTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @MockitoBean SessionTokens sessions;

    @Test void staffPermissionAndCrossClientVersionConflict() throws Exception {
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values ('pets-staff','x','S','STAFF'),('pets-other-staff','x','T','STAFF'),('pets-owner','x','O','OWNER')");
        jdbc.update("insert into pn_owner (account_id,auth_source,external_subject) select id,'DEMO',username from pn_account where username='pets-owner'");
        jdbc.update("insert into pn_role (code,name) values ('pets-role','Pets')");
        jdbc.update("insert into pn_permission (code,name) values ('staff:pet:manage','Pets')");
        jdbc.update("insert into pn_role_permission (role_id,permission_id) select r.id,p.id from pn_role r,pn_permission p where r.code='pets-role' and p.code='staff:pet:manage'");
        jdbc.update("insert into pn_account_role (account_id,role_id) select a.id,r.id from pn_account a,pn_role r where a.username='pets-staff' and r.code='pets-role'");
        jdbc.update("insert into pn_pet (owner_id,name,species,created_by,updated_by) select o.id,'小花','CAT',a.id,a.id from pn_owner o join pn_account a on a.id=o.account_id where a.username='pets-owner'");
        long pet = jdbc.queryForObject("select id from pn_pet where name='小花'", Long.class);
        long owner = jdbc.queryForObject("select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username='pets-owner'", Long.class);
        when(sessions.resolve("s")).thenReturn("pets-staff");
        when(sessions.resolve("t")).thenReturn("pets-other-staff");
        when(sessions.resolve("o")).thenReturn("pets-owner");
        mvc.perform(get("/api/v1/staff/pets").param("ownerId", Long.toString(owner)).header("Authorization", "Bearer s")).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(Long.toString(pet)));
        mvc.perform(get("/api/v1/staff/pets").param("ownerId", Long.toString(owner)).header("Authorization", "Bearer t")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/staff/pets/" + pet).header("Authorization", "Bearer o")).andExpect(status().isForbidden());
        String body = "{\"name\":\"小花\",\"species\":\"CAT\",\"version\":0}";
        mvc.perform(patch("/api/v1/owner/pets/" + pet).header("Authorization", "Bearer o").contentType("application/json").content(body)).andExpect(status().isOk());
        mvc.perform(patch("/api/v1/staff/pets/" + pet).header("Authorization", "Bearer s").contentType("application/json").content(body)).andExpect(status().isConflict()).andExpect(jsonPath("$.current.version").value(1));
    }
}
