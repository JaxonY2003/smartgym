package com.jaxon.smart_gym.agent.internal.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;

import com.jaxon.smart_gym.agent.internal.model.WorkoutAdjustmentDraft.SetSample;

import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest.WorkoutAdjustmentRef;
import com.jaxon.smart_gym.agent.internal.gateway.AgentModelGateway;
import com.jaxon.smart_gym.agent.internal.model.AgentPrompt;
import com.jaxon.smart_gym.agent.internal.model.WorkoutAdjustmentDraft;
import com.jaxon.smart_gym.agent.internal.model.WorkoutExerciseRecheckResult;
import com.jaxon.smart_gym.agent.internal.model.WorkoutAdjustmentDraft.Adjustment;
import com.jaxon.smart_gym.agent.internal.model.WorkoutAdjustmentDraft.Change;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanDayRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutPlanResponse;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutPlanResponse.WorkoutPlanDayResponse;
import com.jaxon.smart_gym.workout.internal.dto.response.WorkoutSessionResponse;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;

import tools.jackson.databind.json.JsonMapper;

@Service
public class WorkoutAdjustmentService {

    private final WorkoutService workoutService;
    private final WorkoutExerciseCandidateLoader candidateLoader;
    private final AgentModelGateway gateway;
    private final JsonMapper jsonMapper;
    private final boolean modelEnabled;

    public WorkoutAdjustmentService(
            WorkoutService workoutService,
            WorkoutExerciseCandidateLoader candidateLoader,
            AgentModelGateway gateway,
            JsonMapper jsonMapper,
            @Value("${smartgym.agent.workout-adjustment.model-enabled:false}") boolean modelEnabled) {
        this.workoutService = workoutService;
        this.candidateLoader = candidateLoader;
        this.gateway = gateway;
        this.jsonMapper = jsonMapper;
        this.modelEnabled = modelEnabled;
    }

    public record Source(
            WorkoutSessionResponse session,
            long feedbackId,
            WorkoutPlanResponse plan,
            WorkoutPlanDayResponse day,
            List<WorkoutSessionResponse> recentSessions) {
    }

    private record Choice(
            int option,
            int plannedSets,
            List<SetSample> history,
            int belowTargetCount) {
    }

    private record ModelChoice(
            int option,
            int plannedSets,
            int belowTargetCount) {
    }

    public record Proposal(Integer option) {
    }

    @Transactional(readOnly = true)
    public Source loadSource(Long userId, WorkoutAdjustmentRef ref, LocalDate date) {
        var source = readSource(workoutService, userId, ref);
        var plan = source.plan();

        if (plan.startsOn() == null || plan.endsOn() == null
                || plan.durationWeeks() == null || plan.durationWeeks() < 1
                || plan.trainingDaysPerWeek() == null
                || plan.goal() == null
                || date.isAfter(plan.endsOn())
                || plan.days().isEmpty()
                || plan.days().stream().anyMatch(day -> day.dayOfWeek() == null
                        || day.estimatedMinutes() == null
                        || day.estimatedMinutes() < 1)) {
            throw conflict("WORKOUT_ADJUSTMENT_UNAVAILABLE",
                    "原计划缺少完整的日期、目标或训练日安排，暂不能生成调整草稿");
        }
        var recentSessions = workoutService.listRecentCompletedForAdjustment(
                userId, source.session());

        return new Source(
                source.session(),
                source.feedbackId(),
                source.plan(),
                source.day(),
                recentSessions);
    }

    private static Source readSource(
            WorkoutService workouts, Long userId, WorkoutAdjustmentRef ref) {

        var session = workouts.getSession(userId, ref.sessionId());
        if (!"COMPLETED".equals(session.status())
                || session.planId() == null || session.planDayId() == null) {
            throw conflict("WORKOUT_ADJUSTMENT_UNAVAILABLE",
                    "请选择已完成且关联训练计划的记录");
        }

        // WorkoutService 保证反馈按时间、ID 倒序返回。
        var feedback = session.feedback().stream().findFirst()
                .filter(item -> Objects.equals(item.id(), ref.feedbackId()))
                .filter(item -> Boolean.TRUE.equals(item.shouldAdjustNextPlan()))
                .orElseThrow(() -> conflict("WORKOUT_ADJUSTMENT_UNAVAILABLE",
                        "请选择该次训练最新且勾选了调整意愿的反馈"));

        // 首版的产品策略。明确的疼痛反馈交由人工判断。
        if (reportedPain(session.painLevel()) || reportedPain(feedback.painLevel())) {
            throw conflict("SAFETY_BLOCKED", "这条记录含疼痛反馈，需要先核对情况");
        }

        var plan = workouts.getPlan(userId, session.planId());
        if (!"ACTIVE".equals(plan.status())) {
            throw conflict("WORKOUT_ADJUSTMENT_UNAVAILABLE",
                    "这条训练记录对应的计划已不在执行");
        }

        var day = plan.days().stream()
                .filter(item -> Objects.equals(item.id(), session.planDayId()))
                .findFirst()
                .orElseThrow(() -> conflict("WORKOUT_ADJUSTMENT_UNAVAILABLE",
                        "原计划中找不到对应的训练日"));

        return new Source(session, feedback.id(), plan, day, List.of());
    }

