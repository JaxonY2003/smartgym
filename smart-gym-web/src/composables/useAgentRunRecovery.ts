import { onScopeDispose, watch } from 'vue'
import type { AgentMessage, AgentRunDetail } from '../types/api/agent'

export type RecoveryPhase = 'waiting' | 'retrying' | 'syncing'
export type RecoveryStopReason = 'timeout' | 'unavailable'

export interface RecoveredRunMessages {
  assistant: AgentMessage
  user?: AgentMessage
}

/** 注入时钟和定时器，测试无需真实等待数分钟。 */
export interface RecoveryScheduler {
  now: () => number
  setTimeout: (callback: () => void, delayMs: number) => ReturnType<typeof setTimeout>
  clearTimeout: (timer: ReturnType<typeof setTimeout>) => void
}

interface RecoveryDependencies {
  scope: () => { ownerId: number; conversationId: string } | null
  getRun: (runId: string, signal: AbortSignal) => Promise<AgentRunDetail>
  getMessages: (run: AgentRunDetail, signal: AbortSignal) => Promise<RecoveredRunMessages | undefined>
  onProgress: (runId: string, phase: RecoveryPhase) => void
  onSnapshot?: (run: AgentRunDetail) => void
  onResolved: (run: AgentRunDetail, messages?: RecoveredRunMessages) => void
  onStopped: (runId: string, reason: RecoveryStopReason) => void
  maxWaitMs?: number
  scheduler?: RecoveryScheduler
}

interface RecoveryJob {
  runId: string
  conversationId: string
  scopeKey: string
  expiresAt: number
  nextDelayMs: number
  pollTimer?: ReturnType<typeof setTimeout>
  deadlineTimer?: ReturnType<typeof setTimeout>
  controller?: AbortController
}

function mismatch(): Error {
  return Object.assign(new Error('恢复响应与当前任务不匹配'), {
    code: 'AGENT_RECOVERY_RESPONSE_MISMATCH',
  })
}

function shouldStopRetrying(error: unknown): boolean {
  const value = error as { status?: number; code?: string; response?: { status?: number } } | null
  const status = value?.status ?? value?.response?.status
  if (status !== undefined && status >= 400 && status < 500 && status !== 408 && status !== 429) {
    return true
  }
  return [
    'AUTH_TOKEN_INVALID', 'AUTH_TOKEN_EXPIRED', 'FORBIDDEN', 'RESOURCE_NOT_FOUND',
    'AGENT_RECOVERY_RESPONSE_MISMATCH',
  ].includes(value?.code ?? '')
}

/** 只查询原 Run；不发送消息、不重新执行模型、不改变后端 Run 状态。 */
export function useAgentRunRecovery(deps: RecoveryDependencies) {
  const jobs = new Map<string, RecoveryJob>()
  const scheduler: RecoveryScheduler = deps.scheduler ?? {
    now: () => performance.now(),
    setTimeout: (callback, delayMs) => setTimeout(callback, delayMs),
    clearTimeout: (timer) => clearTimeout(timer),
  }
  const maxWaitMs = deps.maxWaitMs ?? 10 * 60_000
  let disposed = false

  function currentScopeKey(): string | null {
    const scope = deps.scope()
    return scope ? JSON.stringify([scope.ownerId, scope.conversationId]) : null
  }

  function isActive(job: RecoveryJob): boolean {
    return !disposed && jobs.get(job.runId) === job && currentScopeKey() === job.scopeKey
  }

  function remove(job: RecoveryJob) {
    if (jobs.get(job.runId) !== job) return
    jobs.delete(job.runId)
    if (job.pollTimer !== undefined) scheduler.clearTimeout(job.pollTimer)
    if (job.deadlineTimer !== undefined) scheduler.clearTimeout(job.deadlineTimer)
    job.controller?.abort()
  }

  function stopWithReason(job: RecoveryJob, reason: RecoveryStopReason) {
    if (!isActive(job)) return
    remove(job)
    deps.onStopped(job.runId, reason)
  }

  function canContinue(job: RecoveryJob): boolean {
    if (!isActive(job)) return false
    if (scheduler.now() >= job.expiresAt) {
      stopWithReason(job, 'timeout')
      return false
    }
    return true
  }

  async function poll(job: RecoveryJob): Promise<void> {
    if (!canContinue(job)) return
    job.pollTimer = undefined
    const controller = new AbortController()
    job.controller = controller
    try {
      const run = await deps.getRun(job.runId, controller.signal)
      if (!canContinue(job)) return
      if (run.runId !== job.runId || run.conversationId !== job.conversationId) throw mismatch()

      if (run.status === 'RUNNING') {
        deps.onSnapshot?.(run)
        if (!canContinue(job)) return
        deps.onProgress(job.runId, 'waiting')
      } else {
        deps.onProgress(job.runId, 'syncing')
        const result = run.status === 'FAILED' ? undefined : await deps.getMessages(run, controller.signal)
        if (!canContinue(job)) return
        if (run.status !== 'FAILED' && !result) throw new Error('助手消息暂时未读取到')
        if (result) {
          const matches = (message: AgentMessage, role: 'USER' | 'ASSISTANT') =>
            message.role === role && message.runId === job.runId && message.conversationId === job.conversationId
          if (!matches(result.assistant, 'ASSISTANT') || (result.user && !matches(result.user, 'USER'))) {
            throw mismatch()
          }
        }
        remove(job)
        deps.onResolved(run, result)
        return
      }
    } catch (error) {
      if (!canContinue(job)) return
      if (shouldStopRetrying(error)) {
        stopWithReason(job, 'unavailable')
        return
      }
      deps.onProgress(job.runId, 'retrying')
    } finally {
      if (job.controller === controller) job.controller = undefined
    }
    if (!canContinue(job)) return
    const delayMs = Math.min(job.nextDelayMs, job.expiresAt - scheduler.now())
    job.nextDelayMs = Math.min(job.nextDelayMs + 1_000, 5_000)
    // 本轮 GET 和正文读取均结束后，才安排下一次；同一 Run 不重叠查询。
    job.pollTimer = scheduler.setTimeout(() => { void poll(job) }, delayMs)
  }

  function start(runId: string): boolean {
    if (disposed || !runId) return false
    const scope = deps.scope()
    const scopeKey = currentScopeKey()
    if (!scope || !scopeKey) return false
    const existing = jobs.get(runId)
    // 重复注册不增加请求，也不重置总等待期限。
    if (existing?.scopeKey === scopeKey) return true
    if (existing) remove(existing)
    const job: RecoveryJob = {
      runId, conversationId: scope.conversationId, scopeKey,
      expiresAt: scheduler.now() + maxWaitMs, nextDelayMs: 2_000,
    }
    jobs.set(runId, job)
    job.deadlineTimer = scheduler.setTimeout(() => stopWithReason(job, 'timeout'), maxWaitMs)
    deps.onProgress(runId, 'waiting')
    void poll(job)
    return true
  }

  function stop(runId: string) {
    const job = jobs.get(runId)
    if (job) remove(job)
  }

  function stopAll() {
    for (const job of [...jobs.values()]) remove(job)
  }

  const stopScopeWatch = watch(currentScopeKey, stopAll, { flush: 'sync' })
  onScopeDispose(() => {
    disposed = true
    stopScopeWatch()
    stopAll()
  })

  return { start, stop, stopAll, isRecovering: (runId: string) => jobs.has(runId) }
}
