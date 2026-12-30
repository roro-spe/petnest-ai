package com.petnest.admin;

import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class IdentityController {
    private final AccountMapper accounts;

    public IdentityController(AccountMapper accounts) { this.accounts = accounts; }

    @GetMapping("/api/v1/auth/me")
    public ResponseEntity<Map<String, Object>> me(Authentication authentication) {
        var account = accounts.findByUsername(authentication.getName());
        if (account == null || !account.enabled()) return ResponseEntity.status(401).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "id", Long.toString(account.id()),
                "username", account.username(),
                "displayName", account.displayName(),
                "accountType", account.accountType(),
                "permissions", authentication.getAuthorities().stream().map(a -> a.getAuthority()).toList()));
    }
}

