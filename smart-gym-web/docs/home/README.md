# 首页（`/`）

设计概念是「教练每天早上递来的一张训练处方」：纸面、细规则线、动作 / 组数 / 次数 / 休息表格、倾斜的状态印章，以及用举重片表示的周历。数字使用本地打包的 Barlow Condensed，中文正文使用系统无衬线字体，不依赖运行时 Google Fonts。

这是会员端的正式首页。改版完成后原 `/dashboard` 页面已归档到 `src/legacy`，旧地址保留重定向。

## 页面结构

- **顶栏**：[`components/HomeNav.vue`](../../src/components/HomeNav.vue)，会员端所有页面共用（首页、AI 助理、训练计划、训练记录、饮食、动作库、档案），含移动端菜单与用户菜单。
- **页头**：左侧一句「今日处方」说明与当前日期，右侧是当日状态印章（训练日 / 休息日 / 已完成 / 待开始）。
- **今日处方**：`PrescriptionSheet.vue`。动作 / 组数 / 次数 / 休息按表格排布，底部给出预计时长与目标肌群。
- **燃料台账**：`FuelLedger.vue`。热量与蛋白质用横条对照目标，体重单列。
- **本周**：`WeekStrip.vue`。周一到周日用举重片大小和填色编码完成情况，空格为未安排。
- **趋势**：`TrendPanel.vue`。ECharts 折线，可切换体重 / 训练容量 / 热量，切换时单独请求。
- **教练留言**：`CoachNotes.vue`。推荐问题，点击跳到 AI 助理并带上上下文。

## 交互与业务边界

- 数据全部来自现有接口，没有编造统计：`/dashboard/overview`、`/member/profile`、`/workout-plans/today`、`/workout-sessions?from=&to=&status=COMPLETED`、`/dashboard/trends`。
- 分区块降级：任一区块失败只让该区块显示不可用与重试，不整页白屏；`/dashboard/overview` 失败时整页显示错误态。
- 趋势切换指标时带请求版本号，迟到的旧响应不会覆盖新选择。
- 休息日不渲染空处方表格，直接给「今天休息」的状态说明。
- 顶栏的「首页」用精确匹配高亮，避免在子页面误高亮。
- 旧地址 `/dashboard` 与 `/home-preview` 均重定向到 `/`，未匹配路由也回落到首页。

## 视觉规则

- 纸色 `#F4F5F0`、纸面 `#FFFFFF`、墨色 `#16201B`、规则线 `#D9DDD4`、朱红 `#C33A2D`。
- 直角、细线、无阴影；区块以 1px 规则线分隔，处方表格用双线表头。
- 印章轻微旋转，只在状态位置出现；周历的举重片大小编码训练量，颜色只在达标 / 未达标之间区分。
- 数字全部 tabular numerals，单位用小号字跟在数字之后而不是塞进数字里。

## 响应式

- 1440px：左侧处方主栏 + 右侧燃料与周历栏。
- 1024px：两栏收窄，趋势图高度下调。
- 768px：单栏堆叠，周历改为两行。
- 390 / 320px：处方表格只保留动作与组次，导航收进汉堡菜单，无横向溢出。

## 验证

- `npx vue-tsc -b`、`npm run build` 通过。
- `npm run test:browser:home`（5 项）覆盖：`/` 渲染新首页且导航首页项高亮、`/dashboard` 与 `/home-preview` 重定向到 `/`、未匹配路由回落到 `/`、从其他页面点顶栏可回到 `/`、未登录访问带 `redirect=/` 跳登录。
- 浏览器全量 98 项串行通过。
- 截图使用固定时钟 `2026-12-02 10:00 Asia/Shanghai` 与 mock 数据。

## 截图

- [桌面端全页](./desktop.png)
- [桌面端首屏](./desktop-fold.png)
- [移动端首屏](./mobile-fold.png)
- [移动端全页](./mobile.png)
- [移动端导航](./mobile-nav.png)
- [休息日状态](./rest-day.png)
- [局部加载失败状态](./partial-error.png)

## 相关文件

- [`src/views/home/index.vue`](../../src/views/home/index.vue)
- [`src/views/home/PrescriptionSheet.vue`](../../src/views/home/PrescriptionSheet.vue)
- [`src/views/home/FuelLedger.vue`](../../src/views/home/FuelLedger.vue)
- [`src/views/home/WeekStrip.vue`](../../src/views/home/WeekStrip.vue)
- [`src/views/home/TrendPanel.vue`](../../src/views/home/TrendPanel.vue)
- [`src/views/home/CoachNotes.vue`](../../src/views/home/CoachNotes.vue)
- [`src/components/HomeNav.vue`](../../src/components/HomeNav.vue)
- [`src/router/index.ts`](../../src/router/index.ts)
- [`src/styles/tokens.css`](../../src/styles/tokens.css)

## 后续

会员端页面已全部迁移完成，首页成为唯一入口。剩余工作是代码结构清理：

- 纸面按钮、印章、空状态、错误状态、骨架屏在各页各写了一遍，应抽成共享样式或组件。
- 各页重复的请求版本号守卫可以收敛成一个组合式函数。
- 首页可拆出「区块容器」，把降级与重试逻辑收进容器而不是每个区块各写一次。
- 顶栏已从 `views/home-preview/HomeNav.vue` 提到 `components/HomeNav.vue`，类名前缀改为 `sg-`；`src/legacy` 下的旧实现不再参与构建。
