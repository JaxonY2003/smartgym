# Agent 保存接口运行配置修复验收

日期：2026-11-17，Asia/Shanghai。

## 故障与原因

真实前端点击保存后显示“服务开小差了，请稍后重试”。从 Cursor 中正在运行的后端终端确认，2026-11-17 21:59:21 的 POST `/api/v1/agent/runs/run_f12eb14d228641c586d80d6089ee986f/confirm` 抛出 `NoResourceFoundException`，返回 500。

`AgentConfirmationController` 要求 `smartgym.agent.confirmation.enabled=true` 才注册。此前 application.yml 未配置此项，前端虽已开放按钮，实际后端没有确认路由。全局异常处理又将路由不存在的异常转成了 `500 / INTERNAL_ERROR`。失败请求没有进入确认事务。

## 修复范围

- application.yml 显式启用确认入口，支持 `SMARTGYM_AGENT_CONFIRMATION_ENABLED=false` 关闭，保留控制器原有条件注册机制。
- GlobalExceptionHandler 将 `NoResourceFoundException` 和 `NoHandlerFoundException` 转为 `404 / RESOURCE_NOT_FOUND`；真正的未预期异常仍返回 500。
- 新增真实 application.yml 加载测试，覆盖默认启用、直接属性关闭、环境变量占位符关闭。原有无配置时不注册控制器的测试保留。
- 新增真实 MVC 路由异常测试，覆盖确认路由不存在、资源不存在、没有资源兜底的路由不存在及真实服务异常。

未改写确认事务、幂等、复核和保存业务逻辑，未调用模型，未生成新草稿，未提交 Git。

## 自动化验收

修复前：新增 7 项测试中 5 项按预期失败（默认开关缺失、环境变量配置缺失和 3 项 404 错误转换），其余 2 项通过。

修复后专项：27 项通过，0 失败、0 错误、0 跳过。

最终相关回归：188 项通过，0 失败、0 错误、0 跳过，完成于 22:25:00 +08:00。

| 测试类 | 数量 |
| --- | ---: |
| AgentConfirmationConfigurationTests | 3 |
| AgentConfirmationControllerTests | 20 |
| AgentConfirmationIntegrationTests | 161 |
| GlobalExceptionHandlerTests | 4 |

数据库集成测试使用临时 MySQL 容器，覆盖正式计划持久化、事务、幂等、并发和当前条件复核。此处的有效草稿保存成功来自隔离集成测试，不等同于本次用户草稿在开发库保存成功。

命令：

```bash
cd /Volumes/ORICO/project/SpringAI
mvn -o -f smart_gym/pom.xml -Dtest=AgentConfirmationConfigurationTests,GlobalExceptionHandlerTests,AgentConfirmationControllerTests,AgentConfirmationIntegrationTests test
```

## 真实运行环境核对

1. 只读查询确认开发库最新 Flyway 版本为 V21，success=1。
2. 通过 Cursor 原调试会话重启后端，22:26:52 启动成功，8080 端口监听。启动日志确认当前数据库版本 21，无新迁移需要应用。
3. 读取真实 `/v3/api-docs`，已包含 POST `/api/v1/agent/runs/{runId}/confirm`。
4. 通过用户已打开的 `http://localhost:5173/agent` 页面点击“重试保存”，复用原有请求及其幂等键。
5. 原草稿实际有效期为 2026-11-17 **21:51:08.618 +08:00**，重试时已过期。返回 `409 / AGENT_DRAFT_EXPIRED`，前端正确显示“已过期”，原先的服务器错误提示已消失。
6. 只读核对开发库：Run 为 `COMPLETED / EXPIRED`；对应 workout_plan 数量为 0；幂等记录为 `COMPLETED`、response_status=409、code=`AGENT_DRAFT_EXPIRED`；`EXPIRE_WORKOUT_DRAFT` 审计 1 条。

本轮没有修改草稿有效期或直接写库制造成功。该用户草稿未保存成正式计划；需要用户生成新草稿后在有效期内确认。外部模型调用仍遵循交接文档的既有授权约束。

## 证据

- 修复前回归日志：`/tmp/smartgym-save-endpoint-red-20261117.log`
- 修复后专项日志：`/tmp/smartgym-save-endpoint-focused-20261117.log`
- 最终回归日志：`/tmp/smartgym-save-endpoint-regression-20261117.log`
- 重启后的 OpenAPI：`/tmp/smartgym-save-endpoint-openapi-20261117.json`
- 真实页面结果截图：`/tmp/smartgym-save-endpoint-expired-20261117.png`
- 本轮源码修改前哈希：`/tmp/smartgym-save-endpoint-before-20261117.json`

临时文件可能被清理；故障原因、修改范围和验收边界以本文记录为准。

源码哈希核对：原有源码中仅 application.yml 和 GlobalExceptionHandler.java 两个文件发生本轮预期修改，其余已有源码保持不变。本轮修改文件的差异空白检查通过。仓库整体检查发现 HealthProfileService.java 第 265 行原有尾随空白，未改动该文件。
