# 管理后台改版（`/admin`、`/admin/catalog`、`/admin/agent-logs`、`/admin/knowledge`）

设计概念是「资料台账」。后台页面不再是 Element Plus 表格，而是管理员用的一本纸面台账：页头给出眉题、标题、说明与几栏概况，正文用粗上规则线开页，行与行之间是细规则线，状态用轻微倾斜的印章，操作是一行可聚焦的文字链。

四个后台页已全部改版：

- `/admin`（用户管理）：成员名录，按账号或昵称、角色、状态筛选，行内改角色、禁用／启用账号。
- `/admin/catalog`（公共目录）：动作、肌群、器械、食物四个页签；动作行带「AI 编排审核」印章，资料录入与审核在同一个纸面弹窗里完成。
- `/admin/agent-logs`（Agent 日志）：运行台账与工具调用两个页签；运行行可打开运行详情，看模型、提示词版本、步骤与工具调用。
- `/admin/knowledge`（知识库）：知识文档台账（发布／归档、按批生成向量），下方是就地「Agent 检索测试」。

旧版页面已归档到 `src/legacy/admin/`（`CatalogView.vue`、`UsersView.vue`、`AgentLogsView.vue`、`KnowledgeView.vue`、`KnowledgeCreateDialog.vue`）。

## 文件

- `src/views/admin/users/index.vue`：用户管理页（成员台账、筛选、角色弹窗、禁用原因框）。
- `src/views/admin/agent/index.vue`：Agent 日志页（运行台账 / 工具调用两个页签、筛选、分页）。
- `src/views/admin/agent/RunSheet.vue`：运行详情弹窗（概要、步骤、工具调用）。
- `src/views/admin/knowledge/index.vue`：知识库页（文档台账、发布归档、按批生成向量、就地检索测试、查看弹窗挂载）。
- `src/views/admin/knowledge/ImportSheet.vue`：新增知识文档弹窗（来源选择与新增、Markdown 正文、导入 .md 文件）。
- `src/views/admin/knowledge/DocumentSheet.vue`：文档正文查看弹窗。
- `src/views/admin/ConsolePager.vue`：四个后台页共用的分页（上一页 / 页码 / 下一页）。
- `src/views/admin/catalog/index.vue`：公共目录页（页头概况、页签、筛选、台账、分页、行内操作）。
- `src/views/admin/catalog/ExerciseSheet.vue`：动作资料与 Agent 编排审核弹窗（新建、编辑、审核共用）。
- `src/views/admin/CatalogCreateDialog.vue` / `CatalogCoverDialog.vue`：肌群／器械／食物的新增与封面维护，沿用原组件，只通过 `sg-sheet` 类套上纸面弹窗外观。
- `src/styles/console.css`：四个后台页共用的台账骨架（`.sg-console` 下的页头、页签、工具栏、表格、印章、文字链、分页、空态与响应式）；列宽等页面细节留在各自组件的 scoped 样式里。
- `src/styles/paper-sheet.css`：弹窗与确认框的纸面基座（`.sg-sheet`、`.sg-messagebox`），只作用于带这些类的元素，不影响会员端与其它后台页。
- `src/layouts/AdminLayout.vue`：侧栏改为纸面导航（墨色标题、朱红活动条、细规则线）。

## 用户管理

- 列表：`GET /admin/users`，参数 `keyword / role / status / page / pageSize`；筛选通过「查询」提交，清空筛选回到第一页。
- 禁用／启用：`PATCH /admin/users/{id}/status`，`{status, reason}`；先弹原因框（1–240 字，写审计日志），取消则不提交。
- 角色：`PATCH /admin/users/{id}/roles`，`{roles}`；弹窗内勾选，至少保留一个角色。
- 当前登录账号（按 `auth.user.id` 判断）不能禁用、不能取消自己的 `ADMIN` 角色，行内会标「当前账号」，按钮置灰并带说明。
- 失败提示落在页面或弹窗内（`role="alert"`），不重复弹全局 toast；角色保存失败时弹窗不关闭、已勾选项保留。
- 窄屏（≤640px）隐藏角色与上次登录两列，优先露出操作列。

## Agent 日志

- 运行列表：`GET /admin/agent/runs`，参数 `userId / status / from / to / page / pageSize`；日期按 UTC 输入。
- 工具调用：`GET /admin/agent/tool-calls`，参数 `toolName / runId / page / pageSize`。
- 运行详情：`GET /admin/agent/runs/{runId}`，只在打开详情时请求；展示 `promptVersion`（`名称 / 版本`）、模型、耗时、token、错误码、步骤与工具调用。
- 只读：日志不提供修改或删除入口，行内只有「查看详情」。
- 状态用印章：已完成／已确认为绿，待确认为黄，失败／已驳回为朱红，运行中为灰。

