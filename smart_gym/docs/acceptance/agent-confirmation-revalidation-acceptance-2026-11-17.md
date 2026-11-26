# Agent 首次接受草稿的当前条件复核：验收记录

验收日期：2026-11-17（Asia/Shanghai）。最终回归完成时间：19:42:35 +08:00。

## 1. 验收结论

本轮用户已经完成业务实现，授权修改测试并验收。本轮只修改测试并新增本验收记录，未修改业务源码、数据库迁移、配置或前端，未自行提交 Git。

最终相关回归：**22 个测试类，460 项通过，0 失败、0 错误、0 跳过，BUILD SUCCESS**。

其中：

| 测试类 | 项数 | 结果 |
| --- | ---: | --- |
| AgentConfirmationIntegrationTests | 161 | 全部通过；原有 115 项基础上新增 46 项 |
| WorkoutConfirmationRevalidatorTests | 9 | 新增；全部通过 |
| HealthProfileLockIntegrationTests | 35 | 全部通过；更新过时迁移版本断言 |

以上三项均包含在最终 460 项中，不能重复相加。最终范围相比此前的 405 项增加 55 项。

## 2. 测试修改

- `src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationIntegrationTests.java`
  - 导入真实 ContextLoader、Revalidator、目录锁、候选加载和资格判定、健康档案及器械服务。
  - 增加 profile Mapper 包扫描，已有 Agent Mapper 扫描覆盖新目录锁 Mapper。
  - 为每个虚构用户初始化 BEGINNER 健康档案，保持徒手需求的既有成功夹具有效。
  - 更新清理逻辑，恢复测试改动的动作状态、审核资格和难度。
  - 增加 46 项数据库、事务和并发验收。
- `src/test/java/com/jaxon/smart_gym/agent/internal/service/WorkoutConfirmationRevalidatorTests.java`
  - 新增 9 项提取、委派和异常边界单元测试。
- `src/test/java/com/jaxon/smart_gym/profile/internal/service/HealthProfileLockIntegrationTests.java`
  - 最新迁移断言从 V20 更新为 V21，并检查固定目录锁行的 WORKOUT_CATALOG 作用域。

## 3. 新增验收覆盖

### 当前条件与计划周期

- 无变化的草稿继续接受并保存。
- 健康限制覆盖计划中段、恰好开始/结束边界、无开始/结束边界时被发现；完全不重叠和 inactive 限制不误阻止。
- 结束早于开始的非法限制不能被忽略；未知类型即使表面上位于计划之后，也不能被视为无限制。
- medicalNotice 为 null、空串或空白可继续；非空文本（包括“无”）按首版保守策略阻止自动接受。
- 当前档案缺失、经验缺失/未知、经验降低时被阻止。
- 动作停用、取消审核或当前难度提高时被阻止。
- PROFILE 器械配置缺失、数量不足或器械目录停用时被阻止；恢复后可同键重试。
- 当前档案的训练天数/时长默认值不会覆盖持久化的原始明确需求。
- 指定动作跨训练日去重，按确定顺序传入 recheckByIds；42 个指定动作全部传递，不走生成筛选或 40 项截断。

### 事务、幂等与分支

- 当前条件变化返回 409 / AGENT_CONFIRMATION_CONDITIONS_CHANGED。
- 失败后无正式计划，Run 保持 WAITING_CONFIRMATION / PENDING，无成功审计、无新的幂等占用；同时比较失败前后 Run、计划、审计及幂等快照。
- 条件恢复后使用同一个 key-original 可成功接受。
- 已成功请求在当前档案/动作审核变化之后，仍可同键重放或使用新键恢复同一决定，不新建计划或成功审计。
- 拒绝无需读取当前档案或目录锁；过期处理先于当前条件复核，沿用 COMPLETED / EXPIRED 语义。
- 新服务通过真实 Spring 代理，在缺少事务时拒绝 MANDATORY 调用。
- 继承默认/REPEATABLE_READ 事务时明确失败且回滚；恢复为正常入口后同键可用。
- 目录锁拒绝只读事务；目录锁记录丢失属于内部状态错误，不伪装为用户条件变化，并完整回滚。
- 锁、上下文加载、动作复核中的数据库故障保留原异常，不转换为业务 409。

### 并发

以下使用真实 MySQL 的独立事务、CountDownLatch 和有界 Future 等待，未用 mock 替代锁：

- 多个目录共享锁可以同时获得；目录维护独占锁等待共享事务提交。
- 目录维护先获得独占锁并停用动作时，确认事务等待；即使确认此前已经普通读取过旧的 ACTIVE 状态，也会在维护提交后发现当前 INACTIVE 状态并回滚。
- 健康档案写事务先锁定用户并更新限制时，确认等待写事务提交，随后发现新限制。
- 确认先获得用户锁并保存时，后续健康档案写入等待确认提交；该写入不影响已成功结果重放。

目录并发保证以所有目录维护事务遵守同一 guard 锁协议为前提。本轮没有新增公共目录管理接口。

## 4. 执行与修复过程

1. 第一轮确认集成验收：161 项通过，0 失败/错误/跳过。
2. 复核器单元测试：9 项通过。首次在沙箱内 Mockito Java agent 无法附加；使用获准环境执行后通过，不将该环境错误计为实现失败。
3. 第一轮相关回归：460 项中唯一失败为旧健康档案锁测试预期 V20，而实际迁移到 V21。修正断言并增加固定目录锁行校验。
4. 最终完整重跑上述相关范围：460 项全部通过。

未发现本轮范围内需修改业务实现的失败。

## 5. 命令和日志

在 `/Volumes/ORICO/project/SpringAI/smart_gym` 执行：

```bash
mvn -o -Dtest=AgentConfirmationIntegrationTests test
mvn -o -Dtest=WorkoutConfirmationRevalidatorTests test
mvn -o '-Dtest=com.jaxon.smart_gym.agent.**.*Tests,AgentWorkoutPlanPersistenceTests,WorkoutPlanActivationTests,WorkoutPlanMapperTests,HealthProfileLockIntegrationTests,UserEquipmentIntegrationTests,UserEquipmentControllerTests' test
```

日志：

- 首轮确认专项：`/tmp/smartgym-confirmation-revalidation-focused-20261117.log`
- 复核器单元：`/tmp/smartgym-confirmation-revalidator-unit-20261117.log`
- 包含旧迁移断言失败的首轮回归：`/tmp/smartgym-confirmation-revalidation-regression-20261117.log`
- 最终通过回归：`/tmp/smartgym-confirmation-revalidation-regression-final-20261117.log`

## 6. 环境和边界

通过离线 Maven、真实 Spring 代理、MyBatis 和本机 Docker 中的独立 mysql:8.4 数据库执行；最终所有相关用例均未跳过。确认及档案锁测试应用 V1 至 V21；既有候选兼容性和初始审核目录测试仍按其固定迁移目标执行。

未调用外部模型、未访问开发数据库、未重启后端、未改变 HTTP 确认开关，未进行浏览器或真实外部模型端到端联调。本记录不声称已将 V21 应用到开发库。

变更前保存了 331 个后端源码/资源、测试及前端源码的 SHA-256 基线：`/tmp/smartgym-confirmation-revalidation-before-20261117.json`。最终比较结果：现有源码仅上述两个测试文件发生变化，另新增一个复核器测试文件；业务、资源和前端文件未变。