    /** 生成草稿在事务外编排，仅在复核目录时开启短只读事务。 */
    @Transactional(readOnly = true)
    public WorkoutExerciseRecheckResult recheckCandidates(
            HealthCoachContext context, WorkoutPlanRequirements requirements, List<Long> exerciseIds) {
        return candidateLoader.recheckByIds(context, requirements, exerciseIds);
    }

    public WorkoutPlanRequirements requirements(Source source) {
        var plan = source.plan();
        return new WorkoutPlanRequirements(
                plan.goal(),
                plan.startsOn(),
                plan.endsOn(),
                plan.durationWeeks(),
                plan.trainingDaysPerWeek(),
                plan.days().stream()
                        .mapToInt(WorkoutPlanDayResponse::estimatedMinutes)
                        .max().orElseThrow(),
                plan.days().stream().map(WorkoutPlanDayResponse::dayOfWeek).toList(),
                WorkoutPlanRequirements.EquipmentScope.PROFILE);
    }

    private List<Choice> proposalChoices(Source source) {
        var exercises = source.day().exercises();
        var choices = new ArrayList<Choice>();
        boolean hasSupportedExercise = false;
        boolean hasComparableHistory = false;

        for (int index = 0; index < exercises.size(); index++) {
            var exercise = exercises.get(index);

            long occurrences = exercises.stream()
                    .filter(row -> Objects.equals(row.exerciseId(), exercise.exerciseId()))
                    .count();

            if (occurrences != 1 || exercise.sets() == null
                    || exercise.sets() < 2 || exercise.restSeconds() == null) {
                continue;
            }
            hasSupportedExercise = true;

            var history = historyForExercise(source.recentSessions(), exercise.exerciseId());
            if (history.size() != 3) {
                continue;
            }
            hasComparableHistory = true;

            int belowTargetCount = (int) history.stream()
                    .filter(sample -> sample.completedSets() < exercise.sets())
                    .count();

            if (belowTargetCount >= 2) {
                choices.add(new Choice(
                        index + 1, exercise.sets(), history, belowTargetCount));
            }
        }

        if (hasSupportedExercise && !hasComparableHistory) {
            throw conflict("WORKOUT_ADJUSTMENT_INSUFFICIENT_HISTORY",
                    "需要在同一计划、同一训练日积累三次可比较的动作组记录");
        }
        if (choices.isEmpty()) {
            throw conflict("WORKOUT_ADJUSTMENT_NO_CHANGE",
                    "当前训练记录和计划没有符合组数调整条件的动作");
        }

        choices.sort(Comparator.comparingInt(Choice::belowTargetCount)
                .reversed()
                .thenComparingInt(Choice::option));

        return List.copyOf(choices);
    }

    private static List<SetSample> historyForExercise(
            List<WorkoutSessionResponse> recentSessions, Long exerciseId) {

        if (recentSessions.size() != 3) {
            return List.of();
        }

        var history = new ArrayList<SetSample>(3);
        for (var session : recentSessions.reversed()) {
            var recordedSets = session.sets().stream()
                    .filter(set -> Objects.equals(set.exerciseId(), exerciseId))
                    .toList();

            if (recordedSets.isEmpty()) {
                return List.of();
            }

            int completedSets = (int) recordedSets.stream()
                    .filter(set -> Boolean.TRUE.equals(set.completed()))
                    .map(WorkoutSessionResponse.WorkoutSetResponse::setIndex)
                    .distinct()
                    .count();

            history.add(new SetSample(session.id(), completedSets));
        }
        return List.copyOf(history);
    }

