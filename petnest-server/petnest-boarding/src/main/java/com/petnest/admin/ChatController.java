package com.petnest.admin;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import jakarta.servlet.http.HttpServletRequest;
@RestController
public class ChatController {
 final ChatService chat;
 public ChatController(ChatService chat){this.chat=chat;}
 ResponseEntity<?> ok(Object value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
 @PostMapping(value="/api/v1/owner/chat/stream",produces="text/event-stream")
 void stream(Authentication a,HttpServletRequest req,jakarta.servlet.http.HttpServletResponse res,
             @RequestHeader("Authorization") String header,@RequestHeader("Idempotency-Key") String key,
             @RequestBody ChatService.Message body) throws java.io.IOException {
  res.setContentType("text/event-stream;charset=UTF-8");
  res.setHeader("Cache-Control","no-store");
  res.setHeader("X-Accel-Buffering","no");
  var out=res.getWriter();
  java.util.function.Consumer<Object> event=data->{
   out.write("data: "+chat.write(data)+"\n\n");
   out.flush();
   if(out.checkError()) throw new IllegalStateException("disconnected");
  };
  try {
   event.accept(Map.of("status","查询中"));
   var answer=chat.send(a,req,SessionTokens.fromHeader(header),key,body,part->event.accept(Map.of("delta",part)));
   event.accept(Map.of("done",answer));
  }catch(BookingService.Failure e){event.accept(Map.of("error",e.code));}
 }
 @PostMapping("/api/v1/owner/chat/messages") ResponseEntity<?> send(Authentication a,HttpServletRequest req,@RequestHeader("Authorization") String header,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody ChatService.Message body){return ok(chat.send(a,req,SessionTokens.fromHeader(header),key,body));}
 @GetMapping("/api/v1/owner/chat/sessions/{id}") ResponseEntity<?> history(Authentication a,@RequestHeader("Authorization") String header,@PathVariable String id){return ok(chat.history(a,chat.tokens.fingerprint(SessionTokens.fromHeader(header)),id));}
 @PostMapping("/api/v1/owner/chat/tools/{tool}") ResponseEntity<?> tool(Authentication a,HttpServletRequest req,@PathVariable String tool,@RequestBody Map<String,String> args){return ok(chat.tool(a,req,tool,args));}
 @ExceptionHandler(BookingService.Failure.class) ResponseEntity<?> failure(BookingService.Failure e){return ResponseEntity.status(e.status).body(Map.of("code",e.code));}
}
