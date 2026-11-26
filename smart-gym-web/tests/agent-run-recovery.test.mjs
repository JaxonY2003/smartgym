import { test } from 'node:test'
import assert from 'node:assert/strict'
import { effectScope, reactive } from 'vue'
import { useAgentRunRecovery } from '../src/composables/useAgentRunRecovery.ts'
import { deferred, flushAsync, manualScheduler } from './helpers/recovery-scheduler.mjs'

const run = (status = 'RUNNING', overrides = {}) => ({
  runId: 'run-1', conversationId: 'conv-1', status, draft: null,
  draftType: null, confirmationStatus: 'NOT_REQUIRED', ...overrides,
})
const result = (overrides = {}) => ({
  assistant: { id: 'answer-1', conversationId: 'conv-1', runId: 'run-1', role: 'ASSISTANT', content: '完整回答', ...overrides },
})
const failure = (status) => Object.assign(new Error(`HTTP ${status}`), { status })

function fixture(t, overrides = {}) {
  const clock = manualScheduler()
  const owner = reactive({ ownerId: 7, conversationId: 'conv-1', loggedIn: true })
  const calls = [], reads = [], progress = [], resolved = [], stopped = [], snapshots = []
  const scope = effectScope()
  const recovery = scope.run(() => useAgentRunRecovery({
    scope: () => owner.loggedIn ? { ownerId: owner.ownerId, conversationId: owner.conversationId } : null,
    getRun: async (id, signal) => {
      calls.push({ id, signal, at: clock.scheduler.now() })
      return overrides.getRun ? overrides.getRun(id, signal) : run()
    },
    getMessages: async (value, signal) => {
      reads.push({ run: value, signal })
      return overrides.getMessages ? overrides.getMessages(value, signal) : result()
    },
    onSnapshot: value => { snapshots.push(value); overrides.onSnapshot?.(value) },
    onProgress: (...args) => progress.push(args),
    onResolved: (...args) => resolved.push(args),
    onStopped: (...args) => stopped.push(args),
    maxWaitMs: overrides.maxWaitMs ?? 60_000,
    scheduler: clock.scheduler,
  }))
  t.after(() => scope.stop())
  return { ...clock, ...recovery, owner, calls, reads, progress, resolved, stopped, snapshots, dispose: () => scope.stop() }
}

for (const status of ['COMPLETED', 'WAITING_CONFIRMATION', 'CONFIRMED', 'REJECTED']) {
  test(`RUNNING 自动恢复为 ${status}，读取一次正文后撤销全部定时器`, async (t) => {
    let count = 0
    const c = fixture(t, { getRun: async () => run(++count === 1 ? 'RUNNING' : status) })
    c.start('run-1')
    await flushAsync()
    assert.equal(c.calls.length, 1)
    assert.equal(c.resolved.length, 0)
    await c.advance(1_999)
    assert.equal(c.calls.length, 1)
    await c.advance(1)
    assert.equal(c.resolved[0][0].status, status)
    assert.equal(c.resolved[0][1].assistant.content, '完整回答')
    assert.equal(c.reads.length, 1)
    assert.equal(c.isRecovering('run-1'), false)
    assert.equal(c.pending(), 0)
    await c.advance(60_000)
    assert.equal(c.calls.length, 2)
  })
}

test('FAILED 直接交给页面展示错误，不强制等待不存在的助手正文', async (t) => {
  const c = fixture(t, { getRun: async () => run('FAILED', { errorCode: 'AGENT_EXECUTION_INTERRUPTED' }) })
  c.start('run-1')
  await flushAsync()
  assert.equal(c.resolved[0][0].errorCode, 'AGENT_EXECUTION_INTERRUPTED')
  assert.equal(c.reads.length, 0)
  assert.equal(c.pending(), 0)
})

test('重复注册不增加请求、不重置等待期限；到期可由用户显式重开', async (t) => {
  const pending = deferred()
  const c = fixture(t, { getRun: () => pending.promise, maxWaitMs: 1_000 })
  c.start('run-1')
  c.start('run-1')
  await c.advance(900)
  c.start('run-1')
  assert.equal(c.calls.length, 1)
  await c.advance(100)
  assert.deepEqual(c.stopped, [['run-1', 'timeout']])
  assert.equal(c.calls[0].signal.aborted, true)
  assert.equal(c.pending(), 0)
  c.start('run-1')
  assert.equal(c.calls.length, 2)
  assert.equal(c.isRecovering('run-1'), true)
})

