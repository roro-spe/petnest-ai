package com.petnest.admin;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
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

// Copy into the same test package as IotServiceTest. These tests assert desired behavior.
@SpringBootTest
@Transactional
@Import(PetNestRegressionTest.TimeConfig.class)
class PetNestRegressionTest {
    private static final Instant IN = Instant.parse("2026-12-16T02:00:00Z");
    private static final Instant OUT = IN.plusSeconds(3600);

    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary Clock reviewClock() { return Clock.fixed(IN, ZoneOffset.UTC); }
    }

    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired BookingService booking;
    @Autowired BookingController orders;
    @Autowired InventoryController inventory;
    @Autowired StayService stays;
    private final IotServiceTest f = new IotServiceTest();
    private UsernamePasswordAuthenticationToken ownerAuth;

    @BeforeEach void setup() {
        f.db = db;
        f.tx = tx;
        f.setup();
        ownerAuth = new UsernamePasswordAuthenticationToken("iot-owner-" + f.tag, null);
    }

    private void roomSample(long room, int temperature) {
        String name = "probe-" + f.tag + "-" + room;
        db.update("insert into pn_device(external_id,name,source,enabled,created_by) values(?,?,'SIMULATED',true,?)",
                name, name, f.actor);
        long device = db.queryForObject("select id from pn_device where external_id=? and source='SIMULATED'",
                Long.class, name);
        db.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,created_by) values(?,'ROOM',?,?,?)",
                device, room, Timestamp.from(IN), f.actor);
        var time = Timestamp.from(IN.plusSeconds(1800));
        db.update("insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source) values(?,?,'temperature',?,?,?,'C','SIMULATED')",
                device, name, time, time, BigDecimal.valueOf(temperature));
    }

    private void assertOriginalReading(long order) {
        var env = new IotEnvironmentService(db, Clock.fixed(OUT.plusSeconds(10), ZoneOffset.UTC));
        var data = env.query(order, f.owner, "temperature", IN, OUT);
        var points = (List<?>) data.get("points");
        assertEquals(1, points.size(), "Expected exactly one visible sample");
        var point = (Map<?, ?>) points.get(0);
        assertEquals(21.0, ((Number) point.get("value")).doubleValue(), 0.001,
                "A closed order must keep the original room reading");
    }

    @Test void roomHistorySurvivesSlotMove() {
        long order = booking.create(f.actor, f.owner, f.pet, f.slot, f.day, f.day.plusDays(2), "probe-book");
        stays.act(f.actor, order, 0, null, "probe-in", "CHECK_IN");
        var later = Clock.fixed(OUT, ZoneOffset.UTC);
        var checkout = new StayService(db, tx, booking, later, new CareService(db, tx, booking, later));
        checkout.act(f.actor, order, 1, null, "probe-out", "CHECK_OUT");
        checkout.clean(f.actor, f.slot, order, 2, null, "probe-clean");
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,'second',true,?)",
                "other-" + f.tag, f.roomType);
        long other = db.queryForObject("select id from pn_room where code=?", Long.class, "other-" + f.tag);
        roomSample(f.room, 21);
        roomSample(other, 29);
        assertOriginalReading(order);
        var result = inventory.update("slots", f.slot,
                new InventoryController.Input("P7S-" + f.tag, null, null, null, other, true, 3L, null, null));
        assertEquals(200, result.getStatusCode().value());
        assertOriginalReading(order);
    }

    @Test void inactiveRoomCannotAdvertiseFreeSlot() {
        db.update("update pn_room set active=false where id=?", f.room);
        var req = new MockHttpServletRequest("GET", "/api/v1/owner/availability");
        String start = f.day.plusDays(1).toString();
        String end = f.day.plusDays(2).toString();
        var available = (List<?>) orders.availability(req, ownerAuth, "" + f.pet, start, end).getBody();
        assertFalse(available.stream().anyMatch(row -> ("" + f.slot).equals(((Map<?, ?>) row).get("slotId"))));
        var calendar = (List<?>) orders.calendar(start, end).getBody();
        var slot = calendar.stream().map(row -> (Map<?, ?>) row)
                .filter(row -> ("" + f.slot).equals(row.get("slotId"))).findFirst().orElseThrow();
        var day = (Map<?, ?>) ((List<?>) slot.get("dates")).get(0);
        assertTrue(Boolean.FALSE.equals(slot.get("salesEnabled")) || Boolean.FALSE.equals(slot.get("enabled"))
                || "DISABLED".equals(day.get("status")), "Calendar must expose the parent room closure");
    }

    @Test void expiredOwnerBookingMustBeRejected() {
        var req = new MockHttpServletRequest("POST", "/api/v1/owner/orders");
        var body = new BookingController.Create(null, "" + f.pet, "" + f.slot, "2020-01-01", "2020-01-02");
        var error = assertThrows(BookingService.Failure.class, () -> orders.create(req, ownerAuth, "probe-old", body));
        assertEquals(422, error.status);
        assertEquals("INVALID_DATE_RANGE", error.code);
        assertEquals(0L, db.queryForObject("select count(*) from pn_order where pet_id=?", Long.class, f.pet));
        assertEquals(0L, db.queryForObject("select count(*) from pn_occupancy_night where pet_id=?", Long.class, f.pet));
    }
}
