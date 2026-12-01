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

const paged = (items) => ({ items, page: 1, pageSize: 20, total: items.length, totalPages: items.length ? 1 : 0 })

const muscleNames = (id) => `肌群${id}`
const equipmentCatalog = [
  { id: 11, name: '验收哑铃', detail: 'FREE_WEIGHT', status: 'ACTIVE', agentPlanEligible: null },
  { id: 12, name: '自重训练', detail: 'BODYWEIGHT', status: 'ACTIVE', agentPlanEligible: null },
]

function exerciseDetail(overrides = {}) {
  return {
    id: 10, name: '验收深蹲', englishName: 'Test Squat', description: '验收用动作描述',
    difficulty: 'BEGINNER', defaultRestSeconds: 90, instructions: null, contraindications: null,
    status: 'ACTIVE', agentPlanEligible: false, reviewReady: false, reviewStatus: 'INCOMPLETE',
    reviewIssues: [{ code: 'MISSING_INSTRUCTIONS', message: '缺少动作执行说明，无法进入审核' }],
    muscles: [{ muscleGroupId: 1, name: muscleNames(1), status: 'ACTIVE', muscleRole: 'PRIMARY' }],
    equipment: [{
      equipmentId: 13, name: '旧拉力器', category: 'MACHINE', status: 'INACTIVE',
      required: true, requiredQuantity: 2,
    }],
    ...overrides,
  }
}

/** 模拟后端完整替换语义：保存接口的返回体就是本次提交的资料 */
function applyInput(base, body) {
  return {
    ...base,
    name: body.name,
    englishName: body.englishName ?? null,
    description: body.description ?? null,
    difficulty: body.difficulty,
    defaultRestSeconds: body.defaultRestSeconds ?? 90,
    instructions: body.instructions ?? null,
    contraindications: body.contraindications ?? null,
    muscles: (body.muscles ?? []).map((item) => ({
      muscleGroupId: item.muscleGroupId, name: muscleNames(item.muscleGroupId),
      status: 'ACTIVE', muscleRole: item.muscleRole,
    })),
    equipment: (body.equipment ?? []).map((item) => ({
      equipmentId: item.equipmentId,
      name: equipmentCatalog.find((option) => option.id === item.equipmentId)?.name ?? '旧拉力器',
      category: equipmentCatalog.find((option) => option.id === item.equipmentId)?.detail ?? 'MACHINE',
      status: 'ACTIVE', required: item.required, requiredQuantity: item.requiredQuantity ?? null,
    })),
  }
}

