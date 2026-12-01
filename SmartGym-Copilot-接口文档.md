# SmartGym Copilot 接口文档

- 文档版本：v1.2
- 接口前缀：`/api/v1`
- 适用范围：用户端、Agent 对话端、管理后台
- 数据格式：`application/json; charset=utf-8`
- 字段命名：JSON 使用 `camelCase`
- 时间格式：ISO 8601，认证接口统一返回 UTC 偏移，例如 `2026-10-31T02:30:00Z`；需要展示用户本地时间时由前端按用户时区转换
- 日期格式：`yyyy-MM-dd`
- 金额和营养数值：使用 `number`，单位在字段名或说明中标明

本文档是前后端并行开发的接口契约。接口字段、枚举值和 SSE 事件名称完成评审后，应通过 OpenAPI 生成前端类型和后端接口骨架。

---

## 1. 通用约定

### 1.1 请求头

除注册、登录和刷新 Token 外，所有接口都需要：

```http
Authorization: Bearer <accessToken>
Content-Type: application/json
X-Request-Id: <可选，客户端生成的请求标识>

服务端始终在响应头 `X-Request-Id` 和响应体 `traceId` 返回同一个值；未传或格式非法时由服务端生成。
```

涉及写入的接口还需要：

```http
Idempotency-Key: <uuid>
```

`Idempotency-Key` 在同一用户、同一路径下有效期建议为 24 小时。重复提交同一个 key 时，服务端返回第一次提交的结果，不得重复创建业务数据。

### 1.2 统一成功响应

```json
{
  "success": true,
  "code": "OK",
  "message": "success",
  "data": {},
  "traceId": "tr_01J9ABCDEF",
  "timestamp": "2026-10-31T10:30:00+08:00"
}
```

### 1.3 统一失败响应

```json
{
  "success": false,
  "code": "VALIDATION_ERROR",
  "message": "请求参数校验失败",
  "data": {
    "fieldErrors": [
      {
        "field": "heightCm",
        "reason": "must be between 50 and 250"
      }
    ]
  },
  "traceId": "tr_01J9ABCDEF",
  "timestamp": "2026-10-31T10:30:00+08:00"
}
```

### 1.4 分页响应

所有分页接口统一使用 `page` 和 `pageSize`，默认值分别为 `1` 和 `20`，最大 `100`。

```json
{
  "success": true,
  "code": "OK",
  "message": "success",
  "data": {
    "items": [],
    "page": 1,
    "pageSize": 20,
    "total": 0,
    "totalPages": 0
  },
  "traceId": "tr_01J9ABCDEF",
  "timestamp": "2026-10-31T10:30:00+08:00"
}
```

### 1.5 常用 HTTP 状态码

| 状态码 | 使用场景 |
|---:|---|
| 200 | 查询、修改、确认成功 |
| 201 | 创建成功 |
| 204 | 删除成功且无响应体 |
| 400 | 请求格式错误或业务参数非法 |
| 401 | 未登录、Token 过期或无效 |
| 403 | 无权限访问资源 |
| 404 | 资源不存在 |
| 405 | 请求方法不被支持 |
| 409 | 幂等冲突、状态冲突或重复操作 |
| 415 | 请求内容类型不被支持 |
| 422 | 结构化数据或业务规则校验失败 |
| 429 | 访问频率超过限制 |
| 500 | 服务端异常 |
| 503 | 模型或依赖服务暂时不可用 |

### 1.6 错误码

`code` 是前后端共同维护的稳定标识；HTTP 状态码表示错误类别，前端按 `code` 显示具体提示。同一个 HTTP 409 可以表示数据约束冲突、训练日归属冲突或组序号重复，不能仅按状态码判断具体原因。

当前后端已经实现的错误码如下：

| 错误码 | HTTP 状态码 | 含义与处理建议 |
|---|---|---|
| `AUTH_INVALID_CREDENTIALS` | 401 | 账号或密码错误，检查后重新登录 |
| `AUTH_TOKEN_INVALID` | 401 | 未登录、Token 无效或过期、刷新令牌失效，或当前用户不存在；前端按认证流程尝试刷新，失败后重新登录 |
| `ACCOUNT_ALREADY_EXISTS` | 409 | 注册账号已存在，使用其他账号或登录 |
| `ACCOUNT_DISABLED` | 403 | 账号已被禁用，联系管理员 |
| `DEFAULT_ROLE_NOT_FOUND` | 500 | 注册所需的默认会员角色缺失，由管理员修复系统配置；前端展示注册服务不可用 |
| `FORBIDDEN` | 403 | 当前用户无权执行操作 |
| `RESOURCE_NOT_FOUND` | 404 | 通用资源不存在或对当前用户不可见 |
| `MALFORMED_REQUEST` | 400 | 请求体格式不正确，例如非法 JSON 或字段无法反序列化 |
| `INVALID_REQUEST` | 400 | 缺少必需的查询参数，或路径、查询参数类型不正确 |
| `METHOD_NOT_ALLOWED` | 405 | 请求方法不被支持，检查接口使用的 HTTP 方法 |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | 请求内容类型不被支持，检查 `Content-Type` |
| `VALIDATION_ERROR` | 400 / 422 | 参数值或业务输入校验失败；当前实现中查询范围、枚举等校验可返回 400，Bean Validation 和业务字段校验返回 422。响应 `data` 存在 `fieldErrors` 或 `violations` 时可展示校验详情 |
| `DATA_CONFLICT` | 409 | 数据已存在或违反数据库约束（如唯一约束、关联约束）；检查输入并刷新相关数据。此码不专指版本冲突，也不承诺重试即可成功 |
| `ALLERGEN_NOT_FOUND` | 404 / 422 | 过敏原编码不存在；食物目录筛选返回 404，保存健康档案引用无效编码返回 422。刷新过敏原列表并重新选择 |
| `MUSCLE_GROUP_NOT_FOUND` | 404 | 肌群不存在，刷新目录并重新选择 |
| `EXERCISE_NOT_FOUND` | 404 | 训练动作不存在，刷新目录并重新选择 |
| `EQUIPMENT_NOT_FOUND` | 404 | 器械不存在，刷新目录并重新选择 |
| `EQUIPMENT_UNAVAILABLE` | 409 | 保存用户器械配置时，提交了已停用的器械；刷新目录并重新选择 |
| `EQUIPMENT_DATA_INVALID` | 500 | 用户器械配置关联的器械目录数据缺失；提供 `traceId` 排查 |
| `PLAN_NOT_FOUND` | 404 | 训练计划不存在或不属于当前用户，刷新计划列表 |
| `PLAN_DAY_NOT_FOUND` | 404 | 训练日不存在，刷新训练计划 |
| `PLAN_DAY_MISMATCH` | 409 | 所选训练日不属于指定训练计划，重新选择训练日 |
| `SESSION_NOT_FOUND` | 404 | 训练记录不存在或不属于当前用户，刷新训练记录列表 |
| `DUPLICATE_SET_INDEX` | 409 | 提交的训练记录中，同一动作出现重复的组序号，检查并修正各组 `setIndex` |
| `FOOD_NOT_FOUND` | 404 | 食物不存在，刷新食物目录并重新选择 |
| `FOOD_UNIT_NOT_SUPPORTED` | 422 | 食物不支持提交的计量单位，使用该食物返回的可用单位 |
| `FOOD_ALLERGEN_CONFLICT` | 422 | 饮食计划中的食物与当前用户健康档案的过敏原冲突，更换食物 |
| `MEAL_PLAN_NOT_FOUND` | 404 | 饮食计划不存在或不属于当前用户，刷新计划列表 |
| `MEAL_PLAN_ITEM_NOT_FOUND` | 404 | 食物项不存在或不属于指定饮食计划，刷新计划详情 |
| `INTERNAL_ERROR` | 500 | 未分类服务端错误，稍后重试；持续失败时提供 `traceId` 排查 |

以下错误码为后续模块或更细分错误处理预留，当前后端尚未直接返回；前端保留对应提示，不能据此认定相关能力已经实现：

