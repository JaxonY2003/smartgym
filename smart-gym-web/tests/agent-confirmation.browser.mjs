/**
 * 浏览器验收使用全量模拟 API，不访问真实后端或模型。
 * 先启动 npm run dev，再运行 npm run test:browser。
 * 未安装 playwright 时，可用 SMARTGYM_PLAYWRIGHT_MODULE 指向已有模块入口。
 */
import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'
import { workoutDraft, exerciseNames } from './fixtures/workout-draft.mjs'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const outputDir = process.env.SMARTGYM_BROWSER_OUTPUT || '/tmp/smartgym-agent-confirmation-browser'
let browser
before(async () => {
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
  await mkdir(outputDir, { recursive: true })
})
after(async () => { await browser?.close() })

const createdAt = '2026-11-17T12:00:00+08:00'
function draft(id = 'run-1', conversationId = 'conv-1', fields = {}) {
  return {
    runId: id, conversationId, status: 'WAITING_CONFIRMATION', intent: 'WORKOUT_PLAN', steps: [],
    draftType: 'WORKOUT_PLAN',
    draft: { workoutPlan: workoutDraft(), warnings: ['请按自身状态调整训练强度'], assumptions: ['每周训练三天'] },
    confirmationStatus: 'PENDING', draftExpiresAt: '2099-01-01T12:00:00+08:00', createdAt, ...fields,
  }
}
const envelope = (data, code = 'OK') => ({ success: code === 'OK', code, message: code, data, traceId: 'mock-trace' })
const pageData = (items) => ({ items, page: 1, pageSize: 50, total: items.length, totalPages: items.length ? 1 : 0 })
const createdPlan = {
  id: 42, name: '四周基础力量计划', source: 'AGENT', status: 'DRAFT', goal: 'FAT_LOSS',
  durationWeeks: 4, trainingDaysPerWeek: 3, days: [], warnings: [], createdAt,
}

