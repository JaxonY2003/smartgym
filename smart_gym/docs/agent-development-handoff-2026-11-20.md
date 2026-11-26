# SmartGym Copilot Agent 开发交接 2026年11月20日

更新日期：2026-11-20（Asia/Shanghai）。用于新聊天接续当前项目。本文根据当前代码、已有验收记录和本窗口最新测试日志整理；本次仅增加交接文档，没有修改业务代码或重新执行测试。

## 1. 当前进展与下一步

用户已实现其他主要业务接口的一版，近期重点是 Agent。当前训练计划链路已经覆盖：

```text
提交消息 / clientMessageId 幂等
→ 原子保存用户消息、Run、持久执行任务
→ 即时调度或扫描认领
→ 上下文与历史加载、意图识别、多轮需求澄清
→ 真实动作目录筛选、结构化生成、Java 校验
→ 持久化待确认草稿
→ SSE 或 GET 自动恢复，确认前展示完整计划
→ 用户确认 / 拒绝
→ 确认事务重新校验条件并创建正式训练计划 DRAFT
→ 用户另行激活计划
```

普通健身问答也已接入模型。当前具备上述链路的本地自动化验收证据；完整真实外部模型到浏览器的闭环联调尚未完成正式验收。

**下一个开发学习主题建议是首个只读 Tool Calling。** 先分析现有训练记录服务和可信用户上下文，再分步实现一项工具；继续复用现有 Run、持久任务、幂等和恢复机制。

2026-11-12 交接中的“确认未实现”“前端确认关闭”“只查询一次 RUNNING”“仅有150项回归”“迁移停留V18”均已过时。旧文档保留历史背景和授权约束，当前功能进展以本文和现有代码为准。

## 2. 工作方式与项目环境

- 根目录：`/Volumes/ORICO/project/SpringAI`。
- 后端：`/Volumes/ORICO/project/SpringAI/smart_gym`。
- 前端：`/Volumes/ORICO/project/SpringAI/smart-gym-web`。
- 后端主要版本：Java 21、Spring Boot 4.1.2、Spring AI 2.0.2、MyBatis-Plus、MySQL、Flyway。
- 前端：Vue 3、TypeScript、Element Plus、Vite，测试使用 Node test runner；浏览器用例使用 Playwright。
- Java 21：`/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home`。
- Maven：`/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn`；本地仓库位置为 `/Volumes/ORICO/MavenRepository`。
- 本地开发服务此前使用后端8080。新聊天需要重新检查进程与服务状态，不能将“之前已启动”作为当前在线证据。

用户以学习为主：后端通常先讲设计、复用点、事务与失败语义，再输出分步代码和讲解，由用户实现。用户说“不要直接写文件”时，只输出内容。用户明确要求直接补前端、测试或修复时，再在相应范围内修改。过去的修改授权不应被扩大为下一阶段任意业务开发授权。

仓库存在大量未提交修改和未跟踪文件，包括 Agent 源码、迁移、测试、前端及接口文档。这是当前工作基础；保留现状，不要 reset、覆盖无关修改或自行提交。此次未发现适用的 AGENTS.md；新窗口继续工作时仍应检查。

## 3. 已完成能力与关键约定

### 3.1 模型、意图与草稿生成

- `ChatClient`、模型网关、流式回答和结构化输出已接入。
- 结合近期会话历史分类；已实现 `FITNESS_QA` 和 `WORKOUT_PLAN` 分支。
- 已定义饮食相关意图，但这些枚举不代表饮食 Agent 已实现。
- 需求解析保留目标、训练天数、时长、器械范围等信息，缺失或有歧义时追问。
- 加载健康档案、器械库存及数量、近期训练信息；生成动作来自真实已审核目录。
- 候选规则由共享 `WorkoutExerciseEligibilityEvaluator` 评估；生成筛选与确认复核复用规则。Loader 已清理重复旧逻辑。
- 动作名为 null、空串或空白的情况已恢复为排除，错误为 `EXERCISE_DATA_INVALID`。
- 草稿生成后进行结构校验、候选范围校验、服务端 assumptions 合并与最终校验，保存后进入待确认。
- 模型调用在数据库事务外；事务只覆盖必要的数据读取或持久化。
- 模型超时已延长至2分钟：流式为空闲超时，每次内容会重置；结构化生成为总时限。不要把两者解释为同一种计时方式。

