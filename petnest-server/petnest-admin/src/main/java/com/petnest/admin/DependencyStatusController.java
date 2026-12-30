package com.petnest.admin;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DependencyStatusController {
    private final DependencyStatusService status;
    public DependencyStatusController(DependencyStatusService status) { this.status = status; }
    @GetMapping("/api/v1/staff/system/dependencies")
    public Map<String, String> dependencies() { return status.status(); }
}
