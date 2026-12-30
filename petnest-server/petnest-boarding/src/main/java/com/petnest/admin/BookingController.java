package com.petnest.admin;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public class BookingController {
    private final JdbcTemplate jdbc;
    private final BookingService service;
    private final StayService stays;
    private final Clock clock;
    private final NotificationService notifications;
    private final HealthService health;
    private final IotDeviceService devices;
    public BookingController(JdbcTemplate jdbc, BookingService service, StayService stays, Clock clock) {
        this(jdbc, service, stays, clock, null, null, null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public BookingController(JdbcTemplate jdbc, BookingService service, StayService stays, Clock clock,
            NotificationService notifications, HealthService health, IotDeviceService devices) {
        this.jdbc=jdbc; this.service=service; this.stays=stays; this.clock=clock;
        this.notifications=notifications; this.health=health; this.devices=devices;
    }
    public record Create(String ownerId,String petId,String slotId,String arrival,String departure) {}
    public record Cancel(Long version,String reason) {}
    private boolean staff(HttpServletRequest r) { return r.getRequestURI().startsWith("/api/v1/staff/"); }
    private long actor(Authentication a) { return jdbc.queryForObject("select id from pn_account where username=? and enabled=true",Long.class,a.getName()); }
    private long owner(Authentication a) {
        var rows=jdbc.queryForList("select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username=? and a.enabled=true and o.active=true",Long.class,a.getName());
        if(rows.isEmpty()) throw new BookingService.Failure(404,"NOT_FOUND"); return rows.get(0);
    }
    private long id(String value) { try { long n=Long.parseLong(value); if(n>0) return n; } catch(RuntimeException ignored) {} throw new BookingService.Failure(422,"INVALID_REQUEST"); }
    private LocalDate date(String s) { try { return LocalDate.parse(s); } catch(RuntimeException e) { throw new BookingService.Failure(422,"INVALID_DATE_RANGE"); } }
    private void range(LocalDate a,LocalDate b) { if(a.getYear()<1000 || b.getYear()>9999 || !b.isAfter(a) || ChronoUnit.DAYS.between(a,b)>365) throw new BookingService.Failure(422,"INVALID_DATE_RANGE"); }
    private Map<String,Object> order(long id,Long owner) {
        var rows=jdbc.queryForList("""
            select o.id,o.order_no,o.owner_id,o.pet_id,o.slot_id,o.arrival,o.departure,o.status,o.version,o.check_in_at,o.check_out_at,
                   o.total_cents,coalesce(pay.status,'UNPAID') payment_status,coalesce(pay.paid_cents,0) paid_cents,coalesce(pay.refunded_cents,0) refunded_cents,
                   s.code slot_code,p.name pet_name,p.species species,ow.phone owner_phone,a.display_name owner_name
            from pn_order o join pn_slot s on s.id=o.slot_id join pn_pet p on p.id=o.pet_id
            join pn_owner ow on ow.id=o.owner_id join pn_account a on a.id=ow.account_id
            left join pn_order_payment pay on pay.order_id=o.id where o.id=?
            """,id);
        if(rows.isEmpty() || (owner!=null && ((Number)rows.get(0).get("owner_id")).longValue()!=owner)) throw new BookingService.Failure(404,"NOT_FOUND");
        return orderViews(rows, owner == null).get(0);
    }
    private List<Map<String,Object>> orderViews(List<Map<String,Object>> rows, boolean isStaff) {
        var reservedPets = rows.stream().filter(row -> "RESERVED".equals(row.get("status")))
                .map(row -> ((Number) row.get("pet_id")).longValue()).distinct().toList();
        var healthByPet = isStaff && health != null ? health.checkInSummaries(reservedPets) : Map.of();
        return rows.stream().map(row -> {
            var view = mapOrder(row);
            if (isStaff && "RESERVED".equals(row.get("status"))) {
                view.put("petHealthSummary", healthByPet.get(((Number) row.get("pet_id")).longValue()));
            }
            return view;
        }).toList();
    }
    private Map<String,Object> mapOrder(Map<String,Object> r) {
        var m=new LinkedHashMap<String,Object>();
        for(String k:List.of("id","owner_id","pet_id","slot_id")) m.put(switch(k){case "owner_id"->"ownerId";case "pet_id"->"petId";case "slot_id"->"slotId";default->k;},r.get(k).toString());
        m.put("orderNo",r.get("order_no"));m.put("slotCode",r.get("slot_code"));m.put("petName",r.get("pet_name"));m.put("ownerName",r.get("owner_name"));m.put("ownerPhone",r.get("owner_phone"));m.put("species",r.get("species"));m.put("arrival",r.get("arrival").toString());m.put("departure",r.get("departure").toString());m.put("status",r.get("status"));m.put("version",r.get("version"));m.put("checkInAt",r.get("check_in_at")==null?null:((java.sql.Timestamp)r.get("check_in_at")).toInstant().toString());m.put("checkOutAt",r.get("check_out_at")==null?null:((java.sql.Timestamp)r.get("check_out_at")).toInstant().toString());
        long totalCents=r.get("total_cents")==null?0L:((Number)r.get("total_cents")).longValue();
        long paidCents=r.get("paid_cents")==null?0L:((Number)r.get("paid_cents")).longValue();
        long refundedCents=r.get("refunded_cents")==null?0L:((Number)r.get("refunded_cents")).longValue();
        long outstanding="CANCELLED".equals(r.get("status"))?0L:Math.max(0L,totalCents-(paidCents-refundedCents));
        m.put("totalCents",totalCents);m.put("priced",totalCents>0);m.put("currency","CNY");m.put("paymentStatus",r.get("payment_status")==null?"UNPAID":r.get("payment_status"));m.put("paidCents",paidCents);m.put("refundedCents",refundedCents);m.put("outstandingCents",outstanding);return m;
    }
    @PostMapping({"/api/v1/owner/orders","/api/v1/staff/orders"})
    public ResponseEntity<?> create(HttpServletRequest req,Authentication auth,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Create body) {
        boolean isStaff=staff(req); if(!isStaff && body.ownerId()!=null) throw new BookingService.Failure(422,"INVALID_REQUEST");
        long ownerId=isStaff?id(body.ownerId()):owner(auth); LocalDate arrival=date(body.arrival()),departure=date(body.departure()); range(arrival,departure);
        long id=service.create(actor(auth),ownerId,id(body.petId()),id(body.slotId()),arrival,departure,key);
        if(notifications!=null)notifications.notifyOwner(ownerId,"ORDER_CREATED:"+id,"BOOKING","预约成功","订单已创建："+arrival+" 至 "+departure+"，请及时完成支付。",id);
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(order(id,isStaff?null:ownerId));
    }
    @PostMapping({"/api/v1/owner/orders/{id}/cancel","/api/v1/staff/orders/{id}/cancel"})
    public ResponseEntity<?> cancel(HttpServletRequest req,Authentication auth,@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Cancel body) {
        if(body.version()==null) throw new BookingService.Failure(422,"INVALID_REQUEST");
        Long scope=staff(req)?null:owner(auth); service.cancel(actor(auth),scope,id,body.version(),body.reason(),key);
        Long ownerId=jdbc.queryForObject("select owner_id from pn_order where id=?",Long.class,id);
        if(notifications!=null)notifications.notifyOwner(ownerId,"ORDER_CANCELLED:"+id,"BOOKING","预约已取消","订单已取消，退款与费用明细请查看订单账单。",id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(order(id,scope));
    }
    @GetMapping({"/api/v1/owner/orders/{id}","/api/v1/staff/orders/{id}"})
    public ResponseEntity<?> get(HttpServletRequest req,Authentication auth,@PathVariable long id) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(order(id,staff(req)?null:owner(auth))); }
    @GetMapping({"/api/v1/owner/orders","/api/v1/staff/orders"})
    public ResponseEntity<?> list(HttpServletRequest req,Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size,
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="") String orderNo) {
        if(page<1||page>1000||size<1||size>50) throw new BookingService.Failure(422,"INVALID_REQUEST");
        if ((!status.isEmpty() && !Set.of("RESERVED", "CHECKED_IN", "CHECKED_OUT", "CANCELLED").contains(status)) || orderNo.length() > 64)
            throw new BookingService.Failure(422,"INVALID_REQUEST");
        var conditions = new ArrayList<String>();
        var args = new ArrayList<Object>();
        if (!staff(req)) {
            conditions.add("o.owner_id=?");
            args.add(owner(auth));
        }
        if (!status.isEmpty()) {
            conditions.add("o.status=?");
            args.add(status);
        }
        if (!orderNo.isBlank()) {
            conditions.add("locate(?, o.order_no)>0");
            args.add(orderNo.strip());
        }
        String where = conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);
        long total=jdbc.queryForObject("select count(*) from pn_order o"+where,Long.class,args.toArray());
        args.add(size);
        args.add((page-1)*size);
        var rows=jdbc.queryForList("select o.id,o.order_no,o.owner_id,o.pet_id,o.slot_id,o.arrival,o.departure,o.status,o.version,o.check_in_at,o.check_out_at,o.total_cents,coalesce(pay.status,'UNPAID') payment_status,coalesce(pay.paid_cents,0) paid_cents,coalesce(pay.refunded_cents,0) refunded_cents,s.code slot_code,p.name pet_name,p.species species,ow.phone owner_phone,a.display_name owner_name from pn_order o join pn_slot s on s.id=o.slot_id join pn_pet p on p.id=o.pet_id join pn_owner ow on ow.id=o.owner_id join pn_account a on a.id=ow.account_id left join pn_order_payment pay on pay.order_id=o.id"+where+" order by o.id desc limit ? offset ?",args.toArray());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("page",page,"size",size,"total",total,"items",orderViews(rows,staff(req))));
    }
    @GetMapping({"/api/v1/owner/availability","/api/v1/staff/availability"})
    public ResponseEntity<?> availability(HttpServletRequest req,Authentication auth,@RequestParam String petId,@RequestParam String arrival,@RequestParam String departure) {
        long pet=id(petId); LocalDate a=date(arrival),b=date(departure); range(a,b); service.rejectExpiredRange(a,b); Long scope=staff(req)?null:owner(auth);
        var pets=jdbc.queryForList("select p.owner_id,p.species from pn_pet p join pn_owner o on o.id=p.owner_id join pn_account a on a.id=o.account_id where p.id=? and p.active=true and o.active=true and a.enabled=true and a.account_type='OWNER'",pet);
        if(pets.isEmpty() || (scope!=null && ((Number)pets.get(0).get("owner_id")).longValue()!=scope)) throw new BookingService.Failure(404,"NOT_FOUND");
        if (jdbc.queryForObject("select count(*) from pn_occupancy_night where pet_id=? and night>=? and night<?",Long.class,pet,a,b)>0)
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(List.of());
        var rows=jdbc.queryForList("""
            select s.id slot_id,s.code slot_code,s.live_state,r.name room_name,t.name type_name from pn_slot s
            join pn_room r on r.id=s.room_id join pn_room_type t on t.id=r.room_type_id
            join pn_room_type_species sp on sp.room_type_id=t.id
            where s.enabled=true and r.active=true and t.active=true and sp.species=?
            and not exists(select 1 from pn_occupancy_night n where n.slot_id=s.id and n.night>=? and n.night<?)
            order by s.id
            """,pets.get(0).get("species"),a,b);
        boolean isStaff = scope == null;
        var environment = isStaff && devices != null
                ? devices.slotEnvironments(rows.stream().map(r -> ((Number) r.get("slot_id")).longValue()).toList()) : Map.of();
        var out = rows.stream().map(r -> {
            long slotId = ((Number) r.get("slot_id")).longValue();
            var slot = new LinkedHashMap<String,Object>();
            slot.put("slotId", String.valueOf(slotId));
            slot.put("slotCode", r.get("slot_code"));
            slot.put("roomName", r.get("room_name"));
            slot.put("roomTypeName", r.get("type_name"));
            if (isStaff) {
                slot.put("liveState", r.get("live_state"));
                slot.put("environment", environment.get(slotId));
            }
            return slot;
        }).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }
    @GetMapping("/api/v1/staff/calendar")
    public ResponseEntity<?> calendar(@RequestParam String from,@RequestParam String to) {
        LocalDate a=date(from),b=date(to); range(a,b);
        // 一次联表查房位+房间+房型三级启用；占用按日期范围一次取出，再按 slot_id 分组，避免逐房位重复查询。
        var slots=jdbc.queryForList("""
            select s.id,s.code,s.live_state,s.enabled,s.version,s.current_order_id,s.cleaning_order_id,
                   r.active room_active,t.active type_active
            from pn_slot s
            join pn_room r on r.id=s.room_id
            join pn_room_type t on t.id=r.room_type_id
            order by s.id
            """);
        var nights=jdbc.queryForList("select slot_id,night from pn_occupancy_night where night>=? and night<?",a,b);
        var environment = devices == null ? Map.of()
                : devices.slotEnvironments(slots.stream().map(r -> ((Number) r.get("id")).longValue()).toList());
        Map<Long,Set<String>> occupiedBySlot=new HashMap<>();
        for(var n:nights) occupiedBySlot.computeIfAbsent(((Number)n.get("slot_id")).longValue(),k->new HashSet<>()).add(n.get("night").toString());
        var out=new ArrayList<Map<String,Object>>();
        for(var s:slots) {
            long slotId=((Number)s.get("id")).longValue();
            boolean slotEnabled=Boolean.TRUE.equals(s.get("enabled"));
            boolean roomActive=Boolean.TRUE.equals(s.get("room_active"));
            boolean typeActive=Boolean.TRUE.equals(s.get("type_active"));
            boolean salesEnabled=slotEnabled && roomActive && typeActive;
            String disabledReason=disabledReason(slotEnabled,roomActive,typeActive);
            Set<String> occupied=occupiedBySlot.getOrDefault(slotId,Set.of());
            var days=new ArrayList<Map<String,String>>();
            for(LocalDate d=a;d.isBefore(b);d=d.plusDays(1)) days.add(Map.of("date",d.toString(),"status",occupied.contains(d.toString())?"RESERVED":"AVAILABLE"));
            var row=new LinkedHashMap<String,Object>();
            row.put("slotId",String.valueOf(slotId));
            row.put("slotCode",s.get("code"));
            row.put("liveState",s.get("live_state"));
            row.put("environment", environment.get(slotId));
            row.put("enabled",s.get("enabled"));
            row.put("salesEnabled",salesEnabled);
            row.put("disabledReason",disabledReason);
            row.put("version",s.get("version"));
            row.put("currentOrderId",s.get("current_order_id")==null?"":s.get("current_order_id").toString());
            row.put("cleaningOrderId",s.get("cleaning_order_id")==null?"":s.get("cleaning_order_id").toString());
            row.put("dates",days);
            out.add(row);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }
    private String disabledReason(boolean slotEnabled,boolean roomActive,boolean typeActive) {
        if(!slotEnabled) return "SLOT_DISABLED";
        if(!roomActive) return "ROOM_DISABLED";
        if(!typeActive) return "ROOM_TYPE_DISABLED";
        return "";
    }
    public record Stay(Long version,String note) {}
    public record Cleaning(Long version,String previousOrderId,String note) {}
    @PostMapping("/api/v1/staff/orders/{id}/{action:check-in|check-out}")
    public ResponseEntity<?> stay(Authentication auth,@PathVariable long id,@PathVariable String action,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Stay body) {
        if(body.version()==null) throw new BookingService.Failure(422,"INVALID_REQUEST");
        stays.act(actor(auth),id,body.version(),body.note(),key,action.equals("check-in")?"CHECK_IN":"CHECK_OUT");
        Long ownerId=jdbc.queryForObject("select owner_id from pn_order where id=?",Long.class,id);
        boolean checkIn=action.equals("check-in");
        if(notifications!=null)notifications.notifyOwner(ownerId,(checkIn?"CHECK_IN:":"CHECK_OUT:")+id,"STAY",checkIn?"宠物已入住":"宠物已离店",
                checkIn?"订单已办理入住，门店将按计划开始照护。":"订单已办理离店，感谢您的信任。",id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(order(id,null));
    }
    @PostMapping("/api/v1/staff/slots/{id}/confirm-cleaning")
    public ResponseEntity<?> clean(Authentication auth,@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Cleaning body) {
        if(body.version()==null) throw new BookingService.Failure(422,"INVALID_REQUEST");
        stays.clean(actor(auth),id,id(body.previousOrderId()),body.version(),body.note(),key);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("slotId",String.valueOf(id)));
    }
    @ExceptionHandler(BookingService.Failure.class)
    public ResponseEntity<?> failure(BookingService.Failure e) { return ResponseEntity.status(e.status).body(Map.of("code",e.code)); }
}
