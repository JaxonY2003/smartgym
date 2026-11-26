# 统一会话历史窗口：测试与验收

日期：2026-11-22（Asia/Shanghai）。对应用户完成本阶段第 1～8 步后，补齐测试适配、新增用例并执行验收。

## 验收结果

本轮后端自动化验收通过。被测链路使用真实 Spring 事务、MyBatis、Flyway 与 Testcontainers MySQL 8.4；模型通过本地替身提供响应。完整相关回归继续覆盖既有工具调用、训练草稿、确认保存、消息幂等及任务租约。

| 检查 | 测试类 | 通过 | 失败 | 错误 | 跳过 | 完成时间 |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| 历史窗口专项 | 9 | 213 | 0 | 0 | 0 | 2026-11-22 23:13:48 +08:00 |
| 完整相关后端回归 | 54 | 1121 | 0 | 0 | 0 | 2026-11-22 23:16:56 +08:00 |

完整回归用时 2 分 32 秒。专项是完整回归的子集，不能相加。相比上一阶段 `agent-fitness-profile-tools-acceptance-2026-11-22.md` 记录的 1043 项，本轮增加 78 项：四个新增测试类共 73 项，两个已有测试类增加 5 项。

本轮测试未发现需要修改业务源码的问题；修正内容均在测试或验收文档中。

## 新增测试

测试路径以 `src/test/java/com/jaxon/smart_gym/agent/internal/` 为起点。

| 测试类 | 用例数 | 验收重点 |
| --- | ---: | --- |
| `service/AgentHistoryWindowPolicyTests.java` | 36 | 配置边界；完整轮次；按最近完成优先选择，再恢复全局序号顺序；跨 Run 交错；消息与字符预算；预算恰好用完的标志；遇超限轮次停止；无效及不完整数据；探测行不参与配对；输入保护与不可变快照 |
| `model/AgentHistoryWindowTests.java` | 10 | 空窗口；防御性复制；候选与舍弃数量；UTF-16 长度；非法角色、空正文及不合法计数 |
| `prompt/AgentHistoryPromptWindowTests.java` | 4 | 两个训练 Prompt 都完整保留 26 条已选历史；顺序与角色一致；JSON 历史只注入一次；当前问题只出现一次；保留必要的无效消息过滤 |
| `service/AgentConversationHistoryLoaderIntegrationTests.java` | 23 | 真实 SQL 的请求锚点、用户与会话隔离、角色过滤、有限扫描、配置预算、只读事务、超时及查询字段范围 |

真实数据库读取测试采用单独的合成用户和临时库，配置 `max-messages=4`、`max-characters=40`、`candidate-limit=8`，使预算边界可以直接验收。

## 已有测试适配与扩展

- `AgentOnDemandContextOrchestratorTests`：改用四参数 `loadWindow()` 与 `AgentHistoryWindow`；验证加载时传入当前 Run；`contextLoaded()` 接收同一窗口对象；沿用失租保护。增加历史读取失败时停在 `LOAD_CONTEXT`、不调用分类或问答模型的用例。当前共 36 项。
- `AgentOnDemandContextIntegrationTests`：注册真实窗口策略，适配 `LOAD_CONTEXT` 的八个审计字段。增加消息预算、字符预算、候选扫描预算三种实际落库验收，以及当前 Run 锚点、跨阶段快照与幂等重放验收。当前共 20 项。
- `AgentQaToolFlowIntegrationTests`：注册窗口策略，继续验证真实工具调用链。当前共 21 项。
- `AgentWorkoutDraftFlowIntegrationTests`：模拟历史加载器返回空窗口，继续运行草稿生成、验证、保存与失败路径。当前共 15 项。
- `AgentTaskReliabilityIntegrationTests`：适配 `contextLoaded()` 新参数，继续验证任务及失租写入保护。当前共 48 项。

## 关键验收场景

### 1. 当前请求的历史边界

先完成一轮历史问答，再创建当前请求 A，然后让后发请求 B 完整结束。实际执行 A 时，分类与问答只能看到 A 请求序号之前的完整问答，不能看到 B。

B 必须同时有 USER 和 ASSISTANT 消息。只放入一个未完成的 B 会被完整轮次策略过滤，无法证明 SQL 的锚点约束生效。

另有用例验证：某个旧请求的 USER 在 A 之前，但 ASSISTANT 在 A 之后，整轮仍不能进入 A 的历史；创建时间被反转也不能改变按序号决定的边界。

### 2. 跨阶段复用同一份快照

真实编排用例在分类完成时修改已存历史正文，问答仍收到分类时选定的原始快照。分类和问答中的当前问题均独立传入，不复制进历史。使用相同 `clientMessageId` 重放完成的请求，不再次分类、生成或新增 `LOAD_CONTEXT` 步骤。

