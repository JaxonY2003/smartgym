# Agent 工具调用记录：前端接入与验收

日期：2026-11-21（Asia/Shanghai）。本轮对应用户已实现后端第 1～9 步后的第 10、11 步：前端展示与恢复、测试代码及执行验收。

## 结果

本轮本地自动化验收通过。后端使用本地模型替身和 Testcontainers MySQL；浏览器使用真实生产构建页面和完整模拟 API。未请求真实外部模型，也未向正在运行的开发后端提交会触发模型的 Agent 消息。

| 检查 | 通过 | 失败 | 跳过 |
| --- | ---: | ---: | ---: |
| 后端完整相关回归 | 961 | 0 | 0 |
| 前端 Node 测试 | 165 | 0 | 0 |
| 新增调用记录浏览器验收 | 7 | 0 | 0 |
| 既有确认、恢复、工具错误浏览器回归 | 28 | 0 | 0 |
| vue-tsc 与 Vite 生产构建 | 通过 | — | — |

后端前次完整相关回归为 918 项，本轮为 961 项，增加 43 项。前端前次 146 项，本轮 165 项，增加 19 项。浏览器本轮共 35 项。后端聚焦测试是完整回归的子集，不能重复累加。

Vite 仍提示已有大于 500 kB 的构建分块；类型检查与构建均成功。

## 前端实现

涉及文件：

- `smart-gym-web/src/types/api/agent.ts`：运行详情增加可选 `toolCalls`，工具耗时允许 `null`，兼容旧响应。
- `smart-gym-web/src/views/agent-chat/index.vue`：SSE 与 GET 共用工具记录合并方法；展示中文工具名称、状态圆点、安全摘要和耗时；支持零毫秒；移动端摘要换行。
- `smart-gym-web/src/composables/useAgentRunRecovery.ts`：增加可选的 RUNNING 快照回调，在既有用户、会话、Run 归属校验通过后通知页面。

页面合并以当前 Run 和 `toolCallId` 为依据：

1. 首条工具事件可建立当前消息与 Run 的关联。
2. 相同调用的开始、完成和最终补发事件更新同一张卡片。
3. 同一 Run 的不同调用分别展示。
4. 不接受其他 Run 的工具事件或混入 GET 结果的其他 Run 记录。
5. 迟到的 `running` 不能覆盖已有 `success` 或 `failed`。
6. 在加载历史、恢复 RUNNING、恢复终态时复用同一套展示逻辑；没有草稿的 FITNESS_QA 也恢复工具记录。
7. 兼容响应中没有 `toolCalls` 的情况。
8. 会话切换、账号变化、登出、卸载或取消恢复后的迟到 GET 不更新当前页面。

RUNNING 快照沿用既有轮询机制，不新建第二套定时器。工具记录不会触发消息重新提交。

## 本轮使用的接口契约

`tool_call` SSE 的数据，以及 `GET /api/v1/agent/runs/{runId}` 响应 `data.toolCalls[]` 的元素，使用同一个 DTO：

```json
{
  "runId": "run_example",
  "toolCallId": "tool_example",
  "tool": "getRecentCompletedWorkouts",
  "status": "success",
  "durationMs": 0,
  "summary": "已查询 2026-11-15 至 2026-11-21（UTC）的已完成训练：共 2 条，返回 2 条"
}
```

`status` 为 `running`、`success`、`failed`。运行中或任务清理后的记录可以没有耗时，`durationMs` 为 `null`；数值 `0` 仍须展示。普通无工具问答返回空数组。前端对旧版本省略该字段的响应也可正常恢复。

当前工具展示名称为“近期训练记录”。未知名称保留服务端工具名作为回退。摘要使用文本插值渲染；浏览器验收显式验证带 HTML 标签的合成字符串不会成为 DOM 元素或执行脚本。

## 后端测试与必要修复

开始验收时，`AgentToolCall.java` 为零字节文件，导致编译失败。已补齐与现有 `agent_tool_call` 表、Mapper、Service 对应的实体字段和 MyBatis/Lombok 注解。没有增加迁移或重写用户已实现的业务流程。

既有测试按新代码适配：