async function setup(t, options = {}) {
  const context = await browser.newContext({ viewport: { width: 1366, height: 900 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'mock-local-token')
    localStorage.setItem('sg_refresh_token', 'mock-local-refresh')
  })
  const runs = options.runs || [draft()]
  const calls = [], catalogCalls = [], unexpected = [], errors = []
  const preferences = new Map()
  const preferenceWrites = []
  let failFirstRemoval = options.failFirstRemoval
  const conversations = [...new Set(runs.map((run) => run.conversationId))].map((id, i) => ({
    id, title: `会话 ${i + 1}`, status: 'ACTIVE', createdAt,
  }))
  await context.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== new URL(baseURL).origin) {
      unexpected.push(request.url())
      return route.abort()
    }
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const respond = (data, status = 200, code = 'OK') => route.fulfill({ status, json: envelope(data, code) })
    if (/^\/agent\/conversations\/[^/]+$/.test(path) && request.method() === 'GET') {
      return respond({ id: path.split('/').pop(), status: 'ACTIVE', workoutRevision: null, createdAt })
    }
    if (path === '/auth/me') return respond({ id: 7, account: 'mock', displayName: '验收用户', roles: ['MEMBER'], avatarUrl: null, createdAt })
    if (path === '/auth/refresh') return respond({ accessToken: 'mock-refreshed-token', refreshToken: 'mock-refreshed-refresh', expiresIn: 3600 })
    if (path === '/agent/conversations') return respond(pageData(conversations))
    const messages = path.match(/^\/agent\/conversations\/([^/]+)\/messages$/)
    if (messages && request.method() === 'GET') {
      const relevant = runs.filter((run) => run.conversationId === messages[1])
      return respond(pageData(relevant.flatMap((run) => [
        { id: `user-${run.runId}`, runId: run.runId, conversationId: run.conversationId, role: 'USER', content: '帮我制定一份每周三练的训练计划', createdAt },
        { id: `assistant-${run.runId}`, runId: run.runId, conversationId: run.conversationId, role: 'ASSISTANT', content: '已按你的训练经验、健康档案和可用器械生成草稿，请确认是否保存。', createdAt },
      ])))
    }
    if (messages && request.method() === 'POST' && options.stream) {
      const fresh = draft('stream-run', messages[1], options.streamDraft)
      runs.push(fresh)
      const events = [
        ['status', { runId: fresh.runId, node: 'PLAN', message: '正在生成草稿' }],
        ['plan_preview', { runId: fresh.runId, draftType: fresh.draftType, requiresConfirmation: true, draft: fresh.draft, expiresAt: fresh.draftExpiresAt }],
        ['token', { runId: fresh.runId, content: options.streamText ?? '已生成新的训练计划，请确认保存。' }],
      ]
      if (options.stream !== 'interrupted') events.push(['done', {
        runId: fresh.runId, messageId: 'stream-message', status: 'WAITING_CONFIRMATION', usage: { inputTokens: 0, outputTokens: 0 },
      }])
      return route.fulfill({
        status: 200,
        contentType: 'text/event-stream',
        body: events.map(([event, data]) => `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`).join(''),
      })
    }
    const get = path.match(/^\/agent\/runs\/([^/]+)$/)
    if (get) return respond(runs.find((run) => run.runId === get[1]))
    const confirm = path.match(/^\/agent\/runs\/([^/]+)\/confirm$/)
    if (confirm && request.method() === 'POST') {
      const run = runs.find((run) => run.runId === confirm[1])
      const payload = request.postDataJSON()
      const call = { runId: run.runId, payload, key: request.headers()['idempotency-key'] }
      calls.push(call)
      assert.ok(call.key, '确认请求必须携带 Idempotency-Key')
      const save = () => {
        run.status = payload.accepted ? 'CONFIRMED' : 'REJECTED'
        run.confirmationStatus = run.status
        if (payload.accepted && run.draft.exercisePreference) {
          const item = run.draft.exercisePreference
          preferences.set(item.exerciseId, item)
        }
        const resources = run.draftType === 'WORKOUT_AND_MEAL_PLAN'
          ? [{ type: 'WORKOUT_PLAN', id: 42 }, { type: 'MEAL_PLAN', id: 78 }]
          : [{ type: run.draftType, id: run.draft.exercisePreference?.exerciseId ?? 42 }]
        return respond({ runId: run.runId, status: run.status, createdResources: payload.accepted ? resources : [] })
      }
      if (options.onConfirm) return options.onConfirm({ route, respond, save, run, call, calls })
      return save()
    }
    if (options.preferences) {
      if (path === '/member/profile') return respond(null, 404, 'RESOURCE_NOT_FOUND')
      if (path === '/member/preferences/avoided-exercises') return respond([...preferences.values()])
      if (path === '/exercises' && request.method() === 'GET') {
        const keyword = url.searchParams.get('keyword') ?? ''
        const items = [{ id: 101, name: '杠铃深蹲' }, { id: 102, name: '跪姿俯卧撑' }]
        return respond(pageData(items.filter((item) => item.name.includes(keyword))))
      }
      const preference = path.match(/^\/member\/preferences\/avoided-exercises\/(\d+)$/)
      if (preference) {
        const id = Number(preference[1])
        preferenceWrites.push([request.method(), id])
        if (request.method() === 'DELETE') {
          if (failFirstRemoval) {
            failFirstRemoval = false
            return respond(null, 500, 'INTERNAL_SERVER_ERROR')
          }
          preferences.delete(id)
          return respond(null)
        }
        if (request.method() === 'PUT' && id === 102) {
          preferences.set(id, { exerciseId: id, exerciseName: '跪姿俯卧撑' })
          return respond(null)
        }
      }
    }
    const exercise = path.match(/^\/exercises\/(\d+)$/)
    if (exercise && request.method() === 'GET') {
      const id = Number(exercise[1])
      catalogCalls.push(id)
      if (options.onExercise) return options.onExercise({ id, route, respond })
      return respond({ id, name: exerciseNames[id] })
    }
    if (path === '/workout-plans') return respond(pageData([]))
    if (path === '/workout-plans/42') return respond(createdPlan)
    if (options.savedMealPlan && request.method() === 'GET') {
      if (path === '/meal-plans') return respond(pageData([options.savedMealPlan]))
      if (path === '/meal-records') return respond(pageData([]))
      if (path === '/water-records') return respond([])
      if (path === '/nutrition/daily-summary') return respond(null)
    }
    unexpected.push(`${request.method()} ${path}`)
    return respond(null, 500, 'UNEXPECTED_MOCK_REQUEST')
  })
  const page = await context.newPage()
  page.on('pageerror', (error) => errors.push(error.message))
  t.after(() => {
    assert.deepEqual(unexpected, [], '所有 API 均须在本地模拟，不能调用真实模型、写数据库或自动激活')
    assert.deepEqual(errors, [], '页面不能抛出 JavaScript 异常')
  })
  await page.goto(`${baseURL}/agent`)
  await page.getByRole('button', { name: '会话 1', exact: true }).click()
  await page.locator('.preview-card').first().waitFor()
  return { page, context, calls, runs, catalogCalls, preferenceWrites }
}

