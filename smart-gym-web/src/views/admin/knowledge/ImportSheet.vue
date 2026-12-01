<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi, type AdminKnowledgeDocument, type AdminKnowledgeSource } from '@/api/admin'
import { publicLink, textOf } from '../adminList'

const emit = defineEmits<{ close: []; created: [document: AdminKnowledgeDocument] }>()
const MARKDOWN_LIMIT = 20_000
const documentDraft = ref({
  sourceId: undefined as number | undefined,
  title: '',
  documentType: 'TRAINING',
  version: 'v1',
  markdown: '',
})
const sources = ref<AdminKnowledgeSource[]>([])
const loadingSources = ref(false)
const sourceError = ref('')
const sourceEditorOpen = ref(false)
const sourceDraft = reactive({ sourceName: '', sourceUrl: '' })
const sourceSaveError = ref('')
const savingSource = ref(false)
const formError = ref('')
const reading = ref(false)
const saving = ref(false)
const locked = computed(() => saving.value || reading.value || savingSource.value)
const sourceUrl = computed(() => publicLink(sources.value.find((source) => source.id === documentDraft.value.sourceId)?.sourceUrl))
const sourceRequest = new AbortController()

onMounted(loadSources)
onBeforeUnmount(() => sourceRequest.abort())

async function loadSources() {
  if (loadingSources.value || savingSource.value) return
  loadingSources.value = true
  sourceError.value = ''
  try {
    sources.value = await adminApi.knowledgeSources(sourceRequest.signal)
  } catch (failure) {
    if (!sourceRequest.signal.aborted) sourceError.value = textOf(failure)
  } finally {
    loadingSources.value = false
  }
}

function closeSourceEditor() {
  sourceEditorOpen.value = false
  sourceDraft.sourceName = ''
  sourceDraft.sourceUrl = ''
  sourceSaveError.value = ''
}

async function saveSource() {
  if (locked.value || loadingSources.value) return
  sourceSaveError.value = ''
  const name = sourceDraft.sourceName.trim()
  const url = sourceDraft.sourceUrl.trim()
  if (!name) {
    sourceSaveError.value = '请输入来源名称。'
    return
  }
  if (!/^https?:\/\//i.test(url) || !publicLink(url)) {
    sourceSaveError.value = '请输入完整的 HTTP 或 HTTPS 链接。'
    return
  }

  savingSource.value = true
  try {
    const source = await adminApi.createKnowledgeSource({ sourceName: name, sourceUrl: url })
    sources.value = [...sources.value.filter((existing) => existing.id !== source.id), source]
    documentDraft.value.sourceId = source.id
    formError.value = ''
    closeSourceEditor()
    ElMessage.success('已新增并选中来源')
  } catch (failure) {
    sourceSaveError.value = textOf(failure)
  } finally {
    savingSource.value = false
  }
}

async function readMarkdown(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || locked.value) return
  formError.value = ''
  if (!/\.md$/i.test(file.name)) {
    formError.value = '请选择 .md 文件。'
    return
  }
  if (file.size > MARKDOWN_LIMIT * 3 + 3) {
    formError.value = 'Markdown 正文最多 20,000 个字符。'
    return
  }
  reading.value = true
  try {
    const markdown = new TextDecoder('utf-8', { fatal: true }).decode(await file.arrayBuffer())
    if (markdown.length > MARKDOWN_LIMIT) {
      formError.value = 'Markdown 正文最多 20,000 个字符。'
      return
    }
    documentDraft.value.markdown = markdown
    if (!documentDraft.value.title.trim()) documentDraft.value.title = file.name.replace(/\.md$/i, '').slice(0, 255)
  } catch {
    formError.value = '文件读取失败，请将文件保存为 UTF-8 后重试。'
  } finally {
    reading.value = false
  }
}

function close() {
  if (!locked.value) emit('close')
}