候选资格需要显式审核、有效难度/肌群/休息规则、完整器械关系与数量、合法禁忌 JSON 等。当前健康限制采用保守阻断/复核边界，不能描述成已经实现可靠的自然语言健康风险匹配。V18曾准备3个明确动作版本，但当前开发库数量未在本次重新查询；后续扩充目录要逐项维护元数据。

### 3.2 确认、拒绝与正式计划

- 接口为 `POST /api/v1/agent/runs/{runId}/confirm`，通过 accepted 区分确认/拒绝，必须带 `Idempotency-Key`。
- 以服务端持久草稿为准，校验用户归属、类型、状态、过期时间。
- 确认时重新读取并验证健康档案、器械与动作目录等条件；相关锁及数据库约束已有测试。
- 复用 `WorkoutService.createConfirmedAgentPlan()` 创建正式计划，来源为 `AGENT`，状态为 `DRAFT`，不会自动激活。
- 正式资源写入、资源关联、Run与确认状态更新在事务内一致提交；拒绝不创建计划。
- 确认幂等包含键作用域、请求指纹、同请求重放、不同决定冲突及并发唯一性。
- 缺失必填请求头通过 `MissingRequestHeaderException` 映射400，相关异常处理已修复。
- 前端支持确认/拒绝、重复操作保护、丢响应后的结果核实与原决定重试，以及正式计划入口。

Run 状态为 `RUNNING / COMPLETED / WAITING_CONFIRMATION / CONFIRMED / REJECTED / FAILED`。确认状态为 `NOT_REQUIRED / PENDING / CONFIRMED / REJECTED / EXPIRED`。`EXPIRED` 是确认状态，不是新的 Run 状态。

### 3.3 消息提交幂等

- 同一会话内的 `clientMessageId` 标识同一逻辑消息，并比较消息内容与完整 context 的指纹。
- 同 ID、同请求复用原消息与原 Run；不同请求产生冲突。
- 在短事务内完成会话归属检查、查重、会话锁与消息序号分配、用户消息/Run/任务创建。
- 同一逻辑消息并发提交只创建一份；用户与助手消息使用一致的序号并发规则。
- 重复 POST 返回 SSE `run_reused`；前端按原 runId 查询，不再次启动模型。
- 失败 Run 用原 clientMessageId 重传仍复用原失败；用户主动重新尝试应使用新 ID。
- 尚未取得 runId 时，网络重传复用原 ID、正文和 context；已知 runId 后恢复只 GET。

`clientMessageId` 保护“提交消息并启动执行”；`Idempotency-Key` 保护“确认草稿并保存计划”。两者不能混用。

### 3.4 持久任务、认领与失联处理

- V23 的 `agent_run_task` 与消息、Run 在同一事务创建，保存版本化请求快照。
- 即时调度和定时扫描共用持久任务；线程池拒绝后任务仍为 READY，后续可调度。
- 使用数据库条件更新原子认领，执行令牌、独立定时心跳及租约防止重复认领和旧 worker 写回。
- 请求线程提交后退出、尚未认领的 READY 任务可由扫描器恢复。
- 已认领的 RUNNING 任务失去心跳并租约到期时，扫描器在锁内复核数据库时间，将未结束的 Run 记为 `AGENT_EXECUTION_INTERRUPTED`，结束任务；当前策略不会自动重新调用模型。
- 损坏或不支持的任务快照记为 `AGENT_TASK_PAYLOAD_INVALID`，不执行模型回调。
- 普通回答、草稿或失败结果与对应任务终态一起提交；旧 token、过期 token、错误用户不能继续持久化。
- SSE 连接失败不取消持久任务。扫描器执行的结果由 GET 恢复。
- `TimeConfig.utcClock()` 已标记 `@Primary`；显式限定的 `agentTaskClock` 保留，两个 Clock 的装配冲突已修复并有2项配置测试。

不要把当前实现描述成外部模型调用的通用 exactly-once 保证。尚无持久化 SSE token、跨实例事件广播、后端取消接口或自动重试全部失败任务的功能。

