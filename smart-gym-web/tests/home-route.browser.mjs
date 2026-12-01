import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
let browser
before(async () => {
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
})
after(async () => { await browser?.close() })

async function setup(t) {
  const context = await browser.newContext({ viewport: { width: 1366, height: 900 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'home-test-token')
    localStorage.setItem('sg_refresh_token', 'home-test-refresh')
  })
  const calls = []
  await context.route('**/api/v1/**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.replace('/api/v1', '')
    calls.push({ method: request.method(), path })
    const send = (data) => route.fulfill({ json: { success: true, code: 'OK', message: 'success', data } })
    if (path === '/auth/me') return send({ id: 7, account: 'home-member', displayName: '验收会员', roles: ['MEMBER'] })
    if (path === '/dashboard/overview') {
      return send({
        date: '2026-12-02',
        todayWorkout: { planId: 42, title: '腿部训练', estimatedMinutes: 45, status: 'NOT_STARTED' },
        nutrition: { caloriesConsumed: 1680, caloriesTarget: 2200, proteinConsumedG: 122, proteinTargetG: 150 },
        weeklyWorkoutCompletionRate: 0.5,
        latestWeightKg: 72.5,
        weightChangeKg7d: -0.6,
        quickQuestions: ['今天训练前应该吃什么？'],
      })
    }
    if (path === '/dashboard/trends') return send({ metric: 'WEIGHT', unit: 'kg', points: [{ date: '2026-11-29', value: 72.5 }] })
    if (path === '/member/profile') {
      return send({ userId: 7, gender: 'MALE', birthDate: '1994-05-18', heightCm: 178, weightKg: 72.5, trainingExperience: 'INTERMEDIATE', weeklyTrainingDays: 4, maxSessionMinutes: 45, goals: ['FAT_LOSS'], updatedAt: '2026-11-28T21:10:00+08:00' })
    }
    if (path === '/workout-plans/today') {
      return send({
        id: 30001, version: 1, name: '减脂四日训练计划', source: 'AGENT', status: 'ACTIVE', goal: 'FAT_LOSS',
        durationWeeks: 4, trainingDaysPerWeek: 4, warnings: [], createdAt: '2026-11-02T10:30:00+08:00',
        days: [{
          id: 30011, dayOfWeek: 3, title: '腿部训练', estimatedMinutes: 45,
          exercises: [{ exerciseId: 201, exerciseName: '高脚杯深蹲', sets: 3, targetReps: '10-12', restSeconds: 90, notes: '膝盖不适时降低下蹲深度' }],
        }],
      })
    }
    if (path === '/workout-sessions') return send({ items: [], page: 1, pageSize: 50, total: 0, totalPages: 0 })
    return send(null)
  })
  const page = await context.newPage()
  page.setDefaultTimeout(10000)
  return { page, calls }
}

test('浏览器：首页固定在 /，导航首页项在根路径高亮', async (t) => {
  const { page } = await setup(t)
  await page.goto(`${baseURL}/`)
  await page.locator('.sg-nav').waitFor()
  assert.equal(new URL(page.url()).pathname, '/')
  assert.equal(await page.locator('.sg-nav__link.is-active').innerText(), '首页')
  assert.equal(await page.title(), '首页 · SmartGym Copilot')
  await page.locator('.hp-page').waitFor()
})

test('浏览器：旧首页地址重定向到 /', async (t) => {
  const { page, calls } = await setup(t)
  for (const legacy of ['/dashboard', '/home-preview']) {
    await page.goto(`${baseURL}${legacy}`)
    await page.locator('.hp-page').waitFor()
    assert.equal(new URL(page.url()).pathname, '/', `${legacy} 应重定向到 /`)
  }
  // 旧首页不再请求自己的实现，渲染的是新首页
  assert.ok(!calls.some(({ path }) => path === '/legacy/dashboard'))
})

test('浏览器：未匹配路由回落到首页而不是 404', async (t) => {
  const { page } = await setup(t)
  await page.goto(`${baseURL}/no-such-page`)
  await page.locator('.hp-page').waitFor()
  assert.equal(new URL(page.url()).pathname, '/')
})

test('浏览器：从其他页面点顶栏首页可回到 /', async (t) => {
  const { page } = await setup(t)
  await page.goto(`${baseURL}/agent`)
  await page.locator('.sg-nav').waitFor()
  assert.equal(await page.locator('.sg-nav__link.is-active').innerText(), 'AI 助理')
  await page.locator('.sg-nav__link', { hasText: '首页' }).click()
  await page.locator('.hp-page').waitFor()
  assert.equal(new URL(page.url()).pathname, '/')
})

test('浏览器：未登录访问首页被送到登录页并带上回跳地址', async (t) => {
  const context = await browser.newContext({ viewport: { width: 1366, height: 900 } })
  t.after(() => context.close())
  const page = await context.newPage()
  await page.goto(`${baseURL}/`)
  await page.waitForURL((url) => url.pathname === '/login')
  assert.equal(new URL(page.url()).searchParams.get('redirect'), '/')
})
