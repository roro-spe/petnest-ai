package com.petnest.admin;
import java.util.*;
import java.time.*;
import java.io.*;
import javax.imageio.ImageIO;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.*;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import jakarta.servlet.http.HttpServletRequest;

@RestController
public class CareController {
 final CareService care; final JdbcTemplate db; final Environment env; final AiWorkflow ai;
 public CareController(CareService care,JdbcTemplate db,Environment env,AiWorkflow ai){this.care=care;this.db=db;this.env=env;this.ai=ai;}
 long actor(Authentication a){return db.queryForObject("select id from pn_account where username=?",Long.class,a.getName());}
 boolean staff(Authentication a){return a.getAuthorities().stream().anyMatch(x->x.getAuthority().equals("ACCOUNT_STAFF"));}
 void scope(Authentication a,long id){
  var owners=db.queryForList("select a.username from pn_order o join pn_owner w on w.id=o.owner_id join pn_account a on a.id=w.account_id where o.id=?",String.class,id);
  if(owners.isEmpty() || (!staff(a)&&!owners.get(0).equals(a.getName())))throw CareService.fail(404,"NOT_FOUND");
 }
 @org.springframework.beans.factory.annotation.Autowired
 private CareObjects objects;
 @org.springframework.beans.factory.annotation.Autowired(required = false)
 private NotificationService notifications;
 void demo(){if(!env.acceptsProfiles(Profiles.of("demo & !prod")))throw CareService.fail(503,"PROVIDER_NOT_CONFIGURED");}
 LocalDate date(String value){try{return LocalDate.parse(value);}catch(RuntimeException e){throw CareService.fail(422,"INVALID_DATE");}}
 ResponseEntity<?> ok(Object body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
 // IDs leave the server as strings, including nested query results.
 List<Map<String,Object>> ids(List<Map<String,Object>> rows){for(var r:rows)for(String k:new ArrayList<>(r.keySet()))if((k.equals("id")||k.endsWith("_id"))&&r.get(k)!=null)r.put(k,r.get(k).toString());return rows;}
 public record Item(String code,String label,String time,String instruction,Integer intervalDays){}
 public record Template(String name,List<Item> items){}
 @GetMapping("/api/v1/staff/care-plans") Object plans(){return ids(db.queryForList("select id,name from pn_care_template order by id"));}
 @PostMapping("/api/v1/staff/care-plans") ResponseEntity<?> plan(Authentication a,@RequestBody Template body){
  if(body.name()==null||body.name().isBlank()||body.name().length()>100||body.items()==null||body.items().isEmpty()||body.items().size()>12)throw CareService.fail(422,"INVALID_PLAN");
  var seen=new HashSet<String>();for(Item i:body.items()) {try{LocalTime.parse(i.time());}catch(RuntimeException e){throw CareService.fail(422,"INVALID_PLAN");}if((i.intervalDays()!=null&&(i.intervalDays()<1||i.intervalDays()>30))||i.code()==null||!i.code().matches("[A-Z0-9_]{1,32}")||!seen.add(i.code())||i.label()==null||i.label().isBlank()||i.label().length()>100||i.instruction()==null||i.instruction().length()>500)throw CareService.fail(422,"INVALID_PLAN");}
  long id=care.tx.execute(s->{var keys=new org.springframework.jdbc.support.GeneratedKeyHolder();db.update(c->{var q=c.prepareStatement("insert into pn_care_template(name,created_by) values(?,?)",new String[]{"id"});q.setString(1,body.name());q.setLong(2,actor(a));return q;},keys);long n=keys.getKey().longValue();for(Item i:body.items())db.update("insert into pn_care_template_item(template_id,code,label,local_time,instruction,interval_days) values(?,?,?,?,?,?)",n,i.code(),i.label(),LocalTime.parse(i.time()),i.instruction(),i.intervalDays()==null?1:i.intervalDays());return n;});return ok(Map.of("id",String.valueOf(id)));
 }
 public record Assignment(Long version,Long templateId){}
 @PutMapping("/api/v1/staff/orders/{id}/care-plan") Object assign(@PathVariable long id,@RequestBody Assignment body){
  if(body.version()==null||body.templateId()==null)throw CareService.fail(422,"INVALID_REQUEST");
  care.tx.executeWithoutResult(s->{var o=care.order(id);if(!"RESERVED".equals(o.get("status"))||((Number)o.get("version")).longValue()!=body.version())throw CareService.fail(409,"VERSION_CONFLICT");if(db.queryForObject("select count(*) from pn_care_template where id=?",Long.class,body.templateId())==0)throw CareService.fail(422,"INVALID_PLAN");db.update("update pn_order set care_template_id=?,version=version+1 where id=?",body.templateId(),id);});return Map.of("id",String.valueOf(id));
 }
 @GetMapping("/api/v1/staff/tasks/queue")
 ResponseEntity<?> queue(){
  return ok(ids(db.queryForList("""
    select t.id,t.order_id,o.order_no,p.name pet_name,t.business_date,t.scheduled_at,t.status,i.label
    from pn_care_task t join pn_order o on o.id=t.order_id join pn_pet p on p.id=o.pet_id
    join pn_care_plan_item i on i.order_id=t.order_id and i.code=t.item_code
    where o.status='CHECKED_IN' and t.status in ('PENDING','NEEDS_REVIEW') and t.scheduled_at<=?
    order by t.scheduled_at,t.id limit 50
    """,care.now())));
 }
 public record Change(Long version,String time,boolean cancel,String reason){}
 @PatchMapping("/api/v1/staff/tasks/{task}/schedule")
 ResponseEntity<?> change(Authentication a,@PathVariable long task,@RequestBody Change body){
  if(body.version()==null)throw CareService.fail(422,"INVALID_REQUEST");
  care.changeTask(actor(a),task,body.version(),body.time(),body.cancel(),body.reason());
  return ok(Map.of("id",String.valueOf(task)));
 }
 @GetMapping("/api/v1/staff/tasks") ResponseEntity<?> tasks(@RequestParam String date,@RequestParam long orderId){
  return ok(ids(db.queryForList("select t.*,i.label,i.instruction,p.pet_notes from pn_care_task t join pn_care_plan_item i on i.order_id=t.order_id and i.code=t.item_code join pn_care_plan p on p.order_id=t.order_id where t.order_id=? and t.business_date=? order by t.scheduled_at,t.id",orderId,date(date))));
 }
 @PostMapping("/api/v1/staff/media") ResponseEntity<?> upload(Authentication a,@RequestParam long orderId,@RequestParam long taskId,@RequestParam MultipartFile file) throws IOException {
  boolean cloud=objects!=null && objects.enabled(); if(!cloud)demo();if(file.isEmpty()||file.getSize()>5*1024*1024)throw CareService.fail(422,"INVALID_IMAGE");
  byte[] bytes=file.getBytes();String mime;
  if(bytes.length>8 && bytes[0]==(byte)0x89 && bytes[1]==0x50 && bytes[2]==0x4e && bytes[3]==0x47)mime="image/png";
  else if(bytes.length>3&&bytes[0]==(byte)0xff&&bytes[1]==(byte)0xd8&&bytes[2]==(byte)0xff)mime="image/jpeg";else throw CareService.fail(422,"INVALID_IMAGE");
  try(var input=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))){var readers=ImageIO.getImageReaders(input);if(!readers.hasNext())throw CareService.fail(422,"INVALID_IMAGE");var reader=readers.next();try{reader.setInput(input);if((long)reader.getWidth(0)*reader.getHeight(0)>20000000 || reader.read(0)==null)throw CareService.fail(422,"INVALID_IMAGE");}finally{reader.dispose();}}
  String media=UUID.randomUUID().toString();
  care.tx.executeWithoutResult(s->{var o=care.order(orderId);if(!"CHECKED_IN".equals(o.get("status")))throw CareService.fail(409,"ORDER_STATE_CHANGED");if(db.queryForObject("select count(*) from pn_care_task where id=? and order_id=? and status in ('PENDING','NEEDS_REVIEW')",Long.class,taskId,orderId)==0)throw CareService.fail(422,"INVALID_TASK");
   String key=cloud?objects.put(media,bytes,mime):null;
   db.update("insert into pn_care_media(id,order_id,task_id,uploader_id,content_type,payload,created_at,object_key) values(?,?,?,?,?,?,?,?)",media,orderId,taskId,actor(a),mime,cloud?new byte[0]:bytes,care.now(),key);
  });return ok(Map.of("mediaId",media));
 }
 public record Complete(Long version,String note,String mediaId){}
 @PostMapping("/api/v1/staff/tasks/{id}/complete") Object complete(Authentication a,@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Complete body){if(body.version()==null)throw CareService.fail(422,"INVALID_REQUEST");return Map.of("orderId",String.valueOf(care.complete(actor(a),id,body.version(),body.note(),body.mediaId(),key)));}
 @GetMapping({"/api/v1/staff/orders/{id}/care","/api/v1/owner/orders/{id}/care"}) ResponseEntity<?> records(Authentication a,@PathVariable long id,@RequestParam String date){
  scope(a,id);LocalDate d=date(date);return ok(ids(db.queryForList("select r.task_id,r.performed_at,r.note,r.media_id,i.label from pn_care_record r join pn_care_task t on t.id=r.task_id join pn_care_plan_item i on i.order_id=t.order_id and i.code=t.item_code where r.order_id=? and r.performed_at>=? and r.performed_at<? order by r.performed_at",id,java.sql.Timestamp.from(d.atStartOfDay(CareService.ZONE).toInstant()),java.sql.Timestamp.from(d.plusDays(1).atStartOfDay(CareService.ZONE).toInstant()))));
 }
 @GetMapping({"/api/v1/owner/media/{id}","/api/v1/staff/media/{id}"}) ResponseEntity<?> media(Authentication a,@PathVariable String id){
  var rows=db.queryForList("select order_id,attached,uploader_id from pn_care_media where id=?",id);if(rows.isEmpty())throw CareService.fail(404,"NOT_FOUND");var m=rows.get(0);scope(a,((Number)m.get("order_id")).longValue());if(!Boolean.TRUE.equals(m.get("attached"))&&(!staff(a)||((Number)m.get("uploader_id")).longValue()!=actor(a)))throw CareService.fail(404,"NOT_FOUND");
  var photo=db.queryForMap("select content_type,payload,object_key from pn_care_media where id=?",id);
  return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").contentType(MediaType.parseMediaType(photo.get("content_type").toString())).body(photo.get("object_key")==null?(byte[])photo.get("payload"):objects.read(photo.get("object_key").toString()));
 }
 public record Draft(String date){}
 @PostMapping("/api/v1/staff/orders/{id}/reports") Object draft(Authentication a,@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Draft body){if(!env.acceptsProfiles(Profiles.of("demo & !prod"))||env.getProperty("AI_REPORT_ENABLED",Boolean.class,false))return Map.of("id",String.valueOf(ai.report(actor(a),id,date(body.date()),key)));care.booking.keyCheck(key);LocalDate date=date(body.date());long actor=actor(a);String digest=care.booking.hash(id+":"+date);long report=care.tx.execute(s->{care.booking.lock("select id from pn_account where id=? for update",actor);care.order(id);Long previous=care.booking.replay(actor,"REPORT_DRAFT",key,digest);if(previous!=null){return db.queryForObject("select result_id from pn_care_request_result where actor_id=? and operation='REPORT_DRAFT' and request_key=?",Long.class,actor,key);}long result=care.draft(id,date);care.booking.remember(actor,"REPORT_DRAFT",key,digest,id);db.update("insert into pn_care_request_result(actor_id,operation,request_key,result_id) values(?,'REPORT_DRAFT',?,?)",actor,key,result);return result;});return Map.of("id",String.valueOf(report));}
 @GetMapping({"/api/v1/staff/orders/{id}/reports","/api/v1/owner/orders/{id}/reports"})
 ResponseEntity<?> reports(Authentication a,@PathVariable long id,@RequestParam String date){
  scope(a,id);
  LocalDate day=date(date);
  String query=staff(a)
      ?"select r.* from pn_daily_report r where r.order_id=? and r.business_date=? order by revision desc"
      :"select r.* from pn_daily_report r join pn_report_publication p on p.report_id=r.id where r.order_id=? and r.business_date=? and r.status='PUBLISHED'";
  var reports=ids(db.queryForList(query,id,day));
  if(!reports.isEmpty()){
   var environment=care.environmentSummary(id,day);
   reports.forEach(report->report.put("environmentSummary",environment));
  }
  return ok(reports);
 }
 public record Publish(Long version,String summary){}
 @PostMapping("/api/v1/staff/reports/{id}/publish") Object publish(Authentication a,@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Publish body){if(body.version()==null)throw CareService.fail(422,"INVALID_REQUEST");care.publish(actor(a),id,body.version(),body.summary(),key);if(notifications!=null){var rows=db.queryForList("select r.order_id,o.owner_id,o.order_no,r.business_date from pn_daily_report r join pn_order o on o.id=r.order_id where r.id=?",id);if(!rows.isEmpty()){var row=rows.get(0);notifications.notifyOwner(((Number)row.get("owner_id")).longValue(),"REPORT_PUBLISHED:"+id,"REPORT","照护日报已发布","订单 "+row.get("order_no")+" 的 "+row.get("business_date")+" 日报已发布，请查看。",((Number)row.get("order_id")).longValue());}}return Map.of("id",String.valueOf(id));}
 @ExceptionHandler({IOException.class,org.springframework.web.multipart.MaxUploadSizeExceededException.class}) ResponseEntity<?> invalidImage(Exception e){return ResponseEntity.unprocessableEntity().body(Map.of("code","INVALID_IMAGE"));}
 @ExceptionHandler(BookingService.Failure.class) ResponseEntity<?> failure(BookingService.Failure e){return ResponseEntity.status(e.status).body(Map.of("code",e.code));}
}
