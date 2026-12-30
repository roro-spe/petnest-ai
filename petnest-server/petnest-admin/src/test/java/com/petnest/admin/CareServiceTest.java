package com.petnest.admin;
import java.time.*;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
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
@Import(CareServiceTest.TimeConfig.class)
class CareServiceTest {
 @TestConfiguration
 static class TimeConfig {
  @Bean @Primary Clock fixtureClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
 }
 @Autowired JdbcTemplate db; @Autowired TransactionTemplate tx; @Autowired BookingService booking;
 StayServiceTest f; CareService care; StayService stays;
 Clock fixed(String value){return Clock.fixed(Instant.parse(value),ZoneOffset.UTC);}
 @BeforeEach void setup(){f=new StayServiceTest();f.db=db;f.tx=tx;f.booking=booking;f.setup();setTime("2026-12-15T23:00:00Z");}
 void setTime(String value){Clock clock=fixed(value);care=new CareService(db,tx,booking,clock);stays=new StayService(db,tx,booking,clock,care);}
 long checkin(){long id=f.book(f.day,f.day.plusDays(3));stays.act(f.actor,id,0,null,"care-in","CHECK_IN");return id;}
 long task(long order,String code,String date){return db.queryForObject("select id from pn_care_task where order_id=? and item_code=? and business_date=?",Long.class,order,code,LocalDate.parse(date));}
 String photo(long order,long task){String media=java.util.UUID.randomUUID().toString();db.update("insert into pn_care_media(id,order_id,task_id,uploader_id,content_type,payload,created_at) values(?,?,?,?,'image/png',?,?)",media,order,task,f.actor,new byte[]{1,2,3},care.now());return media;}
 @Test void recurringTaskChangeAndCancellation(){
  db.update("update pn_care_template_item set interval_days=2 where template_id=1 and code='WALK'");
  long id;
  try {id=checkin();} finally {db.update("update pn_care_template_item set interval_days=1 where template_id=1 and code='WALK'");}
  care.generate(id);
  long walk=task(id,"WALK","2026-12-16");
  f.fails("INVALID_TIME",()->care.changeTask(f.actor,walk,0,"06:00",false,"测试"));
  care.changeTask(f.actor,walk,0,"18:00",false,"避开高温");
  f.fails("VERSION_CONFLICT",()->care.changeTask(f.actor,walk,0,null,true,"已重复"));
  care.changeTask(f.actor,walk,1,null,true,"主人取消");
  setTime("2026-12-18T00:00:00Z");
  care.generate(id);care.generate(id);
  assertEquals("CANCELLED",db.queryForObject("select status from pn_care_task where id=?",String.class,walk));
  assertEquals(2,db.queryForObject("select count(*) from pn_care_task where order_id=? and item_code='WALK'",Integer.class,id));
  assertTrue(task(id,"WALK","2026-12-18")>0);
 }
 @Test void crossDayRestartSnapshotAndCheckout(){
  db.update("update pn_pet set restrictions='不跑跳' where id=?",f.pet);
  long id=checkin();care.generate(id);assertEquals(2,db.queryForObject("select count(*) from pn_care_task where order_id=?",Integer.class,id));
  db.update("update pn_pet set restrictions='changed' where id=?",f.pet);
  assertTrue(db.queryForObject("select pet_notes from pn_care_plan where order_id=?",String.class,id).contains("不跑跳"));
  setTime("2026-12-18T00:00:00Z");care.generate(id);care.generate(id);
  assertEquals(6,db.queryForObject("select count(*) from pn_care_task where order_id=?",Integer.class,id));
  assertEquals(2,db.queryForObject("select count(*) from pn_care_task where order_id=? and business_date='2026-12-17' and status='NEEDS_REVIEW'",Integer.class,id));
  stays.act(f.actor,id,1,null,"care-out","CHECK_OUT");care.generate(id);
  assertEquals(1,db.queryForObject("select count(*) from pn_work_item where order_id=? and job_type='REPORT_CHECKOUT' and state='PENDING'",Integer.class,id));
  assertEquals(0,db.queryForObject("select count(*) from pn_care_task where order_id=? and status<>'CLOSED'",Integer.class,id));
  setTime("2026-12-19T00:00:00Z");care.generate(id);care.compensate(true);assertEquals("DONE",db.queryForObject("select state from pn_work_item where order_id=? and job_type='REPORT_CHECKOUT'",String.class,id));assertEquals(3,db.queryForObject("select count(*) from pn_daily_report where order_id=?",Integer.class,id));assertEquals(6,db.queryForObject("select count(*) from pn_care_task where order_id=?",Integer.class,id));
 }
 @Test void completionPhotoBindingAndRetry(){
  long id=checkin(),water=task(id,"WATER","2026-12-16"),walk=task(id,"WALK","2026-12-16");String photo=photo(id,water);
  f.fails("TASK_NOT_DUE",()->care.complete(f.actor,water,0,"已加水",photo,"water"));
  setTime("2026-12-16T10:00:00Z");
  f.fails("INVALID_MEDIA",()->care.complete(f.actor,walk,0,"wrong",photo,"wrong"));
  care.complete(f.actor,water,0,"已加水",photo,"water");care.complete(f.actor,water,0,"已加水",photo,"water");
  assertEquals(1,db.queryForObject("select count(*) from pn_care_record where order_id=?",Integer.class,id));
  f.fails("IDEMPOTENCY_MISMATCH",()->care.complete(f.actor,water,0,"changed",photo,"water"));
 }
 @Test void templateEvidenceReviewStaleAndPublishedRerun(){
  long id=checkin();LocalDate date=f.day;
  long empty=care.draft(id,date);assertEquals("暂无照护记录；今日暂无环境上报",db.queryForObject("select summary from pn_daily_report where id=?",String.class,empty));
  setTime("2026-12-16T10:00:00Z");long water=task(id,"WATER","2026-12-16");care.complete(f.actor,water,0,"已加水",photo(id,water),"water");
  f.fails("REPORT_STALE",()->care.publish(f.actor,empty,0,"review","old-publish"));
  long report=care.draft(id,date);String summary=db.queryForObject("select summary from pn_daily_report where id=?",String.class,report);
  assertTrue(summary.contains("加水"));assertFalse(summary.contains("活动"));
  care.publish(f.actor,report,0,summary+"（已核对）","publish");care.publish(f.actor,report,0,summary+"（已核对）","publish");
  long rerun=care.draft(id,date);assertNotEquals(report,rerun);assertEquals(rerun,care.draft(id,date));assertEquals(report,db.queryForObject("select report_id from pn_report_publication where order_id=?",Long.class,id));
  long walk=task(id,"WALK","2026-12-16");care.complete(f.actor,walk,0,"已活动",photo(id,walk),"walk");long newer=care.draft(id,date);
  assertNotEquals(report,newer);assertEquals(report,db.queryForObject("select report_id from pn_report_publication where order_id=?",Long.class,id));
  assertEquals("DRAFT",db.queryForObject("select status from pn_daily_report where id=?",String.class,newer));
 }

