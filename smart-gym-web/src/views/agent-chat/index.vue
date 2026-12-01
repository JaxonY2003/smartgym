<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import HomeNav from '@/components/HomeNav.vue'
import MarkdownText from '@/components/agent/MarkdownText.vue'
import WorkoutPlanDraftPreview from '@/components/WorkoutPlanDraftPreview.vue'
import MealRecordDraftPreview from '@/components/MealRecordDraftPreview.vue'
import MealPlanDraftPreview from '@/components/MealPlanDraftPreview.vue'
import * as agentApi from '@/api/agent'
import { streamAgentMessageWithRetry } from '@/utils/agent-stream'
import { errorMessageOf } from '@/constants/errorMessages'
import { useAuthStore } from '@/stores/auth'
import { canConfirmAgentDraft, useAgentConfirmation } from '@/composables/useAgentConfirmation'
import {
  useAgentRunRecovery,
  type RecoveredRunMessages,
  type RecoveryPhase,
  type RecoveryStopReason,
} from '@/composables/useAgentRunRecovery'
import { ApiError } from '@/utils/request'
import { formatDateTime } from '@/utils/datetime'
import type {
  AgentConversation,
  AgentFeedback,
  AgentDraftType,
  AgentMessage,
  AgentMessageCursorPage,
  AgentMealRecordDraft,
  AgentMealPlanDraft,
  AgentRunDetail,
  AgentWorkoutPlanDraft,
  WorkoutAdjustmentRef,
  WorkoutRevisionRef,
  DoneEvent,
  KnowledgeSourceRef,
  PlanPreviewEvent,
  SendMessageRequest,
  ToolCallEvent,
} from '@/types/api/agent'

/* ==================== 会话管理 ==================== */

const conversations = ref<AgentConversation[]>([])
const currentConversationId = ref<string | null>(null)
const sidebarOpen = ref(false)
const isMobile = ref(false)
const agentIndexEl = ref<HTMLElement | null>(null)
const indexToggleEl = ref<HTMLButtonElement | null>(null)
let mobileMedia: MediaQueryList | null = null

function syncViewport() {
  if (!mobileMedia) return
  isMobile.value = mobileMedia.matches
  if (!isMobile.value) sidebarOpen.value = false
}

function onGlobalKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape' || !sidebarOpen.value) return
  sidebarOpen.value = false
  nextTick(() => indexToggleEl.value?.focus())
}

watch(sidebarOpen, async (open) => {
  if (!isMobile.value) return
  await nextTick()
  if (open) agentIndexEl.value?.focus()
  else indexToggleEl.value?.focus()
})

const currentConversation = computed(
  () => conversations.value.find((conversation) => conversation.id === currentConversationId.value) ?? null,
)

function conversationDate(iso: string) {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return ''
  const now = new Date()
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const target = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime()
  const days = Math.round((today - target) / 86400000)
  if (days <= 0) return '今天'
  if (days === 1) return '昨天'
  return `${date.getMonth() + 1} 月 ${date.getDate()} 日`
}

const conversationStatus = ref<AgentConversation['status']>('ACTIVE')
const listLoading = ref(false)
const listError = ref(false)
const listPage = ref(0)
const listTotalPages = ref(0)
const changingConversation = ref(false)
let listRequestVersion = 0
const historyLoading = ref(false)
const earlierHistoryLoading = ref(false)
const earlierHistoryError = ref(false)
const hasEarlierHistory = ref(false)
const earliestHistorySequence = ref<number | null>(null)
let earlierHistoryController: AbortController | null = null
let historyRequestVersion = 0

function resetEarlierHistory() {
  earlierHistoryController?.abort()
  earlierHistoryController = null
  earlierHistoryLoading.value = false
  earlierHistoryError.value = false
  hasEarlierHistory.value = false
  earliestHistorySequence.value = null
  readingHistory.value = false
  readingAnchor = null
}
let disposed = false
const auth = useAuthStore()
let authVersion = 0
const revisionOpening = ref(false)
const revisionRestoring = ref(false)
let revisionRestoreVersion = 0
const revisionContext = ref<(WorkoutRevisionRef & { conversationId: string; ownerId: number }) | null>(null)

function isCurrentOwner(ownerId: number, version: number): boolean {
  return !disposed && auth.isLoggedIn && auth.user?.id === ownerId && authVersion === version
}

async function loadConversations(page = 1) {
  const ownerId = auth.user?.id
  if (!auth.isLoggedIn || ownerId === undefined) return
  const ownerVersion = authVersion
  const requestVersion = ++listRequestVersion
  const status = conversationStatus.value
  const isCurrent = () => isCurrentOwner(ownerId, ownerVersion) && requestVersion === listRequestVersion
  listLoading.value = true
  listError.value = false
  try {
    const data = await agentApi.getConversations({ page, pageSize: 50, status })
    if (!isCurrent()) return
    const loadedIds = new Set(data.items.map((item) => item.id))
    // 保留查询发出后新建的会话，或前几页的结果。
    conversations.value = [...conversations.value.filter((item) => !loadedIds.has(item.id)), ...data.items]
    listPage.value = page
    listTotalPages.value = data.totalPages
  } catch {
    if (isCurrent()) listError.value = true
  } finally {
    if (isCurrent()) listLoading.value = false
  }
}

function clearConversation(preserveRevisionEntry = false) {
  if (preserveRevisionEntry) revisionContext.value = null
  else clearRevisionContext()
  runRecovery.stopAll()
  historyRequestVersion++
  revisionRestoreVersion++
  revisionRestoring.value = false
  resetEarlierHistory()
  historyLoading.value = false
  currentConversationId.value = null
  messages.value = []
  inputText.value = ''
  feedbackVisible.value = false
  feedbackTarget.value = null
}

function resetConversationList(status: AgentConversation['status']) {
  listRequestVersion++
  listLoading.value = false
  listError.value = false
  conversationStatus.value = status
  conversations.value = []
  listPage.value = 0
  listTotalPages.value = 0
}

function switchConversationList(status: AgentConversation['status']) {
  if (streaming.value || changingConversation.value || status === conversationStatus.value) return
  clearConversation()
  clearAdjustmentConversation()
  resetConversationList(status)
  void loadConversations()
}

