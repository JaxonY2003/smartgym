# Agent 训练动作候选准备

## 本阶段完成的边界

`WorkoutExerciseCandidateLoader.load(context, requirements)` 根据服务端健康上下文和本次已确认需求，查询真实动作库，返回不可变候选快照。

这一组件没有调用大模型。后续生成器和 `WorkoutPlanDraftValidator` 应使用本次返回的同一份 `selection.candidates()`，防止生成时和校验时使用不同动作集合。

## 使用方法

通过构造器注入 `WorkoutExerciseCandidateLoader`，在需求准备完成后调用：

```java
WorkoutCandidateSelection selection = candidateLoader.load(context, requirements);
```

按 `selection.status()` 决定下一步：

| 状态 | 含义 | 调用方下一步 |
| --- | --- | --- |
| `READY` | 本次有可用候选 | 把 `candidates()` 传给生成器和校验器 |
| `NEEDS_CLARIFICATION` | 器械情况或训练经验缺失 | 使用 `message()` 询问用户，结束本轮等待补充 |
| `NO_CANDIDATES` | 没有已审核动作或全部被排除 | 解释器械/目录覆盖不足，结合 `excluded()` 排查 |
| `REQUIRES_REVIEW` | 健康限制未知或存在限制 | 交由人工确认适用动作，当前版本暂停自动编排 |

这些状态是正常业务结果，不应该全部转换成 Run 执行失败。数据库访问异常会继续抛出，不能伪装成没有候选。

## 数据库与目录审核

新增迁移 `V17__workout_candidate_catalog.sql`：

- `exercise.agent_plan_eligible`：默认 `false`，只有审核后的动作才可进入候选。
- `exercise_equipment.required_quantity`：允许 `NULL`，没有默认值；`NULL` 代表尚未维护，不能解释为一件。

V17 只增加字段，不批准已有动作，因此仅执行到 V17 时可能返回 `NO_CANDIDATES`。V18 在补齐数量后开放下面三个明确的动作版本；通过 Flyway 执行，不修改已执行的 V17。

一个动作被标为可用前，必须完成以下维护：

1. 明确动作的具体版本和器械依赖，并确认可以按现有“组数、次数”结构表达。计时、距离动作暂不批准。
2. 维护至少一个有效的 `PRIMARY` 肌群、已知难度、非负默认休息时间。
3. `contraindications_json` 必须是字符串数组；明确无禁忌信息时使用 `[]`，不能用 `NULL` 表示已经完成审核。
4. 所有必需实体器械都要有 `required=true` 的关系，并填写正整数 `required_quantity`。例如双哑铃动作填写 2；依赖训练凳时还需要额外的训练凳关系。
5. 不依赖实体器械的动作，显式关联 `category=BODYWEIGHT` 的“徒手”目录项并设为 `required=true`；其数量可保留 `NULL`。该目录项只表示动作类型，不需要给用户添加一件“徒手器械”。
6. 可选器械使用 `required=false`，不会限制动作可用性。
7. 最后才把 `agent_plan_eligible` 设为 `true`，需要成组变更时使用同一个数据库事务。

**本实现采用显式 BODYWEIGHT 声明**：即便审核标记为真，完全缺少必需器械关系的动作也会被排除。这样可以区分“确认是徒手”和“器械关系漏维护”。

审核标记表示目录信息已确认，并不代表适合所有健康状况。当前第一版对非空健康限制返回 `REQUIRES_REVIEW`；仅把禁忌文本放进快照，并没有实现文本到健康限制的可靠匹配。

## V18 首批动作目录

迁移文件：`/Volumes/ORICO/project/SpringAI/smart_gym/src/main/resources/db/migration/V18__prepare_initial_agent_exercises.sql`。

| 动作版本 | 必需器械 | 数量 | 审核标记 |
| --- | --- | --- | --- |
| 标准俯卧撑 | BODYWEIGHT 徒手标记 | NULL（不占用实体器械） | 1 |
| 双手持同一个哑铃的高脚杯深蹲 | 哑铃 | 1 | 1 |
| 双手各持一个哑铃的侧平举 | 哑铃 | 2 | 1 |

迁移只修改这三个动作的审核标记，以及两个哑铃关系的数量；保留已有禁忌信息、肌群关系、用户器械配置和其他动作状态。该目录用于第一阶段联调，尚不代表覆盖充分的训练动作库。

