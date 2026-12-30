package com.petnest.admin;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** P1 后端补全验收：订单主人/物种字段、环境阈值、告警触达在住主人。 */
@SpringBootTest
@Transactional
class P1BackendEnhancementTest {
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired NotificationService notifications;
    @Autowired BookingController orders;

    private final LocalDate day = LocalDate.of(2026, 12, 16);
    private String tag;

    private void begin() {
        tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private long staff() {
        String username = "p1-staff-" + tag + "-" + UUID.randomUUID().toString().substring(0, 4);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','验收员工','STAFF')", username);
        return db.queryForObject("select id from pn_account where username=?", Long.class, username);
    }

    private long owner(String username, String displayName, String phone) {
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x',?,'OWNER')", username, displayName);
        long account = db.queryForObject("select id from pn_account where username=?", Long.class, username);
        db.update("insert into pn_owner(account_id,auth_source,external_subject,phone) values(?,'DEMO',?,?)", account, username, phone);
        return db.queryForObject("select id from pn_owner where account_id=?", Long.class, account);
    }

    private long pet(long owner, long staff, String species) {
        String name = "P1-" + species + "-" + UUID.randomUUID().toString().substring(0, 4);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,?,?,?,?)", owner, name, species, staff, staff);
        return db.queryForObject("select id from pn_pet where owner_id=? and name=?", Long.class, owner, name);
    }

