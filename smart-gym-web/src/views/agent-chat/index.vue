<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Promotion } from '@element-plus/icons-vue'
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
  AgentDraftType,
  AgentMessage,
  AgentMessageCursorPage,
  AgentMealRecordDraft,
  AgentMealPlanDraft,
  AgentRunDetail,
  AgentWorkoutPlanDraft,
  WorkoutAdjustmentRef,
  DoneEvent,
  KnowledgeSourceRef,
  PlanPreviewEvent,
  SendMessageRequest,
  ToolCallEvent,
} from '@/types/api/agent'

/* ==================== 会话管理 ==================== */

const conversations = ref<AgentConversation[]>([])
const currentConversationId = ref<string | null>(null)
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

function clearConversation() {
  runRecovery.stopAll()
  historyRequestVersion++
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

async function selectConversation(id: string) {
  if (changingConversation.value) return
  if (streaming.value) {
    ElMessage.warning('当前对话正在进行中，请稍候切换')
    return
  }
  runRecovery.stopAll()
  currentConversationId.value = id
  if (route.query.adjustmentConversation && conversationStatus.value === 'ACTIVE') void rememberAdjustmentConversation(id)
  messages.value = []
  if (!await loadHistory(id) && currentConversationId.value === id && !disposed) {
    ElMessage.warning('消息历史加载失败，请重新选择会话重试')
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
      }
      const run = message.runId ? runs.get(message.runId) : undefined
      if (message.role === 'ASSISTANT' && run) {
        applyRunDetail(chatMessage, run)
        if (run.status === 'FAILED') chatMessage.text = `⚠️ ${errorMessageOf(run.errorCode ?? undefined)}`
      }
      restored.push(chatMessage)
      // 助手消息尚未保存时，用户消息的 runId 也能恢复运行中或失败状态。
      if (message.role === 'USER' && run && !assistantRunIds.has(run.runId)) {
        const placeholder: ChatMessage = {
          id: `recovered_${run.runId}`,
          runId: run.runId,
          role: 'ASSISTANT',
          text: run.status === 'FAILED' ? `⚠️ ${errorMessageOf(run.errorCode ?? undefined)}` : '',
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
        continue
      }
      const message: ChatMessage = {
        id: item.id, sequenceNo: item.sequenceNo, runId: item.runId ?? undefined,
        role: item.role, text: item.content, done: true,
        messageId: item.role === 'ASSISTANT' ? item.id : undefined,
      }
      const run = item.runId ? runs.get(item.runId) : undefined
      if (item.role === 'ASSISTANT' && run) {
        applyRunDetail(message, run)
        if (run.status === 'FAILED') message.text = `⚠️ ${errorMessageOf(run.errorCode ?? undefined)}`
      }
      restored.push(message)
      byId.set(item.id, message)
      if (item.role === 'USER' && run && !assistantRunIds.has(run.runId)) {
        const placeholder: ChatMessage = {
          id: `recovered_${run.runId}`, runId: run.runId, role: 'ASSISTANT',
          text: run.status === 'FAILED' ? `⚠️ ${errorMessageOf(run.errorCode ?? undefined)}` : '',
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
    conversations.value.unshift(conv)
    currentConversationId.value = conv.id
    if (route.query.adjustmentConversation) void rememberAdjustmentConversation(conv.id)
    historyRequestVersion++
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
    mealPlan?: AgentMealPlanDraft
    workoutPlan?: AgentWorkoutPlanDraft
    workoutPlanSummary?: string
    mealPlanSummary?: string
    expiresAt: string
  }
  /** 反馈 */
  rating?: number
  messageId?: string
}

const messages = ref<ChatMessage[]>([])
const inputText = ref('')
const streaming = ref(false)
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
  if (!content || streaming.value || historyLoading.value || disposed || !auth.isLoggedIn || ownerId === undefined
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
        assistant.text += `${assistant.text ? '\n\n' : ''}⚠️ ${errorMessageOf(event.code)}`
        assistant.done = true
        assistant.statusMessage = undefined
        runRecovery.stop(event.runId)
        ElMessage.error(errorMessageOf(event.code))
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
  if (run.status === 'FAILED') message.text = `⚠️ ${errorMessageOf(run.errorCode ?? undefined)}`
  else if (stored) {
    message.id = stored.assistant.id
    message.messageId = stored.assistant.id
    message.sequenceNo = stored.assistant.sequenceNo
    message.text = stored.assistant.content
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

watch(() => auth.isLoggedIn ? auth.user?.id ?? null : null, (ownerId) => {
  authVersion++
  abortController?.abort()
  abortController = null
  activeStreamRunId.value = null
  backgroundHandoffPending.value = false
  streaming.value = false
  clearConversation()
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

function openFeedback(msg: ChatMessage) {
  feedbackTarget.value = msg
  feedbackRating.value = 5
  feedbackComment.value = ''
  feedbackVisible.value = true
}

async function submitFeedback() {
  if (!feedbackTarget.value?.messageId || !currentConversationId.value) return
  feedbackSaving.value = true
  try {
    await agentApi.submitFeedback(currentConversationId.value, {
      messageId: feedbackTarget.value.messageId,
      rating: feedbackRating.value,
      comment: feedbackComment.value || undefined,
    })
    feedbackTarget.value.rating = feedbackRating.value
    ElMessage.success('感谢你的反馈')
    feedbackVisible.value = false
  } catch {
    // 拦截器已提示
  } finally {
    feedbackSaving.value = false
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
  historyResizeObserver?.disconnect()
  earlierHistoryController?.abort()
  historyRequestVersion++
  runRecovery.stopAll()
  abortController?.abort()
  abortController = null
})
</script>

<template>
  <div class="agent-page">
    <!-- 会话侧栏 -->
    <aside class="conv-panel">
      <el-button type="primary" class="new-btn" :disabled="changingConversation" @click="newConversation">新的咨询</el-button>
      <div class="conv-filters" aria-label="会话列表">
        <el-button
          size="small" :type="conversationStatus === 'ACTIVE' ? 'primary' : 'default'"
          :aria-pressed="conversationStatus === 'ACTIVE'" :disabled="streaming || changingConversation"
          @click="switchConversationList('ACTIVE')"
        >当前会话</el-button>
        <el-button
          size="small" :type="conversationStatus === 'ARCHIVED' ? 'primary' : 'default'"
          :aria-pressed="conversationStatus === 'ARCHIVED'" :disabled="streaming || changingConversation"
          @click="switchConversationList('ARCHIVED')"
        >已归档</el-button>
      </div>
      <div class="conv-list" :aria-busy="listLoading">
        <div v-for="c in conversations" :key="c.id" class="conv-row">
          <button
            class="conv-item" :class="{ active: c.id === currentConversationId }" :title="c.title"
            :disabled="changingConversation" @click="selectConversation(c.id)"
          >
            <span class="conv-title">{{ c.title }}</span>
          </button>
          <el-dropdown trigger="click" :disabled="streaming || changingConversation"
            @command="manageConversation(c, $event)"
          >
            <el-button text class="conv-menu" :aria-label="`管理会话：${c.title}`" :disabled="streaming || changingConversation">⋯</el-button>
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
        <el-button v-if="listError" text size="small" @click="loadConversations()">加载失败，点击重试</el-button>
        <p v-else-if="conversations.length === 0 && !listLoading" class="conv-empty">
          {{ conversationStatus === 'ARCHIVED' ? '暂无归档会话' : '暂无历史会话' }}
        </p>
        <el-button v-if="!listError && listPage < listTotalPages" text size="small"
          :loading="listLoading" @click="loadConversations(listPage + 1)"
        >加载更多</el-button>
      </div>
    </aside>

    <!-- 聊天主区 -->
    <main class="chat-panel">
      <div ref="messagesEl" class="messages" v-loading="historyLoading" @scroll="onMessageScroll">
        <div ref="messagesContentEl" class="messages-content">
        <div v-if="currentConversationId && !historyLoading && (hasEarlierHistory || earlierHistoryError)" class="history-toolbar">
          <el-button text :loading="earlierHistoryLoading" :disabled="streaming || changingConversation"
            @click="loadEarlierHistory"
          >{{ earlierHistoryError ? '加载失败，点击重试' : '加载更早消息' }}</el-button>
        </div>
        <p v-else-if="currentConversationId && !historyLoading && messages.length" class="history-start">已到达会话开头</p>
        <!-- 空状态：快捷提问 -->
        <div v-if="conversationStatus === 'ARCHIVED' && !currentConversationId" class="welcome">
          <p>选择一段已归档的对话查看历史。</p>
        </div>
        <div v-else-if="conversationStatus === 'ACTIVE' && messages.length === 0 && !historyLoading" class="welcome">
          <div class="welcome-icon">💪</div>
          <h3>我是你的 AI 健康教练</h3>
          <p>可以帮你制定训练和饮食计划、解答健康饮食问题、记录每日饮食</p>
          <div class="suggest-list">
            <button v-for="q in suggestedQuestions" :key="q" class="suggest-item" @click="sendMessage(q)">
              {{ q }}
            </button>
          </div>
        </div>

        <template v-for="msg in messages" :key="msg.id">
          <!-- 用户消息 -->
          <div v-if="msg.role === 'USER'" class="bubble user" :data-message-id="msg.id">
            <div class="bubble-body">{{ msg.text }}</div>
          </div>

          <!-- AI 消息 -->
          <div v-else class="bubble assistant" :data-message-id="msg.id">
            <!-- 执行状态 -->
            <div v-if="!msg.done && msg.statusMessage" class="status-line">
              <span class="spinner"></span>{{ msg.statusMessage }}
            </div>

            <div v-if="msg.recoveryNotice" class="recovery-notice" role="status">
              <span>{{ msg.recoveryNotice }}</span>
              <el-button
                v-if="msg.runId && (msg.recoveryPhase === 'timeout' || msg.recoveryPhase === 'unavailable')"
                size="small" link type="primary" @click="retryRunRecovery(msg)"
              >继续查询</el-button>
            </div>

            <!-- 工具调用卡片 -->
            <div v-if="msg.toolCalls?.length" class="tool-calls">
              <div v-for="t in msg.toolCalls" :key="t.toolCallId" class="tool-chip">
                <span class="tool-dot" :class="t.status"></span>
                <span class="tool-name">{{ toolLabels[t.tool] ?? t.tool }}</span>
                <span v-if="t.summary" class="tool-summary" :title="t.summary">{{ t.summary }}</span>
                <span v-if="t.durationMs !== undefined && t.durationMs !== null" class="tool-ms">{{ t.durationMs }}ms</span>
              </div>
            </div>

            <!-- 文本内容 -->
            <div v-if="msg.text" class="bubble-body">{{ msg.text }}</div>
            <div v-else-if="!msg.done && !msg.statusMessage" class="status-line">
              <span class="spinner"></span>正在思考…
            </div>

            <!-- 计划预览卡：处置结果统一来自确认接口或 Run 查询 -->
            <div v-if="msg.preview" class="preview-card" :class="{ settled: confirmationState(msg).outcome }">
              <div class="preview-head">
                <b>📋 {{ draftTypeLabels[msg.preview.draftType] ?? msg.preview.draftType }}</b>
                <el-tag v-if="confirmationState(msg).outcome === 'CONFIRMED'" type="success" size="small">已保存</el-tag>
                <el-tag v-else-if="confirmationState(msg).outcome === 'REJECTED'" type="info" size="small">已拒绝</el-tag>
                <el-tag v-else-if="confirmationState(msg).outcome === 'EXPIRED'" type="info" size="small">已过期</el-tag>
                <el-tag v-else-if="confirmationState(msg).phase === 'submitting'" type="warning" size="small">提交中</el-tag>
                <el-tag v-else-if="confirmationState(msg).phase === 'checking'" type="warning" size="small">正在核实</el-tag>
                <el-tag v-else-if="confirmationState(msg).unresolved" type="warning" size="small">结果待核实</el-tag>
                <el-tag v-else-if="msg.preview.requiresConfirmation" type="warning" size="small">待确认</el-tag>
                <el-tag v-else type="info" size="small">已结束</el-tag>
              </div>

              <div v-if="msg.preview.draftType === 'EXERCISE_PREFERENCE' && msg.preview.exercisePreference" class="preview-line">
                <b>{{ msg.preview.exercisePreference.exerciseName }}</b>
                <div v-if="!confirmationState(msg).outcome">保存后，之后生成或调整训练计划时会避开此动作。</div>
              </div>
              <div v-if="msg.preview.workoutPlanSummary" class="preview-line">
                🏋️ {{ msg.preview.workoutPlanSummary }}
              </div>
              <div v-if="msg.preview.workoutMealLink" class="preview-line">
                {{ msg.preview.workoutMealLink.date }} · {{ msg.preview.workoutMealLink.dayType === 'TRAINING_DAY'
                  ? `训练日${msg.preview.workoutMealLink.estimatedMinutes ? `（预计 ${msg.preview.workoutMealLink.estimatedMinutes} 分钟）` : ''}`
                  : msg.preview.workoutMealLink.dayType === 'REST_DAY' ? '休息日' : '当天不在本次训练计划日期内' }}
              </div>
              <MealPlanDraftPreview v-if="msg.preview.mealPlan" :draft="msg.preview.mealPlan" />
              <div v-else-if="msg.preview.mealPlanSummary" class="preview-line">
                🍱 {{ msg.preview.mealPlanSummary }}
              </div>
              <MealRecordDraftPreview
                v-if="msg.preview.mealRecord"
                :draft="msg.preview.mealRecord"
              />
              <section v-if="msg.preview.adjustment" class="adjustment-preview" aria-label="训练调整差异">
                <h4>本次调整</h4>
                <p>原计划版本 {{ msg.preview.adjustment.basePlanVersion }}</p>
                <ul>
                  <li v-for="change in msg.preview.adjustment.changes" :key="change.planExerciseId">
                    <strong>{{ change.exerciseName ?? `动作 ${change.exerciseId}` }}</strong>
                    <span>组数 {{ change.beforeSets }} → {{ change.afterSets }} 组</span>
                    <span v-if="change.history?.length === 3" class="adjustment-history">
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
              <WorkoutPlanDraftPreview
                v-if="msg.preview.workoutPlan"
                :plan="msg.preview.workoutPlan"
              />
              <div v-if="msg.preview.warnings.length" class="preview-warnings">
                <div v-for="(w, i) in msg.preview.warnings" :key="i">⚠️ {{ w }}</div>
              </div>
              <div v-if="msg.preview.assumptions.length" class="preview-assumptions">
                <span v-for="(a, i) in msg.preview.assumptions" :key="i">· {{ a }}</span>
              </div>

              <template v-if="confirmationState(msg).outcome === 'CONFIRMED'">
                <template v-if="msg.preview.draftType === 'EXERCISE_PREFERENCE'">
                  <p class="preview-hint">已保存为长期避开偏好。</p>
                  <router-link class="preview-link" :to="{ path: '/profile', query: { tab: 'training-preferences' } }">管理训练偏好 →</router-link>
                </template>
                <template v-else-if="msg.preview.draftType === 'WORKOUT_AND_MEAL_PLAN'">
                  <p class="preview-hint">两份计划已保存为草稿，可以分别激活。</p>
                  <router-link class="preview-link" :to="savedPlanLocation(msg)">查看训练计划 →</router-link>
                  <router-link class="preview-link" :to="{ path: '/nutrition', query: { tab: 'meal-plan' } }">查看饮食计划 →</router-link>
                </template>
                <template v-else-if="msg.preview.draftType === 'MEAL_PLAN'">
                  <p class="preview-hint">饮食计划已保存为草稿，可在饮食管理中手动激活。</p>
                  <router-link class="preview-link" :to="{ path: '/nutrition', query: { tab: 'meal-plan' } }">查看饮食计划 →</router-link>
                </template>
                <router-link v-else-if="msg.preview.draftType === 'MEAL_RECORD'" class="preview-link" to="/nutrition">查看饮食记录 →</router-link>
                <template v-else>
                  <p class="preview-hint">计划已保存，尚未自动激活。请前往训练计划查看当前状态并按需激活。</p>
                  <router-link class="preview-link" :to="savedPlanLocation(msg)">查看训练计划 →</router-link>
                </template>
              </template>
              <template v-else-if="confirmationState(msg).outcome === 'REJECTED'">
                <p v-if="msg.preview.draftType === 'EXERCISE_PREFERENCE'" class="preview-hint">本次偏好草稿已拒绝。</p>
                <p v-else class="preview-hint">{{ msg.preview.draftType === 'MEAL_RECORD'
                  ? '该草稿已拒绝，未创建饮食记录。'
                  : msg.preview.draftType === 'MEAL_PLAN'
                    ? '该草稿已拒绝，未创建饮食计划。'
                    : msg.preview.draftType === 'WORKOUT_AND_MEAL_PLAN'
                      ? '联合草稿已拒绝，两份计划均未创建。'
                      : '该草稿已拒绝，没有创建训练计划。可以继续对话说明想调整的内容。' }}</p>
              </template>
              <template v-else-if="confirmationState(msg).outcome === 'EXPIRED'">
                <p class="preview-hint">该草稿已过期，请按当前情况重新生成。</p>
                <router-link v-if="msg.preview.adjustment" class="preview-link" to="/workout-session">返回训练记录</router-link>
                <el-button v-else-if="conversationStatus === 'ACTIVE'" size="small" class="regenerate-btn" @click="prepareNewDraft(msg)">填写重新生成需求</el-button>
              </template>
              <p v-else-if="conversationStatus === 'ARCHIVED' && msg.preview.requiresConfirmation" class="preview-hint">
                恢复对话后可处理这份草稿。
              </p>
              <template v-else-if="msg.preview.requiresConfirmation">
                <p class="preview-hint">确认有效期至 {{ formatDateTime(msg.preview.expiresAt) }}，最终状态以服务端为准。</p>
                <p v-if="!canConfirmPreview(msg.preview)" class="preview-hint">草稿预览不完整，请重新生成后确认。</p>
                <template v-else>
                  <p v-if="!confirmationReady" class="preview-hint">登录信息尚未就绪，请刷新页面后再操作。</p>
                  <p v-if="confirmationState(msg).errorCode" class="preview-error" role="alert">{{ confirmationError(msg) }}</p>
                  <p v-if="confirmationState(msg).unresolved" class="preview-hint" role="status">
                    原操作结果尚未明确。请查询状态或重试原操作，结果明确前无法更改决定。
                  </p>
                  <div class="preview-actions">
                    <template v-if="!confirmationState(msg).unresolved">
                      <el-button
                        type="primary" size="small"
                        :disabled="!confirmationReady || !msg.done || confirmation.isBusy(confirmationState(msg)) || !confirmationState(msg).pending"
                        @click="handleConfirm(msg, true)"
                      >确认保存</el-button>
                      <el-button
                        size="small"
                        :disabled="!confirmationReady || !msg.done || confirmation.isBusy(confirmationState(msg)) || !confirmationState(msg).pending"
                        @click="handleConfirm(msg, false)"
                      >拒绝</el-button>
                    </template>
                    <el-button
                      v-else type="primary" size="small"
                      :loading="confirmationState(msg).phase === 'submitting'"
                      :disabled="!confirmationReady || !msg.done || confirmation.isBusy(confirmationState(msg)) || !confirmationState(msg).pending"
                      @click="handleConfirm(msg, confirmationState(msg).attempt!.payload.accepted)"
                    >{{ confirmationState(msg).attempt?.payload.accepted ? '重试保存' : '重试拒绝' }}</el-button>
                    <el-button
                      size="small" :loading="confirmationState(msg).phase === 'checking'"
                      :disabled="!confirmationReady || confirmation.isBusy(confirmationState(msg))"
                      @click="confirmation.queryStatus(msg.preview.runId)"
                    >查询状态</el-button>
                  </div>
                  <div v-if="confirmationState(msg).errorCode === 'AGENT_CONFIRMATION_CONDITIONS_CHANGED' || confirmationState(msg).errorCode === 'AGENT_DRAFT_INVALID'" class="preview-actions">
                    <router-link v-if="msg.preview.adjustment" class="preview-link" to="/workout-session">返回训练记录</router-link>
                    <template v-else>
                      <router-link v-if="msg.preview.draftType === 'WORKOUT_PLAN'" class="preview-link" to="/profile">检查健康档案与器械</router-link>
                      <el-button size="small" @click="prepareNewDraft(msg)">填写重新生成需求</el-button>
                    </template>
                  </div>
                </template>
              </template>
            </div>

            <!-- 知识来源引用 -->
            <div v-if="msg.sources?.length" class="sources">
              <span class="sources-label">参考来源：</span>
              <component
                :is="sourceLink(source) ? 'a' : 'span'"
                v-for="source in msg.sources"
                :key="source.documentId"
                class="source-chip"
                :href="sourceLink(source)"
                target="_blank"
                rel="noopener noreferrer"
              >
                {{ source.title }}（{{ source.version }}{{ source.publishedAt ? ` · ${source.publishedAt}` : '' }}）
              </component>
            </div>

            <!-- 消息操作 -->
            <div v-if="msg.done && msg.messageId && conversationStatus === 'ACTIVE'" class="msg-actions">
              <button class="action-btn" @click="openFeedback(msg)">
                {{ msg.rating ? `已评价 ${msg.rating}★` : '👍 评价' }}
              </button>
            </div>
          </div>
        </template>
        </div>
      </div>

      <!-- 输入区 -->
      <p v-if="conversationStatus === 'ARCHIVED' && currentConversationId" class="archive-notice">
        此对话已归档，恢复后可以继续聊天。
      </p>
      <div v-if="conversationStatus === 'ACTIVE'" class="input-bar">
        <el-input
          v-model="inputText"
          type="textarea"
          :autosize="{ minRows: 1, maxRows: 4 }"
          placeholder="输入你的问题，如：我想减脂，每周可以练四次，帮我安排训练和饮食"
          :disabled="streaming || historyLoading || changingConversation"
          @keydown.enter.exact.prevent="sendMessage()"
        />
        <el-button
          v-if="!streaming"
          type="primary"
          :icon="Promotion"
          :disabled="!inputText.trim() || historyLoading || changingConversation"
          @click="sendMessage()"
        >
          发送
        </el-button>
        <el-button
          v-else type="info" plain
          :loading="backgroundHandoffPending"
          :disabled="!activeStreamRunId || backgroundHandoffPending"
          title="结束实时接收，任务会继续生成；完成后可在会话中查看结果"
          @click="switchToBackground"
        >{{ activeStreamRunId ? '转为后台生成' : '等待任务接收' }}</el-button>
      </div>
    </main>

    <!-- 反馈弹窗 -->
    <el-dialog v-model="feedbackVisible" title="评价这条回答" width="380px">
      <div class="rating-row">
        <el-rate v-model="feedbackRating" show-text />
      </div>
      <el-input
        v-model="feedbackComment"
        type="textarea"
        :rows="3"
        maxlength="200"
        placeholder="补充说明（选填）"
      />
      <template #footer>
        <el-button @click="feedbackVisible = false">取消</el-button>
        <el-button type="primary" :loading="feedbackSaving" @click="submitFeedback">提交</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.agent-page {
  display: flex;
  gap: 16px;
  height: calc(100vh - 60px - 40px);
  min-height: 480px;
}

/* 会话侧栏 */
.conv-panel {
  width: 220px;
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.new-btn {
  width: 100%;
}
.conv-list {
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.conv-filters, .conv-row {
  display: flex;
  align-items: center;
}
.conv-row {
  gap: 2px;
}
.conv-menu {
  padding-inline: 8px;
}
.archive-notice {
  text-align: center;
  color: var(--el-text-color-secondary);
  padding: 12px;
  margin: 0;
}
.conv-item {
  flex: 1;
  min-width: 0;
  text-align: left;
  font-family: inherit;
  padding: 10px 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: var(--el-bg-color);
  cursor: pointer;
  transition: all 0.15s ease;
}
.conv-item:hover {
  border-color: var(--el-color-primary-light-5);
}
.conv-item.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}
.conv-title {
  font-size: 13px;
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.conv-empty {
  font-size: 12px;
  color: var(--el-text-color-placeholder);
  text-align: center;
  margin-top: 20px;
}

/* 聊天区 */
.chat-panel {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 12px;
  background: var(--el-bg-color);
  overflow: hidden;
}
.messages {
  flex: 1;
  overflow-y: auto;
  overflow-anchor: none;
  padding: 20px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.messages-content {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.history-toolbar, .history-start {
  text-align: center;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  margin: 0;
}

.recovery-notice {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.6;
}

/* 欢迎空态 */
.welcome {
  margin: auto;
  text-align: center;
  max-width: 420px;
}
.welcome-icon {
  font-size: 40px;
  margin-bottom: 8px;
}
.welcome h3 {
  margin: 0 0 8px;
}
.welcome p {
  margin: 0 0 20px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  line-height: 1.6;
}
.suggest-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.suggest-item {
  font-family: inherit;
  font-size: 13px;
  padding: 11px 16px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  background: var(--el-bg-color);
  cursor: pointer;
  transition: all 0.15s ease;
}
.suggest-item:hover {
  border-color: var(--el-color-primary-light-5);
  color: var(--el-color-primary);
}

/* 气泡 */
.bubble {
  display: flex;
  flex-direction: column;
  max-width: 82%;
  min-width: 0;
  overflow-wrap: anywhere;
}
.bubble.user {
  align-self: flex-end;
}
.bubble.user .bubble-body {
  background: var(--el-color-primary);
  color: #fff;
  border-radius: 14px 14px 4px 14px;
  padding: 10px 14px;
  font-size: 14px;
  line-height: 1.6;
  white-space: pre-wrap;
}
.bubble.assistant {
  align-self: flex-start;
  width: 82%;
}
.bubble.assistant .bubble-body {
  background: var(--el-fill-color-light);
  border-radius: 14px 14px 14px 4px;
  padding: 10px 14px;
  font-size: 14px;
  line-height: 1.7;
  white-space: pre-wrap;
}

/* 状态行 */
.status-line {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
  padding: 4px 2px;
}
.spinner {
  width: 13px;
  height: 13px;
  border: 2px solid var(--el-color-primary-light-7);
  border-top-color: var(--el-color-primary);
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
  flex: none;
}
@keyframes spin {
  to { transform: rotate(360deg); }
}

/* 工具调用 */
.tool-calls {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-bottom: 8px;
}
.tool-chip {
  min-width: 0;
  max-width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  padding: 6px 10px;
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  border: 1px solid var(--el-border-color-lighter);
}
.tool-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex: none;
  background: var(--el-color-warning);
}
.tool-dot.success { background: var(--el-color-success); }
.tool-dot.failed { background: var(--el-color-danger); }
.tool-name {
  flex: none;
  white-space: nowrap;
  font-family: 'SF Mono', Menlo, Consolas, monospace;
  color: var(--el-text-color-regular);
}
.tool-summary {
  min-width: 0;
  color: var(--el-text-color-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tool-ms {
  flex: none;
  white-space: nowrap;
  margin-left: auto;
  color: var(--el-text-color-placeholder);
}

@media (max-width: 640px) {
  .tool-chip { flex-wrap: wrap; }
  .tool-summary {
    order: 1;
    flex-basis: 100%;
    white-space: normal;
    overflow-wrap: anywhere;
  }
}

/* 计划预览卡 */
.preview-card {
  min-width: 0;
  max-width: 100%;
  white-space: normal;
  overflow-wrap: anywhere;
  line-height: 1.65;
  margin-top: 10px;
  border: 1px solid var(--el-color-warning-light-7);
  border-radius: 12px;
  padding: 14px;
  background: var(--el-color-warning-light-9);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.preview-card.settled {
  border-color: var(--el-border-color-lighter);
  background: var(--el-fill-color-lighter);
}
.preview-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 14px;
}
.preview-head b {
  min-width: 0;
  flex: 1;
}
.preview-head :deep(.el-tag) {
  flex-shrink: 0;
}
.preview-line {
  min-width: 0;
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.preview-warnings {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
  font-size: 12px;
  color: var(--el-color-danger);
}
.preview-warnings > div,
.preview-assumptions > span {
  min-width: 0;
  max-width: 100%;
}
.preview-assumptions {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 4px;
  font-size: 12px;
  color: var(--el-text-color-placeholder);
}
.adjustment-preview {
  padding: 12px 16px;
  margin: 8px 0;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
}
.adjustment-preview h4 { margin: 0 0 4px; }
.adjustment-preview p { margin: 0; color: var(--el-text-color-secondary); }
.adjustment-preview ul { margin: 8px 0 0; padding: 0; list-style: none; }
.adjustment-preview li { display: flex; flex-wrap: wrap; gap: 4px 12px; overflow-wrap: anywhere; }
.adjustment-history { flex-basis: 100%; }

.preview-actions {
  display: flex;
  gap: 10px;
  margin-top: 4px;
  flex-wrap: wrap;
  align-items: center;
}
.preview-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
.preview-hint,
.preview-error {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  overflow-wrap: anywhere;
}
.preview-hint {
  color: var(--el-text-color-secondary);
}
.preview-error {
  color: var(--el-color-danger);
}
.preview-link {
  color: var(--el-color-primary);
  font-size: 13px;
  text-decoration: none;
}
.preview-link:hover {
  text-decoration: underline;
}
.regenerate-btn {
  align-self: flex-start;
}

/* 来源引用 */
.sources {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}
.sources-label {
  color: var(--el-text-color-placeholder);
}
.source-chip {
  overflow-wrap: anywhere;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-lighter);
  color: var(--el-text-color-secondary);
}

a.source-chip:hover, a.source-chip:focus-visible {
  color: var(--el-color-primary);
}

/* 消息操作 */
.msg-actions {
  margin-top: 6px;
}
.action-btn {
  font-family: inherit;
  font-size: 12px;
  color: var(--el-text-color-placeholder);
  background: none;
  border: none;
  cursor: pointer;
  padding: 2px 4px;
}
.action-btn:hover {
  color: var(--el-color-primary);
}

/* 输入区 */
.input-bar {
  display: flex;
  gap: 10px;
  align-items: flex-end;
  padding: 14px 16px;
  border-top: 1px solid var(--el-border-color-lighter);
  background: var(--el-bg-color);
}
.input-bar .el-textarea {
  flex: 1;
}

/* 反馈弹窗 */
.rating-row {
  display: flex;
  justify-content: center;
  margin-bottom: 16px;
}

@media (max-width: 768px) {
  .agent-page {
    flex-direction: column;
    height: auto;
  }
  .conv-panel {
    width: 100%;
    flex-direction: row;
    align-items: center;
  }
  .new-btn {
    width: auto;
    flex: none;
  }
  .conv-list {
    flex-direction: row;
    overflow-x: auto;
  }
  .conv-row {
    flex: none;
    max-width: 180px;
  }
  .chat-panel {
    height: 70vh;
  }
  .bubble.assistant {
    width: 100%;
    max-width: 100%;
  }
}
</style>
