package com.petnest.admin;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Import(BillingConcurrencyTest.TimeConfig.class)
class BillingConcurrencyTest {
    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary Clock raceClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
    }

    static final LocalDate D = LocalDate.of(2026, 12, 16);
    @Autowired JdbcTemplate db;
    @Autowired BookingService booking;
    @Autowired BillingService billing;

    private record F(long actor, long owner, long pet, long slot) {}

    private F fixture() {
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','C 员工','STAFF')", "c-staff-" + tag);
        long actor = db.queryForObject("select id from pn_account where username=?", Long.class, "c-staff-" + tag);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','C 主人','OWNER')", "c-owner-" + tag);
        long ownerAccount = db.queryForObject("select id from pn_account where username=?", Long.class, "c-owner-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", ownerAccount, "c-owner-" + tag);
        long owner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, ownerAccount);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'C','RABBIT',?,?)", owner, actor, actor);
        long pet = db.queryForObject("select id from pn_pet where owner_id=?", Long.class, owner);
        db.update("insert into pn_room_type(code,name,active,base_price_cents) values(?,'C 房型',true,10000)", "c-type-" + tag);
        long type = db.queryForObject("select id from pn_room_type where code=?", Long.class, "c-type-" + tag);
        db.update("insert into pn_room_type_species values(?,'RABBIT')", type);
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,'C 房间',true,?)", "c-room-" + tag, type);
        long room = db.queryForObject("select id from pn_room where code=?", Long.class, "c-room-" + tag);
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", "c-slot-" + tag, room);
        long slot = db.queryForObject("select id from pn_slot where code=?", Long.class, "c-slot-" + tag);
        return new F(actor, owner, pet, slot);
    }

    @Test
    void concurrentDoublePayOnlyOneSucceeds() throws Exception {
        F f = fixture();
        long order = booking.create(f.actor(), f.owner(), f.pet(), f.slot(), D.plusDays(1), D.plusDays(2), "race-pay-book");
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> {
                start.await();
                try { billing.pay(f.actor(), f.owner(), order, 10000L, "pay-a", "race-a"); return true; }
                catch (BookingService.Failure e) { return false; }
            });
            var b = pool.submit(() -> {
                start.await();
                try { billing.pay(f.actor(), f.owner(), order, 10000L, "pay-b", "race-b"); return true; }
                catch (BookingService.Failure e) { return false; }
            });
            start.countDown();
            boolean okA = a.get(15, TimeUnit.SECONDS), okB = b.get(15, TimeUnit.SECONDS);
            assertTrue(okA ^ okB, "两次支付只能成功一次");
            assertEquals(1, db.queryForObject("select count(*) from pn_payment_transaction where order_id=? and txn_type='PAYMENT'", Integer.class, order));
            assertEquals(10000L, db.queryForObject("select coalesce(sum(amount_cents),0) from pn_payment_transaction where order_id=? and txn_type='PAYMENT'", Long.class, order));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentCancelAndPayStaysConsistent() throws Exception {
        F f = fixture();
        long order = booking.create(f.actor(), f.owner(), f.pet(), f.slot(), D.plusDays(3), D.plusDays(4), "race-cancel-book");
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var pay = pool.submit(() -> {
                start.await();
                try { billing.pay(f.actor(), f.owner(), order, 10000L, "pay-race", "race-cancel-pay"); return true; }
                catch (BookingService.Failure e) { return false; }
            });
            var cancel = pool.submit(() -> {
                start.await();
                try { booking.cancel(f.actor(), f.owner(), order, 0, "并发取消", "race-cancel"); return true; }
                catch (BookingService.Failure e) { return false; }
            });
            start.countDown();
            pay.get(15, TimeUnit.SECONDS);
            assertTrue(cancel.get(15, TimeUnit.SECONDS), "取消应成功");
            assertEquals("CANCELLED", db.queryForObject("select status from pn_order where id=?", String.class, order));
            long paid = db.queryForObject("select coalesce(sum(amount_cents),0) from pn_payment_transaction where order_id=? and txn_type='PAYMENT'", Long.class, order);
            long refunded = db.queryForObject("select coalesce(sum(amount_cents),0) from pn_payment_transaction where order_id=? and txn_type='REFUND'", Long.class, order);
            assertTrue(paid == 0 || paid == 10000);
            assertTrue(refunded <= paid, "累计退款不能超过实收");
            assertEquals(paid, refunded, "满 48 小时全额退款");
        } finally {
            pool.shutdownNow();
        }
    }
}