| 错误码 | 约定 HTTP 状态码 | 含义 |
|---|---|---|
| `AUTH_TOKEN_EXPIRED` | 401 | Access Token 已过期；当前认证实现统一返回 `AUTH_TOKEN_INVALID` |
| `BUSINESS_RULE_VIOLATION` | 422 | 训练、营养或安全规则不通过 |
| `CONFIRMATION_REQUIRED` | 409 | 写操作需要用户确认 |
| `IDEMPOTENCY_CONFLICT` | 409 | 幂等键对应的请求内容不一致 |
| `AGENT_RUN_NOT_FOUND` | 404 | Agent 运行记录不存在 |
| `AGENT_OUTPUT_INVALID` | 422 | 模型结构化输出无法通过解析或校验 |
| `SAFETY_BLOCKED` | 422 | 高风险请求已被拦截 |
| `MODEL_UNAVAILABLE` | 503 | 模型服务不可用 |
| `RATE_LIMITED` | 429 | 请求频率过高 |

新增或调整后端错误码时，应在同一变更中同步本节的状态码、语义与前端 `smart-gym-web/src/constants/errorMessages.ts` 的展示文案。语义不同的错误应使用不同 `code`；不要复用同一码表达无关业务，也不要为同一语义随意改名。

---

## 2. 认证与当前用户

### 2.1 注册

```http
POST /api/v1/auth/register
```

请求：

```json
{
  "account": "zhangsan@example.com",
  "password": "Password@123",
  "displayName": "张三"
}
```

字段：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `account` | string | 是 | 3～128 个字符；服务端会去除首尾空白并统一转为小写。首版不强制邮箱/手机号格式，但建议使用邮箱 |
| `password` | string | 是 | 8～64 位 |
| `displayName` | string | 是 | 2～30 个字符 |

响应 `201`：

```json
{
  "success": true,
  "code": "OK",
  "message": "注册成功",
  "data": {
    "userId": 10001,
    "account": "zhangsan@example.com",
    "displayName": "张三"
  },
  "traceId": "tr_01J9ABCDEF",
  "timestamp": "2026-10-31T10:30:00Z"
}
```

### 2.2 登录

```http
POST /api/v1/auth/login
```

请求：

```json
{
  "account": "zhangsan@example.com",
  "password": "Password@123"
}
```

响应：

```json
{
  "success": true,
  "code": "OK",
  "message": "登录成功",
  "data": {
    "accessToken": "eyJhbGciOiJIUzI1NiJ9...",
    "refreshToken": "rt_01J9ABCDEF",
    "expiresIn": 7200,
    "user": {
      "id": 10001,
      "account": "zhangsan@example.com",
      "displayName": "张三",
      "roles": ["MEMBER"]
    }
  },
  "traceId": "tr_01J9ABCDEF",
  "timestamp": "2026-10-31T10:30:00Z"
}
```

### 2.3 刷新 Token

```http
POST /api/v1/auth/refresh
```

请求：

```json
{
  "refreshToken": "rt_01J9ABCDEF"
}
```

响应：与登录接口中的 Token 字段相同。旧 refresh token 在成功刷新后立即失效，重复使用返回 `401 AUTH_TOKEN_INVALID`。

认证接口的幂等边界：注册通过账号唯一约束保证重复账号返回 `409 ACCOUNT_ALREADY_EXISTS`；登录每次成功都创建新的 refresh token，不缓存登录响应；刷新采用一次性轮换；退出登录是“撤销全部会话”的幂等操作。认证接口当前不要求 `Idempotency-Key`，业务写接口和 Agent 确认接口仍按后续幂等契约执行。

### 2.4 退出登录

```http
POST /api/v1/auth/logout
```

请求体为空。服务端撤销当前用户的全部未撤销 refresh token；Access Token 仍按其原有过期时间有效。接口可重复调用，重复调用仍返回成功。

### 2.5 当前用户

```http
GET /api/v1/auth/me
```

响应：

```json
{
  "success": true,
  "code": "OK",
  "message": "success",
  "data": {
    "id": 10001,
    "account": "zhangsan@example.com",
    "displayName": "张三",
    "avatarUrl": null,
    "roles": ["MEMBER"],
    "createdAt": "2026-10-01T01:00:00Z"
  },
  "traceId": "tr_01J9ABCDEF",
  "timestamp": "2026-10-31T10:30:00Z"
}
```

---

## 3. 用户健康档案

### 3.1 查询健康档案

```http
GET /api/v1/member/profile
```

响应：

```json
{
  "success": true,
  "code": "OK",
  "message": "success",
  "data": {
    "userId": 10001,
    "gender": "MALE",
    "birthDate": "1995-05-20",
    "heightCm": 175.0,
    "weightKg": 72.5,
    "trainingExperience": "BEGINNER",
    "weeklyTrainingDays": 4,
    "maxSessionMinutes": 45,
    "goals": ["FAT_LOSS"],
    "updatedAt": "2026-10-31T10:30:00Z"
  },
  "traceId": "tr_01J9ABCDEF",
  "timestamp": "2026-10-31T10:30:00Z"
}
```

### 3.2 新建或更新健康档案

```http
PUT /api/v1/member/profile
```

请求：

```json
{
  "gender": "MALE",
  "birthDate": "1995-05-20",
  "heightCm": 175.0,
  "weightKg": 72.5,
  "trainingExperience": "BEGINNER",
  "weeklyTrainingDays": 4,
  "maxSessionMinutes": 45,
  "goals": ["FAT_LOSS"]
}
```

枚举：

- `gender`: `MALE`、`FEMALE`、`OTHER`、`UNKNOWN`
- `trainingExperience`: `BEGINNER`、`INTERMEDIATE`、`ADVANCED`
- `goals`: `MUSCLE_GAIN`、`FAT_LOSS`、`BODY_SHAPING`、`MAINTENANCE`

响应：返回完整健康档案。

### 3.3 身体指标记录

```http
GET /api/v1/member/body-metrics?from=2026-10-01&to=2026-10-31&page=1&pageSize=20
POST /api/v1/member/body-metrics
```

创建请求：

```json
{
  "measuredAt": "2026-10-31T08:00:00Z",
  "weightKg": 72.5,
  "bodyFatPercent": 19.8,
  "waistCm": 82.0,
  "note": "晨起空腹"
}
```

响应数据：

```json
{
  "id": 90001,
  "measuredAt": "2026-10-31T08:00:00Z",
  "weightKg": 72.5,
  "bodyFatPercent": 19.8,
  "waistCm": 82.0,
  "note": "晨起空腹"
}
```

### 3.4 身体限制、过敏和饮食偏好

```http
GET /api/v1/member/health-constraints
PUT /api/v1/member/health-constraints
GET /api/v1/member/nutrition-profile
PUT /api/v1/member/nutrition-profile
```

健康限制请求：

```json
{
  "constraints": [
    {
      "type": "PAIN",
      "bodyPart": "KNEE",
      "severity": "MILD",
      "description": "深蹲时膝盖不适",
      "active": true
    }
  ],
  "medicalNotice": "无已知慢性疾病"
}
```

饮食档案请求：

```json
{
  "dietType": "OMNIVORE",
  "allergies": ["PEANUT"],
  "restrictions": ["LOW_SUGAR"],
  "dislikedFoods": ["香菜"],
  "preferredCuisines": ["HOME_STYLE"],
  "dailyWaterMlTarget": 2000
}
```

`type` 可取：`PAIN`、`INJURY`、`CHRONIC_DISEASE`、`PREGNANCY`、`OTHER`。高风险健康信息只用于安全判断，不能被 Agent 当作医疗诊断依据。

---

### 3.5 用户可使用的器械及数量

```http
GET /api/v1/member/equipment
PUT /api/v1/member/equipment
Authorization: Bearer <accessToken>
Content-Type: application/json
```

当前用户由 JWT 确定，请求体不接收 `userId`。器械 ID 从 §4.3 的公共器械目录中选择，以下 ID 仅作示例。

`PUT` 请求（整体替换配置）：

```json
{
  "items": [
    {"equipmentId": 101, "quantity": 2},
    {"equipmentId": 102, "quantity": 1}
  ]
}
```

| 字段 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `items` | array | 是 | 完整器械配置；空数组表示明确没有器械 |
| `items[].equipmentId` | number | 是 | 正整数，必须引用存在且为 `ACTIVE` 的器械，同一 ID 不可重复 |
| `items[].quantity` | integer | 是 | JSON 正整数（`1`～`2147483647`），不接受小数或字符串，不提供默认数量；哑铃按单只计数，一对填 `2` |