async function manageConversation(conversation: AgentConversation, action: 'rename' | 'archive' | 'restore' | 'delete') {
  const ownerId = auth.user?.id
  if (!auth.isLoggedIn || ownerId === undefined || streaming.value || changingConversation.value) return
  const ownerVersion = authVersion
  const isCurrent = () => isCurrentOwner(ownerId, ownerVersion)
  changingConversation.value = true
  try {
    if (action === 'rename') {
      let title: string
      try {
        const result = await ElMessageBox.prompt('请输入新的会话标题', '重命名对话', {
          inputValue: conversation.title,
          confirmButtonText: '保存',
          cancelButtonText: '取消',
          inputValidator(value) {
            const text = value.trim()
            if (!text) return '请输入会话标题'
            if (text.length > 255) return '会话标题不能超过 255 个字符'
            return true
          },
        })
        title = result.value.trim()
      } catch {
        return
      }
      if (!isCurrent() || title === conversation.title) return
      const updated = await agentApi.renameConversation(conversation.id, title)
      if (!isCurrent()) return
      // 旧的分页响应可能仍带着改名前的标题。
      listRequestVersion++
      listLoading.value = false
      conversations.value = conversations.value.map((item) =>
        item.id === updated.id ? { ...item, title: updated.title } : item,
      )
      ElMessage.success('对话已重命名')
      return
    }
    if (action === 'delete') {
      try {
        await ElMessageBox.confirm('删除后无法在对话列表中恢复。已保存的计划、记录和偏好会保留。',
          '删除这段对话？', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
      } catch {
        return
      }
      if (!isCurrent()) return
      await agentApi.deleteConversation(conversation.id)
    } else {
      await agentApi.updateConversationStatus(conversation.id, action === 'archive' ? 'ARCHIVED' : 'ACTIVE')
    }
    if (!isCurrent()) return
    if (currentConversationId.value === conversation.id) {
      clearConversation()
      clearAdjustmentConversation()
    }
    conversations.value = conversations.value.filter((item) => item.id !== conversation.id)
    const labels = { archive: '对话已归档', restore: '对话已恢复', delete: '对话已删除' }
    ElMessage.success(labels[action])
    // 新请求使状态变更前发出的列表请求失效。
    await loadConversations()
  } catch (error) {
    if (isCurrent()) {
      ElMessage.error(error instanceof ApiError ? errorMessageOf(error.code) : '操作失败，请稍后重试')
    }
  } finally {
    if (isCurrent()) changingConversation.value = false
  }
}

async function selectConversation(id: string, knownConversation?: AgentConversation) {
  if (changingConversation.value) return
  if (streaming.value) {
    ElMessage.warning('当前对话正在进行中，请稍候切换')
    return
  }
  if (revisionContext.value?.conversationId !== id) clearRevisionContext()
  runRecovery.stopAll()
  currentConversationId.value = id
  if (route.query.adjustmentConversation && conversationStatus.value === 'ACTIVE') void rememberAdjustmentConversation(id)
  messages.value = []
  const restoreVersion = ++revisionRestoreVersion
  const ownerId = auth.user?.id
  const ownerVersion = authVersion
  const isCurrent = () => !disposed && currentConversationId.value === id
    && restoreVersion === revisionRestoreVersion && ownerId !== undefined && isCurrentOwner(ownerId, ownerVersion)
  revisionRestoring.value = true
  try {
    const [history, detail] = await Promise.allSettled([
      loadHistory(id), knownConversation ? Promise.resolve(knownConversation) : agentApi.getConversation(id),
    ])
    if (!isCurrent()) return
    if (history.status === 'rejected' || !history.value) ElMessage.warning('消息历史加载失败，请重新选择会话重试')
    if (detail.status === 'fulfilled' && detail.value.id === id) {
      const revision = detail.value.status === 'ACTIVE' ? detail.value.workoutRevision : null
      revisionContext.value = revision && positiveRouteId(String(revision.planId)) && positiveRouteId(String(revision.planVersion))
        ? { ...revision, conversationId: id, ownerId: ownerId! } : null
    } else {
      clearRevisionContext()
      ElMessage.warning('会话状态暂时无法恢复，请重新选择会话重试')
    }
  } finally {
    if (restoreVersion === revisionRestoreVersion) revisionRestoring.value = false
  }
}

async function loadHistory(conversationId: string): Promise<boolean> {
  const requestVersion = ++historyRequestVersion
  resetEarlierHistory()
  historyLoading.value = true
  const isCurrent = () => !disposed
    && requestVersion === historyRequestVersion
    && currentConversationId.value === conversationId

  try {
    const data = await agentApi.getMessages(conversationId, { page: 1, pageSize: 50 })
    if (!isCurrent()) return false

    // 同一个 Run 只查询一次；个别详情失败时仍保留可读的消息历史。
    const runIds = [...new Set(data.items
      .filter((message) => message.runId)
      .map((message) => message.runId!))]
    const results = await Promise.allSettled(runIds.map((runId) => agentApi.getRunDetail(runId)))
    if (!isCurrent()) return false

    const runs = new Map<string, AgentRunDetail>()
    for (const result of results) {
      if (result.status === 'fulfilled' && result.value.conversationId === conversationId) {
        runs.set(result.value.runId, result.value)
      }
    }

    const assistantRunIds = new Set(data.items
      .filter((message) => message.role === 'ASSISTANT' && message.runId)
      .map((message) => message.runId!))
    const restored: ChatMessage[] = []
    for (const message of data.items) {
      if (message.role !== 'USER' && message.role !== 'ASSISTANT') continue
      const chatMessage: ChatMessage = {
        id: message.id,
        sequenceNo: message.sequenceNo,
        runId: message.runId ?? undefined,
        role: message.role,
        text: message.content,
        done: true,
        messageId: message.role === 'ASSISTANT' ? message.id : undefined,
        feedback: message.feedback,
      }
      const run = message.runId ? runs.get(message.runId) : undefined
      if (message.role === 'ASSISTANT' && run) {
        applyRunDetail(chatMessage, run)
        if (run.status === 'FAILED') chatMessage.text = `⚠️ ${errorMessageOf(run.errorCode ?? undefined, run.errorMessage)}`
      }
      restored.push(chatMessage)
      // 助手消息尚未保存时，用户消息的 runId 也能恢复运行中或失败状态。
      if (message.role === 'USER' && run && !assistantRunIds.has(run.runId)) {
        const placeholder: ChatMessage = {
          id: `recovered_${run.runId}`,
          runId: run.runId,
          role: 'ASSISTANT',
          text: run.status === 'FAILED' ? `⚠️ ${errorMessageOf(run.errorCode ?? undefined, run.errorMessage)}` : '',
          done: run.status !== 'RUNNING',
        }
        applyRunDetail(placeholder, run)
        restored.push(placeholder)
        assistantRunIds.add(run.runId)
      }
    }
    messages.value = restored
    const sequences = data.items.map((message) => message.sequenceNo)
      .filter((value) => Number.isSafeInteger(value) && value > 0)
    earliestHistorySequence.value = sequences.length ? Math.min(...sequences) : null
    hasEarlierHistory.value = data.totalPages > 1 && earliestHistorySequence.value !== null
    for (const runId of runIds) {
      const run = runs.get(runId)
      const hasStoredAssistant = data.items.some((message) => message.role === 'ASSISTANT' && message.runId === runId)
      // 也覆盖“先读历史、随后 Run 才结束”以及首次 Run GET 暂时失败的窗口。
      if (!run || run.status === 'RUNNING' || (run.status !== 'FAILED' && !hasStoredAssistant)) {
        startRunRecovery(conversationId, runId)
      }
    }
    scrollToEnd(true)
    if (runs.size < runIds.length) {
      ElMessage.warning('消息已加载，部分任务状态正在自动查询')
    }
    return true
  } catch {
    return false
  } finally {
    if (isCurrent()) historyLoading.value = false
  }
}

/** 验证游标向前推进；旧后端忽略 pagination 时不能误把页码响应当作旧消息。 */
function validateEarlierPage(page: AgentMessageCursorPage, conversationId: string, before: number) {
  if (!Array.isArray(page.items) || typeof page.hasMore !== 'boolean') throw new Error('历史分页响应不正确')
  let previous = 0
  for (const message of page.items) {
    if (message.conversationId !== conversationId || !Number.isSafeInteger(message.sequenceNo)
      || message.sequenceNo <= previous || message.sequenceNo >= before) throw new Error('历史分页顺序不正确')
    previous = message.sequenceNo
  }
  if (page.hasMore) {
    const first = page.items[0]?.sequenceNo
    if (!first || page.nextBeforeSequenceNo !== first) throw new Error('历史分页游标不正确')
  } else if (page.nextBeforeSequenceNo !== null) throw new Error('历史分页结束标记不正确')
}

async function loadEarlierHistory() {
  const conversationId = currentConversationId.value
  const before = earliestHistorySequence.value
  const ownerId = auth.user?.id
  if (!conversationId || before === null || ownerId === undefined || !auth.isLoggedIn || disposed
    || historyLoading.value || earlierHistoryLoading.value || streaming.value || changingConversation.value
    || !hasEarlierHistory.value) return

  const version = historyRequestVersion
  const ownerVersion = authVersion
  const controller = new AbortController()
  earlierHistoryController = controller
  earlierHistoryLoading.value = true
  earlierHistoryError.value = false
  readingHistory.value = true
  rememberReadingAnchor()
  const isCurrent = () => isCurrentOwner(ownerId, ownerVersion) && version === historyRequestVersion
    && currentConversationId.value === conversationId && earlierHistoryController === controller
    && !controller.signal.aborted

  try {
    const page = await agentApi.getEarlierMessages(conversationId, { beforeSequenceNo: before, pageSize: 50 }, { signal: controller.signal })
    if (!isCurrent()) return
    validateEarlierPage(page, conversationId, before)

    // 跨页的一问一答共用已有助手气泡，不重复读取其任务详情。
    const displayedRuns = new Set(messages.value.filter((item) => item.role === 'ASSISTANT').map((item) => item.runId))
    const runIds = [...new Set(page.items.map((item) => item.runId).filter((id): id is string => !!id && !displayedRuns.has(id)))]
    const runs = new Map<string, AgentRunDetail>()
    let detailFailed = false
    for (let offset = 0; offset < runIds.length; offset += 4) {
      const results = await Promise.allSettled(runIds.slice(offset, offset + 4)
        .map((id) => agentApi.getRunDetail(id, { signal: controller.signal })))
      if (!isCurrent()) return
      for (let index = 0; index < results.length; index++) {
        const result = results[index]!
        const id = runIds[offset + index]!
        if (result.status === 'fulfilled' && result.value.runId === id && result.value.conversationId === conversationId) runs.set(id, result.value)
        else detailFailed = true
      }
    }
    if (!isCurrent()) return

    // 请求等待期间用户可能继续滚动，以合并前的实际阅读位置作为锚点。
    rememberReadingAnchor()
    const restored: ChatMessage[] = []
    const byId = new Map(messages.value.map((item) => [item.id, item]))
    const assistantRunIds = new Set([
      ...messages.value.filter((item) => item.role === 'ASSISTANT').map((item) => item.runId),
      ...page.items.filter((item) => item.role === 'ASSISTANT').map((item) => item.runId),
    ])
    for (const item of page.items) {
      if (item.role !== 'USER' && item.role !== 'ASSISTANT') continue
      const existing = byId.get(item.id) ?? (item.runId
        ? messages.value.find((message) => message.role === item.role && message.runId === item.runId) : undefined)
      if (existing) {
        // 用持久化消息替换同一 Run 的本地占位，保留已有草稿、来源和确认状态。
        existing.id = item.id
        existing.sequenceNo = item.sequenceNo
        existing.text = item.content
        if (item.role === 'ASSISTANT') existing.messageId = item.id
        if (item.feedback) existing.feedback = item.feedback
        continue
      }
      const message: ChatMessage = {
        id: item.id, sequenceNo: item.sequenceNo, runId: item.runId ?? undefined,
        role: item.role, text: item.content, done: true,
        messageId: item.role === 'ASSISTANT' ? item.id : undefined,
        feedback: item.feedback,
      }
      const run = item.runId ? runs.get(item.runId) : undefined
      if (item.role === 'ASSISTANT' && run) {
        applyRunDetail(message, run)
        if (run.status === 'FAILED') message.text = `⚠️ ${errorMessageOf(run.errorCode ?? undefined, run.errorMessage)}`
      }
      restored.push(message)
      byId.set(item.id, message)
      if (item.role === 'USER' && run && !assistantRunIds.has(run.runId)) {
        const placeholder: ChatMessage = {
          id: `recovered_${run.runId}`, runId: run.runId, role: 'ASSISTANT',
          text: run.status === 'FAILED' ? `⚠️ ${errorMessageOf(run.errorCode ?? undefined, run.errorMessage)}` : '',
          done: run.status !== 'RUNNING',
        }
        applyRunDetail(placeholder, run)
        restored.push(placeholder)
        assistantRunIds.add(run.runId)
      }
    }
    messages.value = [...restored, ...messages.value]
    hasEarlierHistory.value = page.hasMore
    earliestHistorySequence.value = page.nextBeforeSequenceNo
    for (const id of runIds) {
      const run = runs.get(id)
      const hasStoredAssistant = messages.value.some((item) => item.role === 'ASSISTANT' && item.runId === id && !!item.messageId)
      if (run && (run.status === 'RUNNING' || (run.status !== 'FAILED' && !hasStoredAssistant))) startRunRecovery(conversationId, id)
    }
    await nextTick()
    if (!isCurrent()) return
    restoreReadingAnchor()
    if (detailFailed) ElMessage.warning('旧消息已加载，部分任务详情暂不可用')
  } catch {
    if (isCurrent()) earlierHistoryError.value = true
  } finally {
    if (earlierHistoryController === controller) {
      earlierHistoryController = null
      earlierHistoryLoading.value = false
    }
  }
}

async function newConversation() {
  if (changingConversation.value) return
  if (streaming.value) {
    ElMessage.warning('当前对话正在进行中，请稍候再开新会话')
    return
  }
  const ownerId = auth.user?.id
  if (!auth.isLoggedIn || ownerId === undefined) return
  const ownerVersion = authVersion
  const historyVersion = historyRequestVersion
  try {
    const conv = await agentApi.createConversation()
    if (!isCurrentOwner(ownerId, ownerVersion) || historyVersion !== historyRequestVersion) return
    runRecovery.stopAll()
    if (conversationStatus.value === 'ARCHIVED') {
      resetConversationList('ACTIVE')
      void loadConversations()
    }
    clearRevisionContext()
    conversations.value.unshift(conv)
    currentConversationId.value = conv.id
    if (route.query.adjustmentConversation) void rememberAdjustmentConversation(conv.id)
    historyRequestVersion++
    revisionRestoreVersion++
    revisionRestoring.value = false
    historyLoading.value = false
    messages.value = []
  } catch {
    // 拦截器已提示
  }
}

/* ==================== 聊天消息模型 ==================== */

interface ToolCallView {
  toolCallId: string
  tool: string
  status: 'running' | 'success' | 'failed'
  durationMs?: number | null
  summary?: string
}

interface ChatMessage {
  id: string
  runId?: string
  sequenceNo?: number
  role: 'USER' | 'ASSISTANT'
  text: string
  done: boolean
  /** 流式过程中的展示数据 */
  statusMessage?: string
  recoveryPhase?: RecoveryPhase | RecoveryStopReason
  recoveryNotice?: string
  toolCalls?: ToolCallView[]
  sources?: KnowledgeSourceRef[]
  /** 计划预览（写操作确认闭环） */
  preview?: {
    runId: string
    draftType: AgentDraftType
    requiresConfirmation: boolean
    warnings: string[]
    assumptions: string[]
    exercisePreference?: PlanPreviewEvent['draft']['exercisePreference']
    mealRecord?: AgentMealRecordDraft
    workoutMealLink?: PlanPreviewEvent['draft']['workoutMealLink']
    adjustment?: PlanPreviewEvent['draft']['adjustment']
    revision?: PlanPreviewEvent['draft']['revision']
    mealPlan?: AgentMealPlanDraft
    workoutPlan?: AgentWorkoutPlanDraft
    workoutPlanSummary?: string
    mealPlanSummary?: string
    expiresAt: string
  }
  /** 反馈 */
  feedback?: AgentFeedback | null
  messageId?: string
}

const messages = ref<ChatMessage[]>([])
const inputText = ref('')
const composerEl = ref<HTMLTextAreaElement | null>(null)

function resizeComposer() {
  const el = composerEl.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = `${Math.min(el.scrollHeight, 168)}px`
}

watch(inputText, () => nextTick(resizeComposer))
let inputComposing = false
let compositionEndedAt = Number.NEGATIVE_INFINITY

function onInputCompositionStart() {
  inputComposing = true
}

function onInputCompositionEnd() {
  inputComposing = false
  compositionEndedAt = performance.now()
}

function onInputKeydown(event: KeyboardEvent) {
  if (event.key !== 'Enter' || event.shiftKey || event.ctrlKey || event.altKey || event.metaKey) return
  // 部分输入法在 compositionend 后才派发确认候选词的 Enter。
  if (inputComposing || event.isComposing || event.keyCode === 229
      || performance.now() - compositionEndedAt < 50) return
  event.preventDefault()
  if (!event.repeat) void sendMessage()
}

const streaming = ref(false)
const chatStatus = computed(() => {
  if (streaming.value) return '正在回答'
  if (historyLoading.value) return '正在加载'
  return conversationStatus.value === 'ARCHIVED' ? '已归档' : '在线'
})

let abortController: AbortController | null = null
/** 取得服务端任务编号后，才允许结束实时接收并查询原任务。 */
const activeStreamRunId = ref<string | null>(null)
const backgroundHandoffPending = ref(false)
const BACKGROUND_HANDOFF_REASON = 'agent:background-handoff'
const messagesEl = ref<HTMLDivElement>()
const messagesContentEl = ref<HTMLDivElement>()
const readingHistory = ref(false)
let readingAnchor: { id: string; offset: number } | null = null
let historyResizeObserver: ResizeObserver | undefined

function rememberReadingAnchor() {
  const container = messagesEl.value
  if (!container || !readingHistory.value) { readingAnchor = null; return }
  const top = container.getBoundingClientRect().top
  const bubble = Array.from(container.querySelectorAll<HTMLElement>('[data-message-id]'))
    .find((element) => element.getBoundingClientRect().bottom > top)
  readingAnchor = bubble ? { id: bubble.dataset.messageId!, offset: bubble.getBoundingClientRect().top - top } : null
}

function restoreReadingAnchor() {
  const container = messagesEl.value
  if (!container || !readingHistory.value || !readingAnchor) return
  const bubble = Array.from(container.querySelectorAll<HTMLElement>('[data-message-id]'))
    .find((element) => element.dataset.messageId === readingAnchor!.id)
  if (!bubble) return
  const delta = bubble.getBoundingClientRect().top - container.getBoundingClientRect().top - readingAnchor.offset
  if (Math.abs(delta) > 0.5) container.scrollTop += delta
}

function onMessageScroll() {
  const container = messagesEl.value
  if (!container) return
  readingHistory.value = container.scrollHeight - container.scrollTop - container.clientHeight > 80
  rememberReadingAnchor()
}

function scrollToEnd(force = false) {
  // 查询恢复、工具和 token 更新不能把正在翻阅历史的用户拉回底部。
  if (!force && readingHistory.value) return
  const conversationId = currentConversationId.value
  nextTick(() => {
    if (disposed || currentConversationId.value !== conversationId || (!force && readingHistory.value)) return
    if (force) { readingHistory.value = false; readingAnchor = null }
    if (messagesEl.value) messagesEl.value.scrollTop = messagesEl.value.scrollHeight
  })
}

onMounted(() => {
  if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
    mobileMedia = window.matchMedia('(max-width: 900px)')
    syncViewport()
    mobileMedia.addEventListener('change', syncViewport)
  }
  if (typeof document !== 'undefined') document.addEventListener('keydown', onGlobalKeydown)
  nextTick(resizeComposer)
  if (typeof ResizeObserver !== 'undefined' && messagesContentEl.value) {
    // 草稿内动作名称等异步内容改变高度时，继续保持当前阅读锚点。
    historyResizeObserver = new ResizeObserver(restoreReadingAnchor)
    historyResizeObserver.observe(messagesContentEl.value)
  }
})

/* ==================== 发送与 SSE 消费 ==================== */

async function ensureConversation(isCurrent: () => boolean): Promise<string | null> {
  if (!isCurrent()) return null
  if (currentConversationId.value) return currentConversationId.value
  try {
    const conv = await agentApi.createConversation()
    if (!isCurrent()) return null
    clearRevisionContext()
    conversations.value.unshift(conv)
    currentConversationId.value = conv.id
    return conv.id
  } catch {
    return null
  }
}

