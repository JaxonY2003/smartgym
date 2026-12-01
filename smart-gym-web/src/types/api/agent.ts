import type { PageData } from './common'

/** Agent 会话（接口文档 8.1 / 8.2） */
export interface AgentConversation {
  id: string
  title: string
  status: 'ACTIVE' | 'ARCHIVED'
  /** 会话详情中尚待补充、可继续的训练日修订。 */
  workoutRevision?: WorkoutRevisionRef | null
  createdAt: string
}

export interface AgentFeedback {
  messageId: string
  rating: number
  tags: string[]
  comment: string | null
  createdAt: string
}

export interface SubmitAgentFeedbackRequest {
  messageId: string
  rating: number
  tags?: string[]
  comment?: string
}

export interface AgentMessage {
  id: string
  conversationId: string
  runId: string | null
  sequenceNo: number
  feedback: AgentFeedback | null
  role: 'USER' | 'ASSISTANT' | 'SYSTEM' | 'TOOL'
  content: string
  createdAt: string
}

/** 向前翻阅历史；游标表示本页最早消息，已经到头时为 null。 */
export interface AgentMessageCursorPage {
  items: AgentMessage[]
  hasMore: boolean
  nextBeforeSequenceNo: number | null
}

/** 发送消息请求（接口文档 8.3） */
export interface SendMessageRequest {
  content: string
  clientMessageId: string
  context?: {
    date: string
    timezone: string
    workoutAdjustment?: WorkoutAdjustmentRef
    workoutRevision?: WorkoutRevisionRef
  }
}

/** Agent 运行状态（接口文档 8.4） */
export type AgentRunStatus =
  | 'RUNNING'
  | 'COMPLETED'
  | 'WAITING_CONFIRMATION'
  | 'CONFIRMED'
  | 'REJECTED'
  | 'FAILED'

export type AgentDraftType =
  | 'WORKOUT_PLAN'
  | 'MEAL_PLAN'
  | 'WORKOUT_AND_MEAL_PLAN'
  | 'MEAL_RECORD'
  | 'EXERCISE_PREFERENCE'

export type AgentConfirmationStatus =
  | 'NOT_REQUIRED'
  | 'PENDING'
  | 'CONFIRMED'
  | 'REJECTED'
  | 'EXPIRED'

/** 训练草稿沿用后端 WorkoutPlanCreateRequest，尚未保存，因此没有计划/训练日 ID。 */
export interface AgentWorkoutPlanDraft {
  name: string
  goal?: string | null
  startsOn?: string | null
  endsOn?: string | null
  durationWeeks?: number | null
  trainingDaysPerWeek?: number | null
  days: AgentWorkoutPlanDraftDay[]
}

export interface AgentWorkoutPlanDraftDay {
  dayOfWeek: number
  title: string
  estimatedMinutes?: number | null
  notes?: string | null
  exercises: AgentWorkoutPlanDraftExercise[]
}

export interface AgentWorkoutPlanDraftExercise {
  /** 草稿只有动作 ID，展示名称从动作目录读取。 */
  exerciseId: number
  sets?: number | null
  targetRepsMin?: number | null
  targetRepsMax?: number | null
  targetWeightKg?: number | null
  restSeconds?: number | null
  tempo?: string | null
  notes?: string | null
}

/** SSE 预览与 Run 详情共用的草稿内容。 */
export interface AgentMealNutrition {
  calories: number
  proteinG: number
  carbohydrateG: number
  fatG: number
  fiberG: number
}

export interface AgentMealRecordDraft {
  portionNotes?: string[]
  eatenAt: string
  mealType: 'BREAKFAST' | 'LUNCH' | 'DINNER' | 'SNACK'
  items: {
    foodId: number
    foodNameSnapshot: string
    amount: number
    unit: 'g' | 'ml'
    estimatedNutrition: AgentMealNutrition
  }[]
  totalNutrition: AgentMealNutrition
}

export interface AgentMealPlanDraft {
  name: string
  date: string
  goal: string | null
  meals: {
    mealType: 'BREAKFAST' | 'LUNCH' | 'DINNER'
    items: AgentMealRecordDraft['items']
    estimatedNutrition: AgentMealNutrition
  }[]
  totalNutrition: AgentMealNutrition
}

export interface AgentWorkoutMealLink {
  date: string
  dayType: 'TRAINING_DAY' | 'REST_DAY' | 'OUTSIDE_PLAN'
  estimatedMinutes: number | null
}

export interface WorkoutAdjustmentRef {
  sessionId: number
  feedbackId: number
}

