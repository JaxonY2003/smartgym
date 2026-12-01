# Agent 消息评价验收记录

日期：2026-11-26。

## 实现范围

- 会员对自己会话中已经保存的助手回答提交 1～5 星整数评分及选填说明，说明最多 200 字。
- `POST /api/v1/agent/conversations/{conversationId}/feedback` 返回已保存的评价。
- 每位用户对同一消息最多一条评价。相同内容重试返回原记录，不同内容重复提交返回 `409 AGENT_FEEDBACK_ALREADY_SUBMITTED`。
- 重复提交以用户和消息为业务边界，使用会话行锁与数据库唯一索引处理并发；不依赖客户端请求头，不支持通过幂等键修改评价。
- `GET /api/v1/agent/conversations/{conversationId}/messages/{messageId}/feedback` 用于读取单条评价，尚未评价返回 `data: null`。
- 页码和游标历史查询均批量补充 `feedback`，未评价为 `null`。不改变消息排序、游标和模型历史窗口。
- 新增 Flyway V31 创建 `agent_feedback`，包含 `(user_id, message_id)` 唯一索引、外键和评分范围检查；同步初始化总 SQL。
- 归档会话可以查看评价，允许重试原有相同评价，不接受新的评价。已删除、他人会话或跨会话消息统一不可访问。
- 前端支持首次提交、失败重试、刷新恢复、向前加载旧消息恢复、Run 恢复、查看原评价及跨页面重复提交后的状态核实。
- 评价提交期间禁用表单和重复操作；切换会话、退出、切换账号、卸载页面会取消本地请求并忽略迟到响应。取消请求不等同于撤销服务端已经提交的事务。
- 星级说明使用中文并固定宽度，避免悬停不同星级时因说明长度变化而移动星星。
- 本功能保存质量反馈，不触发模型请求或自动修改 Memory、提示词、模型参数。

## 自动化结果

| 验证项 | 结果 |
| --- | --- |
| 后端 `AgentFeedbackIntegrationTests` | 18 通过，0 失败，0 跳过 |
| 后端关联回归 | 122 通过，0 失败，0 跳过 |
| 前端 `npm test` | 212 通过，0 失败，0 跳过 |
| 前端 `npm run build` | vue-tsc 和 Vite 均通过 |
| 前端浏览器 `agent-feedback.browser.mjs` | 3 通过，0 失败，0 跳过 |
| `git diff --check` | 通过 |

后端关联回归包含 `AgentQaToolFlowIntegrationTests`（21）、`AgentTaskReliabilityIntegrationTests`（48）、`AgentWorkoutDraftFlowIntegrationTests`（18）、`AgentMessageIdempotencyIntegrationTests`（31）和 `GlobalExceptionHandlerTests`（4）。评价专项修正了 MySQL CHECK 异常分类和等价时间戳格式的测试断言后单独重跑，18 项全部通过；统计不重复计入早期运行。

数据库测试实际使用 Testcontainers 隔离 MySQL 8.4，验证全部 31 项 Flyway 迁移、持久化回读、页码及游标响应、评分与说明校验、消息归属、归档和删除、6 个并发相同提交及并发不同评分。未连接开发数据库或真实模型。

前端浏览器使用本机 Chrome 和模拟 API，覆盖保存后刷新查看、失败后原内容重试、跨页面评价冲突恢复，禁止访问未模拟的 API 或外部地址。页面逻辑测试另外覆盖重复点击、切换账号与会话、卸载、长会话加载、Run 恢复和旧快照不清空已保存评价。

构建仍有原有 dashboard 分块超过 500 kB 的提示，不影响构建通过。

## 重跑命令

从项目根目录执行后端测试；需要 Java 21、已缓存 Maven 依赖和可用的 Docker：

```bash
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 mvn -o -f smart_gym/pom.xml \
  '-Dtest=AgentFeedbackIntegrationTests,AgentMessageIdempotencyIntegrationTests,AgentTaskReliabilityIntegrationTests,AgentQaToolFlowIntegrationTests,AgentWorkoutDraftFlowIntegrationTests,GlobalExceptionHandlerTests' test
```

前端逻辑和构建：

```bash
npm --prefix smart-gym-web test
npm --prefix smart-gym-web run build
```

浏览器测试需要先启动本地前端服务，并提供可导入的 Playwright 模块（项目未新增 Playwright 依赖）。本次使用临时端口 5179：

```bash
npm --prefix smart-gym-web run dev -- --host 127.0.0.1 --port 5179 --strictPort
SMARTGYM_WEB_URL=http://127.0.0.1:5179 \
SMARTGYM_PLAYWRIGHT_MODULE=/absolute/path/to/playwright/index.mjs \
  npm --prefix smart-gym-web run test:browser:feedback
```

浏览器截图默认输出至 `/tmp/smartgym-agent-feedback-browser/`。

## 本地使用

重启后端，使 Flyway 在应用配置所指向的数据库执行 V31，再启动前端查看效果。本次没有重启用户正在使用的后端，也没有对开发数据库手动执行 SQL；数据库验证仅在隔离测试容器内完成。未进行部署。
