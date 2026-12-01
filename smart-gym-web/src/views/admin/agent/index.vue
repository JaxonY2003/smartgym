<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { adminApi, type AdminRun } from '@/api/admin'
import ConsolePager from '../ConsolePager.vue'
import RunSheet from './RunSheet.vue'
import { formatDateTime, useAdminList } from '../adminList'

const runStatuses = ['RUNNING', 'COMPLETED', 'WAITING_CONFIRMATION', 'CONFIRMED', 'REJECTED', 'FAILED'] as const
const runStatusLabels: Record<string, string> = {
  RUNNING: '运行中',
  COMPLETED: '已完成',
  WAITING_CONFIRMATION: '待确认',
  CONFIRMED: '已确认',
  REJECTED: '已驳回',
  FAILED: '失败',
  SUCCEEDED: '成功',
  PENDING: '待执行',
}

const tab = ref<'runs' | 'tools'>('runs')
const userId = ref('')
const status = ref<string>('')
const from = ref('')
const to = ref('')
const toolName = ref('')
const runId = ref('')

const runList = useAdminList((page, pageSize, signal) => adminApi.runs({
  userId: userId.value.trim() || undefined,
  status: status.value || undefined,
  from: from.value || undefined,
  to: to.value || undefined,
  page,
  pageSize,
}, signal))
const toolList = useAdminList((page, pageSize, signal) => adminApi.tools({
  toolName: toolName.value.trim() || undefined,
  runId: runId.value.trim() || undefined,
  page,
  pageSize,
}, signal))

const { page, rows, total, loading, error, load } = runList
const { page: toolPage, rows: tools, total: toolTotal, loading: toolLoading, error: toolError, load: loadTools } = toolList

const runPageCount = computed(() => Math.max(1, Math.ceil(total.value / runList.pageSize)))
const toolPageCount = computed(() => Math.max(1, Math.ceil(toolTotal.value / runList.pageSize)))
const runsFiltered = computed(() => !!userId.value.trim() || !!status.value || !!from.value || !!to.value)
const toolsFiltered = computed(() => !!toolName.value.trim() || !!runId.value.trim())
const failedOnPage = computed(() => rows.value.filter((row) => row.status === 'FAILED').length)

const opened = ref<AdminRun>()

onMounted(() => load())

function switchTab() {
  if (tab.value === 'tools') loadTools(1)
  else load(1)
}

function statusClass(value: string) {
  if (value === 'COMPLETED' || value === 'CONFIRMED') return 'stamp--ok'
  if (value === 'WAITING_CONFIRMATION') return 'stamp--hold'
  if (value === 'FAILED' || value === 'REJECTED') return 'stamp--signal'
  return 'stamp--wait'
}

function statusLabel(value: string) {
  return runStatusLabels[value] ?? value
}

function clearRunFilters() {
  userId.value = ''
  status.value = ''
  from.value = ''
  to.value = ''
  return load(1)
}

function clearToolFilters() {
  toolName.value = ''
  runId.value = ''
  return loadTools(1)
}
</script>

