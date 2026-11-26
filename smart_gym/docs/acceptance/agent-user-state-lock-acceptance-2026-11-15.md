# Agent 用户状态行锁验收（2026-11-15）

验收对象：用户新增的 `MemberProfileMapper.lockOwnerForProfileChange()` 及 `HealthProfileService` 两条写路径的锁接入。

> 最新复验（2026-11-15 16:02 +08:00）：用户已将锁 SQL 修复为 `FOR UPDATE`。联合专项 **180/180 通过**，完整相关回归 **383/383 通过，0 失败、0 错误、0 跳过**。本阶段用户状态锁验收通过。下文第 1—7 节保留首次失败记录，修复后结果见第 8 节。

## 1. 结论

**未通过。阻塞原因是锁定 SQL 将 `FOR UPDATE` 写成了 `FROM UPDATE`。**

实际位置：`src/main/java/com/jaxon/smart_gym/profile/internal/mapper/MemberProfileMapper.java:29`。

MySQL 实际执行返回 `SQLSyntaxErrorException`，Spring 转换为 `BadSqlGrammarException`。保存档案和替换健康限制都会在获取锁阶段失败，尚未进入实际业务写入。

本次不修改业务文件，只新增测试与本验收记录。验收前后比较 300 个业务及前端文件的 SHA-256，未发现内容变化；未提交 Git，保留既有未提交修改。

## 2. 有效执行结果

| 本次联合专项 | 执行 | 通过 | 断言失败 | 执行错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| AgentConfirmationIntegrationTests | 115 | 115 | 0 | 0 | 0 |
| UserEquipmentIntegrationTests | 12 | 12 | 0 | 0 | 0 |
| UserEquipmentControllerTests | 18 | 18 | 0 | 0 | 0 |
| HealthProfileLockIntegrationTests（新增） | 35 | 11 | 13 | 11 | 0 |
| **合计** | **180** | **156** | **13** | **11** | **0** |

随后对新增 35 项单独复跑，结果仍为 11 通过、13 断言失败、11 执行错误、0 跳过。复跑与联合专项重叠，不能相加。

新增样本在复跑前收窄了目标输入和医疗说明参数，避免把既有的大小写目标去重、null 医疗说明清空语义混入本次锁验收；最终保留的测试检查用户锁、基本保存和事务边界。

这 24 次不通过均可追溯到同一条 `FROM UPDATE` SQL：

- 11 次执行错误：Mapper 实际执行、保存/替换流程、写入后持锁等场景直接遇到 SQL 语法错误。
- 13 次断言失败：本应等待用户锁的异步请求直接报错；本应返回业务 401 的场景得到 SQL 异常；回滚测试尚未到达预定注入点。
- 没有容器跳过，也没有将 Docker/Mockito 环境故障当成业务失败。

本次没有重跑全部 Agent 回归。之前修复幂等后的 318 项通过是历史结果，本次不能称为 318 项重新通过。

## 3. 测试环境与边界

- 真实 Spring 事务代理、真实 MyBatis、Testcontainers `mysql:8.4`。
- 新增测试临时数据库名 `profile_lock_test`；Flyway 全迁移到 V20。
- 并发线程使用独立连接/事务；确认锁侧使用确认服务实际依赖的 `WorkoutPlanMapper.lockOwnerForPlanChange()`，器械侧使用现有 Mapper/Service。
- 测试没有调用外部模型、没有使用已启动后端或开发数据库，没有改变确认开关。
- 测试需要 Docker，通过正式提权运行离线 Maven。
- 日志与报告只读取本次执行结果，未累加历史 Surefire 文件。

## 4. 已通过与暂时无法验证的内容

新增 11 项通过：

1. HealthProfileService、UserEquipmentService 均为事务代理，临时数据库到 V20（1 项）。
2. null、0、负数 userId 在两条写路径被拒绝（6 项）。
3. 两条写路径加入只读事务时，在 SQL 前失败（2 项）。
4. 绕过 Spring 代理且没有事务时，两条写路径在 SQL 前失败（2 项）。

从代码可见，两个写方法都在查询档案前调用锁定 helper，事务检查也已接入。但 SQL 修复前，不能据此宣称锁已生效。

已经写入、仍等待修复后验证的测试包括：

- 首次创建与更新档案，首次保存与替换健康限制，空/null 限制列表。
- 不存在或已删除用户拒绝写入。
- 档案/健康限制写入等待现有计划锁或器械锁（4 个组合）。
- 档案/健康限制写方法返回后，用户锁仍由外层事务持有，阻塞计划锁或器械修改（4 个组合）。
- 尚无档案时，档案保存与健康限制替换并发，在取锁后读取状态，避免同时创建。
- 锁住用户 A 不阻塞用户 B 的正常写入。
- training_goal / health_constraint 中途失败时，档案、目标、健康限制整体回滚，随后另一线程可重试。

回滚用例检查异常确实来自预定 trigger 的 `profile lock acceptance failure`，避免把获取锁时的语法错误误算成回滚验收成功。

## 5. 最小修复

将现有 SQL 的最后一行：

```sql
FROM UPDATE
```

改为：

```sql
FOR UPDATE
```

完整预期 SQL：

```sql
SELECT id
FROM sys_user
WHERE id = #{userId}
  AND deleted_at IS NULL
FOR UPDATE
```

本轮保留失败用例，未代改业务代码。

## 6. 复现命令与产物

后端目录执行：

```bash
mvn -o -Dtest=HealthProfileLockIntegrationTests test
```

联合专项：