async function setup(t) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'admin-test-token')
    localStorage.setItem('sg_refresh_token', 'admin-test-refresh')
  })
  const calls = []
  const state = {
    reviewFailure: false,
    exercises: [
      { id: 10, name: '验收深蹲', detail: 'BEGINNER', status: 'ACTIVE', agentPlanEligible: false },
      { id: 11, name: '验收卧推', detail: 'INTERMEDIATE', status: 'ACTIVE', agentPlanEligible: true },
      { id: 12, name: '验收硬拉', detail: 'ADVANCED', status: 'ACTIVE', agentPlanEligible: false },
    ],
  }
  const details = new Map([
    [10, exerciseDetail()],
    [11, exerciseDetail({
      id: 11, name: '验收卧推', instructions: '平躺推起', contraindications: [],
      agentPlanEligible: true, reviewReady: true, reviewStatus: 'ELIGIBLE', reviewIssues: [],
    })],
    [12, exerciseDetail({
      id: 12, name: '验收硬拉', instructions: '屈髋起身', contraindications: ['腰椎间盘突出'],
      agentPlanEligible: false, reviewReady: true, reviewStatus: 'READY_FOR_REVIEW', reviewIssues: [],
    })],
  ])

  await context.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== new URL(baseURL).origin) return route.abort()
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const method = request.method()
    const body = ['PATCH', 'POST', 'PUT'].includes(method) ? request.postDataJSON() : undefined
    calls.push({ method, path, query: url.searchParams, body })
    const send = (data, status = 200) => route.fulfill({ status, json: { success: true, code: 'OK', message: 'success', data } })

    if (path === '/auth/me') return send({ id: 1, account: 'test-admin', displayName: '验收用户', roles: ['ADMIN'], createdAt })
    if (path === '/admin/catalog/EXERCISES') return send(paged(state.exercises))
    if (path === '/admin/catalog/EQUIPMENT') return send({ items: equipmentCatalog, page: 1, pageSize: 100, total: 2, totalPages: 1 })
    if (path === '/admin/catalog/MUSCLES') {
      // 两页数据：第二页的肌群只能按 total 翻页拿到
      const currentPage = Number(url.searchParams.get('page') || 1)
      const all = Array.from({ length: 120 }, (_, index) => ({
        id: index + 1, name: muscleNames(index + 1), detail: 'CHEST', status: 'ACTIVE', agentPlanEligible: null,
      }))
      return send({
        items: currentPage === 1 ? all.slice(0, 100) : all.slice(100),
        page: currentPage, pageSize: 100, total: 120, totalPages: 2,
      })
    }
    if (path === '/admin/exercises' && method === 'POST') {
      const created = applyInput(exerciseDetail({ id: 101 }), body)
      details.set(101, created)
      state.exercises.push({
        id: 101, name: created.name, detail: created.difficulty, status: 'ACTIVE', agentPlanEligible: false,
      })
      return send(created, 201)
    }
    const exerciseMatch = path.match(/^\/admin\/exercises\/(\d+)$/)
    if (exerciseMatch) {
      const id = Number(exerciseMatch[1])
      if (method === 'GET') return send(details.get(id))
      const updated = applyInput(details.get(id), body)
      details.set(id, updated)
      const row = state.exercises.find((item) => item.id === id)
      if (row) row.name = updated.name
      return send(updated)
    }
    const eligibilityMatch = path.match(/^\/admin\/exercises\/(\d+)\/agent-eligibility$/)
    if (eligibilityMatch) {
      const id = Number(eligibilityMatch[1])
      if (state.reviewFailure) {
        return route.fulfill({
          status: 422,
          json: { success: false, code: 'EXERCISE_REVIEW_NOT_READY', message: '动作资料尚未完善，不能通过审核' },
        })
      }
      const updated = {
        ...details.get(id),
        agentPlanEligible: body.eligible,
        reviewStatus: body.eligible ? 'ELIGIBLE' : 'READY_FOR_REVIEW',
      }
      details.set(id, updated)
      const row = state.exercises.find((item) => item.id === id)
      if (row) row.agentPlanEligible = body.eligible
      return send(updated)
    }
    return route.fulfill({ status: 404, json: { success: false, code: 'NO_MOCK', message: '验收未配置此接口' } })
  })

  const result = await context.newPage()
  result.setDefaultTimeout(10000)
  return { page: result, calls, state, details }
}

const detailGets = (calls) => calls
  .filter(({ method, path }) => method === 'GET' && /^\/admin\/exercises\/\d+$/.test(path))
  .map(({ path }) => path)

