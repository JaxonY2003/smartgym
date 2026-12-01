# 已保存训练计划的训练日修订：前端与测试验收

日期：2026-11-27（Asia/Shanghai）。

## 当前生效规则（本轮优化）

| 来源计划 | 确认保存 | 激活与展示 |
| --- | --- | --- |
| 从未激活、没有训练记录、未被替代的 DRAFT | 原地更新该训练日星期，计划版本加一；计划、训练日、动作 ID 保持 | 仍需手动激活，列表只有原计划 |
| 已启用过或已有训练记录的 DRAFT / ACTIVE / PAUSED | 新建关联来源的修订草稿，原计划内容保持 | 激活前同时显示；手动激活修订版后旧版转入历史 |
| 已被新版替代的历史版本 | 拒绝修订、激活与恢复 | 可查看原记录，可跳转新版 |

两种保存方式均记录修改前后的完整审计。旧的待确认快照缺少 saveMode 时仍按“另存新版”确认，避免改变用户当时看到的确认含义。

下文早先验收记录按实施时间保留；涉及“确认总是新增一份计划”的描述仅适用于旧行为，以本节规则为准。

## 本次修改

- 训练计划详情为 DRAFT、ACTIVE、PAUSED 计划增加“让 Agent 调整训练日”入口，携带计划 ID 和版本。
- 进入时创建独立对话，不自动发消息。计划修订模式固定显示于聊天区顶部，支持主动退出。
- 修订目标绑定当前用户和会话；通过路由参数支持刷新续聊。恢复时向服务端查询会话归属，拒绝其他账号的绑定和非法参数。
- 每轮发送携带 workoutRevision；退出、切换会话、登出或切换账号时清除。首次读取登录用户信息时保留合法入口。异步创建会话迟到结果不能绑定到其他账号。
- SSE、Run 查询和历史消息恢复均保留 revision；展示原计划版本、星期前后差异、内容保持说明和返回原计划入口。
- 沿用 WORKOUT_PLAN 确认与手动激活；过期或来源变化时引导回原计划重新发起。
- 修正后端修订服务的暂停状态拼写 PAUSE → PAUSED。其余新增后端修订业务代码保留用户实现。
- 适配新增构造参数、测试 Spring 配置依赖；补充复制完整性、状态合并、指纹、任务恢复、来源版本和确认保存/激活验收。

## 验证结果

- 后端相关测试：551 项通过，0 跳过。第一次回归中的 471 项通过；修正饮食/训练组合测试配置缺失的 AvoidedExerciseService 注入后，该类 80 项全部通过。
- 前端全量 Node 测试：224 项通过。
- 浏览器：计划修订 4 项、原训练反馈调整 8 项、已有确认流程 19 项，共 31 项通过。
- vue-tsc 与 Vite 构建通过。现有 dashboard 大于 500 kB 的构建提示仍存在。
- git diff --check 通过。
- 人工查看浏览器截图：/tmp/smartgym-revision-diff.png、/tmp/smartgym-revision-saved.png。

后端覆盖类：WorkoutPlanRevisionTests、AgentMessageRequestFingerprintTests、AgentTaskSnapshotCodecTests、WorkoutTaskStatePolicyTests、WorkoutTaskStateTests、AgentOnDemandContextOrchestratorTests、MealRecordPreviewIntegrationTests、AgentConfirmationIntegrationTests、AgentWorkoutDraftFlowIntegrationTests、AgentMessageIdempotencyIntegrationTests、AgentTaskReliabilityIntegrationTests、WorkoutTaskStateIntegrationTests。

新增数据库集成场景：两轮澄清跨 Run 恢复，确认只创建一份 DRAFT，原计划保留，手动激活后旧计划 PAUSED；原计划版本变化时确认失败且无资源；不能读取他人计划。模型调用回调断言不持有数据库事务。

## 测试边界

后端数据库集成测试使用隔离 MySQL 8.4 Testcontainers；模型、部分档案及目录资格使用本地替身，计划复制专项使用真实结构校验器。浏览器运行真实 Vue 页面，所有 API 使用测试替身。未连接开发数据库，未调用外部模型，未部署；这不是实际模型到浏览器的在线端到端验证。

