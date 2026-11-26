# 近期训练查询适配器验收记录（2026-11-20）

验收日期：2026-11-20，Asia/Shanghai。最终相关后端回归于 17:14:14 完成。

## 1. 结论与范围

**`RecentWorkoutQueryService` 查询适配器验收通过。** 最终专项 41 项通过；最终 Agent 相关回归 674 项通过，失败、错误、跳过均为 0。41 项已包含在 674 项中，不累加计数。

本次范围是用户已实现的查询适配器及其对真实 `WorkoutService.listSessions()` 的复用。它已经具备参数约束、按用户和已完成状态过滤、UTC 日期范围、分页和输出裁剪能力。当前尚未实现工具注册和模型选用该工具的链路，因此本结论不等于完整 Tool Calling 或真实模型端到端验收通过。

本轮仅扩展/新增测试和本文，没有修改业务源码、配置、数据库迁移或前端，也没有实现下一阶段业务功能。没有调用真实模型，没有通过本地 Agent HTTP 接口间接调用模型。集成测试使用独立 MySQL 容器，不读取应用开发数据库配置。

## 2. 测试文件与覆盖

### 2.1 单元测试：31 项执行通过

文件：`src/test/java/com/jaxon/smart_gym/agent/internal/tool/RecentWorkoutQueryServiceTests.java`。

用户原有 15 项基础测试先独立执行通过，保留原有测试并扩展至 31 项执行（含参数化用例）。通过手写 `WorkoutServiceStub` 检查真实调用参数和返回转换，不依赖模型。

| 验收点 | 核心断言 |
| --- | --- |
| 默认参数 | 默认最近 7 天、最多 5 条；一个参数为空不会覆盖另一个显式参数 |
| 范围约束 | 天数 1—30、条数 1—10；0、负数、越界及整数极值拒绝后不调用业务服务 |
| 可信上下文前置条件 | userId 缺失/非正数、基准日期缺失时拒绝执行 |
| 日期计算 | 包含基准当天，7 天向前减 6 天；跨年、闰年 2 月、平年 2 月正确 |
| 业务复用 | 传入指定用户、起止日期、`COMPLETED`、第一页、受限 pageSize |
| 分页与语义 | 保留 long 总数，实际返回数量正确，空结果和刚好满页不误标截断 |
| 返回字段 | Result 和 Item 的序列化字段白名单；Item 只包含 sessionId、startedAt、durationMinutes、totalVolumeKg |
| 值与异常 | null 和 0 不混淆；多次查询不同用户不残留身份；业务异常和数据库异常原样传播 |

字段裁剪测试使用带有训练备注、组备注、动作名、疼痛部位和反馈的输入，确认这些内容未进入摘要 JSON。

### 2.2 真实数据库集成测试：10 项通过

文件：`src/test/java/com/jaxon/smart_gym/agent/internal/tool/RecentWorkoutQueryIntegrationTests.java`。

使用 Testcontainers `mysql:8.4`，数据库 `recent_workout_query_test`，执行完整 V1—V23 Flyway 迁移；加载真实查询适配器、真实 WorkoutService、MyBatis-Plus 分页和 Spring 事务代理。测试配置显式连接容器，没有启动应用主配置。

| 用例 | 已验证行为 |
| --- | --- |
| 用户和状态过滤 | 只读指定用户的 COMPLETED；其他用户、IN_PROGRESS、CANCELLED、缺少 started_at 的记录均不混入 |
| UTC 日期边界 | 起始日 00:00:00 和结束日 23:59:59.999 包含，下一日 00:00:00 排除；返回时区为 UTC |
| 真实分页 | 限制 3 条时总数仍为 7；同时间戳按 id 倒序稳定取数 |
| 单日范围 | 只包含当天，排除相邻日 |
| 最大范围 | 30 天、10 条上限落实到真实查询和分页，总数及截断标记正确 |
| 缺失和零指标 | ended_at 缺失时 durationMinutes 为 null，零时长和零容量保留 |
| 空结果 | 本人无匹配记录时返回空列表，其他用户的数据不影响总数 |
| 事务代理 | 两层服务均为 AOP 代理；实际 MyBatis 查询发生在只读事务，连接存在不超过 3 秒的剩余事务预算，返回后事务释放 |
| 不产生写入 | 查询前后 12 张训练/Agent/审计相关表按主键排序的完整快照一致；MyBatis 拦截探针未观察到 update/insert/delete |
| 真实数据裁剪 | 数据库中确有疼痛信息、备注和训练反馈，序列化摘要仍不携带这些字段和自由文本 |

