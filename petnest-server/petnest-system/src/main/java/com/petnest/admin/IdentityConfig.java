package com.petnest.admin;

import java.util.ArrayList;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class IdentityConfig {
    private static final Set<String> DEMO_USERS = Set.of("admin", "admin2", "user", "user2", "user3", "user4", "user5");

    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean UserDetailsService userDetailsService(AccountMapper accounts, Environment environment) {
        boolean demo = environment.acceptsProfiles(Profiles.of("demo & !prod"));
        return username -> {
            var account = accounts.findByUsername(username);
            if (account == null || (!demo && DEMO_USERS.contains(account.username()))) {
                throw new UsernameNotFoundException("Account unavailable");
            }
            var authorities = new ArrayList<SimpleGrantedAuthority>();
            for (String permission : accounts.findPermissions(account.id())) {
                // 身份类型由账号字段生成，权限字典不能授予员工或主人身份。
                if (!permission.startsWith("ACCOUNT_")) authorities.add(new SimpleGrantedAuthority(permission));
            }
            authorities.add(new SimpleGrantedAuthority("ACCOUNT_" + account.accountType()));
            return User.withUsername(account.username()).password(account.passwordHash())
                    .disabled(!account.enabled()).authorities(authorities).build();
        };
    }
}

