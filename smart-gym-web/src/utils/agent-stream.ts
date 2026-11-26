import { tokenStorage } from './token'
import type {
  AgentErrorEvent,
  AgentStatusEvent,
  DoneEvent,
  PlanPreviewEvent,
  RunReusedEvent,
  SendMessageRequest,
  SourceEvent,
  TokenEvent,
  ToolCallEvent,
} from '@/types/api/agent'

export interface AgentStreamHandlers {
  onStatus?: (e: AgentStatusEvent) => void
  onRunReused?: (e: RunReusedEvent) => void
  onToolCall?: (e: ToolCallEvent) => void
  onSource?: (e: SourceEvent) => void
  onPlanPreview?: (e: PlanPreviewEvent) => void
  onToken?: (text: string) => void
  onError?: (e: AgentErrorEvent) => void
  onDone?: (e: DoneEvent) => void
}

/** 单条 SSE 事件解析结果 */
interface ParsedSseEvent {
  event: string
  data: string
}

/** 解析一段完整的 SSE 文本（event:/data: 行），chunk 边界已由调用方处理 */
function parseSseEvent(raw: string): ParsedSseEvent | null {
  let event = ''
  const dataLines: string[] = []
  for (const line of raw.split('\n')) {
    if (line.startsWith('event:')) event = line.slice(6).trim()
    else if (line.startsWith('data:')) dataLines.push(line.slice(5).trim())
  }
  if (!event || dataLines.length === 0) return null
  return { event, data: dataLines.join('\n') }
}

function dispatch(parsed: ParsedSseEvent, handlers: AgentStreamHandlers): boolean {
  // 返回 false 表示流已终结（done / error / run_reused），调用方可停止读取
  let payload: unknown
  try {
    payload = JSON.parse(parsed.data)
  } catch {
    return true // 无法解析的 data 跳过，不终止流
  }
  switch (parsed.event) {
    case 'run_reused':
      handlers.onRunReused?.(payload as RunReusedEvent)
      return false
    case 'status':
      handlers.onStatus?.(payload as AgentStatusEvent)
      return true
    case 'tool_call':
      handlers.onToolCall?.(payload as ToolCallEvent)
      return true
    case 'source':
      handlers.onSource?.(payload as SourceEvent)
      return true
    case 'plan_preview':
      handlers.onPlanPreview?.(payload as PlanPreviewEvent)
      return true
    case 'token':
      handlers.onToken?.((payload as TokenEvent).content)
      return true
    case 'error':
      handlers.onError?.(payload as AgentErrorEvent)
      return false
    case 'done':
      handlers.onDone?.(payload as DoneEvent)
      return false
    default:
      return true
  }
}

export interface AgentStreamResult {
  /** true 表示收到 done/error/run_reused 事件正常终结；false 表示流中断，上层应走恢复策略（文档 12.2） */
  completed: boolean
}

/**
 * 发送 Agent 消息并消费 SSE 流（接口文档 8.3）。
 *
 * 为什么不用 EventSource：该接口为 POST 且需带 Authorization 头与 JSON body，
 * 原生 EventSource 只支持匿名 GET。
 */
export async function streamAgentMessage(
  conversationId: string,
  body: SendMessageRequest,
  handlers: AgentStreamHandlers,
  signal: AbortSignal,
): Promise<AgentStreamResult> {
  const res = await fetch(
    `${import.meta.env.VITE_API_BASE_URL}/agent/conversations/${conversationId}/messages`,
    {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream, application/json',
        Authorization: `Bearer ${tokenStorage.getAccessToken() ?? ''}`,
      },
      body: JSON.stringify(body),
      signal,
    },
  )

  // 流未建立时后端返回普通 JSON 错误信封
  if (!res.ok) {
    let code = 'NETWORK_ERROR'
    let message = '连接失败'
    try {
      const err = (await res.json()) as { code?: string; message?: string }
      code = err.code ?? code
      message = err.message ?? message
    } catch {
      /* 保持默认值 */
    }
    throw Object.assign(new Error(message), { code })
  }

  const reader = res.body!.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  let finished = false

  try {
    while (!finished) {
      const { done, value } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })

      // SSE 事件以空行分隔；chunk 边界可能切断事件，必须攒够再解析。
      // 同时兼容 Unix LF 和 Windows CRLF 的事件分隔符。
      let separator: RegExpExecArray | null
      while ((separator = /\r?\n\r?\n/.exec(buffer)) !== null) {
        const rawEvent = buffer.slice(0, separator.index)
        buffer = buffer.slice(separator.index + separator[0].length)
        const parsed = parseSseEvent(rawEvent)
        if (parsed && !dispatch(parsed, handlers)) {
          finished = true
          break
        }
      }
    }
  } finally {
    reader.cancel().catch(() => {})
  }

  // 流自然结束但从未收到 done/error/run_reused：视为异常中断，交给上层走恢复策略
  return { completed: finished }
}

/** 未获得 runId 时最多重传一次；两次提交始终使用同一份请求快照。 */
export async function streamAgentMessageWithRetry(
  conversationId: string,
  body: SendMessageRequest,
  handlers: AgentStreamHandlers,
  signal: AbortSignal,
): Promise<AgentStreamResult> {
  // 防止等待网络期间调用方修改正文或 context，使重传的请求与首次不同。
  const request = structuredClone(body)
  let observedRunId: string | undefined
  const tracked: AgentStreamHandlers = {
    ...handlers,
    onStatus: (event) => {
      observedRunId = event.runId
      handlers.onStatus?.(event)
    },
    onPlanPreview: (event) => {
      observedRunId = event.runId
      handlers.onPlanPreview?.(event)
    },
    onError: (event) => {
      observedRunId = event.runId
      handlers.onError?.(event)
    },
    onDone: (event) => {
      observedRunId = event.runId
      handlers.onDone?.(event)
    },
    onRunReused: (event) => {
      observedRunId = event.runId
      handlers.onRunReused?.(event)
    },
  }

  for (let attempt = 0; attempt < 2; attempt++) {
    signal.throwIfAborted()
    try {
      const result = await streamAgentMessage(conversationId, request, tracked, signal)
      if (result.completed || observedRunId || signal.aborted || attempt === 1) return result
    } catch (error) {
      // fetch / response reader 的传输错误为 TypeError。HTTP 业务错误不重试。
      if (attempt !== 0 || observedRunId || signal.aborted || !(error instanceof TypeError)) throw error
    }
  }
  return { completed: false }
}