async function sendMessage(text?: string, workoutAdjustment?: WorkoutAdjustmentRef) {
  const content = (text ?? inputText.value).trim()
  const ownerId = auth.user?.id
  if (!content || revisionOpening.value || revisionRestoring.value || streaming.value || historyLoading.value || disposed || !auth.isLoggedIn || ownerId === undefined
    || conversationStatus.value === 'ARCHIVED' || changingConversation.value) return

  // 在第一个 await 前占用发送状态；每次提交独立记录 Run 和请求身份。
  streaming.value = true
  const ownerVersion = authVersion
  const controller = new AbortController()
  abortController = controller
  activeStreamRunId.value = null
  backgroundHandoffPending.value = false
  let conversationId: string | null = null
  let runId: string | undefined
  let assistantMsg: ChatMessage | undefined
  const ownsRequest = () => isCurrentOwner(ownerId, ownerVersion) && abortController === controller
  const isCurrent = () => ownsRequest() && conversationId !== null && currentConversationId.value === conversationId

  function handOffToRunRecovery() {
    if (!isCurrent() || !conversationId || !runId) return
    if (controller.signal.aborted && controller.signal.reason === BACKGROUND_HANDOFF_REASON) {
      ElMessage.info('已转为后台生成，完成后会显示结果；也可以稍后打开会话查看。')
    }
    startRunRecovery(conversationId, runId)
  }

  try {
    conversationId = await ensureConversation(ownsRequest)
    if (!conversationId || !isCurrent()) return
    if (workoutAdjustment) await rememberAdjustmentConversation(conversationId)
    if (!isCurrent()) return

    const userMessage = reactive<ChatMessage>({ id: `local_${crypto.randomUUID()}`, role: 'USER', text: content, done: true })
    const assistant = reactive<ChatMessage>({
      id: `stream_${crypto.randomUUID()}`, role: 'ASSISTANT', text: '', done: false, toolCalls: [],
    })
    assistantMsg = assistant
    messages.value.push(userMessage, assistant)
    inputText.value = ''
    scrollToEnd(true)

    const now = new Date()
    const request: SendMessageRequest = {
      content,
      clientMessageId: `msg_client_${crypto.randomUUID()}`,
      context: {
        date: [now.getFullYear(), String(now.getMonth() + 1).padStart(2, '0'), String(now.getDate()).padStart(2, '0')].join('-'),
        timezone: Intl.DateTimeFormat().resolvedOptions().timeZone,
        workoutAdjustment,
        workoutRevision: !workoutAdjustment && revisionContext.value?.conversationId === conversationId
          && revisionContext.value.ownerId === ownerId
          ? { planId: revisionContext.value.planId, planVersion: revisionContext.value.planVersion }
          : undefined,
      },
    }
    let reusedRun = false
    const canConsume = () => isCurrent() && !controller.signal.aborted
    function rememberRun(id: string) {
      runId = id
      userMessage.runId = id
      assistant.runId = id
      activeStreamRunId.value = id
    }

    const result = await streamAgentMessageWithRetry(conversationId, request, {
      onRunReused(event) {
        if (!canConsume()) return
        reusedRun = true
        rememberRun(event.runId)
        assistant.statusMessage = '正在恢复原任务…'
      },
      onStatus(event) {
        if (!canConsume()) return
        rememberRun(event.runId)
        assistant.statusMessage = event.message
        scrollToEnd()
      },
      onToolCall(event: ToolCallEvent) {
        if (!canConsume()) return
        if (runId && runId !== event.runId) return
        rememberRun(event.runId)
        mergeToolCalls(assistant, [event])
        scrollToEnd()
      },
      onSource(event) {
        if (!canConsume() || !runId || runId !== event.runId) return
        assistant.sources = event.sources
        scrollToEnd()
      },
      onPlanPreview(event) {
        if (!canConsume()) return
        rememberRun(event.runId)
        applyPlanPreview(assistant, event)
        scrollToEnd()
      },
      onToken(token) {
        if (!canConsume()) return
        assistant.text += token
        scrollToEnd()
      },
      onError(event) {
        if (!canConsume()) return
        rememberRun(event.runId)
        activeStreamRunId.value = null
        assistant.text += `${assistant.text ? '\n\n' : ''}⚠️ ${errorMessageOf(event.code, event.message)}`
        assistant.done = true
        assistant.statusMessage = undefined
        runRecovery.stop(event.runId)
        ElMessage.error(errorMessageOf(event.code, event.message))
      },
      onDone(event: DoneEvent) {
        if (!canConsume()) return
        rememberRun(event.runId)
        activeStreamRunId.value = null
        assistant.id = event.messageId
        assistant.messageId = event.messageId
        assistant.done = true
        assistant.statusMessage = undefined
        runRecovery.stop(event.runId)
      },
    }, controller.signal)

    if (!isCurrent()) return
    if (!result.completed || reusedRun) {
      // SSE 消费已经结束后才交接给 GET；正常流式输出期间不轮询同一 Run。
      if (runId) handOffToRunRecovery()
      else assistant.text += `${assistant.text ? '\n\n' : ''}连接已断开，暂未获取到任务编号，请重新打开会话查看。`
    } else if (runId && !assistant.text.trim() && !assistant.preview) {
      // done 只表示任务结束；正文缺失时从已落库结果恢复，不能留下空白消息。
      handOffToRunRecovery()
    }
  } catch (error) {
    if (!isCurrent() || !assistantMsg) return
    // 页面卸载、账户切换等取消，不交接查询，也不提示主动转后台。
    if (controller.signal.aborted && controller.signal.reason !== BACKGROUND_HANDOFF_REASON) return
    if (runId && conversationId) handOffToRunRecovery()
    else {
      const code = (error as { code?: string }).code
      assistantMsg.text += `${assistantMsg.text ? '\n\n' : ''}⚠️ ${errorMessageOf(code)}`
    }
  } finally {
    // 旧请求的 finally 不能清除新请求状态，也不能清除已交接的恢复状态。
    if (abortController === controller) {
      abortController = null
      activeStreamRunId.value = null
      backgroundHandoffPending.value = false
      streaming.value = false
      if (assistantMsg && (!runId || !runRecovery.isRecovering(runId))) {
        assistantMsg.done = true
        assistantMsg.statusMessage = undefined
      }
      scrollToEnd()
    }
  }
}

function isSingleDayMealPlan(value: PlanPreviewEvent['draft']['mealPlan']): value is AgentMealPlanDraft {
  return !!value && typeof value.name === 'string' && typeof value.date === 'string' &&
    Array.isArray(value.meals) && value.meals.length === 3 && !!value.totalNutrition &&
    value.meals.every((meal) => meal && !!meal.estimatedNutrition && Array.isArray(meal.items))
}

function applyPlanPreview(message: ChatMessage, event: PlanPreviewEvent) {
  message.runId = event.runId
  message.preview = {
    runId: event.runId,
    draftType: event.draftType,
    requiresConfirmation: event.requiresConfirmation,
    warnings: event.draft.warnings ?? [],
    assumptions: event.draft.assumptions ?? [],
    workoutPlan: event.draft.workoutPlan,
    adjustment: event.draft.adjustment,
    revision: event.draft.revision,
    exercisePreference: event.draft.exercisePreference,
    mealRecord: event.draft.mealRecord,
    workoutMealLink: event.draft.workoutMealLink,
    mealPlan: isSingleDayMealPlan(event.draft.mealPlan) ? event.draft.mealPlan : undefined,
    workoutPlanSummary: summarizeDraft(event, 'workoutPlan'),
    mealPlanSummary: summarizeDraft(event, 'mealPlan'),
    expiresAt: event.expiresAt,
  }
}

const toolLabels: Record<string, string> = {
  getRecentCompletedWorkouts: '近期训练记录',
  getMyFitnessProfile: '健康档案与训练目标',
}

/** SSE 与 GET 共用合并规则，迟到的运行中快照不能覆盖终态。 */
function mergeToolCalls(message: ChatMessage, incoming: readonly ToolCallEvent[]) {
  const list = message.toolCalls ??= []
  for (const call of incoming) {
    if (call.runId !== message.runId) continue
    const existing = list.find((item) => item.toolCallId === call.toolCallId)
    if (existing && existing.status !== 'running' && call.status === 'running') continue
    if (existing) Object.assign(existing, call)
    else list.push({ ...call })
  }
}

function applyRunDetail(message: ChatMessage, run: AgentRunDetail) {
  message.runId = run.runId
  mergeToolCalls(message, run.toolCalls ?? [])
  if (run.sources) message.sources = run.sources
  confirmation.observe(run)
  message.preview = undefined
  if (!run.draftType || !run.draft || !run.draftExpiresAt) return
  applyPlanPreview(message, {
    runId: run.runId,
    draftType: run.draftType,
    requiresConfirmation: run.status === 'WAITING_CONFIRMATION'
      && run.confirmationStatus === 'PENDING',
    draft: run.draft,
    expiresAt: run.draftExpiresAt,
  })
}

function sourceLink(source: KnowledgeSourceRef) {
  if (!source.sourceUrl) return undefined
  try {
    const url = new URL(source.sourceUrl)
    if ((url.protocol === 'https:' || url.protocol === 'http:') && !url.username && !url.password) return url.href
  } catch {
    return undefined
  }
  return undefined
}

function summarizeDraft(e: PlanPreviewEvent, key: 'workoutPlan' | 'mealPlan'): string | undefined {
  const d = e.draft[key]
  if (!d) return undefined
  const name = (d as { name?: string }).name
  const meals = (d as { meals?: unknown[] }).meals
  const days = (d as { days?: unknown[] }).days
  const parts: string[] = []
  if (name) parts.push(String(name))
  if (days?.length) parts.push(`${days.length} 个训练日`)
  if (meals?.length) parts.push(`${meals.length} 餐`)
  return parts.join(' · ') || '已生成方案'
}

function switchToBackground() {
  const controller = abortController
  if (!streaming.value || !controller || controller.signal.aborted
    || !activeStreamRunId.value || backgroundHandoffPending.value) return

  backgroundHandoffPending.value = true
  // 只结束 SSE 请求，保留控制器身份，供 catch/finally 交接原 Run。
  controller.abort(BACKGROUND_HANDOFF_REASON)
}

/* ==================== 计划确认闭环（8.5） ==================== */

const confirmationReady = ref(false)
const confirmation = useAgentConfirmation({
  confirm: agentApi.confirmRun,
  getRun: agentApi.getRunDetail,
  newKey: () => {
    if (typeof crypto.randomUUID === 'function') return crypto.randomUUID()
    return Array.from(crypto.getRandomValues(new Uint8Array(24)), (byte) => byte.toString(16).padStart(2, '0')).join('')
  },
  storageKey: (runId) => auth.user ? `sg_agent_confirmation:${auth.user.id}:${runId}` : undefined,
  storage: {
    getItem: (key) => sessionStorage.getItem(key),
    setItem: (key, value) => sessionStorage.setItem(key, value),
    removeItem: (key) => sessionStorage.removeItem(key),
  },
})


/** 只为对应 Run 创建/更新占位，避免覆盖其他消息的流式内容。 */
function assistantForRun(runId: string): ChatMessage {
  const existing = messages.value.find((message) => message.role === 'ASSISTANT' && message.runId === runId)
  if (existing) return existing
  const placeholder = reactive<ChatMessage>({ id: `recovered_${runId}`, runId, role: 'ASSISTANT', text: '', done: false })
  const userIndex = messages.value.findIndex((message) => message.role === 'USER' && message.runId === runId)
  if (userIndex >= 0) messages.value.splice(userIndex + 1, 0, placeholder)
  else messages.value.push(placeholder)
  return placeholder
}

async function findRunMessages(run: AgentRunDetail, signal: AbortSignal): Promise<RecoveredRunMessages | undefined> {
  let totalPages = 1
  let user: AgentMessage | undefined
  for (let page = 1; page <= totalPages; page++) {
    signal.throwIfAborted()
    const data = await agentApi.getMessages(run.conversationId, { page, pageSize: 100 }, { signal })
    signal.throwIfAborted()
    if (page === 1) totalPages = data.totalPages
    const belongsToRun = (item: AgentMessage) => item.runId === run.runId && item.conversationId === run.conversationId
    user ??= data.items.find((item) => belongsToRun(item) && item.role === 'USER')
    const assistant = data.items.find((item) => belongsToRun(item) && item.role === 'ASSISTANT')
    if (assistant) return { assistant, user }
  }
  return undefined
}

function applyRecoveredResult(run: AgentRunDetail, stored?: RecoveredRunMessages) {
  if (disposed || currentConversationId.value !== run.conversationId) return
  const message = messages.value.find((item) => item.role === 'ASSISTANT'
    && (item.runId === run.runId || (stored && item.messageId === stored.assistant.id))) ?? assistantForRun(run.runId)
  message.runId = run.runId
  message.done = true
  message.statusMessage = undefined
  message.recoveryPhase = undefined
  message.recoveryNotice = undefined
  if (run.status === 'FAILED') message.text = `⚠️ ${errorMessageOf(run.errorCode ?? undefined, run.errorMessage)}`
  else if (stored) {
    message.id = stored.assistant.id
    message.messageId = stored.assistant.id
    message.sequenceNo = stored.assistant.sequenceNo
    message.text = stored.assistant.content
    if (stored.assistant.feedback) message.feedback = stored.assistant.feedback
  }
  if (stored?.user) {
    const localUser = messages.value.find((item) => item.role === 'USER' && item.runId === run.runId)
    if (localUser) {
      localUser.id = stored.user.id
      localUser.sequenceNo = stored.user.sequenceNo
      localUser.text = stored.user.content
    }
  }
  applyRunDetail(message, run)
  messages.value = messages.value.filter((item) => {
    if (item.role !== 'ASSISTANT' || item === message) return true
    return item.runId !== run.runId && (!stored || item.messageId !== stored.assistant.id)
  })
  scrollToEnd()
}

const runRecovery = useAgentRunRecovery({
  scope: () => {
    const ownerId = auth.user?.id
    const conversationId = currentConversationId.value
    return auth.isLoggedIn && ownerId !== undefined && conversationId ? { ownerId, conversationId } : null
  },
  getRun: (runId, signal) => agentApi.getRunDetail(runId, { signal }),
  getMessages: findRunMessages,
  onProgress(runId, phase) {
    const message = assistantForRun(runId)
    message.done = false
    message.recoveryPhase = phase
    message.recoveryNotice = undefined
    const descriptions: Record<RecoveryPhase, string> = {
      waiting: '服务端仍在处理，正在自动查询结果…',
      retrying: '暂时无法查询结果，正在自动重试…',
      syncing: '任务已结束，正在同步结果…',
    }
    message.statusMessage = descriptions[phase]
    scrollToEnd()
  },
  onSnapshot(run) {
    if (disposed || currentConversationId.value !== run.conversationId) return
    applyRunDetail(assistantForRun(run.runId), run)
    scrollToEnd()
  },
  onResolved: applyRecoveredResult,
  onStopped(runId, reason) {
    const message = assistantForRun(runId)
    message.done = true
    message.statusMessage = undefined
    message.recoveryPhase = reason
    message.recoveryNotice = reason === 'timeout'
      ? '自动等待已结束，可稍后继续查询结果。'
      : '暂时无法查询原任务，请检查登录状态或重新打开会话。'
    scrollToEnd()
  },
  maxWaitMs: 10 * 60_000,
})

function startRunRecovery(conversationId: string, runId: string) {
  if (!disposed && currentConversationId.value === conversationId) runRecovery.start(runId)
}

function retryRunRecovery(message: ChatMessage) {
  if (currentConversationId.value && message.runId) startRunRecovery(currentConversationId.value, message.runId)
}

watch(() => auth.isLoggedIn ? auth.user?.id ?? null : null, (ownerId, previousOwnerId) => {
  authVersion++
  abortController?.abort()
  abortController = null
  activeStreamRunId.value = null
  backgroundHandoffPending.value = false
  streaming.value = false
  // 首次读取登录信息时保留入口；登出或切换已有账号时清除绑定。
  clearConversation(previousOwnerId === null && ownerId !== null)
  resetConversationList('ACTIVE')
  changingConversation.value = false
  confirmationReady.value = ownerId !== null
  if (ownerId !== null) void loadConversations()
}, { flush: 'sync' })

function confirmationState(msg: ChatMessage) {
  return confirmation.stateFor(msg.preview!.runId)
}

