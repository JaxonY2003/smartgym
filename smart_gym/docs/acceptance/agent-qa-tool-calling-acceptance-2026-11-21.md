# SmartGym Copilot 问答 Tool Calling 验收记录

验收日期：2026-11-21，Asia/Shanghai。后端完整相关回归完成于 17:27:55 +08:00。

## 本次范围

用户授权直接完成第 8 项前端错误文案，并编写、执行本阶段测试。

业务修改仅为 `smart-gym-web/src/constants/errorMessages.ts` 增加：

- `AGENT_TOOL_LIMIT_EXCEEDED`：本轮训练记录查询次数已达上限，请简化问题后重试。
- `AGENT_TOOL_EXECUTION_FAILED`：查询训练记录失败，请稍后重试。

后端问答网关、工具配置、编排器等业务实现使用用户已经编写的版本，本次没有修改后端业务文件。测试适配了新 `AgentQaModelGateway` 接口和四种 `QaContextRequirement`，保留既有断言覆盖。

## 结果

| 验收范围 | 通过 | 失败/错误 | 跳过 |
| --- | ---: | ---: | ---: |
| 后端聚焦验收 | 169 | 0 | 0 |
| 后端完整相关回归（包含上述聚焦验收） | 918 | 0 | 0 |
| 前端 Node 测试 | 146 | 0 | 0 |
| 新增工具错误浏览器验收 | 6 | 0 | 0 |
| 既有确认与自动恢复浏览器回归 | 22 | 0 | 0 |
| vue-tsc 与 Vite 生产构建 | 通过 | — | — |

相比上次 833 项后端相关回归，本轮新增或扩展 85 个用例，最终为 918 项。前端增加 2 个错误映射用例，以及 6 个独立浏览器用例。聚焦验收已包含在完整相关回归中，不应将二者相加。

Vite 仍提示已有大于 500 kB 的构建分块；本次构建成功。

## 后端测试内容

| 测试类 | 用例数 | 主要范围 |
| --- | ---: | --- |
| `AgentQaToolCallingTests` | 22 | 真实 ChatClient、Advisor、工具管理器和注解回调；工具结果进入下一次模型请求；四种路由、上下文隔离、可选参数、历史过滤、空结果与截断结果、调用上限、批量超限、并发独立预算、未知工具、租约及业务异常 |
| `AgentQaModelErrorsTests` | 29 | 保留租约失效和业务异常；工具失败安全文案；复用既有模型认证、网络、超时、中断、格式及额度错误；循环异常链终止 |
| `AgentQaToolFlowIntegrationTests` | 11 | 隔离 MySQL 中的真实 Run/任务/租约/查询/持久化闭环，配合本地模型替身 |
| `AgentOnDemandContextOrchestratorTests` | 35 | 原有按需加载用例与新增四种路由、可信工具上下文、工具失败、失租后停止写回 |
| `AgentIntentContextRequirementTests` | 51 | 四字段分类契约、四种枚举、结构化转换及非法组合 |
| `AgentOnDemandContextIntegrationTests` | 16 | 原有事务/历史/Run 流程；幂等重放扩展至四种数据需求 |
| `AgentOnDemandPromptTests` | 5 | 通用问答不带健康资料、分类历史清理、新规则与 JSON 示例契约 |

新建 `support/QaToolTestModel.java` 作为共享的本地模型协议替身，显式返回工具请求或文本，拒绝同步调用，并检查模型阶段没有持有数据库事务。

MySQL 工具闭环验证了：

1. 查询本人近期已完成训练，排除其他用户、区间外和未完成记录。
2. `RECENT_WORKOUTS` 不加载完整健康档案；混合模式加载一次并保留工具结果。
3. `NONE`、`USER_DATA` 继续复用普通网关，不进入工具模型。
4. 查询日期取持久 Run 的 UTC 创建日期；请求中合成的 `2099-01-01` 不会控制工具基准日期。
5. 空数据、超过 5 条的截断数据、默认 7 天参数均按现有查询服务返回。
6. 回答通过既有 SSE token 输出并保存一次，Run 为 COMPLETED、任务为 SUCCEEDED。
7. 重复消息重放原 Run 和助手消息，不重复分类或工具循环。
8. 连续工具调用超限后，Run/任务为 FAILED，保留 `AGENT_TOOL_LIMIT_EXCEEDED`，不保存成功助手正文。
9. 非法工具参数保留 `VALIDATION_ERROR`，停止下一次模型调用。
10. 模型请求工具前租约失效，旧执行者不写回答或失败终态，由现有过期处理结束任务。
11. 查询工具不会改写训练记录。

