import request from '@/utils/request'
import type { ApiEnvelope, PageData, PageQuery } from '@/types/api/common'
import type { KnowledgeSourceRef } from '@/types/api/agent'

export const roles = ['MEMBER', 'TRAINER', 'ADMIN'] as const
export type Role = typeof roles[number]
export type UserStatus = 'ACTIVE' | 'DISABLED'
export type Catalog = 'EXERCISES' | 'MUSCLES' | 'EQUIPMENT' | 'FOODS'
export type KnowledgeStatus = 'PUBLISHED' | 'ARCHIVED'

export interface AdminUser {
  id: number
  account: string
  displayName: string
  status: UserStatus
  roles: Role[]
  createdAt: string
  lastLoginAt: string | null
}

export interface CatalogItem {
  id: number
  name: string
  detail: string
  status: string
}

export type CreateCatalogItem = { name: string } & (
  | { difficulty: string; defaultRestSeconds?: number; description?: string }
  | { code: string }
  | { category: string; description?: string }
  | { description?: string; nutrition: {
      calories: number; proteinG: number; carbohydrateG: number; fatG: number; allergenIds: number[]
    } }
)

export interface CatalogAllergen {
  id: number
  name: string
}

export interface AdminRun {
  runId: string
  userId: number
  intent: string | null
  status: string
  draftType: string | null
  confirmationStatus: string
  modelName: string | null
  inputTokens: number | null
  outputTokens: number | null
  durationMs: number | null
  errorCode: string | null
  createdAt: string
  completedAt: string | null
}

export interface AdminToolCall {
  runId: string
  toolCallId: string
  toolName: string
  status: string
  durationMs: number | null
  createdAt: string
}

export interface AdminRunDetail {
  run: AdminRun
  promptVersion: { name: string; version: string } | null
  steps: { stepNo: number; node: string; status: string; durationMs: number | null; startedAt: string }[]
  toolCalls: AdminToolCall[]
}

export interface AdminKnowledgeDocument {
  id: number
  title: string
  documentType: string
  sourceName: string
  sourceUrl: string | null
  version: string
  status: string
  publishedAt: string | null
  chunkCount: number
  embeddedChunkCount: number
}

export interface AdminKnowledgeSource {
  id: number
  sourceName: string
  sourceUrl: string | null
}

export interface CreateKnowledgeDocument {
  sourceId: number
  title: string
  documentType: string
  version: string
  markdown: string
}

export interface AdminKnowledgeEmbeddingResult {
  documentId: number
  embeddingModel: string
  selected: number
  written: number
}

type Query = PageQuery & Record<string, string | number | undefined>

async function read<T>(path: string, params?: Query, signal?: AbortSignal): Promise<T> {
  return (await request.get<ApiEnvelope<T>>(`/admin${path}`, { params, signal, silent: true })).data.data
}

async function write<T>(path: string, body: object): Promise<T> {
  return (await request.patch<ApiEnvelope<T>>(`/admin${path}`, body, { silent: true })).data.data
}

export const adminApi = {
  users: (params: Query, signal?: AbortSignal) => read<PageData<AdminUser>>('/users', params, signal),
  userStatus: (id: number, status: UserStatus, reason: string) => write<AdminUser>(`/users/${id}/status`, { status, reason }),
  userRoles: (id: number, roles: Role[]) => write<AdminUser>(`/users/${id}/roles`, { roles }),
  catalog: (catalog: Catalog, params: Query, signal?: AbortSignal) => read<PageData<CatalogItem>>(`/catalog/${catalog}`, params, signal),
  createCatalogItem: async (catalog: Catalog, body: CreateCatalogItem) =>
    (await request.post<ApiEnvelope<CatalogItem>>(`/admin/catalog/${catalog}`, body, { silent: true })).data.data,
  catalogAllergens: (signal?: AbortSignal) => read<CatalogAllergen[]>('/catalog/FOODS/allergens', undefined, signal),
  catalogStatus: (catalog: Catalog, id: number, status: string, reason: string) =>
    write<CatalogItem>(`/catalog/${catalog}/${id}/status`, { status, reason }),
  runs: (params: Query, signal?: AbortSignal) => read<PageData<AdminRun>>('/agent/runs', params, signal),
  run: (id: string, signal?: AbortSignal) => read<AdminRunDetail>(`/agent/runs/${encodeURIComponent(id)}`, undefined, signal),
  tools: (params: Query, signal?: AbortSignal) => read<PageData<AdminToolCall>>('/agent/tool-calls', params, signal),
  knowledgeSources: (signal?: AbortSignal) =>
    read<AdminKnowledgeSource[]>('/knowledge/sources', undefined, signal),
  createKnowledgeSource: async (body: { sourceName: string; sourceUrl: string }) => {
    const response = await request.post<ApiEnvelope<AdminKnowledgeSource>>(
      '/admin/knowledge/sources', body, { silent: true },
    )
    return response.data.data
  },
  createKnowledgeDocument: async (body: CreateKnowledgeDocument) => {
    const response = await request.post<ApiEnvelope<AdminKnowledgeDocument>>(
      '/admin/knowledge/documents', body, { silent: true },
    )
    return response.data.data
  },
  knowledge: (params: Query, signal?: AbortSignal) => read<PageData<AdminKnowledgeDocument>>('/knowledge/documents', params, signal),
  document: (id: number, signal?: AbortSignal) => read<{ document: AdminKnowledgeDocument; content: string }>(`/knowledge/documents/${id}`, undefined, signal),
  knowledgeStatus: (id: number, status: KnowledgeStatus, reason: string) =>
    write<AdminKnowledgeDocument>(`/knowledge/documents/${id}/status`, { status, reason }),
  backfillKnowledgeEmbeddings: async (id: number) => {
    const response = await request.post<ApiEnvelope<AdminKnowledgeEmbeddingResult>>(
      `/admin/knowledge/documents/${id}/embeddings`,
      undefined,
      { silent: true },
    )
    return response.data.data
  },
  search: (q: string, signal?: AbortSignal) => read<{ source: KnowledgeSourceRef; excerpt: string }[]>('/knowledge/search', { q }, signal),
}
