package com.jaxon.smart_gym.admin.internal.service;

import static com.jaxon.smart_gym.admin.internal.repository.AdminStore.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.admin.internal.domain.AdminRole;
import com.jaxon.smart_gym.admin.internal.domain.AdminUserStatus;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminUserResponse;
import com.jaxon.smart_gym.admin.internal.repository.AdminStore;
import com.jaxon.smart_gym.common.response.PageResponse;
import com.jaxon.smart_gym.identity.internal.service.RefreshTokenService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AdminUserService {

    private static final String FIELDS = """
            u.id,u.account,u.display_name,u.status,u.last_login_at,u.created_at,
            (SELECT GROUP_CONCAT(r.code ORDER BY r.code SEPARATOR ',') FROM sys_user_role ur
             JOIN sys_role r ON r.id=ur.role_id WHERE ur.user_id=u.id) AS roles
            """;
    private static final RowMapper<AdminUserResponse> USER = (rs, n) -> {
        String roles = rs.getString("roles");
        return new AdminUserResponse(rs.getLong("id"), rs.getString("account"), rs.getString("display_name"), rs.getString("status"),
                roles == null ? List.of() : List.of(roles.split(",")),
                utc(rs.getObject("last_login_at", LocalDateTime.class)), utc(rs.getObject("created_at", LocalDateTime.class)));
    };

    private final AdminStore store;
    private final JdbcTemplate jdbc;
    private final RefreshTokenService tokens;

    @Transactional(readOnly = true)
    public PageResponse<AdminUserResponse> list(String keyword, AdminRole role, AdminUserStatus status, int page, int size) {
        var where = new StringBuilder("FROM sys_user u WHERE u.deleted_at IS NULL");
        var params = new MapSqlParameterSource();
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (INSTR(u.account,:keyword)>0 OR INSTR(u.display_name,:keyword)>0)");
            params.addValue("keyword", keyword.strip());
        }
        if (role != null) {
            where.append(" AND EXISTS (SELECT 1 FROM sys_user_role ur JOIN sys_role r ON r.id=ur.role_id"
                    + " WHERE ur.user_id=u.id AND r.code=:role)");
            params.addValue("role", role.name());
        }
        if (status != null) {
            where.append(" AND u.status=:status");
            params.addValue("status", status.name());
        }
        return store.page(FIELDS, where.toString(), "u.id DESC", params, USER, page, size);
    }

    public AdminUserResponse get(long id) {
        return jdbc.query("SELECT " + FIELDS + " FROM sys_user u WHERE u.id=? AND u.deleted_at IS NULL", USER, id)
                .stream().findFirst().orElseThrow(() -> missing("用户不存在"));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminUserResponse status(long actor, long id, AdminUserStatus status, String reason, String trace) {
        store.lockOperator(actor);
        AdminUserResponse target = lockTarget(id);
        if (status.name().equals(target.status())) return target;
        if (status == AdminUserStatus.DISABLED) {
            if (actor == id) throw conflict("ADMIN_SELF_CHANGE", "不能禁用当前登录账号");
            protectLastAdmin(target);
        }
        jdbc.update("UPDATE sys_user SET status=? WHERE id=?", status.name(), id);
        if (status == AdminUserStatus.DISABLED) tokens.revokeAll(id);
        store.audit(actor, "UPDATE_USER_STATUS", "USER", Long.toString(id), trace,
                Map.of("before", target.status(), "after", status.name(), "reason", reason.strip()));
        return get(id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminUserResponse roles(long actor, long id, Set<AdminRole> roles, String trace) {
        store.lockOperator(actor);
        AdminUserResponse target = lockTarget(id);
        List<String> requested = roles.stream().map(AdminRole::name).sorted().toList();
        if (requested.equals(target.roles())) return target;
        if (target.roles().contains("ADMIN") && !roles.contains(AdminRole.ADMIN)) {
            if (actor == id) throw conflict("ADMIN_SELF_CHANGE", "不能移除当前账号的管理员角色");
            protectLastAdmin(target);
        }
        jdbc.update("DELETE FROM sys_user_role WHERE user_id=?", id);
        for (String role : requested) {
            int added = jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,id FROM sys_role WHERE code=?", id, role);
            if (added != 1) throw new IllegalStateException("预置角色缺失");
        }
        store.audit(actor, "UPDATE_USER_ROLES", "USER", Long.toString(id), trace,
                Map.of("before", target.roles(), "after", requested));
        return get(id);
    }

    private AdminUserResponse lockTarget(long id) {
        if (jdbc.query("SELECT id FROM sys_user WHERE id=? AND deleted_at IS NULL FOR UPDATE", (rs, row) -> rs.getLong(1), id).isEmpty()) {
            throw missing("用户不存在");
        }
        return get(id);
    }

    private void protectLastAdmin(AdminUserResponse target) {
        if (!"ACTIVE".equals(target.status()) || !target.roles().contains("ADMIN")) return;
        long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM sys_user u JOIN sys_user_role ur ON ur.user_id=u.id
                JOIN sys_role r ON r.id=ur.role_id AND r.code='ADMIN'
                WHERE u.status='ACTIVE' AND u.deleted_at IS NULL
                """, Long.class);
        if (count <= 1) throw conflict("ADMIN_LAST_ACCOUNT", "至少需要保留一个可用的管理员账号");
    }
}
