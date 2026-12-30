package com.petnest.admin;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A2 后端可验证部分：日历以房位+房间+房型三级启用综合判定可售（salesEnabled），
 * 并给出停用来源（disabledReason）；现场状态与逐晚占用独立表达。
 * 控制器与服务一律 @Autowired 注入，不直接 new（A3 会调整构造器加 Clock）。
 */
@SpringBootTest
@Transactional
class CalendarSalesEnabledTest {
    private static final LocalDate START = LocalDate.of(2030, 1, 1);
    private static final LocalDate END = START.plusDays(2);

    private record Fixture(long typeId, long roomId, long slotId, long petId, long ownerId,
                           long actorId, UsernamePasswordAuthenticationToken auth) {}

    @Autowired JdbcTemplate db;
    @Autowired BookingService booking;
    @Autowired BookingController orders;

    private Fixture fixture(String petSpecies) {
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','测试员工','STAFF')", "a2-staff-" + tag);
        long actorId = db.queryForObject("select id from pn_account where username=?", Long.class, "a2-staff-" + tag);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','测试主人','OWNER')", "a2-owner-" + tag);
        long ownerAccount = db.queryForObject("select id from pn_account where username=?", Long.class, "a2-owner-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", ownerAccount, "a2-owner-" + tag);
        long ownerId = db.queryForObject("select id from pn_owner where account_id=?", Long.class, ownerAccount);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'A2',?,?,?)", ownerId, petSpecies, actorId, actorId);
        long petId = db.queryForObject("select id from pn_pet where owner_id=?", Long.class, ownerId);
        db.update("insert into pn_room_type(code,name,active,base_price_cents) values(?,'A2 房型',true,10000)", "a2-type-" + tag);
        long typeId = db.queryForObject("select id from pn_room_type where code=?", Long.class, "a2-type-" + tag);
        db.update("insert into pn_room_type_species values(?,'DOG')", typeId);
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,'A2 房间',true,?)", "a2-room-" + tag, typeId);
        long roomId = db.queryForObject("select id from pn_room where code=?", Long.class, "a2-room-" + tag);
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", "a2-slot-" + tag, roomId);
        long slotId = db.queryForObject("select id from pn_slot where code=?", Long.class, "a2-slot-" + tag);
        return new Fixture(typeId, roomId, slotId, petId, ownerId, actorId,
                new UsernamePasswordAuthenticationToken("a2-owner-" + tag, null));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> calendarRow(long slotId) {
        var body = (List<?>) orders.calendar(START.toString(), END.toString()).getBody();
        return (Map<String, Object>) body.stream()
                .map(row -> (Map<?, ?>) row)
                .filter(row -> String.valueOf(row.get("slotId")).equals(String.valueOf(slotId)))
                .findFirst().orElseThrow();
    }

    private List<String> availableSlotIds(Fixture f) {
        var req = new MockHttpServletRequest("GET", "/api/v1/owner/availability");
        var body = (List<?>) orders.availability(req, f.auth(), String.valueOf(f.petId()), START.toString(), END.toString()).getBody();
        List<String> ids = new ArrayList<>();
        for (Object row : body) ids.add(String.valueOf(((Map<?, ?>) row).get("slotId")));
        return ids;
    }

    private List<String> nightStatuses(Map<String, Object> row) {
        List<String> statuses = new ArrayList<>();
        for (Object day : (List<?>) row.get("dates")) statuses.add(String.valueOf(((Map<?, ?>) day).get("status")));
        return statuses;
    }

    @Test
    void disabledTypeRoomSlotAreNotSalesEnabled() {
        // A2-01：分别停用房型 / 房间 / 房位，日历均不可售，查房排除。
        Fixture type = fixture("DOG");
        db.update("update pn_room_type set active=false where id=?", type.typeId());
        Fixture room = fixture("DOG");
        db.update("update pn_room set active=false where id=?", room.roomId());
        Fixture slot = fixture("DOG");
        db.update("update pn_slot set enabled=false where id=?", slot.slotId());

        for (Fixture f : List.of(type, room, slot)) {
            var row = calendarRow(f.slotId());
            assertEquals(Boolean.FALSE, row.get("salesEnabled"), "停用层级不得对外标可订");
            assertTrue(availableSlotIds(f).isEmpty(), "停用房位不得出现在查房结果");
        }
        assertEquals("ROOM_TYPE_DISABLED", calendarRow(type.slotId()).get("disabledReason"));
        assertEquals("ROOM_DISABLED", calendarRow(room.slotId()).get("disabledReason"));
        assertEquals("SLOT_DISABLED", calendarRow(slot.slotId()).get("disabledReason"));
    }

    @Test
    void enabledFreeMatchingSpeciesIsAvailable() {
        // A2-02：全启用、空闲、物种匹配 → 日历未占用，查房可查到。
        Fixture f = fixture("DOG");
        var row = calendarRow(f.slotId());
        assertEquals(Boolean.TRUE, row.get("salesEnabled"));
        assertEquals("", row.get("disabledReason"));
        assertTrue(nightStatuses(row).stream().allMatch("AVAILABLE"::equals));
        assertTrue(availableSlotIds(f).contains(String.valueOf(f.slotId())));
    }

    @Test
    void speciesMismatchOnlyShowsObjectiveOccupancy() {
        // A2-03：全启用但物种不符 → 日历只表达客观占用（不含物种承诺），查房排除。
        Fixture f = fixture("CAT");
        var row = calendarRow(f.slotId());
        assertEquals(Boolean.TRUE, row.get("salesEnabled"), "未选宠时日历不做物种适配承诺");
        assertTrue(nightStatuses(row).stream().allMatch("AVAILABLE"::equals));
        assertFalse(availableSlotIds(f).contains(String.valueOf(f.slotId())));
    }

    @Test
    void cleaningSlotFutureNightsStillSellable() {
        // A2-04：当前待清洁，未来日期空闲 → 日历显示待清洁，未来晚仍标可订，未清洁不得入住由入住环节把守。
        Fixture f = fixture("DOG");
        db.update("update pn_slot set live_state='CLEANING' where id=?", f.slotId());
        var row = calendarRow(f.slotId());
        assertEquals("CLEANING", row.get("liveState"));
        assertEquals(Boolean.TRUE, row.get("salesEnabled"));
        assertTrue(nightStatuses(row).stream().allMatch("AVAILABLE"::equals), "现场待清洁不得直接判为未来日期不可售");
    }

    @Test
    void disabledAfterCheckupBecomesNotSalesEnabled() {
        // A2-05：查房后另一店员停用 → 刷新日历后不可售（事务内加锁复核属 A3 范围，此处只验日历/查房侧）。
        Fixture f = fixture("DOG");
        assertTrue(availableSlotIds(f).contains(String.valueOf(f.slotId())));
        db.update("update pn_room set active=false where id=?", f.roomId());
        var row = calendarRow(f.slotId());
        assertEquals(Boolean.FALSE, row.get("salesEnabled"));
        assertEquals("ROOM_DISABLED", row.get("disabledReason"));
        assertFalse(availableSlotIds(f).contains(String.valueOf(f.slotId())));
    }

    @Test
    void cancelReleasesOnlyThatOrderNights() {
        // A2-06：取消仅释放该单对应日期；其他订单占用不受影响，同房位可重新预订。
        Fixture a = fixture("DOG");
        Fixture b = fixture("DOG");
        long orderA = booking.create(a.actorId(), a.ownerId(), a.petId(), a.slotId(), START, END, "a2-cancel-a");
        booking.create(b.actorId(), b.ownerId(), b.petId(), b.slotId(), START, END, "a2-cancel-b");

        var beforeA = calendarRow(a.slotId());
        assertTrue(nightStatuses(beforeA).stream().allMatch("RESERVED"::equals));
        var beforeB = calendarRow(b.slotId());
        assertTrue(nightStatuses(beforeB).stream().allMatch("RESERVED"::equals));

        booking.cancel(a.actorId(), null, orderA, 0L, "测试取消", "a2-cancel-a");
        var afterA = calendarRow(a.slotId());
        assertTrue(nightStatuses(afterA).stream().allMatch("AVAILABLE"::equals), "取消后该单日期必须释放");
        var afterB = calendarRow(b.slotId());
        assertTrue(nightStatuses(afterB).stream().allMatch("RESERVED"::equals), "取消不得影响其他订单占用");

        long rebookA = booking.create(a.actorId(), a.ownerId(), a.petId(), a.slotId(), START, END, "a2-rebook-a");
        var rebook = calendarRow(a.slotId());
        assertTrue(nightStatuses(rebook).stream().allMatch("RESERVED"::equals), "释放后同房位可以重新预订");
        assertNotEquals(orderA, rebookA);
    }
}