test('浏览器：动作列表只按列表字段展示审核状态，编辑时才加载详情', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/admin/catalog`)
  const squatRow = page.getByRole('row').filter({ hasText: '验收深蹲' })
  await squatRow.getByText('未审核', { exact: true }).waitFor()
  await page.getByRole('row').filter({ hasText: '验收卧推' }).getByText('已审核', { exact: true }).waitFor()
  // 列表渲染不需要逐行动作详情
  assert.deepEqual(detailGets(calls), [])

  await squatRow.getByRole('button', { name: '编辑资料' }).click()
  const dialog = page.getByRole('dialog', { name: '编辑动作 · 验收深蹲' })
  await dialog.getByText('资料待完善', { exact: true }).waitFor()
  await dialog.getByText('缺少动作执行说明，无法进入审核').waitFor()
  // 详情中已停用的器械关系必须保留并提示，不能静默丢弃
  await dialog.getByText('旧拉力器 · 固定器械（已停用）').waitFor()
  await dialog.getByText('已停用', { exact: true }).waitFor()
  // 资料未完善时不允许提交审核
  assert.ok(await dialog.getByRole('button', { name: '审核通过' }).isDisabled())
  await dialog.getByText('资料尚未完善，暂时不能提交审核。').waitFor()

  assert.deepEqual(detailGets(calls), ['/admin/exercises/10'])
  // 肌群与器械选项都按 total 翻页
  const pages = calls.filter(({ path }) => path === '/admin/catalog/MUSCLES').map(({ query }) => query.get('page'))
  assert.deepEqual(pages.sort(), ['1', '2'])
  assert.deepEqual(calls.filter(({ path }) => path === '/admin/catalog/EQUIPMENT').map(({ query }) => query.get('status')),
    ['ACTIVE'])

  // 从列表直接点「审核通过」也会先校验资料是否完整，不进入审核填写
  await dialog.getByRole('button', { name: '关闭' }).click()
  await dialog.waitFor({ state: 'hidden' })
  await page.getByRole('row').filter({ hasText: '验收深蹲' }).getByRole('button', { name: '审核通过' }).click()
  const blocked = page.getByRole('dialog', { name: '编辑动作 · 验收深蹲' })
  await blocked.getByText('资料尚未完善或已停用，不能提交审核。请先按提示补全资料。').waitFor()
  assert.equal(await blocked.getByLabel('审核说明').count(), 0)
})

test('浏览器：新增动作按完整表单提交，已保存后复用 ID 不再重复创建', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/admin/catalog`)
  await page.getByText('验收深蹲', { exact: true }).waitFor()
  await page.getByRole('button', { name: '新增动作', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增动作' })
  await dialog.getByLabel('动作名称').fill('验收临时动作')
  await dialog.getByLabel('英文名').fill('Temp Move')
  await dialog.getByLabel('动作执行说明').fill('第一步；第二步')

  // 肌群选项按 total 翻了第二页，第二页的肌群也能选到
  await dialog.getByRole('button', { name: '添加肌群' }).click()
  await dialog.getByRole('combobox', { name: '肌群', exact: true }).click()
  await page.keyboard.type(muscleNames(120))
  await page.getByRole('option', { name: muscleNames(120), exact: true }).click()

  // 选择自重器械后必须自动记为必需且不占数量
  await dialog.getByRole('button', { name: '添加器械' }).click()
  await dialog.getByRole('combobox', { name: '器械' }).click()
  await page.getByRole('option', { name: '自重训练 · 自重', exact: true }).click()
  assert.ok(await dialog.getByRole('checkbox', { name: '必需' }).isChecked())
  assert.ok(await dialog.getByLabel('必需数量').isDisabled())

  await dialog.getByRole('button', { name: '保存资料' }).click()
  await page.getByText('资料已保存，需要重新审核').waitFor()

  const created = calls.find(({ method, path }) => method === 'POST' && path === '/admin/exercises')
  assert.equal(created?.body.contraindications, null)
  assert.deepEqual(created?.body.muscles, [{ muscleGroupId: 120, muscleRole: 'PRIMARY' }])
  assert.deepEqual(created?.body.equipment, [{ equipmentId: 12, required: true, requiredQuantity: null }])
  for (const key of ['status', 'agentPlanEligible', 'reviewReady', 'reviewStatus', 'reviewIssues']) {
    assert.equal(key in created.body, false)
  }

  // 已保存的动作再次保存走 PUT，不再 POST
  await dialog.getByText('确认该动作没有已知禁忌条目').click()
  const secondSave = page.waitForResponse((response) =>
    response.request().method() === 'PUT' && response.url().endsWith('/admin/exercises/101'))
  await dialog.getByRole('button', { name: '保存资料' }).click()
  await secondSave
  const updates = calls.filter(({ method, path }) => method === 'PUT' && path === '/admin/exercises/101')
  assert.equal(updates.length, 1)
  assert.deepEqual(updates[0].body.contraindications, [])
  assert.equal(calls.filter(({ method, path }) => method === 'POST' && path === '/admin/exercises').length, 1)
})

