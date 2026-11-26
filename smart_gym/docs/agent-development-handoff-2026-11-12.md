# SmartGym Copilot：Agent 开发进展与交接

更新日期：2026-11-12（Asia/Shanghai）。本文是本窗口工作结束时的快照，供新窗口继续开发。后续应以代码、迁移历史和新的验收结果为准。

## 1. 当前结论

其他业务接口已由用户实现一版，本窗口主要推进 Agent。当前已完成**问答、意图分类、训练计划草稿生成、校验、待确认保存与前端预览恢复**。尚未完成确认草稿后创建正式训练计划，也没有完成最新草稿链路的真实外部模型到浏览器的端到端验收。

最新 Agent 回归为 **150 项通过，0 失败、0 错误、0 跳过**。这是已有验收结果，本次交接整理没有重新执行测试。

最近完成 V18：本地开发库原先“没有可编排动作”的问题已修正，现在有 3 个明确动作版本可供候选筛选。不能继续把“审核动作数为 0”当成当前阻塞。

## 2. 工作方式与环境

- 根目录：`/Volumes/ORICO/project/SpringAI`。
- 后端：`/Volumes/ORICO/project/SpringAI/smart_gym`。
- 前端：`/Volumes/ORICO/project/SpringAI/smart-gym-web`。
- 后端主要版本：Java 21、Spring Boot 4.1.2、Spring AI 2.0.2；使用 MyBatis-Plus、MySQL、Flyway。
- 前端：Vue 3、TypeScript、Vite、Element Plus。
- 用户重点学习 Agent，通常希望先讲清设计，再给出分步骤的实现和解释。用户说“输出给我，不要直接替我完成”时只输出方案和代码；明确说“直接完成”时再修改相应文件。
- 新窗口应先核对现有实现，避免把已经完成的 ChatClient、分类器或草稿接线重新当作待开发工作。
- Git 有大量用户尚未提交的修改和新文件，包括 Agent 目录、迁移和测试。保留现状，不要 reset、覆盖无关修改或自行提交。
- 后端曾运行于 8080；新窗口需要重新确认进程、MySQL、Docker和前端服务状态，不能假定始终在线。

## 3. 已完成的后端能力

### 3.1 会话、消息、Run 与执行基础

已具备会话创建/查询、消息保存/分页历史、Run 查询、执行步骤、失败记录、状态机、SSE 输出等基础。

实际 Controller 接口：

| 方法 | URL | 用途 |
| --- | --- | --- |
| POST | `/api/v1/agent/conversations` | 创建会话 |
| GET | `/api/v1/agent/conversations` | 会话列表 |
| GET | `/api/v1/agent/conversations/{conversationId}` | 查询所属会话 |
| GET | `/api/v1/agent/conversations/{conversationId}/messages` | 消息历史 |
| GET | `/api/v1/agent/runs/{runId}` | 状态、草稿、步骤与错误信息 |
| POST | `/api/v1/agent/conversations/{conversationId}/messages` | 发送消息，返回 `text/event-stream` |

不接受 SSE 的请求已修正为 406；执行前参数校验和跨用户 404 已做 HTTP 验收。

目前 Run 状态为：`RUNNING`、`COMPLETED`、`WAITING_CONFIRMATION`、`CONFIRMED`、`REJECTED`、`FAILED`。确认状态为：`NOT_REQUIRED`、`PENDING`、`CONFIRMED`、`REJECTED`、`EXPIRED`。**EXPIRED 是确认状态，不是现有 Run 状态。**枚举存在不等于确认/拒绝业务已经实现。

### 3.2 模型接入与意图分类

`SpringAiAgentModelGateway` 已接入 Spring AI `ChatClient`，支持流式回答与结构化输出；`AgentModelErrors` 负责模型和输出错误语义。

