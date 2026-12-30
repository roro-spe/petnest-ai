package com.petnest.admin;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** D4 经营工作台：支持日期范围查询与 CSV 导出，指标均返回口径说明与明细列表。 */
@RestController
public class DashboardController {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate db;
    private final Clock clock;

    public DashboardController(JdbcTemplate db, Clock clock) { this.db = db; this.clock = clock; }

    private record Range(LocalDate from, LocalDate to, Timestamp start, Timestamp end) {}

    private List<Map<String, Object>> maps(String sql, Object... args) {
        var out = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList(sql, args)) {
            var m = new LinkedHashMap<String, Object>();
            for (var e : row.entrySet()) {
                Object v = e.getValue();
                if (v instanceof Timestamp ts) m.put(e.getKey(), ts.toInstant().toString());
                else if (v instanceof Number || v instanceof Boolean || v == null) m.put(e.getKey(), v);
                else m.put(e.getKey(), v.toString());
            }
            out.add(m);
        }
        return out;
    }

    private long count(String sql, Object... args) {
        Long value = db.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) return null;
        try { return LocalDate.parse(value); } catch (RuntimeException e) { throw new BookingService.Failure(422, "INVALID_REQUEST"); }
    }

    private Range range(String from, String to) {
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        LocalDate fromDate = parseDate(from);
        LocalDate toDate = parseDate(to);
        if (fromDate == null) fromDate = toDate != null ? toDate : today;
        if (toDate == null) toDate = fromDate;
        if (fromDate.isAfter(toDate) || ChronoUnit.DAYS.between(fromDate, toDate) > 366) {
            throw new BookingService.Failure(422, "INVALID_REQUEST");
        }
        return new Range(fromDate, toDate,
                Timestamp.from(fromDate.atStartOfDay(ZONE).toInstant()),
                Timestamp.from(toDate.plusDays(1).atStartOfDay(ZONE).toInstant()));
    }

    @GetMapping("/api/v1/staff/dashboard")
    public ResponseEntity<?> dashboard(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        Range range = range(from, to);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(build(range));
    }

    public record Review(String orderId, String orderNo, String petName, int rating, String comment, String createdAt) {}
    public record Reviews(long count, BigDecimal avgRating, List<Review> recent) {}

    private Reviews reviews(Timestamp start, Timestamp end) {
        var totals = db.queryForMap("""
                select count(*) review_count,avg(cast(r.rating as decimal(10,2))) avg_rating
                from pn_order_review r where r.created_at>=? and r.created_at<?
                """, start, end);
        var recent = db.query("""
                select r.order_id,o.order_no,p.name pet_name,r.rating,r.comment,r.created_at
                from pn_order_review r join pn_order o on o.id=r.order_id join pn_pet p on p.id=o.pet_id
                where r.created_at>=? and r.created_at<?
                order by r.created_at desc,r.id desc limit 5
                """, (row, index) -> new Review(Long.toString(row.getLong("order_id")), row.getString("order_no"),
                row.getString("pet_name"), row.getInt("rating"), row.getString("comment"),
                row.getTimestamp("created_at").toInstant().toString()), start, end);
        return new Reviews(((Number) totals.get("review_count")).longValue(),
                (BigDecimal) totals.get("avg_rating"), recent);
    }

    private Map<String, Object> build(Range r) {
        Timestamp start = r.start();
        Timestamp end = r.end();
        java.sql.Date endBusinessDate = java.sql.Date.valueOf(r.to());

        var checkIns = maps("""
                select o.id order_id,o.order_no,o.slot_id,s.code slot_code,p.name pet_name,o.check_in_at
                from pn_order o join pn_pet p on p.id=o.pet_id join pn_slot s on s.id=o.slot_id
                where o.check_in_at>=? and o.check_in_at<? order by o.check_in_at desc
                """, start, end);
        long checkInCount = count("select count(*) from pn_order o where o.check_in_at>=? and o.check_in_at<?", start, end);
        var checkOuts = maps("""
                select o.id order_id,o.order_no,o.slot_id,s.code slot_code,p.name pet_name,o.check_out_at
                from pn_order o join pn_pet p on p.id=o.pet_id join pn_slot s on s.id=o.slot_id
                where o.check_out_at>=? and o.check_out_at<? order by o.check_out_at desc
                """, start, end);
        long checkOutCount = count("select count(*) from pn_order o where o.check_out_at>=? and o.check_out_at<?", start, end);
        String completedCareFrom = """
                from pn_care_record r join pn_care_task t on t.id=r.task_id join pn_order o on o.id=r.order_id
                join pn_pet p on p.id=o.pet_id join pn_care_plan_item i on i.order_id=t.order_id and i.code=t.item_code
                where r.performed_at>=? and r.performed_at<?
                """;
        var completedCare = maps("""
                select r.task_id,r.order_id,o.order_no,p.name pet_name,i.label,r.note,r.performed_at
                """ + completedCareFrom + " order by r.performed_at desc limit 50", start, end);
        long completedCareCount = count("select count(*) " + completedCareFrom, start, end);
        String pendingFrom = """
                from pn_care_task t join pn_order o on o.id=t.order_id join pn_pet p on p.id=o.pet_id
                join pn_care_plan_item i on i.order_id=t.order_id and i.code=t.item_code
                where t.status in ('PENDING','NEEDS_REVIEW') and t.business_date<=?
                """;
        var pendingTasks = maps("""
                select t.id task_id,t.order_id,o.order_no,p.name pet_name,i.label,t.business_date,t.scheduled_at,t.status
                """ + pendingFrom + " order by t.scheduled_at limit 30", endBusinessDate);
        long pendingTaskCount = count("select count(*) " + pendingFrom, endBusinessDate);
        var openAlerts = maps("""
                select e.id alert_id,e.device_id,d.name device_name,e.metric,e.opened_value,e.threshold,e.opened_at
                from pn_alert_event e join pn_alert_rule r on r.id=e.rule_id join pn_device d on d.id=e.device_id
                where e.state='OPEN' order by e.opened_at desc limit 20
                """);
        long openAlertCount = count("select count(*) from pn_alert_event e where e.state='OPEN'");
        var openIncidents = maps("""
                select i.id incident_id,i.order_id,o.order_no,p.name pet_name,i.category,i.description,i.status,i.reported_at
                from pn_care_incident i join pn_order o on o.id=i.order_id join pn_pet p on p.id=i.pet_id
                where i.status in ('OPEN','FOLLOWING') order by i.reported_at desc limit 20
                """);
        long openIncidentCount = count("select count(*) from pn_care_incident i where i.status in ('OPEN','FOLLOWING')");
        var slots = maps("""
                select s.id slot_id,s.code,s.live_state from pn_slot s
                join pn_room r on r.id=s.room_id join pn_room_type t on t.id=r.room_type_id
                where s.enabled=true and r.active=true and t.active=true order by s.id
                """);
        long occupied = slots.stream().filter(s -> "OCCUPIED".equals(s.get("live_state"))).count();
        long sellable = slots.size();
        double occupancyRate = sellable == 0 ? 0.0 : Math.round(occupied * 10000.0 / sellable) / 10000.0;
        long collected = db.queryForObject("select coalesce(sum(amount_cents),0) from pn_payment_transaction where txn_type='PAYMENT' and status='SUCCEEDED' and created_at>=? and created_at<?", Long.class, start, end);
        long refunded = db.queryForObject("select coalesce(sum(amount_cents),0) from pn_payment_transaction where txn_type='REFUND' and status='SUCCEEDED' and created_at>=? and created_at<?", Long.class, start, end);
        long outstanding = 0;
        for (var row : db.queryForList("select o.id,o.total_cents from pn_order o where o.status<>'CANCELLED' and o.total_cents>0")) {
            long orderId = ((Number) row.get("id")).longValue();
            long total = ((Number) row.get("total_cents")).longValue();
            long paid = db.queryForObject("select coalesce(sum(amount_cents),0) from pn_payment_transaction where order_id=? and txn_type='PAYMENT' and status='SUCCEEDED'", Long.class, orderId);
            long refund = db.queryForObject("select coalesce(sum(amount_cents),0) from pn_payment_transaction where order_id=? and txn_type='REFUND' and status='SUCCEEDED'", Long.class, orderId);
            outstanding += Math.max(0, total - (paid - refund));
        }

        var out = new LinkedHashMap<String, Object>();
        out.put("date", r.to().toString());
        out.put("from", r.from().toString());
        out.put("to", r.to().toString());
        out.put("generatedAt", clock.instant().toString());
        out.put("checkIns", Map.of("count", checkInCount, "items", checkIns));
        out.put("checkOuts", Map.of("count", checkOutCount, "items", checkOuts));
        out.put("completedCare", Map.of("count", completedCareCount, "items", completedCare));
        out.put("pendingTasks", Map.of("count", pendingTaskCount, "items", pendingTasks));
        out.put("openAlerts", Map.of("count", openAlertCount, "items", openAlerts));
        out.put("openIncidents", Map.of("count", openIncidentCount, "items", openIncidents));
        out.put("slots", Map.of("sellable", sellable, "occupied", occupied, "occupancyRate", occupancyRate, "items", slots));
        out.put("reviews", reviews(start, end));
        out.put("finance", Map.of("todayCollectedCents", collected, "todayRefundedCents", refunded, "openOutstandingCents", outstanding));
        out.put("definitions", Map.of(
                "occupancyRate", "入住率 = 当前在住房位数 / 可售房位数；可售房位=启用房位且所属房间、房型启用；为实时快照，不随日期范围变化",
                "todayCollectedCents", "实收 = 所选日期范围（上海时区自然日，默认今日）内成功支付流水合计",
                "todayRefundedCents", "退款 = 所选日期范围（上海时区自然日，默认今日）内成功退款流水合计",
                "openOutstandingCents", "待收合计 = 未取消且已计价订单的应收总额 - 已成功实收 + 已成功退款；为当前快照",
                "pendingTasks", "待办/待补核照护 = 截至所选结束日期（默认今日）仍未完成的照护任务，含历史逾期",
                "openIncidents", "开放异常 = 当前处于待处理或跟进中的异常记录数；为实时快照"));
        return out;
    }

    @GetMapping("/api/v1/staff/dashboard/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        Range range = range(from, to);
        String csv = toCsv(build(range), range);
        byte[] body = ("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8);
        String filename = "petnest-workbench-" + range.from() + "_" + range.to() + ".csv";
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(body);
    }

    private String toCsv(Map<String, Object> data, Range range) {
        StringBuilder sb = new StringBuilder();
        Map<String, Object> definitions = mapOf(data.get("definitions"));
        Map<String, Object> finance = mapOf(data.get("finance"));
        Map<String, Object> slots = mapOf(data.get("slots"));
        csvRow(sb, "宠栖智联经营工作台");
        csvRow(sb, "日期范围", range.from() + " 至 " + range.to());
        csvRow(sb, "生成时间", data.get("generatedAt"));
        csvRow(sb, "说明", "经营指标按所选日期范围统计；入住率、开放告警、开放异常为当前实时快照");
        sb.append('\n');
        csvRow(sb, "指标", "数值", "口径");
        csvRow(sb, "入住单数", sectionCount(data, "checkIns"), "所选日期范围内入住时间落在区间内的订单数");
        csvRow(sb, "离店单数", sectionCount(data, "checkOuts"), "所选日期范围内离店时间落在区间内的订单数");
        csvRow(sb, "完成照护", sectionCount(data, "completedCare"), "所选日期范围内已打卡的照护记录数");
        csvRow(sb, "待办/待补核照护", sectionCount(data, "pendingTasks"), definitions.get("pendingTasks"));
        csvRow(sb, "开放告警", sectionCount(data, "openAlerts"), "当前状态为 OPEN 的告警数；为实时快照");
        csvRow(sb, "开放异常", sectionCount(data, "openIncidents"), definitions.get("openIncidents"));
        double rate = ((Number) slots.get("occupancyRate")).doubleValue();
        csvRow(sb, "入住率", String.format(Locale.ROOT, "%.1f%%", rate * 100), definitions.get("occupancyRate"));
        csvRow(sb, "实收(元)", yuan(((Number) finance.get("todayCollectedCents")).longValue()), definitions.get("todayCollectedCents"));
        csvRow(sb, "退款(元)", yuan(((Number) finance.get("todayRefundedCents")).longValue()), definitions.get("todayRefundedCents"));
        csvRow(sb, "待收合计(元)", yuan(((Number) finance.get("openOutstandingCents")).longValue()), definitions.get("openOutstandingCents"));

        csvSection(sb, "入住明细", "订单号", "宠物", "房位", "入住时间");
        for (var row : sectionItems(data, "checkIns")) {
            csvRow(sb, row.get("order_no"), row.get("pet_name"), row.get("slot_code"), row.get("check_in_at"));
        }
        csvSection(sb, "离店明细", "订单号", "宠物", "房位", "离店时间");
        for (var row : sectionItems(data, "checkOuts")) {
            csvRow(sb, row.get("order_no"), row.get("pet_name"), row.get("slot_code"), row.get("check_out_at"));
        }
        csvSection(sb, "完成照护明细", "订单号", "宠物", "项目", "执行时间", "备注");
        for (var row : sectionItems(data, "completedCare")) {
            csvRow(sb, row.get("order_no"), row.get("pet_name"), row.get("label"), row.get("performed_at"), row.get("note"));
        }
        csvSection(sb, "待办照护明细", "订单号", "宠物", "项目", "业务日期", "计划时间", "状态");
        for (var row : sectionItems(data, "pendingTasks")) {
            csvRow(sb, row.get("order_no"), row.get("pet_name"), row.get("label"), row.get("business_date"), row.get("scheduled_at"), row.get("status"));
        }
        csvSection(sb, "开放告警明细", "设备", "指标", "开启值", "阈值", "开启时间");
        for (var row : sectionItems(data, "openAlerts")) {
            csvRow(sb, row.get("device_name"), row.get("metric"), row.get("opened_value"), row.get("threshold"), row.get("opened_at"));
        }
        csvSection(sb, "开放异常明细", "订单号", "宠物", "类型", "状态", "描述", "报告时间");
        for (var row : sectionItems(data, "openIncidents")) {
            csvRow(sb, row.get("order_no"), row.get("pet_name"), row.get("category"), row.get("status"), row.get("description"), row.get("reported_at"));
        }
        return sb.toString();
    }

    private void csvSection(StringBuilder sb, String title, String... headers) {
        sb.append('\n');
        csvRow(sb, title);
        csvRow(sb, (Object[]) headers);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapOf(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> sectionItems(Map<String, Object> data, String key) {
        Object section = data.get(key);
        if (!(section instanceof Map<?, ?> map)) return List.of();
        Object items = map.get("items");
        return items instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }

    private long sectionCount(Map<String, Object> data, String key) {
        Object count = mapOf(data.get(key)).get("count");
        return count instanceof Number number ? number.longValue() : 0L;
    }

    private String yuan(long cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    private void csvRow(StringBuilder sb, Object... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(csvCell(cells[i]));
        }
        sb.append('\n');
    }

    private String csvCell(Object value) {
        if (value == null) return "";
        String text = value.toString();
        // 避免表格软件把以公式符号开头的单元格当公式执行。
        if (!text.isEmpty() && "=+-@".indexOf(text.charAt(0)) >= 0) text = "'" + text;
        if (text.indexOf(',') >= 0 || text.indexOf('"') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    @ExceptionHandler(BookingService.Failure.class)
    public ResponseEntity<?> failure(BookingService.Failure e) {
        return ResponseEntity.status(e.status).body(Map.of("code", e.code));
    }
}
