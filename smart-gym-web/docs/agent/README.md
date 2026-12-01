# AI 健康助理改版（`/agent`）

设计概念沿用首页的「教练的今日处方」：纸面、细规则线、深墨色正文、朱红状态印章。助理页不是一张聊天卡片，而是一个**固定的工作台**：左侧是会话索引，右侧是一张有抬头的咨询纸，消息在纸面中间滚动，输入区固定在纸面底部。

## 页面结构

- **顶栏**：复用 `components/HomeNav.vue`，保持与首页同一套导航和用户菜单。
- **会话索引**：新建咨询、进行中 / 已归档筛选、标题、日期、更多菜单、加载更多。桌面端固定 284px；≤900px 变为左侧抽屉，带遮罩、关闭按钮、Esc 关闭和焦点回收。
- **咨询纸**：抬头显示会话标题、在线 / 正在回答 / 已归档状态和一句上下文说明；消息区独立滚动；底部输入区固定，不随消息滚走。
- **消息**：用户消息是深墨色块，教练消息是纸面编辑排版；教练正文用 `MarkdownText.vue` 渲染 GFM Markdown。工具调用折叠成「执行过程」细线表，计划草稿仍保留原有的确认、拒绝、查询状态、过期、已保存、条件变化等全部业务状态。
- **反馈**：自定义评价弹层，1–5 星、补充说明、错误保留、已评价只读；支持 Esc 关闭和焦点管理。
- **空状态**：以「我是你的 AI 健康教练 / 今天，先从一个目标开始。」建立人物感，下面给三条可点击的真实问题。
- **移动端**：≤900px 全宽消息纸 + 会话抽屉；≤600px 收起状态说明和键盘提示；320px 宽度下标题截断、按钮和正文不横向溢出。

## 视觉规则

- 纸色 `#F4F5F0`、纸面 `#FFFFFF`、墨色 `#16201B`、规则线 `#D9DDD4`、朱红 `#C33A2D`。
- 数字 / 拉丁字使用本地打包的 Barlow Condensed，中文使用 PingFang SC / Noto Sans SC，数字启用 tabular numerals。
- 直角、细线、无卡片阴影；状态使用轻微倾斜的印章，不使用圆角 SaaS 卡片。
- 正文不靠 emoji 和箭头制造重点；少量数据差异保留 `→`，确认按钮使用明确动词。

## Markdown

`src/components/agent/MarkdownText.vue` 使用：

- `marked` 18：GFM、`breaks: true`；
- `dompurify` 3：白名单清洗，禁止 `style/form/input/button/textarea/select/option/img/iframe/object/embed`；
- 外链自动加 `target="_blank"` 和 `rel="noopener noreferrer"`。

AI 返回的 `**加粗**`、列表、表格、引用、代码块现在会正确显示，不再出现字面量。

## 路由与范围

`/agent` 已从旧 `MemberLayout` 子路由提升为顶层路由，避免旧侧栏和顶栏与新工作台叠加。`components/HomeNav.vue` 负责页面导航。旧布局与旧首页已归档到 `src/legacy`（见 [`src/legacy/README.md`](../../src/legacy/README.md)）。训练计划、训练记录、饮食页、动作库与档案页也已迁移到同一套纸面语言（见 [`docs/workout-plan`](../workout-plan/README.md)、[`docs/workout-session`](../workout-session/README.md)、[`docs/nutrition`](../nutrition/README.md)、[`docs/exercises`](../exercises/README.md) 和 [`docs/profile`](../profile/README.md)）；会员端页面迁移至此全部完成。

## 验证

- `npx vue-tsc -b` 通过
- `npm run build` 通过
- `npm test`：234 项通过
- 浏览器验收（本地 mock API + Playwright）：反馈 3、输入 3、工具调用 17、运行恢复 6、确认与草稿 19、计划修订 9、训练调整 8、知识来源 2、工具错误 6，均通过

截图使用固定时钟 `2026-12-02 10:00 Asia/Shanghai` 和 mock 数据；本地后端未启动，真实接口联调尚未进行。

## 截图

- [桌面端主状态](./desktop.png)
- [空状态](./empty.png)
- [桌面端草稿底部操作](./document-actions.png)
- [Markdown 渲染](./markdown.png)
- [反馈弹层](./feedback.png)
- [平板 1024px](./tablet.png)
- [移动端主状态](./mobile.png)
- [移动端草稿](./mobile-document.png)
- [移动端会话抽屉](./mobile-conversations.png)
- [移动端 320px](./mobile-320.png)

## 相关文件

- [`src/views/agent-chat/index.vue`](../../src/views/agent-chat/index.vue)
- [`src/components/agent/MarkdownText.vue`](../../src/components/agent/MarkdownText.vue)
- [`src/components/HomeNav.vue`](../../src/components/HomeNav.vue)
- [`src/styles/tokens.css`](../../src/styles/tokens.css)
- [`src/router/index.ts`](../../src/router/index.ts)

## 后续

页面内重复的加载状态与样式变量仍需收敛，最后做组件拆分与代码结构清理。
