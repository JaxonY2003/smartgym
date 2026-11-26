# 共享动作资格与按 ID 复核：清理及测试记录（2026-11-17）

> 最新复验（2026-11-17 10:04 +08:00）：用户授权修正名称校验后，已补回 Evaluator 名称检查。候选专项 **84/84 通过**，Agent 与相关业务回归 **405/405 通过，0 失败、0 错误、0 跳过**。本阶段通过验收；下文第 1—5 节保留修复前记录，第 6 节为修复后结果。

## 1. 结论

测试构造参数及 Mapper 桩已同步，WorkoutExerciseCandidateLoader 中已迁移的旧实现已清理，编译通过。整轮验收尚未全绿：相关回归 405 项，402 通过、3 失败、0 错误、0 跳过。三个失败分别对应 null、空字符串、空白字符串动作名称，均由共享 Evaluator 遗漏原有名称检查引起。

按本轮请求，仅修改测试和 Loader 清理；未修改 WorkoutExerciseEligibilityEvaluator、复核结果模型或确认事务接线。用户可在 Evaluator 中补回名称检查，再运行保留的失败用例复验。

## 2. 本轮改动

- WorkoutExerciseCandidateLoader 从 560 行清理为 449 行，净减少 111 行。
- 删除未使用的 DIFFICULTY_LEVELS、MUSCLE_ORDER、primaryMuscles、checkEquipment、parseContraindications、difficultyLevel、exclude、EquipmentCheck，以及旧 JsonMapper 依赖和相关 import。
- 保留现有生成筛选、排序、40 个上限、器械快照校验、共享目录查询和按 ID 复核逻辑；更新类注释区分两个入口的事务边界。
- 修正三处手动构造 Loader 的测试，最后一个依赖改为真实 WorkoutExerciseEligibilityEvaluator。
- 增加 ExerciseMapper.selectByIds 的测试桩。
- 增加 16 次单元测试执行和 6 项真实数据库集成测试，合计 22 次新增执行。其中 19 次通过，3 次发现名称检查遗漏。

修改的源文件仅有：

1. `src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutExerciseCandidateLoader.java`
2. `src/test/java/com/jaxon/smart_gym/agent/internal/service/WorkoutExerciseCandidateLoaderTests.java`
3. `src/test/java/com/jaxon/smart_gym/agent/internal/service/WorkoutExerciseCandidateIntegrationTests.java`
4. `src/test/java/com/jaxon/smart_gym/agent/internal/service/InitialAgentExerciseCatalogIntegrationTests.java`

另新增本记录。源文件 SHA-256 基线为 `/tmp/smartgym-candidate-cleanup-before-20261117.json`，Loader 原文备份为 `/tmp/smartgym-candidate-loader-before-20261117.java`。比较 325 个后端 main/test 和前端 src 文件，仅上述 4 项内容变化；保留既有未提交修改，未提交 Git。

## 3. 测试结果

### 3.1 候选专项

| 测试类 | 执行 | 通过 | 失败 | 错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| WorkoutExerciseCandidateLoaderTests | 64 | 61 | 3 | 0 | 0 |
| WorkoutExerciseCandidateIntegrationTests | 12 | 12 | 0 | 0 | 0 |
| InitialAgentExerciseCatalogIntegrationTests | 8 | 8 | 0 | 0 | 0 |
| 合计 | 84 | 81 | 3 | 0 | 0 |

2026-11-17 09:52:48 +08:00 完成，BUILD FAILURE，唯一问题是第 4 节的名称检查。

### 3.2 Agent 与相关业务回归

执行 Agent 全部测试、正式计划持久化/激活/Mapper、健康档案锁、用户器械服务及 Controller：405 项，402 通过、3 失败、0 错误、0 跳过。2026-11-17 09:55:28 +08:00 完成，BUILD FAILURE。

两轮范围重叠，不能相加。原有回归范围内的测试保持通过，三个失败均为本轮新增的名称回归用例。确认事务 115 项、草稿流程 13 项、用户状态锁 35 项等既有测试均通过。

