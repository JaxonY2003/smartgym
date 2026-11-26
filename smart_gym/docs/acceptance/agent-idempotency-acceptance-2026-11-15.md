# Agent 确认请求幂等验收（2026-11-15）

验收时间：2026-11-15，Asia/Shanghai。验收对象为用户本次实现的 V20、确认请求指纹、幂等服务、Mapper 及确认事务接线。

## 1. 结论

**最新结论：两处问题已修复，本阶段自动化验收通过。**

修复后专项 151 项、整轮 318 项均为 0 失败、0 错误、0 跳过。修复明细与日志见第 8 节。以下表格保留首次验收结果。

| 首次验收范围 | 执行 | 通过 | 失败 | 错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 指纹 + 确认事务 + 确认 HTTP 专项 | 151 | 140 | 11 | 0 | 0 |
| Agent 与训练计划相关整轮回归 | 318 | 307 | 11 | 0 | 0 |

专项包含在整轮范围内，不能将两轮数字相加。整轮数字依据本次 Maven 日志中的 18 个测试类统计，未累加目录中的历史 Surefire 报告。

整轮完成于 2026-11-15 13:50:32 +08:00，耗时约 47 秒，退出码 1。失败均为断言失败，无环境错误，无容器跳过。

首次验收只新增/修改测试文件和新验收记录，未修改业务文件；随后用户明确授权修复，本次只修正第 5、6 节对应的两处业务代码。Flyway 文件、前端文件和配置未修改。两轮均未调用外部真实模型，也未向开发库写入测试数据。

## 2. 测试文件

| 文件 | 本次操作 | 当前执行数 | 当前通过数 |
| --- | --- | ---: | ---: |
| `src/test/java/com/jaxon/smart_gym/agent/internal/service/ConfirmationRequestFingerprintTests.java` | 新增 | 16 | 16 |
| `src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationIntegrationTests.java` | 接入真实幂等服务，扩充用例与回滚快照 | 115 | 115 |
| `src/test/java/com/jaxon/smart_gym/agent/internal/controller/AgentConfirmationControllerTests.java` | 增加幂等冲突及当前请求 trace 契约 | 20 | 20 |

相对于此前 59 项确认集成 + 17 项确认 HTTP 测试，本次新增 75 次测试执行：集成增加 56，HTTP 增加 3，指纹新增 16。参数化输入与重复并发执行均按 JUnit 的执行次数计算。

为适配现有构造器，测试配置提供了隔离的 NutritionController mock；该依赖目前未参与幂等逻辑。未导入营养业务、不调用模型。保留这处业务依赖，本轮未替用户清理。

## 3. 环境与验收边界

- 本地已启动后端：`GET http://localhost:8080/actuator/health` 返回 HTTP 200，`status=UP`。
- 确认事务：真实 Spring 事务代理、MyBatis、Testcontainers `mysql:8.4`，独立临时数据库。
- 迁移：临时库执行真实 Flyway 迁移到 V20；V18 历史目录用例继续使用其既有历史版本目标。
- 并发：两个独立线程、独立事务竞争真实用户行锁；同键接受/接受、同键接受/拒绝、新键接受/拒绝分别验证。部分关键场景重复 3 次。
- 失败注入：临时 MySQL trigger 在明细、Run、审计、幂等完成更新处主动报错，检查计划、Run、审计和幂等记录整体回滚。
- HTTP 契约：MockMvc、合成 JWT，未改变本地确认开关。健康检查不代替已启动服务上的确认端到端验收。
- 外部模型：全部使用既有 mock/固定样本；未调用 `api.q.ibrain-us.cn`。

首次沙箱内运行受 Docker socket 与 Mockito attach 权限限制，有错误/跳过；已通过正式提权执行同一测试组，取得上表 0 错误、0 跳过的有效结果。首次环境失败不作为业务验收结论。

## 4. 已通过的关键行为

