import { after, before, test } from 'node:test'
import assert from 'node:assert/strict'
const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5179'
const conversationId = `conv_${'e'.repeat(32)}`
const createdAt = '2026-11-27T08:00:00+08:00'
let browser
before(async () => { browser = await chromium.launch({ headless: true, channel: 'chrome' }) })
after(async () => { await browser?.close() })

async function setup(t, { preview = false } = {}) {
  const context = await browser.newContext({ viewport: { width: 1280, height: 1000 } })
  t.after(() => context.close())
  await context.addInitScript(() => { localStorage.setItem('sg_access_token','mock'); localStorage.setItem('sg_refresh_token','mock') })
  const calls = [], messages = [], errors = [], unexpected = []
  const nutrition = { calories: 143, proteinG: 12.6, carbohydrateG: 1.1, fatG: 9.5, fiberG: 0 }
  const portion = '鸡蛋：2个，按食物库「1个 ≈ 50g」估算为 100g；实际大小不同可在确认前告诉我。'
  const run = { runId: 'run-input-test', conversationId, status: preview ? 'WAITING_CONFIRMATION' : 'COMPLETED',
    intent: 'MEAL_RECORD', steps: [], createdAt, content: '请核对份量后确认保存。',
    ...(preview ? { draftType: 'MEAL_RECORD', confirmationStatus: 'PENDING', draftExpiresAt: '2099-01-01T00:00:00Z',
      draft: { mealRecord: { eatenAt: createdAt, mealType: 'BREAKFAST', totalNutrition: nutrition, portionNotes: [portion],
        items: [{ foodId: 1, foodNameSnapshot: '鸡蛋', amount: 100, unit: 'g', estimatedNutrition: nutrition }] } } } : {}) }
  await context.route('**/api/**', async (route) => {
    const req = route.request(), url = new URL(req.url())
    if (!url.pathname.startsWith('/api/v1/')) return route.continue()
    const path = url.pathname.replace('/api/v1',''), method = req.method()
    const respond = data => route.fulfill({ json: { success: true, code: 'OK', data } })
    const conversation = { id: conversationId, title: '早餐记录', status: 'ACTIVE', createdAt }
    if (path === '/auth/me') return respond({ id: 7, account: 'test', displayName: '测试会员', roles: ['MEMBER'] })
    if (path === '/agent/conversations') return respond(method === 'POST' ? conversation : { items: calls.length ? [conversation] : [], page: 1, pageSize: 50, total: calls.length ? 1 : 0, totalPages: 1 })
    if (path === `/agent/conversations/${conversationId}`) return respond(conversation)
    if (path === `/agent/runs/${run.runId}`) return respond(run)
    if (path === `/agent/conversations/${conversationId}/messages`) {
      if (method === 'GET') return respond({ items: messages, total: messages.length, page: 1, pageSize: 50, totalPages: 1 })
      const body = req.postDataJSON(); calls.push(body)
      messages.push({ id: 'msg-user', role: 'USER', content: body.content, conversationId, runId: run.runId, sequenceNo: 1, createdAt },
        { id: 'msg-assistant', role: 'ASSISTANT', content: run.content, conversationId, runId: run.runId, sequenceNo: 2, createdAt })
      const events = [['status', { runId: run.runId, message: '正在搜索食物份量' }]]
      if (preview) events.push(['plan_preview', { runId: run.runId, draftType: 'MEAL_RECORD', draft: run.draft, expiresAt: run.draftExpiresAt, requiresConfirmation: true }])
      events.push(['token', { runId: run.runId, content: run.content }], ['done', { runId: run.runId, messageId: 'msg-assistant', status: run.status }])
      return route.fulfill({ contentType: 'text/event-stream', body: events.map(([event,data]) => `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`).join('') })
    }
    unexpected.push(`${method} ${path}`)
    return route.fulfill({ status: 500, json: { success: false, code: 'UNEXPECTED_REQUEST' } })
  })
  const page = await context.newPage()
  page.setDefaultTimeout(8000)
  page.on('pageerror', e => errors.push(e.message))
  t.after(() => { assert.deepEqual(errors,[]); assert.deepEqual(unexpected,[]) })
  await page.goto(`${baseURL}/agent`)
  try { await page.locator('.input-bar textarea').waitFor() } catch (error) {
    console.error('页面诊断', page.url(), await page.locator('body').innerText(), errors, unexpected)
    throw error
  }
  return { page, calls, portion }
}

test('中文输入法确认 ml 的回车不发送，结束组词后的下一次普通回车才发送', async t => {
  const { page, calls } = await setup(t)
  const input = page.locator('.input-bar textarea')
  await input.fill('牛奶300ml')
  await input.dispatchEvent('compositionstart', { data: 'ml' })
  const during = await input.evaluate(el => el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true, isComposing: true })))
  assert.equal(during, true)
  await input.dispatchEvent('compositionend', { data: 'ml' })
  const trailing = await input.evaluate(el => el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true })))
  assert.equal(trailing, true)
  assert.equal(calls.length, 0)
  assert.equal(await input.inputValue(), '牛奶300ml')
  await page.waitForTimeout(70)
  await input.press('Enter')
  await page.getByText('请核对份量后确认保存。', { exact: true }).waitFor()
  assert.equal(calls.length, 1)
  assert.equal(calls[0].content, '牛奶300ml')
})

test('Shift+Enter 正常换行，发送按钮提交完整内容', async t => {
  const { page, calls } = await setup(t)
  const input = page.locator('.input-bar textarea')
  await input.fill('早餐两个鸡蛋')
  await input.press('Shift+Enter')
  await input.press('m')
  assert.equal(calls.length, 0)
  assert.equal(await input.inputValue(), '早餐两个鸡蛋\nm')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await page.getByText('请核对份量后确认保存。', { exact: true }).waitFor()
  assert.equal(calls[0].content, '早餐两个鸡蛋\nm')
})

test('饮食预览展示两个鸡蛋的换算依据，刷新后仍保留', async t => {
  const { page, calls, portion } = await setup(t, { preview: true })
  await page.locator('.input-bar textarea').fill('今天08:00早餐两个鸡蛋，帮我记录')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await page.getByRole('region', { name: '份量换算依据' }).getByText(portion, { exact: true }).waitFor()
  await page.reload()
  await page.getByText('早餐记录', { exact: true }).click()
  await page.getByRole('region', { name: '份量换算依据' }).getByText(portion, { exact: true }).waitFor()
  assert.equal(calls.length, 1)
  await page.screenshot({ path: '/tmp/smartgym-meal-portions.png', fullPage: true, animations: 'disabled' })
})