`GET` 和 `PUT` 均返回 `200`，使用 §1.3 的 `ApiResponse` 包装。`data` 示例：

```json
{
  "configured": true,
  "items": [
    {"equipmentId": 101, "equipmentName": "哑铃", "quantity": 2, "catalogStatus": "ACTIVE"},
    {"equipmentId": 102, "equipmentName": "弹力带", "quantity": 1, "catalogStatus": "ACTIVE"}
  ]
}
```

- 首次查询、从未保存配置时：`{"configured": false, "items": []}`。
- 提交 `{"items": []}` 后：`{"configured": true, "items": []}`，以后查询仍保留这个状态。
- `PUT` 不会合并旧配置；要移除器械，不再提交该项，不能用数量 `0` 表示移除。
- 已保存的器械后来被公共目录停用时，查询仍返回该项和 `catalogStatus: "INACTIVE"`，方便前端提示。再次保存时需移除停用项。
- Agent 上下文只保留目录状态为 `ACTIVE` 的器械，传递器械 ID、名称及数量；配置状态不因过滤而丢失。
- 数量不表示重量规格，两只哑铃不保证是相同重量的一对。当前不根据该数量自动推断训练负重。
- 保存前校验全部器械，在同一事务中整体替换；同一用户的并发替换依次执行。

错误：缺少列表/数量、数量为 `0` 或负数、重复器械 ID 返回 `422 VALIDATION_ERROR`；数量为小数、字符串、其他 JSON 类型或超出整数范围时返回 `400 MALFORMED_REQUEST`；不存在的器械返回 `404 EQUIPMENT_NOT_FOUND`；停用器械返回 `409 EQUIPMENT_UNAVAILABLE`。保存失败时原配置保留。

---

## 4. 动作、肌群和器械

### 4.1 查询肌群

肌群是动作筛选和训练计划编排的基础字典数据。用户端只返回 `ACTIVE` 肌群；管理员查询时可以按状态筛选。

```http
GET /api/v1/muscle-groups?status=ACTIVE&parentId=1&page=1&pageSize=20
GET /api/v1/muscle-groups/{muscleGroupId}
```

查询参数：

| 参数 | 类型 | 必填 | 说明 |
|---|---|---:|---|
| `status` | string | 否 | `ACTIVE`、`INACTIVE`，默认 `ACTIVE` |
| `parentId` | number | 否 | 查询指定父级下的肌群；不传表示查询全部层级 |
| `page` | number | 否 | 默认 `1` |
| `pageSize` | number | 否 | 默认 `20`，最大 `100` |

响应项：

```json
{
  "id": 1,
  "code": "CHEST",
  "name": "胸部",
  "parentId": null,
  "sortOrder": 10,
  "status": "ACTIVE"
}
```

`code` 是稳定的业务编码，前端展示文案可以自行维护。动作接口返回的 `primaryMuscles` 使用相同的肌群 `code`。

### 4.2 查询动作

```http
GET /api/v1/exercises?keyword=深蹲&muscleGroup=LEGS&equipmentId=101&page=1&pageSize=20
GET /api/v1/exercises/{exerciseId}
```

列表项：

```json
{
  "id": 201,
  "name": "高脚杯深蹲",
  "englishName": "Goblet Squat",
  "primaryMuscles": ["QUADRICEPS", "GLUTES"],
  "equipment": [{"id": 101, "name": "哑铃"}],
  "difficulty": "BEGINNER",
  "defaultRestSeconds": 90,
  "contraindications": ["严重膝关节疼痛"],
  "thumbnailUrl": null
}
```

### 4.3 查询器械

```http
GET /api/v1/equipment?status=ACTIVE&page=1&pageSize=20
GET /api/v1/equipment/{equipmentId}
```

响应项：

```json
{
  "id": 101,
  "name": "哑铃",
  "category": "FREE_WEIGHT",
  "status": "ACTIVE",
  "brand": null,
  "description": "2.5kg～30kg",
  "coverAssetId": null,
  "coverUrl": null,
  "coverUrlExpiresAt": null
}
```

---

## 5. 训练计划与训练记录

### 5.1 查询训练计划

```http
GET /api/v1/workout-plans?view=CURRENT&status=ACTIVE&page=1&pageSize=20
GET /api/v1/workout-plans/today?date=2026-10-31
GET /api/v1/workout-plans/{planId}
```

列表新增 `view` 参数，默认 `CURRENT`：

| 参数值 | 含义 |
| --- | --- |
| `CURRENT` | 未被新版替代的计划，包括当前启用计划和待确认激活的修订草稿 |
| `HISTORY` | 已被新版替代的历史版本 |
| `ALL` | 当前与历史全部计划 |

`status` 与 `view` 同时过滤，`page`、`pageSize` 使用原分页协议；非法 `view` 返回 `422 VALIDATION_ERROR`。历史版本仍可通过详情接口读取。

计划列表与详情响应新增字段：

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `canReviseInPlace` | boolean | 当前是从未激活、没有训练记录且未被替代的 DRAFT，可确认后原地更新 |
| `revisionParentPlanId` | number / null | 另存修订版的直接来源计划 |
| `revisionRootPlanId` | number / null | 修订链最初计划；未发生修订的新计划可为空，按自身 ID 理解 |
| `supersededByPlanId` | number / null | 非空表示已进入历史；指向替代本版的新计划 |

计划响应：

```json
{
  "id": 30001,
  "name": "减脂四日训练计划",
  "source": "AGENT",
  "status": "ACTIVE",
  "goal": "FAT_LOSS",
  "durationWeeks": 4,
  "trainingDaysPerWeek": 4,
  "days": [
    {
      "id": 30011,
      "dayOfWeek": 1,
      "title": "腿部训练",
      "estimatedMinutes": 45,
      "exercises": [
        {
          "exerciseId": 201,
          "exerciseName": "高脚杯深蹲",
          "sets": 3,
          "targetReps": "10-12",
          "restSeconds": 90,
          "tempo": null,
          "notes": "膝盖不适时降低深度"
        }
      ]
    }
  ],
  "warnings": ["存在膝盖不适，请根据疼痛情况调整"],
  "createdAt": "2026-10-31T10:30:00+08:00"
}
```

### 5.2 手动创建训练计划

```http
POST /api/v1/workout-plans
```

请求：

```json
{
  "name": "我的四周训练计划",
  "goal": "FAT_LOSS",
  "durationWeeks": 4,
  "trainingDaysPerWeek": 4,
  "days": [
    {
      "dayOfWeek": 1,
      "title": "腿部训练",
      "estimatedMinutes": 45,
      "exercises": [
        {
          "exerciseId": 201,
          "sets": 3,
          "targetRepsMin": 10,
          "targetRepsMax": 12,
          "restSeconds": 90,
          "notes": ""
        }
      ]
    }
  ]
}
```

响应 `201`：返回完整训练计划。

### 5.3 修改、激活和删除训练计划

```http
PATCH /api/v1/workout-plans/{planId}
POST /api/v1/workout-plans/{planId}/activate
DELETE /api/v1/workout-plans/{planId}
```

PATCH 示例：

```json
{
  "name": "减脂四日训练计划（调整版）",
  "status": "PAUSED"
}
```

删除和状态变更必须检查当前用户权限。已产生训练记录的计划建议采用逻辑删除或归档。

训练计划激活规则：

- 同一用户最多保留一张未删除的 `ACTIVE` 训练计划。
- `POST /workout-plans/{planId}/activate` 与 `PATCH status=ACTIVE`（恢复计划）使用相同规则：在同一事务中将其他 `ACTIVE` 计划改为 `PAUSED`，再激活目标计划。
- 激活修订版时，将同一修订链的来源及已使用的旧版本标记为历史，保留原计划、训练日、动作及训练记录 ID。其他待激活的修订草稿仍保留在当前列表。
- 历史版本不能再次激活或恢复，返回 `409 WORKOUT_PLAN_SUPERSEDED`，应通过 `supersededByPlanId` 查看新版。首次激活时间由服务端保存；改回 DRAFT 也不会重新取得原地修订资格。
- 被暂停的计划与目标计划均递增 `version`；其他用户、已删除计划和其他非 ACTIVE 计划不受影响。
- 同一用户的激活、修改和删除先锁定用户行，避免并发激活或旧状态覆盖；并发激活完成后以最后成功提交的激活结果为准。
- 激活成功文案为“训练计划已激活”，被替换的计划是“暂停”，不是归档。

