# SmartGym Copilot：Agent 确认/拒绝核心事务验收

验收日期：2026-11-13（Asia/Shanghai）。针对当前工作区代码执行；未提交代码快照不以 Git HEAD 代替。

## 1. 结论

**确认/拒绝核心事务通过本阶段验收；HTTP 契约仍有 1 项问题，整轮回归未全绿。**

本轮共执行 **243 项：242 通过、1 失败、0 错误、0 跳过**。

| 测试范围 | 执行 | 通过 | 失败 | 跳过 |
| --- | ---: | ---: | ---: | ---: |
| 新增 AgentConfirmationIntegrationTests | 59 | 59 | 0 | 0 |
| 新增 AgentConfirmationControllerTests | 17 | 16 | 1 | 0 |
| 既有 Agent 回归 | 150 | 150 | 0 | 0 |
| 既有 Agent 计划保存、计划启用与 Mapper 回归 | 17 | 17 | 0 | 0 |
| 合计 | 243 | 242 | 1 | 0 |

## 2. 运行方式与数据边界

- 新增集成测试使用真实 Spring 事务代理、MyBatis、MySQL 8.4 Testcontainers 和全部 V1–V19 迁移。
- 数据均为临时容器内创建的虚构用户、草稿、需求和候选；不连接开发数据库。
- HTTP 参数与响应使用 MockMvc、合成 JWT 和模拟 Service；过期状态实际提交由独立真实数据库集成用例验证。HTTP 测试不等于已启动服务的端到端确认验收。
- 读取本地 `GET http://localhost:8080/actuator/health`，返回 `200`，`status=UP`。
- 未请求消息生成接口，未调用真实外部模型，未发送健康或训练上下文。
- 未修改业务文件、数据库迁移、前后端开关或已有测试。仅新增两份测试文件与本记录；保留原有未提交修改。
- 初次沙箱执行无法访问 Docker，集成测试被跳过；这次结果未作为验收通过依据。随后在获准的沙箱外离线 Maven 运行中全部真实执行，最终 0 跳过。

## 3. 已验证的核心行为

1. 接受：从数据库加载最终草稿和唯一成功需求/候选快照，经校验创建完整计划；来源 AGENT、状态 DRAFT、version=1，保存 warnings、assumptions、confirmed_run_id。确认保存不会自动激活计划。
2. 原子提交：计划主表、训练日、动作明细、Run 的 CONFIRMED/CONFIRMED、completed_at 及 USER 审计一起提交；已有 total_duration_ms 保留。
3. 拒绝：落库 REJECTED/REJECTED 和审计，不创建计划；即便草稿不可解析或快照缺失仍可拒绝。
4. 重复决定：同向重复返回原资源或原拒绝结果，不重复建计划、不重复写审计；使用相同或不同幂等键均满足当前按 Run 的业务重复保护。
5. 已确认/拒绝结果优先于有效期判断；原草稿到期后重试仍返回原结果。关联计划后来软删除也返回原 ID，不再创建。
6. 相反决定：确认后拒绝或拒绝后确认返回 409 / AGENT_CONFIRMATION_CONFLICT，保留原状态和资源。
7. 权限：不存在与其他用户 Run 均为 404；不存在、删除或非法用户不能决定草稿。
8. 类型与状态：请求类型不匹配、未支持类型、非待确认或状态组合异常均不能写入。
9. 过期：恰好到期和已超过到期时，接受或拒绝均返回 409 / AGENT_DRAFT_EXPIRED，但持久化 COMPLETED/EXPIRED 及 SYSTEM 审计；重复过期请求不重复审计。距到期 1 毫秒仍可确认。
10. 已存数据复核：空草稿、异常 JSON 结构、缺失/重复/非成功/异常快照、未就绪需求或候选、候选外动作、与原需求冲突均不会创建计划。
11. 现有保存服务复用：草稿中的动作已停用时，现有 WorkoutService 拒绝保存并回滚已插入的主表和明细。
12. 故障注入：分别让计划动作明细插入、Run 更新、审计插入失败，检查主表/明细总数、Run 全字段及审计计数均恢复；拒绝审计和过期审计失败也回滚状态。
13. 并发：两个独立事务竞争真实用户行锁；确认/确认和确认/拒绝各重复执行 3 轮。前者只有一份计划和一条审计，后者只有一个成功结果、另一个冲突，终态与资源一致。
14. 默认 HTTP 开关：缺省和显式 false 时不注册确认 Controller，仅 true 时注册；未启用本地写接口。前端仍为 confirmationEnabled=false。

## 4. 唯一失败项：缺少 Idempotency-Key 返回 500

用例：

`AgentConfirmationControllerTests.missingIdempotencyHeaderIsClientErrorBeforeService`

复现请求（MockMvc 中提供合成 JWT）：

```http
POST /api/v1/agent/runs/run_test/confirm
Content-Type: application/json

{"accepted":true,"draftType":"WORKOUT_PLAN","comment":"确认"}
```

