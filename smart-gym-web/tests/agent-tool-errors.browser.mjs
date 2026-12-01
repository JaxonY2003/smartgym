/** Full API mocks: never submit to the real backend or external model. */
import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const outputDir = process.env.SMARTGYM_BROWSER_OUTPUT || '/tmp/smartgym-agent-tool-errors-browser'
const createdAt = '2026-11-21T00:00:00Z'
const cases = [
  ['AGENT_TOOL_LIMIT_EXCEEDED', '本轮数据查询次数已达上限，请简化问题后重试'],
  ['AGENT_TOOL_EXECUTION_FAILED', '读取个人数据失败，请稍后重试'],
]
const envelope = data => ({ success: true, code: 'OK', message: 'OK', data, traceId: 'local-tool-errors' })
const pageData = items => ({ items, page: 1, pageSize: 100, total: items.length, totalPages: items.length ? 1 : 0 })
const event = (name, data) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`
let browser
before(async () => {
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
  await mkdir(outputDir, { recursive: true })
})
after(async () => { await browser?.close() })

for (const [code, expected] of cases) {
  for (const mode of ['sse', 'recovery', 'history']) {
    test(`浏览器：${mode} 显示 ${code} 的安全文案`, async t => {
      const context = await browser.newContext({ viewport: { width: 1366, height: 900 } })
      t.after(() => context.close())
      await context.addInitScript(() => {
        localStorage.setItem('sg_access_token', 'mock-local-token')
        localStorage.setItem('sg_refresh_token', 'mock-local-refresh')
      })
      const state = { posts: 0, gets: 0, unexpected: [], errors: [] }
      const user = { id: 'msg-user', conversationId: 'conv-tool', runId: 'run-tool', role: 'USER', content: '最近七天完成几次训练？', createdAt }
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
        if (path === '/auth/me') return respond({ id: 7, account: 'mock', displayName: '工具错误验收', roles: ['MEMBER'], avatarUrl: null, createdAt })
        if (path === '/agent/conversations' && req.method() === 'GET') return respond(pageData([
          { id: 'conv-tool', title: '工具错误测试会话', status: 'ACTIVE', createdAt },
        ]))
        if (path === '/agent/conversations/conv-tool/messages') {
          if (req.method() === 'GET') return respond(pageData(mode === 'history' || state.posts > 0 ? [user] : []))
          if (req.method() === 'POST') {
            state.posts++
            const body = mode === 'sse'
              ? event('status', { runId: 'run-tool', node: 'GENERATE_ANSWER', message: '正在查询训练记录' })
                + event('error', { runId: 'run-tool', code, message: 'private-provider-diagnostic' })
              : event('run_reused', { runId: 'run-tool', status: 'RUNNING' })
            return route.fulfill({ status: 200, contentType: 'text/event-stream', body })
          }
        }
        if (path === '/agent/runs/run-tool' && req.method() === 'GET') {
          state.gets++
          const status = mode === 'recovery' && state.gets === 1 ? 'RUNNING' : 'FAILED'
          return respond({
            runId: 'run-tool', conversationId: 'conv-tool', status, intent: 'FITNESS_QA', steps: [],
            draft: null, draftType: null, confirmationStatus: 'NOT_REQUIRED',
            errorCode: status === 'FAILED' ? code : null,
            errorMessage: status === 'FAILED' ? 'private-provider-diagnostic' : null, createdAt,
          })
        }
        state.unexpected.push(`${req.method()} ${path}`)
        return route.abort()
      })
      const page = await context.newPage()
      page.on('pageerror', error => state.errors.push(error.message))
      await page.goto(`${baseURL}/agent`)
      await page.getByRole('button', { name: '工具错误测试会话', exact: true }).click()
      if (mode !== 'history') {
        await page.locator('textarea').fill('最近七天完成几次训练？')
        await page.getByRole('button', { name: '发送', exact: true }).click()
      }
      await page.locator('.bubble.assistant').filter({ hasText: expected }).waitFor({ timeout: 15_000 })
      assert.equal(await page.locator('.bubble.assistant').count(), 1)
      assert.equal(await page.locator('.status-line').count(), 0)
      assert.equal(await page.locator('.preview-card').count(), 0)
      assert.equal(state.posts, mode === 'history' ? 0 : 1, 'failed runs must not be resubmitted')
      if (mode === 'recovery') assert.ok(state.gets >= 2, 'must poll RUNNING then FAILED')
      if (mode === 'history') assert.ok(state.gets >= 1)
      const reads = state.gets
      await page.waitForTimeout(2_200)
      assert.equal(state.gets, reads, 'FAILED must terminate automatic polling')
      const content = await page.locator('body').innerText()
      assert.ok(!content.includes('private-provider-diagnostic'))
      assert.ok(!content.includes('请求失败，请稍后重试'))
      assert.deepEqual(state.unexpected, [])
      assert.deepEqual(state.errors, [])
      await page.screenshot({ path: `${outputDir}/${code}-${mode}.png`, fullPage: true })
    })
  }
}
