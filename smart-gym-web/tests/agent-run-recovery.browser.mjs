/** 所有 API 均模拟；不得把任务提交到真实后端或模型。 */
import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'
import { workoutDraft, exerciseNames } from './fixtures/workout-draft.mjs'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const outputDir = process.env.SMARTGYM_BROWSER_OUTPUT || '/tmp/smartgym-agent-run-recovery-browser'
let browser
before(async () => {
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
  await mkdir(outputDir, { recursive: true })
})
after(async () => { await browser?.close() })

const createdAt = '2026-11-20T00:00:00Z'
const envelope = (data) => ({ success: true, code: 'OK', message: 'OK', data, traceId: 'local-recovery-test' })
const pageData = (items) => ({ items, page: 1, pageSize: 100, total: items.length, totalPages: items.length ? 1 : 0 })
const event = (name, data) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`

async function setup(t, mode = 'reused') {
  const context = await browser.newContext({ viewport: { width: 1366, height: 900 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'mock-local-token')
    localStorage.setItem('sg_refresh_token', 'mock-local-refresh')
  })
  const state = { status: 'RUNNING', posts: 0, gets: 0, errors: [], unexpected: [] }
  const user = { id: 'user-1', conversationId: 'conv-1', runId: 'run-1', role: 'USER', content: '帮我制定训练计划', createdAt }
  const assistant = { id: 'assistant-1', conversationId: 'conv-1', runId: 'run-1', role: 'ASSISTANT', content: '服务端已保存的完整训练建议。', createdAt }
  await context.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== new URL(baseURL).origin) {
      state.unexpected.push(request.url())
      return route.abort()
    }
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const pathname = url.pathname.replace('/api/v1', '')
    const respond = (data) => route.fulfill({ json: envelope(data) })
    if (/^\/agent\/conversations\/[^/]+$/.test(pathname) && request.method() === 'GET') {
      return respond({ id: pathname.split('/').pop(), status: 'ACTIVE', workoutRevision: null, createdAt })
    }
    if (pathname === '/auth/me') return respond({ id: 7, account: 'mock', displayName: '恢复验收用户', roles: ['MEMBER'], avatarUrl: null, createdAt })
    if (pathname === '/agent/conversations' && request.method() === 'GET') return respond(pageData([
      { id: 'conv-1', title: '恢复测试会话', status: 'ACTIVE', createdAt },
      { id: 'conv-2', title: '另一个会话', status: 'ACTIVE', createdAt },
    ]))
    if (pathname === '/agent/conversations/conv-2/messages') return respond(pageData([]))
    if (pathname === '/agent/conversations/conv-1/messages') {
      if (request.method() === 'GET') {
        const exists = mode === 'history' || state.posts > 0
        return respond(pageData(exists ? state.status === 'RUNNING' ? [user] : [user, assistant] : []))
      }
      if (request.method() === 'POST') {
        state.posts++
        const body = mode === 'disconnect'
          ? event('status', { runId: 'run-1', node: 'PLAN', message: '正在生成' })
            + event('token', { runId: 'run-1', content: '断线前的部分内容' })
          : event('run_reused', { runId: 'run-1', status: 'RUNNING' })
        return route.fulfill({ status: 200, contentType: 'text/event-stream', body })
      }
    }
    if (pathname === '/agent/runs/run-1' && request.method() === 'GET') {
      state.gets++
      const hasDraft = state.status === 'WAITING_CONFIRMATION'
      return respond({
        runId: 'run-1', conversationId: 'conv-1', status: state.status, intent: 'WORKOUT_PLAN', steps: [],
        draftType: hasDraft ? 'WORKOUT_PLAN' : null,
        draft: hasDraft ? { workoutPlan: { ...workoutDraft(), name: '自动恢复训练计划' }, warnings: [], assumptions: [] } : null,
        confirmationStatus: hasDraft ? 'PENDING' : 'NOT_REQUIRED',
        draftExpiresAt: hasDraft ? '2099-11-20T00:00:00Z' : null,
        errorCode: state.status === 'FAILED' ? 'AGENT_EXECUTION_INTERRUPTED' : null, createdAt,
      })
    }
    const exercise = pathname.match(/^\/exercises\/(\d+)$/)
    if (exercise && request.method() === 'GET') {
      const id = Number(exercise[1])
      return respond({ id, name: exerciseNames[id] })
    }
    state.unexpected.push(`${request.method()} ${pathname}`)
    return route.abort()
  })
  const page = await context.newPage()
  page.on('pageerror', (error) => state.errors.push(error.message))
  t.after(() => {
    assert.deepEqual(state.unexpected, [], '不能访问未模拟的 API、真实后端或模型')
    assert.deepEqual(state.errors, [], '页面不能抛出 JavaScript 异常')
  })
  await page.goto(`${baseURL}/agent`)
  await page.getByRole('button', { name: '恢复测试会话', exact: true }).click()
  if (mode !== 'history') {
    await page.locator('textarea').fill('帮我制定训练计划')
    await page.getByRole('button', { name: '发送', exact: true }).click()
  }
  await page.locator('.status-line').filter({ hasText: '自动查询结果' }).waitFor()
  return { page, state }
}

test('浏览器：run_reused 后自动恢复待确认草稿，不刷新、不重复 POST', async (t) => {
  const { page, state } = await setup(t)
  await page.screenshot({ path: `${outputDir}/waiting.png`, fullPage: true })
  state.status = 'WAITING_CONFIRMATION'
  await page.locator('.preview-card').getByText('自动恢复训练计划').waitFor()
  await page.getByRole('region', { name: '训练计划草稿详情' }).getByText('哑铃划船', { exact: true }).waitFor()
  assert.equal(await page.locator('.preview-card').count(), 1)
  assert.equal(await page.locator('.bubble.assistant').count(), 1)
  assert.equal(await page.getByRole('button', { name: '确认保存', exact: true }).isEnabled(), true)
  assert.equal(state.posts, 1)
  await page.screenshot({ path: `${outputDir}/recovered-draft.png`, fullPage: true })
})

test('浏览器：SSE 断线后自动恢复完整正文，替换部分 token', async (t) => {
  const { page, state } = await setup(t, 'disconnect')
  await page.getByText('断线前的部分内容', { exact: true }).waitFor()
  state.status = 'COMPLETED'
  await page.getByText('服务端已保存的完整训练建议。', { exact: true }).waitFor()
  assert.equal(await page.getByText('断线前的部分内容', { exact: true }).count(), 0)
  assert.equal(await page.locator('.preview-card').count(), 0)
  assert.equal(state.posts, 1)
})

test('浏览器：历史发现 RUNNING 后自动显示草稿，全程没有消息 POST', async (t) => {
  const { page, state } = await setup(t, 'history')
  state.status = 'WAITING_CONFIRMATION'
  await page.locator('.preview-card').waitFor()
  assert.equal(state.posts, 0)
  assert.equal(await page.locator('.bubble.assistant').count(), 1)
})

test('浏览器：切换会话后停止旧 Run 轮询，不把结果带入新会话', async (t) => {
  const { page, state } = await setup(t)
  await page.getByRole('button', { name: '另一个会话', exact: true }).click()
  await page.getByText('我是你的 AI 健康教练', { exact: true }).waitFor()
  const count = state.gets
  state.status = 'WAITING_CONFIRMATION'
  await page.waitForTimeout(2_500)
  assert.equal(state.gets, count)
  assert.equal(await page.locator('.bubble.assistant').count(), 0)
  assert.equal(await page.locator('.preview-card').count(), 0)
})

test('浏览器：后台中断失败自动显示已有错误映射', async (t) => {
  const { page, state } = await setup(t)
  state.status = 'FAILED'
  await page.getByText('⚠️ 本次执行已中断，请重新发送消息', { exact: true }).waitFor()
  assert.equal(await page.locator('.status-line').count(), 0)
  assert.equal(state.posts, 1)
})

test('浏览器：等待超限后点击继续查询，恢复原 Run 且不重新提交消息', async (t) => {
  const { page, state } = await setup(t)
  await page.clock.install()
  await page.clock.fastForward(10 * 60_000 + 1_000)
  const button = page.getByRole('button', { name: '继续查询', exact: true })
  await button.waitFor()
  assert.equal(await page.locator('.status-line').count(), 0)
  await page.screenshot({ path: `${outputDir}/wait-limit.png`, fullPage: true })
  state.status = 'WAITING_CONFIRMATION'
  await button.click()
  await page.locator('.preview-card').waitFor()
  assert.equal(state.posts, 1)
  assert.equal(await page.locator('.recovery-notice').count(), 0)
})
