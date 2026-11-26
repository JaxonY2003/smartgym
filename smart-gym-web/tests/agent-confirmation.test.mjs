import { test } from 'node:test'
import assert from 'node:assert/strict'
import { useAgentConfirmation } from '../src/composables/useAgentConfirmation.ts'

function run(runId = 'run-1', fields = {}) {
  return {
    runId, conversationId: 'conv-1', status: 'WAITING_CONFIRMATION', intent: 'WORKOUT_PLAN',
    draftType: 'WORKOUT_PLAN', draft: { workoutPlan: { name: '测试计划' }, warnings: [], assumptions: [] },
    steps: [], confirmationStatus: 'PENDING', draftExpiresAt: '2026-12-01T12:00:00+08:00',
    createdAt: '2026-11-17T12:00:00+08:00', ...fields,
  }
}
const success = (runId = 'run-1', status = 'CONFIRMED') => ({
  runId, status, createdResources: status === 'CONFIRMED' ? [{ type: 'WORKOUT_PLAN', id: 42 }] : [],
})
const failure = (code, status = 409) => Object.assign(new Error(code), { code, status })
function deferred() {
  let resolve, reject
  const promise = new Promise((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
function fixture(overrides = {}, cache = new Map(), user = 7) {
  const calls = []
  const gets = []
  let keys = 0
  const storage = {
    getItem: (key) => cache.get(key) ?? null,
    setItem: (key, value) => cache.set(key, value),
    removeItem: (key) => cache.delete(key),
  }
  const controller = useAgentConfirmation({
    newKey: () => `key-${++keys}`,
    storageKey: (runId) => `user:${user}:${runId}`,
    storage,
    ...overrides,
    confirm: async (...args) => {
      calls.push(structuredClone(args))
      return overrides.confirm ? overrides.confirm(...args) : success(args[0], args[1].accepted ? 'CONFIRMED' : 'REJECTED')
    },
    getRun: async (runId) => {
      gets.push(runId)
      return overrides.getRun ? overrides.getRun(runId) : run(runId)
    },
  })
  return { ...controller, calls, gets, cache }
}

test('确认保存返回资源，清理未决缓存；重复点击不再 POST', async () => {
  const c = fixture()
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.stateFor('run-1').outcome, 'CONFIRMED')
  assert.deepEqual(c.stateFor('run-1').createdResources, [{ type: 'WORKOUT_PLAN', id: 42 }])
  assert.equal(c.cache.size, 0)
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  await c.submit('run-1', 'WORKOUT_PLAN', false)
  assert.equal(c.calls.length, 1)
})

test('拒绝不会生成资源', async () => {
  const c = fixture()
  await c.submit('run-1', 'WORKOUT_PLAN', false)
  assert.equal(c.stateFor('run-1').outcome, 'REJECTED')
  assert.deepEqual(c.stateFor('run-1').createdResources, [])
})

test('终态采用响应 status，不按 attempted accepted 猜测', async () => {
  const c = fixture({ confirm: async () => success('run-1', 'REJECTED') })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.stateFor('run-1').outcome, 'REJECTED')
})

test('连续点击及相反决定在提交中均只产生一次请求，且发出前已有恢复缓存', async () => {
  const pending = deferred()
  const c = fixture({ confirm: () => pending.promise })
  const first = c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.cache.size, 1)
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  await c.submit('run-1', 'WORKOUT_PLAN', false)
  assert.equal(c.calls.length, 1)
  pending.resolve(success())
  await first
})

test('不同 Run 可以同时提交，不受全局 loading 阻塞', async () => {
  const pending = deferred()
  const c = fixture({ confirm: (id) => id === 'run-1' ? pending.promise : Promise.resolve(success(id, 'REJECTED')) })
  const first = c.submit('run-1', 'WORKOUT_PLAN', true)
  await c.submit('run-2', 'WORKOUT_PLAN', false)
  assert.equal(c.stateFor('run-1').phase, 'submitting')
  assert.equal(c.stateFor('run-2').outcome, 'REJECTED')
  pending.resolve(success())
  await first
})

test('超时但服务端已提交：GET 确认成功，不再次 POST；没有臆造资源 ID', async () => {
  const c = fixture({
    confirm: async () => { throw failure('NETWORK_ERROR', undefined) },
    getRun: async () => run('run-1', { status: 'CONFIRMED', confirmationStatus: 'CONFIRMED' }),
  })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.stateFor('run-1').outcome, 'CONFIRMED')
  assert.deepEqual(c.stateFor('run-1').createdResources, [])
  assert.equal(c.calls.length, 1)
  assert.equal(c.gets.length, 1)
  assert.equal(c.cache.size, 0)
})

