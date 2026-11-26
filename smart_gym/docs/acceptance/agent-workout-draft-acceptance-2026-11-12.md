# Agent 训练计划草稿阶段验收记录

验收日期：2026-11-12（Asia/Shanghai）。

> 后续更新（2026-11-12，V18）：本文首次验收时的“审核动作数量为 0”已修正。V18 已通过 Flyway 应用到本地开发库，当前开放三个明确动作版本，真实候选加载已验证通过。首次验收的历史结果保留如下，新增结果见文末“V18 目录修正验收”。真实外部模型和浏览器端到端联调仍未执行。


## 结论

代码回归、隔离 MySQL 接线测试、SSE 控制器输出检查、前端组件验证和本地 HTTP 协议/权限检查通过。已覆盖范围内未发现功能错误。

**当前开发环境尚不能判定为“真实模型到聊天页面的全链路验收通过”**：动作目录中有 17 条 ACTIVE 动作，但已审核可供 Agent 编排的动作数量为 0；真实外部模型调用也尚未获本次自动审批允许。验收没有修改动作审核标记，没有替代真实候选规则。

## 执行结果

| 验证项 | 结果 | 验证范围 |
| --- | --- | --- |
| 后端 Agent 全量回归 | 142 项通过；0 失败、0 错误、0 跳过 | 原有 129 项，加新增 13 项隔离接线测试 |
| 新增隔离接线测试 | 13 项通过 | Spring 事务代理、MyBatis、MySQL 8.4 临时容器、模拟模型；不加载开发库配置 |
| 前端构建 | 通过 | `vue-tsc -b && vite build`；存在原有大于 500 kB 的 chunk 提示 |
| 前端组件验证 | 18 项通过 | 编译并挂载真实 Vue 组件，使用模拟 API 和 Vue 自定义渲染器；不等同于浏览器端到端测试 |
| 本地 HTTP 协议、权限检查 | 13 项通过 | 已启动的 8080 服务、真实注册登录/JWT、GET、执行前参数校验 |
| 验收账号档案写入 | 2 项通过 | 仅使用独立测试账号和虚构档案 |
| 服务健康检查 | `UP` | `/actuator/health` |

后端复现命令（工作目录 `/Volumes/ORICO/project/SpringAI/smart_gym`）：

```bash
mvn -o -Dtest='com.jaxon.smart_gym.agent.**.*Tests' test
```

新增用例单独运行：

```bash
mvn -o -Dtest=AgentWorkoutDraftFlowIntegrationTests test
```

前端复现命令（工作目录 `/Volumes/ORICO/project/SpringAI/smart-gym-web`）：

```bash
npm run build
```

隔离 MySQL 用例需要 Docker；缺少 Docker 时测试类会跳过。本次 Docker 可用，142 项均未跳过。Mockito 进程附加和 Docker 在沙箱内受到限制，最终成功结果来自获准在沙箱外执行的同一测试命令。

## 对照本阶段清单

| 场景 | 结果和证据 |
| --- | --- |
| 条件完整、READY、合法草稿 | 隔离集成通过；真实运行编排器、生成器、校验器和事务保存服务。模型网关及条件/候选加载采用固定测试结果 |
| 需求需要澄清 | 隔离集成通过；保存澄清消息并 COMPLETED，模型网关没有被调用 |
| 三个非 READY 候选状态 | 参数化测试全部通过；保存对应说明并 COMPLETED，模型网关没有被调用 |
| 模型编造动作 ID | 通过；真实生成器和校验器拒绝 999999，Run 为 FAILED，错误码 AGENT_OUTPUT_INVALID，失败节点为 GENERATE_WORKOUT_DRAFT |
| 模型不可用 | 通过；保留 MODEL_UNAVAILABLE，保存 FAILED 和失败步骤 |
| 合并 assumptions 超过 10 条 | 通过；最终校验失败，Run 为 FAILED，草稿没有保存 |
| Assistant 消息写入失败 | 临时 MySQL 触发器注入真实 SQL 错误；草稿、消息、待确认状态回滚，失败记录单独提交 |
| 待确认状态更新失败 | 临时 MySQL 触发器在最终状态更新时注入错误；此前草稿、消息、保存成功步骤整体回滚，失败记录单独提交 |
| 正常 SSE 输出 | MockMvc 调用真实 AgentController 和 AgentStreamService；输出顺序为 plan_preview → token → done，HTTP 为 200，done 的 messageId 与数据库 Assistant 消息 ID 一致 |
| 保存成功后 SSE 断开 | 通过；SseEmitter 写入抛 IOException 后，数据库仍为 WAITING_CONFIRMATION / PENDING，Assistant 消息仅一条 |
| 历史恢复预览 | 前端组件验证通过；恢复待确认、已保存、已拒绝、已过期状态；已保存/已拒绝优先于本地过期判断 |
| 网络读取异常 | 前端组件验证通过；EOF 和读取抛错均通过 GET 恢复，不再次发送 POST |
| 其他用户 Run 不可见 | 本地服务使用真实 JWT 查询另一用户已存在的 Run，返回 404；隔离集成也验证已保存草稿不可跨用户读取 |

