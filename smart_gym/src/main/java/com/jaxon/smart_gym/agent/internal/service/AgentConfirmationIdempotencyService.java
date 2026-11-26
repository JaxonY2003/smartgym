package com.jaxon.smart_gym.agent.internal.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.domain.AgentDraftType;
import com.jaxon.smart_gym.agent.internal.domain.AgentRunStatus;
import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunRequest;
import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunResponse;
import com.jaxon.smart_gym.agent.internal.entity.IdempotencyRecord;
import com.jaxon.smart_gym.agent.internal.mapper.IdempotencyRecordMapper;
import com.jaxon.smart_gym.agent.internal.service.AgentConfirmationService.Outcome;
import com.jaxon.smart_gym.common.exception.BusinessException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
public class AgentConfirmationIdempotencyService {

    private static final String PROCESSING = "PROCESSING";
    private static final String COMPLETED = "COMPLETED";

    private static final int RESPONSE_SCHEMA_VERSION = 1;

    private final IdempotencyRecordMapper recordMapper;
    private final ConfirmationRequestFingerprint fingerprint;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final long retentionSeconds;

    /**
     * 调用约定：
     *
     * 1. 调用方已经开启事务。
     * 2. 调用方已经按“用户 → Run”顺序获得锁。
     * 3. 调用方已经确认 Run 属于当前用户。
     *
     * operation 只在需要执行或恢复业务决定时调用。
     * 命中有效幂等结果时，直接返回保存的结果。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Outcome executeLocked(
            Long userId,
            String runId,
            ConfirmRunRequest request,
            String idempotencyKey,
            Function<ConfirmRunRequest, Outcome> operation) {

        Objects.requireNonNull(operation, "operation 不能为空");

        var prepared = fingerprint.prepare(runId, request);

        LocalDateTime now = nowUtc();

        IdempotencyRecord record = new IdempotencyRecord();

        record.setUserId(userId);
        record.setIdempotencyKey(idempotencyKey);
        record.setRequestPath(prepared.requestPath());
        record.setRequestHash(prepared.requestHash());
        record.setStatus(PROCESSING);
        record.setExpiresAt(now.plusSeconds(retentionSeconds));

        /*
         * 先通过唯一索引尝试占用这个键。
         *
         * try/catch 只包住当前 Mapper 的插入。
         * 后面的计划、Run、审计异常不在这里捕获。
         */
        try {
            int inserted = recordMapper.insert(record);

            if (inserted != 1 || record.getId() == null) {
                throw new IllegalStateException(
                        "创建幂等记录失败");
            }
        } catch (DuplicateKeyException duplicate) {
            record = recordMapper.selectOwnedForUpdate(
                    userId,
                    idempotencyKey,
                    prepared.requestPath());

            if (record == null
                    || record.getId() == null
                    || record.getExpiresAt() == null) {
                throw invalidStoredResult();
            }

            if (!record.getExpiresAt().isAfter(now)) {
                /*
                 * 超过保留时间：
                 * 原行重新占用，仍然处于当前外层事务中。
                 */
                int restarted = recordMapper.restartExpired(
                        record.getId(),
                        userId,
                        prepared.requestHash(),
                        now.plusSeconds(retentionSeconds),
                        now);

                if (restarted != 1) {
                    throw new IllegalStateException(
                            "重新占用过期幂等记录失败");
                }
            } else {
                /*
                 * 尚在保留期内，必须先比较请求指纹。
                 */
                if (!prepared.requestHash()
                        .equals(record.getRequestHash())) {
                    throw new BusinessException(
                            "IDEMPOTENCY_KEY_REUSED",
                            "同一个幂等键不能用于不同请求，请使用新的幂等键",
                            HttpStatus.CONFLICT);
                }

                if (COMPLETED.equals(record.getStatus())) {
                    return restore(runId, prepared.request(), record);
                }

                if (PROCESSING.equals(record.getStatus())) {
                    throw new BusinessException(
                            "IDEMPOTENCY_IN_PROGRESS",
                            "该请求正在处理中，请稍后重试",
                            HttpStatus.CONFLICT);
                }

                throw invalidStoredResult();
            }
        }

        /*
         * 只有新占用或重新占用成功，才执行现有确认业务。
         * 使用与指纹一致的规范化请求。
         */
        Outcome outcome = operation.apply(prepared.request());

        validateReplayableOutcome(runId, request, outcome);

        SavedResult saved = new SavedResult(
                RESPONSE_SCHEMA_VERSION,
                outcome.code(),
                outcome.message(),
                outcome.data());

        String responseJson = jsonMapper.writeValueAsString(saved);

        LocalDateTime completedAt = nowUtc();

