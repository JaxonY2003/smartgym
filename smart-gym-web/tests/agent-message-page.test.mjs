import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { parse, compileScript } from 'vue/compiler-sfc'
import ts from 'typescript'
import * as vue from 'vue'
import { canConfirmAgentDraft, useAgentConfirmation } from '../src/composables/useAgentConfirmation.ts'
import { useAgentRunRecovery } from '../src/composables/useAgentRunRecovery.ts'
import { flushAsync, manualScheduler } from './helpers/recovery-scheduler.mjs'
import * as errorMessages from '../src/constants/errorMessages.ts'
import * as datetime from '../src/utils/datetime.ts'
import { workoutDraft } from './fixtures/workout-draft.mjs'

// 运行真实 SFC 的 setup 脚本与 Vue 生命周期；网络和 UI 外壳在本地注入。
// 不启动浏览器、不访问真实后端，模板布局由正常 vue-tsc/Vite 构建检查。
const { descriptor } = parse(await readFile(new URL('../src/views/agent-chat/index.vue', import.meta.url), 'utf8'))
const script = compileScript(descriptor, { id: 'agent-message-page-test' })
const pageCode = ts.transpileModule(script.content, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText
const streamSource = await readFile(new URL('../src/utils/agent-stream.ts', import.meta.url), 'utf8')
const streamCode = ts.transpileModule(streamSource.replaceAll('import.meta.env.VITE_API_BASE_URL', '"/api/v1"'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText
function evaluate(code, dependencies) {
  const module = { exports: {} }
  new Function('require', 'exports', 'module', code)((name) => {
    assert.ok(name in dependencies, `未声明的测试依赖：${name}`)
    return dependencies[name]
  }, module.exports, module)
  return module.exports
}
const streams = evaluate(streamCode, { './token': { tokenStorage: { getAccessToken: () => 'local-test-token' } } })
const renderer = vue.createRenderer({
  createElement: (type) => ({ type, children: [] }),
  createText: (text) => ({ text }), createComment: (text) => ({ text }),
  insert: (child, parent) => parent.children.push(child), remove() {},
  setText: (node, text) => { node.text = text }, setElementText() {}, patchProp() {},
  parentNode: () => null, nextSibling: () => null,
})
const event = (name, data) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`
const response = (...events) => new Response(events.join(''), { headers: { 'Content-Type': 'text/event-stream' } })
const deferred = () => { let resolve; const promise = new Promise((r) => { resolve = r }); return { promise, resolve } }
const run = (status = 'WAITING_CONFIRMATION', overrides = {}) => ({
  runId: 'run-original', conversationId: 'conv-test', status,
  intent: 'WORKOUT_PLAN', steps: [], draftType: 'WORKOUT_PLAN',
  draft: { workoutPlan: { name: '原训练计划', days: [] }, warnings: [], assumptions: [] },
  draftExpiresAt: '2099-11-18T10:00:00Z', confirmationStatus: status === 'WAITING_CONFIRMATION' ? 'PENDING' : 'NOT_REQUIRED',
  createdAt: '2026-11-18T00:00:00Z', errorCode: status === 'FAILED' ? 'MODEL_UNAVAILABLE' : null,
  ...overrides,
})
const userMessage = () => ({ id: 'user-original', role: 'USER', runId: 'run-original', conversationId: 'conv-test', content: '请求原计划' })
const assistantMessage = () => ({ id: 'assistant-original', role: 'ASSISTANT', runId: 'run-original', conversationId: 'conv-test', content: '原计划已生成' })
const flush = async () => { await flushAsync(); await vue.nextTick(); await flushAsync() }

class ApiError extends Error {
  constructor(code) { super(code); this.code = code }
}

async function fixture(t, options = {}) {
  const gets = [], posts = [], notices = [], reads = []
  const clock = manualScheduler()
  const route = vue.reactive({ query: options.query ?? {} })
  const replaces = []
  const auth = vue.reactive({ isLoggedIn: true, user: { id: 7 }, ...options.auth })
  const api = {
    getConversations: async () => ({ items: [] }),
    getConversation: async (id) => ({ id, status: 'ACTIVE', workoutRevision: null }),
    dismissWorkoutRevision: async () => {},
    createConversation: async () => ({ id: 'conv-test', title: '测试会话' }),
    getRunDetail: async (id) => { gets.push(id); return options.run ?? run() },
    getMessages: async (conversationId, query, requestOptions) => {
      reads.push({ conversationId, query, requestOptions })
      const items = options.history ?? [userMessage(), assistantMessage()]
      return { items, ...query, total: items.length, totalPages: 1 }
    },
    confirmRun: async () => assert.fail('不应自动确认计划'),
  }
  Object.assign(api, options.api)
  const page = evaluate(pageCode, {
    vue,
    'vue-router': {
      useRoute: () => route,
      useRouter: () => ({ replace: async ({ query }) => { replaces.push(query); route.query = query } }),
    },
    'element-plus': {
      ElMessage: Object.fromEntries(['warning', 'error', 'success', 'info'].map((key) => [key, (text) => notices.push(text)])),
      ElMessageBox: { confirm: options.confirmDelete ?? (() => Promise.resolve()) },
    },
    '@/utils/request': { ApiError },
    '@element-plus/icons-vue': { Promotion: {} },
    '@/components/HomeNav.vue': { default: {} },
    '@/components/agent/MarkdownText.vue': { default: {} },
    '@/components/WorkoutPlanDraftPreview.vue': { default: {} },
    '@/components/MealRecordDraftPreview.vue': { default: {} },
    '@/components/MealPlanDraftPreview.vue': { default: {} },
    '@/api/agent': api,
    '@/utils/agent-stream': streams,
    '@/constants/errorMessages': errorMessages,
    '@/stores/auth': { useAuthStore: () => auth },
    '@/composables/useAgentConfirmation': { canConfirmAgentDraft, useAgentConfirmation },
    '@/composables/useAgentRunRecovery': {
      useAgentRunRecovery: (deps) => useAgentRunRecovery({
        ...deps, scheduler: clock.scheduler, maxWaitMs: options.maxWaitMs ?? deps.maxWaitMs,
      }),
    },
    '@/utils/datetime': datetime,
  }).default
  page.render = () => null
  const app = renderer.createApp(page)
  app.mount({ children: [] })
  const state = app._instance.setupState
  t.after(() => { if (app._instance) app.unmount() })
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    posts.push({ url, body: init.body, signal: init.signal })
    return options.fetch ? options.fetch(posts.length, init) : response(event('run_reused', { runId: 'run-original', status: 'WAITING_CONFIRMATION' }))
  })
  await flush()
  return { state, app, gets, posts, notices, reads, auth, api, route, replaces, ...clock }
}

for (const status of ['WAITING_CONFIRMATION', 'COMPLETED', 'CONFIRMED', 'REJECTED']) {
  test(`页面 run_reused/${status} 使用 GET 和历史恢复，不再次创建消息`, async (t) => {
    const c = await fixture(t, { run: run(status) })
    await c.state.sendMessage('制定训练计划')
    await flush()
    assert.equal(c.posts.length, 1)
    assert.ok(c.gets.every((id) => id === 'run-original'))
    assert.ok(c.gets.length >= 1)
    assert.deepEqual(c.state.messages.map((m) => m.id), ['user-original', 'assistant-original'])
    assert.equal(c.state.messages[1].preview.runId, 'run-original')
    assert.equal(c.state.streaming, false)
  })
}

test('页面首次传输失败重试沿用同一请求，run_reused 后恢复原预览', async (t) => {
  const c = await fixture(t, { fetch: (count) => {
    if (count === 1) throw new TypeError('network')
    return response(event('run_reused', { runId: 'run-original', status: 'WAITING_CONFIRMATION' }))
  } })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.equal(c.posts.length, 2)
  assert.equal(c.posts[0].body, c.posts[1].body)
  const body = JSON.parse(c.posts[0].body)
  assert.match(body.clientMessageId, /^msg_client_[0-9a-f-]{36}$/)
  assert.equal(body.content, '制定训练计划')
  assert.equal(c.state.messages.filter((m) => m.preview).length, 1)
})

test('页面收到 runId 后断流只 GET，不重传 POST', async (t) => {
  const c = await fixture(t, { fetch: () => response(event('status', { runId: 'run-original', message: '处理中' })) })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.equal(c.posts.length, 1)
  assert.ok(c.gets.length >= 1)
  assert.equal(c.state.messages[1].text, '原计划已生成')
  assert.equal(c.notices.some((text) => text.includes('已转为后台生成')), false)
})

for (const status of ['RUNNING', 'FAILED']) {
  test(`页面复用 ${status} 恢复真实状态，不重跑模型`, async (t) => {
    const c = await fixture(t, { run: run(status) })
    await c.state.sendMessage('制定训练计划')
    await flush()
    assert.equal(c.posts.length, 1)
    assert.deepEqual(c.gets, ['run-original'])
    assert.match(status === 'RUNNING' ? c.state.messages[1].statusMessage : c.state.messages[1].text, status === 'RUNNING' ? /仍在处理/ : /智能服务暂时不可用/)
  })
  test(`刷新历史只有用户消息时，也能发现 ${status} 的 Run`, async (t) => {
    const c = await fixture(t, { run: run(status), history: [userMessage()] })
    await c.state.selectConversation('conv-test')
    await flush()
    assert.equal(c.posts.length, 0)
    assert.deepEqual(c.gets, status === 'RUNNING' ? ['run-original', 'run-original'] : ['run-original'])
    assert.equal(c.state.messages.length, 2)
    assert.equal(c.state.messages[1].runId, 'run-original')
    assert.match(status === 'RUNNING' ? c.state.messages[1].statusMessage : c.state.messages[1].text, status === 'RUNNING' ? /仍在处理/ : /智能服务暂时不可用/)
  })
}

test('创建会话尚未返回时快速发送两次，也只创建一个会话和一次消息', async (t) => {
  const pending = deferred()
  let creates = 0
  const c = await fixture(t, { api: { createConversation: () => { creates++; return pending.promise } } })
  const first = c.state.sendMessage('第一次')
  await c.state.sendMessage('第二次')
  await flush()
  assert.equal(creates, 1)
  pending.resolve({ id: 'conv-test', title: '测试会话' })
  await first
  assert.equal(c.posts.length, 1)
  assert.equal(JSON.parse(c.posts[0].body).content, '第一次')
})

test('会话创建失败释放发送状态，不发送消息', async (t) => {
  const c = await fixture(t, { api: { createConversation: async () => { throw new Error('unavailable') } } })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.equal(c.state.streaming, false)
  assert.equal(c.posts.length, 0)
})

test('HTTP 请求冲突显示约定文案，不自动重传或调用 GET', async (t) => {
  const c = await fixture(t, { fetch: () => new Response(JSON.stringify({ code: 'AGENT_MESSAGE_ID_REUSED', message: 'server-detail' }), { status: 409 }) })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.equal(c.posts.length, 1)
  assert.equal(c.gets.length, 0)
  assert.match(c.state.messages[1].text, /提交标识已用于其他内容/)
  assert.doesNotMatch(c.state.messages[1].text, /server-detail/)
})

test('恢复接口返回其他会话时拒绝应用，不展示其他人的计划', async (t) => {
  const c = await fixture(t, { run: run('WAITING_CONFIRMATION', { conversationId: 'other-conversation' }) })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.equal(c.posts.length, 1)
  assert.equal(c.state.messages[1].preview, undefined)
  assert.equal(c.state.messages[1].recoveryPhase, 'unavailable')
  assert.match(c.state.messages[1].recoveryNotice, /暂时无法查询原任务/)
})

test('新一次主动发送生成新的 clientMessageId', async (t) => {
  const c = await fixture(t)
  await c.state.sendMessage('第一次')
  await flush()
  await c.state.sendMessage('第二次')
  await flush()
  assert.equal(c.posts.length, 2)
  assert.notEqual(JSON.parse(c.posts[0].body).clientMessageId, JSON.parse(c.posts[1].body).clientMessageId)
})

test('会话创建期间卸载页面不再发消息', async (t) => {
  const pending = deferred()
  const c = await fixture(t, { api: { createConversation: () => pending.promise } })
  const sending = c.state.sendMessage('制定训练计划')
  c.app.unmount()
  pending.resolve({ id: 'conv-test', title: '测试会话' })
  await sending
  assert.equal(c.posts.length, 0)
})

for (const [code, expected] of [
  ['AGENT_EXECUTION_INTERRUPTED', '本次执行已中断，请重新发送消息'],
  ['AGENT_TASK_PAYLOAD_INVALID', '本次任务无法恢复，请重新发送消息'],
]) {
  test(`SSE ${code} 在聊天气泡和提示中显示明确文案`, async (t) => {
    const c = await fixture(t, { fetch: () => response(event('error', {
      runId: 'run-original', code, message: '后端诊断信息',
    })) })
    await c.state.sendMessage('制定训练计划')
    await flush()
    assert.equal(c.posts.length, 1)
    assert.equal(c.state.messages[1].text, `⚠️ ${expected}`)
    assert.ok(c.notices.includes(expected))
  })

  test(`run_reused 后 GET 恢复 ${code} 的失败文案`, async (t) => {
    const c = await fixture(t, { run: run('FAILED', { errorCode: code }) })
    await c.state.sendMessage('制定训练计划')
    await flush()
    assert.equal(c.posts.length, 1)
    assert.deepEqual(c.gets, ['run-original'])
    assert.ok(c.state.messages[1].text.includes(expected))
  })

  test(`历史仅有用户消息时恢复 ${code}，无需重新发送消息`, async (t) => {
    const c = await fixture(t, { run: run('FAILED', { errorCode: code }), history: [userMessage()] })
    await c.state.selectConversation('conv-test')
    await flush()
    assert.equal(c.posts.length, 0)
    assert.deepEqual(c.gets, ['run-original'])
    assert.equal(c.state.messages[1].text, `⚠️ ${expected}`)
  })
}

const pageData = (items, page = 1, totalPages = 1) => ({ items, page, pageSize: 100, total: items.length, totalPages })

test('run_reused/RUNNING 自动变成待确认草稿，保留一张预览且只 POST 一次', async (t) => {
  let ready = false
  const c = await fixture(t, { api: { getRunDetail: async () => run(ready ? 'WAITING_CONFIRMATION' : 'RUNNING') } })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.equal(c.state.messages[1].done, false)
  assert.match(c.state.messages[1].statusMessage, /自动查询/)
  c.state.startRunRecovery('conv-test', 'run-original')
  ready = true
  await c.advance(2_000)
  assert.equal(c.state.messages.length, 2)
  assert.equal(c.state.messages[1].text, '原计划已生成')
  assert.equal(c.state.messages[1].done, true)
  assert.equal(c.state.messages[1].statusMessage, undefined)
  assert.equal(c.state.messages.filter((message) => message.preview).length, 1)
  assert.equal(c.state.confirmationState(c.state.messages[1]).pending, true)
  assert.equal(c.posts.length, 1)
  assert.equal(c.pending(), 0)
})

test('部分 token 后 SSE 断流，自动用持久化完整正文替换，不追加重复文字', async (t) => {
  let ready = false
  const c = await fixture(t, {
    api: { getRunDetail: async () => run(ready ? 'COMPLETED' : 'RUNNING', { draft: null, draftType: null }) },
    fetch: () => response(
      event('status', { runId: 'run-original', message: '正在生成' }),
      event('token', { runId: 'run-original', content: '部分回答' }),
    ),
  })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.equal(c.state.messages[1].text, '部分回答')
  assert.equal(c.state.messages[1].done, false)
  ready = true
  await c.advance(2_000)
  assert.equal(c.state.messages[1].text, '原计划已生成')
  assert.equal(c.state.messages[1].preview, undefined)
  assert.equal(c.posts.length, 1)
})

test('历史加载的 RUNNING 自动完成，无需发送或刷新', async (t) => {
  let ready = false
  const c = await fixture(t, {
    api: {
      getRunDetail: async () => run(ready ? 'WAITING_CONFIRMATION' : 'RUNNING'),
      getMessages: async () => pageData(ready ? [userMessage(), assistantMessage()] : [userMessage()]),
    },
  })
  await c.state.selectConversation('conv-test')
  await flush()
  assert.equal(c.state.messages[1].done, false)
  ready = true
  await c.advance(2_000)
  assert.equal(c.state.messages[1].messageId, 'assistant-original')
  assert.equal(c.state.messages[1].preview.requiresConfirmation, true)
  assert.equal(c.posts.length, 0)
})

test('历史没有助手消息但 Run 恰好已完成时，补读正文而非留下空占位', async (t) => {
  let reads = 0
  const c = await fixture(t, {
    api: { getMessages: async () => pageData(++reads === 1 ? [userMessage()] : [userMessage(), assistantMessage()]) },
  })
  await c.state.selectConversation('conv-test')
  await flush()
  assert.equal(reads, 2)
  assert.equal(c.state.messages[1].text, '原计划已生成')
  assert.equal(c.pending(), 0)
})

test('首次历史 Run 查询失败时自动重试并恢复预览', async (t) => {
  let count = 0
  const c = await fixture(t, {
    api: { getRunDetail: async () => { if (++count === 1) throw new Error('offline'); return run() } },
  })
  await c.state.selectConversation('conv-test')
  await flush()
  assert.equal(c.state.messages[1].preview.runId, 'run-original')
  assert.equal(c.posts.length, 0)
  assert.equal(c.pending(), 0)
})

test('终态正文暂时查询失败时保持恢复，下一次成功后停止', async (t) => {
  let reads = 0
  const c = await fixture(t, {
    api: { getMessages: async () => { if (++reads === 1) throw new Error('offline'); return pageData([userMessage(), assistantMessage()]) } },
  })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.equal(c.state.messages[1].recoveryPhase, 'retrying')
  await c.advance(2_000)
  assert.equal(c.state.messages[1].text, '原计划已生成')
  assert.equal(c.state.messages.length, 2)
  assert.equal(c.pending(), 0)
})

test('结果不在第一页时分页定位 Run，传递同一个取消信号', async (t) => {
  const queries = []
  const c = await fixture(t, {
    api: { getMessages: async (conversationId, query, options) => {
      queries.push({ conversationId, query, options })
      return pageData(query.page === 1 ? [] : [userMessage(), assistantMessage()], query.page, 2)
    } },
  })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.deepEqual(queries.map(({ query }) => query.page), [1, 2])
  assert.ok(queries.every(({ query }) => query.pageSize === 100))
  assert.equal(queries[0].options.signal, queries[1].options.signal)
  assert.equal(c.state.messages[1].messageId, 'assistant-original')
})

test('超时只显示继续查询提示，手动恢复仍使用原 Run 且不增加 POST', async (t) => {
  let ready = false
  const c = await fixture(t, {
    maxWaitMs: 1_000,
    api: { getRunDetail: async () => run(ready ? 'WAITING_CONFIRMATION' : 'RUNNING') },
  })
  await c.state.sendMessage('制定训练计划')
  await c.advance(1_000)
  const message = c.state.messages[1]
  assert.equal(message.recoveryPhase, 'timeout')
  assert.equal(message.done, true)
  assert.match(message.recoveryNotice, /继续查询/)
  assert.equal(message.text, '')
  assert.equal(c.pending(), 0)
  ready = true
  c.state.retryRunRecovery(message)
  await flush()
  assert.equal(c.state.messages[1].text, '原计划已生成')
  assert.equal(c.state.messages[1].recoveryNotice, undefined)
  assert.equal(c.posts.length, 1)
})

test('恢复收到 404 后停止自动查询，不重发消息', async (t) => {
  const c = await fixture(t, {
    api: { getRunDetail: async () => { throw Object.assign(new Error('missing'), { status: 404 }) } },
  })
  await c.state.sendMessage('制定训练计划')
  await flush()
  assert.equal(c.state.messages[1].recoveryPhase, 'unavailable')
  assert.equal(c.posts.length, 1)
  assert.equal(c.pending(), 0)
})

test('旧 Run 完成时不替换新 Run 正在流式生成的消息', async (t) => {
  let ready = false, stream
  const encoder = new TextEncoder()
  const c = await fixture(t, {
    api: { getRunDetail: async () => run(ready ? 'WAITING_CONFIRMATION' : 'RUNNING') },
    fetch: (count) => count === 1
      ? response(event('run_reused', { runId: 'run-original', status: 'RUNNING' }))
      : new Response(new ReadableStream({ start(controller) {
        stream = controller
        controller.enqueue(encoder.encode(
          event('status', { runId: 'run-new', message: '生成新回答' })
          + event('token', { runId: 'run-new', content: '新回答的部分内容' }),
        ))
      } }), { headers: { 'Content-Type': 'text/event-stream' } }),
  })
  await c.state.sendMessage('旧问题')
  await flush()
  const sending = c.state.sendMessage('新问题')
  await flush()
  assert.equal(c.state.streaming, true)
  ready = true
  await c.advance(2_000)
  assert.equal(c.state.messages.length, 4)
  assert.equal(c.state.messages[1].text, '原计划已生成')
  assert.equal(c.state.messages[3].text, '新回答的部分内容')
  assert.equal(c.state.messages[3].done, false)
  assert.equal(c.state.streaming, true)
  stream.enqueue(encoder.encode(event('done', { runId: 'run-new', messageId: 'answer-new', status: 'COMPLETED' })))
  stream.close()
  await sending
  assert.equal(c.state.messages[3].messageId, 'answer-new')
  assert.equal(c.posts.length, 2)
})

test('切会话取消恢复，旧 GET 迟到不能插入新会话', async (t) => {
  const pending = deferred()
  let signal
  const c = await fixture(t, {
    api: {
      getRunDetail: async (id, options) => { signal = options.signal; return pending.promise },
      getMessages: async (conversationId) => pageData(conversationId === 'conv-other' ? [] : [userMessage(), assistantMessage()]),
    },
  })
  await c.state.sendMessage('制定训练计划')
  await flush()
  await c.state.selectConversation('conv-other')
  assert.equal(signal.aborted, true)
  pending.resolve(run())
  await flush()
  assert.equal(c.state.currentConversationId, 'conv-other')
  assert.equal(c.state.messages.length, 0)
  assert.equal(c.pending(), 0)
})

test('新建会话会终止原会话的自动恢复', async (t) => {
  const c = await fixture(t, { run: run('RUNNING') })
  await c.state.sendMessage('制定训练计划')
  await flush()
  c.api.createConversation = async () => ({ id: 'conv-new', title: '新会话' })
  await c.state.newConversation()
  assert.equal(c.state.currentConversationId, 'conv-new')
  assert.equal(c.state.messages.length, 0)
  assert.equal(c.pending(), 0)
  await c.advance(10_000)
  assert.equal(c.gets.length, 1)
})

for (const action of ['logout', 'owner-change', 'unmount']) {
  test(`${action} 后迟到的 Run 结果不能恢复进页面`, async (t) => {
    const pending = deferred()
    let signal
    const c = await fixture(t, { api: { getRunDetail: async (id, options) => { signal = options.signal; return pending.promise } } })
    await c.state.sendMessage('制定训练计划')
    await flush()
    if (action === 'logout') c.auth.isLoggedIn = false
    if (action === 'owner-change') c.auth.user = { id: 8 }
    if (action === 'unmount') c.app.unmount()
    assert.equal(signal.aborted, true)
    pending.resolve(run())
    await flush()
    assert.equal(c.state.messages.some((message) => message.preview), false)
    if (action !== 'unmount') assert.equal(c.state.messages.length, 0)
    assert.equal(c.pending(), 0)
  })
}

// 模拟保持连接的 SSE，以及 AbortSignal 取消后正文读取的中断。
function liveResponse(signal) {
  let controller
  const onAbort = () => controller.error(signal.reason)
  const body = new ReadableStream({
    start(value) {
      controller = value
      if (signal.aborted) onAbort()
      else signal.addEventListener('abort', onAbort, { once: true })
    },
    cancel() { signal.removeEventListener('abort', onAbort) },
  })
  return {
    response: new Response(body, { headers: { 'Content-Type': 'text/event-stream' } }),
    send: (name, payload) => controller.enqueue(new TextEncoder().encode(event(name, payload))),
  }
}

test('尚未取得 Run 编号时不能转后台，正常完成后也不能再次切换', async (t) => {
  let stream
  const c = await fixture(t, { fetch: (_, init) => {
    stream = liveResponse(init.signal)
    return stream.response
  } })
  const sending = c.state.sendMessage('正常提问')
  await flush()
  assert.equal(c.state.activeStreamRunId, null)
  c.state.switchToBackground()
  assert.equal(c.posts[0].signal.aborted, false)
  assert.equal(c.state.backgroundHandoffPending, false)
  assert.equal(c.gets.length, 0)
  stream.send('status', { runId: 'run-original', message: '生成中' })
  await flush()
  assert.equal(c.state.activeStreamRunId, 'run-original')
  stream.send('token', { runId: 'run-original', content: '正常回答' })
  stream.send('done', { runId: 'run-original', messageId: 'answer-original', status: 'COMPLETED' })
  await sending
  c.state.switchToBackground()
  assert.equal(c.state.activeStreamRunId, null)
  assert.equal(c.state.backgroundHandoffPending, false)
  assert.equal(c.posts[0].signal.aborted, false)
  assert.equal(c.gets.length, 0)
  assert.equal(c.notices.some((text) => text.includes('已转为后台生成')), false)
})

test('主动转后台只取消 SSE，一次查询原 Run，完成后恢复草稿和正文', async (t) => {
  let stream
  const currentRun = run('RUNNING')
  const c = await fixture(t, { run: currentRun, fetch: (_, init) => {
    stream = liveResponse(init.signal)
    return stream.response
  } })
  const sending = c.state.sendMessage('制定训练计划')
  await flush()
  stream.send('status', { runId: 'run-original', message: '生成中' })
  stream.send('token', { content: '尚未完成的正文' })
  await flush()
  assert.equal(c.gets.length, 0, '正常 SSE 期间不提前轮询')
  c.state.switchToBackground()
  c.state.switchToBackground()
  assert.equal(c.posts[0].signal.reason, 'agent:background-handoff')
  assert.equal(c.state.backgroundHandoffPending, true)
  await sending
  await flush()
  assert.equal(c.posts.length, 1)
  assert.deepEqual(c.gets, ['run-original'])
  assert.equal(c.notices.filter((text) => text.includes('已转为后台生成')).length, 1)
  assert.equal(c.state.streaming, false)
  assert.equal(c.state.backgroundHandoffPending, false)
  assert.equal(c.state.messages[1].done, false, '断开 SSE 不能把运行中任务标记完成')
  assert.match(c.state.messages[1].statusMessage, /仍在处理/)
  Object.assign(currentRun, run('WAITING_CONFIRMATION'))
  await c.advance(2_000)
  await flush()
  assert.equal(c.state.messages[1].done, true)
  assert.equal(c.state.messages[1].text, '原计划已生成')
  assert.equal(c.state.messages[1].preview.runId, 'run-original')
  assert.equal(c.posts.length, 1, '查询恢复不得重新提交消息')
  assert.equal(c.pending(), 0)
})

for (const action of ['logout', 'owner-change', 'unmount']) {
  test(`实时接收期间 ${action} 只清理旧连接，不提示转后台或查询原 Run`, async (t) => {
    let stream
    const c = await fixture(t, { fetch: (_, init) => {
      stream = liveResponse(init.signal)
      return stream.response
    } })
    const sending = c.state.sendMessage('制定训练计划')
    await flush()
    stream.send('status', { runId: 'run-original', message: '生成中' })
    await flush()
    if (action === 'logout') c.auth.isLoggedIn = false
    if (action === 'owner-change') c.auth.user = { id: 8 }
    if (action === 'unmount') c.app.unmount()
    await sending
    await flush()
    assert.equal(c.posts[0].signal.aborted, true)
    assert.notEqual(c.posts[0].signal.reason, 'agent:background-handoff')
    assert.equal(c.gets.length, 0)
    assert.equal(c.notices.some((text) => text.includes('已转为后台生成')), false)
    assert.equal(c.pending(), 0)
    if (action !== 'unmount') {
      assert.equal(c.state.messages.length, 0)
      assert.equal(c.state.activeStreamRunId, null)
      assert.equal(c.state.backgroundHandoffPending, false)
    }
  })
}

test('正常 SSE done 保持流式结果，不额外注册恢复查询', async (t) => {
  const c = await fixture(t, { fetch: () => response(
    event('status', { runId: 'run-new', message: '生成中' }),
    event('token', { runId: 'run-new', content: '正常回答' }),
    event('done', { runId: 'run-new', messageId: 'answer-new', status: 'COMPLETED' }),
  ) })
  await c.state.sendMessage('正常提问')
  await flush()
  assert.equal(c.state.messages[1].text, '正常回答')
  assert.equal(c.state.messages[1].messageId, 'answer-new')
  assert.equal(c.gets.length, 0)
  assert.equal(c.reads.length, 0)
  assert.equal(c.pending(), 0)
})


for (const mode of ['stream', 'history', 'recovery']) {
  test(`页面 ${mode} 保留完整训练草稿字段供确认前展示，不自动保存`, async (t) => {
    const fullRun = run('WAITING_CONFIRMATION', { draft: { workoutPlan: workoutDraft(), warnings: ['注意训练强度'], assumptions: ['按当前器械安排'] } })
    let ready = mode !== 'recovery'
    const c = await fixture(t, {
      run: fullRun,
      api: mode === 'recovery' ? {
        getRunDetail: async () => ready ? fullRun : run('RUNNING', { draft: null, draftType: null }),
        getMessages: async () => pageData(ready ? [userMessage(), assistantMessage()] : [userMessage()]),
      } : {},
      fetch: () => response(
        event('plan_preview', { runId: fullRun.runId, draftType: fullRun.draftType, requiresConfirmation: true, draft: fullRun.draft, expiresAt: fullRun.draftExpiresAt }),
        event('done', { runId: fullRun.runId, messageId: 'assistant-original', status: 'WAITING_CONFIRMATION', usage: { inputTokens: 0, outputTokens: 0 } }),
      ),
    })
    if (mode === 'stream') await c.state.sendMessage('制定训练计划')
    else await c.state.selectConversation('conv-test')
    await flush()
    if (mode === 'recovery') { ready = true; await c.advance(2_000) }
    const preview = c.state.messages.find((message) => message.preview)?.preview
    assert.ok(preview)
    assert.deepEqual(JSON.parse(JSON.stringify(preview.workoutPlan)), workoutDraft())
    assert.deepEqual([...preview.warnings], ['注意训练强度'])
    assert.deepEqual([...preview.assumptions], ['按当前器械安排'])
    assert.equal(preview.requiresConfirmation, true)
    assert.equal(c.posts.length, mode === 'stream' ? 1 : 0)
  })
}

const toolCall = (status = 'running', overrides = {}) => ({
  runId: 'run-original', toolCallId: 'tool-first', tool: 'getRecentCompletedWorkouts', status,
  durationMs: status === 'running' ? null : 0,
  summary: status === 'running' ? '正在查询近期训练记录' : '共 8 条，返回 5 条，结果已截断',
  ...overrides,
})
const qaRun = (status = 'COMPLETED', overrides = {}) => run(status, {
  intent: 'FITNESS_QA', draftType: null, draft: null, draftExpiresAt: null,
  confirmationStatus: 'NOT_REQUIRED', ...overrides,
})
const done = () => event('done', { runId: 'run-original', messageId: 'assistant-original', status: 'COMPLETED' })

test('工具 SSE 首事件绑定 Run，重复开始和结束快照只更新一张卡片，保留 0ms', async t => {
  const c = await fixture(t, { fetch: () => response(
    event('tool_call', toolCall()), event('tool_call', toolCall()),
    event('tool_call', toolCall('success')), event('tool_call', toolCall('success')),
    event('token', { runId: 'run-original', content: '查询完成' }), done(),
  ) })
  await c.state.sendMessage('最近训练几次')
  const assistant = c.state.messages[1]
  assert.equal(assistant.runId, 'run-original')
  assert.equal(c.state.messages[0].runId, 'run-original')
  assert.equal(assistant.toolCalls.length, 1)
  assert.equal(assistant.toolCalls[0].status, 'success')
  assert.equal(assistant.toolCalls[0].durationMs, 0)
  assert.equal(c.posts.length, 1)
  assert.equal(c.gets.length, 0)
})

for (const terminal of ['success', 'failed']) {
  test(`迟到的 SSE running 不覆盖 ${terminal} 终态和摘要`, async t => {
    const c = await fixture(t, { fetch: () => response(
      event('tool_call', toolCall(terminal, { summary: '终态摘要', durationMs: 12 })),
      event('tool_call', toolCall()), done(),
    ) })
    await c.state.sendMessage('最近训练几次')
    assert.equal(c.state.messages[1].toolCalls[0].status, terminal)
    assert.equal(c.state.messages[1].toolCalls[0].summary, '终态摘要')
    assert.equal(c.state.messages[1].toolCalls[0].durationMs, 12)
  })
}

test('两次实际调用显示两个 ID，终态快照和错误事件不会增加助手气泡', async t => {
  const c = await fixture(t, { fetch: () => response(
    event('tool_call', toolCall('success')),
    event('tool_call', toolCall('running', { toolCallId: 'tool-second' })),
    event('tool_call', toolCall('failed', { toolCallId: 'tool-second', summary: '本次查询随任务结束而中断', durationMs: null })),
    event('error', { runId: 'run-original', code: 'AGENT_TOOL_EXECUTION_FAILED', message: 'private-diagnostic' }),
  ) })
  await c.state.sendMessage('最近训练几次')
  const assistants = c.state.messages.filter(m => m.role === 'ASSISTANT')
  assert.equal(assistants.length, 1)
  assert.deepEqual(assistants[0].toolCalls.map(t => t.status), ['success', 'failed'])
  assert.equal(assistants[0].toolCalls[1].durationMs, null)
  assert.equal(assistants[0].preview, undefined)
  assert.doesNotMatch(assistants[0].text, /private-diagnostic/)
})

test('已绑定 Run 时拒绝其他 Run 的工具事件', async t => {
  const c = await fixture(t, { fetch: () => response(
    event('status', { runId: 'run-original', message: '处理中' }),
    event('tool_call', toolCall('success', { runId: 'other-run', summary: '他人的数据' })), done(),
  ) })
  await c.state.sendMessage('最近训练几次')
  assert.equal(c.state.messages[1].runId, 'run-original')
  assert.equal(c.state.messages[1].toolCalls.length, 0)
})

for (const status of ['COMPLETED', 'FAILED', 'RUNNING']) {
  test(`历史 ${status} QA 恢复工具记录，不依赖训练草稿`, async t => {
    const calls = [toolCall(status === 'RUNNING' ? 'running' : status === 'FAILED' ? 'failed' : 'success')]
    const c = await fixture(t, { run: qaRun(status, { toolCalls: calls }), history: status === 'COMPLETED'
      ? [userMessage(), assistantMessage()] : [userMessage()] })
    await c.state.selectConversation('conv-test')
    await flush()
    const message = c.state.messages.find(m => m.role === 'ASSISTANT')
    assert.equal(message.toolCalls.length, 1)
    assert.equal(message.toolCalls[0].status, calls[0].status)
    assert.equal(message.preview, undefined)
    assert.equal(c.posts.length, 0)
  })
}

test('RUNNING GET 快照逐轮更新工具卡片，完成后停止查询且只提交一次消息', async t => {
  let reads = 0
  const c = await fixture(t, { api: { getRunDetail: async () => {
    reads++
    return qaRun(reads < 3 ? 'RUNNING' : 'COMPLETED', {
      toolCalls: [toolCall(reads === 1 ? 'running' : 'success')],
    })
  } } })
  await c.state.sendMessage('最近训练几次')
  await flush()
  assert.equal(c.state.messages[1].toolCalls[0].status, 'running')
  await c.advance(2_000); await flush()
  assert.equal(c.state.messages[1].toolCalls[0].status, 'success')
  assert.equal(c.state.messages[1].done, false)
  await c.advance(3_000); await flush()
  assert.equal(c.state.messages[1].done, true)
  assert.equal(c.state.messages[1].toolCalls.length, 1)
  assert.equal(c.posts.length, 1)
  const finalReads = reads
  await c.advance(10_000)
  assert.equal(reads, finalReads)
})

test('迟到的 GET running 不覆盖已经收到的工具成功事件', async t => {
  const c = await fixture(t, {
    run: qaRun('RUNNING', { toolCalls: [toolCall()] }),
    fetch: () => response(event('tool_call', toolCall('success', { summary: '可靠终态' }))),
  })
  await c.state.sendMessage('最近训练几次')
  await flush()
  assert.equal(c.state.messages[1].toolCalls[0].status, 'success')
  assert.equal(c.state.messages[1].toolCalls[0].summary, '可靠终态')
})

test('GET 工具记录中混入其他 Run 时不展示该条记录', async t => {
  const c = await fixture(t, { run: qaRun('COMPLETED', { toolCalls: [
    toolCall('success'), toolCall('success', { runId: 'other-run', toolCallId: 'other-tool' }),
  ] }) })
  await c.state.sendMessage('最近训练几次')
  await flush()
  assert.equal(c.state.messages[1].toolCalls.length, 1)
})

test('旧版 GET 缺少 toolCalls 时仍可恢复正常回答', async t => {
  const c = await fixture(t, { run: qaRun() })
  await c.state.sendMessage('普通问题')
  await flush()
  assert.equal(c.state.messages[1].text, '原计划已生成')
  assert.deepEqual([...c.state.messages[1].toolCalls], [])
})

const profileCall = (status = 'success', overrides = {}) => toolCall(status, {
  toolCallId: 'tool-profile', tool: 'getMyFitnessProfile',
  summary: status === 'running' ? '正在读取健康档案与训练目标'
    : status === 'failed' ? '读取健康档案失败，请稍后重试' : '已读取健康档案与训练目标',
  ...overrides,
})

test('工具名称同时支持档案与近期训练记录', async t => {
  const c = await fixture(t)
  assert.equal(c.state.toolLabels.getMyFitnessProfile, '健康档案与训练目标')
  assert.equal(c.state.toolLabels.getRecentCompletedWorkouts, '近期训练记录')
})

for (const profileFirst of [true, false]) {
  test(`两类工具以${profileFirst ? '档案' : '训练'}开头调用，重复与迟到事件仍只保留两条`, async t => {
    const ordered = profileFirst ? [profileCall(), toolCall('success')] : [toolCall('success'), profileCall()]
    const c = await fixture(t, { fetch: () => response(
      ...ordered.flatMap(call => [event('tool_call', call), event('tool_call', call)]),
      event('tool_call', profileCall('running')),
      event('tool_call', profileCall('success', { runId: 'foreign-run', toolCallId: 'foreign-profile', summary: 'foreign-private-profile' })),
      event('token', { runId: 'run-original', content: '已结合目标和训练记录回答' }), done(),
    ) })
    await c.state.sendMessage('结合目标和最近七天训练分析频率')
    const message = c.state.messages[1]
    assert.deepEqual(message.toolCalls.map(call => call.tool), ordered.map(call => call.tool))
    assert.equal(new Set(message.toolCalls.map(call => call.toolCallId)).size, 2)
    assert.ok(message.toolCalls.every(call => call.status === 'success' && call.durationMs === 0))
    assert.equal(message.preview, undefined)
    assert.equal(c.posts.length, 1)
    assert.equal(c.gets.length, 0)
    assert.doesNotMatch(JSON.stringify(message), /foreign-private-profile/)
  })
}

for (const status of ['COMPLETED', 'FAILED', 'RUNNING']) {
  test(`两类工具从 ${status} 历史快照恢复，档案不会被当成计划预览`, async t => {
    const calls = [profileCall(status === 'RUNNING' ? 'running' : status === 'FAILED' ? 'failed' : 'success'), toolCall('success')]
    const c = await fixture(t, { run: qaRun(status, { toolCalls: calls }), history: status === 'COMPLETED'
      ? [userMessage(), assistantMessage()] : [userMessage()] })
    await c.state.selectConversation('conv-test'); await flush()
    const message = c.state.messages.find(item => item.role === 'ASSISTANT')
    assert.deepEqual(message.toolCalls.map(call => [call.tool, call.status]), calls.map(call => [call.tool, call.status]))
    assert.equal(message.preview, undefined)
    assert.equal(c.posts.length, 0)
  })
}

test('档案失败与训练成功独立展示，正文使用通用安全文案', async t => {
  const c = await fixture(t, { fetch: () => response(
    event('tool_call', toolCall('success')),
    event('tool_call', profileCall('running')),
    event('tool_call', profileCall('failed', { durationMs: null })),
    event('error', { runId: 'run-original', code: 'AGENT_TOOL_EXECUTION_FAILED', message: 'private-profile-database-diagnostic' }),
  ) })
  await c.state.sendMessage('分析目标与训练')
  const message = c.state.messages[1]
  assert.equal(message.text, '⚠️ 读取个人数据失败，请稍后重试')
  assert.deepEqual(message.toolCalls.map(call => call.status), ['success', 'failed'])
  assert.equal(message.toolCalls[1].summary, '读取健康档案失败，请稍后重试')
  assert.equal(message.toolCalls[1].durationMs, null)
  assert.equal(c.state.messages.filter(item => item.role === 'ASSISTANT').length, 1)
  assert.doesNotMatch(JSON.stringify(message), /private-profile-database-diagnostic/)
})

test('两类工具的运行中恢复共用轮询，结束后停止且不重复提交', async t => {
  let reads = 0
  const c = await fixture(t, { api: { getRunDetail: async () => {
    reads++
    return qaRun(reads < 3 ? 'RUNNING' : 'COMPLETED', {
      toolCalls: reads === 1 ? [profileCall('running')]
        : [profileCall(), toolCall(reads === 2 ? 'running' : 'success')],
    })
  } } })
  await c.state.sendMessage('分析目标与训练'); await flush()
  assert.deepEqual(c.state.messages[1].toolCalls.map(call => call.status), ['running'])
  await c.advance(2_000); await flush()
  assert.deepEqual(c.state.messages[1].toolCalls.map(call => call.status), ['success', 'running'])
  await c.advance(3_000); await flush()
  assert.deepEqual(c.state.messages[1].toolCalls.map(call => call.status), ['success', 'success'])
  assert.equal(c.state.messages[1].done, true)
  assert.equal(c.posts.length, 1)
  const finalReads = reads
  await c.advance(10_000)
  assert.equal(reads, finalReads)
})


test('会话归档可读且不能发送或确认，恢复后可继续，取消删除不发请求', async (t) => {
  let conversation = { id: 'conv-test', title: '测试会话', status: 'ACTIVE' }
  let allowDelete = false
  const deletes = []
  const c = await fixture(t, {
    confirmDelete: async () => { if (!allowDelete) throw 'cancel' },
    api: {
      getConversations: async ({ status }) => ({
        items: conversation?.status === status ? [conversation] : [], totalPages: 1,
      }),
      updateConversationStatus: async (_, status) => (conversation = { ...conversation, status }),
      deleteConversation: async (id) => { deletes.push(id); conversation = null },
    },
  })
  await c.state.selectConversation('conv-test')
  await c.state.manageConversation(conversation, 'archive')
  assert.equal(c.state.currentConversationId, null)
  assert.deepEqual(c.state.conversations, [])
  c.state.switchConversationList('ARCHIVED')
  await flush()
  assert.equal(c.state.conversations[0].status, 'ARCHIVED')
  await c.state.selectConversation('conv-test')
  assert.equal(c.state.messages[1].text, '原计划已生成')
  await c.state.sendMessage('这条不应发送')
  await c.state.handleConfirm(c.state.messages[1], true)
  assert.equal(c.posts.length, 0)

  await c.state.manageConversation(conversation, 'restore')
  assert.deepEqual(c.state.conversations, [])
  c.state.switchConversationList('ACTIVE')
  await flush()
  assert.equal(c.state.conversations[0].status, 'ACTIVE')
  await c.state.manageConversation(conversation, 'delete')
  assert.deepEqual(deletes, [])
  allowDelete = true
  await c.state.manageConversation(conversation, 'delete')
  assert.deepEqual(deletes, ['conv-test'])
  assert.deepEqual(c.state.conversations, [])
})

test('删除前发出的列表响应即使晚到也不会恢复已删除项', async (t) => {
  const oldList = deferred()
  const conversation = { id: 'conv-test', title: '测试会话', status: 'ACTIVE' }
  let loads = 0
  const c = await fixture(t, { api: {
    getConversations: async () => {
      loads++
      if (loads === 2) return oldList.promise
      return { items: loads === 1 ? [conversation] : [], totalPages: 1 }
    },
    deleteConversation: async () => {},
  } })
  const refresh = c.state.loadConversations()
  await c.state.manageConversation(conversation, 'delete')
  oldList.resolve({ items: [conversation], totalPages: 1 })
  await refresh
  assert.deepEqual(c.state.conversations, [])
})

const historyItem = (sequenceNo) => ({
  id: `history-${sequenceNo}`, conversationId: 'conv-test', sequenceNo,
  runId: `history-run-${Math.ceil(sequenceNo / 2)}`,
  role: sequenceNo % 2 ? 'USER' : 'ASSISTANT', content: `历史消息 ${sequenceNo}`,
})
const historyRange = (first, last) => Array.from({ length: last - first + 1 }, (_, index) => historyItem(first + index))
async function historyFixture(t, first, last, getEarlierMessages) {
  const requests = [], runReads = []
  const c = await fixture(t, { api: {
    getMessages: async (conversationId) => pageData(conversationId === 'conv-test' ? historyRange(first, last) : [], 1, 2),
    getEarlierMessages: async (conversationId, query, options) => {
      requests.push({ conversationId, query, options })
      return getEarlierMessages(requests.length, query)
    },
    getRunDetail: async (id) => {
      runReads.push(id)
      return run('COMPLETED', { runId: id, draftType: null, draft: null, draftExpiresAt: null })
    },
  } })
  await c.state.selectConversation('conv-test')
  await flush()
  return { ...c, requests, runReads }
}

test('历史游标跨页的一问一答只显示一次，已有 Run 不重复读取', async (t) => {
  const c = await historyFixture(t, 4, 6, async () => ({ items: historyRange(1, 3), hasMore: false, nextBeforeSequenceNo: null }))
  assert.equal(c.state.earliestHistorySequence, 4)
  await c.state.loadEarlierHistory()
  assert.deepEqual(c.state.messages.map((item) => item.id), historyRange(1, 6).map((item) => item.id))
  assert.equal(c.runReads.filter((id) => id === 'history-run-2').length, 1)
  assert.equal(c.state.hasEarlierHistory, false)
  assert.equal(c.posts.length, 0)
  await c.state.loadEarlierHistory()
  assert.equal(c.requests.length, 1)
})

test('新消息插入后历史游标仍沿用原边界，连续加载无重复无遗漏', async (t) => {
  const c = await historyFixture(t, 5, 8, async (count) => count === 1
    ? { items: historyRange(3, 4), hasMore: true, nextBeforeSequenceNo: 3 }
    : { items: historyRange(1, 2), hasMore: false, nextBeforeSequenceNo: null })
  c.state.messages.push(...historyRange(9, 10).map((item) => ({ ...item, text: item.content, done: true })))
  await c.state.loadEarlierHistory()
  await c.state.loadEarlierHistory()
  assert.deepEqual(c.requests.map((request) => request.query.beforeSequenceNo), [5, 3])
  assert.deepEqual(c.state.messages.map((item) => item.id), historyRange(1, 10).map((item) => item.id))
  assert.equal(c.posts.length, 0)
})

test('加载失败不丢失消息或推进游标，重试同一边界后可正常结束', async (t) => {
  const c = await historyFixture(t, 3, 4, async (count) => {
    if (count === 1) throw new Error('offline')
    return { items: historyRange(1, 2), hasMore: false, nextBeforeSequenceNo: null }
  })
  await c.state.loadEarlierHistory()
  assert.equal(c.state.earlierHistoryError, true)
  assert.equal(c.state.earliestHistorySequence, 3)
  assert.equal(c.state.messages.length, 2)
  await c.state.loadEarlierHistory()
  assert.equal(c.state.earlierHistoryError, false)
  assert.deepEqual(c.requests.map((request) => request.query.beforeSequenceNo), [3, 3])
  assert.equal(c.state.messages.length, 4)
})

test('重复点击只发一次游标请求', async (t) => {
  const pending = deferred()
  const c = await historyFixture(t, 3, 4, () => pending.promise)
  const loading = c.state.loadEarlierHistory()
  await c.state.loadEarlierHistory()
  assert.equal(c.requests.length, 1)
  pending.resolve({ items: historyRange(1, 2), hasMore: false, nextBeforeSequenceNo: null })
  await loading
  assert.equal(c.state.messages.length, 4)
})

for (const action of ['conversation', 'logout', 'owner-change', 'unmount']) {
  test(`加载旧消息期间 ${action} 取消请求，迟到响应不污染页面`, async (t) => {
    const pending = deferred()
    const c = await historyFixture(t, 3, 4, () => pending.promise)
    const loading = c.state.loadEarlierHistory()
    if (action === 'conversation') await c.state.selectConversation('conv-other')
    if (action === 'logout') c.auth.isLoggedIn = false
    if (action === 'owner-change') c.auth.user = { id: 8 }
    if (action === 'unmount') c.app.unmount()
    assert.equal(c.requests[0].options.signal.aborted, true)
    pending.resolve({ items: historyRange(1, 2), hasMore: false, nextBeforeSequenceNo: null })
    await loading
    if (action !== 'unmount') assert.equal(c.state.messages.length, 0)
    assert.equal(c.state.messages.some((item) => item.id === 'history-1'), false)
  })
}

for (const badPage of [
  pageData(historyRange(1, 2)),
  { items: historyRange(3, 4), hasMore: true, nextBeforeSequenceNo: 3 },
  { items: historyRange(1, 2), hasMore: true, nextBeforeSequenceNo: 2 },
  { items: [], hasMore: true, nextBeforeSequenceNo: 1 },
]) {
  test('拒绝旧后端页码响应或无效游标，保留原内容和边界', async (t) => {
    const c = await historyFixture(t, 3, 4, async () => badPage)
    await c.state.loadEarlierHistory()
    assert.equal(c.state.earlierHistoryError, true)
    assert.equal(c.state.earliestHistorySequence, 3)
    assert.equal(c.state.messages.length, 2)
  })
}

test('归档会话也可向前加载，只读取消息和任务状态', async (t) => {
  const c = await historyFixture(t, 3, 4, async () => ({ items: historyRange(1, 2), hasMore: false, nextBeforeSequenceNo: null }))
  c.state.conversationStatus = 'ARCHIVED'
  await c.state.loadEarlierHistory()
  assert.equal(c.state.messages.length, 4)
  assert.equal(c.posts.length, 0)
})

test('补入旧消息和异步高度变化保持阅读锚点，恢复更新不强制滚到底部', async (t) => {
  const c = await historyFixture(t, 3, 4, async () => ({ items: historyRange(1, 2), hasMore: false, nextBeforeSequenceNo: null }))
  let offset = 120
  const container = {
    scrollHeight: 800, clientHeight: 200, scrollTop: 100,
    getBoundingClientRect: () => ({ top: 0 }),
    querySelectorAll: () => [{ dataset: { messageId: 'history-3' }, getBoundingClientRect: () => ({ top: offset - container.scrollTop, bottom: offset - container.scrollTop + 60 }) }],
  }
  c.state.messagesEl = container
  c.state.onMessageScroll()
  const stop = vue.watch(() => c.state.messages.length, () => { offset += 200; container.scrollHeight += 200 }, { flush: 'post' })
  t.after(stop)
  await c.state.loadEarlierHistory()
  assert.equal(container.scrollTop, 300)
  c.state.scrollToEnd()
  await flush()
  assert.equal(container.scrollTop, 300)
  offset += 80
  c.state.restoreReadingAnchor()
  assert.equal(container.scrollTop, 380)
  container.scrollTop = container.scrollHeight - container.clientHeight
  c.state.onMessageScroll()
  assert.equal(c.state.readingHistory, false)
})

const savedFeedback = (overrides = {}) => ({
  messageId: 'assistant-original', rating: 4, tags: [], comment: '建议很实用',
  createdAt: '2026-11-26T12:00:00Z', ...overrides,
})
async function feedbackFixture(t, options = {}) {
  const submissions = []
  const c = await fixture(t, {
    ...options,
    api: { submitFeedback: async (conversationId, payload, requestOptions) => {
      submissions.push({ conversationId, payload, requestOptions })
      return savedFeedback({ rating: payload.rating, comment: payload.comment ?? null })
    }, ...options.api },
  })
  await c.state.selectConversation('conv-test')
  await flush()
  return { ...c, submissions, assistant: () => c.state.messages.find((m) => m.messageId === 'assistant-original') }
}

test('消息评价提交服务端返回值，刷新历史后恢复评分和说明，查看时不能重复提交', async (t) => {
  let saved = null
  const c = await feedbackFixture(t, { api: {
    getMessages: async () => ({ items: [userMessage(), { ...assistantMessage(), feedback: saved }], totalPages: 1 }),
    submitFeedback: async (id, payload) => { saved = savedFeedback({ rating: payload.rating, comment: payload.comment }); return saved },
  } })
  c.state.openFeedback(c.assistant())
  c.state.feedbackRating = 4
  c.state.feedbackComment = '  建议很实用  '
  await c.state.submitFeedback()
  assert.deepEqual(c.assistant().feedback, saved)
  assert.equal(c.state.feedbackVisible, false)
  await c.state.selectConversation('conv-test')
  c.state.openFeedback(c.assistant())
  assert.equal(c.state.feedbackRating, 4)
  assert.equal(c.state.feedbackComment, '建议很实用')
  await c.state.submitFeedback()
  assert.deepEqual(c.assistant().feedback, saved)
  assert.deepEqual(c.notices.filter((m) => m === '感谢你的反馈'), ['感谢你的反馈'])
})

test('消息评价拒绝空评分、小数和超长说明，保留表单供修正', async (t) => {
  const c = await feedbackFixture(t)
  c.state.openFeedback(c.assistant())
  for (const rating of [0, 6, 1.5]) {
    c.state.feedbackRating = rating
    await c.state.submitFeedback()
    assert.match(c.state.feedbackError, /1～5/)
  }
  c.state.feedbackRating = 5
  c.state.feedbackComment = '字'.repeat(201)
  await c.state.submitFeedback()
  assert.match(c.state.feedbackError, /200/)
  assert.equal(c.submissions.length, 0)
  assert.equal(c.state.feedbackVisible, true)
})

test('消息评价重复点击只提交一次，成功前不显示已评价', async (t) => {
  const pending = deferred()
  let count = 0
  const c = await feedbackFixture(t, { api: { submitFeedback: () => { count++; return pending.promise } } })
  c.state.openFeedback(c.assistant())
  const first = c.state.submitFeedback()
  await c.state.submitFeedback()
  assert.equal(count, 1)
  assert.equal(c.state.feedbackSaving, true)
  assert.equal(c.assistant().feedback, undefined)
  pending.resolve(savedFeedback())
  await first
  assert.equal(c.assistant().feedback.rating, 4)
  assert.equal(c.state.feedbackSaving, false)
})

test('消息评价失败保留评分与说明，重试发送相同内容并使用可取消请求', async (t) => {
  const calls = []
  const c = await feedbackFixture(t, { api: { submitFeedback: async (id, payload, options) => {
    calls.push({ id, payload, options })
    if (calls.length === 1) throw new TypeError('network')
    return savedFeedback()
  } } })
  c.state.openFeedback(c.assistant())
  c.state.feedbackRating = 4
  c.state.feedbackComment = '建议很实用'
  await c.state.submitFeedback()
  assert.equal(c.state.feedbackVisible, true)
  assert.match(c.state.feedbackError, /重试/)
  assert.equal(c.assistant().feedback, undefined)
  assert.equal(c.state.feedbackRating, 4)
  assert.equal(c.state.feedbackComment, '建议很实用')
  await c.state.submitFeedback()
  assert.deepEqual(calls[0].payload, calls[1].payload)
  assert.ok(calls[1].options.signal instanceof AbortSignal)
  assert.equal(c.state.feedbackError, '')
})

test('消息评价遇到其他页面已评价时，读取真实原评价并进入查看状态', async (t) => {
  const saved = savedFeedback({ rating: 2, comment: '时间过长' })
  const reads = []
  const c = await feedbackFixture(t, { api: {
    submitFeedback: async () => { throw new ApiError('AGENT_FEEDBACK_ALREADY_SUBMITTED') },
    getFeedback: async (...args) => { reads.push(args); return saved },
  } })
  c.state.openFeedback(c.assistant())
  await c.state.submitFeedback()
  assert.equal(reads[0][0], 'conv-test')
  assert.equal(reads[0][1], 'assistant-original')
  assert.deepEqual(c.assistant().feedback, saved)
  assert.equal(c.state.feedbackRating, 2)
  assert.equal(c.state.feedbackComment, '时间过长')
  assert.equal(c.state.feedbackVisible, true)
  assert.equal(c.state.feedbackSaving, false)
  await c.state.submitFeedback()
  assert.equal(reads.length, 1)
})

for (const action of ['切换会话', '退出登录', '切换账号', '卸载页面']) {
  test(`消息评价等待期间${action}会取消请求，迟到响应不污染页面`, async (t) => {
    const pending = deferred()
    let signal
    const c = await feedbackFixture(t, { api: { submitFeedback: (id, payload, options) => { signal = options.signal; return pending.promise } } })
    const original = c.assistant()
    c.state.openFeedback(original)
    const task = c.state.submitFeedback()
    if (action === '切换会话') await c.state.selectConversation('conv-other')
    else if (action === '退出登录') c.auth.isLoggedIn = false
    else if (action === '切换账号') c.auth.user = { id: 8 }
    else c.app.unmount()
    assert.equal(signal.aborted, true)
    pending.resolve(savedFeedback())
    await task
    assert.equal(original.feedback, undefined)
    assert.equal(c.state.feedbackVisible, false)
    assert.equal(c.state.feedbackSaving, false)
    assert.equal(c.notices.includes('感谢你的反馈'), false)
  })
}

test('归档会话可以查看已有评价，未评价消息不能新建评价', async (t) => {
  const c = await feedbackFixture(t, { history: [userMessage(), { ...assistantMessage(), feedback: savedFeedback() }] })
  c.state.conversationStatus = 'ARCHIVED'
  c.state.openFeedback(c.assistant())
  assert.equal(c.state.feedbackVisible, true)
  assert.equal(c.state.feedbackRating, 4)
  await c.state.submitFeedback()
  assert.equal(c.submissions.length, 0)
  c.state.resetFeedback()
  c.assistant().feedback = null
  c.state.openFeedback(c.assistant())
  assert.equal(c.state.feedbackVisible, false)
})

test('向前加载的旧消息恢复评价，已有评价不被后到的恢复快照清空', async (t) => {
  const saved = savedFeedback({ messageId: 'history-2' })
  const c = await historyFixture(t, 3, 4, async () => ({
    items: [{ ...historyItem(2), feedback: saved }], hasMore: false, nextBeforeSequenceNo: null,
  }))
  await c.state.loadEarlierHistory()
  const message = c.state.messages.find((item) => item.messageId === 'history-2')
  assert.deepEqual(message.feedback, saved)
  c.state.applyRecoveredResult(run('COMPLETED', { runId: 'history-run-1' }), { assistant: { ...historyItem(2), feedback: null } })
  assert.deepEqual(message.feedback, saved)
})

test('Run 恢复的持久化消息带回评价', async (t) => {
  const c = await feedbackFixture(t)
  c.state.applyRecoveredResult(run('COMPLETED'), { assistant: { ...assistantMessage(), feedback: savedFeedback() } })
  assert.equal(c.assistant().feedback.rating, 4)
})

const revisionConversation = `conv_${'c'.repeat(32)}`
const revisionQuery = () => ({ revisionPlanId: '101', revisionPlanVersion: '3' })
const revisionDraft = { basePlanId: 101, basePlanVersion: 3, baseDayId: 203, beforeDayOfWeek: 3, afterDayOfWeek: 5 }

test('计划修订入口创建独立会话，不自动发送；后续多轮保留同一计划引用', async (t) => {
  const c = await fixture(t, { query: revisionQuery(), api: {
    createConversation: async () => ({ id: revisionConversation, status: 'ACTIVE' }),
  } })
  assert.equal(c.posts.length, 0)
  assert.equal(c.route.query.revisionConversation, revisionConversation)
  assert.equal(c.route.query.revisionOwner, '7')
  await c.state.sendMessage('周三没空')
  await c.state.sendMessage('周五')
  assert.equal(c.posts.length, 2)
  for (const post of c.posts) {
    assert.deepEqual(JSON.parse(post.body).context.workoutRevision, { planId: 101, planVersion: 3 })
    assert.equal(JSON.parse(post.body).context.workoutAdjustment, undefined)
  }
})

test('刷新计划修订对话通过归属查询恢复，不重发、不创建新对话', async (t) => {
  let created = 0
  const c = await fixture(t, { query: { ...revisionQuery(), revisionConversation, revisionOwner: '7' }, api: {
    getConversation: async () => ({ id: revisionConversation, status: 'ACTIVE' }),
    createConversation: async () => { created++; return {} },
  } })
  assert.equal(created, 0)
  assert.equal(c.posts.length, 0)
  assert.equal(c.state.revisionContext.conversationId, revisionConversation)
  await c.state.sendMessage('周五')
  assert.deepEqual(JSON.parse(c.posts[0].body).context.workoutRevision, { planId: 101, planVersion: 3 })
})

for (const query of [
  { revisionPlanId: 'NaN', revisionPlanVersion: '3' },
  { revisionPlanId: '101', revisionPlanVersion: '0' },
  { ...revisionQuery(), revisionConversation, revisionOwner: '8' },
  { ...revisionQuery(), workoutSessionId: '1', workoutFeedbackId: '2' },
]) test(`非法或其他账号修订链接被清除：${JSON.stringify(query)}`, async (t) => {
  let created = 0
  const c = await fixture(t, { query, api: { createConversation: async () => { created++; return {} } } })
  assert.equal(created, 0)
  assert.equal(c.posts.length, 0)
  assert.equal(c.state.revisionContext, null)
  assert.equal(c.route.query.revisionPlanId, undefined)
  assert.ok(c.notices.some((text) => text.includes('链接无效')))
})

test('退出修订后普通提问不再携带计划引用', async (t) => {
  const c = await fixture(t, { query: revisionQuery() })
  await c.state.exitRevision()
  await c.state.sendMessage('训练前吃什么')
  assert.equal(JSON.parse(c.posts[0].body).context.workoutRevision, undefined)
  assert.equal(c.route.query.revisionPlanId, undefined)
})

test('切换会话后清除修订目标', async (t) => {
  const c = await fixture(t, { query: revisionQuery() })
  await c.state.selectConversation('conv-other')
  assert.equal(c.state.revisionContext, null)
  await c.state.sendMessage('周五')
  assert.equal(JSON.parse(c.posts[0].body).context.workoutRevision, undefined)
})

test('切换账号后清除修订目标和刷新参数', async (t) => {
  const c = await fixture(t, { query: revisionQuery() })
  c.auth.user = { id: 8 }
  await flush()
  assert.equal(c.state.revisionContext, null)
  assert.equal(c.route.query.revisionConversation, undefined)
})

test('历史和 Run 恢复保留训练日差异', async (t) => {
  const c = await fixture(t, { run: run('WAITING_CONFIRMATION', { draft: { workoutPlan: { name: '调整计划', days: [] }, revision: revisionDraft } }) })
  await c.state.selectConversation('conv-test')
  assert.deepEqual(c.state.messages[1].preview.revision, revisionDraft)
})

test('创建修订会话尚未返回时切换账号，迟到结果不能绑定到新账号', async (t) => {
  const pending = deferred()
  const c = await fixture(t, { query: revisionQuery(), api: { createConversation: () => pending.promise } })
  c.auth.user = { id: 8 }
  pending.resolve({ id: revisionConversation, status: 'ACTIVE' })
  await flush()
  assert.equal(c.state.revisionContext, null)
  assert.equal(c.state.currentConversationId, null)
})

test('首次加载用户信息不会清掉计划修订入口', async (t) => {
  const c = await fixture(t, { query: revisionQuery(), auth: {
    user: null, fetchCurrentUser: async function () { this.user = { id: 7 } },
  } })
  assert.equal(c.state.revisionContext.planId, 101)
  assert.equal(c.route.query.revisionPlanId, '101')
})


test('SSE done 缺少正文时自动读取已落库回复，不保留空白消息', async (t) => {
  const c = await fixture(t, { run: qaRun(), history: [userMessage(), { ...assistantMessage(), content: '你希望把这次训练移到星期几？' }],
    fetch: () => response(event('status', { runId: 'run-original', message: '保存回复' }), done()),
  })
  await c.state.sendMessage('周三没空')
  await flush()
  assert.equal(c.gets.length, 1)
  assert.equal(c.posts.length, 1)
  assert.equal(c.state.messages[1].text, '你希望把这次训练移到星期几？')
  assert.equal(c.state.messages[1].messageId, 'assistant-original')
  assert.equal(c.state.messages[1].done, true)
})

test('从普通历史列表打开会话恢复待补充修订，下一条回答携带原计划引用', async (t) => {
  const c = await fixture(t, { api: {
    getConversation: async (id) => ({ id, status: 'ACTIVE', workoutRevision: { planId: 101, planVersion: 3 } }),
  } })
  await c.state.selectConversation(revisionConversation)
  assert.equal(c.state.revisionContext.planId, 101)
  await c.state.sendMessage('周五')
  assert.deepEqual(JSON.parse(c.posts[0].body).context.workoutRevision, { planId: 101, planVersion: 3 })
})

test('退出修订必须先持久化，失败保留模式，成功后重新打开不再恢复', async (t) => {
  let dismissed = false, shouldFail = true
  const c = await fixture(t, { api: {
    getConversation: async (id) => ({ id, status: 'ACTIVE', workoutRevision: dismissed ? null : { planId: 101, planVersion: 3 } }),
    dismissWorkoutRevision: async (id) => {
      assert.equal(id, revisionConversation)
      if (shouldFail) throw new Error('temporary failure')
      dismissed = true
    },
  } })
  await c.state.selectConversation(revisionConversation)
  await c.state.exitRevision()
  assert.ok(c.state.revisionContext)
  assert.equal(dismissed, false)
  shouldFail = false
  await c.state.exitRevision()
  assert.equal(c.state.revisionContext, null)
  await c.state.selectConversation(revisionConversation)
  assert.equal(c.state.revisionContext, null)
})

test('会话恢复期间禁止发送，迟到的上一会话结果不能覆盖当前修订', async (t) => {
  const pending = deferred()
  const c = await fixture(t, { api: {
    getConversation: async (id) => id === 'conv-old' ? pending.promise
      : { id, status: 'ACTIVE', workoutRevision: { planId: 202, planVersion: 2 } },
  } })
  const old = c.state.selectConversation('conv-old')
  await flush()
  await c.state.sendMessage('周五')
  assert.equal(c.posts.length, 0)
  await c.state.selectConversation(revisionConversation)
  pending.resolve({ id: 'conv-old', status: 'ACTIVE', workoutRevision: { planId: 101, planVersion: 1 } })
  await old
  assert.equal(c.state.revisionContext.planId, 202)
  assert.equal(c.state.revisionContext.conversationId, revisionConversation)
})


test('计划修订 SSE 错误展示后端给出的具体条件', async (t) => {
  const detail = '原计划部分动作不符合当前条件：动作 1：可用器械数量不足：哑铃，需要 2，可用 1'
  const c = await fixture(t, { fetch: () => response(event('error', {
    runId: 'run-original', code: 'WORKOUT_REVISION_UNAVAILABLE', message: detail,
  })) })
  await c.state.sendMessage('周四')
  await flush()
  assert.equal(c.state.messages[1].text, `⚠️ ${detail}`)
  assert.ok(c.notices.includes(detail))
})

for (const historyOnly of [false, true]) {
  test(`计划修订失败在${historyOnly ? '重进历史会话' : 'GET 恢复'}后仍显示具体原因`, async (t) => {
    const detail = '暂时无法调整：请先配置可用器械及数量，或明确本次只做徒手训练。'
    const c = await fixture(t, { run: run('FAILED', {
      errorCode: 'WORKOUT_REVISION_UNAVAILABLE', errorMessage: detail,
    }), ...(historyOnly ? { history: [userMessage()] } : {}) })
    if (historyOnly) await c.state.selectConversation('conv-test')
    else await c.state.sendMessage('周四')
    await flush()
    assert.equal(c.state.messages[1].text, `⚠️ ${detail}`)
  })
}

test('输入法正在组词、确认候选词的 Enter 和 229 不触发发送', async (t) => {
  const c = await fixture(t)
  c.state.inputText = '牛奶300ml'
  const enter = (extra = {}) => ({ key: 'Enter', preventDefault() { assert.fail('输入法确认不得被阻止') }, ...extra })
  c.state.onInputCompositionStart()
  c.state.onInputKeydown(enter())
  c.state.onInputCompositionEnd()
  c.state.onInputKeydown(enter())
  c.state.onInputKeydown(enter({ isComposing: true }))
  c.state.onInputKeydown(enter({ keyCode: 229 }))
  await flush()
  assert.equal(c.posts.length, 0)
  assert.equal(c.state.inputText, '牛奶300ml')
})

test('普通 Enter 发送一次，Shift+Enter 留给文本框换行，长按不会重复发送', async (t) => {
  const c = await fixture(t)
  c.state.inputText = '记录早餐'
  let prevented = 0
  c.state.onInputKeydown({ key: 'Enter', shiftKey: true, preventDefault() { assert.fail('换行不应被阻止') } })
  assert.equal(c.posts.length, 0)
  c.state.onInputKeydown({ key: 'Enter', repeat: true, preventDefault() { prevented++ } })
  assert.equal(c.posts.length, 0)
  c.state.onInputKeydown({ key: 'Enter', preventDefault() { prevented++ } })
  await flush()
  assert.equal(c.posts.length, 1)
  assert.equal(prevented, 2)
})
