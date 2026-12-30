package com.petnest.admin;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class IotServiceTest {
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired NotificationService notifications;
    final LocalDate day = LocalDate.of(2026, 12, 16);
    String tag;
    long actor, owner, pet;
    long roomType, room, slot;

    @BeforeEach
    void setup() {
        tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','测试员工','STAFF')", "iot-staff-" + tag);
        actor = db.queryForObject("select id from pn_account where username=?", Long.class, "iot-staff-" + tag);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','测试主人','OWNER')", "iot-owner-" + tag);
        owner = db.queryForObject("select id from pn_account where username=?", Long.class, "iot-owner-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", owner, "iot-owner-" + tag);
        owner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, owner);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'P7','DOG',?,?)", owner, actor, actor);
        pet = db.queryForObject("select id from pn_pet where owner_id=?", Long.class, owner);
        db.update("insert into pn_room_type(code,name,active,base_price_cents) values(?,'P7 房型',true,10000)", "P7T-" + tag);
        roomType = db.queryForObject("select id from pn_room_type where code=?", Long.class, "P7T-" + tag);
        db.update("insert into pn_room_type_species values(?,'DOG')", roomType);
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,'P7 房间',true,?)", "P7R-" + tag, roomType);
        room = db.queryForObject("select id from pn_room where code=?", Long.class, "P7R-" + tag);
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", "P7S-" + tag, room);
        slot = db.queryForObject("select id from pn_slot where code=?", Long.class, "P7S-" + tag);
    }

    private static Clock at(String instant) { return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC); }

    private long insertDevice(String externalId, String source) {
        db.update("insert into pn_device(external_id,name,source,enabled,created_by) values(?,?,?,true,?)", externalId, externalId, source, actor);
        return db.queryForObject("select id from pn_device where source=? and external_id=?", Long.class, source, externalId);
    }

    private void insertBinding(long device, Instant from, Instant to) {
        db.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,valid_to,created_by) values(?,'SLOT',?,?,?,?)",
                device, slot, Timestamp.from(from), to == null ? null : Timestamp.from(to), actor);
    }

    private void telemetry(long device, String eventId, String value, String sampleAt) {
        Instant at = Instant.parse(sampleAt);
        db.update("insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source) values(?,?,'temperature',?,?,?,'C','SIMULATED')",
                device, eventId, Timestamp.from(at), Timestamp.from(at), new BigDecimal(value));
    }

    private IotEvent event(String externalId, String eventId, String metric, String value, String sampleAt) {
        return new IotEvent("SIMULATED", externalId, eventId, metric, new BigDecimal(value), null, Instant.parse(sampleAt));
    }

    @Test
    void ingestDedupesOutOfOrderZeroAndValidates() {
        long device = insertDevice("p7-in-" + tag, "SIMULATED");
        insertBinding(device, Instant.parse("2020-01-01T00:00:00Z"), null);
        MemoryLatestStore store = new MemoryLatestStore();
        TelemetryService telemetry = new TelemetryService(db, store, at("2026-12-16T06:00:00Z"));

        var first = telemetry.ingest(event("p7-in-" + tag, "e1", "temperature", "24.0", "2026-12-16T05:59:00Z"));
        assertFalse(first.duplicate());
        var duplicate = telemetry.ingest(event("p7-in-" + tag, "e1", "temperature", "24.0", "2026-12-16T05:59:00Z"));
        assertTrue(duplicate.duplicate());
        assertEquals(1, db.queryForObject("select count(*) from pn_telemetry where device_id=? and event_id='e1' and metric='temperature'", Integer.class, device));
        assertEquals(0, new BigDecimal("24.00").compareTo(store.get(device, "temperature").value()));

        telemetry.ingest(event("p7-in-" + tag, "e2", "temperature", "26.0", "2026-12-16T05:59:20Z"));
        assertEquals(0, new BigDecimal("26.00").compareTo(store.get(device, "temperature").value()));
        // 乱序旧消息进入历史，但不能覆盖更新的最新值。
        telemetry.ingest(event("p7-in-" + tag, "e0", "temperature", "22.0", "2026-12-16T05:58:30Z"));
        assertEquals(3, db.queryForObject("select count(*) from pn_telemetry where device_id=?", Integer.class, device));
        assertEquals(0, new BigDecimal("26.00").compareTo(store.get(device, "temperature").value()));

        // 真实 0 度是合法读数；缺失的湿度保持 null，两者不能混为一谈。
        telemetry.ingest(event("p7-in-" + tag, "e3", "temperature", "0", "2026-12-16T05:59:40Z"));
        assertEquals(0, BigDecimal.ZERO.compareTo(store.get(device, "temperature").value()));
        assertNull(store.get(device, "humidity"));
        assertNull(telemetry.latest(device, "humidity"));

        // 同 eventId 改内容不能改写已落库事实，也不能回退最新值。
        telemetry.ingest(event("p7-in-" + tag, "e2", "temperature", "99.0", "2026-12-16T05:59:50Z"));
        assertEquals(4, db.queryForObject("select count(*) from pn_telemetry where device_id=?", Integer.class, device));
        assertEquals(0, BigDecimal.ZERO.compareTo(store.get(device, "temperature").value()));

        // 未绑定设备、来源不符、单位/量程/时间非法都必须拒绝。
        long unbound = insertDevice("p7-unbound-" + tag, "SIMULATED");
        assertFails("DEVICE_UNBOUND", () -> telemetry.ingest(event("p7-unbound-" + tag, "u1", "temperature", "24", "2026-12-16T05:59:00Z")));
        assertFails("SOURCE_MISMATCH", () -> telemetry.ingest(new IotEvent("HUAWEI_IOT", "p7-in-" + tag, "h1", "temperature", new BigDecimal("24"), "C", Instant.parse("2026-12-16T05:59:00Z"))));
        assertFails("INVALID_TELEMETRY", () -> telemetry.ingest(new IotEvent("SIMULATED", "p7-in-" + tag, "bad-unit", "temperature", new BigDecimal("24"), "%", Instant.parse("2026-12-16T05:59:00Z"))));
        assertFails("INVALID_TELEMETRY", () -> telemetry.ingest(event("p7-in-" + tag, "bad-val", "temperature", "150", "2026-12-16T05:59:00Z")));
        assertFails("INVALID_TELEMETRY", () -> telemetry.ingest(event("p7-in-" + tag, "future", "temperature", "24", "2026-12-16T06:10:00Z")));
        assertFails("INVALID_TELEMETRY", () -> telemetry.ingest(event("p7-in-" + tag, "ancient", "temperature", "24", "2026-11-01T00:00:00Z")));
    }

    @Test
    void alertsConsecutiveCooldownRecoveryAndAck() {
        long device = insertDevice("p7-alert-" + tag, "SIMULATED");
        AlertService alertService = new AlertService(db, tx, at("2026-12-16T10:00:05Z"), 120_000);
        long rule = Long.parseLong(alertService.createRule(new AlertService.RuleInput("p7-temp-" + tag, "P7 温度", "temperature",
                new BigDecimal("28.0"), 2, 5), actor).get("id").toString());
        telemetry(device, "r1", "30.0", "2026-12-16T10:00:00Z");
        alertService.evaluate();
        assertEquals(0, openCount(device, rule), "one sample must not open");
        telemetry(device, "r2", "30.5", "2026-12-16T10:00:10Z");
        new AlertService(db, tx, at("2026-12-16T10:00:15Z"), 120_000).evaluate();
        var opened = onlyAlert(device, "OPEN");
        assertEquals("SIMULATED", opened.get("source"));
        assertEquals(0, new BigDecimal("30.50").compareTo((BigDecimal) opened.get("openedValue")));
        long alertId = Long.parseLong(opened.get("id").toString());
        assertEquals(1, openCount(device, rule));

        // 持续高温不重复打开；确认处理只记录处理信息，不关闭告警。
        telemetry(device, "r3", "31.0", "2026-12-16T10:00:20Z");
        new AlertService(db, tx, at("2026-12-16T10:00:21Z"), 120_000).evaluate();
        assertEquals(1, openCount(device, rule));
        var acked = alertService.ack(alertId, 0L, "已联系店员处理", actor);
        assertTrue((Boolean) acked.get("acknowledged"));
        assertEquals("测试员工", acked.get("acknowledgedByName"));
        assertFails("VERSION_CONFLICT", () -> alertService.ack(alertId, 0L, "旧版本", actor));
        assertFails("ALREADY_ACKNOWLEDGED", () -> alertService.ack(alertId, 1L, "重复确认", actor));
        assertEquals("OPEN", onlyAlert(device, null).get("state"));

        // 恢复读数关闭异常，冷却期内再高温不能立即重开。
        telemetry(device, "r4", "24.0", "2026-12-16T10:00:30Z");
        AlertService at31 = alertServiceWithNotifications("2026-12-16T10:00:31Z");
        at31.evaluate();
        var closed = onlyAlert(device, "CLOSED");
        assertEquals("RECOVERED", closed.get("closeReason"));
        assertTrue((Boolean) closed.get("acknowledged"));
        assertEquals(List.of(), closed.get("affectedOrders"));
        assertEquals(1, notificationCount("STAFF", actor, "ALERT_RECOVERED:" + alertId));
        assertEquals(0, db.queryForObject("select count(*) from pn_notification where recipient_type='OWNER' and event_key like ?",
                Integer.class, "ALERT_RECOVERED:" + alertId + ":%"));
        telemetry(device, "r5", "30.0", "2026-12-16T10:00:32Z");
        telemetry(device, "r6", "30.0", "2026-12-16T10:00:33Z");
        new AlertService(db, tx, at("2026-12-16T10:00:34Z"), 120_000).evaluate();
        assertEquals(0, openCount(device, rule), "cooldown must suppress reopening");
        new AlertService(db, tx, at("2026-12-16T10:00:37Z"), 120_000).evaluate();
        assertEquals(1, openCount(device, rule), "new alert after cooldown");
        assertEquals(2, db.queryForObject("select count(*) from pn_alert_event where device_id=? and rule_id=?", Integer.class, device, rule));
    }

    @Test
    void recoveryUsesCurrentBindingAndDeduplicatesOwnersWithoutChangingHistoricalImpact() {
        long device = insertDevice("p7-recovery-" + tag, "SIMULATED");
        Instant start = Instant.parse("2026-12-16T09:55:00Z");
        Instant rebind = Instant.parse("2026-12-16T10:00:20Z");
        db.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,valid_to,created_by) values(?,'ROOM',?,?,?,?)",
                device, room, Timestamp.from(start), Timestamp.from(rebind), actor);
        long openingOrder = inHouseOrder("open", owner, pet, room, start, rebind);
        inHouseOrder("missing-snapshot", owner, pet, null, start, rebind);
        inHouseOrder("checkout-boundary", owner, pet, room, start, Instant.parse("2026-12-16T10:00:15Z"));

        db.update("insert into pn_room(code,name,room_type_id) values(?,'换绑测试',?)", "other-" + tag, roomType);
        long secondRoom = db.queryForObject("select id from pn_room where code=?", Long.class, "other-" + tag);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','换绑主人','OWNER')", "new-owner-" + tag);
        long account = db.queryForObject("select id from pn_account where username=?", Long.class, "new-owner-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", account, "new-owner-" + tag);
        long secondOwner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, account);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'换绑宠物','DOG',?,?)", secondOwner, actor, actor);
        long secondPet = db.queryForObject("select id from pn_pet where owner_id=?", Long.class, secondOwner);
        long recoveryOrder = inHouseOrder("recover", secondOwner, secondPet, secondRoom, rebind, null);
        inHouseOrder("another-recover", secondOwner, secondPet, secondRoom, rebind, null);
        db.update("update pn_slot set room_id=? where id=?", secondRoom, slot);
        db.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,created_by) values(?,'ROOM',?,?,?)",
                device, secondRoom, Timestamp.from(rebind), actor);

        var opener = alertServiceWithNotifications("2026-12-16T10:00:15Z");
        opener.createRule(new AlertService.RuleInput("p7-recover-" + tag, "恢复通知", "temperature",
                new BigDecimal("28"), 2, 30), actor);
        telemetry(device, "rise-1", "31", "2026-12-16T10:00:01Z");
        telemetry(device, "rise-2", "32", "2026-12-16T10:00:10Z");
        // 评估发生时旧订单仍在住，预置的结束时间用于验证历史半开区间。
        db.update("update pn_order set status='CHECKED_IN' where id=?", openingOrder);
        opener.evaluate();
        var opened = onlyAlert(device, "OPEN");
        var affected = (List<?>) opened.get("affectedOrders");
        assertEquals(1, affected.size());
        assertEquals(String.valueOf(openingOrder), ((Map<?, ?>) affected.get(0)).get("orderId"));
        long alertId = Long.parseLong(opened.get("id").toString());
        assertEquals(1, notificationCount("STAFF", actor, "ALERT_OPENED:" + alertId));
        assertEquals(1, notificationCount("OWNER", owner, "ALERT_OPENED:" + alertId + ":" + owner));

        db.update("update pn_order set status='CHECKED_OUT' where id=?", openingOrder);
        telemetry(device, "threshold", "28", "2026-12-16T10:00:20Z");
        var closer = alertServiceWithNotifications("2026-12-16T10:00:20Z");
        closer.evaluate();
        closer.evaluate();
        var closed = onlyAlert(device, "CLOSED");
        assertEquals(affected, closed.get("affectedOrders"));
        String recoveryKey = "ALERT_RECOVERED:" + alertId;
        assertEquals(1, notificationCount("STAFF", actor, recoveryKey));
        assertEquals(0, notificationCount("OWNER", owner, recoveryKey + ":" + owner));
        assertEquals(1, notificationCount("OWNER", secondOwner, recoveryKey + ":" + secondOwner));
        assertEquals(recoveryOrder, db.queryForObject("select order_id from pn_notification where event_key=?", Long.class,
                recoveryKey + ":" + secondOwner));
        assertTrue(db.queryForObject("select body from pn_notification where event_key=? and recipient_id=?", String.class,
                recoveryKey, actor).contains("28.00"));
    }

    private AlertService alertServiceWithNotifications(String instant) {
        var service = new AlertService(db, tx, at(instant), 120_000);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "notifications", notifications);
        return service;
    }

    private int notificationCount(String recipientType, long recipientId, String eventKey) {
        return db.queryForObject("select count(*) from pn_notification where recipient_type=? and recipient_id=? and event_key=?",
                Integer.class, recipientType, recipientId, eventKey);
    }

    private long inHouseOrder(String suffix, long ownerId, long petId, Long snapshotRoom, Instant start, Instant end) {
        String orderNo = tag + "-" + suffix;
        db.update("""
                insert into pn_order(order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,check_in_room_id,check_in_at,check_out_at)
                values(?,?,?,?,?,?,?,?,?,?,?)
                """, orderNo, ownerId, petId, slot, day, day.plusDays(1), end == null ? "CHECKED_IN" : "CHECKED_OUT",
                actor, snapshotRoom, Timestamp.from(start), end == null ? null : Timestamp.from(end));
        return db.queryForObject("select id from pn_order where order_no=?", Long.class, orderNo);
    }

    @Test
    void mysqlSecondPrecisionNormalizesTelemetryAndStayBoundaries() {
        long device = insertDevice("p7-second-" + tag, "SIMULATED");
        insertBinding(device, Instant.parse("2020-01-01T00:00:00Z"), null);
        var store = new MemoryLatestStore();
        var telemetry = new TelemetryService(db, store, at("2026-12-16T06:00:00Z"));
        // 带毫秒的样本落在 05:59:30.800；MySQL 若四舍五入会变成 05:59:31，必须统一向下取整为 05:59:30。
        telemetry.ingest(event("p7-second-" + tag, "frac", "temperature", "24.0", "2026-12-16T05:59:30.800Z"));
        assertEquals(Instant.parse("2026-12-16T05:59:30Z"), store.get(device, "temperature").sampleAt());
        assertEquals(Instant.parse("2026-12-16T05:59:30Z"), telemetry.latest(device, "temperature").sampleAt());
        assertEquals(Instant.parse("2026-12-16T05:59:30Z"), db.queryForObject("select sample_at from pn_telemetry where device_id=? and event_id='frac'", Timestamp.class, device).toInstant());

        var bookingClock = at("2026-12-16T02:00:00Z");
        var pricing = new PricingService(db, bookingClock);
        var booking = new BookingService(db, tx, bookingClock, pricing, new BillingService(db, tx, pricing, bookingClock));
        long order = booking.create(actor, owner, pet, slot, day, day.plusDays(2), "p7-second-book-" + tag);
        var fractional = Clock.fixed(Instant.parse("2026-12-16T06:00:00.800Z"), ZoneOffset.UTC);
        var stays = new StayService(db, tx, booking, fractional, new CareService(db, tx, booking, fractional));
        stays.act(actor, order, 0, null, "p7-second-in-" + tag, "CHECK_IN");
        assertEquals(Instant.parse("2026-12-16T06:00:00Z"), db.queryForObject("select check_in_at from pn_order where id=?", Timestamp.class, order).toInstant());
    }

    @Test
    void lateDataDoesNotOpenOrCloseAndRecoveryMustBeNewer() {
        long device = insertDevice("p7-late-" + tag, "SIMULATED");
        AlertService alertService = new AlertService(db, tx, at("2026-12-16T10:00:05Z"), 120_000);
        long rule = Long.parseLong(alertService.createRule(new AlertService.RuleInput("p7-late-" + tag, "P7 迟到", "temperature",
                new BigDecimal("28.0"), 2, 5), actor).get("id").toString());
        telemetry(device, "old-high", "35.0", "2026-12-16T09:50:00Z");
        new AlertService(db, tx, at("2026-12-16T10:00:05Z"), 120_000).evaluate();
        assertEquals(0, openCount(device, rule), "stale high reading must not open");
        telemetry(device, "new-high-1", "30.0", "2026-12-16T10:00:01Z");
        new AlertService(db, tx, at("2026-12-16T10:00:05Z"), 120_000).evaluate();
        assertEquals(0, openCount(device, rule), "stale sample cannot count toward consecutive hits");
        telemetry(device, "new-high-2", "30.5", "2026-12-16T10:00:03Z");
        new AlertService(db, tx, at("2026-12-16T10:00:06Z"), 120_000).evaluate();
        assertEquals(1, openCount(device, rule));

        // 迟到旧低值不成为最新样本，不能关闭告警。
        telemetry(device, "old-low", "20.0", "2026-12-16T09:55:00Z");
        new AlertService(db, tx, at("2026-12-16T10:00:07Z"), 120_000).evaluate();
        assertEquals(1, openCount(device, rule));
        telemetry(device, "new-low", "22.0", "2026-12-16T10:00:08Z");
        new AlertService(db, tx, at("2026-12-16T10:00:09Z"), 120_000).evaluate();
        assertEquals(0, openCount(device, rule));
        assertEquals("RECOVERED", onlyAlert(device, "CLOSED").get("closeReason"));
    }

    @Test
    void bindingsPreserveHistoryAndScenariosRejectRealDevices() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("demo");
        MemoryLatestStore store = new MemoryLatestStore();
        TelemetryService telemetry = new TelemetryService(db, store, at("2026-12-16T10:00:00Z"));
        IotDeviceService devices = new IotDeviceService(db, tx, at("2026-12-16T10:00:00Z"), env, telemetry, 60_000);
        var created = devices.create(new IotDeviceService.DeviceInput("p7-bind-" + tag, "绑定测试", "SIMULATED"), actor);
        long device = Long.parseLong(created.get("id").toString());
        assertFails("DEVICE_CONFLICT", () -> devices.create(new IotDeviceService.DeviceInput("p7-bind-" + tag, "重复", "SIMULATED"), actor));
        var first = devices.bind(device, "SLOT", slot, Instant.parse("2026-01-01T00:00:00Z"), null, "初始", actor);
        assertEquals("SLOT", first.get("targetType"));
        var second = devices.bind(device, "SLOT", slot, Instant.parse("2026-06-01T00:00:00Z"), null, "重新绑定", actor);
        var history = db.queryForList("select valid_from,valid_to from pn_device_binding where device_id=? order by id", device);
        assertEquals(2, history.size());
        assertEquals(Instant.parse("2026-06-01T00:00:00Z"), ((Timestamp) history.get(0).get("valid_to")).toInstant());
        assertNull(history.get(1).get("valid_to"));
        assertFails("BINDING_CONFLICT", () -> devices.bind(device, "SLOT", slot, Instant.parse("2026-03-01T00:00:00Z"), Instant.parse("2026-04-01T00:00:00Z"), "与历史重叠", actor));
        // MySQL 只存秒：同一秒内带毫秒的起点必须视为同一时刻并冲突，不能产生零长自动截止（V10 CHECK 约束）。
        Instant sameSecond = Instant.parse("2026-06-01T00:00:00Z");
        assertFails("BINDING_CONFLICT", () -> devices.bind(device, "SLOT", slot, sameSecond.plusMillis(400), null, "同秒起点", actor));
        assertFails("INVALID_BINDING", () -> devices.bind(device, "SLOT", slot, sameSecond.plusMillis(400), sameSecond.plusMillis(500), "同秒区间", actor));
        assertEquals(1, db.queryForObject("select count(*) from pn_device_binding where device_id=? and valid_to is null", Integer.class, device));
        assertFails("INVALID_TARGET", () -> devices.bind(device, "SLOT", 99999999L, Instant.parse("2026-07-01T00:00:00Z"), null, "无效目标", actor));

        var listing = devices.listing();
        assertEquals("demo", listing.get("mode"));
        @SuppressWarnings("unchecked")
        var views = (List<Map<String, Object>>) listing.get("devices");
        var view = views.stream().filter(v -> v.get("id").equals(Long.toString(device))).findFirst().orElseThrow();
        assertEquals("normal", view.get("scenario"));
        assertEquals("NO_DATA", view.get("status"));
        var ids = devices.setScenario("highTemperature", device, actor);
        assertEquals(List.of(Long.toString(device)), ids);
        assertEquals("highTemperature", db.queryForObject("select scenario from pn_device_sim_state where device_id=?", String.class, device));

        var real = devices.create(new IotDeviceService.DeviceInput("p7-real-" + tag, "真实设备", "HUAWEI_IOT"), actor);
        long realId = Long.parseLong(real.get("id").toString());
        assertFails("NOT_SIMULATED", () -> devices.setScenario("highTemperature", realId, actor));
        @SuppressWarnings("unchecked")
        var realView = ((List<Map<String, Object>>) devices.listing().get("devices")).stream()
                .filter(v -> v.get("id").equals(Long.toString(realId))).findFirst().orElseThrow();
        assertEquals("HUAWEI_IOT", realView.get("source"));
        assertNull(realView.get("scenario"));
    }

    @Test
    void environmentUsesActualStayBindingAndOrderBoundaries() {
        Instant t10 = Instant.parse("2026-12-16T02:00:00Z");
        Instant t11 = Instant.parse("2026-12-16T03:00:00Z");
        Instant t12 = Instant.parse("2026-12-16T04:00:00Z");
        Instant t13 = Instant.parse("2026-12-16T05:00:00Z");
        Instant t14 = Instant.parse("2026-12-16T06:00:00Z");
        var bookingClock = at("2026-12-16T02:00:00Z");
        var pricing = new PricingService(db, bookingClock);
        var booking = new BookingService(db, tx, bookingClock, pricing, new BillingService(db, tx, pricing, bookingClock));
        long firstOrder = booking.create(actor, owner, pet, slot, day, day.plusDays(2), "p7-env-book-1-" + tag);
        var stay10 = new StayService(db, tx, booking, Clock.fixed(t10, ZoneOffset.UTC), new CareService(db, tx, booking, Clock.fixed(t10, ZoneOffset.UTC)));
        stay10.act(actor, firstOrder, 0, null, "p7-in-1-" + tag, "CHECK_IN");
        var stay11 = new StayService(db, tx, booking, Clock.fixed(t11, ZoneOffset.UTC), new CareService(db, tx, booking, Clock.fixed(t11, ZoneOffset.UTC)));
        stay11.act(actor, firstOrder, 1, null, "p7-out-1-" + tag, "CHECK_OUT");
        var stay12 = new StayService(db, tx, booking, Clock.fixed(t12, ZoneOffset.UTC), new CareService(db, tx, booking, Clock.fixed(t12, ZoneOffset.UTC)));
        stay12.clean(actor, slot, firstOrder, 2, null, "p7-clean-" + tag);
        long secondOrder = booking.create(actor, owner, pet, slot, day, day.plusDays(2), "p7-env-book-2-" + tag);
        var stay13 = new StayService(db, tx, booking, Clock.fixed(t13, ZoneOffset.UTC), new CareService(db, tx, booking, Clock.fixed(t13, ZoneOffset.UTC)));
        stay13.act(actor, secondOrder, 0, null, "p7-in-2-" + tag, "CHECK_IN");

        long device = insertDevice("p7-env-" + tag, "SIMULATED");
        insertBinding(device, Instant.parse("2020-01-01T00:00:00Z"), null);
        TelemetryService telemetry = new TelemetryService(db, new MemoryLatestStore(), Clock.fixed(t14, ZoneOffset.UTC));
        telemetry.ingest(event("p7-env-" + tag, "env-1", "temperature", "24.1", "2026-12-16T02:30:00Z"));
        telemetry.ingest(event("p7-env-" + tag, "env-2", "temperature", "24.2", "2026-12-16T03:00:00Z"));
        telemetry.ingest(event("p7-env-" + tag, "env-3", "temperature", "24.3", "2026-12-16T04:00:00Z"));
        telemetry.ingest(event("p7-env-" + tag, "env-4", "temperature", "24.4", "2026-12-16T05:00:00Z"));
        telemetry.ingest(event("p7-env-" + tag, "env-5", "temperature", "24.5", "2026-12-16T05:30:00Z"));
        var environment = new IotEnvironmentService(db, Clock.fixed(t14, ZoneOffset.UTC));
        Instant from = Instant.parse("2026-12-15T16:00:00Z");
        Instant to = Instant.parse("2026-12-16T16:00:00Z");
        var first = environment.query(firstOrder, owner, "temperature", from, to);
        assertEquals("OK", first.get("status"));
        assertEquals(1, ((List<?>) first.get("points")).size());
        assertEquals("2026-12-16T02:30:00Z", ((Map<?, ?>) ((List<?>) first.get("points")).get(0)).get("sampleAt"));
        var second = environment.query(secondOrder, owner, "temperature", from, to);
        assertEquals("OK", second.get("status"));
        var secondPoints = (List<?>) second.get("points");
        assertEquals(2, secondPoints.size());
        assertEquals("2026-12-16T05:00:00Z", ((Map<?, ?>) secondPoints.get(0)).get("sampleAt"));
        assertEquals("2026-12-16T05:30:00Z", ((Map<?, ?>) secondPoints.get(1)).get("sampleAt"));
        assertEquals(List.of("SIMULATED"), second.get("sources"));
        assertFails("NOT_FOUND", () -> environment.query(firstOrder, owner + 1_000_000L, "temperature", from, to));
        // 未入住/不在实际在住区间的订单不返回任何点。
        long future = booking.create(actor, owner, pet, slot, day.plusDays(10), day.plusDays(12), "p7-env-future-" + tag);
        var futureView = environment.query(future, owner, "temperature", from, to);
        assertEquals("NOT_IN_STAY", futureView.get("status"));
        assertTrue(((List<?>) futureView.get("points")).isEmpty());
        assertNull(futureView.get("stayFrom"));
        // 时间窗不覆盖在住区间时也不泄露数据。
        var outside = environment.query(firstOrder, owner, "temperature", Instant.parse("2026-12-17T00:00:00Z"), Instant.parse("2026-12-17T01:00:00Z"));
        assertEquals("NOT_IN_STAY", outside.get("status"));
        assertTrue(((List<?>) outside.get("points")).isEmpty());
    }

    private int openCount(long device, long rule) {
        return db.queryForObject("select count(*) from pn_alert_event where device_id=? and rule_id=? and state='OPEN'", Integer.class, device, rule);
    }

    private Map<String, Object> onlyAlert(long device, String state) {
        var rows = state == null
                ? db.queryForList("select * from pn_alert_event where device_id=? order by id desc", device)
                : db.queryForList("select * from pn_alert_event where device_id=? and state=? order by id desc", device, state);
        assertFalse(rows.isEmpty());
        // 通过服务查询完整视图（含规则名/设备名/确认人）。
        var service = new AlertService(db, tx, at("2026-12-16T10:00:30Z"), 120_000);
        long id = ((Number) rows.get(0).get("id")).longValue();
        return service.alert(id);
    }

    private void assertFails(String code, Runnable action) {
        var error = assertThrows(BookingService.Failure.class, action::run);
        assertEquals(code, error.code);
    }

    /** 测试用内存缓存：与 Redis Lua 相同的“不早于当前值才覆盖”语义。 */
    static class MemoryLatestStore implements IotLatestStore {
        private final Map<String, IotLatest> values = new HashMap<>();
        @Override public void update(long deviceId, String metric, IotLatest latest) {
            IotLatest current = values.get(deviceId + ":" + metric);
            if (current != null) {
                int sample = latest.sampleAt().compareTo(current.sampleAt());
                if (sample < 0 || (sample == 0 && latest.receivedAt().isBefore(current.receivedAt()))) return;
            }
            values.put(deviceId + ":" + metric, latest);
        }
        @Override public IotLatest get(long deviceId, String metric) { return values.get(deviceId + ":" + metric); }
    }
}
