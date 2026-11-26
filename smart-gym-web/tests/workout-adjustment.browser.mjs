import { after, before, test } from 'node:test'
import assert from 'node:assert/strict'
import { exerciseNames, workoutDraft } from './fixtures/workout-draft.mjs'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const conversationId = `conv_${'a'.repeat(32)}`
const runId = 'run-adjustment'
const createdAt = '2026-11-23T09:00:00+08:00'
const draftExpiresAt = '2099-01-01T00:00:00+08:00'
const pageData = (items) => ({ items, total: items.length, page: 1, pageSize: 50, totalPages: 1 })
const plan = workoutDraft()
const legacyChange = {
  planExerciseId: 501, exerciseId: 101, exerciseName: exerciseNames[101],
  beforeSets: 4, afterSets: 3, completedSets: 3, beforeRestSeconds: 60, afterRestSeconds: 90,
}
const recentChange = {
  ...legacyChange, completedSets: 4, afterRestSeconds: 60,
  history: [
    { sessionId: 31, completedSets: 3 },
    { sessionId: 36, completedSets: 3 },
    { sessionId: 41, completedSets: 4 },
  ],
}
const session = { id: 41, planId: 42, planDayId: 43, startedAt: createdAt, endedAt: createdAt, status: 'COMPLETED', sets: [] }
const wantsAdjustment = { id: 57, shouldAdjustNextPlan: true }
let browser

before(async () => {
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
})
after(async () => { await browser?.close() })

async function setup(t, { stale = false, expired = false, legacy = false, errorCode } = {}) {
  const context = await browser.newContext({ viewport: { width: 1366, height: 900 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'mock-local-token')
    localStorage.setItem('sg_refresh_token', 'mock-local-refresh')
  })
  let feedbackSaved = false
  let conversationCreated = false
  let submitted = false
  const expiresAt = expired ? createdAt : draftExpiresAt
  const draft = {
    workoutPlan: plan,
    adjustment: { sessionId: 41, feedbackId: 57, basePlanId: 42, basePlanVersion: 2, baseDayId: 43,
      changes: [legacy ? legacyChange : recentChange] },
  }
  const newConversation = { id: conversationId, title: '训练调整会话', status: 'ACTIVE', createdAt }
  const calls = { feedback: [], messages: [], detail: [], decisions: [], sessions: [] }
  const unexpected = [], errors = []
  await context.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== new URL(baseURL).origin) {
      unexpected.push(url.href)
      return route.abort()
    }
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const method = request.method()
    const respond = (data, status = 200, code = 'OK') => route.fulfill({
      status, json: { success: status === 200, code, message: code, data, traceId: 'local-test' },
    })
    if (path === '/auth/me') return respond({ id: 7, account: 'mock', displayName: '验收会员', roles: ['MEMBER'] })
    if (path === '/workout-plans/today') return respond({
      id: 42, name: '训练计划', days: [{ id: 43, title: '力量训练', dayOfWeek: 1, exercises: [
        { exerciseId: 101, exerciseName: exerciseNames[101], sets: 2, targetReps: '8–12', restSeconds: 60 },
        { exerciseId: 102, exerciseName: exerciseNames[102], sets: 2, targetReps: '8–12', restSeconds: 90 },
      ] }],
    })
    if (path === '/workout-sessions' && method === 'GET') return respond(pageData([
      { ...session, feedback: feedbackSaved ? [wantsAdjustment, { id: 55, shouldAdjustNextPlan: false }] : [] },
      { ...session, id: 44, feedback: [{ id: 58, shouldAdjustNextPlan: false }, wantsAdjustment] },
      { ...session, id: 45, status: 'IN_PROGRESS', feedback: [wantsAdjustment] },
      { ...session, id: 46, planId: null, planDayId: null, feedback: [wantsAdjustment] },
    ]))
    if (path === '/workout-sessions' && method === 'POST') {
      calls.sessions.push(request.postDataJSON())
      return respond(session)
    }
    if (path === '/workout-sessions/41/feedback' && method === 'POST') {
      calls.feedback.push(request.postDataJSON())
      feedbackSaved = true
      return respond(wantsAdjustment)
    }
    if (path === '/agent/conversations' && method === 'GET') return respond(pageData(conversationCreated ? [newConversation] : []))
    if (path === '/agent/conversations' && method === 'POST') {
      conversationCreated = true
      return respond(newConversation)
    }
    if (path === `/agent/conversations/${conversationId}` && method === 'GET') return respond(newConversation)
    if (path === `/agent/conversations/${conversationId}/messages` && method === 'POST') {
      calls.messages.push(request.postDataJSON())
      submitted = true
      const events = [
        ['status', { runId, node: 'prepare_workout_adjustment', message: '正在核对训练记录和反馈' }],
      ]
      if (errorCode) {
        events.push(['error', { runId, code: errorCode, message: '本地模拟后端错误' }])
      } else {
        events.push(
          ['plan_preview', { runId, draftType: 'WORKOUT_PLAN', draft, expiresAt, requiresConfirmation: true }],
          ['token', { runId, content: '已生成调整草稿' }],
          ['done', { runId, messageId: 'assistant', status: 'WAITING_CONFIRMATION' }],
        )
      }
      return route.fulfill({ status: 200, contentType: 'text/event-stream', body: events.map(([event, data]) =>
        `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`).join('') })
    }
    if (path === `/agent/conversations/${conversationId}/messages` && method === 'GET') return respond(pageData(submitted ? [
      { id: 'request', runId, conversationId, createdAt, role: 'USER', content: '根据这次训练反馈调整计划' },
      ...(!errorCode ? [{ id: 'assistant', runId, conversationId, createdAt, role: 'ASSISTANT', content: '已生成调整草稿' }] : []),
    ] : []))
    if (path === `/agent/runs/${runId}` && method === 'GET') {
      calls.detail.push(runId)
      if (errorCode) return respond({ runId, conversationId, status: 'FAILED', errorCode, intent: 'WORKOUT_PLAN', steps: [], createdAt })
      return respond({ runId, conversationId, status: 'WAITING_CONFIRMATION', intent: 'WORKOUT_PLAN', steps: [],
        draftType: 'WORKOUT_PLAN', draft, confirmationStatus: expired ? 'EXPIRED' : 'PENDING', draftExpiresAt: expiresAt, createdAt })
    }
    if (path === `/agent/runs/${runId}/confirm` && method === 'POST') {
      calls.decisions.push({ payload: request.postDataJSON(), key: request.headers()['idempotency-key'] })
      if (stale) return respond(null, 409, 'AGENT_CONFIRMATION_CONDITIONS_CHANGED')
      return respond({ runId, status: 'CONFIRMED', createdResources: [{ type: 'WORKOUT_PLAN', id: 72 }] })
    }
    const exercise = path.match(/^\/exercises\/(\d+)$/)
    if (exercise) return respond({ id: Number(exercise[1]), name: exerciseNames[exercise[1]] })
    unexpected.push(`${method} ${path}`)
    return respond(null, 500, 'UNEXPECTED_MOCK_REQUEST')
  })
  const page = await context.newPage()
  page.setDefaultTimeout(6000)
  page.on('pageerror', (error) => errors.push(error.message))
  t.after(() => {
    assert.deepEqual(unexpected, [], '只允许模拟的 API 调用')
    assert.deepEqual(errors, [], '页面不能出现未捕获异常')
  })
  return { page, calls }
}

