<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { CatalogItem } from '@/api/admin'
import { uploadCatalogImage, setCatalogCover, removeCatalogCover, type UploadedImage, type CoverCatalog } from '@/api/media'
import CatalogCoverImage from '@/components/CatalogCoverImage.vue'
import { textOf } from './adminList'
import { ApiError } from '@/utils/request'

const props = defineProps<{ item: CatalogItem; catalog: CoverCatalog; label: string }>()
const emit = defineEmits<{ close: []; saved: [] }>()
const file = ref<File>()
const localUrl = ref('')
const uploaded = ref<UploadedImage>()
const phase = ref<'idle' | 'uploading' | 'binding' | 'removing'>('idle')
const progress = ref(0)
const error = ref('')
const controller = new AbortController()
onBeforeUnmount(() => { controller.abort(); if (localUrl.value) URL.revokeObjectURL(localUrl.value) })

function selectFile(event: Event) {
  const input = event.target as HTMLInputElement
  const selected = input.files?.[0]
  input.value = ''
  if (!selected || phase.value !== 'idle') return
  error.value = ''
  if (!['image/jpeg', 'image/png'].includes(selected.type)) { error.value = '请选择 JPEG 或 PNG 图片'; return }
  if (!selected.size || selected.size > 5 * 1024 * 1024) { error.value = '请选择非空且不超过 5MB 的图片'; return }
  if (localUrl.value) URL.revokeObjectURL(localUrl.value)
  file.value = selected
  localUrl.value = URL.createObjectURL(selected)
  uploaded.value = undefined
  progress.value = 0
}

async function save() {
  if (!file.value || phase.value !== 'idle') return
  error.value = ''
  try {
    if (!uploaded.value) {
      phase.value = 'uploading'
      uploaded.value = await uploadCatalogImage(props.catalog, file.value, (value) => progress.value = value, controller.signal)
    }
    phase.value = 'binding'
    await setCatalogCover(props.catalog, props.item.id, uploaded.value.assetId, controller.signal)
    ElMessage.success(`${props.label}封面已保存`)
    emit('saved')
  } catch (failure) {
    if (failure instanceof ApiError && ['MEDIA_UNAVAILABLE', 'RESOURCE_NOT_FOUND'].includes(failure.code)) {
      uploaded.value = undefined
      error.value = `${textOf(failure)}。可再次保存以重新上传；若条目已删除，请关闭并刷新列表。`
      return
    }
    error.value = uploaded.value ? `图片已上传，关联未完成：${textOf(failure)}。可点击保存重试。` : textOf(failure)
  } finally { phase.value = 'idle' }
}

async function remove() {
  if (phase.value !== 'idle' || !props.item.coverAssetId) return
  phase.value = 'removing'
  error.value = ''
  try {
    await removeCatalogCover(props.catalog, props.item.id, controller.signal)
    ElMessage.success(`${props.label}封面已移除`)
    emit('saved')
  } catch (failure) { error.value = textOf(failure) }
  finally { phase.value = 'idle' }
}
function close() { if (phase.value === 'idle') emit('close') }
</script>

<template>
  <el-dialog :model-value="true" :title="`${item.name} · 管理封面`" width="min(520px, 94vw)"
    :close-on-click-modal="false" :close-on-press-escape="phase === 'idle'" :show-close="phase === 'idle'" @close="close">
    <div class="cover-editor">
      <div class="current-cover">
        <span>当前封面</span>
        <CatalogCoverImage :catalog="catalog" :item-id="item.id" :name="item.name" :cover-asset-id="item.coverAssetId"
          :cover-url="item.coverUrl" :cover-url-expires-at="item.coverUrlExpiresAt" />
      </div>
      <label class="file-picker">选择封面图片
        <input type="file" accept="image/jpeg,image/png" :disabled="phase !== 'idle'" @change="selectFile" />
      </label>
      <p class="hint">支持 JPEG、PNG，最大 5MB；单边不超过 6000 像素，总像素不超过 1600 万。点击保存后上传。</p>
      <template v-if="file">
        <img :src="localUrl" :alt="`${item.name}待上传封面预览`" class="local-preview" />
        <p class="filename">{{ file.name }} · {{ Math.ceil(file.size / 1024) }} KB</p>
      </template>
      <el-progress v-if="phase === 'uploading'" :percentage="progress" />
      <p v-if="phase === 'uploading'">{{ progress === 100 ? '文件已发送，正在校验和存储…' : '正在上传…' }}</p>
      <p v-if="phase === 'binding'">正在保存封面关联…</p>
      <el-alert v-if="error" :title="error" type="error" :closable="false" />
    </div>
    <template #footer>
      <el-button v-if="item.coverAssetId" type="danger" plain :disabled="phase !== 'idle'" @click="remove">移除封面</el-button>
      <el-button :disabled="phase !== 'idle'" @click="close">取消</el-button>
      <el-button type="primary" :disabled="!file || phase !== 'idle'" :loading="phase === 'uploading' || phase === 'binding'" @click="save">保存封面</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.cover-editor { display: grid; gap: 12px; }
.current-cover { display: flex; align-items: center; gap: 16px; }
.file-picker { display: grid; gap: 8px; }
.hint, .filename { color: var(--el-text-color-secondary); font-size: 13px; margin: 0; overflow-wrap: anywhere; }
.local-preview { width: 100%; max-height: 240px; object-fit: contain; background: var(--el-fill-color-light); border-radius: 8px; }
</style>