```bash
mvn -o -Dtest=HealthProfileLockIntegrationTests,UserEquipmentIntegrationTests,UserEquipmentControllerTests,AgentConfirmationIntegrationTests test
```

新增文件：

- `src/test/java/com/jaxon/smart_gym/profile/internal/service/HealthProfileLockIntegrationTests.java`
- `docs/acceptance/agent-user-state-lock-acceptance-2026-11-15.md`

日志：

- `/tmp/smartgym-profile-lock-focused-20261115.log`
- `/tmp/smartgym-profile-lock-new-tests-20261115.log`

业务文件基线：`/tmp/smartgym-profile-lock-before-20261115.json`。

## 7. 下一步分析

先修复 SQL 并复测上述 35 项；通过后，再推进“共享动作资格规则及按 ID 复核入口”。当前确认路径在原草稿校验后直接调用正式计划保存，只检查生成时快照；当前条件复核仍未实现。

建议下一小步的交付：

1. 从 WorkoutExerciseCandidateLoader 抽出可复用的动作资格判断，覆盖动作 ACTIVE、Agent 审核标记、难度与当前经验、主要肌群、休息时间、必需器械与数量、禁忌 JSON 完整性。
2. 保留现有生成入口的排序与最多 40 个候选规则，新增按草稿实际去重动作 ID 加载和复核的入口；该入口不做前 40 个截断，不受近期动作排序影响。
3. 检查所有请求 ID 都有明确结果：不存在、停用、取消审核、数量不足等应列出原因，不能因为查询过滤而静默忽略。
4. 首先完成上述共享规则和测试，再新增 WorkoutConfirmationRevalidator，接在原草稿校验与创建计划之间，仅执行首次接受的当前条件复核。

下一小步验收至少包括：原 48 项候选单元测试与候选数据库测试保持通过；合法候选超过 40 个时，确认复核仍能检查第 41 个合法动作；历史排序变化不误拒；取消审核、停用、经验下降、器械不足能准确拒绝。

后续接线还需要补齐两点：

- 读取当前健康限制时检查其有效期与整个计划周期的重叠，不能只沿用 DefaultHealthCoachContextLoader 的单日期过滤；medicalNotice 的人工复核策略需明确。
- 公共动作/器械/肌群目录及关联写入要定义共同锁或版本协议；统一用户锁只覆盖遵守协议的用户状态写路径，不能自动保护公共目录。

确认语义继续保留：已成功请求正常重放；拒绝不依赖动作资格；过期处理沿用已实现逻辑；首次接受的条件复核失败应整体回滚，不留下 PROCESSING 占用，也不创建计划。

## 8. SQL 修复后的复验（2026-11-15）

用户将 `MemberProfileMapper.java:29` 改为 `FOR UPDATE`，本轮没有修改业务代码或测试代码，只更新本记录。

### 8.1 复验结果

| 验证范围 | 执行 | 失败 | 错误 | 跳过 | 结果 |
| --- | ---: | ---: | ---: | ---: | --- |
| 用户锁、器械、确认事务联合专项 | 180 | 0 | 0 | 0 | BUILD SUCCESS，16:00:25 +08:00 完成 |
| Agent 全部测试、计划持久化/激活/Mapper、用户状态相关回归 | 383 | 0 | 0 | 0 | BUILD SUCCESS，16:02:00 +08:00 完成 |

两轮范围有重叠，不相加。35 项 HealthProfileLockIntegrationTests 在两轮均真实执行通过。确认事务 115 项、器械服务 12 项、器械 Controller 18 项均通过。完整回归包含原候选单元测试 48 项、候选数据库测试 6 项、初始动作目录测试 8 项。

修复后验证了：首次保存和更新档案/目标、替换或清空健康限制；无效/不存在/已删除用户；无事务和只读事务守卫；档案/限制与计划锁/器械锁双向等待；无档案时的并发创建；不同用户独立；注入目标/限制插入失败后整体回滚并释放锁、随后另一线程可重试。

### 8.2 命令与日志

```bash
mvn -o -Dtest=HealthProfileLockIntegrationTests,UserEquipmentIntegrationTests,UserEquipmentControllerTests,AgentConfirmationIntegrationTests test
mvn -o '-Dtest=com.jaxon.smart_gym.agent.**.*Tests,AgentWorkoutPlanPersistenceTests,WorkoutPlanActivationTests,WorkoutPlanMapperTests,HealthProfileLockIntegrationTests,UserEquipmentIntegrationTests,UserEquipmentControllerTests' test
```

- 联合专项日志：`/tmp/smartgym-profile-lock-retest-focused-20261115.log`。
- 完整相关回归日志：`/tmp/smartgym-profile-lock-retest-regression-20261115.log`。
- 本轮业务基线：`/tmp/smartgym-profile-lock-retest-business-before-20261115.json`。
- 比较本轮前后 300 个后端 main/前端 src 文件 SHA-256，0 变化。保留既有未提交修改，未提交 Git。

### 8.3 结论和边界

用户状态行锁通过本阶段验收，可以推进共享动作资格规则及按草稿动作 ID 复核入口。测试使用独立 MySQL 容器、真实 Spring 事务/MyBatis；未访问开发数据库，未调用外部模型，未重启后端或改变确认开关。

用户行锁保护遵守相同协议的用户状态写路径；公共目录并发协议、计划整个周期的健康限制/medicalNotice 复核、首次接受接线及浏览器端到端验收仍属于后续工作。本文中的 383 项通过不代表这些后续能力已经实现。下一步代码只在回复中提供，未写入业务文件，尚未纳入本轮 383 项验收。