 @Test void reportsExposeSameEnvironmentAndKeepOwnerPublicationScope() {
  long order=checkin();
  setTime("2026-12-16T10:00:00Z");
  var controller=new CareController(care,db,new MockEnvironment(),null);
  String ownerName=db.queryForObject("select username from pn_account where id=?",String.class,f.actor);
  var owner=new UsernamePasswordAuthenticationToken(ownerName,null,List.of(new SimpleGrantedAuthority("ACCOUNT_OWNER")));
  var other=new UsernamePasswordAuthenticationToken("another-owner",null,List.of(new SimpleGrantedAuthority("ACCOUNT_OWNER")));
  var staff=new UsernamePasswordAuthenticationToken("staff",null,List.of(new SimpleGrantedAuthority("ACCOUNT_STAFF")));
  String date=f.day.toString();

  long empty=care.draft(order,f.day);
  var draft=(List<?>)controller.reports(staff,order,date).getBody();
  var noData=(IotEnvironmentService.DailySummary)((Map<?,?>)draft.get(0)).get("environmentSummary");
  assertEquals("NO_DATA",noData.status());
  assertNull(noData.avgTemperature());
  assertEquals(List.of(),controller.reports(owner,order,date).getBody());
  assertEquals(404,assertThrows(BookingService.Failure.class,()->controller.reports(other,order,date)).status);

  String deviceName="report-"+java.util.UUID.randomUUID();
  db.update("insert into pn_device(external_id,name,source,created_by) values(?,?,'SIMULATED',?)",
      deviceName,deviceName,f.actor);
  long device=db.queryForObject("select id from pn_device where external_id=?",Long.class,deviceName);
  Timestamp sample=Timestamp.from(Instant.parse("2026-12-16T02:00:00Z"));
  db.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,created_by) values(?,'SLOT',?,?,?)",
      device,f.slot,sample,f.actor);
  db.update("""
      insert into pn_telemetry(device_id,event_id,metric,sample_at,received_at,reading_value,unit,source)
      values(?,'report','temperature',?,?,23.5,'C','SIMULATED')
      """,device,sample,sample);
  long updated=care.draft(order,f.day);
  assertNotEquals(empty,updated);
  String summary=db.queryForObject("select summary from pn_daily_report where id=?",String.class,updated);
  assertTrue(summary.contains("23.5°C"));
  assertFalse(summary.contains("湿度"));
  var staffReports=(List<?>)controller.reports(staff,order,date).getBody();
  var preview=(Map<?,?>)staffReports.get(0);
  assertEquals(Long.toString(updated),preview.get("id"));
  care.publish(f.actor,updated,0,summary,"publish-with-environment");
  var ownerReports=(List<?>)controller.reports(owner,order,date).getBody();
  assertEquals(1,ownerReports.size());
  var published=(Map<?,?>)ownerReports.get(0);
  assertEquals(summary,published.get("summary"));
  assertEquals(preview.get("environmentSummary"),published.get("environmentSummary"));
 }
}
