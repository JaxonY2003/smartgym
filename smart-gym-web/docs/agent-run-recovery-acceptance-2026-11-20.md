# Agent RUNNING 自动恢复验收记录

日期：2026-11-20（Asia/Shanghai）

## 本次实现

- 新增 `src/composables/useAgentRunRecovery.ts`，以当前用户、会话和 Run 管理恢复任务。
- 同一 Run 重复注册只保留一条查询链，不重置截止时间。
- 本轮 GET 和结果读取完成后再安排下一轮，查询间隔为 2、3、4、5 秒，之后保持 5 秒。
- 自动等待上限为 10 分钟；超限停止自动查询并显示“继续查询”，不把 Run 当作 FAILED。
- 接入 `run_reused`、SSE 断线、历史加载发现 RUNNING 三个入口。
- Run 执行结束后读取持久化消息，仅更新对应 Run 的助手气泡和草稿，不整页替换消息历史。
- 正文暂时未读到或网络暂时失败时继续同步；不可重试的权限/资源错误停止自动查询。
- 切会话、新会话、用户变化和组件卸载时撤销定时器、取消请求，并通过任务对象身份检查丢弃迟到响应。
- `src/api/agent.ts` 的 Run GET 和消息 GET 支持 AbortSignal。
- 继续复用既有确认状态和幂等保存逻辑，恢复任务不提交消息或确认计划。

## 代码阅读顺序

1. `useAgentRunRecovery.ts`：观察任务注册、串行轮询、停止与截止时间。
2. `views/agent-chat/index.vue` 的 `findRunMessages`、`applyRecoveredResult`：观察按 Run 同步正文与草稿。
3. `sendMessage`、`loadHistory`：观察 SSE 与恢复调度器的交接，以及历史快照的竞态处理。
4. `tests/agent-run-recovery.test.mjs` 和 `tests/agent-message-page.test.mjs`：观察可控时钟、迟到响应和并行消息测试。

## 自动化验收结果

| 检查 | 最终结果 |
| --- | --- |
| `npm test` | 134 通过，0 失败、取消、跳过 |
| `npm run build` | vue-tsc 与 Vite 生产构建通过 |
| `npm run test:browser:recovery` | 6 通过，0 失败 |
| `npm run test:browser` | 14 通过，0 失败 |

构建仍有已有的 dashboard 分块大于 500 kB 提示，不影响本次构建结果。

单元及页面测试覆盖：运行中转各执行结束状态、FAILED、重复注册、轮询不重叠、退避、临时网络/408/429/5xx、不可重试的 4xx、正文缺失与读取失败、响应身份不匹配、切用户/会话/注销/卸载、等待上限、同 Run 重新注册后的旧响应、多个 Run 独立恢复、分页读取，以及旧 Run 恢复时保留新 Run 的流式内容。

新增浏览器测试覆盖：

1. `run_reused` 后自动恢复待确认草稿，只有一个助手气泡和一张卡片。
2. 部分 token 后断线，持久化完整正文替换部分回答。
3. 历史 RUNNING 自动恢复，不发送消息 POST。
4. 切会话后停止原任务轮询，不串会话。
5. 后台中断后展示 `AGENT_EXECUTION_INTERRUPTED` 映射。
6. 超限后“继续查询”恢复原 Run，不增加消息 POST。

## 浏览器执行方式与边界

浏览器使用隔离的无头 Chrome 和全量模拟 API；未调用真实模型，未通过这些测试读写真实业务数据库。原有 14 项确认回归同时验证保存/拒绝、幂等重试、401 刷新、流式预览、草稿恢复和窄窗口布局。

首次开发服务验收时，Vite 按需依赖预编译触发自动刷新，打断了动态模块加载。最终改为使用生产构建预览，6 项恢复测试和 14 项原有测试全部通过；未通过忽略页面异常或删除断言规避失败。

可复现命令（已安装项目级 Playwright 时无需设置模块路径）：

```bash
npm test
npm run build
npm run preview -- --host 127.0.0.1 --port 4173
```

另一个终端运行：

```bash
SMARTGYM_WEB_URL=http://127.0.0.1:4173 \
SMARTGYM_PLAYWRIGHT_MODULE=/Users/yuanxuping/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs \
npm run test:browser:recovery

SMARTGYM_WEB_URL=http://127.0.0.1:4173 \
SMARTGYM_PLAYWRIGHT_MODULE=/Users/yuanxuping/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs \
npm run test:browser
```

日志：

- `/tmp/smartgym-agent-frontend-tests.log`
- `/tmp/smartgym-agent-recovery-browser.log`
- `/tmp/smartgym-agent-confirmation-regression-20261120.log`

页面截图：

- `/tmp/smartgym-agent-run-recovery-browser/waiting.png`
- `/tmp/smartgym-agent-run-recovery-browser/recovered-draft.png`
- `/tmp/smartgym-agent-run-recovery-browser/wait-limit.png`

## 本次范围

完成前端自动恢复及其测试；保留原有未提交工作，不修改后端业务与数据库迁移。只读 Tool Calling、后端取消执行接口、持久化 SSE token 和跨实例事件广播不属于本次实现范围。
