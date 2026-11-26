# Agent 器械澄清承接修正与验收（2026-11-20）

## 问题与结果

用户请求减脂训练计划，助手询问“只做徒手训练，还是使用已保存的器械配置”，
用户回答“都可以”以及“可以徒手也可以使用器械，可以结合”后，助手仍重复相同问题。

本次为需求提取增加明确的“没有偏好 / 接受任意可用方式”语义，并为服务端上一轮生成的
器械单项追问增加保守的整句回答承接。旧版本已经保存的两种器械提问也能承接。

| 用户条件 | 解析与执行范围 |
| --- | --- |
| 明确只做徒手 | `BODYWEIGHT_ONLY`，只筛选徒手动作 |
| 明确使用已保存配置 | `PROFILE`，继续要求真实的已保存配置 |
| 接受徒手、器械或两者结合；已有实体器械配置 | `ANY_AVAILABLE` 合并为 `PROFILE`，允许徒手及库存满足的器械动作 |
| 接受任意可用方式；没有器械配置 | `ANY_AVAILABLE` 合并为 `BODYWEIGHT_ONLY`，在 assumptions 说明本次先按徒手安排 |
| 接受任意可用方式；已保存空器械清单 | 按已保存的徒手配置安排，并说明选择 |
| 没有表达偏好，也没有配置 | 仍需澄清；告知可回复“只做徒手”或“都可以” |
| “都可以，但是只能用哑铃”等额外限制 | 不通过整句回答规则放宽；保留 `EQUIPMENT_SCOPE` 歧义及现有候选边界 |

“允许混合”不保证计划必须同时含两类动作；要求固定比例或必须混合的限制仍需要澄清。
允许器械也不证明用户实际拥有器械，不会创建、猜测或扩大器械清单及数量。

## 实现与阅读顺序

1. `src/main/java/com/jaxon/smart_gym/agent/internal/model/WorkoutRequirementPatch.java`
   - 内部提取字段由 nullable `bodyweightOnly` 改为 nullable `equipmentPreference`。
   - 值为 `BODYWEIGHT_ONLY`、`PROFILE`、`ANY_AVAILABLE`；null 仍表示未提到，unresolved 仍表示未解决的限制或歧义。
2. `src/main/java/com/jaxon/smart_gym/agent/internal/prompt/WorkoutRequirementPromptBuilder.java`
   - 解释短答应结合上一轮问题，区分放宽范围与缺失信息；提供混合和额外限制示例。
   - 当前明确回答可以解除历史同字段歧义；保留历史中的目标、天数、时长等条件。
3. `src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutEquipmentClarification.java`
   - 仅在最近一条有效消息为助手的已知器械单项提问时启用。
   - 精确匹配整句短答，不截取长句中的关键词；多字段追问、其他话题、用户引用、问句不触发。
4. `src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutPlanRequirementsResolver.java`
   - 先校验模型输出，再承接短答，只替换当前器械偏好及其 unresolved 标记。
   - 保留其他字段的值和歧义、当前优先于历史的合并规则，以及模型错误语义。
   - 根据真实配置决定可执行范围并记录 assumptions；未配置时的追问直接说明缺少配置。
5. `src/main/java/com/jaxon/smart_gym/agent/internal/prompt/AgentIntentPromptBuilder.java`
   - 补充器械澄清后短答延续 `WORKOUT_PLAN` 的说明。

这是模型到服务端的内部提取契约调整。外部 HTTP DTO、正式需求的 `equipmentScope`、
候选动作资格规则、确认保存事务和数据库结构均沿用现有实现，不需要新迁移或前端接口改动。
本次未覆盖或重置原有未提交修改，也没有创建提交。

## 自动化验收

新增 60 项测试，相关三个测试类共 86 项：

| 测试类 | 项数 | 主要覆盖 |
| --- | --- | --- |
| `WorkoutPlanRequirementsResolverTests` | 35（新增 9） | 三种偏好、配置回退、历史覆盖、歧义保护、非法输出 |
| `WorkoutEquipmentClarificationTests` | 38（新增） | 截图原句、同义短答、旧/新提问、限制/新任务/引号/多字段/过期问题不误匹配 |
| `WorkoutRequirementClarificationFlowTests` | 13（新增） | 真实 resolve 入口、模拟模型重复返回歧义、保留减脂目标、无配置两轮承接、其他字段仍缺失、模型失败、生产 BeanOutputConverter 格式和回包转换 |

定向测试于 2026-11-20 12:34（Asia/Shanghai）完成：
**86 项通过，0 失败、0 错误、0 跳过。**

```sh
cd /Volumes/ORICO/project/SpringAI/smart_gym
mvn -o '-Dtest=WorkoutPlanRequirementsResolverTests,WorkoutEquipmentClarificationTests,WorkoutRequirementClarificationFlowTests' test
```

完整相关后端回归于 2026-11-20 12:34（Asia/Shanghai）完成：
**618 项通过，0 失败、0 错误、0 跳过。** 包含隔离 MySQL 的草稿、候选动作、确认保存、消息幂等、
任务租约/可靠性、用户状态锁和正式计划落库测试。容器测试实际执行。

```sh
cd /Volumes/ORICO/project/SpringAI/smart_gym
mvn -o '-Dtest=com.jaxon.smart_gym.agent.**.*Tests,HealthProfileLockIntegrationTests,AgentWorkoutPlanPersistenceTests,GlobalExceptionHandlerTests' test
```

环境为 Java 21、离线 Maven、本机 Docker 与 Testcontainers MySQL 8.4。
完整回归先在沙箱内遇到 Mockito 进程附加与 Docker 访问限制，获准后在沙箱外重跑同一命令通过。
随后仅补强测试中的生产结构化转换器断言，并再次通过上述 86 项定向测试；生产实现未再变动。

临时执行日志：

- `/tmp/smartgym-equipment-clarification-tests.log`
- `/tmp/smartgym-equipment-clarification-regression.log`

## 验收边界与使用

需求提取测试使用本地固定网关返回，故意模拟模型仍把器械标成 unresolved，验证服务端能够正确承接。
结构化契约同时使用生产网关同款 `BeanOutputConverter` 验证。完整回归使用模拟模型和隔离数据库，
没有向交接文档中的外部模型主机发送健康/训练数据，也没有操作运行中的开发库或替用户重启后端。
这些结果不等同于真实外部模型到浏览器的端到端验收。

重新启动后端加载实现后，可以在原会话发送一条新的“都可以”或“可以徒手也可以使用器械，可以结合”。
旧 Run 的已保存回复不会被改写；新的消息进入本次修正后的流程。若其他条件完整，
不应再因“允许徒手和器械”重复追问二选一；后续仍执行既有候选筛选、健康限制和草稿校验。
