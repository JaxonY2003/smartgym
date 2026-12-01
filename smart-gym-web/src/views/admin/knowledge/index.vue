<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi, type AdminKnowledgeDocument, type KnowledgeStatus } from '@/api/admin'
import ConsolePager from '../ConsolePager.vue'
import DocumentSheet from './DocumentSheet.vue'
import ImportSheet from './ImportSheet.vue'
import { askReason, textOf, useAdminList } from '../adminList'

const statusLabels: Record<string, string> = { DRAFT: '草稿', PUBLISHED: '已发布', ARCHIVED: '已归档' }

const status = ref<KnowledgeStatus | ''>('')
const documentType = ref('')
const keyword = ref('')

const { page, pageSize, rows, total, loading, error, load } = useAdminList((page, pageSize, signal) =>
  adminApi.knowledge({
    documentType: documentType.value.trim() || undefined,
    status: status.value || undefined,
    page,
    pageSize,
  }, signal))

const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const filtered = computed(() => !!documentType.value.trim() || !!status.value)
const publishedOnPage = computed(() => rows.value.filter((row) => row.status === 'PUBLISHED').length)

const hits = ref<Awaited<ReturnType<typeof adminApi.search>>>()
const searchError = ref('')
const searching = ref(false)
const searched = ref(false)

const detailId = ref<number>()
const mutationError = ref('')
const busy = ref(false)
const createOpen = ref(false)
const embeddingId = ref<number>()
let disposed = false
let searchRequest: AbortController | undefined

onMounted(() => load())
onBeforeUnmount(() => {
  disposed = true
  searchRequest?.abort()
})

function statusClass(value: string) {
  if (value === 'PUBLISHED') return 'stamp--ok'
  if (value === 'DRAFT') return 'stamp--hold'
  return 'stamp--off'
}

function clearFilters() {
  documentType.value = ''
  status.value = ''
  return load(1)
}

async function search() {
  const q = keyword.value.trim()
  if (!q || searching.value) return
  searchRequest?.abort()
  const request = new AbortController()
  searchRequest = request
  searching.value = true
  hits.value = undefined
  searchError.value = ''
  searched.value = false
  try {
    const data = await adminApi.search(q, request.signal)
    if (!request.signal.aborted) {
      hits.value = data
      searched.value = true
    }
  } catch (failure) {
    if (!request.signal.aborted) searchError.value = textOf(failure)
  } finally {
    if (!request.signal.aborted) searching.value = false
  }
}