## 前端测试内容

`smart-gym-web/tests/agent-task-errors.test.mjs` 新增两个错误码的生产映射函数测试。

`smart-gym-web/tests/agent-tool-errors.browser.mjs` 在真实构建页面中，以两种错误码分别覆盖三条路径，共 6 项：

- SSE `error` 事件显示对应文案。
- `run_reused` 后轮询 GET，从 RUNNING 恢复到 FAILED 并显示对应文案。
- 加载历史用户消息时查询失败 Run，恢复对应失败文案。

浏览器同时检查：仅一个助手气泡、不出现计划预览、FAILED 后停止轮询、不重复提交消息、不展示服务端合成诊断字符串、不回退到通用未知错误、无页面 JavaScript 异常。

浏览器拦截所有请求：只允许本机构建静态资源，API 全部模拟；其他来源及未声明 API 请求会中止并令测试失败。六张截图保存在 `/tmp/smartgym-agent-tool-errors-browser-20261121/`。已人工查看恢复路径截图，错误文案完整可读。

## 复现命令

项目根目录运行后端聚焦验收：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=AgentQaToolCallingTests,AgentQaModelErrorsTests,AgentQaToolFlowIntegrationTests,AgentIntentContextRequirementTests,AgentOnDemandPromptTests,AgentOnDemandContextOrchestratorTests,AgentOnDemandContextIntegrationTests' test
```

后端完整相关回归：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

在 `smart-gym-web` 运行前端验证：

```sh
npm test
npm run build
npm run preview -- --host 127.0.0.1 --port 4175 --strictPort
```

另一个终端进入 `smart-gym-web`，运行浏览器验收：

```sh
SMARTGYM_WEB_URL=http://127.0.0.1:4175 \
SMARTGYM_PLAYWRIGHT_MODULE=/Users/yuanxuping/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs \
node --test tests/agent-tool-errors.browser.mjs tests/agent-confirmation.browser.mjs tests/agent-run-recovery.browser.mjs
```

测试需要本机 Docker 与无头 Chrome；当前受限环境中 Mockito 自附加、Docker 和 Chrome 执行使用了批准的沙箱外权限。本轮临时启动的 4175 前端预览已停止。

## 证据与边界

本次没有调用真实外部模型，没有提交请求到正在运行的真实业务后端，也没有读写开发业务数据库。MySQL 使用 Testcontainers 的隔离数据库和合成用户/训练数据；健康档案读取使用替身。

模型替身验证工具协议和应用链路，不验证真实模型的意图分类准确率、主动选用工具的稳定性，或针对截断结果的自然语言推理质量。完整真实模型端到端验收仍待完成，沿用原交接文档中的外发授权约束。

本地证据：

- `/tmp/smartgym-qa-tool-focused-20261121.log`
- `/tmp/smartgym-qa-tool-regression-20261121.log`
- `/tmp/smartgym-qa-tool-frontend-tests-20261121.log`
- `/tmp/smartgym-qa-tool-frontend-build-20261121.log`
- `/tmp/smartgym-qa-tool-browser-20261121.log`
- `/tmp/smartgym-qa-tool-browser-regression-20261121.log`
- `/tmp/smartgym-qa-tool-test-results-20261121.json`
- `/tmp/smartgym-qa-tool-before-20261121.json`
- `/tmp/smartgym-qa-tool-preservation-20261121.json`

文件保护基线含 447 个原有文件。本次只修改 1 个前端业务文件和 6 个既有测试文件，其余 440 个原有文件的 SHA-256 保持一致；新增测试、辅助类和本验收记录另行记录。用户已有未提交修改均保留。