分类使用独立的 `AgentIntentPromptBuilder` 与 `AgentIntentClassifier`，会结合当前消息和近期历史。Java 校验意图与澄清字段的组合；模型输出非法不会默认降级为成功问答。

已定义五类意图：

- `FITNESS_QA`
- `WORKOUT_PLAN`
- `MEAL_PLAN`
- `WORKOUT_AND_MEAL_PLAN`
- `MEAL_RECORD`

已实现问答及训练计划草稿业务分支；其他意图能够识别、提示能力边界，尚未具备对应的完整生成/写入能力。

### 3.3 训练计划草稿

已接通的链路：

```text
发送用户消息、创建 Run
→ 加载健康上下文与近期历史
→ 意图分类
→ WORKOUT_PLAN 解析需求
→ 根据真实目录、训练经验和器械数量加载候选
→ 生成结构化 WorkoutPlanDraft
→ Java 校验
→ 合并服务端 assumptions，再做最终校验
→ 短事务保存草稿、Assistant 消息与成功步骤
→ WAITING_CONFIRMATION / PENDING
→ SSE 输出 plan_preview、说明文本和 done
→ 前端显示草稿并支持历史恢复
```

需求不完整时走澄清；候选不满足条件时给出对应说明，不强行生成；模型编造候选外动作 ID、输出非法或模型不可用时，记录失败与对应错误码。

成功保存草稿后，数据库关键结果应为：

```text
agent_run.status = WAITING_CONFIRMATION
agent_run.draft_type = WORKOUT_PLAN
agent_run.draft_json 非空
agent_run.confirmation_status = PENDING
agent_run.draft_expires_at 非空
agent_run.completed_at 为空

agent_message 中有一条完整 Assistant 草稿说明，关联本次 run_id
agent_step 中有需求解析、候选加载、生成、最终校验和保存记录
```

### 3.4 事务与权限边界

- 模型调用在数据库事务外；创建、阶段结果、最终保存、失败保存分别使用短事务。
- Run 更新包含用户、Run ID 和当前状态条件。
- 草稿、Assistant 消息、步骤及待确认状态原子保存；保存失败整体回滚，再独立保存失败记录。
- SSE 发送失败不会把已经保存成功的 Run 改成 FAILED。
- 会话与 Run 查询检查所属用户，跨用户读取返回 404。

## 4. 数据库与动作目录

### 4.1 已有迁移

| 迁移 | 内容 |
| --- | --- |
| V14 | `agent_conversation`、`agent_message`、`agent_run`、`agent_step`、`agent_tool_call`、`idempotency_record`、`audit_log` |
| V15 | 用户器械关系 |
| V16 | 用户器械实际数量及是否已配置 |
| V17 | 动作可编排标记、必需器械数量等目录契约 |
| V18 | 首批 3 个动作目录修正 |

这些表存在不代表 Tool Calling、完整幂等和审计流程均已接入。

V18 文件：`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/resources/db/migration/V18__prepare_initial_agent_exercises.sql`。

**V18 已在 2026-11-12 14:40 通过 Flyway 应用到本地 `ai_gym`，版本为 18。**不要再次手工 UPDATE 来重复修复，不要改动已应用迁移或 Flyway 历史；后续变更用新迁移。

### 4.2 当前开放的动作

| ID | 动作版本 | 必需器械 | 数量 | agent_plan_eligible |
| --- | --- | --- | --- | --- |
| 1 | 标准俯卧撑 | BODYWEIGHT 徒手标记 | NULL，不占实体库存 | 1 |
| 4 | 双手持同一个哑铃的高脚杯深蹲 | 哑铃 | 1 | 1 |
| 11 | 双手各持一个哑铃的侧平举 | 哑铃 | 2 | 1 |

原始 17 个 ACTIVE 动作中其余 14 个保持未审核。没有清除禁忌信息、修改用户器械配置或把所有动作统一放开。这 3 个动作是首批联调目录，尚不构成覆盖充分的训练动作库。