### 3.5 前端自动恢复

- 独立 `useAgentRunRecovery.ts`，按当前用户、会话、Run 管理恢复任务。
- 入口：`run_reused`、SSE断线、历史加载发现 RUNNING。
- 同 Run 仅一条查询链，上次 GET 与结果读取结束后再安排下一次，间隔2、3、4、5秒，之后5秒。
- 自动等待预算10分钟；超限显示仍在处理和“继续查询”，不修改后端 Run 状态。
- 恢复持久化完整正文、草稿或错误，替换对应 Run 的部分内容，避免重复气泡与卡片。
- 切会话、切用户、注销、卸载时取消；迟到响应隔离；临时网络故障继续退避，权限/资源错误按规则停止。
- 恢复不重新提交消息，也不自动确认计划。

## 4. 最近三项用户问题与修复

### 4.1 器械澄清反复提问

用户在“只做徒手还是使用已保存器械”的追问后回答“都可以”“可以徒手也可以使用器械，可以结合”，原流程仍重复提问。

内部提取字段改为 nullable `EquipmentPreference`，支持 `BODYWEIGHT_ONLY / PROFILE / ANY_AVAILABLE`。只在上一条有效助手消息是后端已知的单一器械追问时，使用保守整句规则承接短答；不从任意长句、引用、问句、多字段问题中截取关键词。

`ANY_AVAILABLE` 根据真实库存落地：有配置且有实体器械时允许徒手及满足库存的器械动作；没有配置或保存了空清单时按徒手安排并解释 assumptions。明确 PROFILE 但缺少配置仍追问；不会虚构库存。含额外限制的回答继续保留歧义；“允许混合”也不等于必须按固定比例混合。

详见：[器械澄清验收](/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-equipment-clarification-acceptance-2026-11-20.md)。

### 4.2 供应商额度不足

此前用户真实请求在意图识别阶段失败，供应商HTTP400明确返回 `You have insufficient credits to make this request.`，因此通用“智能回复生成失败”被确诊为账户额度问题。

后端 `AgentModelErrors` 新增 `MODEL_QUOTA_EXHAUSTED`，安全文案为“智能服务额度不足，请联系管理员处理”，对应503；前端已增加映射。仅从 SDK 的400/429明确 provider error字段识别额度，不根据任意外层异常或用户文本推断；其他认证、限流和服务错误保留各自语义。

测试使用本地SDK异常与模型替身。实际依赖为 `openai-java-core 4.80.0`。当前供应商余额与可用性未重新验证；此次修复不会给账户充值，也不会重写历史已存 Run 的通用失败信息。恢复可用后主动新尝试应生成新消息ID。

### 4.3 确认前完整计划预览

后端 SSE/GET 早已返回完整草稿，但前端 `applyPlanPreview()` 原先只保留名称、训练日数等摘要，丢弃 `workoutPlan`，用户只能确认后查看完整计划。

最新已修复：

- 增加类型化的计划/训练日/动作草稿契约，保留完整 `workoutPlan`。
- 新增 `WorkoutPlanDraftPreview.vue`，在确认按钮前默认展示目标、周期、每周天数、日期，每日标题/时长/备注，以及每个动作的名称、组数、次数、重量、休息、节奏和备注。
- 区分0和null；缺失显示“未指定”，不编造训练参数。
- 草稿动作只有ID，名称通过现有 `GET /exercises/{id}` 读取；同一草稿去重、最多4个并行请求，失败保留编号与全部参数并可单独重试。
- 换草稿/卸载时取消名称请求，旧响应不能污染新内容。
- SSE、历史恢复、后台自动恢复共用同一详情组件。
- `MemberLayout.vue` 补600px以下导航与间距适配，375px浏览器用例验证详情可读。

该修复只改前端及测试，不需要为草稿新增后端接口或数据库迁移。

## 5. 后续阅读代码入口

后端基础目录：`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym`。

