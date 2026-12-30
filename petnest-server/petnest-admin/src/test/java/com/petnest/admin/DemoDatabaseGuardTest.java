package com.petnest.admin;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class DemoDatabaseGuardTest {
    @Test void refusesOtherDatabaseBeforeMigration() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:not_demo", "sa", "");
        var flyway = mock(Flyway.class);
        var strategy = new DemoDatabaseGuard().demoMigrationStrategy(source);
        assertThrows(IllegalStateException.class, () -> strategy.migrate(flyway));
        verifyNoInteractions(flyway);
    }
}
