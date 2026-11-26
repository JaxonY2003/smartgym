# Agent 执行可靠性测试验收记录

日期：2026-11-20（Asia/Shanghai）。

## 结论

**本轮未通过验收。** 已完成用户授权的测试补充、旧测试适配、两个前端错误映射和验证。后端共 556 项，494 通过、13 断言失败、49 执行异常、0 跳过；前端 83 项全部通过，生产构建通过。后端失败集中于下述 5 处生产实现问题。

未修改后端业务源码、SQL 迁移或应用配置，未调用外部真实模型，未访问或迁移开发数据库，保留全部既有未提交修改。

## 本次文件

新增后端测试：

- `/Volumes/ORICO/project/SpringAI/smart_gym/src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskTestConfiguration.java`：真实 TaskService、Guard、Runner、SnapshotCodec 与独立心跳线程；不启用自动扫描，扫描动作由测试显式触发。
- `/Volumes/ORICO/project/SpringAI/smart_gym/src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskReliabilityIntegrationTests.java`：48 项，生产 MyBatis/事务代理与隔离 MySQL。
- `/Volumes/ORICO/project/SpringAI/smart_gym/src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskSnapshotCodecTests.java`：19 项，冻结日期、显式 context、损坏快照、版本与字段校验。
- `/Volumes/ORICO/project/SpringAI/smart_gym/src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskServiceTests.java`：5 项，单独验证已终态 Run 的任务状态对齐；Mapper 为 mock，此处只验证分支参数契约。真实 claim SQL 使用集成测试验证。

合计新增后端用例 72 项，49 通过、23 未通过。旧用例数量保持 484 项，本次旧回归 445 通过、39 未通过；与新用例合计为 556 项。没有将首轮定向执行重复计入总数。

适配旧测试：

- `AgentMessageIdempotencyIntegrationTests`：使用 Dispatcher 构造 StreamService，注入真实任务依赖。
- `AgentWorkoutDraftFlowIntegrationTests`：使用真实 Runner/Worker/Dispatcher 链路，失败断言通过 Runner 认领入口执行。
- `AgentMessageIdempotencyIntegrationTests`、`AgentConfirmationIntegrationTests`、`HealthProfileLockIntegrationTests`：最新迁移断言更新为 V23，保留历史版本迁移测试原目标。

前端：

- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/constants/errorMessages.ts` 增加 `AGENT_EXECUTION_INTERRUPTED` → 本次执行已中断，请重新发送消息；`AGENT_TASK_PAYLOAD_INVALID` → 本次任务无法恢复，请重新发送消息。
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/tests/agent-task-errors.test.mjs`：2 项，执行真实映射函数。
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/tests/agent-message-page.test.mjs`：增加 6 项，运行真实 Vue setup，覆盖 SSE error、run_reused 后 GET、只有用户消息的历史恢复。网络 API 使用模拟实现，不等同于浏览器端到端。

## 已确认的问题及修复位置

### 1. 显式 context 无法保存快照

`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskSnapshotCodec.java:44`

`date` 的非空 context 分支读取了 `context.timezone()`，应为 `context.date()`。实际错误是 `Text 'Asia/Shanghai' could not be parsed at index 0`。现有前端发送显式日期和时区，因此消息/草稿回归大量在入队前失败。

### 2. 入队表名与 V23 不一致

`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/mapper/AgentRunTaskMapper.java:19`

`INSERT INTO agent_task` 应改为 `INSERT INTO agent_run_task`。不传 context 的真实提交到达此处后报 `Table '...agent_task' doesn't exist`。故障注入断言要求实际到达 agent_run_task 的 INSERT 触发器，不能把错表异常当成已证明整体回滚。

### 3. 认领 SQL 参数绑定错误

`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/mapper/AgentRunTaskMapper.java:72`

`WHERE run_id = #{run_id}` 应为 `WHERE run_id = #{runId}`，与 `@Param("runId")` 一致。真实 MyBatis 报 `Parameter 'run_id' not found`，阻塞恢复任务认领、并发执行、Runner 无事务执行、独立心跳和扫描器成功执行路径。

### 4. 已终态 Run 的任务状态拼写错误

`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskService.java:88`

`SUCCESSED` 应为 `SUCCEEDED`。5 个终态分支的独立测试中，FAILED 分支通过，其余 4 个分支失败。V23 的 CHECK 约束仅允许 READY / RUNNING / SUCCEEDED / FAILED；真实认领 SQL 当前先被问题 3 阻塞，因此此分支的数据库执行须修复后再验。

### 5. 保存草稿未在同一事务结束任务

`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentRunTransactionService.java:401`

`draftPrepared()` 在 Run 转入 WAITING_CONFIRMATION 后缺少：

```java
taskGuard.finish(userId, runId, executionToken, true);
```

应放在 transition 之后、getDetail 之前，继续处于该方法原事务内。独立 RUNNING 夹具实测：Run 已保存草稿并等待确认，但任务仍为 RUNNING。任务终态 UPDATE 故障触发器也没有被调用，说明草稿流程未覆盖该写入。Runner 停止心跳后，当前实现要等租约过期扫描才能对齐任务状态，不满足本阶段的原子提交约定。

## 通过的关键验证

