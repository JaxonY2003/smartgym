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

async function setup(t) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } })
  t.after(() => context.close())
  await context.addInitScript(() => {
    localStorage.setItem('sg_access_token', 'admin-test-token')
    localStorage.setItem('sg_refresh_token', 'admin-test-refresh')
  })
  const calls = []
  const state = {
    roleFailure: false,
    users: [
      { id: 1, account: 'root-admin', displayName: '值班管理员', roles: ['ADMIN'], status: 'ACTIVE', createdAt, lastLoginAt: '2026-12-01T10:00:00Z' },
      { id: 7, account: 'sample-member', displayName: '联调会员', roles: ['MEMBER'], status: 'ACTIVE', createdAt, lastLoginAt: null },
      { id: 8, account: 'coach-lin', displayName: '林教练', roles: ['TRAINER'], status: 'ACTIVE', createdAt, lastLoginAt: '2026-11-30T19:05:00Z' },
    ],
  }

  await context.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== new URL(baseURL).origin) return route.abort()
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const path = url.pathname.replace('/api/v1', '')
    const method = request.method()
    const body = ['PATCH', 'POST', 'PUT'].includes(method) ? request.postDataJSON() : undefined
    calls.push({ method, path, query: url.searchParams, body })
    const send = (data) => route.fulfill({ json: { success: true, code: 'OK', message: 'success', data } })
    const fail = (code, message, status = 500) =>
      route.fulfill({ status, json: { success: false, code, message, data: null, traceId: 'trace-test', timestamp: createdAt } })

    if (path === '/auth/me') return send({ id: 1, account: 'root-admin', displayName: '值班管理员', roles: ['ADMIN'], createdAt })
    if (path === '/admin/users') {
      const keyword = url.searchParams.get('keyword') || ''
      const role = url.searchParams.get('role') || ''
      const status = url.searchParams.get('status') || ''
      const items = state.users.filter((user) =>
        (!keyword || user.account.includes(keyword) || user.displayName.includes(keyword))
        && (!role || user.roles.includes(role))
        && (!status || user.status === status))
      return send(paged(items))
    }
    const rolesMatch = path.match(/^\/admin\/users\/(\d+)\/roles$/)
    if (rolesMatch) {
      if (state.roleFailure) return fail('INVALID_REQUEST', '请求参数格式不正确，请检查后重试', 400)
      const user = state.users.find((item) => item.id === Number(rolesMatch[1]))
      user.roles = body.roles
      return send(user)
    }
    const statusMatch = path.match(/^\/admin\/users\/(\d+)\/status$/)
    if (statusMatch) {
      const user = state.users.find((item) => item.id === Number(statusMatch[1]))
      user.status = body.status
      return send(user)
    }
    if (path === '/admin/catalog/EXERCISES') return send(paged([]))
    return send(null)
  })

  return { context, calls, state }
}

test('浏览器：按角色筛选账号，空态可清除筛选', async (t) => {
  const { context, calls } = await setup(t)
  const page = await context.newPage()
  t.after(() => page.close())
  await page.goto(`${baseURL}/admin`)
  await page.getByText('sample-member', { exact: true }).waitFor()

  // 窄宽度下拉的占位文字会盖住 input，点占位文字同样能展开选项
  await page.getByText('全部角色', { exact: true }).click()
  await page.getByRole('option', { name: 'TRAINER', exact: true }).click()
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await page.getByText('coach-lin', { exact: true }).waitFor()

  const usersCall = calls.filter(({ path }) => path === '/admin/users').at(-1)
  assert.equal(usersCall.query.get('role'), 'TRAINER')
  assert.equal(usersCall.query.has('keyword'), false)
  assert.equal(await page.getByText('sample-member', { exact: true }).count(), 0)

  await page.getByRole('textbox', { name: '账号或昵称' }).fill('不存在的人')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await page.getByText('没有符合条件的账号。').waitFor()
  assert.ok(await page.getByRole('button', { name: '清除筛选' }).isVisible())

  await page.getByRole('button', { name: '清除筛选' }).click()
  await page.getByText('sample-member', { exact: true }).waitFor()
  const cleared = calls.filter(({ path }) => path === '/admin/users').at(-1)
  assert.equal(cleared.query.has('keyword'), false)
  assert.equal(cleared.query.has('role'), false)
  assert.equal(cleared.query.has('status'), false)
})

test('浏览器：当前登录账号不能禁用，也不能取消自己的管理员角色', async (t) => {
  const { context, calls } = await setup(t)
  const page = await context.newPage()
  t.after(() => page.close())
  await page.goto(`${baseURL}/admin`)
  await page.getByText('sample-member', { exact: true }).waitFor()

  const selfRow = page.getByRole('row').filter({ hasText: 'root-admin' })
  assert.equal(await selfRow.getByRole('button', { name: '禁用', exact: true }).isDisabled(), true)
  assert.equal(await selfRow.getByText('当前账号', { exact: true }).isVisible(), true)

  await selfRow.getByRole('button', { name: '编辑角色' }).click()
  const dialog = page.getByRole('dialog')
  const roleBox = (name) => dialog.locator('label').filter({ hasText: name }).locator('input[type="checkbox"]')
  await roleBox('ADMIN').waitFor({ state: 'attached' })
  assert.equal(await roleBox('ADMIN').isDisabled(), true)
  assert.equal(await roleBox('TRAINER').isDisabled(), false)

  await dialog.getByRole('button', { name: '取消' }).click()
  await dialog.waitFor({ state: 'hidden' })
  assert.equal(calls.filter(({ path }) => path.includes('/roles')).length, 0)
  assert.equal(calls.filter(({ path }) => path.includes('/status')).length, 0)
})

test('浏览器：角色保存失败时保留弹窗与已选角色', async (t) => {
  const { context, calls, state } = await setup(t)
  const page = await context.newPage()
  t.after(() => page.close())
  state.roleFailure = true
  await page.goto(`${baseURL}/admin`)
  await page.getByText('sample-member', { exact: true }).waitFor()

  await page.getByRole('row').filter({ hasText: 'sample-member' }).getByRole('button', { name: '编辑角色' }).click()
  const dialog = page.getByRole('dialog')
  await dialog.locator('label').filter({ hasText: 'TRAINER' }).click()
  await dialog.getByRole('button', { name: '保存角色' }).click()

  const alert = dialog.getByRole('alert')
  await alert.waitFor()
  assert.equal(await alert.innerText(), '请求参数格式不正确，请检查后重试')
  assert.equal(await dialog.isVisible(), true)
  assert.equal(await dialog.locator('label').filter({ hasText: 'TRAINER' }).locator('input[type="checkbox"]').isChecked(), true)
  assert.deepEqual(calls.find(({ path }) => path === '/admin/users/7/roles')?.body, { roles: ['MEMBER', 'TRAINER'] })

  await dialog.getByRole('button', { name: '取消' }).click()
  await dialog.waitFor({ state: 'hidden' })
})
