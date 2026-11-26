import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import ts from 'typescript'

const source = await readFile(new URL('../src/constants/errorMessages.ts', import.meta.url), 'utf8')
const compiled = ts.transpileModule(source, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext },
}).outputText
const { errorMessageOf } = await import(`data:text/javascript;base64,${Buffer.from(compiled).toString('base64')}`)

// 执行生产错误映射函数，验证 SSE error 和 GET 恢复得到的同一错误码有可读文案。
for (const [code, expected] of [
  ['AGENT_EXECUTION_INTERRUPTED', '本次执行已中断，请重新发送消息'],
  ['AGENT_TASK_PAYLOAD_INVALID', '本次任务无法恢复，请重新发送消息'],
  ['MODEL_QUOTA_EXHAUSTED', '智能服务额度不足，请联系管理员处理'],
  ['AGENT_TOOL_LIMIT_EXCEEDED', '本轮数据查询次数已达上限，请简化问题后重试'],
  ['AGENT_TOOL_EXECUTION_FAILED', '读取个人数据失败，请稍后重试'],
]) {
  test(`${code} 显示对应错误文案`, () => {
    assert.equal(errorMessageOf(code), expected)
  })
}
