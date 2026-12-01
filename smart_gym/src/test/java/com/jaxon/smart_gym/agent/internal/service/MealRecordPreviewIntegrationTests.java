package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.sql.DataSource;

import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.RowBounds;
import org.apache.ibatis.session.ResultHandler;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContextLoader;
import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.dto.*;
import com.jaxon.smart_gym.agent.internal.gateway.*;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.prompt.*;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.identity.internal.service.RefreshTokenService;
import com.jaxon.smart_gym.training.internal.mapper.ExerciseMapper;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutSessionCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutFeedbackRequest;
import com.jaxon.smart_gym.workout.internal.mapper.WorkoutPlanMapper;
import com.jaxon.smart_gym.workout.internal.service.WorkoutService;
import com.jaxon.smart_gym.nutrition.internal.dto.request.MealRecordCreateRequest;
import com.jaxon.smart_gym.nutrition.internal.dto.request.MealPlanCreateRequest;
import com.jaxon.smart_gym.nutrition.internal.mapper.FoodMapper;
import com.jaxon.smart_gym.nutrition.internal.service.*;
import com.jaxon.smart_gym.profile.internal.mapper.AllergenMapper;

import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

/** 独立 MySQL、真实目录/营养/编排/租约/事务；模型仅使用本地 Mockito 替身。 */
@Testcontainers
@SpringJUnitConfig(MealRecordPreviewIntegrationTests.Config.class)
class MealRecordPreviewIntegrationTests {
    private static final long USER = 98123L, OTHER = 98124L;
    private static final LocalDate DATE = LocalDate.of(2026, 11, 23);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Instant SUBMITTED = Instant.parse("2026-11-23T04:00:00Z");
    private static final List<String> PROTECTED = List.of("meal_record", "meal_record_item", "daily_nutrition_summary",
            "agent_workout_task_snapshot");
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withDatabaseName("meal_preview_test").withCommand("--skip-log-bin");
    @Autowired JdbcTemplate jdbc;
    @Autowired FoodCatalogService foods;
    @Autowired NutritionService nutrition;
    @Autowired MealPlanService mealPlans;
    @Autowired MealRecordPreviewService previews;
    @Autowired AgentModelGateway gateway;
    @Autowired HealthCoachContextLoader health;
    @Autowired AgentRunOrchestrator orchestrator;
    @Autowired AgentRunTransactionService transactions;
    @Autowired AgentTaskService tasks;
    @Autowired AgentRunService runs;
    @Autowired AgentConfirmationService confirmation;
    @Autowired AgentTaskWorker worker;
    @Autowired WorkoutTaskStateStore states;
    @Autowired AgentConversationService conversations;
    private final List<String> revisionEventNames = new ArrayList<>();
    private final List<Object> revisionEventPayloads = new ArrayList<>();
    @Autowired WorkoutPlanRequirementsResolver workoutResolver;
    @Autowired WorkoutService workouts;
    @Autowired WorkoutExerciseCandidateLoader workoutCandidates;
    @Autowired WorkoutPlanDraftGenerator workoutGenerator;
    @Autowired SqlAudit audit;
    private String conversation, foodName;
    private long foodId;