成功路径额外断言：模型调用时无数据库事务；服务端和模型的 assumptions 稳定去重；5 个训练草稿阶段步骤保存成功；尚未生成正式 workout_plan。

## 数据库验收结果

隔离集成中的成功路径已核对：

- `agent_run.status = WAITING_CONFIRMATION`。
- `draft_type = WORKOUT_PLAN`，`draft_json` 非空。
- `confirmation_status = PENDING`，`draft_expires_at` 非空，`completed_at` 为空。
- 只有一条与本次 Run 关联的完整 Assistant 消息。
- 需求解析、候选加载、草稿生成、最终校验和保存成功共 5 个训练阶段步骤存在。
- 正式训练计划数量保持为 0。

以上是隔离容器中的落库断言，不能视为已启动开发服务已生成真实草稿。容器测试结束后自动销毁。

开发库只读核对：

```text
agent_plan_eligible  status  count
0                    ACTIVE  17
```

因此，即使真实模型已识别 WORKOUT_PLAN、条件解析也完整，候选加载仍会因没有已审核动作而返回 NO_CANDIDATES。此项是目录数据前置条件，不应通过移除筛选或批量批准所有动作来绕过。

后续应根据当前审核约定准备一组动作，核对动作表达形式、PRIMARY 肌群、休息规则、禁忌 JSON、必需器械关系与数量，再维护审核标记。具体规则见 [workout-candidate-selection.md](/Volumes/ORICO/project/SpringAI/smart_gym/docs/workout-candidate-selection.md)。

## 本地 HTTP 检查

- 创建会话：201。
- 本人消息历史：200。
- 其他用户会话、消息、已存在的 Run：404。
- 缺少 JWT：401。
- 不接受 SSE：406，错误码 NOT_ACCEPTABLE。
- 空消息、非法分页、日期、时区：422，错误码 VALIDATION_ERROR。
- 无效请求后消息历史为空；没有触发模型执行。

验收新增了 3 个独立测试账号（用户 ID 11、12、13），其中 2 个有虚构档案，并创建了 1 个协议/权限检查会话。没有更改原有用户数据和动作审核状态，没有通过已启动服务发送可进入模型执行的消息。凭据保存在临时私有文件中，未写入本记录或源码。

## 修改与尚未完成的验证

本次新增可重复运行的测试文件：

[AgentWorkoutDraftFlowIntegrationTests.java](/Volumes/ORICO/project/SpringAI/smart_gym/src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentWorkoutDraftFlowIntegrationTests.java)。

本次没有修改业务实现。

尚未完成的是已启动服务的真实外部模型生成、真实 SSE 网络断线和浏览器页面刷新恢复的端到端联调。当前外部模型服务配置为 `api.q.ibrain-us.cn`；自动审批拒绝了这项调用，理由是训练和健康上下文会发送至未明确授权的外部目的地。若继续此项，需要先满足动作目录前置条件，并取得对使用虚构验收资料调用该服务的明确授权。


## V18 目录修正验收

新增迁移 `V18__prepare_initial_agent_exercises.sql`，已在 2026-11-12 14:40（Asia/Shanghai）通过 Flyway 应用到本地 `ai_gym`。已执行迁移校验通过，数据库版本从 17 升至 18，迁移历史记录成功。

| 动作版本 | agent_plan_eligible | 必需器械 | required_quantity |
| --- | --- | --- | --- |
| 标准俯卧撑 | 1 | BODYWEIGHT 徒手标记 | NULL |
| 单哑铃高脚杯深蹲 | 1 | 哑铃 | 1 |
| 双哑铃侧平举 | 1 | 哑铃 | 2 |

迁移前备份了目录快照；迁移后比对确认，除目标审核标记及两条器械关系外，快照中的动作说明、禁忌信息、难度、休息规则和其他关系未改变。没有修改用户器械配置。

基于实际开发数据库、真实 MyBatis Mapper 和候选加载器执行 6 项检查，均通过；检查使用合成上下文，无模型调用：

| 场景 | 实际结果 |
| --- | --- |
| 已配置档案、无实体器械 | READY，仅俯卧撑 |
| 已配置档案、一个哑铃 | READY，俯卧撑、高脚杯深蹲 |
| 已配置档案、两个哑铃 | READY，三个动作 |
| 未配置档案、明确 BODYWEIGHT_ONLY | READY，仅俯卧撑 |
| 未配置档案、使用 PROFILE | NEEDS_CLARIFICATION |
| 存在健康限制 | REQUIRES_REVIEW |

新增 `InitialAgentExerciseCatalogIntegrationTests` 共 8 项测试，使用独立 MySQL，覆盖全部迁移、白名单、单/双哑铃数量门槛、徒手范围、器械配置和健康限制。原 V16 -> V17 兼容性测试固定目标为 V17，由新测试覆盖 V18 内置目录。

Agent 全量回归：**150 项通过，0 失败、0 错误、0 跳过**。复现命令保持：

```bash
mvn -o -Dtest='com.jaxon.smart_gym.agent.**.*Tests' test
```

当前仅开放三个动作，解决的是候选目录的前置缺口；动作覆盖扩充与真实外部模型/浏览器端到端验收仍是后续工作。
