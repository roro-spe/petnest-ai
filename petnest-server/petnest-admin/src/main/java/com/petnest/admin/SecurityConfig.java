package com.petnest.admin;

import java.io.IOException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import static org.springframework.security.authorization.AuthorizationManagers.allOf;
import static org.springframework.security.authorization.AuthorityAuthorizationManager.hasAuthority;

@Configuration
public class SecurityConfig {
    @Bean
    AuthenticationManager credentialAuthentication(UserDetailsService users, PasswordEncoder passwords) {
        var provider = new DaoAuthenticationProvider(users);
        provider.setPasswordEncoder(passwords);
        return new ProviderManager(provider);
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SessionTokens sessions,
            UserDetailsService users, Environment environment) throws Exception {
        boolean demo = environment.acceptsProfiles(Profiles.of("demo & !prod"));
        return http.authorizeHttpRequests(auth -> {
                    auth.requestMatchers(HttpMethod.GET, "/api/v1/health").permitAll();
                    auth.requestMatchers("/api/v1/ai/capabilities").authenticated();
                    auth.requestMatchers("/api/v1/owner/chat/**").hasAuthority("ACCOUNT_OWNER");
                    auth.requestMatchers("/api/v1/staff/knowledge", "/api/v1/staff/knowledge/**")
                        .access(allOf(hasAuthority("ACCOUNT_STAFF"),hasAuthority("staff:knowledge:manage")));
                    auth.requestMatchers("/api/v1/staff/ai/orders", "/api/v1/staff/orders/*/assessments", "/api/v1/staff/orders/*/assessments/manual", "/api/v1/staff/assessments/*/review", "/api/v1/staff/jobs/*")
                        .access(allOf(hasAuthority("ACCOUNT_STAFF"),hasAuthority("staff:ai:assess")));
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/staff/login").permitAll();
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/owner/wechat").permitAll();
                    if (demo) auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/demo/owner").permitAll();
                    auth.requestMatchers(HttpMethod.GET, "/api/v1/auth/me").authenticated();
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/logout").authenticated();
                    auth.requestMatchers(HttpMethod.GET, "/api/v1/staff/menu", "/api/v1/staff/routers", "/api/v1/staff/system/dependencies")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:dashboard:view")));
                    auth.requestMatchers(HttpMethod.GET, "/api/v1/staff/owners")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:owner:lookup")));
                    auth.requestMatchers(HttpMethod.GET, "/api/v1/owner/pets", "/api/v1/owner/pets/*", "/api/v1/owner/pets/*/health", "/api/v1/owner/pets/*/health/attachments/*")
                            .hasAuthority("ACCOUNT_OWNER");
                    auth.requestMatchers(HttpMethod.PATCH, "/api/v1/owner/pets/*")
                            .hasAuthority("ACCOUNT_OWNER");
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/owner/pets").hasAuthority("ACCOUNT_OWNER");
                    auth.requestMatchers("/api/v1/staff/pets", "/api/v1/staff/pets/*", "/api/v1/staff/pets/*/health", "/api/v1/staff/pets/*/health/records/**",
                                    "/api/v1/staff/pets/*/health/history", "/api/v1/staff/pets/*/health/attachments", "/api/v1/staff/pets/*/health/attachments/*",
                                    "/api/v1/staff/health/**")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:pet:manage")));
                    auth.requestMatchers("/api/v1/owner/notifications", "/api/v1/owner/notifications/**").hasAuthority("ACCOUNT_OWNER");
                    auth.requestMatchers("/api/v1/staff/notifications", "/api/v1/staff/notifications/**").hasAuthority("ACCOUNT_STAFF");
                    auth.requestMatchers("/api/v1/staff/care/**")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:care:manage")));
                    auth.requestMatchers("/api/v1/staff/inventory/**")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:inventory:manage")));
                    auth.requestMatchers("/api/v1/staff/reports/*/publish")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:report:publish")));
                    auth.requestMatchers("/api/v1/staff/care-plans", "/api/v1/staff/tasks/**", "/api/v1/staff/tasks", "/api/v1/staff/media/**", "/api/v1/staff/media", "/api/v1/staff/orders/*/care", "/api/v1/staff/orders/*/care-plan", "/api/v1/staff/orders/*/reports", "/api/v1/staff/orders/*/reports/manual")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:care:manage")));
                    auth.requestMatchers("/api/v1/owner/media/*", "/api/v1/owner/orders/*/care", "/api/v1/owner/orders/*/reports")
                            .hasAuthority("ACCOUNT_OWNER");
                    // P7 设备、规则与告警配置和处置单独授权；普通店员无权修改。
                    auth.requestMatchers("/api/v1/staff/devices", "/api/v1/staff/devices/**",
                                    "/api/v1/staff/alert-rules", "/api/v1/staff/alert-rules/**",
                                    "/api/v1/staff/alerts", "/api/v1/staff/alerts/**",
                                    "/api/v1/staff/demo/**", "/api/v1/staff/iot/**")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:iot:manage")));
                    auth.requestMatchers("/api/v1/staff/dashboard", "/api/v1/staff/dashboard/**")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:dashboard:view")));
                    auth.requestMatchers("/api/v1/staff/orders", "/api/v1/staff/orders/**", "/api/v1/staff/availability", "/api/v1/staff/calendar", "/api/v1/staff/slots/*/confirm-cleaning", "/api/v1/staff/quote")
                            .access(allOf(hasAuthority("ACCOUNT_STAFF"), hasAuthority("staff:order:manage")));
                    auth.requestMatchers("/api/v1/owner/orders", "/api/v1/owner/orders/**", "/api/v1/owner/availability", "/api/v1/owner/quote")
                            .hasAuthority("ACCOUNT_OWNER");
                    auth.requestMatchers("/api/v1/staff/admin/**")
                        .access(allOf(hasAuthority("ACCOUNT_STAFF"),hasAuthority("staff:system:manage")));
                    auth.anyRequest().denyAll();
                })
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // 业务请求仅接受显式 Bearer 请求头，浏览器不会自动附带凭据。
                .csrf(csrf -> csrf.disable())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((req, res, e) -> res.setStatus(401))
                        .accessDeniedHandler((req, res, e) -> res.setStatus(403)))
                .addFilterBefore(new SessionFilter(sessions, users), AnonymousAuthenticationFilter.class)
                .build();
    }

    private static class SessionFilter extends OncePerRequestFilter {
        private final SessionTokens sessions;
        private final UserDetailsService users;

        SessionFilter(SessionTokens sessions, UserDetailsService users) {
            this.sessions = sessions;
            this.users = users;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String token = SessionTokens.fromHeader(request.getHeader("Authorization"));
            if (token != null) {
                try {
                    String username = sessions.resolve(token);
                    if (username != null) {
                        // 每次读取当前权限，停用账号或撤销角色立即生效。
                        var user = users.loadUserByUsername(username);
                        if (user.isEnabled()) {
                            SecurityContextHolder.getContext().setAuthentication(
                                    UsernamePasswordAuthenticationToken.authenticated(user.getUsername(), null, user.getAuthorities()));
                        }
                    }
                } catch (AuthenticationException ignored) {
                    // 已删除的账号视为未认证。
                } catch (DataAccessException e) {
                    response.setStatus(503);
                    return;
                }
            }
            chain.doFilter(request, response);
        }
    }
}
