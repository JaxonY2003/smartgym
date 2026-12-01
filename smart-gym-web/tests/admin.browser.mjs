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

const list = (items) => ({ items, page: 1, pageSize: 20, total: items.length, totalPages: items.length ? 1 : 0 })

async function setup(t, role = 'ADMIN') {
  const context = await browser.newContext({ viewport: { width: 1366, height: 900 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'admin-test-token')
    localStorage.setItem('sg_refresh_token', 'admin-test-refresh')
  })
  const calls = []
  const member = { id: 7, account: 'sample-member', displayName: '联调会员', roles: ['MEMBER'], status: 'ACTIVE', createdAt }
  const equipment = { id: 11, name: '验收哑铃', detail: 'FREE_WEIGHT', status: 'ACTIVE' }
  const equipmentItems = [equipment]
  const run = { runId: 'synthetic-run', userId: 7, intent: 'FITNESS_QA', status: 'FAILED', errorCode: 'MODEL_TIMEOUT', createdAt }
  const tool = { runId: run.runId, toolCallId: 'call-1', toolName: 'workoutHistory', status: 'SUCCEEDED', durationMs: 13, createdAt }
  const document = { id: 12, title: '训练热身摘要', documentType: 'TRAINING', sourceName: '合成来源', sourceUrl: null, version: 'v1', status: 'PUBLISHED', chunkCount: 1, embeddedChunkCount: 0 }
  await context.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== new URL(baseURL).origin) return route.abort()
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const method = request.method()
    const body = ['PATCH', 'POST'].includes(method) ? request.postDataJSON() : undefined
    calls.push({ method, path, query: url.searchParams, body })
    const send = (data) => route.fulfill({ json: { success: true, code: 'OK', message: 'success', data } })
    if (path === '/auth/me') return send({ id: 1, account: 'test-admin', displayName: '验收用户', roles: [role], createdAt })
    if (path === '/admin/users') return send(list([member]))
    if (path === '/admin/users/7/status') {
      member.status = body.status
      return send(member)
    }
    if (path === '/admin/users/7/roles') {
      member.roles = body.roles
      return send(member)
    }
    if (path === '/admin/catalog/EXERCISES') return send(list([{ id: 10, name: '验收深蹲', detail: 'BEGINNER', status: 'ACTIVE' }]))
    if (path === '/admin/catalog/EQUIPMENT') {
      if (method === 'POST') {
        const item = { id: 15, name: body.name, detail: body.category, status: 'ACTIVE' }
        equipmentItems.unshift(item)
        return send(item)
      }
      const keyword = url.searchParams.get('keyword') || ''
      return send(list(equipmentItems.filter((item) => item.name.includes(keyword))))
    }
    if (path === '/admin/catalog/EQUIPMENT/11/status') {
      equipment.status = body.status
      return send(equipment)
    }
    if (path === '/admin/agent/runs') return send(list([run]))
    if (path === '/admin/agent/runs/synthetic-run') return send({ run, promptVersion: { name: 'intent-classifier', version: 'v1' }, steps: [{ stepNo: 1, node: 'ANSWER', status: 'FAILED', startedAt: createdAt }], toolCalls: [tool] })
    if (path === '/admin/agent/tool-calls') return send(list([tool]))
    if (path === '/admin/knowledge/documents') return send(list([document]))
    if (path === '/admin/knowledge/search') return send(document.status === 'PUBLISHED' ? [{ source: { documentId: document.id, title: document.title, version: document.version }, excerpt: '用于验收的公开摘要' }] : [])
    if (path === '/admin/knowledge/documents/12/status') {
      document.status = body.status
      return send(document)
    }
    return route.fulfill({ status: 404, json: { success: false, code: 'NO_MOCK', message: '验收未配置此接口' } })
  })
  const page = await context.newPage()
  page.setDefaultTimeout(10000)
  return { page, calls }
}

async function submitReason(page, reason) {
  const prompt = page.locator('.el-message-box')
  await prompt.locator('textarea').fill(reason)
  await prompt.getByRole('button', { name: '确认提交' }).click()
}

