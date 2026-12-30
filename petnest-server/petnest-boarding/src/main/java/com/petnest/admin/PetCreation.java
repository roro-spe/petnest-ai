package com.petnest.admin;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
public class PetCreation {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    public PetCreation(JdbcTemplate jdbc, TransactionTemplate tx, ObjectMapper json) { this.jdbc=jdbc; this.tx=tx; this.json=json; }
    public record Input(String ownerId, String name, String species, String breed, BigDecimal weightKg, String habits, String restrictions, String notes, String birthday) {}
    @PostMapping({"/api/v1/owner/pets", "/api/v1/staff/pets"})
    public ResponseEntity<?> create(Authentication auth, jakarta.servlet.http.HttpServletRequest request,
            @RequestHeader(value="Idempotency-Key", required=false) String key, @RequestBody Input in) throws Exception {
        boolean staff=request.getRequestURI().contains("/staff/");
        if (!OwnerPets.validDate(in.birthday()) || key==null || !key.matches("[A-Za-z0-9._-]{1,128}") || in.name()==null || in.name().isBlank() || in.name().length()>64 || in.species()==null || in.species().isBlank() || in.species().length()>32 || (in.breed()!=null && in.breed().length()>64) || tooLong(in.habits()) || tooLong(in.restrictions()) || tooLong(in.notes()) || (in.weightKg()!=null && (in.weightKg().signum()<=0 || in.weightKg().compareTo(new BigDecimal("9999.99"))>0 || in.weightKg().scale()>2)) || (!staff && in.ownerId()!=null)) return ResponseEntity.unprocessableEntity().build();
        Long owner;
        if (staff) {
            try { owner=Long.valueOf(in.ownerId()); } catch (NumberFormatException e) { return ResponseEntity.unprocessableEntity().build(); }
        } else owner=jdbc.query("select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username=? and o.active=true and a.enabled=true and a.account_type='OWNER'", rs -> rs.next()?rs.getLong(1):null, auth.getName());
        if (owner==null || jdbc.queryForObject("select count(*) from pn_owner o join pn_account a on a.id=o.account_id where o.id=? and o.active=true and a.enabled=true and a.account_type='OWNER'", Integer.class, owner)==0) return ResponseEntity.notFound().build();
        long account=jdbc.queryForObject("select id from pn_account where username=?", Long.class, auth.getName());
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(in).getBytes(StandardCharsets.UTF_8)));
        try {
            Long id=tx.execute(status -> {
                var keys=new GeneratedKeyHolder();
                jdbc.update(c -> { var s=c.prepareStatement("insert into pn_pet (owner_id,name,species,breed,weight_kg,birthday,habits,restrictions,notes,created_by,updated_by) values (?,?,?,?,?,?,?,?,?,?,?)", new String[]{"id"}); s.setLong(1,owner); s.setString(2,in.name().strip()); s.setString(3,in.species().strip()); s.setString(4,in.breed()); s.setBigDecimal(5,in.weightKg()); s.setString(6,in.birthday()); s.setString(7,in.habits()); s.setString(8,in.restrictions()); s.setString(9,in.notes()); s.setLong(10,account); s.setLong(11,account); return s; }, keys);
                long pet=keys.getKey().longValue();
                jdbc.update("insert into pn_pet_creation (account_id,request_key,request_hash,pet_id) values (?,?,?,?)",account,key,hash,pet);
                return pet;
            });
            return ResponseEntity.status(201).body(Map.of("id",id.toString(),"version",0));
        } catch (DuplicateKeyException e) {
            var rows=jdbc.queryForList("select request_hash,pet_id from pn_pet_creation where account_id=? and request_key=?",account,key);
            if (rows.isEmpty()) throw e;
            var row=rows.get(0);
            if (!hash.equals(row.get("request_hash"))) return ResponseEntity.status(409).body(Map.of("code","IDEMPOTENCY_MISMATCH"));
            return ResponseEntity.status(201).body(Map.of("id",row.get("pet_id").toString(),"version",0));
        }
    }
    private boolean tooLong(String s) { return s!=null && s.length()>500; }
}

