# Agent 饮食记录只读预览验收（2026-11-23）

> 这是 2026-11-23 的阶段记录。自然份量、多轮补充和当前确认流程参见 [2026-11-27 优化验收](agent-meal-portions-and-input-acceptance-2026-11-27.md)；下述“仅当前消息”和“仅接受 g/ml”等为当时行为。

## 范围与结论

本轮对应自然语言饮食记录第一阶段的第 6 步：补齐测试依赖与旧断言适配，并验收用户已实现的抽取、精确食物匹配、营养计算及普通聊天文本预览。

本阶段返回“饮食记录预览（尚未保存）”，Run 按普通回复完成，不生成待确认草稿。尚不包含饮食确认、正式保存、确认幂等或前端饮食确认卡片。

验收使用本地模型替身及独立 Testcontainers MySQL 8.4，实际执行 Flyway V1～V24。未调用真实模型、开发数据库或已启动后端的 Agent 接口。

验收完成时间：2026-11-23 20:52:27（Asia/Shanghai）。

| 范围 | 测试类 | 测试项 | 失败 | 错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 饮食预览专项及按需加载兼容性 | 4 | 167 | 0 | 0 | 0 |
| 完整 Agent 相关回归（包含专项） | 61 | 1361 | 0 | 0 | 0 |

完整回归耗时 2 分 50 秒。逐类日志与本次 Surefire XML 的测试数量和结果已交叉核对。上一阶段为 1253 项，本轮为 1361 项，净增 108 项；没有把两个重叠的测试集合重复相加。

## 测试实现

新增测试：

- `src/test/java/com/jaxon/smart_gym/agent/internal/service/MealRecordPreviewServiceTests.java`：69 项，覆盖抽取输出、餐次、时间、份量、单位、匹配分支及错误传播。
- `src/test/java/com/jaxon/smart_gym/agent/internal/service/MealRecordPreviewIntegrationTests.java`：34 项，使用真实目录、营养服务、编排、任务租约、MyBatis、数据库事务及 MySQL。

适配已有测试：

- `AgentTaskTestConfiguration` 增加饮食预览服务替身，使原有训练和问答夹具继续保持原测试边界。新饮食集成夹具显式装配真实服务。
- `AgentOnDemandContextOrchestratorTests` 补齐构造参数，新增 7 项饮食编排用例，并移除 1 项已过时的“饮食记录不支持”参数。
- `AgentOnDemandContextIntegrationTests` 移除 1 项已过时的“饮食记录不支持”参数；饮食成功、追问和失败路径由新增集成测试覆盖。

本轮新增用例 110 项，移除过时参数 2 项，相对上一阶段净增 108 项。

## 抽取与业务边界

- 结构化抽取仅传当前消息，历史和健康上下文为空。模型返回空对象或空 items 字段按 `AGENT_OUTPUT_INVALID` 失败。
- 支持四种餐次及大小写归一；缺失餐次时询问，不查询食物。
- 仅接受 g/ml；个、杯、碗、kg 等不自行估算或换算。
- 份量允许 0.001～5000、最多三位有效小数；拒绝零、负数、越界、过度精确及缺失份量。
- 接受 1～10 个明细，保留顺序；空列表或 11 个明细要求重发。
- 食物名必须来自当前消息，拒绝空名称、超过 128 字符、空明细和模型补出的食物名。
- 食物匹配为数据库等值查询，过滤非 ACTIVE 状态，按 ID 升序最多返回 2 个。无匹配或重名要求用户处理，不选择第一个；模糊子串与 SQL 注入样式文本不能扩大匹配。
- 下游请求使用服务端匹配 ID、`AGENT` 来源及 `confirmedByUser=false`。

## 时间语义

- 覆盖省略日期、TODAY、YESTERDAY、明确 ISO 日期、闰日、无效日期、无效时分、未来进食时间。
- 具体时间必须能在所给时区唯一定位；纽约夏令时跳过和重复的当地时间均要求补充信息。
- 以提交时间而非延迟执行时间判断未来时间。上海凌晨映射到前一个 UTC 日期也有验证。
- 持久请求协议要求 `context.date` 与 `context.timezone` 同时提供；无 context 时走 UTC 默认值。队列集成用例遵守该约束，分别验证无 context 的 UTC 提交日和显式上海日期。
- 既有手工饮食服务仍按 UTC 日期生成汇总；本阶段未改变营养记录或汇总的时区设计。