function confirmationError(msg: ChatMessage): string {
  const code = confirmationState(msg).errorCode
  if (code === 'RESOURCE_NOT_FOUND' || code === 'HTTP_404') {
    return '无法访问该草稿的确认服务，请刷新会话；若仍失败，请联系管理员。'
  }
  if (code === 'AGENT_CONFIRMATION_CONDITIONS_CHANGED') {
    if (msg.preview?.revision) return '原计划或训练条件已变化，本次未保存。请返回原计划详情重新发起调整。'
    if (msg.preview?.adjustment) return '原计划或训练条件已变化，请回到训练记录重新生成调整草稿。'
    if (msg.preview?.draftType === 'MEAL_RECORD') return '食物条目或营养数据已变化，请重新预览。'
    if (msg.preview?.draftType === 'MEAL_PLAN') return '食物数据或饮食限制已变化，请重新生成饮食计划。'
    if (msg.preview?.draftType === 'WORKOUT_AND_MEAL_PLAN') return '训练或饮食条件已变化，请重新生成联合计划。'
  }
  return errorMessageOf(code)
}

function canConfirmPreview(preview: NonNullable<ChatMessage['preview']>) {
  if (!canConfirmAgentDraft(preview.draftType)) return false
  if (preview.draftType === 'EXERCISE_PREFERENCE') {
    const draft = preview.exercisePreference
    return !!draft && Number.isSafeInteger(draft.exerciseId) && draft.exerciseId > 0
      && typeof draft.exerciseName === 'string' && !!draft.exerciseName.trim()
  }
  if (preview.draftType === 'WORKOUT_AND_MEAL_PLAN') {
    return !!preview.workoutPlan?.days?.length && !!preview.mealPlan && preview.workoutMealLink?.date === preview.mealPlan.date
  }
  return preview.draftType !== 'MEAL_PLAN' || !!preview.mealPlan
}

async function handleConfirm(msg: ChatMessage, accepted: boolean) {
  if (conversationStatus.value === 'ARCHIVED' || changingConversation.value) return
  if (!confirmationReady.value || !msg.done || !msg.preview?.requiresConfirmation || !canConfirmPreview(msg.preview)) return
  const state = confirmationState(msg)
  const previousOutcome = state.outcome
  await confirmation.submit(msg.preview.runId, msg.preview.draftType, accepted)
  if (disposed || previousOutcome || !state.outcome) return
  if (state.outcome === 'CONFIRMED') {
    const message = msg.preview.draftType === 'WORKOUT_AND_MEAL_PLAN'
      ? '训练与饮食计划已保存，可分别查看并激活'
      : msg.preview.draftType === 'MEAL_PLAN'
        ? '饮食计划已保存，可在饮食管理中手动激活'
        : msg.preview.draftType === 'MEAL_RECORD'
          ? '饮食记录已保存'
          : '训练计划已保存，可在训练计划中查看并手动激活'
    ElMessage.success(msg.preview.draftType === 'EXERCISE_PREFERENCE' ? '长期避开偏好已保存' : message)
  } else if (state.outcome === 'REJECTED') {
    ElMessage.info('已拒绝该草稿，可继续对话调整需求')
  } else {
    ElMessage.warning('草稿已过期，请重新生成')
  }
}

function previewStatus(msg: ChatMessage) {
  const state = confirmationState(msg)
  if (state.outcome === 'CONFIRMED') return { text: '已保存', tone: 'done' }
  if (state.outcome === 'REJECTED') return { text: '已拒绝', tone: 'muted' }
  if (state.outcome === 'EXPIRED') return { text: '已过期', tone: 'muted' }
  if (state.phase === 'submitting') return { text: '提交中', tone: 'busy' }
  if (state.phase === 'checking') return { text: '核实中', tone: 'busy' }
  if (state.unresolved) return { text: '结果待核实', tone: 'alert' }
  if (msg.preview?.requiresConfirmation) return { text: '待确认', tone: 'pending' }
  return { text: '已结束', tone: 'muted' }
}

function mealLinkDayLabel(link: NonNullable<ChatMessage['preview']>['workoutMealLink']) {
  if (!link) return ''
  if (link.dayType === 'TRAINING_DAY') {
    return `训练日${link.estimatedMinutes ? `（预计 ${link.estimatedMinutes} 分钟）` : ''}`
  }
  if (link.dayType === 'REST_DAY') return '休息日'
  return '当天不在本次训练计划日期内'
}

function retryAccepted(msg: ChatMessage): boolean {
  return confirmationState(msg).attempt?.payload.accepted ?? true
}

function savedPlanLocation(msg: ChatMessage) {
  const plan = confirmationState(msg).createdResources.find((resource) => resource.type === 'WORKOUT_PLAN')
  return { path: '/workout-plan', query: plan ? { planId: String(plan.id) } : {} }
}

function prepareNewDraft(msg: ChatMessage) {
  const type = msg.preview?.draftType
  if (type === 'WORKOUT_AND_MEAL_PLAN') {
    const date = msg.preview?.mealPlan?.date
    inputText.value = `请重新生成训练与饮食联合计划，${date ? `三餐安排在 ${date}` : '并安排一天三餐'}。`
  } else if (type === 'MEAL_PLAN') {
    const date = msg.preview?.mealPlan?.date
    inputText.value = date ? `请重新安排 ${date} 的三餐。` : '请帮我安排一天的三餐。'
  } else if (type === 'EXERCISE_PREFERENCE') {
    inputText.value = `以后别给我安排${msg.preview?.exercisePreference?.exerciseName ?? '这个动作'}。`
  } else if (type === 'MEAL_RECORD') {
    inputText.value = '请记录我的饮食：'
  } else {
    inputText.value = '请根据我当前的健康档案和可用器械，重新生成一份训练计划。'
  }
  scrollToEnd()
}

/* ==================== 消息反馈（8.6） ==================== */

const feedbackVisible = ref(false)
const feedbackTarget = ref<ChatMessage | null>(null)
const feedbackRating = ref(5)
const feedbackComment = ref('')
const feedbackSaving = ref(false)
const feedbackError = ref('')
const feedbackTexts = ['很不满意', '不太满意', '一般', '比较满意', '非常满意']
const feedbackPanel = ref<HTMLElement | null>(null)
let feedbackReturnFocus: HTMLElement | null = null

watch(feedbackVisible, async (open) => {
  if (open) {
    await nextTick()
    feedbackPanel.value?.focus()
  } else if (feedbackReturnFocus?.isConnected) {
    feedbackReturnFocus.focus()
    feedbackReturnFocus = null
  }
})
let feedbackVersion = 0
let feedbackController: AbortController | null = null

function resetFeedback() {
  feedbackVersion++
  feedbackController?.abort()
  feedbackController = null
  feedbackSaving.value = false
  feedbackVisible.value = false
  feedbackTarget.value = null
  feedbackRating.value = 5
  feedbackComment.value = ''
  feedbackError.value = ''
}

watch([currentConversationId, () => auth.isLoggedIn ? auth.user?.id ?? null : null], resetFeedback, { flush: 'sync' })

function openFeedback(msg: ChatMessage) {
  if (feedbackSaving.value || !msg.done || msg.role !== 'ASSISTANT' || !msg.messageId
    || !auth.isLoggedIn || !messages.value.includes(msg)
    || (conversationStatus.value === 'ARCHIVED' && !msg.feedback)) return
  resetFeedback()
  feedbackTarget.value = msg
  feedbackReturnFocus = typeof document !== 'undefined' && typeof HTMLElement !== 'undefined'
    && document.activeElement instanceof HTMLElement ? document.activeElement : null
  feedbackRating.value = msg.feedback?.rating ?? 5
  feedbackComment.value = msg.feedback?.comment ?? ''
  feedbackVisible.value = true
}

async function submitFeedback() {
  const target = feedbackTarget.value
  const conversationId = currentConversationId.value
  const ownerId = auth.user?.id
  if (feedbackSaving.value || !feedbackVisible.value || !target?.messageId || target.feedback || !conversationId
    || !auth.isLoggedIn || ownerId === undefined || conversationStatus.value !== 'ACTIVE') return
  if (!Number.isInteger(feedbackRating.value) || feedbackRating.value < 1 || feedbackRating.value > 5) {
    feedbackError.value = '请选择 1～5 星评分'
    return
  }
  if (feedbackComment.value.length > 200) {
    feedbackError.value = '补充说明最多 200 字'
    return
  }
  const ownerVersion = authVersion
  const version = ++feedbackVersion
  const controller = new AbortController()
  feedbackController = controller
  const messageId = target.messageId
  const payload = { messageId, rating: feedbackRating.value, comment: feedbackComment.value.trim() || undefined }
  const isCurrent = () => isCurrentOwner(ownerId, ownerVersion)
    && currentConversationId.value === conversationId && version === feedbackVersion
  const applySaved = (saved: AgentFeedback) => {
    if (!isCurrent()) return
    target.feedback = saved
    const current = messages.value.find((item) => item.messageId === messageId)
    if (current) current.feedback = saved
    feedbackTarget.value = current ?? target
    feedbackRating.value = saved.rating
    feedbackComment.value = saved.comment ?? ''
  }
  feedbackError.value = ''
  feedbackSaving.value = true
  try {
    const saved = await agentApi.submitFeedback(conversationId, payload, { signal: controller.signal })
    if (!isCurrent()) return
    applySaved(saved)
    ElMessage.success('感谢你的反馈')
    feedbackVisible.value = false
  } catch (error) {
    if (!isCurrent()) return
    if (error instanceof ApiError && error.code === 'AGENT_FEEDBACK_ALREADY_SUBMITTED') {
      try {
        const saved = await agentApi.getFeedback(conversationId, messageId, { signal: controller.signal })
        if (!isCurrent()) return
        if (saved) {
          applySaved(saved)
          ElMessage.info('该回答已评价，已加载之前的评价')
          return
        }
      } catch {
        if (!isCurrent()) return
      }
      feedbackError.value = '该回答已评价，请重新打开会话查看；暂不支持修改'
    } else {
      feedbackError.value = error instanceof ApiError ? errorMessageOf(error.code) : '评价提交失败，请重试'
    }
  } finally {
    if (isCurrent()) {
      feedbackSaving.value = false
      feedbackController = null
    }
  }
}

/* ==================== 快捷提问与训练反馈入口 ==================== */

const route = useRoute()
const router = useRouter()
const suggestedQuestions = [
  '我想减脂，帮我制定一份四周训练计划',
  '今天练腿，训练前应该吃什么？',
  '我早餐吃了两个鸡蛋和一杯牛奶，帮我记录',
]

const draftTypeLabels: Record<string, string> = {
  WORKOUT_PLAN: '训练计划',
  MEAL_PLAN: '饮食计划',
  WORKOUT_AND_MEAL_PLAN: '训练 + 饮食计划',
  MEAL_RECORD: '饮食记录',
  EXERCISE_PREFERENCE: '长期避开动作',
}

function positiveRouteId(value: unknown): number | undefined {
  if (typeof value !== 'string' || !/^[1-9]\d*$/.test(value)) return undefined
  const id = Number(value)
  return Number.isSafeInteger(id) ? id : undefined
}

const revisionQueryKeys = ['revisionPlanId', 'revisionPlanVersion', 'revisionConversation', 'revisionOwner'] as const

function clearRevisionContext() {
  revisionContext.value = null
  if (!revisionQueryKeys.some((key) => route.query[key] !== undefined)) return
  const query = { ...route.query }
  for (const key of revisionQueryKeys) delete query[key]
  void router.replace({ query })
}

async function exitRevision() {
  if (streaming.value || changingConversation.value || revisionRestoring.value) return
  const context = revisionContext.value
  if (!context) return
  const ownerVersion = authVersion
  changingConversation.value = true
  try {
    await agentApi.dismissWorkoutRevision(context.conversationId)
    if (isCurrentOwner(context.ownerId, ownerVersion) && currentConversationId.value === context.conversationId) {
      clearRevisionContext()
    }
  } catch {
    if (isCurrentOwner(context.ownerId, ownerVersion)) ElMessage.error('退出计划调整失败，请重试')
  } finally {
    changingConversation.value = false
  }
}

function revisionWeekday(day: number): string {
  return ['周一', '周二', '周三', '周四', '周五', '周六', '周日'][day - 1] ?? '未知星期'
}

async function openRevisionFromRoute(): Promise<boolean> {
  if (!revisionQueryKeys.some((key) => route.query[key] !== undefined)) return false
  const planId = positiveRouteId(route.query.revisionPlanId)
  const planVersion = positiveRouteId(route.query.revisionPlanVersion)
  const ownerId = auth.user?.id
  const savedConversation = route.query.revisionConversation
  const savedOwner = positiveRouteId(route.query.revisionOwner)
  const ownerVersion = authVersion
  const historyVersion = historyRequestVersion
  const stillOpening = () => ownerId !== undefined && isCurrentOwner(ownerId, ownerVersion)
    && historyVersion === historyRequestVersion && !streaming.value && !changingConversation.value
  if (!planId || !planVersion || ownerId === undefined
    || route.query.workoutSessionId !== undefined || route.query.workoutFeedbackId !== undefined
    || (savedConversation !== undefined && (typeof savedConversation !== 'string'
      || !/^conv_[a-f0-9]{32}$/.test(savedConversation) || savedOwner !== ownerId))
    || (savedConversation === undefined && route.query.revisionOwner !== undefined)) {
    clearRevisionContext()
    ElMessage.warning('计划调整链接无效或账号已变化，请从计划详情重新发起')
    return true
  }
  revisionOpening.value = true
  try {
    let id: string
    if (typeof savedConversation === 'string') {
      // 由服务端验证会话归属，URL 中的 owner 仅用于防止账号切换后误恢复。
      const conversation = await agentApi.getConversation(savedConversation)
      if (!stillOpening()) return true
      if (conversation.status !== conversationStatus.value) {
        resetConversationList(conversation.status)
        void loadConversations()
      }
      await selectConversation(conversation.id, conversation)
      if (!isCurrentOwner(ownerId, ownerVersion) || currentConversationId.value !== conversation.id) return true
      if (conversation.status !== 'ACTIVE') {
        clearRevisionContext()
        ElMessage.warning('该对话已归档，请从计划详情重新发起调整')
        return true
      }
      id = conversation.id
    } else {
      // 每次从计划详情发起时创建独立会话，避免“周五”等短句误用旧任务。
      const conversation = await agentApi.createConversation()
      if (!stillOpening()) return true
      conversations.value.unshift(conversation)
      currentConversationId.value = conversation.id
      messages.value = []
      id = conversation.id
    }
    revisionContext.value = { planId, planVersion, conversationId: id, ownerId }
    const query = { ...route.query }
    delete query.q
    delete query.adjustmentConversation
    await router.replace({ query: { ...query, revisionPlanId: String(planId), revisionPlanVersion: String(planVersion),
      revisionConversation: id, revisionOwner: String(ownerId) } })
  } catch {
    if (isCurrentOwner(ownerId, ownerVersion)) {
      clearRevisionContext()
      ElMessage.warning('计划调整对话暂时无法打开，请从计划详情重试')
    }
  } finally {
    revisionOpening.value = false
  }
  return true
}