### 5.4 创建训练执行记录

```http
POST /api/v1/workout-sessions
```

请求：

```json
{
  "planId": 30001,
  "planDayId": 30011,
  "startedAt": "2026-10-31T19:00:00+08:00",
  "endedAt": "2026-10-31T19:43:00+08:00",
  "status": "COMPLETED",
  "sets": [
    {
      "exerciseId": 201,
      "setIndex": 1,
      "weightKg": 20.0,
      "reps": 12,
      "completed": true,
      "restSeconds": 90
    }
  ],
  "fatigueLevel": 6,
  "painBodyPart": null,
  "painLevel": 0,
  "note": "整体状态良好"
}
```

响应：

```json
{
  "id": 40001,
  "planId": 30001,
  "status": "COMPLETED",
  "durationMinutes": 43,
  "totalVolumeKg": 720.0,
  "fatigueLevel": 6,
  "painLevel": 0,
  "createdAt": "2026-10-31T19:45:00+08:00"
}
```

### 5.5 查询训练记录和反馈

```http
GET /api/v1/workout-sessions?from=2026-10-01&to=2026-10-31&status=COMPLETED&page=1&pageSize=20
GET /api/v1/workout-sessions/{sessionId}
POST /api/v1/workout-sessions/{sessionId}/feedback
```

反馈请求：

```json
{
  "fatigueLevel": 7,
  "painBodyPart": "KNEE",
  "painLevel": 3,
  "feeling": "右膝在下蹲时轻微不适",
  "shouldAdjustNextPlan": true
}
```

---

## 6. 食物、饮食计划与饮食记录

### 6.1 查询食物

```http
GET /api/v1/foods?keyword=鸡蛋&category=PROTEIN&excludeAllergens=PEANUT&page=1&pageSize=20
GET /api/v1/foods/{foodId}
```

响应项：

```json
{
  "id": 501,
  "name": "鸡蛋",
  "category": "PROTEIN",
  "defaultServingAmount": 50,
  "defaultServingUnit": "g",
  "nutritionPer100g": {
    "calories": 143,
    "protein": 12.6,
    "carbohydrate": 1.1,
    "fat": 9.5,
    "fiber": 0,
    "sugar": 1.1,
    "sodium": 142
  },
  "allergens": [],
  "source": "USDA",
  "sourceVersion": "2026-01"
}
```

### 6.2 查询和更新营养目标

```http
GET /api/v1/nutrition-targets/current
PUT /api/v1/nutrition-targets/current
```

请求：

```json
{
  "calories": 2200,
  "proteinG": 150,
  "carbohydrateG": 250,
  "fatG": 70,
  "fiberG": 30,
  "source": "USER_CONFIRMED"
}
```

### 6.3 创建饮食记录

```http
POST /api/v1/meal-records
```

请求：

```json
{
  "eatenAt": "2026-10-31T08:00:00+08:00",
  "mealType": "BREAKFAST",
  "items": [
    {
      "foodId": 501,
      "amount": 100,
      "unit": "g",
      "confirmedByUser": true
    },
    {
      "foodId": 502,
      "amount": 250,
      "unit": "ml",
      "confirmedByUser": true
    }
  ],
  "inputSource": "MANUAL",
  "note": ""
}
```

响应：

```json
{
  "id": 60001,
  "eatenAt": "2026-10-31T08:00:00+08:00",
  "mealType": "BREAKFAST",
  "items": [
    {
      "foodId": 501,
      "foodNameSnapshot": "鸡蛋",
      "amount": 100,
      "unit": "g",
      "estimatedNutrition": {
        "calories": 143,
        "proteinG": 12.6,
        "carbohydrateG": 1.1,
        "fatG": 9.5
      },
      "confidence": 1.0
    }
  ],
  "totalNutrition": {
    "calories": 310,
    "proteinG": 20.0,
    "carbohydrateG": 30.0,
    "fatG": 12.0
  },
  "createdAt": "2026-10-31T08:05:00+08:00"
}
```

### 6.4 查询饮食记录和每日汇总

```http
GET /api/v1/meal-records?date=2026-10-31&mealType=BREAKFAST&page=1&pageSize=20
GET /api/v1/nutrition/daily-summary?date=2026-10-31
GET /api/v1/nutrition/trends?from=2026-10-01&to=2026-10-31&metric=PROTEIN
```

每日汇总响应：

```json
{
  "date": "2026-10-31",
  "target": {
    "calories": 2200,
    "proteinG": 150,
    "carbohydrateG": 250,
    "fatG": 70
  },
  "consumed": {
    "calories": 1680,
    "proteinG": 122.5,
    "carbohydrateG": 180.0,
    "fatG": 48.0
  },
  "completionRate": {
    "calories": 0.76,
    "protein": 0.82,
    "carbohydrate": 0.72,
    "fat": 0.69
  },
  "mealCount": 3,
  "recordCompleteness": 0.75
}
```

### 6.5 饮食计划

```http
GET /api/v1/meal-plans?status=ACTIVE&page=1&pageSize=20
GET /api/v1/meal-plans/{planId}
POST /api/v1/meal-plans
PATCH /api/v1/meal-plans/{planId}
POST /api/v1/meal-plans/{planId}/activate
POST /api/v1/meal-plans/{planId}/replace-item
```

创建请求：

```json
{
  "name": "减脂训练日饮食计划",
  "date": "2026-10-31",
  "goal": "FAT_LOSS",
  "meals": [
    {
      "mealType": "LUNCH",
      "time": "12:00",
      "items": [
        {
          "foodId": 503,
          "amount": 150,
          "unit": "g"
        }
      ]
    }
  ],
  "assumptions": ["食物重量按可食用部分估算"]
}
```

替换食物请求：

```json
{
  "itemId": 70011,
  "replacementFoodId": 504,
  "reason": "不含花生且蛋白质接近"
}
```

服务端必须重新计算整份计划营养总量并执行过敏原检查。

### 6.6 饮水记录

```http
POST /api/v1/water-records
GET /api/v1/water-records?date=2026-10-31
```

请求：

```json
{
  "recordedAt": "2026-10-31T10:00:00+08:00",
  "amountMl": 300
}
```

---

## 7. 首页与趋势看板

### 7.1 首页概览

```http
GET /api/v1/dashboard/overview?date=2026-10-31
```

响应：

```json
{
  "date": "2026-10-31",
  "todayWorkout": {
    "planId": 30001,
    "title": "腿部训练",
    "estimatedMinutes": 45,
    "status": "NOT_STARTED"
  },
  "nutrition": {
    "caloriesConsumed": 1680,
    "caloriesTarget": 2200,
    "proteinConsumedG": 122.5,
    "proteinTargetG": 150
  },
  "weeklyWorkoutCompletionRate": 0.75,
  "latestWeightKg": 72.5,
  "weightChangeKg7d": -0.6,
  "quickQuestions": ["今天训练前应该吃什么？", "帮我调整今天的训练"]
}
```

### 7.2 趋势数据

```http
GET /api/v1/dashboard/trends?metric=WEIGHT&from=2026-10-01&to=2026-10-31
GET /api/v1/dashboard/trends?metric=TRAINING_VOLUME&from=2026-10-01&to=2026-10-31
GET /api/v1/dashboard/trends?metric=NUTRITION&from=2026-10-01&to=2026-10-31
```

响应：

```json
{
  "metric": "WEIGHT",
  "unit": "kg",
  "points": [
    {"date": "2026-10-01", "value": 73.1},
    {"date": "2026-10-31", "value": 72.5}
  ]
}
```

---

## 8. Agent 对话与智能计划

### 8.1 创建会话

```http
POST /api/v1/agent/conversations
```

请求：

```json
{
  "title": "我的训练和饮食咨询"
}
```

响应 `201`：

```json
{
  "id": "conv_01J9ABCDEF",
  "title": "我的训练和饮食咨询",
  "status": "ACTIVE",
  "createdAt": "2026-10-31T10:30:00+08:00"
}
```

### 8.2 查询会话和消息

