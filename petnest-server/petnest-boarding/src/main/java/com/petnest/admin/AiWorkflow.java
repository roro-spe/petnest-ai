package com.petnest.admin;
import java.util.*;
import java.time.*;
import java.sql.Timestamp;
import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Service;

@Service
public class AiWorkflow {
 final CareService care; final AiProvider provider; final ObjectMapper json;
 public AiWorkflow(CareService care,AiProvider provider,ObjectMapper json){this.care=care;this.provider=provider;this.json=json;}
 record Ticket(String id,String attempt,Long result){}
 Ticket reserve(long actor,String op,String key,String hash){care.booking.keyCheck(key);return care.tx.execute(s->{
  care.booking.lock("select id from pn_account where id=? and enabled=true for update",actor);
  var rows=care.db.queryForList("select * from pn_ai_job where actor_id=? and operation=? and request_key=? for update",actor,op,key);
  String attempt=UUID.randomUUID().toString(),id=UUID.randomUUID().toString();
  if(!rows.isEmpty()){var r=rows.get(0);id=r.get("id").toString();if(!hash.equals(r.get("request_hash")))throw CareService.fail(409,"IDEMPOTENCY_MISMATCH");if("SUCCEEDED".equals(r.get("state")))return new Ticket(id,"",((Number)r.get("result_id")).longValue());if("RUNNING".equals(r.get("state"))&&((Timestamp)r.get("lease_until")).toInstant().isAfter(care.clock.instant()))throw CareService.fail(409,"OPERATION_IN_PROGRESS");care.db.update("update pn_ai_job set state='RUNNING',attempt=?,lease_until=?,error_code=null where id=?",attempt,Timestamp.from(care.clock.instant().plusSeconds(60)),id);}
  else care.db.update("insert into pn_ai_job(id,actor_id,operation,request_key,request_hash,state,attempt,lease_until) values(?,?,?,?,?,'RUNNING',?,?)",id,actor,op,key,hash,attempt,Timestamp.from(care.clock.instant().plusSeconds(60)));
  return new Ticket(id,attempt,null);
 });}
 void finish(Ticket ticket,long result){if(care.db.update("update pn_ai_job set state='SUCCEEDED',result_id=? where id=? and attempt=? and state='RUNNING'",result,ticket.id,ticket.attempt)!=1)throw CareService.fail(409,"JOB_LEASE_CHANGED");}
 void failed(Ticket ticket,RuntimeException e){String code=e instanceof BookingService.Failure f?f.code:"PROVIDER_UNAVAILABLE";care.db.update("update pn_ai_job set state='FAILED',error_code=? where id=? and attempt=? and state='RUNNING'",code,ticket.id,ticket.attempt);}
 Map<String,Object> assessmentInput(long id){
  var rows=care.db.queryForList("select o.id order_id,o.version order_version,p.version pet_version,p.species,p.breed,p.weight_kg,p.birthday,p.habits,p.restrictions,p.notes,o.care_template_id from pn_order o join pn_pet p on p.id=o.pet_id where o.id=?",id);
  if(rows.isEmpty())throw CareService.fail(404,"NOT_FOUND");var input=new LinkedHashMap<>(rows.get(0));input.put("plan",care.db.queryForList("select code,label,local_time,instruction from pn_care_template_item where template_id=? order by code",input.get("care_template_id")));return input;
 }
 String hash(Object input){try{return care.booking.hash(json.writeValueAsString(input));}catch(Exception e){throw new IllegalStateException(e);}}
 void validateAssessment(JsonNode out){
  if(!out.isObject()||!out.path("summary").isTextual()||out.path("summary").asText().isBlank()||out.path("summary").asText().length()>2000)throw CareService.fail(502,"INVALID_AI_OUTPUT");
  for(String field:List.of("reviewItems","suggestions","missingFields")){var a=out.path(field);if(!a.isArray()||a.size()>20)throw CareService.fail(502,"INVALID_AI_OUTPUT");for(var v:a)if(!v.isTextual()||v.asText().length()>500)throw CareService.fail(502,"INVALID_AI_OUTPUT");}
 }
 public long assess(long actor,long order,String key){
  Ticket t=reserve(actor,"ASSESSMENT",key,hash(Map.of("order",order)));if(t.result!=null)return t.result;
  try {var input=care.tx.execute(s->{care.order(order);return assessmentInput(order);});String fingerprint=hash(input);var out=provider.generate("ASSESSMENT",input);validateAssessment(out);String content=out.toString();return care.tx.execute(s->{care.order(order);if(!fingerprint.equals(hash(assessmentInput(order))))throw CareService.fail(409,"INPUT_CHANGED");var holder=new org.springframework.jdbc.support.GeneratedKeyHolder();care.db.update(c->{var q=c.prepareStatement("insert into pn_assessment(order_id,input_hash,source,provider_model,content) values(?,?,?,?,?)",new String[]{"id"});q.setLong(1,order);q.setString(2,fingerprint);q.setString(3,provider.source("ASSESSMENT"));q.setString(4,provider.model("ASSESSMENT"));q.setString(5,content);return q;},holder);long id=holder.getKey().longValue();finish(t,id);return id;});}catch(RuntimeException e){failed(t,e);throw e;}
 }
 public void review(long actor,long id,long version,String summary,String key){
  if(summary==null||summary.isBlank()||summary.length()>2000)throw CareService.fail(422,"INVALID_REQUEST");Ticket t=reserve(actor,"ASSESS_REVIEW",key,hash(List.of(id,version,summary)));if(t.result!=null)return;
  try {care.tx.executeWithoutResult(s->{var rows=care.db.queryForList("select order_id from pn_assessment where id=?",id);if(rows.isEmpty())throw CareService.fail(404,"NOT_FOUND");long order=((Number)rows.get(0).get("order_id")).longValue();care.order(order);var r=care.db.queryForMap("select * from pn_assessment where id=? for update",id);if(((Number)r.get("version")).longValue()!=version||!"DRAFT".equals(r.get("status")))throw CareService.fail(409,"VERSION_CONFLICT");if(!r.get("input_hash").equals(hash(assessmentInput(order))))throw CareService.fail(409,"INPUT_CHANGED");try{var content=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(r.get("content").toString());content.put("summary",summary);care.db.update("update pn_assessment set content=?,status='REVIEWED',version=version+1,reviewer_id=?,reviewed_at=? where id=?",content.toString(),actor,care.now(),id);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException(e);}finish(t,id);});}catch(RuntimeException e){failed(t,e);throw e;}
 }
 public long manual(long actor,long order,String summary,String key){
  if(summary==null||summary.isBlank()||summary.length()>2000)throw CareService.fail(422,"INVALID_REQUEST");Ticket t=reserve(actor,"ASSESS_MANUAL",key,hash(List.of(order,summary)));if(t.result!=null)return t.result;
  try{return care.tx.execute(s->{care.order(order);var content=json.valueToTree(Map.of("summary",summary,"reviewItems",List.of("人工核对"),"suggestions",List.of(),"missingFields",List.of()));var keys=new org.springframework.jdbc.support.GeneratedKeyHolder();care.db.update(c->{var q=c.prepareStatement("insert into pn_assessment(order_id,input_hash,source,provider_model,content) values(?,?,'MANUAL','manual-v1',?)",new String[]{"id"});q.setLong(1,order);q.setString(2,hash(assessmentInput(order)));q.setString(3,content.toString());return q;},keys);long id=keys.getKey().longValue();finish(t,id);return id;});}catch(RuntimeException e){failed(t,e);throw e;}
 }
 public long manualReport(long actor,long order,LocalDate date,String summary,String key){
  if(summary==null||summary.isBlank()||summary.length()>4000)throw CareService.fail(422,"INVALID_REQUEST");Ticket t=reserve(actor,"REPORT_MANUAL",key,hash(List.of(order,date.toString(),summary)));if(t.result!=null)return t.result;
  try{return care.tx.execute(s->{var o=care.order(order);if(o.get("check_in_at")==null||date.isAfter(care.today())||date.isBefore(((Timestamp)o.get("check_in_at")).toInstant().atZone(CareService.ZONE).toLocalDate())||(o.get("check_out_at")!=null&&date.isAfter(((Timestamp)o.get("check_out_at")).toInstant().atZone(CareService.ZONE).toLocalDate())))throw CareService.fail(422,"INVALID_REPORT_DATE");var f=care.facts(order,date);int revision=care.db.queryForObject("select coalesce(max(revision),0)+1 from pn_daily_report where order_id=? and business_date=?",Integer.class,order,date);care.db.update("insert into pn_daily_report(order_id,business_date,revision,source,provider_model,input_hash,summary,evidence_refs,pending_items) values(?,?,?,'MANUAL','manual-v1',?,?,?,?)",order,date,revision,f.hash(),summary,f.evidence(),f.pending());long id=care.db.queryForObject("select id from pn_daily_report where order_id=? and business_date=? and revision=?",Long.class,order,date,revision);finish(t,id);return id;});}catch(RuntimeException e){failed(t,e);throw e;}
 }
 public long report(long actor,long order,LocalDate date,String key){
  Ticket t=reserve(actor,"AI_REPORT",key,hash(List.of(order,date.toString())));if(t.result!=null)return t.result;
  try {
   CareService.Facts facts=care.tx.execute(s->{var o=care.order(order);if(o.get("check_in_at")==null||date.isAfter(care.today())||date.isBefore(((Timestamp)o.get("check_in_at")).toInstant().atZone(CareService.ZONE).toLocalDate())||(o.get("check_out_at")!=null&&date.isAfter(((Timestamp)o.get("check_out_at")).toInstant().atZone(CareService.ZONE).toLocalDate())))throw CareService.fail(422,"INVALID_REPORT_DATE");return care.facts(order,date);});
   var records=facts.records().stream()
       .map(row->Map.of("task_id",row.get("task_id"),"label",row.get("label"),"note",row.get("note")))
       .toList();
   var input=Map.of("records",records,"pendingItems",facts.pending(),"environmentSummary",facts.environment());
   var out=provider.generate("REPORT",input);var summary=out.path("summary");if(!summary.isTextual()||summary.asText().isBlank()||summary.asText().length()>4000)throw CareService.fail(502,"INVALID_AI_OUTPUT");var entries=out.path("entries");if(!entries.isArray()||entries.size()!=records.size())throw CareService.fail(502,"INVALID_AI_OUTPUT");
   for(int i=0;i<records.size();i++){var row=records.get(i);var entry=entries.get(i);if(!Objects.toString(row.get("task_id")).equals(entry.path("taskId").asText())||!Objects.toString(row.get("label")).equals(entry.path("label").asText())||!Objects.toString(row.get("note")).equals(entry.path("note").asText()))throw CareService.fail(502,"INVALID_AI_OUTPUT");}
   return care.tx.execute(s->{care.order(order);if(!care.facts(order,date).hash().equals(facts.hash()))throw CareService.fail(409,"INPUT_CHANGED");int revision=care.db.queryForObject("select coalesce(max(revision),0)+1 from pn_daily_report where order_id=? and business_date=?",Integer.class,order,date);care.db.update("insert into pn_daily_report(order_id,business_date,revision,source,provider_model,input_hash,summary,evidence_refs,pending_items) values(?,?,?,?,?,?,?,?,?)",order,date,revision,provider.source("REPORT"),provider.model("REPORT"),facts.hash(),summary.asText(),facts.evidence(),facts.pending());long id=care.db.queryForObject("select id from pn_daily_report where order_id=? and business_date=? and revision=?",Long.class,order,date,revision);finish(t,id);return id;});
  }catch(RuntimeException e){failed(t,e);throw e;}
 }
}
