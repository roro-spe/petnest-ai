package com.petnest.admin;

import java.time.*;
import java.sql.Timestamp;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CareService {
 static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
 final JdbcTemplate db; final TransactionTemplate tx; final BookingService booking; final Clock clock;
 private final IotEnvironmentService environment;
 public CareService(JdbcTemplate db,TransactionTemplate tx,BookingService booking,Clock clock) {
  this(db,tx,booking,clock,new IotEnvironmentService(db,clock));
 }
 @Autowired
 public CareService(JdbcTemplate db,TransactionTemplate tx,BookingService booking,Clock clock,IotEnvironmentService environment) {
  this.db=db;this.tx=tx;this.booking=booking;this.clock=clock;this.environment=environment;
 }
 static BookingService.Failure fail(int status,String code) {return new BookingService.Failure(status,code);}
 Timestamp now() {return Timestamp.from(clock.instant());}
 LocalDate today() {return LocalDate.now(clock.withZone(ZONE));}
 public Map<String,Object> order(long id) {
  var rows=db.queryForList("select * from pn_order where id=? for update",id);
  if(rows.isEmpty()) throw fail(404,"NOT_FOUND"); return rows.get(0);
 }
 // Called inside the check-in transaction, before templates or pet notes can change.
 public void snapshot(long id) {
  if(db.queryForObject("select count(*) from pn_care_plan where order_id=?",Long.class,id)>0)return;
  var o=order(id);
  var p=db.queryForMap("select habits,restrictions,notes from pn_pet where id=?",o.get("pet_id"));
  String notes=String.join("；",List.of(Objects.toString(p.get("habits"),""),Objects.toString(p.get("restrictions"),""),Objects.toString(p.get("notes"),"")));
  db.update("insert into pn_care_plan(order_id,template_id,pet_notes) values(?,?,?)",id,o.get("care_template_id"),notes);
  db.update("insert into pn_care_plan_item(order_id,code,label,local_time,instruction,interval_days) select ?,code,label,local_time,instruction,interval_days from pn_care_template_item where template_id=?",id,o.get("care_template_id"));
 }
 public void generate(long id) {
  tx.executeWithoutResult(s->{
   var o=order(id); if(!"CHECKED_IN".equals(o.get("status")))return;
   snapshot(id);
   Instant checked=((Timestamp)o.get("check_in_at")).toInstant();
   LocalDate first=checked.atZone(ZONE).toLocalDate(), last=today();
   db.update("update pn_care_task set status='NEEDS_REVIEW',version=version+1 where order_id=? and business_date<? and status='PENDING'",id,last);
   var items=db.queryForList("select * from pn_care_plan_item where order_id=?",id);
   for(LocalDate date=first;!date.isAfter(last);date=date.plusDays(1)) for(var item:items) {
    if(java.time.temporal.ChronoUnit.DAYS.between(first,date)%((Number)item.get("interval_days")).intValue()!=0)continue;
    Instant scheduled=date.atTime(LocalTime.parse(item.get("local_time").toString())).atZone(ZONE).toInstant();
    if(scheduled.isBefore(checked))continue;
    if(db.queryForObject("select count(*) from pn_care_task where order_id=? and item_code=? and business_date=?",Long.class,id,item.get("code"),date)>0)continue;
    db.update("insert into pn_care_task(order_id,item_code,business_date,scheduled_at,status) values(?,?,?,?,?)",id,item.get("code"),date,Timestamp.from(scheduled),date.isBefore(last)?"NEEDS_REVIEW":"PENDING");
   }
   db.update("update pn_work_item set state='DONE' where order_id=? and job_type='CARE_INITIAL' and state='PENDING'",id);
  });
 }
 public void changeTask(long actor,long task,long version,String time,boolean cancel,String reason){
  if(reason==null || reason.isBlank() || reason.length()>300)throw fail(422,"CHANGE_REASON_REQUIRED");
  tx.executeWithoutResult(s->{
   var refs=db.queryForList("select order_id from pn_care_task where id=?",Long.class,task);
   if(refs.isEmpty())throw fail(404,"NOT_FOUND");
   var o=order(refs.get(0));
   var row=db.queryForMap("select business_date,scheduled_at,status,version from pn_care_task where id=? for update",task);
   if(!"CHECKED_IN".equals(o.get("status")) || !"PENDING".equals(row.get("status")))throw fail(409,"TASK_STATE_CHANGED");
   if(((Number)row.get("version")).longValue()!=version)throw fail(409,"VERSION_CONFLICT");
   var scheduled=(Timestamp)row.get("scheduled_at");
   if(!cancel){
    try{
     var day=LocalDate.parse(row.get("business_date").toString());
     scheduled=Timestamp.from(day.atTime(LocalTime.parse(time)).atZone(ZONE).toInstant());
    }catch(RuntimeException e){throw fail(422,"INVALID_TIME");}
    if(!scheduled.after(now()))throw fail(422,"INVALID_TIME");
   }
   db.update("update pn_care_task set scheduled_at=?,status=?,changed_by=?,change_reason=?,version=version+1 where id=?",
     scheduled,cancel?"CANCELLED":"PENDING",actor,reason.strip(),task);
  });
 }

 public void checkout(long id) {
  // Caller holds the same order lock as generator and completion.
  db.update("update pn_care_task set status='CLOSED',version=version+1 where order_id=? and status in ('PENDING','NEEDS_REVIEW')",id);
  LocalDate departure=db.queryForObject("select check_out_at from pn_order where id=?",Timestamp.class,id).toInstant().atZone(ZONE).toLocalDate();
  db.update("insert into pn_work_item(job_type,business_key,order_id,created_at) values('REPORT_CHECKOUT',?,?,?)",id+":"+departure,id,now());
 }
 public void compensate(boolean localReports) {
  for(Long id:db.queryForList("select id from pn_order where status='CHECKED_IN' order by id",Long.class)) { try {
   generate(id);
   if(!localReports)continue;
   LocalDate first=db.queryForObject("select check_in_at from pn_order where id=?",Timestamp.class,id).toInstant().atZone(ZONE).toLocalDate();
   // Previous days and checkout day get drafts; repeated runs never publish.
   for(LocalDate date=first;date.isBefore(today());date=date.plusDays(1)) draft(id,date);
  } catch(RuntimeException e) { org.slf4j.LoggerFactory.getLogger(CareService.class).warn("Care recovery will retry order {}",id); } }
  if(localReports)for(var row:db.queryForList("select order_id,business_key from pn_work_item where job_type='REPORT_CHECKOUT' and state='PENDING'")) {
   long id=((Number)row.get("order_id")).longValue(); try {
   LocalDate last=LocalDate.parse(row.get("business_key").toString().split(":")[1]);
   LocalDate first=db.queryForObject("select check_in_at from pn_order where id=?",Timestamp.class,id).toInstant().atZone(ZONE).toLocalDate();
   for(LocalDate date=first;!date.isAfter(last);date=date.plusDays(1))draft(id,date);
   db.update("update pn_work_item set state='DONE' where job_type='REPORT_CHECKOUT' and business_key=?",row.get("business_key"));
   } catch(RuntimeException e) { org.slf4j.LoggerFactory.getLogger(CareService.class).warn("Checkout report recovery will retry order {}",id); }
  }
  db.update("delete from pn_care_media where attached=false and created_at<?",Timestamp.from(clock.instant().minus(Duration.ofHours(24))));
 }
 public long complete(long actor,long task,long version,String note,String media,String key) {
  booking.keyCheck(key); if(note==null || note.length()>1000 || media==null || version<0)throw fail(422,"INVALID_REQUEST");
  String digest=booking.hash(task+":"+version+":"+note+":"+media);
  return tx.execute(s->{
   booking.lock("select id from pn_account where id=? and enabled=true for update",actor);
   Long old=booking.replay(actor,"CARE_COMPLETE",key,digest); if(old!=null)return old;
   var refs=db.queryForList("select order_id from pn_care_task where id=?",task); if(refs.isEmpty())throw fail(404,"NOT_FOUND");
   long id=((Number)refs.get(0).get("order_id")).longValue(); var o=order(id);
   var t=db.queryForMap("select * from pn_care_task where id=? for update",task);
   if(!"CHECKED_IN".equals(o.get("status")) || !("PENDING".equals(t.get("status"))||"NEEDS_REVIEW".equals(t.get("status"))))throw fail(409,"TASK_STATE_CHANGED");
   if(((Number)t.get("version")).longValue()!=version)throw fail(409,"VERSION_CONFLICT");
   if(((Timestamp)t.get("scheduled_at")).toInstant().isAfter(clock.instant()))throw fail(409,"TASK_NOT_DUE");
   var photos=db.queryForList("select id from pn_care_media where id=? and order_id=? and task_id=? and uploader_id=? and attached=false and created_at>=? for update",media,id,task,actor,Timestamp.from(clock.instant().minus(Duration.ofHours(24))));
   if(photos.isEmpty())throw fail(422,"INVALID_MEDIA");
   db.update("insert into pn_care_record(task_id,order_id,performed_at,employee_id,note,media_id) values(?,?,?,?,?,?)",task,id,now(),actor,note,media);
   db.update("update pn_care_task set status='DONE',version=version+1 where id=?",task);
   db.update("update pn_care_media set attached=true where id=?",media);
   booking.remember(actor,"CARE_COMPLETE",key,digest,id); return id;
  });
 }
 record Facts(String hash,String summary,String evidence,String pending,List<Map<String,Object>> records,
              IotEnvironmentService.DailySummary environment) {}
 IotEnvironmentService.DailySummary environmentSummary(long id,LocalDate date) {
  return environment.dailySummary(id,date);
 }
 private String environmentText(IotEnvironmentService.DailySummary environment) {
  if(!environment.hasData())return "今日暂无环境上报";
  var parts=new ArrayList<String>();
  if(environment.avgTemperature()!=null){
   String min=environment.minTemperature().stripTrailingZeros().toPlainString();
   String max=environment.maxTemperature().stripTrailingZeros().toPlainString();
   parts.add("温度 "+(min.equals(max)?min:min+"–"+max)+"°C");
  }
  if(environment.avgHumidity()!=null){
   parts.add("湿度均值 "+environment.avgHumidity().setScale(1,java.math.RoundingMode.HALF_UP).toPlainString()+"%");
  }
  parts.add(environment.alertCount()==0?"未记录环境告警":"记录环境告警 "+environment.alertCount()+" 次");
  return "今日房位环境："+String.join("，",parts);
 }
 Facts facts(long id,LocalDate date) {
  Instant start=date.atStartOfDay(ZONE).toInstant(),end=date.plusDays(1).atStartOfDay(ZONE).toInstant();
  var records=db.queryForList("select r.task_id,r.performed_at,r.note,i.label from pn_care_record r join pn_care_task t on t.id=r.task_id join pn_care_plan_item i on i.order_id=t.order_id and i.code=t.item_code where r.order_id=? and r.performed_at>=? and r.performed_at<? order by r.performed_at,r.task_id",id,Timestamp.from(start),Timestamp.from(end));
  var pending=db.queryForList("select i.label,t.status from pn_care_task t join pn_care_plan_item i on i.order_id=t.order_id and i.code=t.item_code where t.order_id=? and t.business_date=? and t.status<>'DONE' order by t.id",id,date);
  String summary=records.isEmpty()?"暂无照护记录":records.stream().map(r->r.get("label")+"："+r.get("note")).reduce((a,b)->a+"；"+b).orElse("");
  String evidence=records.stream().map(r->r.get("task_id").toString()).reduce((a,b)->a+","+b).orElse("");
  String remaining=pending.stream().map(r->r.get("label")+"（"+r.get("status")+"）").reduce((a,b)->a+"；"+b).orElse("");
  if(summary.length()>4000||remaining.length()>4000||evidence.length()>4000)throw fail(422,"REPORT_TOO_LARGE");
  return new Facts(booking.hash(records.toString()+pending.toString()),summary,evidence,remaining,records,environmentSummary(id,date));
 }
 public long draft(long id,LocalDate date) {
  return tx.execute(s->{
   var o=order(id); if(o.get("check_in_at")==null || date.isAfter(today()) || date.isBefore(((Timestamp)o.get("check_in_at")).toInstant().atZone(ZONE).toLocalDate()) || (o.get("check_out_at")!=null && date.isAfter(((Timestamp)o.get("check_out_at")).toInstant().atZone(ZONE).toLocalDate())))throw fail(422,"INVALID_REPORT_DATE");
   Facts f=facts(id,date);
   String summary=f.summary()+"；"+environmentText(f.environment());
   if(summary.length()>4000)throw fail(422,"REPORT_TOO_LARGE");
   var previous=db.queryForList("select id,input_hash,status,summary from pn_daily_report where order_id=? and business_date=? order by revision desc limit 1",id,date);
   if(!previous.isEmpty() && f.hash.equals(previous.get(0).get("input_hash")) && "DRAFT".equals(previous.get(0).get("status")) && summary.equals(previous.get(0).get("summary")))return ((Number)previous.get(0).get("id")).longValue();
   int revision=db.queryForObject("select coalesce(max(revision),0)+1 from pn_daily_report where order_id=? and business_date=?",Integer.class,id,date);
   db.update("insert into pn_daily_report(order_id,business_date,revision,source,input_hash,summary,evidence_refs,pending_items) values(?,?,?,'LOCAL_TEMPLATE',?,?,?,?)",id,date,revision,f.hash,summary,f.evidence,f.pending);
   return db.queryForObject("select id from pn_daily_report where order_id=? and business_date=? and revision=?",Long.class,id,date,revision);
  });
 }
 public void publish(long actor,long report,long version,String summary,String key) {
  booking.keyCheck(key); if(summary==null||summary.isBlank()||summary.length()>4000||version<0)throw fail(422,"INVALID_REQUEST");
  String digest=booking.hash(report+":"+version+":"+summary);
  tx.executeWithoutResult(s->{
   booking.lock("select id from pn_account where id=? and enabled=true for update",actor);
   if(booking.replay(actor,"REPORT_PUBLISH",key,digest)!=null)return;
   var refs=db.queryForList("select order_id from pn_daily_report where id=?",report);if(refs.isEmpty())throw fail(404,"NOT_FOUND");
   long id=((Number)refs.get(0).get("order_id")).longValue();order(id);
   var r=db.queryForMap("select * from pn_daily_report where id=? for update",report);
   if(!"DRAFT".equals(r.get("status")) || ((Number)r.get("version")).longValue()!=version)throw fail(409,"VERSION_CONFLICT");
   LocalDate date=LocalDate.parse(r.get("business_date").toString());
   if(!facts(id,date).hash.equals(r.get("input_hash")))throw fail(409,"REPORT_STALE");
   db.update("update pn_daily_report set summary=?,status='PUBLISHED',reviewer_id=?,published_at=?,version=version+1 where id=?",summary,actor,now(),report);
   db.update("delete from pn_report_publication where order_id=? and business_date=?",id,date);
   db.update("insert into pn_report_publication(order_id,business_date,report_id) values(?,?,?)",id,date,report);
   booking.remember(actor,"REPORT_PUBLISH",key,digest,id);
  });
 }
}