function documentCreated(document: AdminKnowledgeDocument) {
  createOpen.value = false
  status.value = ''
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
    const next: KnowledgeStatus = row.status === 'PUBLISHED' ? 'ARCHIVED' : 'PUBLISHED'
    const reason = await askReason(`${next === 'PUBLISHED' ? '发布' : '归档'} · ${row.title}`)
    if (!reason) return
    await adminApi.knowledgeStatus(row.id, next, reason)
    hits.value = undefined
    searched.value = false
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
      searched.value = false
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
  <div class="sg-home sg-console console-page">
    <main class="console-main">
      <header class="console-head">
        <div class="console-head__copy">
          <p class="console-kicker">知识库 · 管理员</p>
          <h1>知识库</h1>
          <p class="console-lede">
            Agent 能引用的公开资料都在这里。文档先存成草稿，补齐向量后再发布；发布之后，会员的提问才可能检索到它。
          </p>
        </div>
        <dl class="console-figures" aria-label="知识库概况">
          <div class="console-figure">
            <dt>收录</dt>
            <dd>{{ total }}</dd>
          </div>
          <div class="console-figure">
            <dt>本页</dt>
            <dd>{{ rows.length }}</dd>
          </div>
          <div class="console-figure">
            <dt>本页已发布</dt>
            <dd>{{ publishedOnPage }}</dd>
          </div>
        </dl>
      </header>

      <section class="console-body" aria-label="知识文档">
        <header class="section-head">
          <div>
            <p class="section-kicker">资料 · 台账</p>
            <h2>知识文档</h2>
          </div>
          <span class="section-count">{{ filtered ? `筛选出 ${total} 篇` : `共 ${total} 篇` }}</span>
        </header>

        <div class="console-toolbar">
          <form class="console-filters" @submit.prevent="load(1)">
            <label class="field">
              <span class="field__label">分类</span>
              <el-input v-model="documentType" class="field__input" clearable maxlength="64"
                placeholder="如 NUTRITION" aria-label="分类" />
            </label>
            <label class="field">
              <span class="field__label">状态</span>
              <el-select v-model="status" class="field__select" clearable placeholder="全部状态" aria-label="状态">
                <el-option label="已发布" value="PUBLISHED" />
                <el-option label="草稿" value="DRAFT" />
                <el-option label="已归档" value="ARCHIVED" />
              </el-select>
            </label>
            <button class="btn btn--ink" type="submit">查询文档</button>
          </form>
          <button type="button" class="btn btn--line" :disabled="busy" @click="createOpen = true">新增文档</button>
        </div>

        <p v-if="error || mutationError" class="console-error" role="alert">{{ error || mutationError }}</p>

        <div v-if="loading" class="console-skeleton" aria-busy="true" aria-label="正在加载知识文档">
          <span v-for="n in 6" :key="n" class="console-skeleton__row"></span>
        </div>

        <div v-else-if="!rows.length" class="sheet-state">
          <p class="section-kicker">{{ filtered ? '没有匹配' : '还没有资料' }}</p>
          <h2>{{ filtered ? '没有符合条件的知识文档。' : '知识库还是空的。' }}</h2>
          <p v-if="filtered">换一个分类或状态再看看，也可以清除筛选回到全部文档。</p>
          <p v-else>把训练、营养的公开资料导入成 Markdown 草稿，发布后 Agent 才会引用。</p>
          <div class="empty-actions">
            <button v-if="filtered" type="button" class="btn btn--line" @click="clearFilters">清除筛选</button>
            <button type="button" class="btn btn--ink" @click="createOpen = true">新增文档</button>
          </div>
        </div>

        <div v-else class="ledger-scroll">
          <table class="ledger">
            <thead>
              <tr>
                <th class="col-title" scope="col">标题</th>
                <th class="col-type" scope="col">分类</th>
                <th class="col-source" scope="col">来源</th>
                <th class="col-version" scope="col">版本</th>
                <th class="col-status" scope="col">状态</th>
                <th class="col-chunks" scope="col">已索引</th>
                <th class="col-vector" scope="col">向量</th>
                <th class="col-ops" scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in rows" :key="row.id">
                <td class="col-title"><span class="ledger-name">{{ row.title }}</span></td>
                <td class="col-type">{{ row.documentType }}</td>
                <td class="col-source"><span class="source-name" :title="row.sourceName">{{ row.sourceName }}</span></td>
                <td class="col-version">{{ row.version }}</td>
                <td class="col-status">
                  <span class="stamp" :class="statusClass(row.status)">{{ statusLabels[row.status] ?? row.status }}</span>
                </td>
                <td class="col-chunks">{{ row.chunkCount }}</td>
                <td class="col-vector">{{ row.embeddedChunkCount }} / {{ row.chunkCount }}</td>
                <td class="col-ops">
                  <div class="ops">
                    <button type="button" class="text-link" @click="detailId = row.id">查看</button>
                    <button type="button" class="text-link"
                      :class="row.status === 'PUBLISHED' ? 'text-link--danger' : 'text-link--ok'"
                      :disabled="busy" @click="changeStatus(row)">
                      {{ row.status === 'PUBLISHED' ? '归档' : '发布' }}
                    </button>
                    <button v-if="canGenerateVectors(row)" type="button" class="text-link" :disabled="busy"
                      @click="generateVectors(row)">
                      {{ row.embeddedChunkCount > 0 ? '继续生成' : '生成向量' }}
                    </button>
                    <span v-if="embeddingId === row.id" class="busy-hint">生成中</span>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <ConsolePager v-if="!loading && rows.length" :page="page" :page-count="pageCount" @change="load" />
      </section>

      <section class="console-body search-panel" aria-label="Agent 检索测试">
        <header class="section-head">
          <div>
            <p class="section-kicker">就地试验</p>
            <h2>Agent 检索测试</h2>
          </div>
          <span class="section-count">看到的就是 Agent 能引用的内容</span>
        </header>
        <p class="search-note">
          用一条真实提问试检索：命中的片段会带出处返回给 Agent。归档一篇文章再搜一次，就能确认它已经不可引用。
        </p>
        <form class="console-filters search-form" @submit.prevent="search">
          <label class="field field--grow">
            <span class="field__label">测试问题</span>
            <el-input v-model="keyword" class="field__input" clearable maxlength="500" placeholder="例如：训练前应该怎么吃？"
              aria-label="测试问题" />
          </label>
          <button class="btn btn--ink" type="submit" :disabled="searching || !keyword.trim()">测试检索</button>
        </form>

        <p v-if="searchError" class="console-error" role="alert">{{ searchError }}</p>

        <div v-if="searching" class="console-skeleton" aria-busy="true" aria-label="正在检索">
          <span v-for="n in 2" :key="n" class="console-skeleton__row"></span>
        </div>

        <p v-else-if="searched && hits?.length === 0" class="search-empty">没有找到可引用的知识。</p>

        <ol v-else-if="hits?.length" class="hits">
          <li v-for="(hit, index) in hits" :key="`${hit.source.documentId}-${index}`" class="hit">
            <p class="hit__index">{{ String(index + 1).padStart(2, '0') }}</p>
            <div>
              <p class="hit__title">{{ hit.source.title }} · {{ hit.source.version }}</p>
              <p class="hit__excerpt">{{ hit.excerpt }}</p>
            </div>
          </li>
        </ol>
      </section>

      <ImportSheet v-if="createOpen" @close="createOpen = false" @created="documentCreated" />
      <DocumentSheet v-if="detailId" :document-id="detailId" @close="detailId = undefined" />
    </main>
  </div>
</template>

<style scoped>
.empty-actions {
  display: flex;
  gap: 10px;
  justify-content: center;
}

.search-panel {
  margin-top: 40px;
}

.search-note {
  margin: 12px 0 0;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.65;
}

.search-form {
  margin: 14px 0 0;
  align-items: flex-end;
}

.field--grow {
  flex: 1 1 320px;
}

.field--grow .field__input {
  width: 100%;
}

.search-empty {
  margin: 16px 0 0;
  padding: 18px 0;
  border-top: 1px solid var(--sg-rule);
  color: var(--sg-ink-2);
  font-size: 11.5px;
}

.hits {
  margin: 18px 0 0;
  padding: 0;
  list-style: none;
  border-top: 2px solid var(--sg-ink);
}

.hit {
  display: grid;
  grid-template-columns: 40px minmax(0, 1fr);
  gap: 8px;
  padding: 13px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.hit__index {
  margin: 0;
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.08em;
}

.hit__title {
  margin: 0 0 4px;
  color: var(--sg-ink);
  font-size: 12.5px;
  font-weight: 500;
}

.hit__excerpt {
  margin: 0;
  max-width: 68ch;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.7;
  overflow-wrap: anywhere;
}

.col-title {
  width: 24%;
}

.col-type {
  width: 92px;
  color: var(--sg-ink-2);
  font-size: 11px;
}

.col-source {
  width: 14%;
}

.col-version {
  width: 64px;
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 11px;
  letter-spacing: 0.04em;
}

.col-status {
  width: 84px;
}

.col-chunks {
  width: 68px;
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.col-vector {
  width: 76px;
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
}

.col-ops {
  width: 200px;
}

.busy-hint {
  color: var(--sg-ink-3);
  font-size: 10px;
  letter-spacing: 0.04em;
}

.source-name {
  display: block;
  overflow: hidden;
  color: var(--sg-ink-2);
  font-size: 11px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

@media (max-width: 900px) {
  .col-type,
  .col-source,
  .col-version {
    display: none;
  }

  .ledger {
    min-width: 520px;
  }

  .col-title {
    width: 40%;
  }

  .col-chunks {
    width: 56px;
  }

  .col-ops {
    width: auto;
  }
}

@media (max-width: 640px) {
  .console-toolbar > .btn {
    width: 100%;
  }

  .col-chunks {
    display: none;
  }

  .ledger {
    min-width: 0;
  }

  .col-title {
    width: auto;
  }

  .col-status {
    width: 76px;
  }

  .col-vector {
    width: 66px;
  }

  .col-ops {
    width: 150px;
  }

  .hit {
    grid-template-columns: 28px minmax(0, 1fr);
  }
}
</style>