async function submit() {
  if (locked.value || loadingSources.value || sourceEditorOpen.value) return
  formError.value = ''
  const title = documentDraft.value.title.trim()
  const documentType = documentDraft.value.documentType.trim()
  const version = documentDraft.value.version.trim()
  const { sourceId, markdown } = documentDraft.value
  if (sourceId == null || !sources.value.some((source) => source.id === sourceId)) {
    formError.value = '请选择公开知识来源。'
    return
  }
  if (!title || !documentType || !version) {
    formError.value = '请填写标题、分类和版本。'
    return
  }
  if (!markdown.trim() || markdown.length > MARKDOWN_LIMIT) {
    formError.value = '请输入 1 至 20,000 个字符的 Markdown 正文。'
    return
  }

  saving.value = true
  try {
    const document = await adminApi.createKnowledgeDocument({ sourceId, title, documentType, version, markdown })
    emit('created', document)
  } catch (failure) {
    formError.value = textOf(failure)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog class="sg-sheet" :model-value="true" title="新增知识文档" width="min(760px, 96vw)"
    :close-on-click-modal="false" :close-on-press-escape="!locked" :show-close="!locked" @close="close">
    <div class="import-sheet">
      <p v-if="sourceError" class="sheet-error" role="alert">
        公开来源加载失败：{{ sourceError }}
        <button type="button" class="text-link" :disabled="loadingSources" @click="loadSources">重新加载来源</button>
      </p>
      <p v-else-if="!loadingSources && !sources.length" class="sheet-note sheet-note--warn">
        暂无公开知识来源，请先在本弹窗里新增来源。
      </p>
      <p v-if="formError" class="sheet-error" role="alert">{{ formError }}</p>

      <section class="sheet-section">
        <header class="sheet-section__head">
          <div>
            <p class="sheet-kicker">01 · 来源</p>
            <h3>来源与出处</h3>
          </div>
          <button v-if="!sourceEditorOpen" type="button" class="text-link" :disabled="locked || loadingSources"
            @click="sourceEditorOpen = true">新增来源</button>
        </header>
        <p class="sheet-note">来源是这条知识对外的出处，检索命中时会一并引用；没有合适的来源就先新增一个。</p>

        <el-form label-position="top" :disabled="locked">
          <el-form-item label="公开来源" required>
            <el-select v-model="documentDraft.sourceId" class="source-select" filterable :loading="loadingSources"
              placeholder="选择公开知识来源" aria-label="公开来源">
              <el-option v-for="source in sources" :key="source.id" :value="source.id"
                :label="`${source.sourceName} · #${source.id}`" />
            </el-select>
          </el-form-item>
        </el-form>
        <p v-if="sourceUrl" class="sheet-note">
          <a :href="sourceUrl" target="_blank" rel="noopener noreferrer">查看选中来源</a>
        </p>

        <div v-if="sourceEditorOpen" class="source-editor" role="group" aria-label="新增公开来源">
          <p v-if="sourceSaveError" class="sheet-error" role="alert">{{ sourceSaveError }}</p>
          <el-form label-position="top" :disabled="locked" @submit.prevent="saveSource">
            <div class="grid-2">
              <el-form-item label="来源名称" required>
                <el-input v-model="sourceDraft.sourceName" maxlength="128" aria-label="来源名称"
                  @keydown.enter.prevent="saveSource" />
              </el-form-item>
              <el-form-item label="来源链接" required>
                <el-input v-model="sourceDraft.sourceUrl" maxlength="1024" placeholder="https://" aria-label="来源链接"
                  @keydown.enter.prevent="saveSource" />
              </el-form-item>
            </div>
            <div class="sheet-row">
              <el-button :disabled="locked" @click="closeSourceEditor">取消新增</el-button>
              <el-button type="primary" native-type="submit" :loading="savingSource" :disabled="locked">保存来源</el-button>
            </div>
          </el-form>
        </div>
      </section>

      <section class="sheet-section">
        <header class="sheet-section__head">
          <div>
            <p class="sheet-kicker">02 · 正文</p>
            <h3>文档资料</h3>
          </div>
          <span class="sheet-note">保存为草稿，发布后才能被 Agent 检索</span>
        </header>
        <el-form label-position="top" :disabled="locked" @submit.prevent="submit">
          <el-form-item label="标题" required>
            <el-input v-model="documentDraft.title" maxlength="255" aria-label="标题" />
          </el-form-item>
          <div class="grid-2">
            <el-form-item label="分类" required>
              <el-input v-model="documentDraft.documentType" maxlength="64" placeholder="如 TRAINING" aria-label="分类" />
            </el-form-item>
            <el-form-item label="版本" required>
              <el-input v-model="documentDraft.version" maxlength="64" aria-label="版本" />
            </el-form-item>
          </div>
          <el-form-item label="导入 Markdown 文件">
            <input type="file" accept=".md" aria-label="导入 Markdown 文件" :disabled="locked" @change="readMarkdown" />
          </el-form-item>
          <el-form-item label="Markdown 正文" required>
            <el-input v-model="documentDraft.markdown" type="textarea" :rows="9"
              placeholder="粘贴正文，或选择 .md 文件" aria-label="Markdown 正文" />
            <span class="counter">{{ documentDraft.markdown.length }} / {{ MARKDOWN_LIMIT }}</span>
          </el-form-item>
        </el-form>
      </section>
    </div>
    <template #footer>
      <el-button :disabled="locked" @click="close">取消</el-button>
      <el-button type="primary" :loading="saving"
        :disabled="locked || loadingSources || sourceEditorOpen || sources.length === 0" @click="submit">
        保存草稿
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.import-sheet {
  display: grid;
  gap: 22px;
}

.import-sheet :deep(.el-form-item) {
  margin-bottom: 14px;
}

.source-select {
  width: 100%;
}

.source-editor {
  margin-top: 12px;
  padding: 14px 16px 4px;
  border: 1px solid var(--sg-rule);
  background: var(--sg-paper);
}

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 18px;
}

.counter {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
}

@media (max-width: 640px) {
  .grid-2 {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
