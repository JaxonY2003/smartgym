import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const createdAt = '2026-11-24T00:00:00Z'
let browser
before(async () => {
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
})
after(async () => { await browser?.close() })

const paged = (items, total = items.length) => ({
  items, page: 1, pageSize: 20, total, totalPages: Math.ceil(total / 20),
})

const runs = [
  { runId: 'run-alpha', userId: 7, intent: 'FITNESS_QA', status: 'COMPLETED', draftType: null, confirmationStatus: 'NONE', modelName: 'test-model', inputTokens: 10, outputTokens: 20, durationMs: 900, errorCode: null, createdAt, completedAt: createdAt },
  { runId: 'run-beta', userId: 12, intent: 'WORKOUT_PLAN_GENERATION', status: 'FAILED', draftType: null, confirmationStatus: 'NONE', modelName: 'test-model', inputTokens: 30, outputTokens: 0, durationMs: 30000, errorCode: 'MODEL_TIMEOUT', createdAt, completedAt: createdAt },
]
const tools = [
  { runId: 'run-alpha', toolCallId: 'call-1', toolName: 'workoutHistory', status: 'SUCCEEDED', durationMs: 12, createdAt },
  { runId: 'run-beta', toolCallId: 'call-2', toolName: 'equipmentCatalog', status: 'FAILED', durationMs: 900, createdAt },
]
const documents = [
  { id: 31, title: '验收训练指南', documentType: 'TRAINING', sourceName: '验收来源', sourceUrl: null, version: 'v1', status: 'PUBLISHED', publishedAt: createdAt, chunkCount: 4, embeddedChunkCount: 4 },
  { id: 32, title: '验收营养指南', documentType: 'NUTRITION', sourceName: '验收来源', sourceUrl: null, version: 'v1', status: 'ARCHIVED', publishedAt: null, chunkCount: 2, embeddedChunkCount: 2 },
]

async function setup(t) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'admin-test-token')
    localStorage.setItem('sg_refresh_token', 'admin-test-refresh')
  })
  const calls = []
  const state = { detailFailures: 0, detailRequests: 0 }

  await context.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== new URL(baseURL).origin) return route.abort()
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    calls.push({ method: request.method(), path, query: url.searchParams })
    const send = (data) => route.fulfill({ json: { success: true, code: 'OK', message: 'success', data } })

    if (path === '/auth/me') return send({ id: 1, account: 'root-admin', displayName: '值班管理员', roles: ['ADMIN'] })
    if (path === '/admin/agent/runs') {
      const userId = url.searchParams.get('userId')
      const status = url.searchParams.get('status')
      return send(paged(runs.filter((run) =>
        (!userId || String(run.userId) === userId) && (!status || run.status === status))))
    }
    if (path.startsWith('/admin/agent/runs/')) {
      state.detailRequests += 1
      if (state.detailRequests <= state.detailFailures) {
        return route.fulfill({ status: 503, json: { success: false, code: 'AGENT_LOG_UNAVAILABLE', message: '运行详情暂时不可用，请稍后重试' } })
      }
      const run = runs.find((item) => item.runId === path.split('/').at(-1))
      return send({
        run,
        promptVersion: { name: 'intent-classifier', version: 'v1' },
        steps: [{ stepNo: 1, node: 'INTENT_CLASSIFIER', status: 'SUCCEEDED', durationMs: 120, startedAt: createdAt }],
        toolCalls: tools.filter((item) => item.runId === run.runId),
      })
    }
    if (path === '/admin/agent/tool-calls') {
      const toolName = url.searchParams.get('toolName')
      const runId = url.searchParams.get('runId')
      return send(paged(tools.filter((tool) =>
        (!toolName || tool.toolName.includes(toolName)) && (!runId || tool.runId === runId))))
    }
    if (path === '/admin/knowledge/documents') {
      const documentType = url.searchParams.get('documentType')
      const status = url.searchParams.get('status')
      const page = Number(url.searchParams.get('page') || 1)
      const items = documents.filter((doc) =>
        (!documentType || doc.documentType === documentType) && (!status || doc.status === status))
      return send({ items: page === 1 ? items : [], page, pageSize: 20, total: 23, totalPages: 2 })
    }
    if (path === '/admin/knowledge/search') return send([])
    if (path === '/admin/knowledge/sources') return send([])
    return send(null)
  })

  return { context, calls, state }
}

