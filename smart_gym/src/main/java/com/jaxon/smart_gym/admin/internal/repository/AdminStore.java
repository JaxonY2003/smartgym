package com.jaxon.smart_gym.admin.internal.repository;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.response.PageResponse;
import com.jaxon.smart_gym.identity.internal.security.AccountAccess;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class AdminStore {

    private final NamedParameterJdbcTemplate named;
    private final JdbcTemplate jdbc;
    private final AccountAccess accounts;
    private final JsonMapper json;

    // Every filter, projection and ordering is a server constant. Values are bound separately.
    public <T> PageResponse<T> page(String projection, String from, String order, MapSqlParameterSource params,
            RowMapper<T> mapper, int page, int size) {
        long total = named.queryForObject("SELECT COUNT(*) " + from, params, Long.class);
        long offset = (page - 1L) * size;
        if (offset >= total) {
            return PageResponse.of(java.util.List.of(), page, size, total);
        }
        var rows = named.query("SELECT " + projection + " " + from + " ORDER BY " + order
                + " LIMIT :limit OFFSET :offset", params.addValue("limit", size).addValue("offset", offset), mapper);
        return PageResponse.of(rows, page, size, total);
    }

    // Serialize admin mutations and enforce the live role after any concurrent role change commits.
    public void lockOperator(long actor) {
        jdbc.queryForObject("SELECT id FROM sys_role WHERE code='ADMIN' FOR UPDATE", Long.class);
        if (!accounts.isActiveAdmin(actor)) {
            throw new BusinessException("FORBIDDEN", "当前账号没有管理权限", HttpStatus.FORBIDDEN);
        }
    }

    public void audit(long actor, String action, String type, String id, String traceId, Map<String, ?> details) {
        jdbc.update("""
                INSERT INTO audit_log(user_id,actor_type,action,resource_type,resource_id,request_id,detail_json)
                VALUES (?,'ADMIN',?,?,?,?,?)
                """, actor, action, type, id, traceId, json.writeValueAsString(details));
    }

    public static BusinessException missing(String message) {
        return new BusinessException("RESOURCE_NOT_FOUND", message, HttpStatus.NOT_FOUND);
    }

    public static BusinessException invalid(String message) {
        return new BusinessException("VALIDATION_ERROR", message, HttpStatus.UNPROCESSABLE_CONTENT);
    }

    public static BusinessException conflict(String code, String message) {
        return new BusinessException(code, message, HttpStatus.CONFLICT);
    }

    public static OffsetDateTime utc(LocalDateTime value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }
}
