/** Production page + fully mocked API; no real backend or external models. */
import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const outputDir = process.env.SMARTGYM_BROWSER_OUTPUT || '/tmp/smartgym-agent-tool-calls-browser-20261121'
const createdAt = '2026-11-21T00:00:00Z'
const envelope = data => ({ success: true, code: 'OK', message: 'OK', data, traceId: 'local-tool-trace' })
const pageData = items => ({ items, page: 1, pageSize: 100, total: items.length, totalPages: items.length ? 1 : 0 })
const event = (name, data) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`
const call = (status, extras = {}) => ({ runId: 'run-tool', toolCallId: 'tool-one', tool: 'getRecentCompletedWorkouts', status,
  durationMs: status === 'running' ? null : 0,
  summary: status === 'running' ? '正在查询近期训练记录' : status === 'success' ? '已查询七天训练：共 2 条，返回 2 条' : '本次查询随任务结束而中断', ...extras })
const detail = (status, toolCalls) => ({ runId: 'run-tool', conversationId: 'conv-tool', status, intent: 'FITNESS_QA', steps: [],
  draft: null, draftType: null, confirmationStatus: 'NOT_REQUIRED', createdAt, toolCalls,
  errorCode: status === 'FAILED' ? 'AGENT_TOOL_EXECUTION_FAILED' : null })
const user = { id: 'msg-user', conversationId: 'conv-tool', runId: 'run-tool', role: 'USER', content: '最近七天完成几次训练？', createdAt }
const assistant = { id: 'msg-answer', conversationId: 'conv-tool', runId: 'run-tool', role: 'ASSISTANT', content: '近期完成了两次训练。', createdAt }
const done = () => event('done', { runId: 'run-tool', messageId: assistant.id, status: 'COMPLETED', usage: { inputTokens: 0, outputTokens: 0 } })
const token = (content = assistant.content) => event('token', { runId: 'run-tool', content })
let browser
before(async () => {
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
  await mkdir(outputDir, { recursive: true })
})
after(async () => { await browser?.close() })

async function fixture(t, options = {}) {
  const context = await browser.newContext({ viewport: options.mobile ? { width: 390, height: 844 } : { width: 1366, height: 900 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'mock-local-token')
    localStorage.setItem('sg_refresh_token', 'mock-local-refresh')
  })
  const state = { posts: 0, gets: 0, unexpected: [], errors: [], finished: !!options.history }
  await context.route('**/*', async route => {
    const req = route.request(), url = new URL(req.url())
    if (url.origin !== new URL(baseURL).origin) {
      state.unexpected.push(req.url())
      return route.abort()
    }
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const respond = data => route.fulfill({ json: envelope(data) })
    if (/^\/agent\/conversations\/[^/]+$/.test(path) && req.method() === 'GET') {
      return respond({ id: path.split('/').pop(), status: 'ACTIVE', workoutRevision: null, createdAt })
    }
    if (path === '/auth/me') return respond({ id: 7, account: 'mock', displayName: '调用记录验收', roles: ['MEMBER'], avatarUrl: null, createdAt })
    if (path === '/agent/conversations' && req.method() === 'GET') return respond(pageData([
      { id: 'conv-tool', title: '工具记录验收会话', status: 'ACTIVE', createdAt },
    ]))
    if (path === '/agent/conversations/conv-tool/messages') {
      if (req.method() === 'GET') return respond(pageData(options.history || state.posts > 0
        ? options.failedHistory || !state.finished ? [user] : [user, assistant] : []))
      if (req.method() === 'POST') {
        state.posts++
        return route.fulfill({ status: 200, contentType: 'text/event-stream', body: options.stream })
      }
    }
    if (path === '/agent/runs/run-tool' && req.method() === 'GET') {
      state.gets++
      return respond(options.getRun ? options.getRun(state) : options.run)
    }
    state.unexpected.push(`${req.method()} ${path}`)
    return route.abort()
  })
  const page = await context.newPage()
  page.on('pageerror', e => state.errors.push(e.message))
  await page.goto(`${baseURL}/agent`)
  if (options.mobile) await page.locator('.chat-index-toggle').click()
  await page.getByRole('button', { name: '工具记录验收会话', exact: true }).click()
  if (!options.history) {
    await page.locator('textarea').fill(options.question || user.content)
    await page.getByRole('button', { name: '发送', exact: true }).click()
  }
  return { page, state }
}
async function finish(page, state, name, expectedPosts = 1) {
  assert.equal(await page.locator('.bubble.assistant').count(), 1)
  assert.equal(await page.locator('.preview-card').count(), 0)
  assert.equal(state.posts, expectedPosts)
  assert.deepEqual(state.unexpected, [])
  assert.deepEqual(state.errors, [])
  await page.screenshot({ path: `${outputDir}/${name}.png`, fullPage: true })
}

test('浏览器：重复 SSE 与终态快照合并，首个工具事件绑定 Run，0ms 可见', async t => {
  const { page, state } = await fixture(t, { stream:
    event('tool_call', call('running')) + event('tool_call', call('running'))
    + event('tool_call', call('success')) + event('tool_call', call('success'))
    + event('tool_call', call('running'))
    + event('tool_call', call('success', { runId: 'foreign-run', toolCallId: 'foreign', summary: 'foreign-private-summary' }))
    + token() + done() })
  await page.locator('.bubble-body', { hasText: assistant.content }).waitFor()
  assert.equal(await page.locator('.tool-chip').count(), 1)
  assert.equal(await page.locator('.tool-dot.success').count(), 1)
  assert.equal(await page.locator('.tool-name').innerText(), '近期训练记录')
  assert.equal(await page.locator('.tool-ms').innerText(), '0ms')
  assert.ok(!(await page.locator('body').innerText()).includes('foreign-private-summary'))
  await finish(page, state, 'sse-deduplicated')
})

test('浏览器：同一 Run 两次调用独立展示，失败快照结束查询中状态', async t => {
  const { page, state } = await fixture(t, { stream:
    event('tool_call', call('success'))
    + event('tool_call', call('running', { toolCallId: 'tool-two' }))
    + event('tool_call', call('failed', { toolCallId: 'tool-two', durationMs: null }))
    + event('error', { runId: 'run-tool', code: 'AGENT_TOOL_EXECUTION_FAILED', message: 'private-diagnostic' }) })
  await page.locator('.bubble-body', { hasText: '读取个人数据失败，请稍后重试' }).waitFor()
  assert.equal(await page.locator('.tool-chip').count(), 2)
  assert.equal(await page.locator('.tool-dot.success').count(), 1)
  assert.equal(await page.locator('.tool-dot.failed').count(), 1)
  assert.equal(await page.locator('.tool-dot.running').count(), 0)
  assert.equal(await page.locator('.tool-ms').count(), 1)
  assert.ok(!(await page.locator('body').innerText()).includes('private-diagnostic'))
  await finish(page, state, 'sse-failure')
})

for (const failed of [false, true]) {
  test(`浏览器：刷新历史恢复 ${failed ? 'FAILED' : 'COMPLETED'} 问答的工具记录`, async t => {
    const { page, state } = await fixture(t, { history: true, failedHistory: failed,
      run: detail(failed ? 'FAILED' : 'COMPLETED', [call(failed ? 'failed' : 'success')]) })
    await page.locator(`.tool-dot.${failed ? 'failed' : 'success'}`).waitFor()
    const reads = state.gets
    await page.waitForTimeout(2200)
    assert.equal(state.gets, reads)
    assert.equal(await page.locator('.tool-chip').count(), 1)
    await finish(page, state, `history-${failed ? 'failed' : 'success'}`, 0)
  })
}

test('浏览器：RUNNING 的 GET 快照即时展示，完成后停止轮询且不重发', async t => {
  const { page, state } = await fixture(t, {
    stream: event('run_reused', { runId: 'run-tool', status: 'RUNNING' }),
    getRun: state => {
      if (state.gets === 1) return detail('RUNNING', [call('running')])
      state.finished = true
      return detail('COMPLETED', [call('success')])
    },
  })
  await page.locator('.tool-dot.running').waitFor()
  assert.equal(await page.locator('.tool-summary').innerText(), '正在查询近期训练记录')
  assert.equal(await page.locator('.tool-ms').count(), 0)
  await page.screenshot({ path: `${outputDir}/recovery-running.png`, fullPage: true })
  await page.locator('.tool-dot.success').waitFor({ timeout: 10_000 })
  await page.locator('.bubble-body', { hasText: assistant.content }).waitFor()
  assert.equal(state.gets, 2)
  await page.waitForTimeout(3200)
  assert.equal(state.gets, 2)
  assert.equal(await page.locator('.tool-chip').count(), 1)
  await finish(page, state, 'recovery-success')
})

test('浏览器：迟到 RUNNING 快照不能覆盖 SSE 成功状态', async t => {
  const { page, state } = await fixture(t, {
    stream: event('tool_call', call('success')) + event('run_reused', { runId: 'run-tool', status: 'RUNNING' }),
    getRun: state => {
      if (state.gets === 1) return detail('RUNNING', [call('running')])
      state.finished = true
      return detail('COMPLETED', [call('success')])
    },
  })
  await page.locator('.tool-dot.success').waitFor()
  assert.equal(await page.locator('.tool-dot.running').count(), 0)
  assert.equal(await page.locator('.tool-summary').innerText(), call('success').summary)
  await page.locator('.bubble-body', { hasText: assistant.content }).waitFor({ timeout: 10_000 })
  assert.equal(await page.locator('.tool-chip').count(), 1)
  await finish(page, state, 'stale-running')
})

test('浏览器：窄屏展示长摘要，按文本转义内容且没有水平溢出', async t => {
  const summary = '<img src=x onerror="window.toolInjected=true">已完成训练的安全摘要。'.repeat(8)
  const { page, state } = await fixture(t, { mobile: true, stream:
    event('tool_call', call('success', { summary })) + token() + done() })
  await page.locator('.tool-dot.success').waitFor()
  assert.equal(await page.locator('.tool-summary').innerText(), summary)
  assert.equal(await page.locator('.tool-summary img').count(), 0)
  assert.equal(await page.evaluate(() => window.toolInjected), undefined)
  const nameBox = await page.locator('.tool-name').boundingBox()
  const durationBox = await page.locator('.tool-ms').boundingBox()
  assert.ok(nameBox.height < 30, '工具名称必须横向可读')
  assert.ok(durationBox.height < 30, '0ms 必须完整显示在一行')
  const box = await page.locator('.tool-chip').boundingBox()
  assert.ok(box.x >= 0 && box.x + box.width <= 391, JSON.stringify(box))
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth))
  await finish(page, state, 'mobile-escaped')
})

const profileCall = (status = 'success', extras = {}) => call(status, {
  toolCallId: 'tool-profile', tool: 'getMyFitnessProfile',
  summary: status === 'running' ? '正在读取健康档案与训练目标'
    : status === 'failed' ? '读取健康档案失败，请稍后重试' : '已读取健康档案与训练目标',
  ...extras,
})

test('浏览器：档案工具中文名称、重复事件与零耗时展示', async t => {
  const { page, state } = await fixture(t, { question: '我档案中的训练目标是什么？', stream:
    event('tool_call', profileCall('running')) + event('tool_call', profileCall())
    + event('tool_call', profileCall()) + event('tool_call', profileCall('running'))
    + event('tool_call', profileCall('success', { runId: 'foreign', toolCallId: 'foreign-profile', summary: 'foreign-private-profile' }))
    + token('档案设置每周训练4天。') + done() })
  await page.locator('.tool-dot.success').waitFor()
  assert.equal(await page.locator('.tool-chip').count(), 1)
  assert.equal(await page.locator('.tool-name').innerText(), '健康档案与训练目标')
  assert.equal(await page.locator('.tool-summary').innerText(), '已读取健康档案与训练目标')
  assert.equal(await page.locator('.tool-ms').innerText(), '0ms')
  assert.ok(!(await page.locator('body').innerText()).includes('foreign-private-profile'))
  await finish(page, state, 'profile-sse')
})

for (const profileFirst of [true, false]) {
  test(`浏览器：双工具以${profileFirst ? '档案' : '训练'}开头时分别展示`, async t => {
    const calls = profileFirst ? [profileCall(), call('success')] : [call('success'), profileCall()]
    const { page, state } = await fixture(t, { question: '结合档案目标和最近七天训练分析频率', stream:
      calls.map(item => event('tool_call', item)).join('') + token('每周训练目标为4天，最近七天有2条训练记录。') + done() })
    await page.locator('.bubble-body', { hasText: '每周训练目标为4天' }).waitFor()
    assert.equal(await page.locator('.tool-chip').count(), 2)
    assert.equal(await page.locator('.tool-dot.success').count(), 2)
    assert.deepEqual(await page.locator('.tool-name').allInnerTexts(), profileFirst
      ? ['健康档案与训练目标', '近期训练记录'] : ['近期训练记录', '健康档案与训练目标'])
    await finish(page, state, `mixed-${profileFirst ? 'profile' : 'workout'}-first`)
  })
}

test('浏览器：档案失败与训练成功分别结束，错误正文隐藏原始诊断', async t => {
  const { page, state } = await fixture(t, { question: '结合目标与训练记录分析', stream:
    event('tool_call', call('success')) + event('tool_call', profileCall('running'))
    + event('tool_call', profileCall('failed', { durationMs: null }))
    + event('error', { runId: 'run-tool', code: 'AGENT_TOOL_EXECUTION_FAILED', message: 'private-profile-database-diagnostic' }) })
  await page.locator('.bubble-body', { hasText: '读取个人数据失败，请稍后重试' }).waitFor()
  assert.equal(await page.locator('.tool-dot.success').count(), 1)
  assert.equal(await page.locator('.tool-dot.failed').count(), 1)
  assert.equal(await page.locator('.tool-dot.running').count(), 0)
  assert.equal(await page.locator('.tool-ms').count(), 1)
  assert.equal(await page.locator('.tool-chip').filter({ hasText: '健康档案与训练目标' }).locator('.tool-summary').innerText(), '读取健康档案失败，请稍后重试')
  assert.ok(!(await page.locator('body').innerText()).includes('private-profile-database-diagnostic'))
  await finish(page, state, 'mixed-profile-failure')
})

for (const failed of [false, true]) {
  test(`浏览器：刷新恢复双工具 ${failed ? 'FAILED' : 'COMPLETED'} 记录`, async t => {
    const { page, state } = await fixture(t, { history: true, failedHistory: failed,
      run: detail(failed ? 'FAILED' : 'COMPLETED', [profileCall(failed ? 'failed' : 'success'), call('success')]) })
    await page.locator('.tool-chip').filter({ hasText: '健康档案与训练目标' }).waitFor()
    assert.equal(await page.locator('.tool-chip').count(), 2)
    assert.equal(await page.locator(`.tool-dot.${failed ? 'failed' : 'success'}`).count(), failed ? 1 : 2)
    const reads = state.gets
    await page.waitForTimeout(2200)
    assert.equal(state.gets, reads)
    await finish(page, state, `mixed-history-${failed ? 'failed' : 'success'}`, 0)
  })
}

test('浏览器：双工具查询分阶段恢复，完成后停止轮询且不重复POST', async t => {
  const { page, state } = await fixture(t, { stream: event('run_reused', { runId: 'run-tool', status: 'RUNNING' }),
    getRun: state => {
      if (state.gets === 1) return detail('RUNNING', [profileCall('running')])
      if (state.gets === 2) return detail('RUNNING', [profileCall(), call('running')])
      state.finished = true
      return detail('COMPLETED', [profileCall(), call('success')])
    } })
  await page.locator('.tool-chip').filter({ hasText: '健康档案与训练目标' }).locator('.tool-dot.running').waitFor()
  await page.locator('.tool-chip').filter({ hasText: '近期训练记录' }).locator('.tool-dot.running').waitFor({ timeout: 10_000 })
  assert.equal(await page.locator('.tool-chip').filter({ hasText: '健康档案与训练目标' }).locator('.tool-dot.success').count(), 1)
  await page.screenshot({ path: `${outputDir}/mixed-recovery-running.png`, fullPage: true })
  await page.locator('.bubble-body', { hasText: assistant.content }).waitFor({ timeout: 15_000 })
  assert.equal(await page.locator('.tool-dot.success').count(), 2)
  assert.equal(state.gets, 3)
  await page.waitForTimeout(3200)
  assert.equal(state.gets, 3)
  await finish(page, state, 'mixed-recovery-completed')
})

test('浏览器：窄屏双工具的长名称、耗时与摘要均可读', async t => {
  const { page, state } = await fixture(t, { mobile: true, stream:
    event('tool_call', profileCall('success', { summary: '已读取健康档案与训练目标。'.repeat(12) }))
    + event('tool_call', call('success')) + token() + done() })
  await page.locator('.bubble.assistant .bubble-body').waitFor()
  await page.screenshot({ path: `${outputDir}/mixed-mobile-layout.png`, fullPage: true })
  for (const name of await page.locator('.tool-name').all()) assert.ok((await name.boundingBox()).height < 30)
  for (const duration of await page.locator('.tool-ms').all()) assert.ok((await duration.boundingBox()).height < 30)
  for (const chip of await page.locator('.tool-chip').all()) {
    const box = await chip.boundingBox()
    assert.ok(box.x >= 0 && box.x + box.width <= 391, JSON.stringify(box))
  }
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth))
  await finish(page, state, 'mixed-mobile')
})

test('浏览器：普通知识回答不出现工具卡片', async t => {
  const { page, state } = await fixture(t, { question: '什么是渐进超负荷？', stream: token('逐步提高训练刺激。') + done() })
  await page.locator('.bubble-body', { hasText: '逐步提高训练刺激' }).waitFor()
  assert.equal(await page.locator('.tool-chip').count(), 0)
  await finish(page, state, 'plain-no-tool')
})

test('浏览器：未知工具名称仍按服务端名称回退展示', async t => {
  const { page, state } = await fixture(t, { stream:
    event('tool_call', call('success', { tool: 'futureReadOnlyTool' })) + token() + done() })
  await page.locator('.tool-name', { hasText: 'futureReadOnlyTool' }).waitFor()
  await finish(page, state, 'unknown-tool-fallback')
})