export interface WorkoutAdjustmentPreview extends WorkoutAdjustmentRef {
  basePlanId: number
  basePlanVersion: number
  baseDayId: number
  changes: {
    planExerciseId: number
    exerciseId: number
    exerciseName: string | null
    beforeSets: number
    afterSets: number
    beforeRestSeconds: number
    afterRestSeconds: number
    completedSets: number
    history?: { sessionId: number; completedSets: number }[] | null
  }[]
}

export interface AgentExercisePreferenceDraft {
  exerciseId: number
  exerciseName: string
}

export interface WorkoutRevisionRef {
  planId: number
  planVersion: number
}

export interface WorkoutPlanRevision {
  basePlanId: number
  basePlanVersion: number
  baseDayId: number
  beforeDayOfWeek: number
  afterDayOfWeek: number
  saveMode?: 'UPDATE_DRAFT' | 'CREATE_REVISION' | null
}

export interface AgentDraftContent {
  revision?: WorkoutPlanRevision
  exercisePreference?: AgentExercisePreferenceDraft
  adjustment?: WorkoutAdjustmentPreview
  workoutMealLink?: AgentWorkoutMealLink
  mealRecord?: AgentMealRecordDraft
  workoutPlan?: AgentWorkoutPlanDraft
  mealPlan?: AgentMealPlanDraft | Record<string, unknown>
  warnings: string[]
  assumptions: string[]
}

/** 意图识别结果；尚未识别时为 null。 */
export type AgentIntent =
  | 'FITNESS_QA'
  | 'WORKOUT_PLAN'
  | 'MEAL_PLAN'
  | 'WORKOUT_AND_MEAL_PLAN'
  | 'MEAL_RECORD'
  | 'AVOID_EXERCISE'

/** 知识来源引用（source 事件 / run 详情） */
export interface KnowledgeSourceRef {
  documentId: number
  title: string
  version: string
  sourceUrl: string | null
  publishedAt?: string | null
  relevance: number
}

export interface AgentRunStep {
  node: string
  status: 'SUCCESS' | 'FAILED' | 'RUNNING'
  startedAt: string
  durationMs: number
}

export interface AgentRunDetail {
  runId: string
  conversationId: string
  status: AgentRunStatus
  /** 尚未识别意图时为 null */
  intent: AgentIntent | null
  steps: AgentRunStep[]
  /** 工具调用记录；兼容滚动升级期间的旧响应。 */
  toolCalls?: ToolCallEvent[]
  sources?: KnowledgeSourceRef[]
  draftType: AgentDraftType | null
  draft: AgentDraftContent | null
  confirmationStatus: AgentConfirmationStatus
  draftExpiresAt: string | null
  createdAt: string
  completedAt?: string | null

  /** Run 失败时由后端返回；成功时可能为 null */
  errorCode?: string | null

  /** 可直接展示给用户的失败原因 */
  errorMessage?: string | null
}

export interface CreatedResource {
  type: 'WORKOUT_PLAN' | 'MEAL_PLAN' | 'MEAL_RECORD'
  id: number
}

/** 确认接口支持训练计划和饮食记录；Run 状态与确认状态分别建模。 */
export interface ConfirmRunRequest {
  accepted: boolean
  draftType: AgentDraftType
  comment?: string
}

export interface ConfirmRunResponse {
  runId: string
  status: 'CONFIRMED' | 'REJECTED'
  createdResources: CreatedResource[]
}

/** ---- SSE 事件负载（接口文档 8.3），与事件名一一对应 ---- */
/** 本次 POST 复用了原 Run；接下来通过 GET 恢复结果。 */
export interface RunReusedEvent {
  runId: string
  status: AgentRunStatus
}

export interface AgentStatusEvent {
  runId: string
  node: string
  message: string
}

export interface ToolCallEvent {
  runId: string
  toolCallId: string
  tool: string
  status: 'running' | 'success' | 'failed'
  durationMs?: number | null
  summary?: string
}

export interface SourceEvent {
  runId: string
  sources: KnowledgeSourceRef[]
}

export interface PlanPreviewEvent {
  runId: string
  draftType: AgentDraftType
  requiresConfirmation: boolean
  draft: AgentDraftContent
  expiresAt: string
}

export interface TokenEvent {
  runId: string
  content: string
}

export interface AgentErrorEvent {
  runId: string
  code: string
  message: string
}

export interface DoneEvent {
  runId: string
  messageId: string
  status: AgentRunStatus
  usage: {
    inputTokens: number
    outputTokens: number
  }
}

/** 分页消息列表复用统一分页结构 */
export type AgentMessagePage = PageData<AgentMessage>