### 3.3 已验证的新增行为

- 生成仍最多返回 40 个，按 ID 复核可返回全部 51 个合格动作；真实 MySQL 中也验证了 41 个指定动作完整复核。
- 近期排序不会影响指定动作是否合格。
- 按 ID 读取会明确报告未审核、停用、不存在动作，不会让部分合格结果冒充整体成功。
- 指定 ID 去重、固定顺序，不包含未请求的动作；非法或空 ID 集合在目录查询前失败。
- 每次调用使用传入的经验和器械数量；真实目录难度、器械需求数量、主要肌群状态变化可被后续复核发现。
- 徒手范围、配置未知、健康限制未知或非空等既定规则仍生效；条件不就绪时每个请求 ID 都有明确排除结果。
- 数据库异常继续传播。
- 真实 Spring 代理在没有事务时拒绝 MANDATORY 调用；存在事务时加入调用方事务，能看到调用方自身目录修改，修改随外层事务回滚。

## 4. 唯一未通过问题：共享 Evaluator 遗漏名称检查

位置：`src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutExerciseEligibilityEvaluator.java`，取消审核检查之后、`Integer difficulty = ...` 之前。

当前名称为 null、空或空白的动作会继续执行，到 WorkoutExerciseCandidate 构造时抛出 IllegalArgumentException，导致候选加载异常。按原有规则，应作为动作元数据不合格，返回 EXERCISE_DATA_INVALID 排除原因。

建议补回：

```java
if (exercise.getName() == null || exercise.getName().isBlank()) {
    return rejected(
            exerciseId,
            "EXERCISE_DATA_INVALID",
            "动作名称缺失");
}
```

本轮未写入此业务修改。保留测试 `invalidExerciseNameRemainsAnExplicitCatalogRejection` 的三个参数用例作为后续复验依据。

## 5. 命令与日志

在后端目录执行：

```bash
mvn -o -Dtest=WorkoutExerciseCandidateLoaderTests,WorkoutExerciseCandidateIntegrationTests,InitialAgentExerciseCatalogIntegrationTests test
mvn -o '-Dtest=com.jaxon.smart_gym.agent.**.*Tests,AgentWorkoutPlanPersistenceTests,WorkoutPlanActivationTests,WorkoutPlanMapperTests,HealthProfileLockIntegrationTests,UserEquipmentIntegrationTests,UserEquipmentControllerTests' test
```

- 专项日志：`/tmp/smartgym-candidate-cleanup-focused-20261117.log`
- 相关回归日志：`/tmp/smartgym-candidate-cleanup-regression-20261117.log`

测试通过获准的离线 Maven 运行，真实访问本机 Docker 的独立 mysql:8.4 容器。候选数据库类固定验证 V16 → V17 兼容性，初始目录类固定验证 V18；其他确认/状态测试按各自配置运行迁移。没有把 Docker 跳过当成通过。

未调用外部模型、未访问开发数据库、未重启后端、未改变确认开关。当前条件加载、整个计划周期的健康限制和 medicalNotice 处理、公共目录并发协议，以及 WorkoutConfirmationRevalidator 的首次接受接线仍属于后续工作，本次测试通过部分不代表这些能力已经实现。

## 6. 用户授权后的名称校验修复与复验

### 6.1 实际修改

在 WorkoutExerciseEligibilityEvaluator 的审核资格检查后、难度判断前补回 name == null / name.isBlank() 检查，返回 EXERCISE_DATA_INVALID，不再让非法名称进入候选构造。扩展原有三个参数用例，同时验证 load() 与 recheckByIds() 两个入口；测试执行数量未增加。

本轮只修改 Evaluator 和 WorkoutExerciseCandidateLoaderTests 两个源文件；比较 325 个后端 main/test 和前端 src 文件确认其余内容无变化。基线：`/tmp/smartgym-candidate-name-fix-before-20261117.json`。本轮未修改确认业务接线，保留既有未提交修改。