async function expectSaved(page) {
  await page.locator('.preview-card').getByText('已保存', { exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: '确认保存', exact: true }).count(), 0)
}

test('浏览器：确认偏好后可从聊天进入档案、移除及从动作目录添加', async (t) => {
  const { page, calls, preferenceWrites } = await setup(t, {
    preferences: true,
    failFirstRemoval: true,
    stream: 'complete',
    streamDraft: {
      intent: 'AVOID_EXERCISE', draftType: 'EXERCISE_PREFERENCE',
      draft: { exercisePreference: { exerciseId: 101, exerciseName: '杠铃深蹲' } },
    },
    streamText: '已匹配到动作，请确认是否保存为长期偏好。',
  })
  await page.locator('textarea').fill('以后别给我安排杠铃深蹲')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  const card = page.locator('.preview-card').filter({ hasText: '长期避开动作' })
  await card.getByText('杠铃深蹲', { exact: true }).waitFor()
  await card.getByText('保存后，之后生成或调整训练计划时会避开此动作。', { exact: true }).waitFor()
  assert.equal(calls.length, 0)
  await card.getByRole('button', { name: '确认保存', exact: true }).click()
  await card.getByText('已保存', { exact: true }).waitFor()
  assert.deepEqual(calls[0].payload, { accepted: true, draftType: 'EXERCISE_PREFERENCE' })
  assert.equal(await card.getByRole('link', { name: '查看训练计划 →' }).count(), 0)
  await page.reload()
  await page.getByRole('button', { name: '会话 1', exact: true }).click()
  await card.getByText('杠铃深蹲', { exact: true }).waitFor()
  await card.getByText('已保存', { exact: true }).waitFor()
  assert.equal(calls.length, 1)

  await card.getByRole('link', { name: '管理训练偏好 →' }).click()
  await page.waitForURL('**/profile?tab=training-preferences')
  await page.getByRole('tab', { name: '训练偏好', selected: true }).waitFor()
  const list = page.getByRole('list', { name: '长期避开动作' })
  await list.getByText('杠铃深蹲', { exact: true }).waitFor()

  const remove = list.getByRole('button', { name: '移除 杠铃深蹲' })
  await remove.click()
  await page.getByText('暂时无法移除「杠铃深蹲」，请重试。', { exact: true }).waitFor()
  assert.equal(await list.getByText('杠铃深蹲', { exact: true }).isVisible(), true)
  await remove.click()
  await page.getByText('还没有长期避开的动作', { exact: true }).waitFor()
  await page.reload()
  await page.getByRole('tab', { name: '训练偏好', selected: true }).waitFor()
  await page.getByText('还没有长期避开的动作', { exact: true }).waitFor()

  const search = page.getByRole('combobox', { name: '搜索动作' })
  await search.fill('俯卧撑')
  await page.getByRole('option', { name: '跪姿俯卧撑', exact: true }).click()
  await page.getByRole('button', { name: '添加', exact: true }).click()
  await list.getByText('跪姿俯卧撑', { exact: true }).waitFor()
  await page.reload()
  await list.getByText('跪姿俯卧撑', { exact: true }).waitFor()
  await search.fill('俯卧撑')
  const duplicate = page.getByRole('option', { name: '跪姿俯卧撑（已添加）', exact: true })
  await duplicate.waitFor()
  assert.equal(await duplicate.isDisabled(), true)
  assert.deepEqual(preferenceWrites, [['DELETE', 101], ['DELETE', 101], ['PUT', 102]])
})

