# 档案只读工具与双工具问答：前端接入及验收

日期：2026-11-22（Asia/Shanghai）。对应用户完成本阶段后端第 1～9 步之后的第 10、11 步：前端名称及错误文案、测试适配与补充、执行验收。

## 结果

本轮本地自动化验收通过。后端使用真实 Spring AI ChatClient、ToolCallingAdvisor、工具管理器、工具方法、租约校验及 Testcontainers MySQL，模型响应由本地替身提供。浏览器使用真实生产构建页面，API 全部模拟。不调用真实外部模型，不向开发后端提交 Agent 消息，不读写开发数据库。

| 检查 | 通过 | 失败/错误 | 跳过 |
| --- | ---: | ---: | ---: |
| 后端完整相关回归 | 1043 | 0 | 0 |
| 前端 Node 测试 | 173 | 0 | 0 |
| 工具卡片浏览器验收 | 17 | 0 | 0 |
| 既有确认、恢复、工具错误浏览器回归 | 28 | 0 | 0 |
| vue-tsc 与 Vite 生产构建 | 通过 | — | — |

浏览器共 45 项。与 2026-11-21 调用记录阶段的 961 / 165 / 35 相比，本轮分别净增加 82 / 8 / 10 项。专项、单项复核是上述回归的子集，不重复累加。

构建仍提示已有大于 500 kB 的分块；类型检查与构建均通过。

## 前端变更

- `smart-gym-web/src/views/agent-chat/index.vue`：增加 `getMyFitnessProfile` → “健康档案与训练目标”，沿用训练工具名称和未知工具名回退。
- `smart-gym-web/src/constants/errorMessages.ts`：`AGENT_TOOL_LIMIT_EXCEEDED` 使用“本轮数据查询次数已达上限，请简化问题后重试”；`AGENT_TOOL_EXECUTION_FAILED` 使用“读取个人数据失败，请稍后重试”。
- 现有 SSE、按调用 ID 合并、历史和运行中恢复继续复用。没有新增 REST 接口、SSE 类型、SQL 迁移或第二套轮询机制。

工具调用摘要区分档案与训练；错误正文使用通用安全文案。前端仍可展示同一 Run 的多个独立工具调用，支持 0ms 和 null 耗时。

## 后端测试

新增四个测试类与一个共享合成数据夹具：

| 文件 | 用例数 | 重点 |
| --- | ---: | --- |
| `context/FitnessProfileQueryServiceTests.java` | 27 | 可信用户校验、体重优先级及来源、年龄、限制有效期边界、器械配置及数量、查询归属和排序 |
| `context/FitnessProfileSnapshotTests.java` | 3 | 空集合、不可变副本、缺失基准日期 |
| `tool/FitnessProfileToolsTests.java` | 9 | 空参数 Schema、伪造身份和日期不能覆盖可信上下文、结果字段边界、事件回调 |
| `tool/FitnessProfileToolExecutorTests.java` | 14 | 开始/查询/结束顺序、安全审计、缺档案成功、异常保留、失租优先级、事件通道断开 |

共享夹具：`support/FitnessProfileTestFixtures.java`，只含本地合成资料和执行上下文。

扩展既有测试：

- `AgentQaToolCallingTests`：真实 ChatClient/Advisor/工具管理器验证四种需求白名单、档案与训练按两种顺序调用、一次模型批量请求两种工具、跨类型总次数限制、白名单外工具不能执行、档案错误和失租传递。
- `AgentQaToolFlowIntegrationTests`：真实数据库读取本人档案和身体指标，排除其他用户资料；无基础档案仍可返回已有指标和限制；综合结果进入后续模型请求；两种工具产生独立可恢复记录；消息重放不重跑工具；总次数超限保存失败 Run/任务且不保存助手回答。审计 JSON 不包含详细健康资料或令牌。
- `AgentToolExecutionIntegrationTests`：真实事务代理、MyBatis SQL 拦截和独立连接验证档案工具的三段事务、3 秒事务超时配置、任务→Run 锁顺序、读取时只读属性、开始锁已释放、无训练表查询、失租后的结果拒绝、查询失败的独立失败记录、外层事务禁止；比较档案、训练、任务等表，仅允许调用记录发生预期写入。另验证真实 SQL 的同时间按 ID 排序、排除空体重、有效限制和器械归属/数量。
- `DefaultHealthCoachContextLoaderTests`：适配共享查询依赖，保留器械数量测试，并验证训练计划仍组合档案、请求日期/时区和去重的最近训练动作。
- `AgentOnDemandContextOrchestratorTests`、`AgentOnDemandContextIntegrationTests`：问答均不提前加载完整健康上下文，按需传递可信工具上下文；保留历史、元数据校验和幂等覆盖。原先测试健康加载默认值、失败和失租的用例改在仍然加载上下文的训练计划分支运行。
- `AgentToolCallServiceTests`：按工具名称恢复运行中和失败摘要，保持未知工具安全回退。
- `AgentQaModelErrorsTests`：更新通用安全错误文案。
- `ToolTraceTestSupport`：使用独立调用 ID 和按工具名区分的摘要，复用给两类工具。