        int completed = recordMapper.completeProcessing(
                record.getId(),
                userId,
                prepared.requestHash(),
                outcome.httpStatus().value(),
                responseJson,
                completedAt.plusSeconds(retentionSeconds),
                completedAt);

        if (completed != 1) {
            throw new IllegalStateException(
                    "保存幂等执行结果失败");
        }

        return outcome;
    }

    public AgentConfirmationIdempotencyService(
            IdempotencyRecordMapper recordMapper,
            ConfirmationRequestFingerprint fingerprint,
            JsonMapper jsonMapper,
            Clock clock,
            @Value("${smartgym.agent.confirmation.idempotency-retention-seconds:86400}") long retentionSeconds) {

        if (retentionSeconds <= 0) {
            throw new IllegalArgumentException(
                    "幂等结果保留时间必须大于 0");
        }

        this.recordMapper = recordMapper;
        this.fingerprint = fingerprint;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.retentionSeconds = retentionSeconds;
    }

    private Outcome restore(
            String runId,
            ConfirmRunRequest request,
            IdempotencyRecord record) {
        if (record.getResponseStatus() == null
                || record.getResponseBodyJson() == null
                || record.getResponseBodyJson().isBlank()) {
            throw invalidStoredResult();
        }

        HttpStatus httpStatus = HttpStatus.resolve(record.getResponseStatus());

        if (httpStatus == null) {
            throw invalidStoredResult();
        }

        SavedResult saved;

        try {
            saved = jsonMapper.readValue(
                    record.getResponseBodyJson(),
                    SavedResult.class);
        } catch (JacksonException | IllegalArgumentException exception) {
            throw invalidStoredResult();
        }

        if (saved == null
                || saved.schemaVersion() != RESPONSE_SCHEMA_VERSION) {
            throw invalidStoredResult();
        }

        Outcome outcome = new Outcome(
                httpStatus,
                saved.code(),
                saved.message(),
                saved.data());

        validateReplayableOutcome(runId, request, outcome);

        return outcome;
    }

    /**
     * 本版只保存：
     *
     * - 确认成功：200 / OK / CONFIRMED
     * - 拒绝成功：200 / OK / REJECTED
     * - 草稿过期：409 / AGENT_DRAFT_EXPIRED / COMPLETED
     */
    private void validateReplayableOutcome(
            String runId,
            ConfirmRunRequest request,
            Outcome outcome) {
        if (outcome == null
                || outcome.httpStatus() == null
                || outcome.code() == null
                || outcome.code().isBlank()
                || outcome.message() == null
                || outcome.message().isBlank()
                || outcome.data() == null
                || !runId.equals(outcome.data().runId())) {
            throw invalidStoredResult();
        }

        var data = outcome.data();
        var resources = data.createdResources();

        if (outcome.httpStatus() == HttpStatus.OK && "OK".equals(outcome.code())) {

            if (!request.accepted() && data.status() == AgentRunStatus.REJECTED && resources.isEmpty()) {
                return;
            }

            if (request.accepted() && data.status() == AgentRunStatus.CONFIRMED
                    && request.draftType() == AgentDraftType.WORKOUT_AND_MEAL_PLAN && resources.size() == 2
                    && resources.stream().allMatch(resource -> resource.id() != null && resource.id() > 0)
                    && resources.stream().anyMatch(resource -> resource.type() == AgentDraftType.WORKOUT_PLAN)
                    && resources.stream().anyMatch(resource -> resource.type() == AgentDraftType.MEAL_PLAN)) {
                return;
            }

            if (request.accepted() && data.status() == AgentRunStatus.CONFIRMED && resources.size() == 1) {
                var resource = resources.getFirst();

                if (resource.type() == request.draftType()
                        && (resource.type() == AgentDraftType.WORKOUT_PLAN || resource.type() == AgentDraftType.MEAL_RECORD
                                || resource.type() == AgentDraftType.MEAL_PLAN
                                || resource.type() == AgentDraftType.EXERCISE_PREFERENCE)
                        && resource.id() != null
                        && resource.id() > 0) {
                    return;
                }
            }

        }

        if (outcome.httpStatus() == HttpStatus.CONFLICT
                && "AGENT_DRAFT_EXPIRED".equals(outcome.code())
                && data.status() == AgentRunStatus.COMPLETED
                && resources.isEmpty()) {
            return;
        }

        throw invalidStoredResult();
    }

    private LocalDateTime nowUtc() {
        return LocalDateTime.ofInstant(
                clock.instant(),
                ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MILLIS);
    }

    private BusinessException invalidStoredResult() {
        return new BusinessException(
                "IDEMPOTENCY_DATA_INVALID",
                "幂等记录或执行结果不完整，暂时无法处理",
                HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private record SavedResult(
            int schemaVersion,
            String code,
            String message,
            ConfirmRunResponse data) {
    }

}
