# 会话级训练任务状态：测试与验收

日期：2026-11-23（Asia/Shanghai）。对应本阶段会话级训练任务状态、结构化需求记忆实现后的自动化验收。

## 验收结果

本轮后端自动化验收通过。最终完整回归于 **2026-11-23 15:13:58 +08:00** 结束，用时 **2 分 32 秒**。结果由本次 Maven 执行日志统计，并逐类核对 Surefire XML，未混入旧执行记录。

| 范围 | 测试类 | 用例 | 失败 | 错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 本阶段新增测试类 | 5 | 129 | 0 | 0 | 0 |
| 本阶段相关专项（完整回归中的 9 类子集） | 9 | 239 | 0 | 0 | 0 |
| 完整相关后端回归 | 59 | 1253 | 0 | 0 | 0 |

三行有包含关系，不能相加。专项先独立执行过 238 项；补充 V24 表结构用例后，最终 239 项专项结果取自上述同一次完整回归。

本轮没有发现需要修改业务实现的问题。首轮完整回归的 4 处失败均为旧测试将最新迁移版本固定为 V23；更新测试断言后，1253 项全部通过。

## 新增测试代码

测试目录：`/Volumes/ORICO/project/SpringAI/smart_gym/src/test/java/com/jaxon/smart_gym/agent/internal/`。

| 测试文件 | 用例数 | 重点 |
| --- | ---: | --- |
| `model/WorkoutTaskStateTests.java` | 22 | Jackson 3 与结构化输出转换；schema；绝对日期；字段来源；状态一致性；不可变集合；可信上下文 |
| `service/WorkoutTaskStatePolicyTests.java` | 28 | 七种字段的保留、覆盖、歧义阻断及来源更新；星期与天数联动；RESTART |
| `service/WorkoutTaskRequirementsResolverTests.java` | 32 | 脱离长历史合并需求；档案和默认值不沉淀为明确事实；相对日期只解析一次；澄清与重开任务 |
| `prompt/WorkoutTaskPromptTests.java` | 4 | 统一历史快照；轻量任务提示；当前问题独立传入；旧重载兼容 |
| `service/WorkoutTaskStateIntegrationTests.java` | 43 | Flyway V24、真实 MySQL 查询、编排、发布事务、并发冲突、租约、归属与损坏状态 |

五个新测试类共 **129 项**，另新增共享合成数据工具 `service/WorkoutTaskTestFixtures.java`。

已有 `AgentOnDemandContextOrchestratorTests` 增加 3 项：读取状态失败的节点定位、可信 Context/Update 透传、状态加载审计阶段失租保护。该类现为 39 项。相较 2026-11-22 的 1121 项完整相关回归，本阶段共增加 132 项。

## 关键场景与通过标准

### 需求合并与模型边界

- 前一轮“减脂、徒手、最多 30 分钟”在历史窗口截断、插入普通营养问答后仍有效；当前只补“每周三天”时沿用明确条件。
- 当前未提及的字段保留旧值；明确修改覆盖旧值；当前标为 unresolved 的字段清除旧值，并阻止档案或默认值补回。
- 修改星期时，清除旧的每周天数及其来源；后续空补丁不会恢复旧天数；当前星期与天数冲突则继续澄清。
- 健康档案和默认值可以参与本轮解析，但不会写成用户明确需求。旧历史不会在首次接入时自动迁移成任务事实。
- 相对日期首次规范化为 ISO 日期；跨日继续对话时保持已保存日期；已经过去的日期需澄清。
- RESTART 创建新 taskId、清理旧条件与旧提问；会话快照版本继续递增。
- 需求模型仅返回当前 Extraction；分类获得轻量任务提示；草稿生成只收到权威 requirements，其 history 为空。

分类与抽取使用本地替身；这些用例验证提示词组成、结构化结果校验及 Java 编排行为，不代表已测出真实模型的意图识别或抽取准确率。

### 快照可见性与幂等

- 以请求消息为锚，读取 `published_sequence_no < anchor` 的最新可见快照；不能按源请求序号提前看到后来发布的状态。
- 有更晚但不可见的快照时，仍选中较早可见版本。
- 普通知识问答不加载健康档案、不新增训练状态版本。轻量会话任务状态查询仍按当前实现执行。
- 同一 `clientMessageId` 重放，复用原 Run/回复，不再次调用模型、不新增快照。
- 状态读取使用短只读事务；实际 mapper 查询不带 `FOR UPDATE`。模型和健康档案替身回调均断言不持有数据库事务。

### 并发、事务与失败

