<script setup lang="ts">
// 归档：改版前的后台「知识库」页（Element Plus 表格 + 检索测试 + 查看弹窗）。
// 现行页面见 views/admin/knowledge/index.vue，本文件不注册路由、不参与构建。
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi, type AdminKnowledgeDocument, type KnowledgeStatus } from '@/api/admin'
import KnowledgeCreateDialog from './KnowledgeCreateDialog.vue'
import { askReason, publicLink, textOf, useAdminList } from './adminList'

const status = ref<KnowledgeStatus>()
const documentType = ref('')
const keyword = ref('')
const { page, pageSize, rows, total, loading, error, load } = useAdminList((page, pageSize, signal) =>
  adminApi.knowledge({ documentType: documentType.value.trim() || undefined, status: status.value, page, pageSize }, signal))
const hits = ref<Awaited<ReturnType<typeof adminApi.search>>>()
const searchError = ref('')
const searching = ref(false)
const detail = ref<Awaited<ReturnType<typeof adminApi.document>>>()
const detailOpen = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const mutationError = ref('')
const busy = ref(false)
const createOpen = ref(false)
const embeddingId = ref<number>()
let disposed = false
let searchRequest: AbortController | undefined
let detailRequest: AbortController | undefined

onMounted(() => load())
onBeforeUnmount(() => {
  disposed = true
  searchRequest?.abort()
  detailRequest?.abort()
})

async function search() {
  const q = keyword.value.trim()
  if (!q) return
  searchRequest?.abort()
  const request = new AbortController()
  searchRequest = request
  searching.value = true
  hits.value = undefined
  searchError.value = ''
  try {
    const data = await adminApi.search(q, request.signal)
    if (!request.signal.aborted) hits.value = data
  } catch (failure) {
    if (!request.signal.aborted) searchError.value = textOf(failure)
  } finally {
    if (!request.signal.aborted) searching.value = false
  }
}

async function view(id: number) {
  detailRequest?.abort()
  const request = new AbortController()
  detailRequest = request
  detail.value = undefined
  detailError.value = ''
  detailOpen.value = true
  detailLoading.value = true
  try {
    const data = await adminApi.document(id, request.signal)
    if (!request.signal.aborted) detail.value = data
  } catch (failure) {
    if (!request.signal.aborted) detailError.value = textOf(failure)
  } finally {
    if (!request.signal.aborted) detailLoading.value = false
  }
}

function documentCreated(document: AdminKnowledgeDocument) {
  createOpen.value = false
  status.value = undefined
  documentType.value = ''
  mutationError.value = ''
  ElMessage.success(`已保存草稿，自动分成 ${document.chunkCount} 块`)
  return load(1)
}

async function changeStatus(row: AdminKnowledgeDocument) {
  if (busy.value) return
  busy.value = true
  mutationError.value = ''
  try {
    const next = row.status === 'PUBLISHED' ? 'ARCHIVED' : 'PUBLISHED'
    const reason = await askReason(`${next === 'PUBLISHED' ? '发布' : '归档'} · ${row.title}`)
    if (!reason) return
    await adminApi.knowledgeStatus(row.id, next, reason)
    hits.value = undefined
    ElMessage.success('文档状态已更新')
    await load()
  } catch (failure) {
    mutationError.value = textOf(failure)
  } finally {
    busy.value = false
  }
}

function canGenerateVectors(row: AdminKnowledgeDocument) {
  return (row.status === 'DRAFT' || row.status === 'PUBLISHED')
    && row.embeddedChunkCount < row.chunkCount
}

async function generateVectors(row: AdminKnowledgeDocument) {
  if (busy.value || !canGenerateVectors(row)) return

  busy.value = true
  embeddingId.value = row.id
  mutationError.value = ''
  try {
    const { written } = await adminApi.backfillKnowledgeEmbeddings(row.id)
    if (!disposed) {
      hits.value = undefined
      if (written > 0) ElMessage.success(`本批写入 ${written} 个向量`)
      else ElMessage.info('本批未写入新向量')
    }
  } catch (failure) {
    if (!disposed) mutationError.value = textOf(failure)
  } finally {
    if (!disposed) await load()
    embeddingId.value = undefined
    busy.value = false
  }
}
</script>

