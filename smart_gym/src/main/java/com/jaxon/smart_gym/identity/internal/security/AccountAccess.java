package com.jaxon.smart_gym.identity.internal.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class AccountAccess {

    private final JdbcTemplate jdbc;

    public boolean isActive(Authentication authentication) {
        Long userId = subject(authentication);
        return userId != null && exists("""
                SELECT EXISTS (SELECT 1 FROM sys_user WHERE id=? AND status='ACTIVE' AND deleted_at IS NULL)
                """, userId);
    }

    public boolean isAdmin(Authentication authentication) {
        Long userId = subject(authentication);
        return userId != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority())) && isActiveAdmin(userId);
    }

    public boolean isActiveAdmin(long userId) {
        return exists("""
                SELECT EXISTS (
                    SELECT 1 FROM sys_user u
                    JOIN sys_user_role ur ON ur.user_id=u.id
                    JOIN sys_role r ON r.id=ur.role_id AND r.code='ADMIN'
                    WHERE u.id=? AND u.status='ACTIVE' AND u.deleted_at IS NULL
                )
                """, userId);
    }

    private boolean exists(String sql, Long userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Boolean.class, userId));
    }

    private Long subject(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken token) || !authentication.isAuthenticated()) {
            return null;
        }
        try {
            long id = Long.parseLong(token.getToken().getSubject());
            return id > 0 ? id : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
