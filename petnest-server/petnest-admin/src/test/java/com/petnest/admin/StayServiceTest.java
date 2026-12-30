package com.petnest.admin;
import java.sql.Timestamp;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Import(StayServiceTest.TimeConfig.class)
class StayServiceTest {
 @TestConfiguration
 static class TimeConfig {
  @Bean @Primary Clock fixtureClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
 }
 @Autowired JdbcTemplate db; @Autowired TransactionTemplate tx; @Autowired BookingService booking;
 long actor,owner,pet,slot; StayService stays;
 final LocalDate day=LocalDate.of(2026,12,16);
 @BeforeEach void setup() {
  String tag=UUID.randomUUID().toString().replace("-","");
  db.update("insert into pn_account(username,password_hash,display_name,account_type) values(?,'x','Test','OWNER')",tag);
  actor=db.queryForObject("select id from pn_account where username=?",Long.class,tag);
  db.update("insert into pn_owner(account_id,auth_source,external_subject) values(?,'DEMO',?)",actor,tag);
  owner=db.queryForObject("select id from pn_owner where account_id=?",Long.class,actor);
  db.update("insert into pn_pet(owner_id,name,species,created_by,updated_by) values(?,'P','DOG',?,?)",owner,actor,actor);
  pet=db.queryForObject("select id from pn_pet where owner_id=?",Long.class,owner);
  db.update("insert into pn_room_type(code,name,base_price_cents) values(?,'T',10000)",tag);
  long type=db.queryForObject("select id from pn_room_type where code=?",Long.class,tag);
  db.update("insert into pn_room_type_species values(?,'DOG')",type);
  db.update("insert into pn_room(code,name,room_type_id) values(?,'R',?)",tag,type);
  long room=db.queryForObject("select id from pn_room where code=?",Long.class,tag);
  db.update("insert into pn_slot(code,room_id) values(?,?)",tag,room);
  slot=db.queryForObject("select id from pn_slot where code=?",Long.class,tag);
  stays=new StayService(db,tx,booking,Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"),ZoneOffset.UTC),new CareService(db,tx,booking,Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"),ZoneOffset.UTC)));
 }
 long book(LocalDate a,LocalDate b) { return booking.create(actor,owner,pet,slot,a,b,UUID.randomUUID().toString()); }
 String state(long id) { return db.queryForObject("select status from pn_order where id=?",String.class,id); }
 void fails(String code,Runnable action) { assertEquals(code,assertThrows(BookingService.Failure.class,action::run).code); }
 @Test void handoverLateCheckoutAndStaleCleaning() {
  // 历史在住单（规则上线前已入住）按状态 SQL 预置：昨日入住、今日仍在住；绕过新建日期规则。
  Timestamp yesterday=Timestamp.from(Instant.parse("2026-12-15T02:00:00Z"));
  String firstNo="P4-H-"+UUID.randomUUID();
  db.update("insert into pn_order(order_no,owner_id,pet_id,slot_id,arrival,departure,status,creator_id,version,check_in_at) values(?,?,?,?,?,?, 'CHECKED_IN',?,1,?)",firstNo,owner,pet,slot,day.minusDays(2),day,actor,yesterday);
  long first=db.queryForObject("select id from pn_order where order_no=?",Long.class,firstNo);
  db.update("insert into pn_occupancy_night(order_id,slot_id,pet_id,night) values(?,?,?,?)",first,slot,pet,day.minusDays(2));
  db.update("insert into pn_occupancy_night(order_id,slot_id,pet_id,night) values(?,?,?,?)",first,slot,pet,day.minusDays(1));
  db.update("insert into pn_active_stay(order_id,slot_id,pet_id,checked_in_at) values(?,?,?,?)",first,slot,pet,yesterday);
  db.update("update pn_slot set live_state='OCCUPIED',current_order_id=?,version=version+1 where id=?",first,slot);
  long next=book(day,day.plusDays(2));
  fails("SLOT_OCCUPIED",()->stays.act(actor,next,0,null,"in-next","CHECK_IN"));
  stays.act(actor,first,1,null,"out-first","CHECK_OUT");
  stays.act(actor,first,1,null,"out-first","CHECK_OUT");
  fails("CLEANING_REQUIRED",()->stays.act(actor,next,0,null,"in-next","CHECK_IN"));
  stays.clean(actor,slot,first,2,null,"clean-first");
  stays.act(actor,next,0,null,"in-next","CHECK_IN");
  stays.clean(actor,slot,first,2,null,"clean-first");
  fails("STALE_CLEANING",()->stays.clean(actor,slot,first,2,null,"old-page"));
  assertEquals("OCCUPIED",db.queryForObject("select live_state from pn_slot where id=?",String.class,slot));
  assertEquals(1,db.queryForObject("select count(*) from pn_cleaning_record where previous_order_id=?",Integer.class,first));
  assertEquals(2,db.queryForObject("select count(*) from pn_occupancy_night where order_id=?",Integer.class,next));
 }
 @Test void earlyCheckoutPreservesFutureAndClosesTrigger() {
  long first=book(day,day.plusDays(3)),next=book(day.plusDays(3),day.plusDays(5));
  stays.act(actor,first,0,null,"in","CHECK_IN");
  stays.act(actor,first,1,"early","out","CHECK_OUT");
  stays.act(actor,first,1,"early","out","CHECK_OUT");
  assertEquals(0,db.queryForObject("select count(*) from pn_care_task where order_id=? and status in ('PENDING','NEEDS_REVIEW')",Integer.class,first));
  assertEquals(0,db.queryForObject("select count(*) from pn_active_stay where order_id=?",Integer.class,first));
  assertEquals(2,db.queryForObject("select count(*) from pn_occupancy_night where order_id=?",Integer.class,next));
  fails("ORDER_STATE_CHANGED",()->booking.cancel(actor,owner,first,2,"no","cancel"));
 }
 @Test void dateBoundaryCancelledAndIdempotency() {
  long future=book(day.plusDays(1),day.plusDays(2));
  fails("OUTSIDE_STAY_DATES",()->stays.act(actor,future,0,null,"future","CHECK_IN"));
  booking.cancel(actor,owner,future,0,"cancel","cancel");
  fails("ORDER_STATE_CHANGED",()->stays.act(actor,future,1,null,"cancelled","CHECK_IN"));
  long current=book(day,day.plusDays(1));
  stays.act(actor,current,0,null,"in","CHECK_IN");
  stays.act(actor,current,0,null,"in","CHECK_IN");
  fails("IDEMPOTENCY_MISMATCH",()->stays.act(actor,current,1,null,"in","CHECK_IN"));
  assertEquals(1,db.queryForObject("select count(*) from pn_work_item where order_id=?",Integer.class,current));
 }
 @Test void cancellationAndCheckinRace() throws Exception {
  long order=book(day,day.plusDays(2)); var start=new CountDownLatch(1); var pool=Executors.newFixedThreadPool(2);
  try {
   var a=pool.submit(()-> {start.await();try {stays.act(actor,order,0,null,"in","CHECK_IN");return true;}catch(BookingService.Failure e){return false;} });
   var b=pool.submit(()-> {start.await();try {booking.cancel(actor,owner,order,0,"cancel","cancel");return true;}catch(BookingService.Failure e){return false;} });
   start.countDown();assertNotEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
   boolean checked=state(order).equals("CHECKED_IN");
   assertEquals(checked?1:0,db.queryForObject("select count(*) from pn_active_stay where order_id=?",Integer.class,order));
   assertEquals(checked?2:0,db.queryForObject("select count(*) from pn_occupancy_night where order_id=?",Integer.class,order));
  } finally {pool.shutdownNow();}
 }
}