- 执行器依赖从旧租约服务改为调用记录服务，断言开始、查询、结束的顺序。
- 工具和编排器 Mock 使用新增事件参数；默认天数与条数改为验证执行器复用的共享常量。
- 测试 Spring 配置注入真实调用记录服务；任务服务构造器增加工具 Mapper。
- 真实事务测试继续验证三段独立事务、读事务属性、超时和锁顺序；允许的写操作仅限调用记录表，并继续比较训练、任务及其他业务数据。
- 非法查询参数会记录失败，因此开始与结束均检查租约；预检查失败仍不新增调用记录。

主要新增或扩展用例：

| 测试类 | 本轮最终用例数 | 内容 |
| --- | ---: | --- |
| `AgentToolCallServiceTests`（新增） | 21 | 独立 ID、锁后写入、开始失败、条件更新、重复结束、Run 不匹配、非负耗时、固定失败摘要、摘要解析回退、归属参数、状态映射、事务声明 |
| `AgentTaskWorkerToolTraceTests`（新增） | 8 | `done/error` 前补发最终记录、读取失败时保留原错误、工具事件发送失败不影响终态、失租后恢复、关闭事件及 DTO 列表防修改 |
| `RecentWorkoutToolExecutorTests`（扩展） | 16 | 生命周期顺序、默认值、可信上下文、起止失租、参数失败、审计失败、异常优先级及 suppressed、SSE 发送失败、空结果引用、摘要字段白名单、用户隔离 |
| `AgentQaToolFlowIntegrationTests`（扩展） | 18 | 本地模型协议、真实网关/工具/查询/Run/任务/数据库闭环，以及调用记录与清理 |
| `AgentToolExecutionIntegrationTests`（适配） | 24 | 真实事务分离、租约变化、身份、只读查询与允许的审计写操作 |
| `RecentWorkoutToolsTests`（适配） | 12 | 注解回调、工具 schema、参数默认值、身份伪造、上下文不可变、非法 JSON、业务与租约异常 |
| `AgentQaToolCallingTests`（适配） | 22 | 原生 ChatClient/Advisor 工具循环、预算、路由、历史和异常 |
| `AgentOnDemandContextOrchestratorTests`（适配） | 35 | 既有按需加载分支、可信工具上下文及四参数网关 |

MySQL 闭环重点验证：

- running/success 事件回调执行时没有活动数据库事务，且能读到已提交的对应状态。
- 结果摘要包含总数、返回数、截断信息；存储结果摘要没有训练明细 `items`、sessionId 或 executionToken。
- 普通知识问答不生成调用记录，不进入工具模型。
- 重复消息重放不会新增工具调用。
- 非法参数保存 FAILED；超过调用上限后已成功的两次调用保留 SUCCESS。
- 工具成功后模型失败，不把已成功工具改成失败。
- 他人查询运行详情被拒绝，工具 Mapper 的归属过滤返回空结果；他人不能清理本人记录。
- 相同调用的重复结束更新失败，不覆盖已提交终态。
- 普通 Run 失败只中断 RUNNING；已有 SUCCESS/FAILED 保持原结果。
- 租约过期后旧执行者不能完成或失败写回；过期任务处理将 RUNNING 清理为 FAILED，重复过期处理不更改结果。
- Run 已终结但任务仍 READY 的恢复认领会清理遗留 RUNNING，不重新执行模型。

## 前端与浏览器验收

`tests/agent-message-page.test.mjs` 新增 12 项，实际执行页面 SFC 脚本，验证事件合并、零耗时、Run 隔离、三种历史状态、运行中恢复、终态防回退和旧响应兼容。

`tests/agent-run-recovery.test.mjs` 新增 7 项，验证 RUNNING 快照通知、终态处理、会话/用户/登录/卸载变化后的迟到响应、归属不符和回调取消恢复。

新增 `tests/agent-tool-calls.browser.mjs` 在真实构建页面验证 7 项：