test('浏览器：确认前能直接查看完整草稿，刷新后仍可查看，未触发保存', async (t) => {
  const { page, calls, catalogCalls } = await setup(t)
  const details = page.getByRole('region', { name: '训练计划草稿详情' })
  for (const expected of ['减脂', '4 周', '3 天', '徒手深蹲', '跪姿俯卧撑', '哑铃划船', '10–12 次', '2.5 kg', '75 秒', '3-1-1']) {
    await details.getByText(expected, { exact: true }).first().waitFor()
  }
  for (const weekday of ['周一 · 下肢与推力', '周三 · 拉力练习', '周五 · 巩固练习']) {
    await details.getByRole('heading', { name: weekday, exact: true }).waitFor()
  }
  assert.deepEqual([...catalogCalls].sort(), [101, 102, 103], '同一草稿中的重复动作仅加载一次')
  assert.equal(calls.length, 0, '查看草稿不能提前保存')
  assert.equal(await page.getByRole('link', { name: '查看训练计划 →' }).count(), 0)
  assert.equal(await page.locator('.preview-card').evaluate((card) => {
    const details = card.querySelector('.workout-draft-detail')
    const save = [...card.querySelectorAll('button')].find((button) => button.textContent.includes('确认保存'))
    return Boolean(details.compareDocumentPosition(save) & Node.DOCUMENT_POSITION_FOLLOWING)
  }), true, '完整详情必须位于确认按钮之前')
  await page.setViewportSize({ width: 1366, height: 1600 })
  await page.locator('.messages').evaluate((messages) => { messages.scrollTop = 0 })
  await page.screenshot({ path: `${outputDir}/full-draft-before-confirm.png`, fullPage: true })
  await page.reload()
  await page.getByRole('button', { name: '会话 1', exact: true }).click()
  await page.getByRole('region', { name: '训练计划草稿详情' }).getByText('哑铃划船', { exact: true }).waitFor()
  assert.equal(calls.length, 0)
})

test('浏览器：动作名称加载失败时保留参数并可重试，查看与重试均不保存计划', async (t) => {
  let failed = true
  const { page, calls, catalogCalls } = await setup(t, { onExercise: ({ id, respond }) => {
    if (id === 101 && failed) return respond(null, 404, 'RESOURCE_NOT_FOUND')
    return respond({ id, name: exerciseNames[id] })
  } })
  const details = page.getByRole('region', { name: '训练计划草稿详情' })
  await details.getByText('动作 #101（名称暂不可用）', { exact: true }).first().waitFor()
  await details.getByText('10–12 次', { exact: true }).waitFor()
  await details.getByText('哑铃划船', { exact: true }).waitFor()
  failed = false
  await details.getByRole('button', { name: '重新加载动作名称', exact: true }).click()
  await details.getByText('徒手深蹲', { exact: true }).first().waitFor()
  assert.equal(catalogCalls.filter((id) => id === 101).length, 2)
  assert.equal(catalogCalls.filter((id) => id === 102).length, 1)
  assert.equal(calls.length, 0)
})

