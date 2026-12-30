package com.petnest.admin;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("demo & !prod")
public class DemoSeed implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final PasswordEncoder encoder;
    public DemoSeed(JdbcTemplate jdbc, DataSource dataSource, PasswordEncoder encoder) {
        this.jdbc = jdbc; this.dataSource = dataSource; this.encoder = encoder;
    }
    @Override @Transactional
    public void run(ApplicationArguments args) throws SQLException {
        // 演示种子只允许写入专用库，避免误向其他业务库注入测试身份。
        try (Connection connection = dataSource.getConnection()) {
            String catalog = connection.getCatalog();
            if (catalog == null || !"petnest_demo".equals(catalog.toLowerCase(Locale.ROOT))) {
                throw new IllegalStateException("Demo seed requires a dedicated database named petnest_demo");
            }
        }
        createAccount("admin", "店员", "STAFF", "admin123");
        createAccount("admin2", "店员二", "STAFF", "admin123");
        createAccount("user", "主人", "OWNER", "user123");
        createAccount("user2", "主人二", "OWNER", "user123");
        createAccount("user3", "林晓雨", "OWNER", "user123");
        createAccount("user4", "陈嘉豪", "OWNER", "user123");
        createAccount("user5", "周雅雯", "OWNER", "user123");
        for (String owner : new String[]{"user", "user2", "user3", "user4", "user5"}) createOwnerProfile(owner);
        seedDemoPets();
        grantDemoOwnerLookup();
        grantPetManagement();
        grantInventoryManagement();
        grantOrderManagement();
        for(String permission:new String[]{"staff:care:manage","staff:report:publish","staff:ai:assess","staff:knowledge:manage","staff:iot:manage"}) {
            if(count("select count(*) from pn_permission where code=?",permission)==0)jdbc.update("insert into pn_permission(code,name) values(?,?)",permission,permission);
            jdbc.update("insert into pn_role_permission(role_id,permission_id) select r.id,p.id from pn_role r,pn_permission p where r.code='owner-lookup' and p.code=? and not exists(select 1 from pn_role_permission rp where rp.role_id=r.id and rp.permission_id=p.id)",permission);
        }
        if (count("select count(*) from pn_role where code=?", "store-staff") == 0)
            jdbc.update("insert into pn_role (code,name) values (?,?)", "store-staff", "店员");
        if (count("select count(*) from pn_permission where code=?", "staff:dashboard:view") == 0)
            jdbc.update("insert into pn_permission (code,name) values (?,?)", "staff:dashboard:view", "查看工作台");
        if (count("select count(*) from pn_role_permission rp join pn_role r on r.id=rp.role_id join pn_permission p on p.id=rp.permission_id where r.code=? and p.code=?", "store-staff", "staff:dashboard:view") == 0)
            jdbc.update("insert into pn_role_permission (role_id,permission_id) select r.id,p.id from pn_role r,pn_permission p where r.code=? and p.code=?", "store-staff", "staff:dashboard:view");
        for (String username : new String[]{"admin", "admin2"}) {
            if (count("select count(*) from pn_account_role ar join pn_account a on a.id=ar.account_id join pn_role r on r.id=ar.role_id where a.username=? and r.code=?", username, "store-staff") == 0)
                jdbc.update("insert into pn_account_role (account_id,role_id) select a.id,r.id from pn_account a,pn_role r where a.username=? and r.code=?", username, "store-staff");
        }
        jdbc.update("""
            INSERT INTO pn_account_role(account_id,role_id)
            SELECT a.id,r.id FROM pn_account a,pn_role r
            WHERE a.username='admin' AND a.account_type='STAFF' AND r.code='system-admin'
            AND NOT EXISTS(SELECT 1 FROM pn_account_role ar WHERE ar.account_id=a.id AND ar.role_id=r.id)
            """);
        seedDemoInventory();
        seedDemoIot();
    }

    /** 预置演示宠物：主人端可直接选择宠物/查看档案，店端可查看与代建。重复启动不重复插入。 */
    private void seedDemoPets() {
        ensurePet("user", "旺财", "DOG", "金毛寻回犬", new java.math.BigDecimal("24.50"), "2022-04-18",
                "每日两次遛弯，喜欢捡球", "对鸡肉轻微过敏，避免含鸡胸肉的零食", "性格亲人，不排斥梳毛");
        ensurePet("user", "咪咪", "CAT", "英国短毛猫", new java.math.BigDecimal("4.80"), "2021-09-02",
                "喜欢逗猫棒，午后爱晒太阳", "肠胃敏感，换粮需循序渐进", "初到陌生环境会紧张，建议安静房间适应");
        ensurePet("user2", "豆豆", "DOG", "柯基", new java.math.BigDecimal("11.20"), "2023-01-15",
                "活泼爱玩球，出门需牵引", "关节需注意，避免频繁上下楼梯", "不挑食，见到其他狗狗容易兴奋");
    }

    private void ensurePet(String username, String name, String species, String breed, java.math.BigDecimal weightKg,
                           String birthday, String habits, String restrictions, String notes) {
        Long owner = idOf("select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username=?", username);
        Long actor = idOf("select id from pn_account where username=?", username);
        if (owner == null || actor == null) return;
        if (count("select count(*) from pn_pet where owner_id=? and name=? and active=true", owner, name) > 0) return;
        jdbc.update("""
                INSERT INTO pn_pet(owner_id,name,species,breed,weight_kg,birthday,habits,restrictions,notes,active,version,created_by,updated_by)
                VALUES(?,?,?,?,?,?,?,?,?,true,0,?,?)
                """, owner, name, species, breed, weightKg, java.sql.Date.valueOf(birthday), habits, restrictions, notes, actor, actor);
    }

    /** 演示门店预置 A01/B01 房位，开箱即可走通预订与设备绑定。 */
    private void seedDemoInventory() {
        Long type = idOf("select id from pn_room_type where code='STANDARD'");
        if (type == null) {
            jdbc.update("insert into pn_room_type(code,name,active,base_price_cents) values('STANDARD','标准寄养间',true,12800)");
            type = idOf("select id from pn_room_type where code='STANDARD'");
        } else {
            jdbc.update("update pn_room_type set base_price_cents=12800 where id=? and base_price_cents is null", type);
        }
        for (String species : new String[]{"DOG", "CAT"}) {
            jdbc.update("insert into pn_room_type_species(room_type_id,species) select ?,? where not exists (select 1 from pn_room_type_species where room_type_id=? and species=?)", type, species, type, species);
        }
        long roomA = ensureRoom("R1", "A 区", type);
        long roomB = ensureRoom("R2", "B 区", type);
        ensureSlot("A01", roomA);
        ensureSlot("B01", roomB);
    }

    /** 预置演示模拟设备与阈值规则；真实设备、绑定与规则可由后台继续维护。 */
    private void seedDemoIot() {
        Long staff = idOf("select id from pn_account where username='admin'");
        Long slotA = idOf("select id from pn_slot where code='A01'");
        Long slotB = idOf("select id from pn_slot where code='B01'");
        if (staff == null || slotA == null || slotB == null) return;
        long deviceA = ensureDevice("room-a", "A01 环境监测", "SIMULATED", staff);
        long deviceB = ensureDevice("room-b", "B01 环境监测", "SIMULATED", staff);
        ensureSimState(deviceA, staff);
        ensureSimState(deviceB, staff);
        ensureInitialBinding(deviceA, slotA, staff);
        ensureInitialBinding(deviceB, slotB, staff);
        ensureRule("temperature-high", "温度持续偏高", "temperature", "28.00", 2, 5, staff);
        ensureRule("humidity-high", "湿度持续偏高", "humidity", "80.00", 2, 5, staff);
    }

    private Long idOf(String sql, Object... args) {
        var rows = jdbc.queryForList(sql, Long.class, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private long ensureRoom(String code, String name, long type) {
        Long id = idOf("select id from pn_room where code=?", code);
        if (id == null) {
            jdbc.update("insert into pn_room(code,name,active,room_type_id) values(?,?,true,?)", code, name, type);
            id = idOf("select id from pn_room where code=?", code);
        }
        return id;
    }

    private void ensureSlot(String code, long room) {
        if (idOf("select id from pn_slot where code=?", code) == null)
            jdbc.update("insert into pn_slot(code,enabled,room_id) values(?,true,?)", code, room);
    }

    private long ensureDevice(String externalId, String name, String source, long staff) {
        Long id = idOf("select id from pn_device where source=? and external_id=?", source, externalId);
        if (id == null) {
            jdbc.update("insert into pn_device(external_id,name,source,enabled,created_by) values(?,?,?,true,?)", externalId, name, source, staff);
            id = idOf("select id from pn_device where source=? and external_id=?", source, externalId);
        }
        return id;
    }

    private void ensureSimState(long device, long staff) {
        if (idOf("select device_id from pn_device_sim_state where device_id=?", device) == null)
            jdbc.update("insert into pn_device_sim_state(device_id,scenario,updated_by) values(?,'normal',?)", device, staff);
    }

    private void ensureInitialBinding(long device, long slot, long staff) {
        if (jdbc.queryForObject("select count(*) from pn_device_binding where device_id=?", Integer.class, device) > 0) return;
        jdbc.update("insert into pn_device_binding(device_id,target_type,target_id,valid_from,note,created_by) values(?,'SLOT',?,?,'初始绑定',?)",
                device, slot, Timestamp.from(Instant.parse("2020-01-01T00:00:00Z")), staff);
    }

    private void ensureRule(String code, String name, String metric, String threshold, int consecutive, int cooldown, long staff) {
        if (idOf("select id from pn_alert_rule where code=?", code) == null)
            jdbc.update("insert into pn_alert_rule(code,name,metric,threshold,consecutive_count,cooldown_seconds,enabled,created_by) values(?,?,?,?,?,?,true,?)",
                    code, name, metric, new java.math.BigDecimal(threshold), consecutive, cooldown, staff);
    }
    private void createOwnerProfile(String username) {
        jdbc.update("""
                INSERT INTO pn_owner (account_id, auth_source, external_subject)
                SELECT a.id, 'LOCAL', a.username FROM pn_account a
                WHERE a.username = ? AND a.account_type = 'OWNER'
                  AND NOT EXISTS (SELECT 1 FROM pn_owner o WHERE o.account_id = a.id)
                """, username);
    }

    private void grantInventoryManagement() {
        String permission = "staff:inventory:manage";
        if (count("select count(*) from pn_permission where code=?", permission) == 0)
            jdbc.update("insert into pn_permission (code,name) values (?,?)", permission, "管理库存");
        jdbc.update("""
            INSERT INTO pn_role_permission (role_id,permission_id)
            SELECT r.id,p.id FROM pn_role r,pn_permission p WHERE r.code='owner-lookup' AND p.code=?
            AND NOT EXISTS (SELECT 1 FROM pn_role_permission rp WHERE rp.role_id=r.id AND rp.permission_id=p.id)
            """, permission);
    }
    private void grantOrderManagement() {
        String permission = "staff:order:manage";
        if (count("select count(*) from pn_permission where code=?", permission) == 0)
            jdbc.update("insert into pn_permission (code,name) values (?,?)", permission, "管理预订");
        jdbc.update("""
            INSERT INTO pn_role_permission (role_id,permission_id)
            SELECT r.id,p.id FROM pn_role r,pn_permission p WHERE r.code='owner-lookup' AND p.code=?
            AND NOT EXISTS (SELECT 1 FROM pn_role_permission rp WHERE rp.role_id=r.id AND rp.permission_id=p.id)
            """, permission);
    }
    private void grantPetManagement() {
        String permission = "staff:pet:manage";
        if (count("select count(*) from pn_permission where code=?", permission) == 0)
            jdbc.update("insert into pn_permission (code,name) values (?,?)", permission, "管理宠物档案");
        jdbc.update("""
            INSERT INTO pn_role_permission (role_id,permission_id)
            SELECT r.id,p.id FROM pn_role r,pn_permission p WHERE r.code='owner-lookup' AND p.code=?
            AND NOT EXISTS (SELECT 1 FROM pn_role_permission rp WHERE rp.role_id=r.id AND rp.permission_id=p.id)
            """, permission);
    }

    private void grantDemoOwnerLookup() {
        String role = "owner-lookup";
        String permission = "staff:owner:lookup";
        if (count("select count(*) from pn_role where code=?", role) == 0) {
            jdbc.update("insert into pn_role (code,name) values (?,?)", role, "主人查询");
        }
        if (count("select count(*) from pn_permission where code=?", permission) == 0) {
            jdbc.update("insert into pn_permission (code,name) values (?,?)", permission, "查询主人");
        }
        jdbc.update("""
                INSERT INTO pn_role_permission (role_id, permission_id)
                SELECT r.id, p.id FROM pn_role r, pn_permission p
                WHERE r.code = ? AND p.code = ?
                  AND NOT EXISTS (SELECT 1 FROM pn_role_permission rp WHERE rp.role_id = r.id AND rp.permission_id = p.id)
                """, role, permission);
        jdbc.update("""
                INSERT INTO pn_account_role (account_id, role_id)
                SELECT a.id, r.id FROM pn_account a, pn_role r
                WHERE a.username = 'admin' AND a.account_type = 'STAFF' AND r.code = ?
                  AND NOT EXISTS (SELECT 1 FROM pn_account_role ar WHERE ar.account_id = a.id AND ar.role_id = r.id)
                """, role);
    }

    private int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }
    private void createAccount(String username, String displayName, String type, String password) {
        if (count("select count(*) from pn_account where username=?", username) == 0)
            jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values (?,?,?,?)", username, encoder.encode(password), displayName, type);
    }
}