    private long[] roomAndSlot(String roomCode, String slotCode) {
        db.update("insert into pn_room_type(code,name,active,base_price_cents) values(?,'验收房型',true,10000)", "P1T-" + roomCode);
        long roomType = db.queryForObject("select id from pn_room_type where code=?", Long.class, "P1T-" + roomCode);
        db.update("insert into pn_room_type_species values(?,'DOG')", roomType);
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,?,'true',?)", roomCode, roomCode, roomType);
        long room = db.queryForObject("select id from pn_room where code=?", Long.class, roomCode);
        long slot = slot(room, slotCode);
        return new long[]{room, slot};
    }

    private long slot(long room, String slotCode) {
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", slotCode, room);
        return db.queryForObject("select id from pn_slot where code=?", Long.class, slotCode);
    }

    private long order(long owner, long pet, long slot, long staff, String status, Instant checkInAt, Instant checkOutAt, Long checkInRoom) {
        String orderNo = "PN-P1-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        db.update("""
                insert into pn_order(order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,version,total_cents,check_in_at,check_out_at,check_in_room_id)
                values(?,?,?,?,?,?,?,?,0,10000,?,?,?)
                """, orderNo, owner, pet, slot, day, day.plusDays(2), status, staff,
                checkInAt == null ? null : Timestamp.from(checkInAt), checkOutAt == null ? null : Timestamp.from(checkOutAt), checkInRoom);
        return db.queryForObject("select id from pn_order where order_no=?", Long.class, orderNo);
    }

    private long device(String externalId, long staff) {
        db.update("insert into pn_device(external_id,name,source,enabled,created_by) values(?,?,'SIMULATED',true,?)", externalId, externalId, staff);
        return db.queryForObject("select id from pn_device where external_id=?", Long.class, externalId);
    }

    private void bind(long device, String type, long target, Instant from) {
        db.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,created_by) values(?,?,?,?,?)",
                device, type, target, Timestamp.from(from), db.queryForObject("select created_by from pn_device where id=?", Long.class, device));
    }

    private void telemetry(long device, String eventId, String metric, Instant sampleAt, String value) {
        db.update("insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source) values(?,?,?,?,?,?,'C','SIMULATED')",
                device, eventId, metric, Timestamp.from(sampleAt), Timestamp.from(sampleAt), new BigDecimal(value));
    }

    @Test
    void orderResponsesExposeOwnerNamePhoneAndSpecies() {
        begin();
        long staff = staff();
        String username = "p1-owner-" + tag;
        long owner = owner(username, "林主人", "13800001234");
        long pet = pet(owner, staff, "CAT");
        long[] rs = roomAndSlot("P1R-" + tag, "P1S-" + tag);
        long orderId = order(owner, pet, rs[1], staff, "RESERVED", null, null, null);
        var auth = new UsernamePasswordAuthenticationToken(username, null);

        var detail = (Map<?, ?>) orders.get(new MockHttpServletRequest("GET", "/api/v1/owner/orders/" + orderId), auth, orderId).getBody();
        assertEquals("林主人", detail.get("ownerName"));
        assertEquals("13800001234", detail.get("ownerPhone"));
        assertEquals("CAT", detail.get("species"));
        // 既有字段保持不变。
        assertEquals("" + owner, detail.get("ownerId"));
        assertEquals("" + pet, detail.get("petId"));
        assertNotNull(detail.get("petName"));
        assertNotNull(detail.get("slotCode"));

        var list = (Map<?, ?>) orders.list(new MockHttpServletRequest("GET", "/api/v1/owner/orders"), auth, 1, 20, "", "").getBody();
        var item = ((List<?>) list.get("items")).stream().map(o -> (Map<?, ?>) o)
                .filter(m -> ("" + orderId).equals(m.get("id"))).findFirst().orElseThrow();
        assertEquals("林主人", item.get("ownerName"));
        assertEquals("13800001234", item.get("ownerPhone"));
        assertEquals("CAT", item.get("species"));
    }

    @Test
    void environmentExposesEnabledAlertThresholdInEveryStatus() {
        begin();
        long staff = staff();
        long owner = owner("p1-env-" + tag, "环境主人", "13800002222");
        long pet = pet(owner, staff, "DOG");
        long[] rs = roomAndSlot("P1ER-" + tag, "P1ES-" + tag);
        Instant stayIn = Instant.parse("2026-12-16T02:00:00Z");
        Instant queryFrom = Instant.parse("2026-12-15T16:00:00Z");
        Instant queryTo = Instant.parse("2026-12-16T16:00:00Z");
        long orderId = order(owner, pet, rs[1], staff, "CHECKED_IN", stayIn, null, rs[0]);
        long device = device("p1-env-dev-" + tag, staff);
        bind(device, "SLOT", rs[1], Instant.parse("2020-01-01T00:00:00Z"));
        telemetry(device, "p1-env-sample-" + tag, "temperature", Instant.parse("2026-12-16T02:30:00Z"), "24.0");
        var environment = new IotEnvironmentService(db, Clock.fixed(Instant.parse("2026-12-16T06:00:00Z"), ZoneOffset.UTC));

        // 仅保留本次创建的启用规则，避免种子规则影响断言。
        db.update("update pn_alert_rule set enabled=false where metric='temperature'");
        var beforeRule = environment.query(orderId, owner, "temperature", queryFrom, queryTo);
        assertTrue(beforeRule.containsKey("threshold"));
        assertNull(beforeRule.get("threshold"));
        assertEquals("OK", beforeRule.get("status"));

        db.update("""
                insert into pn_alert_rule(code,name,metric,threshold,consecutive_count,cooldown_seconds,enabled,created_by)
                values(?,?,?,?,?,?,true,?)
                """, "p1-env-rule-" + tag, "验收温度规则", "temperature", new BigDecimal("27.50"), 2, 5, staff);

        var ok = environment.query(orderId, owner, "temperature", queryFrom, queryTo);
        assertEquals("OK", ok.get("status"));
        assertEquals(0, new BigDecimal("27.50").compareTo((BigDecimal) ok.get("threshold")));
        var noData = environment.query(orderId, owner, "temperature", Instant.parse("2026-12-16T02:00:00Z"), Instant.parse("2026-12-16T02:15:00Z"));
        assertEquals("NO_DATA", noData.get("status"));
        assertEquals(0, new BigDecimal("27.50").compareTo((BigDecimal) noData.get("threshold")));
        long notInStay = order(owner, pet, rs[1], staff, "RESERVED", null, null, null);
        var notStay = environment.query(notInStay, owner, "temperature", queryFrom, queryTo);
        assertEquals("NOT_IN_STAY", notStay.get("status"));
        assertEquals(0, new BigDecimal("27.50").compareTo((BigDecimal) notStay.get("threshold")));
    }

    @Test
    void roomBindingAlertNotifiesEachAffectedCheckedInOwnerOnceWithSmallestOrder() {
        begin();
        long staff = staff();
        Instant now = Instant.parse("2026-12-16T10:00:05Z");
        long owner1 = owner("p1-a1-" + tag, "主人甲", "13800003333");
        long owner2 = owner("p1-a2-" + tag, "主人乙", "13800004444");
        long owner3 = owner("p1-a3-" + tag, "主人丙", "13800005555");
        long pet1 = pet(owner1, staff, "DOG");
        long pet2 = pet(owner2, staff, "DOG");
        long pet3 = pet(owner3, staff, "DOG");
        long[] rs = roomAndSlot("P1AR-" + tag, "P1AS-" + tag);
        long slotB = slot(rs[0], "P1AS2-" + tag);
        long slotC = slot(rs[0], "P1AS3-" + tag);
        Instant checkIn = Instant.parse("2026-12-16T09:00:00Z");
        long orderA = order(owner1, pet1, rs[1], staff, "CHECKED_IN", checkIn, null, rs[0]);
        long orderB = order(owner1, pet1, slotB, staff, "CHECKED_IN", checkIn.plusSeconds(300), null, rs[0]);
        long orderC = order(owner2, pet2, slotC, staff, "CHECKED_IN", checkIn, null, rs[0]);
        order(owner3, pet3, rs[1], staff, "RESERVED", null, null, rs[0]);

        long device = device("p1-alert-room-" + tag, staff);
        bind(device, "ROOM", rs[0], Instant.parse("2020-01-01T00:00:00Z"));
        db.update("update pn_alert_rule set enabled=false");
        var alert = new AlertService(db, tx, Clock.fixed(now, ZoneOffset.UTC), 120_000);
        ReflectionTestUtils.setField(alert, "notifications", notifications);
        alert.createRule(new AlertService.RuleInput("p1-room-rule-" + tag, "验收房间温度", "temperature", new BigDecimal("28.0"), 2, 5), staff);
        telemetry(device, "p1-r1-" + tag, "temperature", Instant.parse("2026-12-16T10:00:00Z"), "30.0");
        telemetry(device, "p1-r2-" + tag, "temperature", Instant.parse("2026-12-16T10:00:02Z"), "30.5");
        alert.evaluate();

        long eventId = db.queryForObject("select id from pn_alert_event where device_id=? and state='OPEN'", Long.class, device);
        List<Map<String, Object>> owner1Notices = db.queryForList(
                "select event_key,order_id,title,body from pn_notification where recipient_type='OWNER' and recipient_id=? and kind='ALERT'", owner1);
        assertEquals(1, owner1Notices.size());
        assertEquals("ALERT_OPENED:" + eventId + ":" + owner1, owner1Notices.get(0).get("event_key"));
        assertEquals(orderA, ((Number) owner1Notices.get(0).get("order_id")).longValue());
        String body = owner1Notices.get(0).get("body").toString();
        assertTrue(body.contains("设备 #" + device));
        assertTrue(body.contains("temperature"));
        assertTrue(body.contains("28.00"));

        List<Map<String, Object>> owner2Notices = db.queryForList(
                "select event_key,order_id from pn_notification where recipient_type='OWNER' and recipient_id=? and kind='ALERT'", owner2);
        assertEquals(1, owner2Notices.size());
        assertEquals("ALERT_OPENED:" + eventId + ":" + owner2, owner2Notices.get(0).get("event_key"));
        assertEquals(orderC, ((Number) owner2Notices.get(0).get("order_id")).longValue());

        assertEquals(0, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and recipient_id=? and kind='ALERT'", Integer.class, owner3));
        assertTrue(db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and event_key=?", Integer.class, staff, "ALERT_OPENED:" + eventId) >= 1);
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and event_key=?", Integer.class, "ALERT_OPENED:" + eventId + ":" + owner1));

        // 重复评估已处于 OPEN 的告警不会重复通知。
        new AlertService(db, tx, Clock.fixed(now.plusSeconds(1), ZoneOffset.UTC), 120_000).evaluate();
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and recipient_id=? and kind='ALERT'", Integer.class, owner1));
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and recipient_id=? and kind='ALERT'", Integer.class, owner2));
    }

    @Test
    void slotBindingAlertNotifiesOnlyOrderOnBoundSlot() {
        begin();
        long staff = staff();
        Instant now = Instant.parse("2026-12-16T10:00:05Z");
        long owner1 = owner("p1-s1-" + tag, "槽位主人一", "13800006666");
        long owner2 = owner("p1-s2-" + tag, "槽位主人二", "13800007777");
        long pet1 = pet(owner1, staff, "DOG");
        long pet2 = pet(owner2, staff, "DOG");
        long[] rs = roomAndSlot("P1SR-" + tag, "P1SS-" + tag);
        long slotB = slot(rs[0], "P1SS2-" + tag);
        Instant checkIn = Instant.parse("2026-12-16T09:00:00Z");
        long orderA = order(owner1, pet1, rs[1], staff, "CHECKED_IN", checkIn, null, rs[0]);
        order(owner2, pet2, slotB, staff, "CHECKED_IN", checkIn, null, rs[0]);

        long device = device("p1-alert-slot-" + tag, staff);
        bind(device, "SLOT", rs[1], Instant.parse("2020-01-01T00:00:00Z"));
        db.update("update pn_alert_rule set enabled=false");
        var alert = new AlertService(db, tx, Clock.fixed(now, ZoneOffset.UTC), 120_000);
        ReflectionTestUtils.setField(alert, "notifications", notifications);
        alert.createRule(new AlertService.RuleInput("p1-slot-rule-" + tag, "验收槽位温度", "temperature", new BigDecimal("28.0"), 2, 5), staff);
        telemetry(device, "p1-s1-" + tag, "temperature", Instant.parse("2026-12-16T10:00:00Z"), "31.0");
        telemetry(device, "p1-s2-" + tag, "temperature", Instant.parse("2026-12-16T10:00:02Z"), "31.5");
        alert.evaluate();

        var notices = db.queryForList("select event_key,order_id from pn_notification where recipient_type='OWNER' and recipient_id=? and kind='ALERT'", owner1);
        assertEquals(1, notices.size());
        assertEquals(orderA, ((Number) notices.get(0).get("order_id")).longValue());
        assertEquals(0, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and recipient_id=? and kind='ALERT'", Integer.class, owner2));
    }
}
