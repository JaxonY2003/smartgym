import { before, after, test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'

const { chromium } = await import(process.env.SMARTGYM_PLAYWRIGHT_MODULE || 'playwright')
const baseURL = process.env.SMARTGYM_WEB_URL || 'http://127.0.0.1:5173'
const outputDir = process.env.SMARTGYM_BROWSER_OUTPUT || '/tmp/smartgym-equipment-browser'
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64')
let browser
before(async () => {
  await mkdir(outputDir, { recursive: true })
  browser = await chromium.launch({ headless: true, channel: process.env.SMARTGYM_BROWSER_CHANNEL || 'chrome' })
})
after(async () => { await browser?.close() })
const list = (items) => ({ items, page: 1, pageSize: 20, total: items.length, totalPages: items.length ? 1 : 0 })

async function setup(t, options = {}) {
  const context = await browser.newContext({ viewport: { width: 1400, height: 940 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'equipment-test')
    localStorage.setItem('sg_refresh_token', 'equipment-refresh')
  })
  const cover = (id, expired = false) => ({ coverAssetId: id, coverUrl: `${baseURL}/test-images/${expired ? 'expired' : id}.png`, coverUrlExpiresAt: expired ? '2020-01-01T00:00:00Z' : '2099-01-01T00:00:00Z' })
  const state = { uploads: 0, binds: 0, removes: 0, refreshes: 0, imageFailures: 0, unexpected: [], errors: [],
    equipment: { id: 11, name: '验收哑铃', detail: 'FREE_WEIGHT', category: 'FREE_WEIGHT', status: 'ACTIVE', brand: '测试品牌', description: '用于训练',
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
    if (path === '/admin/catalog/EXERCISES') return send(list([]))
    if (path === '/admin/catalog/EQUIPMENT') return send(list([state.equipment]))
    if (path === '/admin/media/images' && method === 'POST') {
      state.uploads++
      assert.ok(req.headers()['content-type'].startsWith('multipart/form-data; boundary='))
      assert.ok(req.postDataBuffer().includes(Buffer.from('EQUIPMENT_COVER')))
      assert.ok(req.postDataBuffer().includes(png))
      if (options.uploadFailsOnce && state.uploads === 1) return fail('STORAGE_UNAVAILABLE', '模拟存储暂不可用')
      return send({ assetId: 101, purpose: 'EQUIPMENT_COVER', contentType: 'image/png', sizeBytes: png.length, width: 1, height: 1,
        previewUrl: `${baseURL}/test-images/101.png`, previewUrlExpiresAt: '2099-01-01T00:00:00Z' })
    }
    if (path === '/admin/catalog/EQUIPMENT/11/cover' && method === 'PUT') {
      state.binds++
      assert.deepEqual(req.postDataJSON(), { assetId: 101 })
      if (options.bindFailsOnce && state.binds === 1) return fail('STORAGE_UNAVAILABLE', '模拟关联暂不可用')
      Object.assign(state.equipment, cover(101))
      return send(cover(101))
    }
    if (path === '/admin/catalog/EQUIPMENT/11/cover' && method === 'DELETE') {
      state.removes++
      Object.assign(state.equipment, { coverAssetId: null, coverUrl: null, coverUrlExpiresAt: null })
      return send(state.equipment)
    }
    if (path === '/equipment/11') {
      state.refreshes++
      return send({ ...state.equipment, ...cover(100) })
    }
    if (path === '/equipment') return send(list([state.equipment]))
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
    await page.goto(`${baseURL}/exercises`)
    await page.getByRole('tab', { name: '健身器械', exact: true }).click()
  } else {
    await page.goto(`${baseURL}/admin/catalog`)
    await page.getByRole('tab', { name: '器械', exact: true }).click()
  }
  await page.getByRole('cell', { name: '验收哑铃', exact: true }).waitFor()
  return { page, state }
}

async function choose(page, name = 'dumbbell.png', mimeType = 'image/png', buffer = png) {
  const dialog = page.getByRole('dialog')
  await dialog.locator('input[type=file]').setInputFiles({ name, mimeType, buffer })
  return dialog
}

test('器械封面：本地预览后保存，刷新恢复，移除恢复占位图', async (t) => {
  const { page, state } = await setup(t)
  await page.getByRole('button', { name: '上传封面', exact: true }).click()
  const dialog = await choose(page)
  await dialog.getByAltText('验收哑铃待上传封面预览').waitFor()
  assert.equal(state.uploads, 0, '选择文件只在本地预览')
  await dialog.getByRole('button', { name: '保存封面', exact: true }).click()
  await page.getByRole('button', { name: '管理封面', exact: true }).waitFor()
  assert.equal(state.uploads, 1)
  assert.equal(state.binds, 1)
  await page.reload()
  await page.getByRole('tab', { name: '器械', exact: true }).click()
  await page.getByRole('button', { name: '管理封面', exact: true }).click()
  const manage = page.getByRole('dialog')
  await manage.getByAltText('验收哑铃封面').waitFor()
  await page.screenshot({ path: `${outputDir}/admin-cover.png`, fullPage: true, animations: 'disabled' })
  await manage.getByRole('button', { name: '移除封面', exact: true }).click()
  await page.getByRole('button', { name: '上传封面', exact: true }).waitFor()
  assert.equal(state.removes, 1)
  await page.getByText('暂无图片', { exact: true }).waitFor()
})

test('器械封面：关联失败保留上传结果，重试不会再次上传', async (t) => {
  const { page, state } = await setup(t, { existing: true, bindFailsOnce: true })
  await page.getByRole('button', { name: '管理封面', exact: true }).click()
  const dialog = await choose(page)
  await dialog.getByRole('button', { name: '保存封面', exact: true }).click()
  await dialog.getByText(/图片已上传，关联未完成/).waitFor()
  assert.equal(state.equipment.coverAssetId, 100)
  await dialog.getByRole('button', { name: '保存封面', exact: true }).click()
  await dialog.waitFor({ state: 'hidden' })
  assert.equal(state.uploads, 1)
  assert.equal(state.binds, 2)
  assert.equal(state.equipment.coverAssetId, 101)
})

test('器械封面：上传失败可以重试，取消不改变原封面', async (t) => {
  const { page, state } = await setup(t, { existing: true, uploadFailsOnce: true })
  await page.getByRole('button', { name: '管理封面', exact: true }).click()
  const dialog = await choose(page)
  await dialog.getByRole('button', { name: '保存封面', exact: true }).click()
  await dialog.getByText('模拟存储暂不可用', { exact: true }).waitFor()
  await dialog.getByRole('button', { name: '保存封面', exact: true }).click()
  await dialog.waitFor({ state: 'hidden' })
  assert.equal(state.uploads, 2)
  assert.equal(state.binds, 1)
  await page.getByRole('button', { name: '管理封面', exact: true }).click()
  await choose(page, 'new.png')
  await page.getByRole('dialog').getByRole('button', { name: '取消', exact: true }).click()
  assert.equal(state.uploads, 2)
  assert.equal(state.equipment.coverAssetId, 101)
})

test('器械封面：前端拒绝非法类型和超大文件', async (t) => {
  const { page, state } = await setup(t)
  await page.getByRole('button', { name: '上传封面', exact: true }).click()
  const dialog = await choose(page, 'bad.gif', 'image/gif')
  await dialog.getByText('请选择 JPEG 或 PNG 图片', { exact: true }).waitFor()
  await choose(page, 'big.png', 'image/png', Buffer.alloc(5 * 1024 * 1024 + 1))
  await dialog.getByText('请选择非空且不超过 5MB 的图片', { exact: true }).waitFor()
  assert.equal(state.uploads, 0)
  assert.equal(await dialog.getByRole('button', { name: '保存封面', exact: true }).isDisabled(), true)
})

test('会员器械：缩略图可放大，无管理按钮', async (t) => {
  const { page } = await setup(t, { member: true, existing: true })
  const image = page.getByAltText('验收哑铃封面')
  await image.waitFor()
  await image.click()
  await page.locator('.el-image-viewer__wrapper').waitFor()
  assert.equal(await page.getByRole('button', { name: '管理封面' }).count(), 0)
  await page.screenshot({ path: `${outputDir}/member-cover-preview.png`, fullPage: true, animations: 'disabled' })
})

test('会员器械：签名过期刷新一次，普通坏图直接占位', async (t) => {
  const { page, state } = await setup(t, { member: true, existing: true, expired: true })
  await page.waitForFunction(() => document.querySelector('img[alt="验收哑铃封面"]')?.getAttribute('src')?.endsWith('/100.png'))
  assert.equal(state.refreshes, 1)
  const broken = await setup(t, { member: true, existing: true, brokenImages: true })
  await broken.page.getByText('图片暂不可用', { exact: true }).waitFor()
  assert.equal(broken.state.refreshes, 0)
})