开发库真实 Mapper 与候选加载器已验证：

| 条件 | 结果 |
| --- | --- |
| 已配置档案、无实体器械 | READY，仅俯卧撑 |
| 已配置档案、1 个哑铃 | READY，俯卧撑与高脚杯深蹲 |
| 已配置档案、2 个哑铃 | READY，三个动作 |
| 未配置档案、本次明确 BODYWEIGHT_ONLY | READY，仅俯卧撑 |
| 未配置器械、使用 PROFILE | NEEDS_CLARIFICATION |
| 存在健康限制 | REQUIRES_REVIEW |

候选继续要求：ACTIVE 且已审核、经验匹配、有效主要肌群、合法休息规则、合法禁忌 JSON、全部必需器械数量足够。未知或非空健康限制保守进入人工审阅，不能清空记录绕过规则。

卧推的凳等依赖尚未补齐，平板支撑暂不能用当前次数契约表达；它们未开放。臀桥/卷腹现有必需瑜伽垫关系保留。

## 5. 已完成的前端能力

聊天页面已支持：

- SSE 增量文本、即时草稿预览；`done` 不会被当作业务确认。
- 通过 Assistant 消息的 runId 查询 Run，恢复草稿及待确认、已确认、已拒绝、过期状态展示。
- 同一 Run 避免重复查询；部分 Run 详情失败不丢历史文本。
- 流正常提前结束或网络读取抛异常时，用 GET 查询恢复；不自动重发 POST。
- RUNNING、FAILED 等状态提示，以及会话切换时避免旧请求覆盖新会话。
- 当前 `confirmationEnabled = false`；确认/拒绝入口有拦截，显示“当前仅支持预览”。

前端已存在 `confirmRun()`、`submitFeedback()` API 函数，但后端对应 Controller 尚未实现，不能据此前端函数宣称业务已闭环。

## 6. 验收结果与边界

| 验证项 | 已有结果 | 范围 |
| --- | --- | --- |
| 最新 Agent 回归 | 150 项通过，0 失败、0 错误、0 跳过 | 包含单元测试与隔离 MySQL 集成测试 |
| 草稿流程集成测试 | 13 项通过，包含在 150 项中 | 真实 Spring 事务/MyBatis/MySQL，模拟模型与部分固定条件/候选结果 |
| V18 内置目录测试 | 8 项通过，包含在 150 项中 | 独立 MySQL 执行真实全部迁移与候选规则 |
| 迁移兼容与候选集成 | 6 项通过，包含在 150 项中 | 固定到 V17，保留历史迁移与自定义 fixture 检查 |
| 开发库 V18 候选检查 | 6 项通过 | 真实开发库、真实 Mapper、合成上下文，无模型调用 |
| 前端构建 | 通过 | Vue 类型检查与 Vite 构建；保留原有大 chunk 提示 |
| 前端组件验证 | 18 项通过 | 真实 Vue 组件、模拟 API、自定义渲染器；并非浏览器端到端 |
| 本地 HTTP 验收 | 13 项通过 | 真实登录/JWT、GET、406、422、跨用户404、无效请求不落消息 |

已覆盖：成功待确认、需求澄清、三个非 READY 分支、模型编造 ID、模型不可用、合并 assumptions 超过契约限制、数据库保存失败回滚、独立失败记录、SSE 输出与发送失败不破坏持久状态。

**尚未完成：最新草稿链路的真实外部模型请求、真实网络 SSE 中断和浏览器刷新恢复的端到端联调。**不能用模拟模型或组件测试替代这项结论。

外部模型联调的既有约束：当前配置目的地主机为 `api.q.ibrain-us.cn`，模型名 `deepseek-v4.1-flash`。此前自动审批拒绝向该目的地发送训练/健康上下文，原因是缺少明确授权；随后已使用本地模拟模型完成替代验收。用户后来“直接完成”指目录修正，不构成新的第三方发送授权。后续真实联调需要先取得这项明确授权，不能换 curl、脚本或通过后端间接绕过拒绝。本文不包含任何密钥、令牌或密码。