test('超时后 GET 仍 PENDING 不解除原操作；查询后重试复用原键与完整请求', async () => {
  let count = 0
  const c = fixture({ confirm: async () => {
    if (++count === 1) throw failure('NETWORK_ERROR', undefined)
    return success()
  } })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.stateFor('run-1').phase, 'uncertain')
  assert.equal(c.stateFor('run-1').unresolved, true)
  await c.queryStatus('run-1')
  await c.submit('run-1', 'WORKOUT_PLAN', false)
  assert.equal(c.calls.length, 1)
  await c.retry('run-1')
  assert.deepEqual(c.calls[1], c.calls[0])
  assert.equal(c.stateFor('run-1').outcome, 'CONFIRMED')
})

test('拒绝请求超时后，重试仍为 accepted=false 且使用原键', async () => {
  let count = 0
  const c = fixture({ confirm: async () => {
    if (++count === 1) throw failure('NETWORK_ERROR', undefined)
    return success('run-1', 'REJECTED')
  } })
  await c.submit('run-1', 'WORKOUT_PLAN', false)
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  await c.retry('run-1')
  assert.equal(c.calls.length, 2)
  assert.deepEqual(c.calls[1], c.calls[0])
  assert.equal(c.calls[1][1].accepted, false)
})

test('POST 和 GET 均断网保留未决操作；恢复网络后可查询终态', async () => {
  let online = false
  const c = fixture({
    confirm: async () => { throw failure('NETWORK_ERROR', undefined) },
    getRun: async () => {
      if (!online) throw failure('NETWORK_ERROR', undefined)
      return run('run-1', { status: 'REJECTED', confirmationStatus: 'REJECTED' })
    },
  })
  await c.submit('run-1', 'WORKOUT_PLAN', false)
  assert.equal(c.stateFor('run-1').unresolved, true)
  assert.equal(c.cache.size, 1)
  online = true
  await c.queryStatus('run-1')
  assert.equal(c.stateFor('run-1').outcome, 'REJECTED')
  assert.equal(c.cache.size, 0)
})

test('刷新页面恢复未决请求，PENDING 不能解锁相反决定，重试复用缓存键', async () => {
  const cache = new Map()
  const c1 = fixture({ confirm: async () => { throw failure('NETWORK_ERROR', undefined) } }, cache)
  await c1.submit('run-1', 'WORKOUT_PLAN', true)
  const c2 = fixture({}, cache)
  c2.observe(run())
  assert.equal(c2.stateFor('run-1').unresolved, true)
  await c2.submit('run-1', 'WORKOUT_PLAN', false)
  assert.equal(c2.calls.length, 0)
  await c2.retry('run-1')
  assert.deepEqual(c2.calls[0], c1.calls[0])
})

test('同一设备不同用户不恢复彼此的未决决定', async () => {
  const cache = new Map()
  const c1 = fixture({ confirm: async () => { throw failure('NETWORK_ERROR', undefined) } }, cache, 7)
  await c1.submit('run-1', 'WORKOUT_PLAN', true)
  const c2 = fixture({}, cache, 8)
  assert.equal(c2.stateFor('run-1').unresolved, false)
  assert.equal(c2.stateFor('run-1').attempt, undefined)
})

test('缓存仅保存决定与键，不含草稿、健康档案和认证令牌', async () => {
  const pending = deferred()
  const c = fixture({ confirm: () => pending.promise })
  const request = c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.deepEqual(JSON.parse([...c.cache.values()][0]), {
    key: 'key-1', payload: { accepted: true, draftType: 'WORKOUT_PLAN' },
  })
  pending.resolve(success())
  await request
})

test('健康/目录条件变化为明确失败；恢复条件后同决定仍复用原键', async () => {
  let valid = false
  const c = fixture({ confirm: async () => {
    if (!valid) throw failure('AGENT_CONFIRMATION_CONDITIONS_CHANGED')
    return success()
  } })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.stateFor('run-1').phase, 'idle')
  assert.equal(c.stateFor('run-1').unresolved, false)
  assert.equal(c.stateFor('run-1').errorCode, 'AGENT_CONFIRMATION_CONDITIONS_CHANGED')
  assert.equal(c.gets.length, 0)
  assert.equal(c.cache.size, 0)
  valid = true
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.deepEqual(c.calls[1], c.calls[0])
})

test('明确回滚后可改为拒绝，改决定必须新建键', async () => {
  const c = fixture({ confirm: async (id, payload) => {
    if (payload.accepted) throw failure('AGENT_CONFIRMATION_CONDITIONS_CHANGED')
    return success(id, 'REJECTED')
  } })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  await c.submit('run-1', 'WORKOUT_PLAN', false)
  assert.notEqual(c.calls[0][2], c.calls[1][2])
  assert.equal(c.stateFor('run-1').outcome, 'REJECTED')
})

