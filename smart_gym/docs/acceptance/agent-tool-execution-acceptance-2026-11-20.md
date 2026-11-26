# Agent 工具执行上下文与租约门禁验收（2026-11-20）

验收日期：2026-11-20，Asia/Shanghai。最终相关后端回归于 21:59:52 完成。

## 1. 结论

**本阶段验收通过。** 用户新实现的 `AgentToolExecutionContext`、`AgentToolExecutionService`、`RecentWorkoutToolExecutor` 通过新增 63 项测试；包含上一阶段查询适配器的专项共 104 项通过；Agent 相关后端回归共 737 项通过。全部失败、错误和跳过均为 0。63 项包含在 104 项中，104 项包含在 737 项中，不重复累加。

本轮新增四个测试文件和本文，未修改任何已有文件。业务实现、配置、迁移、前端及已有未提交修改均保留。

已启动的应用后端未被调用。本阶段是内部服务和事务链路，验收直接加载真实业务 Bean、Mapper 与 Spring 事务代理，连接独立 Testcontainers MySQL；未使用开发库，未通过 Agent HTTP 接口间接触发真实模型，也未发送测试数据给模型服务。

## 2. 新增测试

| 文件 | 执行数 | 主要覆盖 |
| --- | ---: | --- |
| `src/test/java/com/jaxon/smart_gym/agent/internal/model/AgentToolExecutionContextTests.java` | 26 | 缺失/非法字段、Run 与租约归属一致性、持久 UTC 日期、不可变快照、令牌日志脱敏 |
| `src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentToolExecutionServiceTests.java` | 4 | 复用现有 Guard、空上下文拒绝、租约失效与数据库故障原样传播 |
| `src/test/java/com/jaxon/smart_gym/agent/internal/tool/RecentWorkoutToolExecutorTests.java` | 9 | 前置校验→查询→后置校验顺序、参数转发、异常短路、不返回失效结果、不同用户无上下文残留 |
| `src/test/java/com/jaxon/smart_gym/agent/internal/tool/AgentToolExecutionIntegrationTests.java` | 24 | 真实 Guard SQL、三个独立事务、前后租约失效、外层事务拒绝及暂停/恢复、只读和无业务写入 |

单元测试共 39 项执行，真实数据库集成测试共 24 项，合计新增 63 项。参数化测试按实际执行次数计数。

上一阶段 `RecentWorkoutQueryServiceTests` 的 31 项和 `RecentWorkoutQueryIntegrationTests` 的 10 项一并复验通过，专项合计 104 项。

## 3. 关键验收证据

### 3.1 上下文来源和日期

- 拒绝 execution、Run 或 lease 缺失，以及 userId 缺失、0、负数和 Long.MIN_VALUE。
- 拒绝 Run ID、租约 Run ID、令牌为 null、空串或空白。
- 拒绝 Run 与租约的 userId/runId 不一致、Run 用户缺失或创建时间缺失。
- 构造后修改原可变 Run，已建立上下文的用户、Run、令牌和日期不受影响。
- 从真实数据库重新加载 2024-02-29 创建的 Run，执行当天训练查询仍采用 2024-02-29，当前日期的训练记录不会移动查询基准日。
- toString 不输出真实执行令牌。该断言仅针对日志字符串，不代表该对象可安全作为任意序列化载荷；它仍应留在服务端执行上下文。

### 3.2 真实执行资格与身份隔离

使用真实任务/Run 记录与 `AgentExecutionGuard`，覆盖 14 类前置失效条件：租约过期、租约缺失、令牌替换、任务 READY/SUCCEEDED/FAILED、任务用户不符、Run 用户不符、Run COMPLETED/FAILED/WAITING_CONFIRMATION、任务缺失、伪造一致但不属于数据库执行者的上下文用户、不存在的 Run。

上述条件均抛出 AgentExecutionLostException，未执行任何训练查询，相关表快照不变。说明上下文对象的一致性检查没有代替数据库执行资格校验。

### 3.3 查询期间执行权变化

MyBatis 测试探针在真实训练查询期间，通过独立自动提交 JDBC 连接模拟其他执行者更新数据库。覆盖：

1. 替换 execution_token；
2. 将租约改为已过期；
3. 将 Run 终结为 COMPLETED；
4. 将任务终结为 FAILED。

