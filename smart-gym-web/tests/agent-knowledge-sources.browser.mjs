/** Built chat page with a mocked API and deterministic SSE. */
import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const createdAt = '2026-11-23T00:00:00Z'
const runId = 'run-knowledge'
const conversationId = 'conv-knowledge'
const question = { id: 'question', conversationId, runId, role: 'USER', content: '什么是渐进超负荷？', createdAt }
const answer = { id: 'answer', conversationId, runId, role: 'ASSISTANT', content: '逐步提高训练挑战。', createdAt }
const source = { documentId: 4, title: '力量训练的渐进超负荷', version: 'v1', sourceUrl: 'https://acsm.org/example/',
  publishedAt: '2026-03-01', relevance: 1.23 }
const event = (name, data) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`
let browser
before(async () => {
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
})
after(async () => { await browser?.close() })

async function openChat(t, sources) {
  const context = await browser.newContext()
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'mock-local-token')
    localStorage.setItem('sg_refresh_token', 'mock-local-refresh')
  })
  let posted = false
  const unexpected = []
  const pageData = items => ({ items, page: 1, pageSize: 50, total: items.length, totalPages: 1 })
  await context.route('**/*', async route => {
    const req = route.request()
    const url = new URL(req.url())
    if (url.origin !== new URL(baseURL).origin) {
      unexpected.push(req.url())
      return route.abort()
    }
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const respond = data => route.fulfill({ json: { success: true, code: 'OK', message: 'OK', data } })
    if (/^\/agent\/conversations\/[^/]+$/.test(path) && req.method() === 'GET') {
      return respond({ id: path.split('/').pop(), status: 'ACTIVE', workoutRevision: null, createdAt })
    }
    if (path === '/auth/me') return respond({ id: 7, account: 'mock', displayName: '引用验收', roles: ['MEMBER'], createdAt })
    if (path === '/agent/conversations') return respond(pageData([{ id: conversationId, title: '引用验收会话', status: 'ACTIVE', createdAt }]))
    if (path === `/agent/runs/${runId}`) return respond({ runId, conversationId, status: 'COMPLETED', intent: 'FITNESS_QA',
      steps: [], confirmationStatus: 'NOT_REQUIRED', createdAt, sources })
    if (path === `/agent/conversations/${conversationId}/messages`) {
      if (req.method() === 'GET') return respond(pageData(posted ? [question, answer] : []))
      posted = true
      let body = event('status', { runId, node: 'generate_answer', message: '正在生成回复' })
      body += event('token', { runId, content: answer.content })
      body += event('source', { runId: 'another-run', sources: [{ ...source, documentId: 9, title: '其他任务引用' }] })
      if (sources?.length) body += event('source', { runId, sources })
      body += event('done', { runId, messageId: answer.id, status: 'COMPLETED', usage: { inputTokens: 0, outputTokens: 0 } })
      return route.fulfill({ status: 200, contentType: 'text/event-stream', body })
    }
    unexpected.push(`${req.method()} ${path}`)
    return route.abort()
  })
  const page = await context.newPage()
  const selectConversation = () => page.getByRole('button', { name: '引用验收会话', exact: true }).click()
  await page.goto(`${baseURL}/agent`)
  await selectConversation()
  await page.locator('textarea').fill(question.content)
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await page.getByText(answer.content, { exact: true }).waitFor()
  return { page, selectConversation, unexpected }
}

test('引用在 SSE 到达后显示，刷新后从同一运行恢复，并过滤无效链接', async t => {
  const broken = { ...source, title: '旧条目', documentId: 5, sourceUrl: 'javascript:alert(1)', publishedAt: null }
  const { page, selectConversation, unexpected } = await openChat(t, [source, broken])
  const link = page.getByRole('link', { name: '力量训练的渐进超负荷（v1 · 2026-03-01）' })
  for (let i = 0; i < 2; i++) {
    await link.waitFor()
    assert.equal(await link.getAttribute('href'), source.sourceUrl)
    assert.equal(await link.getAttribute('rel'), 'noopener noreferrer')
    assert.equal(await page.getByRole('link', { name: /旧条目/ }).count(), 0)
    assert.equal(await page.getByText('旧条目（v1）', { exact: true }).count(), 1)
    assert.equal(await page.getByText(/其他任务引用/).count(), 0)
    if (i === 0) {
      await page.reload()
      await selectConversation()
    }
  }
  assert.deepEqual(unexpected, [])
})

test('无知识来源的旧响应和普通问答不显示来源栏', async t => {
  const { page, selectConversation, unexpected } = await openChat(t, undefined)
  await page.getByRole('button', { name: '👍 评价' }).waitFor()
  assert.equal(await page.locator('.sources').count(), 0)
  await page.reload()
  await selectConversation()
  await page.getByText(answer.content, { exact: true }).waitFor()
  assert.equal(await page.locator('.sources').count(), 0)
  assert.deepEqual(unexpected, [])
})