test('GET 没有完成时不会因为轮询间隔到达而重叠查询', async (t) => {
  const pending = deferred()
  const c = fixture(t, { getRun: () => pending.promise })
  c.start('run-1')
  await c.advance(10_000)
  assert.equal(c.calls.length, 1)
  pending.resolve(run())
  await flushAsync()
  await c.advance(1_999)
  assert.equal(c.calls.length, 1)
  await c.advance(1)
  assert.equal(c.calls.length, 2)
})

test('查询间隔逐步从 2 秒增长到 5 秒并保持上限', async (t) => {
  const c = fixture(t)
  c.start('run-1')
  await c.advance(24_000)
  assert.deepEqual(c.calls.map((call) => call.at), [0, 2_000, 5_000, 9_000, 14_000, 19_000, 24_000])
})

for (const status of [408, 429, 500, 503]) {
  test(`HTTP ${status} 短暂失败后重试原 Run 并恢复结果`, async (t) => {
    let count = 0
    const c = fixture(t, { getRun: async () => { if (++count === 1) throw failure(status); return run('COMPLETED') } })
    c.start('run-1')
    await flushAsync()
    assert.ok(c.progress.some(([, phase]) => phase === 'retrying'))
    await c.advance(2_000)
    assert.equal(c.resolved.length, 1)
    assert.deepEqual(c.calls.map((call) => call.id), ['run-1', 'run-1'])
  })
}

test('无响应的网络错误不会立即宣告 Run 失败', async (t) => {
  let count = 0
  const c = fixture(t, { getRun: async () => { if (++count === 1) throw new TypeError('offline'); return run('COMPLETED') } })
  c.start('run-1')
  await c.advance(2_000)
  assert.equal(c.resolved.length, 1)
  assert.equal(c.stopped.length, 0)
})

for (const status of [400, 401, 403, 404, 422]) {
  test(`HTTP ${status} 停止自动查询，保留任务供页面明确提示`, async (t) => {
    const c = fixture(t, { getRun: async () => { throw failure(status) } })
    c.start('run-1')
    await c.advance(10_000)
    assert.deepEqual(c.stopped, [['run-1', 'unavailable']])
    assert.equal(c.calls.length, 1)
    assert.equal(c.pending(), 0)
  })
}

for (const mode of ['missing', 'network']) {
  test(`终态正文 ${mode} 时继续同步，成功前不撤销恢复任务`, async (t) => {
    let count = 0
    const c = fixture(t, {
      getRun: async () => run('WAITING_CONFIRMATION'),
      getMessages: async () => {
        if (++count === 1) {
          if (mode === 'network') throw new TypeError('offline')
          return undefined
        }
        return result()
      },
    })
    c.start('run-1')
    await flushAsync()
    assert.equal(c.isRecovering('run-1'), true)
    assert.equal(c.resolved.length, 0)
    await c.advance(2_000)
    assert.equal(c.reads.length, 2)
    assert.equal(c.resolved.length, 1)
  })
}

for (const [name, overrides] of [
  ['Run ID', { getRun: async () => run('COMPLETED', { runId: 'other' }) }],
  ['会话 ID', { getRun: async () => run('COMPLETED', { conversationId: 'other' }) }],
  ['正文 Run', { getRun: async () => run('COMPLETED'), getMessages: async () => result({ runId: 'other' }) }],
  ['正文会话', { getRun: async () => run('COMPLETED'), getMessages: async () => result({ conversationId: 'other' }) }],
  ['正文角色', { getRun: async () => run('COMPLETED'), getMessages: async () => result({ role: 'USER' }) }],
  ['用户消息', { getRun: async () => run('COMPLETED'), getMessages: async () => ({ ...result(), user: { role: 'USER', runId: 'other', conversationId: 'conv-1' } }) }],
]) {
  test(`${name} 不匹配时禁止应用结果并停止`, async (t) => {
    const c = fixture(t, overrides)
    c.start('run-1')
    await flushAsync()
    assert.equal(c.resolved.length, 0)
    assert.deepEqual(c.stopped, [['run-1', 'unavailable']])
  })
}

for (const change of ['conversation', 'owner', 'logout', 'dispose']) {
  test(`${change} 取消进行中的 GET，迟到响应不再进入页面回调`, async (t) => {
    const pending = deferred()
    const c = fixture(t, { getRun: () => pending.promise })
    c.start('run-1')
    if (change === 'conversation') c.owner.conversationId = 'conv-2'
    if (change === 'owner') c.owner.ownerId = 8
    if (change === 'logout') c.owner.loggedIn = false
    if (change === 'dispose') c.dispose()
    assert.equal(c.calls[0].signal.aborted, true)
    pending.resolve(run('COMPLETED'))
    await c.advance(60_000)
    assert.equal(c.resolved.length, 0)
    assert.equal(c.stopped.length, 0)
    assert.equal(c.pending(), 0)
  })
}