```http
GET /api/v1/agent/conversations?status=ACTIVE&page=1&pageSize=20
GET /api/v1/agent/conversations/{conversationId}
GET /api/v1/agent/conversations/{conversationId}/messages?page=1&pageSize=50
```

`status` 支持 `ACTIVE`（默认）和 `ARCHIVED`。会话列表返回通用分页结构，`items` 为会话对象，包含 `id`、`title`、`status`、`lastMessageAt`、`createdAt`、`updatedAt`。已归档会话可以查询会话详情、消息历史和 Run 详情。已删除会话不会进入列表，其详情、消息和 Run 详情返回 `404 RESOURCE_NOT_FOUND`。

#### 训练日修订的保存方式与版本关系

训练日修订沿用 `WORKOUT_PLAN` 草稿及 `/agent/runs/{runId}/confirm` 确认接口。`plan_preview.draft.revision` 和 Run 中保存的 `draft.revision` 包含：

```json
{
  "basePlanId": 30001,
  "basePlanVersion": 3,
  "baseDayId": 30011,
  "beforeDayOfWeek": 3,
  "afterDayOfWeek": 4,
  "saveMode": "UPDATE_DRAFT"
}
```

`saveMode` 由服务端生成并持久化，客户端只提交原确认请求，不能自行决定保存方式：

| 值 | 适用条件 | 确认保存结果 |
| --- | --- | --- |
| `UPDATE_DRAFT` | 从未激活、无训练记录且未被替代的 DRAFT | 更新原训练日的星期，原计划版本加一，保留所有 ID，确认结果返回原计划 ID |
| `CREATE_REVISION` | 已激活过或有训练记录的可修订计划 | 新建 DRAFT，写入来源和根计划 ID，确认结果返回新计划 ID |

两种方式都需要用户手动激活。新修订版在激活前与来源计划同时可见；激活后，旧的已使用版本进入历史。确认时若原版本、归属、历史状态或保存方式适用条件发生变化，返回 `409 AGENT_CONFIRMATION_CONDITIONS_CHANGED`，要求重新生成预览。确认仍重新检查动作、器械和健康条件。

保存与 `workout_plan_revision_history` 审计、Run 确认状态在一个事务中提交；记录修改前后完整快照。重复确认（包含更换幂等键）返回同一资源，不再修改版本或追加审计。原地更新保留最初创建的 `confirmed_run_id`，本次修订 Run 通过审计表关联资源，因此原创建 Run 的确认重放和徒手范围继承继续有效。

兼容旧的待确认修订：缺少 `saveMode` 时按之前展示的“另存新版”处理。V33 仅依据同一用户已确认 Run 的整数 `revision.basePlanId` 回填旧计划关系；旧的未使用草稿来源转入历史；已经激活的旧修订会将其来源和已使用旧版归入历史，保留全部数据，不按名称推断关联。此迁移不会为过去的操作伪造前后快照审计。

#### 训练日修订的历史恢复与退出

`GET /api/v1/agent/conversations/{conversationId}` 的 `data` 新增 `workoutRevision`：

```json
{
  "workoutRevision": { "planId": 7, "planVersion": 1 }
}
```

仅当当前任务为待补充的计划修订、尚未主动退出且会话为 `ACTIVE` 时返回引用；其他情况为 `null`。前端选择历史会话时恢复横幅，并在续答的 `context.workoutRevision` 中携带该引用。后端也会在没有显式修订或训练反馈调整引用时续接未完成修订；显式引用优先。只读取当前请求之前已提交的任务状态，不从旧草稿或任意历史文本猜测目标计划。

主动退出：

```http
DELETE /api/v1/agent/conversations/{conversationId}/workout-revision
```

无需请求体。成功返回 `200` 和通用响应包裹，`data: null`。服务端保存已退出的任务状态版本上限，保留原消息和历史快照；重复退出幂等。运行中的会话返回 `409 AGENT_CONVERSATION_BUSY`；非当前用户或非活动会话返回 `404 RESOURCE_NOT_FOUND`。前端收到成功后清除修订模式，失败则保留模式并允许重试。切换页面或会话只清除本地绑定，不代表退出业务任务。

修订澄清回复在落库事务提交后发送一次 `token` 正文，再发送 `done`；若前端收到完成事件但没有正文或草稿预览，应使用 Run 查询和已保存消息恢复结果。

训练日修订继承原计划关联的已确认 Run 中的结构化器械范围：`BODYWEIGHT_ONLY` 仍为仅徒手，`PROFILE` 仍按当前档案器械复核；新星期由修订后的计划计算。手工计划及缺少生成快照的旧计划按 `PROFILE` 检查。修订草稿确认保存时使用本次持久化的同一份需求重新检查当前条件。

修订失败的 `WORKOUT_REVISION_UNAVAILABLE` 在 SSE `error.message` 与 Run 详情 `errorMessage` 中返回具体业务原因，例如缺少器械配置、某动作器械数量不足、原计划生成条件记录异常。前端对该错误码优先展示服务端业务原因，缺失时回退通用文案；其他错误码保留既有映射。

### 8.3 发送消息并获取 SSE 流

```http
POST /api/v1/agent/conversations/{conversationId}/messages
Accept: text/event-stream
Content-Type: application/json
```

请求：

```json
{
  "content": "今天晚上练腿，中午食堂有米饭、鸡腿、鱼、青菜、花生拌菜和炸鸡，我应该怎么选？晚上训练只有45分钟。",
  "clientMessageId": "msg_client_001",
  "context": {
    "date": "2026-10-31",
    "timezone": "Asia/Shanghai"
  }
}
```

服务端返回 `200 text/event-stream`。每条事件格式如下：

```text
event: status
data: {"runId":"run_01J9ABCDEF","node":"load_profile","message":"正在读取健康档案"}

```

事件定义：

#### `status`

```json
{
  "runId": "run_01J9ABCDEF",
  "node": "load_profile",
  "message": "正在读取健康档案"
}
```

`node` 示例：`intent_detection`、`load_profile`、`retrieve_knowledge`、`generate_plan`、`validate`、`waiting_confirmation`、`completed`。

#### `run_reused`

```json
{
  "runId": "run_01J9ABCDEF",
  "status": "RUNNING"
}
```

同一会话内，以相同 `clientMessageId` 提交相同正文和 context 时，复用原 Run 并发送此事件，随后关闭本次 SSE。此事件只表示本次 POST 已处理，不表示原 Run 已完成；前端使用 `GET /api/v1/agent/runs/{runId}` 恢复原状态和历史结果。服务端不再次调度 Agent。

相同 ID 携带不同正文、日期或时区时返回 `409 / AGENT_MESSAGE_ID_REUSED`；历史消息没有请求指纹时返回 `409 / AGENT_MESSAGE_LEGACY_REPLAY_UNSUPPORTED`；消息与 Run 关联异常时返回 `409 / AGENT_MESSAGE_STATE_INVALID`。原 Run 已失败时仍复用原失败记录，用户主动重试生成须使用新的 ID。

#### `tool_call`

```json
{
  "runId": "run_01J9ABCDEF",
  "toolCallId": "tool_001",
  "tool": "getNutritionProfile",
  "status": "success",
  "durationMs": 86,
  "summary": "已读取饮食偏好和过敏信息"
}
```

`status`：`running`、`success`、`failed`。

#### `source`

命中公共知识库的问答在回复保存后、`done` 之前发送此事件。未命中或检索不可用时，普通问答继续，且不发送 `source`。引用列表取自服务端检索，按文档去重。

```json
{
  "runId": "run_01J9ABCDEF",
  "sources": [
    {
      "documentId": 80001,
      "title": "训练前饮食与用餐时间",
      "version": "v1",
      "sourceUrl": "https://www.mayoclinic.org/healthy-lifestyle/fitness/in-depth/exercise/art-20045506",
      "publishedAt": "2023-12-21",
      "relevance": 0.89
    }
  ]
}
```

`version` 是本地知识文档版本。`publishedAt` 为可空的来源日期。`relevance` 是 MySQL 检索排序分数，不是置信度百分比。

#### `plan_preview`