test('浏览器：确认保存、禁用重复操作、直达草稿计划详情且不自动激活', async (t) => {
  const { page, calls } = await setup(t)
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await expectSaved(page)
  assert.equal(calls.length, 1)
  assert.deepEqual(calls[0].payload, { accepted: true, draftType: 'WORKOUT_PLAN' })
  await page.screenshot({ path: `${outputDir}/saved.png`, fullPage: true })
  await page.getByRole('link', { name: '查看训练计划 →' }).click()
  await page.waitForURL('**/workout-plan?planId=42')
  await page.locator('.el-empty').waitFor()
  await page.screenshot({ path: `${outputDir}/plan-detail.png`, fullPage: true })
  await page.locator('.el-drawer').getByText('四周基础力量计划', { exact: true }).waitFor()
  assert.match(page.url(), /workout-plan\?planId=42$/)
  await page.locator('.el-drawer').getByText('草稿', { exact: true }).waitFor()
})

test('浏览器：拒绝后没有计划入口，刷新会话恢复已拒绝', async (t) => {
  const { page, calls } = await setup(t)
  await page.getByRole('button', { name: '拒绝', exact: true }).click()
  await page.locator('.preview-card').getByText('已拒绝', { exact: true }).waitFor()
  assert.equal(calls[0].payload.accepted, false)
  assert.equal(await page.getByRole('link', { name: '查看训练计划 →' }).count(), 0)
  await page.reload()
  await page.getByRole('button', { name: '会话 1', exact: true }).click()
  await page.locator('.preview-card').getByText('已拒绝', { exact: true }).waitFor()
  assert.equal(calls.length, 1)
})

test('浏览器：响应丢失但已经保存时，GET 恢复已保存并回到列表', async (t) => {
  const { page, calls } = await setup(t, { onConfirm: async ({ route, run }) => {
    run.status = 'CONFIRMED'
    run.confirmationStatus = 'CONFIRMED'
    await route.abort('timedout')
  } })
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await expectSaved(page)
  assert.equal(calls.length, 1)
  assert.match(await page.getByRole('link', { name: '查看训练计划 →' }).getAttribute('href'), /^\/workout-plan$/)
})

test('浏览器：超时且 PENDING 时锁定原决定，刷新后重试复用原键', async (t) => {
  const { page, calls } = await setup(t, { onConfirm: async ({ route, calls, save }) => {
    if (calls.length === 1) return route.abort('timedout')
    return save()
  } })
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.locator('.preview-card').getByText('结果待核实', { exact: true }).waitFor()
  await page.getByRole('button', { name: '重试保存', exact: true }).waitFor({ state: 'visible' })
  await page.getByRole('button', { name: '查询状态', exact: true }).click()
  assert.equal(await page.getByRole('button', { name: '拒绝', exact: true }).count(), 0)
  await page.screenshot({ path: `${outputDir}/uncertain.png`, fullPage: true })
  await page.reload()
  await page.getByRole('button', { name: '会话 1', exact: true }).click()
  await page.getByRole('button', { name: '重试保存', exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: '拒绝', exact: true }).count(), 0)
  await page.getByRole('button', { name: '重试保存', exact: true }).click()
  await expectSaved(page)
  assert.equal(calls.length, 2)
  assert.deepEqual(calls[1], calls[0])
})

test('浏览器：条件变化显示具体提示、检查档案和重新生成入口，同决定可安全重试', async (t) => {
  const { page, calls } = await setup(t, { onConfirm: ({ calls, respond, save }) => {
    if (calls.length === 1) return respond(null, 409, 'AGENT_CONFIRMATION_CONDITIONS_CHANGED')
    return save()
  } })
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.getByRole('alert').filter({ hasText: '健康档案、器械或动作条件已变化' }).waitFor()
  await page.getByRole('link', { name: '检查健康档案与器械', exact: true }).waitFor()
  await page.getByRole('button', { name: '填写重新生成需求', exact: true }).click()
  assert.match(await page.locator('textarea').inputValue(), /重新生成一份训练计划/)
  assert.equal(calls.length, 1, '填写需求不会自动调用模型')
  await page.screenshot({ path: `${outputDir}/conditions-changed.png`, fullPage: true })
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await expectSaved(page)
  assert.deepEqual(calls[1], calls[0])
})

