package com.petnest.admin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:petnest_demo;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@ActiveProfiles("demo")
class DemoSeedTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired DemoSeed seed;
    @Test void restartDoesNotDuplicateAccounts() throws Exception {
        seed.run(new DefaultApplicationArguments(new String[0]));
        assertEquals(7, jdbc.queryForObject("select count(*) from pn_account", Integer.class));
        assertEquals(4, jdbc.queryForObject("select count(*) from pn_account_role", Integer.class));
        assertEquals(5, jdbc.queryForObject("select count(*) from pn_owner", Integer.class));
        assertEquals(5, jdbc.queryForObject("select count(*) from pn_owner where auth_source='LOCAL'", Integer.class));
        assertEquals(1, jdbc.queryForObject("""
                select count(*) from pn_account_role ar
                join pn_role r on r.id = ar.role_id
                where r.code = 'owner-lookup'
                """, Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from pn_account where username in ('admin','admin2') and account_type='STAFF'", Integer.class));
        assertEquals(5, jdbc.queryForObject("select count(*) from pn_account where username in ('user','user2','user3','user4','user5') and account_type='OWNER'", Integer.class));
        // 开箱演示所需的房位、模拟设备与规则；重复运行不得重复插入。
        assertEquals(2, jdbc.queryForObject("select count(*) from pn_slot where code in ('A01','B01')", Integer.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from pn_room_type where code='STANDARD'", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from pn_room where code in ('R1','R2')", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from pn_device where external_id in ('room-a','room-b')", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from pn_device", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from pn_device_binding", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from pn_alert_rule where code in ('temperature-high','humidity-high')", Integer.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from pn_permission where code='staff:iot:manage'", Integer.class));
        // 演示宠物：user 两只、user2 一只；重复执行种子不得重复插入。
        assertEquals(3, jdbc.queryForObject("select count(*) from pn_pet", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from pn_pet where owner_id=(select o.id from pn_owner o join pn_account a on a.id=o.account_id where a.username='user')", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from pn_role where code like '%demo%'", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from pn_device where lower(external_id) like '%demo%'", Integer.class));
    }
}
