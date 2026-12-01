<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { adminApi, type AdminRun, type AdminRunDetail } from '@/api/admin'
import { formatDateTime, textOf } from '../adminList'

const props = defineProps<{ run: AdminRun }>()
const emit = defineEmits<{ close: [] }>()

const statusLabels: Record<string, string> = {
  RUNNING: '运行中',
  COMPLETED: '已完成',
  WAITING_CONFIRMATION: '待确认',
  CONFIRMED: '已确认',
  REJECTED: '已驳回',
  FAILED: '失败',
  SUCCEEDED: '成功',
}

const detail = ref<AdminRunDetail>()
const loading = ref(false)
const loadError = ref('')
let request: AbortController | undefined

const promptLabel = computed(() => {
  const version = detail.value?.promptVersion
  return version ? `${version.name} / ${version.version}` : '未记录'
})

onMounted(load)
onBeforeUnmount(() => request?.abort())

async function load() {
  request?.abort()
  const controller = new AbortController()
  request = controller
  loading.value = true
  loadError.value = ''
  try {
    const data = await adminApi.run(props.run.runId, controller.signal)
    if (!controller.signal.aborted) detail.value = data
  } catch (failure) {
    if (!controller.signal.aborted) loadError.value = textOf(failure)
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}

function statusClass(value: string) {
  if (value === 'COMPLETED' || value === 'CONFIRMED' || value === 'SUCCEEDED') return 'stamp--ok'
  if (value === 'WAITING_CONFIRMATION') return 'stamp--hold'
  if (value === 'FAILED' || value === 'REJECTED') return 'stamp--signal'
  return 'stamp--wait'
}

function label(value: string) {
  return statusLabels[value] ?? value
}
</script>

<template>
  <el-dialog class="sg-sheet" :model-value="true" title="运行详情" width="min(780px, 96vw)"
    :close-on-click-modal="false" @close="emit('close')">
    <div v-loading="loading" class="run-sheet">
      <p v-if="loadError" class="sheet-error" role="alert">
        运行详情加载失败：{{ loadError }}
        <button type="button" class="text-link" @click="load">重新加载</button>
      </p>

      <template v-if="detail">
        <section class="sheet-section">
          <header class="sheet-section__head">
            <div>
              <p class="sheet-kicker">01 · 概要</p>
              <h3>这一次运行</h3>
            </div>
            <span class="stamp" :class="statusClass(detail.run.status)">{{ label(detail.run.status) }}</span>
          </header>
          <dl class="run-meta">
            <div class="run-meta__wide">
              <dt>Run ID</dt>
              <dd class="run-meta__mono">{{ detail.run.runId }}</dd>
            </div>
            <div>
              <dt>用户</dt>
              <dd>#{{ detail.run.userId }}</dd>
            </div>
            <div>
              <dt>意图</dt>
              <dd>{{ detail.run.intent || '—' }}</dd>
            </div>
            <div>
              <dt>意图分类提示词</dt>
              <dd>{{ promptLabel }}</dd>
            </div>
            <div>
              <dt>模型</dt>
              <dd>{{ detail.run.modelName || '—' }}</dd>
            </div>
            <div>
              <dt>耗时</dt>
              <dd>{{ detail.run.durationMs == null ? '—' : `${detail.run.durationMs} ms` }}</dd>
            </div>
            <div>
              <dt>输入 / 输出 Token</dt>
              <dd>{{ detail.run.inputTokens ?? '—' }} / {{ detail.run.outputTokens ?? '—' }}</dd>
            </div>
            <div>
              <dt>错误码</dt>
              <dd :class="{ 'run-meta__bad': !!detail.run.errorCode }">{{ detail.run.errorCode || '—' }}</dd>
            </div>
            <div>
              <dt>开始</dt>
              <dd>{{ formatDateTime(detail.run.createdAt) }}</dd>
            </div>
          </dl>
        </section>

        <section class="sheet-section">
          <header class="sheet-section__head">
            <div>
              <p class="sheet-kicker">02 · 步骤</p>
              <h3>运行步骤</h3>
            </div>
            <span class="sheet-note">{{ detail.steps.length }} 步</span>
          </header>
          <p v-if="!detail.steps.length" class="sheet-note">这次运行没有记录步骤。</p>
          <table v-else class="run-table">
            <thead>
              <tr>
                <th class="num" scope="col">序号</th>
                <th scope="col">节点</th>
                <th scope="col">状态</th>
                <th class="num" scope="col">耗时 ms</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="step in detail.steps" :key="step.stepNo">
                <td class="num">{{ step.stepNo }}</td>
                <td class="node">{{ step.node }}</td>
                <td><span class="stamp" :class="statusClass(step.status)">{{ label(step.status) }}</span></td>
                <td class="num">{{ step.durationMs ?? '—' }}</td>
              </tr>
            </tbody>
          </table>
        </section>

        <section class="sheet-section">
          <header class="sheet-section__head">
            <div>
              <p class="sheet-kicker">03 · 工具</p>
              <h3>工具调用</h3>
            </div>
            <span class="sheet-note">{{ detail.toolCalls.length }} 次</span>
          </header>
          <p v-if="!detail.toolCalls.length" class="sheet-note">这次运行没有调用工具。</p>
          <table v-else class="run-table">
            <thead>
              <tr>
                <th scope="col">工具</th>
                <th scope="col">状态</th>
                <th class="num" scope="col">耗时 ms</th>
                <th scope="col">开始时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="call in detail.toolCalls" :key="call.toolCallId">
                <td class="node">{{ call.toolName }}</td>
                <td><span class="stamp" :class="statusClass(call.status)">{{ label(call.status) }}</span></td>
                <td class="num">{{ call.durationMs ?? '—' }}</td>
                <td class="time">{{ formatDateTime(call.createdAt) }}</td>
              </tr>
            </tbody>
          </table>
        </section>
      </template>
    </div>
    <template #footer>
      <el-button @click="emit('close')">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.run-sheet {
  display: grid;
  gap: 26px;
  min-height: 72px;
}

.run-meta {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px 22px;
  margin: 0;
  padding: 14px 0 0;
  border-top: 1px solid var(--sg-rule);
}

.run-meta__wide {
  grid-column: 1 / -1;
}

.run-meta dt {
  margin-bottom: 3px;
  color: var(--sg-ink-3);
  font-size: 9.5px;
  letter-spacing: 0.12em;
  text-transform: uppercase;
}

.run-meta dd {
  margin: 0;
  color: var(--sg-ink);
  font-size: 12px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.run-meta__mono {
  font-family: var(--sg-font-display);
  font-size: 13px !important;
  letter-spacing: 0.03em;
}

.run-meta__bad {
  color: var(--sg-signal);
  font-family: var(--sg-font-display);
  font-size: 12.5px !important;
  letter-spacing: 0.02em;
}

.run-table {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
}

.run-table th {
  padding: 0 12px 8px 0;
  border-bottom: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 9px;
  font-weight: 400;
  letter-spacing: 0.12em;
  text-align: left;
  text-transform: uppercase;
}

.run-table td {
  padding: 8px 12px 8px 0;
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-ink);
  font-size: 11.5px;
}

.run-table .num {
  width: 88px;
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-variant-numeric: tabular-nums;
}

.run-table .node {
  overflow-wrap: anywhere;
}

.run-table .time {
  width: 150px;
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.stamp {
  display: inline-block;
  padding: 2px 6px;
  border: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 8.5px;
  letter-spacing: 0.06em;
  line-height: 1.25;
  white-space: nowrap;
  transform: rotate(-1.5deg);
}

.stamp--ok {
  border-color: var(--sg-positive);
  color: var(--sg-positive);
}

.stamp--hold {
  border-color: var(--sg-yellow);
  color: var(--sg-yellow);
}

.stamp--signal {
  border-color: var(--sg-signal);
  color: var(--sg-signal);
}

.stamp--wait {
  border-color: var(--sg-rule-strong);
  color: var(--sg-ink-3);
}

@media (max-width: 640px) {
  .run-meta {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .run-table .num {
    width: 68px;
  }

  .run-table .time {
    width: 96px;
    font-size: 10px;
  }
}
</style>
