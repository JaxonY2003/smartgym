package com.jaxon.smart_gym.agent.internal.service;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest.WorkoutRevisionRef;
import com.jaxon.smart_gym.agent.internal.mapper.AgentStepMapper;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseRecheckResult;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRevisionDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRevisionDraft.Revision;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRevisionDraft.SaveMode;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementResolution;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanDayRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutPlanResponse;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutPlanResponse.WorkoutPlanDayResponse;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutPlanMapper;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class WorkoutPlanRevisionService {

    private static final Set<String> ALLOWED_STATUSES = Set.of("DRAFT", "ACTIVE", "PAUSED");

    private final WorkoutService workoutService;
    private final WorkoutPlanMapper planMapper;
    private final WorkoutPlanDraftValidator draftValidator;
    private final WorkoutExerciseCandidateLoader candidateLoader;
    private final AgentStepMapper stepMapper;
    private final JsonMapper jsonMapper;

    public record Source(WorkoutPlanResponse plan) {
    }

    /**
     * 根据当前登录用户读取原计划。
     * 只使用短只读事务，不在这个事务中调用模型。
     */
    @Transactional(readOnly = true)
    public Source loadSource(Long userId, WorkoutRevisionRef ref) {
        validateRef(ref);

        // getPlan 内部校验计划归属。
        WorkoutPlanResponse plan = workoutService.getPlan(userId, ref.planId());

        requireAvailable(plan);
        if (plan.supersededByPlanId() != null) throw conflict("WORKOUT_REVISION_SOURCE_CHANGED", "原计划已被新版替代，请打开最新版本");

        if (!Objects.equals(plan.version(), ref.planVersion())) {
            throw conflict(
                    "WORKOUT_REVISION_SOURCE_CHANGED",
                    "计划已经变化，请重新打开计划后再调整");
        }

        // 先确认原计划本身符合 Agent 草稿结构要求。
        // 缺少日期、训练目标或动作参数的旧计划，不能直接复制修订。
        try {
            draftValidator.validateStructure(asOriginalDraft(plan));
        } catch (BusinessException failure) {
            if ("AGENT_OUTPUT_INVALID".equals(failure.getCode())) {
                throw conflict(
                        "WORKOUT_REVISION_UNAVAILABLE",
                        "原计划信息不完整，请先补齐计划信息");
            }
            throw failure;
        }

        return new Source(plan);
    }

    /**
     * 固定输入的核心业务操作：
     * 将一个训练日从 from 移到 to。
     */
    public WorkoutPlanRevisionDraft buildDraft(
            Source source,
            int from,
            int to) {

        requireWeekday(from);
        requireWeekday(to);

        if (from == to) {
            throw conflict(
                    "WORKOUT_REVISION_NO_CHANGE",
                    "原训练日和目标训练日相同，没有需要保存的修改");
        }

        WorkoutPlanResponse base = source.plan();

        List<WorkoutPlanDayResponse> matches = base.days().stream()
                .filter(day -> Objects.equals(day.dayOfWeek(), from))
                .toList();

        if (matches.size() != 1) {
            throw conflict(
                    "WORKOUT_REVISION_DAY_NOT_FOUND",
                    "原计划中没有唯一对应的训练日，请重新选择");
        }

        boolean targetOccupied = base.days().stream()
                .anyMatch(day -> Objects.equals(day.dayOfWeek(), to));

        if (targetOccupied) {
            throw conflict(
                    "WORKOUT_REVISION_DAY_CONFLICT",
                    "目标星期已经安排训练，当前版本暂不支持合并或交换训练日");
        }

        WorkoutPlanDayResponse selectedDay = matches.getFirst();

        List<WorkoutPlanDayRequest> revisedDays = base.days().stream()
                .map(day -> copyDay(
                        day,
                        Objects.equals(day.id(), selectedDay.id())
                                ? to
                                : day.dayOfWeek()))
                .toList();

        WorkoutPlanCreateRequest revisedPlan = copyPlan(base, revisedDays);

        WorkoutPlanRevisionDraft draft = new WorkoutPlanRevisionDraft(
                revisedPlan,
                safeList(base.warnings()),
                safeList(base.assumptions()),
                new Revision(
                        base.id(),
                        base.version(),
                        selectedDay.id(),
                        from,
                        to,
                        base.canReviseInPlace() ? SaveMode.UPDATE_DRAFT : SaveMode.CREATE_REVISION));

        draftValidator.validateStructure(draft.asTrainingDraft());

        return draft;
    }

    /**
     * 注意：requirements 必须从修改后的计划构造。
     * 否则移动训练日后，trainingWeekdays 仍会保留旧星期。
     * 器械范围则继承原计划的结构化生成条件，避免将仅徒手改为档案器械。
     */
    @Transactional(readOnly = true)
    public WorkoutPlanRequirements requirements(
            Long userId, WorkoutPlanRevisionDraft draft) {

        WorkoutPlanCreateRequest plan = draft.workoutPlan();

        return new WorkoutPlanRequirements(
                plan.goal(),
                plan.startsOn(),
                plan.endsOn(),
                plan.durationWeeks(),
                plan.trainingDaysPerWeek(),
                plan.days().stream()
                        .mapToInt(WorkoutPlanDayRequest::estimatedMinutes)
                        .max()
                        .orElseThrow(),
                plan.days().stream()
                        .map(WorkoutPlanDayRequest::dayOfWeek)
                        .toList(),
                originalEquipmentScope(userId, draft.revision().basePlanId()));
    }

    private WorkoutPlanRequirements.EquipmentScope originalEquipmentScope(Long userId, long planId) {
        var snapshots = stepMapper.selectWorkoutRequirementsForPlan(userId, planId);
        // 手工计划和没有需求快照的旧计划沿用档案规则，不推断为徒手。
        if (snapshots.isEmpty()) {
            return WorkoutPlanRequirements.EquipmentScope.PROFILE;
        }
        if (snapshots.size() != 1) {
            throw invalidSourceRequirements();
        }
        try {
            var resolution = jsonMapper.readValue(
                    snapshots.getFirst().getOutputJson(), WorkoutRequirementResolution.class);
            if (resolution == null || !resolution.ready() || resolution.requirements() == null) {
                throw invalidSourceRequirements();
            }
            return resolution.requirements().equipmentScope();
        } catch (BusinessException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw invalidSourceRequirements();
        }
    }

    private BusinessException invalidSourceRequirements() {
        return conflict("WORKOUT_REVISION_UNAVAILABLE", "原计划的生成条件记录异常，请核对后重新生成计划");
    }

    /**
     * candidateLoader.recheckByIds 要求已有事务。
     * 这里用短只读事务包住，避免在编排层开启长事务。
     */
    @Transactional(readOnly = true)
    public WorkoutExerciseRecheckResult recheckCandidates(
            HealthCoachContext health,
            WorkoutPlanRequirements requirements,
            List<Long> exerciseIds) {

        return candidateLoader.recheckByIds(
                health,
                requirements,
                exerciseIds);
    }

    /**
     * 确认保存时调用。
     * 外层必须已经取得用户计划变更锁，并开启确认事务。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void verifySource(
            Long userId,
            WorkoutPlanRevisionDraft draft) {

        Revision revision = draft.revision();

        if (revision == null) {
            throw invalidStoredDraft();
        }

        // 使用当前读，避免确认事务中的旧一致性快照漏掉版本变化。
        var current = planMapper.selectRevisionSourceForUpdate(
                userId,
                revision.basePlanId());

        if (current == null
                || !Objects.equals(
                        current.getVersion(),
                        revision.basePlanVersion())
                || !ALLOWED_STATUSES.contains(current.getStatus())
                || current.getSupersededByPlanId() != null) {
            throw sourceChanged();
        }

        Source source;
        try {
            source = loadSource(
                    userId,
                    new WorkoutRevisionRef(
                            revision.basePlanId(),
                            revision.basePlanVersion()));
        } catch (BusinessException failure) {
            if (Set.of(
                    "PLAN_NOT_FOUND",
                    "WORKOUT_REVISION_SOURCE_CHANGED",
                    "WORKOUT_REVISION_UNAVAILABLE")
                    .contains(failure.getCode())) {
                throw sourceChanged();
            }
            throw failure;
        }

        // 根据原计划和保存的修改指令重新计算结果。
        // 这样不仅检查版本，还验证草稿确实只移动了指定训练日。
        WorkoutPlanRevisionDraft expected;
        try {
            expected = buildDraft(
                    source,
                    revision.beforeDayOfWeek(),
                    revision.afterDayOfWeek());
        } catch (BusinessException failure) {
            throw invalidStoredDraft();
        }

        // 旧快照缺少 saveMode，继续按当时“另存新版”的含义确认。
        if (revision.saveMode() == null) {
            expected = new WorkoutPlanRevisionDraft(expected.workoutPlan(), expected.warnings(), expected.assumptions(),
                    new Revision(revision.basePlanId(), revision.basePlanVersion(), revision.baseDayId(),
                            revision.beforeDayOfWeek(), revision.afterDayOfWeek()));
        } else if (expected.revision().saveMode() != revision.saveMode()) {
            throw sourceChanged();
        }
        if (!expected.equals(draft)) {
            throw invalidStoredDraft();
        }
    }

    /** 调用方已锁定来源并完成当前条件复核；资源和审计由确认事务一起提交。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long saveConfirmedRevision(Long userId, String runId, WorkoutPlanRevisionDraft draft) {
        var revision = draft.revision();
        var before = workoutService.getPlan(userId, revision.basePlanId());
        WorkoutPlanResponse saved;
        if (revision.effectiveSaveMode() == SaveMode.UPDATE_DRAFT) {
            saved = workoutService.moveConfirmedDraftDay(userId, runId, revision.basePlanId(),
                    revision.basePlanVersion(), revision.baseDayId(), revision.afterDayOfWeek());
        } else {
            saved = workoutService.createConfirmedAgentPlan(userId, runId,
                    draft.workoutPlan(), draft.warnings(), draft.assumptions());
            var newPlan = planMapper.selectById(saved.id());
            newPlan.setRevisionParentPlanId(before.id());
            newPlan.setRevisionRootPlanId(before.revisionRootPlanId() == null ? before.id() : before.revisionRootPlanId());
            planMapper.updateById(newPlan);
            saved = workoutService.getPlan(userId, saved.id());
        }
        planMapper.insertRevisionHistory(userId, runId, before.id(), saved.id(),
                revision.effectiveSaveMode().name(), jsonMapper.writeValueAsString(before), jsonMapper.writeValueAsString(saved));
        return saved.id();
    }

    private static WorkoutPlanDraft asOriginalDraft(
            WorkoutPlanResponse plan) {
        return new WorkoutPlanDraft(
                copyPlan(
                        plan,
                        plan.days().stream()
                                .map(day -> copyDay(day, day.dayOfWeek()))
                                .toList()),
                safeList(plan.warnings()),
                safeList(plan.assumptions()));
    }

    private static WorkoutPlanCreateRequest copyPlan(
            WorkoutPlanResponse base,
            List<WorkoutPlanDayRequest> days) {
        return new WorkoutPlanCreateRequest(
                base.name(),
                base.goal(),
                base.startsOn(),
                base.endsOn(),
                base.durationWeeks(),
                base.trainingDaysPerWeek(),
                days);
    }

    private static WorkoutPlanDayRequest copyDay(
            WorkoutPlanDayResponse day,
            Integer weekday) {

        return new WorkoutPlanDayRequest(
                weekday,
                day.title(),
                day.estimatedMinutes(),
                day.notes(),
                day.exercises().stream()
                        .map(row -> new WorkoutPlanExerciseRequest(
                                row.exerciseId(),
                                row.sets(),
                                row.targetRepsMin(),
                                row.targetRepsMax(),
                                row.targetWeightKg(),
                                row.restSeconds(),
                                row.tempo(),
                                row.notes()))
                        .toList());
    }

    private static List<String> safeList(List<String> values) {
        return values == null ? List.of() : List.copyOf(values);
    }

    private static void validateRef(WorkoutRevisionRef ref) {
        if (ref == null
                || ref.planId() == null || ref.planId() <= 0
                || ref.planVersion() == null || ref.planVersion() <= 0) {
            throw new BusinessException(
                    "VALIDATION_ERROR",
                    "计划 ID 和版本必须大于 0",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    private static void requireAvailable(WorkoutPlanResponse plan) {
        if (plan.version() == null
                || plan.status() == null
                || !ALLOWED_STATUSES.contains(plan.status())) {

            throw conflict(
                    "WORKOUT_REVISION_UNAVAILABLE",
                    "当前计划状态不支持修订");

        }
    }

    private static void requireWeekday(int weekday) {
        if (weekday < 1 || weekday > 7) {
            throw new BusinessException(
                    "VALIDATION_ERROR",
                    "星期必须为 1～7",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    private static BusinessException sourceChanged() {
        return conflict(
                "AGENT_CONFIRMATION_CONDITIONS_CHANGED",
                "原计划已经变化，请重新生成修订草稿");
    }

    private static BusinessException invalidStoredDraft() {
        return new BusinessException(
                "AGENT_DRAFT_INVALID",
                "已保存的修订草稿与修改指令不一致，暂时无法确认",
                HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private static BusinessException conflict(
            String code,
            String message) {
        return new BusinessException(code, message, HttpStatus.CONFLICT);
    }

}