省略必填 `Idempotency-Key`。

- 预期：HTTP 400，客户端参数错误。
- 实际：HTTP 500 / INTERNAL_ERROR。
- 原因：`@RequestHeader` 触发 `MissingRequestHeaderException`；`GlobalExceptionHandler` 的 handleBadRequest 未包含此异常，最终进入通用 Exception 的 500 分支。
- 定位：`src/main/java/com/jaxon/smart_gym/common/exception/GlobalExceptionHandler.java:98`、`:146`。
- 风险级别：P2，接口错误分类不正确；这条请求在参数绑定阶段就失败，不会进入确认事务。
- 修复建议：导入 `org.springframework.web.bind.MissingRequestHeaderException`，将其加入现有 handleBadRequest 的 @ExceptionHandler 列表，复用 400 / INVALID_REQUEST。
- 本轮未替用户修复业务文件，失败用例保持原断言，以便修复后验证。

建议的注解变更：

```java
@ExceptionHandler({
        MissingServletRequestParameterException.class,
        MissingRequestHeaderException.class,
        MethodArgumentTypeMismatchException.class
})
```

## 5. 本阶段尚未覆盖的后续能力

这些是当前明确分期的后续工作，不作为本次核心事务代码的新增失败项：

- 完整 idempotency_record 请求指纹、同键异参冲突、跨请求响应重放；当前只验证按 Run 的重复保护，幂等键仅校验并记入审计。
- 对当前档案、器械库存、候选审核状态等变化执行完整复核，以及相应写路径共享锁规则。本次复核以原需求/候选快照为主，复用现有服务对动作 ACTIVE 状态的检查。
- 开放前后端确认入口后的浏览器、真实 JWT 和真实服务端端到端验收。
- 开发库 V19 迁移历史检查；本轮确认的是临时数据库全迁移成功。
- 真实模型生成草稿联调，仍遵守交接文档的外部发送授权约束。

## 6. 可复现命令与产物

后端目录运行：

```bash
mvn -o -Dtest='com.jaxon.smart_gym.agent.**.*Tests,AgentWorkoutPlanPersistenceTests,WorkoutPlanActivationTests,WorkoutPlanMapperTests' test
```

本轮完成于 2026-11-13 17:05:09 +08:00，执行约 47 秒；退出码 1，原因为上述唯一 HTTP 断言失败。

- 整轮日志：`/tmp/smartgym-agent-acceptance-20261113.log`。
- 先行核心测试日志：`/tmp/smartgym-confirmation-focused-20261113.log`（59 通过）。
- JUnit 报告：`smart_gym/target/surefire-reports/`。
- 新增集成测试：`smart_gym/src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationIntegrationTests.java`。
- 新增 HTTP 测试：`smart_gym/src/test/java/com/jaxon/smart_gym/agent/internal/controller/AgentConfirmationControllerTests.java`。

修复异常映射后先运行确认 HTTP 测试，再运行上述整轮回归。达到 0 失败之后，继续下一阶段的完整幂等和当前业务条件复核。


## 7. 后续复测（2026-11-14）

用户已将 MissingRequestHeaderException 加入 GlobalExceptionHandler.handleBadRequest 的处理列表。

- 原失败用例单独执行：1 项通过，0 失败、0 错误、0 跳过。
- 随后执行 AgentConfirmationControllerTests 全部用例：17 项通过，0 失败、0 错误、0 跳过。两次执行存在同一用例，不应相加为 18 个不同用例。
- 缺少 Idempotency-Key 的请求已通过 HTTP 400 断言，且验证未调用 Service。
- 本地健康检查仍返回 HTTP 200 / UP。
- 本次使用 MockMvc 检查确认接口契约，未启用本地确认开关；健康检查不代替确认接口的真实服务端端到端验收。
- 本次未重跑此前 243 项整轮回归，不能将历史结果改称为本次 243 项全部通过。
- 本次未修改业务文件、测试源文件或运行配置，仅追加本复测记录。

命令：

```bash
mvn -o '-Dtest=AgentConfirmationControllerTests#missingIdempotencyHeaderIsClientErrorBeforeService' test
mvn -o -Dtest=AgentConfirmationControllerTests test
```

日志：

- `/tmp/smartgym-confirmation-header-retest-20261114.log`
- `/tmp/smartgym-confirmation-controller-retest-20261114.log`

下一阶段建议按顺序推进：

1. 确认接口接入已有 idempotency_record，明确用户/路径/键作用域、请求规范化和指纹、同键异参冲突、结果重放、记录有效期；与计划、Run、审计保持同一事务。
2. 接受草稿前复核当前用户条件和动作目录；器械写入已有用户行锁，档案与健康限制写入还需统一并发协议，公共目录变化需另行考虑锁或版本校验。
3. 后端专项验收通过后开放前端确认/拒绝，完成断线重试、刷新恢复和已过期状态的端到端验收。
