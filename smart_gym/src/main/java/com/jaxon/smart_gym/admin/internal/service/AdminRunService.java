package com.jaxon.smart_gym.admin.internal.service;

import static com.jaxon.smart_gym.admin.internal.repository.AdminStore.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.admin.internal.dto.response.AdminRunDetailResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminRunResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminRunStepResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminToolCallResponse;
import com.jaxon.smart_gym.admin.internal.repository.AdminStore;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.common.response.PageResponse;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AdminRunService {

    private static final String RUN_FIELDS = """
            id,user_id,intent,status,draft_type,confirmation_status,model_name,input_tokens,output_tokens,
            total_duration_ms,error_code,created_at,completed_at
            """;
    private static final String TOOL_FIELDS = "run_id,tool_call_id,tool_name,status,duration_ms,created_at";
    private static final RowMapper<AdminRunResponse> RUN = (rs, row) -> new AdminRunResponse(rs.getString("id"), rs.getLong("user_id"),
            rs.getString("intent"), rs.getString("status"), rs.getString("draft_type"), rs.getString("confirmation_status"),
            rs.getString("model_name"), rs.getObject("input_tokens", Integer.class), rs.getObject("output_tokens", Integer.class),
            rs.getObject("total_duration_ms", Integer.class), rs.getString("error_code"),
            utc(rs.getObject("created_at", LocalDateTime.class)), utc(rs.getObject("completed_at", LocalDateTime.class)));
    private static final RowMapper<AdminToolCallResponse> TOOL = (rs, row) -> new AdminToolCallResponse(rs.getString("run_id"), rs.getString("tool_call_id"),
            rs.getString("tool_name"), rs.getString("status"), rs.getObject("duration_ms", Integer.class),
            utc(rs.getObject("created_at", LocalDateTime.class)));

    private final AdminStore store;
    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public PageResponse<AdminRunResponse> runs(Long userId, AgentRunStatus status, LocalDate from, LocalDate to, int page, int size) {
        if ((from != null && to != null && from.isAfter(to)) || (to != null && to.getYear() >= 9999)) {
            throw invalid("日期区间无效");
        }
        var filters = new StringBuilder("FROM agent_run WHERE 1=1");
        var params = new MapSqlParameterSource();
        if (userId != null) {
            filters.append(" AND user_id=:userId");
            params.addValue("userId", userId);
        }
        if (status != null) {
            filters.append(" AND status=:status");
            params.addValue("status", status.name());
        }
        if (from != null) {
            filters.append(" AND created_at>=:from");
            params.addValue("from", from.atStartOfDay());
        }
        if (to != null) {
            filters.append(" AND created_at<:until");
            params.addValue("until", to.plusDays(1).atStartOfDay());
        }
        return store.page(RUN_FIELDS, filters.toString(), "created_at DESC,id DESC", params, RUN, page, size);
    }

    @Transactional(readOnly = true)
    public AdminRunDetailResponse detail(String id) {
        var run = jdbc.query("SELECT " + RUN_FIELDS + " FROM agent_run WHERE id=?", RUN, id)
                .stream().findFirst().orElseThrow(() -> missing("Agent AdminRunResponse 不存在"));
        var steps = jdbc.query("""
                SELECT step_no,node,status,duration_ms,started_at FROM agent_step WHERE run_id=? ORDER BY step_no
                """, (rs, row) -> new AdminRunStepResponse(rs.getInt("step_no"), rs.getString("node"), rs.getString("status"),
                rs.getObject("duration_ms", Integer.class), utc(rs.getObject("started_at", LocalDateTime.class))), run.runId());
        var calls = jdbc.query("SELECT " + TOOL_FIELDS + " FROM agent_tool_call WHERE run_id=? ORDER BY id", TOOL, run.runId());
        var promptVersion = jdbc.query("""
                SELECT pv.prompt_name, pv.version
                FROM agent_run ar JOIN prompt_version pv ON pv.id = ar.prompt_version_id
                WHERE ar.id = ?
                """, (rs, row) -> new AdminRunDetailResponse.PromptVersion(rs.getString("prompt_name"),
                rs.getString("version")), run.runId()).stream().findFirst().orElse(null);
        return new AdminRunDetailResponse(run, steps, calls, promptVersion);
    }

    @Transactional(readOnly = true)
    public PageResponse<AdminToolCallResponse> tools(String toolName, String runId, int page, int size) {
        var filters = new StringBuilder("FROM agent_tool_call WHERE 1=1");
        var params = new MapSqlParameterSource();
        if (toolName != null && !toolName.isBlank()) {
            filters.append(" AND tool_name=:tool");
            params.addValue("tool", toolName.strip());
        }
        if (runId != null && !runId.isBlank()) {
            filters.append(" AND run_id=:runId");
            params.addValue("runId", runId.strip());
        }
        return store.page(TOOL_FIELDS, filters.toString(), "created_at DESC,id DESC", params, TOOL, page, size);
    }
}