test('服务端明确过期可从 409 直接恢复；EXPIRED 不当作 Run status', async () => {
  const c = fixture({ confirm: async () => { throw failure('AGENT_DRAFT_EXPIRED') } })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.stateFor('run-1').outcome, 'EXPIRED')
  assert.equal(c.cache.size, 0)
  const restored = fixture()
  restored.observe(run('run-2', { status: 'COMPLETED', confirmationStatus: 'EXPIRED' }))
  assert.equal(restored.stateFor('run-2').outcome, 'EXPIRED')
})

test('客户端时间过去或格式不正确，不能推断已过期或阻止服务端确认', async () => {
  for (const draftExpiresAt of ['2000-01-01T00:00:00Z', 'invalid-date']) {
    const c = fixture()
    c.observe(run('run-1', { draftExpiresAt }))
    await c.submit('run-1', 'WORKOUT_PLAN', true)
    assert.equal(c.stateFor('run-1').outcome, 'CONFIRMED')
  }
})

for (const [status, confirmationStatus, expected] of [
  ['CONFIRMED', 'CONFIRMED', 'CONFIRMED'],
  ['REJECTED', 'REJECTED', 'REJECTED'],
  ['COMPLETED', 'EXPIRED', 'EXPIRED'],
]) {
  test(`历史恢复 ${status}/${confirmationStatus}：展示 ${expected}，禁用重复提交`, async () => {
    const c = fixture()
    c.observe(run('run-1', { status, confirmationStatus }))
    await c.submit('run-1', 'WORKOUT_PLAN', true)
    assert.equal(c.stateFor('run-1').outcome, expected)
    assert.equal(c.calls.length, 0)
  })
}

test('晚到的历史 PENDING 不覆盖已保存状态和本次响应的资源 ID', async () => {
  const c = fixture()
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  c.observe(run())
  assert.equal(c.stateFor('run-1').outcome, 'CONFIRMED')
  assert.equal(c.stateFor('run-1').createdResources[0].id, 42)
})

test('查询期间读到其他页面的终态，迟到的 POST 失败不能回退状态', async () => {
  const pending = deferred()
  const c = fixture({ confirm: () => pending.promise })
  const first = c.submit('run-1', 'WORKOUT_PLAN', true)
  c.observe(run('run-1', { status: 'CONFIRMED', confirmationStatus: 'CONFIRMED' }))
  pending.reject(failure('NETWORK_ERROR', undefined))
  await first
  assert.equal(c.stateFor('run-1').outcome, 'CONFIRMED')
  assert.equal(c.stateFor('run-1').errorCode, undefined)
  assert.equal(c.cache.size, 0)
})

test('决策冲突通过 GET 恢复真实拒绝结果，不展示误导性保存成功', async () => {
  const c = fixture({
    confirm: async () => { throw failure('AGENT_CONFIRMATION_CONFLICT') },
    getRun: async () => run('run-1', { status: 'REJECTED', confirmationStatus: 'REJECTED' }),
  })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.stateFor('run-1').outcome, 'REJECTED')
})

for (const [code, status] of [['INTERNAL_ERROR', 500], ['IDEMPOTENCY_IN_PROGRESS', 409], ['IDEMPOTENCY_KEY_REUSED', 409]]) {
  test(`${code} 不能当作明确未保存；GET PENDING 时继续保留原操作`, async () => {
    const c = fixture({ confirm: async () => { throw failure(code, status) } })
    await c.submit('run-1', 'WORKOUT_PLAN', true)
    assert.equal(c.gets.length, 1)
    assert.equal(c.stateFor('run-1').unresolved, true)
    await c.submit('run-1', 'WORKOUT_PLAN', false)
    assert.equal(c.calls.length, 1)
  })
}

for (const [code, status] of [['INVALID_REQUEST', 400], ['RESOURCE_NOT_FOUND', 404], ['HTTP_404', 404]]) {
  test(`${code} 明确失败可见且不制造成功状态`, async () => {
    const c = fixture({ confirm: async () => { throw failure(code, status) } })
    await c.submit('run-1', 'WORKOUT_PLAN', true)
    assert.equal(c.stateFor('run-1').outcome, undefined)
    assert.equal(c.stateFor('run-1').phase, 'idle')
    assert.equal(c.stateFor('run-1').errorCode, code)
    assert.equal(c.cache.size, 0)
  })
}

