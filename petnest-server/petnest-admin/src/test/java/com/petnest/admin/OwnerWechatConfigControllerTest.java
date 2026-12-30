package com.petnest.admin;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;

class OwnerWechatConfigControllerTest {
    @SuppressWarnings("unchecked")
    private Map<String, Object> body(MockEnvironment env) {
        return (Map<String, Object>) new OwnerWechatConfigController(env).subscribeConfig().getBody();
    }

    @Test void disabledOrUnconfiguredReturnsEmptyTemplateIds() {
        var defaults = body(new MockEnvironment().withProperty("petnest.notification.weixin.app-secret", "top-secret"));
        assertEquals(false, defaults.get("enabled"));
        assertEquals(List.of(), defaults.get("templateIds"));
        assertEquals(Set.of("enabled", "templateIds"), defaults.keySet());
        assertFalse(defaults.toString().contains("top-secret"));

        var enabledWithoutTemplate = body(new MockEnvironment()
                .withProperty("petnest.notification.weixin.enabled", "true")
                .withProperty("petnest.notification.weixin.template-id", "  "));
        assertEquals(false, enabledWithoutTemplate.get("enabled"));
        assertEquals(List.of(), enabledWithoutTemplate.get("templateIds"));

        var disabledWithTemplate = body(new MockEnvironment()
                .withProperty("petnest.notification.weixin.enabled", "false")
                .withProperty("petnest.notification.weixin.template-id", "tpl-a"));
        assertEquals(false, disabledWithTemplate.get("enabled"));
        assertEquals(List.of(), disabledWithTemplate.get("templateIds"));
    }

    @Test void enabledWithTemplatesSplitsTrimsAndDedupes() {
        var configured = body(new MockEnvironment()
                .withProperty("petnest.notification.weixin.enabled", "true")
                .withProperty("petnest.notification.weixin.template-id", " tpl-a , ,tpl-b,tpl-a ")
                .withProperty("petnest.notification.weixin.app-secret", "top-secret"));
        assertEquals(true, configured.get("enabled"));
        assertEquals(List.of("tpl-a", "tpl-b"), configured.get("templateIds"));
        assertEquals(Set.of("enabled", "templateIds"), configured.keySet());
        assertFalse(configured.toString().contains("top-secret"));
    }
}
