# Agent 按需加载健康上下文验收记录

验收日期：2026-11-21（Asia/Shanghai）。

结论：当前实现通过本地后端自动化验收。新增专项 84 项通过；随后 Agent 相关回归 833 项通过，均为 0 失败、0 异常、0 跳过。833 项已包含新增的 84 项，不能相加计算。本次仅新增四个测试类和本文，未修改业务实现、现有测试、接口文档或前端。

## 1. 验收范围与依据

本次针对“通用问答也预加载用户健康资料”的优化，核对当前代码和以下材料：

- `agent-development-handoff-2026-11-20.md`。
- `agent-recent-workout-query-acceptance-2026-11-20.md`。
- `agent-tool-execution-acceptance-2026-11-20.md`。
- 根目录 `SmartGym-Copilot-接口文档.md` 的 Agent 消息、SSE、Run 恢复和确认约定。

当前流程为：轻量参数校验、会话历史读取 → 现有意图分类同时判断 `qaContextRequirement` → 保存分类结果 → 按分支加载健康资料 → 问答、训练计划、澄清或能力提示。

分类阶段不使用健康上下文。`FITNESS_QA + NONE` 跳过健康资料；`FITNESS_QA + USER_DATA` 及 `WORKOUT_PLAN` 加载健康资料。任务澄清和当前未开放的饮食能力提示跳过健康资料。历史消息、可信执行身份、任务租约仍参与原有流程。

## 2. 新增测试

路径均相对于后端目录 `smart_gym/`。

| 测试类 | 用例数 | 主要覆盖 |
| --- | ---: | --- |
| `src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentIntentContextRequirementTests.java` | 37 | 合法/非法分类字段组合、单次分类调用、Spring AI 真实结构化转换器、四字段 schema、旧 JSON 缺字段、未知枚举值 |
| `src/test/java/com/jaxon/smart_gym/agent/internal/prompt/AgentOnDemandPromptTests.java` | 5 | 无资料问答提示词、已有资料格式化、后续请求隔离、有效历史筛选、所有 JSON 示例与真实分类校验器兼容 |
| `src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentOnDemandContextOrchestratorTests.java` | 28 | 路由与调用顺序、零读取/单次读取、训练条件澄清、饮食能力提示、SSE 状态、跨请求隔离、日期/时区、防止失租后写入、失败阶段 |
| `src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentOnDemandContextIntegrationTests.java` | 14 | 实际历史读取、分类校验、事务、MyBatis、MySQL、步骤 JSON、Run/任务终态、消息幂等及真实租约过期 |
| 合计 | 84 | 模型和健康资料均为替身；集成测试实际运行隔离 MySQL |

提示词检查用于发现规则或示例的契约回退，不代表已验证真实模型的语义判断能力。

## 3. 关键验收结果

### 3.1 通用问答

- 分类为 `FITNESS_QA + NONE` 后，`HealthCoachContextLoader` 的调用数为 0。
- 即使健康资料加载器配置为抛错，通用问答仍正常完成。
- 问答 Prompt 保留当前消息和会话历史，`context` 为 null，不拼接健康资料块、未知身体字段或“暂无可用的健康上下文”。
- SSE 不出现 `load_health_context`，仍正常输出回复和保存状态。
- 分类只调用现有结构化入口一次，问答调用流式入口一次；没有新增独立的数据需求分类模型调用。
- 在没有 `member_profile` 的隔离测试用户下，通用问答仍保存助手消息，Run 为 `COMPLETED`，任务为 `SUCCEEDED`。

### 3.2 个人化问答与训练计划

- `FITNESS_QA + USER_DATA` 先提交分类结果，再按可信用户 ID、目标日期及合法时区加载一次健康资料。
- 加载得到的实际上下文传入问答 Prompt；当前消息及历史不丢失。
- 先执行一次通用问答，再发送个人化追问时，真实历史读取到前一轮用户和助手两条消息。
- 同一编排器连续处理通用、个人化、其他用户通用请求时，没有上下文残留。
- `WORKOUT_PLAN` 仍先加载健康资料再解析训练条件；缺参数时继续走训练条件澄清。已有完整训练草稿、确认保存和持久任务测试纳入 833 项回归。

### 3.3 分类与其他分支

- 两种合法问答数据需求都可通过分类校验和生产使用的 `BeanOutputConverter` 转换。
- `FITNESS_QA` 缺少 `qaContextRequirement` 会报 `AGENT_OUTPUT_INVALID`，不会默认为 `NONE`。
- 非问答意图和任务澄清携带问答数据需求会被拒绝；原有非法意图/澄清字段组合仍被拒绝。
- 结构化 schema 包含且仅包含四个属性，并包含 `NONE`、`USER_DATA`。
- 意图提示词的全部 JSON 示例都能通过实际转换器和分类校验器。
- 任务澄清、`MEAL_PLAN`、`WORKOUT_AND_MEAL_PLAN`、`MEAL_RECORD` 能正常保存对应回复，不读取健康资料，不进入问答生成。

