package com.petnest.admin;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** C 阶段：门店内部异常照护记录、跟进与关闭，不默认推送主人。 */
@RestController
@RequestMapping("/api/v1/staff/care/incidents")
public class IncidentController {
    private static final String ENVIRONMENT_ALERT = "ENVIRONMENT_ALERT";
    private static final Set<String> CATEGORIES = Set.of("REFUSAL", "VOMITING", "DIARRHEA", "INJURY", "TASK_OVERDUE", "OTHER", ENVIRONMENT_ALERT);
    private static final Set<String> STATES = Set.of("OPEN", "FOLLOWING", "CLOSED");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String JOINED_INCIDENTS = """
            select i.*,o.order_no,p.name pet_name,a.display_name handler_name,
                   d.name alert_device_name,e.metric alert_metric,e.opened_value alert_opened_value,e.state alert_state
            from pn_care_incident i join pn_order o on o.id=i.order_id join pn_pet p on p.id=i.pet_id
            left join pn_account a on a.id=i.handler_id
            left join pn_alert_event e on e.id=i.alert_event_id left join pn_device d on d.id=e.device_id
            """;
    private final JdbcTemplate db;
    private final Clock clock;
    private final AlertService alerts;

    public IncidentController(JdbcTemplate db, Clock clock, AlertService alerts) {
        this.db = db;
        this.clock = clock;
        this.alerts = alerts;
    }

    private long actor(Authentication a) {
        var rows = db.queryForList("select id from pn_account where username=? and enabled=true", Long.class, a.getName());
        if (rows.isEmpty()) throw new BookingService.Failure(401, "UNAUTHORIZED");
        return rows.get(0);
    }
    private BookingService.Failure fail(int status, String code) { return new BookingService.Failure(status, code); }
    private Timestamp now() { return Timestamp.from(clock.instant().truncatedTo(ChronoUnit.SECONDS)); }

