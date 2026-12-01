<script setup lang="ts">
// 归档：改版前的后台「Agent 日志」页（Element Plus 表格 + 运行详情弹窗）。
// 现行页面见 views/admin/agent/index.vue，本文件不注册路由、不参与构建。
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { adminApi, type AdminRun, type AdminRunDetail } from '@/api/admin'
import { formatTime, textOf, useAdminList } from './adminList'

const runStatuses = ['RUNNING', 'COMPLETED', 'WAITING_CONFIRMATION', 'CONFIRMED', 'REJECTED', 'FAILED']
const tab = ref<'runs' | 'tools'>('runs')
const userId = ref('')
const status = ref<string>()
const from = ref('')
const to = ref('')
const toolName = ref('')
const runId = ref('')
const runList = useAdminList((page, pageSize, signal) => adminApi.runs({
  userId: userId.value.trim() || undefined, status: status.value, from: from.value || undefined, to: to.value || undefined, page, pageSize,
}, signal))
const toolList = useAdminList((page, pageSize, signal) => adminApi.tools({
  toolName: toolName.value.trim() || undefined, runId: runId.value.trim() || undefined, page, pageSize,
}, signal))
const { page, pageSize, rows, total, loading, error, load } = runList
const { page: toolPage, rows: tools, total: toolTotal, loading: toolLoading, error: toolError, load: loadTools } = toolList
const opened = ref(false)
const description = ref<AdminRunDetail>()
const detailLoading = ref(false)
const detailError = ref('')
let detailRequest: AbortController | undefined

onMounted(() => load())
onBeforeUnmount(() => detailRequest?.abort())

async function show(row: AdminRun) {
  detailRequest?.abort()
  const request = new AbortController()
  detailRequest = request
  description.value = undefined
  detailError.value = ''
  detailLoading.value = true
  opened.value = true
  try {
    const data = await adminApi.run(row.runId, request.signal)
    if (!request.signal.aborted) description.value = data
  } catch (failure) {
    if (!request.signal.aborted) detailError.value = textOf(failure)
  } finally {
    if (!request.signal.aborted) detailLoading.value = false
  }
}
</script>

