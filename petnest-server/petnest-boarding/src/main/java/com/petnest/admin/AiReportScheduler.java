package com.petnest.admin;
import java.time.*;
import java.sql.Timestamp;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
@Component @Profile("prod")
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="petnest.care.scheduling.enabled",havingValue="true",matchIfMissing=true)
public class AiReportScheduler {
 final AiWorkflow ai;final CareService care;
 public AiReportScheduler(AiWorkflow ai,CareService care){this.ai=ai;this.care=care;}
 void generate(long order,LocalDate last){
  var actors=care.db.queryForList("select actor_id from pn_order_event where order_id=? and action in ('CHECK_IN','CHECK_OUT') order by id desc limit 1",Long.class,order);if(actors.isEmpty())throw CareService.fail(409,"REPORT_ACTOR_MISSING");
  LocalDate first=care.db.queryForObject("select check_in_at from pn_order where id=?",Timestamp.class,order).toInstant().atZone(CareService.ZONE).toLocalDate();
  for(LocalDate date=first;!date.isAfter(last);date=date.plusDays(1)){LocalDate businessDate=date;String hash=care.tx.execute(s->{care.order(order);return care.facts(order,businessDate).hash();});ai.report(actors.get(0),order,date,"auto-"+order+"-"+date+"-"+hash.substring(0,32));}
 }
 @Scheduled(initialDelay=15000,fixedDelay=60000) public void recover(){
  for(Long id:care.db.queryForList("select id from pn_order where status='CHECKED_IN'",Long.class))try{generate(id,care.today().minusDays(1));}catch(RuntimeException e){org.slf4j.LoggerFactory.getLogger(getClass()).warn("AI report pending for order {}",id);}
  for(var row:care.db.queryForList("select order_id,business_key from pn_work_item where job_type='REPORT_CHECKOUT' and state='PENDING'"))try{long id=((Number)row.get("order_id")).longValue();generate(id,LocalDate.parse(row.get("business_key").toString().split(":")[1]));care.db.update("update pn_work_item set state='DONE' where job_type='REPORT_CHECKOUT' and business_key=?",row.get("business_key"));}catch(RuntimeException e){org.slf4j.LoggerFactory.getLogger(getClass()).warn("AI checkout report will retry");}
 }
}
