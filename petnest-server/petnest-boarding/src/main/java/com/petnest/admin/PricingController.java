package com.petnest.admin;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** 管理端房型基础价与日期覆盖规则维护，复用库存权限 staff:inventory:manage。 */
@RestController
@RequestMapping("/api/v1/staff/inventory/pricing")
public class PricingController {
    private final JdbcTemplate jdbc;

    public PricingController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private ResponseEntity<?> fail(int status, String code) { return ResponseEntity.status(status).body(Map.of("code", code)); }

    @GetMapping
    public ResponseEntity<?> list() {
        var types = jdbc.queryForList("select id,code,name,active,base_price_cents from pn_room_type order by id").stream().map(r -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", r.get("id").toString());
            m.put("code", r.get("code"));
            m.put("name", r.get("name"));
            m.put("active", r.get("active"));
            m.put("basePriceCents", r.get("base_price_cents"));
            return m;
        }).toList();
        var rules = jdbc.queryForList("""
                select p.*, t.code room_type_code, t.name room_type_name
                from pn_price_rule p join pn_room_type t on t.id=p.room_type_id order by p.id
                """).stream().map(r -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", r.get("id").toString());
            m.put("roomTypeId", r.get("room_type_id").toString());
            m.put("roomTypeCode", r.get("room_type_code"));
            m.put("roomTypeName", r.get("room_type_name"));
            m.put("startDate", r.get("start_date").toString());
            m.put("endDate", r.get("end_date").toString());
            m.put("priceCents", r.get("price_cents"));
            m.put("priority", r.get("priority"));
            m.put("note", r.get("note"));
            return m;
        }).toList();
        var serviceFees = jdbc.queryForList("select id,code,name,price_cents,active,note from pn_service_fee_item order by id").stream().map(r -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", r.get("id").toString());
            m.put("code", r.get("code"));
            m.put("name", r.get("name"));
            m.put("priceCents", r.get("price_cents"));
            m.put("active", r.get("active"));
            m.put("note", r.get("note"));
            return m;
        }).toList();
        var out = new LinkedHashMap<String, Object>();
        out.put("roomTypes", types);
        out.put("rules", rules);
        out.put("serviceFees", serviceFees);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }

    public record Price(Long basePriceCents) {}

    @PutMapping("/room-types/{id}")
    @Transactional
    public ResponseEntity<?> price(Authentication auth, @PathVariable long id, @RequestBody Price body) {
        if (body.basePriceCents() == null || body.basePriceCents() <= 0 || body.basePriceCents() > 100_000_000L) {
            return fail(422, "INVALID_PRICE");
        }
        if (jdbc.queryForList("select id from pn_inventory_mutex where id=1 for update").isEmpty()) return fail(503, "INVENTORY_BUSY");
        if (jdbc.update("update pn_room_type set base_price_cents=? where id=?", body.basePriceCents(), id) == 0) {
            return fail(404, "NOT_FOUND");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("id", String.valueOf(id), "basePriceCents", body.basePriceCents()));
    }

    public record RuleBody(Long roomTypeId, String startDate, String endDate, Long priceCents, Integer priority, String note) {}

    @PostMapping("/rules")
    @Transactional
    public ResponseEntity<?> createRule(Authentication auth, @RequestBody RuleBody body) {
        if (body.roomTypeId() == null || body.roomTypeId() < 1 || body.priceCents() == null || body.priceCents() <= 0
                || body.priceCents() > 100_000_000L || body.startDate() == null || body.endDate() == null
                || (body.priority() != null && (body.priority() < 0 || body.priority() > 999))
                || (body.note() != null && body.note().length() > 200)) {
            return fail(422, "INVALID_PRICE_RULE");
        }
        LocalDate start, end;
        try { start = LocalDate.parse(body.startDate()); end = LocalDate.parse(body.endDate()); }
        catch (RuntimeException e) { return fail(422, "INVALID_PRICE_RULE"); }
        if (end.isBefore(start) || ChronoUnit.DAYS.between(start, end) > 366) return fail(422, "INVALID_PRICE_RULE");
        if (jdbc.queryForList("select id from pn_inventory_mutex where id=1 for update").isEmpty()) return fail(503, "INVENTORY_BUSY");
        if (jdbc.queryForList("select id from pn_room_type where id=?", body.roomTypeId()).isEmpty()) return fail(404, "NOT_FOUND");
        long actor = jdbc.queryForObject("select id from pn_account where username=? and enabled=true", Long.class, auth.getName());
        var keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var s = c.prepareStatement("insert into pn_price_rule(room_type_id,start_date,end_date,price_cents,priority,note,created_by) values(?,?,?,?,?,?,?)", new String[]{"id"});
            s.setLong(1, body.roomTypeId());
            s.setObject(2, start);
            s.setObject(3, end);
            s.setLong(4, body.priceCents());
            s.setInt(5, body.priority() == null ? 0 : body.priority());
            s.setString(6, body.note() == null ? null : body.note().strip());
            s.setLong(7, actor);
            return s;
        }, keys);
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(Map.of("id", String.valueOf(keys.getKey().longValue())));
    }

    @PutMapping("/rules/{id}")
    @Transactional
    public ResponseEntity<?> updateRule(@PathVariable long id, @RequestBody RuleBody body) {
        if (body == null || body.roomTypeId() == null || body.roomTypeId() < 1 || body.priceCents() == null || body.priceCents() <= 0
                || body.priceCents() > 100_000_000L || body.startDate() == null || body.endDate() == null
                || (body.priority() != null && (body.priority() < 0 || body.priority() > 999))
                || (body.note() != null && body.note().length() > 200)) {
            return fail(422, "INVALID_PRICE_RULE");
        }
        LocalDate start, end;
        try { start = LocalDate.parse(body.startDate()); end = LocalDate.parse(body.endDate()); }
        catch (RuntimeException e) { return fail(422, "INVALID_PRICE_RULE"); }
        if (end.isBefore(start) || ChronoUnit.DAYS.between(start, end) > 366) return fail(422, "INVALID_PRICE_RULE");
        if (jdbc.queryForList("select id from pn_inventory_mutex where id=1 for update").isEmpty()) return fail(503, "INVENTORY_BUSY");
        if (jdbc.queryForList("select id from pn_room_type where id=?", body.roomTypeId()).isEmpty()) return fail(404, "NOT_FOUND");
        int updated = jdbc.update("""
                update pn_price_rule set room_type_id=?, start_date=?, end_date=?, price_cents=?, priority=?, note=? where id=?
                """, body.roomTypeId(), start, end, body.priceCents(), body.priority() == null ? 0 : body.priority(),
                body.note() == null ? null : body.note().strip(), id);
        if (updated == 0) return fail(404, "NOT_FOUND");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("id", String.valueOf(id)));
    }

    @DeleteMapping("/rules/{id}")
    @Transactional
    public ResponseEntity<?> deleteRule(@PathVariable long id) {
        if (jdbc.queryForList("select id from pn_inventory_mutex where id=1 for update").isEmpty()) return fail(503, "INVENTORY_BUSY");
        if (jdbc.update("delete from pn_price_rule where id=?", id) == 0) return fail(404, "NOT_FOUND");
        return ResponseEntity.noContent().build();
    }

    public record ServiceFeeBody(String code, String name, Long priceCents, Boolean active, String note) {}

    private boolean validServiceFee(ServiceFeeBody body) {
        if (body == null) return false;
        if (body.code() == null || body.code().strip().isEmpty() || body.code().strip().length() > 32) return false;
        if (body.name() == null || body.name().strip().isEmpty() || body.name().strip().length() > 64) return false;
        if (body.priceCents() == null || body.priceCents() <= 0 || body.priceCents() > 100_000_000L) return false;
        if (body.active() == null) return false;
        return body.note() == null || body.note().strip().length() <= 200;
    }

    @PostMapping("/service-fees")
    @Transactional
    public ResponseEntity<?> createServiceFee(Authentication auth, @RequestBody ServiceFeeBody body) {
        if (!validServiceFee(body)) return fail(422, "INVALID_SERVICE_FEE");
        if (jdbc.queryForList("select id from pn_inventory_mutex where id=1 for update").isEmpty()) return fail(503, "INVENTORY_BUSY");
        String code = body.code().strip();
        if (jdbc.queryForObject("select count(*) from pn_service_fee_item where code=?", Long.class, code) > 0) {
            return fail(409, "FEE_CODE_CONFLICT");
        }
        long actor = jdbc.queryForObject("select id from pn_account where username=? and enabled=true", Long.class, auth.getName());
        var keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var s = c.prepareStatement("insert into pn_service_fee_item(code,name,price_cents,active,note,created_by) values(?,?,?,?,?,?)", new String[]{"id"});
            s.setString(1, code);
            s.setString(2, body.name().strip());
            s.setLong(3, body.priceCents());
            s.setBoolean(4, body.active());
            s.setString(5, body.note() == null ? null : body.note().strip());
            s.setLong(6, actor);
            return s;
        }, keys);
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(Map.of("id", String.valueOf(keys.getKey().longValue())));
    }

    @PutMapping("/service-fees/{id}")
    @Transactional
    public ResponseEntity<?> updateServiceFee(@PathVariable long id, @RequestBody ServiceFeeBody body) {
        if (!validServiceFee(body)) return fail(422, "INVALID_SERVICE_FEE");
        if (jdbc.queryForList("select id from pn_inventory_mutex where id=1 for update").isEmpty()) return fail(503, "INVENTORY_BUSY");
        if (jdbc.queryForList("select id from pn_service_fee_item where id=?", id).isEmpty()) return fail(404, "NOT_FOUND");
        String code = body.code().strip();
        if (jdbc.queryForObject("select count(*) from pn_service_fee_item where code=? and id<>?", Long.class, code, id) > 0) {
            return fail(409, "FEE_CODE_CONFLICT");
        }
        jdbc.update("update pn_service_fee_item set code=?, name=?, price_cents=?, active=?, note=? where id=?",
                code, body.name().strip(), body.priceCents(), body.active(), body.note() == null ? null : body.note().strip(), id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("id", String.valueOf(id)));
    }

    @DeleteMapping("/service-fees/{id}")
    @Transactional
    public ResponseEntity<?> deleteServiceFee(@PathVariable long id) {
        if (jdbc.queryForList("select id from pn_inventory_mutex where id=1 for update").isEmpty()) return fail(503, "INVENTORY_BUSY");
        if (jdbc.update("delete from pn_service_fee_item where id=?", id) == 0) return fail(404, "NOT_FOUND");
        return ResponseEntity.noContent().build();
    }
}