<template>
  <section class="admin-page" aria-label="知识库">
    <h1>知识库</h1>
    <el-form inline class="admin-filters" @submit.prevent="load(1)">
      <el-form-item label="分类"><el-input v-model="documentType" clearable maxlength="64" placeholder="如 NUTRITION" /></el-form-item>
      <el-form-item label="状态"><el-select v-model="status" clearable placeholder="全部状态">
        <el-option label="已发布" value="PUBLISHED" /><el-option label="已归档" value="ARCHIVED" />
      </el-select></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询文档</el-button></el-form-item>
      <el-form-item>
        <el-button type="primary" plain :disabled="busy" @click="createOpen = true">新增文档</el-button>
      </el-form-item>
    </el-form>
    <KnowledgeCreateDialog
      v-if="createOpen"
      @close="createOpen = false"
      @created="documentCreated"
    />
    <el-alert v-if="error || mutationError" :title="error || mutationError" type="error" :closable="false" />
    <el-table v-loading="loading" :data="rows" row-key="id" empty-text="没有匹配的知识文档">
      <el-table-column prop="title" label="标题" min-width="200" /><el-table-column prop="documentType" label="分类" min-width="125" />
      <el-table-column prop="sourceName" label="来源" min-width="145" show-overflow-tooltip /><el-table-column prop="version" label="版本" width="80" />
      <el-table-column label="状态" width="100"><template #default="{ row }">{{ row.status === 'PUBLISHED' ? '已发布' : row.status === 'ARCHIVED' ? '已归档' : row.status === 'DRAFT' ? '草稿' : row.status }}</template></el-table-column>
      <el-table-column prop="chunkCount" label="已索引" width="90" />
      <el-table-column label="向量进度" width="105">
        <template #default="{ row }">{{ row.embeddedChunkCount }} / {{ row.chunkCount }}</template>
      </el-table-column>
      <el-table-column label="操作" width="240"><template #default="{ row }">
        <el-button link type="primary" @click="view(row.id)">查看</el-button>
        <el-button link :type="row.status === 'PUBLISHED' ? 'danger' : 'primary'" :disabled="busy" @click="changeStatus(row)">{{ row.status === 'PUBLISHED' ? '归档' : '发布' }}</el-button>
        <el-button
          v-if="canGenerateVectors(row)"
          link
          type="primary"
          :disabled="busy"
          :loading="embeddingId === row.id"
          @click="generateVectors(row)"
        >
          {{ row.embeddedChunkCount > 0 ? '继续生成' : '生成向量' }}
        </el-button>
      </template></el-table-column>
    </el-table>
    <el-pagination v-if="total > pageSize" :current-page="page" :page-size="pageSize" :total="total" layout="prev, pager, next, total" @current-change="load" />
    <div class="knowledge-search">
      <h2>Agent 检索测试</h2>
      <el-form inline class="admin-filters" @submit.prevent="search">
        <el-form-item label="测试问题"><el-input v-model="keyword" clearable maxlength="500" placeholder="例如：训练前应该怎么吃？" /></el-form-item>
        <el-form-item><el-button native-type="submit" :loading="searching" :disabled="!keyword.trim()">测试检索</el-button></el-form-item>
      </el-form>
      <el-alert v-if="searchError" :title="searchError" type="error" :closable="false" />
      <p v-if="hits?.length === 0">没有找到可引用的知识。</p>
      <article v-for="hit in hits" :key="hit.source.documentId">
        <strong>{{ hit.source.title }} · {{ hit.source.version }}</strong><p>{{ hit.excerpt }}</p>
      </article>
    </div>
    <el-dialog v-model="detailOpen" :title="detail?.document.title ?? '知识文档'" width="min(680px, 94vw)" @close="detailRequest?.abort()">
      <div class="document-detail" v-loading="detailLoading">
        <el-alert v-if="detailError" :title="detailError" type="error" :closable="false" />
        <template v-if="detail">
          <a v-if="publicLink(detail.document.sourceUrl)" :href="publicLink(detail.document.sourceUrl)" target="_blank" rel="noopener noreferrer">{{ detail.document.sourceName }}（来源）</a>
          <p class="document-copy">{{ detail.content }}</p>
        </template>
      </div>
    </el-dialog>
  </section>
</template>

<style scoped>
.knowledge-search { margin-top: 24px; }
.knowledge-search article { padding: 10px 0; border-top: 1px solid var(--el-border-color-light); }
.document-detail { min-height: 72px; }
.document-copy { white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.7; }
</style>
