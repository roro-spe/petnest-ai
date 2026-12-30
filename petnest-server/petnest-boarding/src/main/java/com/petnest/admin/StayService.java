package com.petnest.admin;

import java.time.*;
import java.sql.Timestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class StayService {
 private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final BookingService booking; private final Clock clock; private final CareService care;
 public StayService(JdbcTemplate jdbc,TransactionTemplate tx,BookingService booking,Clock clock,CareService care) { this.jdbc=jdbc;this.tx=tx;this.booking=booking;this.clock=clock;this.care=care; }
 private BookingService.Failure fail(String code) { return new BookingService.Failure(409,code); }
 public long act(long actor,long id,long version,String note,String key,String op) {
  booking.keyCheck(key);
  if(id<1 || version<0 || (note!=null && note.length()>500)) throw new BookingService.Failure(422,"INVALID_REQUEST");
  String digest=booking.hash(id+":"+version+":"+note);
  return tx.execute(transaction -> {
   // Inventory configuration, booking and physical state share the same serialization boundary.
   booking.lock("select id from pn_inventory_mutex where id=1 for update");
   booking.lock("select id from pn_account where id=? and enabled=true for update",actor);
   Long replay=booking.replay(actor,op,key,digest); if(replay!=null) return replay;
   var refs=jdbc.queryForList("select pet_id,slot_id from pn_order where id=?",id);
   if(refs.isEmpty()) throw new BookingService.Failure(404,"NOT_FOUND");
   Object pet=refs.get(0).get("pet_id"), slot=refs.get(0).get("slot_id");
   booking.lock("select id from pn_pet where id=? for update",pet);
   var s=jdbc.queryForMap("select * from pn_slot where id=? for update",slot);
   var o=jdbc.queryForMap("select * from pn_order where id=? for update",id);
   if(((Number)o.get("version")).longValue()!=version) throw fail("VERSION_CONFLICT");
   // MySQL TIMESTAMP 只到秒；统一向下取整，保证接口返回的办理时刻、在住区间与环境样本边界一致。
   Timestamp now=Timestamp.from(clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
   if(op.equals("CHECK_IN")) {
    if(!"RESERVED".equals(o.get("status"))) throw fail("ORDER_STATE_CHANGED");
    LocalDate today=LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
    if(today.isBefore(LocalDate.parse(o.get("arrival").toString())) || !today.isBefore(LocalDate.parse(o.get("departure").toString()))) throw fail("OUTSIDE_STAY_DATES");
    if("CLEANING".equals(s.get("live_state"))) throw fail("CLEANING_REQUIRED");
    if(!"READY".equals(s.get("live_state"))) throw fail("SLOT_OCCUPIED");
    if(jdbc.queryForObject("select count(*) from pn_slot s join pn_room r on r.id=s.room_id join pn_room_type t on t.id=r.room_type_id join pn_room_type_species sp on sp.room_type_id=t.id join pn_pet p on p.species=sp.species where s.id=? and p.id=? and p.active=true and s.enabled=true and r.active=true and t.active=true",Long.class,slot,pet)==0) throw fail("SLOT_UNAVAILABLE");
    if(!jdbc.queryForList("select order_id from pn_active_stay where pet_id=? or slot_id=?",pet,slot).isEmpty()) throw fail("ACTIVE_STAY_CONFLICT");
    // 入住时刻房位所属房间快照：从已锁定房位读取，与状态、入住时间、版本同事务落库；
    // 不采信客户端传入的房间。幂等回放在写库前已返回，不会重新取值。离店、清洁、房位编辑均不回写旧单快照。
    long checkedInRoomId=((Number)s.get("room_id")).longValue();
    jdbc.update("insert into pn_active_stay(order_id,slot_id,pet_id,checked_in_at) values(?,?,?,?)",id,slot,pet,now);
    jdbc.update("update pn_order set status='CHECKED_IN',check_in_at=?,check_in_room_id=?,version=version+1 where id=?",now,checkedInRoomId,id);
    jdbc.update("update pn_slot set live_state='OCCUPIED',current_order_id=?,version=version+1 where id=?",id,slot);
    jdbc.update("insert into pn_work_item(job_type,business_key,order_id,created_at) values('CARE_INITIAL',?,?,?)",String.valueOf(id),id,now);
    care.snapshot(id);
    care.generate(id);
   } else {
    if(!"CHECKED_IN".equals(o.get("status")) || !Long.valueOf(id).equals(s.get("current_order_id")) || !"OCCUPIED".equals(s.get("live_state"))) throw fail("ORDER_STATE_CHANGED");
    jdbc.update("update pn_order set status='CHECKED_OUT',check_out_at=?,version=version+1 where id=?",now,id);
    care.checkout(id);
    jdbc.update("delete from pn_active_stay where order_id=?",id);
    jdbc.update("delete from pn_occupancy_night where order_id=?",id);
    jdbc.update("update pn_work_item set state='CLOSED' where order_id=? and job_type='CARE_INITIAL' and state='PENDING'",id);
    jdbc.update("update pn_slot set live_state='CLEANING',current_order_id=null,cleaning_order_id=?,version=version+1 where id=?",id,slot);
   }
   jdbc.update("insert into pn_order_event(order_id,action,actor_id,reason,created_at) values(?,?,?,?,?)",id,op,actor,note,now);
   booking.remember(actor,op,key,digest,id); return id;
  });
 }
 public void clean(long actor,long slot,long previous,long version,String note,String key) {
  booking.keyCheck(key);
  if(slot<1 || previous<1 || version<0 || (note!=null && note.length()>500)) throw new BookingService.Failure(422,"INVALID_REQUEST");
  String digest=booking.hash(slot+":"+previous+":"+version+":"+note);
  tx.executeWithoutResult(transaction -> {
   booking.lock("select id from pn_inventory_mutex where id=1 for update");
   booking.lock("select id from pn_account where id=? and enabled=true for update",actor);
   if(booking.replay(actor,"CLEAN",key,digest)!=null) return;
   booking.lock("select id from pn_slot where id=? for update",slot);
   var s=jdbc.queryForMap("select * from pn_slot where id=?",slot);
   if(!"CLEANING".equals(s.get("live_state")) || !Long.valueOf(previous).equals(s.get("cleaning_order_id")) || ((Number)s.get("version")).longValue()!=version) throw fail("STALE_CLEANING");
   Timestamp now=Timestamp.from(clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
   jdbc.update("insert into pn_cleaning_record(previous_order_id,slot_id,employee_id,confirmed_at,note) values(?,?,?,?,?)",previous,slot,actor,now,note);
   jdbc.update("update pn_slot set live_state='READY',cleaning_order_id=null,version=version+1 where id=?",slot);
   jdbc.update("insert into pn_order_event(order_id,action,actor_id,reason,created_at) values(?,'CLEAN',?,?,?)",previous,actor,note,now);
   booking.remember(actor,"CLEAN",key,digest,previous);
  });
 }
}
