import { reactive } from 'vue'
import type {
  AgentDraftType,
  AgentRunDetail,
  ConfirmRunRequest,
  ConfirmRunResponse,
  CreatedResource,
} from '../types/api/agent'

export type ConfirmationOutcome = 'CONFIRMED' | 'REJECTED' | 'EXPIRED'

interface ConfirmationAttempt {
  key: string
  payload: ConfirmRunRequest
}

export interface ConfirmationState {
  phase: 'idle' | 'submitting' | 'checking' | 'uncertain'
  outcome?: ConfirmationOutcome
  pending: boolean
  /** 即使 GET 暂时仍为 PENDING，也不能据此断言原 POST 已停止。 */
  unresolved: boolean
  attempt?: ConfirmationAttempt
  errorCode?: string
  createdResources: CreatedResource[]
}

interface ConfirmationDependencies {
  confirm: (runId: string, payload: ConfirmRunRequest, key: string) => Promise<ConfirmRunResponse>
  getRun: (runId: string) => Promise<AgentRunDetail>
  newKey: () => string
  /** 只持久化未核实的决定，不保存草稿或健康档案；按当前登录用户隔离。 */
  storageKey?: (runId: string) => string | undefined
  storage?: Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>
}

export function canConfirmAgentDraft(type: unknown): type is AgentDraftType {
  return type === 'WORKOUT_PLAN' || type === 'MEAL_RECORD' || type === 'MEAL_PLAN' || type === 'WORKOUT_AND_MEAL_PLAN'
    || type === 'EXERCISE_PREFERENCE'
}

const DEFINITE_FAILURE_CODES = new Set([
  'AGENT_CONFIRMATION_CONDITIONS_CHANGED',
  'AGENT_DRAFT_INVALID',
  'AGENT_DRAFT_TYPE_MISMATCH',
  'AGENT_DRAFT_TYPE_UNSUPPORTED',
  'INVALID_REQUEST',
  'MALFORMED_REQUEST',
  'VALIDATION_ERROR',
  'RESOURCE_NOT_FOUND',
  'FORBIDDEN',
  'METHOD_NOT_ALLOWED',
  'UNSUPPORTED_MEDIA_TYPE',
])

