package com.petnest.admin;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@RestController
@RequestMapping("/api/v1/staff/admin")
public class SystemAdminController {
    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final SessionTokens sessions;
    public SystemAdminController(JdbcTemplate db, PasswordEncoder passwords, SessionTokens sessions) {
        this.sessions=sessions;
        this.db=db;
        this.passwords=passwords;
    }

    @GetMapping
    public Map<String,Object> data() {
        return Map.of(
            "users",db.queryForList("select id,username,display_name,enabled from pn_account where account_type='STAFF' order by id"),
            "roles",db.queryForList("select id,code,name from pn_role order by id"),
            "permissions",db.queryForList("select id,code,name from pn_permission order by id"),
            "members",db.queryForList("select account_id,role_id from pn_account_role"),
            "grants",db.queryForList("select role_id,permission_id from pn_role_permission"),
            "menus",db.queryForList("select * from pn_menu order by sort_no,section_key"));
    }

    private void check(boolean ok) {
        if(!ok) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY);
    }
    private boolean valid(String value) {return value!=null && !value.isBlank() && value.length()<=64;}
    private boolean key(String value) {return value!=null && value.matches("[a-zA-Z0-9_-]{2,64}");}
    private long id(String sql,Object value){return db.queryForObject(sql,Long.class,value);}
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    void conflict(){}

    record User(Long id,String username,String name,String password,boolean enabled,Set<Long> roles){}
    @PostMapping("/users") @Transactional
    public void user(@RequestBody User u){
        check(key(u.username()) && valid(u.name()) && u.roles()!=null && !u.roles().isEmpty());
        boolean reset=u.password()!=null && !u.password().isEmpty();
        check(u.id()!=null || reset);
        if(reset) check(u.password().length()>=8 && u.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=72);
        long uid;
        if(u.id()==null){
            db.update("insert into pn_account(username,display_name,password_hash,enabled,account_type) values(?,?,?,?,'STAFF')",
                u.username(),u.name(),passwords.encode(u.password()),u.enabled());
            uid=id("select id from pn_account where username=?",u.username());
        }else{
            uid=u.id();
            check(db.update("update pn_account set display_name=?,enabled=? where id=? and username=? and account_type='STAFF' and username<>'admin'",
                u.name(),u.enabled(),uid,u.username())==1);
            if(reset || !u.enabled()) sessions.revokeAll(db.queryForObject("select username from pn_account where id=?",String.class,uid));
            if(reset) db.update("update pn_account set password_hash=? where id=?",passwords.encode(u.password()),uid);
            db.update("delete from pn_account_role where account_id=?",uid);
        }
        for(long role:u.roles()) db.update("insert into pn_account_role(account_id,role_id) values(?,?)",uid,role);
        check(id("select count(*) from pn_account_role ar join pn_role_permission rp on ar.role_id=rp.role_id join pn_permission p on p.id=rp.permission_id where ar.account_id=? and p.code='staff:dashboard:view'",uid)>0);
    }

    record Role(Long id,String code,String name,Set<Long> permissions){}
    @PostMapping("/roles") @Transactional
    public void role(@RequestBody Role r){
        check(key(r.code()) && valid(r.name()) && r.permissions()!=null);
        if(r.id()==null) db.update("insert into pn_role(code,name) values(?,?)",r.code(),r.name());
        else check(db.update("update pn_role set name=? where id=? and code=? and code not in ('system-admin','store-staff','owner-lookup')",r.name(),r.id(),r.code())==1);
        long rid=id("select id from pn_role where code=?",r.code());
        db.update("delete from pn_role_permission where role_id=?",rid);
        var ids=new HashSet<>(r.permissions());
        ids.add(id("select id from pn_permission where code=?","staff:dashboard:view"));
        for(long pid:ids) db.update("insert into pn_role_permission(role_id,permission_id) values(?,?)",rid,pid);
    }

    @DeleteMapping("/roles/{id}") @Transactional
    public void deleteRole(@PathVariable long id){
        check(id("select count(*) from pn_account_role where role_id=?",id)==0);
        db.update("delete from pn_role_permission where role_id=?",id);
        check(db.update("delete from pn_role where id=? and code not in ('system-admin','store-staff','owner-lookup')",id)==1);
    }

    record Menu(String key,String title,int sort,boolean visible){}
    @PostMapping("/menus")
    public void menu(@RequestBody Menu m){
        check(valid(m.title()) && m.sort()>0 && m.sort()<=9999);
        check(db.update("update pn_menu set title=?,sort_no=?,visible=? where section_key=? and section_key<>'workspace' and (section_key<>'menus' or ?=true)",
            m.title(),m.sort(),m.visible(),m.key(),m.visible())==1);
    }
}
