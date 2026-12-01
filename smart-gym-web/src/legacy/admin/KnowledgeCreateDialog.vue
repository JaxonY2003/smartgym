<script setup lang="ts">
// 归档：改版前的「新增知识文档」弹窗，已被 views/admin/knowledge/ImportSheet.vue 取代。
// 本文件不参与构建；保留仅用于对照旧交互。
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi, type AdminKnowledgeDocument, type AdminKnowledgeSource } from '@/api/admin'
import { publicLink, textOf } from './adminList'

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
  <el-dialog
    :model-value="true"
    title="新增知识文档"
    width="min(720px, 94vw)"
    :close-on-click-modal="false"
    :close-on-press-escape="!locked"
    :show-close="!locked"
    @close="emit('close')"
  >
    <el-alert v-if="sourceError" :title="sourceError" type="error" :closable="false" />
    <el-button v-if="sourceError" link type="primary" :disabled="loadingSources" @click="loadSources">
      重新加载来源
    </el-button>
    <el-alert
      v-else-if="!loadingSources && sources.length === 0"
      title="暂无公开知识来源，请先新增来源"
      type="warning"
      :closable="false"
    />
    <el-alert v-if="formError" :title="formError" type="error" :closable="false" />
    <el-form label-position="top" :disabled="locked" @submit.prevent="submit">
      <el-form-item label="公开来源" required>
        <el-select v-model="documentDraft.sourceId" filterable :loading="loadingSources" placeholder="选择公开知识来源">
          <el-option
            v-for="source in sources"
            :key="source.id"
            :value="source.id"
            :label="`${source.sourceName} · #${source.id}`"
          />
        </el-select>
        <a v-if="sourceUrl" :href="sourceUrl" target="_blank" rel="noopener noreferrer">查看选中来源</a>
      </el-form-item>
      <el-form-item v-if="!sourceEditorOpen">
        <el-button link type="primary" :disabled="locked || loadingSources" @click="sourceEditorOpen = true">
          新增来源
        </el-button>
      </el-form-item>
      <div v-else class="source-editor" role="group" aria-label="新增公开来源">
        <el-alert v-if="sourceSaveError" :title="sourceSaveError" type="error" :closable="false" />
        <el-form-item label="来源名称" required>
          <el-input v-model="sourceDraft.sourceName" maxlength="128" @keydown.enter.prevent="saveSource" />
        </el-form-item>
        <el-form-item label="来源链接" required>
          <el-input
            v-model="sourceDraft.sourceUrl"
            maxlength="1024"
            placeholder="https://"
            @keydown.enter.prevent="saveSource"
          />
        </el-form-item>
        <el-form-item>
          <el-button :disabled="locked" @click="closeSourceEditor">取消新增</el-button>
          <el-button type="primary" :loading="savingSource" :disabled="locked" @click="saveSource">
            保存来源
          </el-button>
        </el-form-item>
      </div>
      <el-form-item label="标题" required><el-input v-model="documentDraft.title" maxlength="255" /></el-form-item>
      <el-form-item label="分类" required><el-input v-model="documentDraft.documentType" maxlength="64" /></el-form-item>
      <el-form-item label="版本" required><el-input v-model="documentDraft.version" maxlength="64" /></el-form-item>
      <el-form-item label="导入 Markdown 文件">
        <input type="file" accept=".md" aria-label="导入 Markdown 文件" :disabled="locked" @change="readMarkdown" />
      </el-form-item>
      <el-form-item label="Markdown 正文" required>
        <el-input v-model="documentDraft.markdown" type="textarea" :rows="8" placeholder="粘贴正文，或选择 .md 文件" />
        <span>{{ documentDraft.markdown.length }} / {{ MARKDOWN_LIMIT }}</span>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button :disabled="locked" @click="emit('close')">取消</el-button>
      <el-button
        type="primary"
        :loading="saving"
        :disabled="locked || loadingSources || sourceEditorOpen || sources.length === 0"
        @click="submit"
      >保存草稿</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.source-editor {
  width: 100%;
  margin-bottom: 18px;
  padding: 12px 16px 0;
  border: 1px solid var(--el-border-color-light);
  border-radius: var(--el-border-radius-base);
}
</style>