本类没有使用 `disabledWithoutDocker=true`，Docker 不可用时明确失败，避免把未执行数据库测试当成通过。

## 3. 最终命令与证据

在项目根目录执行；使用 Java 21 和本地 Maven，Maven 为离线模式。显式使用本机 IPv4 地址访问容器映射端口，保留 Testcontainers 的自动清理机制。

专项：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
  -f smart_gym/pom.xml \
  -Dtest=RecentWorkoutQueryServiceTests,RecentWorkoutQueryIntegrationTests test
```

最终专项日志：`/tmp/smartgym-recent-workout-focused-final-20261120.log`。

```text
Tests run: 41, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Finished at: 2026-11-20T17:10:41+08:00
```

Agent 相关后端回归：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
  -f smart_gym/pom.xml \
  '-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

最终回归日志：`/tmp/smartgym-recent-workout-agent-regression-verified-20261120.log`。

```text
Tests run: 674, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Total time: 01:50 min
Finished at: 2026-11-20T17:14:14+08:00
```

直接解析本次最终日志中的 32 个测试类结果，合计 674 项；未将此前运行残留的 Surefire XML 混入计数。汇总保存在 `/tmp/smartgym-recent-workout-regression-results-20261120.json`。回归包含当前查询适配器、任务与租约、消息幂等、训练草稿、确认与重验、健康状态锁、模型错误和超时等相关测试；不是整个项目所有模块的全量测试。

本轮没有前端变更，因此未重新执行前端测试或构建。

## 4. 验收期间处理的问题

1. 初始 Docker 未启动，31 项单元测试通过，但集成类初始化失败；启动本机已安装的 Docker Desktop 后才能执行数据库验收。该次运行不计为验收通过。
2. 首次数据库专项 41 项通过后，为使表快照比较确定化增加排序。第一次完整回归发现测试辅助代码错误：`agent_run_task` 的主键是 `run_id`，其余快照表为 `id`。已只在测试中修正排序字段。该次 674 项中 1 项错误，不计为通过。
3. 随后重跑遇到 Ryuk 在 `localhost` 映射端口连接失败，导致部分集成类未执行。改用进程级 `TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1` 后最终专项及完整回归均无跳过通过。没有关闭 Ryuk、降低断言或改成跳过数据库测试。

本轮开始前对 373 个现有源码、测试、前端及选定配置/文档文件记录了 SHA-256 基线：`/tmp/smartgym-recent-workout-before-20261120.json`。与最终状态对比，其中仅原有 `RecentWorkoutQueryServiceTests.java` 改变，无基线文件丢失；新的集成测试与本文是新增文件。未对既有未提交改动执行 reset、覆盖或提交。

## 5. 对当前实现的解读

- `query()` 接收的 trustedUserId 是内部调用契约。当前测试验证的是该 ID 被正确用于查询过滤，以及缺失值被拒绝；还没有验证模型工具入口如何取得经过认证且绑定当前 Run 的用户。
- `@Transactional(readOnly=true, timeout=3)` 已通过真实代理验证；这是事务/JDBC 执行预算，不等于 Java 方法在任何情况下都会被 3 秒强制中断，也不代表已经验证了卡死查询的取消行为。
- `WorkoutService.listSessions()` 会构造完整训练 DTO，并读取组记录和反馈。当前适配器减少的是最终提供给模型的字段，不是已经消除了底层相关查询。首版继续复用；有性能证据后再考虑专用投影查询。
- 数据库故障继续向上抛出，没有伪装成“近期没有训练”。下一阶段应在工具边界区分可修正参数错误、数据源故障与租约失效。

## 6. 下一步建议（设计，尚未实现）

建议按以下顺序小步推进，每一步先用本地测试验证，再接下一层。

### 6.1 可信执行上下文与租约门禁

拟新增 `AgentToolExecutionContext` 和一个独立的工具事务服务。上下文从现有 `AgentTaskExecution` 构造，包含 userId、runId、executionToken、referenceDateUtc；检查 lease 与 Run 的 userId/runId 一致，字段缺失时拒绝执行。基准日期取持久 Run 的 UTC createdAt 日期，保持同一 Run 在跨午夜恢复时的查询范围一致。不要使用模型参数、客户端日期或线程本地登录态作为该身份的替代来源。

上下文不进入 Prompt、返回 DTO、工具参数 schema 或普通日志；执行令牌不序列化，也不使用会输出令牌的默认 toString。

复用 `AgentExecutionGuard.lock(userId, runId, token)`，它已校验任务/Run 归属、RUNNING 状态、执行令牌和基于数据库时间的租约。该方法要求可写事务，且主动拒绝只读事务。因此拟采用：

```text
工具入口（无外层长事务）
  → 独立短可写事务：租约校验，预留调用额度/记录调用开始，提交释放锁
  → RecentWorkoutQueryService.query()：独立只读查询事务
  → 独立短可写事务：再次校验租约，记录已完成的脱敏摘要，提交
  → 才将查询摘要交回模型
