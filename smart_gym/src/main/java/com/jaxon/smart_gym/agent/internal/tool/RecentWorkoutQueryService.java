package com.jaxon.smart_gym.agent.internal.tool;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;

@Service
public class RecentWorkoutQueryService {

    public static final int DEFAULT_LOOKBACK_DAYS = 7;

    public static final int DEFAULT_LIMIT = 5;

    private final WorkoutService workoutService;

    public RecentWorkoutQueryService(WorkoutService workoutService) {
        this.workoutService = workoutService;
    }

    @Transactional(readOnly = true, timeout = 3)
    public Result query(
            Long trustedUserId,
            LocalDate referenceDateUtc,
            Integer lookbackDays,
            Integer limit) {

        // 这两个参数必须有发端执行上下文提供
        if (trustedUserId == null || trustedUserId <= 0
                || referenceDateUtc == null) {
            throw new IllegalStateException("缺少服务端查询上下文");
        }

        int days = lookbackDays == null
                ? DEFAULT_LOOKBACK_DAYS
                : lookbackDays;

        int size = limit == null
                ? DEFAULT_LIMIT
                : limit;

        if (days < 1 || days > 30) {
            throw invalid("查询天数必须在 1 到 30 之间");
        }

        if (size < 1 || size > 10) {
            throw invalid("返回条数必须在 1 到 10 之间");
        }

        // 包含结束当天，因此最近 7 天向前减 6 天。
        LocalDate from = referenceDateUtc.minusDays(days - 1L);

        var page = workoutService.listSessions(
                trustedUserId,
                from,
                referenceDateUtc,
                "COMPLETED",
                1L,
                size);

        List<Item> items = page.items().stream()
                .map(session -> new Item(
                        session.id(),
                        session.startedAt(),
                        session.durationMinutes(),
                        session.totalVolumeKg()))
                .toList();

        return new Result(
                from,
                referenceDateUtc,
                "UTC",
                "COMPLETED",
                page.total(),
                items.size(),
                page.total() > items.size(),
                items);
    }

    private BusinessException invalid(String message) {
        return new BusinessException(
                "VALIDATION_ERROR",
                message,
                HttpStatus.BAD_REQUEST);
    }

    public record Result(
            LocalDate from,
            LocalDate to,
            String queryTimezone,
            String sessionStatus,
            long total,
            int returnedCount,
            boolean truncated,
            List<Item> items) {
    }

    public record Item(Long sessionId,
            OffsetDateTime startedAt,
            Long durationMinutes,
            BigDecimal totalVolumeKg) {
    }
}
