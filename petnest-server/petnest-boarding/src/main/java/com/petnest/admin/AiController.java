package com.petnest.admin;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.core.Authentication;
import org.springframework.http.*;
@RestController
public class AiController {
 final CareService care;final AiWorkflow ai;final KnowledgeService knowledge;final AiProviders config;
 public AiController(CareService care,AiWorkflow ai,KnowledgeService knowledge,AiProviders config){this.care=care;this.ai=ai;this.knowledge=knowledge;this.config=config;}
 long actor(Authentication a){return care.db.queryForObject("select id from pn_account where username=? and enabled=true",Long.class,a.getName());}
 ResponseEntity<?> ok(Object result){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);}
 @GetMapping("/api/v1/ai/capabilities") Object capabilities(){return Map.of("mode",config.demo()?"demo":"prod","assessment",config.assessmentLive()?"SPRING_AI":"LOCAL_RULES","report",config.reportLive()?"SPRING_AI":"LOCAL_TEMPLATE","chat",config.liveChat()?"SPRING_AI":"LOCAL_RULES","knowledge",config.knowledgeMode());}
 @GetMapping("/api/v1/staff/ai/orders") ResponseEntity<?> orders(@RequestParam(defaultValue="1") int page){if(page<1||page>1000)throw CareService.fail(422,"INVALID_PAGE");return ok(care.db.queryForList("select o.id,o.order_no,o.pet_id,o.status,o.arrival,o.departure,p.name pet_name,s.code slot_code from pn_order o left join pn_pet p on p.id=o.pet_id left join pn_slot s on s.id=o.slot_id order by o.id desc limit 50 offset ?",(page-1)*50).stream().map(r->{Map<String,Object> m=new LinkedHashMap<>();m.put("id",r.get("id").toString());m.put("petId",r.get("pet_id").toString());m.put("status",r.get("status"));m.put("orderNo",r.get("order_no"));m.put("petName",r.get("pet_name"));m.put("arrival",r.get("arrival")==null?null:r.get("arrival").toString());m.put("departure",r.get("departure")==null?null:r.get("departure").toString());m.put("slotCode",r.get("slot_code"));return m;}).toList());}
 @PostMapping("/api/v1/staff/orders/{id}/assessments") ResponseEntity<?> assess(Authentication a,@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key){return ok(Map.of("id",String.valueOf(ai.assess(actor(a),id,key))));}
 @GetMapping("/api/v1/staff/orders/{id}/assessments") ResponseEntity<?> assessments(@PathVariable long id){return ok(care.db.queryForList("select id,order_id,content,source,provider_model,status,version,reviewed_at from pn_assessment where order_id=? order by id desc",id).stream().map(r->{r.put("id",r.get("id").toString());r.put("order_id",r.get("order_id").toString());return r;}).toList());}
 public record Manual(String summary){}
 @PostMapping("/api/v1/staff/orders/{id}/assessments/manual") ResponseEntity<?> manual(Authentication a,@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Manual body){return ok(Map.of("id",String.valueOf(ai.manual(actor(a),id,body.summary(),key))));}
 public record ManualReport(String date,String summary){}
 @PostMapping("/api/v1/staff/orders/{id}/reports/manual") ResponseEntity<?> manualReport(Authentication a,@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody ManualReport body){java.time.LocalDate date;try{date=java.time.LocalDate.parse(body.date());}catch(RuntimeException e){throw CareService.fail(422,"INVALID_DATE");}return ok(Map.of("id",String.valueOf(ai.manualReport(actor(a),id,date,body.summary(),key))));}
 public record Review(Long version,String summary){}
 @PostMapping("/api/v1/staff/assessments/{id}/review") ResponseEntity<?> review(Authentication a,@PathVariable long id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Review body){if(body.version()==null)throw CareService.fail(422,"INVALID_REQUEST");ai.review(actor(a),id,body.version(),body.summary(),key);return ok(Map.of("id",String.valueOf(id)));}
 @GetMapping("/api/v1/staff/jobs/{id}") ResponseEntity<?> job(Authentication a,@PathVariable String id){var rows=care.db.queryForList("select id,operation,state,result_id,error_code from pn_ai_job where id=? and actor_id=?",id,actor(a));if(rows.isEmpty())throw CareService.fail(404,"NOT_FOUND");return ok(rows.get(0));}
 @PostMapping("/api/v1/staff/knowledge/pdf")
 ResponseEntity<?> pdf(@RequestParam org.springframework.web.multipart.MultipartFile file) {
  if(file.isEmpty() || file.getSize()>5242880) throw CareService.fail(422,"INVALID_PDF");
  try(var doc=org.apache.pdfbox.Loader.loadPDF(file.getBytes())){
   if(doc.isEncrypted() || doc.getNumberOfPages()>100) throw CareService.fail(422,"PDF_LIMIT");
   var reader=new org.apache.pdfbox.text.PDFTextStripper();
   reader.setSortByPosition(true);
   var text=new StringBuilder();
   for(int i=1;i<=doc.getNumberOfPages();i++){
    reader.setStartPage(i);
    reader.setEndPage(i);
    String page=reader.getText(doc).strip();
    if(!page.isBlank()) text.append(page).append("\n");
    if(text.length()>20001) throw CareService.fail(422,"PDF_TEXT_TOO_LONG");
   }
   if(text.toString().isBlank()) throw CareService.fail(422,"PDF_NO_TEXT");
   return ok(Map.of("content",text.toString().strip()));
  }catch(java.io.IOException ex){throw CareService.fail(422,"INVALID_PDF");}
 }
 @GetMapping("/api/v1/staff/knowledge") ResponseEntity<?> knowledge(){return ok(care.db.queryForList("select h.code,h.version,r.id,r.title,r.content,r.state,r.index_source,(select k.state from pn_knowledge_revision k where k.code=h.code order by k.id desc limit 1) index_state from pn_knowledge_head h left join pn_knowledge_revision r on r.id=h.active_revision order by h.code"));}
 public record Knowledge(String code,String title,String content,Long version){}
 @PostMapping("/api/v1/staff/knowledge") ResponseEntity<?> knowledge(Authentication a,@RequestBody Knowledge body){if(body.version()==null)throw CareService.fail(422,"INVALID_REQUEST");return ok(Map.of("revisionId",String.valueOf(knowledge.replace(actor(a),body.code(),body.title(),body.content(),body.version()))));}
 @GetMapping("/api/v1/staff/knowledge/search") ResponseEntity<?> search(@RequestParam String query){return ok(Map.of("source",config.knowledgeMode(),"citations",knowledge.search(query)));}
 @ExceptionHandler(BookingService.Failure.class) ResponseEntity<?> failure(BookingService.Failure e){return ResponseEntity.status(e.status).body(Map.of("code",e.code));}
}
