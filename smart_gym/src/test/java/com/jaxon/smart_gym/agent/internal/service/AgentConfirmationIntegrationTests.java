package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.controller.AgentConfirmationController;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext;
import com.jaxon.smart_gym.agent.internal.context.WorkoutConfirmationContextLoader;
import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunRequest;
import com.jaxon.smart_gym.agent.internal.dto.ConfirmRunResponse;
import com.jaxon.smart_gym.agent.internal.dto.SendMessageRequest.WorkoutRevisionRef;
import com.jaxon.smart_gym.agent.internal.mapper.AgentStepMapper;
import com.jaxon.smart_gym.agent.internal.mapper.AgentRunMapper;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.model.WorkoutPlanRequirements.EquipmentScope;
import com.jaxon.smart_gym.agent.internal.service.AgentConfirmationService.Outcome;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.nutrition.internal.service.NutritionService;
import com.jaxon.smart_gym.nutrition.internal.service.MealPlanService;
import com.jaxon.smart_gym.profile.internal.mapper.MemberProfileMapper;
import com.jaxon.smart_gym.profile.internal.dto.HealthConstraintCommand;
import com.jaxon.smart_gym.profile.internal.dto.request.ReplaceUserEquipmentRequest;
import com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService;
import com.jaxon.smart_gym.profile.internal.service.HealthProfileService;
import com.jaxon.smart_gym.profile.internal.service.UserEquipmentService;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.*;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutPlanMapper;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real Spring proxies, MyBatis and disposable MySQL; no model or development
 * database.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringJUnitConfig(AgentConfirmationIntegrationTests.TestConfiguration.class)
class AgentConfirmationIntegrationTests {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("agent_confirmation_test").withCommand("--skip-log-bin");
    static final Instant NOW = Instant.parse("2026-11-13T08:00:00Z");
    static final LocalDate START = LocalDate.of(2026, 11, 16);
    static final List<String> WARNINGS = List.of("未设置目标负重");
    static final List<String> ASSUMPTIONS = List.of("采用一周徒手训练模板");

    @Autowired
    AgentConfirmationService service;
    @Autowired
    AgentConversationService conversations;
    @Autowired
    AgentConfirmationIdempotencyService idempotency;
    @Autowired
    ConfirmationRequestFingerprint fingerprint;
    @Autowired
    WorkoutService workout;
    @Autowired
    WorkoutPlanMapper plans;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JsonMapper json;
    @Autowired
    MutableClock clock;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    ApplicationContext context;
    @Autowired
    WorkoutCatalogLockService catalogLocks;
    @Autowired
    WorkoutConfirmationContextLoader confirmationContext;
    @Autowired
    WorkoutConfirmationRevalidator revalidator;
    @Autowired
    HealthProfileService profiles;
    @Autowired
    UserEquipmentService userEquipment;
    @Autowired
    AvoidedExerciseService avoidedExercises;
    @Autowired
    WorkoutExerciseCandidateLoader candidateLoader;
    @Autowired
    WorkoutPlanRevisionService revisions;
    Long user;
    String run;

