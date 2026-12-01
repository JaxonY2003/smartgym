import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import ts from 'typescript'

const code = ts.transpileModule(await readFile(new URL('../src/api/agent.ts', import.meta.url), 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText
function fixture(data) {
  const calls = []
  const module = { exports: {} }
  new Function('require', 'exports', 'module', code)((name) => {
    assert.equal(name, '@/utils/request')
    return { __esModule: true, default: {
      post: async (...args) => { calls.push(args); return { data: { data } } },
      get: async (...args) => { calls.push(args); return { data: { data } } },
    } }
  }, module.exports, module)
  return { api: module.exports, calls }
}

test('评价 API 提交约定字段并返回服务端记录，错误由页面处理', async () => {
  const saved = { messageId: 'msg-test', rating: 4, tags: [], comment: null, createdAt: '2026-11-26T12:00:00Z' }
  const { api, calls } = fixture(saved)
  const controller = new AbortController()
  const payload = { messageId: 'msg-test', rating: 4 }
  assert.equal(await api.submitFeedback('conv-test', payload, { signal: controller.signal }), saved)
  assert.deepEqual(calls[0], ['/agent/conversations/conv-test/feedback', payload, { silent: true, signal: controller.signal }])
})

test('评价核实 API 支持未评价的 null 和取消信号', async () => {
  const { api, calls } = fixture(null)
  const controller = new AbortController()
  assert.equal(await api.getFeedback('conv-test', 'msg-test', { signal: controller.signal }), null)
  assert.deepEqual(calls[0], ['/agent/conversations/conv-test/messages/msg-test/feedback', { silent: true, signal: controller.signal }])
})
