package com.jaxon.smart_gym.agent.internal.context;

import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.ai.converter.ListOutputConverter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.EquipmentSnapshot;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.HealthConstraintSnapshot;
import com.jaxon.smart_gym.agent.internal.model.WorkoutConfirmationContext;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutConfirmationContext.Problem;
import com.jaxon.smart_gym.profile.internal.dto.MemberProfileView;
import com.jaxon.smart_gym.profile.internal.dto.response.UserEquipmentResponse;
import com.jaxon.smart_gym.profile.internal.entity.HealthConstraint;
import com.jaxon.smart_gym.profile.internal.service.HealthProfileService;
import com.jaxon.smart_gym.profile.internal.service.UserEquipmentService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class WorkoutConfirmationContextLoader {

    /*
     * 与当前 HealthConstraintRequest 允许的类型保持一致。
     *
     * severity、bodyPart、description 在现有接口中允许为空，
     * 因此这里不把这些可选字段为空认定为数据错误。
     */
    private static final Set<String> CONSTRAINT_TYPES = Set.of(
            "PAIN",
            "INJURY",
            "CHRONIC_DISEASE",
            "PREGNANCY",
            "OTHER");

    private final HealthProfileService healthProfileService;
    private final UserEquipmentService useerEquipmentService;

    /**
     * 调用前提：
     *
     * 1. 已经进入确认事务。
     * 2. 调用方已经锁定当前用户。
     * 3. 调用方已经获得公共目录共享锁。
     *
     * requirements 必须是原始步骤中保存并校验通过的需求。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public WorkoutConfirmationContext load(
            Long userId,
            WorkoutPlanRequirements requirements) {

        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException(
                    "userId 必须大于 0");
        }

        Objects.requireNonNull(
                requirements,
                "requirements 不能为空");

        LocalDate planStartsOn = requirements.startsOn();
        LocalDate planEndsOn = requirements.endsOn();

        if (planEndsOn.isBefore(planStartsOn)) {
            throw new IllegalArgumentException(
                    "计划结束日期不能早于开始日期");
        }

        List<Problem> problems = new ArrayList<>();

        MemberProfileView profile = healthProfileService.getProfile(userId);

        if (profile == null) {
            problems.add(new Problem(
                    "PROFILE_MISSING",
                    "当前健康档案不存在，请补全档案后再确认计划"));
        }

        List<HealthConstraintSnapshot> constraints = loadOverlappingConstraints(
                userId,
                planStartsOn,
                planEndsOn,
                problems);

        UserEquipmentResponse equipmentConfiguration = useerEquipmentService.getConfiguration(userId);

        List<EquipmentSnapshot> availableEquipment = equipmentConfiguration.items()
                .stream()
                .filter(item -> "ACTIVE".equals(item.catalogStatus()))
                .map(item -> new EquipmentSnapshot(
                        item.equipmentId(),
                        item.equipmentName(),
                        item.quantity()))
                .toList();

        HealthCoachContext healthContext = new HealthCoachContext(
                userId,
                planStartsOn,
                "UTC",
                profile == null ? null : profile.gender(),
                calculateAge(
                        profile == null ? null : profile.birthDate(),
                        planStartsOn),
                profile == null ? null : profile.heightCm(),
                profile == null ? null : profile.weightKg(),

                profile == null
                        ? null
                        : profile.trainingExperience(),

                profile == null
                        ? null
                        : profile.weeklyTrainingDays(),

                profile == null
                        ? null
                        : profile.maxSessionMinutes(),

                profile == null || profile.goals() == null
                        ? List.of()
                        : List.copyOf(profile.goals()),
                List.copyOf(constraints),

                equipmentConfiguration.configured(),

                availableEquipment,

                /*
                 * 确认只检查草稿中的指定动作。
                 * 最近使用记录不参与资格判断，无需读取。
                 */
                List.of());

        return new WorkoutConfirmationContext(
                healthContext,
                profile == null ? null : profile.medicalNotice(),
                problems);
    }

    private List<HealthConstraintSnapshot> loadOverlappingConstraints(
            Long userId,
            LocalDate planStartsOn,
            LocalDate planEndsOn,
            List<Problem> problems) {

        List<HealthConstraintSnapshot> result = new ArrayList<>();

        /*
         * 当前服务已经按 userId 和 active=true 查询。
         * 此处仍明确处理异常数据，避免后续改动导致静默放行。
         */
        List<HealthConstraint> constraints = healthProfileService.listHealthConstraints(userId);

        for (HealthConstraint constraint : constraints) {
            if (constraint == null) {
                problems.add(
                        new Problem(
                                "HEALTH_CONSTRAINT_INVALID",
                                "当前健康限制数据不完整，需要人工核对"));
                continue;
            }

            if (Boolean.FALSE.equals(constraint.getActive())) {
                continue;
            }

            String type = constraint.getConstraintType();

            if (!Boolean.TRUE.equals(constraint.getActive())
                    || type == null
                    || !CONSTRAINT_TYPES.contains(type)) {
                problems.add(new Problem(
                        "HEALTH_CONSTRAINT_INVALID",
                        "当前健康限制包含无法识别的信息，需要人工核对"));
                continue;
            }

            LocalDate startedOn = constraint.getStartedOn();
            LocalDate endedOn = constraint.getEndedOn();

            /*
             * 日期非法时，无法可靠判断是否覆盖计划区间。
             * 即使它表面上位于计划之外，也不能直接忽略。
             */
            if (startedOn != null
                    && endedOn != null
                    && endedOn.isBefore(startedOn)) {
                problems.add(new Problem(
                        "HEALTH_CONSTRAINT_PERIOD_INVALID",
                        "当前健康限制的结束日期早于开始日期，需要人工核对"));
                continue;
            }

            boolean overlaps = (startedOn == null
                    || !startedOn.isAfter(planEndsOn))
                    && (endedOn == null
                            || !endedOn.isBefore(planStartsOn));

            if (!overlaps) {
                continue;
            }

            result.add(new HealthConstraintSnapshot(
                    type,
                    constraint.getBodyPart(),
                    constraint.getSeverity(),
                    constraint.getDescription()));
        }

        return List.copyOf(result);
    }

    private Integer calculateAge(
            LocalDate birthDate,
            LocalDate targetDate) {
        if (birthDate == null || birthDate.isAfter(targetDate)) {
            return null;
        }

        return Period.between(birthDate, targetDate).getYears();
    }
}