`BODYWEIGHT_ONLY` 仍只返回俯卧撑；已配置档案且有一个哑铃时返回俯卧撑和高脚杯深蹲；有两个哑铃时三个动作都可进入候选。使用档案但未配置器械，仍返回 `NEEDS_CLARIFICATION`；存在健康限制仍返回 `REQUIRES_REVIEW`。

卧推动作的训练凳等依赖尚未补齐、平板支撑暂不能按当前次数契约表达，均保持未开放。臀桥和卷腹现有必需瑜伽垫关系保持原样。

`InitialAgentExerciseCatalogIntegrationTests` 在独立 MySQL 中执行真实种子迁移和 V18，覆盖白名单、数量、徒手/档案范围、未配置器械及健康限制。`WorkoutExerciseCandidateIntegrationTests` 固定执行到 V17，用于保留 V16 -> V17 的历史迁移兼容性验证和自定义目录样本；最新内置目录由新的 V18 测试验证。

运行目录相关集成测试：

```bash
mvn -o -Dtest=InitialAgentExerciseCatalogIntegrationTests,WorkoutExerciseCandidateIntegrationTests test
```

## 器械范围与数量

| 本次条件 | 行为 |
| --- | --- |
| `PROFILE` 且 `equipmentConfigured=false` | 请求澄清 |
| `PROFILE` 且已配置为空列表 | 只能通过显式徒手动作 |
| `PROFILE` 且已配置实体器械 | 对每一项必需器械检查可用数量 >= 所需数量 |
| `BODYWEIGHT_ONLY` | 本次只保留不依赖实体器械的动作；不要求先配置档案，不修改长期器械配置 |

用户可用器械来自上下文快照；加载器会重新读取目录状态，排除已经停用的必需器械。用户快照中的重复器械 ID 和无效数量视为服务端输入错误，不会相加或覆盖。

## 查询、排序和结果

1. 查询 `ACTIVE` 且已审核的动作。
2. 批量加载器械关系、器械目录、主要肌群关系和肌群目录，使用同一个短只读可重复读事务。
3. 检查难度、肌群、休息时间、所有必需器械及数量、禁忌 JSON。
4. 为每个被排除的动作保存首个失败原因。
5. 完成全部过滤后，再按近期使用情况和难度排序，在肌群之间轮流取候选，最多返回 40 个。每个动作以排序后的第一个主要肌群作为轮选分组。

近期做过的动作只降低排序优先级，不会单独导致排除。先选择非近期动作，再选择近期动作；每档中按难度、ID 确定肌群内顺序。`excluded()` 记录未通过规则的动作；通过规则但超过候选数量上限的动作不属于元数据排除。

当前按小规模动作库一次加载再筛选。未来动作库明显扩大时，需要考虑分批扫描或在 SQL 中提前应用可确定的过滤条件，仍需避免“先截一页再过滤”。

## 验证

新增测试：

- `WorkoutExerciseCandidateLoaderTests`：48 个用例，覆盖器械范围、数量、必需与可选关系、缺失/停用目录、训练经验、健康限制、严格 JSON 解析、快照不可变、排序、数量上限和异常传播。
- `WorkoutExerciseCandidateIntegrationTests`：6 个用例，在自动清理的 MySQL 8.4 容器中固定迁移至 V17，检查 V16 到 V17 的已有数据兼容性，并使用真实 MyBatis 查询验证筛选结果。
- `InitialAgentExerciseCatalogIntegrationTests`：8 个用例，执行包含 V18 的全部迁移，验证内置目录和实际器械门槛。
- `WorkoutPlanCandidateValidationTests`：1 个用例，确认扩展后的候选仍能用于草稿校验，并拒绝候选范围之外的动作 ID。

只运行本次新增验证：

```bash
mvn -o -Dtest=WorkoutExerciseCandidateLoaderTests,WorkoutExerciseCandidateIntegrationTests,WorkoutPlanCandidateValidationTests test
```

应在后端目录执行，且 Docker 已运行。已有 Agent、用户器械和训练计划的相关回归测试也已执行；本次合计 120 项通过、0 失败、0 跳过。

训练草稿接线已另行完成并验收，包含生成、最终校验、待确认事务保存和 SSE 预览。阶段验收记录见 `acceptance/agent-workout-draft-acceptance-2026-11-12.md`；本次 V18 解决的是动作目录前置数据缺口。
