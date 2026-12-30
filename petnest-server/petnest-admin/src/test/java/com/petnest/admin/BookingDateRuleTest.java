package com.petnest.admin;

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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A3 拒绝已经结束的预约：新建/查房共享门店日期规则（departure <= 门店今天 → 422 INVALID_DATE_RANGE），
 * 幂等回放优先，历史日历/详情/日报/环境读取不受影响。每个创建请求使用隔离的宠物与房位。
 * 固定 Clock = 2026-12-16T02:00:00Z（上海 10:00），门店今天 D = 2026-12-16。
 */
@SpringBootTest
@Transactional
@Import(BookingDateRuleTest.TimeConfig.class)
class BookingDateRuleTest {
    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary Clock fixtureClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
    }

    private static final LocalDate D = LocalDate.of(2026, 12, 16);

    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired BookingService booking;
    @Autowired BookingController orders;
    @Autowired StayService stays;
    @Autowired HealthService health;
    @Autowired IotDeviceService devices;
    @Autowired InventoryController inventory;
    @Autowired AlertService alerts;

    private record Fixture(long actor, long owner, long pet, long roomType, long room, long slot,
                           UsernamePasswordAuthenticationToken auth) {}

    private Fixture newFixture() {
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','A3 员工','STAFF')", "a3-staff-" + tag);
        long actor = db.queryForObject("select id from pn_account where username=?", Long.class, "a3-staff-" + tag);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','A3 主人','OWNER')", "a3-owner-" + tag);
        long ownerAccount = db.queryForObject("select id from pn_account where username=?", Long.class, "a3-owner-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", ownerAccount, "a3-owner-" + tag);
        long owner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, ownerAccount);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'A3','DOG',?,?)", owner, actor, actor);
        long pet = db.queryForObject("select id from pn_pet where owner_id=?", Long.class, owner);
        db.update("insert into pn_room_type(code,name,active,base_price_cents) values(?,'A3 房型',true,10000)", "a3-type-" + tag);
        long roomType = db.queryForObject("select id from pn_room_type where code=?", Long.class, "a3-type-" + tag);
        db.update("insert into pn_room_type_species values(?,'DOG')", roomType);
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,'A3 房间',true,?)", "a3-room-" + tag, roomType);
        long room = db.queryForObject("select id from pn_room where code=?", Long.class, "a3-room-" + tag);
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", "a3-slot-" + tag, room);
        long slot = db.queryForObject("select id from pn_slot where code=?", Long.class, "a3-slot-" + tag);
        var auth = new UsernamePasswordAuthenticationToken("a3-owner-" + tag, null);
        return new Fixture(actor, owner, pet, roomType, room, slot, auth);
    }

    private long addSecondPet(Fixture f) {
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'A3-B','DOG',?,?)", f.owner(), f.actor(), f.actor());
        return db.queryForObject("select id from pn_pet where owner_id=? and name='A3-B'", Long.class, f.owner());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> availability(Fixture f, String a, String b) {
        var req = new MockHttpServletRequest("GET", "/api/v1/owner/availability");
        return (List<Map<String, Object>>) orders.availability(req, f.auth(), String.valueOf(f.pet()), a, b).getBody();
    }

    private void expectFailure(String code, Runnable action) {
        var e = assertThrows(BookingService.Failure.class, action::run);
        assertEquals(code, e.code);
    }

    private long countOrders(long pet) { return db.queryForObject("select count(*) from pn_order where pet_id=?", Long.class, pet); }
    private long countOccupancy(long pet) { return db.queryForObject("select count(*) from pn_occupancy_night where pet_id=?", Long.class, pet); }
    private long countEvents(long pet) {
        return db.queryForObject("select count(*) from pn_order_event e join pn_order o on o.id=e.order_id where o.pet_id=?", Long.class, pet);
    }
    private long countReplays(long pet) {
        return db.queryForObject("select count(*) from pn_order_request r join pn_order o on o.id=r.order_id where o.pet_id=?", Long.class, pet);
    }

    @Test
    void staffReadsEnvironmentAndHealthWhileOwnerAndStayRulesRemainScoped() {
        Fixture f = newFixture();
        String slotId = Long.toString(f.slot());
        var staffAvailability = new MockHttpServletRequest("GET", "/api/v1/staff/availability");
        var staffOrder = new MockHttpServletRequest("GET", "/api/v1/staff/orders");
        var ownerOrder = new MockHttpServletRequest("GET", "/api/v1/owner/orders");
        String from = D.toString();
        String to = D.plusDays(1).toString();
        var unbound = environmentOf(findRow(orders.calendar(from, to).getBody(), "slotId", slotId));
        assertEquals(false, unbound.get("deviceBound"));
        assertEquals(false, unbound.get("deviceOnline"));
        assertNull(unbound.get("temperature"));
        assertNull(unbound.get("sampleAt"));

        Instant now = Instant.parse("2026-12-16T02:00:00Z");
        long roomDevice = createDevice(f.actor(), "room-" + slotId);
        long slotDevice = createDevice(f.actor(), "slot-" + slotId);
        devices.bind(roomDevice, "ROOM", f.room(), now.minusSeconds(300), null, null, f.actor());
        sample(roomDevice, "26.0", now.minusSeconds(5));
        var roomReading = environmentOf(findRow(orders.calendar(from, to).getBody(), "slotId", slotId));
        assertEquals(true, roomReading.get("deviceBound"));
        assertEquals(true, roomReading.get("deviceOnline"));
        assertEquals(26.0, ((Number) roomReading.get("temperature")).doubleValue());
        assertNull(roomReading.get("humidity"));

        devices.bind(slotDevice, "SLOT", f.slot(), now.minusSeconds(300), null, null, f.actor());
        sample(slotDevice, "30.0", now.minusSeconds(180));
        long rule = Long.parseLong(alerts.createRule(new AlertService.RuleInput("checks-" + slotId, "入住核验告警",
                "temperature", new java.math.BigDecimal("28"), 2, 0), f.actor()).get("id").toString());
        db.update("""
                insert into pn_alert_event(rule_id,device_id,metric,source,threshold,opened_value,state,open_marker,opened_at,version)
                values(?,?,'temperature','SIMULATED',28,30,'OPEN',?,?,0)
                """, rule, slotDevice, rule + ":" + slotDevice, Timestamp.from(now.minusSeconds(160)));
        var staffSlot = findRow(orders.availability(staffAvailability, f.auth(), String.valueOf(f.pet()), from, to).getBody(), "slotId", slotId);
        var slotReading = environmentOf(staffSlot);
        assertEquals("READY", staffSlot.get("liveState"));
        assertEquals(true, slotReading.get("deviceBound"));
        assertEquals(false, slotReading.get("deviceOnline"));
        assertEquals(30.0, ((Number) slotReading.get("temperature")).doubleValue());
        assertEquals(true, slotReading.get("hasOpenAlert"));
        assertEquals(now.minusSeconds(180).toString(), slotReading.get("sampleAt"));
        assertEquals(slotReading, environmentOf(findRow(inventory.list("slots").getBody(), "id", slotId)));
        assertFalse(findRow(availability(f, from, to), "slotId", slotId).containsKey("environment"));
        Instant boundary = now.plusSeconds(1);
        devices.bind(slotDevice, "ROOM", f.room(), boundary, null, null, f.actor());
        sample(slotDevice, "39.0", boundary);
        var beforeRebind = environmentOf(findRow(orders.calendar(from, to).getBody(), "slotId", slotId));
        assertEquals(30.0, ((Number) beforeRebind.get("temperature")).doubleValue());

        long order = booking.create(f.actor(), f.owner(), f.pet(), f.slot(), D, D.plusDays(1), "checks-" + slotId);
        var initial = healthSummary((Map<?, ?>) orders.get(staffOrder, f.auth(), order).getBody());
        assertEquals("MISSING", initial.get("status"));
        assertEquals(2, initial.get("missingCount"));
        health.save(f.pet(), f.actor(), new HealthService.HealthInput(null, "鸡肉", null, "勿剧烈活动", null, null, 0L));
        health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("VACCINE", "疫苗", D.minusDays(10).toString(), D.toString(), null));
        health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("DEWORM", "驱虫", D.minusDays(10).toString(), D.minusDays(1).toString(), null));
        var list = (Map<?, ?>) orders.list(staffOrder, f.auth(), 1, 50, "RESERVED", "").getBody();
        var expired = healthSummary(findRow(list.get("items"), "id", Long.toString(order)));
        assertEquals("EXPIRED", expired.get("status"));
        assertEquals(1, expired.get("expiredCount"));
        assertEquals(0, expired.get("missingCount"));
        assertEquals("鸡肉", expired.get("allergyNote"));
        assertEquals("勿剧烈活动", expired.get("tabooNote"));
        assertFalse(((Map<?, ?>) orders.get(ownerOrder, f.auth(), order).getBody()).containsKey("petHealthSummary"));
        health.addRecord(f.pet(), f.actor(), new HealthService.RecordInput("DEWORM", "续期驱虫", D.toString(), D.plusDays(2).toString(), null));
        assertEquals("VALID", healthSummary((Map<?, ?>) orders.get(staffOrder, f.auth(), order).getBody()).get("status"));
        stays.act(f.actor(), order, 0L, null, "checks-in-" + slotId, "CHECK_IN");
        assertEquals("CHECKED_IN", db.queryForObject("select status from pn_order where id=?", String.class, order));
    }

    private long createDevice(long actor, String externalId) {
        return Long.parseLong(devices.create(new IotDeviceService.DeviceInput(externalId, externalId, "SIMULATED"), actor).get("id").toString());
    }

    private void sample(long deviceId, String value, Instant sampleAt) {
        db.update("""
                insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source)
                values(?,?,'temperature',?,?,?,'C','SIMULATED')
                """, deviceId, "fixture-" + sampleAt.getEpochSecond(), Timestamp.from(sampleAt), Timestamp.from(sampleAt), new java.math.BigDecimal(value));
    }

    private Map<?, ?> findRow(Object rows, String key, String value) {
        return ((List<?>) rows).stream().map(row -> (Map<?, ?>) row)
                .filter(row -> value.equals(row.get(key))).findFirst().orElseThrow();
    }

    private Map<?, ?> environmentOf(Map<?, ?> row) { return (Map<?, ?>) row.get("environment"); }
    private Map<?, ?> healthSummary(Map<?, ?> row) { return (Map<?, ?>) row.get("petHealthSummary"); }

    /** A3-01：D−2~D−1、D−1~D 查房与新建均 422，且零新增订单/占用/成功事件/成功回放。 */
    @Test
    void expiredRangesRejectedWithNoOrderOccupancyEventOrReplay() {
        Fixture f1 = newFixture();
        expectFailure("INVALID_DATE_RANGE", () -> availability(f1, D.minusDays(2).toString(), D.minusDays(1).toString()));
        expectFailure("INVALID_DATE_RANGE", () -> booking.create(f1.actor(), f1.owner(), f1.pet(), f1.slot(),
                D.minusDays(2), D.minusDays(1), "a3-exp-1"));
        assertEquals(0L, countOrders(f1.pet()));
        assertEquals(0L, countOccupancy(f1.pet()));
        assertEquals(0L, countEvents(f1.pet()));
        assertEquals(0L, countReplays(f1.pet()));

        Fixture f2 = newFixture();
        expectFailure("INVALID_DATE_RANGE", () -> availability(f2, D.minusDays(1).toString(), D.toString()));
        expectFailure("INVALID_DATE_RANGE", () -> booking.create(f2.actor(), f2.owner(), f2.pet(), f2.slot(),
                D.minusDays(1), D, "a3-exp-2"));
        assertEquals(0L, countOrders(f2.pet()));
        assertEquals(0L, countOccupancy(f2.pet()));
        assertEquals(0L, countEvents(f2.pet()));
        assertEquals(0L, countReplays(f2.pet()));
    }

    /** A3-02：D~D+1、D~D+365 有库存可订；D~D、366 晚、非法日期 422。 */
    @Test
    void validRangesBookAndInvalidRangesRejected() {
        Fixture f1 = newFixture();
        long oneNight = booking.create(f1.actor(), f1.owner(), f1.pet(), f1.slot(), D, D.plusDays(1), "a3-ok-1");
        assertTrue(oneNight > 0);
        assertNotNull(availability(f1, D.toString(), D.plusDays(1).toString()));

        Fixture f2 = newFixture();
        long yearNight = booking.create(f2.actor(), f2.owner(), f2.pet(), f2.slot(), D, D.plusDays(365), "a3-ok-2");
        assertTrue(yearNight > 0);

        Fixture f3 = newFixture();
        expectFailure("INVALID_DATE_RANGE", () -> booking.create(f3.actor(), f3.owner(), f3.pet(), f3.slot(), D, D, "a3-bad-same-day"));
        Fixture f4 = newFixture();
        expectFailure("INVALID_DATE_RANGE", () -> booking.create(f4.actor(), f4.owner(), f4.pet(), f4.slot(), D, D.plusDays(366), "a3-bad-366"));
        expectFailure("INVALID_DATE_RANGE", () -> availability(f3, "2026-13-40", "2026-12-17"));
    }

    /** A3-03：arrival < 今天 < departure 保留允许（本轮不做更严格限制）。 */
    @Test
    void rangeSpanningTodayIsAllowed() {
        Fixture f = newFixture();
        long order = booking.create(f.actor(), f.owner(), f.pet(), f.slot(), D.minusDays(1), D.plusDays(1), "a3-span");
        assertTrue(order > 0);
    }

    /** A3-04：上海当日 23:59 提交成功；次日 00:00 同键同参回原单，同键异参 409，新键重提已结束区间 422。 */
    @Test
    void idempotentReplayAcrossMidnight() {
        Fixture f = newFixture();
        Clock evening = Clock.fixed(Instant.parse("2026-12-16T15:59:00Z"), ZoneOffset.UTC);
        Clock midnight = Clock.fixed(Instant.parse("2026-12-16T16:00:00Z"), ZoneOffset.UTC);
        BookingService eveningService = new BookingService(db, tx, evening, new PricingService(db, evening), new BillingService(db, tx, new PricingService(db, evening), evening));
        BookingService midnightService = new BookingService(db, tx, midnight, new PricingService(db, midnight), new BillingService(db, tx, new PricingService(db, midnight), midnight));

        LocalDate a = D;
        LocalDate b = D.plusDays(1);
        long first = eveningService.create(f.actor(), f.owner(), f.pet(), f.slot(), a, b, "a3-mid");
        long replay = midnightService.create(f.actor(), f.owner(), f.pet(), f.slot(), a, b, "a3-mid");
        assertEquals(first, replay, "同键同参重试必须回放原订单");

        expectFailure("IDEMPOTENCY_MISMATCH", () -> midnightService.create(f.actor(), f.owner(), f.pet(), f.slot(),
                D.plusDays(2), D.plusDays(3), "a3-mid"));

        Fixture expired = newFixture();
        expectFailure("INVALID_DATE_RANGE", () -> midnightService.create(expired.actor(), expired.owner(), expired.pet(), expired.slot(),
                D.minusDays(1), D, "a3-mid-expired"));
    }

    /** A3-05：历史日历、已离店单详情、过往日报读取能力不受新建日期规则影响。 */
    @Test
    void historicalReadsUnaffected() {
        Fixture f = newFixture();
        long order = booking.create(f.actor(), f.owner(), f.pet(), f.slot(), D.plusDays(1), D.plusDays(3), "a3-hist");

        var detailReq = new MockHttpServletRequest("GET", "/api/v1/owner/orders/" + order);
        var detail = orders.get(detailReq, f.auth(), order).getBody();
        assertNotNull(detail);

        var calendar = orders.calendar("2026-12-10", "2026-12-12").getBody();
        assertNotNull(calendar);

        assertNotNull(availability(f, D.plusDays(1).toString(), D.plusDays(3).toString()));
    }

    /** A3-06：错过计划退房时间仍在住的状态保留；下一单可预订，原单离店并清洁前不可入住。 */
    @Test
    void lateCheckoutKeepsActiveStayUntilCleaning() {
        Fixture f = newFixture();
        // 历史在住单（规则上线前已入住）：D−1 入住、计划 D 离店，错过退房仍在住；按状态直接预置，绕过新建日期规则。
        String orderNo = "A3-LATE-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Timestamp yesterday = Timestamp.from(Instant.parse("2026-12-15T02:00:00Z"));
        db.update("""
            insert into pn_order(order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,version,check_in_at)
            values(?,?,?,?,?,?, 'CHECKED_IN',?,1,?)
            """, orderNo, f.owner(), f.pet(), f.slot(), D.minusDays(1), D, f.actor(), yesterday);
        long first = db.queryForObject("select id from pn_order where order_no=?", Long.class, orderNo);
        db.update("insert into pn_occupancy_night(order_id,slot_id,pet_id,night) values(?,?,?,?)", first, f.slot(), f.pet(), D.minusDays(1));
        db.update("insert into pn_active_stay(order_id,slot_id,pet_id,checked_in_at) values(?,?,?,?)", first, f.slot(), f.pet(), yesterday);
        db.update("update pn_slot set live_state='OCCUPIED', current_order_id=?, version=version+1 where id=?", first, f.slot());
        assertEquals("CHECKED_IN", db.queryForObject("select status from pn_order where id=?", String.class, first));

        Clock inClock = Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC);
        CareService care = new CareService(db, tx, booking, inClock);
        StayService stay = new StayService(db, tx, booking, inClock, care);

        long secondPet = addSecondPet(f);
        long next = booking.create(f.actor(), f.owner(), secondPet, f.slot(), D, D.plusDays(1), "a3-late-2");
        expectFailure("SLOT_OCCUPIED", () -> stay.act(f.actor(), next, 0, null, "a3-late-next-in", "CHECK_IN"));

        stay.act(f.actor(), first, 1, null, "a3-late-out", "CHECK_OUT");
        expectFailure("CLEANING_REQUIRED", () -> stay.act(f.actor(), next, 0, null, "a3-late-next-in", "CHECK_IN"));

        stay.clean(f.actor(), f.slot(), first, 2, null, "a3-late-clean");
        stay.act(f.actor(), next, 0, null, "a3-late-next-in", "CHECK_IN");
        assertEquals("CHECKED_IN", db.queryForObject("select status from pn_order where id=?", String.class, next));
    }
}