```json
{
  "runId": "run_01J9ABCDEF",
  "draftType": "WORKOUT_AND_MEAL_PLAN",
  "requiresConfirmation": true,
  "draft": {
    "workoutPlan": {},
    "mealPlan": {},
    "workoutMealLink": {
      "date": "2026-10-31",
      "dayType": "TRAINING_DAY",
      "estimatedMinutes": 45
    },
    "warnings": ["花生拌菜可能含有花生，已排除"],
    "assumptions": ["鸡腿重量按去骨可食用部分估算"]
  },
  "expiresAt": "2026-10-31T10:45:00+08:00"
}
```

联合草稿包含整份训练计划和一天三餐。用户可以指定饮食日期。未指定时使用训练草稿的开始日。`workoutMealLink.date` 与 `mealPlan.date` 一致。`dayType` 取值为 `TRAINING_DAY`、`REST_DAY` 或 `OUTSIDE_PLAN`，分别表示当天有训练安排、计划周期内的休息日或日期超出本次训练计划。训练日若设置了预计时长，`estimatedMinutes` 返回分钟数，其余情况返回 `null`。

明确要求按已有训练计划选餐时，`MEAL_PLAN` 也可返回 `workoutMealLink`。此时训练安排来自本人已激活的计划，确认只保存饮食计划。

#### `token`

```json
{
  "runId": "run_01J9ABCDEF",
  "content": "根据你的花生过敏信息，午餐建议优先选择鱼、米饭和青菜。"
}
```

#### `error`

```json
{
  "runId": "run_01J9ABCDEF",
  "code": "MODEL_UNAVAILABLE",
  "message": "当前智能服务暂时不可用，请稍后重试"
}
```

#### `done`

```json
{
  "runId": "run_01J9ABCDEF",
  "messageId": "msg_01J9ABCDEF",
  "status": "WAITING_CONFIRMATION",
  "usage": {
    "inputTokens": 1200,
    "outputTokens": 480
  }
}
```

Agent 写操作必须先返回 `plan_preview`，不得在发送消息接口中直接保存训练计划或饮食计划。

#### 饮食记录的自然份量与补充对话（2026-11-27）

发送消息继续使用 `POST /api/v1/agent/conversations/{conversationId}/messages`，例如 `content: "今天08:30早餐两个鸡蛋和一杯低脂牛奶，帮我记录"`。前端无需计算克数或传入食物 ID。

- Agent 抽取原始数量和单位，服务端查询食物库及 `food_serving` 换算；已有种子数据中，两个鸡蛋换算为 100g，一杯低脂牛奶换算为 250ml。用户明确提供容量时优先采用，例如“一杯300ml”使用 300ml。
- 没有精确食物名时先搜索本地食物库，提供候选名称请用户确认。例如“牛奶”不能直接当作“低脂牛奶”。此处尚未接入互联网搜索。
- 缺餐次、时间或某项份量时，保存待补充餐并只追问缺项。用户可以只回复“08:30”“300ml”或候选名称。相对日期按首次提供的日期固定；明确重新记录另一餐时清空旧餐。切换话题或生成可确认预览后停止承接旧的待补充餐。
- 待补充状态随该轮回复保存到 `agent_step`，按用户、会话及请求消息隔离；追问和预览均不写入正式饮食记录，仍需用户确认。

`plan_preview` 的 `draftType=MEAL_RECORD` 时，`draft.mealRecord` 新增 `portionNotes: string[]`，运行详情同样返回该字段。前端应在确认卡片中展示换算依据；旧草稿缺失时按空数组处理。例如：

```json
{
  "portionNotes": [
    "鸡蛋：2个，按食物库「1个 ≈ 50g」估算为 100g；实际大小不同可在确认前告诉我。"
  ]
}
```

`items[].amount` 与 `items[].unit` 始终使用换算后的 g/ml。若食物库缺少相应份量或存在相互冲突的换算，继续询问该项重量/容量，不让模型生成未经核实的数值。

### 8.4 查询 Agent 运行详情

```http
GET /api/v1/agent/runs/{runId}
```

响应：

```json
{
  "runId": "run_01J9ABCDEF",
  "conversationId": "conv_01J9ABCDEF",
  "status": "WAITING_CONFIRMATION",
  "intent": "WORKOUT_AND_MEAL_PLAN",
  "steps": [
    {
      "node": "load_profile",
      "status": "SUCCESS",
      "startedAt": "2026-10-31T10:30:01+08:00",
      "durationMs": 86
    }
  ],
  "draftType": "WORKOUT_AND_MEAL_PLAN",
  "draft": {},
  "sources": [],
  "createdAt": "2026-10-31T10:30:00+08:00"
}
```

会话刷新时，可通过 `sources` 恢复该轮已保存的知识引用。该字段与 `source` 事件使用相同结构，无引用时返回空数组。

### 8.5 确认或拒绝 Agent 草稿

```http
POST /api/v1/agent/runs/{runId}/confirm
```

联合草稿使用一次确认，把两个计划一起保存为 `DRAFT`。任一项复核或保存失败时整笔事务回滚。拒绝和过期返回空 `createdResources`。客户端重试同一决定时复用 `Idempotency-Key`，已确认的 Run 在换键重试时也返回原资源 ID。

请求：

```json
{
  "accepted": true,
  "draftType": "WORKOUT_AND_MEAL_PLAN",
  "comment": "确认保存"
}
```

拒绝或要求修改：

```json
{
  "accepted": false,
  "draftType": "WORKOUT_AND_MEAL_PLAN",
  "comment": "把深蹲替换成膝盖压力小一点的动作"
}
```

响应：

```json
{
  "success": true,
  "code": "OK",
  "message": "方案已保存",
  "data": {
    "runId": "run_01J9ABCDEF",
    "status": "CONFIRMED",
    "createdResources": [
      {"type": "WORKOUT_PLAN", "id": 30001},
      {"type": "MEAL_PLAN", "id": 70001}
    ]
  },
  "traceId": "tr_01J9ABCDEF",
  "timestamp": "2026-10-31T10:45:00+08:00"
}
```

确认接口必须携带 `Idempotency-Key`，服务端需要重新加载草稿、重新执行权限检查、过敏原检查和业务规则校验，然后在一个事务中保存。

### 8.6 Agent 反馈

```http
POST /api/v1/agent/conversations/{conversationId}/feedback
```

请求：

```json
{
  "messageId": "msg_01J9ABCDEF",
  "rating": 5,
  "tags": ["USEFUL", "ACCURATE"],
  "comment": "建议比较实用"
}
```

`rating` 必填，为 `1～5` 的整数；`messageId` 必填，最长 64 字符。`comment` 选填，最多 200 字；空白说明保存为 `null`。`tags` 选填，最多 10 项，每项为 1～32 字符的非空白文本；服务端去除首尾空白、去重并排序，未填写时返回空数组。当前页面提供星级和说明，暂不展示标签选择。

仅会话所有者可以评价该会话内已保存的 `ASSISTANT` 消息。每位用户对同一消息最多保存一条评价，暂不支持修改：相同内容重复提交返回原记录，不同内容重复提交返回 `409 AGENT_FEEDBACK_ALREADY_SUBMITTED`。此接口通过用户与消息的唯一约束及事务实现重复提交处理，不依赖 `Idempotency-Key`；该请求头不会触发评价更新。

首次成功及相同内容重试均返回 `200`，统一响应体的 `data` 为：

```json
{
  "messageId": "msg_01J9ABCDEF",
  "rating": 5,
  "tags": ["ACCURATE", "USEFUL"],
  "comment": "建议比较实用",
  "createdAt": "2026-11-26T12:00:00.000Z"
}
```

查询单条消息的已存评价：

```http
GET /api/v1/agent/conversations/{conversationId}/messages/{messageId}/feedback
```

成功返回 `200`，`data` 为上述评价对象；尚未评价时为 `null`。用于重复提交冲突后的状态核实。

消息历史的页码和游标查询均在每条消息中增加 `feedback` 字段，值为上述评价对象或 `null`；后端按页批量查询，前端无需逐条请求。归档会话可以读取已有评价，并允许重试原有的相同评价；提交新的评价返回 `409 AGENT_CONVERSATION_ARCHIVED`。

| 场景 | HTTP 状态 / 错误码 |
| --- | --- |
| 评分、说明、标签或消息 ID 不合法 | `422 VALIDATION_ERROR` |
| 评价用户消息等非助手消息 | `422 AGENT_FEEDBACK_MESSAGE_INVALID` |
| 已评价后提交不同内容 | `409 AGENT_FEEDBACK_ALREADY_SUBMITTED` |
| 在归档会话中首次评价 | `409 AGENT_CONVERSATION_ARCHIVED` |
| 会话或消息不存在、消息不属于该会话、访问他人或已删除会话 | `404 RESOURCE_NOT_FOUND` |