test('浏览器：本地时间过去不擅自标记过期，后端 409 后展示过期并可刷新恢复', async (t) => {
  const { page, calls } = await setup(t, {
    runs: [draft('run-1', 'conv-1', { draftExpiresAt: '2000-01-01T00:00:00Z' })],
    onConfirm: ({ run, respond }) => {
      run.status = 'COMPLETED'
      run.confirmationStatus = 'EXPIRED'
      return respond({ runId: run.runId, status: 'COMPLETED', createdResources: [] }, 409, 'AGENT_DRAFT_EXPIRED')
    },
  })
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.locator('.preview-card').getByText('已过期', { exact: true }).waitFor()
  assert.equal(calls.length, 1)
  await page.reload()
  await page.getByRole('button', { name: '会话 1', exact: true }).click()
  await page.locator('.preview-card').getByText('已过期', { exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: '确认保存', exact: true }).count(), 0)
})

test('浏览器：不同会话的草稿独立提交，切换会话不会丢失未决操作', async (t) => {
  const { page, calls } = await setup(t, {
    runs: [draft(), draft('run-2', 'conv-2')],
    onConfirm: ({ run, route, save }) => run.runId === 'run-1' ? route.abort('timedout') : save(),
  })
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.getByRole('button', { name: '重试保存', exact: true }).waitFor()
  await page.getByRole('button', { name: '会话 2', exact: true }).click()
  await page.getByRole('button', { name: '拒绝', exact: true }).click()
  await page.locator('.preview-card').getByText('已拒绝', { exact: true }).waitFor()
  await page.getByRole('button', { name: '会话 1', exact: true }).click()
  await page.getByRole('button', { name: '重试保存', exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: '拒绝', exact: true }).count(), 0)
  assert.equal(calls.length, 2)
})

test('浏览器：401 自动刷新登录后重放请求仍复用原幂等键', async (t) => {
  const { page, calls } = await setup(t, { onConfirm: ({ calls, respond, save }) => {
    if (calls.length === 1) return respond(null, 401, 'AUTH_TOKEN_EXPIRED')
    return save()
  } })
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await expectSaved(page)
  assert.equal(calls.length, 2)
  assert.deepEqual(calls[1], calls[0])
})

test('浏览器：其他草稿类型维持预览，不能调用训练计划确认接口', async (t) => {
  const { page, calls } = await setup(t, { runs: [draft('run-1', 'conv-1', { draftType: 'MEAL_PLAN' })] })
  await page.getByText('草稿预览不完整，请重新生成后确认。', { exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: '确认保存', exact: true }).count(), 0)
  assert.equal(calls.length, 0)
})

