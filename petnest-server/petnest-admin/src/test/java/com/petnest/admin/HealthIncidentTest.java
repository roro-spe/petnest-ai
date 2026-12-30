package com.petnest.admin;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:petnest_health_incidents;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional
@Import(HealthIncidentTest.TimeConfig.class)
class HealthIncidentTest {
    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary Clock healthClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
    }

    static final LocalDate D = LocalDate.of(2026, 12, 16);
    @Autowired JdbcTemplate db;
    @Autowired HealthService health;
    @Autowired PetHealthController healthApi;
    @Autowired IncidentController incidents;
    @Autowired NotificationService notifications;
    @Autowired Clock clock;
    @Autowired BookingService booking;
    @Autowired StayService stays;
    @Autowired AlertService alerts;

    record F(long actor, long owner, long pet, long slot, String username) {}

    private F fixture() {
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','H 员工','STAFF')", "h-staff-" + tag);
        long actor = db.queryForObject("select id from pn_account where username=?", Long.class, "h-staff-" + tag);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','H 主人','OWNER')", "h-owner-" + tag);
        long ownerAccount = db.queryForObject("select id from pn_account where username=?", Long.class, "h-owner-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", ownerAccount, "h-owner-" + tag);
        long owner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, ownerAccount);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'H','DOG',?,?)", owner, actor, actor);
        long pet = db.queryForObject("select id from pn_pet where owner_id=?", Long.class, owner);
        db.update("insert into pn_room_type(code,name,active,base_price_cents) values(?,'H 房型',true,10000)", "h-type-" + tag);
        long type = db.queryForObject("select id from pn_room_type where code=?", Long.class, "h-type-" + tag);
        db.update("insert into pn_room_type_species values(?,'DOG')", type);
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,'H 房间',true,?)", "h-room-" + tag, type);
        long room = db.queryForObject("select id from pn_room where code=?", Long.class, "h-room-" + tag);
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", "h-slot-" + tag, room);
        long slot = db.queryForObject("select id from pn_slot where code=?", Long.class, "h-slot-" + tag);
        return new F(actor, owner, pet, slot, "h-staff-" + tag);
    }

    private void fails(String code, Runnable r) {
        assertEquals(code, assertThrows(BookingService.Failure.class, r::run).code);
    }

    @Test
    void healthRecordStatusesVersionAndOwnerIsolation() {
        F f = fixture();
        var initial = health.view(f.pet(), f.owner());
        assertEquals("MISSING", ((Map<?, ?>) initial.get("status")).get("vaccine"));
        assertEquals("MISSING", ((Map<?, ?>) initial.get("status")).get("deworming"));
        assertTrue(((java.util.List<?>) initial.get("missingFields")).contains("过敏史"));
        assertTrue(((java.util.List<?>) initial.get("warnings")).contains("缺少疫苗记录"));
        fails("NOT_FOUND", () -> health.view(f.pet(), f.owner() + 999999L));

        var body = new HealthService.HealthInput("无既往病史", "对鸡肉轻微过敏", "无长期用药", "避免剧烈运动", "张三", "13800000000", 0L);
        var saved = health.save(f.pet(), f.actor(), body);
        assertEquals(1L, saved.get("version"));
        assertEquals("对鸡肉轻微过敏", saved.get("allergyHistory"));
        fails("VERSION_CONFLICT", () -> health.save(f.pet(), f.actor(), body));

        health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("VACCINE", "狂犬疫苗", D.minusDays(300).toString(), D.plusDays(30).toString(), "年度加强"));
        health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("DEWORM", "体内驱虫", D.minusDays(400).toString(), D.minusDays(1).toString(), "已过期"));
        var withExpired = health.view(f.pet(), f.owner());
        var status = (Map<?, ?>) withExpired.get("status");
        assertEquals("VALID", status.get("vaccine"));
        assertEquals("EXPIRED", status.get("deworming"));
        assertTrue(((java.util.List<?>) withExpired.get("warnings")).contains("驱虫已过期"));
        long expiredId = Long.parseLong(((Map<?, ?>) ((java.util.List<?>) withExpired.get("records")).stream()
                .filter(r -> "DEWORM".equals(((Map<?, ?>) r).get("recordType"))).findFirst().orElseThrow()).get("id").toString());
        health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("DEWORM", "体内驱虫", D.minusDays(30).toString(), D.plusDays(60).toString(), "新记录"));
        assertEquals("VALID", ((Map<?, ?>) health.view(f.pet(), f.owner()).get("status")).get("deworming"));
        health.deleteRecord(f.pet(), f.actor(), expiredId);
        assertEquals("VALID", ((Map<?, ?>) health.view(f.pet(), f.owner()).get("status")).get("deworming"));
        fails("INVALID_REQUEST", () -> health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("VACCINE", "x", D.toString(), D.minusDays(1).toString(), null)));
    }

    private Map<?, ?> findRow(java.util.List<?> items, long petId, String recordType) {
        return items.stream().map(i -> (Map<?, ?>) i)
                .filter(i -> String.valueOf(petId).equals(i.get("petId")) && recordType.equals(i.get("recordType")))
                .findFirst().orElse(null);
    }

    private byte[] png() throws Exception {
        var image = new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    @Test
    void healthOverviewAttachmentsAndHistory() throws Exception {
        F f = fixture();
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'H2','CAT',?,?)", f.owner(), f.actor(), f.actor());
        long secondPet = db.queryForObject("select id from pn_pet where owner_id=? and name='H2'", Long.class, f.owner());

        var initial = health.overview(30, null, null, 1, 20);
        var baseSummary = (Map<?, ?>) initial.get("summary");
        long baseMissing = ((Number) baseSummary.get("missing")).longValue();
        long baseExpired = ((Number) baseSummary.get("expired")).longValue();
        long baseDueSoon = ((Number) baseSummary.get("dueSoon")).longValue();

        health.save(f.pet(), f.actor(), new HealthService.HealthInput(null, "旧过敏史", null, null, null, null, 0L));
        health.save(f.pet(), f.actor(), new HealthService.HealthInput(null, "新过敏史", null, null, null, null, 1L));
        health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("VACCINE", "狂犬疫苗", D.minusDays(300).toString(), D.plusDays(10).toString(), "即将到期"));
        health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("DEWORM", "体内驱虫", D.minusDays(300).toString(), D.minusDays(2).toString(), "已过期"));

        var overview = health.overview(30, null, null, 1, 20);
        var summary = (Map<?, ?>) overview.get("summary");
        assertEquals(baseExpired + 1, ((Number) summary.get("expired")).longValue());
        assertEquals(baseDueSoon + 1, ((Number) summary.get("dueSoon")).longValue());
        assertEquals(baseMissing - 2, ((Number) summary.get("missing")).longValue());
        var expiredRow = findRow((java.util.List<?>) overview.get("items"), f.pet(), "DEWORM");
        assertNotNull(expiredRow);
        assertEquals("EXPIRED", expiredRow.get("status"));
        assertEquals(-2L, ((Number) expiredRow.get("daysLeft")).longValue());
        var dueSoonRow = findRow((java.util.List<?>) overview.get("items"), f.pet(), "VACCINE");
        assertNotNull(dueSoonRow);
        assertEquals("DUE_SOON", dueSoonRow.get("status"));
        assertEquals(D.plusDays(10).toString(), dueSoonRow.get("latestValidUntil"));

        var expiredOnly = health.overview(30, "EXPIRED", null, 1, 20);
        assertTrue(((java.util.List<?>) expiredOnly.get("items")).stream().map(i -> (Map<?, ?>) i)
                .allMatch(i -> "EXPIRED".equals(i.get("status"))));
        assertNotNull(findRow((java.util.List<?>) expiredOnly.get("items"), f.pet(), "DEWORM"));
        var vaccineOnly = health.overview(30, null, "VACCINE", 1, 20);
        assertTrue(((java.util.List<?>) vaccineOnly.get("items")).stream().map(i -> (Map<?, ?>) i)
                .allMatch(i -> "VACCINE".equals(i.get("recordType"))));
        assertNotNull(findRow((java.util.List<?>) vaccineOnly.get("items"), f.pet(), "VACCINE"));
        var missingVaccine = health.overview(30, "MISSING", "VACCINE", 1, 20);
        assertNotNull(findRow((java.util.List<?>) missingVaccine.get("items"), secondPet, "VACCINE"));
        var narrow = health.overview(7, null, null, 1, 20);
        assertTrue(findRow((java.util.List<?>) narrow.get("items"), f.pet(), "VACCINE") == null);
        fails("INVALID_REQUEST", () -> health.overview(0, null, null, 1, 20));
        fails("INVALID_REQUEST", () -> health.overview(30, "UNKNOWN", null, 1, 20));

        var png = png();
        var uploaded = health.addAttachment(f.pet(), f.actor(), null, "疫苗本.png", png);
        String attachmentId = uploaded.get("id").toString();
        assertEquals("image/png", uploaded.get("contentType"));
        assertEquals("疫苗本.png", uploaded.get("fileName"));
        var vaccineId = ((java.util.List<?>) health.view(f.pet(), null).get("records")).stream()
                .map(r -> (Map<?, ?>) r).filter(r -> "VACCINE".equals(r.get("recordType"))).findFirst().orElseThrow().get("id").toString();
        health.addAttachment(f.pet(), f.actor(), Long.parseLong(vaccineId), "检查单.png", png);
        var attachments = (java.util.List<?>) health.view(f.pet(), f.owner()).get("attachments");
        assertEquals(2, attachments.size());
        var attachmentNames = attachments.stream().map(a -> ((Map<?, ?>) a).get("fileName").toString()).toList();
        assertTrue(attachmentNames.containsAll(java.util.List.of("疫苗本.png", "检查单.png")));
        var file = health.readAttachment(f.pet(), attachmentId, f.owner());
        assertArrayEquals(png, file.bytes());
        assertEquals("image/png", file.contentType());
        fails("NOT_FOUND", () -> health.readAttachment(f.pet(), attachmentId, f.owner() + 999999L));
        fails("INVALID_IMAGE", () -> health.addAttachment(f.pet(), f.actor(), null, "x.png", new byte[]{1, 2, 3}));
        fails("INVALID_RECORD", () -> health.addAttachment(f.pet(), f.actor(), 99999999L, "x.png", png));
        health.deleteAttachment(f.pet(), f.actor(), attachmentId);
        fails("NOT_FOUND", () -> health.readAttachment(f.pet(), attachmentId, null));

        var historyPage = health.history(f.pet(), 1, 50);
        var items = (java.util.List<?>) historyPage.get("items");
        assertTrue(((Number) historyPage.get("total")).longValue() >= 6);
        assertEquals("DELETE_ATTACHMENT", ((Map<?, ?>) items.get(0)).get("action"));
        var update = items.stream().map(i -> (Map<?, ?>) i).filter(i -> "UPDATE".equals(i.get("action"))).findFirst().orElseThrow();
        assertTrue(update.get("summary").toString().contains("过敏史"));
        assertEquals("旧过敏史", ((Map<?, ?>) update.get("before")).get("过敏史"));
        assertEquals("新过敏史", ((Map<?, ?>) update.get("after")).get("过敏史"));
        assertEquals("H 员工", update.get("changedByName"));
        assertEquals(2, items.stream().map(i -> (Map<?, ?>) i).filter(i -> "ADD_RECORD".equals(i.get("action"))).count());
        assertEquals(2, items.stream().map(i -> (Map<?, ?>) i).filter(i -> "ADD_ATTACHMENT".equals(i.get("action"))).count());
    }

    @Test
    void missingOrExpiredHealthDoesNotBlockCheckinAndIncidentWorkflowWorks() {
        F f = fixture();
        health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("VACCINE", "过期疫苗", D.minusDays(400).toString(), D.minusDays(1).toString(), null));
        long order = booking.create(f.actor(), f.owner(), f.pet(), f.slot(), D, D.plusDays(1), "health-book-" + f.username());
        stays.act(f.actor(), order, 0L, "入住", "health-in-" + f.username(), "CHECK_IN");
        assertEquals("CHECKED_IN", db.queryForObject("select status from pn_order where id=?", String.class, order));
        assertEquals(0, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and order_id=?", Integer.class, order));

        var auth = new UsernamePasswordAuthenticationToken(f.username(), null);
        var created = incidents.create(auth, new IncidentController.CreateBody(order, null, "REFUSAL", "晚间拒食，精神一般", null));
        assertEquals(201, created.getStatusCode().value());
        var incident = (Map<?, ?>) created.getBody();
        assertEquals("OPEN", incident.get("status"));
        assertNull(incident.get("alertEventId"));
        assertNull(incident.get("alertSummary"));
        long id = Long.parseLong(incident.get("id").toString());
        fails("HANDLING_NOTE_REQUIRED", () -> incidents.update(auth, id, new IncidentController.UpdateBody(0L, "FOLLOWING", " ", null)));
        var following = incidents.update(auth, id, new IncidentController.UpdateBody(0L, "FOLLOWING", "已联系主人并观察", null));
        assertEquals("FOLLOWING", ((Map<?, ?>) following.getBody()).get("status"));
        var closed = incidents.update(auth, id, new IncidentController.UpdateBody(1L, "CLOSED", "恢复正常进食，已关闭", null));
        assertEquals("CLOSED", ((Map<?, ?>) closed.getBody()).get("status"));
        assertNotNull(((Map<?, ?>) closed.getBody()).get("closedAt"));
        fails("INCIDENT_CLOSED", () -> incidents.update(auth, id, new IncidentController.UpdateBody(2L, "CLOSED", "重复关闭", null)));

        F f2 = fixture();
        long reserved = booking.create(f2.actor(), f2.owner(), f2.pet(), f2.slot(), D.plusDays(1), D.plusDays(2), "incident-res-" + f2.username());
        fails("ORDER_STATE_CHANGED", () -> incidents.create(new UsernamePasswordAuthenticationToken(f2.username(), null),
                new IncidentController.CreateBody(reserved, null, "OTHER", "未入住异常", null)));
        // 主人端没有异常列表权限，且异常不产生主人通知。
        assertEquals(0, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and order_id=?", Integer.class, order));
    }

    @Test
    void incidentFiltersAssignmentAndFollowUpReminder() {
        F f = fixture();
        long order = booking.create(f.actor(), f.owner(), f.pet(), f.slot(), D, D.plusDays(1), "incident-filter-" + f.username());
        stays.act(f.actor(), order, 0L, "入住", "incident-in-" + f.username(), "CHECK_IN");
        var auth = new UsernamePasswordAuthenticationToken(f.username(), null);
        var created = incidents.create(auth, new IncidentController.CreateBody(order, null, "VOMITING", "呕吐一次", null));
        long id = Long.parseLong(((Map<?, ?>) created.getBody()).get("id").toString());
        var following = incidents.update(auth, id, new IncidentController.UpdateBody(0L, "FOLLOWING", "已观察", "2026-12-16T01:30:00Z"));
        assertEquals(1L, ((Number) ((Map<?, ?>) following.getBody()).get("version")).longValue());

        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','H 员工二','STAFF')", "h-staff2-" + f.username());
        long second = db.queryForObject("select id from pn_account where username=?", Long.class, "h-staff2-" + f.username());
        fails("VERSION_CONFLICT", () -> incidents.assign(id, new IncidentController.AssignBody(0L, second)));
        fails("INVALID_ASSIGNEE", () -> incidents.assign(id, new IncidentController.AssignBody(1L, f.owner())));
        var assigned = incidents.assign(id, new IncidentController.AssignBody(1L, second));
        var assignedBody = (Map<?, ?>) assigned.getBody();
        assertEquals(String.valueOf(second), assignedBody.get("handlerId"));
        assertEquals("H 员工二", assignedBody.get("handlerName"));
        assertEquals(2L, ((Number) assignedBody.get("version")).longValue());

        var byStatus = (Map<?, ?>) incidents.list(null, "FOLLOWING", "VOMITING", D.toString(), D.toString(), 1, 20).getBody();
        assertEquals(1L, byStatus.get("total"));
        var byOtherCategory = (Map<?, ?>) incidents.list(null, null, "INJURY", null, null, 1, 20).getBody();
        assertEquals(0L, byOtherCategory.get("total"));
        var byOtherDay = (Map<?, ?>) incidents.list(null, null, null, D.plusDays(1).toString(), D.plusDays(1).toString(), 1, 20).getBody();
        assertEquals(0L, byOtherDay.get("total"));
        fails("INVALID_REQUEST", () -> incidents.list(null, null, null, "2026-12-17", "2026-12-16", 1, 20));
        fails("INVALID_REQUEST", () -> incidents.list(null, "UNKNOWN", null, null, null, 1, 20));

        var reminders = new NotificationScheduler(db, notifications, clock);
        reminders.remindIncidentFollowUps();
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and kind='INCIDENT_DUE'", Integer.class, second));
        reminders.remindIncidentFollowUps();
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and kind='INCIDENT_DUE'", Integer.class, second));
        assertEquals(0, db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and kind='INCIDENT_DUE'", Integer.class, f.actor()));

        var closedBody = (Map<?, ?>) incidents.update(auth, id, new IncidentController.UpdateBody(2L, "CLOSED", "已恢复", null)).getBody();
        long closedVersion = ((Number) closedBody.get("version")).longValue();
        fails("INCIDENT_CLOSED", () -> incidents.assign(id, new IncidentController.AssignBody(closedVersion, f.actor())));

        var handlers = (Map<?, ?>) incidents.handlers().getBody();
        assertTrue(((java.util.List<?>) handlers.get("items")).stream().anyMatch(item -> String.valueOf(second).equals(((Map<?, ?>) item).get("id"))));
    }

    @Test
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void linkedIncidentConflictsDuringConcurrentCreationAndCanBeReopenedAfterClosing() throws Exception {
        F f = fixture();
        F unrelated = fixture();
        long order = booking.create(f.actor(), f.owner(), f.pet(), f.slot(), D, D.plusDays(1), "linked-" + f.username());
        long otherOrder = booking.create(unrelated.actor(), unrelated.owner(), unrelated.pet(), unrelated.slot(), D, D.plusDays(1),
                "unrelated-" + unrelated.username());
        stays.act(f.actor(), order, 0L, null, "linked-in-" + f.username(), "CHECK_IN");
        stays.act(unrelated.actor(), otherOrder, 0L, null, "unrelated-in-" + unrelated.username(), "CHECK_IN");
        db.update("insert into pn_device(external_id,name,source,enabled,created_by) values(?,'关联设备','SIMULATED',true,?)",
                f.username(), f.actor());
        long device = db.queryForObject("select id from pn_device where external_id=?", Long.class, f.username());
        Timestamp at = Timestamp.from(clock.instant());
        db.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,created_by) values(?,'SLOT',?,?,?)",
                device, f.slot(), at, f.actor());
        db.update("insert into pn_alert_rule(code,name,metric,threshold,consecutive_count,cooldown_seconds,enabled,created_by) values(?,'关联规则','temperature',28,2,0,false,?)",
                f.username(), f.actor());
        long rule = db.queryForObject("select id from pn_alert_rule where code=?", Long.class, f.username());
        db.update("""
                insert into pn_alert_event(rule_id,device_id,metric,source,threshold,opened_value,state,open_marker,opened_at,version)
                values(?,?,'temperature','SIMULATED',28,30,'OPEN',?,?,0)
                """, rule, device, rule + ":" + device, at);
        long alert = db.queryForObject("select id from pn_alert_event where device_id=?", Long.class, device);

        var auth = new UsernamePasswordAuthenticationToken(f.username(), null);
        var body = new IncidentController.CreateBody(order, null, "ENVIRONMENT_ALERT", "环境告警跟进", alert);
        fails("NOT_FOUND", () -> incidents.create(auth, new IncidentController.CreateBody(order, null, "ENVIRONMENT_ALERT", "无告警", Long.MAX_VALUE)));
        fails("ALERT_ORDER_MISMATCH", () -> incidents.create(auth, new IncidentController.CreateBody(otherOrder, null, "ENVIRONMENT_ALERT", "无关订单", alert)));
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<String> create = () -> {
                start.await();
                try {
                    return Integer.toString(incidents.create(auth, body).getStatusCode().value());
                } catch (BookingService.Failure failure) {
                    assertEquals(409, failure.status);
                    return failure.code;
                }
            };
            var first = pool.submit(create);
            var second = pool.submit(create);
            start.countDown();
            assertEquals(java.util.Set.of("201", "INCIDENT_ALREADY_LINKED"),
                    java.util.Set.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)));
        } finally {
            pool.shutdownNow();
        }
        long linked = db.queryForObject("select id from pn_care_incident where alert_event_id=?", Long.class, alert);
        var detail = (Map<?, ?>) incidents.get(linked).getBody();
        assertEquals(String.valueOf(alert), detail.get("alertEventId"));
        assertEquals("关联设备", ((Map<?, ?>) detail.get("alertSummary")).get("deviceName"));
        var page = (Map<?, ?>) incidents.list(order, "OPEN", "ENVIRONMENT_ALERT", null, null, 1, 20).getBody();
        assertEquals(List.of(detail), page.get("items"));
        var affected = (List<?>) alerts.alert(alert).get("affectedOrders");
        assertEquals(1, affected.size());
        assertEquals(String.valueOf(linked), ((Map<?, ?>) affected.get(0)).get("linkedIncidentId"));
        incidents.update(auth, linked, new IncidentController.UpdateBody(0L, "FOLLOWING", "持续观察", null));
        fails("INCIDENT_ALREADY_LINKED", () -> incidents.create(auth, body));
        incidents.update(auth, linked, new IncidentController.UpdateBody(1L, "CLOSED", "已恢复", null));
        var replacement = (Map<?, ?>) incidents.create(auth, body).getBody();
        assertNotEquals(String.valueOf(linked), replacement.get("id"));
        affected = (List<?>) alerts.alert(alert).get("affectedOrders");
        assertEquals(replacement.get("id"), ((Map<?, ?>) affected.get(0)).get("linkedIncidentId"));
    }
}