<template>
  <div class="sg-home sg-console console-page">
    <main class="console-main">
      <header class="console-head">
        <div class="console-head__copy">
          <p class="console-kicker">Agent 运行 · 管理员</p>
          <h1>Agent 日志</h1>
          <p class="console-lede">
            每一次 Agent 运行的追溯记录：谁在什么时候问了什么、模型选了哪些工具、在哪一步停下来。日志只读，不能修改或删除。
          </p>
        </div>
        <dl class="console-figures" aria-label="日志概况">
          <template v-if="tab === 'runs'">
            <div class="console-figure">
              <dt>收录</dt>
              <dd>{{ total }}</dd>
            </div>
            <div class="console-figure">
              <dt>本页</dt>
              <dd>{{ rows.length }}</dd>
            </div>
            <div class="console-figure">
              <dt>本页失败</dt>
              <dd>{{ failedOnPage }}</dd>
            </div>
          </template>
          <template v-else>
            <div class="console-figure">
              <dt>收录</dt>
              <dd>{{ toolTotal }}</dd>
            </div>
            <div class="console-figure">
              <dt>本页</dt>
              <dd>{{ tools.length }}</dd>
            </div>
          </template>
        </dl>
      </header>

      <el-tabs v-model="tab" class="console-tabs" @tab-change="switchTab">
        <el-tab-pane label="运行记录" name="runs" />
        <el-tab-pane label="工具调用" name="tools" />
      </el-tabs>

      <template v-if="tab === 'runs'">
        <header class="section-head">
          <div>
            <p class="section-kicker">运行 · 追溯</p>
            <h2>运行记录</h2>
          </div>
          <span class="section-count">{{ runsFiltered ? `筛选出 ${total} 条` : `共 ${total} 条` }}</span>
        </header>

        <div class="console-toolbar">
          <form class="console-filters" @submit.prevent="load(1)">
            <label class="field">
              <span class="field__label">用户 ID</span>
              <el-input v-model="userId" class="field__input" clearable inputmode="numeric" maxlength="20"
                placeholder="按会员 ID 筛选" aria-label="用户 ID" />
            </label>
            <label class="field">
              <span class="field__label">状态</span>
              <el-select v-model="status" class="field__select" clearable placeholder="全部状态" aria-label="状态">
                <el-option v-for="item in runStatuses" :key="item" :label="statusLabel(item)" :value="item" />
              </el-select>
            </label>
            <label class="field">
              <span class="field__label">起始日（UTC）</span>
              <el-input v-model="from" class="field__date" type="date" aria-label="起始日" />
            </label>
            <label class="field">
              <span class="field__label">结束日（UTC）</span>
              <el-input v-model="to" class="field__date" type="date" aria-label="结束日" />
            </label>
            <button class="btn btn--ink" type="submit">查询</button>
          </form>
          <p class="console-toolbar__note">按运行时段排查：先挑失败或待确认的运行，再打开详情看步骤与工具调用。</p>
        </div>

        <p v-if="error" class="console-error" role="alert">{{ error }}</p>

        <div v-if="loading" class="console-skeleton" aria-busy="true" aria-label="正在加载运行记录">
          <span v-for="n in 6" :key="n" class="console-skeleton__row"></span>
        </div>

        <div v-else-if="!rows.length" class="sheet-state">
          <p class="section-kicker">{{ runsFiltered ? '没有匹配' : '暂无记录' }}</p>
          <h2>{{ runsFiltered ? '没有符合条件的运行记录。' : '还没有 Agent 运行记录。' }}</h2>
          <p v-if="runsFiltered">换一个用户、状态或日期范围再看看，也可以清除筛选回到全部记录。</p>
          <p v-else>会员在聊天里发起一次 Agent 请求后，这里会出现对应记录。</p>
          <button v-if="runsFiltered" type="button" class="btn btn--line" @click="clearRunFilters">清除筛选</button>
        </div>

        <div v-else class="ledger-scroll">
          <table class="ledger">
            <thead>
              <tr>
                <th class="col-run" scope="col">Run ID</th>
                <th class="col-user" scope="col">用户</th>
                <th class="col-intent" scope="col">意图</th>
                <th class="col-status" scope="col">状态</th>
                <th class="col-error" scope="col">错误码</th>
                <th class="col-time" scope="col">开始时间</th>
                <th class="col-ops" scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in rows" :key="row.runId">
                <td class="col-run">
                  <span class="run-id" :title="row.runId">{{ row.runId }}</span>
                </td>
                <td class="col-user">#{{ row.userId }}</td>
                <td class="col-intent"><span class="intent" :title="row.intent ?? ''">{{ row.intent || '—' }}</span></td>
                <td class="col-status">
                  <span class="stamp" :class="statusClass(row.status)">{{ statusLabel(row.status) }}</span>
                </td>
                <td class="col-error">
                  <span v-if="row.errorCode" class="error-code">{{ row.errorCode }}</span>
                  <span v-else class="ledger-no">—</span>
                </td>
                <td class="col-time">{{ formatDateTime(row.createdAt) }}</td>
                <td class="col-ops">
                  <div class="ops">
                    <button type="button" class="text-link" @click="opened = row">查看详情</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <ConsolePager v-if="!loading && rows.length" :page="page" :page-count="runPageCount" @change="load" />
      </template>

      <template v-else>
        <header class="section-head">
          <div>
            <p class="section-kicker">调用 · 明细</p>
            <h2>工具调用</h2>
          </div>
          <span class="section-count">{{ toolsFiltered ? `筛选出 ${toolTotal} 条` : `共 ${toolTotal} 条` }}</span>
        </header>

        <div class="console-toolbar">
          <form class="console-filters" @submit.prevent="loadTools(1)">
            <label class="field">
              <span class="field__label">工具名</span>
              <el-input v-model="toolName" class="field__input" clearable maxlength="128"
                placeholder="按工具名筛选" aria-label="工具名" />
            </label>
            <label class="field">
              <span class="field__label">Run ID</span>
              <el-input v-model="runId" class="field__input" clearable maxlength="64"
                placeholder="按 Run ID 筛选" aria-label="Run ID" />
            </label>
            <button class="btn btn--ink" type="submit">查询</button>
          </form>
          <p class="console-toolbar__note">工具调用按 Run ID 归组，用来确认 Agent 到底查了哪些数据、耗时多少。</p>
        </div>

        <p v-if="toolError" class="console-error" role="alert">{{ toolError }}</p>

        <div v-if="toolLoading" class="console-skeleton" aria-busy="true" aria-label="正在加载工具调用">
          <span v-for="n in 6" :key="n" class="console-skeleton__row"></span>
        </div>

        <div v-else-if="!tools.length" class="sheet-state">
          <p class="section-kicker">{{ toolsFiltered ? '没有匹配' : '暂无记录' }}</p>
          <h2>{{ toolsFiltered ? '没有符合条件的工具调用。' : '还没有工具调用记录。' }}</h2>
          <p v-if="toolsFiltered">换一个工具名或 Run ID 再看看，也可以清除筛选回到全部记录。</p>
          <p v-else>Agent 调用工具（查器械、查历史训练等）后，这里会出现明细。</p>
          <button v-if="toolsFiltered" type="button" class="btn btn--line" @click="clearToolFilters">清除筛选</button>
        </div>

        <div v-else class="ledger-scroll">
          <table class="ledger">
            <thead>
              <tr>
                <th class="col-tool" scope="col">工具名</th>
                <th class="col-run" scope="col">Run ID</th>
                <th class="col-status" scope="col">状态</th>
                <th class="col-duration" scope="col">耗时 ms</th>
                <th class="col-time" scope="col">开始时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in tools" :key="`${row.runId}-${row.toolCallId}`">
                <td class="col-tool"><span class="tool-name">{{ row.toolName }}</span></td>
                <td class="col-run"><span class="run-id" :title="row.runId">{{ row.runId }}</span></td>
                <td class="col-status">
                  <span class="stamp" :class="statusClass(row.status)">{{ statusLabel(row.status) }}</span>
                </td>
                <td class="col-duration">{{ row.durationMs ?? '—' }}</td>
                <td class="col-time">{{ formatDateTime(row.createdAt) }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <ConsolePager v-if="!toolLoading && tools.length" :page="toolPage" :page-count="toolPageCount" @change="loadTools" />
      </template>

      <RunSheet v-if="opened" :run="opened" @close="opened = undefined" />
    </main>
  </div>
</template>

<style scoped>
.console-toolbar__note {
  max-width: 320px;
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 10px;
  line-height: 1.6;
}

.col-run {
  width: 23%;
}

.col-user {
  width: 64px;
}

.col-intent {
  width: 18%;
}

.col-status {
  width: 92px;
}

.col-error {
  width: 13%;
}

.col-time {
  width: 150px;
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.02em;
}

.col-ops {
  width: 84px;
}

.col-tool {
  width: 26%;
}

.col-duration {
  width: 92px;
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.run-id {
  display: block;
  overflow: hidden;
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 11.5px;
  letter-spacing: 0.03em;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.intent {
  display: block;
  overflow: hidden;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tool-name {
  display: block;
  overflow: hidden;
  color: var(--sg-ink);
  font-size: 12px;
  font-weight: 500;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.error-code {
  color: var(--sg-signal);
  font-family: var(--sg-font-display);
  font-size: 11px;
  letter-spacing: 0.02em;
}

.field__date {
  width: 150px;
}

@media (max-width: 1100px) {
  .col-ops {
    width: 76px;
  }
}

@media (max-width: 900px) {
  .col-intent,
  .col-error {
    display: none;
  }

  .ledger {
    min-width: 520px;
  }

  .col-run {
    width: 34%;
  }

  .col-time {
    width: 132px;
  }

  .field__date {
    width: 140px;
  }

  .console-toolbar__note {
    max-width: none;
  }
}

@media (max-width: 640px) {
  .col-user,
  .col-time {
    display: none;
  }

  .ledger {
    min-width: 0;
  }

  .col-run {
    width: auto;
  }

  .col-status {
    width: 84px;
  }

  .col-ops {
    width: 76px;
  }

  .field__date {
    width: 100%;
  }
}
</style>