| 主题 | 主要文件 |
| --- | --- |
| HTTP与确认接口 | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/controller/AgentController.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/controller/AgentConfirmationController.java` |
| 创建消息与Run | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentRunTransactionService.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentMessageRequestFingerprint.java` |
| SSE与恢复交接 | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentStreamService.java` |
| 编排 | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentRunOrchestrator.java` |
| 模型、错误、超时 | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/gateway/SpringAiAgentModelGateway.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/gateway/AgentModelErrors.java` |
| 需求及短答承接 | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/model/WorkoutRequirementPatch.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutPlanRequirementsResolver.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutEquipmentClarification.java` |
| 候选与校验 | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutExerciseCandidateLoader.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutExerciseEligibilityEvaluator.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutPlanDraftValidator.java` |
| 确认事务与条件复核 | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationService.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationIdempotencyService.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutConfirmationRevalidator.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutCatalogLockService.java` |
| 持久任务 | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskService.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskDispatcher.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskRunner.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskWorker.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskSnapshotCodec.java`、`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentExecutionGuard.java` |
| 复用训练业务服务 | `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/workout/internal/service/WorkoutService.java`：`createConfirmedAgentPlan()`、`listSessions()`等 |

前端关键文件的绝对路径：

- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/views/agent-chat/index.vue`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/composables/useAgentConfirmation.ts`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/composables/useAgentRunRecovery.ts`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/components/WorkoutPlanDraftPreview.vue`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/types/api/agent.ts`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/constants/errorMessages.ts`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/api/agent.ts`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/api/exercise.ts`

## 6. 数据库进展

代码中的迁移文件已到V23，位置为 `/Volumes/ORICO/project/SpringAI/smart_gym/src/main/resources/db/migration`。

| 版本 | 用途 |
| --- | --- |
| V14 | Agent会话、消息、Run、步骤、工具调用记录、幂等与审计基础表 |
| V15、V16 | 用户器械、数量及已配置状态 |
| V17 | 动作编排审核标记及必需器械数量 |
| V18 | 第一批可编排动作目录准备 |
| V19 | 正式计划 confirmed_run_id 唯一约束 |
| V20 | 幂等作用域的二进制比较 |
| V21 | 动作目录守卫/锁 |
| V22 | 消息请求指纹、序号计数与Run请求消息唯一性 |
| V23 | 持久化 agent_run_task |

隔离MySQL的集成测试已执行相关迁移；此次交接没有查询开发库的最新Flyway历史，不能据此断言某台当前运行数据库已经应用V23。不要修改已应用迁移；后续结构变更使用新版本。`agent_tool_call`、`audit_log`等表存在不代表完整工具链或管理端能力已接入。

## 7. 最新验收证据与边界

下列是各次实际验收结果，不能将重叠专项累加成“新的全量通过数”。此次仅核对记录和日志，未重跑。

| 阶段 | 结果 | 覆盖与时间边界 |
| --- | --- | --- |
| 任务可靠性修复复验 | 后端558通过 | 2026-11-20 10:53结束，含48项任务MySQL集成、28项消息幂等、161项确认保存等；已被后续完整回归覆盖 |
| 器械澄清专项 | 86通过 | Resolver35、短答匹配38、流程13；包含生产结构化转换器验证 |
| 最近一次完整相关后端回归 | 618通过，0失败/异常/跳过 | 2026-11-20 12:34，模拟模型及实际执行的隔离MySQL容器；在额度修复之前 |
| 随后额度识别/网关/超时专项 | 40通过，0失败/异常/跳过 | Errors26、Gateway9、Timeout5；额度修复之后，没有再次完整后端回归 |
| 最新前端单元/页面测试 | 144通过，0失败/取消/跳过 | 包含完整草稿预览、恢复、确认与额度错误映射 |
| 最新模拟浏览器验收 | 22通过，0失败/取消/跳过 | 确认16 + 自动恢复6；覆盖确认前完整详情、名称失败重试、刷新、SSE/断流、375px等 |
| 最新前端生产构建 | 成功 | vue-tsc和Vite通过；仍有已有dashboard产物超过500kB提示 |

最近一项前端修复新增的主要测试：`workout-draft-preview.test.mjs`、共享的 `fixtures/workout-draft.mjs`，并扩展消息页面、确认浏览器和恢复浏览器测试。

主要日志（临时目录，未来可能被清理）：

- `/tmp/smartgym-equipment-clarification-tests.log`
- `/tmp/smartgym-equipment-clarification-regression.log`
- `/tmp/smartgym-model-quota-tests-20261120.log`
- `/tmp/smartgym-draft-preview-tests-20261120.log`
- `/tmp/smartgym-draft-preview-build-20261120.log`
- `/tmp/smartgym-draft-preview-browser-20261120.log`

浏览器验收使用全量模拟API；不调用真实模型，也不写真实业务数据库。后端集成测试使用模型替身和隔离MySQL。真实杀进程重启、多JVM竞争、开发库历史数据升级和完整真实模型/网络端到端不在这些结果的覆盖范围内。

复现后端完整相关回归：

```sh
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
-f /Volumes/ORICO/project/SpringAI/smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

