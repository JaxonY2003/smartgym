# Agent 消息提交幂等：修复后复验

日期：2026-11-19（Asia/Shanghai）。本轮范围为复验用户修正的两处后端问题、运行相关回归，并分析下一阶段。前次记录为 `agent-message-idempotency-acceptance-2026-11-18.md`，其中失败结果保留为历史。

## 结论

本阶段自动化验收通过：后端相关回归 484 项通过，0 失败、0 错误、0 跳过；前端 75 项通过，0 失败、0 跳过；前端类型检查及构建通过。运行中后端健康检查返回 HTTP 200、`UP`。

本轮仅新增此验收记录，没有修改业务源码或测试源码，保留现有未提交修改，没有提交 Git。使用临时 MySQL 和模拟模型完成集成测试；未向开发库写入、未调用外部模型、未重启用户后端。

## 两处修正

1. `AgentMessageRequestFingerprint.java:23` 为 `private final JsonMapper jsonMapper`，由构造器注入。真实 Spring 组件指纹测试 22 项通过。
2. `AgentConversationMapper.java:42` 为 `@Param("nextSequence") int nextSequence`，与 SQL 的 `#{nextSequence}` 一致。真实 MyBatis 参数绑定测试 1 项通过。

两处修正的专项共 23 项通过，无跳过。后续联合回归再次包含这 23 项。

## 本次执行结果

| 检查 | 通过 | 失败 | 错误 | 跳过 | 说明 |
| --- | ---: | ---: | ---: | ---: | --- |
| 指纹与 Mapper 本地专项 | 23 | 0 | 0 | 0 | 真实注入、真实 MyBatis 参数绑定 |
| 消息幂等 MySQL 集成专项 | 28 | 0 | 0 | 0 | V22、并发、事务、SSE、MockMvc HTTP/GET |
| 草稿流程 MySQL 集成专项 | 15 | 0 | 0 | 0 | 包含成功与模型失败后的重传不重复执行 |
| 后端相关联合回归 | 484 | 0 | 0 | 0 | 24 个测试类，包含以上全部专项 |
| 前端 npm test | 75 | 0 | 0 | 0 | 确认交互、流工具和真实 Vue setup 页面逻辑 |
| 前端 npm run build | 通过 | — | — | — | vue-tsc 与 Vite；仍有原有 500 kB chunk 提示 |
| 已启动后端 GET /actuator/health | HTTP 200 / UP | — | — | — | 只读存活检查 |

专项和联合回归互相重叠，不能相加为新的测试总数。统计来自本轮 Maven 控制台结果，未累加残留 Surefire 历史报告。

最初两次数据库测试因 Docker 不可用而被跳过，没有计作通过；通过正式环境审批启动 Docker Desktop 后重新执行，最终专项 43 项及联合回归 484 项均无跳过。日志中故障注入用例预期出现的模型不可用、非法输出和保存失败日志不代表测试失败。

联合回归包含全部 Agent 测试，以及 `HealthProfileLockIntegrationTests`、`AgentWorkoutPlanPersistenceTests`、`GlobalExceptionHandlerTests`。其中确认流程集成 161 项、用户档案锁 35 项、正式计划持久化 6 项、异常处理 4 项均通过。

## 已验收的消息幂等行为

- 同一会话、同一 clientMessageId、相同正文/context，复用原用户消息和 Run；不追加开始步骤或重复提交后台任务。
- 同一 ID 修改正文、日期或时区，返回请求冲突；不同用户不能借重传访问他人会话。
- 不同会话可以使用相同 ID；ID 区分大小写；缺失历史指纹时不重新执行历史请求。
- 并发相同提交只创建一条用户消息和一个 Run；并发不同提交，以及用户/助手并发写入，使用共同序号分配规则。
- Run 插入失败时，用户消息、序号及步骤整体回滚；数据库唯一约束阻止一条请求消息关联多个 Run。
- RUNNING、COMPLETED、WAITING_CONFIRMATION、CONFIRMED、REJECTED、FAILED 均复用原状态。
- 模拟 HTTP 重传返回 run_reused，GET 能查询原 Run；成功或失败后重传均不再次调用模拟模型。主动新尝试使用新的 clientMessageId。

## 验收边界

HTTP 消息提交与 Run 查询使用真实 Controller/Service、MockMvc 和隔离数据库。前端页面测试使用真实 Vue setup、生命周期及自定义 renderer。上述结果不等于真实浏览器到已启动后端的消息端到端验收；本轮对运行中后端仅执行健康检查。

开发库 V22 是否已应用，不由临时测试库通过推断。本轮没有变更开发库迁移。真实第三方模型联调继续遵守交接文档中的既有授权约束。

## 下一阶段建议

先补 Run 执行可靠性，再接首个只读 Tool Calling。当前 `AgentStreamService.open()` 在 `transactionService.start()` 返回后调用内存线程池；`createRun()` 已把状态写为 RUNNING。如果此时进程退出，已提交 Run 可能永远停在 RUNNING；同一 clientMessageId 重传只复用，不会重新调度。

建议分四个小阶段实现：

1. 在创建消息/Run 的同一短事务中保存唯一任务记录和可恢复的请求快照。保存正文及原始 context，同时冻结实际解析后的日期、时区和快照版本；请求哈希仅用于比较，不能恢复请求。数据库迁移新增版本，不改 V22。
2. 后台扫描待执行任务，在 worker 中通过条件更新原子认领。请求线程可以通知 worker，但数据库任务记录是恢复依据；线程池拒绝不能导致任务丢失。模型调用放在事务外。
3. 为执行任务增加所有者/执行令牌、心跳和租约，区分未启动任务与已开始但中断的任务。初版仅自动执行未启动任务；已执行且失联的任务明确失败，由用户以新 ID 发起新尝试。更新阶段、保存助手消息及最终结果均检查执行令牌，防止失效 worker 覆盖结果。不凭 created_at 超过 120 秒认定失败：单次模型超时与整个 Run 时长不同。
4. 注入提交后未调度、认领后退出、双 worker 竞争、线程池拒绝、心跳超时、旧 worker 延迟完成等场景，验证任务不静默遗失、终态不被覆盖、模型不因普通网络重传而重复调用。

这个阶段的第一步建议仅完成任务表、请求快照和创建事务的原子写入，并验收正常提交/幂等重放/事务回滚三类场景，然后再实现 dispatcher 和 worker。外部模型调用不承诺跨故障的全局 exactly-once。

## 复现命令

项目根目录 `/Volumes/ORICO/project/SpringAI`，Java 21、离线 Maven，Docker 就绪。

```bash
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
-Dtest=AgentMessageRequestFingerprintTests,AgentConversationSequenceBindingTests test

JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
-Dtest=AgentMessageIdempotencyIntegrationTests,AgentWorkoutDraftFlowIntegrationTests test

JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test

cd smart-gym-web
npm test
npm run build
```

本轮临时日志：

- `/tmp/smartgym-message-fix-unit-20261119.log`
- `/tmp/smartgym-message-fix-integration-20261119.log`
- `/tmp/smartgym-agent-regression-20261119.log`
- `/tmp/smartgym-message-fix-frontend-20261119.log`
- `/tmp/smartgym-message-fix-build-20261119.log`

临时日志可能被系统清理，本记录保留结论与复现命令。
