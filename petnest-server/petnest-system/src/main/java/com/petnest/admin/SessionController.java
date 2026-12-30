package com.petnest.admin;

import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.*;

@RestController
class SessionController {
    private final SessionTokens sessions;
    private final AuthenticationManager authentication;

    SessionController(SessionTokens sessions, AuthenticationManager authentication) {
        this.sessions = sessions;
        this.authentication = authentication;
    }

    record Credentials(String username, String password) {}

    @PostMapping("/api/v1/auth/staff/login")
    ResponseEntity<Map<String, Object>> loginStaff(@RequestBody Credentials credentials) {
        return login(credentials, "ACCOUNT_STAFF");
    }

    ResponseEntity<Map<String, Object>> login(Credentials credentials, String accountType) {
        try {
            if (credentials.username() == null || credentials.username().isBlank() || credentials.username().length() > 64
                    || credentials.password() == null || credentials.password().isEmpty()
                    || credentials.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
                throw new BadCredentialsException("Invalid credentials");
            }
            var user = authentication.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(credentials.username(), credentials.password()));
            if (user.getAuthorities().stream().noneMatch(authority -> accountType.equals(authority.getAuthority()))) {
                throw new BadCredentialsException("Invalid credentials");
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                    "token", sessions.issue(user.getName()), "expiresIn", SessionTokens.LIFETIME.toSeconds()));
        } catch (org.springframework.security.authentication.InternalAuthenticationServiceException | DataAccessException e) {
            return ResponseEntity.status(503).build();
        } catch (AuthenticationException e) {
            return ResponseEntity.status(401).build();
        }
    }

    @PostMapping("/api/v1/auth/logout")
    ResponseEntity<Void> logout(@RequestHeader("Authorization") String header) {
        try {
            sessions.revoke(SessionTokens.fromHeader(header));
            return ResponseEntity.noContent().build();
        } catch (DataAccessException e) {
            return ResponseEntity.status(503).build();
        }
    }
}

@RestController
@Profile("demo & !prod")
class DemoOwnerSessionController {
    private final SessionController sessions;

    DemoOwnerSessionController(SessionController sessions) { this.sessions = sessions; }

    private static final java.util.Set<String> OWNER_ACCOUNTS = java.util.Set.of("user", "user2", "user3", "user4", "user5");

    @PostMapping("/api/v1/auth/demo/owner")
    ResponseEntity<Map<String, Object>> login(@RequestBody SessionController.Credentials credentials) {
        String username = credentials == null ? null : credentials.username();
        if (username == null || !OWNER_ACCOUNTS.contains(username)) {
            return ResponseEntity.status(401).build();
        }
        return sessions.login(credentials, "ACCOUNT_OWNER");
    }
}