## 复现

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 /Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml '-Dtest=WorkoutPlanRevisionTests,AgentMessageRequestFingerprintTests,AgentTaskSnapshotCodecTests,WorkoutTaskStatePolicyTests,WorkoutTaskStateTests,AgentOnDemandContextOrchestratorTests,MealRecordPreviewIntegrationTests,AgentConfirmationIntegrationTests,AgentWorkoutDraftFlowIntegrationTests,AgentMessageIdempotencyIntegrationTests,AgentTaskReliabilityIntegrationTests,WorkoutTaskStateIntegrationTests' test
npm --prefix smart-gym-web test
npm --prefix smart-gym-web run build
```

启动前端后设置 SMARTGYM_PLAYWRIGHT_MODULE 为本地 Playwright 模块路径、SMARTGYM_WEB_URL 为前端地址，依次执行：

```sh
npm --prefix smart-gym-web run test:browser:revision
npm --prefix smart-gym-web run test:browser:adjustment
npm --prefix smart-gym-web run test:browser
```

日志：/tmp/smartgym-revision-backend-tests.log（原始回归）、/tmp/smartgym-revision-backend-integration.log（修正后 80 项）、/tmp/smartgym-revision-web-tests.log、/tmp/smartgym-revision-web-build.log、/tmp/smartgym-revision-browser.log、/tmp/smartgym-revision-adjustment-regression.log、/tmp/smartgym-revision-confirmation-regression.log。


## 2026-11-27 回复显示与历史续答修复

此前测试未检查后端修订澄清的 SSE 正文，浏览器仅覆盖带修订参数的 URL 刷新，不能代表从普通历史列表重新进入。此次补齐如下行为：

- 澄清分支在回复和状态快照提交后发送一次 token，再由 Worker 发送 done。提交失败不发送正文。
- 前端在 SSE 正常结束但缺少正文及草稿时，使用已有 Run/消息恢复链路补取已落库内容。
- 会话详情新增 workoutRevision，仅返回 ACTIVE 会话最新快照中尚待补充且未退出的修订。历史会话选择时恢复修订横幅和请求引用，并防止迟到请求覆盖其他会话或账号。
- 后端在当前请求没有显式修订/反馈调整引用时，读取当前请求之前的状态并继续待补充修订，避免星期短句进入普通计划生成。
- 新增 DELETE /api/v1/agent/conversations/{conversationId}/workout-revision。使用会话锁检查归属和运行中任务，保存退出的快照版本上限，保留历史快照；重新开始修订时不合并已退出任务的星期、追问或 taskId。
- V32__workout_revision_dismissal.sql 新增 agent_conversation.workout_revision_dismissed_version，累计初始化 SQL 和接口文档同步更新。未操作开发数据库，应用重启时由 Flyway 执行迁移。

最终验证：

- 后端 14 个相关测试类：580 项通过，0 跳过；将退出端点归入现有 AgentController、增加 HTTP 归属/幂等测试后，AgentFeedbackIntegrationTests 19 项通过。按最新类结果合计 581 项通过。
- 前端全量 Node 测试：228 项通过；vue-tsc 和 Vite 构建通过，保留原 dashboard 大于 500 kB 的提示。
- 浏览器：修订 6、确认 19、原反馈调整 8、后台恢复 6、消息评价 3，共 42 项通过。
- 新增断言：澄清 token 仅一次且在 done 之前，与数据库正文一致；缺失引用的第二轮继续修订；退出后普通问答不含旧修订提示；退出后重新发起不合并旧星期；归档/他人不可恢复；运行中退出返回冲突；完成事务回滚时正文和快照均不发布。
- 浏览器新增：漏发 token 仍显示已保存正文；跳转普通 /agent 后从历史列表进入、回答周五生成周三到周五的差异；主动退出后重进不再显示修订模式。
- git diff --check 与调整过的浏览器测试文件语法检查通过。

测试均使用隔离 MySQL 和模拟模型、模拟浏览器 API；未调用真实模型，未部署。首次启动 Vite 时依赖优化触发自动重载，使部分浏览器首例失败；预热后重新运行全部受影响套件通过。

主要日志位于 /tmp/smartgym-revision-fix-final-backend.log、/tmp/smartgym-revision-fix-http.log、/tmp/smartgym-revision-fix-web.log、/tmp/smartgym-revision-fix-browser.log 和 /tmp/smartgym-fix-*-browser.log。


## 2026-11-27 徒手计划修订的器械范围修复

根因：计划修订构造需求时固定使用 PROFILE，覆盖了原计划的 BODYWEIGHT_ONLY。未配置器械的账号因此在动作复核前被拦截。

- 根据计划的 confirmed_run_id 查询同一用户已确认 Run 的唯一成功 RESOLVE_WORKOUT_REQUIREMENTS 快照，恢复结构化 equipmentScope。改期后的星期仍从新计划提取。
- 新修订 Run 保存恢复后的需求，确认阶段复用该快照；再次修订已保存的新计划也能继续继承器械范围。手工及无快照旧计划保留 PROFILE；损坏或重复快照返回明确错误，不根据名称猜测徒手条件。
- 复核错误保留前置条件或最多五个动作的具体原因，流式响应和 Run 详情一致；前端在 SSE、后台恢复及历史恢复中展示该业务原因，仅对 WORKOUT_REVISION_UNAVAILABLE 开放详细提示。
- 本次无需新增数据库迁移或接口字段。

验证结果：

- 后端三个相关测试类最终合计 288 项通过、0 失败、0 跳过：WorkoutPlanRevisionTests 28、AgentConfirmationIntegrationTests 175、MealRecordPreviewIntegrationTests 85。前两类在首轮 286 项回归中通过；第三类新增两项错误原因测试后单独重跑 85 项通过。
- 新增真实 Spring/MyBatis/临时 MySQL 与真实动作资格检查：未配置器械的徒手计划改期并确认保存、原计划保持原星期、新计划再次修订、PROFILE 仍要求配置器械、器械不足阻止复核和确认保存、来源快照查询隔离用户。
- 前端全量 Node 测试 232 项通过；vue-tsc/Vite 构建通过，保留已有 dashboard 大于 500 kB 的提示。
- 修订浏览器测试 7 项全部通过，覆盖具体失败原因显示及刷新后恢复。首轮 Vite 依赖预编译导致模块请求失效，预编译完成后重跑通过。
- git diff --check 通过。

测试使用隔离 MySQL 容器及模拟模型/浏览器接口。诊断曾只读核对开发库；修复和测试没有修改开发库、调用真实模型或部署。

日志：/tmp/smartgym-revision-scope-backend.log、/tmp/smartgym-revision-scope-errors.log、/tmp/smartgym-revision-scope-web.log、/tmp/smartgym-revision-scope-build.log、/tmp/smartgym-revision-scope-browser.log。


## 2026-11-27 草稿更新与版本生命周期优化

实现：

- WorkoutPlanRevisionDraft.Revision 增加 saveMode：UPDATE_DRAFT / CREATE_REVISION。前端预览、保存结果说明与服务端持久化方式一致，客户端不能指定保存方式。
- 确认时重新计算修改结果及保存方式，校验来源归属、版本、历史状态和当前使用条件，防止预览后激活或产生训练记录还覆盖原稿。
- UPDATE_DRAFT 只更新已有训练日的 day_of_week，计划 version 加一；不改变原始 confirmed_run_id，首次生成的确认重放和 BODYWEIGHT_ONLY 范围继承继续有效。修订 Run 通过独立审计关联同一计划。
- CREATE_REVISION 保存来源与根计划 ID。激活新版本时同一修订链的已使用旧版进入历史；其他待激活草稿继续可见，其他无关计划仍只按原规则暂停。
- 写入资源、前后快照审计、Run 完成与幂等结果在同一事务内提交；失败全部回滚。重复确认不修改版本、不新增审计，手动来源也支持通过修订 Run 找回同一资源。
- 计划列表新增 view=CURRENT / HISTORY / ALL 过滤并保留服务端分页。页面新增当前／历史入口、计划 ID 与版本、来源／新版跳转，隐藏历史版的激活、恢复和修订入口。
- V33 增加版本关系、首次激活时间和 workout_plan_revision_history；累积建库 SQL 同步。旧记录只根据已确认、同用户的结构化修订来源回填，旧的未使用草稿祖先转入历史，已激活旧修订的来源／已使用旧版也归入历史；不按名称合并，不删除计划或训练记录，不补造过去的审计。

验证：

- 后端专项 295 项通过：28 项修订单元、181 项确认集成、85 项饮食与修订编排、1 项 V32 → V33 真实旧数据升级。
- 后端相关回归 296 项通过：计划激活／Mapper／Agent 计划持久化、任务快照、状态合并、消息幂等、可靠性和按需编排。合计 591 项，0 失败，0 跳过。
- 新用例覆盖原草稿 ID 不变、版本增量、前后快照；已使用与曾激活后改回 DRAFT 的计划不覆盖；手动激活新修订后 CURRENT/HISTORY/ALL 分类正确，原训练记录仍引用旧训练日；历史激活被拒绝；事务故障回滚与创建／修订 Run 双重幂等；旧缺省 saveMode 兼容；跨用户隔离。
- 升级用例覆盖两代修订链、无关同名计划、ACTIVE 来源保留、带训练记录的 DRAFT 保留、跨用户／未确认／自引用／不存在／字符串来源不误关联；已激活旧修订的来源草稿和暂停版自动转入历史。
- 前端 Node 232 项通过，vue-tsc 与 Vite 构建通过。
- 浏览器回归 36 项通过：修订 9、既有确认 19、训练反馈调整 8。修订新增原地更新及激活后历史切换、来源／新版跳转两条完整操作路径；截图位于 /tmp/smartgym-revision-update-draft.png、/tmp/smartgym-revision-history.png。

边界：MySQL 迁移和写操作仅发生在隔离测试容器；浏览器使用真实 Vue 页面与模拟 API。未迁移开发数据库、未调用外部模型、未部署。启动新后端时由 Flyway 执行 V33 后才能使用新增字段；无需手工重复执行累积建库 SQL。

复现后端新增专项：

```sh
TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1 /Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml '-Dtest=WorkoutRevisionLifecycleMigrationTests,WorkoutPlanRevisionTests,AgentConfirmationIntegrationTests,MealRecordPreviewIntegrationTests' test
```