独立连接设置 2 秒语句预算；能完成更新，验证前置校验锁已在训练查询前释放。训练查询实际执行后，第二次 Guard 校验抛出 AgentExecutionLostException，执行器不返回摘要；数据库中新的令牌或终态保持不变。

测试未使用 sleep 猜测租约到期，也未通过修改业务实现来触发竞态。

### 3.4 事务边界

集成测试中的 Executor 拦截探针读取实际 ConnectionHolder、事务活跃标记、只读标记和剩余预算；没有修改被测 SQL。

成功路径确认：

```text
独立可写事务 A：锁任务 → 验证数据库租约时间 → 锁 Run
独立只读事务 B：真实 WorkoutService 查询
独立可写事务 C：锁任务 → 验证数据库租约时间 → 锁 Run
```

- 执行器、门禁服务、查询适配器和 Guard 均为真实 Spring AOP 代理。
- A/B/C 使用三个不同事务资源，实际查询的事务剩余预算均在 (0, 3000] 毫秒。
- 训练查询全部发生在只读事务，门禁发生在可写事务；返回或异常后无残留事务资源。
- 已有事务中调用执行器，被 NEVER 在数据库工作前拒绝。
- 单独调用门禁服务时，REQUIRES_NEW 暂停外层只读事务，内部使用独立可写事务；完成后恢复同一个外层事务资源及只读标记。
- 13 张训练、Run、任务、消息、步骤、调用审计等相关表，正常查询前后完整有序快照一致；业务路径未观察到 MyBatis 更新语句。

这里验证的是事务/JDBC 预算配置及正常执行时的边界，不宣称已经验证卡死 SQL 的硬取消或整个工具方法必定在 3 秒内结束。

### 3.5 异常与空结果

- 前置租约检查失败时，不调用查询。
- 查询的业务或数据库异常原样传播，不误返回空结果；不进入成功后置检查。
- 后置检查发生租约失效或数据库故障时，不返回已读取的结果。
- 本人没有训练记录时，两次租约检查都执行，返回合法空结果。
- 非法查询范围保留 VALIDATION_ERROR，释放事务资源。

## 4. 复现命令与日志

项目根目录运行，使用 Java 21、本地 Maven 离线依赖和本机 IPv4 的 Docker 端口。测试配置显式连接容器 `agent_tool_execution_test`，执行完整 V1—V23 迁移，不加载应用主配置。新集成测试未配置 `disabledWithoutDocker=true`，避免缺少 Docker 时静默跳过。

专项：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
  -f smart_gym/pom.xml \
  -Dtest=AgentToolExecutionContextTests,AgentToolExecutionServiceTests,RecentWorkoutToolExecutorTests,AgentToolExecutionIntegrationTests,RecentWorkoutQueryServiceTests,RecentWorkoutQueryIntegrationTests test
```

日志：`/tmp/smartgym-tool-execution-focused-20261120.log`。

```text
Tests run: 104, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Finished at: 2026-11-20T21:56:15+08:00
```

相关后端回归：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
  -f smart_gym/pom.xml \
  '-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

日志：`/tmp/smartgym-tool-execution-regression-20261120.log`。

```text
Tests run: 737, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Total time: 01:56 min
Finished at: 2026-11-20T21:59:52+08:00
```

计数从本次日志中的测试类执行结果汇总，并与本次总结果核对，没有累加旧 Surefire XML。机器可读结果：`/tmp/smartgym-tool-execution-test-results-20261120.json`。这是 Agent 相关回归，不是所有业务模块的全量测试。

## 5. 修改保留与范围边界

开始前记录 415 个现有源码、测试、前端、配置及文档文件的 SHA-256：`/tmp/smartgym-tool-execution-before-20261120.json`。完成后无既有文件内容变化或丢失。仅新增本文和上述四个测试类，未重置、覆盖或提交任何用户已有改动。

本次没有前端变更，未重跑前端测试或构建。尚未新增 @Tool、调用次数预算、agent_tool_call 持久化、问答专用网关或假模型工具闭环；本验收也不覆盖这些后续能力。完整真实模型端到端联调仍受交接文档的外发授权约束。

通过本阶段后，可继续实现薄工具包装、受控参数 schema 和每请求 ToolContext 传递，再分步加入预算/审计与 FITNESS_QA 专用注册。后置门禁不取代后续 Run 完成/失败持久化已有的执行令牌校验。