```

事务服务通过另一个 Spring Bean 调用，建议 `REQUIRES_NEW` 并配置短 timeout；外层执行编排不包长事务，查询结束后才做结果复核。不能在 query 的只读事务里直接调用 guard，也不能让一笔写事务一直覆盖查询和模型请求。

查询期间如果令牌失效，后置校验拒绝发布本次结果；旧执行者不再写成功或失败状态，不覆盖新执行者。沿用任务扫描和心跳机制处理残留调用状态，不额外发明一套 Run 生命周期。

这一小步先不接真实模型：用普通 Java 调用覆盖合法执行、上下文不一致、过期/被替换令牌、查询期间租约丢失，以及前后短写事务和查询只读事务的边界。

### 6.2 薄工具包装与调用边界

拟新增 `RecentWorkoutTools`，工具名 `getRecentCompletedWorkouts`；模型参数只暴露可选的 Integer lookbackDays 和 limit，沿用当前默认值及范围校验。服务端执行上下文通过 `ToolContext` 注入，不作为普通可选模型参数。

方法形状应是：`getRecentCompletedWorkouts(Integer lookbackDays, Integer limit, ToolContext toolContext)`；方法体只提取可信上下文并交给上述执行门禁编排，查询仍复用现有适配器。

建议该 Run 最多允许 2 次工具调用尝试。应在参数转换/校验前的 ToolCallback 边界计数，以覆盖坏 JSON 和非法参数；使用框架现有调用限制，同时通过与 Run 绑定的持久记录保证任务恢复后预算不重置。不要在单例工具上保存当前用户或一个共享计数器。

`agent_tool_call` 已有表结构，可以复用记录调用状态、耗时和脱敏摘要。不要把 executionToken、完整训练反馈或原始数据库异常写入响应/事件。前端已有 tool_call 消费分支，后续按 running/success/failed 契约对接。

Spring AI 方法工具的异常会经过 ToolExecutionException 和异常处理器。必须让 AgentExecutionLostException 继续作为终止控制流向上传播，并让网关识别/保留它；不能被转换成可供模型继续回答的普通错误文本，也不能被通用模型错误翻译掩盖。

### 6.3 只在 FITNESS_QA 注册工具

拟在 AgentModelGateway 增加问答专用入口，再由 SpringAiAgentModelGateway 在该请求上注册本工具及 ToolContext。当前 generateStructured() 复用 stream()，意图识别和草稿也使用结构化生成，因此不要直接给共享 stream() 或全局 ChatClient 加默认工具。

Orchestrator 继续复用现有 FITNESS_QA 分支、token SSE、结果保存与任务执行机制。保留现有问答整体 2 分钟等待预算，不让每次工具调用重新获得一个独立完整的 2 分钟。

具体 API 已对照项目固定的 Spring AI 2.0.2 本地源码/接口核对，包括 @ToolParam(required=false)、ToolContext 的 schema 排除、每请求工具注册、工具异常处理和工具调用限制。当前官网显示 2.1.0，后续实现不能直接照搬其全部编排示例。

### 6.4 假模型闭环验收

使用项目版本的 Spring AI 和脚本化假 ChatModel 验证“请求工具 → 执行真实回调 → 模型接收工具结果 → 最终回答”。同时验证普通健身问题无需查询；缺失/伪造上下文失败；schema 只有两个可控参数；参数和坏 JSON 不绕过预算；数据源故障与空历史区分；前后任一租约校验失败均停止；结构化分类/训练草稿请求不携带工具。

全部本地验收通过后，真实模型联调仍需遵守最新交接的第三方外发授权约束。本文没有执行该步骤。