test('浏览器：管理员筛选会员、禁用账号并更新角色', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/admin`)
  await page.getByRole('heading', { name: '用户管理' }).waitFor()
  await page.getByRole('textbox').fill('联调会员')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await page.getByText('sample-member', { exact: true }).waitFor()
  assert.equal(calls.filter(({ path }) => path === '/admin/users').at(-1)?.query.get('keyword'), '联调会员')
  await page.getByRole('button', { name: '禁用', exact: true }).click()
  await submitReason(page, '合成验收原因')
  await page.getByRole('cell').getByText('已禁用', { exact: true }).waitFor()
  assert.deepEqual(calls.find(({ path }) => path === '/admin/users/7/status')?.body, { status: 'DISABLED', reason: '合成验收原因' })
  await page.getByRole('button', { name: '编辑角色' }).click()
  const dialog = page.getByRole('dialog')
  await dialog.locator('label').filter({ hasText: 'TRAINER' }).click()
  await dialog.getByRole('button', { name: '保存角色' }).click()
  await page.getByText('MEMBER / TRAINER', { exact: true }).waitFor()
  assert.deepEqual(calls.find(({ path }) => path === '/admin/users/7/roles')?.body, { roles: ['MEMBER', 'TRAINER'] })
})

test('浏览器：维护目录状态并检查 Agent 运行详情和工具', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/admin`)
  await page.getByRole('menuitem', { name: '公共目录' }).click()
  await page.getByText('验收深蹲', { exact: true }).waitFor()
  await page.getByRole('tab', { name: '器械' }).click()
  await page.getByText('验收哑铃', { exact: true }).waitFor()
  await page.getByRole('button', { name: '设为维护中', exact: true }).click()
  await submitReason(page, '例行维修')
  await page.getByRole('cell').getByText('维护中', { exact: true }).waitFor()
  assert.deepEqual(calls.find(({ path }) => path === '/admin/catalog/EQUIPMENT/11/status')?.body, { status: 'MAINTENANCE', reason: '例行维修' })
  await page.getByRole('menuitem', { name: 'Agent 日志' }).click()
  await page.getByRole('button', { name: '查看详情' }).click()
  await page.getByRole('dialog').getByText('intent-classifier / v1', { exact: true }).waitFor()
  await page.getByRole('dialog').getByText('workoutHistory', { exact: true }).waitFor()
  await page.keyboard.press('Escape')
  await page.getByRole('dialog').waitFor({ state: 'hidden' })
  await page.getByRole('tab', { name: '工具调用' }).click()
  await page.getByText('workoutHistory', { exact: true }).filter({ visible: true }).waitFor()
  assert.ok(calls.some(({ path }) => path === '/admin/agent/tool-calls'))
})

test('浏览器：从公共目录新增器械并刷新列表', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/admin/catalog`)
  await page.getByRole('tab', { name: '器械' }).click()
  await page.getByText('验收哑铃', { exact: true }).waitFor()
  await page.getByRole('textbox', { name: '名称' }).fill('验收哑铃')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await page.getByRole('button', { name: '新增器械', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增器械' })
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await dialog.getByText('请输入名称。', { exact: true }).waitFor()
  assert.equal(calls.some(({ method, path }) => method === 'POST' && path === '/admin/catalog/EQUIPMENT'), false)
  await dialog.getByRole('textbox', { name: '名称' }).fill('验收沙袋')
  await dialog.getByText('选择类型', { exact: true }).click()
  await page.getByRole('option', { name: '小器械', exact: true }).click()
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await dialog.waitFor({ state: 'hidden' })
  await page.getByRole('cell', { name: '验收沙袋', exact: true }).waitFor()
  assert.deepEqual(calls.find(({ method, path }) => method === 'POST' && path === '/admin/catalog/EQUIPMENT')?.body,
    { name: '验收沙袋', category: 'ACCESSORY' })
  assert.equal(calls.filter(({ method, path }) => method === 'GET' && path === '/admin/catalog/EQUIPMENT').at(-1)?.query.has('keyword'), false)
})

test('浏览器：测试知识检索，归档后检索结果消失', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/admin/knowledge`)
  await page.getByRole('textbox', { name: '测试问题' }).fill('训练前怎么热身')
  const search = page.getByRole('button', { name: '测试检索', exact: true })
  await search.click()
  await page.getByText('用于验收的公开摘要', { exact: true }).waitFor()
  await page.getByRole('button', { name: '归档', exact: true }).click()
  await submitReason(page, '摘要需要复核')
  await page.getByRole('button', { name: '发布', exact: true }).waitFor()
  await search.click()
  await page.getByText('没有找到可引用的知识。').waitFor()
  assert.deepEqual(calls.find(({ path }) => path === '/admin/knowledge/documents/12/status')?.body, { status: 'ARCHIVED', reason: '摘要需要复核' })
})

