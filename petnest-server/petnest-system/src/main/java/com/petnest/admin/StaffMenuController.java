package com.petnest.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StaffMenuController {
    private final org.springframework.jdbc.core.JdbcTemplate db;
    public StaffMenuController(org.springframework.jdbc.core.JdbcTemplate db){ this.db=db; }
    private record Section(String name, String path, String title, String icon, String permission, String key) {}

    private static final List<Section> SECTIONS = List.of(
            new Section("PetNestDashboard", "dashboard", "工作台", "dashboard", "staff:dashboard:view", "workspace"),
            new Section("PetNestBookings", "bookings", "预订与房态", "date", "staff:order:manage", "booking"),
            new Section("PetNestOwners", "owners", "主人与宠物", "user", "staff:owner:lookup", "owners"),
            new Section("PetNestHealth", "health", "健康档案", "clipboard", "staff:pet:manage", "health"),
            new Section("PetNestInventory", "inventory", "房间与房位", "build", "staff:inventory:manage", "inventory"),
            new Section("PetNestCare", "care", "照护与日报", "documentation", "staff:care:manage", "care"),
            new Section("PetNestIncidents", "incidents", "异常照护", "bug", "staff:care:manage", "incidents"),
            new Section("PetNestAi", "ai", "评估与知识库", "chat-dot-round", "staff:ai:assess", "ai"),
            new Section("PetNestDevices", "devices", "设备与告警", "monitor", "staff:iot:manage", "devices"),
            new Section("SystemUsers","users","用户管理","user","staff:system:manage","users"),
            new Section("SystemRoles","roles","角色管理","peoples","staff:system:manage","roles"),
            new Section("SystemMenus","menus","菜单管理","tree-table","staff:system:manage","menus"));

    @GetMapping("/api/v1/staff/menu")
    public List<Map<String, Object>> menu(Authentication authentication) {
        return sections(authentication).stream().map(section -> Map.<String, Object>of(
                "code", section.path().equals("dashboard") ? "dashboard" : section.key(),
                "title", section.title())).toList();
    }

    private List<Section> sections(Authentication authentication) {
        Set<String> permissions = authentication.getAuthorities().stream()
                .map(authority -> authority.getAuthority())
                .collect(Collectors.toSet());
        List<Section> sections = new ArrayList<>();
        for (var row : db.queryForList("select section_key,title from pn_menu where visible=true order by sort_no,section_key")) {
            Section section = SECTIONS.stream().filter(it -> it.key().equals(row.get("section_key"))).findFirst().orElseThrow();
            boolean permitted = permissions.contains(section.permission());
            if (section.key().equals("ai")) {
                permitted |= permissions.contains("staff:knowledge:manage");
            }
            if (permitted) {
                sections.add(new Section(section.name(),section.path(),row.get("title").toString(),section.icon(),section.permission(),section.key()));
            }
        }

        return sections;
    }

    @GetMapping("/api/v1/staff/routers")
    public List<Map<String, Object>> routers(Authentication authentication) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("name", "PetNestOperations");
        root.put("path", "/petnest");
        root.put("component", "Layout");
        root.put("redirect", "/petnest/dashboard");
        root.put("alwaysShow", true);
        root.put("meta", Map.of("title", "门店运营", "icon", "guide", "noCache", true));
        root.put("children", sections(authentication).stream().map(this::route).toList());
        return List.of(root);
    }

    private Map<String, Object> route(Section section) {
        Map<String, Object> route = new LinkedHashMap<>();
        route.put("name", section.name());
        route.put("path", section.path());
        route.put("component", "petnest/module");
        route.put("meta", Map.of(
                "title", section.title(),
                "icon", section.icon(),
                "noCache", true,
                "petnestSection", section.key()));
        return route;
    }
}