test('浏览器：看到全部三餐后可确认单日饮食计划，刷新恢复已保存', async (t) => {
  const nutrition = { calories: 143, proteinG: 12.6, carbohydrateG: 1.1, fatG: 9.5, fiberG: 0 }
  const mealPlan = {
    name: '2026-11-24 饮食计划', date: '2026-11-24', goal: null,
    meals: ['BREAKFAST', 'LUNCH', 'DINNER'].map((mealType) => ({
      mealType, estimatedNutrition: nutrition,
      items: [{ foodId: 81, foodNameSnapshot: '验收鸡蛋', amount: 100, unit: 'g', estimatedNutrition: nutrition }],
    })),
    totalNutrition: { calories: 429, proteinG: 37.8, carbohydrateG: 3.3, fatG: 28.5, fiberG: 0 },
  }
  const { page, calls } = await setup(t, { runs: [draft('run-meal-plan', 'conv-1', {
    intent: 'MEAL_PLAN', draftType: 'MEAL_PLAN', draft: { mealPlan, warnings: [], assumptions: [] },
  })], savedMealPlan: { id: 42, name: mealPlan.name, date: mealPlan.date, source: 'AGENT', status: 'DRAFT', days: [] } })
  const preview = page.getByRole('region', { name: '单日饮食计划预览' })
  for (const label of ['早餐', '午餐', '晚餐', '全天估算 429 kcal']) await preview.getByText(label, { exact: true }).waitFor()
  assert.equal(await preview.getByText('验收鸡蛋 · 100 g · 143 kcal').count(), 3)
  assert.equal(calls.length, 0)
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await expectSaved(page)
  assert.equal(calls.length, 1)
  assert.deepEqual(calls[0].payload, { draftType: 'MEAL_PLAN', accepted: true })
  assert.equal(await page.getByRole('link', { name: '查看饮食计划 →' }).getAttribute('href'), '/nutrition?tab=meal-plan')
  await page.reload()
  await page.getByRole('button', { name: '会话 1', exact: true }).click()
  await expectSaved(page)
  assert.equal(calls.length, 1)
  await page.getByRole('link', { name: '查看饮食计划 →' }).click()
  await page.getByRole('tab', { name: '饮食计划', selected: true }).waitFor()
  await page.getByText(mealPlan.name, { exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: '激活', exact: true }).count(), 1)
})

test('浏览器：联合草稿显示两份计划，只提交一次确认，刷新后保留两类入口', async (t) => {
  const mealNutrition = { calories: 450, proteinG: 24, carbohydrateG: 52, fatG: 18, fiberG: 5 }
  const mealPlan = {
    name: '训练日三餐', date: '2026-11-23', goal: null,
    meals: ['BREAKFAST', 'LUNCH', 'DINNER'].map((mealType) => ({ mealType, items: [], estimatedNutrition: mealNutrition })),
    totalNutrition: mealNutrition,
  }
  const run = draft('run-joint')
  run.intent = run.draftType = 'WORKOUT_AND_MEAL_PLAN'
  run.draft.mealPlan = mealPlan
  run.draft.workoutMealLink = { date: mealPlan.date, dayType: 'TRAINING_DAY', estimatedMinutes: 30 }
  const { page, calls } = await setup(t, { runs: [run] })
  await page.getByRole('region', { name: '训练计划草稿详情' }).waitFor()
  await page.getByRole('region', { name: '单日饮食计划预览' }).waitFor()
  await page.getByText('2026-11-23 · 训练日（预计 30 分钟）', { exact: true }).waitFor()
  assert.equal(calls.length, 0)
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await expectSaved(page)
  assert.equal(calls.length, 1)
  assert.deepEqual(calls[0].payload, { draftType: 'WORKOUT_AND_MEAL_PLAN', accepted: true })
  const workout = page.getByRole('link', { name: '查看训练计划 →' })
  const meal = page.getByRole('link', { name: '查看饮食计划 →' })
  assert.equal(await workout.getAttribute('href'), '/workout-plan?planId=42')
  assert.equal(await meal.getAttribute('href'), '/nutrition?tab=meal-plan')
  await page.reload()
  await page.getByRole('button', { name: '会话 1', exact: true }).click()
  await expectSaved(page)
  await workout.waitFor()
  await meal.waitFor()
  assert.equal(calls.length, 1)
})

test('浏览器：历史已保存草稿恢复成功，查询接口不含资源 ID 时提供列表入口', async (t) => {
  const { page, calls } = await setup(t, { runs: [draft('run-1', 'conv-1', { status: 'CONFIRMED', confirmationStatus: 'CONFIRMED' })] })
  await expectSaved(page)
  assert.match(await page.getByRole('link', { name: '查看训练计划 →' }).getAttribute('href'), /^\/workout-plan$/)
  assert.equal(calls.length, 0)
})