- V23 能在全新隔离 MySQL 上执行完成，主键及两组扫描索引存在。
- 已持有正确 RUNNING 租约时，普通回答与任务成功状态一起提交；失败记录与任务 FAILED 一起提交。
- 对任务终态写入故障注入，普通回答、Run、步骤、序号一起回滚；失败保存和过期处理也整体回滚。
- 有效心跳以数据库租约为准续租；Run/任务创建时间较旧不会导致误判。
- 错误用户、错误 token、已过期 token 被拦截；七个执行写入入口均拒绝已替换 token。
- 已失联任务只结束一次，错误为 AGENT_EXECUTION_INTERRUPTED；过时扫描不误杀已续租任务。
- 过期扫描保留 COMPLETED / WAITING_CONFIRMATION / CONFIRMED / REJECTED / FAILED 的原 Run 状态。
- 线程池已满时提交返回拒绝，数据库任务保持 READY、token 为空、attempt_count=0。
- SSE 发送失败不会取消已经持久化的任务或阻止后续结果保存；HTTP GET 能恢复失败信息并校验用户归属。
- 确认保存集成 161 项、健康档案/器械锁 35 项、正式训练计划持久化 6 项全部通过。

## 尚未通过的路径

并发认领只执行一次、扫描器恢复 READY 任务、Runner 执行不持有事务、执行线程饱和时独立心跳、损坏快照通过 Runner 落库失败终态、草稿与任务一起结束，均保留了验收用例。目前其中多项被问题 1～3 的前置错误阻塞，不能因已有测试源码就认定实现通过。

V23 对既有 V22 数据的历史中断迁移、真实进程被杀后重启、多实例跨进程竞争、真实网络断线/浏览器端到端未在本轮执行。READY 任务恢复用持久化夹具和显式扫描模拟丢失原请求线程的窗口；并发使用同进程多个线程和真实数据库事务。未持久化 SSE token，未增加跨实例广播或前端自动轮询，恢复仍沿用 GET/刷新。

## 执行与结果

环境：Java 21、离线 Maven、Docker 29.6.1、Testcontainers MySQL 8.4。所有容器测试实际执行，0 跳过。

编译：

```sh
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
-f /Volumes/ORICO/project/SpringAI/smart_gym/pom.xml -DskipTests test
```

编译通过。

后端回归：

```sh
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
-f /Volumes/ORICO/project/SpringAI/smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

前端：在 `/Volumes/ORICO/project/SpringAI/smart-gym-web` 执行 `npm test` 与 `npm run build`。83 项通过，构建通过；Vite 保留已有的大于 500 kB 产物提示。

完整后端分项结果：

| 测试类 | 总数 | 通过 | 断言失败 | 执行异常 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| DefaultHealthCoachContextLoaderTests | 3 | 3 | 0 | 0 | 0 |
| AgentConfirmationConfigurationTests | 3 | 3 | 0 | 0 | 0 |
| AgentConfirmationControllerTests | 20 | 20 | 0 | 0 | 0 |
| AgentPromptBuilderTests | 1 | 1 | 0 | 0 | 0 |
| AgentTaskReliabilityIntegrationTests | 48 | 30 | 7 | 11 | 0 |
| WorkoutPlanCandidateValidationTests | 1 | 1 | 0 | 0 | 0 |
| AgentConfirmationIntegrationTests | 161 | 161 | 0 | 0 | 0 |
| WorkoutPlanRequirementsResolverTests | 26 | 26 | 0 | 0 | 0 |
| WorkoutExerciseCandidateLoaderTests | 64 | 64 | 0 | 0 | 0 |
| AgentWorkoutDraftFlowIntegrationTests | 15 | 0 | 1 | 14 | 0 |
| AgentTaskSnapshotCodecTests | 19 | 18 | 0 | 1 | 0 |
| WorkoutPlanDraftValidatorTests | 17 | 17 | 0 | 0 | 0 |
| WorkoutExerciseCandidateIntegrationTests | 12 | 12 | 0 | 0 | 0 |
| AgentTaskServiceTests | 5 | 1 | 4 | 0 | 0 |
| WorkoutPlanDraftGeneratorTests | 7 | 7 | 0 | 0 | 0 |
| AgentConversationSequenceBindingTests | 1 | 1 | 0 | 0 | 0 |
| ConfirmationRequestFingerprintTests | 16 | 16 | 0 | 0 | 0 |
| AgentMessageRequestFingerprintTests | 22 | 22 | 0 | 0 | 0 |
| AgentMessageIdempotencyIntegrationTests | 28 | 4 | 1 | 23 | 0 |
| WorkoutConfirmationRevalidatorTests | 9 | 9 | 0 | 0 | 0 |
| InitialAgentExerciseCatalogIntegrationTests | 8 | 8 | 0 | 0 | 0 |
| AgentModelErrorsTests | 13 | 13 | 0 | 0 | 0 |
| AgentModelTimeoutTests | 5 | 5 | 0 | 0 | 0 |
| SpringAiAgentModelGatewayTests | 7 | 7 | 0 | 0 | 0 |
| GlobalExceptionHandlerTests | 4 | 4 | 0 | 0 | 0 |
| HealthProfileLockIntegrationTests | 35 | 35 | 0 | 0 | 0 |
| AgentWorkoutPlanPersistenceTests | 6 | 6 | 0 | 0 | 0 |

日志（临时目录，可能随系统清理）：

- `/tmp/smartgym-task-compile-20261120.log`
- `/tmp/smartgym-task-focused-20261120.log`（首轮定向 102 项，非最终合计）
- `/tmp/smartgym-task-regression-20261120.log`（最终 556 项）
- `/tmp/smartgym-task-frontend-test-20261120.log`
- `/tmp/smartgym-task-frontend-build-20261120.log`

Surefire XML 位于后端 `target/surefire-reports`；本记录的合计仅使用最终这次 Maven 日志实际执行的 27 个类，未把旧 XML 或首轮执行重复计数。修复后应先运行三个新增测试类及消息幂等/草稿链路测试，再运行上述完整回归。