1. 接受创建一份正式训练计划（仍为 DRAFT），拒绝不创建计划；Run 和审计同步提交。
2. 同键同参重放保存的业务结果，不新增计划或审计，不延长已完成记录的保留期。
3. 同键更改 accepted 或 comment 返回 `409 / IDEMPOTENCY_KEY_REUSED`。
4. 新键反向决策仍返回 `409 / AGENT_CONFIRMATION_CONFLICT`，失败事务不留下新幂等记录。
5. comment 前后空白统一规范化，null 与空字符串区分。
6. 幂等键区分大小写与尾部空格；同一用户的不同 Run 路径可以复用相同键；数据库唯一约束包含用户维度。
7. 幂等重放前仍检查用户与 Run 权限，删除用户不能靠已完成键获取结果。
8. 24 小时有效期前 1 毫秒仍禁止异参复用；达到有效期及超过有效期后允许重新占用原记录，但 Run 的终态保护继续防止重复建计划。
9. 过期记录重新占用后遇到业务冲突，原幂等行内容可整体回滚。
10. 有效期内 PROCESSING 返回处理中冲突；过期 PROCESSING 可被重新占用。
11. 拒绝成功、确认成功和草稿过期 409 的正常结果能保存及重放。草稿过期状态与 SYSTEM 审计能提交。
12. 幂等服务要求已有事务；无外层事务时不执行回调。
13. 明细/Run/审计失败不遗留幂等占用；幂等完成更新失败时接受、拒绝、过期三种决定全部回滚，同键可重试。
14. 并发同键异参只产生一个结果与一次审计，另一请求得到键复用冲突；并发新键接受只创建一份计划。
15. HTTP 幂等冲突保留通用响应结构和 409；重放时响应使用当前请求 traceId。
16. 之前缺少 Idempotency-Key 返回 500 的失败项已保持修复：HTTP 400，且 Service 不被调用。

## 5. 首次失败 A：请求作用域路径缺少斜杠（2 次失败，现已修复）

位置：`src/main/java/com/jaxon/smart_gym/agent/internal/service/ConfirmationRequestFingerprint.java:25`、`:58`。

当前前缀是：

```java
private static final String RUN_PATH_PREFIX = "/api/v1/agent/runs";
```

直接拼接 runId 后得到：

```text
实际：/api/v1/agent/runsrun_test/confirm
预期：/api/v1/agent/runs/run_test/confirm
```

受影响用例：

- `ConfirmationRequestFingerprintTests.scopeIsTheConcreteConfirmationUrl`
- `AgentConfirmationIntegrationTests.storedScopeMatchesActualConfirmationUrl`

影响：存储的 request_path 与实际确认 URL 不一致，指纹中的路径也不符合约定。当前错误字符串仍能稳定定位同一条 Run，不能据此宣称已复现重复创建计划。

修复方案：将前缀末尾补上 `/`，保留后面的拼接逻辑。首次验收时未修改；现已按用户授权完成修复。

## 6. 首次失败 B：结果校验分支与兜底位置错误（9 次失败，现已修复）

位置：`src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationIdempotencyService.java:267` 至 `:290`。

首次验收时，代码把 409 过期判断与最终 `throw invalidStoredResult()` 放在 `200 && code=OK` 的大括号内：

- 409 判断不可能在该分支中命中。
- HTTP 非 200，或者 HTTP 200 但 code 非 OK 时，方法直接结束，非法结果被保存或重放。

应将三部分放在正确层级：

1. `200 / OK`：仅允许 REJECTED + 空资源，或 CONFIRMED + 一条合法 WORKOUT_PLAN 资源。
2. 独立的 `409 / AGENT_DRAFT_EXPIRED`：仅允许 COMPLETED + 空资源。
3. 方法末尾无条件兜底 `throw invalidStoredResult()`，其余组合全部拒绝。

实际失败的负向场景：

| 用例来源 | 输入 | 预期 | 实际 |
| --- | --- | --- | --- |
| 新执行结果 | 201 / OK / REJECTED | 拒绝并回滚 | 被保存 |
| 新执行结果 | 400 / INVALID_REQUEST / REJECTED | 拒绝并回滚 | 被保存 |
| 新执行结果 | 500 / INTERNAL_ERROR / REJECTED | 拒绝并回滚 | 被保存 |
| 新执行结果 | 409 / AGENT_CONFIRMATION_CONFLICT / COMPLETED | 拒绝并回滚 | 被保存 |
| 新执行结果 | 409 / AGENT_DRAFT_EXPIRED / CONFIRMED | 拒绝并回滚 | 被保存 |
| 新执行结果 | 200 / NOT_OK / REJECTED | 拒绝并回滚 | 被保存 |
| 已存结果篡改 | HTTP 改为 500 | 拒绝重放 | 被重放 |
| 已存结果篡改 | 409 / ANOTHER_CONFLICT / COMPLETED | 拒绝重放 | 被重放 |
| 已存结果篡改 | 409 / AGENT_DRAFT_EXPIRED / CONFIRMED | 拒绝重放 | 被重放 |