本功能仅保存用户对回答的评价，不自动修改 Agent Memory、提示词或模型参数。

### 8.7 重命名、归档、恢复和删除会话

| 方法与路径 | 请求体 | 成功结果 |
| --- | --- | --- |
| `PATCH /api/v1/agent/conversations/{conversationId}/title` | `{"title":"下肢训练讨论"}` | `200`，`data` 为更新后的会话对象 |
| `PATCH /api/v1/agent/conversations/{conversationId}/status` | `{"status":"ARCHIVED"}` 归档，`{"status":"ACTIVE"}` 恢复 | `200`，`data` 为更新后的会话对象 |
| `DELETE /api/v1/agent/conversations/{conversationId}` | 无 | `204`，无响应体 |

- 操作仅限会话所属会员。未找到目标或目标属于其他会员时返回 `404 RESOURCE_NOT_FOUND`。
- 会话有运行中的 Run 时，归档和删除返回 `409 AGENT_CONVERSATION_BUSY`，可在回复结束后重试。
- 当前和已归档的会话均可重命名。标题去除首尾空白后不能为空，最长 255 个字符。已删除的会话重命名返回 `404 RESOURCE_NOT_FOUND`。
- 归档后可查看会话历史。发送消息要求会话处于 `ACTIVE`，确认或拒绝归档会话的草稿返回 `409 AGENT_CONVERSATION_ARCHIVED`。恢复后，草稿仍按原有效期处理。
- 删除采用逻辑删除，会员端不能恢复。已保存的训练计划、饮食计划、饮食记录和训练偏好会保留。所属会员重复删除同一会话返回 `204`。

---

## 9. 知识库接口（管理员）

### 9.1 公开资料管理

| 方法与 URL | 请求 | `data` |
| --- | --- | --- |
| `GET /api/v1/admin/knowledge/sources` | 无 | 公开来源列表 |
| `POST /api/v1/admin/knowledge/sources` | `{"sourceName":"训练指导","sourceUrl":"https://example.com/training"}` | `201`，如 `{"id":9,"sourceName":"训练指导","sourceUrl":"https://example.com/training"}` |
| `GET /api/v1/admin/knowledge/documents` | 可选 `documentType`、`status`、`page`、`pageSize` | 文档分页 |
| `GET /api/v1/admin/knowledge/documents/{id}` | 文档 ID | `{ document, content }`，`content` 是库内保存的摘要 |
| `PATCH /api/v1/admin/knowledge/documents/{id}/status` | `{"status":"ARCHIVED","reason":"待复核"}` | 更新后的文档 |

`sourceName` 和 `sourceUrl` 必填，最大长度分别为 128 和 1024 字符。来源链接须为不含账号信息的完整 HTTP 或 HTTPS URL。不合法的输入返回 `422 VALIDATION_ERROR`。去除首尾空白后链接与已有公开来源完全相同时，返回 `409 KNOWLEDGE_SOURCE_DUPLICATE`。创建成功的来源可在新增知识文档时选用。

文档字段为 `id`、`title`、`documentType`、`sourceName`、`sourceUrl`、`version`、`status`、`publishedAt`、`chunkCount`。`chunkCount` 统计已索引的片段。状态更新支持 `PUBLISHED` 和 `ARCHIVED`。发布要求有来源链接及已索引片段，否则返回 `409 KNOWLEDGE_NOT_READY`。归档后该文档退出 Agent 检索。新增文档和重建索引属于后续功能。

### 9.2 Agent 检索测试

```http
GET /api/v1/admin/knowledge/search?q=训练前应该吃什么
```

`q` 必填，最多 500 字符。接口用 Agent 相同的主题匹配和 MySQL 全文检索，返回最多 3 条 `{ source, excerpt }`。`source` 含 `documentId`、`title`、`version`、`sourceUrl`、`publishedAt`、`relevance`。结果为空时 `data` 为 `[]`。查询直接读取库内摘要。

---

## 10. 管理端接口

`/api/v1/admin/**` 需要有效 Bearer Token。JWT 与数据库均须拥有 `ADMIN` 角色，数据库账号须为 `ACTIVE`。未认证返回 `401`，无管理权限返回 `403`。分页参数默认 `page=1&pageSize=20`，`page` 从 1 开始，`pageSize` 为 1 至 100，列表 `data` 遵循通用分页格式。状态请求中的 `reason` 必填，最多 240 字符。实际发生的更新与审计记录在同一事务提交。

### 10.1 用户管理

| 方法与 URL | 请求 | `data` |
| --- | --- | --- |
| `GET /api/v1/admin/users` | 可选 `keyword`（账号或昵称）、`role`、`status` 和分页参数 | 用户分页 |
| `GET /api/v1/admin/users/{id}` | 用户 ID | 用户 |
| `PATCH /api/v1/admin/users/{id}/status` | `{"status":"DISABLED","reason":"管理员复核"}` | 更新后的用户 |
| `PATCH /api/v1/admin/users/{id}/roles` | `{"roles":["MEMBER","TRAINER"]}`，全量替换角色 | 更新后的用户 |

用户字段为 `id`、`account`、`displayName`、`status`、`roles`、`lastLoginAt`、`createdAt`。状态支持 `ACTIVE`、`DISABLED`，角色支持 `MEMBER`、`TRAINER`、`ADMIN`，至少保留一个角色。本人禁用或撤销本人的 `ADMIN` 返回 `409 ADMIN_SELF_CHANGE`。禁用账号会撤销其刷新令牌，并阻止该账号使用现有访问令牌访问受保护接口。撤销 `ADMIN` 即时阻止现有访问令牌调用管理接口。授予 `ADMIN` 后刷新令牌或重新登录以取得新角色。

### 10.2 公共目录

| 方法与 URL | 请求 | `data` |
| --- | --- | --- |
| `GET /api/v1/admin/catalog/{catalog}` | 可选 `keyword`（名称）、`status` 和分页参数 | 目录条目分页 |
| `PATCH /api/v1/admin/catalog/{catalog}/{id}/status` | `{"status":"INACTIVE","reason":"目录复核"}` | 更新后的目录条目 |

条目字段为 `id`、`name`、`detail`、`status`、`coverAssetId`、`coverUrl`、`coverUrlExpiresAt`。封面字段见 10.2.1。四类目录均支持 `ACTIVE` 和 `INACTIVE`，器械还支持 `MAINTENANCE`。

| `catalog` | `detail` |
| --- | --- |
| `EXERCISES` | 动作难度 |
| `MUSCLES` | 肌群编码 |
| `EQUIPMENT` | 器械类别 |
| `FOODS` | 食物来源 |

### 10.2.1 动作、器械、食物封面图片（已实现）

以下写接口需要有效的管理员身份；普通会员通过动作、器械、食物的列表或详情接口获得封面地址。

| 方法与 URL | 请求 | HTTP / `data` |
| --- | --- | --- |
| `POST /api/v1/admin/media/images` | `multipart/form-data`：`file` 文件、`purpose` 取下表对应值 | 201 / 上传资源信息 |
| `PUT /api/v1/admin/catalog/{catalog}/{id}/cover` | JSON：`{"assetId":101}` | 200 / 封面关联信息 |
| `DELETE /api/v1/admin/catalog/{catalog}/{id}/cover` | 无请求体 | 200 / 三个封面字段均为 `null` |

`catalog` 与上传用途的对应关系：

| catalog | purpose | 会员查询接口 |
| --- | --- | --- |
| `EXERCISES` | `EXERCISE_COVER` | `GET /api/v1/exercises`、`GET /api/v1/exercises/{id}` |
| `EQUIPMENT` | `EQUIPMENT_COVER` | `GET /api/v1/equipment`、`GET /api/v1/equipment/{id}` |
| `FOODS` | `FOOD_COVER` | `GET /api/v1/foods`、`GET /api/v1/foods/{id}` |

