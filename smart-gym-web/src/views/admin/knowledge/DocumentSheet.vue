<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { adminApi } from '@/api/admin'
import { publicLink, textOf } from '../adminList'

const props = defineProps<{ documentId: number }>()
const emit = defineEmits<{ close: [] }>()

const detail = ref<Awaited<ReturnType<typeof adminApi.document>>>()
const loading = ref(false)
const loadError = ref('')
let request: AbortController | undefined

onMounted(load)
onBeforeUnmount(() => request?.abort())

async function load() {
  request?.abort()
  const controller = new AbortController()
  request = controller
  loading.value = true
  loadError.value = ''
  try {
    const data = await adminApi.document(props.documentId, controller.signal)
    if (!controller.signal.aborted) detail.value = data
  } catch (failure) {
    if (!controller.signal.aborted) loadError.value = textOf(failure)
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}

const statusLabels: Record<string, string> = { DRAFT: '草稿', PUBLISHED: '已发布', ARCHIVED: '已归档' }
</script>

<template>
  <el-dialog class="sg-sheet" :model-value="true" :title="detail?.document.title ?? '知识文档'"
    width="min(720px, 96vw)" :close-on-click-modal="false" @close="emit('close')">
    <div v-loading="loading" class="document-sheet">
      <p v-if="loadError" class="sheet-error" role="alert">
        文档加载失败：{{ loadError }}
        <button type="button" class="text-link" @click="load">重新加载</button>
      </p>

      <template v-if="detail">
        <header class="document-head">
          <div class="document-meta">
            <span class="document-field">
              <span class="document-field__label">分类</span>
              <span>{{ detail.document.documentType }}</span>
            </span>
            <span class="document-field">
              <span class="document-field__label">版本</span>
              <span>{{ detail.document.version }}</span>
            </span>
            <span class="document-field">
              <span class="document-field__label">状态</span>
              <span>{{ statusLabels[detail.document.status] ?? detail.document.status }}</span>
            </span>
            <span class="document-field">
              <span class="document-field__label">向量</span>
              <span>{{ detail.document.embeddedChunkCount }} / {{ detail.document.chunkCount }}</span>
            </span>
          </div>
          <p class="document-source">
            <span class="document-field__label document-source__label">来源</span>
            <a v-if="publicLink(detail.document.sourceUrl)" :href="publicLink(detail.document.sourceUrl)"
              target="_blank" rel="noopener noreferrer">{{ detail.document.sourceName }}</a>
            <span v-else>{{ detail.document.sourceName }}</span>
          </p>
        </header>

        <p class="sheet-note document-hint">以下按 Markdown 原文显示；入库时按标题与段落切块，向量也按这些块生成。</p>
        <p v-if="!detail.content.trim()" class="sheet-note">这份文档没有正文内容。</p>
        <article v-else class="document-copy">{{ detail.content }}</article>
      </template>
    </div>
    <template #footer>
      <el-button @click="emit('close')">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.document-sheet {
  min-height: 72px;
}

.document-head {
  padding-bottom: 14px;
  border-bottom: 2px solid var(--sg-ink);
}

.document-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 22px;
}

.document-field {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  color: var(--sg-ink);
  font-size: 11.5px;
}

.document-field__label {
  color: var(--sg-ink-3);
  font-size: 9.5px;
  letter-spacing: 0.12em;
  text-transform: uppercase;
}

.document-source__label {
  margin-right: 6px;
}

.document-hint {
  margin-top: 12px;
}

.document-source {
  margin: 10px 0 0;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  overflow-wrap: anywhere;
}

.document-source a {
  color: var(--sg-ink);
  text-decoration: underline;
  text-decoration-color: var(--sg-rule-strong);
  text-underline-offset: 3px;
}

.document-copy {
  max-width: 68ch;
  margin: 16px 0 0;
  color: var(--sg-ink);
  font-size: 12.5px;
  line-height: 1.85;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
</style>