这里的新执行结果通过隔离事务中的受控回调注入，不意味着当前确认业务的正常分支会主动生成上述全部错误组合。该组测试验证幂等边界只允许约定结果，另外 3 项重放测试验证已有存储损坏时的保护。

其他损坏记录检查已通过，包括无效记录状态、缺失 HTTP 状态、未知 HTTP 状态、SQL NULL/JSON null/数组响应、缺失/错误 schema、缺少 data、Run 不匹配、空 code/message、错误资源类型/ID、拒绝却带资源、确认却无资源。

首次验收时未代做业务修复；随后已按用户授权调整分支层级，保留全部原断言，修复后通过。

## 7. 复现命令与产物

在后端目录 `/Volumes/ORICO/project/SpringAI/smart_gym` 运行专项：

```bash
mvn -o -Dtest=ConfirmationRequestFingerprintTests,AgentConfirmationIntegrationTests,AgentConfirmationControllerTests test
```

整轮：

```bash
mvn -o -Dtest='com.jaxon.smart_gym.agent.**.*Tests,AgentWorkoutPlanPersistenceTests,WorkoutPlanActivationTests,WorkoutPlanMapperTests' test
```

日志：

- 沙箱内首次尝试：`/tmp/smartgym-idempotency-focused-20261115.log`（存在环境限制，不作为验收依据）。
- 有效专项：`/tmp/smartgym-idempotency-focused-full-20261115.log`。
- 有效整轮：`/tmp/smartgym-agent-idempotency-acceptance-20261115.log`。
- JUnit 报告：`smart_gym/target/surefire-reports/`。
- 业务文件验收前哈希基线：`/tmp/smartgym-business-baseline-20261115.json`。

修复后已达到 0 失败。下一步推进当前档案、器械及动作目录条件的确认前复核；前端确认入口继续保持原状。


## 8. 用户授权修复与复测（2026-11-15）

用户明确要求“请你修复，然后分析下一步应该实现什么”。本次仅修改：

1. `ConfirmationRequestFingerprint.java`：将路径前缀改为 `/api/v1/agent/runs/`。
2. `AgentConfirmationIdempotencyService.java`：将过期结果判断与兜底异常移到 `200 / OK` 分支之外。

未放宽任何测试断言；本次未再次修改测试源文件。

| 修复后验收范围 | 执行 | 通过 | 失败 | 错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 专项 | 151 | 151 | 0 | 0 | 0 |
| Agent 与训练计划相关整轮回归 | 318 | 318 | 0 | 0 | 0 |

专项完成于 2026-11-15 13:56:18 +08:00，整轮完成于 13:57:47 +08:00。专项包含在整轮范围内，不相加。

有效日志：

- `/tmp/smartgym-idempotency-fix-focused-full-20261115.log`
- `/tmp/smartgym-agent-idempotency-fixed-acceptance-20261115.log`

本次沙箱内首次运行仍有 Mockito/Docker 环境限制，日志为 `/tmp/smartgym-idempotency-fix-focused-20261115.log`；已通过正式提权执行同一专项及整轮，以上表有效结果为准。

对照 `/tmp/smartgym-before-idempotency-fix-20261115.json` 的 300 个业务与前端文件基线，预期仅上述两个 Java 文件发生变化。保留现有未提交修改，未提交 Git，未重启或改变用户后端运行配置。自动化通过表示本阶段实现通过已执行用例，不代表确认入口、浏览器联调或当前条件复核已完成。

## 9. 下一阶段分析：首次接受时复核当前条件（尚未实现）

### 9.1 现有服务的复用边界

