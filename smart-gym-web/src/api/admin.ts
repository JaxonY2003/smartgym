import request from '@/utils/request'
import type { ApiEnvelope, PageData, PageQuery } from '@/types/api/common'
import type { KnowledgeSourceRef } from '@/types/api/agent'
import type { ExerciseDifficulty } from '@/types/api/exercise'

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
  coverAssetId: number | null
  coverUrl: string | null
  coverUrlExpiresAt: string | null
  id: number
  name: string
  detail: string
  status: string
  /** 仅动作目录返回布尔值，其他公共目录为 null */
  agentPlanEligible: boolean | null
}

export type MuscleRole = 'PRIMARY' | 'SECONDARY'

/** Agent 编排审核状态（后端详情接口） */
export type ExerciseReviewStatus = 'ELIGIBLE' | 'READY_FOR_REVIEW' | 'INCOMPLETE' | 'INACTIVE'

export interface ExerciseReviewIssue {
  code: string
  message: string
}

export interface ExerciseMuscleRef {
  muscleGroupId: number
  name: string
  status: string
  muscleRole: MuscleRole
}

export interface ExerciseEquipmentRef {
  equipmentId: number
  name: string
  category: string
  status: string
  required: boolean
  requiredQuantity: number | null
}

/** GET /admin/exercises/{id} 与保存接口的 data */
export interface AdminExerciseDetail {
  id: number
  name: string
  englishName: string | null
  description: string | null
  difficulty: ExerciseDifficulty
  defaultRestSeconds: number | null
  instructions: string | null
  contraindications: string[] | null
  status: 'ACTIVE' | 'INACTIVE'
  agentPlanEligible: boolean
  reviewReady: boolean
  reviewStatus: ExerciseReviewStatus
  reviewIssues: ExerciseReviewIssue[]
  muscles: ExerciseMuscleRef[]
  equipment: ExerciseEquipmentRef[]
}

/** POST /admin/exercises 与 PUT /admin/exercises/{id} 的请求体 */
export interface SaveExerciseInput {
  name: string
  englishName?: string | null
  description?: string | null
  difficulty: ExerciseDifficulty
  defaultRestSeconds?: number | null
  instructions?: string | null
  contraindications?: string[] | null
  muscles?: { muscleGroupId: number; muscleRole: MuscleRole }[] | null
  equipment?: { equipmentId: number; required: boolean; requiredQuantity?: number | null }[] | null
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

/** 完整替换类写入：动作资料与审核使用 PUT，不能复用 write() 的 PATCH */
async function replace<T>(path: string, body: object): Promise<T> {
  return (await request.put<ApiEnvelope<T>>(`/admin${path}`, body, { silent: true })).data.data
}

/** 字典选项需要按 total 翻页，不能只取第一页 */
export type CatalogOption = Pick<CatalogItem, 'id' | 'name' | 'detail' | 'status'>

async function readAll(catalog: Catalog, signal?: AbortSignal): Promise<CatalogOption[]> {
  const pageSize = 100
  const first = await read<PageData<CatalogOption>>(`/catalog/${catalog}`,
    { status: 'ACTIVE', page: 1, pageSize }, signal)
  const items = [...first.items]
  const totalPages = Math.max(1, Math.ceil(first.total / pageSize))
  for (let page = 2; page <= totalPages; page++) {
    const next = await read<PageData<CatalogOption>>(`/catalog/${catalog}`,
      { status: 'ACTIVE', page, pageSize }, signal)
    items.push(...next.items)
  }
  return items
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
  /** 肌群 / 器械下拉选项：按 total 取完全部分页 */
  catalogOptions: (catalog: 'MUSCLES' | 'EQUIPMENT', signal?: AbortSignal) => readAll(catalog, signal),
  exerciseDetail: (id: number, signal?: AbortSignal) => read<AdminExerciseDetail>(`/exercises/${id}`, undefined, signal),
  createExercise: async (body: SaveExerciseInput) =>
    (await request.post<ApiEnvelope<AdminExerciseDetail>>('/admin/exercises', body, { silent: true })).data.data,
  updateExercise: (id: number, body: SaveExerciseInput) => replace<AdminExerciseDetail>(`/exercises/${id}`, body),
  reviewExercise: (id: number, eligible: boolean, reason: string) =>
    replace<AdminExerciseDetail>(`/exercises/${id}/agent-eligibility`, { eligible, reason }),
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
