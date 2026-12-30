package com.petnest.admin;

import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StaffOwnerDirectory {
    private static final String ACTIVE_OWNERS_MATCHING = """
            FROM pn_owner o JOIN pn_account a ON o.account_id = a.id
            WHERE o.active = TRUE AND a.enabled = TRUE AND a.account_type = 'OWNER'
              AND (LOCATE(LOWER(?), LOWER(a.display_name)) > 0 OR LOWER(a.username) = LOWER(?))
            """;
    private final JdbcTemplate jdbc;

    public StaffOwnerDirectory(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record OwnerSummary(String id, String displayName) {}
    public record OwnerPage(int page, int size, long total, List<OwnerSummary> items) {}

    @GetMapping("/api/v1/staff/owners")
    public ResponseEntity<OwnerPage> search(
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        String term = keyword.strip();
        if (term.length() < 2 || term.length() > 64 || page < 1 || page > 1000 || size < 1 || size > 50) {
            return ResponseEntity.unprocessableEntity().build();
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) " + ACTIVE_OWNERS_MATCHING, Long.class, term, term);
        var items = jdbc.query("SELECT o.id, a.display_name " + ACTIVE_OWNERS_MATCHING + " ORDER BY o.id LIMIT ? OFFSET ?",
                (row, index) -> new OwnerSummary(Long.toString(row.getLong("id")), row.getString("display_name")),
                term, term, size, (page - 1) * size);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new OwnerPage(page, size, total, items));
    }
}