- `AgentConfirmationService.decideLocked()` 在原草稿校验后立即调用 `WorkoutService.createConfirmedAgentPlan()`，当前未读最新用户条件。新增复核应接在两者之间，仅用于首次接受。
- `WorkoutService.createConfirmedAgentPlan()` 继续复用，仍在外层事务中创建 AGENT / DRAFT 计划。
- `WorkoutExerciseCandidateLoader` 已有动作审核、难度、器械数量、主要肌群及禁忌数据检查，但 `load()` 还会排序、按肌群覆盖筛选，并截断到 40 个。应抽取共享资格规则，并提供按草稿全部去重动作 ID 复核的入口，不能直接用 `load()` 返回的前 40 个做成员判断。
- `UserEquipmentService.replaceConfiguration()` 已锁 `sys_user` 用户行；`HealthProfileService.saveProfile()`、`replaceHealthConstraints()` 尚未遵循同一锁协议。需要在查询或修改档案前获得同一用户行锁；健康限制为空时也依靠稳定用户行串行化。
- `DefaultHealthCoachContextLoader` 当前按单个 targetDate 过滤限制，LOAD_CONTEXT 步骤只存历史消息数量，不是完整用户快照。确认复核应读取当前有效限制，对计划起止日期做区间重叠检查。
- `member_profile.medical_notice` 可从 `getProfile()` 取得，但当前 `HealthCoachContext` 未包含它。建议明确首版策略：非空且未结构化审核的 medicalNotice 转人工复核，不能声称已完成文本医学适配。
- 当前训练目录服务暴露的是读取入口。公共目录更新的一致性需要单独定义协议：按固定顺序锁住草稿动作与依赖目录行，修改关系的写入方先锁所属动作；复核使用当前读。只有目录写入也遵循该规则，才能声明目录更新与确认之间的并发保护。不能依靠普通重查或内层 `@Transactional(readOnly=true)` 保证这一点。

### 9.2 建议的执行顺序

| 顺序 | 工作 | 交付/验收 | 参考工作量 |
| --- | --- | --- | --- |
| 1 | 统一用户状态写入的用户行锁 | 档案、健康限制、器械与确认互斥，先取锁再查询；真实并发测试覆盖先后提交 | 半天 |
| 2 | 抽取共享动作资格规则，增加按 ID 复核入口 | 生成仍最多返回 40 个，复核检查全部指定 ID；超过 40 个合法候选时不误拒草稿 | 半天至一天 |
| 3 | 新增 `WorkoutConfirmationRevalidator` 并接入首次接受 | 读取当前档案/器械与计划周期内健康限制，校验当前目录及用户可执行性；保持原需求与草稿一致性 | 半天 |
| 4 | 补齐目录并发协议与专项回归 | 条件变化、回滚、重放/拒绝边界全部通过，再开放前端 | 半天至一天 |

以上为学习与实现的估计，不是固定工期。本次只完成两处修复，没有提前实现本节业务。

### 9.3 确认与幂等语义

- 重放已完成的同键请求，或新键对已确认 Run 作相同决定：返回原结果；不重新执行首次接受的复核。
- 首次接受：原草稿与需求/候选快照校验 → 当前条件复核 → 保存计划、更新 Run、保存审计与幂等结果；在同一事务中完成。
- 拒绝：继续不依赖动作当前可用性，条件变化后用户仍能拒绝。
- 草稿过期：沿用现有过期状态、审计及 409 结果提交逻辑，先于接受复核处理。
- 当前条件不再允许首次接受：建议 `409 / AGENT_CONFIRMATION_CONDITIONS_CHANGED`，Run 保持 WAITING_CONFIRMATION / PENDING，事务回滚，不缓存这次失败、不遗留 PROCESSING。修正条件后可同键重试。
- 原需求继续作为草稿一致性依据；本阶段不重新调用模型解释用户需求，也不静默替换动作或修改用户已预览内容。

### 9.4 下一阶段的关键用例

1. 无变化时首次接受成功。
2. 生成后新增与计划区间重叠的健康限制，接受被阻止；仅在未来计划中段生效的限制也能发现。
3. 与计划完全不重叠的限制按既定规则不误阻止。
4. 用户实体器械数量从满足降至不足，接受被阻止；徒手场景按原 equipmentScope 校验。
5. 草稿动作被停用、取消 Agent 审核、难度提高、必需器械或主要肌群变更时，复核按当前规则处理。
6. 合法动作超过 40 个、近期训练历史改变排序，不误拒原本仍合法的草稿动作。
7. 档案/健康限制/器械写入与接受并发时，结果符合串行顺序；目录修改也按定义的锁协议验证。
8. 条件复核失败不保存计划、不改 Run、不留审计/幂等占用；条件恢复后同键可重试。
9. 已成功结果在后续条件变化后仍可重放；拒绝与过期处理不被接受复核阻断。
