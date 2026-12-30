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

@SpringBootTest @AutoConfigureMockMvc @Transactional
class InventoryControllerTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @MockitoBean SessionTokens sessions;
    @Test void permissionHierarchyConstraintsAndSlotState() throws Exception {
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values ('inventory-admin','x','A','STAFF'),('inventory-denied','x','B','STAFF')");
        jdbc.update("insert into pn_role (code,name) values ('inventory-test-role','Inventory')");
        jdbc.update("insert into pn_permission (code,name) values ('staff:inventory:manage','Inventory')");
        jdbc.update("insert into pn_role_permission (role_id,permission_id) select r.id,p.id from pn_role r,pn_permission p where r.code='inventory-test-role' and p.code='staff:inventory:manage'");
        jdbc.update("insert into pn_account_role (account_id,role_id) select a.id,r.id from pn_account a,pn_role r where a.username='inventory-admin' and r.code='inventory-test-role'");
        when(sessions.resolve("inventory-ok")).thenReturn("inventory-admin");
        when(sessions.resolve("inventory-no")).thenReturn("inventory-denied");
        String base="/api/v1/staff/inventory/";
        String type="{\"code\":\"T01\",\"name\":\"Type\",\"active\":true,\"species\":[\"DOG\"]}";
        mvc.perform(get(base+"room-types").header("Authorization","Bearer inventory-no")).andExpect(status().isForbidden());
        mvc.perform(post(base+"room-types").header("Authorization","Bearer inventory-ok").contentType("application/json").content(type)).andExpect(status().isCreated());
        mvc.perform(post(base+"room-types").header("Authorization","Bearer inventory-ok").contentType("application/json").content(type)).andExpect(status().isConflict());
        long typeId=jdbc.queryForObject("select id from pn_room_type where code='T01'",Long.class);
        mvc.perform(post(base+"rooms").header("Authorization","Bearer inventory-ok").contentType("application/json").content("{\"code\":\"R01\",\"name\":\"Room\",\"active\":true,\"roomTypeId\":"+typeId+"}")).andExpect(status().isCreated());
        mvc.perform(post(base+"rooms").header("Authorization","Bearer inventory-ok").contentType("application/json").content("{\"code\":\"BAD\",\"name\":\"Room\",\"active\":true,\"roomTypeId\":999999}")).andExpect(status().isConflict());
        long roomId=jdbc.queryForObject("select id from pn_room where code='R01'",Long.class);
        String slot="{\"code\":\"S01\",\"roomId\":"+roomId+",\"enabled\":true,\"version\":0}";
        mvc.perform(post(base+"slots").header("Authorization","Bearer inventory-ok").contentType("application/json").content(slot)).andExpect(status().isCreated());
        long slotId=jdbc.queryForObject("select id from pn_slot where code='S01'",Long.class);
        jdbc.update("insert into pn_room(code,name,active,room_type_id) values ('R02','Room 2',true,?)",typeId);
        long room2=jdbc.queryForObject("select id from pn_room where code='R02'",Long.class);
        jdbc.update("insert into pn_account(username,password_hash,display_name,account_type) values ('inventory-owner','x','O','OWNER')");
        jdbc.update("insert into pn_owner(account_id,auth_source,external_subject) select id,'DEMO','inventory-owner' from pn_account where username='inventory-owner'");
        long ownerId=jdbc.queryForObject("select id from pn_owner where external_subject='inventory-owner'",Long.class);
        long accountId=jdbc.queryForObject("select id from pn_account where username='inventory-owner'",Long.class);
        jdbc.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values (?,'Pet','DOG',?,?)",ownerId,accountId,accountId);
        long petId=jdbc.queryForObject("select id from pn_pet where owner_id=?",Long.class,ownerId);
        var night=java.time.LocalDate.now().plusDays(10);
        jdbc.update("insert into pn_order(order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id) values ('inventory-order',?,?,?,?,?,'RESERVED',?)",ownerId,petId,slotId,night,night.plusDays(1),accountId);
        long orderId=jdbc.queryForObject("select id from pn_order where order_no='inventory-order'",Long.class);
        jdbc.update("insert into pn_occupancy_night(order_id,slot_id,pet_id,night) values (?,?,?,?)",orderId,slotId,petId,night);
        mvc.perform(patch(base+"slots/"+slotId).header("Authorization","Bearer inventory-ok").contentType("application/json").content("{\"code\":\"S01\",\"roomId\":"+room2+",\"enabled\":true,\"version\":0}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FUTURE_BOOKINGS"));
        mvc.perform(patch(base+"slots/"+slotId).header("Authorization","Bearer inventory-ok").contentType("application/json").content(slot.replace("\"enabled\":true","\"enabled\":false"))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FUTURE_BOOKINGS"));
        mvc.perform(patch(base+"rooms/"+roomId).header("Authorization","Bearer inventory-ok").contentType("application/json").content("{\"code\":\"R01\",\"name\":\"Room\",\"active\":false,\"roomTypeId\":"+typeId+"}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FUTURE_BOOKINGS"));
        mvc.perform(patch(base+"room-types/"+typeId).header("Authorization","Bearer inventory-ok").contentType("application/json").content("{\"code\":\"T01\",\"name\":\"Type\",\"active\":true,\"species\":[\"CAT\"]}")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FUTURE_BOOKINGS"));
        jdbc.update("delete from pn_occupancy_night where order_id=?",orderId);
        mvc.perform(patch(base+"slots/"+slotId).header("Authorization","Bearer inventory-ok").contentType("application/json").content(slot)).andExpect(status().isOk());
        mvc.perform(patch(base+"slots/"+slotId).header("Authorization","Bearer inventory-ok").contentType("application/json").content(slot)).andExpect(status().isConflict());
        jdbc.update("update pn_slot set live_state='CLEANING' where id=?",slotId);
        mvc.perform(patch(base+"slots/"+slotId).header("Authorization","Bearer inventory-ok").contentType("application/json").content(slot.replace("\"version\":0","\"version\":1"))).andExpect(status().isConflict());
        mvc.perform(get(base+"room-types").header("Authorization","Bearer inventory-ok")).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.code=='T01')].species[0]").value(org.hamcrest.Matchers.hasItem("DOG")));
    }
}