test('浏览器：按批生成知识向量，失败后保留进度并可重试', async (t) => {
  const { page } = await setup(t)
  const draft = {
    id: 21, title: '待生成向量的训练指南', documentType: 'TRAINING', sourceName: '合成来源',
    sourceUrl: null, version: 'v1', status: 'DRAFT', chunkCount: 11, embeddedChunkCount: 0,
  }
  const archived = { ...draft, id: 22, title: '已归档训练指南', status: 'ARCHIVED', embeddedChunkCount: 2 }
  const empty = { ...draft, id: 23, title: '未索引的训练指南', status: 'PUBLISHED', chunkCount: 0 }
  const queries = []
  const submissions = []
  let releaseFirstBatch
  const firstBatch = new Promise((resolve) => { releaseFirstBatch = resolve })
  t.after(() => releaseFirstBatch())
  const send = (route, data) => route.fulfill({ json: { success: true, code: 'OK', message: 'success', data } })

  await page.route(/\/api\/v1\/admin\/knowledge\/documents(?:\?.*)?$/, async (route) => {
    const query = new URL(route.request().url()).searchParams
    queries.push(query)
    const currentPage = Number(query.get('page') || 1)
    const items = currentPage === 2 ? [draft, archived, empty] : [archived, empty]
    return send(route, { items, page: currentPage, pageSize: 20, total: 23, totalPages: 2 })
  })
  await page.route('**/api/v1/admin/knowledge/documents/21/embeddings', async (route) => {
    const request = route.request()
    submissions.push({ method: request.method(), body: request.postData() })
    if (submissions.length === 1) await firstBatch
    if (submissions.length === 2) {
      return route.fulfill({ status: 502, json: {
        success: false, code: 'KNOWLEDGE_EMBEDDING_FAILED', message: '向量生成失败，请检查模型配置后重试',
      } })
    }
    const written = Math.min(8, draft.chunkCount - draft.embeddedChunkCount)
    draft.embeddedChunkCount += written
    return send(route, { documentId: 21, embeddingModel: 'test:embedding:v1', selected: written, written })
  })

  await page.goto(`${baseURL}/admin/knowledge`)
  await page.getByPlaceholder('如 NUTRITION').fill('TRAINING')
  await page.getByRole('button', { name: '查询文档' }).click()
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  const draftRow = page.getByRole('row').filter({ hasText: draft.title })
  const archivedRow = page.getByRole('row').filter({ hasText: archived.title })
  const emptyRow = page.getByRole('row').filter({ hasText: empty.title })
  const generate = draftRow.getByRole('button', { name: '生成向量' })
  const retry = draftRow.getByRole('button', { name: '继续生成' })

  await draftRow.getByRole('cell', { name: '0 / 11', exact: true }).waitFor()
  await archivedRow.getByRole('cell', { name: '2 / 11', exact: true }).waitFor()
  assert.equal(await archivedRow.getByRole('button', { name: /生成/ }).count(), 0)
  await emptyRow.getByRole('cell', { name: '0 / 0', exact: true }).waitFor()
  assert.equal(await emptyRow.getByRole('button', { name: /生成/ }).count(), 0)

  const firstRequest = page.waitForRequest('**/api/v1/admin/knowledge/documents/21/embeddings')
  await generate.click()
  await firstRequest
  await generate.and(page.locator(':disabled')).waitFor()
  assert.ok(await draftRow.getByRole('button', { name: '发布' }).isDisabled())
  releaseFirstBatch()
  await draftRow.getByRole('cell', { name: '8 / 11', exact: true }).waitFor()
  assert.equal(submissions.length, 1)
  assert.equal(queries.at(-1).get('page'), '2')
  assert.equal(queries.at(-1).get('documentType'), 'TRAINING')

  await retry.click()
  await page.getByRole('alert').getByText('向量生成失败，请检查模型配置后重试').waitFor()
  await draftRow.getByRole('cell', { name: '8 / 11', exact: true }).waitFor()
  await retry.click()
  await draftRow.getByRole('cell', { name: '11 / 11', exact: true }).waitFor()
  assert.equal(await draftRow.getByRole('button', { name: /生成/ }).count(), 0)
  assert.equal(await page.getByText('向量生成失败，请检查模型配置后重试').count(), 0)
  assert.deepEqual(submissions, Array.from({ length: 3 }, () => ({ method: 'POST', body: null })))

  await page.reload()
  await page.locator('.el-pager').getByText('2', { exact: true }).click()
  await draftRow.getByRole('cell', { name: '11 / 11', exact: true }).waitFor()
})