/** 每个 Run 独立管理状态；API 与存储注入后可脱离页面测试竞态和恢复。 */
export function useAgentConfirmation(deps: ConfirmationDependencies) {
  const states = reactive<Record<string, ConfirmationState>>(Object.create(null))

  function persist(runId: string, state: ConfirmationState) {
    try {
      const key = deps.storageKey?.(runId)
      if (!key || !deps.storage) return
      if (state.unresolved && state.attempt) {
        deps.storage.setItem(key, JSON.stringify(state.attempt))
      } else {
        deps.storage.removeItem(key)
      }
    } catch {
      // 隐私模式或存储配额限制不阻止操作；本页面仍保留原请求。
    }
  }

  function stateFor(runId: string): ConfirmationState {
    if (!states[runId]) {
      const state: ConfirmationState = {
        phase: 'idle', pending: true, unresolved: false, createdResources: [],
      }
      try {
        const key = deps.storageKey?.(runId)
        const saved = key ? deps.storage?.getItem(key) : null
        if (saved) {
          const attempt = JSON.parse(saved) as ConfirmationAttempt
          // 不接受未知字段，防止恢复时无意改变原请求内容。
          if (typeof attempt.key === 'string' && attempt.key.trim() && attempt.key.length <= 128
            && typeof attempt.payload?.accepted === 'boolean'
            && canConfirmAgentDraft(attempt.payload.draftType)
            && Object.keys(attempt.payload).every((field) => ['accepted', 'draftType'].includes(field))) {
            state.attempt = attempt
            state.unresolved = true
            state.phase = 'uncertain'
            state.errorCode = 'CONFIRMATION_RECOVERY_REQUIRED'
          }
        }
      } catch {
        // 损坏或不可访问的缓存由服务端 Run 详情兜底。
      }
      states[runId] = state
    }
    return states[runId]!
  }

  function isBusy(state: ConfirmationState): boolean {
    return state.phase === 'submitting' || state.phase === 'checking'
  }

  function settle(runId: string, outcome: ConfirmationOutcome, resources?: CreatedResource[]) {
    const state = stateFor(runId)
    state.outcome = outcome
    state.pending = false
    state.unresolved = false
    state.phase = 'idle'
    state.errorCode = undefined
    state.attempt = undefined
    if (resources) state.createdResources = resources
    persist(runId, state)
  }

  function observe(run: AgentRunDetail) {
    const state = stateFor(run.runId)
    if (run.status === 'CONFIRMED' || run.confirmationStatus === 'CONFIRMED') {
      settle(run.runId, 'CONFIRMED')
    } else if (run.status === 'REJECTED' || run.confirmationStatus === 'REJECTED') {
      settle(run.runId, 'REJECTED')
    } else if (run.confirmationStatus === 'EXPIRED') {
      settle(run.runId, 'EXPIRED')
    } else if (!state.outcome) {
      state.pending = run.status === 'WAITING_CONFIRMATION' && run.confirmationStatus === 'PENDING'
      // 旧 GET 的 PENDING 响应不覆盖本页面已收到的终态，也不解除未决提交。
    }
  }

  async function queryStatus(runId: string, fromSubmit = false) {
    const state = stateFor(runId)
    if (state.outcome || (!fromSubmit && isBusy(state))) return
    state.phase = 'checking'
    try {
      const run = await deps.getRun(runId)
      if (run.runId !== runId) throw new Error('Run mismatch')
      observe(run)
      if (!state.outcome && !state.pending) state.errorCode = 'AGENT_RUN_INVALID_STATE'
    } catch {
      if (!state.outcome) state.errorCode ??= 'CONFIRMATION_RESULT_UNKNOWN'
    } finally {
      if (!state.outcome) state.phase = state.unresolved ? 'uncertain' : 'idle'
    }
  }

  async function submit(runId: string, draftType: AgentDraftType, accepted: boolean) {
    const state = stateFor(runId)
    if (state.outcome || !state.pending || isBusy(state)) return
    if (!canConfirmAgentDraft(draftType)) {
      state.errorCode = 'AGENT_DRAFT_TYPE_UNSUPPORTED'
      return
    }
    // 结果未明时仅允许原请求重试，不能将同一键用于相反决定。
    if (state.unresolved && (state.attempt?.payload.accepted !== accepted
      || state.attempt?.payload.draftType !== draftType)) return
    if (!state.attempt || state.attempt.payload.accepted !== accepted
      || state.attempt.payload.draftType !== draftType) {
      state.attempt = { key: deps.newKey(), payload: { accepted, draftType } }
    }
    const attempt = state.attempt
    const previouslyUnresolved = state.unresolved
    state.phase = 'submitting'
    state.errorCode = undefined
    state.unresolved = true
    persist(runId, state)
    try {
      const result = await deps.confirm(runId, { ...attempt.payload }, attempt.key)
      if (result.runId !== runId || !['CONFIRMED', 'REJECTED'].includes(result.status)
        || !Array.isArray(result.createdResources)) {
        throw new Error('Unexpected confirmation response')
      }
      // 以服务端响应为准，不能用本次点击的 accepted 推导处置结果。
      settle(runId, result.status, result.createdResources)
    } catch (error) {
      // 切换会话时的 GET 可能已读到终态，迟到的失败不能把它改回待确认。
      if (state.outcome) return
      const failure = error as { code?: string; status?: number }
      state.errorCode = failure.code ?? 'CONFIRMATION_RESULT_UNKNOWN'
      if (failure.code === 'AGENT_DRAFT_EXPIRED') {
        settle(runId, 'EXPIRED')
      } else if (failure.code === 'AGENT_CONFIRMATION_CONDITIONS_CHANGED'
        || (!previouslyUnresolved && (DEFINITE_FAILURE_CODES.has(failure.code ?? '')
          || [400, 401, 403, 404, 405, 415, 422].includes(failure.status ?? 0)))) {
        state.unresolved = false
        state.phase = 'idle'
        persist(runId, state)
      } else {
        // 重试的 400/404 只证明本次未执行，不能证明先前超时的请求已停止。
        // 网络失败、500、处理中或决策冲突均先 GET；PENDING 不能解除原请求。
        await queryStatus(runId, true)
      }
    }
  }

  async function retry(runId: string) {
    const state = stateFor(runId)
    if (!state.attempt) return
    await submit(runId, state.attempt.payload.draftType, state.attempt.payload.accepted)
  }

  return { stateFor, isBusy, observe, submit, queryStatus, retry }
}
