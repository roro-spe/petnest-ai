package com.petnest.admin;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/owner/pets")
public class OwnerPets {
    private final JdbcTemplate jdbc;
    public OwnerPets(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Pet(String id, String name, String species, String breed, BigDecimal weightKg,
                      String habits, String restrictions, String notes, String birthday, long version) {}
    public record Update(String name, String species, String breed, BigDecimal weightKg,
                         String habits, String restrictions, String notes, String birthday, Long version) {}
    private static final String SELECT = """
        SELECT p.* FROM pn_pet p JOIN pn_owner o ON p.owner_id=o.id
        JOIN pn_account a ON o.account_id=a.id
        WHERE a.username=? AND a.enabled=TRUE AND o.active=TRUE AND p.active=TRUE
        """;
    private List<Pet> find(String username, Long id) {
        return jdbc.query(SELECT + (id == null ? " ORDER BY p.id" : " AND p.id=?"),
            (r, n) -> new Pet(Long.toString(r.getLong("id")), r.getString("name"), r.getString("species"),
                r.getString("breed"), r.getBigDecimal("weight_kg"), r.getString("habits"),
                r.getString("restrictions"), r.getString("notes"), r.getString("birthday"), r.getLong("version")),
            id == null ? new Object[]{username} : new Object[]{username, id});
    }
    static Pet mapPet(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new Pet(Long.toString(r.getLong("id")), r.getString("name"), r.getString("species"), r.getString("breed"), r.getBigDecimal("weight_kg"), r.getString("habits"), r.getString("restrictions"), r.getString("notes"), r.getString("birthday"), r.getLong("version"));
    }
    public record Page(int page, int size, long total, List<Pet> items) {}
    @GetMapping
    public ResponseEntity<?> list(Authentication auth, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int size, @RequestParam(required=false) String name) {
        if (page < 1 || page > 1000 || size < 1 || size > 50) return ResponseEntity.unprocessableEntity().build();
        String filter = name == null ? null : name.strip();
        if (filter != null && (filter.isEmpty() || filter.length() > 64)) return ResponseEntity.unprocessableEntity().build();
        String where = " FROM pn_pet p JOIN pn_owner o ON p.owner_id=o.id JOIN pn_account a ON o.account_id=a.id WHERE a.username=? AND a.enabled=TRUE AND o.active=TRUE AND p.active=TRUE" + (filter == null ? "" : " AND p.name=?");
        Object[] args = filter == null ? new Object[]{auth.getName()} : new Object[]{auth.getName(), filter};
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args);
        Object[] paged = filter == null ? new Object[]{auth.getName(), size, (page-1)*size} : new Object[]{auth.getName(), filter, size, (page-1)*size};
        var items = jdbc.query("SELECT p.*" + where + " ORDER BY p.id LIMIT ? OFFSET ?", OwnerPets::mapPet, paged);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Page(page, size, total, items));
    }
    @GetMapping("/{id}")
    public ResponseEntity<Pet> get(Authentication auth, @PathVariable long id) {
        var pets = find(auth.getName(), id);
        return pets.isEmpty() ? ResponseEntity.notFound().build() :
            ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pets.get(0));
    }
    private boolean validText(String s, int max, boolean required) {
        return s == null ? !required : s.length() <= max && (!required || !s.isBlank());
    }
    static boolean validDate(String date) { try { if (date != null) java.time.LocalDate.parse(date); return true; } catch (java.time.DateTimeException e) { return false; } }
    @PatchMapping("/{id}")
    public ResponseEntity<?> update(Authentication auth, @PathVariable long id, @RequestBody Update u) {
        if (!validDate(u.birthday()) || u.version() == null || u.version() < 0 || !validText(u.name(), 64, true)
                || !validText(u.species(), 32, true) || !validText(u.breed(), 64, false)
                || !validText(u.habits(), 500, false) || !validText(u.restrictions(), 500, false)
                || !validText(u.notes(), 500, false) || (u.weightKg() != null &&
                (u.weightKg().signum() <= 0 || u.weightKg().compareTo(new BigDecimal("9999.99")) > 0
                 || u.weightKg().scale() > 2))) return ResponseEntity.unprocessableEntity().build();
        int changed = jdbc.update("""
            UPDATE pn_pet SET name=?, species=?, breed=?, weight_kg=?, birthday=?, habits=?, restrictions=?, notes=?,
                version=version+1, updated_by=(SELECT id FROM pn_account WHERE username=?), updated_at=CURRENT_TIMESTAMP
            WHERE id=? AND version=? AND active=TRUE AND owner_id IN
                (SELECT o.id FROM pn_owner o JOIN pn_account a ON o.account_id=a.id
                 WHERE a.username=? AND a.enabled=TRUE AND o.active=TRUE)
            """, u.name().strip(), u.species().strip(), u.breed(), u.weightKg(), u.birthday(), u.habits(),
                u.restrictions(), u.notes(), auth.getName(), id, u.version(), auth.getName());
        var pets = find(auth.getName(), id);
        if (pets.isEmpty()) return ResponseEntity.notFound().build();
        if (changed == 0) return ResponseEntity.status(409).cacheControl(CacheControl.noStore())
                .body(java.util.Map.of("code", "VERSION_CONFLICT", "current", pets.get(0)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pets.get(0));
    }
}