### 3.4 步骤记录、失败与幂等

- `LOAD_CONTEXT` 成功输出只包含 `contextScope=HISTORY` 和 `historyMessageCount`。
- 通用问答不产生 `LOAD_HEALTH_CONTEXT` 步骤；需要健康资料时，该成功步骤只保存 `{"loaded":true}`，不保存健康资料全文。
- `INTENT_DETECTION` 保存新增的 `qaContextRequirement`。
- 健康资料返回 null 或抛异常时，失败记录归于 `LOAD_HEALTH_CONTEXT`，Run 和任务均为 `FAILED`，不保存助手回答，不继续调用问答模型。
- 通用问答生成空回复时，失败仍归于 `GENERATE_ANSWER`。
- 会话阶段、分类结果保存阶段、健康资料阶段失去租约后，执行立即退出，不继续回答或尝试追加失败写入。
- MySQL 测试实际将分类期间的任务租约置为过期，验证分类结果不能提交、健康资料不读取、助手消息不保存，随后由原有过期处理机制结束任务。
- `NONE` 和 `USER_DATA` 两种问答的重复消息均复用原 Run、助手消息及已保存结果，不再次分类或读取健康资料。

### 3.5 日期和时区的两层校验

- 正常提交入口先经过已有的 `AgentMessageRequestFingerprint`：非法日期或时区均返回 `VALIDATION_ERROR`，且不创建 Run、消息或任务，不调用模型和健康资料加载器。
- 已进入 `executeStarted` 的请求仍有防御性校验：非法日期为 `VALIDATION_ERROR`，非法时区为 `INVALID_TIMEZONE`，失败阶段为 `LOAD_CONTEXT`。
- 编排内部的缺省日期/时区行为、合法区域时区和偏移时区均有测试。正常 HTTP 提交仍受原有 DTO、指纹校验和任务快照约定约束；这些内部缺省测试不表示显式传入不完整 context 已成为合法 API 请求。

## 4. 实际执行结果

| 执行范围 | 测试类数 | 测试数 | 失败 | 异常 | 跳过 | 结束时间 |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| 新增按需加载专项 | 4 | 84 | 0 | 0 | 0 | 2026-11-21 12:04:49 +08:00 |
| Agent 相关后端回归 | 41 | 833 | 0 | 0 | 0 | 2026-11-21 12:08:05 +08:00 |

结果从各次 Maven 日志的本次测试类执行结果汇总，并与本次总结果核对，没有累计旧 Surefire XML 或叠加两次测试数。相关回归覆盖本次专项、现有 Agent 测试、健康档案锁、Agent 正式计划保存和全局异常处理；不是所有业务模块的全量测试。

执行环境：Java 21、离线 Maven、Testcontainers MySQL 8.4，使用当前项目依赖。Docker 与 Ryuk 正常运行，没有禁用容器测试、关闭 Ryuk 或通过跳过测试取得通过结果。初次沙箱执行受 Mockito JVM 附加机制限制，随后通过审批在沙箱外执行了上述两次成功测试。

专项复现命令，在项目根目录执行：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
-f smart_gym/pom.xml \
'-Dtest=AgentIntentContextRequirementTests,AgentOnDemandPromptTests,AgentOnDemandContextOrchestratorTests,AgentOnDemandContextIntegrationTests' test
```

相关回归命令：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o \
-f smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

本次日志与机器可读结果位于临时目录，之后可能被清理：

- `/tmp/smartgym-on-demand-context-focused-20261121.log`。
- `/tmp/smartgym-on-demand-context-regression-20261121.log`。
- `/tmp/smartgym-on-demand-context-test-results-20261121.json`。

日志中出现预期故障注入对应的 ERROR 堆栈，最终用例结果为通过。

## 5. 文件保留与覆盖边界

开始时记录了 438 个现有受版本管理或未跟踪且非忽略文件的 SHA-256，基线为 `/tmp/smartgym-on-demand-context-before-20261121.json`。完成后核对这些文件内容均未变化、未丢失。仅新增四个测试类和本文；未重置、覆盖或提交用户已有改动。

本次不调用真实外部模型，不向本地 Agent 发送会间接调用真实模型的请求，不读写开发业务数据库。隔离测试中只有合成消息和合成健康资料。没有前端变更，因此未重复运行前端测试或构建。

这些结果验证后端如何执行已给定或经转换校验的分类结果，包括资料读取次数和持久化行为；没有验证真实模型是否总能将“一个鸡蛋多少热量？”判为 `NONE`，也没有量化真实请求延迟。真实分类准确率、第三方网络链路和完整真实模型端到端仍需后续授权范围内的独立验收。本次未发现需要修改业务代码的阻塞问题。