test('浏览器：会员访问后台被送回会员首页', async (t) => {
  const { page, calls } = await setup(t, 'MEMBER')
  await page.goto(`${baseURL}/admin/agent-logs`)
  await page.waitForURL((url) => url.pathname === '/')
  assert.ok(!calls.some(({ path }) => path.startsWith('/admin/')))
})

test('浏览器：导入 Markdown 为草稿，失败保留正文，成功显示分块数量', async (t) => {
  const { page } = await setup(t)
  const markdown = '# 训练前准备\n\n## 训练热身\n正文一。\n\n## 训练前饮食\n正文二。'
  const source = { id: 6, sourceName: '验收来源', sourceUrl: 'https://example.com/training' }
  const documents = []
  const queries = []
  const submissions = []
  const send = (route, data, status = 200) => route.fulfill({ status, json: { success: true, code: 'OK', data } })
  await page.route('**/api/v1/admin/knowledge/sources', (route) => send(route, [source]))
  await page.route(/\/api\/v1\/admin\/knowledge\/documents(?:\?.*)?$/, async (route) => {
    const req = route.request()
    if (req.method() === 'GET') {
      queries.push(new URL(req.url()).searchParams)
      return send(route, list(documents))
    }
    const body = req.postDataJSON()
    submissions.push(body)
    if (submissions.length === 1) return route.fulfill({ status: 409, json: {
      success: false, code: 'KNOWLEDGE_DOCUMENT_DUPLICATE', message: '相同正文和版本的知识文档已存在',
    } })
    const document = { id: 31, title: body.title, documentType: body.documentType, version: body.version,
      sourceName: source.sourceName, status: 'DRAFT', chunkCount: 2, embeddedChunkCount: 0 }
    documents.push(document)
    return send(route, document, 201)
  })
  await page.goto(`${baseURL}/admin/knowledge`)
  await page.getByPlaceholder('如 NUTRITION').fill('NUTRITION')
  await page.getByRole('button', { name: '查询文档' }).click()
  await page.getByRole('button', { name: '新增文档' }).click()
  const dialog = page.getByRole('dialog', { name: '新增知识文档' })
  await dialog.getByRole('combobox', { name: '公开来源' }).click()
  await page.getByRole('option', { name: '验收来源 · #6', exact: true }).click()
  await dialog.locator('input[type=file]').setInputFiles({ name: '训练前准备.md', mimeType: 'text/markdown', buffer: Buffer.from(markdown) })
  await dialog.getByRole('textbox', { name: 'Markdown 正文' }).waitFor()
  const save = dialog.getByRole('button', { name: '保存草稿', exact: true })
  await save.click()
  await dialog.getByRole('alert').getByText('相同正文和版本的知识文档已存在').waitFor()
  assert.equal(await dialog.getByRole('textbox', { name: 'Markdown 正文' }).inputValue(), markdown)
  await dialog.getByRole('textbox', { name: '版本' }).fill('v2')
  await save.click()
  await dialog.waitFor({ state: 'hidden' })
  const row = page.getByRole('row').filter({ hasText: '训练前准备' })
  await row.getByRole('cell', { name: '草稿', exact: true }).waitFor()
  await row.getByRole('cell', { name: '0 / 2', exact: true }).waitFor()
  await row.getByRole('button', { name: '生成向量', exact: true }).waitFor()
  assert.deepEqual(submissions[1], { sourceId: 6, title: '训练前准备', documentType: 'TRAINING', version: 'v2', markdown })
  assert.equal(queries.at(-1).get('page'), '1')
  assert.equal(queries.at(-1).has('documentType'), false)
})