## 真实计算与数据不变性

- 直接调用营养预览时，实际 MyBatis 查询处于活动只读事务；模型分类和抽取时不持有数据库事务。
- 同单位优先使用 servingAmount=100 的营养行；同优先级按最小 ID。不存在 100 ml 行时按实际 servingAmount 换算，不误用 g 行或目录展示值。
- 验证逐项 HALF_UP 保留两位后再累加。例如每项 0.005 kcal 舍入为 0.01，两项合计 0.02。
- 0.001、33.333、5000 三个份量下，预览与手工保存的营养数值、名称快照、单位及确认标记保持一致；保存后的 DECIMAL 份量按数值比较。
- 快照比较饮食主表、明细表、每日营养汇总及训练任务快照的完整行内容。成功预览、缺项、重复食物、失效食物、单位不支持、后续明细无匹配、模型失败、失租及保存失败均不得改变这些数据。
- 专门创建已有饮食记录、汇总及同会话的训练任务快照，再执行饮食预览，验证已有行与训练版本完整保留。

## Run、重放、租约与回滚

- 正常预览保存为 ASSISTANT 消息，Run 为 COMPLETED、任务为 SUCCEEDED；有预览准备节点，无健康预加载节点、训练状态发布节点或待确认草稿。
- 同一 clientMessageId 重放复用 Run 和消息，不重新分类或抽取。
- token 回调执行时，数据库中 ASSISTANT 消息、COMPLETED Run 和 SUCCEEDED 任务已经可见。不会发送 plan_preview 事件。
- 普通“一个鸡蛋多少热量”问答不调用饮食抽取，也不预加载健康资料。
- 模型超时、额度不足和无效输出沿用现有失败机制，记录失败节点和错误码，不留下 ASSISTANT 消息或饮食数据。
- 抽取完成后使租约失效，后续无法发布回复或用失效 token 写失败状态；由既有任务过期机制收尾。
- 使用数据库触发器阻断 Run 切换为 COMPLETED，实际验证 ASSISTANT 插入回滚、任务失败及预览 token 不发送。
- 其他用户不能重放该 Run。

## 执行环境与首轮调整

编译使用 Java 21 与离线 Maven 缓存。受限执行首次无法访问 Docker/附加 Mockito，随后通过正式沙箱扩权运行；该环境错误不算业务失败。

首轮新测试还修正了测试夹具本身的问题：Clock Bean 名需要匹配 agentTaskClock qualifier；Mockito 重设 Answer 需避免触发旧 Answer；错误对象应按标准化后的码/消息校验；请求日期/时区需成对；数据库 DECIMAL 需按数值比较；触发器故障注入容器需关闭 binary log。业务源码未因上述调整而修改。

## 复跑命令

专项验收：

```bash
cd /Volumes/ORICO/project/SpringAI
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=MealRecordPreviewServiceTests,MealRecordPreviewIntegrationTests,AgentOnDemandContextOrchestratorTests,AgentOnDemandContextIntegrationTests' test
```

完整相关回归：

```bash
cd /Volumes/ORICO/project/SpringAI
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 \
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
'-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

## 证据与验收边界

- 专项最终日志：`/tmp/smartgym-meal-preview-focused-final-20261123.log`。
- 首轮受限环境日志：`/tmp/smartgym-meal-preview-focused-20261123.log`。
- 首轮扩权后测试夹具失败日志：`/tmp/smartgym-meal-preview-focused-escalated-20261123.log`。
- 完整相关回归日志：`/tmp/smartgym-meal-preview-regression-20261123.log`。
- 逐类统计及 XML 核对结果：`/tmp/smartgym-meal-preview-test-results-20261123.json`。
- 保留性核对：`/tmp/smartgym-meal-preview-preservation-20261123.json`。
- 修改前 SHA-256 基线：`/tmp/smartgym-meal-preview-baseline-20261123.json`。

修改前保存了 469 个已有文件的 SHA-256。最终仅 3 个已有测试/测试配置文件改变，新增 2 个测试类及本验收记录；没有删除已有文件。基线覆盖的 375 个业务源码、SQL、配置、前端和根目录文档文件哈希未改变。

验收未发现需要修改业务实现的缺陷。模型替身验证的是给定结构化输出下的业务处理；真实外部模型的抽取准确率、提示词遵循情况及真实模型到浏览器端到端链路不在本轮验收范围。前端未修改，未重复运行前端测试或构建。
