# Agent 消息幂等前端验收

日期：2026-11-18（Asia/Shanghai）。

已实现：run_reused 事件及原 Run GET 恢复；未取得 runId 时最多一次原请求重传；已取得 runId、业务错误、主动取消均不重新 POST；每次主动发送独立 UUID、本地日期与时区；首个 await 前限制重复发送；历史用户消息关联 Run 后可恢复尚无助手回复的 RUNNING/FAILED 状态。

实际执行 npm test：75 项通过，0 失败、0 跳过。其中原确认测试 36 项、流工具 23 项、Vue 页面逻辑 16 项。页面测试编译真实 SFC setup 并运行 Vue 生命周期和真实流工具，采用本地 API 与自定义 renderer；不代表真实浏览器端到端验收。

npm run build 通过（Vue 类型检查 + Vite）；保留原有大 chunk 提示。

证据：

- /tmp/smartgym-message-frontend-unit-20261118.log
- /tmp/smartgym-message-frontend-build-20261118.log

本阶段整体尚未通过：后端指纹依赖未注入及 Mapper 参数名不一致已由本地测试复现；MySQL 集成命令因审批服务故障未执行。详见 smart_gym/docs/acceptance/agent-message-idempotency-acceptance-2026-11-18.md。

本轮未启动真实浏览器、未对运行中的后端发送消息、未调用外部模型。没有为页面刷新自动创建新的 POST；没有将草稿确认的 Idempotency-Key 与消息 clientMessageId 混用。
