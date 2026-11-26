package com.jaxon.smart_gym.agent.internal.context;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.entity.WorkoutSession;
import com.jaxon.smart_gym.workout.internal.entity.WorkoutSetRecord;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutSessionMapper;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutSetRecordMapper;

@Service
public class DefaultHealthCoachContextLoader implements HealthCoachContextLoader {

    private static final String COMPLETED = "COMPLETED";

    private final FitnessProfileQueryService fitnessProfiles;

    private final WorkoutSessionMapper workoutSessionMapper;

    private final WorkoutSetRecordMapper workoutSetRecordMapper;

    public DefaultHealthCoachContextLoader(
            FitnessProfileQueryService fitnessProfiles,
            WorkoutSessionMapper workoutSessionMapper,
            WorkoutSetRecordMapper workoutSetRecordMapper) {

        this.fitnessProfiles = fitnessProfiles;
        this.workoutSessionMapper = workoutSessionMapper;
        this.workoutSetRecordMapper = workoutSetRecordMapper;
    }

    @Override
    @Transactional(readOnly = true)
    public HealthCoachContext load(
            Long userId,
            LocalDate targetDate,
            String timezone) {

        if (userId == null) {
            throw new BusinessException(
                    "AUTH_TOKEN_INVALID",
                    "用户身份不能为空",
                    HttpStatus.UNAUTHORIZED);
        }

        ZoneId zoneId = parseTimezone(timezone);

        LocalDate actualTargetDate = targetDate == null
                ? LocalDate.now(zoneId)
                : targetDate;

        FitnessProfileSnapshot profile = fitnessProfiles.query(
                userId,
                actualTargetDate);

        List<Long> recentExerciseIds = loadRecentExerciseIds(userId);

        return new HealthCoachContext(
                userId,
                actualTargetDate,
                zoneId.getId(),
                profile.gender(),
                profile.age(),
                profile.heightCm(),
                profile.weightKg(),
                profile.trainingExperience(),
                profile.weeklyTrainingDays(),
                profile.maxSessionMinutes(),
                profile.goals(),
                profile.healthConstraints(),
                profile.equipmentConfigured(),
                profile.availableEquipment(),
                recentExerciseIds);
    }

    private List<Long> loadRecentExerciseIds(Long userId) {
        /*
         * WorkoutSetRecord 没有 user_id，
         * 所以必须先查当前用户的训练 session，
         * 再根据 session_id 查询动作记录。
         */
        Page<WorkoutSession> sessionPage = workoutSessionMapper.selectPage(new Page<>(1, 10),
                new LambdaQueryWrapper<WorkoutSession>()
                        .eq(WorkoutSession::getUserId, userId)
                        .eq(WorkoutSession::getStatus, COMPLETED)
                        .orderByDesc(WorkoutSession::getStartedAt)
                        .orderByDesc(WorkoutSession::getId));

        List<Long> sessionIds = sessionPage.getRecords()
                .stream()
                .map(WorkoutSession::getId)
                .toList();

        if (sessionIds.isEmpty()) {
            return List.of();
        }

        List<WorkoutSetRecord> records = workoutSetRecordMapper.selectList(
                new LambdaQueryWrapper<WorkoutSetRecord>()
                        .in(WorkoutSetRecord::getSessionId, sessionIds)
                        .isNotNull(WorkoutSetRecord::getExerciseId)
                        .orderByDesc(WorkoutSetRecord::getId));

        Set<Long> distinctExerciseIds = new LinkedHashSet<>();

        for (WorkoutSetRecord record : records) {
            distinctExerciseIds.add(record.getExerciseId());

            /*
             * 控制上下文大小，避免传给后续模型过多历史数据。
             */
            if (distinctExerciseIds.size() >= 30) {
                break;
            }
        }

        return List.copyOf(distinctExerciseIds);
    }

    private ZoneId parseTimezone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return ZoneId.of("UTC");
        }

        try {
            return ZoneId.of(timezone);
        } catch (DateTimeException exception) {
            throw new BusinessException("INVALID_TIMEZONE", "时区格式无效：" + timezone,
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

}