function clearAdjustmentConversation() {
  if (route.query.adjustmentConversation === undefined) return
  const query = { ...route.query }
  delete query.adjustmentConversation
  void router.replace({ query })
}

function rememberAdjustmentConversation(id: string) {
  return router.replace({ query: { ...route.query, adjustmentConversation: id } })
}

onMounted(async () => {
  try {
    if (!auth.user) await auth.fetchCurrentUser()
    confirmationReady.value = true
  } catch {
    ElMessage.warning('登录信息加载失败，请刷新页面后再确认草稿')
  }
  if (disposed) return
  loadConversations()
  if (await openRevisionFromRoute()) return
  const { workoutSessionId, workoutFeedbackId, q, adjustmentConversation, ...otherQuery } = route.query
  if (workoutSessionId !== undefined || workoutFeedbackId !== undefined) {
    const sessionId = positiveRouteId(workoutSessionId)
    const feedbackId = positiveRouteId(workoutFeedbackId)
    // 消费一次入口参数。刷新后由已有的会话与 Run 详情恢复草稿。
    await router.replace({ query: otherQuery })
    if (disposed) return
    if (sessionId === undefined || feedbackId === undefined) {
      ElMessage.warning('训练反馈链接无效，请从训练记录重新发起')
      return
    }
    await sendMessage('根据这次训练反馈调整计划', { sessionId, feedbackId })
  } else if (typeof adjustmentConversation === 'string' && /^conv_[a-f0-9]{32}$/.test(adjustmentConversation)) {
    const ownerId = auth.user?.id
    const ownerVersion = authVersion
    const historyVersion = historyRequestVersion
    const stillOpening = () => ownerId !== undefined && isCurrentOwner(ownerId, ownerVersion)
      && historyVersion === historyRequestVersion && !streaming.value && !changingConversation.value
    try {
      const conversation = await agentApi.getConversation(adjustmentConversation)
      if (!stillOpening()) return
      if (conversation.status !== conversationStatus.value) {
        resetConversationList(conversation.status)
        void loadConversations()
      }
      await selectConversation(conversation.id)
    } catch {
      if (!stillOpening()) return
      clearAdjustmentConversation()
      ElMessage.warning('该对话暂时无法打开，请从会话列表选择')
    }
  } else if (typeof q === 'string' && q) {
    await sendMessage(q)
  }
})

onBeforeUnmount(() => {
  disposed = true
  if (typeof document !== 'undefined') document.removeEventListener('keydown', onGlobalKeydown)
  mobileMedia?.removeEventListener('change', syncViewport)
  mobileMedia = null
  resetFeedback()
  historyResizeObserver?.disconnect()
  earlierHistoryController?.abort()
  historyRequestVersion++
  runRecovery.stopAll()
  abortController?.abort()
  abortController = null
})
</script>