    @BeforeEach void setUp() {
        reset(gateway, health, workoutResolver, workoutCandidates, workoutGenerator); audit.reads.clear();
        jdbc.execute("DROP TRIGGER IF EXISTS meal_preview_fail_complete");
        conversation = "meal_" + UUID.randomUUID();
        foodName = "验收鸡蛋_" + UUID.randomUUID();
        jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES (?,?,'饮食预览验收')", conversation, USER);
        foodId = insertFood(foodName, "ACTIVE");
        addNutrition(foodId, "100", "g", "143", "12.6", "1.1", "9.5", "0");
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new AgentIntentDecision(AgentIntent.MEAL_RECORD, false, null, null);
        });
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "模型抽取不能持有数据库事务");
            AgentPrompt prompt = call.getArgument(0);
            assertNull(prompt.context()); assertTrue(prompt.history().isEmpty());
            return parsed("TODAY", "08:00", "100", "g");
        });
    }
    @AfterEach void cleanup() {
        jdbc.execute("DROP TRIGGER IF EXISTS meal_preview_fail_complete");
        jdbc.update("DELETE FROM food_allergy WHERE user_id=?", USER);
        jdbc.update("DELETE FROM dietary_restriction WHERE user_id=?", USER);
        jdbc.update("DELETE FROM food_preference WHERE user_id=?", USER);
        jdbc.update("UPDATE food SET status='INACTIVE' WHERE id=?", foodId);
    }

    @Test void piecesAndTimeOnlyFollowupReachConfirmablePreviewUsingPersistedState() {
        jdbc.update("INSERT INTO food_serving(food_id,name,amount,unit,gram_weight,is_default) VALUES (?,'1个',50,'g',50,1)", foodId);
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(
                new MealRecordExtraction("BREAKFAST","TODAY",null,List.of(new MealRecordExtraction.Item(foodName,new BigDecimal("2"),"个"))));
        var before = businessSnapshot();
        var first = orchestrator.execute(USER, conversation, mealTurn("早餐两个" + foodName));
        assertEquals(AgentRunStatus.COMPLETED,first.status());
        assertTrue(first.content().contains("只需补充时间"));
        assertEquals(1,count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='MEAL_RECORD_PENDING'",first.runId()));
        assertEquals(before,businessSnapshot());
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(((AgentPrompt)call.getArgument(0)).systemPrompt().contains(foodName));
            return new MealRecordExtraction(null,null,"08:30",List.of());
        });
        var second = orchestrator.execute(USER, conversation, mealTurn("08:30"));
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION,second.status());
        var meal = (Map<?,?>)second.detail().draft().get("mealRecord");
        assertEquals("BREAKFAST",meal.get("mealType"));
        assertTrue(((List<?>)meal.get("portionNotes")).getFirst().toString().contains("1个 ≈ 50g"));
        assertEquals(100.0,((Number)((Map<?,?>)((List<?>)meal.get("items")).getFirst()).get("amount")).doubleValue());
        assertEquals(before,businessSnapshot());
        long id = decide(second.runId(),true,"meal-pieces-confirm").data().createdResources().getFirst().id();
        assertEquals(1,count("SELECT COUNT(*) FROM meal_record WHERE id=?",id));
        assertEquals(id,decide(second.runId(),true,"meal-pieces-replay").data().createdResources().getFirst().id());
    }

    @Test void catalogSearchConfirmationRetainsPreviouslyProvidedQuantity() {
        String generic = foodName.substring(5);
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(
                new MealRecordExtraction("BREAKFAST","TODAY","08:00",List.of(new MealRecordExtraction.Item(generic,new BigDecimal("100"),"g"))));
        var first = orchestrator.execute(USER,conversation,mealTurn("记录早餐" + generic + "100克"));
        assertTrue(first.content().contains("搜索到")); assertTrue(first.content().contains(foodName));
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(
                new MealRecordExtraction(null,null,null,List.of(new MealRecordExtraction.Item(foodName,null,null))));
        var second = orchestrator.execute(USER,conversation,mealTurn(foodName));
        assertCompletedPreview(second);
        var meal = (Map<?,?>) second.detail().draft().get("mealRecord");
        assertEquals(1,((List<?>)meal.get("items")).size());
    }

    @Test void pendingMealLookupIsAnchoredToCurrentUserConversationAndRequest() {
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(parsed("TODAY",null,"100","g"));
        orchestrator.execute(USER,conversation,request());
        var next = transactions.start(USER,conversation,mealTurn("08:30"));
        var run = next.run();
        assertNotNull(previews.loadPending(USER,conversation,run.getId(),run.getRequestMessageId()));
        assertNull(previews.loadPending(OTHER,conversation,run.getId(),run.getRequestMessageId()));
        assertNull(previews.loadPending(USER,"different-conversation",run.getId(),run.getRequestMessageId()));
        assertNull(previews.loadPending(USER,conversation,run.getId(),"different-message"));
    }

    @Test void failedClarificationDoesNotPublishPendingMealOrAssistantMessage() {
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(parsed("TODAY",null,"100","g"));
        jdbc.execute("CREATE TRIGGER meal_preview_fail_complete BEFORE UPDATE ON agent_run FOR EACH ROW BEGIN IF NEW.status='COMPLETED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='meal clarification failure'; END IF; END");
        assertThrows(BusinessException.class,()->orchestrator.execute(USER,conversation,request()));
        String run = onlyRun();
        assertEquals(0,count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='MEAL_RECORD_PENDING'",run));
        assertEquals(0,count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'",run));
    }

    @Test void publishedPreviewStopsReusingOldPendingMeal() {
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(parsed("TODAY",null,"100","g"));
        orchestrator.execute(USER,conversation,request());
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(new MealRecordExtraction(null,null,"08:00",List.of()));
        var ready = orchestrator.execute(USER,conversation,mealTurn("08:00"));
        assertCompletedPreview(ready);
        var next = transactions.start(USER,conversation,mealTurn("再记一餐"));
        assertNull(previews.loadPending(USER,conversation,next.run().getId(),next.run().getRequestMessageId()));
    }

    @Test void unrelatedAnswerStopsReusingOldPendingMeal() {
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(parsed("TODAY",null,"100","g"));
        orchestrator.execute(USER,conversation,request());
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(
                new AgentIntentDecision(AgentIntent.FITNESS_QA,false,null,QaContextRequirement.NONE));
        when(gateway.stream(any())).thenReturn(Flux.just(new AgentModelChunk("通用营养知识")));
        orchestrator.execute(USER,conversation,mealTurn("一个鸡蛋多少热量"));
        var next = transactions.start(USER,conversation,mealTurn("08:30"));
        assertNull(previews.loadPending(USER,conversation,next.run().getId(),next.run().getRequestMessageId()));
    }

    @Test void seededEggAndMilkPortionsProduceExplainedPreview() {
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(
                new MealRecordExtraction("BREAKFAST","TODAY","08:00",List.of(
                        new MealRecordExtraction.Item("鸡蛋",new BigDecimal("2"),"个"),
                        new MealRecordExtraction.Item("低脂牛奶",BigDecimal.ONE,"杯"))));
        var before = businessSnapshot();
        var result = previews.prepare("早餐两个鸡蛋和一杯低脂牛奶",DATE,ZONE,SUBMITTED);
        var draft = ((MealRecordPreviewService.Ready)result).draft();
        assertEquals(0,new BigDecimal("100").compareTo(draft.items().getFirst().amount()));
        assertEquals(0,new BigDecimal("250").compareTo(draft.items().getLast().amount()));
        assertEquals("ml",draft.items().getLast().unit());
        assertEquals(2,draft.portionNotes().size());
        assertEquals(before,businessSnapshot());
    }

    private SendMessageRequest mealTurn(String content) {
        return new SendMessageRequest(content,UUID.randomUUID().toString(),new SendMessageRequest.MessageContext("2026-11-23","Asia/Shanghai"));
    }

    @Test void v26MealPlanMigrationWasApplied() {
        assertEquals("26", jdbc.queryForObject(
                "SELECT version FROM flyway_schema_history WHERE success=1 AND version='26'", String.class));
    }
    @Test void exactLookupExcludesInactiveAndFuzzyMatchesAndTrimsName() {
        insertFood(foodName, "INACTIVE"); insertFood(foodName + "煎", "ACTIVE");
        assertEquals(List.of(foodId), foods.findActiveIdsByExactName("  " + foodName + "  "));
        assertTrue(foods.findActiveIdsByExactName(foodName.substring(1)).isEmpty());
        assertTrue(foods.findActiveIdsByExactName("' OR 1=1 --").isEmpty());
    }
    @Test void duplicateLookupReturnsTwoOrderedIdsAndNeverArbitrarilySelects() {
        long second = insertFood(foodName, "ACTIVE"); insertFood(foodName, "ACTIVE");
        assertEquals(List.of(foodId, second), foods.findActiveIdsByExactName(foodName));
        var before = businessSnapshot();
        assertTrue(preview().contains("多个同名条目")); assertEquals(before, businessSnapshot());
    }
    @ParameterizedTest @NullAndEmptySource @ValueSource(strings = {" ", "\t"})
    void invalidCatalogNamesAreRejectedBeforeSql(String name) {
        int before = audit.reads.size();
        assertThrows(IllegalArgumentException.class, () -> foods.findActiveIdsByExactName(name));
        assertEquals(before, audit.reads.size());
    }
    @Test void tooLongCatalogNameIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> foods.findActiveIdsByExactName("蛋".repeat(129)));
    }
    @Test void directPreviewRunsQueriesInReadOnlyTransactionAndNeverWrites() {
        var before = businessSnapshot(); audit.reads.clear();
        var result = nutrition.previewMealRecord(mealRequest("100", "g"));
        assertEquals(new BigDecimal("143.00"), result.totalNutrition().calories());
        assertFalse(result.items().getFirst().confirmedByUser());
        assertEquals(new BigDecimal("1.000"), result.items().getFirst().confidence());
        assertFalse(audit.reads.isEmpty());
        assertTrue(audit.reads.stream().allMatch(r -> r.active() && r.readOnly()), "营养计算的实际 SQL 必须处于只读事务");
        assertEquals(before, businessSnapshot());
    }
    @Test void choosesHundredGramRowEvenWhenSmallerServingWasInsertedFirst() {
        jdbc.update("DELETE FROM food_nutrition WHERE food_id=?", foodId);
        addNutrition(foodId, "50", "g", "999", "99", "99", "99", "99");
        addNutrition(foodId, "100", "g", "143", "12.6", "1.1", "9.5", "0");
        addNutrition(foodId, "100", "g", "500", "50", "50", "50", "5");
        var result = nutrition.previewMealRecord(mealRequest("150", "g"));
        assertEquals(new BigDecimal("214.50"), result.totalNutrition().calories());
        assertEquals(new BigDecimal("18.90"), result.totalNutrition().proteinG());
    }
    @Test void mlUsesMatchingUnitAndActualServingSizeRatherThanPer100g() {
        addNutrition(foodId, "250", "ml", "150", "8", "12", "7", "0");
        addNutrition(foodId, "200", "ml", "999", "99", "99", "99", "0");
        var result = nutrition.previewMealRecord(mealRequest("125", "ml"));
        assertEquals(new BigDecimal("75.00"), result.totalNutrition().calories());
        assertEquals(new BigDecimal("4.00"), result.totalNutrition().proteinG());
    }
    @Test void roundsEachItemHalfUpBeforeAddingMealTotals() {
        jdbc.update("DELETE FROM food_nutrition WHERE food_id=?", foodId);
        addNutrition(foodId, "100", "g", "1", "1", "1", "1", "1");
        var request = new MealRecordCreateRequest(OffsetDateTime.parse("2026-11-23T08:00+08:00"), "BREAKFAST",
                List.of(new MealRecordCreateRequest.Item(foodId, new BigDecimal("0.5"), "g", false),
                        new MealRecordCreateRequest.Item(foodId, new BigDecimal("0.5"), "g", false)), "AGENT", null);
        var draft = nutrition.previewMealRecord(request);
        assertEquals(new BigDecimal("0.01"), draft.items().getFirst().estimatedNutrition().calories());
        assertEquals(new BigDecimal("0.02"), draft.totalNutrition().calories());
        assertEquals(new BigDecimal("0.02"), draft.totalNutrition().fiberG());
    }
    @ParameterizedTest @ValueSource(strings = {"0.001", "33.333", "5000"})
    void previewAndManualSaveShareCalculationAndUtcSummaryDay(String amount) {
        var request = mealRequest(amount, "g");
        var before = businessSnapshot();
        var draft = nutrition.previewMealRecord(request);
        assertEquals(before, businessSnapshot());
        var saved = nutrition.createMealRecord(USER, request);
        assertEquals(draft.totalNutrition(), saved.totalNutrition());
        var previewItem = draft.items().getFirst();
        var savedItem = saved.items().getFirst();
        assertEquals(previewItem.foodId(), savedItem.foodId());
        assertEquals(previewItem.foodNameSnapshot(), savedItem.foodNameSnapshot());
        assertEquals(0, previewItem.amount().compareTo(savedItem.amount()));
        assertEquals(previewItem.unit(), savedItem.unit());
        assertEquals(previewItem.estimatedNutrition(), savedItem.estimatedNutrition());
        assertEquals(previewItem.confidence(), savedItem.confidence());
        assertEquals(previewItem.confirmedByUser(), savedItem.confirmedByUser());
        assertEquals(request.eatenAt().toInstant(), saved.eatenAt().toInstant());
        assertEquals(1, count("SELECT COUNT(*) FROM meal_record_item WHERE meal_record_id=?", saved.id()));
        assertEquals(saved.totalNutrition().calories(), jdbc.queryForObject(
                "SELECT total_calories FROM meal_record WHERE id=?", BigDecimal.class, saved.id()));
        assertEquals(new BigDecimal("1"), jdbc.queryForObject(
                "SELECT CAST(meal_count AS DECIMAL) FROM daily_nutrition_summary WHERE user_id=? AND summary_date='2026-11-22'", BigDecimal.class, USER));
        // 清理仅本例创建的数据，保持跨例隔离；其他测试还会通过快照检查现有记录不被更新。
        jdbc.update("DELETE FROM meal_record_item WHERE meal_record_id=?", saved.id());
        jdbc.update("DELETE FROM meal_record WHERE id=?", saved.id());
        jdbc.update("DELETE FROM daily_nutrition_summary WHERE user_id=? AND summary_date='2026-11-22'", USER);
    }
    @ParameterizedTest @ValueSource(strings = {"INACTIVE", "DELETED"})
    void unavailableFoodIsNotAutomaticallySubstituted(String status) {
        jdbc.update("UPDATE food SET status=? WHERE id=?", status, foodId);
        var before = businessSnapshot();
        assertTrue(preview().contains("未找到")); assertEquals(before, businessSnapshot());
        var error = assertThrows(BusinessException.class, () -> nutrition.previewMealRecord(mealRequest("100", "g")));
        assertEquals("FOOD_NOT_FOUND", error.getCode());
    }
    @Test void unsupportedNutritionUnitPromptsRepairWithoutWriting() {
        var before = businessSnapshot();
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(parsed("TODAY", "08:00", "100", "ml"));
        assertTrue(preview().contains("不支持所填单位")); assertEquals(before, businessSnapshot());
    }
    @Test void laterInvalidFoodPreventsPartialMealPersistence() {
        var before = businessSnapshot();
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(new MealRecordExtraction(
                "BREAKFAST", "TODAY", "08:00", List.of(new MealRecordExtraction.Item(foodName, new BigDecimal("100"), "g"),
                new MealRecordExtraction.Item("缺失食物", new BigDecimal("100"), "g"))));
        assertTrue(previews.prepareReply(foodName + " 缺失食物", DATE, ZONE, SUBMITTED).contains("未找到"));
        assertEquals(before, businessSnapshot());
    }
    @Test void realRunPersistsPendingDraftAndReplaysWithoutCallingModelsAgain() {
        var before = businessSnapshot(); var request = request();
        var response = orchestrator.execute(USER, conversation, request);
        assertCompletedPreview(response); assertEquals(before, businessSnapshot());
        assertEquals(response.content(), jdbc.queryForObject("SELECT content FROM agent_message WHERE id=?", String.class, response.assistantMessageId()));
        var replay = orchestrator.execute(USER, conversation, request);
        assertEquals(response, replay);
        verify(gateway).generateStructured(any(), eq(MealRecordExtraction.class));
        verify(gateway).generateStructured(any(), eq(AgentIntentDecision.class));
        verify(gateway, never()).stream(any()); verifyNoInteractions(health);
        assertEquals(1, count("SELECT COUNT(*) FROM agent_run WHERE conversation_id=?", conversation));
    }
    @Test void workerPublishesStructuredPreviewOnlyAfterDraftCommit() {
        var before = businessSnapshot();
        var started = transactions.start(USER, conversation, request());
        String run = started.run().getId();
        var events = new ArrayList<String>();
        worker.execute(USER, run, (name, data) -> {
            events.add(name);
            if (name.equals("plan_preview")) {
                var event = (AgentRunEventSink.PlanPreview) data;
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals(AgentDraftType.MEAL_RECORD, event.draftType());
                assertEquals(runs.getDetail(USER, run).draft(), event.draft());
                assertEquals(AgentRunStatus.WAITING_CONFIRMATION, runs.getDetail(USER, run).status());
                assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, run));
                assertEquals(before, businessSnapshot());
            }
        }, () -> {});
        assertEquals(1, Collections.frequency(events, "plan_preview"));
        assertEquals(1, Collections.frequency(events, "token"));
        assertTrue(events.indexOf("plan_preview") < events.indexOf("done"));
    }
    static Stream<Arguments> submissionDates() { return Stream.of(
            Arguments.of(null, null, "2026-11-22T16:45:00", "2026-11-22T00:30Z"),
            Arguments.of(null, null, "2026-11-23T00:45:00", "2026-11-23T00:30Z"),
            Arguments.of("2026-11-23", "Asia/Shanghai", "2026-11-22T16:45:00", "2026-11-23T00:30+08:00"),
            Arguments.of("2026-11-20", "Asia/Shanghai", "2026-11-22T16:45:00", "2026-11-20T00:30+08:00")); }
    @ParameterizedTest @MethodSource("submissionDates")
    void queuedExecutionResolvesDatesAgainstPersistedSubmissionAndRequestZone(String date, String zone, String created, String expected) {
        var request = new SendMessageRequest(foodName, UUID.randomUUID().toString(), date == null ? null : new SendMessageRequest.MessageContext(date, zone));
        var started = transactions.start(USER, conversation, request);
        jdbc.update("UPDATE agent_run SET created_at=? WHERE id=?", LocalDateTime.parse(created), started.run().getId());
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(parsed("TODAY", "00:30", "100", "g"));
        var claim = tasks.tryClaim(started.run().getId());
        var result = orchestrator.executeStarted(new AgentTaskExecution(claim.run(), claim.lease(), request), AgentRunEventSink.NOOP);
        var meal = (Map<?, ?>) result.detail().draft().get("mealRecord");
        assertEquals(OffsetDateTime.parse(expected), OffsetDateTime.parse((String) meal.get("eatenAt")));
    }
    @ParameterizedTest @ValueSource(strings = {"AGENT_MODEL_TIMEOUT", "AGENT_MODEL_QUOTA_EXCEEDED", "AGENT_OUTPUT_INVALID"})
    void modelErrorsFailRunAndTaskWithoutMealOrAssistantMessage(String code) {
        var before = businessSnapshot();
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenThrow(new BusinessException(code, "测试失败", HttpStatus.BAD_GATEWAY));
        var error = assertThrows(BusinessException.class, () -> orchestrator.execute(USER, conversation, request()));
        assertEquals(code, error.getCode());
        String run = onlyRun();
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, run).status());
        assertEquals(code, runs.getDetail(USER, run).errorCode());
        assertEquals("FAILED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, run));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='PREPARE_MEAL_RECORD_PREVIEW' AND status='FAILED'", run));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", run));
        assertEquals(before, businessSnapshot());
    }
    @Test void missingAmountProducesOrdinaryCompletedRepairReplyWithoutDraft() {
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenReturn(parsed("TODAY", "08:00", null, "g"));
        var before = businessSnapshot();
        var result = orchestrator.execute(USER, conversation, request());
        assertEquals(AgentRunStatus.COMPLETED, result.status()); assertTrue(result.content().contains("有效份量"));
        assertNull(runs.getDetail(USER, result.runId()).draftType());
        assertEquals(before, businessSnapshot());
    }
    @Test void lostLeaseAfterExtractionCannotPublishPreviewOrFailure() {
        var before = businessSnapshot(); var request = request();
        var claim = tasks.tryClaim(transactions.start(USER, conversation, request).run().getId());
        when(gateway.generateStructured(any(), eq(MealRecordExtraction.class))).thenAnswer(call -> {
            jdbc.update("UPDATE agent_run_task SET lease_until=DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 1 SECOND) WHERE run_id=?", claim.run().getId());
            return parsed("TODAY", "08:00", "100", "g");
        });
        var events = new ArrayList<String>();
        assertThrows(AgentExecutionLostException.class, () -> orchestrator.executeStarted(
                new AgentTaskExecution(claim.run(), claim.lease(), request), (name, data) -> events.add(name)));
        assertEquals(AgentRunStatus.RUNNING, runs.getDetail(USER, claim.run().getId()).status());
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", claim.run().getId()));
        assertFalse(events.contains("token")); assertEquals(before, businessSnapshot());
        assertTrue(tasks.expire(claim.run().getId()));
    }
    @Test void assistantSaveFailureRollsBackAndNeverEmitsPreviewToken() {
        var before = businessSnapshot(); var request = request();
        var claim = tasks.tryClaim(transactions.start(USER, conversation, request).run().getId());
        jdbc.execute("CREATE TRIGGER meal_preview_fail_complete BEFORE UPDATE ON agent_run FOR EACH ROW BEGIN IF NEW.status='WAITING_CONFIRMATION' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance meal completion failure'; END IF; END");
        var events = new ArrayList<String>();
        assertThrows(BusinessException.class, () -> orchestrator.executeStarted(
                new AgentTaskExecution(claim.run(), claim.lease(), request), (name, data) -> events.add(name)));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", claim.run().getId()));
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, claim.run().getId()).status());
        assertEquals("FAILED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, claim.run().getId()));
        assertFalse(events.contains("token")); assertEquals(before, businessSnapshot());
    }
    @Test void genericEggCalorieQuestionNeverInvokesMealExtractionOrHealthRead() {
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(
                new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, QaContextRequirement.NONE));
        when(gateway.stream(any())).thenReturn(Flux.just(new AgentModelChunk("通用营养知识")));
        var before = businessSnapshot();
        var result = orchestrator.execute(USER, conversation, new SendMessageRequest("一个鸡蛋多少热量", UUID.randomUUID().toString(), null));
        assertEquals("通用营养知识", result.content());
        verify(gateway, never()).generateStructured(any(), eq(MealRecordExtraction.class)); verifyNoInteractions(health);
        assertEquals(before, businessSnapshot());
    }
    @Test void mealPreviewPreservesExistingWorkoutSnapshotAndNutritionRows() {
        nutrition.createMealRecord(OTHER, mealRequest("100", "g"));
        var priorRequest = new SendMessageRequest("安排训练计划", UUID.randomUUID().toString(), null);
        var prior = transactions.start(USER, conversation, priorRequest);
        var claimed = tasks.tryClaim(prior.run().getId());
        var context = states.load(USER, conversation, claimed.run().getId(), claimed.run().getRequestMessageId());
        var merged = WorkoutTaskStatePolicy.accumulate(context, WorkoutTaskState.Action.CONTINUE,
                WorkoutTaskTestFixtures.fullPatch(), DATE);
        var state = new WorkoutTaskState(1, merged.taskId(), WorkoutTaskState.Phase.READY,
                merged.explicit(), merged.sources(), List.of(), null);
        transactions.complete(USER, claimed.run().getId(), "已保存训练条件", claimed.lease().token(),
                new WorkoutTaskState.Update(context, state));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_workout_task_snapshot WHERE conversation_id=?", conversation));
        var before = businessSnapshot();
        var result = orchestrator.execute(USER, conversation, request());
        assertCompletedPreview(result);
        assertEquals(before, businessSnapshot(), "已有饮食、汇总和训练任务版本不得改变");
    }

    @Test void otherUserCannotReplayMealPreviewRun() {
        var result = orchestrator.execute(USER, conversation, request());
        assertThrows(BusinessException.class, () -> transactions.replay(OTHER, result.runId()));
    }

    @Test void singleDayPlanPreviewsPublishesAndConfirmsOnce() {
        planModel(foodId, "g");
        var request = planRequest("帮我安排明天的三餐");
        var started = transactions.start(USER, conversation, request);
        String runId = started.run().getId();
        var events = new ArrayList<String>();
        worker.execute(USER, runId, (name, data) -> events.add(name), () -> {});
        var detail = runs.getDetail(USER, runId);
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, detail.status());
        assertEquals(AgentDraftType.MEAL_PLAN, detail.draftType());
        assertTrue(events.contains("plan_preview"));
        var draft = JsonMapper.builder().build().valueToTree(detail.draft().get("mealPlan"));
        assertEquals("2026-11-24", draft.get("date").asString());
        assertEquals(0, new BigDecimal("429").compareTo(draft.get("totalNutrition").get("calories").decimalValue()));
        assertEquals(0, count("SELECT COUNT(*) FROM meal_plan WHERE confirmed_run_id=?", runId));
        var first = decidePlan(runId, true, "plan-first");
        assertEquals(first, decidePlan(runId, true, "plan-first"));
        assertEquals(first, decidePlan(runId, true, "plan-other-key"));
        assertEquals(AgentRunStatus.CONFIRMED, first.data().status());
        var resource = first.data().createdResources().getFirst();
        assertEquals(AgentDraftType.MEAL_PLAN, resource.type());
        var saved = mealPlans.getPlan(USER, resource.id());
        assertEquals("DRAFT", saved.status());
        assertEquals("AGENT", saved.source());
        assertEquals(LocalDate.of(2026, 11, 24), saved.date());
        assertEquals(3, saved.days().getFirst().meals().size());
        assertEquals(0, new BigDecimal("429").compareTo(saved.estimatedNutrition().calories()));
        assertEquals(1, count("SELECT COUNT(*) FROM meal_plan WHERE confirmed_run_id=?", runId));
        verifyNoInteractions(health);
        verify(gateway).generateStructured(any(), eq(AgentMealPlanDraftService.ProposedPlan.class));
    }

    @Test void generationUsesTargetEffectiveOnTheRequestedDateAndNoOtherUserData() {
        LocalDate requestedDate = DATE.plusDays(10);
        jdbc.update("INSERT INTO nutrition_target(user_id,effective_date,goal,calories) VALUES (?,?,'FAT_LOSS',1850)", USER, requestedDate);
        jdbc.update("INSERT INTO nutrition_target(user_id,effective_date,goal,calories) VALUES (?,?,'MUSCLE_GAIN',2900)", OTHER, requestedDate);
        try {
            planModel(foodId, "g");
            var result = orchestrator.execute(USER, conversation, planRequest("安排 " + requestedDate + " 的三餐"));
            assertEquals(AgentRunStatus.WAITING_CONFIRMATION, result.status());
            var prompt = org.mockito.ArgumentCaptor.forClass(AgentPrompt.class);
            verify(gateway).generateStructured(prompt.capture(), eq(AgentMealPlanDraftService.ProposedPlan.class));
            assertTrue(prompt.getValue().systemPrompt().contains("1850"));
            assertFalse(prompt.getValue().systemPrompt().contains("MUSCLE_GAIN"));
            var draft = JsonMapper.builder().build().valueToTree(result.detail().draft().get("mealPlan"));
            assertEquals("FAT_LOSS", draft.get("goal").asString());
        } finally {
            jdbc.update("DELETE FROM nutrition_target WHERE effective_date=? AND user_id IN (?,?)", requestedDate, USER, OTHER);
        }
    }

    @Test void planConfirmationRollsBackBusinessRowsWhenRunUpdateFails() {
        planModel(foodId, "g");
        var runId = orchestrator.execute(USER, conversation, planRequest("安排三餐")).runId();
        var parents = count("SELECT COUNT(*) FROM meal_plan");
        var items = count("SELECT COUNT(*) FROM meal_plan_item");
        jdbc.execute("""
                CREATE TRIGGER meal_plan_fail_confirm BEFORE UPDATE ON agent_run FOR EACH ROW
                BEGIN
                  IF NEW.draft_type = 'MEAL_PLAN' AND NEW.status = 'CONFIRMED' THEN
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'acceptance meal plan confirmation failure';
                  END IF;
                END
                """);
        try {
            assertThrows(RuntimeException.class, () -> decidePlan(runId, true, "plan-rollback"));
            assertEquals(AgentRunStatus.WAITING_CONFIRMATION, runs.getDetail(USER, runId).status());
            assertEquals(parents, count("SELECT COUNT(*) FROM meal_plan"));
            assertEquals(items, count("SELECT COUNT(*) FROM meal_plan_item"));
            assertEquals(0, count("SELECT COUNT(*) FROM idempotency_record WHERE user_id=? AND idempotency_key=?", USER, "plan-rollback"));
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS meal_plan_fail_confirm");
        }
        assertEquals(AgentRunStatus.CONFIRMED, decidePlan(runId, true, "plan-rollback").data().status());
    }

    @Test void directPlanPreviewUsesExistingCalculatorWithoutInsertingAPlan() {
        int before = count("SELECT COUNT(*) FROM meal_plan WHERE user_id=?", USER);
        var meals = Stream.of("BREAKFAST", "LUNCH", "DINNER").map(type ->
                new MealPlanCreateRequest.MealRequest(type, null, List.of(new MealPlanCreateRequest.ItemRequest(
                        foodId, new BigDecimal("50"), "g", null)), null)).toList();
        var draft = mealPlans.previewSingleDay(USER, new MealPlanCreateRequest("验收", DATE, null, meals, List.of()));
        assertEquals(0, new BigDecimal("214.50").compareTo(draft.totalNutrition().calories()));
        assertEquals(before, count("SELECT COUNT(*) FROM meal_plan WHERE user_id=?", USER));
    }

    @ParameterizedTest @ValueSource(strings = {"nutrition", "inactive", "allergy", "preference", "restriction"})
    void planConfirmationRechecksChanges(String change) {
        planModel(foodId, "g");
        var runId = orchestrator.execute(USER, conversation, planRequest("安排明天的三餐")).runId();
        switch (change) {
            case "nutrition" -> jdbc.update("UPDATE food_nutrition SET calories=144 WHERE food_id=?", foodId);
            case "inactive" -> jdbc.update("UPDATE food SET status='INACTIVE' WHERE id=?", foodId);
            case "allergy" -> addAllergy();
            case "preference" -> jdbc.update("INSERT INTO food_preference(user_id,preference_type,preference_value) VALUES (?,'DISLIKED_FOOD',?)", USER, foodName);
            case "restriction" -> jdbc.update("INSERT INTO dietary_restriction(user_id,restriction_code) VALUES (?,'VEGAN')", USER);
            default -> throw new IllegalArgumentException(change);
        }
        var error = assertThrows(BusinessException.class, () -> decidePlan(runId, true, "plan-stale"));
        assertEquals("AGENT_CONFIRMATION_CONDITIONS_CHANGED", error.getCode());
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, runs.getDetail(USER, runId).status());
        assertEquals(0, count("SELECT COUNT(*) FROM meal_plan WHERE confirmed_run_id=?", runId));
    }

    @ParameterizedTest @ValueSource(strings = {"unknown", "unit", "allergy", "preference"})
    void mealPlanRejectsAnySelectionOutsideFilteredCandidates(String kind) {
        if (kind.equals("allergy")) addAllergy();
        if (kind.equals("preference")) {
            jdbc.update("INSERT INTO food_preference(user_id,preference_type,preference_value) VALUES (?,'DISLIKED_FOOD',?)", USER, foodName);
        }
        planModel(kind.equals("unknown") ? Long.MAX_VALUE : foodId, kind.equals("unit") ? "ml" : "g");
        var error = assertThrows(BusinessException.class,
                () -> orchestrator.execute(USER, conversation, planRequest("安排今天的三餐")));
        assertEquals("AGENT_OUTPUT_INVALID", error.getCode());
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, onlyRun()).status());
        assertEquals(0, count("SELECT COUNT(*) FROM meal_plan WHERE confirmed_run_id=?", onlyRun()));
    }

    @ParameterizedTest @ValueSource(strings = {"multi", "restricted", "edit"})
    void unsupportedPlanRequestsReplyWithoutCallingThePlanModel(String kind) {
        planModel(foodId, "g");
        if (kind.equals("restricted")) {
            jdbc.update("INSERT INTO dietary_restriction(user_id,restriction_code) VALUES (?,'VEGAN')", USER);
        }
        var result = orchestrator.execute(USER, conversation,
                planRequest(switch (kind) {
                    case "multi" -> "安排一周饮食计划";
                    case "edit" -> "把饮食计划里的牛奶换成豆浆";
                    default -> "安排明天的三餐";
                }));
        assertEquals(AgentRunStatus.COMPLETED, result.status());
        verify(gateway, never()).generateStructured(any(), eq(AgentMealPlanDraftService.ProposedPlan.class));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void planRejectionOrExpiryDoesNotCreateAPlan(boolean expired) {
        planModel(foodId, "g");
        var runId = orchestrator.execute(USER, conversation, planRequest("安排三餐")).runId();
        if (expired) jdbc.update("UPDATE agent_run SET draft_expires_at=UTC_TIMESTAMP(3) WHERE id=?", runId);
        var result = decidePlan(runId, false, "plan-reject");
        assertEquals(expired ? "AGENT_DRAFT_EXPIRED" : "OK", result.code());
        assertEquals(result, decidePlan(runId, false, "plan-reject"));
        assertEquals(0, count("SELECT COUNT(*) FROM meal_plan WHERE confirmed_run_id=?", runId));
    }

    @Test void mealPlanCanUseAnActiveWorkoutWithoutCreatingAnotherWorkout() {
        planModel(foodId, "g");
        long activeId = addActiveTrainingPlan(USER);
        try {
            var train = orchestrator.execute(USER, conversation, planRequest("按我今天已有的训练计划安排三餐"));
            var rest = orchestrator.execute(USER, conversation, planRequest("按我明天已有的训练计划安排三餐"));
            var json = JsonMapper.builder().build();
            var trainingLink = json.valueToTree(train.detail().draft().get("workoutMealLink"));
            assertEquals("TRAINING_DAY", trainingLink.get("dayType").asString());
            assertEquals(35, trainingLink.get("estimatedMinutes").asInt());
            assertEquals("REST_DAY", json.valueToTree(rest.detail().draft().get("workoutMealLink")).get("dayType").asString());
            assertEquals(AgentDraftType.MEAL_PLAN, train.detail().draftType());
            assertEquals(List.of(AgentDraftType.MEAL_PLAN), decidePlan(train.runId(), true, "active-training-meal")
                    .data().createdResources().stream().map(ConfirmRunResponse.CreatedResource::type).toList());
            assertEquals(0, count("SELECT COUNT(*) FROM workout_plan WHERE confirmed_run_id=?", train.runId()));
            verifyNoInteractions(health, workoutGenerator);
        } finally {
            jdbc.update("UPDATE workout_plan SET status='ARCHIVED' WHERE id=?", activeId);
        }
    }

    @Test void linkedMealRequestDoesNotUseAnotherUsersActiveTraining() {
        planModel(foodId, "g");
        long activeId = addActiveTrainingPlan(OTHER);
        try {
            var result = orchestrator.execute(USER, conversation, planRequest("按我今天已有的训练计划安排三餐"));
            assertEquals(AgentRunStatus.COMPLETED, result.status());
            assertTrue(result.content().contains("没有可按星期匹配的已激活训练计划"));
            verify(gateway, never()).generateStructured(any(), eq(AgentMealPlanDraftService.ProposedPlan.class));
        } finally {
            jdbc.update("UPDATE workout_plan SET status='ARCHIVED' WHERE id=?", activeId);
        }
    }

    private long addActiveTrainingPlan(long owner) {
        String name = "验收已激活计划_" + UUID.randomUUID();
        jdbc.update("INSERT INTO workout_plan(user_id,name,status,starts_on,ends_on) VALUES (?,?,'ACTIVE',?,?)",
                owner, name, DATE, DATE.plusDays(6));
        long planId = jdbc.queryForObject("SELECT id FROM workout_plan WHERE name=?", Long.class, name);
        jdbc.update("INSERT INTO workout_plan_day(plan_id,day_no,day_of_week,title,estimated_minutes) VALUES (?,1,1,'训练日',35)", planId);
        return planId;
    }

    @ParameterizedTest
    @CsvSource({"明天,2026-11-24,REST_DAY", "今天,2026-11-23,TRAINING_DAY", "2026-12-01,2026-12-01,OUTSIDE_PLAN"})
    void jointPreviewBindsTheMealDateToTheTrainingScheduleAndConfirmsOnce(String day, String date, String dayType) {
        jointModels(false);
        var started = transactions.start(USER, conversation,
                planRequest("制定一周的训练计划，每周练三次，安排" + day + "的三餐"));
        var runId = started.run().getId();
        var events = new ArrayList<String>();
        worker.execute(USER, runId, (name, data) -> events.add(name), () -> {});
        var detail = runs.getDetail(USER, runId);
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, detail.status());
        assertEquals(AgentDraftType.WORKOUT_AND_MEAL_PLAN, detail.draftType());
        assertTrue(events.contains("plan_preview"));
        var draft = JsonMapper.builder().build().valueToTree(detail.draft());
        assertTrue(draft.get("workoutPlan").get("days").isArray());
        assertEquals(date, draft.get("mealPlan").get("date").asString());
        assertEquals(dayType, draft.get("workoutMealLink").get("dayType").asString());
        var mealPrompt = ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway).generateStructured(mealPrompt.capture(), eq(AgentMealPlanDraftService.ProposedPlan.class));
        assertTrue(mealPrompt.getValue().systemPrompt().contains("\"dayType\":\"" + dayType + "\""));
        assertNoJointResources(runId);
        var confirmed = decideJoint(runId, true, "joint-first");
        assertEquals(AgentRunStatus.CONFIRMED, confirmed.data().status());
        assertEquals(List.of(AgentDraftType.WORKOUT_PLAN, AgentDraftType.MEAL_PLAN),
                confirmed.data().createdResources().stream().map(ConfirmRunResponse.CreatedResource::type).toList());
        assertEquals(confirmed, decideJoint(runId, true, "joint-first"));
        assertEquals(confirmed, decideJoint(runId, true, "joint-replay"));
        assertEquals(1, count("SELECT COUNT(*) FROM workout_plan WHERE confirmed_run_id=? AND status='DRAFT'", runId));
        assertEquals(1, count("SELECT COUNT(*) FROM meal_plan WHERE confirmed_run_id=? AND status='DRAFT'", runId));
    }

    @Test void jointClarificationKeepsTheOriginalMealDateAndMealRequest() {
        jointModels(true);
        var first = orchestrator.execute(USER, conversation, planRequest("安排训练计划，明天的三餐不要牛奶"));
        assertEquals(AgentRunStatus.COMPLETED, first.status());
        assertEquals("每周练几天？", first.content());
        var followup = new SendMessageRequest("每周三次", UUID.randomUUID().toString(),
                new SendMessageRequest.MessageContext(DATE.plusDays(1).toString(), ZONE.getId()));
        var second = orchestrator.execute(USER, conversation, followup);
        assertEquals(AgentDraftType.WORKOUT_AND_MEAL_PLAN, second.detail().draftType());
        var prompt = ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway).generateStructured(prompt.capture(), eq(AgentMealPlanDraftService.ProposedPlan.class));
        assertTrue(prompt.getValue().userMessage().contains("三餐不要牛奶"));
        var meal = JsonMapper.builder().build().valueToTree(second.detail().draft().get("mealPlan"));
        assertEquals(DATE.plusDays(1).toString(), meal.get("date").asString());
    }

    @Test void jointMealDateQuestionDoesNotGenerateUntilUserChoosesOneDay() {
        jointModels(false);
        var first = orchestrator.execute(USER, conversation, planRequest("制定训练计划，并安排连续三天的三餐"));
        assertEquals(AgentRunStatus.COMPLETED, first.status());
        assertTrue(first.content().contains("一次安排一天"));
        verifyNoInteractions(workoutGenerator);
        verify(gateway, never()).generateStructured(any(), eq(AgentMealPlanDraftService.ProposedPlan.class));
        var second = orchestrator.execute(USER, conversation, planRequest("明天"));
        assertEquals(AgentDraftType.WORKOUT_AND_MEAL_PLAN, second.detail().draftType());
    }

    @Test void changedMealNutritionRollsBackWorkoutAndItsChildren() {
        jointModels(false);
        var runId = orchestrator.execute(USER, conversation, planRequest("制定训练计划，并安排今天的三餐")).runId();
        var workoutDays = count("SELECT COUNT(*) FROM workout_plan_day");
        var workoutExercises = count("SELECT COUNT(*) FROM workout_plan_exercise");
        jdbc.update("UPDATE food_nutrition SET calories=190 WHERE food_id=?", foodId);
        var error = assertThrows(BusinessException.class, () -> decideJoint(runId, true, "joint-rollback"));
        assertEquals("AGENT_CONFIRMATION_CONDITIONS_CHANGED", error.getCode());
        assertNoJointResources(runId);
        assertEquals(workoutDays, count("SELECT COUNT(*) FROM workout_plan_day"));
        assertEquals(workoutExercises, count("SELECT COUNT(*) FROM workout_plan_exercise"));
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, runs.getDetail(USER, runId).status());
        assertEquals(0, count("SELECT COUNT(*) FROM idempotency_record WHERE user_id=? AND idempotency_key=?", USER, "joint-rollback"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectingOrExpiringJointPreviewCreatesNeitherPlan(boolean expired) {
        jointModels(false);
        var runId = orchestrator.execute(USER, conversation, planRequest("制定训练计划和一天三餐")).runId();
        if (expired) jdbc.update("UPDATE agent_run SET draft_expires_at=UTC_TIMESTAMP(3) WHERE id=?", runId);
        var outcome = decideJoint(runId, expired, "joint-decline-" + expired);
        assertEquals(expired ? AgentRunStatus.COMPLETED : AgentRunStatus.REJECTED, outcome.data().status());
        assertTrue(outcome.data().createdResources().isEmpty());
        assertNoJointResources(runId);
    }

    @Test void workoutRevisionClarifiesAcrossRunsThenConfirmsAndActivatesNewPlan() {
        var fixture = workoutAdjustmentFixture();
        var original = workouts.getPlan(USER, fixture.planId());
        int from = original.days().getFirst().dayOfWeek();
        int to = from == 7 ? 1 : from + 1;
        when(gateway.generateStructured(any(), eq(WorkoutRevisionResolver.Patch.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "模型抽取不能持有事务");
            return new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, from, null, List.of());
        });
        String first = executeRevision(fixture.planId(), original.version(), "原训练日没空");
        assertEquals(AgentRunStatus.COMPLETED, runs.getDetail(USER, first).status());
        assertEquals(1, count("SELECT COUNT(*) FROM agent_workout_task_snapshot WHERE source_run_id=?", first));
        assertNoJointResources(first);
        assertEquals(1, Collections.frequency(revisionEventNames, "token"));
        assertTrue(revisionEventNames.indexOf("token") < revisionEventNames.indexOf("done"));
        var clarification = revisionEventPayloads.stream().filter(AgentRunEventSink.Token.class::isInstance)
                .map(AgentRunEventSink.Token.class::cast).findFirst().orElseThrow();
        assertEquals("你希望把这次训练移到星期几？", clarification.content());
        assertEquals(clarification.content(), jdbc.queryForObject(
                "SELECT content FROM agent_message WHERE run_id=? AND role='ASSISTANT'", String.class, first));
        assertEquals(new SendMessageRequest.WorkoutRevisionRef(fixture.planId(), original.version()),
                conversations.getOwnedConversation(USER, conversation).workoutRevision());

        when(gateway.generateStructured(any(), eq(WorkoutRevisionResolver.Patch.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            AgentPrompt prompt = call.getArgument(0);
            assertTrue(prompt.userMessage().contains("pending"));
            return new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, null, to, List.of());
        });
        // 历史会话重进后，即使客户端漏带引用，也应从已提交状态继续，不能重新询问目标。
        String second = executeRevision(fixture.planId(), original.version(), "移到下一天", false);
        verify(gateway, never()).generateStructured(any(), eq(AgentIntentDecision.class));
        var detail = runs.getDetail(USER, second);
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, detail.status(), detail.errorCode());
        var tree = JsonMapper.builder().build().valueToTree(detail.draft());
        assertEquals(from, tree.get("revision").get("beforeDayOfWeek").asInt());
        assertEquals(to, tree.get("revision").get("afterDayOfWeek").asInt());
        assertEquals(to, tree.get("workoutPlan").get("days").get(0).get("dayOfWeek").asInt());
        assertNoJointResources(second);
        var confirmed = decideWorkoutAdjustment(second, "revision-accept");
        assertEquals(AgentRunStatus.CONFIRMED, confirmed.data().status());
        assertEquals(confirmed, decideWorkoutAdjustment(second, "revision-accept"));
        assertEquals(1, count("SELECT COUNT(*) FROM workout_plan WHERE confirmed_run_id=?", second));
        long savedId = confirmed.data().createdResources().getFirst().id();
        var saved = workouts.getPlan(USER, savedId);
        assertEquals("DRAFT", saved.status());
        assertEquals(to, saved.days().getFirst().dayOfWeek());
        assertEquals(original.days().getFirst().exercises().getFirst().sets(), saved.days().getFirst().exercises().getFirst().sets());
        assertEquals(from, workouts.getPlan(USER, fixture.planId()).days().getFirst().dayOfWeek());
        assertEquals("ACTIVE", workouts.getPlan(USER, fixture.planId()).status());
        workouts.activatePlan(USER, savedId);
        assertEquals("PAUSED", workouts.getPlan(USER, fixture.planId()).status());
        assertEquals("ACTIVE", workouts.getPlan(USER, savedId).status());
    }

    @Test void workoutRevisionConfirmationRejectsNewSourceVersionWithoutCreatingResource() {
        var fixture = workoutAdjustmentFixture();
        var original = workouts.getPlan(USER, fixture.planId());
        int from = original.days().getFirst().dayOfWeek();
        when(gateway.generateStructured(any(), eq(WorkoutRevisionResolver.Patch.class))).thenReturn(
                new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, from, from == 7 ? 1 : from + 1, List.of()));
        String run = executeRevision(fixture.planId(), original.version(), "移动训练日");
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, runs.getDetail(USER, run).status());
        jdbc.update("UPDATE workout_plan SET version=version+1 WHERE id=?", fixture.planId());
        var error = assertThrows(BusinessException.class, () -> decideWorkoutAdjustment(run, "revision-stale"));
        assertEquals("AGENT_CONFIRMATION_CONDITIONS_CHANGED", error.getCode());
        assertNoJointResources(run);
    }

    @Test void workoutRevisionCannotReadAnotherMembersPlan() {
        var fixture = workoutAdjustmentFixture();
        jdbc.update("UPDATE workout_plan SET user_id=? WHERE id=?", OTHER, fixture.planId());
        String run = executeRevision(fixture.planId(), 1, "移动训练日");
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, run).status());
        assertEquals("PLAN_NOT_FOUND", runs.getDetail(USER, run).errorCode());
        assertNoJointResources(run);
        verifyNoInteractions(gateway);
    }

    private String executeRevision(long planId, int version, String content) {
        return executeRevision(planId, version, content, true);
    }
    private String executeRevision(long planId, int version, String content, boolean includeRef) {
        var context = new SendMessageRequest.MessageContext(DATE.toString(), ZONE.getId(), null,
                includeRef ? new SendMessageRequest.WorkoutRevisionRef(planId, version) : null);
        var started = transactions.start(USER, conversation, new SendMessageRequest(content, UUID.randomUUID().toString(), context));
        String runId = started.run().getId();
        revisionEventNames.clear(); revisionEventPayloads.clear();
        worker.execute(USER, runId, (name, data) -> { revisionEventNames.add(name); revisionEventPayloads.add(data); }, () -> {});
        return runId;
    }

    @ParameterizedTest @ValueSource(strings={"CONTEXT_NOT_READY", "EXERCISES_REJECTED"})
    void revisionRecheckExplainsFailureInStreamAndSavedRun(String status) {
        var fixture = workoutAdjustmentFixture();
        var original = workouts.getPlan(USER, fixture.planId());
        int from = original.days().getFirst().dayOfWeek();
        when(gateway.generateStructured(any(), eq(WorkoutRevisionResolver.Patch.class))).thenReturn(
                new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, from,
                        from == 7 ? 1 : from + 1, List.of()));
        String reason = status.equals("CONTEXT_NOT_READY")
                ? "请先配置可用器械及数量，或明确本次只做徒手训练。" : "可用器械数量不足：哑铃，需要 2，可用 1";
        var rejected = new WorkoutExerciseRecheckResult(WorkoutExerciseRecheckResult.Status.valueOf(status),
                List.of(fixture.exerciseId()), List.of(),
                List.of(new WorkoutCandidateSelection.ExcludedExercise(fixture.exerciseId(),
                        status.equals("CONTEXT_NOT_READY") ? "CONTEXT_NEEDS_CLARIFICATION" : "EQUIPMENT_NOT_USABLE", reason)),
                reason);
        WorkoutExerciseCandidateLoader candidateMock = AopTestUtils.getUltimateTargetObject(workoutCandidates);
        when(candidateMock.recheckByIds(any(), any(), eq(List.of(fixture.exerciseId())))).thenReturn(rejected);
        String run = executeRevision(fixture.planId(), original.version(), "把训练日移到下一天");
        var detail = runs.getDetail(USER, run);
        assertEquals(AgentRunStatus.FAILED, detail.status());
        assertEquals("WORKOUT_REVISION_UNAVAILABLE", detail.errorCode());
        assertTrue(detail.errorMessage().contains(reason));
        var failure = revisionEventPayloads.stream().filter(AgentRunEventSink.Failure.class::isInstance)
                .map(AgentRunEventSink.Failure.class::cast).findFirst().orElseThrow();
        assertEquals(detail.errorMessage(), failure.message());
        assertFalse(revisionEventNames.contains("plan_preview"));
        assertEquals(0, count("SELECT COUNT(*) FROM workout_plan WHERE confirmed_run_id=?", run));
    }

    @Test void revisionClarificationRollbackNeverPublishesTextOrState() {
        var fixture = workoutAdjustmentFixture();
        var original = workouts.getPlan(USER, fixture.planId());
        when(gateway.generateStructured(any(), eq(WorkoutRevisionResolver.Patch.class))).thenReturn(
                new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY,
                        original.days().getFirst().dayOfWeek(), null, List.of()));
        jdbc.execute("CREATE TRIGGER meal_preview_fail_complete BEFORE UPDATE ON agent_run FOR EACH ROW BEGIN IF NEW.status='COMPLETED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='revision completion failure'; END IF; END");
        String run = executeRevision(fixture.planId(), original.version(), "原训练日没空");
        assertEquals(AgentRunStatus.FAILED, runs.getDetail(USER, run).status());
        assertFalse(revisionEventNames.contains("token"));
        assertFalse(revisionEventNames.contains("done"));
        assertTrue(revisionEventNames.contains("error"));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'", run));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_workout_task_snapshot WHERE source_run_id=?", run));
    }

    @Test void dismissedRevisionDoesNotResumeOrMergeOldWeekdayAndCanStartAgain() {
        var fixture = workoutAdjustmentFixture();
        var original = workouts.getPlan(USER, fixture.planId());
        int from = original.days().getFirst().dayOfWeek();
        when(gateway.generateStructured(any(), eq(WorkoutRevisionResolver.Patch.class))).thenReturn(
                new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, from, null, List.of()));
        executeRevision(fixture.planId(), original.version(), "原训练日没空");
        var error = assertThrows(BusinessException.class, () -> conversations.dismissWorkoutRevision(OTHER, conversation));
        assertEquals("RESOURCE_NOT_FOUND", error.getCode());
        assertNotNull(conversations.getOwnedConversation(USER, conversation).workoutRevision());
        conversations.dismissWorkoutRevision(USER, conversation);
        conversations.dismissWorkoutRevision(USER, conversation); // 幂等退出
        assertNull(conversations.getOwnedConversation(USER, conversation).workoutRevision());

        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenAnswer(call -> {
            AgentPrompt prompt = call.getArgument(0);
            assertFalse(prompt.systemPrompt().contains("WORKOUT_PLAN_REVISION"));
            assertFalse(prompt.systemPrompt().contains("revisionTask"));
            return new AgentIntentDecision(AgentIntent.FITNESS_QA, false, null, QaContextRequirement.NONE);
        });
        when(gateway.stream(any())).thenReturn(Flux.just(new AgentModelChunk("普通回答")));
        String ordinary = executeRevision(fixture.planId(), original.version(), "训练前吃什么", false);
        assertEquals(AgentRunStatus.COMPLETED, runs.getDetail(USER, ordinary).status());
        verify(gateway).generateStructured(any(), eq(AgentIntentDecision.class));
        assertNull(conversations.getOwnedConversation(USER, conversation).workoutRevision());

        when(gateway.generateStructured(any(), eq(WorkoutRevisionResolver.Patch.class))).thenReturn(
                new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY, null, from == 7 ? 1 : from + 1, List.of()));
        executeRevision(fixture.planId(), original.version(), "新修订：移到下一天");
        var token = revisionEventPayloads.stream().filter(AgentRunEventSink.Token.class::isInstance)
                .map(AgentRunEventSink.Token.class::cast).findFirst().orElseThrow();
        assertEquals("你希望移动原计划中星期几的训练？", token.content());
        assertNotNull(conversations.getOwnedConversation(USER, conversation).workoutRevision());
    }

    @Test void revisionContextIsHiddenForArchivedAndOtherMembersAndExitRejectsRunningRun() {
        var fixture = workoutAdjustmentFixture();
        var original = workouts.getPlan(USER, fixture.planId());
        when(gateway.generateStructured(any(), eq(WorkoutRevisionResolver.Patch.class))).thenReturn(
                new WorkoutRevisionResolver.Patch(WorkoutRevisionResolver.Action.MOVE_DAY,
                        original.days().getFirst().dayOfWeek(), null, List.of()));
        executeRevision(fixture.planId(), original.version(), "原训练日没空");
        assertThrows(BusinessException.class, () -> conversations.getOwnedConversation(OTHER, conversation));
        conversations.updateStatus(USER, conversation, AgentConversationStatus.ARCHIVED);
        assertNull(conversations.getOwnedConversation(USER, conversation).workoutRevision());
        conversations.updateStatus(USER, conversation, AgentConversationStatus.ACTIVE);
        assertNotNull(conversations.getOwnedConversation(USER, conversation).workoutRevision());
        transactions.start(USER, conversation, new SendMessageRequest("周五", UUID.randomUUID().toString(),
                new SendMessageRequest.MessageContext(DATE.toString(), ZONE.getId())));
        var busy = assertThrows(BusinessException.class, () -> conversations.dismissWorkoutRevision(USER, conversation));
        assertEquals("AGENT_CONVERSATION_BUSY", busy.getCode());
    }

    @Test void workoutAdjustmentShowsDiffThenCreatesExactlyOneDraftWithoutTouchingOriginalPlan() {
        var fixture = workoutAdjustmentFixture();
        String runId = prepareWorkoutAdjustment(fixture);
        var detail = runs.getDetail(USER, runId);
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, detail.status());
        assertEquals(AgentDraftType.WORKOUT_PLAN, detail.draftType());
        var json = JsonMapper.builder().build().valueToTree(detail.draft()).get("adjustment");
        assertEquals(fixture.planId(), json.get("basePlanId").asLong());
        assertEquals(fixture.feedbackId(), json.get("feedbackId").asLong());
        var change = json.get("changes").get(0);
        assertEquals(4, change.get("beforeSets").asInt());
        assertEquals(3, change.get("afterSets").asInt());
        assertEquals(4, change.get("completedSets").asInt());
        assertEquals(60, change.get("afterRestSeconds").asInt());
        assertAdjustmentHistory(change.get("history"), fixture, List.of(3, 3, 4));
        assertNoJointResources(runId);

        var confirmed = decideWorkoutAdjustment(runId, "adjustment-accept");
        assertEquals(AgentRunStatus.CONFIRMED, confirmed.data().status());
        assertEquals(confirmed, decideWorkoutAdjustment(runId, "adjustment-accept"));
        assertEquals(1, count("SELECT COUNT(*) FROM workout_plan WHERE confirmed_run_id=? AND status='DRAFT'", runId));
        var saved = workouts.getPlan(USER, confirmed.data().createdResources().getFirst().id());
        assertEquals(3, saved.days().getFirst().exercises().getFirst().sets());
        var original = workouts.getPlan(USER, fixture.planId());
        assertEquals("ACTIVE", original.status());
        assertEquals(4, original.days().getFirst().exercises().getFirst().sets());
        verifyNoInteractions(gateway);
    }

    @ParameterizedTest
    @ValueSource(strings = {"plan-version", "new-feedback"})
    void workoutAdjustmentConfirmationRejectsChangedSourceWithoutSaving(String change) {
        var fixture = workoutAdjustmentFixture();
        String runId = prepareWorkoutAdjustment(fixture);
        switch (change) {
            case "plan-version" -> jdbc.update("UPDATE workout_plan SET version=version+1 WHERE id=?", fixture.planId());
            case "new-feedback" -> workouts.addFeedback(USER, fixture.sessionId(),
                    new WorkoutFeedbackRequest(5, null, 0, "已更新反馈", false));
            default -> throw new IllegalArgumentException(change);
        }

        var error = assertThrows(BusinessException.class, () -> decideWorkoutAdjustment(runId, "adjustment-stale"));
        assertEquals("AGENT_CONFIRMATION_CONDITIONS_CHANGED", error.getCode());
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, runs.getDetail(USER, runId).status());
        assertNoJointResources(runId);
        verifyNoInteractions(gateway);
    }

    @Test void workoutAdjustmentHistoryExcludesOtherOwnersDaysPlansStatusesAndNewerSessions() {
        var fixture = workoutAdjustmentFixture();
        long otherPlan = addActiveTrainingPlan(USER);
        long otherPlanDay = jdbc.queryForObject("SELECT id FROM workout_plan_day WHERE plan_id=?", Long.class, otherPlan);
        jdbc.update("INSERT INTO workout_plan_day(plan_id,day_no,day_of_week,title,estimated_minutes) VALUES (?,2,3,'其他训练日',35)",
                fixture.planId());
        long otherDay = jdbc.queryForObject("SELECT id FROM workout_plan_day WHERE plan_id=? AND day_no=2", Long.class, fixture.planId());
        var anchor = OffsetDateTime.ofInstant(SUBMITTED, ZONE);
        recordAdjustmentSession(fixture.planId(), fixture.dayId(), fixture.exerciseId(), anchor.plusHours(1),
                "COMPLETED", 4);
        recordAdjustmentSession(fixture.planId(), fixture.dayId(), fixture.exerciseId(), anchor,
                "COMPLETED", 4); // 同一时间、更大的 ID 仍属于截止点之后。
        recordAdjustmentSession(fixture.planId(), otherDay, fixture.exerciseId(), anchor.minusDays(2),
                "COMPLETED", 4);
        recordAdjustmentSession(otherPlan, otherPlanDay, fixture.exerciseId(), anchor.minusDays(2),
                "COMPLETED", 4);
        recordAdjustmentSession(fixture.planId(), fixture.dayId(), fixture.exerciseId(), anchor.minusDays(3),
                "IN_PROGRESS", 4);
        // 直接构造归属不一致的数据，验证查询本身也有用户过滤条件。
        jdbc.update("""
                INSERT INTO workout_session(user_id,plan_id,plan_day_id,status,started_at)
                VALUES (?,?,?,'COMPLETED',?)
                """, OTHER, fixture.planId(), fixture.dayId(),
                anchor.minusDays(2).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime());

        var detail = runs.getDetail(USER, prepareWorkoutAdjustment(fixture));
        var change = JsonMapper.builder().build().valueToTree(detail.draft()).get("adjustment").get("changes").get(0);
        assertAdjustmentHistory(change.get("history"), fixture, List.of(3, 3, 4));
        verifyNoInteractions(gateway);
    }

    @Test void workoutAdjustmentCountsExplicitlyIncompleteSetsAsZero() {
        var fixture = workoutAdjustmentFixture(0, 3, 4);
        var detail = runs.getDetail(USER, prepareWorkoutAdjustment(fixture));
        var change = JsonMapper.builder().build().valueToTree(detail.draft()).get("adjustment").get("changes").get(0);
        assertAdjustmentHistory(change.get("history"), fixture, List.of(0, 3, 4));
        verifyNoInteractions(gateway);
    }

    @ParameterizedTest @ValueSource(strings = {"one-below", "two-sessions", "exercise-missing"})
    void workoutAdjustmentWithoutEnoughEvidenceDoesNotPublishDraft(String scenario) {
        var fixture = switch (scenario) {
            case "one-below" -> workoutAdjustmentFixture(4, 4, 3);
            case "two-sessions" -> workoutAdjustmentFixture(3, 3);
            case "exercise-missing" -> workoutAdjustmentFixture();
            default -> throw new IllegalArgumentException(scenario);
        };
        if (scenario.equals("exercise-missing")) {
            jdbc.update("DELETE FROM workout_set_record WHERE session_id=? AND exercise_id=?",
                    fixture.sessionIds().getFirst(), fixture.exerciseId());
        }

        String expectedCode = scenario.equals("one-below")
                ? "WORKOUT_ADJUSTMENT_NO_CHANGE" : "WORKOUT_ADJUSTMENT_INSUFFICIENT_HISTORY";
        String runId = startWorkoutAdjustment(fixture);
        var events = new ArrayList<String>();
        var errors = new ArrayList<String>();
        worker.execute(USER, runId, (name, data) -> {
            events.add(name);
            if (data instanceof AgentRunEventSink.Failure failure) errors.add(failure.code());
        }, () -> {});

        assertFalse(events.contains("plan_preview"));
        assertEquals(List.of(expectedCode), errors);
        var detail = runs.getDetail(USER, runId);
        assertEquals(AgentRunStatus.FAILED, detail.status());
        assertEquals(expectedCode, detail.errorCode());
        assertNull(detail.draftType());
        assertNoJointResources(runId);
        verifyNoInteractions(gateway);
    }

    @Test void workoutAdjustmentConfirmsLegacyDraftWithoutHistory() {
        var fixture = workoutAdjustmentFixture();
        String runId = prepareWorkoutAdjustment(fixture);
        assertEquals(1, jdbc.update("""
                UPDATE agent_run
                SET draft_json=JSON_REMOVE(draft_json, '$.adjustment.changes[0].history')
                WHERE id=?
                """, runId));
        var detail = runs.getDetail(USER, runId);
        var change = JsonMapper.builder().build().valueToTree(detail.draft()).get("adjustment").get("changes").get(0);
        assertFalse(change.has("history"));
        assertEquals(AgentRunStatus.CONFIRMED, decideWorkoutAdjustment(runId, "adjustment-legacy").data().status());
        assertEquals(1, count("SELECT COUNT(*) FROM workout_plan WHERE confirmed_run_id=? AND status='DRAFT'", runId));
        verifyNoInteractions(gateway);
    }

    private static void assertAdjustmentHistory(tools.jackson.databind.JsonNode history,
            AdjustmentFixture fixture, List<Integer> completedCounts) {
        assertEquals(completedCounts.size(), history.size());
        for (int i = 0; i < completedCounts.size(); i++) {
            assertEquals(completedCounts.get(i), history.get(i).get("completedSets").asInt());
            assertEquals(fixture.sessionIds().get(i).longValue(), history.get(i).get("sessionId").asLong());
        }
    }

    private record AdjustmentFixture(long planId, long dayId, long exerciseId, long feedbackId, List<Long> sessionIds) {
        long sessionId() { return sessionIds.getLast(); }
    }

    private AdjustmentFixture workoutAdjustmentFixture() {
        return workoutAdjustmentFixture(3, 3, 4);
    }

    private AdjustmentFixture workoutAdjustmentFixture(int... completedCounts) {
        long planId = addActiveTrainingPlan(USER);
        jdbc.update("""
                UPDATE workout_plan SET goal='MUSCLE_GAIN', duration_weeks=3,
                    training_days_per_week=1, starts_on=? WHERE id=?
                """, DATE.minusWeeks(2), planId);
        long dayId = jdbc.queryForObject("SELECT id FROM workout_plan_day WHERE plan_id=?", Long.class, planId);
        String name = "训练调整测试动作_" + UUID.randomUUID();
        jdbc.update("INSERT INTO exercise(name,difficulty,default_rest_seconds,status) VALUES (?,'BEGINNER',60,'ACTIVE')", name);
        long exerciseId = jdbc.queryForObject("SELECT id FROM exercise WHERE name=?", Long.class, name);
        jdbc.update("""
                INSERT INTO workout_plan_exercise(plan_day_id,exercise_id,sort_order,sets,target_reps_min,target_reps_max,rest_seconds)
                VALUES (?,?,1,4,8,12,60)
                """, dayId, exerciseId);

        var anchor = OffsetDateTime.ofInstant(SUBMITTED, ZONE);
        var sessionIds = new ArrayList<Long>();
        for (int i = 0; i < completedCounts.length; i++) {
            var started = anchor.minusWeeks(completedCounts.length - 1L - i);
            sessionIds.add(recordAdjustmentSession(planId, dayId, exerciseId, started, "COMPLETED", completedCounts[i]));
        }
        var feedback = workouts.addFeedback(USER, sessionIds.getLast(),
                new WorkoutFeedbackRequest(7, null, 0, "希望参考最近三次训练", true));
        var candidate = new WorkoutExerciseCandidate(exerciseId, name, "BEGINNER", List.of(), 60, List.of(), List.of());
        WorkoutExerciseCandidateLoader candidateMock = AopTestUtils.getUltimateTargetObject(workoutCandidates);
        when(candidateMock.recheckByIds(any(), any(), eq(List.of(exerciseId)))).thenAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return new WorkoutExerciseRecheckResult(WorkoutExerciseRecheckResult.Status.ALL_ELIGIBLE,
                    List.of(exerciseId), List.of(candidate), List.of(), "动作通过");
        });
        when(health.load(eq(USER), eq(DATE), eq(ZONE.getId()))).thenReturn(WorkoutTaskTestFixtures.profile(USER, DATE));
        return new AdjustmentFixture(planId, dayId, exerciseId, feedback.feedback().getFirst().id(), List.copyOf(sessionIds));
    }

    private long recordAdjustmentSession(long planId, long dayId, long exerciseId, OffsetDateTime started,
            String status, int completed) {
        var sets = IntStream.rangeClosed(1, 4).mapToObj(index -> new WorkoutSessionCreateRequest.WorkoutSetRequest(
                exerciseId, index, BigDecimal.ZERO, 8, index <= completed, 60, null, null)).toList();
        return workouts.createSession(USER, new WorkoutSessionCreateRequest(
                planId, dayId, started, started.plusMinutes(20), status, 7, null, 0, null, sets)).id();
    }

    private String startWorkoutAdjustment(AdjustmentFixture fixture) {
        var ref = new SendMessageRequest.WorkoutAdjustmentRef(fixture.sessionId(), fixture.feedbackId());
        var context = new SendMessageRequest.MessageContext(DATE.toString(), ZONE.getId(), ref);
        var started = transactions.start(USER, conversation,
                new SendMessageRequest("根据这次训练反馈调整计划", UUID.randomUUID().toString(), context));
        String runId = started.run().getId();
        jdbc.update("UPDATE agent_run SET created_at=? WHERE id=?", LocalDateTime.ofInstant(SUBMITTED, ZoneOffset.UTC), runId);
        return runId;
    }

    private String prepareWorkoutAdjustment(AdjustmentFixture fixture) {
        String runId = startWorkoutAdjustment(fixture);
        var previews = new ArrayList<AgentRunEventSink.PlanPreview>();
        worker.execute(USER, runId, (name, data) -> {
            if (name.equals("plan_preview")) previews.add((AgentRunEventSink.PlanPreview) data);
        }, () -> {});
        assertEquals(1, previews.size(), () -> "调整 Run 错误：" + runs.getDetail(USER, runId).errorCode());
        assertEquals(AgentDraftType.WORKOUT_PLAN, previews.getFirst().draftType());
        assertTrue(previews.getFirst().requiresConfirmation());
        return runId;
    }

    private AgentConfirmationService.Outcome decideWorkoutAdjustment(String runId, String key) {
        return confirmation.decide(USER, runId, new ConfirmRunRequest(true, AgentDraftType.WORKOUT_PLAN, null),
                key, "trace-workout-adjustment");
    }

    private void jointModels(boolean clarifyFirst) {
        planModel(foodId, "g");
        var intent = new AgentIntentDecision(AgentIntent.WORKOUT_AND_MEAL_PLAN, false, null, null);
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class))).thenReturn(intent);
        when(health.load(eq(USER), any(), anyString())).thenReturn(WorkoutTaskTestFixtures.profile(USER, DATE));
        when(workoutResolver.resolveTask(anyString(), anyList(), any(), any())).thenAnswer(call -> {
            WorkoutTaskState.Context context = call.getArgument(3);
            var requirements = new WorkoutPlanRequirements("MUSCLE_GAIN", DATE, DATE.plusDays(6), 1, 3, 45,
                    List.of(1, 3, 5), WorkoutPlanRequirements.EquipmentScope.BODYWEIGHT_ONLY);
            var resolution = clarifyFirst && context.previous() == null
                    ? WorkoutRequirementResolution.clarify(List.of("trainingDaysPerWeek"), "每周练几天？", List.of())
                    : WorkoutRequirementResolution.ready(requirements, List.of());
            return WorkoutTaskTestFixtures.turn(context, resolution);
        });
        String exerciseName = "联合验收动作_" + UUID.randomUUID();
        jdbc.update("INSERT INTO exercise(name,difficulty,default_rest_seconds,status) VALUES (?,'BEGINNER',90,'ACTIVE')",
                exerciseName);
        long exerciseId = jdbc.queryForObject("SELECT id FROM exercise WHERE name=?", Long.class, exerciseName);
        var candidate = new WorkoutExerciseCandidate(exerciseId, "合成动作", "BEGINNER", List.of(), 90, List.of(), List.of());
        when(workoutCandidates.load(any(), any())).thenReturn(
                new WorkoutCandidateSelection(WorkoutCandidateSelection.Status.READY, List.of(candidate), List.of(), null));
        var exercise = new WorkoutPlanCreateRequest.WorkoutPlanExerciseRequest(exerciseId, 3, 8, 12, null, 90, null, null);
        var days = List.of(1, 3, 5).stream().map(day ->
                new WorkoutPlanCreateRequest.WorkoutPlanDayRequest(day, "验收训练日", 30, null, List.of(exercise))).toList();
        var plan = new WorkoutPlanCreateRequest("联合验收训练草稿", "MUSCLE_GAIN", DATE, DATE.plusDays(6), 1, 3, days);
        when(workoutGenerator.generate(anyString(), anyList(), any(), any(), anyList()))
                .thenReturn(new WorkoutPlanDraft(plan, List.of(), List.of()));
    }

    private void assertNoJointResources(String runId) {
        assertEquals(0, count("SELECT COUNT(*) FROM workout_plan WHERE confirmed_run_id=?", runId));
        assertEquals(0, count("SELECT COUNT(*) FROM meal_plan WHERE confirmed_run_id=?", runId));
    }

    private AgentConfirmationService.Outcome decideJoint(String runId, boolean accepted, String key) {
        return confirmation.decide(USER, runId, new ConfirmRunRequest(accepted, AgentDraftType.WORKOUT_AND_MEAL_PLAN, null),
                key, "trace-joint");
    }

    private void addAllergy() {
        jdbc.update("INSERT IGNORE INTO allergen(code,name) VALUES ('PLAN_TEST_ALLERGEN','验收过敏原')");
        Long allergen = jdbc.queryForObject("SELECT id FROM allergen WHERE code='PLAN_TEST_ALLERGEN'", Long.class);
        jdbc.update("INSERT INTO food_allergen(food_id,allergen_id) VALUES (?,?)", foodId, allergen);
        jdbc.update("INSERT INTO food_allergy(user_id,allergen_id) VALUES (?,?)", USER, allergen);
    }

    private void planModel(long selectedFood, String unit) {
        when(gateway.generateStructured(any(), eq(AgentIntentDecision.class)))
                .thenReturn(new AgentIntentDecision(AgentIntent.MEAL_PLAN, false, null, null));
        when(gateway.generateStructured(any(), eq(AgentMealPlanDraftService.ProposedPlan.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            AgentPrompt prompt = call.getArgument(0);
            assertNull(prompt.context());
            assertTrue(prompt.history().isEmpty());
            return new AgentMealPlanDraftService.ProposedPlan(Stream.of("DINNER", "LUNCH", "BREAKFAST")
                    .map(type -> new AgentMealPlanDraftService.ProposedMeal(type,
                            List.of(new AgentMealPlanDraftService.ProposedItem(selectedFood, new BigDecimal("100"), unit))))
                    .toList());
        });
    }

    private SendMessageRequest planRequest(String text) {
        return new SendMessageRequest(text, UUID.randomUUID().toString(),
                new SendMessageRequest.MessageContext(DATE.toString(), ZONE.getId()));
    }

    private AgentConfirmationService.Outcome decidePlan(String runId, boolean accepted, String key) {
        return confirmation.decide(USER, runId, new ConfirmRunRequest(accepted, AgentDraftType.MEAL_PLAN, null), key, "trace-plan");
    }

    @Test void confirmSavesMealOnceAcrossSameAndDifferentKeys() {
        var run = orchestrator.execute(USER, conversation, request()).runId();
        var first = decide(run, true, "meal-first");
        assertEquals(HttpStatus.OK, first.httpStatus());
        assertEquals(AgentRunStatus.CONFIRMED, first.data().status());
        var resource = first.data().createdResources().getFirst();
        assertEquals(AgentDraftType.MEAL_RECORD, resource.type());
        assertEquals(first, decide(run, true, "meal-first"));
        assertEquals(first, decide(run, true, "meal-retry"));
        assertEquals(1, count("SELECT COUNT(*) FROM meal_record WHERE confirmed_run_id=? AND confirmed_by_user=1 AND input_source='AGENT'", run));
        assertEquals(1, count("SELECT COUNT(*) FROM meal_record_item WHERE meal_record_id=? AND confirmed_by_user=1", resource.id()));
        assertEquals("AGENT_CONFIRMATION_CONFLICT", assertThrows(BusinessException.class,
                () -> decide(run, false, "meal-opposite")).getCode());
        verify(gateway).generateStructured(any(), eq(MealRecordExtraction.class));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void rejectsOrExpiresWithoutNutritionWrites(boolean expire) {
        var before = businessSnapshot();
        var run = orchestrator.execute(USER, conversation, request()).runId();
        if (expire) jdbc.update("UPDATE agent_run SET draft_expires_at=UTC_TIMESTAMP(3) WHERE id=?", run);
        var result = decide(run, false, "meal-no-write");
        assertEquals(expire ? "AGENT_DRAFT_EXPIRED" : "OK", result.code());
        assertEquals(expire ? AgentConfirmationStatus.EXPIRED : AgentConfirmationStatus.REJECTED,
                runs.getDetail(USER, run).confirmationStatus());
        assertEquals(result, decide(run, false, "meal-no-write"));
        assertEquals(before, businessSnapshot());
    }

    @Test void changedNutritionRequiresFreshPreview() {
        var before = businessSnapshot();
        var run = orchestrator.execute(USER, conversation, request()).runId();
        jdbc.update("UPDATE food_nutrition SET calories=190 WHERE food_id=?", foodId);
        assertEquals("AGENT_CONFIRMATION_CONDITIONS_CHANGED", assertThrows(BusinessException.class,
                () -> decide(run, true, "changed-nutrition")).getCode());
        assertEquals(AgentConfirmationStatus.PENDING, runs.getDetail(USER, run).confirmationStatus());
        assertEquals(before, businessSnapshot());
    }

    @Test void failureAfterMealInsertRollsBackConfirmationAndPersistedNutrition() {
        var before = businessSnapshot();
        var run = orchestrator.execute(USER, conversation, request()).runId();
        jdbc.execute("CREATE TRIGGER meal_preview_fail_complete BEFORE UPDATE ON agent_run FOR EACH ROW BEGIN IF NEW.status='CONFIRMED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance confirmation failure'; END IF; END");
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> decide(run, true, "meal-failed-commit"));
        assertEquals(AgentConfirmationStatus.PENDING, runs.getDetail(USER, run).confirmationStatus());
        assertEquals(0, count("SELECT COUNT(*) FROM idempotency_record WHERE user_id=? AND idempotency_key=?", USER, "meal-failed-commit"));
        assertEquals(before, businessSnapshot());
    }

    @Test void concurrentDifferentRunsAndManualMealAllCountInOneDailySummary() throws Exception {
        var first = orchestrator.execute(USER, conversation, request()).runId();
        var second = orchestrator.execute(USER, conversation, request()).runId();
        var zoneTime = OffsetDateTime.parse("2026-11-23T08:00+08:00");
        int before = count("SELECT COUNT(*) FROM meal_record WHERE user_id=? AND DATE(eaten_at)=?", USER, zoneTime.toLocalDate());
        try (var pool = Executors.newFixedThreadPool(3)) {
            var barrier = new CyclicBarrier(3);
            var outcomes = pool.invokeAll(List.of(
                    () -> { barrier.await(10, TimeUnit.SECONDS); return decide(first, true, "concurrent-a"); },
                    () -> { barrier.await(10, TimeUnit.SECONDS); return decide(second, true, "concurrent-b"); },
                    () -> { barrier.await(10, TimeUnit.SECONDS); return nutrition.createMealRecord(USER,
                            new MealRecordCreateRequest(zoneTime, "BREAKFAST", List.of(new MealRecordCreateRequest.Item(
                                    foodId, new BigDecimal("100"), "g", true)), "MANUAL", null)); }), 30, TimeUnit.SECONDS);
            for (var future : outcomes) assertNotNull(future.get());
        }
        assertEquals(before + 3, count("SELECT meal_count FROM daily_nutrition_summary WHERE user_id=? AND summary_date=?", USER, zoneTime.toLocalDate()));
        assertEquals(jdbc.queryForObject("SELECT SUM(total_calories) FROM meal_record WHERE user_id=? AND DATE(eaten_at)=?", BigDecimal.class, USER, zoneTime.toLocalDate()),
                jdbc.queryForObject("SELECT consumed_calories FROM daily_nutrition_summary WHERE user_id=? AND summary_date=?", BigDecimal.class, USER, zoneTime.toLocalDate()));
    }

    private AgentConfirmationService.Outcome decide(String run, boolean accepted, String key) {
        return confirmation.decide(USER, run, new ConfirmRunRequest(accepted, AgentDraftType.MEAL_RECORD, null), key, "tr_meal_test");
    }

    private void assertCompletedPreview(AgentRunExecutionResponse result) {
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION, result.status());
        assertTrue(result.content().contains("饮食草稿"));
        var detail = runs.getDetail(USER, result.runId());
        assertEquals(AgentIntent.MEAL_RECORD, detail.intent());
        assertEquals(AgentDraftType.MEAL_RECORD, detail.draftType());
        assertEquals(AgentConfirmationStatus.PENDING, detail.confirmationStatus());
        assertNotNull(detail.draftExpiresAt());
        var meal = (Map<?, ?>) detail.draft().get("mealRecord");
        assertEquals("BREAKFAST", meal.get("mealType"));
        assertEquals(143.0, ((Number) ((Map<?, ?>) meal.get("totalNutrition")).get("calories")).doubleValue());
        assertEquals("SUCCEEDED", jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?", String.class, result.runId()));
        assertEquals(1, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='SAVE_MEAL_RECORD_DRAFT' AND status='SUCCESS'", result.runId()));
        assertEquals(0, count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node IN ('LOAD_HEALTH_CONTEXT','SAVE_WORKOUT_TASK_STATE')", result.runId()));
    }
    private String preview() { return previews.prepareReply(foodName, DATE, ZONE, SUBMITTED); }
    private MealRecordExtraction parsed(String date, String time, String amount, String unit) {
        return new MealRecordExtraction("BREAKFAST", date, time, List.of(new MealRecordExtraction.Item(foodName,
                amount == null ? null : new BigDecimal(amount), unit)));
    }
    private MealRecordCreateRequest mealRequest(String amount, String unit) {
        return new MealRecordCreateRequest(OffsetDateTime.parse("2026-11-23T00:30+08:00"), "BREAKFAST",
                List.of(new MealRecordCreateRequest.Item(foodId, new BigDecimal(amount), unit, false)), "MANUAL", null);
    }
    private SendMessageRequest request() { return new SendMessageRequest("今天08:00早餐" + foodName + "100克", UUID.randomUUID().toString(),
            new SendMessageRequest.MessageContext("2026-11-23", "Asia/Shanghai")); }
    private String onlyRun() { return jdbc.queryForObject("SELECT id FROM agent_run WHERE conversation_id=?", String.class, conversation); }
    private int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }
    private Map<String, List<Map<String, Object>>> businessSnapshot() {
        var rows = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : PROTECTED) rows.put(table, jdbc.queryForList("SELECT * FROM " + table + " ORDER BY 1"));
        return rows;
    }
    private long insertFood(String name, String status) {
        jdbc.update("INSERT INTO food(name,status,source) VALUES (?,?,'ACCEPTANCE')", name, status);
        return jdbc.queryForObject("SELECT MAX(id) FROM food WHERE name=? AND status=?", Long.class, name, status);
    }
    private void addNutrition(long id, String amount, String unit, String calories, String protein, String carb, String fat, String fiber) {
        jdbc.update("INSERT INTO food_nutrition(food_id,serving_amount,serving_unit,calories,protein_g,carbohydrate_g,fat_g,fiber_g,source_version) VALUES (?,?,?,?,?,?,?,?,?)",
                id, amount, unit, calories, protein, carb, fat, fiber, UUID.randomUUID().toString());
    }

    @Intercepts(@Signature(type = Executor.class, method = "query", args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    static class SqlAudit implements Interceptor {
        final List<Read> reads = new CopyOnWriteArrayList<>();
        @Override public Object intercept(Invocation call) throws Throwable {
            MappedStatement statement = (MappedStatement) call.getArgs()[0];
            if (statement.getId().contains("nutrition.internal.mapper")) reads.add(new Read(
                    TransactionSynchronizationManager.isActualTransactionActive(), TransactionSynchronizationManager.isCurrentTransactionReadOnly()));
            return call.proceed();
        }
        record Read(boolean active, boolean readOnly) {}
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = {AgentMessageMapper.class, FoodMapper.class, WorkoutPlanMapper.class, AllergenMapper.class, ExerciseMapper.class})
    @Import({AgentConversationService.class, AgentMessageService.class, AgentRunService.class, AgentRunTransactionService.class,
            AgentMessageRequestFingerprint.class, AgentRunOrchestrator.class, ExercisePreferencePreviewService.class, KnowledgeRetriever.class, AgentConversationHistoryLoader.class,
            AgentHistoryWindowPolicy.class, AgentIntentClassifier.class, AgentIntentPromptBuilder.class, AgentPromptBuilder.class,
            AgentTaskSnapshotCodec.class, AgentTaskService.class, AgentExecutionGuard.class, AgentTaskRunner.class,
            AgentToolCallService.class, WorkoutTaskStateStore.class, MealRecordPreviewService.class, FoodCatalogService.class, NutritionService.class,
            AgentTaskWorker.class, AgentConfirmationService.class, AgentConfirmationIdempotencyService.class,
            ConfirmationRequestFingerprint.class, MealPlanService.class, AgentMealPlanDraftService.class, WorkoutService.class, WorkoutAdjustmentService.class, WorkoutPlanRevisionService.class, WorkoutRevisionResolver.class, com.jaxon.smart_gym.profile.internal.service.AvoidedExerciseService.class})
    static class Config {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean SqlAudit sqlAudit() { return new SqlAudit(); }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway, SqlAudit audit) throws Exception {
            var jdbc = new JdbcTemplate(source);
            jdbc.update("INSERT INTO sys_user(id,account,password_hash,display_name) VALUES (?,'meal_test','unused','合成验收用户'),(?,'meal_other','unused','其他合成用户')", USER, OTHER);
            var configuration = new MybatisConfiguration(); configuration.setMapUnderscoreToCamelCase(true); configuration.addInterceptor(audit);
            var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(configuration);
            return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean com.jaxon.smart_gym.media.internal.MediaAssetService media() { return mock(com.jaxon.smart_gym.media.internal.MediaAssetService.class); }
        @Bean Clock agentTaskClock() { return Clock.systemUTC(); }
        @Bean(destroyMethod = "shutdownNow") ScheduledExecutorService agentLeaseTimer() { return Executors.newSingleThreadScheduledExecutor(); }
        @Bean AgentModelGateway gateway() { return mock(AgentModelGateway.class); }
        @Bean AgentQaModelGateway qaGateway(AgentModelGateway gateway) { return (prompt, requirement, context) -> gateway.stream(prompt); }
        @Bean HealthCoachContextLoader health() { return mock(HealthCoachContextLoader.class); }
        @Bean WorkoutPlanRequirementsResolver resolver() { return mock(WorkoutPlanRequirementsResolver.class); }
        @Bean WorkoutExerciseCandidateLoader candidates() { return mock(WorkoutExerciseCandidateLoader.class); }
        @Bean WorkoutPlanDraftGenerator drafts() { return mock(WorkoutPlanDraftGenerator.class); }
        @Bean WorkoutPlanDraftValidator validator() { return mock(WorkoutPlanDraftValidator.class); }
        @Bean RefreshTokenService tokens() { return mock(RefreshTokenService.class); }
        @Bean WorkoutConfirmationRevalidator revalidator() { return mock(WorkoutConfirmationRevalidator.class); }
    }
}
