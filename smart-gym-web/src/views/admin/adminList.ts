import { onBeforeUnmount, ref, shallowRef } from 'vue'
import { ElMessageBox } from 'element-plus'
import type { PageData } from '@/types/api/common'

export function textOf(error: unknown) {
  return error instanceof Error ? error.message : '操作失败，请重试。'
}

export function formatTime(time: string | null | undefined) {
  return time ? new Date(time).toLocaleString() : '—'
}

const dateTime = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
})

/** 台账里用的固定宽度时间：2026-12-02 15:32，避免 loale 变体撑乱列宽 */
export function formatDateTime(time: string | null | undefined) {
  if (!time) return '—'
  const at = new Date(time)
  return Number.isNaN(at.getTime()) ? '—' : dateTime.format(at).replaceAll('/', '-')
}

export function publicLink(url: string | null | undefined) {
  if (!url) return undefined
  try {
    const parsed = new URL(url)
    return ['http:', 'https:'].includes(parsed.protocol) ? parsed.href : undefined
  } catch {
    return undefined
  }
}

export async function askReason(title: string) {
  try {
    const result = await ElMessageBox.prompt('请输入操作原因，提交后会写入审计日志。', title, {
      customClass: 'sg-messagebox',
      inputType: 'textarea', inputValidator: (value) => !!value?.trim() && value.trim().length <= 240
        || '请输入 1 至 240 个字符。', confirmButtonText: '确认提交', cancelButtonText: '取消',
    })
    return result.value.trim()
  } catch {
    return null
  }
}

export function useAdminList<T>(fetch: (page: number, pageSize: number, signal: AbortSignal) => Promise<PageData<T>>) {
  const page = ref(1)
  const pageSize = 20
  const rows = shallowRef<T[]>([])
  const total = ref(0)
  const loading = ref(false)
  const error = ref('')
  let active: AbortController | undefined
  onBeforeUnmount(() => active?.abort())

  async function load(next = page.value) {
    active?.abort()
    const controller = new AbortController()
    active = controller
    page.value = next
    loading.value = true
    error.value = ''
    rows.value = []
    total.value = 0
    try {
      const result = await fetch(next, pageSize, controller.signal)
      if (controller.signal.aborted) return
      if (next > 1 && next > result.totalPages) {
        await load(Math.max(1, result.totalPages))
        return
      }
      rows.value = result.items
      total.value = result.total
    } catch (failure) {
      if (!controller.signal.aborted) error.value = textOf(failure)
    } finally {
      if (active === controller) loading.value = false
    }
  }

  return { page, pageSize, rows, total, loading, error, load }
}
