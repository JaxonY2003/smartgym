# Agent 前端确认闭环实现与验收

验收日期：2026-11-17（Asia/Shanghai）。本记录覆盖前端确认训练计划、拒绝草稿、结果核实与恢复；后端使用本地模拟接口，未进行外部模型或开发库写入。

## 已实现

- 接通 `POST /api/v1/agent/runs/{runId}/confirm`，显式传入稳定的 `Idempotency-Key`，请求体为 `{ accepted, draftType: "WORKOUT_PLAN" }`。
- 每个 Run 独立管理提交、查询、结果未明和最终处置状态，不使用全局提交锁。
- 连续点击不会重复提交；网络失败、超时、500、幂等处理中和决策冲突先查询 Run。
- 查询仍为 `WAITING_CONFIRMATION/PENDING` 时保留原请求，重试使用原决定和原键，相反决定保持禁用。重试本身收到 400/404 不会直接解除先前未决请求。
- 健康、器械或目录条件变化时展示具体提示，允许检查档案、填写重新生成需求、重试同一决定，或在本次明确回滚后选择拒绝。
- 仅将服务端确认响应或 Run 详情视为最终结果，不使用点击的 `accepted` 或本地时钟推导终态。
- 已过期通过 `confirmationStatus=EXPIRED` 或 `AGENT_DRAFT_EXPIRED` 识别；Run 状态仍为 `COMPLETED`。
- 未决操作只在 `sessionStorage` 保存幂等键与决定，按用户 ID 和 Run ID 隔离；不保存健康档案、草稿或令牌。刷新同一标签页后可恢复；存储不可用时仍可在当前页面重试。
- 已保存的计划通过返回的 ID 进入详情抽屉；历史查询没有资源 ID 时提供列表入口，不伪造 ID。不自动激活计划。
- 饮食、组合计划等未支持的类型保持仅预览。
- SSE 预览、正常完成、断流后的 GET 恢复与历史消息恢复继续可用。

## 主要代码

| 文件 | 职责 |
| --- | --- |
| `src/types/api/agent.ts` | 确认接口请求与响应类型 |
| `src/api/agent.ts` | 显式幂等键与页面自主管理错误提示 |
| `src/composables/useAgentConfirmation.ts` | 每个 Run 的状态、重试、核实与恢复 |
| `src/views/agent-chat/index.vue` | 草稿按钮、状态、错误提示与计划入口 |
| `src/views/workout-plan/index.vue` | 根据 `planId` 查询并打开详情，避免依赖列表第一页 |
| `src/constants/errorMessages.ts` | 确认相关错误码文案 |

学习时建议先阅读 composable 的 `submit → queryStatus → observe/settle`，再看页面如何消费同一份 Run 状态。

## 验收结果

| 检查 | 结果 |
| --- | --- |
| 原生 Node 状态测试 | 36 项通过，0 失败，0 跳过 |
| 独立无头 Chrome 浏览器测试 | 14 项通过，0 失败，0 跳过（含下方长文本布局回归） |
| `vue-tsc -b` 与 Vite 生产构建 | 通过；保留现有 dashboard 大包体积提示 |
| `git diff --check -- smart-gym-web` | 通过 |
| 与本次开始前的 SHA-256 快照比较 | 后端源文件、资源、测试未改变；原有其他前端修改保留 |

状态测试覆盖重复点击、不同 Run 并发、明确回滚、同键重试、相反决定拦截、超时后实际成功、断网、过期、历史恢复、晚到响应、跨用户隔离、存储异常与未支持类型等。

浏览器测试覆盖真实 Vue 页面中的确认/拒绝、计划详情跳转、响应丢失后的状态查询、刷新恢复原键、条件变化提示、过期、切换会话、401 自动刷新后的同键重放、SSE 正常完成和断流恢复、未开放接口的提示。所有 `/api/` 请求均被测试拦截，未匹配的 API 和非本机请求会令测试失败；没有调用真实模型、写入开发库或自动激活。

## 复现

本次使用 Node.js 24.21.0。状态测试直接读取可擦除的 TypeScript，无需新增测试依赖：

```bash
cd /Volumes/ORICO/project/SpringAI/smart-gym-web
npm test
npm run build
```

浏览器测试需要 Playwright 模块与本机 Chrome。先启动前端，再执行测试；本环境复用 Codex 已提供的 Playwright，不向项目新增依赖或修改锁文件：

```bash
npm run dev -- --host 127.0.0.1 --strictPort
```

另一个终端：

```bash
cd /Volumes/ORICO/project/SpringAI/smart-gym-web
SMARTGYM_PLAYWRIGHT_MODULE=/Users/yuanxuping/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs npm run test:browser
```

已安装项目级 Playwright 时可直接运行 `npm run test:browser`。浏览器默认使用本机 Chrome，支持用 `SMARTGYM_BROWSER_CHANNEL` 切换；`SMARTGYM_WEB_URL` 默认 `http://127.0.0.1:5173`。截图默认写入 `/tmp/smartgym-agent-confirmation-browser/`。

本次日志：

- `/tmp/smartgym-agent-frontend-unit-20261117.log`
- `/tmp/smartgym-agent-frontend-browser-20261117.log`
- `/tmp/smartgym-agent-frontend-build-20261117.log`
- 本次开始前快照：`/tmp/smartgym-frontend-confirmation-before-20261117.json`

## 真实后端联调前提

后端 `AgentConfirmationController` 使用条件注册，要求 `smartgym.agent.confirmation.enabled=true`。前端初次验收时仓库配置没有开启该项，当时未更改后端配置或启动后端；该条件属于初次模拟验收的边界。2026-11-17 晚间真实保存故障排查后，已在 application.yml 显式启用并重启验证，支持环境变量 `SMARTGYM_AGENT_CONFIRMATION_ENABLED=false` 关闭。运行配置修复与真实过期请求验收见 `smart_gym/docs/acceptance/agent-confirmation-runtime-fix-2026-11-17.md`，开发库已核对为 V21。

本次验收不等价于真实模型到真实数据库的全链路验收。外部模型发送健康/训练上下文的既有授权约束继续有效。


## 预览卡长文本布局修复（同日追加）

根据用户提供的截图补充长文本布局验收。新增用例在修复前检测到卡片横向溢出 1109 像素；修复后，1366、1024、768 像素窗口中的长名称、中英文警告、连续英文字符串和假设说明均未越出卡片。

修改限定在聊天页面样式及浏览器验收用例：

- 为气泡和预览卡补充最小宽度、最大宽度及 `overflow-wrap: anywhere`，保留完整文本。
- 标题和状态标签支持换行，状态标签不被挤压。
- 假设说明改为逐条纵向展示。
- 小屏气泡同时调整 `width` 和 `max-width`，避免原有 82% 上限继续限制布局。

本轮完整浏览器回归 14 项通过；增加标题及状态标签的越界检查后，布局专项复查 1 项通过。类型检查和生产构建通过，未修改确认业务逻辑或后端代码。

- 完整浏览器日志：`/tmp/smartgym-preview-layout-browser-20261117.log`
- 布局专项日志：`/tmp/smartgym-preview-layout-focused-20261117.log`
- 构建日志：`/tmp/smartgym-preview-layout-build-20261117.log`
- 模拟长文本截图：`/tmp/smartgym-agent-confirmation-browser/long-preview-wrapped.png`
