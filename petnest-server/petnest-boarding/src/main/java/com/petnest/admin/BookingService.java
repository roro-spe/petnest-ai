package com.petnest.admin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BookingService {
    private static final ZoneId STORE_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final PricingService pricing;
    private final BillingService billing;
    public BookingService(JdbcTemplate jdbc, TransactionTemplate tx, Clock clock, PricingService pricing, BillingService billing) { this.jdbc=jdbc; this.tx=tx; this.clock=clock; this.pricing=pricing; this.billing=billing; }
    public static class Failure extends RuntimeException {
        public final int status; public final String code;
        public Failure(int status, String code) { this.status=status; this.code=code; }
    }
    private Failure fail(int status,String code) { return new Failure(status,code); }
    /** 门店今天（按 Asia/Shanghai 计算）。 */
    LocalDate storeToday() { return LocalDate.now(clock.withZone(STORE_ZONE)); }
    /**
     * 新建预订与查房共享的随时间变化规则：整段区间已结束（离店日不晚于门店今天）→ 422。
     * 历史日历、订单详情、历史日报和环境查询不受影响。通用区间格式校验不在此方法内。
     */
    void rejectExpiredRange(LocalDate arrival, LocalDate departure) {
        if (departure != null && !departure.isAfter(storeToday())) throw fail(422,"INVALID_DATE_RANGE");
    }
    void keyCheck(String key) { if(key==null || !key.matches("[A-Za-z0-9._-]{1,128}")) throw fail(422,"INVALID_KEY"); }
    String hash(String input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    void lock(String sql,Object... args) {
        if(jdbc.queryForList(sql,args).isEmpty()) throw fail(404,"NOT_FOUND");
    }
    Long replay(long actor,String op,String key,String digest) {
        var rows=jdbc.queryForList("select request_hash,order_id from pn_order_request where actor_id=? and operation=? and request_key=?",actor,op,key);
        if(rows.isEmpty()) return null;
        if(!digest.equals(rows.get(0).get("request_hash"))) throw fail(409,"IDEMPOTENCY_MISMATCH");
        return ((Number)rows.get(0).get("order_id")).longValue();
    }
    void remember(long actor,String op,String key,String digest,long order) {
        jdbc.update("insert into pn_order_request(actor_id,operation,request_key,request_hash,order_id) values(?,?,?,?,?)",actor,op,key,digest,order);
    }
    public long create(long actorId,long ownerId,long petId,long slotId,LocalDate arrival,LocalDate departure,String key) {
        keyCheck(key);
        if(ownerId<1 || petId<1 || slotId<1 || arrival==null || departure==null || !departure.isAfter(arrival) || ChronoUnit.DAYS.between(arrival,departure)>365) throw fail(422,"INVALID_DATE_RANGE");
        String digest=hash(ownerId+":"+petId+":"+slotId+":"+arrival+":"+departure);
        return tx.execute(status -> {
            lock("select id from pn_inventory_mutex where id=1 for update");
            lock("select id from pn_account where id=? and enabled=true for update",actorId);
            // 同操作者+操作+幂等键+请求摘要曾成功：回放原单，即使区间现已结束也不再做随时间变化的校验。
            Long previous=replay(actorId,"CREATE",key,digest); if(previous!=null) return previous;
            // 只对真正的新单执行随时间变化的校验，放在写订单/占用/事件之前。
            rejectExpiredRange(arrival, departure);
            lock("select p.id from pn_pet p join pn_owner o on o.id=p.owner_id join pn_account a on a.id=o.account_id where p.id=? and p.owner_id=? and p.active=true and o.active=true and a.enabled=true and a.account_type='OWNER' for update",petId,ownerId);
            lock("select id from pn_slot where id=? for update",slotId);
            var eligible=jdbc.queryForList("select s.id from pn_slot s join pn_room r on r.id=s.room_id join pn_room_type t on t.id=r.room_type_id join pn_room_type_species sp on sp.room_type_id=t.id join pn_pet p on p.id=? and p.species=sp.species where s.id=? and s.enabled=true and r.active=true and t.active=true for update",petId,slotId);
            if(eligible.isEmpty()) throw fail(409,"SLOT_UNAVAILABLE");
            if(!jdbc.queryForList("select order_id from pn_occupancy_night where pet_id=? and night>=? and night<? for update",petId,arrival,departure).isEmpty()) throw fail(409,"PET_CONFLICT");
            if(!jdbc.queryForList("select order_id from pn_occupancy_night where slot_id=? and night>=? and night<? for update",slotId,arrival,departure).isEmpty()) throw fail(409,"SLOT_CONFLICT");
            var quote=pricing.quote(slotId,arrival,departure,true);
            var keys=new GeneratedKeyHolder();
            jdbc.update(c->{ var s=c.prepareStatement("insert into pn_order(order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id) values(?,?,?,?,?,?,'RESERVED',?)",new String[]{"id"}); s.setString(1,"PN-"+UUID.randomUUID());s.setLong(2,ownerId);s.setLong(3,petId);s.setLong(4,slotId);s.setObject(5,arrival);s.setObject(6,departure);s.setLong(7,actorId);return s;},keys);
            long order=keys.getKey().longValue();
            billing.snapshotOrder(order,quote);
            for(LocalDate date=arrival;date.isBefore(departure);date=date.plusDays(1)) jdbc.update("insert into pn_occupancy_night(order_id,slot_id,pet_id,night) values(?,?,?,?)",order,slotId,petId,date);
            jdbc.update("insert into pn_order_event(order_id,action,actor_id) values(?,'CREATE',?)",order,actorId);
            remember(actorId,"CREATE",key,digest,order); return order;
        });
    }
    public long cancel(long actorId,Long ownerScope,long orderId,long version,String reason,String key) {
        keyCheck(key);
        if(orderId<1 || version<0 || reason==null || reason.isBlank() || reason.length()>500) throw fail(422,"INVALID_REQUEST");
        String digest=hash(orderId+":"+version+":"+reason);
        return tx.execute(status -> {
            lock("select id from pn_account where id=? and enabled=true for update",actorId);
            Long previous=replay(actorId,"CANCEL",key,digest); if(previous!=null) return previous;
            var rows=jdbc.queryForList("select owner_id,pet_id,slot_id from pn_order where id=?",orderId);
            if(rows.isEmpty() || (ownerScope!=null && ((Number)rows.get(0).get("owner_id")).longValue()!=ownerScope)) throw fail(404,"NOT_FOUND");
            long pet=((Number)rows.get(0).get("pet_id")).longValue(), slot=((Number)rows.get(0).get("slot_id")).longValue();
            lock("select id from pn_pet where id=? for update",pet); lock("select id from pn_slot where id=? for update",slot);
            var orders=jdbc.queryForList("select status,version from pn_order where id=? for update",orderId);
            var order=orders.get(0);
            if(!"RESERVED".equals(order.get("status"))) throw fail(409,"ORDER_STATE_CHANGED");
            if(((Number)order.get("version")).longValue()!=version) throw fail(409,"VERSION_CONFLICT");
            jdbc.update("update pn_order set status='CANCELLED',version=version+1,cancel_reason=?,cancelled_at=CURRENT_TIMESTAMP where id=?",reason,orderId);
            jdbc.update("delete from pn_occupancy_night where order_id=?",orderId);
            billing.cancelRefund(orderId,actorId,key,reason);
            jdbc.update("insert into pn_order_event(order_id,action,actor_id,reason) values(?,'CANCEL',?,?)",orderId,actorId,reason);
            remember(actorId,"CANCEL",key,digest,orderId); return orderId;
        });
    }
}
