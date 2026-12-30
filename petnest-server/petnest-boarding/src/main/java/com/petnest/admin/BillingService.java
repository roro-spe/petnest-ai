package com.petnest.admin;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** B 阶段：报价查询、模拟支付、阶梯退款、续住、账单与评价。 */
@Service
public class BillingService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final PricingService pricing;
    private final Clock clock;

    public BillingService(JdbcTemplate jdbc, TransactionTemplate tx, PricingService pricing, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.pricing = pricing;
        this.clock = clock;
    }

    private BookingService.Failure fail(int status, String code) { return new BookingService.Failure(status, code); }
    private void keyCheck(String key) { if (key == null || !key.matches("[A-Za-z0-9._-]{1,128}")) throw fail(422, "INVALID_KEY"); }
    private String hash(String input) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private Timestamp now() { return Timestamp.from(clock.instant().truncatedTo(ChronoUnit.SECONDS)); }
    private LocalDate today() { return LocalDate.now(clock.withZone(PricingService.STORE_ZONE)); }

    /** 阶梯退款：入住日 00:00（上海时区）前满 48 小时退 100%，24~48 小时退 50%，不足 24 小时不退。 */
    public RefundPolicy refundPolicy(LocalDate arrival) {
        Instant arrivalStart = arrival.atStartOfDay(PricingService.STORE_ZONE).toInstant();
        long hours = Duration.between(clock.instant(), arrivalStart).toHours();
        int percent = hours >= 48 ? 100 : hours >= 24 ? 50 : 0;
        return new RefundPolicy(percent, hours, percent == 100 ? "入住前满48小时全额退款" : percent == 50 ? "入住前24~48小时退款50%" : "入住前不足24小时不退款");
    }

    public record RefundPolicy(int percent, long hoursBeforeArrival, String description) {}

    private Map<String, Object> orderRow(long orderId, Long ownerScope, boolean lock) {
        var rows = jdbc.queryForList("select * from pn_order where id=?" + (lock ? " for update" : ""), orderId);
        if (rows.isEmpty() || (ownerScope != null && ((Number) rows.get(0).get("owner_id")).longValue() != ownerScope)) {
            throw fail(404, "NOT_FOUND");
        }
        return rows.get(0);
    }

    private void ensurePaymentRow(long orderId) {
        if (jdbc.queryForObject("select count(*) from pn_order_payment where order_id=?", Long.class, orderId) == 0) {
            jdbc.update("insert into pn_order_payment(order_id,status,paid_cents,refunded_cents,version,updated_at) values(?,'UNPAID',0,0,0,?)", orderId, now());
        }
    }

    private Map<String, Object> paymentSummary(long orderId, long totalCents, String orderStatus) {
        long paid = jdbc.queryForObject("select coalesce(sum(amount_cents),0) from pn_payment_transaction where order_id=? and txn_type='PAYMENT' and status='SUCCEEDED'", Long.class, orderId);
        long refunded = jdbc.queryForObject("select coalesce(sum(amount_cents),0) from pn_payment_transaction where order_id=? and txn_type='REFUND' and status='SUCCEEDED'", Long.class, orderId);
        String status;
        if (refunded > 0 && refunded >= paid) status = "REFUNDED";
        else if (refunded > 0) status = "PARTIAL_REFUND";
        else if (totalCents > 0 && paid >= totalCents) status = "PAID";
        else if (paid > 0) status = "PARTIALLY_PAID";
        else status = "UNPAID";
        long netPaid = paid - refunded;
        long outstanding = "CANCELLED".equals(orderStatus) ? 0 : Math.max(0, totalCents - netPaid);
        var out = new LinkedHashMap<String, Object>();
        out.put("status", status);
        out.put("paidCents", paid);
        out.put("refundedCents", refunded);
        out.put("outstandingCents", outstanding);
        return out;
    }

    private Map<String, Object> syncPayment(long orderId) {
        long total = jdbc.queryForObject("select total_cents from pn_order where id=?", Long.class, orderId);
        String orderStatus = jdbc.queryForObject("select status from pn_order where id=?", String.class, orderId);
        var summary = paymentSummary(orderId, total, orderStatus);
        ensurePaymentRow(orderId);
        jdbc.update("update pn_order_payment set status=?, paid_cents=?, refunded_cents=?, version=version+1, updated_at=? where order_id=?",
                summary.get("status"), summary.get("paidCents"), summary.get("refundedCents"), now(), orderId);
        return summary;
    }

    public Map<String, Object> bill(long orderId, Long ownerScope) {
        var order = orderRow(orderId, ownerScope, false);
        long total = ((Number) order.get("total_cents")).longValue();
        String status = order.get("status").toString();
        var summary = paymentSummary(orderId, total, status);
        var out = new LinkedHashMap<String, Object>();
        out.put("orderId", String.valueOf(orderId));
        out.put("orderNo", order.get("order_no"));
        out.put("status", status);
        out.put("arrival", order.get("arrival").toString());
        out.put("departure", order.get("departure").toString());
        out.put("nights", (int) ChronoUnit.DAYS.between(LocalDate.parse(order.get("arrival").toString()), LocalDate.parse(order.get("departure").toString())));
        out.put("currency", "CNY");
        out.put("paymentStatus", summary.get("status"));
        out.put("paidCents", summary.get("paidCents"));
        out.put("refundedCents", summary.get("refundedCents"));
        out.put("outstandingCents", summary.get("outstandingCents"));
        out.put("totalCents", total);

        var feeItems = new ArrayList<Map<String, Object>>();
        long serviceFee = 0;
        for (var row : jdbc.queryForList("select code,name,price_cents from pn_order_fee_item where order_id=? order by code", orderId)) {
            var item = new LinkedHashMap<String, Object>();
            item.put("code", row.get("code"));
            item.put("name", row.get("name"));
            item.put("priceCents", ((Number) row.get("price_cents")).longValue());
            feeItems.add(item);
            serviceFee += ((Number) row.get("price_cents")).longValue();
        }
        out.put("roomFeeCents", Math.max(0L, total - serviceFee));
        out.put("serviceFeeCents", serviceFee);
        out.put("serviceItems", feeItems);

        var nights = new ArrayList<Map<String, Object>>();
        for (var row : jdbc.queryForList("select * from pn_order_price_night where order_id=? order by night", orderId)) {
            var n = new LinkedHashMap<String, Object>();
            n.put("night", row.get("night").toString());
            n.put("basePriceCents", row.get("base_price_cents"));
            n.put("priceRuleId", row.get("price_rule_id") == null ? null : row.get("price_rule_id").toString());
            n.put("ruleNote", row.get("rule_note"));
            n.put("priceCents", row.get("price_cents"));
            nights.add(n);
        }
        out.put("priced", !nights.isEmpty());
        out.put("pricingStatus", nights.isEmpty() ? "LEGACY_UNPRICED" : "PRICED");
        out.put("nightly", nights);

        var txns = new ArrayList<Map<String, Object>>();
        for (var row : jdbc.queryForList("select * from pn_payment_transaction where order_id=? order by id", orderId)) {
            var t = new LinkedHashMap<String, Object>();
            t.put("id", row.get("id").toString());
            t.put("type", row.get("txn_type"));
            t.put("amountCents", row.get("amount_cents"));
            t.put("status", row.get("status"));
            t.put("provider", row.get("provider"));
            t.put("actorId", row.get("actor_id").toString());
            t.put("reason", row.get("reason"));
            t.put("createdAt", ((Timestamp) row.get("created_at")).toInstant().toString());
            txns.add(t);
        }
        out.put("transactions", txns);

        var changes = new ArrayList<Map<String, Object>>();
        for (var row : jdbc.queryForList("select * from pn_order_change where order_id=? order by id", orderId)) {
            var c = new LinkedHashMap<String, Object>();
            c.put("type", row.get("change_type"));
            c.put("oldDeparture", row.get("old_departure") == null ? null : row.get("old_departure").toString());
            c.put("newDeparture", row.get("new_departure") == null ? null : row.get("new_departure").toString());
            c.put("amountDeltaCents", row.get("amount_delta_cents"));
            c.put("note", row.get("note"));
            c.put("createdAt", ((Timestamp) row.get("created_at")).toInstant().toString());
            changes.add(c);
        }
        out.put("changes", changes);

        var reviews = jdbc.queryForList("select * from pn_order_review where order_id=?", orderId);
        if (reviews.isEmpty()) {
            out.put("review", null);
        } else {
            var r = reviews.get(0);
            var review = new LinkedHashMap<String, Object>();
            review.put("rating", r.get("rating"));
            review.put("comment", r.get("comment"));
            review.put("createdAt", ((Timestamp) r.get("created_at")).toInstant().toString());
            out.put("review", review);
        }
        if ("RESERVED".equals(status)) {
            out.put("refundPreview", refundPreviewMap(order, summary));
        } else {
            out.put("refundPreview", null);
        }
        return out;
    }

    private Map<String, Object> refundPreviewMap(Map<String, Object> order, Map<String, Object> summary) {
        LocalDate arrival = LocalDate.parse(order.get("arrival").toString());
        var policy = refundPolicy(arrival);
        long paid = ((Number) summary.get("paidCents")).longValue();
        long refunded = ((Number) summary.get("refundedCents")).longValue();
        long refundableBase = Math.max(0, paid - refunded);
        long refundCents = refundableBase * policy.percent() / 100;
        var out = new LinkedHashMap<String, Object>();
        out.put("paidCents", paid);
        out.put("refundedCents", refunded);
        out.put("percent", policy.percent());
        out.put("hoursBeforeArrival", policy.hoursBeforeArrival());
        out.put("refundCents", refundCents);
        out.put("retainedCents", refundableBase - refundCents);
        out.put("description", policy.description());
        return out;
    }

    public Map<String, Object> refundPreview(long orderId, Long ownerScope) {
        var order = orderRow(orderId, ownerScope, false);
        long total = ((Number) order.get("total_cents")).longValue();
        var summary = paymentSummary(orderId, total, order.get("status").toString());
        return refundPreviewMap(order, summary);
    }

    /** 取消订单时在同一事务内计算并登记退款流水。 */
    public Map<String, Object> cancelRefund(long orderId, long actorId, String cancelKey, String reason) {
        var order = orderRow(orderId, null, true);
        long total = ((Number) order.get("total_cents")).longValue();
        var summary = paymentSummary(orderId, total, "CANCELLED");
        LocalDate arrival = LocalDate.parse(order.get("arrival").toString());
        var policy = refundPolicy(arrival);
        long paid = ((Number) summary.get("paidCents")).longValue();
        long alreadyRefunded = ((Number) summary.get("refundedCents")).longValue();
        long refundableBase = Math.max(0, paid - alreadyRefunded);
        long refund = refundableBase * policy.percent() / 100;
        if (refund > 0) {
            jdbc.update("insert into pn_payment_transaction(order_id,txn_type,amount_cents,status,provider,actor_id,request_key,request_hash,reason,created_at) values(?,'REFUND',?,'SUCCEEDED','MOCK',?,?,?,?,?)",
                    orderId, refund, actorId, cancelKey, hash("CANCEL-REFUND:" + orderId + ":" + cancelKey), reason, now());
            jdbc.update("insert into pn_order_event(order_id,action,actor_id,reason,created_at) values(?,'REFUND',?,?,?)",
                    orderId, actorId, "取消退款 " + refund + " 分", now());
        }
        ensurePaymentRow(orderId);
        var updated = syncPayment(orderId);
        var out = new LinkedHashMap<String, Object>();
        out.put("percent", policy.percent());
        out.put("refundCents", refund);
        out.put("retainedCents", refundableBase - refund);
        out.put("paymentStatus", updated.get("status"));
        return out;
    }

    public long pay(long actorId, Long ownerScope, long orderId, Long amountCents, String note, String key) {
        keyCheck(key);
        if (orderId < 1 || amountCents == null || amountCents <= 0 || amountCents > 1_000_000_000L || (note != null && note.length() > 300)) {
            throw fail(422, "INVALID_REQUEST");
        }
        String digest = hash(orderId + ":" + amountCents + ":" + (note == null ? "" : note));
        return tx.execute(status -> {
            if (jdbc.queryForList("select id from pn_account where id=? and enabled=true for update", actorId).isEmpty()) throw fail(401, "UNAUTHORIZED");
            var order = orderRow(orderId, ownerScope, true);
            var replay = jdbc.queryForList("select request_hash from pn_payment_transaction where actor_id=? and txn_type='PAYMENT' and request_key=?", actorId, key);
            if (!replay.isEmpty()) {
                if (!digest.equals(replay.get(0).get("request_hash"))) throw fail(409, "IDEMPOTENCY_MISMATCH");
                return orderId;
            }
            String orderStatus = order.get("status").toString();
            if (!List.of("RESERVED", "CHECKED_IN", "CHECKED_OUT").contains(orderStatus)) throw fail(409, "ORDER_STATE_CHANGED");
            ensurePaymentRow(orderId);
            long total = ((Number) order.get("total_cents")).longValue();
            var summary = paymentSummary(orderId, total, orderStatus);
            long outstanding = ((Number) summary.get("outstandingCents")).longValue();
            if (outstanding <= 0) throw fail(409, "ALREADY_PAID");
            if (amountCents != outstanding) throw fail(422, "AMOUNT_MISMATCH");
            jdbc.update("insert into pn_payment_transaction(order_id,txn_type,amount_cents,status,provider,actor_id,request_key,request_hash,reason,created_at) values(?,'PAYMENT',?,'SUCCEEDED','MOCK',?,?,?,?,?)",
                    orderId, amountCents, actorId, key, digest, note, now());
            syncPayment(orderId);
            jdbc.update("insert into pn_order_event(order_id,action,actor_id,reason,created_at) values(?,'PAY',?,?,?)",
                    orderId, actorId, "模拟支付 " + amountCents + " 分", now());
            return orderId;
        });
    }

    private Long replayOrder(long actorId, String op, String key, String digest) {
        var rows = jdbc.queryForList("select request_hash,order_id from pn_order_request where actor_id=? and operation=? and request_key=?", actorId, op, key);
        if (rows.isEmpty()) return null;
        if (!digest.equals(rows.get(0).get("request_hash"))) throw fail(409, "IDEMPOTENCY_MISMATCH");
        return ((Number) rows.get(0).get("order_id")).longValue();
    }

    public long extend(long actorId, Long ownerScope, long orderId, Long version, LocalDate newDeparture, String note, String key) {
        keyCheck(key);
        if (orderId < 1 || version == null || version < 0 || newDeparture == null || (note != null && note.length() > 300)) {
            throw fail(422, "INVALID_REQUEST");
        }
        String digest = hash(orderId + ":" + version + ":" + newDeparture + ":" + (note == null ? "" : note));
        return tx.execute(status -> {
            if (jdbc.queryForList("select id from pn_inventory_mutex where id=1 for update").isEmpty()) throw fail(503, "INVENTORY_BUSY");
            if (jdbc.queryForList("select id from pn_account where id=? and enabled=true for update", actorId).isEmpty()) throw fail(401, "UNAUTHORIZED");
            Long replay = replayOrder(actorId, "EXTEND", key, digest);
            if (replay != null) return replay;
            var order = orderRow(orderId, ownerScope, true);
            long petId = ((Number) order.get("pet_id")).longValue();
            long slotId = ((Number) order.get("slot_id")).longValue();
            LocalDate arrival = LocalDate.parse(order.get("arrival").toString());
            LocalDate oldDeparture = LocalDate.parse(order.get("departure").toString());
            String orderStatus = order.get("status").toString();
            if (!List.of("RESERVED", "CHECKED_IN").contains(orderStatus)) throw fail(409, "ORDER_STATE_CHANGED");
            if (((Number) order.get("version")).longValue() != version) throw fail(409, "VERSION_CONFLICT");
            if (!newDeparture.isAfter(oldDeparture) || ChronoUnit.DAYS.between(arrival, newDeparture) > 365) throw fail(422, "INVALID_DATE_RANGE");
            if (jdbc.queryForList("select id from pn_pet where id=? and active=true for update", petId).isEmpty()) throw fail(409, "SLOT_UNAVAILABLE");
            if (jdbc.queryForList("select id from pn_slot where id=? for update", slotId).isEmpty()) throw fail(409, "SLOT_UNAVAILABLE");
            var eligible = jdbc.queryForList("""
                    select s.id from pn_slot s join pn_room r on r.id=s.room_id join pn_room_type t on t.id=r.room_type_id
                    join pn_room_type_species sp on sp.room_type_id=t.id join pn_pet p on p.id=? and p.species=sp.species
                    where s.id=? and s.enabled=true and r.active=true and t.active=true for update
                    """, petId, slotId);
            if (eligible.isEmpty()) throw fail(409, "SLOT_UNAVAILABLE");
            if (!jdbc.queryForList("select order_id from pn_occupancy_night where pet_id=? and night>=? and night<? for update", petId, oldDeparture, newDeparture).isEmpty()) {
                throw fail(409, "PET_CONFLICT");
            }
            if (!jdbc.queryForList("select order_id from pn_occupancy_night where slot_id=? and night>=? and night<? for update", slotId, oldDeparture, newDeparture).isEmpty()) {
                throw fail(409, "SLOT_CONFLICT");
            }
            var quote = pricing.quote(slotId, oldDeparture, newDeparture, false);
            for (var night : quote.nights()) {
                jdbc.update("insert into pn_occupancy_night(order_id,slot_id,pet_id,night) values(?,?,?,?)", orderId, slotId, petId, night.night());
                jdbc.update("insert into pn_order_price_night(order_id,night,room_type_id,base_price_cents,price_rule_id,rule_note,price_cents) values(?,?,?,?,?,?,?)",
                        orderId, night.night(), quote.roomTypeId(), night.basePriceCents(), night.priceRuleId(), night.ruleNote(), night.priceCents());
            }
            long oldTotal = ((Number) order.get("total_cents")).longValue();
            jdbc.update("update pn_order set departure=?, total_cents=?, version=version+1 where id=?",
                    newDeparture, oldTotal + quote.totalCents(), orderId);
            ensurePaymentRow(orderId);
            syncPayment(orderId);
            jdbc.update("insert into pn_order_change(order_id,change_type,old_departure,new_departure,amount_delta_cents,note,actor_id,created_at) values(?,'EXTEND',?,?,?,?,?,?)",
                    orderId, oldDeparture, newDeparture, quote.totalCents(), note, actorId, now());
            String reason = note == null || note.isBlank() ? "续住至 " + newDeparture : note;
            jdbc.update("insert into pn_order_event(order_id,action,actor_id,reason,created_at) values(?,'EXTEND',?,?,?)", orderId, actorId, reason, now());
            jdbc.update("insert into pn_order_request(actor_id,operation,request_key,request_hash,order_id) values(?,'EXTEND',?,?,?)",
                    actorId, key, digest, orderId);
            return orderId;
        });
    }

    public Map<String, Object> review(long ownerScope, long orderId, Integer rating, String comment) {
        if (rating == null || rating < 1 || rating > 5 || (comment != null && comment.length() > 1000)) throw fail(422, "INVALID_REQUEST");
        return tx.execute(status -> {
            orderRow(orderId, ownerScope, true);
            String orderStatus = jdbc.queryForObject("select status from pn_order where id=?", String.class, orderId);
            if (!"CHECKED_OUT".equals(orderStatus)) throw fail(409, "ORDER_STATE_CHANGED");
            if (jdbc.queryForObject("select count(*) from pn_order_review where order_id=?", Long.class, orderId) > 0) throw fail(409, "ALREADY_REVIEWED");
            jdbc.update("insert into pn_order_review(order_id,owner_id,rating,comment,created_at) values(?,?,?,?,?)",
                    orderId, ownerScope, rating, comment == null ? null : comment.strip(), now());
            var out = new LinkedHashMap<String, Object>();
            out.put("orderId", String.valueOf(orderId));
            out.put("rating", rating);
            out.put("comment", comment == null ? null : comment.strip());
            return out;
        });
    }

    /** 为新建订单保存逐夜价格与服务费项目快照并初始化收款记录。 */
    void snapshotOrder(long orderId, PricingService.Snapshot quote) {
        long serviceFee = 0;
        for (var row : jdbc.queryForList("select id,code,name,price_cents from pn_service_fee_item where active=true order by id")) {
            long price = ((Number) row.get("price_cents")).longValue();
            if (price <= 0) continue;
            jdbc.update("insert into pn_order_fee_item(order_id,fee_item_id,code,name,price_cents) values(?,?,?,?,?)",
                    orderId, ((Number) row.get("id")).longValue(), row.get("code"), row.get("name"), price);
            serviceFee += price;
        }
        jdbc.update("update pn_order set total_cents=? where id=?", quote.totalCents() + serviceFee, orderId);
        for (var night : quote.nights()) {
            jdbc.update("insert into pn_order_price_night(order_id,night,room_type_id,base_price_cents,price_rule_id,rule_note,price_cents) values(?,?,?,?,?,?,?)",
                    orderId, night.night(), quote.roomTypeId(), night.basePriceCents(), night.priceRuleId(), night.ruleNote(), night.priceCents());
        }
        ensurePaymentRow(orderId);
    }

    /** 支付并发/取消并发测试辅助：当前欠款（分）。 */
    public long outstanding(long orderId) {
        var order = orderRow(orderId, null, false);
        long total = ((Number) order.get("total_cents")).longValue();
        var summary = paymentSummary(orderId, total, order.get("status").toString());
        return ((Number) summary.get("outstandingCents")).longValue();
    }

    public PricingService.Snapshot quoteForBooking(long slotId, LocalDate arrival, LocalDate departure) {
        return pricing.quote(slotId, arrival, departure, true);
    }
}