### 6.2 复验结果

| 范围 | 执行 | 通过 | 失败 | 错误 | 跳过 | 完成时间（+08:00） |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| 候选专项 | 84 | 84 | 0 | 0 | 0 | 2026-11-17 10:01:39 |
| Agent 与相关业务回归 | 405 | 405 | 0 | 0 | 0 | 2026-11-17 10:04:01 |

两轮均 BUILD SUCCESS；范围重叠，不相加。命令与第 5 节相同。本次真实执行独立 MySQL 容器测试；未调用外部模型、未访问开发数据库、未重启后端或修改确认开关。

日志：

- `/tmp/smartgym-candidate-name-fixed-focused-20261117.log`
- `/tmp/smartgym-candidate-name-fixed-regression-20261117.log`

## 7. 下一步：首次接受时复核当前条件（分析，未实施）

当前 AgentConfirmationService.decideLocked() 在 loadAndValidateSavedDraft(run) 后直接创建计划，尚未调用 recheckByIds()。原有快照校验必须保留；新复核接在它与 createConfirmedAgentPlan() 之间，仅作用于首次接受。

建议拆为三个学习步骤：

1. 新增 WorkoutConfirmationContextLoader 和必要的只读结果模型。加入已有确认事务，在用户锁之后读取 HealthProfileService.getProfile()、listHealthConstraints() 以及 UserEquipmentService.getConfiguration()。按原始计划区间过滤 active 健康限制；明确保留 medicalNotice。无需调用模型或加载排序历史。
2. 新增 WorkoutConfirmationRevalidator。接收已校验草稿及原始 WorkoutPlanRequirements，提取草稿全部去重动作 ID，复用 recheckByIds()，要求 allEligible()。由于现有 loadAndValidateSavedDraft() 只返回草稿，建议改为返回包含草稿和已校验原始需求的内部记录，避免再次查询或重新解析需求。
3. 接入首次接受事务，补齐公共目录锁/当前读协议与确认集成测试，然后再开放前端确认。重放、拒绝和过期路径沿用已有顺序。

健康限制按区间重叠判断（端点包含）：(startedOn 为空或 startedOn <= plan.endsOn) 且 (endedOn 为空或 endedOn >= plan.startsOn)。已 active 但日期非法、信息不可判定时不应默认为无限制。现有 DefaultHealthCoachContextLoader.load() 只按一个 targetDate 过滤，且 HealthCoachContext 未携带 medicalNotice，不能直接用于覆盖整个计划的确认复核。首版建议对非空未结构化 medicalNotice、与计划重叠的有效健康限制进入人工复核。

本次需求中的目标、日期、训练天数和时长仍以原始已保存 WorkoutPlanRequirements 为依据。当前解析器允许用户显式需求覆盖档案默认值，因此不能在确认时重新解析并静默用最新档案默认值覆盖原需求。当前可执行性检查使用当前经验、器械及健康限制；若要将新的训练天数/时长档案字段改为硬约束，需要先定义产品规则。

首次接受条件不满足时，建议在事务内抛出 BusinessException：409 / AGENT_CONFIRMATION_CONDITIONS_CHANGED。要求无计划创建、Run 保持 WAITING_CONFIRMATION / PENDING、无成功审计、无新 PROCESSING/失败结果占用；条件恢复后同键可重试。已成功结果在后续条件变化后仍正常重放。

验收重点：无变化可接受；生成后器械不足/经验降低/取消审核被阻止；计划中段才生效的限制也被发现；完全不重叠的限制不误阻止；medicalNotice 按保守策略处理；失败完整回滚且同键可重试；重放/拒绝/过期行为不变；超过 40 个候选及近期排序变化不误拒；用户状态与确认串行一致。公共目录目前暴露读取接口，未来管理端或维护脚本也需遵守同一目录锁协议，普通重查和 MANDATORY 注解本身不能保证目录并发一致性。
