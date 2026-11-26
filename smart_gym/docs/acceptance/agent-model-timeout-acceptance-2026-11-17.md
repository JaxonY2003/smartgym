# Agent 模型超时延长为两分钟：验收记录

日期：2026-11-17（Asia/Shanghai）。用户授权修正并将超时延长到 2 分钟。

## 根因

真实运行日志显示，任务 `run_7f0687122f984e16bc24006beb713f7e` 的意图分类成功，需求解析节点在 30,014 ms 后因本地结构化结果总超时而失败；错误码为 MODEL_UNAVAILABLE，错误消息为“智能服务响应超时，请稍后重试”。该任务未生成正式计划。

## 修改

- SpringAiAgentModelGateway：有效内容块之间的最大等待时间从 30 秒改为 2 分钟；结构化完整结果总时限从 30 秒改为 2 分钟。
- AgentRunOrchestrator：普通问答的完整生成等待从 90 秒改为 2 分钟。
- AgentStreamService：SSE 连接从 2 分钟改为 7 分钟，覆盖训练计划链路中最多 3 次、每次 2 分钟的模型调用和本地处理余量。7 分钟是连接上限，不是单次模型调用时限。

保留现有超时错误码与异常转换规则。未修改前端、模型供应商、模型名、密钥或数据库。保留已有未提交修改。

## 验收

新增 AgentModelTimeoutTests，使用真实 ChatClient、本地模拟 ChatModel 和加速 Reactor 定时器，不连接外部模型。120 秒逻辑延迟缩短为约 1.2 秒，测试完成后恢复原定时器。

覆盖：首个内容块延迟 95 秒仍成功；两段内容各间隔 95 秒时流式空闲时限重新计时；结构化 JSON 连续生成 96 秒仍成功；无内容的流最终超时并取消模型订阅；持续有内容但无法结束的 JSON 仍受结构化总时限限制并取消订阅。

修复前新增 5 项中有 3 项按预期因 30 秒超时失败；修复后 5 项全部通过。

最终相关回归共 65 项通过，0 失败、0 错误、0 跳过，完成于 23:00:11 +08:00。包含模型网关、异常翻译、草稿流程数据库集成、确认 HTTP、实际启动配置和异常处理测试。数据库集成使用临时 MySQL 容器。

```bash
cd /Volumes/ORICO/project/SpringAI
mvn -o -f smart_gym/pom.xml -Dtest=AgentModelTimeoutTests,SpringAiAgentModelGatewayTests,AgentModelErrorsTests,AgentWorkoutDraftFlowIntegrationTests,AgentConfirmationControllerTests,AgentConfirmationConfigurationTests,GlobalExceptionHandlerTests test
```

通过 Cursor 原调试会话重启后端，23:00:57 日志确认 8080 启动成功，数据库仍为 V21，无新迁移。

本轮没有重新提交用户对话或调用真实外部模型，因此不宣称真实模型已恢复成功；已验证本地超时策略延长并保持可取消。

## 证据

- 修复前日志：`/tmp/smartgym-two-minute-timeout-red-20261117.log`
- 最终回归日志：`/tmp/smartgym-two-minute-timeout-regression-20261117.log`
- 修改前源码哈希：`/tmp/smartgym-two-minute-timeout-before-20261117.json`

源码哈希核对仅上述 3 个已有业务源码发生修改，新增 1 个测试类；其余已有源码保持不变。