<template>
  <div class="sg-home agent-page">
    <HomeNav />

    <div class="agent-shell">
      <div v-if="sidebarOpen" class="index-scrim" aria-hidden="true" @click="sidebarOpen = false"></div>

      <aside
        id="agent-conversations" ref="agentIndexEl" class="agent-index" :class="{ 'is-open': sidebarOpen }"
        :inert="isMobile && !sidebarOpen ? true : undefined"
        :aria-hidden="isMobile && !sidebarOpen ? 'true' : undefined"
        tabindex="-1" aria-label="会话记录"
      >
        <header class="index-head">
          <div>
            <h2 class="index-head__title">会话记录</h2>
            <p class="index-head__meta">{{ conversations.length }} 段对话</p>
          </div>
          <button type="button" class="index-head__close" aria-label="关闭会话记录" @click="sidebarOpen = false">×</button>
        </header>

        <button type="button" class="new-consult" :disabled="changingConversation" @click="newConversation(); sidebarOpen = false">
          新的咨询
        </button>

        <div class="index-filters" role="group" aria-label="会话状态">
          <button
            type="button" class="index-filter" :class="{ 'is-active': conversationStatus === 'ACTIVE' }"
            :aria-pressed="conversationStatus === 'ACTIVE'" :disabled="streaming || changingConversation"
            @click="switchConversationList('ACTIVE')"
          >进行中</button>
          <button
            type="button" class="index-filter" :class="{ 'is-active': conversationStatus === 'ARCHIVED' }"
            :aria-pressed="conversationStatus === 'ARCHIVED'" :disabled="streaming || changingConversation"
            @click="switchConversationList('ARCHIVED')"
          >已归档</button>
        </div>

        <div class="index-list" :aria-busy="listLoading">
          <p v-if="listLoading && !conversations.length" class="index-state">正在加载会话…</p>

          <div
            v-for="c in conversations" :key="c.id" class="index-row"
            :class="{ 'is-active': c.id === currentConversationId }"
          >
            <button
              type="button" class="index-row__main" :title="c.title" :aria-label="c.title"
              :disabled="changingConversation" @click="selectConversation(c.id); sidebarOpen = false"
            >
              <span class="index-row__title">{{ c.title }}</span>
              <span class="index-row__meta">
                {{ conversationDate(c.createdAt) }}<template v-if="c.workoutRevision">，待完成修订</template>
              </span>
            </button>
            <el-dropdown trigger="click" :disabled="streaming || changingConversation" @command="manageConversation(c, $event)">
              <button type="button" class="index-row__menu" :aria-label="`管理会话：${c.title}`" :disabled="streaming || changingConversation">⋯</button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="rename">重命名</el-dropdown-item>
                  <el-dropdown-item v-if="c.status === 'ACTIVE'" command="archive">归档</el-dropdown-item>
                  <el-dropdown-item v-else command="restore">恢复</el-dropdown-item>
                  <el-dropdown-item command="delete" divided>删除</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>

          <button v-if="listError" type="button" class="index-retry" @click="loadConversations()">加载失败，重试</button>
          <p v-else-if="conversations.length === 0 && !listLoading" class="index-state">
            {{ conversationStatus === 'ARCHIVED' ? '暂无归档会话。' : '还没有会话。先从一个目标开始。' }}
          </p>
          <button
            v-if="!listError && listPage < listTotalPages" type="button" class="index-more"
            :disabled="listLoading" @click="loadConversations(listPage + 1)"
          >{{ listLoading ? '正在加载…' : '加载更多' }}</button>
        </div>

        <p class="index-foot">教练会参考你的档案、训练计划和饮食记录。</p>
      </aside>

      <main class="agent-chat">
        <header class="chat-head">
          <div class="chat-head__main">
            <p class="chat-kicker">AI 健康教练</p>
            <div class="chat-title-row">
              <h1 class="chat-title">{{ currentConversation?.title ?? (conversationStatus === 'ARCHIVED' ? '已归档会话' : '新的咨询') }}</h1>
              <span class="chat-status" :class="{ 'is-live': streaming, 'is-muted': conversationStatus === 'ARCHIVED' }">
                <span class="chat-status__dot" aria-hidden="true"></span>{{ chatStatus }}
              </span>
            </div>
            <p class="chat-sub">结合你的健康档案、当前计划与饮食记录回答。</p>
          </div>
          <div class="chat-head__actions">
            <button
              ref="indexToggleEl" type="button" class="btn btn--quiet chat-index-toggle"
              aria-controls="agent-conversations" :aria-expanded="sidebarOpen"
              @click="sidebarOpen = true"
            >会话</button>
            <button type="button" class="btn btn--line chat-new" :disabled="changingConversation" @click="newConversation">新会话</button>
          </div>
        </header>

        <section v-if="revisionContext" class="revision-context" aria-label="计划修订模式">
          <div class="revision-context__body">
            <p class="revision-context__label">计划修订模式</p>
            <p class="revision-context__title">正在调整计划 #{{ revisionContext.planId }}，版本 {{ revisionContext.planVersion }}</p>
            <p class="revision-context__text">当前支持移动一个训练日。例如：把周三训练移到周五，其他安排保持不变。</p>
          </div>
          <button type="button" class="btn btn--line" :disabled="streaming || changingConversation" @click="exitRevision">退出计划调整</button>
        </section>

        <div ref="messagesEl" class="chat-messages messages" @scroll="onMessageScroll">
          <div ref="messagesContentEl" class="chat-stream messages-content">
            <div v-if="historyLoading" class="chat-loading" :class="{ 'chat-loading--inline': messages.length }">
              <span class="spinner" aria-hidden="true"></span>正在加载对话…
            </div>

            <div v-if="currentConversationId && !historyLoading && (hasEarlierHistory || earlierHistoryError)" class="history-toolbar">
              <button
                type="button" class="history-toolbar__button"
                :disabled="earlierHistoryLoading || streaming || changingConversation"
                @click="loadEarlierHistory"
              >{{ earlierHistoryError ? '加载失败，重试' : earlierHistoryLoading ? '正在加载更早消息…' : '加载更早消息' }}</button>
            </div>
            <p v-else-if="currentConversationId && !historyLoading && messages.length" class="history-start">会话开头</p>

            <div v-if="conversationStatus === 'ARCHIVED' && !currentConversationId" class="chat-empty">
              <p class="chat-empty__label">已归档</p>
              <h2>选择一段已归档的对话。</h2>
              <p class="chat-empty__lead">在左侧列表里打开一段记录，或切回进行中的会话。</p>
              <button type="button" class="btn btn--line chat-empty__index" @click="sidebarOpen = true">打开会话列表</button>
            </div>

            <div v-else-if="conversationStatus === 'ACTIVE' && messages.length === 0 && !historyLoading" class="chat-empty">
              <p class="chat-empty__label">我是你的 AI 健康教练</p>
              <h2>今天，先从一个目标开始。</h2>
              <p class="chat-empty__lead">
                告诉我你的目标、每周能练几天、有没有旧伤或不舒服的地方。我会结合你的档案、训练计划和饮食记录来回答。
              </p>
              <p class="chat-empty__prompt-label">可以这样问</p>
              <div class="prompt-list">
                <button
                  v-for="q in suggestedQuestions" :key="q" type="button" class="prompt"
                  :disabled="streaming || changingConversation" @click="sendMessage(q)"
                >{{ q }}</button>
              </div>
            </div>

            <template v-for="msg in messages" :key="msg.id">
              <article v-if="msg.role === 'USER'" class="msg msg--user bubble user" :data-message-id="msg.id">
                <p class="msg__user-text bubble-body">{{ msg.text }}</p>
              </article>

              <article v-else class="msg msg--coach bubble assistant" :data-message-id="msg.id">
                <header class="msg__head">
                  <span class="msg__author">教练</span>
                  <span v-if="!msg.done" class="msg__writing"><span class="msg__writing-dot" aria-hidden="true"></span>正在写</span>
                  <span v-else-if="msg.recoveryNotice" class="msg__writing is-muted">连接中断</span>
                </header>

                <div v-if="!msg.done && msg.statusMessage" class="msg__status status-line" role="status">
                  <span class="spinner" aria-hidden="true"></span>{{ msg.statusMessage }}
                </div>

                <div v-if="msg.recoveryNotice" class="recovery-note" role="status">
                  <p class="recovery-note__text">{{ msg.recoveryNotice }}</p>
                  <button
                    v-if="msg.runId && (msg.recoveryPhase === 'timeout' || msg.recoveryPhase === 'unavailable')"
                    type="button" class="text-link" @click="retryRunRecovery(msg)"
                  >继续查询</button>
                </div>

                <div v-if="msg.text" class="bubble-body"><MarkdownText :text="msg.text" /></div>
                <div v-else-if="!msg.done && !msg.statusMessage" class="msg__status status-line" role="status">
                  <span class="spinner" aria-hidden="true"></span>正在思考…
                </div>

                <div v-if="msg.toolCalls?.length" class="tool-log tool-calls">
                  <p class="tool-log__label">执行过程</p>
                  <div v-for="t in msg.toolCalls" :key="t.toolCallId" class="tool-log__row tool-chip">
                    <span class="tool-log__dot tool-dot" :class="t.status" aria-hidden="true"></span>
                    <span class="tool-log__name tool-name">{{ toolLabels[t.tool] ?? t.tool }}</span>
                    <span v-if="t.summary" class="tool-log__summary tool-summary" :title="t.summary">{{ t.summary }}</span>
                    <span v-if="t.durationMs !== undefined && t.durationMs !== null" class="tool-log__ms tool-ms">{{ t.durationMs }}ms</span>
                  </div>
                </div>

                <section v-if="msg.preview" class="doc preview-card" :class="['doc--' + previewStatus(msg).tone, { settled: confirmationState(msg).outcome }]">
                  <header class="doc__head preview-head">
                    <div>
                      <p class="doc__kind">{{ draftTypeLabels[msg.preview.draftType] ?? msg.preview.draftType }}</p>
                      <p class="doc__sub">{{ msg.preview.requiresConfirmation ? '请核对内容后确认保存' : '这份草稿无需再次确认' }}</p>
                    </div>
                    <span class="doc__stamp" :class="'doc__stamp--' + previewStatus(msg).tone">{{ previewStatus(msg).text }}</span>
                  </header>

                  <div v-if="msg.preview.draftType === 'EXERCISE_PREFERENCE' && msg.preview.exercisePreference" class="doc__preference preview-line">
                    <p class="doc__preference-name">{{ msg.preview.exercisePreference.exerciseName }}</p>
                    <p v-if="!confirmationState(msg).outcome" class="doc__note">保存后，之后生成或调整训练计划时会避开此动作。</p>
                  </div>

                  <p v-if="msg.preview.workoutPlanSummary" class="doc__summary preview-line">{{ msg.preview.workoutPlanSummary }}</p>
                  <p v-if="msg.preview.workoutMealLink" class="doc__context preview-line"><span class="doc__context-date">{{ msg.preview.workoutMealLink.date }}</span> · {{ mealLinkDayLabel(msg.preview.workoutMealLink) }}</p>

                  <MealPlanDraftPreview v-if="msg.preview.mealPlan" :draft="msg.preview.mealPlan" />
                  <p v-else-if="msg.preview.mealPlanSummary" class="doc__summary preview-line">{{ msg.preview.mealPlanSummary }}</p>
                  <MealRecordDraftPreview v-if="msg.preview.mealRecord" :draft="msg.preview.mealRecord" />

                  <section v-if="msg.preview.revision" class="doc__adjust" aria-label="训练日修订差异">
                    <h3 class="doc__section-title">训练日调整</h3>
                    <p class="doc__meta">原计划 #{{ msg.preview.revision.basePlanId }}，版本 {{ msg.preview.revision.basePlanVersion }}</p>
                    <p class="doc__move">{{ revisionWeekday(msg.preview.revision.beforeDayOfWeek) }} → {{ revisionWeekday(msg.preview.revision.afterDayOfWeek) }}</p>
                    <p>动作、组数、目标次数、重量和休息安排保持不变。</p>
                    <p v-if="msg.preview.revision.saveMode === 'UPDATE_DRAFT'">确认后更新原草稿，不新增计划；修改前后的内容会保留记录。</p>
                    <p v-else>确认后另存为修订版，需要手动激活。激活后旧版进入历史版本。</p>
                    <router-link class="text-link" :to="{ path: '/workout-plan', query: { planId: String(msg.preview.revision.basePlanId) } }">查看原计划 / 重新发起调整</router-link>
                  </section>

                  <section v-if="msg.preview.adjustment" class="doc__adjust" aria-label="训练调整差异">
                    <h3 class="doc__section-title">本次调整</h3>
                    <p class="doc__meta">原计划版本 {{ msg.preview.adjustment.basePlanVersion }}</p>
                    <ul class="doc__changes">
                      <li v-for="change in msg.preview.adjustment.changes" :key="change.planExerciseId">
                        <strong>{{ change.exerciseName ?? `动作 ${change.exerciseId}` }}</strong>
                        <span>组数 {{ change.beforeSets }} → {{ change.afterSets }} 组</span>
                        <span v-if="change.history?.length === 3" class="doc__history">
                          最近三次完成 {{ change.history.map(sample => sample.completedSets).join(' / ') }} 组，
                          其中 {{ change.history.filter(sample => sample.completedSets < change.beforeSets).length }}
                          次低于当前计划的 {{ change.beforeSets }} 组
                        </span>
                        <span v-else>本次完成 {{ change.completedSets }} 组</span>
                        <span v-if="change.beforeRestSeconds !== change.afterRestSeconds">
                          休息 {{ change.beforeRestSeconds }} → {{ change.afterRestSeconds }} 秒
                        </span>
                      </li>
                    </ul>
                  </section>

                  <WorkoutPlanDraftPreview v-if="msg.preview.workoutPlan" :plan="msg.preview.workoutPlan" />

                  <div v-if="msg.preview.warnings.length" class="doc__list preview-warnings">
                    <p class="doc__list-label">需要注意</p>
                    <ul>
                      <li v-for="(w, i) in msg.preview.warnings" :key="i">{{ w }}</li>
                    </ul>
                  </div>
                  <div v-if="msg.preview.assumptions.length" class="doc__list preview-assumptions">
                    <p class="doc__list-label">前提</p>
                    <ul>
                      <li v-for="(a, i) in msg.preview.assumptions" :key="i">{{ a }}</li>
                    </ul>
                  </div>

                  <template v-if="confirmationState(msg).outcome === 'CONFIRMED'">
                    <template v-if="msg.preview.draftType === 'EXERCISE_PREFERENCE'">
                      <p class="doc__note">已保存为长期避开偏好。</p>
                      <router-link class="text-link" :to="{ path: '/profile', query: { tab: 'training-preferences' } }" aria-label="管理训练偏好 →">管理训练偏好</router-link>
                    </template>
                    <template v-else-if="msg.preview.draftType === 'WORKOUT_AND_MEAL_PLAN'">
                      <p class="doc__note">两份计划已保存为草稿，可以分别激活。</p>
                      <div class="doc__links">
                        <router-link class="text-link" :to="savedPlanLocation(msg)" aria-label="查看训练计划 →">查看训练计划</router-link>
                        <router-link class="text-link" :to="{ path: '/nutrition', query: { tab: 'meal-plan' } }" aria-label="查看饮食计划 →">查看饮食计划</router-link>
                      </div>
                    </template>
                    <template v-else-if="msg.preview.draftType === 'MEAL_PLAN'">
                      <p class="doc__note">饮食计划已保存为草稿，可在饮食管理中手动激活。</p>
                      <router-link class="text-link" :to="{ path: '/nutrition', query: { tab: 'meal-plan' } }" aria-label="查看饮食计划 →">查看饮食计划</router-link>
                    </template>
                    <router-link v-else-if="msg.preview.draftType === 'MEAL_RECORD'" class="text-link" to="/nutrition">查看饮食记录</router-link>
                    <template v-else>
                      <p v-if="msg.preview.revision?.saveMode === 'UPDATE_DRAFT'" class="doc__note">原草稿已更新，仍需手动激活。</p>
                      <p v-else class="doc__note">计划已保存，尚未自动激活。请前往训练计划查看当前状态并按需激活。</p>
                      <router-link class="text-link" :to="savedPlanLocation(msg)" aria-label="查看训练计划 →">查看训练计划</router-link>
                    </template>
                  </template>

                  <template v-else-if="confirmationState(msg).outcome === 'REJECTED'">
                    <p v-if="msg.preview.draftType === 'EXERCISE_PREFERENCE'" class="doc__note">本次偏好草稿已拒绝。</p>
                    <p v-else class="doc__note">{{ msg.preview.draftType === 'MEAL_RECORD'
                      ? '该草稿已拒绝，未创建饮食记录。'
                      : msg.preview.draftType === 'MEAL_PLAN'
                        ? '该草稿已拒绝，未创建饮食计划。'
                        : msg.preview.draftType === 'WORKOUT_AND_MEAL_PLAN'
                          ? '联合草稿已拒绝，两份计划均未创建。'
                          : '该草稿已拒绝，没有创建训练计划。可以继续对话说明想调整的内容。' }}</p>
                  </template>

                  <template v-else-if="confirmationState(msg).outcome === 'EXPIRED'">
                    <p class="doc__note">该草稿已过期，请按当前情况重新生成。</p>
                    <router-link v-if="msg.preview.adjustment" class="text-link" to="/workout-session">返回训练记录</router-link>
                    <router-link v-else-if="msg.preview.revision" class="text-link" :to="{ path: '/workout-plan', query: { planId: String(msg.preview.revision.basePlanId) } }">返回原计划重新调整</router-link>
                    <button
                      v-else-if="conversationStatus === 'ACTIVE'" type="button" class="btn btn--line doc__retry"
                      @click="prepareNewDraft(msg)"
                    >填写重新生成需求</button>
                  </template>

                  <p v-else-if="conversationStatus === 'ARCHIVED' && msg.preview.requiresConfirmation" class="doc__note">
                    恢复对话后可处理这份草稿。
                  </p>

                  <template v-else-if="msg.preview.requiresConfirmation">
                    <p class="doc__note">确认有效期至 {{ formatDateTime(msg.preview.expiresAt) }}，最终状态以服务端为准。</p>
                    <p v-if="!canConfirmPreview(msg.preview)" class="doc__note">草稿预览不完整，请重新生成后确认。</p>
                    <template v-else>
                      <p v-if="!confirmationReady" class="doc__note">登录信息尚未就绪，请刷新页面后再操作。</p>
                      <p v-if="confirmationState(msg).errorCode" class="doc__error preview-error" role="alert">{{ confirmationError(msg) }}</p>
                      <p v-if="confirmationState(msg).unresolved" class="doc__note" role="status">
                        原操作结果尚未明确。请查询状态或重试原操作，结果明确前无法更改决定。
                      </p>
                      <div class="doc__actions preview-actions">
                        <template v-if="!confirmationState(msg).unresolved">
                          <button
                            type="button" class="btn btn--ink"
                            :disabled="!confirmationReady || !msg.done || confirmation.isBusy(confirmationState(msg)) || !confirmationState(msg).pending"
                            @click="handleConfirm(msg, true)"
                          >确认保存</button>
                          <button
                            type="button" class="btn btn--line"
                            :disabled="!confirmationReady || !msg.done || confirmation.isBusy(confirmationState(msg)) || !confirmationState(msg).pending"
                            @click="handleConfirm(msg, false)"
                          >拒绝</button>
                        </template>
                        <button
                          v-else type="button" class="btn btn--ink"
                          :disabled="!confirmationReady || !msg.done || confirmation.isBusy(confirmationState(msg)) || !confirmationState(msg).pending"
                          @click="handleConfirm(msg, retryAccepted(msg))"
                        >{{ confirmationState(msg).phase === 'submitting'
                          ? '提交中…'
                          : confirmationState(msg).attempt?.payload.accepted ? '重试保存' : '重试拒绝' }}</button>
                        <button
                          type="button" class="btn btn--quiet"
                          :disabled="!confirmationReady || confirmation.isBusy(confirmationState(msg))"
                          @click="confirmation.queryStatus(msg.preview.runId)"
                        >{{ confirmationState(msg).phase === 'checking' ? '查询中…' : '查询状态' }}</button>
                      </div>

                      <div v-if="confirmationState(msg).errorCode === 'AGENT_CONFIRMATION_CONDITIONS_CHANGED' || confirmationState(msg).errorCode === 'AGENT_DRAFT_INVALID'" class="doc__links doc__links--error">
                        <router-link v-if="msg.preview.adjustment" class="text-link" to="/workout-session">返回训练记录</router-link>
                        <router-link v-else-if="msg.preview.revision" class="text-link" :to="{ path: '/workout-plan', query: { planId: String(msg.preview.revision.basePlanId) } }">返回原计划重新调整</router-link>
                        <template v-else>
                          <router-link v-if="msg.preview.draftType === 'WORKOUT_PLAN'" class="text-link" to="/profile">检查健康档案与器械</router-link>
                          <button type="button" class="btn btn--line" @click="prepareNewDraft(msg)">填写重新生成需求</button>
                        </template>
                      </div>
                    </template>
                  </template>
                </section>

                <div v-if="msg.sources?.length" class="msg__sources sources">
                  <p class="msg__sources-label sources-label">参考来源</p>
                  <div class="msg__source-list">
                    <component
                      :is="sourceLink(source) ? 'a' : 'span'"
                      v-for="source in msg.sources"
                      :key="source.documentId"
                      class="msg__source source-chip"
                      :href="sourceLink(source)"
                      target="_blank"
                      rel="noopener noreferrer"
                    >
                      {{ source.title }}（{{ source.version }}{{ source.publishedAt ? ` · ${source.publishedAt}` : '' }}）
                    </component>
                  </div>
                </div>

                <div v-if="msg.done && msg.messageId && (conversationStatus === 'ACTIVE' || msg.feedback)" class="msg__foot">
                  <span class="msg__feedback-q">{{ msg.feedback ? `已评价 ${msg.feedback.rating} / 5` : '这条回答有帮助吗' }}</span>
                  <button
                    type="button" class="text-link" :disabled="feedbackSaving"
                    :aria-label="msg.feedback ? `已评价 ${msg.feedback.rating}★` : '👍 评价'"
                    @click="openFeedback(msg)"
                  >{{ msg.feedback ? '查看评价' : '评价' }}</button>
                </div>
              </article>
            </template>
          </div>
        </div>

        <div v-if="conversationStatus === 'ARCHIVED' && currentConversationId" class="archive-note">
          <p>此对话已归档，恢复后可以继续聊天。</p>
          <button
            v-if="currentConversation" type="button" class="btn btn--line"
            :disabled="streaming || changingConversation"
            @click="currentConversation && manageConversation(currentConversation, 'restore')"
          >恢复对话</button>
        </div>

        <div v-if="conversationStatus === 'ACTIVE'" class="composer input-bar">
          <div class="composer__inner">
            <textarea
              ref="composerEl" v-model="inputText" rows="1" class="composer__input"
              placeholder="说说你的目标、训练条件，或今天的饮食…"
              aria-label="输入你的问题"
              :disabled="revisionRestoring || revisionOpening || streaming || historyLoading || changingConversation"
              @keydown="onInputKeydown"
              @compositionstart="onInputCompositionStart"
              @compositionend="onInputCompositionEnd"
            ></textarea>
            <div class="composer__foot">
              <p class="composer__hint">Enter 发送，Shift + Enter 换行</p>
              <button
                v-if="!streaming" type="button" class="btn btn--ink composer__send"
                :disabled="revisionRestoring || revisionOpening || !inputText.trim() || historyLoading || changingConversation"
                @click="sendMessage()"
              >发送</button>
              <button
                v-else type="button" class="btn btn--line composer__send"
                :disabled="!activeStreamRunId || backgroundHandoffPending"
                :title="'结束实时接收，任务会继续生成；完成后可在会话中查看结果'"
                @click="switchToBackground"
              >{{ backgroundHandoffPending ? '正在转后台…' : activeStreamRunId ? '转为后台生成' : '等待任务接收' }}</button>
            </div>
          </div>
        </div>
      </main>
    </div>

    <Teleport to="body">
      <div v-if="feedbackVisible" class="fb" @click.self="!feedbackSaving && (feedbackVisible = false)">
        <section
          ref="feedbackPanel" class="fb__panel" role="dialog" aria-modal="true" aria-labelledby="fb-title"
          tabindex="-1" @keydown.esc.stop="!feedbackSaving && (feedbackVisible = false)"
        >
          <header class="fb__head">
            <div>
              <p class="fb__kicker">回答反馈</p>
              <h2 id="fb-title">{{ feedbackTarget?.feedback ? '已保存的评价' : '这条回答怎么样？' }}</h2>
            </div>
            <button type="button" class="fb__close" aria-label="关闭" :disabled="feedbackSaving" @click="feedbackVisible = false">×</button>
          </header>

          <div class="fb__rating" role="group" aria-label="回答评分">
            <button
              v-for="n in 5" :key="n" type="button" class="fb__star el-rate__item"
              :class="{ 'is-on': n <= feedbackRating }"
              :disabled="feedbackSaving || !!feedbackTarget?.feedback"
              :aria-label="`${n} 星`" :aria-pressed="feedbackRating === n"
              @click="feedbackRating = n"
            >★</button>
            <span class="fb__rating-text">{{ feedbackTexts[feedbackRating - 1] }}</span>
          </div>

          <textarea
            v-model="feedbackComment" class="fb__comment"
            :readonly="!!feedbackTarget?.feedback" :disabled="feedbackSaving"
            rows="3" maxlength="200" placeholder="补充说明（选填，最多 200 字）" aria-label="补充说明"
          ></textarea>
          <p v-if="feedbackTarget?.feedback" class="fb__hint">评价已保存，暂不支持修改。</p>
          <p v-if="feedbackError" class="fb__error el-alert" role="alert">{{ feedbackError }}</p>

          <footer class="fb__foot">
            <button type="button" class="btn btn--line" :disabled="feedbackSaving" @click="feedbackVisible = false">
              {{ feedbackTarget?.feedback ? '关闭' : '取消' }}
            </button>
            <button
              v-if="!feedbackTarget?.feedback" type="button" class="btn btn--ink"
              :disabled="feedbackSaving" aria-label="提交" @click="submitFeedback"
            >{{ feedbackSaving ? '提交中…' : '提交评价' }}</button>
          </footer>
        </section>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