test('训练调整：反馈提交后出现入口，展示差异，刷新恢复并确认', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/workout-session`)
  const buttons = page.getByRole('button', { name: '反馈', exact: true })
  await buttons.first().waitFor()
  const adjustment = page.getByRole('link', { name: '根据反馈调整' })
  assert.equal(await adjustment.count(), 0)
  await buttons.first().click()
  const dialog = page.getByRole('dialog')
  await dialog.locator('textarea').fill('这次练满了四组，希望参考前几次记录')
  await dialog.getByText('希望下一阶段计划据此调整', { exact: true }).click()
  await dialog.getByRole('button', { name: '提交反馈' }).click()
  await adjustment.waitFor()
  assert.equal(await adjustment.count(), 1)
  assert.equal(calls.feedback[0].shouldAdjustNextPlan, true)
  await adjustment.click()
  const diff = page.getByRole('region', { name: '训练调整差异' })
  const historyText = /最近三次完成 3 \/ 3 \/ 4 组，\s*其中 2\s*次低于当前计划的 4 组/
  for (const text of ['原计划版本 2', '组数 4 → 3 组', historyText]) {
    await diff.getByText(text, { exact: true }).waitFor()
  }
  assert.equal(await diff.getByText(/本次完成|休息 60 →/).count(), 0)
  await page.getByRole('region', { name: '训练计划草稿详情' }).waitFor()
  assert.equal(calls.messages.length, 1)
  assert.deepEqual(calls.messages[0].context.workoutAdjustment, { sessionId: 41, feedbackId: 57 })
  assert.equal(calls.decisions.length, 0)
  assert.equal(new URL(page.url()).searchParams.get('adjustmentConversation'), conversationId)
  assert.equal(new URL(page.url()).searchParams.has('workoutFeedbackId'), false)
  await page.reload()
  await diff.getByText(historyText).waitFor()
  assert.equal(calls.messages.length, 1)
  assert.ok(calls.detail.includes(runId))
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.getByText('已保存', { exact: true }).waitFor()
  assert.equal(calls.decisions.length, 1)
  assert.equal(calls.decisions[0].payload.draftType, 'WORKOUT_PLAN')
  assert.equal(calls.decisions[0].payload.accepted, true)
  assert.ok(calls.decisions[0].key)
})

test('训练调整：旧草稿刷新后仍显示单次完成组数和休息时长', async (t) => {
  const { page, calls } = await setup(t, { legacy: true })
  await page.goto(`${baseURL}/agent?workoutSessionId=41&workoutFeedbackId=57`)
  const diff = page.getByRole('region', { name: '训练调整差异' })
  await diff.getByText('本次完成 3 组', { exact: true }).waitFor()
  await page.reload()
  await diff.getByText('本次完成 3 组', { exact: true }).waitFor()
  await diff.getByText('休息 60 → 90 秒', { exact: true }).waitFor()
  assert.equal(await diff.getByText(/最近三次完成/).count(), 0)
  assert.equal(calls.messages.length, 1)
  assert.ok(calls.detail.includes(runId))
})

for (const [errorCode, message] of [
  ['WORKOUT_ADJUSTMENT_INSUFFICIENT_HISTORY', '这次还没有三次可比较的记录。请在同一计划的同一训练日继续记录该动作。'],
  ['WORKOUT_ADJUSTMENT_NO_CHANGE', '当前训练记录和计划没有符合组数调整条件的动作。'],
]) {
  test(`训练调整：${errorCode} 在流式错误及刷新后均可读`, async (t) => {
    const { page, calls } = await setup(t, { errorCode })
    await page.goto(`${baseURL}/agent?workoutSessionId=41&workoutFeedbackId=57`)
    const assistant = page.locator('.bubble.assistant .bubble-body')
    await assistant.getByText(message, { exact: false }).waitFor()
    await page.reload()
    await assistant.getByText(message, { exact: false }).waitFor()
    assert.equal(await page.getByRole('region', { name: '训练调整差异' }).count(), 0)
    assert.equal(await page.getByRole('button', { name: '确认保存', exact: true }).count(), 0)
    assert.equal(calls.messages.length, 1)
    assert.ok(calls.detail.includes(runId))
    assert.deepEqual(calls.decisions, [])
  })
}

for (const expired of [false, true]) {
  test(`训练调整：${expired ? '过期' : '原计划发生变化'}时返回训练记录重新发起`, async (t) => {
    const { page, calls } = await setup(t, { stale: true, expired })
    await page.goto(`${baseURL}/agent?workoutSessionId=41&workoutFeedbackId=57`)
    if (!expired) {
      await page.getByRole('button', { name: '确认保存', exact: true }).click()
      await page.getByText('原计划或训练条件已变化，请回到训练记录重新生成调整草稿。', { exact: true }).waitFor()
    } else {
      await page.getByRole('region', { name: '训练调整差异' }).waitFor()
      await page.reload()
      await page.getByText('该草稿已过期，请按当前情况重新生成。', { exact: true }).waitFor()
    }
    assert.equal(await page.getByRole('button', { name: '填写重新生成需求' }).count(), 0)
    await page.getByRole('link', { name: '返回训练记录', exact: true }).click()
    await page.waitForURL('**/workout-session')
    assert.equal(calls.messages.length, 1)
    assert.equal(calls.decisions.length, expired ? 0 : 1)
  })
}

test('训练调整：无效的反馈 ID 不会提交消息', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/agent?workoutSessionId=41&workoutFeedbackId=9007199254740992`)
  await page.getByText('训练反馈链接无效，请从训练记录重新发起', { exact: true }).waitFor()
  assert.deepEqual(calls.messages, [])
  assert.equal(new URL(page.url()).search, '')
})

