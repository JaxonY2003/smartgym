import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import ts from 'typescript'

// 执行生产工具源码；仅替换 Vite 环境变量和认证存储，不复制 SSE/重试实现。
const source = await readFile(new URL('../src/utils/agent-stream.ts', import.meta.url), 'utf8')
const tokenModule = `data:text/javascript,${encodeURIComponent('export const tokenStorage = { getAccessToken: () => "local-test-token" }')}`
const compiled = ts.transpileModule(source.replaceAll('import.meta.env.VITE_API_BASE_URL', '"/api/v1"'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext },
}).outputText.replace("from './token'", `from '${tokenModule}'`)
const { streamAgentMessageWithRetry, streamAgentMessage } = await import(`data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}`)
const request = () => ({ content: '制定训练计划', clientMessageId: 'client-fixed', context: { date: '2026-11-18', timezone: 'Asia/Shanghai' } })
const event = (name, data) => `event: ${name}\ndata: ${JSON.stringify(data)}\n\n`
const stream = (...chunks) => new Response(chunks.join(''), { headers: { 'Content-Type': 'text/event-stream' } })
const reused = () => stream(event('run_reused', { runId: 'run-original', status: 'RUNNING' }))
const consume = (body = request(), handlers = {}, signal = new AbortController().signal) => streamAgentMessageWithRetry('conv-test', body, handlers, signal)

function fetchMock(t, implementation) {
  const calls = []
  t.mock.method(globalThis, 'fetch', async (url, init) => {
    calls.push({ url, ...init })
    return implementation(calls.length, init)
  })
  return calls
}

test('首次网络故障后只重试一次，完整正文/context/ID 和 URL 相同', async (t) => {
  const calls = fetchMock(t, (count) => {
    if (count === 1) throw new TypeError('Failed to fetch')
    return reused()
  })
  const events = []
  const result = await consume(request(), { onRunReused: (e) => events.push(e) })
  assert.equal(result.completed, true)
  assert.equal(calls.length, 2)
  assert.equal(calls[0].body, calls[1].body)
  assert.equal(calls[0].url, '/api/v1/agent/conversations/conv-test/messages')
  assert.equal(calls[1].headers.Authorization, 'Bearer local-test-token')
  assert.deepEqual(events, [{ runId: 'run-original', status: 'RUNNING' }])
})

test('重试前调用方修改请求也不改变已提交的请求快照', async (t) => {
  const body = request()
  const expected = JSON.stringify(body)
  const calls = fetchMock(t, (count) => {
    if (count === 1) {
      body.content = '已修改'
      body.context.date = '2026-11-19'
      body.clientMessageId = 'another-id'
      throw new TypeError('network')
    }
    return reused()
  })
  await consume(body)
  assert.equal(calls[0].body, expected)
  assert.equal(calls[1].body, expected)
})

test('未收到任何 Run 信息便 EOF：重传原请求并接受 run_reused', async (t) => {
  const calls = fetchMock(t, (count) => count === 1 ? stream() : reused())
  assert.equal((await consume()).completed, true)
  assert.equal(calls.length, 2)
  assert.equal(calls[0].body, calls[1].body)
})

test('两次空流后停止，不无限重试', async (t) => {
  const calls = fetchMock(t, () => stream())
  assert.equal((await consume()).completed, false)
  assert.equal(calls.length, 2)
})

test('两次网络错误后抛出，停止重试', async (t) => {
  const calls = fetchMock(t, () => { throw new TypeError('network') })
  await assert.rejects(consume(), TypeError)
  assert.equal(calls.length, 2)
})

for (const [status, code] of [[409, 'AGENT_MESSAGE_ID_REUSED'], [422, 'VALIDATION_ERROR'], [404, 'RESOURCE_NOT_FOUND'], [503, 'AGENT_BUSY']]) {
  test(`HTTP ${status}/${code} 不自动重试`, async (t) => {
    const calls = fetchMock(t, () => new Response(JSON.stringify({ code, message: '测试业务错误' }), { status }))
    await assert.rejects(consume(), (error) => error.code === code)
    assert.equal(calls.length, 1)
  })
}

