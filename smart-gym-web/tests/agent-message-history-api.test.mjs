import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import ts from 'typescript'

const source = await readFile(new URL('../src/api/agent.ts', import.meta.url), 'utf8')
const code = ts.transpileModule(source, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText
function apiFixture() {
  const calls = []
  const page = { items: [], hasMore: false, nextBeforeSequenceNo: null }
  const module = { exports: {} }
  new Function('require', 'exports', 'module', code)((name) => {
    assert.equal(name, '@/utils/request')
    return { __esModule: true, default: { get: async (path, options) => {
      calls.push({ path, options })
      return { data: { data: page } }
    } } }
  }, module.exports, module)
  return { api: module.exports, calls, page }
}

test('向前加载 API 显式发送 cursor 模式、边界和取消信号', async () => {
  const { api, calls, page } = apiFixture()
  const controller = new AbortController()
  const result = await api.getEarlierMessages('conv-test', { beforeSequenceNo: 351, pageSize: 50 }, { signal: controller.signal })
  assert.equal(result, page)
  assert.equal(calls[0].path, '/agent/conversations/conv-test/messages')
  assert.deepEqual(calls[0].options.params, { pagination: 'cursor', beforeSequenceNo: 351, pageSize: 50 })
  assert.equal(calls[0].options.signal, controller.signal)
  assert.equal(calls[0].options.silent, true)
})

test('原页码 API 保持原参数，Run 恢复不切换查询模式', async () => {
  const { api, calls } = apiFixture()
  await api.getMessages('conv-test', { page: 2, pageSize: 100 })
  assert.deepEqual(calls[0].options.params, { page: 2, pageSize: 100 })
})