test('浏览器：按用户与状态筛选 Agent 运行，空态可清除筛选', async (t) => {
  const { context, calls } = await setup(t)
  const page = await context.newPage()
  t.after(() => page.close())
  await page.goto(`${baseURL}/admin/agent-logs`)
  await page.getByText('run-alpha', { exact: true }).waitFor()

  await page.getByRole('textbox', { name: '用户 ID' }).fill('7')
  const byUser = page.waitForResponse((response) => response.url().includes('/admin/agent/runs?') && response.url().includes('userId=7'))
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await byUser
  await page.getByText('run-beta', { exact: true }).waitFor({ state: 'detached' })
  assert.equal(calls.filter(({ path }) => path === '/admin/agent/runs').at(-1).query.get('userId'), '7')

  await page.getByText('全部状态', { exact: true }).click()
  await page.getByRole('option', { name: '失败', exact: true }).click()
  const byStatus = page.waitForResponse((response) => response.url().includes('status=FAILED'))
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await byStatus
  await page.getByText('没有符合条件的运行记录。').waitFor()
  assert.equal(calls.filter(({ path }) => path === '/admin/agent/runs').at(-1).query.get('status'), 'FAILED')

  const clearedResponse = page.waitForResponse((response) => {
    const url = new URL(response.url())
    return url.pathname.endsWith('/admin/agent/runs') && !url.searchParams.has('userId') && !url.searchParams.has('status')
  })
  await page.getByRole('button', { name: '清除筛选' }).click()
  await clearedResponse
  await page.getByText('run-beta', { exact: true }).waitFor()
  const cleared = calls.filter(({ path }) => path === '/admin/agent/runs').at(-1).query
  assert.equal(cleared.has('userId'), false)
  assert.equal(cleared.has('status'), false)
})

test('浏览器：工具调用页签按工具名筛选', async (t) => {
  const { context, calls } = await setup(t)
  const page = await context.newPage()
  t.after(() => page.close())
  await page.goto(`${baseURL}/admin/agent-logs`)
  await page.getByText('run-alpha', { exact: true }).waitFor()

  await page.getByRole('tab', { name: '工具调用' }).click()
  await page.getByText('equipmentCatalog', { exact: true }).waitFor()
  await page.getByRole('textbox', { name: '工具名' }).fill('workoutHistory')
  const filtered = page.waitForResponse((response) => response.url().includes('toolName=workoutHistory'))
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await filtered
  await page.getByText('equipmentCatalog', { exact: true }).waitFor({ state: 'detached' })
  assert.equal(calls.filter(({ path }) => path === '/admin/agent/tool-calls').at(-1).query.get('toolName'), 'workoutHistory')
})

test('浏览器：运行详情加载失败后可重新加载', async (t) => {
  const { context, state } = await setup(t)
  const page = await context.newPage()
  t.after(() => page.close())
  state.detailFailures = 1
  await page.goto(`${baseURL}/admin/agent-logs`)
  await page.getByText('run-alpha', { exact: true }).waitFor()

  await page.getByRole('row').filter({ hasText: 'run-alpha' }).getByRole('button', { name: '查看详情' }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByRole('alert').getByText('运行详情暂时不可用，请稍后重试').waitFor()
  assert.equal(await dialog.getByText('intent-classifier / v1', { exact: true }).count(), 0)

  await dialog.getByRole('button', { name: '重新加载' }).click()
  await dialog.getByText('intent-classifier / v1', { exact: true }).waitFor()
  await dialog.getByText('INTENT_CLASSIFIER', { exact: true }).waitFor()
  assert.equal(state.detailRequests, 2)

  await page.keyboard.press('Escape')
  await dialog.waitFor({ state: 'hidden' })
})

test('浏览器：知识库按分类与状态筛选并翻页', async (t) => {
  const { context, calls } = await setup(t)
  const page = await context.newPage()
  t.after(() => page.close())
  await page.goto(`${baseURL}/admin/knowledge`)
  await page.getByText('验收训练指南', { exact: true }).waitFor()

  await page.getByPlaceholder('如 NUTRITION').fill('TRAINING')
  const byType = page.waitForResponse((response) => response.url().includes('documentType=TRAINING'))
  await page.getByRole('button', { name: '查询文档' }).click()
  await byType
  await page.getByText('验收营养指南', { exact: true }).waitFor({ state: 'detached' })
  assert.equal(calls.filter(({ path }) => path === '/admin/knowledge/documents').at(-1).query.get('documentType'), 'TRAINING')

  const byPage = page.waitForResponse((response) => {
    const url = new URL(response.url())
    return url.pathname.endsWith('/admin/knowledge/documents') && url.searchParams.get('page') === '2'
  })
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  await byPage
  await page.getByText('没有符合条件的知识文档。').waitFor()
  assert.equal(calls.filter(({ path }) => path === '/admin/knowledge/documents').at(-1).query.get('page'), '2')

  const clearedResponse = page.waitForResponse((response) => {
    const url = new URL(response.url())
    return url.pathname.endsWith('/admin/knowledge/documents') && url.searchParams.get('page') === '1'
  })
  await page.getByRole('button', { name: '清除筛选' }).click()
  await clearedResponse
  await page.getByText('验收训练指南', { exact: true }).waitFor()
  assert.equal(calls.filter(({ path }) => path === '/admin/knowledge/documents').at(-1).query.get('page'), '1')
})