test('组间休息：暂停、继续、后台校准、切换动作、结束、跳过和保存', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/workout-session`)
  const squat = page.locator('.entry-block').filter({ hasText: exerciseNames[101] })
  const push = page.locator('.entry-block').filter({ hasText: exerciseNames[102] })
  const firstSet = squat.getByRole('checkbox', { name: '第 1 组' })
  await squat.getByText('第 1 组', { exact: true }).click()
  const start = (row) => row.getByRole('button', { name: '开始休息' }).click()
  const panel = page.locator('.rest-timer')
  const timer = panel.getByRole('timer')
  const shows = (seconds) => timer.getByText(`${seconds} 秒`, { exact: true }).waitFor()
  await page.clock.install()
  await start(squat)
  await shows(60)
  await page.clock.runFor(5000)
  await shows(55)
  await panel.getByRole('button', { name: '暂停' }).click()
  await page.clock.runFor(10000)
  await shows(55)
  await panel.getByRole('button', { name: '继续' }).click()
  await page.clock.runFor(4000)
  await shows(51)
  await page.clock.setSystemTime(await page.evaluate(() => Date.now() + 21000))
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
  await shows(30)
  await start(push)
  await panel.getByText(exerciseNames[102], { exact: true }).waitFor()
  await shows(90)
  await page.clock.fastForward(90000)
  await panel.getByRole('status').getByText('休息结束').waitFor()
  assert.equal(await timer.count(), 0)
  await panel.getByRole('button', { name: '关闭' }).click()
  await start(squat)
  await panel.getByRole('button', { name: '跳过' }).click()
  assert.equal(await panel.count(), 0)
  assert.equal(await firstSet.isChecked(), true)
  assert.equal(await push.getByRole('checkbox', { name: '第 1 组' }).isChecked(), false)
  await start(squat)
  await page.getByRole('button', { name: '保存今日训练记录' }).click()
  await page.getByText('训练记录已保存', { exact: true }).waitFor()
  await panel.waitFor({ state: 'detached' })
  assert.deepEqual(calls.sessions[0].sets.map(({ exerciseId, completed, restSeconds }) =>
    ({ exerciseId, completed, restSeconds })), [{ exerciseId: 101, completed: true, restSeconds: 60 }])
})
