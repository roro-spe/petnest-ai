package com.petnest.admin;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
@Import(NotificationOpsTest.TimeConfig.class)
class NotificationOpsTest {
    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary Clock opsClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
    }

    static final LocalDate D = LocalDate.of(2026, 12, 16);
    @Autowired JdbcTemplate db;
    @Autowired NotificationService notifications;
    @Autowired NotificationDeliveryService deliveries;
    @Autowired SseNotificationHub sseHub;
    @Autowired TelemetryRetentionService retentionService;
    @Autowired TelemetryAdminController telemetry;
    @Autowired DashboardController dashboard;

    static class F {
        long staff1, staff2, owner, pet, slot, order, task, device;
        String staff1Name, tag;
    }

    private F fixture() {
        F f = new F();
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        f.tag = tag;
        f.staff1Name = "o-staff1-" + tag;
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','O 员工1','STAFF'),(?,'x','O 员工2','STAFF')", f.staff1Name, "o-staff2-" + tag);
        f.staff1 = db.queryForObject("select id from pn_account where username=?", Long.class, f.staff1Name);
        f.staff2 = db.queryForObject("select id from pn_account where username=?", Long.class, "o-staff2-" + tag);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','O 主人','OWNER')", "o-owner-" + tag);
        long ownerAccount = db.queryForObject("select id from pn_account where username=?", Long.class, "o-owner-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", ownerAccount, "o-owner-" + tag);
        f.owner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, ownerAccount);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'O','DOG',?,?)", f.owner, f.staff1, f.staff1);
        f.pet = db.queryForObject("select id from pn_pet where owner_id=?", Long.class, f.owner);
        db.update("insert into pn_room_type(code,name,active,base_price_cents) values(?,'O 房型',true,10000)", "o-type-" + tag);
        long type = db.queryForObject("select id from pn_room_type where code=?", Long.class, "o-type-" + tag);
        db.update("insert into pn_room_type_species values(?,'DOG')", type);
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,'O 房间',true,?)", "o-room-" + tag, type);
        long room = db.queryForObject("select id from pn_room where code=?", Long.class, "o-room-" + tag);
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", "o-slot-" + tag, room);
        f.slot = db.queryForObject("select id from pn_slot where code=?", Long.class, "o-slot-" + tag);
        String orderNo = "PN-OPS-" + tag;
        Timestamp now = Timestamp.from(Instant.parse("2026-12-16T02:00:00Z"));
        db.update("""
                insert into pn_order(order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,version,total_cents,check_in_at)
                values(?,?,?,?,?,?,'CHECKED_IN',?,0,10000,?)
                """, orderNo, f.owner, f.pet, f.slot, D, D.plusDays(1), f.staff1, now);
        f.order = db.queryForObject("select id from pn_order where order_no=?", Long.class, orderNo);
        db.update("update pn_slot set live_state='OCCUPIED',current_order_id=?,version=version+1 where id=?", f.order, f.slot);
        db.update("insert into pn_order_payment(order_id,status,paid_cents,refunded_cents,version,updated_at) values(?,'PAID',10000,0,1,?)", f.order, now);
        db.update("insert into pn_payment_transaction(order_id,txn_type,amount_cents,status,provider,actor_id,request_key,request_hash,reason,created_at) values(?,'PAYMENT',10000,'SUCCEEDED','MOCK',?,?,?,?,?)",
                f.order, f.staff1, "ops-pay-" + tag, "x".repeat(64), "模拟支付", now);
        db.update("insert into pn_care_plan(order_id,template_id,pet_notes) values(?,1,'')", f.order);
        db.update("insert into pn_care_plan_item(order_id,code,label,local_time,instruction,interval_days) values(?,'WALK','活动','17:00:00','按计划活动',1)", f.order);
        db.update("insert into pn_care_task(order_id,item_code,business_date,scheduled_at,status,version) values(?,'WALK',?,?,'PENDING',0)",
                f.order, D, Timestamp.from(Instant.parse("2026-12-16T01:50:00Z")));
        f.task = db.queryForObject("select id from pn_care_task where order_id=?", Long.class, f.order);
        db.update("insert into pn_device(external_id,name,source,enabled,created_by) values(?,?,'SIMULATED',true,?)", "o-dev-" + tag, "O 设备", f.staff1);
        f.device = db.queryForObject("select id from pn_device where external_id=?", Long.class, "o-dev-" + tag);
        return f;
    }

    private void fails(String code, Runnable r) {
        assertEquals(code, assertThrows(BookingService.Failure.class, r::run).code);
    }

    @Test
    void notificationDedupReadScopeAndSchedulerReminders() {
        F f = fixture();
        notifications.notifyOwner(f.owner, "EVT-1", "BOOKING", "标题一", "内容一", f.order);
        notifications.notifyOwner(f.owner, "EVT-1", "BOOKING", "标题一", "内容一", f.order);
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and recipient_id=? and event_key='EVT-1'", Integer.class, f.owner));
        var list = notifications.list("OWNER", f.owner, 1, 20, false);
        assertEquals(1L, list.get("unread"));
        assertEquals(1L, notifications.unreadCount("OWNER", f.owner));
        var item = (Map<?, ?>) ((java.util.List<?>) list.get("items")).get(0);
        assertEquals("ORDER", item.get("target"));
        long id = Long.parseLong(item.get("id").toString());
        fails("NOT_FOUND", () -> notifications.markRead("OWNER", f.owner + 999999L, id));
        notifications.markRead("OWNER", f.owner, id);
        assertEquals(0L, notifications.list("OWNER", f.owner, 1, 20, true).get("total"));
        assertEquals(0L, notifications.unreadCount("OWNER", f.owner));
        notifications.notifyOwner(f.owner, "EVT-2", "CARE", "标题二", "内容二", f.order);
        var careList = notifications.list("OWNER", f.owner, 1, 20, false);
        var careItem = (Map<?, ?>) ((java.util.List<?>) careList.get("items")).get(0);
        assertEquals("CARE", careItem.get("target"));
        assertEquals(1L, notifications.unreadCount("OWNER", f.owner));
        assertEquals(1, notifications.markAllRead("OWNER", f.owner).get("updated"));

        notifications.notifyStaff("STAFF-EVT-1", "ALERT", "环境告警", "温度偏高", null);
        notifications.notifyStaff("STAFF-EVT-1", "ALERT", "环境告警", "温度偏高", null);
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and event_key='STAFF-EVT-1'", Integer.class, f.staff1));
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and event_key='STAFF-EVT-1'", Integer.class, f.staff2));

        var scheduler = new NotificationScheduler(db, notifications, java.time.Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC));
        scheduler.remindDepartures();
        scheduler.remindDepartures();
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and recipient_id=? and event_key=?", Integer.class,
                f.owner, "DEPARTURE_REMINDER:" + f.order + ":" + D.plusDays(1)));
        scheduler.remindCareTasks();
        scheduler.remindCareTasks();
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and event_key=?", Integer.class,
                f.staff1, "CARE_DUE:" + f.task));
    }

    @Test
    void telemetryTrendRetentionAndDashboardMetrics() {
        F f = fixture();
        Timestamp base = Timestamp.from(Instant.parse("2026-12-15T10:00:00Z"));
        insertTelemetry(f.device, "t1", "temperature", base, new BigDecimal("20.0"));
        insertTelemetry(f.device, "t2", "temperature", Timestamp.from(base.toInstant().plusSeconds(60)), new BigDecimal("24.0"));
        insertTelemetry(f.device, "t3", "temperature", Timestamp.from(base.toInstant().plusSeconds(300)), new BigDecimal("26.0"));
        insertTelemetry(f.device, "old", "temperature", Timestamp.from(Instant.parse("2020-01-01T00:00:00Z")), new BigDecimal("10.0"));

        var trendResp = telemetry.trend(f.device, "temperature", "2026-12-15T00:00:00Z", "2026-12-15T23:59:59Z", 100);
        assertEquals(200, trendResp.getStatusCode().value());
        var body = (Map<?, ?>) trendResp.getBody();
        assertEquals(3, body.get("count"));
        assertEquals(1L, ((Number) body.get("missingGapCount")).longValue());
        assertEquals(0, new BigDecimal("20.0").compareTo((BigDecimal) body.get("min")));
        assertEquals(0, new BigDecimal("26.0").compareTo((BigDecimal) body.get("max")));
        assertTrue(((java.util.List<?>) body.get("sources")).contains("SIMULATED"));
        var limited = (Map<?, ?>) telemetry.trend(f.device, "temperature", "2026-12-15T00:00:00Z", "2026-12-15T23:59:59Z", 1).getBody();
        assertEquals(true, limited.get("truncated"));
        assertEquals(1, limited.get("count"));
        fails("INVALID_DATE_RANGE", () -> telemetry.trend(f.device, "temperature", "2026-12-16T00:00:00Z", "2026-12-15T00:00:00Z", 100));

        var preview = (Map<?, ?>) telemetry.retention(30).getBody();
        assertTrue(((Number) preview.get("eligibleCount")).longValue() >= 1);
        var previewRows = (java.util.List<?>) preview.get("preview");
        assertNotNull(previewRows);
        assertFalse(previewRows.isEmpty());
        long previewSum = 0;
        boolean previewHasDevice = false;
        for (Object o : previewRows) {
            Map<?, ?> row = (Map<?, ?>) o;
            previewSum += ((Number) row.get("count")).longValue();
            if (f.device == Long.parseLong(row.get("deviceId").toString()) && "temperature".equals(row.get("metric"))) {
                previewHasDevice = true;
                assertNotNull(row.get("oldest"));
                assertNotNull(row.get("newest"));
            }
        }
        assertTrue(previewSum >= ((Number) preview.get("eligibleCount")).longValue());
        assertTrue(previewHasDevice);
        var purged = (Map<?, ?>) telemetry.purge(new TelemetryAdminController.PurgeBody(30)).getBody();
        assertEquals(1L, ((Number) purged.get("deleted")).longValue());
        assertTrue(((Number) purged.get("archived")).longValue() >= 1);
        assertEquals(0, db.queryForObject("select count(*) from pn_telemetry where device_id=? and event_id='old'", Integer.class, f.device));
        assertEquals(1, db.queryForObject("select count(*) from pn_telemetry_archive where device_id=? and event_id='old'", Integer.class, f.device));
        assertTrue(db.queryForObject("select count(*) from pn_telemetry where device_id=?", Integer.class, f.device) >= 3);

        var archiveResp = telemetry.archive(f.device, "temperature", "2019-01-01T00:00:00Z", "2021-01-01T00:00:00Z", 1, 20);
        assertEquals(200, archiveResp.getStatusCode().value());
        var archive = (Map<?, ?>) archiveResp.getBody();
        assertEquals(1L, ((Number) archive.get("total")).longValue());
        var archivedItem = (Map<?, ?>) ((java.util.List<?>) archive.get("items")).get(0);
        assertEquals("old", archivedItem.get("eventId"));
        assertEquals("temperature", archivedItem.get("metric"));
        assertNotNull(archivedItem.get("deviceName"));
        assertNotNull(archivedItem.get("archivedAt"));
        fails("INVALID_REQUEST", () -> telemetry.archive(null, null, null, null, 0, 20));
        fails("INVALID_REQUEST", () -> telemetry.archive(null, "bogus", null, null, 1, 20));
        fails("INVALID_DATE_RANGE", () -> telemetry.archive(null, null, "2026-01-02T00:00:00Z", "2026-01-01T00:00:00Z", 1, 20));
        fails("INVALID_DATE_RANGE", () -> telemetry.archive(null, null, "not-a-date", null, 1, 20));
        long archiveId = Long.parseLong(archivedItem.get("id").toString());
        var restored = (Map<?, ?>) telemetry.restore(new TelemetryAdminController.RestoreBody(java.util.List.of(archiveId))).getBody();
        assertEquals(1L, ((Number) restored.get("restored")).longValue());
        assertEquals(0L, ((Number) restored.get("skipped")).longValue());
        assertEquals(1, db.queryForObject("select count(*) from pn_telemetry where device_id=? and event_id='old'", Integer.class, f.device));
        assertEquals(0, db.queryForObject("select count(*) from pn_telemetry_archive where id=?", Integer.class, archiveId));
        var again = (Map<?, ?>) telemetry.restore(new TelemetryAdminController.RestoreBody(java.util.List.of(archiveId))).getBody();
        assertEquals(0L, ((Number) again.get("restored")).longValue());
        assertEquals(1L, ((Number) again.get("skipped")).longValue());
        long dupId = db.queryForObject("select coalesce(max(id),0)+1 from pn_telemetry_archive", Long.class);
        db.update("""
                insert into pn_telemetry_archive(id,device_id,event_id,metric,sample_at,received_at,reading_value,unit,source,archived_at)
                select ?, device_id,event_id,metric,sample_at,received_at,reading_value,unit,source,current_timestamp
                from pn_telemetry where device_id=? and event_id='old'
                """, dupId, f.device);
        var conflict = (Map<?, ?>) telemetry.restore(new TelemetryAdminController.RestoreBody(java.util.List.of(dupId))).getBody();
        assertEquals(0L, ((Number) conflict.get("restored")).longValue());
        assertEquals(1L, ((Number) conflict.get("skipped")).longValue());
        assertEquals(1, db.queryForObject("select count(*) from pn_telemetry_archive where id=?", Integer.class, dupId));
        fails("INVALID_REQUEST", () -> telemetry.restore(new TelemetryAdminController.RestoreBody(java.util.List.of())));

        var dashResp = dashboard.dashboard(null, null);
        assertEquals(200, dashResp.getStatusCode().value());
        var dash = (Map<?, ?>) dashResp.getBody();
        assertEquals("2026-12-16", dash.get("date"));
        assertEquals("2026-12-16", dash.get("from"));
        assertEquals("2026-12-16", dash.get("to"));
        var definitions = (Map<?, ?>) dash.get("definitions");
        assertTrue(definitions.get("occupancyRate").toString().contains("实时快照"));
        assertTrue(definitions.get("todayCollectedCents").toString().contains("所选日期范围"));
        assertTrue(definitions.containsKey("pendingTasks"));
        var checkIns = (Map<?, ?>) dash.get("checkIns");
        boolean hasCheckIn = false;
        for (Object r : (java.util.List<?>) checkIns.get("items")) {
            if (f.order == Long.parseLong(((Map<?, ?>) r).get("order_id").toString())) hasCheckIn = true;
        }
        assertTrue(hasCheckIn);
        var pending = (Map<?, ?>) dash.get("pendingTasks");
        boolean hasTask = false;
        for (Object r : (java.util.List<?>) pending.get("items")) {
            if (f.task == Long.parseLong(((Map<?, ?>) r).get("task_id").toString())) hasTask = true;
        }
        assertTrue(hasTask);
        var finance = (Map<?, ?>) dash.get("finance");
        assertTrue(((Number) finance.get("todayCollectedCents")).longValue() >= 10000);
        var slots = (Map<?, ?>) dash.get("slots");
        int sellable = ((Number) slots.get("sellable")).intValue();
        int occupied = ((Number) slots.get("occupied")).intValue();
        assertEquals(sellable == 0 ? 0.0 : Math.round(occupied * 10000.0 / sellable) / 10000.0, ((Number) slots.get("occupancyRate")).doubleValue());
        boolean hasSlot = false;
        for (Object r : (java.util.List<?>) slots.get("items")) {
            if (f.slot == Long.parseLong(((Map<?, ?>) r).get("slot_id").toString())) hasSlot = true;
        }
        assertTrue(hasSlot);

        var nextDay = (Map<?, ?>) dashboard.dashboard(D.plusDays(1).toString(), D.plusDays(1).toString()).getBody();
        assertEquals("2026-12-17", nextDay.get("date"));
        assertEquals(0L, ((Number) ((Map<?, ?>) nextDay.get("checkIns")).get("count")).longValue());
        assertEquals(0L, ((Number) ((Map<?, ?>) nextDay.get("finance")).get("todayCollectedCents")).longValue());
        fails("INVALID_REQUEST", () -> dashboard.dashboard("2026-12-17", "2026-12-16"));
        fails("INVALID_REQUEST", () -> dashboard.dashboard("not-a-date", null));

        var csvResp = dashboard.export(D.toString(), D.toString());
        assertEquals(200, csvResp.getStatusCode().value());
        assertTrue(csvResp.getHeaders().getContentType().toString().startsWith("text/csv"));
        assertTrue(csvResp.getHeaders().getFirst("Content-Disposition").contains("petnest-workbench-2026-12-16_2026-12-16.csv"));
        String csv = new String(csvResp.getBody(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF"));
        assertTrue(csv.contains("日期范围,2026-12-16 至 2026-12-16"));
        assertTrue(csv.contains("指标,数值,口径"));
        assertTrue(csv.contains("入住率"));
        assertTrue(csv.contains("入住明细"));
        fails("INVALID_REQUEST", () -> dashboard.export("2026-12-17", "2026-12-16"));
    }

    @Test
    void healthExpiryRemindersAreDeduplicatedAndRespectWindow() {
        F f = fixture();
        Timestamp created = Timestamp.from(Instant.parse("2026-12-16T02:00:00Z"));
        insertHealthRecord(f.pet, "VACCINE", "旧疫苗", D.minusDays(465), D.minusDays(100), f.staff1, created);
        long farVaccine = insertHealthRecord(f.pet, "VACCINE", "远期疫苗", D.plusDays(39), D.plusDays(40), f.staff1, created);
        long expiredDeworm = insertHealthRecord(f.pet, "DEWORM", "过期驱虫", D.minusDays(6), D.minusDays(5), f.staff1, created);
        var scheduler = new NotificationScheduler(db, notifications, Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC));
        scheduler.remindHealthExpiry();
        assertEquals(1, ownerHealthCount(f));
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and recipient_id=? and event_key=?",
                Integer.class, f.owner, "HEALTH_EXPIRED:" + expiredDeworm + ":" + D.minusDays(5)));
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and kind='HEALTH' and event_key like 'HEALTH_EXPIRED:%'",
                Integer.class, f.staff1));

        db.update("delete from pn_pet_health_record where id=?", farVaccine);
        long dueVaccine = insertHealthRecord(f.pet, "VACCINE", "狂犬加强", D.minusDays(355), D.plusDays(10), f.staff1, created);
        scheduler.remindHealthExpiry();
        assertEquals(2, ownerHealthCount(f));
        assertEquals(2, db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and kind='HEALTH'", Integer.class, f.staff1));
        String dueEvent = "HEALTH_DUE_SOON:" + dueVaccine + ":" + D.plusDays(10);
        assertEquals(1, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and recipient_id=? and event_key=?",
                Integer.class, f.owner, dueEvent));
        var list = notifications.list("OWNER", f.owner, 1, 20, false);
        var match = ((java.util.List<?>) list.get("items")).stream().map(o -> (Map<?, ?>) o)
                .filter(m -> "HEALTH".equals(m.get("kind")) && String.valueOf(m.get("body")).contains("狂犬加强")).findFirst().orElse(null);
        assertNotNull(match);
        assertEquals("HEALTH", match.get("target"));
        assertEquals("HEALTH", match.get("kind"));

        scheduler.remindHealthExpiry();
        assertEquals(2, ownerHealthCount(f));
        assertEquals(2, db.queryForObject("select count(*) from pn_notification where recipient_type='STAFF' and recipient_id=? and kind='HEALTH'", Integer.class, f.staff1));
    }

    @Test
    void deliveryChannelsRecordInAppSseAndSkippedWeixin() {
        F f = fixture();
        sseHub.subscribe("OWNER", f.owner);
        assertTrue(sseHub.connectionCount("OWNER", f.owner) >= 1);
        notifications.notifyOwner(f.owner, "SSE-EVT-1", "CARE", "SSE 送达", "在线推送", f.order);
        long nid = db.queryForObject("select id from pn_notification where recipient_type='OWNER' and recipient_id=? and event_key='SSE-EVT-1'", Long.class, f.owner);
        assertEquals(3, db.queryForObject("select count(*) from pn_notification_delivery where notification_id=?", Integer.class, nid));
        assertEquals("SENT", db.queryForObject("select status from pn_notification_delivery where notification_id=? and channel='IN_APP'", String.class, nid));
        assertEquals("SENT", db.queryForObject("select status from pn_notification_delivery where notification_id=? and channel='SSE'", String.class, nid));
        var wx = db.queryForMap("select status,attempts,last_error from pn_notification_delivery where notification_id=? and channel='WEIXIN'", nid);
        assertEquals("SKIPPED", wx.get("status"));
        assertEquals(1, ((Number) wx.get("attempts")).intValue());
        assertEquals("CHANNEL_DISABLED", wx.get("last_error"));

        notifications.notify("STAFF", f.staff1, "SSE-EVT-2", "CARE", "无连接", "SSE 跳过", null);
        long nid2 = db.queryForObject("select id from pn_notification where recipient_type='STAFF' and recipient_id=? and event_key='SSE-EVT-2'", Long.class, f.staff1);
        var sse2 = db.queryForMap("select status,last_error from pn_notification_delivery where notification_id=? and channel='SSE'", nid2);
        assertEquals("SKIPPED", sse2.get("status"));
        assertEquals("NO_SSE_CONNECTION", sse2.get("last_error"));

        var page = deliveries.listDeliveries("SKIPPED", "WEIXIN", 1, 20);
        assertTrue(((Number) page.get("total")).longValue() >= 1);
        var summary = (Map<?, ?>) page.get("summary");
        assertTrue(summary.containsKey("DEAD"));
        var item = ((java.util.List<?>) page.get("items")).stream().map(o -> (Map<?, ?>) o)
                .filter(m -> "SSE-EVT-1".equals(m.get("eventKey"))).findFirst().orElse(null);
        assertNotNull(item);
        assertEquals("CHANNEL_DISABLED", item.get("lastError"));
        assertEquals(1, ((java.util.List<?>) item.get("history")).size());
        fails("INVALID_REQUEST", () -> deliveries.listDeliveries("NOPE", null, 1, 20));
        fails("INVALID_REQUEST", () -> deliveries.listDeliveries(null, "SMS", 1, 20));
        fails("INVALID_REQUEST", () -> deliveries.listDeliveries(null, null, 0, 20));
        sseHub.closeAll();
    }

    @Test
    void failedWeixinDeliveryRetriesAndDeadLetters() {
        F f = fixture();
        Clock fixed = Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC);
        final int[] calls = {0};
        NotificationExternalSender flaky = new NotificationExternalSender() {
            @Override public String channel() { return "WEIXIN"; }
            @Override public SendResult send(String recipientType, long recipientId, Map<String, Object> payload) {
                calls[0]++;
                return calls[0] == 1 ? SendResult.failed("WECHAT_TIMEOUT") : SendResult.sent();
            }
        };
        var manual = new NotificationDeliveryService(db, fixed, new SseNotificationHub(),
                java.util.List.of(flaky), 3, 60);
        long nid = insertRawNotification(f, "RETRY-EVT-1", "重试测试", "首次失败后重试成功");
        manual.onCreated(nid, "OWNER", f.owner, Map.of("id", String.valueOf(nid), "title", "重试测试", "body", "首次失败后重试成功"));
        var failedWx = db.queryForMap("select id,status,attempts,last_error,next_attempt_at from pn_notification_delivery where notification_id=? and channel='WEIXIN'", nid);
        assertEquals("FAILED", failedWx.get("status"));
        assertEquals(1, ((Number) failedWx.get("attempts")).intValue());
        assertEquals("WECHAT_TIMEOUT", failedWx.get("last_error"));
        assertNotNull(failedWx.get("next_attempt_at"));
        assertEquals(1, db.queryForObject("select count(*) from pn_notification_delivery_attempt a join pn_notification_delivery d on d.id=a.delivery_id where d.notification_id=? and d.channel='WEIXIN'", Integer.class, nid));

        db.update("update pn_notification_delivery set next_attempt_at=? where id=?", Timestamp.from(Instant.parse("2026-12-15T00:00:00Z")), failedWx.get("id"));
        var retry = manual.retryDue();
        assertEquals(1, ((Number) retry.get("retried")).intValue());
        assertEquals(1, ((Number) retry.get("sent")).intValue());
        var sentWx = db.queryForMap("select status,attempts,last_error,sent_at from pn_notification_delivery where id=?", failedWx.get("id"));
        assertEquals("SENT", sentWx.get("status"));
        assertEquals(2, ((Number) sentWx.get("attempts")).intValue());
        assertNull(sentWx.get("last_error"));
        assertNotNull(sentWx.get("sent_at"));
        var history = db.queryForList("select status from pn_notification_delivery_attempt where delivery_id=? order by attempt_no", failedWx.get("id"));
        assertEquals(2, history.size());
        assertEquals("FAILED", history.get(0).get("status"));
        assertEquals("SENT", history.get(1).get("status"));

        NotificationExternalSender alwaysFail = new NotificationExternalSender() {
            @Override public String channel() { return "WEIXIN"; }
            @Override public SendResult send(String recipientType, long recipientId, Map<String, Object> payload) {
                return SendResult.failed("WECHAT_DOWN");
            }
        };
        var deadSvc = new NotificationDeliveryService(db, fixed, new SseNotificationHub(), java.util.List.of(alwaysFail), 2, 60);
        long nid2 = insertRawNotification(f, "RETRY-EVT-2", "死信测试", "连续失败达到上限");
        deadSvc.onCreated(nid2, "OWNER", f.owner, Map.of("title", "死信测试", "body", "连续失败达到上限"));
        long d2 = db.queryForObject("select id from pn_notification_delivery where notification_id=? and channel='WEIXIN'", Long.class, nid2);
        db.update("update pn_notification_delivery set next_attempt_at=? where id=?", Timestamp.from(Instant.parse("2026-12-15T00:00:00Z")), d2);
        var deadRetry = deadSvc.retryDue();
        assertEquals(1, ((Number) deadRetry.get("dead")).intValue());
        var deadRow = db.queryForMap("select status,attempts,last_error,next_attempt_at from pn_notification_delivery where id=?", d2);
        assertEquals("DEAD", deadRow.get("status"));
        assertEquals(2, ((Number) deadRow.get("attempts")).intValue());
        assertEquals("WECHAT_DOWN", deadRow.get("last_error"));
        assertNull(deadRow.get("next_attempt_at"));
        assertEquals(0, ((Number) deadSvc.retryDue().get("retried")).intValue());

        var deadPage = deliveries.listDeliveries("DEAD", "WEIXIN", 1, 20);
        assertTrue(((Number) deadPage.get("total")).longValue() >= 1);
        var deadItem = ((java.util.List<?>) deadPage.get("items")).stream().map(o -> (Map<?, ?>) o)
                .filter(m -> "RETRY-EVT-2".equals(m.get("eventKey"))).findFirst().orElse(null);
        assertNotNull(deadItem);
        assertEquals(2, ((java.util.List<?>) deadItem.get("history")).size());
        assertEquals("WECHAT_DOWN", deadItem.get("lastError"));
    }

    @Test
    void telemetryAutoArchiveSchedulerPurgesOldSamples() {
        F f = fixture();
        Timestamp oldSample = Timestamp.from(Instant.parse("2020-03-01T00:00:00Z"));
        insertTelemetry(f.device, "auto-old", "humidity", oldSample, new BigDecimal("55.0"));
        insertTelemetry(f.device, "auto-new", "humidity", Timestamp.from(Instant.parse("2026-12-15T10:00:00Z")), new BigDecimal("60.0"));
        var scheduler = new TelemetryRetentionScheduler(retentionService, null,
                Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC), 30, "test");
        var result = scheduler.runNow();
        assertEquals(1L, ((Number) result.get("deleted")).longValue());
        assertEquals(1L, ((Number) result.get("archived")).longValue());
        assertEquals(0, db.queryForObject("select count(*) from pn_telemetry where device_id=? and event_id='auto-old'", Integer.class, f.device));
        assertEquals(1, db.queryForObject("select count(*) from pn_telemetry_archive where device_id=? and event_id='auto-old'", Integer.class, f.device));
        assertEquals(1, db.queryForObject("select count(*) from pn_telemetry where device_id=? and event_id='auto-new'", Integer.class, f.device));
        var second = scheduler.runNow();
        assertEquals(0L, ((Number) second.get("deleted")).longValue());
        assertEquals(0L, ((Number) second.get("archived")).longValue());
        fails("INVALID_REQUEST", () -> retentionService.purge(10));
    }

    private long insertHealthRecord(long petId, String type, String name, LocalDate performedOn, LocalDate validUntil, long createdBy, Timestamp createdAt) {
        db.update("insert into pn_pet_health_record(pet_id,record_type,name,performed_on,valid_until,note,created_by,created_at) values(?,?,?,?,?,?,?,?)",
                petId, type, name, performedOn, validUntil, null, createdBy, createdAt);
        return db.queryForObject("select max(id) from pn_pet_health_record where pet_id=? and record_type=? and name=?", Long.class, petId, type, name);
    }

    private int ownerHealthCount(F f) {
        return db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and recipient_id=? and kind='HEALTH'", Integer.class, f.owner);
    }

    private long insertRawNotification(F f, String eventKey, String title, String body) {
        db.update("insert into pn_notification(recipient_type,recipient_id,event_key,kind,title,body,order_id,created_at) values('OWNER',?,?,'HEALTH',?,?,null,?)",
                f.owner, eventKey, title, body, Timestamp.from(Instant.parse("2026-12-16T02:00:00Z")));
        return db.queryForObject("select id from pn_notification where recipient_type='OWNER' and recipient_id=? and event_key=?", Long.class, f.owner, eventKey);
    }

    private void insertTelemetry(long deviceId, String eventId, String metric, Timestamp sampleAt, BigDecimal value) {
        db.update("insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source) values(?,?,?,?,?,?,'C','SIMULATED')",
                deviceId, eventId, metric, sampleAt, sampleAt, value);
    }
}
