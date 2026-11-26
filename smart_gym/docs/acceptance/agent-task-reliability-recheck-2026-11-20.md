# Agent 执行可靠性修复复验记录

日期：2026-11-20（Asia/Shanghai），本轮完整回归结束于 10:53:44。

## 结论

**本轮相关自动化验收通过。** 后端完整回归 558 项，0 失败、0 异常、0 跳过；前端 83 项通过，生产构建通过。运行中的后端健康检查为 HTTP 200，status=UP。

本记录接续同日 `agent-task-reliability-acceptance-2026-11-20.md` 的失败记录。保留前一记录，不覆盖历史结果。本轮定向 115 项包含在完整 558 项中，不重复计数。新增两个 Clock 装配测试，因此完整回归由此前 556 项增至 558 项。

## 修复核对

用户已修改并通过相应测试：

1. `AgentTaskSnapshotCodec.encode()` 对显式 context 读取 `context.date()`。
2. `AgentRunTaskMapper.insertReady()` 插入 `agent_run_task`。
3. `AgentRunTaskMapper.claim()` 参数占位符与 `@Param("runId")` 一致。
4. `AgentTaskService.tryClaim()` 已结束 Run 的成功任务状态使用 `SUCCEEDED`。
5. `AgentRunTransactionService.draftPrepared()` 在原事务中调用 `taskGuard.finish(..., true)`，Run 等待确认时执行任务已成功结束。
6. `TimeConfig.utcClock()` 已标记 `@Primary`，与 Agent 的限定时钟并存。

## 本轮修改范围

新增测试：

`/Volumes/ORICO/project/SpringAI/smart_gym/src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentClockConfigurationTests.java`

同时加载真实 `TimeConfig` 与 `AgentTaskConfig`，并注入真实 `WorkoutService` 和 `AgentTaskSnapshotCodec`，断言：

- 普通 Clock 注入选择 utcClock。
- 显式 @Qualifier("agentTaskClock") 注入保持选择 agentTaskClock。

Mapper 为 mock，仅用于满足构造依赖，不访问数据库。此测试验证局部生产配置装配，不等于全应用启动测试；运行中服务的健康检查单独验证。

另新增本复验记录。未代改后端业务代码、前端业务代码、迁移或配置，保留现有未提交修改。

## 关键验收结果

| 测试组 | 项数 | 结果 |
| --- | ---: | --- |
| 任务可靠性 MySQL 集成 | 48 | 全通过 |
| 请求快照 | 19 | 全通过 |
| 已终态 Run 的任务对齐 | 5 | 全通过 |
| Clock 装配 | 2 | 全通过 |
| 消息提交幂等 MySQL 集成 | 28 | 全通过 |
| 训练草稿完整编排 | 15 | 全通过 |
| 确认与拒绝保存 MySQL 集成 | 161 | 全通过 |
| 健康档案与器械锁 | 35 | 全通过 |
| 正式计划持久化 | 6 | 全通过 |
| 其他相关回归 | 239 | 全通过 |
| **合计** | **558** | **0 失败、0 异常、0 跳过** |

已实际通过此前受阻的路径：

- 消息、Run、任务的创建及回滚；重复请求复用；并发提交只生成一份。
- 并发认领仅一方成功；并发 Runner 回调执行一次；回调中无数据库事务。
- 线程池拒绝保持 READY；扫描器接管持久任务并完成；重复扫描不重复执行。
- 唯一执行线程繁忙时，独立定时线程仍能续租。
- 错误用户/token、替换 token、过期 token 均无法继续写结果。
- 过期任务明确失败，旧 worker 的晚到结果被拦截，既有终态不被覆盖。
- 普通回答、草稿、失败记录均与任务终态一起提交；任务终态写入失败时相关业务数据整体回滚。
- 损坏快照记录 AGENT_TASK_PAYLOAD_INVALID，不进入执行回调。
- SSE 发送失败不取消任务；HTTP GET 能恢复失败结果并校验用户归属。

前端：83 项全部通过，包括两个执行错误映射及其 SSE/GET/历史恢复展示。`vue-tsc` 与 Vite 构建通过；Vite 仍提示已有大于 500 kB 的产物。

## 执行方式与范围

环境：Java 21、离线 Maven、Testcontainers MySQL 8.4。沙箱内访问 Docker 不可用，后续使用正常提权重跑；最终数字来自成功访问 Docker 的执行，容器用例无跳过。

定向执行 115 项通过：

```sh
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
-f /Volumes/ORICO/project/SpringAI/smart_gym/pom.xml \
'-Dtest=AgentTaskSnapshotCodecTests,AgentTaskServiceTests,AgentTaskReliabilityIntegrationTests,AgentMessageIdempotencyIntegrationTests,AgentWorkoutDraftFlowIntegrationTests' test
```

完整回归：

```sh
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
-f /Volumes/ORICO/project/SpringAI/smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

在 `/Volumes/ORICO/project/SpringAI/smart-gym-web` 执行 `npm test` 和 `npm run build`。

运行中服务仅执行只读健康检查：`GET http://localhost:8080/actuator/health`，HTTP 200，返回 `{"groups":["liveness","readiness"],"status":"UP"}`。

未调用外部真实模型，未访问/迁移开发数据库，未重启用户正在运行的后端。模型与部分上下文使用测试替身；事务、MyBatis、租约、数据库约束与故障注入使用隔离 MySQL。

真实进程被杀后重启、多 JVM 并发、真实网络 SSE 与浏览器端到端、V23 对真实历史数据的升级验证未在本轮执行。持久任务恢复窗口通过夹具和显式扫描模拟，多 worker 竞争通过同进程多线程和真实数据库验证。

