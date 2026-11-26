package com.jaxon.smart_gym.agent.internal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.jaxon.smart_gym.agent.internal.service.WorkoutTaskTestFixtures.*;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;
import javax.sql.DataSource;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.RowBounds;
import org.apache.ibatis.session.ResultHandler;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.jaxon.smart_gym.agent.internal.context.*;
import com.jaxon.smart_gym.agent.internal.domain.*;
import com.jaxon.smart_gym.agent.internal.dto.*;
import com.jaxon.smart_gym.agent.internal.entity.AgentRun;
import com.jaxon.smart_gym.agent.internal.gateway.*;
import com.jaxon.smart_gym.agent.internal.mapper.AgentMessageMapper;
import com.jaxon.smart_gym.agent.internal.model.*;
import com.jaxon.smart_gym.agent.internal.model.WorkoutRequirementPatch.*;
import com.jaxon.smart_gym.agent.internal.prompt.*;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.identity.internal.service.RefreshTokenService;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest;
import com.jaxon.smart_gym.workout.internal.dto.request.WorkoutPlanCreateRequest.*;

import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

/** 真实事务、SQL、Flyway V26、任务租约；模型只使用本地替身。 */
@Testcontainers
@SpringJUnitConfig(WorkoutTaskStateIntegrationTests.Config.class)
@TestPropertySource(properties={"smartgym.agent.history.max-messages=2", "smartgym.agent.history.max-characters=1000",
        "smartgym.agent.history.candidate-limit=8"})
class WorkoutTaskStateIntegrationTests {
    private static final long OTHER=98902L;
    @Container static final MySQLContainer MYSQL=new MySQLContainer("mysql:8.4")
            .withDatabaseName("workout_state_acceptance").withCommand("--skip-log-bin");
    @Autowired AgentRunOrchestrator orchestrator;
    @Autowired AgentRunTransactionService transactions;
    @Autowired AgentTaskService tasks;
    @Autowired AgentRunService runs;
    @Autowired WorkoutTaskStateStore states;
    @Autowired AgentConversationHistoryLoader histories;
    @Autowired AgentModelGateway gateway;
    @Autowired HealthCoachContextLoader profiles;
    @Autowired WorkoutExerciseCandidateLoader candidates;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired SqlProbe probe;
    private String conversation;