额度专项将 `-Dtest` 改为 `AgentModelErrorsTests,SpringAiAgentModelGatewayTests,AgentModelTimeoutTests`。

前端在 `/Volumes/ORICO/project/SpringAI/smart-gym-web` 执行：

```sh
npm test
npm run build
npm run preview -- --host 127.0.0.1 --port 4175 --strictPort
```

预览就绪后，在另一个终端运行全模拟浏览器测试：

```sh
SMARTGYM_WEB_URL=http://127.0.0.1:4175 \
SMARTGYM_PLAYWRIGHT_MODULE=/Users/yuanxuping/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs \
node --test tests/agent-confirmation.browser.mjs tests/agent-run-recovery.browser.mjs
```

上述Playwright路径是本机现有运行时入口，换环境需重新定位。Docker、Mockito附加、端口监听及浏览器可能受沙箱限制，遇到权限错误应使用正式提权流程；不要把沙箱失败当业务失败，也不要用跳过集成用例伪装通过。

## 8. 真实外部模型联调的授权约束

早期交接记载的目的地主机为 `api.q.ibrain-us.cn`，模型为 `deepseek-v4.1-flash`。这是旧配置记录，当前运行配置如需使用应安全核对，不能输出密钥。

此前自动审批曾拒绝向该目的地发送训练/健康上下文，原因是缺少明确授权。“直接修正”“测试”“后端已启动”等一般指令不构成新的第三方外发授权。**不得改用curl、脚本，或POST本地Agent间接触发真实模型来绕过拒绝。**

本地fake/mock模型、隔离数据库测试及只读排查可继续。真实联调前需取得覆盖目的地与发送数据范围的明确授权，并确认供应商额度可用。不要充值、更换密钥或暴露 `.env`、token、数据库密码。此次总结不触发真实模型，也不要求用户立即处理授权。

## 9. 后续计划与验收

### 阶段A 当前训练计划闭环的真实联调

预计半天至1天，前提是明确外发授权和可用额度。使用独立测试账号与约定的虚构档案，检查：多轮需求 → “都可以”等短答 → 完整草稿预览 → 确认/拒绝 → 正式DRAFT → 用户手动激活；同时验证刷新、断线和后台恢复。

验收需要记录真实请求的Run、预览内容与正式计划一致性、确认只创建一份、拒绝不创建、恢复只GET等。当前自动化结果继续保留，不替代这次真实联调结论。此阶段等待条件时，可以推进阶段B的设计和本地测试。

### 阶段B 首个只读 Tool Calling

预计边学边做2至3天，建议作为下一开发主题：

1. 先分析 `WorkoutService.listSessions()`、当前模型网关和编排器，选择“查询本人近期训练记录”作为单工具试点，明确输入、返回字段和权限来源。
2. 仅在 `FITNESS_QA` 分支注册一项只读工具，避免立即改动已验收的训练草稿/确认事务。
3. userId来自经过认证且绑定本次Run的服务端上下文，模型只提日期/范围等受控参数；限制日期跨度、条数和输出字段，并说明截断结果。
4. 增加调用次数、总耗时和超时预算；工具执行放在长事务外，错误转换与步骤/调用审计明确。前端已有tool_call消费基础，按实际契约接入。
5. 使用假模型验证选择工具 → 读取数据 → 生成回答，覆盖越权参数、非法日期、空结果、服务异常、重复调用上限和失效执行令牌。
6. 有授权后再真实模型联调，验证模型确实按需调用工具。