后端本轮没有修改业务源码。首次编译的两处旧构造器错误、旧文案断言及新增 Mock 覆盖方式均在测试代码中修正。

## 前端及浏览器测试

`agent-message-page.test.mjs` 新增 8 项，验证中文名称、两种调用顺序、重复和迟到事件、跨 Run 拒绝、三种历史状态、部分失败和逐阶段恢复。`agent-task-errors.test.mjs` 同步通用文案。

`agent-tool-calls.browser.mjs` 在原 7 项基础上新增 10 项：

1. 档案名称、重复事件、迟到运行中、其他 Run 隔离和 0ms。
2. 档案先调用、训练先调用分别展示。
3. 档案失败与训练成功独立结束，隐藏原始诊断。
4. COMPLETED 和 FAILED 历史恢复两种工具记录。
5. 档案运行中→档案成功/训练运行中→全部成功，共用恢复轮询，结束后停止且不重复 POST。
6. 390px 窄屏的长名称、耗时和长摘要完整展示，无横向溢出。
7. 普通知识回答没有工具卡片。
8. 未知工具保留服务端名称回退。

上述清单的两种顺序和两种终态各是独立用例，共 10 项。错误浏览器用例同步新文案，继续覆盖 SSE、恢复和历史三个入口。确认与恢复浏览器回归保持通过。

浏览器请求仅放行本机构建资源，API 均被拦截模拟，其他来源和未声明 API 会阻断并使测试失败。检查无页面脚本异常、额外助手气泡、意外计划预览或重复提交。

已查看桌面双工具成功、部分失败、窄屏长摘要截图。首次完整浏览器验收有一个测试选择器同时匹配用户和助手气泡，触发严格模式错误；限定到助手气泡后单项通过，随后完整 45 项再次通过。没有因此修改业务布局。

## 复现命令

从项目根目录运行（Java 21、Docker、本地 Maven 依赖和前端依赖已准备）：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test

npm --prefix smart-gym-web test
npm --prefix smart-gym-web run build
npm --prefix smart-gym-web run preview -- --host 127.0.0.1 --port 4175 --strictPort
```

预览服务运行时，在另一终端执行：

```sh
SMARTGYM_WEB_URL=http://127.0.0.1:4175 \
SMARTGYM_BROWSER_OUTPUT=/tmp/smartgym-profile-tools-browser-20261122 \
SMARTGYM_PLAYWRIGHT_MODULE=/Users/yuanxuping/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs \
node --test --test-concurrency=1 \
smart-gym-web/tests/agent-tool-calls.browser.mjs \
smart-gym-web/tests/agent-confirmation.browser.mjs \
smart-gym-web/tests/agent-run-recovery.browser.mjs \
smart-gym-web/tests/agent-tool-errors.browser.mjs
```

如环境已安装 Playwright，可省略 `SMARTGYM_PLAYWRIGHT_MODULE`。本机 Docker、Mockito 附加、Chrome 及本地预览监听需要相应运行权限；本轮已通过工具审批执行。

## 证据与保留

- 最终后端完整回归：`/tmp/smartgym-profile-tools-backend-20261122.log`，以及 `smart_gym/target/surefire-reports/TEST-*.xml`。
- 前端最终测试：`/tmp/smartgym-profile-tools-frontend-tests-20261122.log`。
- 最终构建：`/tmp/smartgym-profile-tools-build-20261122.log`。
- 最终完整浏览器验收：`/tmp/smartgym-profile-tools-browser-20261122.log`。
- 浏览器截图：`/tmp/smartgym-profile-tools-browser-20261122/`。
- 窄屏单项复核：`/tmp/smartgym-profile-tools-mobile-recheck-20261122.log`。
- 首轮浏览器失败记录：`/tmp/smartgym-profile-tools-browser-initial-20261122.log`，保留诊断过程，不计为最终结果。
- 编辑前哈希清单：`/tmp/smartgym-profile-tools-before-20261122.json`。
- 最终保留检查：`/tmp/smartgym-profile-tools-preservation-20261122.json`。

对编辑前 467 个文件做 SHA-256 复核：15 个已有文件按本轮范围变更，452 个哈希一致，无删除；另新增四个测试类、一个测试夹具和本文档。已有文件变更为 2 个前端业务文件和 13 个测试/支持文件。后端业务源码、接口文档、迁移及其他原有未提交修改保留，没有提交或重置仓库。

本轮变更及新增文件的空白检查通过。全仓 `git diff --check` 仍报告原有 `HealthProfileService.java:265` 行尾空格，该文件与编辑前哈希相同。

## 验收边界

结果证明当前实现的本地工具注册、资料归属、查询和事务边界、审计、编排、错误、前端展示及恢复行为。模型回复由本地替身控制，不能据此宣称真实模型已能可靠理解自然语言并选择两种工具；真实供应商、认证网络链路和完整真实模型端到端仍需单独获授权联调。
