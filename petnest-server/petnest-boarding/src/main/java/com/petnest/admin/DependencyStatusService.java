package com.petnest.admin;

import java.sql.Connection;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.stereotype.Service;

@Service
public class DependencyStatusService {
    private final DataSource dataSource;
    private final RedisConnectionFactory redis;
    public DependencyStatusService(DataSource dataSource, RedisConnectionFactory redis) {
        this.dataSource = dataSource; this.redis = redis;
    }
    public Map<String, String> status() {
        return Map.of("database", databaseStatus(), "redis", redisStatus());
    }
    private String databaseStatus() {
        try (Connection connection = dataSource.getConnection()) {
            return connection.isValid(2) ? "UP" : "DOWN";
        } catch (Exception e) { return "DOWN"; }
    }
    private String redisStatus() {
        try (RedisConnection connection = redis.getConnection()) {
            return "PONG".equalsIgnoreCase(connection.ping()) ? "UP" : "DOWN";
        } catch (Exception e) { return "DOWN"; }
    }
}
