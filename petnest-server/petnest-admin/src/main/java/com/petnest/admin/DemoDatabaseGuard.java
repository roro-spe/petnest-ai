package com.petnest.admin;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("demo & !prod")
public class DemoDatabaseGuard {
    @Bean FlywayMigrationStrategy demoMigrationStrategy(DataSource source) {
        return flyway -> {
            // 检查先于 Flyway 迁移，避免演示配置迁移到名称不符的数据库。
            try (Connection connection = source.getConnection()) {
                String name = connection.getCatalog();
                if (name == null || !"petnest_demo".equals(name.toLowerCase(Locale.ROOT))) {
                    throw new IllegalStateException("Demo requires a dedicated database named petnest_demo");
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Cannot verify demo database", e);
            }
            flyway.migrate();
        };
    }
}

