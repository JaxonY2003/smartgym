<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { refreshCatalogCover, type CoverCatalog } from '@/api/media'

const props = withDefaults(defineProps<{
  catalog?: CoverCatalog
  itemId: number
  presentation?: 'thumbnail' | 'card'
  preview?: boolean
  name: string
  coverAssetId?: number | null
  coverUrl?: string | null
  coverUrlExpiresAt?: string | null
}>(), { catalog: 'EQUIPMENT', presentation: 'thumbnail', preview: true })
const source = ref('')
const failed = ref(false)
const refreshing = ref(false)
let retried = false
let active: AbortController | undefined
watch(() => [props.catalog, props.itemId, props.coverAssetId, props.coverUrl, props.coverUrlExpiresAt], () => {
  active?.abort()
  active = undefined
  source.value = props.coverUrl || ''
  failed.value = false
  refreshing.value = false
  retried = false
}, { immediate: true })
onBeforeUnmount(() => active?.abort())

async function imageError() {
  failed.value = true
  // 普通加载错误不触发循环请求，仅对已到期的地址刷新一次。
  if (retried || !props.coverUrlExpiresAt || Date.parse(props.coverUrlExpiresAt) > Date.now()) return
  retried = true
  refreshing.value = true
  const controller = new AbortController()
  active = controller
  try {
    const cover = await refreshCatalogCover(props.catalog, props.itemId, controller.signal)
    if (controller.signal.aborted) return
    source.value = cover.coverUrl || ''
    failed.value = false
  } catch {
    // 缺图或存储故障显示占位，不打断目录浏览。
  } finally {
    if (active === controller) refreshing.value = false
  }
}
</script>

<template>
  <div class="equipment-cover" :class="{ 'cover-card': presentation === 'card' }" :aria-label="`${name}封面`">
    <el-image v-if="source && !failed" :src="source" :alt="`${name}封面`" fit="contain" loading="lazy"
      :preview-src-list="preview ? [source] : []" preview-teleported hide-on-click-modal @error="imageError">
      <template #placeholder><span class="cover-placeholder">加载中</span></template>
    </el-image>
    <span v-else class="cover-placeholder">{{ refreshing ? '加载中' : source ? '图片暂不可用' : '暂无图片' }}</span>
  </div>
</template>

<style scoped>
.equipment-cover { width: 88px; height: 68px; display: flex; align-items: center; justify-content: center; background: var(--el-fill-color-light); border: 1px solid var(--el-border-color-lighter); border-radius: 6px; overflow: hidden; }
.equipment-cover :deep(.el-image) { width: 100%; height: 100%; cursor: zoom-in; }
.equipment-cover.cover-card { width: 100%; height: auto; aspect-ratio: 4 / 3; border: 0; border-radius: 8px; }
.cover-placeholder { font-size: 12px; color: var(--el-text-color-secondary); text-align: center; }
</style>