### 3. 完整轮次与预算

覆盖 USER A → USER B → ASSISTANT A 的交错情况，确保不会把 B 的问题与 A 的回答配对。只有同一 Run 下严格一问一答、内容及序号有效的轮次可进入窗口。

消息数和字符数按整轮计算。遇到最近或中间的超限轮次后停止，不跨过它寻找更早的小轮次。奇数消息上限不能拆开一轮；恰好到达上限但没有拒绝后续轮次时，不标记发生预算裁剪。

`candidateMessageCount` 是本次有限扫描中的候选数，包含随后被过滤的不完整或无效消息；它不代表整个会话的历史总量。额外读取的一条只用于设置 `candidateLimitReached`，不参与轮次配对，也不计入候选数。

`historyCharacterCount` 使用 Java `String.length()` 的 UTF-16 单位，包含原始空白；emoji 可占两个单位。这是文本预算，不能作为模型 Token 数展示或计费。

### 4. 真实 SQL 与事务边界

通过测试专用 MyBatis 拦截器观测实际执行的查询，验证：

- 每次正常读取仅发生会话归属检查、请求锚点、候选消息三次查询。
- 候选查询包含当前会话、`sequence_no < anchor`、USER/ASSISTANT 角色过滤和序号倒序。
- 小配置下实际 SQL 以 `LIMIT 9` 结束，即 `candidate-limit + 1`。
- 候选字段不包含 `content_json`、请求指纹及客户端消息 ID。
- 三次查询位于同一个 3 秒只读事务，不使用 `FOR UPDATE`；方法结束后事务资源释放。
- 反复读取不改变消息或会话状态；其他用户、其他会话、不匹配 Run/消息、ASSISTANT 锚点、零序号和归档会话均按 404 拒绝。

### 5. 审计字段及历史注入

`LOAD_CONTEXT.output_json` 精确包含以下八项：

```text
contextScope
historyMessageCount
historyCharacterCount
candidateMessageCount
discardedMessageCount
candidateLimitReached
messageLimitReached
characterLimitReached
```

三种实际裁剪场景验证了字段值与模型收到的窗口一致；该步骤输出不含历史正文、消息列表、用户 ID 或请求消息 ID。

训练条件提取与草稿生成的 Prompt 均把历史放在输入 JSON 中，同时令 `AgentPrompt.history()` 为空，避免网关再次注入。26 条历史用例验证下游不会重新截成 20 条。

## 复现命令

从项目根目录执行。依赖使用已缓存的 Maven 离线仓库；集成测试需要本机 Docker 可用。

专项：

```bash
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=AgentHistoryWindowPolicyTests,AgentHistoryWindowTests,AgentHistoryPromptWindowTests,AgentOnDemandContextOrchestratorTests,AgentConversationHistoryLoaderIntegrationTests,AgentOnDemandContextIntegrationTests,AgentQaToolFlowIntegrationTests,AgentWorkoutDraftFlowIntegrationTests,AgentTaskReliabilityIntegrationTests' test
```

完整相关回归：

```bash
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

执行环境为 Java 21、Maven 3.9.11。首次沙箱内运行受 Mockito 的 JVM 附加限制，后续通过正式沙箱外执行运行全部用例，没有跳过集成测试。补充用例首次运行时，修正了合成历史插入后未同步 `last_message_sequence` 的夹具问题，以及业务异常经过编排器重新封装后的断言方式。

## 证据与变更范围

- 最终专项日志：`/tmp/smartgym-history-window-focused-20261122.log`。
- 最终完整回归日志：`/tmp/smartgym-history-window-regression-20261122.log`。
- 从这两次执行日志提取并核对总数的结果：`/tmp/smartgym-history-window-test-results-20261122.json`。统计不累加旧 Surefire XML 或重复运行。
- 开始前 475 个已有非忽略文件的 SHA-256 基线：`/tmp/smartgym-history-window-before-20261122.json`。
- 最终文件保护比对：`/tmp/smartgym-history-window-preservation-20261122.json`。

本轮范围为四个新增测试类、五个已有测试文件的适配或扩展，以及本文。结束比对确认原有文件没有删除，业务源码、运行配置、迁移、前端及既有文档内容均保留。没有执行 Git 提交或重置。

本轮测试使用隔离数据库和本地模型替身，不访问开发数据库，也不向已启动的开发后端提交 Agent 消息。真实外部模型到浏览器的端到端验收仍是独立事项，继续遵守交接文档中的目的地及发送数据授权约束。本轮没有重新执行前端测试或构建，未将上一阶段的前端结果记为本轮验收结果。
