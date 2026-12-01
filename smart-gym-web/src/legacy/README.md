# 旧版代码归档

这里存放改版前的会员端与后台实现，只作留档与对照，不参与构建、不注册路由、不被任何新页面引用。

## 目录

- `dashboard/index.vue`：改版前的会员首页（`/dashboard`）。顶部卡片汇总、ECharts 趋势、快捷入口，使用 `el-card` 与 `MemberLayout` 侧栏。改版后 `/dashboard` 重定向到新首页 `/`。
- `MemberLayout.vue`：改版前的会员端布局（左侧边栏 + 顶栏 + `el-main`）。新页面统一使用顶层路由 + `components/HomeNav.vue`，不再嵌套布局。
- `PagePlaceholder.vue`：早期占位页组件，改版后所有页面都已实现，没有引用。
- `ExerciseImageFrame.vue`：动作封面的早期实现，已被 `components/ExerciseImageFrame.vue` 的替代方案（`CatalogCoverImage.vue` / `EquipmentCoverImage.vue`）取代。
- `admin/CatalogView.vue`：改版前的后台「公共目录」页（Element Plus 表格 + 弹窗）。新版页面是 `views/admin/catalog/index.vue`（纸张风格台账 + 动作资料与审核弹窗），`/admin/catalog` 已指向新页面。
- `admin/UsersView.vue`：改版前的后台「用户管理」页（Element Plus 表格 + 角色弹窗）。新版页面是 `views/admin/users/index.vue`（成员台账 + 编辑角色纸面弹窗），`/admin` 已指向新页面。
- `admin/AgentLogsView.vue`：改版前的后台「Agent 日志」页（Element Plus 表格 + 运行详情弹窗）。新版页面是 `views/admin/agent/index.vue`（运行台账 + 运行详情纸面弹窗），`/admin/agent-logs` 已指向新页面。
- `admin/KnowledgeView.vue`：改版前的后台「知识库」页（Element Plus 表格 + 检索测试 + 查看弹窗）。新版页面是 `views/admin/knowledge/index.vue`（知识台账 + 就地检索 + 查看/导入纸面弹窗），`/admin/knowledge` 已指向新页面。
- `admin/KnowledgeCreateDialog.vue`：改版前的「新增知识文档」弹窗，已被 `views/admin/knowledge/ImportSheet.vue` 取代。

## 为什么还留着

改版过程中需要对照旧版的字段、请求和边界处理，例如旧首页调用了哪些接口、错误态怎么呈现。等清理阶段确认没有参考价值后，可以整目录删除。

## 注意

- 这些文件内引用了已删除的路径（如 `@/views/home-preview/HomeNav.vue`），直接复制回去需要一并修引用。
- `tsconfig.app.json` 已把 `src/legacy/**` 排除在类型检查之外，Vite 也不会打包它们（没有入口引用）。归档代码不会影响构建。
- 如果以后想恢复某个页面，先把文件移回 `src/views/` 或 `src/components/`，再修掉里面的旧路径引用并注册路由。
