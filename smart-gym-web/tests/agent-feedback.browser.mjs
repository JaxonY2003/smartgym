/** 本地 UI 验收：所有 API 均模拟，不连接真实后端或模型。 */
import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const outputDir = process.env.SMARTGYM_BROWSER_OUTPUT || '/tmp/smartgym-agent-feedback-browser'
let browser
before(async () => {
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
  await mkdir(outputDir, { recursive: true })
})
after(async () => { await browser?.close() })
const createdAt = '2026-11-26T12:00:00Z'
const envelope = (data, code = 'OK') => ({ success: code === 'OK', code, message: code, data, traceId: 'feedback-fixture' })
const pageData = (items) => ({ items, page: 1, pageSize: 50, total: items.length, totalPages: items.length ? 1 : 0 })
const savedFeedback = { messageId: 'assistant-1', rating: 2, tags: [], comment: '训练时间太长', createdAt }

async function setup(t, mode = 'normal') {
  const context = await browser.newContext({ viewport: { width: 1366, height: 900 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'mock-feedback-token')
    localStorage.setItem('sg_refresh_token', 'mock-feedback-refresh')
  })
  const state = { saved: null, posts: [], reads: 0, errors: [], unexpected: [] }
  await context.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== new URL(baseURL).origin) {
      state.unexpected.push(request.url())
      return route.abort()
    }
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const respond = (data, status = 200, code = 'OK') => route.fulfill({ status, json: envelope(data, code) })
    if (/^\/agent\/conversations\/[^/]+$/.test(path) && request.method() === 'GET') {
      return respond({ id: path.split('/').pop(), status: 'ACTIVE', workoutRevision: null, createdAt })
    }
    if (path === '/auth/me') return respond({ id: 7, account: 'mock', displayName: '评价验收用户', roles: ['MEMBER'], createdAt })
    if (path === '/agent/conversations' && request.method() === 'GET') return respond(pageData([
      { id: 'conv-1', title: '消息评价测试', status: 'ACTIVE', createdAt },
    ]))
    if (path === '/agent/conversations/conv-1/messages' && request.method() === 'GET') return respond(pageData([
      { id: 'user-1', conversationId: 'conv-1', runId: null, sequenceNo: 1, role: 'USER', content: '训练需要多长时间？', createdAt, feedback: null },
      { id: 'assistant-1', conversationId: 'conv-1', runId: null, sequenceNo: 2, role: 'ASSISTANT', content: '建议每次训练 45 分钟。', createdAt, feedback: state.saved },
    ]))
    if (path === '/agent/conversations/conv-1/feedback' && request.method() === 'POST') {
      const payload = request.postDataJSON()
      state.posts.push(payload)
      if (mode === 'retry' && state.posts.length === 1) return respond(null, 503, 'MODEL_UNAVAILABLE')
      if (mode === 'conflict') { state.saved = savedFeedback; return respond(null, 409, 'AGENT_FEEDBACK_ALREADY_SUBMITTED') }
      state.saved = { ...payload, tags: [], comment: payload.comment ?? null, createdAt }
      return respond(state.saved)
    }
    if (path === '/agent/conversations/conv-1/messages/assistant-1/feedback' && request.method() === 'GET') {
      state.reads++
      return respond(state.saved)
    }
    state.unexpected.push(`${request.method()} ${path}`)
    return route.abort()
  })
  const page = await context.newPage()
  page.on('pageerror', (error) => state.errors.push(error.message))
  t.after(() => {
    assert.deepEqual(state.unexpected, [], '不允许访问未模拟的接口或模型')
    assert.deepEqual(state.errors, [], '页面不应出现运行时错误')
  })
  await page.goto(`${baseURL}/agent`)
  await page.getByRole('button', { name: '消息评价测试', exact: true }).click()
  await page.getByText('建议每次训练 45 分钟。', { exact: true }).waitFor()
  await page.getByRole('button', { name: '👍 评价', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await dialog.waitFor()
  return { page, state, dialog }
}

test('浏览器：评价保存后刷新可恢复，点击查看为只读', async (t) => {
  const { page, state, dialog } = await setup(t)
  await dialog.locator('.el-rate__item').nth(3).click()
  await dialog.locator('textarea').fill('建议实用，时间可以缩短')
  await dialog.getByRole('button', { name: '提交', exact: true }).click()
  await page.getByRole('button', { name: '已评价 4★', exact: true }).waitFor()
  assert.equal(state.posts.length, 1)
  assert.equal(state.posts[0].rating, 4)
  await page.reload()
  await page.getByRole('button', { name: '消息评价测试', exact: true }).click()
  await page.getByRole('button', { name: '已评价 4★', exact: true }).click()
  const view = page.getByRole('dialog')
  await view.getByText('评价已保存，暂不支持修改。').waitFor()
  assert.equal(await view.locator('textarea').inputValue(), '建议实用，时间可以缩短')
  assert.equal(await view.locator('textarea').getAttribute('readonly'), '')
  assert.equal(await view.getByRole('button', { name: '提交', exact: true }).count(), 0)
  assert.equal(state.posts.length, 1)
  await page.screenshot({ path: `${outputDir}/saved-feedback.png`, fullPage: true, animations: 'disabled' })
})

test('浏览器：提交失败保留表单，可重试原内容', async (t) => {
  const { page, state, dialog } = await setup(t, 'retry')
  await dialog.locator('.el-rate__item').nth(2).click()
  await dialog.locator('textarea').fill('动作解释还可以更清楚')
  await dialog.getByRole('button', { name: '提交', exact: true }).click()
  await dialog.locator('.el-alert').waitFor()
  assert.equal(await dialog.locator('textarea').inputValue(), '动作解释还可以更清楚')
  const retried = page.waitForResponse((response) => response.url().endsWith('/agent/conversations/conv-1/feedback'))
  await dialog.getByRole('button', { name: '提交', exact: true }).click()
  await retried
  await page.screenshot({ path: `${outputDir}/retried-feedback.png`, fullPage: true, animations: 'disabled' })
  assert.equal(state.posts.length, 2)
  assert.equal(state.posts[1].rating, 3)
  await page.getByRole('button', { name: '已评价 3★', exact: true }).waitFor()
  assert.deepEqual(state.posts[0], state.posts[1])
})

test('浏览器：跨页面重复提交冲突后恢复原评价', async (t) => {
  const { page, state, dialog } = await setup(t, 'conflict')
  await dialog.getByRole('button', { name: '提交', exact: true }).click()
  await dialog.getByText('评价已保存，暂不支持修改。').waitFor()
  assert.equal(await dialog.locator('textarea').inputValue(), '训练时间太长')
  assert.equal(await dialog.getByRole('button', { name: '提交', exact: true }).count(), 0)
  await page.getByRole('button', { name: '已评价 2★', exact: true }).waitFor()
  assert.equal(state.posts.length, 1)
  assert.equal(state.reads, 1)
})
