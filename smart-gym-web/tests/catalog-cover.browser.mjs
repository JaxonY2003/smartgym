import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const outputDir = process.env.SMARTGYM_BROWSER_OUTPUT || '/tmp/smartgym-catalog-browser'
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64')
let browser
before(async () => {
  await mkdir(outputDir, { recursive: true })
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
})
after(async () => { await browser?.close() })
const list = (items) => ({ items, page: 1, pageSize: 20, total: items.length, totalPages: items.length ? 1 : 0 })

async function setup(t, options = {}) {
  const kind = options.kind || 'EXERCISES'
  const label = kind === 'EXERCISES' ? '动作' : '食物'
  const apiPath = kind === 'EXERCISES' ? '/exercises' : '/foods'
  const purpose = kind === 'EXERCISES' ? 'EXERCISE_COVER' : 'FOOD_COVER' 
  const context = await browser.newContext({ viewport: { width: 1400, height: 940 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'equipment-test')
    localStorage.setItem('sg_refresh_token', 'equipment-refresh')
  })
  const cover = (id, expired = false) => ({ coverAssetId: id, coverUrl: `${baseURL}/test-images/${expired ? 'expired' : id}.png`, coverUrlExpiresAt: expired ? '2020-01-01T00:00:00Z' : '2099-01-01T00:00:00Z' })
  const state = { uploads: 0, binds: 0, removes: 0, refreshes: 0, imageFailures: 0, unexpected: [], errors: [],
    equipment: { id: 11, name: `验收${label}`, detail: kind === 'EXERCISES' ? 'BEGINNER' : 'MANUAL', category: kind === 'FOODS' ? 'VEGETABLE' : 'FREE_WEIGHT', status: 'ACTIVE', brand: '测试品牌', description: '用于训练', difficulty: 'BEGINNER', primaryMuscles: [], equipment: [], contraindications: [], instructions: '测试步骤',
      defaultServingAmount: 100, defaultServingUnit: 'g', nutritionPer100g: { calories: 100, protein: 3, carbohydrate: 10, fat: 2, fiber: null, sugar: null, sodium: null }, allergens: [],
      ...(options.existing ? cover(100, options.expired) : { coverAssetId: null, coverUrl: null, coverUrlExpiresAt: null }) } }
  await context.route('**/*', async (route) => {
    const req = route.request()
    const url = new URL(req.url())
    const send = (data) => route.fulfill({ json: { success: true, code: 'OK', message: 'success', data } })
    const fail = (code, message, status = 503) => route.fulfill({ status, json: { success: false, code, message, data: null } })
    if (url.origin !== new URL(baseURL).origin) { state.unexpected.push(req.url()); return route.abort() }
    if (url.pathname.startsWith('/test-images/')) {
      if (url.pathname.endsWith('expired.png') || options.brokenImages) { state.imageFailures++; return route.fulfill({ status: 403, body: '' }) }
      return route.fulfill({ contentType: 'image/png', body: png })
    }
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const method = req.method()
    if (path === '/auth/me') return send({ id: 1, account: 'test', displayName: '验收用户', roles: [options.member ? 'MEMBER' : 'ADMIN'], createdAt: '2026-11-29T00:00:00Z' })
    if (path === `/admin/catalog/${kind}`) return send(list([state.equipment]))
    if (path.startsWith('/admin/catalog/') && !path.endsWith('/cover')) return send(list([]))
    if (path === '/admin/media/images' && method === 'POST') {
      state.uploads++
      assert.ok(req.headers()['content-type'].startsWith('multipart/form-data; boundary='))
      assert.ok(req.postDataBuffer().includes(Buffer.from(purpose)))
      assert.ok(req.postDataBuffer().includes(png))
      if (options.uploadFailsOnce && state.uploads === 1) return fail('STORAGE_UNAVAILABLE', '模拟存储暂不可用')
      return send({ assetId: 101, purpose, contentType: 'image/png', sizeBytes: png.length, width: 1, height: 1,
        previewUrl: `${baseURL}/test-images/101.png`, previewUrlExpiresAt: '2099-01-01T00:00:00Z' })
    }
    if (path === `/admin/catalog/${kind}/11/cover` && method === 'PUT') {
      state.binds++
      assert.deepEqual(req.postDataJSON(), { assetId: 101 })
      if (options.bindFailsOnce && state.binds === 1) return fail('STORAGE_UNAVAILABLE', '模拟关联暂不可用')
      Object.assign(state.equipment, cover(101))
      return send(cover(101))
    }
    if (path === `/admin/catalog/${kind}/11/cover` && method === 'DELETE') {
      state.removes++
      Object.assign(state.equipment, { coverAssetId: null, coverUrl: null, coverUrlExpiresAt: null })
      return send(state.equipment)
    }
    if (path === `${apiPath}/11`) {
      state.refreshes++
      return send({ ...state.equipment, ...cover(100) })
    }
    if (path === apiPath) return send(list([state.equipment]))
    if (path === '/nutrition/daily-summary') return send(null)
    if (path === '/meal-records') return send(list([]))
    if (path === '/water-records') return send({ items: [], totalMl: 0 })
    if (path === '/exercises' || path === '/muscle-groups') return send(list([]))
    state.unexpected.push(`${method} ${path}`)
    return fail('NO_MOCK', `未模拟 ${path}`, 404)
  })
  const page = await context.newPage()
  page.setDefaultTimeout(10000)
  page.on('pageerror', (error) => state.errors.push(error.message))
  t.after(() => {
    assert.deepEqual(state.unexpected, [], '不应访问模型或真实业务后端')
    assert.deepEqual(state.errors, [], '不应有页面运行时错误')
  })
  if (options.member) {
    await page.goto(`${baseURL}/${kind === 'EXERCISES' ? 'exercises' : 'nutrition'}`)
    if (kind === 'FOODS') await page.getByRole('tab', { name: '食物库', exact: true }).click()
  } else {
    await page.goto(`${baseURL}/admin/catalog`)
    await page.getByRole('tab', { name: label, exact: true }).click()
  }
  await page.getByText(`验收${label}`, { exact: true }).first().waitFor()
  return { page, state }
}