for (const name of ['status', 'plan_preview']) {
  test(`收到 ${name} 的 runId 后 EOF 交给 GET 恢复，不重新 POST`, async (t) => {
    const calls = fetchMock(t, () => stream(event(name, { runId: 'run-original' })))
    assert.equal((await consume()).completed, false)
    assert.equal(calls.length, 1)
  })
}

test('读取过程中出错但已经收到 runId，不重传 POST', async (t) => {
  let step = 0
  const calls = fetchMock(t, () => new Response(new ReadableStream({
    pull(controller) {
      if (step++ === 0) controller.enqueue(new TextEncoder().encode(event('status', { runId: 'run-original' })))
      else controller.error(new TypeError('reader disconnected'))
    },
  })))
  await assert.rejects(consume(), TypeError)
  assert.equal(calls.length, 1)
})

for (const status of ['RUNNING', 'WAITING_CONFIRMATION', 'COMPLETED', 'CONFIRMED', 'REJECTED', 'FAILED']) {
  test(`run_reused/${status} 正常终结 POST，不伪造 done`, async (t) => {
    const events = []
    const calls = fetchMock(t, () => stream(event('run_reused', { runId: 'run-original', status })))
    const result = await consume(request(), { onRunReused: (e) => events.push(e), onDone: () => assert.fail('不能伪造 done') })
    assert.equal(result.completed, true)
    assert.deepEqual(events, [{ runId: 'run-original', status }])
    assert.equal(calls.length, 1)
  })
}

test('SSE error 为已知终态，不重试失败的模型任务', async (t) => {
  const events = []
  const calls = fetchMock(t, () => stream(event('error', { runId: 'run-original', code: 'MODEL_UNAVAILABLE', message: '测试' })))
  assert.equal((await consume(request(), { onError: (e) => events.push(e) })).completed, true)
  assert.equal(events[0].code, 'MODEL_UNAVAILABLE')
  assert.equal(calls.length, 1)
})

test('正常 token/done 保持已有流式行为', async (t) => {
  const tokens = [], dones = []
  const calls = fetchMock(t, () => stream(event('token', { runId: 'r', content: '你好' }), event('done', { runId: 'r', messageId: 'm', status: 'COMPLETED' })))
  const result = await consume(request(), { onToken: (text) => tokens.push(text), onDone: (e) => dones.push(e) })
  assert.equal(result.completed, true)
  assert.deepEqual(tokens, ['你好'])
  assert.equal(dones[0].messageId, 'm')
  assert.equal(calls.length, 1)
})

test('取消前已 aborted 时不发请求', async (t) => {
  const calls = fetchMock(t, () => assert.fail('不应请求'))
  const controller = new AbortController()
  controller.abort()
  await assert.rejects(consume(request(), {}, controller.signal), { name: 'AbortError' })
  assert.equal(calls.length, 0)
})

test('首个请求被主动取消，不自动重试', async (t) => {
  const controller = new AbortController()
  const calls = fetchMock(t, () => {
    controller.abort()
    throw new DOMException('cancelled', 'AbortError')
  })
  await assert.rejects(consume(request(), {}, controller.signal), { name: 'AbortError' })
  assert.equal(calls.length, 1)
})

test('run_reused 支持 CRLF、多 chunk 和 UTF-8 分片', async (t) => {
  const raw = event('run_reused', { runId: '原任务', status: 'RUNNING' }).replaceAll('\n', '\r\n')
  const bytes = new TextEncoder().encode(raw)
  let offset = 0
  fetchMock(t, () => new Response(new ReadableStream({
    pull(controller) {
      if (offset >= bytes.length) return controller.close()
      controller.enqueue(bytes.slice(offset, offset + 1))
      offset++
    },
  })))
  const events = []
  const result = await streamAgentMessage('conv-test', request(), { onRunReused: (e) => events.push(e) }, new AbortController().signal)
  assert.equal(result.completed, true)
  assert.equal(events[0].runId, '原任务')
})