    @BeforeEach void setUp() {
        for(String trigger:List.of("state_fail_insert","state_fail_transition","state_fail_step"))
            jdbc.execute("DROP TRIGGER IF EXISTS "+trigger);
        reset(gateway,profiles,candidates);
        conversation=newConversation(USER);
        probe.reads.clear();
        when(profiles.load(eq(USER),any(),anyString())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return profile(USER,call.getArgument(1));
        });
        when(candidates.load(any(),any())).thenReturn(new WorkoutCandidateSelection(
                WorkoutCandidateSelection.Status.READY,candidateList(),List.of(),null));
        when(gateway.generateStructured(any(),eq(AgentIntentDecision.class))).thenReturn(workoutDecision());
        extract(WorkoutTaskState.emptyPatch());
        when(gateway.generateStructured(any(),eq(WorkoutPlanDraft.class))).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),"模型调用不得持有事务");
            AgentPrompt prompt=call.getArgument(0);
            var data=json.readTree(prompt.userMessage());
            assertEquals(0,data.path("history").size());
            var req=json.treeToValue(data.path("requirements"),WorkoutPlanRequirements.class);
            return draft(req);
        });
        when(gateway.stream(any())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return Flux.just(new AgentModelChunk("本地知识问答"));
        });
    }

    @Test void v24MigrationEnforcesSnapshotIndexesAndValidityConstraints() {
        assertEquals("24", jdbc.queryForObject(
                "SELECT version FROM flyway_schema_history WHERE success=1 AND version='24'", String.class));
        var expectedIndexes=Map.of(
                "uk_agent_workout_state_run","source_run_id",
                "uk_agent_workout_state_message","published_message_id",
                "uk_agent_workout_state_version","conversation_id,state_version",
                "idx_agent_workout_state_visible","user_id,conversation_id,published_sequence_no");
        expectedIndexes.forEach((name,columns)->{
            assertEquals(columns,jdbc.queryForObject("""
                    SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',')
                    FROM information_schema.statistics
                    WHERE table_schema=DATABASE() AND table_name='agent_workout_task_snapshot' AND index_name=?
                    """,String.class,name));
            assertEquals(name.startsWith("uk_")?0:1,jdbc.queryForObject("""
                    SELECT MIN(non_unique) FROM information_schema.statistics
                    WHERE table_schema=DATABASE() AND table_name='agent_workout_task_snapshot' AND index_name=?
                    """,Integer.class,name));
        });
        var result=execute("制定计划");
        var saved=latest();
        assertThrows(DataAccessException.class,()->jdbc.update(
                "UPDATE agent_workout_task_snapshot SET state_version=0 WHERE source_run_id=?",result.runId()));
        assertThrows(DataAccessException.class,()->jdbc.update(
                "UPDATE agent_workout_task_snapshot SET published_sequence_no=source_request_sequence_no WHERE source_run_id=?",result.runId()));
        assertThrows(DataAccessException.class,()->jdbc.update(
                "UPDATE agent_workout_task_snapshot SET state_json='[]' WHERE source_run_id=?",result.runId()));
        assertEquals(1,version());
        assertEquals(saved,latest());
    }

    @Test void savesDraftStateMessageAuditAndTaskOutcomeInSameTransaction() {
        extract(patch(Map.of(Field.GOAL,"FAT_LOSS",Field.MAX_SESSION_MINUTES,30,
                Field.TRAINING_DAYS_PER_WEEK,3,Field.EQUIPMENT_SCOPE,EquipmentPreference.BODYWEIGHT_ONLY)));
        var result=execute("减脂，每周三天，徒手，最多30分钟");
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION,result.status());
        var state=latest();
        assertEquals(WorkoutTaskState.Phase.READY,state.phase());
        assertEquals(30,state.explicit().maxSessionMinutes());
        assertNull(state.explicit().durationWeeks(),"默认四周不得变成用户事实");
        assertEquals(1,snapshotCount());
        assertEquals("SUCCEEDED",taskState(result.runId()));
        assertEquals(result.assistantMessageId(),jdbc.queryForObject(
                "SELECT published_message_id FROM agent_workout_task_snapshot WHERE source_run_id=?",String.class,result.runId()));
        assertEquals(1,count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='SAVE_WORKOUT_TASK_STATE' AND status='SUCCESS'",result.runId()));
        assertEquals(0,count("SELECT COUNT(*) FROM workout_plan WHERE user_id=?",USER));
    }

    @Test void persistedFactsSurviveRealHistoryTruncationAndGenericQaInterlude() {
        extract(patch(Map.of(Field.GOAL,"FAT_LOSS",Field.MAX_SESSION_MINUTES,30,
                Field.EQUIPMENT_SCOPE,EquipmentPreference.BODYWEIGHT_ONLY),Field.TRAINING_DAYS_PER_WEEK));
        var initial=execute("减脂徒手最多30分钟，天数暂时不确定");
        assertEquals(AgentRunStatus.COMPLETED,initial.status());
        assertEquals(WorkoutTaskState.Phase.COLLECTING,latest().phase());
        var taskId=latest().taskId();
        clearInvocations(profiles);
        when(gateway.generateStructured(any(),eq(AgentIntentDecision.class))).thenReturn(
                new AgentIntentDecision(AgentIntent.FITNESS_QA,false,null,QaContextRequirement.NONE));
        execute("一个鸡蛋多少热量？");
        verifyNoInteractions(profiles);
        assertEquals(1,snapshotCount());
        when(gateway.generateStructured(any(),eq(AgentIntentDecision.class))).thenReturn(workoutDecision());
        extract(patch(Map.of(Field.TRAINING_DAYS_PER_WEEK,3)));
        var request=request("那就每周三天吧");
        var run=transactions.start(USER,conversation,request).run();
        var window=histories.loadWindow(USER,conversation,run.getId(),run.getRequestMessageId());
        assertEquals(2,window.messageCount());
        assertTrue(window.messages().getFirst().content().contains("鸡蛋"));
        assertTrue(window.messages().stream().noneMatch(m -> m.content().contains("减脂徒手")));
        var claim=tasks.tryClaim(run.getId());
        var result=orchestrator.executeStarted(new AgentTaskExecution(claim.run(),claim.lease(),request),AgentRunEventSink.NOOP);
        assertEquals(AgentRunStatus.WAITING_CONFIRMATION,result.status());
        assertEquals(taskId,latest().taskId());
        assertEquals("FAT_LOSS",latest().explicit().goal());
        assertEquals(30,latest().explicit().maxSessionMinutes());
        assertEquals(3,latest().explicit().trainingDaysPerWeek());
        assertEquals(EquipmentPreference.BODYWEIGHT_ONLY,latest().explicit().equipmentPreference());
        var captures=org.mockito.ArgumentCaptor.forClass(AgentPrompt.class);
        verify(gateway,atLeastOnce()).generateStructured(captures.capture(),eq(AgentIntentDecision.class));
        assertTrue(captures.getAllValues().getLast().systemPrompt().contains("FAT_LOSS"));
        assertEquals(2,snapshotCount());
    }

    @Test void resetKeepsVersionMonotonicAndCreatesNewTaskIdentity() {
        var old=manual("旧任务");
        complete(old,states.load(USER,conversation,old.run().getId(),old.run().getRequestMessageId()),fullPatch());
        String oldTask=latest().taskId();
        when(gateway.generateStructured(any(),eq(WorkoutTaskState.Extraction.class))).thenReturn(
                new WorkoutTaskState.Extraction(WorkoutTaskState.Action.RESTART,"之前条件不要了",patch(Map.of(Field.GOAL,"BODY_SHAPING"))));
        execute("重新开始，之前条件不要了，改为塑形");
        assertEquals(2,version());
        assertNotEquals(oldTask,latest().taskId());
        assertNull(latest().explicit().maxSessionMinutes());
        assertEquals("BODY_SHAPING",latest().explicit().goal());
    }

    @Test void replayDoesNotInvokeModelOrAdvanceSnapshotVersion() {
        var request=request("制定计划");
        var original=orchestrator.execute(USER,conversation,request);
        clearInvocations(gateway,profiles,candidates);
        var replay=orchestrator.execute(USER,conversation,request);
        assertEquals(original.runId(),replay.runId());
        assertEquals(original.assistantMessageId(),replay.assistantMessageId());
        assertEquals(1,version());
        assertEquals(1,snapshotCount());
        verifyNoInteractions(gateway,profiles,candidates);
    }

    @ParameterizedTest @ValueSource(strings={"MODEL_UNAVAILABLE","AGENT_OUTPUT_INVALID"})
    void generationFailureDoesNotPublishPreparedState(String code) {
        when(gateway.generateStructured(any(),eq(WorkoutPlanDraft.class))).thenThrow(new BusinessException(code,"合成模型失败",HttpStatus.BAD_GATEWAY));
        var failure=assertThrows(BusinessException.class,()->execute("制定计划"));
        assertEquals(code,failure.getCode());
        assertFailed(onlyRun(),"GENERATE_WORKOUT_DRAFT");
        assertEquals(0,snapshotCount());
    }

    @ParameterizedTest @ValueSource(strings={"snapshot","transition","step"})
    void draftCompletionFailureRollsBackSnapshotDraftMessageAndTaskSuccess(String failurePoint) {
        installFailure(failurePoint,"WAITING_CONFIRMATION");
        assertThrows(BusinessException.class,()->execute("制定计划"));
        assertFailed(onlyRun(),"SAVE_WORKOUT_DRAFT");
        assertEquals(0,snapshotCount());
    }

    @ParameterizedTest @ValueSource(strings={"snapshot","transition","step"})
    void clarificationCompletionFailureRollsBackAndDoesNotSendRolledBackText(String failurePoint) {
        extract(patch(Map.of(),Field.TRAINING_DAYS_PER_WEEK));
        installFailure(failurePoint,"COMPLETED");
        var request=request("每周三四天吧");
        var run=transactions.start(USER,conversation,request).run();
        var claim=tasks.tryClaim(run.getId());
        List<String> events=new ArrayList<>();
        assertThrows(BusinessException.class,()->orchestrator.executeStarted(
                new AgentTaskExecution(claim.run(),claim.lease(),request),(name,data)->events.add(name)));
        assertFalse(events.contains("token"));
        assertEquals(0,snapshotCount());
        assertFailed(run.getId(),"SAVE_ASSISTANT_MESSAGE");
    }

    @ParameterizedTest @ValueSource(strings={"generation","snapshot","transition","step"})
    void failedLaterTurnPreservesThePreviouslyCommittedTask(String failurePoint) {
        extract(fullPatch());
        execute("先保存完整训练条件");
        var committed = latest();
        extract(patch(Map.of(Field.MAX_SESSION_MINUTES,45)));
        if (failurePoint.equals("generation")) {
            when(gateway.generateStructured(any(),eq(WorkoutPlanDraft.class))).thenThrow(
                    new BusinessException("MODEL_UNAVAILABLE","合成模型失败",HttpStatus.BAD_GATEWAY));
        } else {
            installFailure(failurePoint,"WAITING_CONFIRMATION");
        }
        var current = manual("这次改成45分钟");
        assertThrows(BusinessException.class, () -> orchestrator.executeStarted(current,AgentRunEventSink.NOOP));
        assertFailed(current.run().getId(),failurePoint.equals("generation")?"GENERATE_WORKOUT_DRAFT":"SAVE_WORKOUT_DRAFT");
        assertEquals(1,snapshotCount());
        assertEquals(1,version());
        assertEquals(committed,latest(),"本轮失败不得改写或删除上一轮已提交的明确需求");
    }

    @ParameterizedTest @ValueSource(strings={"otherUser","otherConversation","otherRun","wrongMessage","wrongSequence"})
    void forgedPublishContextRollsBackAssistantAndSnapshot(String variant) {
        var current = manual("当前任务");
        var context = load(current);
        var forged = new WorkoutTaskState.Context(
                variant.equals("otherUser")?OTHER:USER,
                variant.equals("otherConversation")?newConversation(USER):conversation,
                variant.equals("otherRun")?"run_unrelated":current.run().getId(),
                variant.equals("wrongMessage")?"msg_unrelated":current.run().getRequestMessageId(),
                variant.equals("wrongSequence")?context.requestSequenceNo()+1:context.requestSequenceNo(),
                0,null);
        var error = assertThrows(BusinessException.class, () -> complete(current,forged,fullPatch()));
        assertTrue(Set.of("AGENT_WORKOUT_TASK_STATE_INVALID","RESOURCE_NOT_FOUND").contains(error.getCode()));
        assertEquals(0,snapshotCount());
        assertEquals(0,count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'",current.run().getId()));
        assertEquals("RUNNING",taskState(current.run().getId()));
    }

    @Test void unavailableCandidatesStillSaveResolvedExplicitRequirements() {
        when(candidates.load(any(),any())).thenReturn(new WorkoutCandidateSelection(
                WorkoutCandidateSelection.Status.NO_CANDIDATES,List.of(),List.of(),"没有符合条件的动作"));
        extract(patch(Map.of(Field.GOAL,"FAT_LOSS")));
        var result=execute("减脂计划");
        assertEquals(AgentRunStatus.COMPLETED,result.status());
        assertEquals(1,snapshotCount());
        assertEquals("FAT_LOSS",latest().explicit().goal());
        verify(gateway,never()).generateStructured(any(),eq(WorkoutPlanDraft.class));
    }

    @Test void readBoundaryUsesPublicationNotSourceRequestSequence() {
        var earlier=manual("较早提交但较晚完成");
        var current=manual("当前请求");
        var initial=states.load(USER,conversation,earlier.run().getId(),earlier.run().getRequestMessageId());
        complete(earlier,initial,fullPatch());
        var currentState=states.load(USER,conversation,current.run().getId(),current.run().getRequestMessageId());
        assertEquals(0,currentState.expectedVersion());
        assertNull(currentState.previous());
        assertEquals(1,snapshotCount());
    }

    @Test void choosesEarlierVisibleSnapshotWhenNewerPublicationIsBeyondAnchor() {
        var first=manual("已完成");
        complete(first,load(first),fullPatch());
        var second=manual("执行中");
        var current=manual("当前请求");
        complete(second,load(second),patch(Map.of(Field.GOAL,"BODY_SHAPING")));
        var visible=load(current);
        assertEquals(1,visible.expectedVersion());
        assertEquals("FAT_LOSS",visible.previous().explicit().goal());
        assertEquals(2,version());
    }

    @Test void realParallelCompletionsAllowOnlyOneVersionAndOneAssistant() throws Exception {
        var a=manual("并发A"); var b=manual("并发B");
        var aContext=load(a); var bContext=load(b);
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<Object> callA=()->{assertTrue(start.await(5,TimeUnit.SECONDS));return tryComplete(a,aContext);};
            Callable<Object> callB=()->{assertTrue(start.await(5,TimeUnit.SECONDS));return tryComplete(b,bContext);};
            var fa=pool.submit(callA); var fb=pool.submit(callB); start.countDown();
            var results=List.of(fa.get(15,TimeUnit.SECONDS),fb.get(15,TimeUnit.SECONDS));
            assertEquals(1,results.stream().filter(AgentRunExecutionResponse.class::isInstance).count());
            assertEquals(1,results.stream().filter(BusinessException.class::isInstance).count());
            var conflict=(BusinessException)results.stream().filter(BusinessException.class::isInstance).findFirst().orElseThrow();
            assertEquals("AGENT_WORKOUT_TASK_CONFLICT",conflict.getCode());
        }
        assertEquals(1,snapshotCount());
        assertEquals(1,count("SELECT COUNT(*) FROM agent_message WHERE conversation_id=? AND role='ASSISTANT'",conversation));
        assertEquals(1,version());
    }

    @Test void oldRunFailsCleanlyAfterLaterRunPublishes() {
        var old=manual("旧请求"); var newer=manual("后发请求");
        complete(newer,load(newer),fullPatch());
        var request=old.request();
        var error=assertThrows(BusinessException.class,()->orchestrator.executeStarted(
                new AgentTaskExecution(old.run(),old.lease(),request),AgentRunEventSink.NOOP));
        assertEquals("AGENT_WORKOUT_TASK_CONFLICT",error.getCode());
        assertEquals(1,snapshotCount());
        assertFailed(old.run().getId(),"SAVE_WORKOUT_DRAFT");
    }

    @Test void lockingHeadReadSeesConcurrentCommitDespiteRepeatableReadSnapshot() throws Exception {
        var first=manual("版本一"); complete(first,load(first),fullPatch());
        var old=manual("旧的版本一读者"); var newer=manual("新的版本一读者");
        var oldContext=load(old); var newerContext=load(newer);
        var snapshotTaken=new CountDownLatch(1); var published=new CountDownLatch(1);
        try(var pool=Executors.newSingleThreadExecutor()) {
            var future=pool.submit(()->{
                var tx=new TransactionTemplate(transactionManager);
                tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
                return assertThrows(BusinessException.class,()->tx.execute(status->{
                    assertEquals(1,snapshotCount()); // 先建立一致性读快照。
                    snapshotTaken.countDown();
                    try { assertTrue(published.await(8,TimeUnit.SECONDS)); }
                    catch(InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
                    return complete(old,oldContext,fullPatch());
                }));
            });
            assertTrue(snapshotTaken.await(5,TimeUnit.SECONDS));
            try { complete(newer,newerContext,fullPatch()); } finally { published.countDown(); }
            assertEquals("AGENT_WORKOUT_TASK_CONFLICT",future.get(15,TimeUnit.SECONDS).getCode());
        }
        assertEquals(2,version());
        assertEquals(0,count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'",old.run().getId()));
        assertTrue(probe.reads.stream().anyMatch(r->r.id().endsWith("selectHeadForUpdate")&&r.sql().contains("FOR UPDATE")&&!r.readOnly()));
    }

    @ParameterizedTest @ValueSource(strings={"otherUser","otherConversation","wrongRun","wrongMessage","wrongRole","archived","zeroSequence","wrongBinding"})
    void rejectsUnownedOrInvalidAnchor(String variant) {
        var current=manual("当前");
        Long user=USER; String conv=conversation, run=current.run().getId(), message=current.run().getRequestMessageId();
        switch(variant) {
            case "otherUser" -> user=OTHER;
            case "otherConversation" -> conv=newConversation(USER);
            case "wrongRun" -> run="run_missing";
            case "wrongMessage" -> message="msg_missing";
            case "wrongRole" -> jdbc.update("UPDATE agent_message SET role='ASSISTANT' WHERE id=?",message);
            case "archived" -> jdbc.update("UPDATE agent_conversation SET status='ARCHIVED' WHERE id=?",conv);
            case "zeroSequence" -> jdbc.update("UPDATE agent_message SET sequence_no=0 WHERE id=?",message);
            case "wrongBinding" -> jdbc.update("UPDATE agent_message SET run_id='run_unrelated' WHERE id=?",message);
        }
        Long u=user; String c=conv,r=run,m=message;
        var error=assertThrows(BusinessException.class,()->states.load(u,c,r,m));
        assertEquals("RESOURCE_NOT_FOUND",error.getCode());
        assertEquals(HttpStatus.NOT_FOUND,error.getStatus());
    }

    @Test void otherConversationAndUserCannotInheritPublishedFacts() {
        var old=manual("个人任务");complete(old,load(old),fullPatch());
        String original=conversation;
        conversation=newConversation(USER);
        assertNull(load(manual("同一用户其他会话")).previous());
        String otherConv=newConversation(OTHER);
        var request=request("其他用户");
        var otherRun=transactions.start(OTHER,otherConv,request).run();
        assertNull(states.load(OTHER,otherConv,otherRun.getId(),otherRun.getRequestMessageId()).previous());
        conversation=original;
        assertEquals(1,snapshotCount());
    }

    @Test void loadUsesOneShortReadOnlyTransactionWithoutRowLocksOrWrites() {
        var current=manual("查询边界"); probe.reads.clear();
        assertNull(load(current).previous());
        var reads=probe.reads.stream().filter(r->r.id().contains("AgentWorkoutTaskSnapshotMapper")).toList();
        assertEquals(2,reads.size());
        assertTrue(reads.stream().allMatch(r->r.transactional()&&r.readOnly()&&!r.sql().contains("FOR UPDATE")));
        assertTrue(reads.get(1).sql().contains("published_sequence_no <"));
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        assertEquals(0,snapshotCount());
        assertEquals(1,count("SELECT COUNT(*) FROM agent_message WHERE conversation_id=?",conversation));
    }

    @ParameterizedTest @ValueSource(strings={"schema","malformed","oversized"})
    void invalidSnapshotFailsBeforeClassificationOrHealthRead(String variant) {
        var first=manual("之前任务");complete(first,load(first),fullPatch());
        String stateJson=jdbc.queryForObject("SELECT state_json FROM agent_workout_task_snapshot WHERE conversation_id=?",String.class,conversation);
        Map<String,Object> data=json.readValue(stateJson,new tools.jackson.core.type.TypeReference<Map<String,Object>>(){});
        if(variant.equals("schema")) data.put("schemaVersion",2);
        else if(variant.equals("malformed")) data.clear();
        else data.put("padding","x".repeat(17000));
        jdbc.update("UPDATE agent_workout_task_snapshot SET state_json=? WHERE conversation_id=?",json.writeValueAsString(data),conversation);
        clearInvocations(gateway,profiles,candidates);
        var error=assertThrows(BusinessException.class,()->execute("继续"));
        assertEquals("AGENT_WORKOUT_TASK_STATE_INVALID",error.getCode());
        verifyNoInteractions(gateway,profiles,candidates);
        assertEquals(1,snapshotCount());
    }

    @Test void publishRequiresAnExistingTransaction() {
        assertThrows(IllegalTransactionStateException.class,()->states.publish(USER,"run", "token",null,null));
    }
    @Test void lostLeaseCannotPublishStateOrAssistant() {
        var current=manual("已失去租约");var context=load(current);
        jdbc.update("UPDATE agent_run_task SET lease_until=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE run_id=?",current.run().getId());
        assertThrows(AgentExecutionLostException.class,()->complete(current,context,fullPatch()));
        assertEquals(0,snapshotCount());
        assertEquals(0,count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'",current.run().getId()));
    }

    private void extract(WorkoutRequirementPatch patch) {
        when(gateway.generateStructured(any(),eq(WorkoutTaskState.Extraction.class))).thenAnswer(call->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return new WorkoutTaskState.Extraction(WorkoutTaskState.Action.CONTINUE,null,patch);
        });
    }
    private AgentIntentDecision workoutDecision() { return new AgentIntentDecision(AgentIntent.WORKOUT_PLAN,false,null,null); }
    private AgentRunExecutionResponse execute(String content) { return orchestrator.execute(USER,conversation,request(content)); }
    private SendMessageRequest request(String content) {
        return new SendMessageRequest(content,UUID.randomUUID().toString(),new SendMessageRequest.MessageContext(DATE.toString(),"Asia/Shanghai"));
    }
    private AgentTaskExecution manual(String content) {
        var request=request(content); var run=transactions.start(USER,conversation,request).run();
        var claim=tasks.tryClaim(run.getId());assertNotNull(claim);
        return new AgentTaskExecution(claim.run(),claim.lease(),request);
    }
    private WorkoutTaskState.Context load(AgentTaskExecution execution) {
        return states.load(USER,conversation,execution.run().getId(),execution.run().getRequestMessageId());
    }
    private AgentRunExecutionResponse complete(AgentTaskExecution execution,WorkoutTaskState.Context context,WorkoutRequirementPatch current) {
        var merged=WorkoutTaskStatePolicy.accumulate(context,WorkoutTaskState.Action.CONTINUE,current,DATE);
        var next=new WorkoutTaskState(1,merged.taskId(),WorkoutTaskState.Phase.READY,merged.explicit(),merged.sources(),List.of(),null);
        return transactions.complete(USER,execution.run().getId(),"已保存测试状态",execution.lease().token(),new WorkoutTaskState.Update(context,next));
    }
    private Object tryComplete(AgentTaskExecution execution,WorkoutTaskState.Context context) {
        try{return complete(execution,context,fullPatch());}catch(BusinessException error){return error;}
    }
    private int count(String sql,Object...args){return jdbc.queryForObject(sql,Integer.class,args);}
    private int snapshotCount(){return count("SELECT COUNT(*) FROM agent_workout_task_snapshot WHERE conversation_id=?",conversation);}
    private long version(){return jdbc.queryForObject("SELECT MAX(state_version) FROM agent_workout_task_snapshot WHERE conversation_id=?",Long.class,conversation);}
    private WorkoutTaskState latest(){return json.readValue(jdbc.queryForObject("SELECT state_json FROM agent_workout_task_snapshot WHERE conversation_id=? ORDER BY state_version DESC LIMIT 1",String.class,conversation),WorkoutTaskState.class);}
    private String taskState(String run){return jdbc.queryForObject("SELECT state FROM agent_run_task WHERE run_id=?",String.class,run);}
    private String onlyRun(){return jdbc.queryForObject("SELECT id FROM agent_run WHERE conversation_id=? ORDER BY created_at DESC LIMIT 1",String.class,conversation);}
    private String newConversation(long user){String id="conv_state_"+UUID.randomUUID();jdbc.update("INSERT INTO agent_conversation(id,user_id,title) VALUES (?,?,'合成任务状态验收')",id,user);return id;}
    private void assertFailed(String run,String node){
        var detail=runs.getDetail(USER,run);
        assertEquals(AgentRunStatus.FAILED,detail.status());assertNull(detail.draft());
        assertEquals("FAILED",taskState(run));
        assertEquals(0,count("SELECT COUNT(*) FROM agent_message WHERE run_id=? AND role='ASSISTANT'",run));
        assertEquals(0,count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node='SAVE_WORKOUT_TASK_STATE' AND status='SUCCESS'",run));
        assertEquals(1,count("SELECT COUNT(*) FROM agent_step WHERE run_id=? AND node=? AND status='FAILED'",run,node));
    }
    private void installFailure(String point,String terminal){
        if(point.equals("snapshot")) jdbc.execute("CREATE TRIGGER state_fail_insert BEFORE INSERT ON agent_workout_task_snapshot FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance state insert failure'");
        if(point.equals("transition")) jdbc.execute("CREATE TRIGGER state_fail_transition BEFORE UPDATE ON agent_run FOR EACH ROW BEGIN IF NEW.status='"+terminal+"' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance transition failure'; END IF; END");
        if(point.equals("step")) jdbc.execute("CREATE TRIGGER state_fail_step BEFORE INSERT ON agent_step FOR EACH ROW BEGIN IF NEW.node='SAVE_WORKOUT_TASK_STATE' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='acceptance state audit failure'; END IF; END");
    }
    private static List<WorkoutExerciseCandidate> candidateList(){return List.of(new WorkoutExerciseCandidate(10L,"合成俯卧撑","BEGINNER",List.of("胸部"),90,List.of(),List.of()));}
    private static WorkoutPlanDraft draft(WorkoutPlanRequirements r){
        List<Integer> weekdays=r.trainingWeekdays().isEmpty()?java.util.stream.IntStream.rangeClosed(1,r.trainingDaysPerWeek()).boxed().toList():r.trainingWeekdays();
        var exercise=new WorkoutPlanExerciseRequest(10L,3,8,12,null,90,null,null);
        var days=weekdays.stream().map(d->new WorkoutPlanDayRequest(d,"合成训练",Math.min(20,r.maxSessionMinutes()),null,List.of(exercise))).toList();
        return new WorkoutPlanDraft(new WorkoutPlanCreateRequest("合成验收计划",r.goal(),r.startsOn(),r.endsOn(),r.durationWeeks(),r.trainingDaysPerWeek(),days),List.of(),List.of());
    }

    record Read(String id,String sql,boolean transactional,boolean readOnly){}
    @Intercepts(@Signature(type=Executor.class,method="query",args={MappedStatement.class,Object.class,RowBounds.class,ResultHandler.class}))
    public static class SqlProbe implements Interceptor {
        final List<Read> reads=new CopyOnWriteArrayList<>();
        @Override public Object intercept(Invocation invocation)throws Throwable{
            var statement=(MappedStatement)invocation.getArgs()[0];
            if(statement.getId().contains("AgentWorkoutTaskSnapshotMapper")) reads.add(new Read(statement.getId(),
                    statement.getBoundSql(invocation.getArgs()[1]).getSql().replaceAll("\\s+"," "),
                    TransactionSynchronizationManager.isActualTransactionActive(),TransactionSynchronizationManager.isCurrentTransactionReadOnly()));
            return invocation.proceed();
        }
    }
    @Configuration(proxyBeanMethods=false) @EnableTransactionManagement
    @MapperScan(basePackageClasses=AgentMessageMapper.class)
    @Import({AgentMessageService.class,AgentRunService.class,AgentRunTransactionService.class,AgentMessageRequestFingerprint.class,
            AgentRunOrchestrator.class, ExercisePreferencePreviewService.class,AgentConversationHistoryLoader.class,AgentHistoryWindowPolicy.class,
            AgentIntentClassifier.class,AgentIntentPromptBuilder.class,AgentPromptBuilder.class,WorkoutPlanRequirementsResolver.class,
            WorkoutRequirementPromptBuilder.class,WorkoutPlanDraftGenerator.class,WorkoutPlanPromptBuilder.class,AgentTaskTestConfiguration.class})
    static class Config {
        @Bean DataSource dataSource(){return new DriverManagerDataSource(MYSQL.getJdbcUrl(),MYSQL.getUsername(),MYSQL.getPassword());}
        @Bean(initMethod="migrate") Flyway flyway(DataSource source){return Flyway.configure().dataSource(source).load();}
        @Bean SqlProbe probe(){return new SqlProbe();}
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source,Flyway flyway,SqlProbe probe)throws Exception{
            var jdbc=new JdbcTemplate(source);
            jdbc.update("INSERT IGNORE INTO sys_user(id,account,password_hash,display_name) VALUES (?,'state_acceptance_user','unused','合成用户')",USER);
            jdbc.update("INSERT IGNORE INTO sys_user(id,account,password_hash,display_name) VALUES (?,'state_acceptance_other','unused','另一合成用户')",OTHER);
            var config=new MybatisConfiguration();config.setMapUnderscoreToCamelCase(true);config.addInterceptor(probe);
            var factory=new MybatisSqlSessionFactoryBean();factory.setDataSource(source);factory.setConfiguration(config);return factory.getObject();
        }
        @Bean PlatformTransactionManager transactionManager(DataSource source){return new DataSourceTransactionManager(source);}
        @Bean JdbcTemplate jdbc(DataSource source){return new JdbcTemplate(source);}
        @Bean JsonMapper json(){return JsonMapper.builder().build();}
        @Bean(destroyMethod="close") ValidatorFactory validatorFactory(){return Validation.buildDefaultValidatorFactory();}
        @Bean WorkoutPlanDraftValidator validator(ValidatorFactory factory){return new WorkoutPlanDraftValidator(factory.getValidator());}
        @Bean AgentModelGateway gateway(){return mock(AgentModelGateway.class);}
        @Bean AgentQaModelGateway qaGateway(AgentModelGateway gateway){return (prompt,requirement,context)->gateway.stream(prompt);}
        @Bean HealthCoachContextLoader profiles(){return mock(HealthCoachContextLoader.class);}
        @Bean WorkoutExerciseCandidateLoader candidates(){return mock(WorkoutExerciseCandidateLoader.class);}
        @Bean RefreshTokenService refreshTokenService(){return mock(RefreshTokenService.class);}
    }
}