test('浏览器：在导入弹窗新增公开来源，保留正文并用新来源保存草稿', async (t) => {
  const { page } = await setup(t)
  const sources = []
  const documents = []
  const sourceRequests = []
  let documentRequest
  const send = (route, data, status = 200) => route.fulfill({ status, json: { success: true, code: 'OK', data } })
  await page.route('**/api/v1/admin/knowledge/sources', async (route) => {
    const request = route.request()
    if (request.method() === 'GET') return send(route, sources)
    const body = request.postDataJSON()
    sourceRequests.push(body)
    const source = { id: 9, ...body }
    sources.push(source)
    return send(route, source, 201)
  })
  await page.route(/\/api\/v1\/admin\/knowledge\/documents(?:\?.*)?$/, async (route) => {
    const request = route.request()
    if (request.method() === 'GET') return send(route, list(documents))
    documentRequest = request.postDataJSON()
    const document = { id: 21, title: documentRequest.title, documentType: documentRequest.documentType,
      version: documentRequest.version, sourceName: sources[0].sourceName, sourceUrl: sources[0].sourceUrl,
      status: 'DRAFT', chunkCount: 1, embeddedChunkCount: 0 }
    documents.push(document)
    return send(route, document, 201)
  })

  await page.goto(`${baseURL}/admin/knowledge`)
  await page.getByRole('button', { name: '新增文档', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增知识文档' })
  const title = '使用新来源的草稿'
  const markdown = '# 训练准备\n\n用于测试的正文。'
  await dialog.getByRole('textbox', { name: '标题' }).fill(title)
  await dialog.getByRole('textbox', { name: 'Markdown 正文' }).fill(markdown)
  await dialog.getByRole('button', { name: '新增来源', exact: true }).click()
  const editor = dialog.getByRole('group', { name: '新增公开来源' })
  const saveSource = editor.getByRole('button', { name: '保存来源', exact: true })
  const sourceName = '验收公开来源'
  const sourceUrl = 'https://example.com/guides/training'
  await editor.getByRole('textbox', { name: '来源名称' }).fill(sourceName)
  await editor.getByRole('textbox', { name: '来源链接' }).fill('/relative')
  await saveSource.click()
  await editor.getByText('请输入完整的 HTTP 或 HTTPS 链接。').waitFor()
  assert.deepEqual(sourceRequests, [])
  await editor.getByRole('textbox', { name: '来源链接' }).fill(sourceUrl)
  await saveSource.click()
  await editor.waitFor({ state: 'hidden' })
  const selectedLink = dialog.getByRole('link', { name: '查看选中来源' })
  await selectedLink.waitFor()
  assert.equal(await selectedLink.getAttribute('href'), sourceUrl)
  assert.equal(await dialog.getByRole('textbox', { name: 'Markdown 正文' }).inputValue(), markdown)
  await dialog.getByRole('button', { name: '保存草稿', exact: true }).click()
  await dialog.waitFor({ state: 'hidden' })
  const row = page.getByRole('row').filter({ hasText: title })
  await row.getByRole('cell', { name: sourceName, exact: true }).waitFor()
  await row.getByRole('cell', { name: '草稿', exact: true }).waitFor()
  assert.deepEqual(sourceRequests, [{ sourceName, sourceUrl }])
  assert.deepEqual(documentRequest, { sourceId: 9, title, documentType: 'TRAINING', version: 'v1', markdown })
})
