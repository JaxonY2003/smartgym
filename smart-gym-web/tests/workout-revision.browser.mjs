import { after, before, test } from 'node:test'
import assert from 'node:assert/strict'
import { exerciseNames, workoutDraft } from './fixtures/workout-draft.mjs'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const conversationId = `conv_${'d'.repeat(32)}`
const createdAt = '2026-11-27T09:00:00+08:00'
const expiresAt = '2099-01-01T00:00:00Z'
const pageData = (items) => ({ items, total: items.length, page: 1, pageSize: 50, totalPages: 1 })
let browser
before(async () => { browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' }) })
after(async () => { await browser?.close() })

async function setup(t, { stale = false, omitClarificationToken = false, revisionFailure = null, saveMode = 'CREATE_REVISION' } = {}) {
  const context = await browser.newContext({ viewport: { width: 1366, height: 1000 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'mock-local-token')
    localStorage.setItem('sg_refresh_token', 'mock-local-refresh')
  })
  const plan = workoutDraft()
  plan.days.forEach((day, index) => { day.dayOfWeek = [3, 6, 7][index] })
  const revised = structuredClone(plan)
  revised.days[0].dayOfWeek = 5
  const revision = { basePlanId: 101, basePlanVersion: 3, baseDayId: 203, beforeDayOfWeek: 3, afterDayOfWeek: 5, saveMode }
  const draft = { workoutPlan: revised, revision, warnings: [], assumptions: [] }
  const conversation = { id: conversationId, title: '训练日调整会话', status: 'ACTIVE', createdAt }
  const runs = new Map(), messages = [], errors = [], unexpected = []
  let dismissed = false
  const original = { ...plan, id: 101, version: 3, status: saveMode === 'UPDATE_DRAFT' ? 'DRAFT' : 'ACTIVE',
    canReviseInPlace: saveMode === 'UPDATE_DRAFT', source: 'AGENT', createdAt }
  const plans = new Map([[101, original]])
  const calls = { creates: 0, messages: [], decisions: [], activated: [], exits: [] }
  await context.route('**/*', async (route) => {
    const request = route.request(), url = new URL(request.url()), method = request.method()
    if (url.origin !== new URL(baseURL).origin) { unexpected.push(url.href); return route.abort() }
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const respond = (data, status = 200, code = 'OK') => route.fulfill({ status, json: {
      success: status < 300, code, message: code, data, traceId: 'revision-browser',
    } })
    if (path === '/auth/me') return respond({ id: 7, account: 'mock', displayName: '验收会员', roles: ['MEMBER'] })
    if (path === '/workout-plans' && method === 'GET') {
      const view = url.searchParams.get('view') || 'CURRENT'
      const items = [...plans.values()].filter(p => view === 'ALL' || (view === 'HISTORY' ? !!p.supersededByPlanId : !p.supersededByPlanId))
      return respond(pageData(items))
    }
    const activate = path.match(/^\/workout-plans\/(\d+)\/activate$/)
    if (activate) {
      const id = Number(activate[1]), saved = plans.get(id)
      calls.activated.push(id)
      saved.status = 'ACTIVE'; saved.version++
      if (saved.revisionParentPlanId) { original.status = 'PAUSED'; original.supersededByPlanId = id }
      return respond(saved)
    }
    const detail = path.match(/^\/workout-plans\/(\d+)$/)
    if (detail && method === 'GET') return respond(plans.get(Number(detail[1])))
    if (path === '/agent/conversations' && method === 'GET') return respond(pageData(calls.creates ? [conversation] : []))
    if (path === '/agent/conversations' && method === 'POST') { calls.creates++; return respond(conversation) }
    if (path === `/agent/conversations/${conversationId}`) return respond({ ...conversation,
      workoutRevision: calls.messages.length === 1 && !dismissed ? { planId: 101, planVersion: 3 } : null })
    if (path === `/agent/conversations/${conversationId}/workout-revision` && method === 'DELETE') {
      dismissed = true; calls.exits.push(conversationId); return respond(null)
    }
    if (path === `/agent/conversations/${conversationId}/messages` && method === 'GET') return respond(pageData(messages))
    if (path === `/agent/conversations/${conversationId}/messages` && method === 'POST') {
      const payload = request.postDataJSON()
      calls.messages.push(payload)
      const index = calls.messages.length, runId = `run-revision-${index}`, messageId = `assistant-revision-${index}`
      const pending = index === 1
      if (!pending && revisionFailure) {
        runs.set(runId, { runId, conversationId, status: 'FAILED', intent: 'WORKOUT_PLAN', steps: [], createdAt,
          errorCode: 'WORKOUT_REVISION_UNAVAILABLE', errorMessage: revisionFailure })
        messages.push({ id: `user-${index}`, role: 'USER', sequenceNo: messages.length + 1,
          runId, conversationId, content: payload.content, createdAt })
        return route.fulfill({ status: 200, contentType: 'text/event-stream', body:
          `event: error\ndata: ${JSON.stringify({ runId, code: 'WORKOUT_REVISION_UNAVAILABLE', message: revisionFailure })}\n\n` })
      }
      const content = pending ? '你希望把这次训练移到星期几？' : '训练日调整草稿已生成，请确认。'
      const status = pending ? 'COMPLETED' : 'WAITING_CONFIRMATION'
      runs.set(runId, { runId, conversationId, status, content, intent: 'WORKOUT_PLAN', steps: [], createdAt,
        ...(pending ? {} : { draft, draftType: 'WORKOUT_PLAN', draftExpiresAt: expiresAt, confirmationStatus: 'PENDING' }) })
      messages.push({ id: `user-${index}`, role: 'USER', sequenceNo: messages.length + 1, runId, conversationId, content: payload.content, createdAt },
        { id: messageId, role: 'ASSISTANT', sequenceNo: messages.length + 2, runId, conversationId, content, createdAt })
      const events = [['status', { runId, message: '正在读取原计划并解析调整要求' }]]
      if (!pending) events.push(['plan_preview', { runId, draftType: 'WORKOUT_PLAN', requiresConfirmation: true, draft, expiresAt }])
      if (!pending || !omitClarificationToken) events.push(['token', { runId, content }])
      events.push(['done', { runId, messageId, status }])
      return route.fulfill({ status: 200, contentType: 'text/event-stream', body: events.map(([event, data]) => `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`).join('') })
    }
    const run = path.match(/^\/agent\/runs\/(run-revision-\d+)$/)
    if (run) return respond(runs.get(run[1]))
    const confirm = path.match(/^\/agent\/runs\/(run-revision-\d+)\/confirm$/)
    if (confirm) {
      calls.decisions.push(request.postDataJSON())
      if (stale) return respond(null, 409, 'AGENT_CONFIRMATION_CONDITIONS_CHANGED')
      const saved = runs.get(confirm[1])
      saved.status = 'CONFIRMED'; saved.confirmationStatus = 'CONFIRMED'
      if (saveMode === 'UPDATE_DRAFT') { original.days = revised.days; original.version++ }
      else plans.set(102, { ...revised, id: 102, version: 1, status: 'DRAFT', source: 'AGENT', createdAt,
        canReviseInPlace: true, revisionParentPlanId: 101, revisionRootPlanId: 101 })
      saved.createdResources = [{ type: 'WORKOUT_PLAN', id: saveMode === 'UPDATE_DRAFT' ? 101 : 102 }]
      return respond({ runId: confirm[1], status: 'CONFIRMED', createdResources: saved.createdResources })
    }
    const exercise = path.match(/^\/exercises\/(\d+)$/)
    if (exercise) return respond({ id: Number(exercise[1]), name: exerciseNames[exercise[1]] })
    unexpected.push(`${method} ${path}`)
    return respond(null, 500, 'UNEXPECTED_MOCK_REQUEST')
  })
  const page = await context.newPage()
  page.setDefaultTimeout(8000)
  page.on('pageerror', (error) => errors.push(error.message))
  t.after(() => { assert.deepEqual(errors, []); assert.deepEqual(unexpected, []) })
  return { page, calls }
}
async function send(page, text) {
  await page.locator('.input-bar textarea').fill(text)
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await page.getByRole('button', { name: '发送', exact: true }).waitFor()
}
async function twoTurns(page) {
  await page.goto(`${baseURL}/workout-plan?planId=101`)
  await page.getByRole('button', { name: '让 Agent 调整训练日', exact: true }).click()
  await page.getByRole('region', { name: '计划修订模式' }).waitFor()
  await send(page, '周三没空')
  await page.getByText('你希望把这次训练移到星期几？', { exact: true }).waitFor()
  await page.reload()
  await page.getByRole('region', { name: '计划修订模式' }).waitFor()
  await send(page, '周五')
  await page.getByRole('region', { name: '训练日修订差异' }).waitFor()
}

test('计划详情进入，两轮澄清中刷新，恢复差异并确认为新计划', async (t) => {
  const { page, calls } = await setup(t)
  await twoTurns(page)
  const diff = page.getByRole('region', { name: '训练日修订差异' })
  await diff.getByText('周三 → 周五', { exact: true }).waitFor()
  await page.reload()
  await page.getByRole('region', { name: '训练日修订差异' }).waitFor()
  await page.getByRole('region', { name: '训练日修订差异' }).scrollIntoViewIfNeeded()
  await page.screenshot({ path: '/tmp/smartgym-revision-diff.png', fullPage: true, animations: 'disabled' })
  assert.equal(calls.creates, 1)
  assert.equal(calls.messages.length, 2)
  for (const payload of calls.messages) assert.deepEqual(payload.context.workoutRevision, { planId: 101, planVersion: 3 })
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.getByText('已保存', { exact: true }).waitFor()
  assert.deepEqual(calls.decisions, [{ accepted: true, draftType: 'WORKOUT_PLAN' }])
  assert.deepEqual(calls.activated, [])
  await page.screenshot({ path: '/tmp/smartgym-revision-saved.png', fullPage: true, animations: 'disabled' })
})

test('原计划变化时保留差异和重新发起入口，不自动保存或激活', async (t) => {
  const { page, calls } = await setup(t, { stale: true })
  await twoTurns(page)
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.getByText('原计划或训练条件已变化，本次未保存。请返回原计划详情重新发起调整。', { exact: true }).waitFor()
  await page.getByRole('region', { name: '训练日修订差异' }).getByRole('link', { name: '查看原计划 / 重新发起调整' }).waitFor()
  assert.equal(calls.decisions.length, 1)
  assert.deepEqual(calls.activated, [])
})

test('退出计划调整后提问不携带修订引用', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/agent?revisionPlanId=101&revisionPlanVersion=3`)
  await page.getByRole('region', { name: '计划修订模式' }).waitFor()
  await page.getByRole('button', { name: '退出计划调整', exact: true }).click()
  await send(page, '训练前吃什么')
  assert.equal(calls.messages[0].context.workoutRevision, undefined)
  assert.equal(new URL(page.url()).searchParams.has('revisionPlanId'), false)
})

test('其他账号留下的修订链接不能恢复或发消息', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/agent?revisionPlanId=101&revisionPlanVersion=3&revisionConversation=${conversationId}&revisionOwner=8`)
  await page.getByText('计划调整链接无效或账号已变化，请从计划详情重新发起', { exact: true }).waitFor()
  assert.equal(calls.creates, 0)
  assert.equal(calls.messages.length, 0)
})