## 下一步建议

### 近期先补 RUNNING 自动恢复

当前前端 `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/views/agent-chat/index.vue:331` 的 `tryRecoverAfterDisconnect()` 仅 GET 一次；如果仍为 RUNNING，只提示用户稍后刷新。扫描器接管或即时线程池拒绝后没有持续 SSE，后台完成结果因此仍依赖手动刷新。

建议新增独立 `useAgentRunRecovery`，复用现有 GET Run 和消息历史接口，不新增执行入口：

1. run_reused、断线查询、历史恢复发现 RUNNING 时注册查询；同一 Run 只保持一条恢复流程。
2. 使用单次 setTimeout 在上一请求结束后再调度；间隔从 2 秒逐步至 5 秒，最长自动等待例如 10 分钟。客户端停止等待不修改后端 Run 状态。
3. COMPLETED / WAITING_CONFIRMATION 时恢复持久消息与草稿；FAILED 展示已有错误映射；CONFIRMED / REJECTED 同步最终状态。
4. 页面销毁、切会话、切用户和终态停止查询，忽略旧响应；网络短暂失败退避，401/404 停止。恢复过程只 GET，不重发消息 POST。
5. 用可控定时器测试 RUNNING→终态、重复注册、切页/卸载、旧响应、断网和等待上限；检查不重复消息/卡片。

学习及实现可安排约半天至一天，实际取决于联调情况。本轮仅提出方案，未实现该功能。

### 随后进入首个只读 Tool Calling

当前 `AgentModelConfig` 只构造基础 ChatClient，Gateway 使用 prompt/messages/user 调用；Agent 包未发现 ToolCallback/@Tool 等工具注册，候选加载仍由 Java 固定编排。已有前端 tool_call 事件消费能力可后续复用。

建议第一项工具是“查询本人最近训练记录”，复用 `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/workout/internal/service/WorkoutService.java:448` 的 `listSessions()`。先在问答分支接入一项只读工具：日期区间由模型提出，userId 从服务端已校验执行上下文取得；限定查询范围、分页大小和返回字段，说明结果是否截断。

然后补工具调用步骤、耗时、错误与前端 tool_call 展示，设置调用次数与总耗时上限，保持模型执行在数据库事务外。验收先用模拟模型验证选择工具→读取数据→生成回答，以及越权、参数非法、空结果、工具失败和重复调用上限。真实模型联调继续遵守交接文档中的外部发送授权约束。

## 最终完整分项

| 测试类 | 总数 | 失败 | 异常 | 跳过 |
| --- | ---: | ---: | ---: | ---: |
| DefaultHealthCoachContextLoaderTests | 3 | 0 | 0 | 0 |
| AgentConfirmationConfigurationTests | 3 | 0 | 0 | 0 |
| AgentConfirmationControllerTests | 20 | 0 | 0 | 0 |
| AgentPromptBuilderTests | 1 | 0 | 0 | 0 |
| AgentTaskReliabilityIntegrationTests | 48 | 0 | 0 | 0 |
| WorkoutPlanCandidateValidationTests | 1 | 0 | 0 | 0 |
| AgentConfirmationIntegrationTests | 161 | 0 | 0 | 0 |
| WorkoutPlanRequirementsResolverTests | 26 | 0 | 0 | 0 |
| WorkoutExerciseCandidateLoaderTests | 64 | 0 | 0 | 0 |
| AgentWorkoutDraftFlowIntegrationTests | 15 | 0 | 0 | 0 |
| AgentTaskSnapshotCodecTests | 19 | 0 | 0 | 0 |
| WorkoutPlanDraftValidatorTests | 17 | 0 | 0 | 0 |
| WorkoutExerciseCandidateIntegrationTests | 12 | 0 | 0 | 0 |
| AgentTaskServiceTests | 5 | 0 | 0 | 0 |
| WorkoutPlanDraftGeneratorTests | 7 | 0 | 0 | 0 |
| AgentConversationSequenceBindingTests | 1 | 0 | 0 | 0 |
| ConfirmationRequestFingerprintTests | 16 | 0 | 0 | 0 |
| AgentMessageRequestFingerprintTests | 22 | 0 | 0 | 0 |
| AgentMessageIdempotencyIntegrationTests | 28 | 0 | 0 | 0 |
| WorkoutConfirmationRevalidatorTests | 9 | 0 | 0 | 0 |
| AgentClockConfigurationTests | 2 | 0 | 0 | 0 |
| InitialAgentExerciseCatalogIntegrationTests | 8 | 0 | 0 | 0 |
| AgentModelErrorsTests | 13 | 0 | 0 | 0 |
| AgentModelTimeoutTests | 5 | 0 | 0 | 0 |
| SpringAiAgentModelGatewayTests | 7 | 0 | 0 | 0 |
| GlobalExceptionHandlerTests | 4 | 0 | 0 | 0 |
| HealthProfileLockIntegrationTests | 35 | 0 | 0 | 0 |
| AgentWorkoutPlanPersistenceTests | 6 | 0 | 0 | 0 |

日志：

- `/tmp/smartgym-task-recheck-focused-20261120.log`
- `/tmp/smartgym-task-recheck-regression-20261120.log`
- `/tmp/smartgym-task-recheck-frontend-20261120.log`
- `/tmp/smartgym-task-recheck-frontend-build-20261120.log`

Surefire XML 位于后端 `target/surefire-reports`。总数按本轮完整 Maven 日志中实际执行的 28 个测试类计算，不包含旧报告或定向测试的重复计数。