复现后端回归（在 `/Volumes/ORICO/project/SpringAI/smart_gym` 执行）：

```bash
mvn -o -Dtest='com.jaxon.smart_gym.agent.**.*Tests' test
```

隔离 MySQL 用例需要 Docker。Docker 不可用时部分测试可能跳过，应检查 Skipped，不能只看 BUILD SUCCESS。沙箱内曾遇到 Docker 和 Mockito 进程附加限制，通过正式审批后执行同一测试命令才得到完整结果。

复现前端构建（在 `/Volumes/ORICO/project/SpringAI/smart-gym-web` 执行）：

```bash
npm run build
```

现有验收文档保留了首次 V17 验收的历史数字和问题，阅读时以其文首更新说明及文末 V18 章节为准。不要将残留 surefire XML 的历史报告直接累加；最新 Maven 实际结果为 150 项。

## 7. 下一步计划

按单人学习与实现安排，下表只是参考工作量，不含环境等待；每次推进一个小阶段。

| 顺序 | 工作 | 完成标准 | 参考工作量 |
| --- | --- | --- | --- |
| 1 | 补齐当前阶段的真实模型与浏览器联调 | 明确授权后用独立测试账号和虚构档案生成草稿；检查待确认数据库结果、完整预览、刷新与断线 GET 恢复 | 半天至1天 |
| 2 | 确认/拒绝闭环，含重复确认和并发控制 | 接受后只创建一份正式训练计划并记录资源；拒绝不创建；越权、过期、重复请求、并发与事务失败均有验收 | 2至3天 |
| 3 | 补齐通用幂等、序号并发与过期处置 | 同一 clientMessageId 复用同一 Run；同会话序号可靠分配；过期规则与状态查询一致 | 1至2天 |
| 4 | 引入首个只读 Tool Calling | 模型可按需读取真实数据，工具参数及用户边界可信，可观察并处理工具失败 | 1至2天 |
| 5 | 引入 Spring AI ChatMemory | 与现有历史加载职责清晰，按用户和会话隔离，无重复消息及跨用户串话 | 1至2天 |
| 6 | 分期扩展饮食、动作覆盖、RAG和长期记忆 | 各自定义契约、验证和验收；不一次接入所有能力 | 单独拆期 |

第 1 项暂时受外部发送授权影响时，可以先分析第 2 项的现有服务与契约。

### 下一项开发建议：确认/拒绝

先阅读已有正式训练计划的 Service、表结构和接口，确认草稿如何映射到现有领域，复用现有校验和保存逻辑。

接口文档和前端现有约定为同一入口：

```http
POST /api/v1/agent/runs/{runId}/confirm
```

通过 `accepted` 区分确认/拒绝，现有请求还有 `draftType` 和可选 `comment`。后端必须以保存的草稿及类型为准，检查用户归属、待确认状态、过期时间与最终校验。确认的正式资源写入、资源关联和 Run/确认状态更新需要原子完成；同时处理幂等键、重复确认及竞争请求。此处是下一阶段方案，尚未实现。

后端验收通过再开放前端按钮。反馈接口 `/api/v1/agent/conversations/{conversationId}/feedback` 也仍待实现，可稍后安排。

### Tool、Memory 和 RAG 当前到底是什么状态

- ChatClient：已经接入，不需要从头再做。
- 短期上下文：已有主动加载近期会话历史；尚不是完整的 Spring AI ChatMemory Advisor 接入。
- Tool Calling：尚未接入模型自主工具调用循环；现有候选加载由 Java 编排器主动调用。
- 长期记忆与 RAG：尚未完成；依赖包存在不等于功能完成。
- idempotency_record、agent_tool_call、audit_log：已有表结构，不等于所有业务均已使用。
- clientMessageId：已有部分消息重复检查，不等于整个请求复用同一个 Run 的幂等闭环。