<template>
  <section class="admin-page" aria-label="Agent 日志">
    <h1>Agent 日志</h1>
    <el-tabs v-model="tab" @tab-change="() => tab === 'tools' ? loadTools(1) : load(1)">
      <el-tab-pane label="运行记录" name="runs" />
      <el-tab-pane label="工具调用" name="tools" />
    </el-tabs>
    <template v-if="tab === 'runs'">
      <el-form inline class="admin-filters" @submit.prevent="load(1)">
        <el-form-item label="用户 ID"><el-input v-model="userId" clearable inputmode="numeric" maxlength="20" /></el-form-item>
        <el-form-item label="状态"><el-select v-model="status" clearable placeholder="全部状态"><el-option v-for="item in runStatuses" :key="item" :value="item" /></el-select></el-form-item>
        <el-form-item label="起始日 UTC"><el-input v-model="from" type="date" /></el-form-item>
        <el-form-item label="结束日 UTC"><el-input v-model="to" type="date" /></el-form-item>
        <el-form-item><el-button type="primary" native-type="submit">查询</el-button></el-form-item>
      </el-form>
      <el-alert v-if="error" :title="error" type="error" :closable="false" />
      <el-table v-loading="loading" :data="rows" row-key="runId" empty-text="没有匹配的运行记录">
        <el-table-column prop="runId" label="Run ID" min-width="180" show-overflow-tooltip />
        <el-table-column prop="userId" label="用户" width="90" />
        <el-table-column prop="intent" label="意图" min-width="145" show-overflow-tooltip />
        <el-table-column prop="status" label="状态" min-width="130" show-overflow-tooltip />
        <el-table-column prop="errorCode" label="错误码" min-width="150" show-overflow-tooltip />
        <el-table-column label="开始时间" min-width="170"><template #default="{ row }">{{ formatTime(row.createdAt) }}</template></el-table-column>
        <el-table-column label="操作" width="100"><template #default="{ row }"><el-button type="primary" link @click="show(row)">查看详情</el-button></template></el-table-column>
      </el-table>
      <el-pagination v-if="total > pageSize" :current-page="page" :page-size="pageSize" :total="total" layout="prev, pager, next, total" @current-change="load" />
    </template>
    <template v-else>
      <el-form inline class="admin-filters" @submit.prevent="loadTools(1)">
        <el-form-item label="工具名"><el-input v-model="toolName" clearable maxlength="128" /></el-form-item>
        <el-form-item label="Run ID"><el-input v-model="runId" clearable maxlength="64" /></el-form-item>
        <el-form-item><el-button type="primary" native-type="submit">查询</el-button></el-form-item>
      </el-form>
      <el-alert v-if="toolError" :title="toolError" type="error" :closable="false" />
      <el-table v-loading="toolLoading" :data="tools" empty-text="没有匹配的工具调用">
        <el-table-column prop="toolName" label="工具名" min-width="185" show-overflow-tooltip />
        <el-table-column prop="runId" label="Run ID" min-width="185" show-overflow-tooltip />
        <el-table-column prop="status" label="状态" width="130" />
        <el-table-column prop="durationMs" label="耗时 ms" width="110" />
        <el-table-column label="开始时间" min-width="170"><template #default="{ row }">{{ formatTime(row.createdAt) }}</template></el-table-column>
      </el-table>
      <el-pagination v-if="toolTotal > pageSize" :current-page="toolPage" :page-size="pageSize" :total="toolTotal" layout="prev, pager, next, total" @current-change="loadTools" />
    </template>
    <el-dialog v-model="opened" title="运行详情" width="min(810px, 94vw)" @close="detailRequest?.abort()">
      <div v-loading="detailLoading" class="detail-content">
        <el-alert v-if="detailError" :title="detailError" type="error" :closable="false" />
        <template v-if="description">
          <el-descriptions :column="2" border>
            <el-descriptions-item label="Run ID">{{ description.run.runId }}</el-descriptions-item>
            <el-descriptions-item label="状态">{{ description.run.status }}</el-descriptions-item>
            <el-descriptions-item label="意图分类提示词" :span="2">
              {{ description.promptVersion ? `${description.promptVersion.name} / ${description.promptVersion.version}` : '未记录' }}
            </el-descriptions-item>
            <el-descriptions-item label="模型">{{ description.run.modelName ?? '—' }}</el-descriptions-item>
            <el-descriptions-item label="耗时 ms">{{ description.run.durationMs ?? '—' }}</el-descriptions-item>
            <el-descriptions-item label="输入 / 输出 Token">{{ description.run.inputTokens ?? '—' }} / {{ description.run.outputTokens ?? '—' }}</el-descriptions-item>
            <el-descriptions-item label="错误码">{{ description.run.errorCode ?? '—' }}</el-descriptions-item>
          </el-descriptions>
          <h3>运行步骤</h3>
          <el-table :data="description.steps" empty-text="暂无步骤">
            <el-table-column prop="stepNo" label="序号" width="75" /><el-table-column prop="node" label="节点" min-width="230" show-overflow-tooltip />
            <el-table-column prop="status" label="状态" width="105" /><el-table-column prop="durationMs" label="耗时 ms" width="100" />
          </el-table>
          <h3>工具调用</h3>
          <el-table :data="description.toolCalls" empty-text="暂无工具调用">
            <el-table-column prop="toolName" label="工具" min-width="220" show-overflow-tooltip /><el-table-column prop="status" label="状态" width="105" />
            <el-table-column prop="durationMs" label="耗时 ms" width="100" />
          </el-table>
        </template>
      </div>
    </el-dialog>
  </section>
</template>

<style scoped>
.detail-content { min-height: 72px; overflow-wrap: anywhere; }
</style>