验收标准：不接收任意模型userId；只读数据不写计划；失败有明确结果；不会绕过确认创建或激活计划；复用既有Run/任务/恢复；当前问答与训练草稿回归保持通过。

### 阶段C Spring AI ChatMemory

预计1至2天。当前已有主动历史加载，尚未完整接入ChatMemory Advisor。先明确两者职责，避免同一历史注入两遍；按用户与会话隔离，控制消息窗口/长度，再验收刷新、多轮、并行会话与跨用户隔离。

### 阶段D 后续产品能力

按用户选择逐项推进：扩充经过审核的动作目录与训练契约、饮食计划和饮食记录Agent、RAG、长期记忆、更多只读工具、审计展示等。产品扩展前分别定义接口、数据与验收边界。现有表、依赖、枚举和文档中的设计不等于功能已实现；不需要一次性引入多Agent或复杂图编排。

## 10. 参考资料

- 项目方案：`/Volumes/ORICO/project/SpringAI/SmartGym-Copilot-项目完整方案.md`
- 接口文档：`/Volumes/ORICO/project/SpringAI/SmartGym-Copilot-接口文档.md`；包含设计接口，实际已实现能力需与Controller核对。
- 早期交接：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/agent-development-handoff-2026-11-12.md`
- 候选规则：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/workout-candidate-selection.md`；部分测试计数/实现分工属于历史，以当前共享Evaluator与新验收为准。
- 确认验收：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-confirmation-acceptance-2026-11-13.md`
- 确认幂等：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-idempotency-acceptance-2026-11-15.md`
- 用户状态锁：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-user-state-lock-acceptance-2026-11-15.md`
- 确认重验：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-confirmation-revalidation-acceptance-2026-11-17.md`
- 动作复核：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-exercise-recheck-acceptance-2026-11-17.md`
- 消息幂等复验：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-message-idempotency-recheck-2026-11-19.md`
- 任务可靠性复验：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-task-reliability-recheck-2026-11-20.md`
- 器械澄清验收：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-equipment-clarification-acceptance-2026-11-20.md`
- 前端确认：`/Volumes/ORICO/project/SpringAI/smart-gym-web/docs/agent-confirmation-acceptance-2026-11-17.md`
- 前端消息幂等：`/Volumes/ORICO/project/SpringAI/smart-gym-web/docs/agent-message-idempotency-acceptance-2026-11-18.md`
- 前端自动恢复：`/Volumes/ORICO/project/SpringAI/smart-gym-web/docs/agent-run-recovery-acceptance-2026-11-20.md`；其134/20项是当时数据，最新前端结果为本文记录的144/22项。

## 11. 可复制给新聊天的开场说明

```text
继续 SmartGym Copilot 的 Agent 开发。

项目目录：/Volumes/ORICO/project/SpringAI
请先阅读：
/Volumes/ORICO/project/SpringAI/smart_gym/docs/agent-development-handoff-2026-11-20.md
再核对其中引用的验收记录、接口文档和当前代码。11月12日旧交接的功能进度已过时。

已完成问答/意图识别、多轮需求澄清、训练草稿生成与校验、确认/拒绝及正式DRAFT保存、两类幂等、持久任务/租约与失联处理、前端RUNNING自动恢复、额度不足提示和确认前完整计划预览。不要重复实现这些组件。

最近后端完整相关回归618项通过；之后额度/网关/超时专项40项通过，尚未再跑完整后端回归。最新前端144项、模拟浏览器22项通过，构建通过。代码迁移至V23，当前开发库状态需另行核对。

下一步先分析首个只读Tool Calling，优先考虑复用WorkoutService.listSessions()查询本人近期训练记录，在FITNESS_QA分支小步接入。请说明可信用户上下文、参数和数据边界、调用预算、错误/审计及假模型验收方案，再给出第一步具体代码和讲解。

我以学习为主，除非明确要求直接完成，否则不要修改业务文件；保留所有未提交修改。真实模型联调仍受交接中的第三方外发授权约束，不要通过本地Agent请求间接触发真实模型。
```