    public WorkoutAdjustmentDraft buildDraft(Source source) {
        var choices = proposalChoices(source);
        var proposal = propose(choices);

        if (proposal == null || proposal.option() == null) {
            throw invalidOutput();
        }

        var choice = choices.stream()
                .filter(item -> item.option() == proposal.option())
                .findFirst()
                .orElseThrow(WorkoutAdjustmentService::invalidOutput);

        var exercise = source.day().exercises().get(choice.option() - 1);
        var anchorSample = choice.history().getLast();

        var change = new Change(
                exercise.id(),
                exercise.exerciseId(),
                exercise.exerciseName(),
                exercise.sets(),
                exercise.sets() - 1,
                exercise.restSeconds(),
                exercise.restSeconds(),
                anchorSample.completedSets(),
                choice.history());

        var base = source.plan();
        var days = base.days().stream()
                .map(day -> new WorkoutPlanDayRequest(
                        day.dayOfWeek(),
                        day.title(),
                        day.estimatedMinutes(),
                        day.notes(),
                        day.exercises().stream().map(row -> {
                            boolean changed = Objects.equals(day.id(), source.day().id())
                                    && Objects.equals(row.id(), exercise.id());

                            return new WorkoutPlanExerciseRequest(
                                    row.exerciseId(),
                                    changed ? change.afterSets() : row.sets(),
                                    row.targetRepsMin(),
                                    row.targetRepsMax(),
                                    row.targetWeightKg(),
                                    row.restSeconds(),
                                    row.tempo(),
                                    row.notes());
                        }).toList()))
                .toList();

        var plan = new WorkoutPlanCreateRequest(
                "训练调整 · " + base.id(),
                base.goal(),
                base.startsOn(),
                base.endsOn(),
                base.durationWeeks(),
                base.trainingDaysPerWeek(),
                days);

        var adjustment = new Adjustment(
                source.session().id(),
                source.feedbackId(),
                base.id(),
                base.version(),
                source.day().id(),
                List.of(change));

        return new WorkoutAdjustmentDraft(
                plan,
                List.of(),
                List.of("使用所选训练及此前同一训练日的记录，按当前计划目标组数比较。"),
                adjustment);
    }

    private Proposal propose(List<Choice> choices) {
        if (!modelEnabled || choices.size() == 1) {
            return new Proposal(choices.getFirst().option());
        }

        var options = choices.stream()
                .map(choice -> new ModelChoice(
                        choice.option(), choice.plannedSets(), choice.belowTargetCount()))
                .toList();

        var prompt = new AgentPrompt("""
                从服务端提供的训练调整候选中选择一项。
                优先选择三次训练中未达到计划组数次数最多的选项。
                只返回候选列表中的 option 编号。
                """, jsonMapper.writeValueAsString(options), List.of(), null);

        return gateway.generateStructured(prompt, Proposal.class);
    }

    /**
     * 由现有确认事务调用。该事务已经取得用户计划变更锁。
     */
    public static void verifySource(
            WorkoutService workouts, Long userId, Adjustment adjustment) {

        final Source current;
        try {
            current = readSource(workouts, userId, new WorkoutAdjustmentRef(
                    adjustment.sessionId(), adjustment.feedbackId()));
        } catch (BusinessException failure) {
            switch (failure.getCode()) {
                case "PLAN_NOT_FOUND", "SESSION_NOT_FOUND",
                        "WORKOUT_ADJUSTMENT_UNAVAILABLE", "SAFETY_BLOCKED" ->
                    throw sourceChanged();
                default -> throw failure;
            }
        }

        if (!Objects.equals(current.plan().id(), adjustment.basePlanId())
                || !Objects.equals(current.plan().version(), adjustment.basePlanVersion())
                || !Objects.equals(current.day().id(), adjustment.baseDayId())) {
            throw sourceChanged();
        }
    }

    private static boolean reportedPain(Integer level) {
        return level != null && level > 0;
    }

    private static BusinessException invalidOutput() {
        return new BusinessException("AGENT_OUTPUT_INVALID",
                "调整建议超出了允许范围", HttpStatus.UNPROCESSABLE_CONTENT);
    }

    private static BusinessException sourceChanged() {
        return conflict("AGENT_CONFIRMATION_CONDITIONS_CHANGED",
                "原计划或训练反馈已经变化，请重新生成调整草稿");
    }

    private static BusinessException conflict(String code, String message) {
        return new BusinessException(code, message, HttpStatus.CONFLICT);
    }

}