/* ==================== 页面骨架 ==================== */

.agent-page {
  --el-color-primary: var(--sg-ink);
  --el-color-primary-light-3: #3c4741;
  --el-color-primary-light-5: #6d766f;
  --el-color-primary-light-7: #a8afa8;
  --el-color-primary-light-8: #c9cec7;
  --el-color-primary-light-9: #eef0e9;
  --el-color-primary-dark-2: #000000;
  --el-border-radius-base: 2px;
  --el-border-radius-small: 1px;
  --el-border-color: var(--sg-rule);
  --el-border-color-light: var(--sg-rule);
  --el-border-color-lighter: #e6e9e1;
  --el-text-color-primary: var(--sg-ink);
  --el-text-color-regular: var(--sg-ink-2);
  --el-text-color-secondary: var(--sg-ink-3);
  --el-text-color-placeholder: var(--sg-ink-3);
  --el-fill-color-blank: var(--sg-surface);
  --el-fill-color-light: var(--sg-paper);
  --el-fill-color-lighter: #f7f8f4;
  --el-bg-color: var(--sg-surface);
  --el-bg-color-overlay: var(--sg-surface);
  --el-font-family: var(--sg-font-body);
  height: 100vh;
  height: 100dvh;
  overflow: hidden;
}

.index-scrim {
  display: none;
}

.agent-shell {
  display: grid;
  grid-template-columns: 284px minmax(0, 1fr);
  gap: 26px;
  width: min(100%, var(--sg-container));
  height: calc(100vh - 72px);
  height: calc(100dvh - 72px);
  min-height: 0;
  margin: 0 auto;
  padding: 18px var(--sg-gutter) 24px;
}

/* ==================== 会话索引 ==================== */

.agent-index {
  display: flex;
  flex-direction: column;
  min-height: 0;
  padding-top: 2px;
}

.index-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 13px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.index-head__title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  letter-spacing: 0.02em;
}

.index-head__meta {
  margin: 4px 0 0;
  font-size: 11px;
  color: var(--sg-ink-3);
  font-variant-numeric: tabular-nums;
}

.index-head__close {
  display: none;
  width: 36px;
  height: 36px;
  margin: -6px -6px 0 0;
  border: 0;
  background: none;
  color: var(--sg-ink-2);
  font: inherit;
  font-size: 22px;
  line-height: 1;
  cursor: pointer;
}

.new-consult {
  width: 100%;
  height: 44px;
  margin-top: 18px;
  border: 1px solid var(--sg-ink);
  border-radius: 2px;
  background: var(--sg-ink);
  color: #ffffff;
  font: inherit;
  font-size: 13.5px;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease;
}

.new-consult:hover:not(:disabled) {
  border-color: var(--sg-signal);
  background: var(--sg-signal);
}

.new-consult:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.index-filters {
  display: flex;
  gap: 20px;
  margin-top: 20px;
  border-bottom: 1px solid var(--sg-rule);
}

.index-filter {
  position: relative;
  min-height: 36px;
  padding: 0 0 8px;
  border: 0;
  background: none;
  color: var(--sg-ink-3);
  font: inherit;
  font-size: 12.5px;
  cursor: pointer;
}

.index-filter:hover:not(:disabled) {
  color: var(--sg-ink);
}

.index-filter.is-active {
  color: var(--sg-ink);
}

.index-filter.is-active::after {
  content: '';
  position: absolute;
  right: 0;
  bottom: -1px;
  left: 0;
  height: 2px;
  background: var(--sg-signal);
}

.index-filter:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.index-list {
  flex: 1;
  min-height: 0;
  margin-top: 8px;
  overflow-y: auto;
  padding-right: 4px;
  scrollbar-width: thin;
  scrollbar-color: var(--sg-rule-strong) transparent;
}

.index-row {
  display: flex;
  align-items: stretch;
  padding: 9px 0 9px 10px;
  border-bottom: 1px solid var(--sg-rule);
  border-left: 2px solid transparent;
}

.index-row.is-active {
  border-left-color: var(--sg-signal);
  background: var(--sg-surface);
}

.index-row__main {
  flex: 1;
  min-width: 0;
  padding: 2px 4px 2px 0;
  border: 0;
  background: none;
  color: var(--sg-ink);
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.index-row__main:disabled {
  cursor: not-allowed;
}

.index-row__title {
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  font-size: 13px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}

.index-row.is-active .index-row__title {
  font-weight: 500;
}

.index-row__meta {
  display: block;
  margin-top: 4px;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

.index-row__menu {
  flex: none;
  width: 32px;
  border: 0;
  background: none;
  color: var(--sg-ink-3);
  font: inherit;
  font-size: 17px;
  line-height: 1;
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.15s ease, color 0.15s ease;
}

.index-row:hover .index-row__menu,
.index-row:focus-within .index-row__menu,
.index-row.is-active .index-row__menu {
  opacity: 1;
}

.index-row__menu:hover:not(:disabled) {
  color: var(--sg-ink);
}

.index-row__menu:disabled {
  opacity: 0.3;
  cursor: not-allowed;
}

.index-state {
  margin: 16px 0;
  color: var(--sg-ink-3);
  font-size: 12px;
  line-height: 1.7;
}

.index-retry,
.index-more {
  width: 100%;
  min-height: 36px;
  margin-top: 8px;
  border: 1px solid var(--sg-rule);
  border-radius: 2px;
  background: transparent;
  color: var(--sg-ink-2);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.index-retry:hover,
.index-more:hover:not(:disabled) {
  border-color: var(--sg-ink);
  color: var(--sg-ink);
}

.index-more:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.index-foot {
  flex: none;
  margin: 12px 0 0;
  padding-top: 12px;
  border-top: 1px solid var(--sg-rule);
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.65;
}

/* ==================== 对话面板 ==================== */

.agent-chat {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  background: var(--sg-surface);
  border: 1px solid var(--sg-rule);
  border-top: 3px solid var(--sg-ink);
}

.chat-head {
  display: flex;
  flex: none;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 19px 26px 16px;
  border-bottom: 1px solid var(--sg-rule);
}

.chat-head__main {
  min-width: 0;
}

.chat-kicker {
  margin: 0 0 5px;
  color: var(--sg-signal);
  font-size: 10.5px;
  font-weight: 500;
  letter-spacing: 0.16em;
}

.chat-title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.chat-title {
  max-width: 560px;
  margin: 0;
  overflow: hidden;
  font-size: 19px;
  font-weight: 600;
  letter-spacing: -0.01em;
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-status {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 5px;
  padding: 2px 6px;
  border: 1px solid var(--sg-rule);
  color: var(--sg-positive);
  font-size: 10.5px;
  line-height: 1.4;
}

.chat-status__dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
}

.chat-status.is-live {
  border-color: var(--sg-signal-soft);
  background: #fdf8f6;
  color: var(--sg-signal);
}

.chat-status.is-muted {
  color: var(--sg-ink-3);
}

.chat-sub {
  margin: 6px 0 0;
  color: var(--sg-ink-3);
  font-size: 11.5px;
}

.chat-head__actions {
  display: flex;
  flex: none;
  align-items: center;
  gap: 6px;
}

.agent-page .chat-new,
.agent-page .chat-index-toggle {
  display: none;
}

/* ==================== 计划修订提示 ==================== */

.revision-context {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 10px 26px;
  border-bottom: 1px solid var(--sg-signal-soft);
  background: #fdf8f6;
}

.revision-context__body {
  min-width: 0;
}

.revision-context__label {
  margin: 0 0 3px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.12em;
}

.revision-context__title {
  margin: 0;
  font-size: 12.5px;
  font-weight: 600;
}

.revision-context__text {
  margin: 3px 0 0;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.6;
}

/* ==================== 消息滚动区 ==================== */

.chat-messages {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-width: thin;
  scrollbar-color: var(--sg-rule-strong) transparent;
}

.chat-stream {
  width: min(100%, 820px);
  margin: 0 auto;
  padding: 24px 30px 30px;
}

.chat-loading {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 42px 0;
  color: var(--sg-ink-3);
  font-size: 12px;
}

.chat-loading--inline {
  padding: 0 0 18px;
}

.history-toolbar {
  display: flex;
  justify-content: center;
  margin: 2px 0 24px;
}

.history-toolbar__button {
  min-height: 30px;
  padding: 4px 12px;
  border: 1px solid var(--sg-rule);
  border-radius: 2px;
  background: var(--sg-paper);
  color: var(--sg-ink-2);
  font: inherit;
  font-size: 11px;
  cursor: pointer;
}

.history-toolbar__button:hover:not(:disabled) {
  border-color: var(--sg-rule-strong);
  color: var(--sg-ink);
}

.history-toolbar__button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.history-start {
  margin: 0 0 24px;
  color: var(--sg-ink-3);
  font-size: 11px;
  text-align: center;
}

/* ==================== 空状态 ==================== */

.chat-empty {
  padding: clamp(26px, 7vh, 74px) 0 24px;
}

.chat-empty__label {
  margin: 0 0 14px;
  color: var(--sg-signal);
  font-size: 10.5px;
  font-weight: 500;
  letter-spacing: 0.14em;
}

.chat-empty h2 {
  max-width: 560px;
  margin: 0;
  font-size: clamp(30px, 4vw, 44px);
  font-weight: 500;
  letter-spacing: -0.02em;
  line-height: 1.16;
}

.chat-empty__lead {
  max-width: 540px;
  margin: 18px 0 0;
  color: var(--sg-ink-2);
  font-size: 13.5px;
  line-height: 1.85;
}

.chat-empty__prompt-label {
  margin: 30px 0 9px;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  letter-spacing: 0.1em;
}

.prompt-list {
  border-top: 1px solid var(--sg-rule-strong);
}

.prompt {
  display: block;
  width: 100%;
  padding: 13px 2px;
  border: 0;
  border-bottom: 1px solid var(--sg-rule);
  background: none;
  color: var(--sg-ink);
  font: inherit;
  font-size: 13.5px;
  line-height: 1.55;
  text-align: left;
  cursor: pointer;
  transition: color 0.15s ease, padding-left 0.15s ease;
}

.prompt:hover:not(:disabled) {
  padding-left: 8px;
  color: var(--sg-signal);
}

.prompt:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.chat-empty__index {
  display: none;
  margin-top: 20px;
}

/* ==================== 消息 ==================== */

.msg {
  margin: 0 0 32px;
}

.msg:last-child {
  margin-bottom: 0;
}

.msg--user {
  display: flex;
  justify-content: flex-end;
  margin-top: 36px;
}

.msg__user-text {
  max-width: 78%;
  margin: 0;
  padding: 11px 14px;
  border-radius: 2px;
  background: var(--sg-ink);
  color: #ffffff;
  font-size: 14px;
  line-height: 1.72;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.msg--coach {
  padding-top: 2px;
}

.msg__head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
}

.msg__author {
  color: var(--sg-ink-2);
  font-size: 10.5px;
  font-weight: 500;
  letter-spacing: 0.12em;
}

.msg__writing {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--sg-signal);
  font-size: 10.5px;
}

.msg__writing.is-muted {
  color: var(--sg-ink-3);
}

.msg__writing-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
  animation: sg-pulse 1.4s ease-in-out infinite;
}

.msg__status {
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 0 0 10px;
  color: var(--sg-ink-3);
  font-size: 12px;
  line-height: 1.6;
}

.recovery-note {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin: 10px 0;
  padding: 9px 12px;
  border-left: 2px solid var(--sg-yellow);
  background: var(--sg-paper);
}

.recovery-note__text {
  margin: 0;
  color: var(--sg-ink-2);
  font-size: 12px;
  line-height: 1.65;
}

/* ==================== 执行过程 ==================== */

.tool-log {
  margin: 16px 0 0;
  padding: 8px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
}

.tool-log__label {
  margin: 0 0 4px;
  color: var(--sg-ink-3);
  font-size: 10px;
  letter-spacing: 0.1em;
}

.tool-log__row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 2px 0;
  color: var(--sg-ink-2);
  font-size: 11px;
  line-height: 1.6;
}

.tool-log__dot {
  flex: none;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--sg-ink-3);
}

.tool-log__dot.success {
  background: var(--sg-positive);
}

.tool-log__dot.failed {
  background: var(--sg-signal);
}

.tool-log__dot.running {
  background: var(--sg-yellow);
  animation: sg-pulse 1.4s ease-in-out infinite;
}

.tool-log__name {
  flex: none;
}

.tool-log__summary {
  min-width: 0;
  overflow: hidden;
  color: var(--sg-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tool-log__ms {
  flex: none;
  margin-left: auto;
  color: var(--sg-ink-3);
  font-variant-numeric: tabular-nums;
}

/* ==================== 草稿文件 ==================== */

.doc {
  margin-top: 22px;
  padding: 15px 17px 17px;
  overflow-wrap: anywhere;
  border: 1px solid var(--sg-rule-strong);
  background: var(--sg-paper);
}

.doc--done {
  border-color: #b8cbbf;
}

.doc--muted {
  border-color: var(--sg-rule);
}

.doc__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--sg-rule);
}

.doc__kind {
  margin: 0;
  color: var(--sg-ink);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.04em;
}

.doc__sub {
  margin: 4px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
}

.doc__stamp {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  padding: 4px 8px;
  border: 1px solid currentColor;
  color: var(--sg-signal);
  font-size: 10.5px;
  letter-spacing: 0.08em;
  line-height: 1;
  transform: rotate(-2deg);
}

.doc__stamp--done {
  color: var(--sg-positive);
}

.doc__stamp--busy,
.doc__stamp--alert {
  color: var(--sg-yellow);
}

.doc__stamp--muted {
  color: var(--sg-ink-3);
}