async function choose(page, name = 'dumbbell.png', mimeType = 'image/png', buffer = png) {
  const dialog = page.getByRole('dialog')
  await dialog.locator('input[type=file]').setInputFiles({ name, mimeType, buffer })
  return dialog
}


for (const [kind, label] of [['EXERCISES', '动作'], ['FOODS', '食物']]) {
  test(`${label}封面：上传、刷新恢复、替换失败重试、移除`, async (t) => {
    const { page, state } = await setup(t, { kind })
    await page.getByRole('button', { name: '上传封面', exact: true }).click()
    let dialog = await choose(page)
    await dialog.getByAltText(`验收${label}待上传封面预览`).waitFor()
    assert.equal(state.uploads, 0)
    await dialog.getByRole('button', { name: '保存封面', exact: true }).click()
    await dialog.waitFor({ state: 'hidden' })
    assert.equal(state.uploads, 1); assert.equal(state.binds, 1)
    await page.reload()
    await page.getByRole('tab', { name: label, exact: true }).click()
    await page.getByRole('button', { name: '管理封面', exact: true }).click()
    dialog = page.getByRole('dialog')
    await dialog.getByAltText(`验收${label}封面`).waitFor()
    await page.screenshot({ path: `${outputDir}/${kind.toLowerCase()}-admin.png`, fullPage: true, animations: 'disabled' })
    await dialog.getByRole('button', { name: '移除封面', exact: true }).click()
    await dialog.waitFor({ state: 'hidden' })
    await page.getByRole('button', { name: '上传封面', exact: true }).waitFor()
    assert.equal(state.removes, 1)
    assert.equal(state.equipment.coverAssetId, null)
    const retry = await setup(t, { kind, existing: true, bindFailsOnce: true })
    await retry.page.getByRole('button', { name: '管理封面', exact: true }).click()
    const retryDialog = await choose(retry.page)
    await retryDialog.getByRole('button', { name: '保存封面', exact: true }).click()
    await retryDialog.getByText(/图片已上传，关联未完成/).waitFor()
    assert.equal(retry.state.equipment.coverAssetId, 100)
    await retryDialog.getByRole('button', { name: '保存封面', exact: true }).click()
    await retryDialog.waitFor({ state: 'hidden' })
    assert.equal(retry.state.uploads, 1); assert.equal(retry.state.binds, 2)
  })

  test(`${label}会员端：卡片展示、详情放大，过期链接刷新一次`, async (t) => {
    const { page, state } = await setup(t, { kind, member: true, existing: true, expired: true })
    const card = page.locator(kind === 'EXERCISES' ? '.exercise-card' : '.food-card').first()
    const image = card.getByAltText(`验收${label}封面`)
    await image.waitFor()
    await page.waitForFunction((name) => document.querySelector(`img[alt="${name}封面"]`)?.getAttribute('src')?.endsWith('/100.png'), `验收${label}`)
    assert.equal(state.refreshes, 1)
    await card.click()
    const drawer = page.locator('.el-drawer')
    await drawer.getByAltText(`验收${label}封面`).waitFor()
    // 动作详情重新读取详情；食物详情沿用列表，图片组件负责刷新过期链接。
    await drawer.getByAltText(`验收${label}封面`).click()
    await page.locator('.el-image-viewer__wrapper').waitFor()
    assert.equal(await page.getByRole('button', { name: '管理封面' }).count(), 0)
    await page.screenshot({ path: `${outputDir}/${kind.toLowerCase()}-member.png`, fullPage: true, animations: 'disabled' })
  })

  test(`${label}会员端：缺图或坏图有占位，普通加载失败不循环刷新`, async (t) => {
    const { page, state } = await setup(t, { kind, member: true, existing: true, brokenImages: true })
    await page.getByText('图片暂不可用', { exact: true }).waitFor()
    assert.equal(state.refreshes, 0)
    const empty = await setup(t, { kind, member: true })
    await empty.page.getByText('暂无图片', { exact: true }).waitFor()
  })
}
