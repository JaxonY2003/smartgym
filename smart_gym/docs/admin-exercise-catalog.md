# 管理端动作维护与 Agent 编排审核

更新日期：2026-11-30。本次仅修改后端、数据库迁移和文档；前端按本文接入。

## 业务流程

动作目录由「资料保存 → 管理员审核 → Agent 按用户条件筛选」三步组成。

- 新增动作或保存动作资料后，`agentPlanEligible=false`。保存可包含未完善的资料，以便分次维护。
- 审核通过前检查：动作启用、难度有效、至少一个有效 PRIMARY 肌群、休息时间、必需器械声明及实体器械数量、明确的禁忌数组、动作执行说明。
- 审核不是医学适用性判断。管理员还应确认具体动作变式适合当前按组数／次数表达的计划结构；不要批准纯计时动作。
- 通过审核后，Agent 仍按用户经验、可用器械和数量、徒手范围、健康限制及避开动作偏好筛选；审核不会改变这些条件。
- 每次 PUT 保存动作资料都会撤销此前审核，包括保存同样的资料；页面应提示重新审核。
- 状态和图片继续使用原有接口。动作资料更新保留目录状态和封面，不接收 `status` 或 `agentPlanEligible` 字段。

所有新接口都要求有效管理员权限；所有写入在 READ_COMMITTED 事务内按顺序取得管理员锁和公共训练目录维护锁，主记录、关系与审计一起提交。审核失败或关系非法会回滚。

## 接口

所有响应使用现有 `ApiEnvelope<T>`；请求中使用项目已有的登录令牌和 request 封装。

| 方法 | 路径 | 用途 |
|---|---|---|
| GET | `/api/v1/admin/catalog/EXERCISES` | 原分页列表；额外返回 `agentPlanEligible` |
| POST | `/api/v1/admin/exercises` | 完整新增动作，返回详情，HTTP 201 |
| GET | `/api/v1/admin/exercises/{id}` | 加载编辑资料与可审核状态 |
| PUT | `/api/v1/admin/exercises/{id}` | 完整替换资料和关系，返回详情并撤销旧审核 |
| PUT | `/api/v1/admin/exercises/{id}/agent-eligibility` | 审核通过或撤销审核 |
| GET | `/api/v1/admin/catalog/MUSCLES?status=ACTIVE&page=1&pageSize=100` | 肌群选项 |
| GET | `/api/v1/admin/catalog/EQUIPMENT?status=ACTIVE&page=1&pageSize=100` | 器械选项；`detail` 是器械分类 |
| PATCH | `/api/v1/admin/catalog/EXERCISES/{id}/status` | 原启用／停用接口，参数不变 |
| PUT/DELETE | `/api/v1/admin/catalog/EXERCISES/{id}/cover` | 原封面绑定／移除接口，参数不变 |

肌群和器械选项需要根据 `total` 翻页，不能假定第一页就是全部。编辑时详情中的关系可能已停用，仍需显示其名称与停用提示，不能在表单初始化时静默丢失。

旧的 `POST /api/v1/admin/catalog/EXERCISES` 保留兼容，只创建未审核的基础条目。新版动作表单使用新的 POST `/admin/exercises`，一次保存基础资料和关系，不需要先新增再补关系。

### 保存请求

POST 和 PUT 使用相同的完整请求结构：

```ts
interface SaveExerciseInput {
  name: string
  englishName?: string | null
  description?: string | null
  difficulty: 'BEGINNER' | 'INTERMEDIATE' | 'ADVANCED'
  defaultRestSeconds?: number | null // 0..3600，未传或 null 时使用 90
  instructions?: string | null
  contraindications?: string[] | null
  muscles?: {
    muscleGroupId: number
    muscleRole: 'PRIMARY' | 'SECONDARY'
  }[] | null
  equipment?: {
    equipmentId: number
    required: boolean
    requiredQuantity?: number | null // 非 null 时为 1..1000 的整数
  }[] | null
}
```

