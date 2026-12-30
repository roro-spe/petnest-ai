package com.petnest.admin;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/staff/pets")
public class StaffPets {
    private final JdbcTemplate jdbc;
    public StaffPets(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private List<OwnerPets.Pet> find(String clause, long id) {
        return jdbc.query("""
            SELECT p.* FROM pn_pet p JOIN pn_owner o ON p.owner_id=o.id
            JOIN pn_account a ON o.account_id=a.id
            WHERE p.active=TRUE AND o.active=TRUE AND a.enabled=TRUE AND a.account_type='OWNER' AND
            """ + clause + " ORDER BY p.id", (r, n) -> new OwnerPets.Pet(
                Long.toString(r.getLong("id")), r.getString("name"), r.getString("species"),
                r.getString("breed"), r.getBigDecimal("weight_kg"), r.getString("habits"),
                r.getString("restrictions"), r.getString("notes"), r.getString("birthday"), r.getLong("version")), id);
    }
    @GetMapping
    public ResponseEntity<?> list(@RequestParam long ownerId, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int size, @RequestParam(required=false) String name) {
        if (ownerId < 1 || page < 1 || page > 1000 || size < 1 || size > 50) return ResponseEntity.unprocessableEntity().build();
        Integer exists = jdbc.queryForObject("""
            SELECT COUNT(*) FROM pn_owner o JOIN pn_account a ON a.id=o.account_id
            WHERE o.id=? AND o.active=TRUE AND a.enabled=TRUE AND a.account_type='OWNER'
            """, Integer.class, ownerId);
        if (exists == null || exists == 0) return ResponseEntity.notFound().build();
        String filter = name == null ? null : name.strip();
        if (filter != null && (filter.isEmpty() || filter.length() > 64)) return ResponseEntity.unprocessableEntity().build();
        String where = " FROM pn_pet p JOIN pn_owner o ON p.owner_id=o.id JOIN pn_account a ON o.account_id=a.id WHERE o.id=? AND p.active=TRUE AND o.active=TRUE AND a.enabled=TRUE AND a.account_type='OWNER'" + (filter == null ? "" : " AND p.name=?");
        Object[] args = filter == null ? new Object[]{ownerId} : new Object[]{ownerId, filter};
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class, args);
        Object[] paged = filter == null ? new Object[]{ownerId, size, (page-1)*size} : new Object[]{ownerId, filter, size, (page-1)*size};
        var items = jdbc.query("SELECT p.*" + where + " ORDER BY p.id LIMIT ? OFFSET ?", OwnerPets::mapPet, paged);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new OwnerPets.Page(page, size, total, items));
    }
    @GetMapping("/{id}")
    public ResponseEntity<OwnerPets.Pet> get(@PathVariable long id) {
        var pets = find("p.id=?", id);
        return pets.isEmpty() ? ResponseEntity.notFound().build() :
            ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pets.get(0));
    }
    private boolean validText(String s, int max, boolean required) {
        return s == null ? !required : s.length() <= max && (!required || !s.isBlank());
    }
    @PatchMapping("/{id}")
    public ResponseEntity<?> update(Authentication auth, @PathVariable long id, @RequestBody OwnerPets.Update u) {
        if (!OwnerPets.validDate(u.birthday()) || u.version() == null || u.version() < 0 || !validText(u.name(), 64, true)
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
                 WHERE a.enabled=TRUE AND a.account_type='OWNER' AND o.active=TRUE)
            """, u.name().strip(), u.species().strip(), u.breed(), u.weightKg(), u.birthday(), u.habits(),
                u.restrictions(), u.notes(), auth.getName(), id, u.version());
        var pets = find("p.id=?", id);
        if (pets.isEmpty()) return ResponseEntity.notFound().build();
        if (changed == 0) return ResponseEntity.status(409).cacheControl(CacheControl.noStore())
                .body(Map.of("code", "VERSION_CONFLICT", "current", pets.get(0)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pets.get(0));
    }
}