## 8. 新窗口定位文件

先读以下文档：

1. 本交接文档：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/agent-development-handoff-2026-11-12.md`。
2. 阶段验收：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/acceptance/agent-workout-draft-acceptance-2026-11-12.md`。
3. 候选规则：`/Volumes/ORICO/project/SpringAI/smart_gym/docs/workout-candidate-selection.md`。
4. 总方案：`/Volumes/ORICO/project/SpringAI/SmartGym-Copilot-项目完整方案.md`。
5. 接口文档：`/Volumes/ORICO/project/SpringAI/SmartGym-Copilot-接口文档.md`，其中含规划接口，需和 Controller 区分。

后端公共前缀：`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/java/com/jaxon/smart_gym/agent/internal/`。

| 部分 | 前缀下的文件 |
| --- | --- |
| HTTP 与 SSE | `controller/AgentController.java`、`service/AgentStreamService.java`、`service/AgentRunEventSink.java` |
| 主编排与事务 | `service/AgentRunOrchestrator.java`、`service/AgentRunTransactionService.java`、`service/AgentRunService.java` |
| 模型接入 | `config/AgentModelConfig.java`、`gateway/AgentModelGateway.java`、`gateway/SpringAiAgentModelGateway.java`、`gateway/AgentModelErrors.java` |
| 历史与上下文 | `service/AgentConversationHistoryLoader.java`、`context/DefaultHealthCoachContextLoader.java` |
| 意图 | `prompt/AgentIntentPromptBuilder.java`、`service/AgentIntentClassifier.java` |
| 训练草稿 | `service/WorkoutPlanRequirementsResolver.java`、`service/WorkoutExerciseCandidateLoader.java`、`prompt/WorkoutPlanPromptBuilder.java`、`service/WorkoutPlanDraftGenerator.java`、`service/WorkoutPlanDraftValidator.java` |

重点测试位于 `/Volumes/ORICO/project/SpringAI/smart_gym/src/test/java/com/jaxon/smart_gym/agent/`，可按类名查找：`AgentWorkoutDraftFlowIntegrationTests`、`InitialAgentExerciseCatalogIntegrationTests`、`WorkoutExerciseCandidateIntegrationTests`。

前端重点文件：

- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/views/agent-chat/index.vue`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/utils/agent-stream.ts`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/types/api/agent.ts`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/api/agent.ts`
- `/Volumes/ORICO/project/SpringAI/smart-gym-web/src/constants/errorMessages.ts`

`/private/tmp` 中的日志和临时验收脚本可能被清理，不应作为唯一交接依据；不要输出任何临时凭据文件。

## 9. 新窗口可复制的启动提示

```text
继续 SmartGym Copilot 的 Agent 开发。项目目录是 /Volumes/ORICO/project/SpringAI。

请先阅读：
/Volumes/ORICO/project/SpringAI/smart_gym/docs/agent-development-handoff-2026-11-12.md
以及其中引用的阶段验收、候选筛选规则和接口文档，再核对当前代码与 Git 状态。

目前 ChatClient、意图分类、训练草稿生成/校验、待确认保存、SSE预览和前端恢复已完成。最新回归150项通过；V18已应用，本地有3个可编排动作。确认/拒绝后保存正式计划还未实现，前端确认按钮保持关闭。最新真实外部模型到浏览器的端到端验收仍未完成，外部模型发送存在既有审批约束，请按交接文档处理。

我以学习为主，请先分析确认/拒绝闭环：如何复用现有正式训练计划服务、设计事务和幂等/并发、处理过期和重复确认、安排验收。先讲清楚并分步输出实现，除非我明确要求直接完成，否则不要替我修改业务文件。保留现有未提交修改，不要重复建设已完成组件。
```
