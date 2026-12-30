package com.petnest.admin;

import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public class BillingController {
    private final JdbcTemplate jdbc;
    private final PricingService pricing;
    private final BillingService billing;

    public BillingController(JdbcTemplate jdbc, PricingService pricing, BillingService billing) {
        this.jdbc = jdbc;
        this.pricing = pricing;
        this.billing = billing;
    }

    private boolean staff(HttpServletRequest r) { return r.getRequestURI().startsWith("/api/v1/staff/"); }
    private long actor(Authentication a) { return jdbc.queryForObject("select id from pn_account where username=? and enabled=true", Long.class, a.getName()); }
    private long owner(Authentication a) {
        var rows = jdbc.queryForList("select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username=? and a.enabled=true and o.active=true", Long.class, a.getName());
        if (rows.isEmpty()) throw new BookingService.Failure(404, "NOT_FOUND");
        return rows.get(0);
    }
    private LocalDate date(String s) { try { return LocalDate.parse(s); } catch (RuntimeException e) { throw new BookingService.Failure(422, "INVALID_DATE_RANGE"); } }
    private long id(String value) { try { long n = Long.parseLong(value); if (n > 0) return n; } catch (RuntimeException ignored) {} throw new BookingService.Failure(422, "INVALID_REQUEST"); }

    @GetMapping({"/api/v1/owner/quote", "/api/v1/staff/quote"})
    public ResponseEntity<?> quote(@RequestParam String slotId, @RequestParam String arrival, @RequestParam String departure,
            @RequestParam(defaultValue = "true") boolean includeServiceFees) {
        var snapshot = pricing.quote(id(slotId), date(arrival), date(departure), true);
        var nights = snapshot.nights().stream().map(n -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("night", n.night().toString());
            m.put("basePriceCents", n.basePriceCents());
            m.put("priceRuleId", n.priceRuleId() == null ? null : n.priceRuleId().toString());
            m.put("ruleNote", n.ruleNote());
            m.put("priceCents", n.priceCents());
            return m;
        }).toList();
        var serviceItems = new java.util.ArrayList<Map<String, Object>>();
        long serviceFee = 0;
        if (includeServiceFees) {
            for (var row : jdbc.queryForList("select code,name,price_cents from pn_service_fee_item where active=true order by id")) {
                long price = ((Number) row.get("price_cents")).longValue();
                if (price <= 0) continue;
                var item = new LinkedHashMap<String, Object>();
                item.put("code", row.get("code"));
                item.put("name", row.get("name"));
                item.put("priceCents", price);
                serviceItems.add(item);
                serviceFee += price;
            }
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("roomTypeId", String.valueOf(snapshot.roomTypeId()));
        out.put("roomTypeName", snapshot.roomTypeName());
        out.put("arrival", snapshot.arrival().toString());
        out.put("departure", snapshot.departure().toString());
        out.put("nights", nights.size());
        out.put("nightly", nights);
        out.put("roomFeeCents", snapshot.totalCents());
        out.put("serviceFeeCents", serviceFee);
        out.put("serviceItems", serviceItems);
        out.put("totalCents", snapshot.totalCents() + serviceFee);
        out.put("currency", "CNY");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }

    @GetMapping({"/api/v1/owner/orders/{id}/bill", "/api/v1/staff/orders/{id}/bill"})
    public ResponseEntity<?> bill(HttpServletRequest req, Authentication auth, @PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(billing.bill(id, staff(req) ? null : owner(auth)));
    }

    @GetMapping("/api/v1/staff/orders/{id}/bill/export")
    public ResponseEntity<?> billExport(@PathVariable long id) {
        var bill = billing.bill(id, null);
        String orderNo = String.valueOf(bill.get("orderNo"));
        String safeNo = orderNo.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safeNo.isEmpty()) safeNo = String.valueOf(id);
        byte[] body = ("\uFEFF" + billCsv(bill)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(new org.springframework.http.MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"petnest-bill-" + safeNo + ".csv\"")
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    private static String moneyText(Object cents) {
        long value = cents instanceof Number n ? n.longValue() : 0L;
        return java.math.BigDecimal.valueOf(value).movePointLeft(2).toPlainString();
    }

    private static String csvCell(Object value) {
        if (value == null) return "";
        String text = String.valueOf(value);
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) text = "'" + text;
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    private static void csvRow(StringBuilder sb, Object... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(csvCell(cells[i]));
        }
        sb.append("\r\n");
    }

    @SuppressWarnings("unchecked")
    private static String billCsv(Map<String, Object> bill) {
        var sb = new StringBuilder();
        csvRow(sb, "订单账单");
        csvRow(sb, "订单号", bill.get("orderNo"));
        csvRow(sb, "订单状态", bill.get("status"));
        csvRow(sb, "入住日期", bill.get("arrival"));
        csvRow(sb, "离店日期", bill.get("departure"));
        csvRow(sb, "晚数", bill.get("nights"));
        csvRow(sb, "计价状态", bill.get("pricingStatus"));
        csvRow(sb, "寄养费（元）", moneyText(bill.get("roomFeeCents")));
        csvRow(sb, "服务费（元）", moneyText(bill.get("serviceFeeCents")));
        csvRow(sb, "合计（元）", moneyText(bill.get("totalCents")));
        csvRow(sb, "支付状态", bill.get("paymentStatus"));
        csvRow(sb, "已付（元）", moneyText(bill.get("paidCents")));
        csvRow(sb, "退款（元）", moneyText(bill.get("refundedCents")));
        csvRow(sb, "待收（元）", moneyText(bill.get("outstandingCents")));

        var nightly = (List<Map<String, Object>>) bill.getOrDefault("nightly", List.of());
        if (!nightly.isEmpty()) {
            csvRow(sb);
            csvRow(sb, "逐夜价格");
            csvRow(sb, "住宿夜", "基础价（元）", "规则", "本夜价格（元）");
            for (var n : nightly) {
                csvRow(sb, n.get("night"), moneyText(n.get("basePriceCents")), n.get("ruleNote") == null ? "基础价" : n.get("ruleNote"), moneyText(n.get("priceCents")));
            }
        }
        var serviceItems = (List<Map<String, Object>>) bill.getOrDefault("serviceItems", List.of());
        if (!serviceItems.isEmpty()) {
            csvRow(sb);
            csvRow(sb, "服务费项目");
            csvRow(sb, "项目编码", "项目名称", "金额（元）");
            for (var f : serviceItems) {
                csvRow(sb, f.get("code"), f.get("name"), moneyText(f.get("priceCents")));
            }
        }
        var txns = (List<Map<String, Object>>) bill.getOrDefault("transactions", List.of());
        if (!txns.isEmpty()) {
            csvRow(sb);
            csvRow(sb, "支付流水");
            csvRow(sb, "时间", "类型", "金额（元）", "状态", "说明");
            for (var t : txns) {
                csvRow(sb, t.get("createdAt"), "PAYMENT".equals(t.get("type")) ? "支付" : "退款", moneyText(t.get("amountCents")), t.get("status"), t.get("reason"));
            }
        }
        var changes = (List<Map<String, Object>>) bill.getOrDefault("changes", List.of());
        if (!changes.isEmpty()) {
            csvRow(sb);
            csvRow(sb, "续住变更");
            csvRow(sb, "类型", "原离店日期", "新离店日期", "差额（元）", "说明", "时间");
            for (var c : changes) {
                csvRow(sb, c.get("type"), c.get("oldDeparture"), c.get("newDeparture"), moneyText(c.get("amountDeltaCents")), c.get("note"), c.get("createdAt"));
            }
        }
        var review = bill.get("review");
        if (review instanceof Map<?, ?> r) {
            csvRow(sb);
            csvRow(sb, "评价");
            csvRow(sb, "评分", "内容");
            csvRow(sb, r.get("rating"), r.get("comment"));
        }
        return sb.toString();
    }

    @GetMapping({"/api/v1/owner/orders/{id}/refund-preview", "/api/v1/staff/orders/{id}/refund-preview"})
    public ResponseEntity<?> refundPreview(HttpServletRequest req, Authentication auth, @PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(billing.refundPreview(id, staff(req) ? null : owner(auth)));
    }

    public record Pay(Long amountCents, String note) {}

    @PostMapping({"/api/v1/owner/orders/{id}/pay", "/api/v1/staff/orders/{id}/pay"})
    public ResponseEntity<?> pay(HttpServletRequest req, Authentication auth, @PathVariable long id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody Pay body) {
        Long scope = staff(req) ? null : owner(auth);
        billing.pay(actor(auth), scope, id, body.amountCents(), body.note(), key);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(billing.bill(id, scope));
    }

    public record Extend(Long version, String newDeparture, String note) {}

    @PostMapping({"/api/v1/owner/orders/{id}/extend", "/api/v1/staff/orders/{id}/extend"})
    public ResponseEntity<?> extend(HttpServletRequest req, Authentication auth, @PathVariable long id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody Extend body) {
        Long scope = staff(req) ? null : owner(auth);
        billing.extend(actor(auth), scope, id, body.version(), date(body.newDeparture()), body.note(), key);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(billing.bill(id, scope));
    }

    public record ReviewBody(Integer rating, String comment) {}

    @PostMapping("/api/v1/owner/orders/{id}/review")
    public ResponseEntity<?> review(Authentication auth, @PathVariable long id, @RequestBody ReviewBody body) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(billing.review(owner(auth), id, body.rating(), body.comment()));
    }

    @ExceptionHandler(BookingService.Failure.class)
    public ResponseEntity<?> failure(BookingService.Failure e) { return ResponseEntity.status(e.status).body(Map.of("code", e.code)); }
}