.doc__preference {
  padding: 13px 0 3px;
  border-bottom: 1px solid var(--sg-rule);
}

.doc__preference-name {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.doc__summary {
  margin: 12px 0 0;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.7;
}

.doc__context {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 10px;
  margin: 8px 0 0;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.6;
}

.doc__context-date {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.02em;
}

.doc__adjust {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--sg-rule);
}

.doc__section-title {
  margin: 0 0 5px;
  font-size: 12.5px;
  font-weight: 600;
}

.doc__meta {
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 11px;
  line-height: 1.6;
}

.doc__move {
  margin: 7px 0;
  font-size: 15px;
  font-weight: 600;
}

.doc__adjust > p:not(.doc__section-title):not(.doc__meta):not(.doc__move) {
  margin: 5px 0;
  color: var(--sg-ink-2);
  font-size: 12px;
  line-height: 1.7;
}

.doc__changes {
  margin: 8px 0 0;
  padding: 0;
  list-style: none;
}

.doc__changes li {
  display: grid;
  gap: 3px;
  padding: 8px 0;
  border-top: 1px solid var(--sg-rule);
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.65;
}

.doc__changes strong {
  color: var(--sg-ink);
  font-size: 12.5px;
  font-weight: 600;
}

.doc__history {
  color: var(--sg-ink-3);
}

.doc__list {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--sg-rule);
}

.doc__list-label {
  margin: 0 0 4px;
  color: var(--sg-ink-3);
  font-size: 10px;
  letter-spacing: 0.1em;
}

.doc__list ul {
  margin: 0;
  padding-left: 1.2em;
  color: var(--sg-ink-2);
  font-size: 12px;
  line-height: 1.7;
}

.doc__list li + li {
  margin-top: 3px;
}

.doc__note {
  margin: 10px 0 0;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.7;
}

.doc__error {
  margin: 9px 0 0;
  color: var(--sg-signal);
  font-size: 11.5px;
  line-height: 1.7;
}

.doc__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 13px;
}

.doc__links {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 16px;
  margin-top: 10px;
}

.doc__links--error {
  padding-top: 11px;
  border-top: 1px solid var(--sg-rule);
}

.doc__retry {
  margin-top: 10px;
}

.doc :deep(.workout-draft-detail) {
  margin-top: 12px;
  padding-top: 11px;
  border-top-color: var(--sg-rule);
  font-size: 12.5px;
}

.doc :deep(.draft-heading) {
  margin-bottom: 8px;
  font-size: 12px;
  font-weight: 600;
}

.doc :deep(.draft-overview),
.doc :deep(.draft-exercise-metrics) {
  gap: 7px 10px;
}

.doc :deep(.draft-overview dt),
.doc :deep(.draft-exercise-metrics dt) {
  color: var(--sg-ink-3);
  font-size: 10.5px;
}

.doc :deep(.draft-day) {
  border-color: var(--sg-rule);
  border-radius: 0;
  background: var(--sg-surface);
}

.doc :deep(.draft-day-head h5) {
  font-size: 12.5px;
}

.doc :deep(.draft-exercise + .draft-exercise) {
  border-top-color: var(--sg-rule);
}

.doc :deep(.draft-caption),
.doc :deep(.draft-note),
.doc :deep(.draft-duration) {
  color: var(--sg-ink-3);
  font-size: 11px;
}

.doc :deep(.draft-name-warning button) {
  color: var(--sg-ink);
  text-decoration: underline;
  text-underline-offset: 3px;
}

.doc :deep(.meal-plan-draft),
.doc :deep(.meal-draft) {
  margin-top: 12px;
  font-size: 12.5px;
  line-height: 1.7;
}

.doc :deep(.meal-plan-draft__meal) {
  border-inline-start-color: var(--sg-rule-strong);
}

.doc :deep(.portion-notes) {
  border-radius: 0;
  background: var(--sg-surface);
  color: var(--sg-ink-3);
  font-size: 11px;
}

/* ==================== 来源与反馈 ==================== */

.msg__sources {
  margin-top: 15px;
  padding-top: 9px;
  border-top: 1px solid var(--sg-rule);
}

.msg__sources-label {
  margin: 0 0 5px;
  color: var(--sg-ink-3);
  font-size: 10px;
  letter-spacing: 0.1em;
}

.msg__source-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.msg__source {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 2px 8px;
  color: var(--sg-ink-2);
  font-size: 11px;
  line-height: 1.6;
  text-decoration: none;
}

.msg__source {
  overflow-wrap: anywhere;
}

a.msg__source {
  text-decoration: underline;
  text-decoration-color: var(--sg-rule-strong);
  text-underline-offset: 3px;
}

a.msg__source:hover {
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal);
}

.msg__source-meta {
  color: var(--sg-ink-3);
  font-variant-numeric: tabular-nums;
}

.msg__foot {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
}

.msg__feedback-q {
  color: var(--sg-ink-3);
  font-size: 10.5px;
}

/* ==================== 归档与输入区 ==================== */

.archive-note {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 11px 26px;
  border-top: 1px solid var(--sg-rule);
  background: var(--sg-paper);
}

.archive-note p {
  margin: 0;
  color: var(--sg-ink-2);
  font-size: 12px;
  line-height: 1.6;
}

.composer {
  flex: none;
  padding: 13px 26px 15px;
  border-top: 1px solid var(--sg-rule-strong);
  background: var(--sg-surface);
}

.composer__inner {
  width: min(100%, 820px);
  margin: 0 auto;
}

.composer__input {
  display: block;
  width: 100%;
  min-height: 46px;
  max-height: 168px;
  padding: 10px 2px;
  overflow-y: auto;
  border: 0;
  border-bottom: 1px solid var(--sg-rule);
  border-radius: 0;
  outline: none;
  background: transparent;
  color: var(--sg-ink);
  font: inherit;
  font-size: 14px;
  line-height: 1.65;
  resize: none;
}

.composer__input::placeholder {
  color: var(--sg-ink-3);
}

.composer__input:focus {
  border-bottom-color: var(--sg-ink);
}

.composer__input:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.composer__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 9px;
}

.composer__hint {
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
}

.composer__send {
  min-width: 96px;
  min-height: 40px;
  margin-left: auto;
}

/* ==================== 基础控件 ==================== */

.btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 38px;
  padding: 0 14px;
  border: 1px solid transparent;
  border-radius: 2px;
  font: inherit;
  font-size: 12.5px;
  line-height: 1;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease, color 0.15s ease;
}

.btn--ink {
  border-color: var(--sg-ink);
  background: var(--sg-ink);
  color: #ffffff;
}

.btn--ink:hover:not(:disabled) {
  border-color: var(--sg-signal);
  background: var(--sg-signal);
}

.btn--line {
  border-color: var(--sg-rule-strong);
  background: transparent;
  color: var(--sg-ink);
}

.btn--line:hover:not(:disabled) {
  border-color: var(--sg-ink);
}

.btn--quiet {
  min-height: 34px;
  padding: 0 8px;
  border-color: transparent;
  background: transparent;
  color: var(--sg-ink-2);
}

.btn--quiet:hover:not(:disabled) {
  color: var(--sg-ink);
}

.btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.text-link {
  display: inline-flex;
  align-items: center;
  min-height: 24px;
  padding: 0;
  border: 0;
  background: none;
  color: var(--sg-ink);
  font: inherit;
  font-size: 11.5px;
  text-decoration: underline;
  text-decoration-color: var(--sg-rule-strong);
  text-underline-offset: 3px;
  cursor: pointer;
}

.text-link:hover:not(:disabled) {
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal);
}

.text-link:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.spinner {
  flex: none;
  width: 11px;
  height: 11px;
  border: 1.5px solid var(--sg-rule-strong);
  border-top-color: var(--sg-signal);
  border-radius: 50%;
  animation: sg-spin 0.7s linear infinite;
}

@keyframes sg-spin {
  to { transform: rotate(360deg); }
}

@keyframes sg-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.35; }
}

/* ==================== 反馈弹窗 ==================== */

.fb {
  position: fixed;
  inset: 0;
  z-index: 120;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(22, 32, 27, 0.42);
}

.fb__panel {
  width: min(100%, 430px);
  outline: none;
  padding: 22px 22px 20px;
  border: 1px solid var(--sg-rule-strong);
  border-top: 3px solid var(--sg-ink);
  background: var(--sg-surface);
  box-shadow: 0 20px 60px rgba(22, 32, 27, 0.2);
}

.fb__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.fb__kicker {
  margin: 0 0 5px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.14em;
}

.fb__head h2 {
  margin: 0;
  font-size: 19px;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.fb__close {
  width: 36px;
  height: 36px;
  margin: -6px -6px 0 0;
  border: 0;
  background: none;
  color: var(--sg-ink-2);
  font: inherit;
  font-size: 22px;
  line-height: 1;
  cursor: pointer;
}

.fb__rating {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 20px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--sg-rule);
}

.fb__star {
  width: 34px;
  height: 34px;
  padding: 0;
  border: 0;
  background: none;
  color: var(--sg-rule-strong);
  font-size: 26px;
  line-height: 1;
  cursor: pointer;
  transition: color 0.12s ease;
}

.fb__star.is-on {
  color: var(--sg-yellow);
}

.fb__star:hover:not(:disabled) {
  color: var(--sg-yellow);
}

.fb__star:disabled {
  cursor: default;
}

.fb__rating-text {
  margin-left: 6px;
  color: var(--sg-ink-3);
  font-size: 11px;
}

.fb__comment {
  display: block;
  width: 100%;
  min-height: 84px;
  margin-top: 14px;
  padding: 9px 10px;
  border: 1px solid var(--sg-rule);
  border-radius: 2px;
  outline: none;
  background: var(--sg-surface);
  color: var(--sg-ink);
  font: inherit;
  font-size: 12.5px;
  line-height: 1.7;
  resize: vertical;
}

.fb__comment:focus {
  border-color: var(--sg-ink);
}

.fb__hint {
  margin: 9px 0 0;
  color: var(--sg-ink-3);
  font-size: 11px;
}

.fb__error {
  margin: 9px 0 0;
  color: var(--sg-signal);
  font-size: 11.5px;
  line-height: 1.6;
}

.fb__foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 18px;
}

.fb :focus-visible {
  outline: 2px solid var(--sg-signal);
  outline-offset: 2px;
}

/* ==================== 响应式 ==================== */

@media (max-width: 1080px) {
  .agent-shell {
    grid-template-columns: 252px minmax(0, 1fr);
    gap: 20px;
    padding: 16px 24px 20px;
  }

  .chat-head {
    padding: 17px 22px 14px;
  }

  .chat-stream {
    padding: 22px 24px 26px;
  }

  .composer {
    padding: 12px 22px 14px;
  }

  .revision-context,
  .archive-note {
    padding-right: 22px;
    padding-left: 22px;
  }
}

@media (max-width: 900px) {
  .agent-page {
    height: 100vh;
    height: 100dvh;
  }

  .agent-shell {
    grid-template-columns: minmax(0, 1fr);
    gap: 0;
    height: calc(100vh - 62px);
    height: calc(100dvh - 62px);
    padding: 0;
  }

  .index-scrim {
    display: block;
    position: fixed;
    inset: 62px 0 0;
    z-index: 35;
    background: rgba(22, 32, 27, 0.36);
  }

  .agent-index {
    position: fixed;
    top: 62px;
    bottom: 0;
    left: 0;
    z-index: 40;
    width: min(86vw, 340px);
    padding: 16px 18px 14px;
    border-right: 1px solid var(--sg-rule-strong);
    background: var(--sg-paper);
    box-shadow: 14px 0 40px rgba(22, 32, 27, 0.16);
    transform: translateX(-100%);
    transition: transform 0.22s ease;
  }

  .agent-index.is-open {
    transform: translateX(0);
  }

  .agent-page .chat-index-toggle,
  .agent-page .chat-new {
    display: inline-flex;
  }

  .index-head__close {
    display: block;
  }

  .agent-chat {
    height: 100%;
    border-right: 0;
    border-bottom: 0;
    border-left: 0;
    border-top: 2px solid var(--sg-ink);
  }

  .chat-head {
    padding: 13px 18px 11px;
  }

  .chat-kicker {
    font-size: 10px;
  }

  .chat-title {
    max-width: none;
    font-size: 17px;
  }

  .chat-sub {
    display: none;
  }

  .chat-stream {
    padding: 18px 18px 22px;
  }

  .chat-empty {
    padding-top: clamp(22px, 7vh, 56px);
  }

  .chat-empty h2 {
    font-size: 32px;
  }

  .chat-empty__index {
    display: inline-flex;
  }

  .revision-context,
  .archive-note {
    padding-right: 18px;
    padding-left: 18px;
  }

  .composer {
    padding: 10px 16px max(10px, env(safe-area-inset-bottom));
  }

  .composer__hint {
    display: none;
  }

  .msg__user-text {
    max-width: 88%;
  }

  .doc {
    padding: 13px 14px 15px;
  }
}

@media (max-width: 600px) {
  .chat-title-row {
    gap: 6px;
  }

  .chat-title {
    font-size: 16px;
  }

  .chat-status {
    display: none;
  }

  .chat-head__actions {
    gap: 2px;
  }

  .chat-empty h2 {
    font-size: 28px;
  }

  .chat-empty__lead {
    font-size: 13px;
  }

  .chat-empty__prompt-label {
    margin-top: 24px;
  }

  .prompt {
    font-size: 13px;
  }

  .doc__head {
    flex-wrap: wrap;
  }

  .doc__stamp {
    transform: none;
  }

  .msg {
    margin-bottom: 26px;
  }

  .msg--user {
    margin-top: 30px;
  }

  .doc__actions .btn {
    flex: 1 1 auto;
  }

  .fb {
    padding: 14px;
  }

  .fb__panel {
    padding: 18px 16px 16px;
  }
}

@media (max-height: 700px) {
  .chat-empty {
    padding-top: 18px;
  }

  .chat-head {
    padding-top: 11px;
    padding-bottom: 10px;
  }

  .chat-kicker {
    display: none;
  }

  .chat-head__actions .btn {
    min-height: 32px;
  }
}

@media (hover: none) {
  .index-row__menu {
    opacity: 1;
  }
}

@media (prefers-reduced-motion: reduce) {
  .agent-page *,
  .agent-page *::before,
  .agent-page *::after,
  .fb *,
  .fb *::before,
  .fb *::after {
    animation-duration: 0.01ms !important;
    animation-iteration-count: 1 !important;
    transition-duration: 0.01ms !important;
  }
}
</style>