    public record CreateBody(Long orderId, Long taskId, String category, String description, Long alertEventId) {}
    public record UpdateBody(Long version, String status, String handlingNote, String followUpAt) {}
    public record AssignBody(Long version, Long assigneeId) {}

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) return null;
        try { return LocalDate.parse(value); } catch (RuntimeException e) { throw fail(422, "INVALID_REQUEST"); }
    }

    @GetMapping
    public ResponseEntity<?> list(@RequestParam(required = false) Long orderId, @RequestParam(required = false) String status,
            @RequestParam(required = false) String category, @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        if (page < 1 || page > 1000 || size < 1 || size > 50) throw fail(422, "INVALID_REQUEST");
        if (status != null && !status.isBlank() && !STATES.contains(status)) throw fail(422, "INVALID_REQUEST");
        if (category != null && !category.isBlank() && !CATEGORIES.contains(category)) throw fail(422, "INVALID_REQUEST");
        LocalDate fromDate = parseDate(from);
        LocalDate toDate = parseDate(to);
        if (fromDate != null && toDate != null && (fromDate.isAfter(toDate) || ChronoUnit.DAYS.between(fromDate, toDate) > 366)) {
            throw fail(422, "INVALID_REQUEST");
        }
        var where = new StringBuilder(" where 1=1");
        var args = new ArrayList<Object>();
        if (orderId != null) { if (orderId < 1) throw fail(422, "INVALID_REQUEST"); where.append(" and i.order_id=?"); args.add(orderId); }
        if (status != null && !status.isBlank()) { where.append(" and i.status=?"); args.add(status); }
        if (category != null && !category.isBlank()) { where.append(" and i.category=?"); args.add(category); }
        if (fromDate != null) { where.append(" and i.reported_at>=?"); args.add(Timestamp.from(fromDate.atStartOfDay(ZONE).toInstant())); }
        if (toDate != null) { where.append(" and i.reported_at<?"); args.add(Timestamp.from(toDate.plusDays(1).atStartOfDay(ZONE).toInstant())); }
        long total = db.queryForObject("select count(*) from pn_care_incident i" + where, Long.class, args.toArray());
        args.add(size); args.add((page - 1) * size);
        var items = db.queryForList(JOINED_INCIDENTS + where + " order by i.id desc limit ? offset ?", args.toArray());
        var outItems = new ArrayList<Map<String, Object>>();
        for (var row : items) outItems.add(view(row));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("page", page, "size", size, "total", total, "items", outItems));
    }

    @GetMapping("/handlers")
    public ResponseEntity<?> handlers() {
        var items = new ArrayList<Map<String, Object>>();
        for (var row : db.queryForList("select id,username,display_name from pn_account where account_type='STAFF' and enabled=true order by id")) {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", row.get("id").toString());
            m.put("username", row.get("username"));
            m.put("name", row.get("display_name"));
            items.add(m);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("items", items));
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> get(@PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view(joined(id)));
    }

    private Map<String, Object> joined(long id) {
        var rows = db.queryForList(JOINED_INCIDENTS + " where i.id=?", id);
        if (rows.isEmpty()) throw fail(404, "NOT_FOUND");
        return rows.get(0);
    }

    @PostMapping
    @Transactional
    public ResponseEntity<?> create(Authentication auth, @RequestBody CreateBody body) {
        if (body == null || body.orderId() == null || body.orderId() < 1 || body.category() == null
                || !CATEGORIES.contains(body.category()) || body.description() == null || body.description().isBlank()
                || body.description().length() > 1000 || (body.alertEventId() != null
                    && (body.alertEventId() < 1 || !ENVIRONMENT_ALERT.equals(body.category())))) {
            throw fail(422, "INVALID_REQUEST");
        }
        long actor = actor(auth);
        var orders = db.queryForList("select id,pet_id,status from pn_order where id=? for update", body.orderId());
        if (orders.isEmpty()) throw fail(404, "NOT_FOUND");
        if (!"CHECKED_IN".equals(orders.get(0).get("status"))) throw fail(409, "ORDER_STATE_CHANGED");
        long petId = ((Number) orders.get(0).get("pet_id")).longValue();
        if (body.taskId() != null) {
            if (body.taskId() < 1 || db.queryForObject("select count(*) from pn_care_task where id=? and order_id=?", Long.class, body.taskId(), body.orderId()) == 0) {
                throw fail(422, "INVALID_TASK");
            }
        }
        if (body.alertEventId() != null) {
            alerts.requireAffectedOrder(body.alertEventId(), body.orderId());
            // 订单行锁串行化同单请求，锁定读可读取刚提交的关联工单。
            var linked = db.queryForList("""
                    select id from pn_care_incident where alert_event_id=? and order_id=? and status<>'CLOSED' for update
                    """, Long.class, body.alertEventId(), body.orderId());
            if (!linked.isEmpty()) throw fail(409, "INCIDENT_ALREADY_LINKED");
        }
        var keys = new GeneratedKeyHolder();
        String description = body.description().strip();
        Timestamp ts = now();
        db.update(c -> {
            var s = c.prepareStatement("""
                    insert into pn_care_incident(order_id,pet_id,task_id,category,description,status,reported_by,reported_at,version,alert_event_id)
                    values(?,?,?,?,?,'OPEN',?,?,0,?)
                    """, new String[]{"id"});
            s.setLong(1, body.orderId());
            s.setLong(2, petId);
            if (body.taskId() == null) s.setNull(3, java.sql.Types.BIGINT); else s.setLong(3, body.taskId());
            s.setString(4, body.category());
            s.setString(5, description);
            s.setLong(6, actor);
            s.setTimestamp(7, ts);
            s.setObject(8, body.alertEventId(), java.sql.Types.BIGINT);
            return s;
        }, keys);
        long id = keys.getKey().longValue();
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(view(joined(id)));
    }

    @PatchMapping("/{id}/assign")
    @Transactional
    public ResponseEntity<?> assign(@PathVariable long id, @RequestBody AssignBody body) {
        if (body == null || body.version() == null || body.version() < 0 || body.assigneeId() == null || body.assigneeId() < 1) {
            throw fail(422, "INVALID_REQUEST");
        }
        var rows = db.queryForList("select * from pn_care_incident where id=? for update", id);
        if (rows.isEmpty()) throw fail(404, "NOT_FOUND");
        var row = rows.get(0);
        if (((Number) row.get("version")).longValue() != body.version()) throw fail(409, "VERSION_CONFLICT");
        if ("CLOSED".equals(row.get("status"))) throw fail(409, "INCIDENT_CLOSED");
        if (db.queryForObject("select count(*) from pn_account where id=? and account_type='STAFF' and enabled=true", Long.class, body.assigneeId()) == 0) {
            throw fail(422, "INVALID_ASSIGNEE");
        }
        db.update("update pn_care_incident set handler_id=?, version=version+1 where id=?", body.assigneeId(), id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view(joined(id)));
    }

    @PatchMapping("/{id}")
    @Transactional
    public ResponseEntity<?> update(Authentication auth, @PathVariable long id, @RequestBody UpdateBody body) {
        if (body == null || body.version() == null || body.version() < 0 || body.status() == null || !STATES.contains(body.status())
                || (body.handlingNote() != null && body.handlingNote().length() > 1000)) throw fail(422, "INVALID_REQUEST");
        long actor = actor(auth);
        var rows = db.queryForList("select * from pn_care_incident where id=? for update", id);
        if (rows.isEmpty()) throw fail(404, "NOT_FOUND");
        var row = rows.get(0);
        if (((Number) row.get("version")).longValue() != body.version()) throw fail(409, "VERSION_CONFLICT");
        if ("CLOSED".equals(row.get("status"))) throw fail(409, "INCIDENT_CLOSED");
        String target = body.status();
        String current = row.get("status").toString();
        if ("OPEN".equals(current) && "OPEN".equals(target)) throw fail(422, "INVALID_TRANSITION");
        String note = body.handlingNote() == null ? null : body.handlingNote().strip();
        if (!"OPEN".equals(target) && (note == null || note.isEmpty())) throw fail(422, "HANDLING_NOTE_REQUIRED");
        Timestamp followUp = null;
        if (body.followUpAt() != null && !body.followUpAt().isBlank()) {
            try { followUp = Timestamp.from(Instant.parse(body.followUpAt())); }
            catch (RuntimeException e) { throw fail(422, "INVALID_REQUEST"); }
        }
        Timestamp ts = now();
        Timestamp closedAt = "CLOSED".equals(target) ? ts : null;
        long handlerId = row.get("handler_id") == null ? actor : ((Number) row.get("handler_id")).longValue();
        String mergedNote = note != null && !note.isEmpty() ? note : (row.get("handling_note") == null ? null : row.get("handling_note").toString());
        Timestamp mergedFollow = followUp != null ? followUp : (row.get("follow_up_at") == null ? null : (Timestamp) row.get("follow_up_at"));
        db.update("update pn_care_incident set status=?,handler_id=?,handling_note=?,follow_up_at=?,closed_at=?,version=version+1 where id=?",
                target, handlerId, mergedNote, mergedFollow, closedAt, id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view(joined(id)));
    }

    private Map<String, Object> view(Map<String, Object> row) {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", row.get("id").toString());
        m.put("orderId", row.get("order_id").toString());
        m.put("petId", row.get("pet_id").toString());
        m.put("taskId", row.get("task_id") == null ? null : row.get("task_id").toString());
        if (row.containsKey("order_no")) m.put("orderNo", row.get("order_no"));
        if (row.containsKey("pet_name")) m.put("petName", row.get("pet_name"));
        m.put("category", row.get("category"));
        var alertEventId = row.get("alert_event_id");
        m.put("alertEventId", alertEventId == null ? null : alertEventId.toString());
        m.put("alertSummary", alertEventId == null ? null : Map.of(
                "deviceName", row.get("alert_device_name"),
                "metric", row.get("alert_metric"),
                "openedValue", row.get("alert_opened_value"),
                "state", row.get("alert_state")));
        m.put("description", row.get("description"));
        m.put("status", row.get("status"));
        m.put("reportedBy", row.get("reported_by").toString());
        m.put("reportedAt", ((Timestamp) row.get("reported_at")).toInstant().toString());
        m.put("handlerId", row.get("handler_id") == null ? null : row.get("handler_id").toString());
        if (row.containsKey("handler_name")) m.put("handlerName", row.get("handler_name"));
        m.put("handlingNote", row.get("handling_note"));
        m.put("followUpAt", row.get("follow_up_at") == null ? null : ((Timestamp) row.get("follow_up_at")).toInstant().toString());
        m.put("closedAt", row.get("closed_at") == null ? null : ((Timestamp) row.get("closed_at")).toInstant().toString());
        m.put("version", row.get("version"));
        return m;
    }

    @ExceptionHandler(BookingService.Failure.class)
    public ResponseEntity<?> failure(BookingService.Failure e) { return ResponseEntity.status(e.status).body(Map.of("code", e.code)); }
}
