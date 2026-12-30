package com.petnest.admin;
import java.util.*;
import java.time.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@Transactional
@Import(AiWorkflowTest.TimeConfig.class)
class AiWorkflowTest {
 @TestConfiguration
 static class TimeConfig {
  @Bean @Primary Clock fixtureClock() { return Clock.fixed(Instant.parse("2026-12-16T02:00:00Z"), ZoneOffset.UTC); }
 }
 @Autowired JdbcTemplate db;@Autowired TransactionTemplate tx;@Autowired BookingService booking;@Autowired ObjectMapper json;
 StayServiceTest f;CareService care;AiProvider provider;AiWorkflow ai;long order;
 @BeforeEach void setup(){f=new StayServiceTest();f.db=db;f.tx=tx;f.booking=booking;f.setup();care=new CareService(db,tx,booking,Clock.fixed(Instant.parse("2026-12-16T10:00:00Z"),ZoneOffset.UTC));provider=mock(AiProvider.class);when(provider.source(anyString())).thenReturn("CONTRACT_TEST");when(provider.model(anyString())).thenReturn("stub-v1");ai=new AiWorkflow(care,provider,json);order=f.book(f.day,f.day.plusDays(2));}
 com.fasterxml.jackson.databind.JsonNode valid(){return json.valueToTree(Map.of("summary","请核对资料","reviewItems",List.of("禁忌"),"suggestions",List.of("人工核对"),"missingFields",List.of("体重")));}
 @Test void failureRetryInvalidStructureAndStaleReview(){
  when(provider.generate(eq("ASSESSMENT"),any())).thenThrow(CareService.fail(503,"PROVIDER_UNAVAILABLE")).thenReturn(valid());
  f.fails("PROVIDER_UNAVAILABLE",()->ai.assess(f.actor,order,"assessment"));
  assertEquals("FAILED",db.queryForObject("select state from pn_ai_job where actor_id=? and request_key='assessment'",String.class,f.actor));
  long id=ai.assess(f.actor,order,"assessment");assertEquals(id,ai.assess(f.actor,order,"assessment"));
  db.update("update pn_pet set notes='changed',version=version+1 where id=?",f.pet);
  f.fails("INPUT_CHANGED",()->ai.review(f.actor,id,0,"review","review"));
  when(provider.generate(eq("ASSESSMENT"),any())).thenReturn(json.createObjectNode().put("summary","missing arrays"));
  f.fails("INVALID_AI_OUTPUT",()->ai.assess(f.actor,order,"invalid"));
  assertEquals(1,db.queryForObject("select count(*) from pn_assessment where order_id=?",Integer.class,order));
 }
 @Test void manualFallbackAndReviewDoesNotMutatePlanOrOrder(){
  long id=ai.manual(f.actor,order,"请人工核对喂养量","manual");ai.review(f.actor,id,0,"人工已核对","review");ai.review(f.actor,id,0,"人工已核对","review");verifyNoInteractions(provider);
  assertEquals("REVIEWED",db.queryForObject("select status from pn_assessment where id=?",String.class,id));assertEquals("RESERVED",f.state(order));
 }
 @Test void reportStrictlyRejectsUnperformedFactsAndPreservesPublication(){
  Clock early=Clock.fixed(Instant.parse("2026-12-15T23:00:00Z"),ZoneOffset.UTC);var initial=new CareService(db,tx,booking,early);new StayService(db,tx,booking,early,initial).act(f.actor,order,0,null,"in","CHECK_IN");
  long water=db.queryForObject("select id from pn_care_task where order_id=? and item_code='WATER'",Long.class,order);String media=UUID.randomUUID().toString();db.update("insert into pn_care_media(id,order_id,task_id,uploader_id,content_type,payload,created_at) values(?,?,?,?,'image/png',?,?)",media,order,water,f.actor,new byte[]{1},care.now());care.complete(f.actor,water,0,"已加水",media,"water");
  var entries=List.of(Map.of("taskId",String.valueOf(water),"label","加水","note","已加水"));when(provider.generate(eq("REPORT"),any())).thenReturn(json.valueToTree(Map.of("summary","今日已完成加水，饮水正常。","entries",entries)));
  long report=ai.report(f.actor,order,f.day,"report");assertEquals(report,ai.report(f.actor,order,f.day,"report"));assertEquals("今日已完成加水，饮水正常。",db.queryForObject("select summary from pn_daily_report where id=?",String.class,report));assertEquals("CONTRACT_TEST",db.queryForObject("select source from pn_daily_report where id=?",String.class,report));care.publish(f.actor,report,0,"今日已完成加水，饮水正常。","publish");
  verify(provider).generate(eq("REPORT"),argThat(input->{
   var facts=(Map<?,?>)input;
   var environment=(IotEnvironmentService.DailySummary)facts.get("environmentSummary");
   return environment!=null&&"NO_DATA".equals(environment.status())&&environment.avgTemperature()==null;
  }));
  when(provider.generate(eq("REPORT"),any())).thenReturn(json.valueToTree(Map.of("summary","已完成活动","entries",List.of(Map.of("taskId",String.valueOf(water),"label","活动","note","完成活动")))));
  f.fails("INVALID_AI_OUTPUT",()->ai.report(f.actor,order,f.day,"bad-report"));assertEquals(report,db.queryForObject("select report_id from pn_report_publication where order_id=?",Long.class,order));
  when(provider.generate(eq("REPORT"),any())).thenReturn(json.valueToTree(Map.of("entries",entries)));
  f.fails("INVALID_AI_OUTPUT",()->ai.report(f.actor,order,f.day,"missing-summary"));
 }
}
