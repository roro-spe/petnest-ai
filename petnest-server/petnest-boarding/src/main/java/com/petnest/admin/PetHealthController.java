package com.petnest.admin;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
public class PetHealthController {
    private final HealthService health;
    private final JdbcTemplate db;

    public PetHealthController(HealthService health, JdbcTemplate db) { this.health = health; this.db = db; }

    private boolean staff(HttpServletRequest r) { return r.getRequestURI().startsWith("/api/v1/staff/"); }
    private long actor(Authentication a) { return db.queryForObject("select id from pn_account where username=? and enabled=true", Long.class, a.getName()); }
    private long owner(Authentication a) {
        var rows = db.queryForList("select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username=? and a.enabled=true and o.active=true", Long.class, a.getName());
        if (rows.isEmpty()) throw new BookingService.Failure(404, "NOT_FOUND");
        return rows.get(0);
    }

    @GetMapping({"/api/v1/owner/pets/{id}/health", "/api/v1/staff/pets/{id}/health"})
    public ResponseEntity<?> view(HttpServletRequest req, Authentication auth, @PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(health.view(id, staff(req) ? null : owner(auth)));
    }

    @PutMapping("/api/v1/staff/pets/{id}/health")
    public ResponseEntity<?> save(Authentication auth, @PathVariable long id, @RequestBody HealthService.HealthInput body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(health.save(id, actor(auth), body));
    }

    @PostMapping("/api/v1/staff/pets/{id}/health/records")
    public ResponseEntity<?> addRecord(Authentication auth, @PathVariable long id, @RequestBody HealthService.RecordInput body) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(health.addRecord(id, actor(auth), body));
    }

    @DeleteMapping("/api/v1/staff/pets/{id}/health/records/{recordId}")
    public ResponseEntity<?> deleteRecord(Authentication auth, @PathVariable long id, @PathVariable long recordId) {
        health.deleteRecord(id, actor(auth), recordId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/v1/staff/health/overview")
    public ResponseEntity<?> overview(@RequestParam(defaultValue = "30") int windowDays,
            @RequestParam(required = false) String status, @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(health.overview(windowDays, status, type, page, size));
    }

    @GetMapping("/api/v1/staff/pets/{id}/health/history")
    public ResponseEntity<?> history(@PathVariable long id, @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(health.history(id, page, size));
    }

    @PostMapping("/api/v1/staff/pets/{id}/health/attachments")
    public ResponseEntity<?> uploadAttachment(Authentication auth, @PathVariable long id,
            @RequestParam(required = false) Long recordId, @RequestParam MultipartFile file) throws IOException {
        var attachment = health.addAttachment(id, actor(auth), recordId, file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(attachment);
    }

    @GetMapping({"/api/v1/owner/pets/{id}/health/attachments/{attachmentId}", "/api/v1/staff/pets/{id}/health/attachments/{attachmentId}"})
    public ResponseEntity<byte[]> attachment(HttpServletRequest req, Authentication auth, @PathVariable long id, @PathVariable String attachmentId) {
        var file = health.readAttachment(id, attachmentId, staff(req) ? null : owner(auth));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(file.fileName(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.bytes());
    }

    @DeleteMapping("/api/v1/staff/pets/{id}/health/attachments/{attachmentId}")
    public ResponseEntity<?> deleteAttachment(Authentication auth, @PathVariable long id, @PathVariable String attachmentId) {
        health.deleteAttachment(id, actor(auth), attachmentId);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler({IOException.class, org.springframework.web.multipart.MaxUploadSizeExceededException.class})
    public ResponseEntity<?> invalidImage(Exception e) {
        return ResponseEntity.unprocessableEntity().body(Map.of("code", "INVALID_IMAGE"));
    }

    @ExceptionHandler(BookingService.Failure.class)
    public ResponseEntity<?> failure(BookingService.Failure e) { return ResponseEntity.status(e.status).body(Map.of("code", e.code)); }
}