test('澄清漏发 token 仍恢复正文，从普通历史列表重进后续答继续修订', async (t) => {
  const { page, calls } = await setup(t, { omitClarificationToken: true })
  await page.goto(`${baseURL}/agent?revisionPlanId=101&revisionPlanVersion=3`)
  await page.getByRole('region', { name: '计划修订模式' }).waitFor()
  await send(page, '周三没空')
  await page.getByText('你希望把这次训练移到星期几？', { exact: true }).waitFor()
  await page.goto(`${baseURL}/agent`)
  await page.getByText('训练日调整会话', { exact: true }).click()
  await page.getByRole('region', { name: '计划修订模式' }).waitFor()
  await send(page, '周五')
  await page.getByRole('region', { name: '训练日修订差异' }).getByText('周三 → 周五', { exact: true }).waitFor()
  assert.deepEqual(calls.messages[1].context.workoutRevision, { planId: 101, planVersion: 3 })
  assert.equal(calls.creates, 1)
})

test('待补充修订退出后从历史重进，不再绑定旧计划', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/agent?revisionPlanId=101&revisionPlanVersion=3`)
  await page.getByRole('region', { name: '计划修订模式' }).waitFor()
  await send(page, '周三没空')
  await page.getByRole('button', { name: '退出计划调整', exact: true }).click()
  await page.getByRole('region', { name: '计划修订模式' }).waitFor({ state: 'hidden' })
  await page.goto(`${baseURL}/agent`)
  await page.getByText('训练日调整会话', { exact: true }).click()
  await page.getByText('你希望把这次训练移到星期几？', { exact: true }).waitFor()
  assert.equal(await page.getByRole('region', { name: '计划修订模式' }).count(), 0)
  assert.deepEqual(calls.exits, [conversationId])
})


test('修订条件不足时显示具体原因，刷新后从失败 Run 恢复同一原因', async (t) => {
  const detail = '暂时无法调整：请先配置可用器械及数量，或明确本次只做徒手训练。'
  const { page, calls } = await setup(t, { revisionFailure: detail })
  await page.goto(`${baseURL}/workout-plan?planId=101`)
  await page.getByRole('button', { name: '让 Agent 调整训练日', exact: true }).click()
  await send(page, '周三没空')
  await page.getByText('你希望把这次训练移到星期几？', { exact: true }).waitFor()
  await send(page, '周四')
  await page.locator('.bubble.assistant .bubble-body').filter({ hasText: detail }).waitFor()
  await page.reload()
  await page.locator('.bubble.assistant .bubble-body').filter({ hasText: detail }).waitFor()
  assert.equal(calls.messages.length, 2)
  assert.equal(calls.decisions.length, 0)
})


test('未使用草稿确认后更新同一计划，列表只有一版且训练日已改变', async (t) => {
  const { page, calls } = await setup(t, { saveMode: 'UPDATE_DRAFT' })
  await twoTurns(page)
  await page.getByText('确认后更新原草稿，不新增计划；修改前后的内容会保留记录。', { exact: true }).waitFor()
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.getByText('原草稿已更新，仍需手动激活。', { exact: true }).waitFor()
  assert.deepEqual(calls.activated, [])
  await page.goto(`${baseURL}/workout-plan`)
  await page.locator('.plan-card').getByText('#101 · 版本 4', { exact: true }).waitFor()
  assert.equal(await page.locator('.plan-card').count(), 1)
  const weekdays = await page.locator('.plan-card .day-chip b').allTextContents()
  assert.deepEqual(weekdays, ['周五', '周六', '周日'])
  await page.waitForFunction(() => document.querySelectorAll('.el-loading-mask').length === 0)
  await page.screenshot({ path: '/tmp/smartgym-revision-update-draft.png', fullPage: true, animations: 'disabled' })
})

test('已启用计划另存修订版，手动激活后旧版转入历史并可跳转新版', async (t) => {
  const { page, calls } = await setup(t)
  await twoTurns(page)
  await page.getByText('确认后另存为修订版，需要手动激活。激活后旧版进入历史版本。', { exact: true }).waitFor()
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.getByText('已保存', { exact: true }).waitFor()
  await page.goto(`${baseURL}/workout-plan`)
  await page.locator('.plan-card').nth(1).waitFor()
  assert.equal(await page.locator('.plan-card').count(), 2)
  const revisedCard = page.locator('.plan-card').filter({ hasText: '#102 · 版本 1' })
  await revisedCard.getByRole('button', { name: '来源计划 #101', exact: true }).waitFor()
  await revisedCard.getByRole('button', { name: '激活', exact: true }).click()
  await page.getByRole('dialog', { name: '激活计划' }).getByRole('button', { name: '激活', exact: true }).click()
  await page.locator('.plan-card').getByText('#102 · 版本 2', { exact: true }).waitFor()
  assert.equal(await page.locator('.plan-card').count(), 1)
  assert.deepEqual(calls.activated, [102])
  await page.locator('.el-radio-button').filter({ hasText: '历史版本' }).click()
  const historical = page.locator('.plan-card')
  await historical.getByText('#101 · 版本 3', { exact: true }).waitFor()
  assert.equal(await page.getByRole('radio', { name: '历史版本', exact: true }).isChecked(), true)
  assert.equal(await historical.getByRole('button', { name: '激活', exact: true }).count(), 0)
  assert.equal(await historical.getByRole('button', { name: '恢复', exact: true }).count(), 0)
  await page.waitForFunction(() => document.querySelectorAll('.el-loading-mask').length === 0)
  await page.screenshot({ path: '/tmp/smartgym-revision-history.png', fullPage: true, animations: 'disabled' })
  await historical.getByRole('button', { name: '查看新版 #102', exact: true }).click()
  const drawer = page.getByRole('dialog')
  await drawer.getByRole('button', { name: '查看来源计划 #101', exact: true }).click()
  await drawer.getByText('这是历史版本，训练记录保留在本版本中。', { exact: true }).waitFor()
  assert.equal(await drawer.getByRole('button', { name: '让 Agent 调整训练日', exact: true }).count(), 0)
})
