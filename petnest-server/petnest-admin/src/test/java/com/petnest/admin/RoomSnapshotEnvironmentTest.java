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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A1 验收：订单入住时刻的房间快照保护历史环境数据归属。
 * 用例优先走真实 StayService.act 入住产生快照；覆盖任务书 §3.3 A1-01～05 的 H2 可验证部分。
 */
@SpringBootTest
@Transactional
@Import(RoomSnapshotEnvironmentTest.TimeConfig.class)
class RoomSnapshotEnvironmentTest {
    private static final Instant IN = Instant.parse("2026-12-16T02:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 16);

    /** 固定门店时钟，使 @Autowired BookingService 的“今天”与入住时刻一致，不依赖运行当天。 */
    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary Clock reviewClock() { return Clock.fixed(IN, ZoneOffset.UTC); }
    }

    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired BookingService booking;
    @Autowired InventoryController inventory;

    private String tag;
    private long actor, owner, pet, roomType, room, slot;

    @BeforeEach
    void setup() {
        tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','测试员工','STAFF')", "rs-staff-" + tag);
        actor = db.queryForObject("select id from pn_account where username=?", Long.class, "rs-staff-" + tag);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','测试主人','OWNER')", "rs-owner-" + tag);
        long ownerAccount = db.queryForObject("select id from pn_account where username=?", Long.class, "rs-owner-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", ownerAccount, "rs-owner-" + tag);
        owner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, ownerAccount);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'RS','DOG',?,?)", owner, actor, actor);
        pet = db.queryForObject("select id from pn_pet where owner_id=?", Long.class, owner);
        db.update("insert into pn_room_type(code,name,active,base_price_cents) values(?,'RS 房型',true,10000)", "RST-" + tag);
        roomType = db.queryForObject("select id from pn_room_type where code=?", Long.class, "RST-" + tag);
        db.update("insert into pn_room_type_species values(?,'DOG')", roomType);
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,'RS 房间',true,?)", "RSR-" + tag, roomType);
        room = db.queryForObject("select id from pn_room where code=?", Long.class, "RSR-" + tag);
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", "RSS-" + tag, room);
        slot = db.queryForObject("select id from pn_slot where code=?", Long.class, "RSS-" + tag);
    }

    private long createRoom(String code) {
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,?,'true',?)", code, code, roomType);
        return db.queryForObject("select id from pn_room where code=?", Long.class, code);
    }

    private long createSlot(long roomId, String code) {
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", code, roomId);
        return db.queryForObject("select id from pn_slot where code=?", Long.class, code);
    }

    private long secondPet(String suffix) {
        String name = "RS2-" + suffix;
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,?, 'DOG',?,?)", owner, name, actor, actor);
        return db.queryForObject("select id from pn_pet where owner_id=? and name=?", Long.class, owner, name);
    }

    private long device(String externalId, String source) {
        db.update("insert into pn_device(external_id,name,source,enabled,created_by) values(?,?,?,true,?)", externalId, externalId, source, actor);
        return db.queryForObject("select id from pn_device where source=? and external_id=?", Long.class, source, externalId);
    }

    private void bind(long deviceId, String targetType, long targetId) {
        db.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,created_by) values(?,?,?,?,?)",
                deviceId, targetType, targetId, Timestamp.from(Instant.parse("2020-01-01T00:00:00Z")), actor);
    }

    private void telemetry(long deviceId, String eventId, String value, Instant at) {
        db.update("insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source) values(?,?,'temperature',?,?,?,'C','SIMULATED')",
                deviceId, eventId, Timestamp.from(at), Timestamp.from(at), new BigDecimal(value));
    }

    private StayService staysAt(Instant instant) {
        Clock c = Clock.fixed(instant, ZoneOffset.UTC);
        return new StayService(db, tx, booking, c, new CareService(db, tx, booking, c));
    }

    private long book() {
        return booking.create(actor, owner, pet, slot, DAY, DAY.plusDays(2), "rs-book-" + tag + "-" + UUID.randomUUID());
    }

    private void checkIn(long order, Instant at, String key) {
        staysAt(at).act(actor, order, 0, null, key, "CHECK_IN");
    }

    private void checkOut(long order, Instant at, String key) {
        staysAt(at).act(actor, order, 1, null, key, "CHECK_OUT");
    }

    private void clean(long slotId, long order, Instant at, String key) {
        long version = db.queryForObject("select version from pn_slot where id=?", Long.class, slotId);
        staysAt(at).clean(actor, slotId, order, version, null, key);
    }

    private IotEnvironmentService envAt(Instant at) {
        return new IotEnvironmentService(db, Clock.fixed(at, ZoneOffset.UTC));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> points(Map<String, Object> data) {
        return (List<Map<String, Object>>) data.get("points");
    }

    /** A1-01：房位从 A 改挂到 B 后，原单读数与设备来源不变，绝不出现 B 的读数。 */
    @Test
    void roomSnapshotKeptAfterSlotMoved() {
        Instant IN = Instant.parse("2026-12-16T02:00:00Z");
        Instant OUT = Instant.parse("2026-12-16T03:00:00Z");
        long order = book();
        checkIn(order, IN, "rs-in-1");
        checkOut(order, OUT, "rs-out-1");
        clean(slot, order, OUT.plusSeconds(60), "rs-clean-1");

        long otherRoom = createRoom("RSR2-" + tag);
        long d1 = device("rs-d1-" + tag, "SIMULATED");
        bind(d1, "ROOM", room);
        telemetry(d1, "e1", "21.0", IN.plusSeconds(1800));
        long d2 = device("rs-d2-" + tag, "SIMULATED");
        bind(d2, "ROOM", otherRoom);
        telemetry(d2, "e2", "29.0", IN.plusSeconds(1800));

        var before = envAt(OUT.plusSeconds(10)).query(order, owner, "temperature", IN, OUT);
        assertEquals("OK", before.get("status"));
        var beforePts = points(before);
        assertEquals(1, beforePts.size());
        assertEquals(21.0, ((Number) beforePts.get(0).get("value")).doubleValue(), 0.001);
        assertEquals(String.valueOf(room), before.get("snapshotRoom"));

        long version = db.queryForObject("select version from pn_slot where id=?", Long.class, slot);
        var moved = inventory.update("slots", slot,
                new InventoryController.Input("RSS-" + tag, null, null, null, otherRoom, true, version, null, null));
        assertEquals(200, moved.getStatusCode().value());

        var after = envAt(OUT.plusSeconds(10)).query(order, owner, "temperature", IN, OUT);
        assertEquals("OK", after.get("status"));
        var afterPts = points(after);
        assertEquals(1, afterPts.size());
        assertEquals(21.0, ((Number) afterPts.get(0).get("value")).doubleValue(), 0.001);
        assertEquals(String.valueOf(room), after.get("snapshotRoom"));
    }

    /** A1-02：同房重叠订单的房间级采样互不可见；非重叠时间正常；事后另一房位被移动不改变判定。 */
    @Test
    void sharedRoomSamplesHiddenAcrossOverlap() {
        Instant IN1 = Instant.parse("2026-12-16T02:00:00Z");
        Instant OUT1 = Instant.parse("2026-12-16T05:00:00Z");
        Instant IN2 = Instant.parse("2026-12-16T03:00:00Z");
        Instant OUT2 = Instant.parse("2026-12-16T04:00:00Z");

        long slot2 = createSlot(room, "RSS2-" + tag);
        long pet2 = secondPet("shared");
        long order1 = book();
        long order2 = booking.create(actor, owner, pet2, slot2, DAY, DAY.plusDays(2), "rs-book2-" + tag);
        checkIn(order1, IN1, "rs-s-in1");
        checkIn(order2, IN2, "rs-s-in2");
        checkOut(order2, OUT2, "rs-s-out2");
        clean(slot2, order2, OUT2.plusSeconds(30), "rs-s-clean2");
        checkOut(order1, OUT1, "rs-s-out1");

        long d = device("rs-s-d-" + tag, "SIMULATED");
        bind(d, "ROOM", room);
        telemetry(d, "e-only-1", "21.0", IN1.plusSeconds(1800)); // 02:30 仅 O1
        telemetry(d, "e-shared", "22.0", IN2.plusSeconds(1800)); // 03:30 重叠共享
        telemetry(d, "e-only-1b", "23.0", OUT2.plusSeconds(1800)); // 04:30 仅 O1

        var q1 = envAt(OUT1.plusSeconds(10)).query(order1, owner, "temperature", IN1, OUT1);
        assertEquals("OK", q1.get("status"));
        var p1 = points(q1);
        assertEquals(2, p1.size());
        assertEquals("2026-12-16T02:30:00Z", p1.get(0).get("sampleAt"));
        assertEquals("2026-12-16T04:30:00Z", p1.get(1).get("sampleAt"));

        var q2 = envAt(OUT1.plusSeconds(10)).query(order2, owner, "temperature", IN2, OUT2);
        assertEquals("NO_DATA", q2.get("status"));
        assertEquals(2, envAt(OUT1.plusSeconds(10)).dailySummary(order1, DAY).sampleCount());
        assertEquals("NO_DATA", envAt(OUT1.plusSeconds(10)).dailySummary(order2, DAY).status());

        // 事后把 S2 改挂到第三间房；共享样本仍按快照判定不可见，非重叠样本不变。
        long thirdRoom = createRoom("RSR3-" + tag);
        long v2 = db.queryForObject("select version from pn_slot where id=?", Long.class, slot2);
        var moved = inventory.update("slots", slot2,
                new InventoryController.Input("RSS2-" + tag, null, null, null, thirdRoom, true, v2, null, null));
        assertEquals(200, moved.getStatusCode().value());

        var q1After = envAt(OUT1.plusSeconds(10)).query(order1, owner, "temperature", IN1, OUT1);
        var p1After = points(q1After);
        assertEquals(2, p1After.size());
        assertEquals("2026-12-16T02:30:00Z", p1After.get(0).get("sampleAt"));
        assertEquals("2026-12-16T04:30:00Z", p1After.get(1).get("sampleAt"));
    }

    /** A1-03：旧单缺快照时房间级不误归属，直接绑定房位的合法采样仍返回，接口无 500。 */
    @Test
    void missingSnapshotKeepsSlotSamplesWithoutMisattribution() {
        Instant IN = Instant.parse("2026-12-16T02:00:00Z");
        Instant OUT = Instant.parse("2026-12-16T03:00:00Z");
        long order = book();
        // 模拟 V11 之前的历史在住单：直接置为已离店，故意留空 check_in_room_id。
        db.update("update pn_order set status='CHECKED_OUT',check_in_at=?,check_out_at=?,check_in_room_id=null where id=?",
                Timestamp.from(IN), Timestamp.from(OUT), order);

        long roomD = device("rs-room-" + tag, "SIMULATED");
        bind(roomD, "ROOM", room);
        telemetry(roomD, "room-e", "21.0", IN.plusSeconds(1800));
        long slotD = device("rs-slot-" + tag, "SIMULATED");
        bind(slotD, "SLOT", slot);
        telemetry(slotD, "slot-e", "0", IN.plusSeconds(1800));

        var data = envAt(OUT.plusSeconds(10)).query(order, owner, "temperature", IN, OUT);
        assertEquals("OK", data.get("status"));
        assertNull(data.get("snapshotRoom"));
        var pts = points(data);
        assertEquals(1, pts.size(), "缺快照时房位级合法采样仍应保留，房间级样本不得误归属");
        assertEquals(0.0, ((Number) pts.get(0).get("value")).doubleValue(), 0.001);
    }

    /** A1-04：入住时刻包含，离店与失效时刻排除，交接空档不归任一单。 */
    @Test
    void stayBoundariesIncludeCheckInExcludeCheckoutAndGap() {
        Instant IN1 = Instant.parse("2026-12-16T02:00:00Z");
        Instant OUT1 = Instant.parse("2026-12-16T03:00:00Z");
        Instant IN2 = Instant.parse("2026-12-16T03:30:00Z");
        long order1 = book();
        checkIn(order1, IN1, "rs-b-in1");
        checkOut(order1, OUT1, "rs-b-out1");
        clean(slot, order1, OUT1.plusSeconds(30), "rs-b-clean1");
        long pet2 = secondPet("boundary");
        long order2 = booking.create(actor, owner, pet2, slot, DAY, DAY.plusDays(2), "rs-b-book2-" + tag);
        checkIn(order2, IN2, "rs-b-in2");

        long d = device("rs-b-d-" + tag, "SIMULATED");
        bind(d, "SLOT", slot);
        telemetry(d, "t-in", "24.0", IN1);                    // 入住时刻包含
        telemetry(d, "t-mid", "24.1", IN1.plusSeconds(1800)); // 在住区间内
        telemetry(d, "t-out", "24.2", OUT1);                  // 离店时刻排除
        telemetry(d, "t-gap", "24.3", OUT1.plusSeconds(900)); // 交接空档不归任一单
        telemetry(d, "t-in2", "24.4", IN2);                   // 下一单入住时刻包含

        var q1 = envAt(IN2.plusSeconds(60)).query(order1, owner, "temperature", IN1, IN2);
        var p1 = points(q1);
        assertEquals(2, p1.size());
        assertEquals("2026-12-16T02:00:00Z", p1.get(0).get("sampleAt"));
        assertEquals("2026-12-16T02:30:00Z", p1.get(1).get("sampleAt"));

        var q2 = envAt(IN2.plusSeconds(60)).query(order2, owner, "temperature", IN1, IN2.plusSeconds(600));
        var p2 = points(q2);
        assertEquals(1, p2.size());
        assertEquals("2026-12-16T03:30:00Z", p2.get(0).get("sampleAt"));
    }

    /** A1-05：两个主人两笔订单同一房位，跨主人 404，零值不丢失。 */
    @Test
    void crossOwnerNotFoundAndZeroValuePreserved() {
        Instant IN = Instant.parse("2026-12-16T02:00:00Z");
        Instant OUT = Instant.parse("2026-12-16T03:00:00Z");
        long order = book();
        checkIn(order, IN, "rs-x-in");
        checkOut(order, OUT, "rs-x-out");

        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','另一主人','OWNER')", "rs-other-" + tag);
        long otherAccount = db.queryForObject("select id from pn_account where username=?", Long.class, "rs-other-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", otherAccount, "rs-other-" + tag);
        long otherOwner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, otherAccount);

        long d = device("rs-x-d-" + tag, "SIMULATED");
        bind(d, "SLOT", slot);
        telemetry(d, "zero", "0", IN.plusSeconds(1800));

        var mine = envAt(OUT.plusSeconds(10)).query(order, owner, "temperature", IN, OUT);
        assertEquals("OK", mine.get("status"));
        var pts = points(mine);
        assertEquals(1, pts.size());
        assertEquals(0.0, ((Number) pts.get(0).get("value")).doubleValue(), 0.001);

        BookingService.Failure err = assertThrows(BookingService.Failure.class,
                () -> envAt(OUT.plusSeconds(10)).query(order, otherOwner, "temperature", IN, OUT));
        assertEquals(404, err.status);
        assertEquals("NOT_FOUND", err.code);
    }

    /** 入住幂等回放返回原单，不重新取值；旧单快照不被离店、清洁或房位编辑回写。 */
    @Test
    void idempotentCheckInReplayKeepsSnapshot() {
        Instant IN = Instant.parse("2026-12-16T02:00:00Z");
        long order = book();
        checkIn(order, IN, "rs-r-in");
        Long snapshot = db.queryForObject("select check_in_room_id from pn_order where id=?", Long.class, order);
        assertEquals(room, snapshot);

        long replayed = staysAt(IN).act(actor, order, 0, null, "rs-r-in", "CHECK_IN");
        assertEquals(order, replayed);
        assertEquals(room, db.queryForObject("select check_in_room_id from pn_order where id=?", Long.class, order));
    }

    @Test
    void dailySummaryClipsShanghaiMidnightStayAndBinding() {
        Instant start = Instant.parse("2026-12-16T16:00:00Z");
        Instant swapped = start.plusSeconds(120);
        Instant left = start.plusSeconds(240);
        long order = book();
        checkIn(order, start.minusSeconds(120), "m3-in");
        checkOut(order, left, "m3-out");

        long d = device("rs-midnight-" + tag, "SIMULATED");
        bind(d, "SLOT", slot);
        db.update("update pn_device_binding set valid_to=? where device_id=?", Timestamp.from(swapped), d);
        long nextSlot = createSlot(room, "RS-next-" + tag);
        db.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,created_by) values(?,'SLOT',?,?,?)",
                d, nextSlot, Timestamp.from(swapped), actor);
        telemetry(d, "before-stay", "9", start.minusSeconds(121));
        telemetry(d, "previous-day", "24", start.minusSeconds(1));
        telemetry(d, "midnight", "22", start);
        telemetry(d, "before-rebind", "26", swapped.minusSeconds(1));
        telemetry(d, "rebind", "99", swapped);
        db.update("""
                insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source)
                values(?,'midnight','humidity',?,?,55,'%','SIMULATED')
                """, d, Timestamp.from(start), Timestamp.from(start));
        long roomDevice = device("rs-out-" + tag, "SIMULATED");
        bind(roomDevice, "ROOM", room);
        telemetry(roomDevice, "checkout", "99", left);
        String ruleCode = "rs-rule-" + tag;
        db.update("insert into pn_alert_rule(code,name,metric,threshold,consecutive_count,cooldown_seconds,created_by) values(?,?,'temperature',25,1,0,?)",
                ruleCode, ruleCode, actor);
        long rule = db.queryForObject("select id from pn_alert_rule where code=?", Long.class, ruleCode);
        db.update("""
                insert into pn_alert_event(rule_id,device_id,metric,source,threshold,opened_value,state,opened_at)
                values(?,?,'temperature','SIMULATED',25,26,'CLOSED',?),
                      (?,?,'temperature','SIMULATED',25,99,'CLOSED',?)
                """, rule, d, Timestamp.from(swapped.minusSeconds(1)), rule, d, Timestamp.from(swapped));

        var env = envAt(left.plusSeconds(10));
        var prior = env.dailySummary(order, DAY);
        assertEquals(1, prior.sampleCount());
        assertNull(prior.avgHumidity());
        var summary = env.dailySummary(order, DAY.plusDays(1));
        assertEquals(3, summary.sampleCount());
        assertEquals(24.0, summary.avgTemperature().doubleValue(), 0.001);
        assertEquals(22.0, summary.minTemperature().doubleValue(), 0.001);
        assertEquals(26.0, summary.maxTemperature().doubleValue(), 0.001);
        assertEquals(55.0, summary.avgHumidity().doubleValue(), 0.001);
        assertEquals(1, summary.alertCount());
        assertEquals("ALERTED", summary.status());

        // 只有告警，没有任何样本时，仍然优先标为缺测。
        db.update("delete from pn_telemetry where device_id=? and sample_at>=?", d, Timestamp.from(start));
        var empty = env.dailySummary(order, DAY.plusDays(1));
        assertFalse(empty.hasData());
        assertEquals(0, empty.sampleCount());
        assertEquals(1, empty.alertCount());
        assertEquals("NO_DATA", empty.status());
        assertNull(empty.avgTemperature());
        assertNull(empty.avgHumidity());
    }

    @Test
    void dailySummaryUsesAllRawSamplesAndDeduplicatesRestoredTelemetry() {
        long order = book();
        checkIn(order, IN, "m3-bulk-in");
        var d = device("rs-bulk-" + tag, "SIMULATED");
        bind(d, "SLOT", slot);
        bind(d, "SLOT", slot);
        Instant later = IN.plusSeconds(1);
        var rows = java.util.stream.IntStream.range(0, IotEnvironmentService.MAX_POINTS)
                .mapToObj(i -> new Object[]{d, "bulk-" + i, Timestamp.from(IN), Timestamp.from(IN)}).toList();
        db.batchUpdate("""
                insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source)
                values(?,?,'temperature',?,?,20,'C','SIMULATED')
                """, rows);
        telemetry(d, "last", "80", later);
        db.update("""
                insert into pn_telemetry_archive(id,device_id,event_id,metric,sample_at,received_at,reading_value,unit,source)
                select id+100000,device_id,event_id,metric,sample_at,received_at,reading_value,unit,source
                from pn_telemetry where device_id=? and event_id='last'
                """, d);
        telemetry(d, "archived-only", "40", later);
        db.update("""
                insert into pn_telemetry_archive(id,device_id,event_id,metric,sample_at,received_at,reading_value,unit,source)
                select id,device_id,event_id,metric,sample_at,received_at,reading_value,unit,source
                from pn_telemetry where device_id=? and event_id='archived-only'
                """, d);
        db.update("delete from pn_telemetry where device_id=? and event_id='archived-only'", d);

        var env = envAt(IN.plusSeconds(100));
        var summary = env.dailySummary(order, DAY);
        assertEquals("NORMAL", summary.status());
        assertEquals(5002, summary.sampleCount());
        assertEquals(80.0, summary.maxTemperature().doubleValue(), 0.001);
        assertEquals(100120.0 / 5002, summary.avgTemperature().doubleValue(), 0.001);
        var trend = env.query(order, owner, "temperature", IN, IN.plusSeconds(100));
        assertEquals(IotEnvironmentService.MAX_POINTS, points(trend).size());
        assertEquals(true, trend.get("truncated"));
        var laterOnly = env.query(order, owner, "temperature", later, later.plusSeconds(1));
        assertEquals(2, points(laterOnly).size());
    }
}