- `name`、`difficulty` 必填；名称最长 128，英文名 128，描述 1000，执行说明 10000 字符。
- 集合最多 100 项；肌群和器械 ID 必须存在，不能重复关联同一个 ID。
- 至少关联一个 PRIMARY 肌群才能通过审核。仅有 SECONDARY 肌群仍属于资料不完整。
- 徒手动作必须关联分类为 `BODYWEIGHT` 的器械并设 `required:true`；`requiredQuantity:null`。徒手不消耗实体器械数量。
- 实体必需器械设 `required:true` 并明确数量；缺数量可以先保存，但不能审核通过。
- 可选器械设 `required:false`，不会影响基础可执行性。
- `contraindications:null` 或不传表示尚未维护，会阻止审核；`[]` 表示管理员明确确认无已知禁忌条目。界面不要将未确认的空输入自动变为 `[]`。
- PUT 是完整替换：省略 `muscles` 或 `equipment` 会清空关系；省略可选文本会清空文本。应先 GET 详情，再从完整表单构建请求。
- 只能提交 `SaveExerciseInput` 中的字段，不要直接把整个详情响应作为保存请求。

例如，从肌群和器械下拉选项取得实际 ID 后：

```ts
const payload: SaveExerciseInput = {
  name: form.name.trim(),
  englishName: form.englishName || null,
  description: form.description || null,
  difficulty: form.difficulty,
  defaultRestSeconds: form.defaultRestSeconds,
  instructions: form.instructions || null,
  contraindications: form.noKnownContraindications
    ? []
    : form.contraindications.length ? form.contraindications : null,
  muscles: form.muscles.map(item => ({
    muscleGroupId: item.muscleGroupId,
    muscleRole: item.muscleRole,
  })),
  equipment: form.equipment.map(item => ({
    equipmentId: item.equipmentId,
    required: item.required,
    requiredQuantity: item.category === 'BODYWEIGHT' || !item.required
      ? null : item.requiredQuantity,
  })),
}
```

`noKnownContraindications` 是前端明确确认的复选框；详情返回 `[]` 时初始化为 true，返回 null 时初始化为 false。

### 详情响应的 data

```ts
interface AdminExerciseDetail {
  id: number
  name: string
  englishName: string | null
  description: string | null
  difficulty: 'BEGINNER' | 'INTERMEDIATE' | 'ADVANCED'
  defaultRestSeconds: number | null
  instructions: string | null
  contraindications: string[] | null
  status: 'ACTIVE' | 'INACTIVE'
  agentPlanEligible: boolean
  reviewReady: boolean
  reviewStatus: 'ELIGIBLE' | 'READY_FOR_REVIEW' | 'INCOMPLETE' | 'INACTIVE'
  reviewIssues: { code: string; message: string }[]
  muscles: {
    muscleGroupId: number; name: string; status: string
    muscleRole: 'PRIMARY' | 'SECONDARY'
  }[]
  equipment: {
    equipmentId: number; name: string; category: string; status: string
    required: boolean; requiredQuantity: number | null
  }[]
}
```

`reviewReady` 只表示当前目录资料可以提交管理员审核，不代表适用于所有用户。`reviewIssues` 返回共享校验规则的首个问题，并可追加执行说明缺失问题；修正后重新保存/加载可得到后续问题。

| reviewStatus | 建议文案 |
|---|---|
| ELIGIBLE | 已审核，可进入 AI 候选筛选 |
| READY_FOR_REVIEW | 资料完整，待审核 |
| INCOMPLETE | 资料待完善 |
| INACTIVE | 动作已停用 |

原目录列表新增 `agentPlanEligible: boolean | null`。动作条目是 boolean，其他目录是 null。列表以「已审核／未审核」展示此字段，不要把 true 直接解释为当前用户一定可用。列表无需逐条 GET 详情；点击编辑或审核时再加载详情。

### 审核请求

```json
{
  "eligible": true,
  "reason": "已核对动作变式、组次表达、主要肌群、器械依赖与禁忌资料"
}
```

- `eligible:false` 撤销审核；`reason` 必填，最长 500 字符。
- 审核通过失败返回 HTTP 422，`code=EXERCISE_REVIEW_NOT_READY`，`message` 说明原因，状态不变。页面展示服务端消息并重新 GET 详情。
- 保存资料成功与审核通过是两个独立提交。审核失败时保留已保存的 ID 和表单，允许重试审核；不能重新 POST，避免重复创建。
- 普通会员访问上述管理接口返回 403，未登录返回 401；同名动作返回 409 / `CATALOG_ITEM_DUPLICATE`。

## 前端接入示例（仅供手工修改）

在当前 `src/api/admin.ts` 的 `CatalogItem` 上增加：

