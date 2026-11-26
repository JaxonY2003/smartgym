import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { parse, compileScript } from 'vue/compiler-sfc'
import ts from 'typescript'
import * as vue from 'vue'
import * as dictionaries from '../src/constants/dictionaries.ts'
import { workoutDraft, exerciseNames } from './fixtures/workout-draft.mjs'
import { flushAsync } from './helpers/recovery-scheduler.mjs'

// 编译真实 SFC 的 setup 和模板，以 Vue 自定义渲染器检查实际文本和异步生命周期。
const { descriptor } = parse(await readFile(new URL('../src/components/WorkoutPlanDraftPreview.vue', import.meta.url), 'utf8'))
const script = compileScript(descriptor, { id: 'workout-draft-preview-test', inlineTemplate: true })
const compiled = ts.transpileModule(script.content, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText
const renderer = vue.createRenderer({
  createElement: (tag) => ({ tag, children: [], props: {}, text: '' }),
  createText: (text) => ({ tag: 'text', text }),
  createComment: () => ({ tag: 'comment', text: '' }),
  insert(child, parent, anchor = null) {
    if (child.parent) child.parent.children.splice(child.parent.children.indexOf(child), 1)
    const index = anchor ? parent.children.indexOf(anchor) : -1
    parent.children.splice(index < 0 ? parent.children.length : index, 0, child)
    child.parent = parent
  },
  remove(child) { if (child.parent) child.parent.children.splice(child.parent.children.indexOf(child), 1); child.parent = null },
  setText: (node, text) => { node.text = text },
  setElementText: (node, text) => { node.text = text; node.children = [] },
  patchProp: (node, key, previous, value) => { node.props[key] = value },
  parentNode: (node) => node.parent,
  nextSibling: (node) => node.parent?.children[node.parent.children.indexOf(node) + 1] ?? null,
})
const text = (node) => node.tag === 'comment' ? '' : [node.text || '', ...(node.children || []).map(text)].join(' ')
const find = (node, predicate) => predicate(node) ? node : (node.children || []).map((child) => find(child, predicate)).find(Boolean)
const flush = async () => { await flushAsync(); await vue.nextTick(); await flushAsync() }
const deferred = () => { let resolve; const promise = new Promise((r) => { resolve = r }); return { promise, resolve } }

async function fixture(t, options = {}) {
  const calls = []
  const module = { exports: {} }
  const dependencies = {
    vue, '@/constants/dictionaries': dictionaries,
    '@/api/exercise': { getExercise: async (id, signal) => {
      calls.push({ id, signal })
      return options.getExercise ? options.getExercise(id, signal) : { id, name: exerciseNames[id] ?? `目录动作 ${id}` }
    } },
  }
  new Function('require', 'exports', 'module', compiled)((name) => {
    assert.ok(name in dependencies, `未声明的依赖：${name}`)
    return dependencies[name]
  }, module.exports, module)
  const plan = vue.ref(options.plan ?? workoutDraft())
  const host = { children: [] }
  const app = renderer.createApp({ render: () => vue.h(module.exports.default, { plan: plan.value }) })
  app.mount(host)
  t.after(() => { if (app._instance) app.unmount() })
  await flush()
  return { app, plan, host, calls, text: () => text(host), button: () => find(host, (node) => node.tag === 'button') }
}

test('确认前完整展示目标、日期、全部训练日和动作参数，重复动作只查询一次名称', async (t) => {
  const c = await fixture(t)
  for (const expected of [
    '减脂', '4 周', '3 天', '2026-11-23', '2026-12-20',
    '周一 · 下肢与推力', '周三 · 拉力练习', '周五 · 巩固练习', '预计 40 分钟',
    '徒手深蹲', '跪姿俯卧撑', '哑铃划船', '3 组', '10–12 次', '10 次',
    '0 kg', '2.5 kg', '60 秒', '0 秒', '3-1-1',
    '先热身 5 分钟，训练后放松', '保持躯干稳定，控制下降速度', '每侧完成目标次数',
  ]) assert.ok(c.text().includes(expected), `缺少草稿字段：${expected}`)
  assert.deepEqual(c.calls.map((call) => call.id).sort(), [101, 102, 103])
  assert.equal(c.button(), undefined, '只读预览不能提供自动保存入口')
})

test('名称查询失败仍显示动作编号与完整参数，可以单独重试失败动作', async (t) => {
  let fail = true
  const c = await fixture(t, { getExercise: async (id) => {
    if (id === 101 && fail) throw new Error('catalog unavailable')
    return { id, name: exerciseNames[id] }
  } })
  assert.match(c.text(), /动作 #101（名称暂不可用）/)
  assert.match(c.text(), /10–12 次/)
  assert.match(c.text(), /哑铃划船/)
  fail = false
  await c.button().props.onClick()
  await flush()
  assert.match(c.text(), /徒手深蹲/)
  assert.equal(c.calls.filter((call) => call.id === 101).length, 2)
  assert.equal(c.calls.filter((call) => call.id === 102).length, 1)
  assert.equal(c.calls.filter((call) => call.id === 103).length, 1)
  assert.equal(c.button(), undefined)
})

test('更换草稿会取消旧名称请求，迟到响应不能污染新草稿', async (t) => {
  const pending = deferred()
  const c = await fixture(t, { getExercise: (id) => id === 101 ? pending.promise : Promise.resolve({ id, name: exerciseNames[id] }) })
  const oldCall = c.calls.find((call) => call.id === 101)
  c.plan.value = { name: '新草稿', days: [{ dayOfWeek: 2, title: '新安排', exercises: [{ exerciseId: 104, sets: 5 }] }] }
  await flush()
  assert.equal(oldCall.signal.aborted, true)
  pending.resolve({ id: 101, name: '旧草稿迟到动作' })
  await flush()
  assert.doesNotMatch(c.text(), /旧草稿迟到动作|下肢与推力/)
  assert.match(c.text(), /周二 · 新安排/)
  assert.match(c.text(), /5 组/)
})

test('卸载预览取消全部进行中的名称请求', async (t) => {
  const pending = deferred()
  const c = await fixture(t, { getExercise: () => pending.promise })
  assert.equal(c.calls.length, 3)
  c.app.unmount()
  assert.ok(c.calls.every((call) => call.signal.aborted))
  pending.resolve({ id: 101, name: '卸载后结果' })
  await flush()
  assert.equal(c.host.children.length, 0)
})

test('旧草稿字段缺失时明确显示未指定，不编造重量、次数或节奏', async (t) => {
  const c = await fixture(t, { plan: { name: '旧草稿', days: [{ dayOfWeek: 7, title: '恢复训练', exercises: [{ exerciseId: 101 }] }] } })
  assert.match(c.text(), /周日 · 恢复训练/)
  assert.ok(c.text().split('未指定').length >= 8)
  assert.doesNotMatch(c.text(), /0 kg|60 秒|12 次/)
})

test('名称加载最多并行四次，并能继续处理队列中剩余动作', async (t) => {
  const pending = new Map()
  let active = 0, peak = 0
  const c = await fixture(t, {
    plan: { name: '队列草稿', days: [{ dayOfWeek: 1, title: '训练', exercises: [1, 2, 3, 4, 5, 6].map((exerciseId) => ({ exerciseId })) }] },
    getExercise: (id) => {
      active++; peak = Math.max(peak, active)
      const item = deferred(); pending.set(id, item)
      return item.promise.finally(() => { active-- })
    },
  })
  assert.equal(c.calls.length, 4)
  for (const id of [1, 2, 3, 4]) pending.get(id).resolve({ id, name: `目录动作 ${id}` })
  await flush()
  assert.equal(c.calls.length, 6)
  for (const id of [5, 6]) pending.get(id).resolve({ id, name: `目录动作 ${id}` })
  await flush()
  assert.equal(peak, 4)
  assert.match(c.text(), /目录动作 6/)
  assert.doesNotMatch(c.text(), /正在加载动作名称/)
})