test('联合计划一次确认，保存两类资源并阻止重复提交', async () => {
  const createdResources = [{ type: 'WORKOUT_PLAN', id: 42 }, { type: 'MEAL_PLAN', id: 78 }]
  const c = fixture({ confirm: async (runId) => ({ runId, status: 'CONFIRMED', createdResources }) })
  await c.submit('run-1', 'WORKOUT_AND_MEAL_PLAN', true)
  await c.submit('run-1', 'WORKOUT_AND_MEAL_PLAN', true)
  assert.deepEqual(c.calls, [['run-1', { accepted: true, draftType: 'WORKOUT_AND_MEAL_PLAN' }, 'key-1']])
  assert.deepEqual(c.stateFor('run-1').createdResources, createdResources)
  assert.equal(c.stateFor('run-1').outcome, 'CONFIRMED')
})

test('确认响应不完整或返回别的 Run 时先 GET，不能标记已保存', async () => {
  for (const response of [success('wrong-run'), { runId: 'run-1', status: 'COMPLETED', createdResources: [] }, { runId: 'run-1', status: 'CONFIRMED' }]) {
    const c = fixture({ confirm: async () => response })
    await c.submit('run-1', 'WORKOUT_PLAN', true)
    assert.equal(c.stateFor('run-1').outcome, undefined)
    assert.equal(c.stateFor('run-1').unresolved, true)
    assert.equal(c.gets.length, 1)
  }
})

test('GET 返回其他 Run 不污染本卡片结果', async () => {
  const c = fixture({
    confirm: async () => { throw failure('NETWORK_ERROR', undefined) },
    getRun: async () => run('run-2', { status: 'CONFIRMED', confirmationStatus: 'CONFIRMED' }),
  })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.stateFor('run-1').outcome, undefined)
  assert.equal(c.stateFor('run-1').unresolved, true)
})

test('只读存储或不可用的 sessionStorage 不影响本页面提交', async () => {
  const brokenStorage = { getItem() { throw new Error('denied') }, setItem() { throw new Error('denied') }, removeItem() { throw new Error('denied') } }
  const c = fixture({ storage: brokenStorage })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.stateFor('run-1').outcome, 'CONFIRMED')
})

test('损坏/带未知请求字段的缓存不参与恢复', () => {
  for (const value of ['bad-json', JSON.stringify({ key: 'key-1', payload: { accepted: true, draftType: 'WORKOUT_PLAN', comment: 'different payload' } })]) {
    const cache = new Map([['user:7:run-1', value]])
    const c = fixture({}, cache)
    assert.equal(c.stateFor('run-1').attempt, undefined)
  }
})

test('非待确认 Run 不接受新决定', async () => {
  const c = fixture()
  c.observe(run('run-1', { status: 'FAILED', confirmationStatus: 'NOT_REQUIRED' }))
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.calls.length, 0)
})

test('原请求未决时，重试的 404 不能证明原请求已停止或解锁相反决定', async () => {
  let count = 0
  const c = fixture({ confirm: async () => {
    throw ++count === 1 ? failure('NETWORK_ERROR', undefined) : failure('HTTP_404', 404)
  } })
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  await c.retry('run-1')
  assert.equal(c.stateFor('run-1').unresolved, true)
  assert.equal(c.gets.length, 2)
  await c.submit('run-1', 'WORKOUT_PLAN', false)
  assert.equal(c.calls.length, 2)
})

test('查询状态期间不能重复查询或同时提交新的决定', async () => {
  const pending = deferred()
  const c = fixture({ getRun: () => pending.promise })
  const first = c.queryStatus('run-1')
  await c.queryStatus('run-1')
  await c.submit('run-1', 'WORKOUT_PLAN', true)
  assert.equal(c.gets.length, 1)
  assert.equal(c.calls.length, 0)
  pending.resolve(run())
  await first
  assert.equal(c.stateFor('run-1').phase, 'idle')
})


for (const draftType of ['MEAL_RECORD', 'MEAL_PLAN']) {
test(`${draftType} 确认刷新后沿用原决定和原幂等键`, async () => {
  const pending = (id) => run(id, { draftType, intent: draftType })
  const first = fixture({ getRun: async (id) => pending(id), confirm: async () => {
    throw failure('NETWORK_ERROR', undefined)
  } })
  await first.submit('run-meal', draftType, true)
  const resumed = fixture({ getRun: async (id) => pending(id), confirm: async (id) => ({
    runId: id, status: 'CONFIRMED', createdResources: [{ type: draftType, id: 42 }],
  }) }, first.cache)
  assert.equal(resumed.stateFor('run-meal').unresolved, true)
  await resumed.submit('run-meal', draftType, false)
  assert.equal(resumed.calls.length, 0)
  await resumed.retry('run-meal')
  assert.deepEqual(resumed.calls, first.calls)
  assert.deepEqual(resumed.stateFor('run-meal').createdResources, [{ type: draftType, id: 42 }])
})
}