    @BeforeEach
    void setUp() {
        clock.set(NOW);
        for (String trigger : List.of("fail_confirm_detail", "fail_confirm_run", "fail_confirm_audit",
                "fail_idempotency_complete")) {
            jdbc.execute("DROP TRIGGER IF EXISTS " + trigger);
        }
        user = createUser();
        String conversation = "conv_" + UUID.randomUUID();
        run = "run_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES (?,?,'确认事务验收')", conversation, user);
        jdbc.update("""
                INSERT INTO agent_run(id,conversation_id,user_id,status,draft_type,draft_json,
                  draft_expires_at,confirmation_status,total_duration_ms)
                VALUES (?,?,?,'WAITING_CONFIRMATION','WORKOUT_PLAN',?,?,'PENDING',1234)
                """, run, conversation, user, json.writeValueAsString(draft(1L)), utc(NOW.plusSeconds(1800)));
        step(1, "RESOLVE_WORKOUT_REQUIREMENTS", WorkoutRequirementResolution.ready(requirements(), ASSUMPTIONS));
        step(2, "LOAD_WORKOUT_CANDIDATES", selection(1L));
    }

    @AfterEach
    void removeFaults() {
        for (String trigger : List.of("fail_confirm_detail", "fail_confirm_run", "fail_confirm_audit",
                "fail_idempotency_complete")) {
            jdbc.execute("DROP TRIGGER IF EXISTS " + trigger);
        }
        jdbc.update("UPDATE exercise SET status='ACTIVE', agent_plan_eligible=1, difficulty='BEGINNER' WHERE id=1");
    }

    @Test
    void unconfiguredBodyweightPlanCanMoveDayConfirmAndBeRevisedAgain() {
        assertFalse(userEquipment.getConfiguration(user).configured());
        long originalId = decide(true).data().createdResources().getFirst().id();
        var source = revisions.loadSource(user, new WorkoutRevisionRef(originalId, 1));
        var revision = revisions.buildDraft(source, 3, 4);
        var requirements = revisions.requirements(user, revision);
        assertEquals(EquipmentScope.BODYWEIGHT_ONLY, requirements.equipmentScope());
        assertEquals(List.of(1, 4, 5), requirements.trainingWeekdays());
        var recheck = realRevisionRecheck(revision, requirements);
        assertTrue(recheck.allEligible(), recheck::message);
        persistRevisionRun(revision, requirements, recheck);
        long revisedId = decide(true).data().createdResources().getFirst().id();
        assertEquals(List.of(1, 4, 5), workout.getPlan(user, revisedId).days().stream().map(day -> day.dayOfWeek()).toList());
        assertEquals(originalId, revisedId);
        assertEquals(1, userPlanCount());
        assertEquals(2, workout.getPlan(user, originalId).version());
        assertEquals(1, count("SELECT COUNT(*) FROM workout_plan_revision_history WHERE run_id=? AND save_mode='UPDATE_DRAFT'", run));
        assertEquals(3, jdbc.queryForObject("SELECT JSON_EXTRACT(before_json,'$.days[1].dayOfWeek') FROM workout_plan_revision_history WHERE run_id=?", Integer.class, run));
        assertEquals(4, jdbc.queryForObject("SELECT JSON_EXTRACT(after_json,'$.days[1].dayOfWeek') FROM workout_plan_revision_history WHERE run_id=?", Integer.class, run));
        assertEquals("DRAFT", workout.getPlan(user, revisedId).status());
        assertFalse(userEquipment.getConfiguration(user).configured());
        var next = revisions.buildDraft(revisions.loadSource(user,
                new WorkoutRevisionRef(revisedId, 2)), 4, 6);
        assertEquals(EquipmentScope.BODYWEIGHT_ONLY, revisions.requirements(user, next).equipmentScope());
        assertEquals(List.of(1, 6, 5), revisions.requirements(user, next).trainingWeekdays());
    }

    @Test
    void profileRevisionStillRequiresEquipmentConfiguration() {
        prepareEquipmentDraft();
        long planId = decide(true).data().createdResources().getFirst().id();
        jdbc.update("DELETE FROM user_equipment_config WHERE user_id=?", user);
        var revision = revisions.buildDraft(revisions.loadSource(user,
                new WorkoutRevisionRef(planId, 1)), 3, 4);
        var requirements = revisions.requirements(user, revision);
        assertEquals(EquipmentScope.PROFILE, requirements.equipmentScope());
        var recheck = realRevisionRecheck(revision, requirements);
        assertEquals(WorkoutExerciseRecheckResult.Status.CONTEXT_NOT_READY, recheck.status());
        assertTrue(recheck.message().contains("配置可用器械"));
    }

    @Test
    void profileRevisionRejectsInsufficientEquipmentAndConfirmationRechecksIt() {
        prepareEquipmentDraft();
        long planId = decide(true).data().createdResources().getFirst().id();
        var revision = revisions.buildDraft(revisions.loadSource(user,
                new WorkoutRevisionRef(planId, 1)), 3, 4);
        var requirements = revisions.requirements(user, revision);
        assertEquals(EquipmentScope.PROFILE, requirements.equipmentScope());
        var eligible = realRevisionRecheck(revision, requirements);
        assertTrue(eligible.allEligible());
        persistRevisionRun(revision, requirements, eligible);
        userEquipment.replaceConfiguration(user, new ReplaceUserEquipmentRequest(List.of()));
        var rejected = realRevisionRecheck(revision, requirements);
        assertEquals(WorkoutExerciseRecheckResult.Status.EXERCISES_REJECTED, rejected.status());
        assertEquals("EQUIPMENT_NOT_USABLE", rejected.excluded().getFirst().reasonCode());
        assertTrue(rejected.excluded().getFirst().reason().contains("数量不足"));
        long before = userPlanCount();
        assertBusiness("AGENT_CONFIRMATION_CONDITIONS_CHANGED", HttpStatus.CONFLICT, () -> decide(true));
        assertEquals(before, userPlanCount());
        assertEquals(0, count("SELECT COUNT(*) FROM workout_plan WHERE confirmed_run_id=?", run));
    }

    @Test
    void originalRequirementsLookupDoesNotExposeOtherUsersPlan() {
        long planId = decide(true).data().createdResources().getFirst().id();
        var mapper = context.getBean(AgentStepMapper.class);
        assertEquals(1, mapper.selectWorkoutRequirementsForPlan(user, planId).size());
        assertTrue(mapper.selectWorkoutRequirementsForPlan(createUser(), planId).isEmpty());
    }

    @Test
    void activeRevisionCreatesLinkedDraftThenActivationMovesOldVersionToHistory() {
        long baseId = decide(true).data().createdResources().getFirst().id();
        var active = workout.activatePlan(user, baseId);
        var baseDayId = active.days().getFirst().id();
        jdbc.update("INSERT INTO workout_session(user_id,plan_id,plan_day_id,started_at,status) VALUES (?,?,?,?,'COMPLETED')",
                user, baseId, baseDayId, utc(NOW));
        var revision = prepareRevisionPreview(baseId, 3, 4);
        assertEquals(WorkoutPlanRevisionDraft.SaveMode.CREATE_REVISION, revision.revision().saveMode());
        long newId = decide(true).data().createdResources().getFirst().id();
        assertNotEquals(baseId, newId);
        assertEquals(baseId, workout.getPlan(user,newId).revisionParentPlanId());
        assertEquals(baseId, workout.getPlan(user,newId).revisionRootPlanId());
        assertEquals(List.of(1,3,5), workout.getPlan(user,baseId).days().stream().map(day->day.dayOfWeek()).toList());
        assertEquals(2, workout.listPlans(user,null,"CURRENT",1,20).total());
        workout.activatePlan(user,newId);
        assertEquals("PAUSED", workout.getPlan(user,baseId).status());
        assertEquals(newId, workout.getPlan(user,baseId).supersededByPlanId());
        assertEquals(List.of(newId), workout.listPlans(user,null,"CURRENT",1,20).items().stream().map(plan->plan.id()).toList());
        assertEquals(List.of(baseId), workout.listPlans(user,null,"HISTORY",1,20).items().stream().map(plan->plan.id()).toList());
        assertEquals(2, workout.listPlans(user,null,"ALL",1,20).total());
        assertEquals(baseDayId, jdbc.queryForObject("SELECT plan_day_id FROM workout_session WHERE plan_id=?",Long.class,baseId));
        assertBusiness("WORKOUT_PLAN_SUPERSEDED",HttpStatus.CONFLICT,()->workout.activatePlan(user,baseId));
        assertBusiness("WORKOUT_PLAN_SUPERSEDED",HttpStatus.CONFLICT,()->workout.updatePlan(user,baseId,
                new com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanUpdateRequest(null,null,"ACTIVE",null,null,null,null)));
    }

    @Test
    void usedDraftAndPreviouslyActivatedDraftAreNeverOverwritten() {
        long baseId = decide(true).data().createdResources().getFirst().id();
        var original = workout.getPlan(user,baseId);
        jdbc.update("INSERT INTO workout_session(user_id,plan_id,plan_day_id,started_at,status) VALUES (?,?,?,?,'IN_PROGRESS')",
                user,baseId,original.days().getFirst().id(),utc(NOW));
        assertFalse(workout.getPlan(user,baseId).canReviseInPlace());
        var revision = prepareRevisionPreview(baseId,3,4);
        assertEquals(WorkoutPlanRevisionDraft.SaveMode.CREATE_REVISION,revision.revision().saveMode());
        assertNotEquals(baseId,decide(true).data().createdResources().getFirst().id());
        assertEquals(original.days(),workout.getPlan(user,baseId).days());
        workout.activatePlan(user,baseId);
        jdbc.update("UPDATE workout_plan SET status='DRAFT' WHERE id=?",baseId);
        jdbc.update("DELETE FROM workout_session WHERE plan_id=?",baseId);
        assertFalse(workout.getPlan(user,baseId).canReviseInPlace());
    }

    @Test
    void updatingDraftIsAtomicAndBothCreationAndRevisionConfirmationsStayIdempotent() {
        String creationRun = run;
        long baseId = decide(true).data().createdResources().getFirst().id();
        var before = workout.getPlan(user,baseId);
        prepareRevisionPreview(baseId,3,4);
        installFault("RUN");
        assertThrows(DataAccessException.class,()->decide(true));
        assertEquals(before.days(),workout.getPlan(user,baseId).days());
        assertEquals(before.version(),workout.getPlan(user,baseId).version());
        assertEquals(0,count("SELECT COUNT(*) FROM workout_plan_revision_history WHERE run_id=?",run));
        jdbc.execute("DROP TRIGGER fail_confirm_run");
        var saved = decide(true);
        assertEquals(baseId,saved.data().createdResources().getFirst().id());
        assertEquals(saved,decide(true));
        var recovered = service.decide(user,run,request(true),"key-recover-revision","tr_test");
        assertEquals(baseId,recovered.data().createdResources().getFirst().id());
        var originalReplay = service.decide(user,creationRun,request(true),"key-recover-creation","tr_test");
        assertEquals(baseId,originalReplay.data().createdResources().getFirst().id());
        assertEquals(2,workout.getPlan(user,baseId).version());
        assertEquals(1,count("SELECT COUNT(*) FROM workout_plan_revision_history WHERE run_id=?",run));
        assertEquals(before.days().stream().map(day->day.id()).toList(),workout.getPlan(user,baseId).days().stream().map(day->day.id()).toList());
    }

    @Test
    void activationAfterDraftPreviewRequiresRegenerationInsteadOfChangingSaveMode() {
        long baseId=decide(true).data().createdResources().getFirst().id();
        prepareRevisionPreview(baseId,3,4);
        workout.activatePlan(user,baseId);
        assertBusiness("AGENT_CONFIRMATION_CONDITIONS_CHANGED",HttpStatus.CONFLICT,()->decide(true));
        assertEquals(1,userPlanCount());
        assertEquals(0,count("SELECT COUNT(*) FROM workout_plan_revision_history WHERE run_id=?",run));
    }

    @Test
    void legacyRevisionWithoutSaveModeStillCreatesSeparatePlan() {
        long baseId=decide(true).data().createdResources().getFirst().id();
        prepareRevisionPreview(baseId,3,4);
        jdbc.update("UPDATE agent_run SET draft_json=JSON_REMOVE(draft_json,'$.revision.saveMode') WHERE id=?",run);
        long newId=decide(true).data().createdResources().getFirst().id();
        assertNotEquals(baseId,newId);
        assertEquals(1,workout.getPlan(user,baseId).version());
        assertEquals(baseId,workout.getPlan(user,newId).revisionParentPlanId());
    }

    @Test
    void draftUpdateDoesNotCrossUserBoundary() {
        long baseId=decide(true).data().createdResources().getFirst().id();
        prepareRevisionPreview(baseId,3,4);
        assertBusiness("RESOURCE_NOT_FOUND",HttpStatus.NOT_FOUND,()->service.decide(createUser(),run,request(true),"other-user","tr_test"));
        assertEquals(1,workout.getPlan(user,baseId).version());
        assertEquals(0,count("SELECT COUNT(*) FROM workout_plan_revision_history WHERE run_id=?",run));
    }

    private WorkoutPlanRevisionDraft prepareRevisionPreview(long planId,int from,int to) {
        var plan=workout.getPlan(user,planId);
        var revision=revisions.buildDraft(revisions.loadSource(user,new WorkoutRevisionRef(planId,plan.version())),from,to);
        var requirements=revisions.requirements(user,revision);
        var recheck=realRevisionRecheck(revision,requirements);
        assertTrue(recheck.allEligible(),recheck::message);
        persistRevisionRun(revision,requirements,recheck);
        return revision;
    }

    private WorkoutExerciseRecheckResult realRevisionRecheck(WorkoutPlanRevisionDraft revision,
            WorkoutPlanRequirements requirements) {
        return readCommittedTransaction().execute(tx -> {
            var current = confirmationContext.load(user, requirements);
            assertTrue(current.problems().isEmpty());
            var ids = revision.workoutPlan().days().stream().flatMap(day -> day.exercises().stream())
                    .map(WorkoutPlanExerciseRequest::exerciseId).distinct().toList();
            return revisions.recheckCandidates(current.healthContext(), requirements, ids);
        });
    }

    private void persistRevisionRun(WorkoutPlanRevisionDraft revision, WorkoutPlanRequirements requirements,
            WorkoutExerciseRecheckResult recheck) {
        String conversation = jdbc.queryForObject("SELECT conversation_id FROM agent_run WHERE id=?", String.class, run);
        run = "run_" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO agent_run(id,conversation_id,user_id,status,draft_type,draft_json,
                  draft_expires_at,confirmation_status,total_duration_ms)
                VALUES (?,?,?,'WAITING_CONFIRMATION','WORKOUT_PLAN',?,?,'PENDING',1234)
                """, run, conversation, user, json.writeValueAsString(revision), utc(NOW.plusSeconds(1800)));
        step(1, "RESOLVE_WORKOUT_REQUIREMENTS", WorkoutRequirementResolution.ready(requirements, List.of()));
        step(2, "LOAD_WORKOUT_CANDIDATES", new WorkoutCandidateSelection(
                WorkoutCandidateSelection.Status.READY, recheck.candidates(), List.of(), null));
    }

    @Test
    void archivedDraftCanBeConfirmedAfterRestoreAndDeletingChatKeepsSavedPlan() {
        String conversation = jdbc.queryForObject("SELECT conversation_id FROM agent_run WHERE id=?", String.class, run);
        var before = snapshot();
        conversations.updateStatus(user, conversation, AgentConversationStatus.ARCHIVED);
        assertBusiness("AGENT_CONVERSATION_ARCHIVED", HttpStatus.CONFLICT, () -> decide(true));
        assertEquals(before, snapshot());

        conversations.updateStatus(user, conversation, AgentConversationStatus.ACTIVE);
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
        var saved = snapshot();
        conversations.delete(user, conversation);
        assertBusiness("RESOURCE_NOT_FOUND", HttpStatus.NOT_FOUND, () -> decide(true));
        assertEquals(saved, snapshot());
    }

    @Test
    void confirmsPreferenceAndReplaysHistoricalDecisionAfterRemoval() {
        savePreferenceDraft(1L);
        Long otherMember = createUser();
        assertBusiness("RESOURCE_NOT_FOUND", HttpStatus.NOT_FOUND,
                () -> service.decide(otherMember, run, preferenceDecision(true), "foreign-key", "trace"));
        // 会员也可以在确认之前从偏好接口保存同一动作。
        avoidedExercises.add(user, 1L);

        var confirmed = decidePreference(true, "preference-original");
        assertEquals(HttpStatus.OK, confirmed.httpStatus());
        assertEquals(List.of(new ConfirmRunResponse.CreatedResource(AgentDraftType.EXERCISE_PREFERENCE, 1L)),
                confirmed.data().createdResources());
        assertEquals(Set.of(1L), avoidedExercises.listAvoidedExerciseIds(user));
        assertTrue(avoidedExercises.listAvoidedExerciseIds(otherMember).isEmpty());
        assertState("CONFIRMED", "CONFIRMED", true);

        avoidedExercises.remove(user, 1L);
        assertEquals(confirmed, decidePreference(true, "preference-original"));
        assertEquals(confirmed, decidePreference(true, "preference-new-key"));
        assertBusiness("AGENT_CONFIRMATION_CONFLICT", HttpStatus.CONFLICT,
                () -> decidePreference(false, "opposite-decision"));
        assertTrue(avoidedExercises.listAvoidedExerciseIds(user).isEmpty());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
        assertEquals(0L, userPlanCount());
    }

    @Test
    void rejectsPreferenceWithoutSavingIt() {
        savePreferenceDraft(1L);
        var rejected = decidePreference(false, "reject-preference");
        assertEquals(HttpStatus.OK, rejected.httpStatus());
        assertTrue(rejected.data().createdResources().isEmpty());
        assertState("REJECTED", "REJECTED", true);
        assertEquals(rejected, decidePreference(false, "reject-preference-again"));
        assertTrue(avoidedExercises.listAvoidedExerciseIds(user).isEmpty());
    }

    @Test
    void expiresPreferenceWithoutSavingIt() {
        savePreferenceDraft(1L);
        clock.set(NOW.plusSeconds(1800));
        var expired = decidePreference(true, "expired-preference");
        assertEquals(HttpStatus.CONFLICT, expired.httpStatus());
        assertEquals("AGENT_DRAFT_EXPIRED", expired.code());
        assertTrue(expired.data().createdResources().isEmpty());
        assertState("COMPLETED", "EXPIRED", true);
        assertTrue(avoidedExercises.listAvoidedExerciseIds(user).isEmpty());
    }

    @Test
    void rollsBackPreferenceWhenConfirmationAuditFails() {
        savePreferenceDraft(1L);
        installFault("AUDIT");
        assertThrows(DataAccessException.class, () -> decidePreference(true, "preference-rollback"));
        assertPendingUnchanged();
        assertTrue(avoidedExercises.listAvoidedExerciseIds(user).isEmpty());

        jdbc.execute("DROP TRIGGER fail_confirm_audit");
        assertEquals(HttpStatus.OK, decidePreference(true, "preference-rollback").httpStatus());
        assertEquals(Set.of(1L), avoidedExercises.listAvoidedExerciseIds(user));
    }

    @Test
    void rejectsMissingExerciseAndLeavesDraftPending() {
        savePreferenceDraft(Long.MAX_VALUE);
        assertBusiness("EXERCISE_NOT_FOUND", HttpStatus.NOT_FOUND,
                () -> decidePreference(true, "removed-exercise"));
        assertPendingUnchanged();
        assertTrue(avoidedExercises.listAvoidedExerciseIds(user).isEmpty());
    }

    private void savePreferenceDraft(long exerciseId) {
        var draft = Map.of("exercisePreference", new ExercisePreferenceDraft(exerciseId, "验收动作"));
        jdbc.update("UPDATE agent_run SET draft_type=?, draft_json=? WHERE id=?",
                "EXERCISE_PREFERENCE", json.writeValueAsString(draft), run);
    }

    private ConfirmRunRequest preferenceDecision(boolean accepted) {
        return new ConfirmRunRequest(accepted, AgentDraftType.EXERCISE_PREFERENCE, null);
    }

    private Outcome decidePreference(boolean accepted, String key) {
        return service.decide(user, run, preferenceDecision(accepted), key, "trace-preference");
    }

    @Test
    void serviceUsesTransactionProxyAndHttpEntryRemainsDisabledByDefault() {
        assertTrue(AopUtils.isAopProxy(service));
        assertTrue(AopUtils.isAopProxy(idempotency));
        assertTrue(AopUtils.isAopProxy(workout));
        assertTrue(context.getBeansOfType(AgentConfirmationController.class).isEmpty());
    }

    @ParameterizedTest(name = "确认等待偏好提交，新增偏好={0}")
    @ValueSource(booleans = { true, false })
    void confirmationUsesPreferenceCommittedByConcurrentWriter(boolean adding)
            throws Exception {

        long exerciseId = 1L;

        // 删除场景先提交一条偏好，后续由事务 A 删除它。
        if (!adding) {
            avoidedExercises.add(user, exerciseId);
        }

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch preferenceWritten = new CountDownLatch(1);
        CountDownLatch allowCommit = new CountDownLatch(1);
        CountDownLatch confirmationStarted = new CountDownLatch(1);

        try {
            // 事务 A 写完偏好后暂停，让测试控制提交时机。
            Future<?> writer = pool.submit(() -> new TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> {
                        if (adding) {
                            avoidedExercises.add(user, exerciseId);
                        } else {
                            avoidedExercises.remove(user, exerciseId);
                        }

                        preferenceWritten.countDown();
                        awaitSignal(allowCommit);
                    }));

            awaitSignal(preferenceWritten);

            // 用独立事务探测用户行。持有排他锁时，申请共享锁会立即失败。
            var lockError = assertThrows(DataAccessException.class,
                    () -> readCommittedTransaction().execute(status -> jdbc.queryForObject("""
                            SELECT id
                            FROM sys_user
                            WHERE id = ?
                            FOR SHARE NOWAIT
                            """, Long.class, user)));

            var sqlError = assertInstanceOf(
                    SQLException.class, lockError.getMostSpecificCause());
            assertEquals(3572, sqlError.getErrorCode());

            // 事务 B 尝试确认同一位会员的草稿。
            Future<Outcome> confirmation = pool.submit(() -> {
                confirmationStarted.countDown();
                return decide(true);
            });

            awaitSignal(confirmationStarted);
            assertThrows(TimeoutException.class,
                    () -> confirmation.get(400, TimeUnit.MILLISECONDS));

            // 放行事务 A，再检查事务 B 看到的偏好。
            allowCommit.countDown();
            writer.get(10, TimeUnit.SECONDS);

            if (adding) {
                var failure = assertThrows(ExecutionException.class,
                        () -> confirmation.get(10, TimeUnit.SECONDS));
                var error = assertInstanceOf(
                        BusinessException.class, failure.getCause());

                assertEquals(HttpStatus.CONFLICT, error.getStatus());
                assertEquals("AGENT_CONFIRMATION_CONDITIONS_CHANGED", error.getCode());
                assertPendingUnchanged();
            } else {
                var result = confirmation.get(10, TimeUnit.SECONDS);
                assertEquals(HttpStatus.OK, result.httpStatus());
                assertEquals(1L, userPlanCount());
            }
        } finally {
            allowCommit.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    @Test
    void acceptsSavedDraftAndCommitsPlanStateAndAudit() {
        Outcome result = decide(true);
        assertEquals(HttpStatus.OK, result.httpStatus());
        assertEquals("OK", result.code());
        assertEquals(run, result.data().runId());
        assertEquals(AgentRunStatus.CONFIRMED, result.data().status());
        assertEquals(1, result.data().createdResources().size());
        var resource = result.data().createdResources().getFirst();
        assertEquals(AgentDraftType.WORKOUT_PLAN, resource.type());
        var plan = workout.getPlan(user, resource.id());
        assertEquals("AGENT", plan.source());
        assertEquals("DRAFT", plan.status());
        assertEquals(Integer.valueOf(1), plan.version());
        assertEquals(WARNINGS, plan.warnings());
        assertEquals(ASSUMPTIONS, plan.assumptions());
        assertEquals(3, plan.days().size());
        assertTrue(plan.days().stream().allMatch(day -> day.exercises().size() == 1
                && day.exercises().getFirst().exerciseId().equals(1L)));
        assertEquals(resource.id(), linkedPlan());
        assertState("CONFIRMED", "CONFIRMED", true);
        assertEquals(1234,
                jdbc.queryForObject("SELECT total_duration_ms FROM agent_run WHERE id=?", Integer.class, run));
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
        var audit = jdbc.queryForMap("SELECT * FROM audit_log WHERE run_id=?", run);
        assertEquals(user.longValue(), ((Number) audit.get("user_id")).longValue());
        assertEquals("USER", audit.get("actor_type"));
        assertEquals("CONFIRM_WORKOUT_DRAFT", audit.get("action"));
        assertEquals("AGENT_RUN", audit.get("resource_type"));
        assertEquals(run, audit.get("resource_id"));
        assertEquals("tr_confirmation_test", audit.get("request_id"));
        var detail = json.readTree(audit.get("detail_json").toString());
        assertTrue(detail.get("accepted").asBoolean());
        assertEquals("确认保存", detail.get("comment").asText());
        assertEquals("key-original", detail.get("idempotencyKey").asText());
        assertEquals(resource.id().longValue(), detail.get("result").get("createdResources").get(0).get("id").asLong());
    }

    @Test
    void rejectionDoesNotNeedReadableDraftOrSnapshotsAndCreatesNoPlan() {
        jdbc.update("UPDATE agent_run SET draft_json='{}' WHERE id=?", run);
        jdbc.update("DELETE FROM agent_step WHERE run_id=?", run);
        var result = decide(false);
        assertEquals(HttpStatus.OK, result.httpStatus());
        assertEquals(AgentRunStatus.REJECTED, result.data().status());
        assertTrue(result.data().createdResources().isEmpty());
        assertState("REJECTED", "REJECTED", true);
        assertEquals(0L, userPlanCount());
        assertEquals("REJECT_WORKOUT_DRAFT",
                jdbc.queryForObject("SELECT action FROM audit_log WHERE run_id=?", String.class, run));
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void repeatsSameDecisionWithSameOrDifferentKeyWithoutNewPlanOrAudit(boolean accepted) {
        var first = decide(accepted);
        clock.set(NOW.plusSeconds(7200));
        assertEquals(first, decide(accepted));
        assertEquals(first, service.decide(user, run, request(accepted), "key-changed", "tr_replay"));
        assertEquals(accepted ? 1L : 0L, userPlanCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void oppositeDecisionIsConflictAndKeepsFirstResult(boolean first) {
        decide(first);
        var before = snapshot();
        assertBusiness("AGENT_CONFIRMATION_CONFLICT", HttpStatus.CONFLICT,
                () -> service.decide(user, run, request(!first), "key-opposite", "tr_opposite"));
        assertEquals(before, snapshot());
    }

    @Test
    void replayOfDeletedPlanReturnsOriginalIdWithoutRecreation() {
        var first = decide(true);
        jdbc.update("UPDATE workout_plan SET deleted_at=?,status='ARCHIVED' WHERE id=?", utc(NOW), linkedPlan());
        assertEquals(first, decide(true));
        assertEquals(1L, userPlanCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @Test
    void foreignRunAndMissingRunHaveIdenticalNotFoundErrors() {
        Long other = createUser();
        var foreign = assertBusiness("RESOURCE_NOT_FOUND", HttpStatus.NOT_FOUND,
                () -> service.decide(other, run, request(true), "key", "tr"));
        var missing = assertBusiness("RESOURCE_NOT_FOUND", HttpStatus.NOT_FOUND,
                () -> service.decide(user, "run_missing", request(true), "key", "tr"));
        assertEquals(foreign.getMessage(), missing.getMessage());
        assertPendingUnchanged();
    }

    @ParameterizedTest
    @ValueSource(longs = { 0, -1, 999999999 })
    void invalidOrAbsentUserCannotDecide(long invalidUser) {
        assertBusiness("AUTH_TOKEN_INVALID", HttpStatus.UNAUTHORIZED,
                () -> service.decide(invalidUser, run, request(true), "key", "tr"));
        assertPendingUnchanged();
    }

    @Test
    void deletedOwnerCannotDecide() {
        jdbc.update("UPDATE sys_user SET deleted_at=? WHERE id=?", utc(NOW), user);
        assertBusiness("AUTH_TOKEN_INVALID", HttpStatus.UNAUTHORIZED, () -> decide(true));
        assertPendingUnchanged();
    }

    @Test
    void mismatchedDraftTypeDoesNotWrite() {
        assertBusiness("AGENT_DRAFT_TYPE_MISMATCH", HttpStatus.CONFLICT,
                () -> service.decide(user, run, new ConfirmRunRequest(true, AgentDraftType.MEAL_PLAN, null), "key",
                        "tr"));
        assertPendingUnchanged();
    }

    @Test
    void incompleteJointDraftDoesNotWrite() {
        jdbc.update("UPDATE agent_run SET draft_type='WORKOUT_AND_MEAL_PLAN' WHERE id=?", run);
        assertBusiness("AGENT_DRAFT_INVALID", HttpStatus.INTERNAL_SERVER_ERROR,
                () -> service.decide(user, run, new ConfirmRunRequest(true, AgentDraftType.WORKOUT_AND_MEAL_PLAN, null),
                        "key", "tr"));
        assertPendingUnchanged();
    }

    @ParameterizedTest
    @CsvSource({ "true,0", "false,0", "true,-1", "false,-1" })
    void expiredDraftCommitsExpiredStateDespiteConflictOutcome(boolean accepted, int seconds) {
        jdbc.update("UPDATE agent_run SET draft_expires_at=? WHERE id=?", utc(NOW.plusSeconds(seconds)), run);
        var first = decide(accepted);
        assertEquals(HttpStatus.CONFLICT, first.httpStatus());
        assertEquals("AGENT_DRAFT_EXPIRED", first.code());
        assertEquals(AgentRunStatus.COMPLETED, first.data().status());
        assertTrue(first.data().createdResources().isEmpty());
        assertState("COMPLETED", "EXPIRED", true);
        assertEquals(0L, userPlanCount());
        assertEquals(first, decide(accepted));
        assertEquals(first, service.decide(user, run, request(!accepted), "key-expired-other", "tr_expired"));
        assertEquals(1L, count(
                "SELECT COUNT(*) FROM audit_log WHERE run_id=? AND actor_type='SYSTEM' AND action='EXPIRE_WORKOUT_DRAFT'",
                run));
    }

    @Test
    void oneMillisecondBeforeExpiryStillAllowsAccept() {
        jdbc.update("UPDATE agent_run SET draft_expires_at=? WHERE id=?", utc(NOW.plusMillis(1)), run);
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = { "RUNNING/NOT_REQUIRED", "FAILED/NOT_REQUIRED", "COMPLETED/NOT_REQUIRED",
            "CONFIRMED/PENDING", "REJECTED/PENDING", "WAITING_CONFIRMATION/CONFIRMED" })
    void invalidOrInconsistentRunStateCannotCreateDecision(String states) {
        String[] parts = states.split("/");
        jdbc.update("UPDATE agent_run SET status=?,confirmation_status=? WHERE id=?", parts[0], parts[1], run);
        var before = snapshot();
        assertBusiness("AGENT_RUN_INVALID_STATE", HttpStatus.CONFLICT, () -> decide(true));
        assertEquals(before, snapshot());
    }

    @Test
    void missingExpiryIsStoredDataError() {
        jdbc.update("UPDATE agent_run SET draft_expires_at=NULL WHERE id=?", run);
        assertStoredInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = { "null", "{}", "[]", "{\"workoutPlan\":null,\"warnings\":[],\"assumptions\":[]}" })
    void invalidSavedDraftIsRejectedWithoutWrites(String draftJson) {
        jdbc.update("UPDATE agent_run SET draft_json=? WHERE id=?", draftJson, run);
        assertStoredInvalid();
    }

    @Test
    void sqlNullDraftIsRejectedWithoutWrites() {
        jdbc.update("UPDATE agent_run SET draft_json=NULL WHERE id=?", run);
        assertStoredInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = { "RESOLVE_WORKOUT_REQUIREMENTS", "LOAD_WORKOUT_CANDIDATES" })
    void missingSuccessfulSnapshotIsRejected(String node) {
        jdbc.update("UPDATE agent_step SET status='FAILED' WHERE run_id=? AND node=?", run, node);
        assertStoredInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = { "RESOLVE_WORKOUT_REQUIREMENTS", "LOAD_WORKOUT_CANDIDATES" })
    void duplicateSuccessfulSnapshotIsRejected(String node) {
        jdbc.update("""
                INSERT INTO agent_step(run_id,step_no,node,status,output_json)
                SELECT run_id,3,node,status,output_json FROM agent_step WHERE run_id=? AND node=?
                """, run, node);
        assertStoredInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = { "RESOLVE_WORKOUT_REQUIREMENTS", "LOAD_WORKOUT_CANDIDATES" })
    void malformedSnapshotIsStoredDataError(String node) {
        jdbc.update("UPDATE agent_step SET output_json='{}' WHERE run_id=? AND node=?", run, node);
        assertStoredInvalid();
    }

    @Test
    void incompleteRequirementsCannotBeAccepted() {
        replaceStep("RESOLVE_WORKOUT_REQUIREMENTS",
                WorkoutRequirementResolution.clarify(List.of("goal"), "训练目标？", List.of()));
        assertStoredInvalid();
    }

    @ParameterizedTest
    @EnumSource(value = WorkoutCandidateSelection.Status.class, names = { "NEEDS_CLARIFICATION", "NO_CANDIDATES",
            "REQUIRES_REVIEW" })
    void unavailableCandidatesCannotBeAccepted(WorkoutCandidateSelection.Status status) {
        replaceStep("LOAD_WORKOUT_CANDIDATES", new WorkoutCandidateSelection(status, List.of(), List.of(), "不可用"));
        assertStoredInvalid();
    }

    @Test
    void exerciseOutsideOriginalCandidatesCannotBeSaved() {
        jdbc.update("UPDATE agent_run SET draft_json=? WHERE id=?", json.writeValueAsString(draft(4L)), run);
        assertStoredInvalid();
    }

    @Test
    void savedDraftMustStillMatchOriginalRequirements() {
        var incompatible = new WorkoutPlanRequirements("FAT_LOSS", START, START.plusDays(6), 1, 3, 45,
                List.of(1, 3, 5), EquipmentScope.BODYWEIGHT_ONLY);
        replaceStep("RESOLVE_WORKOUT_REQUIREMENTS", WorkoutRequirementResolution.ready(incompatible, List.of()));
        assertStoredInvalid();
    }

    @Test
    void exerciseDeactivatedAfterDraftCausesPlanInsertRollback() {
        jdbc.update("UPDATE exercise SET status='INACTIVE' WHERE id=1");
        assertThrows(BusinessException.class, () -> decide(true));
        assertPendingUnchanged();
    }

    @Test
    void pendingRunWithExistingLinkedPlanIsDataError() {
        new TransactionTemplate(transactionManager).executeWithoutResult(
                tx -> workout.createConfirmedAgentPlan(user, run, draft(1L).workoutPlan(), WARNINGS, ASSUMPTIONS));
        var before = snapshot();
        assertBusiness("AGENT_DRAFT_INVALID", HttpStatus.INTERNAL_SERVER_ERROR, () -> decide(true));
        assertEquals(before, snapshot());
    }

    @Test
    void confirmedRunWithoutLinkedPlanIsDataError() {
        jdbc.update("UPDATE agent_run SET status='CONFIRMED',confirmation_status='CONFIRMED' WHERE id=?", run);
        assertBusiness("AGENT_DRAFT_INVALID", HttpStatus.INTERNAL_SERVER_ERROR, () -> decide(true));
        assertEquals(0L, userPlanCount());
        assertEquals(0L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @ParameterizedTest
    @ValueSource(strings = { "DETAIL", "RUN", "AUDIT" })
    void acceptanceFailureRollsBackAllPlanRowsRunAndAudit(String point) {
        var before = snapshot();
        installFault(point);
        assertThrows(DataAccessException.class, () -> decide(true));
        assertEquals(before, snapshot());
        assertPendingUnchanged();
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void expiryAuditFailureRollsBackExpiry(boolean accepted) {
        jdbc.update("UPDATE agent_run SET draft_expires_at=? WHERE id=?", utc(NOW), run);
        var before = snapshot();
        installFault("AUDIT");
        assertThrows(DataAccessException.class, () -> decide(accepted));
        assertEquals(before, snapshot());
    }

    @Test
    void rejectionAuditFailureRollsBackRejection() {
        var before = snapshot();
        installFault("AUDIT");
        assertThrows(DataAccessException.class, () -> decide(false));
        assertEquals(before, snapshot());
    }

    @RepeatedTest(3)
    void simultaneousAcceptsProduceOnePlanAndOneAudit() throws Exception {
        var results = race(true, true);
        assertInstanceOf(Outcome.class, results.getFirst());
        assertEquals(results.getFirst(), results.getLast());
        assertState("CONFIRMED", "CONFIRMED", true);
        assertEquals(1L, userPlanCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @RepeatedTest(3)
    void simultaneousAcceptAndRejectHaveExactlyOneWinner() throws Exception {
        var results = race(true, false);
        assertEquals(1L, results.stream().filter(Outcome.class::isInstance).count());
        assertEquals(1L, results.stream().filter(BusinessException.class::isInstance).count());
        var error = (BusinessException) results.stream().filter(BusinessException.class::isInstance).findFirst()
                .orElseThrow();
        assertEquals("AGENT_CONFIRMATION_CONFLICT", error.getCode());
        var winner = (Outcome) results.stream().filter(Outcome.class::isInstance).findFirst().orElseThrow();
        boolean accepted = winner.data().status() == AgentRunStatus.CONFIRMED;
        assertState(accepted ? "CONFIRMED" : "REJECTED", accepted ? "CONFIRMED" : "REJECTED", true);
        assertEquals(accepted ? 1L : 0L, userPlanCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void completedOutcomeIsStoredAndReplayedWithoutBusinessSideEffects(boolean accepted) {
        var first = decide(accepted);
        var stored = idempotencyRow();
        assertEquals("COMPLETED", stored.get("status"));
        assertEquals(200, ((Number) stored.get("response_status")).intValue());
        assertEquals(utc(NOW.plusSeconds(86400)), stored.get("expires_at"));
        var saved = json.readTree(stored.get("response_body_json").toString());
        assertEquals(1, saved.get("schemaVersion").asInt());
        assertEquals(first.code(), saved.get("code").asText());
        assertEquals(first.data(), json.treeToValue(saved.get("data"), ConfirmRunResponse.class));
        assertFalse(saved.has("traceId"));
        assertFalse(saved.has("timestamp"));
        var before = snapshot();
        clock.set(NOW.plusSeconds(7200));
        assertEquals(first, service.decide(user, run, request(accepted), "key-original", "tr_new_request"));
        assertEquals(before, snapshot());
        assertEquals(1L, idempotencyCount());
    }

    @Test
    void storedScopeMatchesActualConfirmationUrl() {
        decide(false);
        assertEquals("/api/v1/agent/runs/" + run + "/confirm", idempotencyRow().get("request_path"));
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void sameKeyWithOppositeDecisionIsKeyReuseBeforeRunConflict(boolean first) {
        decide(first);
        var before = snapshot();
        assertBusiness("IDEMPOTENCY_KEY_REUSED", HttpStatus.CONFLICT, () -> decide(!first));
        assertEquals(before, snapshot());
    }

    @Test
    void sameKeyWithDifferentCommentIsRejectedWithoutChangingSavedResult() {
        decide(true);
        var before = snapshot();
        assertBusiness("IDEMPOTENCY_KEY_REUSED", HttpStatus.CONFLICT,
                () -> service.decide(user, run, new ConfirmRunRequest(true, AgentDraftType.WORKOUT_PLAN, "另一条备注"),
                        "key-original", "tr_changed"));
        assertEquals(before, snapshot());
    }

    @Test
    void trimmedCommentsHaveSameFingerprintAndNormalizedAuditValue() {
        var first = decide(true);
        var before = snapshot();
        assertEquals(first, service.decide(user, run,
                new ConfirmRunRequest(true, AgentDraftType.WORKOUT_PLAN, "确认保存"), "key-original", "tr_trim"));
        assertEquals(before, snapshot());
        var audit = json.readTree(jdbc.queryForObject(
                "SELECT detail_json FROM audit_log WHERE run_id=?", String.class, run));
        assertEquals("确认保存", audit.get("comment").asText());
    }

    @Test
    void nullAndEmptyCommentsAreDifferentRequests() {
        service.decide(user, run, new ConfirmRunRequest(false, AgentDraftType.WORKOUT_PLAN, null), "key-null", "tr");
        var before = snapshot();
        assertBusiness("IDEMPOTENCY_KEY_REUSED", HttpStatus.CONFLICT, () -> service.decide(user, run,
                new ConfirmRunRequest(false, AgentDraftType.WORKOUT_PLAN, ""), "key-null", "tr"));
        assertEquals(before, snapshot());
    }

    @ParameterizedTest
    @ValueSource(strings = { "case-key", "Case-Key " })
    void opaqueKeysDistinguishCaseAndTrailingSpace(String secondKey) {
        var first = service.decide(user, run, request(true), "Case-Key", "tr_first");
        assertEquals(first, service.decide(user, run, request(true), secondKey, "tr_second"));
        assertEquals(2L, idempotencyCount());
        assertEquals(1L, userPlanCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @Test
    void sameKeyOnDifferentRunHasIndependentRequestScope() {
        var first = decide(false);
        String otherRun = createPendingRun(user);
        var second = service.decide(user, otherRun, request(false), "key-original", "tr_other_run");
        assertNotEquals(first.data().runId(), second.data().runId());
        assertEquals(AgentRunStatus.REJECTED, second.data().status());
        assertEquals(2L, idempotencyCount());
    }

    @Test
    void uniqueScopeAlsoIncludesUser() {
        decide(false);
        Long otherUser = createUser();
        var row = idempotencyRow();
        jdbc.update("""
                INSERT INTO idempotency_record(user_id,idempotency_key,request_path,request_hash,status,expires_at)
                VALUES (?,?,?,?, 'PROCESSING',?)
                """, otherUser, "key-original", row.get("request_path"), row.get("request_hash"),
                utc(NOW.plusSeconds(86400)));
        assertEquals(2L, count("SELECT COUNT(*) FROM idempotency_record WHERE request_path=? AND idempotency_key=?",
                row.get("request_path"), "key-original"));
        assertBusiness("RESOURCE_NOT_FOUND", HttpStatus.NOT_FOUND,
                () -> service.decide(otherUser, run, request(false), "key-original", "tr_foreign"));
        assertEquals(AgentRunStatus.REJECTED, decide(false).data().status());
    }

    @Test
    void deletedOwnerIsCheckedBeforeReplayingCompletedKey() {
        decide(true);
        jdbc.update("UPDATE sys_user SET deleted_at=? WHERE id=?", utc(NOW), user);
        var before = snapshot();
        assertBusiness("AUTH_TOKEN_INVALID", HttpStatus.UNAUTHORIZED, () -> decide(true));
        assertEquals(before, snapshot());
    }

    @Test
    void activeRetentionRejectsChangedRequestOneMillisecondBeforeExpiry() {
        decide(true);
        clock.set(NOW.plusSeconds(86400).minusMillis(1));
        var before = snapshot();
        assertBusiness("IDEMPOTENCY_KEY_REUSED", HttpStatus.CONFLICT,
                () -> service.decide(user, run, new ConfirmRunRequest(true, AgentDraftType.WORKOUT_PLAN, "新备注"),
                        "key-original", "tr_before_expiry"));
        assertEquals(before, snapshot());
    }

    @ParameterizedTest
    @ValueSource(longs = { 0, 1 })
    void expiredKeyCanBeReclaimedAtBoundaryWithoutRecreatingPlan(long millisecondsAfterExpiry) {
        var first = decide(true);
        var old = idempotencyRow();
        Instant later = NOW.plusSeconds(86400).plusMillis(millisecondsAfterExpiry);
        clock.set(later);
        assertEquals(first, service.decide(user, run,
                new ConfirmRunRequest(true, AgentDraftType.WORKOUT_PLAN, "新备注"), "key-original", "tr_reclaimed"));
        var current = idempotencyRow();
        assertEquals(old.get("id"), current.get("id"));
        assertNotEquals(old.get("request_hash"), current.get("request_hash"));
        assertEquals(utc(later.plusSeconds(86400)), current.get("expires_at"));
        assertEquals("COMPLETED", current.get("status"));
        assertEquals(1L, idempotencyCount());
        assertEquals(1L, userPlanCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @Test
    void reclaimedKeyBusinessConflictRestoresOriginalExpiredRecord() {
        decide(true);
        clock.set(NOW.plusSeconds(86400));
        var before = snapshot();
        assertBusiness("AGENT_CONFIRMATION_CONFLICT", HttpStatus.CONFLICT, () -> decide(false));
        assertEquals(before, snapshot());
    }

    @Test
    void unexpiredProcessingRecordReturnsConflictWithoutExecutingDecision() {
        decide(false);
        jdbc.update(
                "UPDATE idempotency_record SET status='PROCESSING',response_status=NULL,response_body_json=NULL WHERE user_id=?",
                user);
        var before = snapshot();
        assertBusiness("IDEMPOTENCY_IN_PROGRESS", HttpStatus.CONFLICT, () -> decide(false));
        assertEquals(before, snapshot());
    }

    @Test
    void expiredProcessingRecordCanBeReclaimed() {
        var first = decide(false);
        jdbc.update(
                "UPDATE idempotency_record SET status='PROCESSING',response_status=NULL,response_body_json=NULL WHERE user_id=?",
                user);
        clock.set(NOW.plusSeconds(86400));
        assertEquals(first, decide(false));
        assertEquals("COMPLETED", idempotencyRow().get("status"));
        assertEquals(1L, idempotencyCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @ParameterizedTest
    @ValueSource(strings = { "unknown-record-status", "missing-http-status", "unknown-http-status", "missing-body",
            "null-body", "array-body", "missing-schema", "wrong-schema", "missing-data", "wrong-run",
            "blank-code", "blank-message", "confirmed-without-resource", "wrong-resource-type", "zero-resource-id",
            "rejected-with-resource", "unsupported-http-status", "wrong-error-code", "expired-with-confirmed-data" })
    void corruptStoredResultIsRejectedWithoutWrites(String corruption) {
        decide(false);
        mutateStoredResult(corruption);
        var before = snapshot();
        assertBusiness("IDEMPOTENCY_DATA_INVALID", HttpStatus.INTERNAL_SERVER_ERROR, () -> decide(false));
        assertEquals(before, snapshot());
    }

    @ParameterizedTest
    @MethodSource("invalidOutcomes")
    void unsupportedFreshOutcomeRollsBackNewIdempotencyRecord(Outcome invalid) {
        var before = snapshot();
        assertBusiness("IDEMPOTENCY_DATA_INVALID", HttpStatus.INTERNAL_SERVER_ERROR,
                () -> new TransactionTemplate(transactionManager).execute(tx -> {
                    assertEquals(user, plans.lockOwnerForPlanChange(user));
                    return idempotency.executeLocked(user, run, request(false), "key-invalid-result",
                            normalized -> new Outcome(invalid.httpStatus(), invalid.code(), invalid.message(),
                                    new ConfirmRunResponse(run, invalid.data().status(),
                                            invalid.data().createdResources())));
                }));
        assertEquals(before, snapshot());
        assertPendingUnchanged();
    }

    static java.util.stream.Stream<Outcome> invalidOutcomes() {
        return java.util.stream.Stream.of(
                invalidOutcome(HttpStatus.CREATED, "OK", AgentRunStatus.REJECTED),
                invalidOutcome(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", AgentRunStatus.REJECTED),
                invalidOutcome(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", AgentRunStatus.REJECTED),
                invalidOutcome(HttpStatus.CONFLICT, "AGENT_CONFIRMATION_CONFLICT", AgentRunStatus.COMPLETED),
                invalidOutcome(HttpStatus.CONFLICT, "AGENT_DRAFT_EXPIRED", AgentRunStatus.CONFIRMED),
                invalidOutcome(HttpStatus.OK, "NOT_OK", AgentRunStatus.REJECTED),
                invalidOutcome(HttpStatus.OK, "OK", AgentRunStatus.COMPLETED),
                invalidOutcome(HttpStatus.OK, "OK", AgentRunStatus.CONFIRMED));
    }

    private static Outcome invalidOutcome(HttpStatus http, String code, AgentRunStatus status) {
        return new Outcome(http, code, "非法结果验收", new ConfirmRunResponse("placeholder", status, List.of()));
    }

    @Test
    void idempotencyCannotRunWithoutOuterTransaction() {
        var invoked = new java.util.concurrent.atomic.AtomicBoolean();
        assertThrows(IllegalTransactionStateException.class,
                () -> idempotency.executeLocked(user, run, request(false), "key-no-transaction", normalized -> {
                    invoked.set(true);
                    throw new AssertionError("不应执行回调");
                }));
        assertFalse(invoked.get());
        assertPendingUnchanged();
    }

    @ParameterizedTest
    @ValueSource(strings = { "ACCEPT", "REJECT", "EXPIRE" })
    void idempotencyCompletionFailureRollsBackEntireDecisionAndAllowsRetry(String decision) {
        boolean accepted = !decision.equals("REJECT");
        if (decision.equals("EXPIRE")) {
            jdbc.update("UPDATE agent_run SET draft_expires_at=? WHERE id=?", utc(NOW), run);
        }
        var before = snapshot();
        jdbc.execute("""
                CREATE TRIGGER fail_idempotency_complete BEFORE UPDATE ON idempotency_record FOR EACH ROW
                BEGIN IF NEW.status='COMPLETED' THEN
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='idempotency completion failure'; END IF; END
                """);
        assertThrows(DataAccessException.class, () -> decide(accepted));
        assertEquals(before, snapshot());
        assertPendingUnchanged();
        jdbc.execute("DROP TRIGGER fail_idempotency_complete");
        var retried = decide(accepted);
        assertEquals(decision.equals("EXPIRE") ? HttpStatus.CONFLICT : HttpStatus.OK, retried.httpStatus());
        assertEquals(1L, idempotencyCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @Test
    void failedBusinessWriteDoesNotOccupyKeyAndSameRequestCanRetry() {
        installFault("DETAIL");
        assertThrows(DataAccessException.class, () -> decide(true));
        assertPendingUnchanged();
        jdbc.execute("DROP TRIGGER fail_confirm_detail");
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
        assertEquals(1L, idempotencyCount());
        assertEquals(1L, userPlanCount());
    }

    @RepeatedTest(3)
    void sameKeyConcurrentOppositeDecisionsReturnOneResultAndOneKeyReuseConflict() throws Exception {
        var results = race(true, false, true);
        assertEquals(1L, results.stream().filter(Outcome.class::isInstance).count());
        var error = (BusinessException) results.stream().filter(BusinessException.class::isInstance).findFirst()
                .orElseThrow();
        assertEquals("IDEMPOTENCY_KEY_REUSED", error.getCode());
        assertEquals(HttpStatus.CONFLICT, error.getStatus());
        var winner = (Outcome) results.stream().filter(Outcome.class::isInstance).findFirst().orElseThrow();
        assertEquals(winner.data().status() == AgentRunStatus.CONFIRMED ? 1L : 0L, userPlanCount());
        assertEquals(1L, idempotencyCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @Test
    void differentKeyConcurrentAcceptsHaveTwoRecordsButOnePlan() throws Exception {
        var results = race(true, true, false);
        assertInstanceOf(Outcome.class, results.getFirst());
        assertEquals(results.getFirst(), results.getLast());
        assertEquals(2L, idempotencyCount());
        assertEquals(1L, userPlanCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    @Test
    void sameKeyConcurrentRejectionsHaveOneRecordAndOneAudit() throws Exception {
        var results = race(false, false, true);
        assertInstanceOf(Outcome.class, results.getFirst());
        assertEquals(results.getFirst(), results.getLast());
        assertEquals(1L, idempotencyCount());
        assertEquals(0L, userPlanCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
    }

    private Map<String, Object> idempotencyRow() {
        return jdbc.queryForMap("SELECT * FROM idempotency_record WHERE user_id=?", user);
    }

    private long idempotencyCount() {
        return count("SELECT COUNT(*) FROM idempotency_record WHERE user_id=?", user);
    }

    private String createPendingRun(Long owner) {
        String conversation = "conv_" + UUID.randomUUID();
        String otherRun = "run_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES (?,?,'幂等作用域验收')", conversation, owner);
        jdbc.update(
                """
                        INSERT INTO agent_run(id,conversation_id,user_id,status,draft_type,draft_json,draft_expires_at,confirmation_status)
                        VALUES (?,?,?,'WAITING_CONFIRMATION','WORKOUT_PLAN',?,?,'PENDING')
                        """,
                otherRun, conversation, owner, json.writeValueAsString(draft(1L)), utc(NOW.plusSeconds(1800)));
        return otherRun;
    }

    private void mutateStoredResult(String corruption) {
        if (corruption.equals("unknown-record-status")) {
            jdbc.update("UPDATE idempotency_record SET status='UNKNOWN' WHERE user_id=?", user);
            return;
        }
        if (corruption.equals("missing-http-status") || corruption.equals("unknown-http-status")) {
            jdbc.update("UPDATE idempotency_record SET response_status=? WHERE user_id=?",
                    corruption.equals("missing-http-status") ? null : 999, user);
            return;
        }
        if (List.of("missing-body", "null-body", "array-body").contains(corruption)) {
            String body = switch (corruption) {
                case "missing-body" -> null;
                case "null-body" -> "null";
                default -> "[]";
            };
            jdbc.update("UPDATE idempotency_record SET response_body_json=? WHERE user_id=?", body, user);
            return;
        }
        var saved = json.createObjectNode();
        saved.put("schemaVersion", 1);
        saved.put("code", "OK");
        saved.put("message", "方案已拒绝");
        var data = json.createObjectNode();
        data.put("runId", run);
        data.put("status", "REJECTED");
        var resources = json.createArrayNode();
        data.set("createdResources", resources);
        saved.set("data", data);
        int httpStatus = 200;
        switch (corruption) {
            case "missing-schema" -> saved.remove("schemaVersion");
            case "wrong-schema" -> saved.put("schemaVersion", 2);
            case "missing-data" -> saved.remove("data");
            case "wrong-run" -> data.put("runId", "run_foreign");
            case "blank-code" -> saved.put("code", " ");
            case "blank-message" -> saved.put("message", " ");
            case "confirmed-without-resource" -> data.put("status", "CONFIRMED");
            case "wrong-resource-type", "zero-resource-id", "rejected-with-resource" -> {
                data.put("status", corruption.equals("rejected-with-resource") ? "REJECTED" : "CONFIRMED");
                var resource = json.createObjectNode();
                resource.put("type", corruption.equals("wrong-resource-type") ? "MEAL_PLAN" : "WORKOUT_PLAN");
                resource.put("id", corruption.equals("zero-resource-id") ? 0 : 42);
                resources.add(resource);
            }
            case "unsupported-http-status" -> httpStatus = 500;
            case "wrong-error-code" -> {
                httpStatus = 409;
                saved.put("code", "ANOTHER_CONFLICT");
                data.put("status", "COMPLETED");
            }
            case "expired-with-confirmed-data" -> {
                httpStatus = 409;
                saved.put("code", "AGENT_DRAFT_EXPIRED");
                data.put("status", "CONFIRMED");
            }
            default -> throw new IllegalArgumentException(corruption);
        }
        jdbc.update("UPDATE idempotency_record SET response_status=?,response_body_json=? WHERE user_id=?",
                httpStatus, json.writeValueAsString(saved), user);
    }

    private List<Object> race(boolean first, boolean second) throws Exception {
        return race(first, second, first == second);
    }

    private List<Object> race(boolean first, boolean second, boolean sameKey) throws Exception {
        // Hold the real owner lock so both independent transactions contend for it.
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            CountDownLatch ready = new CountDownLatch(2);
            var futures = new ArrayList<Future<Object>>();
            new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                assertEquals(user, plans.lockOwnerForPlanChange(user));
                for (int index = 0; index < 2; index++) {
                    boolean accepted = index == 0 ? first : second;
                    String key = sameKey ? "key-original" : "key-worker-" + index;
                    futures.add(executor.submit(() -> {
                        ready.countDown();
                        try {
                            return service.decide(user, run, request(accepted), key, "tr_race");
                        } catch (BusinessException error) {
                            return error;
                        }
                    }));
                }
                try {
                    assertTrue(ready.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            });
            return List.of(futures.getFirst().get(20, TimeUnit.SECONDS), futures.getLast().get(20, TimeUnit.SECONDS));
        }
    }

    @Test
    void currentRevalidationBeansAreRealTransactionalServicesAndV24IsApplied() {
        assertTrue(AopUtils.isAopProxy(confirmationContext));
        assertTrue(AopUtils.isAopProxy(revalidator));
        assertTrue(AopUtils.isAopProxy(catalogLocks));
        assertEquals("24", jdbc.queryForObject(
                "SELECT version FROM flyway_schema_history WHERE success=1 AND version='24'", String.class));
        assertEquals(1L,
                count("SELECT COUNT(*) FROM agent_workout_catalog_guard WHERE id=1 AND lock_scope='WORKOUT_CATALOG'"));
    }

    @ParameterizedTest
    @CsvSource(value = {
            "NULL,NULL,true", "2,4,true", "-2,0,true", "6,8,true",
            "NULL,0,true", "6,NULL,true", "-4,-1,false", "7,9,false", "5,2,true"
    }, nullValues = "NULL")
    void healthConstraintUsesWholeClosedPlanIntervalAndFailureAllowsSameKeyRetry(
            Integer startOffset, Integer endOffset, boolean blocked) {
        insertConstraint("INJURY", true,
                startOffset == null ? null : START.plusDays(startOffset),
                endOffset == null ? null : START.plusDays(endOffset));
        if (!blocked) {
            assertEquals(HttpStatus.OK, decide(true).httpStatus());
            return;
        }
        assertConditionsChangedAndUnchanged();
        jdbc.update("UPDATE health_constraint SET active=0 WHERE user_id=?", user);
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
        assertEquals(1L, idempotencyCount());
        assertEquals(1L, userPlanCount());
    }

    @Test
    void inactiveConstraintDoesNotBlockAcceptance() {
        insertConstraint("INJURY", false, null, null);
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
    }

    @Test
    void unknownConstraintTypeCannotBeTreatedAsNoRestrictions() {
        insertConstraint("UNKNOWN_TYPE", true, START.plusDays(20), START.plusDays(21));
        var error = assertConditionsChangedAndUnchanged();
        assertTrue(error.getMessage().contains("无法识别"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { " ", "\t\n" })
    void blankMedicalNoticeDoesNotBlockAcceptance(String notice) {
        jdbc.update("UPDATE member_profile SET medical_notice=? WHERE user_id=?", notice, user);
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = { "虚构验收提示：需人工核对", "无" })
    void nonblankMedicalNoticeRequiresReviewAndSameKeyCanRetry(String notice) {
        jdbc.update("UPDATE member_profile SET medical_notice=? WHERE user_id=?", notice, user);
        var error = assertConditionsChangedAndUnchanged();
        assertTrue(error.getMessage().contains("医疗提示"));
        jdbc.update("UPDATE member_profile SET medical_notice=NULL WHERE user_id=?", user);
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
    }

    @Test
    void missingCurrentProfileBlocksAcceptanceAndSameKeyCanRetryAfterRepair() {
        jdbc.update("DELETE FROM member_profile WHERE user_id=?", user);
        var error = assertConditionsChangedAndUnchanged();
        assertTrue(error.getMessage().contains("档案不存在"));
        jdbc.update("INSERT INTO member_profile(user_id,training_experience) VALUES (?,'BEGINNER')", user);
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = { "UNKNOWN", " " })
    void unknownCurrentExperienceCannotBeAccepted(String experience) {
        jdbc.update("UPDATE member_profile SET training_experience=? WHERE user_id=?", experience, user);
        assertConditionsChangedAndUnchanged();
    }

    @ParameterizedTest
    @ValueSource(strings = { "INACTIVE", "UNREVIEWED", "TOO_DIFFICULT" })
    void changesToCurrentExerciseEligibilityBlockAcceptance(String change) {
        switch (change) {
            case "INACTIVE" -> jdbc.update("UPDATE exercise SET status='INACTIVE' WHERE id=1");
            case "UNREVIEWED" -> jdbc.update("UPDATE exercise SET agent_plan_eligible=0 WHERE id=1");
            case "TOO_DIFFICULT" -> jdbc.update("UPDATE exercise SET difficulty='ADVANCED' WHERE id=1");
            default -> throw new IllegalArgumentException(change);
        }
        assertConditionsChangedAndUnchanged();
        jdbc.update("UPDATE exercise SET status='ACTIVE',agent_plan_eligible=1,difficulty='BEGINNER' WHERE id=1");
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
    }

    @Test
    void loweredCurrentExperienceBlocksPreviouslySuitableExercise() {
        jdbc.update("UPDATE member_profile SET training_experience='ADVANCED' WHERE user_id=?", user);
        jdbc.update("UPDATE exercise SET difficulty='ADVANCED' WHERE id=1");
        replaceStep("LOAD_WORKOUT_CANDIDATES", new WorkoutCandidateSelection(
                WorkoutCandidateSelection.Status.READY,
                List.of(new WorkoutExerciseCandidate(1L, "进阶验收动作", "ADVANCED", List.of("胸部"), 90, List.of(),
                        List.of())),
                List.of(), null));
        jdbc.update("UPDATE member_profile SET training_experience='BEGINNER' WHERE user_id=?", user);
        assertConditionsChangedAndUnchanged();
        jdbc.update("UPDATE member_profile SET training_experience='ADVANCED' WHERE user_id=?", user);
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = { "QUANTITY", "UNCONFIGURED", "CATALOG_INACTIVE" })
    void latestEquipmentConfigurationAndCatalogAreUsed(String change) {
        long equipmentId = prepareEquipmentDraft();
        switch (change) {
            case "QUANTITY" -> userEquipment.replaceConfiguration(user, equipmentRequest(equipmentId, 1));
            case "UNCONFIGURED" -> jdbc.update("DELETE FROM user_equipment_config WHERE user_id=?", user);
            case "CATALOG_INACTIVE" -> jdbc.update("UPDATE equipment SET status='INACTIVE' WHERE id=?", equipmentId);
            default -> throw new IllegalArgumentException(change);
        }
        assertConditionsChangedAndUnchanged();
        jdbc.update("UPDATE equipment SET status='ACTIVE' WHERE id=?", equipmentId);
        userEquipment.replaceConfiguration(user, equipmentRequest(equipmentId, 2));
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
    }

    @Test
    void avoidedExerciseOnlyChangesItsOwnersFreshCandidates() {
        long otherUser = createUser();
        assertTrue(candidateHasExercise(user, 1L));
        avoidedExercises.add(user, 1L);
        assertFalse(candidateHasExercise(user, 1L));
        assertTrue(candidateHasExercise(otherUser, 1L));
        avoidedExercises.remove(user, 1L);
        assertTrue(candidateHasExercise(user, 1L));
    }

    private boolean candidateHasExercise(long owner, long exerciseId) {
        var requirements = requirements();
        var health = new HealthCoachContext(owner, START, "UTC", null, null, null, null,
                "BEGINNER", 3, 45, List.of("MUSCLE_GAIN"), List.of(), false, List.of(), List.of());
        return candidateLoader.load(health, requirements).candidates().stream()
                .anyMatch(candidate -> candidate.exerciseId() == exerciseId);
    }

    @Test
    void preferenceSavedAfterDraftBlocksConfirmationUntilRemoved() {
        avoidedExercises.add(user, 1L);
        var error = assertConditionsChangedAndUnchanged();
        assertTrue(error.getMessage().contains("长期避开动作"));
        avoidedExercises.remove(user, 1L);
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
        assertEquals(1L, userPlanCount());
    }

    @Test
    void profileDefaultsDoNotOverridePersistedExplicitRequirements() {
        jdbc.update("UPDATE member_profile SET weekly_training_days=1,max_session_minutes=15 WHERE user_id=?", user);
        Outcome outcome = decide(true);
        var plan = workout.getPlan(user, outcome.data().createdResources().getFirst().id());
        assertEquals(Integer.valueOf(3), plan.trainingDaysPerWeek());
        assertEquals(3, plan.days().size());
        assertTrue(plan.days().stream().allMatch(day -> day.estimatedMinutes() == 30));
    }

    @Test
    void successfulReplayWithSameOrNewKeyBypassesCurrentRevalidation() {
        Outcome first = decide(true);
        jdbc.update("UPDATE member_profile SET medical_notice='虚构验收：保存后新增' WHERE user_id=?", user);
        jdbc.update("UPDATE exercise SET agent_plan_eligible=0 WHERE id=1");
        assertEquals(first, decide(true));
        assertEquals(first, service.decide(user, run, request(true), "key-new-after-change", "tr_replay_change"));
        assertEquals(1L, userPlanCount());
        assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
        assertEquals(2L, idempotencyCount());
    }

    @Test
    void rejectionDoesNotRequireCurrentProfileOrCatalogGuard() {
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            jdbc.update("DELETE FROM member_profile WHERE user_id=?", user);
            jdbc.update("DELETE FROM agent_workout_catalog_guard WHERE id=1");
            assertEquals(AgentRunStatus.REJECTED, decide(false).data().status());
            tx.setRollbackOnly();
        });
        assertPendingUnchanged();
    }

    @Test
    void expiryPrecedesCurrentRevalidation() {
        jdbc.update("UPDATE member_profile SET medical_notice='虚构验收：过期不复核' WHERE user_id=?", user);
        jdbc.update("UPDATE agent_run SET draft_expires_at=? WHERE id=?", utc(NOW), run);
        var result = decide(true);
        assertEquals("AGENT_DRAFT_EXPIRED", result.code());
        assertState("COMPLETED", "EXPIRED", true);
        assertEquals(0L, userPlanCount());
    }

    @ParameterizedTest
    @ValueSource(strings = { "CONTEXT", "REVALIDATOR", "SHARED_LOCK", "EXCLUSIVE_LOCK" })
    void newConfirmationServicesRequireExistingTransaction(String component) {
        assertThrows(IllegalTransactionStateException.class, () -> {
            switch (component) {
                case "CONTEXT" -> confirmationContext.load(user, requirements());
                case "REVALIDATOR" -> revalidator.revalidate(user, draft(1L), requirements());
                case "SHARED_LOCK" -> catalogLocks.lockForConfirmation();
                case "EXCLUSIVE_LOCK" -> catalogLocks.lockForMaintenance();
                default -> throw new IllegalArgumentException(component);
            }
        });
        assertPendingUnchanged();
    }

    @ParameterizedTest
    @ValueSource(ints = { TransactionDefinition.ISOLATION_DEFAULT, TransactionDefinition.ISOLATION_REPEATABLE_READ })
    void inheritedWrongIsolationFailsWithoutOccupyingKey(int isolation) {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(isolation);
        assertThrows(IllegalStateException.class, () -> transaction.execute(tx -> decide(true)));
        assertPendingUnchanged();
        assertEquals(HttpStatus.OK, decide(true).httpStatus());
    }

    @Test
    void catalogLockRejectsReadOnlyTransaction() {
        var transaction = readCommittedTransaction();
        transaction.setReadOnly(true);
        assertThrows(IllegalStateException.class,
                () -> transaction.executeWithoutResult(tx -> catalogLocks.lockForConfirmation()));
    }

    @Test
    void missingCatalogGuardIsInfrastructureFailureAndRollsBack() {
        var before = snapshot();
        var error = assertThrows(IllegalStateException.class, () -> readCommittedTransaction().execute(tx -> {
            jdbc.update("DELETE FROM agent_workout_catalog_guard WHERE id=1");
            return decide(true);
        }));
        assertTrue(error.getMessage().contains("锁记录缺失"));
        assertEquals(1L, count("SELECT COUNT(*) FROM agent_workout_catalog_guard WHERE id=1"));
        assertEquals(before, snapshot());
        assertPendingUnchanged();
    }

    @Test
    void sharedCatalogLocksCoexistAndExcludeMaintenanceUntilCommit() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch maintenanceAttempted = new CountDownLatch(1);
        try {
            var maintenance = new java.util.concurrent.atomic.AtomicReference<Future<?>>();
            readCommittedTransaction().executeWithoutResult(tx -> {
                catalogLocks.lockForConfirmation();
                Future<?> anotherReader = pool.submit(() -> readCommittedTransaction()
                        .executeWithoutResult(other -> catalogLocks.lockForConfirmation()));
                awaitFuture(anotherReader);
                maintenance.set(pool.submit(() -> readCommittedTransaction().executeWithoutResult(other -> {
                    maintenanceAttempted.countDown();
                    catalogLocks.lockForMaintenance();
                })));
                awaitSignal(maintenanceAttempted);
                assertThrows(TimeoutException.class, () -> maintenance.get().get(400, TimeUnit.MILLISECONDS));
            });
            maintenance.get().get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    @Test
    void confirmationReadsFreshCatalogAfterMaintenanceCommitsDespiteEarlierRead() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch oldValueRead = new CountDownLatch(1);
        try {
            Future<?> maintenance = pool.submit(() -> readCommittedTransaction().executeWithoutResult(tx -> {
                catalogLocks.lockForMaintenance();
                jdbc.update("UPDATE exercise SET status='INACTIVE' WHERE id=1");
                locked.countDown();
                awaitSignal(release);
            }));
            awaitSignal(locked);
            Future<Object> confirmation = pool.submit(() -> {
                try {
                    return readCommittedTransaction().execute(tx -> {
                        assertEquals("ACTIVE",
                                jdbc.queryForObject("SELECT status FROM exercise WHERE id=1", String.class));
                        oldValueRead.countDown();
                        return decide(true);
                    });
                } catch (BusinessException error) {
                    return error;
                }
            });
            awaitSignal(oldValueRead);
            assertThrows(TimeoutException.class, () -> confirmation.get(400, TimeUnit.MILLISECONDS));
            release.countDown();
            maintenance.get(10, TimeUnit.SECONDS);
            var error = assertInstanceOf(BusinessException.class, confirmation.get(10, TimeUnit.SECONDS));
            assertEquals("AGENT_CONFIRMATION_CONDITIONS_CHANGED", error.getCode());
            assertEquals(HttpStatus.CONFLICT, error.getStatus());
            assertPendingUnchanged();
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    @Test
    void committedProfileWriterBeforeConfirmationIsObserved() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch updated = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch confirmationAttempted = new CountDownLatch(1);
        try {
            Future<?> writer = pool
                    .submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                        profiles.replaceHealthConstraints(user, List.of(new HealthConstraintCommand(
                                "INJURY", "KNEE", null, "虚构验收限制", true, START.plusDays(2), null)), null);
                        updated.countDown();
                        awaitSignal(release);
                    }));
            awaitSignal(updated);
            Future<Object> confirmation = pool.submit(() -> {
                confirmationAttempted.countDown();
                try {
                    return decide(true);
                } catch (BusinessException error) {
                    return error;
                }
            });
            awaitSignal(confirmationAttempted);
            assertThrows(TimeoutException.class, () -> confirmation.get(400, TimeUnit.MILLISECONDS));
            release.countDown();
            writer.get(10, TimeUnit.SECONDS);
            var error = assertInstanceOf(BusinessException.class, confirmation.get(10, TimeUnit.SECONDS));
            assertEquals("AGENT_CONFIRMATION_CONDITIONS_CHANGED", error.getCode());
            assertPendingUnchanged();
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    @Test
    void profileWriterAfterConfirmationWaitsAndDoesNotInvalidateReplay() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch saved = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch writerAttempted = new CountDownLatch(1);
        try {
            Future<Outcome> confirmation = pool.submit(() -> readCommittedTransaction().execute(tx -> {
                Outcome result = decide(true);
                saved.countDown();
                awaitSignal(release);
                return result;
            }));
            awaitSignal(saved);
            Future<?> writer = pool.submit(() -> {
                writerAttempted.countDown();
                profiles.replaceHealthConstraints(user, List.of(), "虚构验收：确认后新增提示");
            });
            awaitSignal(writerAttempted);
            assertThrows(TimeoutException.class, () -> writer.get(400, TimeUnit.MILLISECONDS));
            release.countDown();
            Outcome first = confirmation.get(10, TimeUnit.SECONDS);
            writer.get(10, TimeUnit.SECONDS);
            assertEquals(first, decide(true));
            assertEquals(1L, userPlanCount());
            assertEquals(1L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        }
    }

    private BusinessException assertConditionsChangedAndUnchanged() {
        var before = snapshot();
        var error = assertBusiness("AGENT_CONFIRMATION_CONDITIONS_CHANGED", HttpStatus.CONFLICT, () -> decide(true));
        assertEquals(before, snapshot());
        assertPendingUnchanged();
        return error;
    }

    private void insertConstraint(String type, boolean active, LocalDate starts, LocalDate ends) {
        jdbc.update("""
                INSERT INTO health_constraint(user_id,constraint_type,active,started_on,ended_on)
                VALUES (?,?,?,?,?)
                """, user, type, active, starts, ends);
    }

    private TransactionTemplate readCommittedTransaction() {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return transaction;
    }

    private static void awaitSignal(CountDownLatch signal) {
        try {
            assertTrue(signal.await(10, TimeUnit.SECONDS), "等待测试信号超时");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

    private static void awaitFuture(Future<?> future) {
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private ReplaceUserEquipmentRequest equipmentRequest(long equipmentId, int quantity) {
        return new ReplaceUserEquipmentRequest(List.of(
                new ReplaceUserEquipmentRequest.EquipmentItem(equipmentId, quantity)));
    }

    private long prepareEquipmentDraft() {
        String name = "确认器械_" + UUID.randomUUID();
        jdbc.update("INSERT INTO equipment(name,category,status) VALUES (?,'FREE_WEIGHT','ACTIVE')", name);
        long equipmentId = Objects
                .requireNonNull(jdbc.queryForObject("SELECT id FROM equipment WHERE name=?", Long.class, name));
        String exerciseName = "确认动作_" + UUID.randomUUID();
        jdbc.update(
                """
                        INSERT INTO exercise(name,difficulty,default_rest_seconds,contraindications_json,status,agent_plan_eligible)
                        VALUES (?,'BEGINNER',90,JSON_ARRAY(),'ACTIVE',1)
                        """,
                exerciseName);
        long exerciseId = Objects
                .requireNonNull(jdbc.queryForObject("SELECT id FROM exercise WHERE name=?", Long.class, exerciseName));
        long muscleId = Objects.requireNonNull(jdbc.queryForObject(
                "SELECT muscle_group_id FROM exercise_muscle WHERE exercise_id=1 AND muscle_role='PRIMARY' LIMIT 1",
                Long.class));
        jdbc.update("INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role) VALUES (?,?,'PRIMARY')",
                exerciseId, muscleId);
        jdbc.update(
                "INSERT INTO exercise_equipment(exercise_id,equipment_id,required,required_quantity) VALUES (?,?,1,2)",
                exerciseId, equipmentId);
        userEquipment.replaceConfiguration(user, equipmentRequest(equipmentId, 2));
        var original = requirements();
        replaceStep("RESOLVE_WORKOUT_REQUIREMENTS", WorkoutRequirementResolution.ready(
                new WorkoutPlanRequirements(original.goal(), original.startsOn(), original.endsOn(),
                        original.durationWeeks(), original.trainingDaysPerWeek(), original.maxSessionMinutes(),
                        original.trainingWeekdays(), EquipmentScope.PROFILE),
                ASSUMPTIONS));
        replaceStep("LOAD_WORKOUT_CANDIDATES", new WorkoutCandidateSelection(WorkoutCandidateSelection.Status.READY,
                List.of(new WorkoutExerciseCandidate(exerciseId, exerciseName, "BEGINNER", List.of("验收肌群"), 90,
                        List.of(new WorkoutExerciseCandidate.EquipmentRequirement(equipmentId, 2)), List.of())),
                List.of(), null));
        jdbc.update("UPDATE agent_run SET draft_json=? WHERE id=?", json.writeValueAsString(draft(exerciseId)), run);
        return equipmentId;
    }

    private void installFault(String point) {
        switch (point) {
            case "DETAIL" -> jdbc.execute("""
                    CREATE TRIGGER fail_confirm_detail BEFORE INSERT ON workout_plan_exercise FOR EACH ROW
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance detail failure'
                    """);
            case "RUN" -> jdbc.execute("""
                    CREATE TRIGGER fail_confirm_run BEFORE UPDATE ON agent_run FOR EACH ROW
                    BEGIN IF NEW.status='CONFIRMED' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance run failure'; END IF; END
                    """);
            case "AUDIT" -> jdbc.execute("""
                    CREATE TRIGGER fail_confirm_audit BEFORE INSERT ON audit_log FOR EACH ROW
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance audit failure'
                    """);
            default -> throw new IllegalArgumentException(point);
        }
    }

    private Outcome decide(boolean accepted) {
        return service.decide(user, run, request(accepted), "key-original", "tr_confirmation_test");
    }

    private ConfirmRunRequest request(boolean accepted) {
        return new ConfirmRunRequest(accepted, AgentDraftType.WORKOUT_PLAN, "  确认保存  ");
    }

    private Long createUser() {
        String account = "confirm_" + UUID.randomUUID();
        jdbc.update("INSERT INTO sys_user(account,password_hash,display_name) VALUES (?,'unused','虚构验收用户')", account);
        Long userId = Objects.requireNonNull(
                jdbc.queryForObject("SELECT id FROM sys_user WHERE account=?", Long.class, account));
        jdbc.update("""
                INSERT INTO member_profile(user_id,training_experience,weekly_training_days,max_session_minutes)
                VALUES (?,'BEGINNER',3,45)
                """, userId);
        return userId;
    }

    private void step(int number, String node, Object output) {
        jdbc.update("INSERT INTO agent_step(run_id,step_no,node,status,output_json) VALUES (?,?,?,'SUCCESS',?)",
                run, number, node, json.writeValueAsString(output));
    }

    private void replaceStep(String node, Object output) {
        jdbc.update("UPDATE agent_step SET output_json=? WHERE run_id=? AND node=?", json.writeValueAsString(output),
                run, node);
    }

    private long count(String sql, Object... arguments) {
        return Objects.requireNonNull(jdbc.queryForObject(sql, Long.class, arguments));
    }

    private long userPlanCount() {
        return count("SELECT COUNT(*) FROM workout_plan WHERE user_id=?", user);
    }

    private Long linkedPlan() {
        return jdbc.queryForObject("SELECT id FROM workout_plan WHERE confirmed_run_id=?", Long.class, run);
    }

    private Map<String, Object> snapshot() {
        Map<String, Object> values = new LinkedHashMap<>(jdbc.queryForMap("SELECT * FROM agent_run WHERE id=?", run));
        values.put("planCount", count("SELECT COUNT(*) FROM workout_plan"));
        values.put("dayCount", count("SELECT COUNT(*) FROM workout_plan_day"));
        values.put("exerciseCount", count("SELECT COUNT(*) FROM workout_plan_exercise"));
        values.put("auditCount", count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
        values.put("idempotencyRows", jdbc.queryForList(
                "SELECT * FROM idempotency_record WHERE user_id=? ORDER BY id", user));
        return values;
    }

    private void assertState(String status, String confirmation, boolean completed) {
        var row = jdbc.queryForMap("SELECT status,confirmation_status,completed_at FROM agent_run WHERE id=?", run);
        assertEquals(status, row.get("status"));
        assertEquals(confirmation, row.get("confirmation_status"));
        assertEquals(completed, row.get("completed_at") != null);
    }

    private void assertPendingUnchanged() {
        assertState("WAITING_CONFIRMATION", "PENDING", false);
        assertEquals(0L, userPlanCount());
        assertEquals(0L, count("SELECT COUNT(*) FROM audit_log WHERE run_id=?", run));
        assertEquals(0L, idempotencyCount());
    }

    private void assertStoredInvalid() {
        var before = snapshot();
        assertBusiness("AGENT_DRAFT_INVALID", HttpStatus.INTERNAL_SERVER_ERROR, () -> decide(true));
        assertEquals(before, snapshot());
        assertPendingUnchanged();
    }

    private BusinessException assertBusiness(String code, HttpStatus status,
            org.junit.jupiter.api.function.Executable action) {
        var error = assertThrows(BusinessException.class, action);
        assertEquals(code, error.getCode());
        assertEquals(status, error.getStatus());
        return error;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static WorkoutPlanRequirements requirements() {
        return new WorkoutPlanRequirements("MUSCLE_GAIN", START, START.plusDays(6), 1, 3, 45,
                List.of(1, 3, 5), EquipmentScope.BODYWEIGHT_ONLY);
    }

    private static WorkoutCandidateSelection selection(long exerciseId) {
        return new WorkoutCandidateSelection(WorkoutCandidateSelection.Status.READY,
                List.of(new WorkoutExerciseCandidate(exerciseId, "俯卧撑", "BEGINNER", List.of("胸部"), 90, List.of(),
                        List.of())),
                List.of(), null);
    }

    private static WorkoutPlanDraft draft(long exerciseId) {
        var exercise = new WorkoutPlanExerciseRequest(exerciseId, 3, 8, 12, null, 90, null, null);
        var days = List.of(1, 3, 5).stream()
                .map(day -> new WorkoutPlanDayRequest(day, "验收训练日", 30, null, List.of(exercise))).toList();
        return new WorkoutPlanDraft(new WorkoutPlanCreateRequest("确认验收计划", "MUSCLE_GAIN", START,
                START.plusDays(6), 1, 3, days), WARNINGS, ASSUMPTIONS);
    }

    static final class MutableClock extends Clock {
        private volatile Instant instant = NOW;

        void set(Instant value) {
            instant = value;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = { AgentRunMapper.class, WorkoutPlanMapper.class, ExerciseMapper.class,
            MemberProfileMapper.class })
    @Import({ AgentConversationService.class, AgentConfirmationService.class, AgentConfirmationIdempotencyService.class,
            ConfirmationRequestFingerprint.class, WorkoutService.class, AgentConfirmationController.class,
            WorkoutCatalogLockService.class, WorkoutConfirmationContextLoader.class,
            WorkoutConfirmationRevalidator.class, WorkoutExerciseCandidateLoader.class,
            WorkoutExerciseEligibilityEvaluator.class, HealthProfileService.class, UserEquipmentService.class,
            AvoidedExerciseService.class, WorkoutPlanRevisionService.class })
    static class TestConfiguration {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        }

        @Bean(initMethod = "migrate")
        Flyway flyway(DataSource source) {
            return Flyway.configure().dataSource(source).load();
        }

        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway) throws Exception {
            var configuration = new MybatisConfiguration();
            configuration.setMapUnderscoreToCamelCase(true);
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setConfiguration(configuration);
            var pagination = new com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor();
            pagination.addInnerInterceptor(new com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor(
                    com.baomidou.mybatisplus.annotation.DbType.MYSQL));
            factory.setPlugins(pagination);
            return factory.getObject();
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource source) {
            return new JdbcTemplate(source);
        }

        // Workout-only fixture: meal confirmation uses the real nutrition service in
        // its own integration tests.
        @Bean
        NutritionService nutritionService() {
            return org.mockito.Mockito.mock(NutritionService.class);
        }

        @Bean
        MealPlanService mealPlanService() {
            return org.mockito.Mockito.mock(MealPlanService.class);
        }

        @Bean
        JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        MutableClock clock() {
            return new MutableClock();
        }

        @Bean(destroyMethod = "close")
        ValidatorFactory validatorFactory() {
            return Validation.buildDefaultValidatorFactory();
        }

        @Bean
        WorkoutPlanDraftValidator draftValidator(ValidatorFactory factory) {
            return new WorkoutPlanDraftValidator(factory.getValidator());
        }
    }
}
