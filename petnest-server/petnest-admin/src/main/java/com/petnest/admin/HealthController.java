package com.petnest.admin;

import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final Environment environment;
    public HealthController(Environment environment) { this.environment = environment; }
    @GetMapping("/api/v1/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "service", "petnest", "profiles", environment.getActiveProfiles(), "demo", environment.acceptsProfiles(Profiles.of("demo & !prod")));
    }
}