- 两个真实并行完成事务竞争同一会话时，只有一个成功发布；另一个返回 `AGENT_WORKOUT_TASK_CONFLICT`，无多余 ASSISTANT 消息。
- 先启动旧的一致性读快照，再由另一事务提交新版本，旧事务仍须通过 `FOR UPDATE` 看见最新头部并拒绝旧版本提交。该场景在 MySQL REPEATABLE READ 下执行。
- 在快照插入、最终 Run 状态切换、状态审计写入三个位置用数据库触发器注入失败，分别验证草稿路径和澄清路径的消息、草稿、状态及任务成功终态一起回滚。
- 澄清保存失败不得发送已回滚的 token。后续一轮生成或保存失败，不改写或删除上一轮已提交快照。
- 候选动作不可用时仍可随普通回复保存已解析条件；失效租约不能发布状态或回复。
- `publish()` 必须加入已有事务；错误用户、会话、Run、消息锚点和序号不能通过伪造 Context 发布。

### 数据库与损坏数据

- V1～V24 迁移在隔离 MySQL 8.4 中实际执行；检查三个唯一索引和可见性查询索引的列顺序。
- 实际尝试写入零版本、非递增发布序号、数组 JSON，数据库 CHECK 约束拒绝写入。
- 其他用户、其他会话、归档会话、错误消息角色或绑定、零序号等锚点均拒绝读取。
- 不支持的 schema、损坏结构和超过 16 KiB 的快照在分类、档案读取之前失败。

## 旧测试适配

本轮适配了新增的 JsonMapper 构造参数、三参数分类方法、resolveTask、带 Update 的完成方法、编排器构造参数及真实状态 Store 的测试注入。

四个旧集成测试仍将最新迁移版本固定为 V23，已同步为 V24：`AgentConfirmationIntegrationTests`、`AgentMessageIdempotencyIntegrationTests`、`AgentTaskReliabilityIntegrationTests`、`HealthProfileLockIntegrationTests`。同时保留原有索引、事务代理及功能断言。

首轮失败还包含两处测试适配问题：普通问答原断言禁止与新状态 Store 交互，现改为检查一次轻量状态读取并继续禁止健康档案加载；已有 resolver Answer 重设桩时收到 Mockito 的空匹配器参数，改为 `doAnswer`。未因此修改业务实现。

## 复跑命令

环境需具备 Java 21、离线 Maven 依赖缓存和可用 Docker。测试 JVM 需要允许 Mockito 测试代理附加。

专项测试（9 个测试类）：

```bash
cd /Volumes/ORICO/project/SpringAI
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=WorkoutTaskStateTests,WorkoutTaskStatePolicyTests,WorkoutTaskRequirementsResolverTests,WorkoutTaskPromptTests,WorkoutTaskStateIntegrationTests,AgentOnDemandContextOrchestratorTests,AgentWorkoutDraftFlowIntegrationTests,AgentOnDemandPromptTests,AgentIntentContextRequirementTests' test
```

完整相关回归：

```bash
cd /Volumes/ORICO/project/SpringAI
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

## 证据、修改范围与验收边界

- 最终完整回归日志：`/tmp/smartgym-task-state-regression-20261123.log`。
- 首轮完整回归日志（保留 4 处旧迁移版本断言失败证据）：`/tmp/smartgym-task-state-regression-initial-20261123.log`。
- 独立专项日志：`/tmp/smartgym-task-state-focused-20261123.log`（238 项，为新增表结构用例前的执行）。
- 逐类统计及 XML 核对结果：`/tmp/smartgym-task-state-test-results-20261123.json`。
- 修改前文件 SHA-256 基线：`/tmp/smartgym-task-state-baseline-20261123.json`。
- 最终保留性核对：`/tmp/smartgym-task-state-preservation-20261123.json`。

修改前保存了 486 个已有文件的 SHA-256。本轮只修改 9 个已有测试/测试配置文件，新增 5 个测试类、1 个共享测试工具和本验收记录。未删除任何已有文件；业务源码、配置、SQL 迁移、接口文档、前端与其他已有文件的哈希保持不变。

验收使用临时 Testcontainers 数据库、合成用户和本地模型替身，没有访问开发数据库、调用已启动后端的 Agent 接口或向第三方模型发送数据。本轮不包含真实外部模型到浏览器的端到端验收，也未重新运行前端测试及构建。

建议学习顺序：先读 Policy 测试理解字段合并规则，再读 Resolver 测试理解抽取与业务解析的边界，最后读 Integration 测试理解发布可见性、并发和事务回滚。
