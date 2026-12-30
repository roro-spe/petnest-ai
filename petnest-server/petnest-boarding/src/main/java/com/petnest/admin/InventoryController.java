package com.petnest.admin;

import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/staff/inventory")
public class InventoryController {
    private final JdbcTemplate jdbc;
    private final IotDeviceService devices;
    public InventoryController(JdbcTemplate jdbc, IotDeviceService devices) {
        this.jdbc=jdbc;
        this.devices=devices;
    }
    private static final Map<String,String> TABLES=Map.of("room-types","pn_room_type","rooms","pn_room","slots","pn_slot","services","pn_service_item");
    public record Input(String code,String name,Boolean active,Long roomTypeId,Long roomId,Boolean enabled,Long version,String description,List<String> species) {}
    @GetMapping("/{kind}")
    public ResponseEntity<?> list(@PathVariable String kind) {
        String table=TABLES.get(kind); if(table==null) return ResponseEntity.notFound().build();
        var rows=jdbc.queryForList("select * from "+table+" order by id");
        var environment = kind.equals("slots")
                ? devices.slotEnvironments(rows.stream().map(r -> ((Number) r.get("id")).longValue()).toList()) : Map.of();
        var out=new ArrayList<Map<String,Object>>();
        for(var r:rows) {
            var m=new LinkedHashMap<String,Object>(); m.put("id",r.get("id").toString()); m.put("code",r.get("code"));
            if(!kind.equals("slots")) {m.put("name",r.get("name")); m.put("active",r.get("active"));}
            if(kind.equals("room-types")) m.put("species",jdbc.queryForList("select species from pn_room_type_species where room_type_id=? order by species",String.class,r.get("id")));
            if(kind.equals("rooms")) m.put("roomTypeId",r.get("room_type_id").toString());
            if(kind.equals("slots")) {
                m.put("roomId",r.get("room_id").toString());m.put("enabled",r.get("enabled"));m.put("version",r.get("version"));m.put("liveState",r.get("live_state"));
                m.put("environment", environment.get(((Number) r.get("id")).longValue()));
            }
            if(kind.equals("services")) m.put("description",r.get("description")); out.add(m);
        }
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(out);
    }
    @PostMapping("/{kind}") @Transactional
    public ResponseEntity<?> create(@PathVariable String kind,@RequestBody Input in) { return save(kind,null,in); }
    @PatchMapping("/{kind}/{id}") @Transactional
    public ResponseEntity<?> update(@PathVariable String kind,@PathVariable long id,@RequestBody Input in) { return save(kind,id,in); }
    private boolean valid(Input x,String kind,Long id) {
        if(x.code()==null || x.code().isBlank() || x.code().length()>32) return false;
        if(!kind.equals("slots") && (x.name()==null || x.name().isBlank() || x.name().length()>64 || x.active()==null)) return false;
        if(kind.equals("room-types") && (x.species()==null || x.species().isEmpty() || x.species().size()>30 || x.species().stream().anyMatch(s->s==null || s.isBlank() || s.length()>32) || new HashSet<>(x.species()).size()!=x.species().size())) return false;
        if(kind.equals("rooms") && (x.roomTypeId()==null || x.roomTypeId()<1)) return false;
        if(kind.equals("slots") && (x.roomId()==null || x.roomId()<1 || x.enabled()==null || (id!=null && (x.version()==null || x.version()<0)))) return false;
        return !kind.equals("services") || x.description()==null || x.description().length()<=500;
    }
    private ResponseEntity<?> save(String kind,Long id,Input x) {
        boolean creating=id==null;
        String table=TABLES.get(kind); if(table==null) return ResponseEntity.notFound().build();
        if(!valid(x,kind,id)) return ResponseEntity.unprocessableEntity().build();
        jdbc.queryForObject("select id from pn_inventory_mutex where id=1 for update",Integer.class);
        try {
            String cols; Object[] values;
            switch(kind) {
                case "room-types" -> {cols="code,name,active"; values=new Object[]{x.code().strip(),x.name().strip(),x.active()};}
                case "rooms" -> {cols="code,name,active,room_type_id"; values=new Object[]{x.code().strip(),x.name().strip(),x.active(),x.roomTypeId()};}
                case "slots" -> {cols="code,enabled,room_id"; values=new Object[]{x.code().strip(),x.enabled(),x.roomId()};}
                default -> {cols="code,name,active,description"; values=new Object[]{x.code().strip(),x.name().strip(),x.active(),x.description()};}
            }
            if(id==null) {
                var key=new GeneratedKeyHolder(); String marks=String.join(",",Collections.nCopies(values.length,"?"));
                jdbc.update(c->{var s=c.prepareStatement("insert into "+table+" ("+cols+") values ("+marks+")",new String[]{"id"}); for(int i=0;i<values.length;i++) s.setObject(i+1,values[i]); return s;},key);
                id=key.getKey().longValue();
            } else {
                var today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                if(kind.equals("room-types")) {
                    var existing=jdbc.queryForList("select active from pn_room_type where id=?",id);
                    if(existing.isEmpty()) return ResponseEntity.notFound().build();
                    var species=new HashSet<>(jdbc.queryForList("select species from pn_room_type_species where room_type_id=?",String.class,id));
                    var requested=new HashSet<String>(); for(String s:x.species()) requested.add(s.strip());
                    if((!x.active() || !species.equals(requested)) && !jdbc.queryForList("select n.order_id from pn_occupancy_night n join pn_slot s on s.id=n.slot_id join pn_room r on r.id=s.room_id where r.room_type_id=? and n.night>=?",id,today).isEmpty())
                        return ResponseEntity.status(409).body(Map.of("code","FUTURE_BOOKINGS"));
                }
                if(kind.equals("rooms")) {
                    var existing=jdbc.queryForList("select room_type_id from pn_room where id=?",id);
                    if(existing.isEmpty()) return ResponseEntity.notFound().build();
                    boolean changingType=((Number)existing.get(0).get("room_type_id")).longValue()!=x.roomTypeId();
                    if((!x.active() || changingType) && !jdbc.queryForList("select n.order_id from pn_occupancy_night n join pn_slot s on s.id=n.slot_id where s.room_id=? and n.night>=?",id,today).isEmpty())
                        return ResponseEntity.status(409).body(Map.of("code","FUTURE_BOOKINGS"));
                }
                if(kind.equals("slots")) {
                    var existing=jdbc.queryForList("select room_id from pn_slot where id=? for update",id);
                    if(existing.isEmpty()) return ResponseEntity.notFound().build();
                    boolean changingRoom=((Number)existing.get(0).get("room_id")).longValue()!=x.roomId();
                    if((Boolean.FALSE.equals(x.enabled()) || changingRoom) && !jdbc.queryForList("select order_id from pn_occupancy_night where slot_id=? and night>=? for update",id,today).isEmpty())
                        return ResponseEntity.status(409).body(Map.of("code","FUTURE_BOOKINGS"));
                }
                String assignments=String.join(",",Arrays.stream(cols.split(",")).map(c->c+"=?").toList());
                var args=new ArrayList<>(Arrays.asList(values)); args.add(id);
                String sql="update "+table+" set "+assignments+(kind.equals("slots")?",version=version+1":"")+" where id=?";
                if(kind.equals("slots")) {sql+=" and version=? and live_state='READY'";args.add(x.version());}
                if(jdbc.update(sql,args.toArray())==0) {
                    int exists=jdbc.queryForObject("select count(*) from "+table+" where id=?",Integer.class,id);
                    return exists==0?ResponseEntity.notFound().build():ResponseEntity.status(409).body(Map.of("code","VERSION_CONFLICT"));
                }
            }
            if(kind.equals("room-types")) { jdbc.update("delete from pn_room_type_species where room_type_id=?",id); for(String s:x.species()) jdbc.update("insert into pn_room_type_species (room_type_id,species) values (?,?)",id,s.strip()); }
            return ResponseEntity.status(creating?201:200).body(Map.of("id",id.toString()));
        } catch(DataIntegrityViolationException ex) { throw ex; }
    }
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<?> constraint() { return ResponseEntity.status(409).body(Map.of("code","INVENTORY_CONFLICT")); }
}
