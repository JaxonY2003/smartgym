package com.jaxon.smart_gym.agent.internal.service;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.context.WorkoutConfirmationContextLoader;
import com.jaxon.smart_gym.agent.internal.model.WorkoutConfirmationContext;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseRecheckResult;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class WorkoutConfirmationRevalidator {

    public static final String CONDITIONS_CHANGED = "AGENT_CONFIRMATION_CONDITIONS_CHANGED";

    private final WorkoutCatalogLockService catalogLockService;
    private final WorkoutConfirmationContextLoader contextLoader;
    private final WorkoutExerciseCandidateLoader candidateLoader;

    /**
     * 仅用于首次接受草稿。
     *
     * 调用前，草稿必须已经通过原始需求与原始候选快照校验，
     * 并且调用方已经按“用户 → Run”顺序获得锁。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void revalidate(
            Long userId,
            WorkoutPlanDraft draft,
            WorkoutPlanRequirements requirements) {

        Objects.requireNonNull(draft, "draft 不能为空");
        Objects.requireNonNull(
                requirements,
                "requirements 不能为空");

        /*
         * 使用草稿中的全部动作。
         *
         * 同一动作出现在多个训练日时，只复核一次资格。
         * 不重新执行生成阶段的排序和 40 个候选截断。
         */
        List<Long> exerciseIds = draft.workoutPlan()
                .days()
                .stream()
                .flatMap(day -> day.exercises().stream())
                .map(WorkoutPlanExerciseRequest::exerciseId)
                .distinct()
                .sorted()
                .toList();

        if (exerciseIds.isEmpty()) {
            /*
             * 原始草稿校验通过后，不应该出现这种情况。
             * 这属于调用约定错误，不伪装成用户条件变化。
             */
            throw new IllegalArgumentException(
                    "已校验草稿必须至少包含一个动作");
        }

        /*
         * 必须在当前器械目录和动作目录读取之前获得共享锁。
         * 锁一直由外层确认事务持有。
         */
        catalogLockService.lockForConfirmation();

        WorkoutConfirmationContext current = contextLoader.load(userId, requirements);

        if (!current.problems().isEmpty()) {
            throw conditionsChanged(
                    current.problems().getFirst().message());
        }

        String medicalNotice = current.medicalNotice();

        if (medicalNotice != null
                && !medicalNotice.isBlank()) {
            throw conditionsChanged(
                    "当前档案包含医疗提示，需要人工核对后再确认计划");
        }

        WorkoutExerciseRecheckResult result = candidateLoader.recheckByIds(
                current.healthContext(),
                requirements,
                exerciseIds);

        if (result.allEligible()) {
            return;
        }

        if (result.status() == WorkoutExerciseRecheckResult.Status.CONTEXT_NOT_READY) {

            throw conditionsChanged(result.message());
        }

        String detail = result.excluded()
                .stream()
                .limit(5)
                .map(item -> "动作 " + item.exerciseId()
                        + "：" + item.reason())
                .collect(Collectors.joining("；"));

        throw conditionsChanged(
                "草稿中的部分动作已不符合当前条件，请调整条件或重新生成计划。"
                        + detail);
    }

    private BusinessException conditionsChanged(String message) {
        return new BusinessException(
                CONDITIONS_CHANGED,
                message,
                HttpStatus.CONFLICT);
    }
}