test('结果正文同步过程中切会话也会丢弃迟到响应', async (t) => {
  const pending = deferred()
  const c = fixture(t, { getRun: async () => run('COMPLETED'), getMessages: () => pending.promise })
  c.start('run-1')
  await flushAsync()
  c.owner.conversationId = 'conv-2'
  assert.equal(c.reads[0].signal.aborted, true)
  pending.resolve(result())
  await flushAsync()
  assert.equal(c.resolved.length, 0)
})

test('同一个 runId 停止后重开，旧请求返回不能完成新任务', async (t) => {
  const first = deferred(), second = deferred()
  let count = 0
  const c = fixture(t, { getRun: () => ++count === 1 ? first.promise : second.promise })
  c.start('run-1')
  c.stop('run-1')
  c.start('run-1')
  first.resolve(run('COMPLETED'))
  await flushAsync()
  assert.equal(c.resolved.length, 0)
  assert.equal(c.isRecovering('run-1'), true)
  second.resolve(run('COMPLETED'))
  await flushAsync()
  assert.equal(c.resolved.length, 1)
})

test('截止时间撤销挂起 GET；迟到成功不会把超时提示变成结果', async (t) => {
  const pending = deferred()
  const c = fixture(t, { maxWaitMs: 1_000, getRun: () => pending.promise })
  c.start('run-1')
  await c.advance(1_000)
  pending.resolve(run('COMPLETED'))
  await flushAsync()
  assert.deepEqual(c.stopped, [['run-1', 'timeout']])
  assert.equal(c.resolved.length, 0)
  assert.equal(c.pending(), 0)
})

test('多个 Run 独立恢复，停止其中一个不会影响另一个', async (t) => {
  const c = fixture(t, {
    getRun: async (id) => run('COMPLETED', { runId: id }),
    getMessages: async (value) => result({ runId: value.runId }),
  })
  c.start('run-1')
  c.start('run-2')
  c.stop('run-1')
  await flushAsync()
  assert.deepEqual(c.resolved.map(([value]) => value.runId), ['run-2'])
  assert.equal(c.pending(), 0)
})

test('没有登录上下文时不注册任务，也不创建定时器', async (t) => {
  const c = fixture(t)
  c.owner.loggedIn = false
  assert.equal(c.start('run-1'), false)
  assert.equal(c.start(''), false)
  assert.equal(c.calls.length, 0)
  assert.equal(c.pending(), 0)
})


test('运行中的合法快照先通知页面，再继续轮询；终态交给 onResolved', async t => {
  let count = 0
  const c = fixture(t, { getRun: async () => run(++count === 1 ? 'RUNNING' : 'COMPLETED', { toolCalls: [] }) })
  c.start('run-1')
  await flushAsync()
  assert.equal(c.snapshots.length, 1)
  assert.equal(c.snapshots[0].runId, 'run-1')
  await c.advance(2_000)
  assert.equal(c.snapshots.length, 1)
  assert.equal(c.resolved.length, 1)
})

for (const change of ['conversation', 'owner', 'logout', 'dispose']) {
  test(`工具快照：${change} 后的迟到响应不通知页面`, async t => {
    const pending = deferred()
    const c = fixture(t, { getRun: () => pending.promise })
    c.start('run-1')
    if (change === 'conversation') c.owner.conversationId = 'other'
    if (change === 'owner') c.owner.ownerId = 8
    if (change === 'logout') c.owner.loggedIn = false
    if (change === 'dispose') c.dispose()
    pending.resolve(run())
    await flushAsync()
    assert.equal(c.snapshots.length, 0)
  })
}

test('归属不匹配的 GET 不触发工具快照通知', async t => {
  const c = fixture(t, { getRun: async () => run('RUNNING', { conversationId: 'other' }) })
  c.start('run-1')
  await flushAsync()
  assert.equal(c.snapshots.length, 0)
  assert.equal(c.stopped[0][1], 'unavailable')
})

test('快照回调内结束恢复时，不再发送后续进度或安排下一次查询', async t => {
  const c = fixture(t, { onSnapshot: () => c.stop('run-1') })
  c.start('run-1')
  await flushAsync()
  assert.equal(c.snapshots.length, 1)
  assert.deepEqual(c.progress, [['run-1', 'waiting']])
  assert.equal(c.pending(), 0)
})
