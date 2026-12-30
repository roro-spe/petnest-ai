package com.petnest.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import org.springframework.core.env.Environment;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 主人端订阅消息配置：仅下发开关与模板 ID，帮助小程序判断是否展示「开启提醒」，绝不下发密钥。 */
@RestController
public class OwnerWechatConfigController {
    private final Environment env;

    public OwnerWechatConfigController(Environment env) {
        this.env = env;
    }

    @GetMapping("/api/v1/owner/notifications/subscribe-config")
    public ResponseEntity<?> subscribeConfig() {
        boolean enabled = Boolean.parseBoolean(env.getProperty("petnest.notification.weixin.enabled", "false"));
        var templateIds = new ArrayList<String>();
        if (enabled) {
            String raw = env.getProperty("petnest.notification.weixin.template-id", "");
            if (raw != null) {
                for (String part : raw.split(",")) {
                    String id = part.strip();
                    if (!id.isEmpty() && !templateIds.contains(id)) templateIds.add(id);
                }
            }
        }
        var body = new LinkedHashMap<String, Object>();
        body.put("enabled", enabled && !templateIds.isEmpty());
        body.put("templateIds", templateIds);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
