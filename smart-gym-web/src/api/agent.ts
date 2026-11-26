/**
 * Agent 会话与运行 API（接口文档 §8）
 * SSE 发送消息走 utils/agent-stream.ts（fetch 流式读取），此处只封装普通 REST。
 */
import request from '@/utils/request'
import type { ApiEnvelope, PageData } from '@/types/api/common'
import type {
  AgentConversation,
  AgentMessage,
  AgentMessageCursorPage,
  AgentRunDetail,
  ConfirmRunRequest,
  ConfirmRunResponse,
} from '@/types/api/agent'

export interface AgentReadOptions {
  signal?: AbortSignal
}

/** 创建会话（8.1） */
export async function createConversation(title?: string): Promise<AgentConversation> {
  const { data: body } = await request.post<ApiEnvelope<AgentConversation>>(
    '/agent/conversations',
    { title: title || '新的咨询' },
  )
  return body.data
}

/** 分页查询会话（8.2） */
export async function getConversations(
  query: { page: number; pageSize: number; status?: AgentConversation['status'] },
): Promise<PageData<AgentConversation>> {
  const { data: body } = await request.get<ApiEnvelope<PageData<AgentConversation>>>(
    '/agent/conversations',
    { params: query, silent: true },
  )
  return body.data
}

export async function getConversation(conversationId: string): Promise<AgentConversation> {
  const { data: body } = await request.get<ApiEnvelope<AgentConversation>>(
    `/agent/conversations/${conversationId}`, { silent: true },
  )
  return body.data
}

export async function renameConversation(conversationId: string, title: string): Promise<AgentConversation> {
  const { data: body } = await request.patch<ApiEnvelope<AgentConversation>>(
    `/agent/conversations/${conversationId}/title`, { title }, { silent: true },
  )
  return body.data
}

export async function updateConversationStatus(
  conversationId: string, status: AgentConversation['status'],
): Promise<AgentConversation> {
  const { data: body } = await request.patch<ApiEnvelope<AgentConversation>>(
    `/agent/conversations/${conversationId}/status`, { status }, { silent: true },
  )
  return body.data
}

export async function deleteConversation(conversationId: string): Promise<void> {
  await request.delete(`/agent/conversations/${conversationId}`, { silent: true })
}

/** 查询会话内消息历史（8.2） */
export async function getMessages(
  conversationId: string,
  query: { page: number; pageSize: number },
  options: AgentReadOptions = {},
): Promise<PageData<AgentMessage>> {
  const { data: body } = await request.get<ApiEnvelope<PageData<AgentMessage>>>(
    `/agent/conversations/${conversationId}/messages`,
    { params: query, silent: true, signal: options.signal },
  )
  return body.data
}

/** 向前加载旧消息；与现有页码模式并存，不影响 Run 恢复。 */
export async function getEarlierMessages(
  conversationId: string,
  query: { beforeSequenceNo: number; pageSize: number },
  options: AgentReadOptions = {},
): Promise<AgentMessageCursorPage> {
  const { data: body } = await request.get<ApiEnvelope<AgentMessageCursorPage>>(
    `/agent/conversations/${conversationId}/messages`,
    { params: { ...query, pagination: 'cursor' }, silent: true, signal: options.signal },
  )
  return body.data
}

/** 查询 Agent 运行详情（8.4）。断线恢复时先调它确认最终状态（文档 12.2） */
export async function getRunDetail(
  runId: string,
  options: AgentReadOptions = {},
): Promise<AgentRunDetail> {
  const { data: body } = await request.get<ApiEnvelope<AgentRunDetail>>(`/agent/runs/${runId}`, {
    silent: true,
    signal: options.signal,
  })
  return body.data
}

/** 确认或拒绝草稿。重试必须复用原决定及同一个幂等键。 */
export async function confirmRun(
  runId: string,
  payload: ConfirmRunRequest,
  idempotencyKey: string,
): Promise<ConfirmRunResponse> {
  const { data: body } = await request.post<ApiEnvelope<ConfirmRunResponse>>(
    `/agent/runs/${runId}/confirm`,
    payload,
    { idempotencyKey, silent: true },
  )
  return body.data
}

/** 消息反馈（8.6）。同一消息仅一次，幂等键由拦截器注入 */
export async function submitFeedback(
  conversationId: string,
  payload: { messageId: string; rating: number; tags?: string[]; comment?: string },
): Promise<void> {
  await request.post(`/agent/conversations/${conversationId}/feedback`, payload)
}
