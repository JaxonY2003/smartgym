# Agent 消息提交幂等：前端与测试验收记录

日期：2026-11-18（Asia/Shanghai）。本轮授权范围为完成步骤 7～9：前端、测试及验收。

## 结论

前端实现与测试完成；本阶段整体暂未通过验收。真实生产组件的本地测试确认两处后端问题，未改写后端业务文件；隔离 MySQL 集成验收受自动审批服务故障影响，命令未执行。未调用外部模型，未访问或修改开发数据库，未应用开发库 V22，也未重启用户服务。

## 本轮实现

- agent-stream.ts：识别终结本次 POST 的 run_reused 事件；未取得 runId 时最多重传一次；正文、clientMessageId 和 context 使用同一份请求快照。HTTP 业务错误、主动取消、已取得 runId 的断线不自动重传。
- agent-chat/index.vue：每次主动发送创建一次 UUID 和本地日期/context；创建会话前占用发送状态，避免首次 await 期间双击；收到 run_reused 后查询原 Run、恢复历史和预览，不重新执行；历史中只有用户消息时也能恢复 RUNNING/FAILED 状态；onError 保存 runId。
- 补齐 RunReusedEvent 类型和三项错误码文案；接口文档补充事件与重试规则。
- 新增 agent-message-stream.test.mjs：23 项，运行编译后的真实流工具，认证存储、Vite 环境变量和网络在本地替换。
- 新增 agent-message-page.test.mjs：16 项，运行真实 Vue SFC setup 脚本、Vue 生命周期及真实流工具，用本地 API 和自定义 renderer 验证页面逻辑；不等同于真实浏览器端到端验收。
- 新增 AgentMessageRequestFingerprintTests：22 项，使用真实 Spring 组件注入，不通过反射补 JsonMapper。
- 新增 AgentConversationSequenceBindingTests：1 项，使用真实 MyBatis ParamNameResolver 和 DefaultParameterHandler 绑定生产 SQL，不依赖数据库或 Mockito mock。
- 新增 AgentMessageIdempotencyIntegrationTests：28 项（参数展开），真实事务/MyBatis/临时 MySQL；覆盖 V22 元数据、重复请求、请求冲突、各 Run 状态、用户隔离、大小写、并发、用户/助手序号分配、事务回滚、唯一约束、SSE 调度一次及 HTTP/GET 恢复。此组尚未执行。
- AgentWorkoutDraftFlowIntegrationTests：适配 start 返回值和新的指纹 Bean；新增成功和模型失败后重传均不再次调用模型的两项用例。此组本轮尚未执行。
- AgentConfirmationIntegrationTests、HealthProfileLockIntegrationTests：全量迁移最新版本断言从 V21 更新为 V22。固定验证历史 V18 的目录测试保持原有版本。

## 实际执行结果

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| npm test | 75 项通过，0 失败、0 跳过；含原确认测试 36 项、新流工具 23 项、页面 16 项 | /tmp/smartgym-message-frontend-unit-20261118.log |
| npm run build | Vue 类型检查和 Vite 构建通过，保留原有大 chunk 提示 | /tmp/smartgym-message-frontend-build-20261118.log |
| 后端全部测试源码编译 | 通过，使用 -DskipTests，只代表编译成功 | /tmp/smartgym-message-test-compile-20261118.log |
| 指纹与 Mapper 本地测试 | 23 项：17 通过，1 失败，5 错误，0 跳过 | /tmp/smartgym-message-backend-unit-20261118.log |
| 隔离 MySQL 与草稿链路测试 | 未执行，自动审批服务 404，未进入 Docker/JVM 测试 | 工具审批结果 |
| 真实浏览器、运行中后端 HTTP、真实外部模型 | 本轮未执行 | 不宣称通过 |

## 未通过项：后端 1～6 步

### 1. 请求指纹的 JsonMapper 未注入

AgentMessageRequestFingerprint.java 第 23 行：

```java
private JsonMapper jsonMapper;
```

类使用 @RequiredArgsConstructor，但该字段不是 final，也未以其他方式注入，因此合法请求进入 hash() 第 33 行会抛 NullPointerException。5 项合法指纹用例实际复现。非法输入在序列化之前已返回校验错误，因此相应 17 项通过。

建议修改为：

```java
private final JsonMapper jsonMapper;
```

### 2. 会话序号更新的参数名称不匹配

AgentConversationMapper.java 第 42 行是 @Param("newSequence")，但 SQL 第 30 行使用 #{nextSequence}。

真实 MyBatis 绑定测试报错：

```text
Parameter 'nextSequence' not found.
Available parameters ... newSequence ...
```

建议修改为：

```java
@Param("nextSequence") int nextSequence,
```

这两处后端业务源码本轮未修改。失败用例保持真实失败，不使用测试补字段、mock 指纹或改断言来掩盖问题。

## 复现命令

项目根目录：/Volumes/ORICO/project/SpringAI。

```bash
# 无 Docker 的本地测试；当前预期因上述两处问题失败。
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
-Dtest=AgentMessageRequestFingerprintTests,AgentConversationSequenceBindingTests test

# 后端问题修复、审批服务恢复且 Docker 可用后执行。
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
-Dtest=AgentMessageIdempotencyIntegrationTests,AgentWorkoutDraftFlowIntegrationTests test

# 针对性测试通过后，再执行 Agent 与健康档案锁回归。
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
-Dtest='com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests' test

npm --prefix smart-gym-web test
npm --prefix smart-gym-web run build
```

Testcontainers 使用 disabledWithoutDocker=true；必须确认数据库组实际执行且 Skipped=0，不能只看 BUILD SUCCESS。当前 MySQL 组不是“跳过后通过”，而是审批命令没有执行。

## 授权与文件保留

隔离 MySQL 命令申请了 Docker 和 Mockito JVM 附加权限，但自动审批服务返回 404：审批模型 codex-auto-review 不被当前配置账户支持。该命令未执行；这不是风险判定，也没有改用其他通道访问 Docker。

本轮开始时保存 smart_gym/src/main 全部文件 SHA-256：/tmp/smartgym-message-idempotency-backend-before-20261118.json。收尾核对后端 main 无变化；现有未提交改动保留。测试只将后端缺陷暴露，不改变后端业务行为。
