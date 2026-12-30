package com.petnest.admin;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
@Import(BillingServiceTest.TimeConfig.class)
class BillingServiceTest {
    @TestConfiguration
    static class TimeConfig {
        @Bean @Primary Clock billingClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
    }

    static final LocalDate D = LocalDate.of(2026, 12, 16);
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;
    @Autowired BookingService booking;
    @Autowired BillingService billing;
    @Autowired PricingService pricing;
    @Autowired StayService stays;
    @Autowired PricingController pricingAdmin;
    @Autowired BillingController billingController;

    record F(long actor, long owner, long pet, long slot, long roomType) {}

    private F fixture(Long basePrice) {
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','B 员工','STAFF')", "b-staff-" + tag);
        long actor = db.queryForObject("select id from pn_account where username=?", Long.class, "b-staff-" + tag);
        db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','B 主人','OWNER')", "b-owner-" + tag);
        long ownerAccount = db.queryForObject("select id from pn_account where username=?", Long.class, "b-owner-" + tag);
        db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)", ownerAccount, "b-owner-" + tag);
        long owner = db.queryForObject("select id from pn_owner where account_id=?", Long.class, ownerAccount);
        db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'B','DOG',?,?)", owner, actor, actor);
        long pet = db.queryForObject("select id from pn_pet where owner_id=?", Long.class, owner);
        db.update("insert into pn_room_type(code,name,active,base_price_cents) values(?,'B 房型',true,?)", "b-type-" + tag, basePrice);
        long type = db.queryForObject("select id from pn_room_type where code=?", Long.class, "b-type-" + tag);
        db.update("insert into pn_room_type_species values(?,'DOG')", type);
        db.update("insert into pn_room(code,name,active,room_type_id) values(?,'B 房间',true,?)", "b-room-" + tag, type);
        long room = db.queryForObject("select id from pn_room where code=?", Long.class, "b-room-" + tag);
        db.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", "b-slot-" + tag, room);
        long slot = db.queryForObject("select id from pn_slot where code=?", Long.class, "b-slot-" + tag);
        return new F(actor, owner, pet, slot, type);
    }

    private long book(F f, LocalDate a, LocalDate b, String key) {
        return booking.create(f.actor(), f.owner(), f.pet(), f.slot(), a, b, key);
    }

    private void fails(String code, Runnable action) {
        var e = assertThrows(BookingService.Failure.class, action::run);
        assertEquals(code, e.code);
    }

    @Test
    void pricingOverridePrioritySnapshotAndUnpriced() {
        F f = fixture(10000L);
        db.update("insert into pn_price_rule(room_type_id,start_date,end_date,price_cents,priority,note,created_by) values(?,?,?,?,?,?,?)",
                f.roomType(), D.plusDays(1), D.plusDays(1), 15000, 1, "低优先级", f.actor());
        db.update("insert into pn_price_rule(room_type_id,start_date,end_date,price_cents,priority,note,created_by) values(?,?,?,?,?,?,?)",
                f.roomType(), D.plusDays(1), D.plusDays(1), 18000, 5, "节假日高峰", f.actor());
        var quote = pricing.quote(f.slot(), D, D.plusDays(3), true);
        assertEquals(3, quote.nights().size());
        assertEquals(10000, quote.nights().get(0).priceCents());
        assertEquals(18000, quote.nights().get(1).priceCents());
        assertEquals("节假日高峰", quote.nights().get(1).ruleNote());
        assertEquals(38000, quote.totalCents());

        long order = book(f, D, D.plusDays(3), "price-book");
        assertEquals(38000L, db.queryForObject("select total_cents from pn_order where id=?", Long.class, order));
        assertEquals(3, db.queryForObject("select count(*) from pn_order_price_night where order_id=?", Integer.class, order));
        var bill = billing.bill(order, f.owner());
        assertEquals(38000L, bill.get("totalCents"));
        assertEquals("UNPAID", bill.get("paymentStatus"));
        assertEquals("PRICED", bill.get("pricingStatus"));
        assertEquals(3, ((java.util.List<?>) bill.get("nightly")).size());
        // 改价后历史订单金额不变。
        db.update("update pn_room_type set base_price_cents=12000 where id=?", f.roomType());
        assertEquals(38000L, ((Map<?, ?>) billing.bill(order, f.owner())).get("totalCents"));
        assertEquals(12000, pricing.quote(f.slot(), D.plusDays(3), D.plusDays(4), true).totalCents());

        F unpriced = fixture(null);
        fails("PRICE_NOT_CONFIGURED", () -> pricing.quote(unpriced.slot(), D, D.plusDays(1), true));
        fails("PRICE_NOT_CONFIGURED", () -> book(unpriced, D, D.plusDays(1), "unpriced-book"));
        assertEquals(0L, db.queryForObject("select count(*) from pn_order where pet_id=?", Long.class, unpriced.pet()));
        assertEquals(0L, db.queryForObject("select count(*) from pn_order_price_night where order_id not in (select id from pn_order)", Long.class));
    }

    @Test
    void payAmountIdempotencyAndDoublePay() {
        F f = fixture(10000L);
        long order = book(f, D.plusDays(1), D.plusDays(3), "pay-book");
        assertEquals(20000L, billing.outstanding(order));
        fails("AMOUNT_MISMATCH", () -> billing.pay(f.actor(), f.owner(), order, 19999L, "mock", "pay-bad"));
        assertEquals(0, db.queryForObject("select count(*) from pn_payment_transaction where order_id=?", Integer.class, order));
        billing.pay(f.actor(), f.owner(), order, 20000L, "模拟支付", "pay-1");
        var bill = billing.bill(order, f.owner());
        assertEquals("PAID", bill.get("paymentStatus"));
        assertEquals(20000L, bill.get("paidCents"));
        assertEquals(0L, bill.get("outstandingCents"));
        assertEquals(1, ((java.util.List<?>) bill.get("transactions")).size());
        billing.pay(f.actor(), f.owner(), order, 20000L, "模拟支付", "pay-1");
        assertEquals(1, db.queryForObject("select count(*) from pn_payment_transaction where order_id=?", Integer.class, order));
        fails("IDEMPOTENCY_MISMATCH", () -> billing.pay(f.actor(), f.owner(), order, 20001L, "模拟支付", "pay-1"));
        fails("ALREADY_PAID", () -> billing.pay(f.actor(), f.owner(), order, 1L, "再付", "pay-2"));
        // 其他主人作用域不可见。
        fails("NOT_FOUND", () -> billing.bill(order, f.owner() + 999999L));
    }

    @Test
    void cancelRefundTiersPreviewAndIdempotency() {
        // 满 48 小时：D+3 00:00 距 D 10:00 为 62 小时 → 全额退。
        F full = fixture(10000L);
        long fullOrder = book(full, D.plusDays(3), D.plusDays(4), "refund-full");
        billing.pay(full.actor(), full.owner(), fullOrder, 10000L, "mock", "full-pay");
        var preview = billing.refundPreview(fullOrder, full.owner());
        assertEquals(100, preview.get("percent"));
        assertEquals(10000L, preview.get("refundCents"));
        assertEquals(0L, preview.get("retainedCents"));
        booking.cancel(full.actor(), full.owner(), fullOrder, 0, "主人取消", "cancel-full");
        booking.cancel(full.actor(), full.owner(), fullOrder, 0, "主人取消", "cancel-full");
        var bill = billing.bill(fullOrder, full.owner());
        assertEquals("CANCELLED", bill.get("status"));
        assertEquals("REFUNDED", bill.get("paymentStatus"));
        assertEquals(10000L, bill.get("refundedCents"));
        assertEquals(0L, bill.get("outstandingCents"));
        assertEquals(1, db.queryForObject("select count(*) from pn_payment_transaction where order_id=? and txn_type='REFUND'", Integer.class, fullOrder));

        // 24~48 小时：D+2 00:00 距 D 10:00 为 38 小时 → 退 50%。
        F half = fixture(10000L);
        long halfOrder = book(half, D.plusDays(2), D.plusDays(3), "refund-half");
        billing.pay(half.actor(), half.owner(), halfOrder, 10000L, "mock", "half-pay");
        assertEquals(50, billing.refundPreview(halfOrder, half.owner()).get("percent"));
        booking.cancel(half.actor(), half.owner(), halfOrder, 0, "临时取消", "cancel-half");
        var halfBill = billing.bill(halfOrder, half.owner());
        assertEquals(5000L, halfBill.get("refundedCents"));
        assertEquals("PARTIAL_REFUND", halfBill.get("paymentStatus"));

        // 不足 24 小时：当天入住 → 不退，保留已收。
        F none = fixture(10000L);
        long noneOrder = book(none, D, D.plusDays(1), "refund-none");
        billing.pay(none.actor(), none.owner(), noneOrder, 10000L, "mock", "none-pay");
        assertEquals(0, billing.refundPreview(noneOrder, none.owner()).get("percent"));
        booking.cancel(none.actor(), none.owner(), noneOrder, 0, "当天取消", "cancel-none");
        var noneBill = billing.bill(noneOrder, none.owner());
        assertEquals(0L, noneBill.get("refundedCents"));
        assertEquals(10000L, noneBill.get("paidCents"));
        assertEquals(0L, noneBill.get("outstandingCents"));
        assertEquals(0, db.queryForObject("select count(*) from pn_payment_transaction where order_id=? and txn_type='REFUND'", Integer.class, noneOrder));

        // 未支付取消：无退款流水。
        F unpaid = fixture(10000L);
        long unpaidOrder = book(unpaid, D.plusDays(3), D.plusDays(4), "refund-unpaid");
        booking.cancel(unpaid.actor(), unpaid.owner(), unpaidOrder, 0, "未付取消", "cancel-unpaid");
        assertEquals(0, db.queryForObject("select count(*) from pn_payment_transaction where order_id=?", Integer.class, unpaidOrder));
        assertEquals(0L, billing.bill(unpaidOrder, unpaid.owner()).get("outstandingCents"));
    }

    @Test
    void extendAddsNightsHandlesConflictVersionAndPaymentFailure() {
        F f = fixture(10000L);
        long order = book(f, D, D.plusDays(1), "extend-base");
        billing.pay(f.actor(), f.owner(), order, 10000L, "mock", "extend-pay");
        fails("VERSION_CONFLICT", () -> billing.extend(f.actor(), f.owner(), order, 9L, D.plusDays(3), "续住", "extend-bad-version"));
        fails("INVALID_DATE_RANGE", () -> billing.extend(f.actor(), f.owner(), order, 0L, D.plusDays(1), "同一天", "extend-same"));
        billing.extend(f.actor(), f.owner(), order, 0L, D.plusDays(3), "主人续住两天", "extend-ok");
        assertEquals(D.plusDays(3).toString(), db.queryForObject("select departure from pn_order where id=?", String.class, order));
        assertEquals(30000L, db.queryForObject("select total_cents from pn_order where id=?", Long.class, order));
        assertEquals(3, db.queryForObject("select count(*) from pn_occupancy_night where order_id=?", Integer.class, order));
        assertEquals(1, db.queryForObject("select count(*) from pn_order_change where order_id=? and change_type='EXTEND'", Integer.class, order));
        var changed = billing.bill(order, f.owner());
        assertEquals(20000L, changed.get("outstandingCents"));
        assertEquals("PARTIALLY_PAID", changed.get("paymentStatus"));
        billing.extend(f.actor(), f.owner(), order, 0L, D.plusDays(3), "主人续住两天", "extend-ok");
        assertEquals(3, db.queryForObject("select count(*) from pn_occupancy_night where order_id=?", Integer.class, order));
        // 补款金额错误失败，原订单仍可正常入住使用。
        fails("AMOUNT_MISMATCH", () -> billing.pay(f.actor(), f.owner(), order, 19999L, "补款", "extend-pay-bad"));
        assertEquals("RESERVED", db.queryForObject("select status from pn_order where id=?", String.class, order));
        long version = db.queryForObject("select version from pn_order where id=?", Long.class, order);
        stays.act(f.actor(), order, version, "补款失败仍可入住", "extend-checkin", "CHECK_IN");
        assertEquals("CHECKED_IN", db.queryForObject("select status from pn_order where id=?", String.class, order));

        // 跨日冲突：同房位下一单占用 D+1，续住必须失败且原单不变。
        F conflict = fixture(10000L);
        long first = book(conflict, D, D.plusDays(1), "conflict-first");
        long second = book(conflict, D.plusDays(1), D.plusDays(2), "conflict-second");
        assertTrue(second > 0);
        fails("PET_CONFLICT", () -> billing.extend(conflict.actor(), conflict.owner(), first, 0L, D.plusDays(2), "续住冲突", "extend-conflict"));
        assertEquals(D.plusDays(1).toString(), db.queryForObject("select departure from pn_order where id=?", String.class, first));
        assertEquals(10000L, db.queryForObject("select total_cents from pn_order where id=?", Long.class, first));
        assertEquals(0, db.queryForObject("select count(*) from pn_order_change where order_id=?", Integer.class, first));
    }

    @Test
    void checkoutBillAndReviewRules() {
        F f = fixture(10000L);
        long order = book(f, D, D.plusDays(2), "review-base");
        fails("ORDER_STATE_CHANGED", () -> billing.review(f.owner(), order, 5, "还未离店"));
        billing.pay(f.actor(), f.owner(), order, 20000L, "mock", "review-pay");
        stays.act(f.actor(), order, 0, "入住", "review-in", "CHECK_IN");
        stays.act(f.actor(), order, 1, "离店", "review-out", "CHECK_OUT");
        var review = billing.review(f.owner(), order, 5, "照护认真，环境干净");
        assertEquals(5, review.get("rating"));
        fails("ALREADY_REVIEWED", () -> billing.review(f.owner(), order, 4, "重复评价"));
        var bill = billing.bill(order, f.owner());
        assertEquals("CHECKED_OUT", bill.get("status"));
        assertEquals(20000L, bill.get("roomFeeCents"));
        assertEquals(0L, bill.get("serviceFeeCents"));
        assertEquals("PAID", bill.get("paymentStatus"));
        assertEquals(0L, bill.get("outstandingCents"));
        assertEquals(5, ((Map<?, ?>) bill.get("review")).get("rating"));
        fails("NOT_FOUND", () -> billing.review(f.owner() + 999999L, order, 4, "越权评价"));
    }

    @Test
    void serviceFeeItemsConfigSnapshotAndBillExport() {
        F f = fixture(10000L);
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String username = db.queryForObject("select username from pn_account where id=?", String.class, f.actor());
        var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(username, null);

        assertEquals(422, pricingAdmin.createServiceFee(auth, new PricingController.ServiceFeeBody("", "基础服务费", 1500L, true, null)).getStatusCode().value());
        assertEquals(422, pricingAdmin.createServiceFee(auth, new PricingController.ServiceFeeBody("FEE-Z-" + tag, "基础服务费", 0L, true, null)).getStatusCode().value());
        assertEquals(422, pricingAdmin.createServiceFee(auth, new PricingController.ServiceFeeBody("FEE-Z-" + tag, "基础服务费", 1500L, null, null)).getStatusCode().value());
        long feeA = Long.parseLong(((Map<?, ?>) pricingAdmin.createServiceFee(auth,
                new PricingController.ServiceFeeBody("FEE-A-" + tag, "基础服务费", 1500L, true, "每单")).getBody()).get("id").toString());
        long feeB = Long.parseLong(((Map<?, ?>) pricingAdmin.createServiceFee(auth,
                new PricingController.ServiceFeeBody("FEE-B-" + tag, "消毒费", 500L, true, null)).getBody()).get("id").toString());
        long feeInactive = Long.parseLong(((Map<?, ?>) pricingAdmin.createServiceFee(auth,
                new PricingController.ServiceFeeBody("FEE-C-" + tag, "停用项目", 900L, false, null)).getBody()).get("id").toString());
        var duplicate = pricingAdmin.createServiceFee(auth, new PricingController.ServiceFeeBody("FEE-A-" + tag, "重复", 100L, true, null));
        assertEquals(409, duplicate.getStatusCode().value());
        assertEquals("FEE_CODE_CONFLICT", ((Map<?, ?>) duplicate.getBody()).get("code"));

        var listed = (Map<?, ?>) pricingAdmin.list().getBody();
        var listedFees = (java.util.List<?>) listed.get("serviceFees");
        assertTrue(listedFees.stream().anyMatch(o -> ("FEE-A-" + tag).equals(((Map<?, ?>) o).get("code"))));

        long order = book(f, D, D.plusDays(2), "fees-book");
        assertEquals(22000L, db.queryForObject("select total_cents from pn_order where id=?", Long.class, order));
        var bill = billing.bill(order, f.owner());
        assertEquals(20000L, bill.get("roomFeeCents"));
        assertEquals(2000L, bill.get("serviceFeeCents"));
        assertEquals(22000L, bill.get("totalCents"));
        assertEquals(2, ((java.util.List<?>) bill.get("serviceItems")).size());
        assertEquals(22000L, billing.outstanding(order));

        assertEquals(200, pricingAdmin.updateServiceFee(feeA, new PricingController.ServiceFeeBody("FEE-A-" + tag, "基础服务费", 1800L, true, "调价后")).getStatusCode().value());
        assertEquals(200, pricingAdmin.updateServiceFee(feeB, new PricingController.ServiceFeeBody("FEE-B-" + tag, "消毒费", 500L, false, null)).getStatusCode().value());
        long feeD = Long.parseLong(((Map<?, ?>) pricingAdmin.createServiceFee(auth,
                new PricingController.ServiceFeeBody("FEE-D-" + tag, "护理费", 300L, true, null)).getBody()).get("id").toString());
        assertEquals(409, pricingAdmin.updateServiceFee(feeA, new PricingController.ServiceFeeBody("FEE-D-" + tag, "冲突", 100L, true, null)).getStatusCode().value());
        assertEquals(404, pricingAdmin.updateServiceFee(999999999L, new PricingController.ServiceFeeBody("FEE-X-" + tag, "不存在", 100L, true, null)).getStatusCode().value());

        // 历史订单保持原快照；续住只增加新增夜晚房费，不重复收取服务费。
        var oldBill = billing.bill(order, f.owner());
        assertEquals(2000L, oldBill.get("serviceFeeCents"));
        assertEquals(22000L, oldBill.get("totalCents"));
        billing.extend(f.actor(), f.owner(), order, 0L, D.plusDays(3), "续住一天", "fees-extend");
        var extended = billing.bill(order, f.owner());
        assertEquals(30000L, extended.get("roomFeeCents"));
        assertEquals(2000L, extended.get("serviceFeeCents"));
        assertEquals(32000L, extended.get("totalCents"));
        assertEquals(32000L, db.queryForObject("select total_cents from pn_order where id=?", Long.class, order));

        // 新订单按最新启用项目快照，并计入待收/支付。
        long order2 = book(f, D.plusDays(4), D.plusDays(5), "fees-book-2");
        var bill2 = billing.bill(order2, f.owner());
        assertEquals(10000L, bill2.get("roomFeeCents"));
        assertEquals(2100L, bill2.get("serviceFeeCents"));
        assertEquals(12100L, bill2.get("totalCents"));
        assertEquals(2, ((java.util.List<?>) bill2.get("serviceItems")).size());
        billing.pay(f.actor(), f.owner(), order2, 12100L, "含服务费支付", "fees-pay");
        var paidBill = billing.bill(order2, f.owner());
        assertEquals("PAID", paidBill.get("paymentStatus"));
        assertEquals(0L, paidBill.get("outstandingCents"));

        var exportResp = billingController.billExport(order2);
        assertEquals(200, exportResp.getStatusCode().value());
        assertTrue(String.valueOf(exportResp.getHeaders().getFirst("Content-Disposition")).contains("petnest-bill-"));
        String csv = new String((byte[]) exportResp.getBody(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF"));
        assertTrue(csv.contains("服务费项目"));
        assertTrue(csv.contains("基础服务费"));
        assertTrue(csv.contains("护理费"));
        assertTrue(csv.contains("121.00"));
        assertTrue(csv.contains("支付流水"));

        assertEquals(204, pricingAdmin.deleteServiceFee(feeInactive).getStatusCode().value());
        assertEquals(404, pricingAdmin.deleteServiceFee(feeInactive).getStatusCode().value());
    }

    @Test
    void priceRuleCanBeEditedAndValidated() {
        F f = fixture(10000L);
        String username = db.queryForObject("select username from pn_account where id=?", String.class, f.actor());
        var auth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(username, null);
        long created = Long.parseLong(((Map<?, ?>) pricingAdmin.createRule(auth,
                new PricingController.RuleBody(f.roomType(), D.plusDays(1).toString(), D.plusDays(2).toString(), 15000L, 1, "原规则")).getBody()).get("id").toString());
        assertEquals(422, pricingAdmin.updateRule(created, new PricingController.RuleBody(f.roomType(), D.plusDays(2).toString(), D.plusDays(1).toString(), 16000L, 1, "倒序")).getStatusCode().value());
        assertEquals(422, pricingAdmin.updateRule(created, new PricingController.RuleBody(f.roomType(), D.plusDays(1).toString(), D.plusDays(2).toString(), 0L, 1, "零价")).getStatusCode().value());
        assertEquals(404, pricingAdmin.updateRule(999999999L, new PricingController.RuleBody(f.roomType(), D.plusDays(1).toString(), D.plusDays(2).toString(), 16000L, 1, "不存在")).getStatusCode().value());
        assertEquals(200, pricingAdmin.updateRule(created, new PricingController.RuleBody(f.roomType(), D.plusDays(1).toString(), D.plusDays(3).toString(), 17500L, 5, "更新规则")).getStatusCode().value());
        var ruleRow = db.queryForMap("select start_date,end_date,price_cents,priority,note from pn_price_rule where id=?", created);
        assertEquals(D.plusDays(3).toString(), ruleRow.get("end_date").toString());
        assertEquals(17500L, ((Number) ruleRow.get("price_cents")).longValue());
        assertEquals(5, ((Number) ruleRow.get("priority")).intValue());
        assertEquals("更新规则", ruleRow.get("note"));
        var listed = (Map<?, ?>) pricingAdmin.list().getBody();
        var rules = (java.util.List<?>) listed.get("rules");
        assertTrue(rules.stream().anyMatch(o -> {
            var m = (Map<?, ?>) o;
            return created == Long.parseLong(m.get("id").toString()) && ((Number) m.get("priceCents")).longValue() == 17500L
                    && ((Number) m.get("priority")).intValue() == 5 && "更新规则".equals(m.get("note"));
        }));
    }

    @Test
    void dashboardReviewsUseShanghaiRangeAndStableTopFive() {
        F f = fixture(10000L);
        Instant start = D.atStartOfDay(CareService.ZONE).toInstant();
        var orders = new java.util.ArrayList<Long>();
        for (int i = 0; i < 7; i++) {
            long order = book(f, D.plusDays(i), D.plusDays(i + 1), "dashboard-review-" + i);
            orders.add(order);
            Instant created = i == 6 ? start.plusSeconds(86400) : start.plusSeconds(i / 2);
            int rating = i == 0 ? 2 : i == 1 ? 3 : 5;
            db.update("insert into pn_order_review(order_id,owner_id,rating,comment,created_at) values(?,?,?,?,?)",
                    order, f.owner(), rating, "评价 " + i, java.sql.Timestamp.from(created));
        }

        var workbench = new DashboardController(db, Clock.fixed(start, ZoneOffset.UTC));
        var body = (Map<?, ?>) workbench.dashboard(D.toString(), D.toString()).getBody();
        var reviews = (DashboardController.Reviews) body.get("reviews");
        assertEquals(6, reviews.count());
        assertEquals(25.0 / 6, reviews.avgRating().doubleValue(), 0.001);
        var recent = reviews.recent();
        assertEquals(orders.subList(1, 6).stream().sorted(java.util.Comparator.reverseOrder()).map(String::valueOf).toList(),
                recent.stream().map(DashboardController.Review::orderId).toList());
        for (var review : recent) {
            long order = Long.parseLong(review.orderId());
            var billReview = (Map<?, ?>) billing.bill(order, null).get("review");
            assertEquals(review.rating(), billReview.get("rating"));
            assertEquals(review.comment(), billReview.get("comment"));
            assertEquals(review.createdAt(), billReview.get("createdAt"));
            assertEquals("B", review.petName());
        }
        String emptyDay = D.minusDays(1).toString();
        var empty = (DashboardController.Reviews) ((Map<?, ?>) workbench.dashboard(emptyDay, emptyDay).getBody()).get("reviews");
        assertEquals(0, empty.count());
        assertNull(empty.avgRating());
        assertEquals(java.util.List.of(), empty.recent());
    }
}