1. 重复 SSE 与最终快照只显示一张卡片，首个工具事件绑定 Run，`0ms` 可见，并拒绝其他 Run 的事件。
2. 两次调用各自展示，失败补发使查询中卡片结束，错误正文使用安全文案。
3. 刷新历史恢复 COMPLETED 问答的工具记录。
4. 刷新历史恢复 FAILED 问答的工具记录。
5. GET RUNNING 快照立即显示调用进度；完成后停止轮询，不重复 POST。
6. 迟到 RUNNING 快照不能覆盖 SSE 已成功的调用。
7. 390px 窄屏长摘要可读，无水平溢出；HTML 内容按文本转义。

浏览器拦截全部请求：仅允许本机构建资源，API 全部模拟，未声明 API 或其他来源请求会被阻断并令测试失败。检查没有页面脚本异常、重复助手气泡或多余计划预览。

已查看桌面成功、桌面失败和窄屏长摘要截图。初次截图发现窄屏工具名与耗时被压成竖排，随后修复布局，并新增名称和耗时高度断言；最终 7 项再次通过。

## 复现命令

从项目根目录运行后端完整相关回归（Java 21、本机 Docker 可用、Maven 依赖已缓存）：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

本轮先执行过 `clean test-compile -DskipTests` 以清除旧 class 的影响，修复构造器及 Mock 后完成完整回归。

前端：

```sh
npm --prefix smart-gym-web test
npm --prefix smart-gym-web run build
npm --prefix smart-gym-web run preview -- --host 127.0.0.1 --port 4175 --strictPort
```

预览服务运行期间，在另一个终端执行：

```sh
SMARTGYM_WEB_URL=http://127.0.0.1:4175 \
SMARTGYM_PLAYWRIGHT_MODULE=/Users/yuanxuping/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs \
node --test --test-concurrency=1 \
smart-gym-web/tests/agent-tool-calls.browser.mjs \
smart-gym-web/tests/agent-confirmation.browser.mjs \
smart-gym-web/tests/agent-run-recovery.browser.mjs \
smart-gym-web/tests/agent-tool-errors.browser.mjs
```

如其他环境已安装 Playwright，可省略 `SMARTGYM_PLAYWRIGHT_MODULE`。本机 Chrome、Mockito 附加代理、Docker 及监听端口需要沙箱外权限；本次已通过工具审批执行。

## 证据与改动保留

本次会话的临时证据：

- 后端最终完整回归：`/tmp/smartgym-tool-trace-backend-20261121.log`，并有 `smart_gym/target/surefire-reports/TEST-*.xml`。
- 前端最终 Node 测试：`/tmp/smartgym-tool-trace-frontend-tests-20261121.log`。
- 最终构建：`/tmp/smartgym-tool-trace-build-20261121.log`。
- 最终新增浏览器验收：`/tmp/smartgym-tool-trace-browser-20261121.log`。
- 既有浏览器回归：`/tmp/smartgym-tool-trace-browser-regression-20261121.log`。
- 新增浏览器截图：`/tmp/smartgym-agent-tool-calls-browser-20261121/`。
- 既有浏览器回归截图：`/tmp/smartgym-agent-tool-trace-regression-browser-20261121/`。
- 编辑前 SHA-256 清单：`/tmp/smartgym-tool-trace-before-20261121.json`。
- 编辑后保留检查：`/tmp/smartgym-tool-trace-preservation-20261121.json`。

对编辑前记录的 437 个文件做哈希复核：无文件删除，14 个已有文件在本轮范围内变更，其余 423 个哈希一致。14 个变更包括 3 个前端源文件、2 个前端测试、8 个后端测试/配置及原为空文件的实体。另新增 1 个浏览器测试、3 个后端测试/支持文件和本验收文档。接口文档、数据库迁移、其他后端业务源码及原有未提交修改保留，没有提交或重置仓库。

`git diff --check` 发现现有 `HealthProfileService.java:265` 的空白行尾空格；该文件与本轮编辑前哈希一致，未改动。对本轮变更文件的独立空白检查通过。

## 验收边界

以上结果证明本轮调用记录生命周期、前端接入、刷新恢复、失败清理及已有流程的本地自动化行为。真实模型是否按自然语言正确选择工具、真实供应商 SSE、真实认证网络链路和完整浏览器到后端端到端效果仍需单独的获授权联调；本次没有将其计为已验收。