三类目录的列表和详情均返回 `coverAssetId`、`coverUrl`、`coverUrlExpiresAt`，缺图时为 null。动作保留 `thumbnailUrl` 并与封面地址同步；尚未管理封面的旧动作兼容原 `thumbnail_url`。管理动作封面后清空旧字段，移除封面时不会恢复旧图。肌群不支持封面接口。

上传响应 `data` 示例（外层沿用统一 `ApiResponse`）：

```json
{
  "assetId": 101,
  "purpose": "EQUIPMENT_COVER",
  "contentType": "image/png",
  "sizeBytes": 182340,
  "width": 1200,
  "height": 900,
  "previewUrl": "临时预览地址",
  "previewUrlExpiresAt": "2026-11-29T09:15:00Z"
}
```

设置封面响应 `data`：

```json
{
  "coverAssetId": 101,
  "coverUrl": "临时图片访问地址",
  "coverUrlExpiresAt": "2026-11-29T09:15:00Z"
}
```

动作、器械、食物列表、详情及管理端目录项增加 `coverAssetId`、`coverUrl`、`coverUrlExpiresAt`。无封面时均为 `null`；存储关闭时保留已有 `coverAssetId`，已关联资源的地址与过期时间为 `null`。肌群目录的三个字段为 `null`。地址使用私有桶预签名 GET，默认有效期 15 分钟，查询时生成；不可持久化签名 URL，也不可更换签名中的 host/port。浏览器必须可访问配置的 MinIO API 地址。

上传仅支持真实 JPEG/PNG，最大为 5MiB 与 `MINIO_MAX_UPLOAD_SIZE` 中较小者；单边最多 6000 像素，总像素最多 1600 万，后端实际解码验证。客户端不指定 bucket/objectKey。用途仅接受 `EQUIPMENT_COVER`、`EXERCISE_COVER`、`FOOD_COVER`，绑定时必须匹配目录类型。上传不会自动绑定目录条目，取消或关联失败的资源在无引用且上传超过 24 小时后可回收；临时失败重试可能产生新的未引用上传，由同一清理机制回收。重新上传生成全新对象路径。

| 错误码 | HTTP | 含义 |
| --- | --- | --- |
| `IMAGE_INVALID` | 422 | 空文件、真实格式不符、损坏图片或像素超限 |
| `IMAGE_TOO_LARGE` | 413 | 文件或 multipart 请求超过上传限制 |
| `STORAGE_DISABLED` | 503 | 存储未启用 |
| `STORAGE_UNAVAILABLE` | 503 | 对象存储操作失败，可稍后重试 |
| `RESOURCE_NOT_FOUND` | 404 | 设置封面时目录条目或资源不存在 |
| `MEDIA_UNAVAILABLE` | 409 | 资源未就绪、用途不符、所在桶不符，或已进入清理流程；重新上传 |
| `VALIDATION_ERROR` | 422 | assetId 非正整数，或图片用途不支持 |

缺少 multipart 文件/用途返回 400；未登录返回 401，非管理员写入返回 403。移除仅清空关联，不会立即删除文件。绑定失败保留原封面；清理删除失败保留待删除状态并重试。上传、关联变更和移除写入审计日志。

### 10.3 Agent 运行日志

| 方法与 URL | 可选筛选 | `data` |
| --- | --- | --- |
| `GET /api/v1/admin/agent/runs` | `userId`、`status`、`from`、`to` 和分页参数 | 运行记录分页 |
| `GET /api/v1/admin/agent/runs/{runId}` | 无 | `{ run, steps, toolCalls, promptVersion }` |
| `GET /api/v1/admin/agent/tool-calls` | `runId`、`toolName` 和分页参数 | 工具调用分页 |

`promptVersion` 的结构为 `{ "name": "intent-classifier", "version": "v1" }`，记录该 Run 实际选择的意图分类系统提示词版本。旧 Run 或尚未进入分类的 Run 可返回 `null`。

`from` 和 `to` 为 `YYYY-MM-DD` 格式的 UTC 自然日，包含所填日期。`run` 含 `runId`、`userId`、`intent`、`status`、`draftType`、`confirmationStatus`、`modelName`、`inputTokens`、`outputTokens`、`durationMs`、`errorCode`、`createdAt`、`completedAt`。步骤记录含 `stepNo`、`node`、`status`、`durationMs`、`startedAt`。工具调用含 `runId`、`toolCallId`、`toolName`、`status`、`durationMs`、`createdAt`。响应仅返回这些运行字段。

意图分类提示词随应用发布。发布新版本时新增模板资源和 Flyway 迁移，在同一事务中停用旧版本并启用新版本。已登记版本的模板和校验值保留，以便历史 Run 仍能关联到原来的版本。

---

## 11. 系统健康与配置

```http
GET /actuator/health
GET /actuator/metrics
GET /v3/api-docs
GET /swagger-ui/index.html
```

`/actuator` 和 Swagger 生产环境必须进行访问控制，不能匿名暴露敏感指标或内部接口。

---

## 12. 前后端联调约定

### 12.1 前端状态处理

前端统一根据 `success`、HTTP 状态码和 `code` 处理结果，不根据 `message` 文案判断业务逻辑。枚举值由后端返回，前端展示文案统一维护在 `smart-gym-web/src/constants/errorMessages.ts`，与 §1.6 同步。

- 已知错误码显示对应的具体提示；调用方设置 `silent` 时由页面自行处理。
- 未知后端错误码显示“请求失败，请稍后重试”；不直接把未经约定的后端 `message` 展示给用户。
- 校验错误可以结合 `data.fieldErrors` 或 `data.violations` 给出字段提示；`traceId` 用于联调与问题定位。
- 未收到 HTTP 响应时，请求层生成本地 `NETWORK_ERROR`，显示“网络异常或请求超时，请检查网络后重试”。收到非统一信封的 HTTP 错误响应时，生成本地 `HTTP_<状态码>`，显示“请求失败（状态码）”。两者均不是后端业务错误码。

### 12.2 Agent SSE 重连

- 客户端保存最近一次 `runId` 和事件顺序。
- 网络中断后，优先调用 `GET /agent/runs/{runId}` 查询最终状态。
- 尚未取得 `runId` 时，当前发送过程最多重传一次 POST，必须复用首次请求的 `clientMessageId`、正文和完整 context；不得在重传时重新计算日期或生成 ID。HTTP 业务错误和主动取消不自动重传。
- 收到 `run_reused` 后按原 `runId` 执行 GET 恢复；已取得 Run ID 后的断线也只查询原任务。
- 历史消息中，用户消息的 `runId` 可用于恢复尚未保存助手回复的 RUNNING/FAILED 任务。页面刷新不会自动提交一条新消息。
- 对于已经收到 `done` 的运行，不重复提交确认。
- `token` 事件只用于展示文本，业务数据以 `plan_preview` 和确认接口响应为准。

### 12.3 时间和时区

- 前端提交带时区的时间戳。
- 业务日期字段以用户设置的时区计算。
- 认证相关时间在数据库以 UTC 语义保存；认证接口响应返回带 UTC 偏移的 ISO 8601 时间（如 `...Z`）。业务模块接入用户时区后，再按用户时区展示业务时间。

### 12.4 权限边界

- 用户只能访问自己的健康档案、训练、饮食和 Agent 会话。
- 教练只能访问已授权用户的数据。
- 管理员接口统一使用 `/admin` 前缀，并检查管理员角色和操作权限。
- Agent 工具不接受前端传入的任意 `userId`，默认从登录上下文取得当前用户身份。

### 12.5 建议的联调顺序

1. 第一步：认证、当前用户和健康档案。
2. 第二步：肌群、动作、器械、训练计划和训练记录。
3. 第三步：食物、营养目标、饮食记录和每日汇总。
4. 第四步：首页、趋势图和管理端基础页面。
5. 第五步：Agent 会话、SSE、计划预览和确认。
6. 第六步：RAG、来源引用、记忆和训练饮食联动。

---

## 13. 首版暂不开放的接口

以下能力先保留在产品规划中，不进入 v1.2 接口契约：

- 多 Agent 之间的内部通信接口
- 摄像头动作识别接口
- 食物图片识别接口
- 智能手环和 IoT 设备接口
- 外卖平台菜单同步接口
- 教练端复杂排课和用户授权接口

后续新增接口必须保持 `/api/v1` 的兼容性；破坏性修改使用 `/api/v2`，或者通过新增字段实现向后兼容。