for (const stream of ['complete', 'interrupted']) {
  test(`浏览器：SSE ${stream} 预览可继续确认，断流时通过 GET 恢复`, async (t) => {
    const { page, calls } = await setup(t, { stream })
    await page.locator('textarea').fill('请调整计划后再生成一份草稿')
    await page.getByRole('button', { name: '发送', exact: true }).click()
    const card = page.locator('.preview-card').nth(1)
    await card.waitFor()
    await card.getByRole('region', { name: '训练计划草稿详情' }).getByText('哑铃划船', { exact: true }).waitFor()
    assert.equal(calls.length, 0, '流式与断流恢复预览都必须先显示详情再确认')
    await card.getByRole('button', { name: '确认保存', exact: true }).click()
    await card.getByText('已保存', { exact: true }).waitFor()
    assert.equal(calls.length, 1)
    assert.equal(calls[0].runId, 'stream-run')
    assert.equal(await page.locator('.preview-card').first().getByRole('button', { name: '确认保存', exact: true }).count(), 1)
  })
}

test('浏览器：确认服务未开放时给出明确提示，保留待确认草稿', async (t) => {
  const { page } = await setup(t, { onConfirm: ({ respond }) => respond(null, 404, 'RESOURCE_NOT_FOUND') })
  await page.getByRole('button', { name: '确认保存', exact: true }).click()
  await page.getByRole('alert').filter({ hasText: '无法访问该草稿的确认服务' }).waitFor()
  await page.locator('.preview-card').getByText('待确认', { exact: true }).last().waitFor()
  assert.equal(await page.getByRole('button', { name: '确认保存', exact: true }).isEnabled(), true)
})

test('浏览器：长计划名称、警告和假设在窄窗口完整换行，卡片没有横向溢出', async (t) => {
  const longDraft = draft()
  longDraft.draft.workoutPlan.name = '4周徒手增肌训练计划（新手）：根据当前器械和身体情况逐步提升训练量'
  longDraft.draft.warnings = [
    '候选动作库本次仅有俯卧撑，计划动作较单一；如后续可增加其他动作，请重新生成更加均衡的训练计划。',
    '徒手训练对增肌负荷有限，建议逐步增加总次数或缩短休息，并根据个人恢复情况调整训练强度。',
    '如肩部或腕部出现疼痛，应停止俯卧撑并咨询专业人士。',
    'targetWeight为0表示无额外负重，不代表器械重量。',
    `候选版本标识：${'exercise_catalog_version_'.repeat(12)}`,
  ]
  longDraft.draft.assumptions = [
    '未指定计划周期，暂按4周安排。',
    '未指定开始日期，按本次确认后的安排执行；如需调整，请在保存前补充说明。',
    `训练上下文说明：${'workout_context_'.repeat(18)}`,
  ]
  const { page } = await setup(t, { runs: [longDraft] })
  for (const width of [1366, 1024, 768, 375]) {
    await page.setViewportSize({ width, height: 1000 })
    const metrics = await page.locator('.preview-card').evaluate((card) => {
      const bounds = card.getBoundingClientRect()
      const blocks = [...card.querySelectorAll('.preview-head, .preview-head > *, .preview-line, .preview-warnings, .preview-warnings > *, .preview-assumptions, .preview-assumptions > *, .preview-actions, .workout-draft-detail, .draft-day, .draft-exercise-metrics, .draft-exercise-metrics > *')]
      return {
        overflow: card.scrollWidth - card.clientWidth,
        width: bounds.width,
        outside: blocks.filter((block) => {
          const rect = block.getBoundingClientRect()
          return rect.left < bounds.left - 1 || rect.right > bounds.right + 1 || block.scrollWidth > block.clientWidth + 1
        }).map((block) => block.className || block.tagName),
      }
    })
    await page.screenshot({ path: `${outputDir}/preview-${width}px.png`, fullPage: true, animations: 'disabled' })
    assert.ok(metrics.overflow <= 1, `${width}px 下卡片横向溢出：${JSON.stringify(metrics)}`)
    assert.deepEqual(metrics.outside, [], `${width}px 下内容超出卡片`)
  }
  await page.screenshot({ path: `${outputDir}/long-preview-wrapped.png`, fullPage: true, animations: 'disabled' })
})
