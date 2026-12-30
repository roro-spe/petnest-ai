package com.petnest.admin;

import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DependencyStatusServiceTest {
    @Test void reportsUnavailableDependenciesWithoutThrowing() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        RedisConnectionFactory redis = mock(RedisConnectionFactory.class);
        when(dataSource.getConnection()).thenThrow(new java.sql.SQLException("private detail"));
        when(redis.getConnection()).thenThrow(new IllegalStateException("private detail"));
        var result = new DependencyStatusService(dataSource, redis).status();
        assertEquals("DOWN", result.get("database"));
        assertEquals("DOWN", result.get("redis"));
    }
}
