package com.petnest.admin;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
class IdentityMigrationTest {
    @Autowired JdbcTemplate jdbc;
    @Test void enforcesUniqueUsernames() {
        jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values (?,?,?,?)", "fixture-owner", "test-hash", "测试主人", "OWNER");
        assertThrows(DuplicateKeyException.class, () -> jdbc.update("insert into pn_account (username,password_hash,display_name,account_type) values (?,?,?,?)", "fixture-owner", "test-hash", "测试主人", "OWNER"));
    }
}