```ts
agentPlanEligible: boolean | null
```

沿用当前 request 的 `VITE_API_BASE_URL`（项目通常配置为 `/api/v1`），增加以下方法并把类型定义放在你现有的类型文件中：

```ts
exerciseDetail: async (id: number) => {
  const { data } = await request.get<ApiEnvelope<AdminExerciseDetail>>(`/admin/exercises/${id}`, { silent: true })
  return data.data
},
createExercise: async (body: SaveExerciseInput) => {
  const { data } = await request.post<ApiEnvelope<AdminExerciseDetail>>('/admin/exercises', body, { silent: true })
  return data.data
},
updateExercise: async (id: number, body: SaveExerciseInput) => {
  const { data } = await request.put<ApiEnvelope<AdminExerciseDetail>>(`/admin/exercises/${id}`, body, { silent: true })
  return data.data
},
reviewExercise: async (id: number, eligible: boolean, reason: string) => {
  const { data } = await request.put<ApiEnvelope<AdminExerciseDetail>>(
    `/admin/exercises/${id}/agent-eligibility`, { eligible, reason }, { silent: true })
  return data.data
},
```

页面按现有 UI 布局接入，无需整体重写：

1. 管理端动作列表增加「AI 编排审核」列，以及「编辑资料」「审核通过／撤销审核」操作。保留现有状态和封面操作。
2. 动作表单补充英文名、执行说明、主要/辅助肌群、器械依赖及数量、禁忌条目与明确的无已知禁忌确认。
3. 新增动作使用 `createExercise`，编辑先 `exerciseDetail` 再 `updateExercise`；保存后展示响应的 `reviewStatus` 和 `reviewIssues`。
4. 「审核通过」按钮要求表单无未保存修改，并且 `reviewReady=true`；管理员填写审核说明后调用 `reviewExercise(id,true,reason)`。撤销审核不要求资料完整。
5. 保存、审核和切换选中行时防止重复提交或串行记录 ID 混用；成功后刷新原列表。动作保存后明确提示「资料已保存，需要重新审核」。
6. 在 `src/constants/errorMessages.ts` 增加 `EXERCISE_REVIEW_NOT_READY: '动作资料尚未完善或已停用，请检查审核提示'`。如果该文件还没有 `CATALOG_ITEM_DUPLICATE`，也增加同名条目冲突提示。根据错误码处理失败，不根据 message 文案判断业务；表单可展示详情中 `reviewIssues[].message` 作为具体维护提示。
7. 普通会员页不放维护按钮；管理员可在现有用户菜单保留「管理后台」，进入 `/admin/catalog`。AI 页面若提示候选不足，可为管理员展示前往公共目录维护的链接。

## 数据迁移与验证

新增 `V36__expand_bodyweight_agent_exercises.sql`：仅新增缺失的徒手深蹲、反向弓步蹲、站姿提踵、鸟狗式、死虫式，维护主要肌群、显式徒手关系、禁忌和说明，并批准本次实际插入的条目。已有同名记录、审核状态、启停状态和自定义资料均保留；依赖的有效字典缺失时跳过相关新增。

现有数据库由后端正常启动时通过 Flyway 升级；不要重新执行总 SQL。V36 仅维护种子数据，不改变表结构；数据库总 SQL 参考文件保留原样，新建开发环境也应使用 Flyway 完成全部结构与初始数据迁移。本次开发没有手动迁移业务数据库，也没有停止 IDE 后端。

后端重启完成迁移后，可在新会话请求生成一次徒手计划，避免把此前已生成的草稿当成新候选结果。没有健康限制且经验匹配时，新的初始徒手候选不再只有俯卧撑；最终数量仍受当前用户条件和偏好影响。

专项验证使用临时 MySQL 和实际候选加载器，不调用真实模型：

```sh
/Volumes/ORICO/Maven/apache-maven-3.9.11/bin/mvn -o -f smart_gym/pom.xml \
  -Dtest=AdminIntegrationTests,AgentExerciseCatalogMigrationTests,WorkoutExerciseCandidateLoaderTests test
```

验证结果：专项 83 项通过，相关封面／训练计划校验与确认回归 209 项通过，合计 292 项，失败和跳过均为 0。前端源码文件散列与修改前一致，`git diff --check` 通过。这是专项及相关回归，未执行整个后端全部测试套件，也未调用真实模型生成计划。
