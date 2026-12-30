package com.petnest.admin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class OwnerPetsTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @MockitoBean SessionTokens sessions;

    @Test void ownerIsolationAndOptimisticUpdate() throws Exception {
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values ('pet-owner-a','x','A','OWNER'),('pet-owner-b','x','B','OWNER'),('pet-staff','x','S','STAFF')");
        jdbc.update("insert into pn_owner (account_id,auth_source,external_subject) select id,'DEMO',username from pn_account where username in ('pet-owner-a','pet-owner-b')");
        jdbc.update("insert into pn_pet (owner_id,name,species,created_by,updated_by) select o.id,'旺财','DOG',a.id,a.id from pn_owner o join pn_account a on a.id=o.account_id where a.username='pet-owner-a'");
        long id = jdbc.queryForObject("select id from pn_pet where name='旺财'", Long.class);
        when(sessions.resolve("a")).thenReturn("pet-owner-a");
        when(sessions.resolve("b")).thenReturn("pet-owner-b");
        when(sessions.resolve("staff")).thenReturn("pet-staff");
        String url = "/api/v1/owner/pets/" + id;
        String body = "{\"name\":\"旺财\",\"species\":\"DOG\",\"version\":0}";
        mvc.perform(get("/api/v1/owner/pets").header("Authorization", "Bearer b")).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get(url).header("Authorization", "Bearer b")).andExpect(status().isNotFound());
        mvc.perform(patch(url).header("Authorization", "Bearer b").contentType("application/json").content(body)).andExpect(status().isNotFound());
        mvc.perform(get(url).header("Authorization", "Bearer staff")).andExpect(status().isForbidden());
        mvc.perform(patch(url).header("Authorization", "Bearer a").contentType("application/json").content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        mvc.perform(patch(url).header("Authorization", "Bearer a").contentType("application/json").content(body)).andExpect(status().isConflict()).andExpect(jsonPath("$.current.version").value(1));
        mvc.perform(patch(url).header("Authorization", "Bearer a").contentType("application/json").content("{\"name\":\" \",\"species\":\"DOG\",\"version\":1}")).andExpect(status().isUnprocessableEntity());
    }
    @Test @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void creationRetriesAreIdempotent() throws Exception {
        try {
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values ('create-owner','x','A','OWNER')");
        jdbc.update("insert into pn_owner (account_id,auth_source,external_subject) select id,'DEMO',username from pn_account where username='create-owner'");
        when(sessions.resolve("create")).thenReturn("create-owner");
        String body = "{\"name\":\"小白\",\"species\":\"CAT\",\"birthday\":\"2020-02-29\"}";
        for (int i=0; i<2; i++) mvc.perform(post("/api/v1/owner/pets").header("Authorization","Bearer create").header("Idempotency-Key","create-1").contentType("application/json").content(body)).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/owner/pets").header("Authorization","Bearer create").header("Idempotency-Key","create-1").contentType("application/json").content("{\"name\":\"不同\",\"species\":\"CAT\"}")).andExpect(status().isConflict());
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbc.queryForObject("select count(*) from pn_pet where name='小白'", Integer.class));
        mvc.perform(get("/api/v1/owner/pets").header("Authorization", "Bearer create"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].birthday").value("2020-02-29"));
        mvc.perform(post("/api/v1/owner/pets").header("Authorization", "Bearer create").header("Idempotency-Key", "invalid-date").contentType("application/json").content("{\"name\":\"x\",\"species\":\"CAT\",\"birthday\":\"2021-02-29\"}"))
                .andExpect(status().isUnprocessableEntity());
        } finally {
            jdbc.update("delete from pn_pet_creation where account_id in (select id from pn_account where username='create-owner')");
            jdbc.update("delete from pn_pet where owner_id in (select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username='create-owner')");
            jdbc.update("delete from pn_owner where account_id in (select id from pn_account where username='create-owner')");
            jdbc.update("delete from pn_account where username='create-owner'");
        }
    }
    @Test void paginationNameFilterAndBirthdayRespectOwner() throws Exception {
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values ('page-owner-a','x','A','OWNER'),('page-owner-b','x','B','OWNER')");
        jdbc.update("insert into pn_owner (account_id,auth_source,external_subject) select id,'DEMO',username from pn_account where username in ('page-owner-a','page-owner-b')");
        for (int i = 0; i < 22; i++) {
            jdbc.update("insert into pn_pet (owner_id,name,species,birthday,created_by,updated_by) select o.id,?,'CAT','2020-02-29',a.id,a.id from pn_owner o join pn_account a on a.id=o.account_id where a.username='page-owner-a'", i == 21 ? "后页同名" : "宠物" + i);
        }
        jdbc.update("insert into pn_pet (owner_id,name,species,created_by,updated_by) select o.id,'后页同名','CAT',a.id,a.id from pn_owner o join pn_account a on a.id=o.account_id where a.username='page-owner-b'");
        when(sessions.resolve("page-a")).thenReturn("page-owner-a");
        when(sessions.resolve("page-b")).thenReturn("page-owner-b");
        mvc.perform(get("/api/v1/owner/pets").param("page", "2").param("size", "20").header("Authorization", "Bearer page-a"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(22)).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[1].birthday").value("2020-02-29"));
        mvc.perform(get("/api/v1/owner/pets").param("name", "后页同名").param("size", "1").header("Authorization", "Bearer page-a"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].name").value("后页同名"));
        mvc.perform(get("/api/v1/owner/pets").param("name", "宠物0").header("Authorization", "Bearer page-b"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/owner/pets").param("size", "51").header("Authorization", "Bearer page-a")).andExpect(status().isUnprocessableEntity());
        long id = jdbc.queryForObject("select p.id from pn_pet p join pn_owner o on o.id=p.owner_id join pn_account a on a.id=o.account_id where a.username='page-owner-a' and p.name='后页同名'", Long.class);
        mvc.perform(patch("/api/v1/owner/pets/" + id).header("Authorization", "Bearer page-b").contentType("application/json").content("{\"name\":\"后页同名\",\"species\":\"CAT\",\"birthday\":\"2022-01-02\",\"version\":0}")).andExpect(status().isNotFound());
        mvc.perform(patch("/api/v1/owner/pets/" + id).header("Authorization", "Bearer page-a").contentType("application/json").content("{\"name\":\"后页同名\",\"species\":\"CAT\",\"birthday\":\"2022-01-02\",\"version\":0}")).andExpect(status().isOk()).andExpect(jsonPath("$.birthday").value("2022-01-02"));
    }
}