test('浏览器：编辑动作按完整替换提交，并提示需要重新审核', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/admin/catalog`)
  await page.getByRole('row').filter({ hasText: '验收深蹲' }).getByRole('button', { name: '编辑资料' }).click()
  const dialog = page.getByRole('dialog', { name: '编辑动作 · 验收深蹲' })
  await dialog.getByLabel('动作名称').fill('验收深蹲改')
  // 有未保存修改时不允许直接审核
  await dialog.getByText('有未保存的修改，保存后才能提交审核。').waitFor()
  await dialog.getByRole('button', { name: '保存资料' }).click()
  await page.getByText('资料已保存，需要重新审核').waitFor()

  const update = calls.find(({ method, path }) => method === 'PUT' && path === '/admin/exercises/10')
  assert.equal(update?.body.name, '验收深蹲改')
  assert.equal(update?.body.contraindications, null)
  assert.deepEqual(update?.body.equipment, [{ equipmentId: 13, required: true, requiredQuantity: 2 }])
  for (const key of ['status', 'agentPlanEligible', 'reviewReady', 'reviewStatus', 'reviewIssues']) {
    assert.equal(key in update.body, false)
  }
  await dialog.getByText('有未保存的修改，保存后才能提交审核。').waitFor({ state: 'hidden' })
  await page.getByRole('row').filter({ hasText: '验收深蹲改' }).waitFor()
})

test('浏览器：审核通过先填写审核说明，成功后详情与列表同步', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/admin/catalog`)
  await page.getByRole('row').filter({ hasText: '验收硬拉' }).getByRole('button', { name: '审核通过' }).click()
  const dialog = page.getByRole('dialog', { name: '编辑动作 · 验收硬拉' })
  await dialog.getByLabel('审核说明').fill('变式可控，适合按组数编排')
  await dialog.getByRole('button', { name: '确认通过审核' }).click()
  await page.getByText('已通过审核').waitFor()

  const review = calls.find(({ method, path }) => method === 'PUT' && path === '/admin/exercises/12/agent-eligibility')
  assert.deepEqual(review?.body, { eligible: true, reason: '变式可控，适合按组数编排' })
  await dialog.getByText('已审核，可进入 AI 候选筛选', { exact: true }).waitFor()
  await dialog.getByRole('button', { name: '关闭' }).click()
  await page.getByRole('row').filter({ hasText: '验收硬拉' }).getByText('已审核', { exact: true }).waitFor()
})

test('浏览器：审核失败展示原因并重新加载详情，不会重复创建动作', async (t) => {
  const { page, calls, state } = await setup(t)
  state.reviewFailure = true
  await page.goto(`${baseURL}/admin/catalog`)
  await page.getByRole('row').filter({ hasText: '验收硬拉' }).getByRole('button', { name: '审核通过' }).click()
  const dialog = page.getByRole('dialog', { name: '编辑动作 · 验收硬拉' })
  await dialog.getByLabel('审核说明').fill('资料已经核对')
  await dialog.getByRole('button', { name: '确认通过审核' }).click()
  await dialog.getByRole('alert').getByText('动作资料尚未完善或已停用，请检查审核提示').waitFor()

  // 表单与已保存 ID 保留，详情重新拉取
  assert.equal(await dialog.getByLabel('动作名称').inputValue(), '验收硬拉')
  assert.deepEqual(detailGets(calls), ['/admin/exercises/12', '/admin/exercises/12'])
  assert.equal(calls.filter(({ method, path }) => method === 'POST' && path === '/admin/exercises').length, 0)
  assert.equal(calls.filter(({ method, path }) => method === 'PUT' && path === '/admin/exercises/12').length, 0)

  // 重试仍然只调用审核接口
  const retry = page.waitForResponse((response) => response.url().endsWith('/agent-eligibility'))
  await dialog.getByRole('button', { name: '确认通过审核' }).click()
  await retry
  assert.equal(calls.filter(({ path }) => path === '/admin/exercises/12/agent-eligibility').length, 2)
})

test('浏览器：撤销审核不需要资料完整', async (t) => {
  const { page, calls } = await setup(t)
  await page.goto(`${baseURL}/admin/catalog`)
  await page.getByRole('row').filter({ hasText: '验收卧推' }).getByRole('button', { name: '撤销审核' }).click()
  const dialog = page.getByRole('dialog', { name: '编辑动作 · 验收卧推' })
  await dialog.getByLabel('审核说明').fill('动作资料需要返工')
  await dialog.getByRole('button', { name: '确认撤销审核' }).click()
  await page.getByText('已撤销审核').waitFor()
  const review = calls.find(({ method, path }) => method === 'PUT' && path === '/admin/exercises/11/agent-eligibility')
  assert.deepEqual(review?.body, { eligible: false, reason: '动作资料需要返工' })
  await dialog.getByText('资料完整，待审核', { exact: true }).waitFor()
})
