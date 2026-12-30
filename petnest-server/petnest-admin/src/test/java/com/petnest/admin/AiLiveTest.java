package com.petnest.admin;
import java.util.*;
import java.time.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;
@SpringBootTest
@Import(AiLiveTest.TimeConfig.class)
@EnabledIfEnvironmentVariable(named="PETNEST_LIVE_AI",matches="true")
class AiLiveTest {
 @TestConfiguration
 static class TimeConfig {
  @Bean @Primary Clock fixtureClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
 }
 @Autowired JdbcTemplate db;@Autowired TransactionTemplate tx;@Autowired BookingService booking;@Autowired ObjectMapper json;
 @Test void realAssessmentAndOnlyWaterReport(){
  var env=new MockEnvironment();env.setActiveProfiles("prod");String keyName=Objects.toString(System.getenv("AI_KEY_ENV"),"AI_API_KEY");env.setProperty("AI_KEY_ENV",keyName);for(String name:List.of("AI_BASE_URL","AI_MODEL",keyName))env.setProperty(name,Objects.requireNonNull(System.getenv(name)));env.setProperty("AI_TIMEOUT_MS","30000");var provider=new AiProviders(env,json);
  try {
   var fixture=new StayServiceTest();fixture.db=db;fixture.tx=tx;fixture.booking=booking;fixture.setup();long order=fixture.book(fixture.day,fixture.day.plusDays(2));Clock later=Clock.fixed(Instant.parse("2026-12-16T10:00:00Z"),ZoneOffset.UTC);var care=new CareService(db,tx,booking,later);var workflow=new AiWorkflow(care,provider,json);
   long assessment=workflow.assess(fixture.actor,order,"live-assessment");workflow.review(fixture.actor,assessment,0,"店员核对资料后采用，仅用于虚构验收","live-review");assertEquals("REVIEWED",db.queryForObject("select status from pn_assessment where id=?",String.class,assessment));assertEquals("RESERVED",fixture.state(order));
   Clock early=Clock.fixed(Instant.parse("2026-12-15T23:00:00Z"),ZoneOffset.UTC);var initial=new CareService(db,tx,booking,early);new StayService(db,tx,booking,early,initial).act(fixture.actor,order,0,null,"live-in","CHECK_IN");
   long water=db.queryForObject("select id from pn_care_task where order_id=? and item_code='WATER'",Long.class,order);String media=UUID.randomUUID().toString();db.update("insert into pn_care_media(id,order_id,task_id,uploader_id,content_type,payload,created_at) values(?,?,?,?,'image/png',?,?)",media,order,water,fixture.actor,new byte[]{1},care.now());care.complete(fixture.actor,water,0,"已补充清洁饮水",media,"live-water");
   long report=workflow.report(fixture.actor,order,fixture.day,"live-report");assertEquals("SPRING_AI",db.queryForObject("select source from pn_daily_report where id=?",String.class,report));String summary=db.queryForObject("select summary from pn_daily_report where id=?",String.class,report);assertEquals("加水：已补充清洁饮水",summary);assertFalse(summary.contains("活动"));care.publish(fixture.actor,report,0,summary,"live-publish");assertEquals(report,db.queryForObject("select report_id from pn_report_publication where order_id=?",Long.class,order));
   System.out.println("LIVE_AI_PASS: real assessment review, persisted water-only report and publication; source=SPRING_AI; model="+env.getProperty("AI_MODEL"));
  }catch(BookingService.Failure e){System.out.println("LIVE_AI_FAILURE_CODE: "+e.code);throw e;}
 }
}