## 知识库

- 列表：`GET /admin/knowledge/documents`，参数 `documentType / status / page / pageSize`；分页用共用分页组件。
- 发布／归档：`PATCH /admin/knowledge/documents/{id}/status`，`{status, reason}`，先弹原因框（1–240 字）。
- 向量：`POST /admin/knowledge/documents/{id}/embeddings`，一次写一批；`向量` 列显示 `已嵌入 / 总块数`，未补齐时行内出现「生成向量 / 继续生成」，补满后入口消失。
- 新增文档：弹窗内选来源（没有来源时可以就地新增公开来源，只需名称与 http(s) 链接），粘贴正文或导入 `.md`（≤20,000 字），保存后为草稿并提示自动分块数。
- 检索测试：`GET /admin/knowledge/search?q=…`，命中结果按「编号 / 标题 · 版本 / 摘要」列出；归档文档不会再出现在结果里。
- 生成向量期间按钮置灰、行内显示「生成中」；失败提示留在页面上，重试成功后才清除。

## 公共目录 · 接口与语义

- 列表：`GET /admin/catalog/{CATALOG}`，只带 `keyword / status / page / pageSize`；动作行只读 `agentPlanEligible` 渲染审核印章，**不逐行拉详情**。
- 详情：`GET /admin/exercises/{id}`，点「编辑资料」或「审核通过／撤销审核」时才请求；返回 `reviewReady / reviewStatus / reviewIssues`、`agentPlanEligible` 与已停用的关联。
- 新建：`POST /admin/exercises`（201）；保存：`PUT /admin/exercises/{id}` 全量替换，只提交可写字段（不含 `status / agentPlanEligible / reviewReady / reviewStatus / reviewIssues`）。
- 审核：`PUT /admin/exercises/{id}/agent-eligibility`，`{eligible, reason}`，`reason` 必填且 ≤500 字。
- 状态：`PATCH /admin/catalog/{catalog}/{id}/status`，先弹原因框（1–240 字）再提交。
- 保存一律撤销此前的审核（`agentPlanEligible=false`），前端提示「资料已保存，需要重新审核」。
- 禁忌三态：`null` 表示尚未维护（阻止审核）、`[]` 表示已确认无已知禁忌、非空数组是条目；未勾选「确认该动作没有已知禁忌条目」且不填条目时提交 `null`，绝不自动转成 `[]`。
- 器械：`BODYWEIGHT` 分类强制 `required:true`、`requiredQuantity:null`；实体必需器械缺数量可以保存但不能审核；器械分类来自选项 `detail`，不硬编码 ID。
- 关联里已停用的肌群／器械会保留在编辑表单中，并补进下拉选项显示「（已停用）」，不会被静默丢弃。
- 审核失败（HTTP 422 `EXERCISE_REVIEW_NOT_READY`）按错误码映射成中文提示，随后重新拉取详情刷新审核状态；已保存的动作不会重复创建。

## 公共目录 · 交互

- 页签切换会清空名称／状态筛选并回到第一页。
- 名称与状态筛选通过「查询」提交，回车同样生效；新增成功后清空筛选并刷新第一页。
- 行内操作用文字链：上传／管理封面、编辑资料、审核通过／撤销审核、停用／启用（器械另有设为维护中）。
- 审核弹窗内在有未保存修改时禁止提交审核，并提示「有未保存的修改，保存后才能提交审核。」；资料不完整时按钮禁用并给出 422 前的提示。
- 关闭弹窗时若有未保存修改，先确认「放弃修改？」。
- 弹窗内保存成功后不关闭，列表在后台刷新，方便连续补全资料。

## 视觉与响应式

- 复用 `src/styles/tokens.css`：纸色 `#F4F5F0`、纸面 `#FFFFFF`、墨色 `#16201B`、规则线 `#D9DDD4`、朱红 `#C33A2D`、正向绿 `#2C7155`、黄褐 `#B07D1F`；数字用 Barlow Condensed 与 tabular numerals。
- 直角、细线、无阴影；状态与审核用轻微倾斜的印章，操作是可聚焦的文字链。
- 900px 以下隐藏封面与难度／类型列，台账可横向滚动；720px 以下侧栏折成顶部横向导航。弹窗在窄屏占 96vw，表单单列。
- 日志与知识库在 900px 以下隐藏意图／错误码、分类／来源／版本等次要列；640px 以下只保留「编号或标题 / 状态 / 操作」，操作列不出屏。
