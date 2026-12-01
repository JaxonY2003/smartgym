/**
 * 错误码 → 用户可见文案映射（接口文档 1.6）
 * 前端不根据后端 message 文案判断业务（文档 12.1），展示文案统一维护在这里。
 */
export const ERROR_MESSAGES: Record<string, string> = {
  AUTH_INVALID_CREDENTIALS: '账号或密码错误',
  AUTH_TOKEN_INVALID: '登录状态无效，请重新登录',
  AUTH_TOKEN_EXPIRED: '登录已过期，请重新登录',
  ACCOUNT_ALREADY_EXISTS: '该账号已被注册',
  ACCOUNT_DISABLED: '账号已被禁用，请联系管理员',
  DEFAULT_ROLE_NOT_FOUND: '注册服务暂时不可用，请联系管理员',
  FORBIDDEN: '没有权限执行此操作',
  RESOURCE_NOT_FOUND: '资源不存在',
  ALLERGEN_NOT_FOUND: '过敏原不存在，请刷新后重新选择',
  MUSCLE_GROUP_NOT_FOUND: '肌群不存在，请刷新后重新选择',
  EXERCISE_NOT_FOUND: '训练动作不存在，请刷新后重新选择',
  EQUIPMENT_NOT_FOUND: '器械不存在，请刷新后重新选择',
  EQUIPMENT_UNAVAILABLE: '器械已停用，请刷新器械目录并重新选择',
  EQUIPMENT_DATA_INVALID: '器械配置数据异常，请联系管理员',
  EXERCISE_REVIEW_NOT_READY: '动作资料尚未完善或已停用，请检查审核提示',
  CATALOG_ITEM_DUPLICATE: '同名条目已存在，请改用其他名称或先维护已有条目',
  PLAN_NOT_FOUND: '训练计划不存在，请刷新列表',
  PLAN_DAY_NOT_FOUND: '训练日不存在，请刷新训练计划',
  SESSION_NOT_FOUND: '训练记录不存在，请刷新列表',
  FOOD_NOT_FOUND: '食物不存在，请刷新后重新选择',
  MEAL_PLAN_NOT_FOUND: '饮食计划不存在，请刷新列表',
  MEAL_PLAN_ITEM_NOT_FOUND: '饮食计划中的食物项不存在，请刷新计划',
  MALFORMED_REQUEST: '请求内容格式不正确，请检查后重试',
  INVALID_REQUEST: '请求参数格式不正确，请检查后重试',
  METHOD_NOT_ALLOWED: '请求方式不受支持，请联系管理员',
  UNSUPPORTED_MEDIA_TYPE: '请求内容类型不受支持，请联系管理员',
  VALIDATION_ERROR: '请求参数校验失败',
  DATA_CONFLICT: '数据冲突：数据已存在或不满足保存约束，请刷新后检查',
  WORKOUT_PLAN_SUPERSEDED: '该计划已被新版替代，请查看最新版本',
  WORKOUT_REVISION_UNAVAILABLE: '当前计划无法调整，请检查计划信息、档案和器械条件',
  WORKOUT_REVISION_SOURCE_CHANGED: '原计划已经变化，请返回计划详情重新发起调整',
  WORKOUT_REVISION_NO_CHANGE: '原训练日和目标训练日相同，请换一个目标星期',
  WORKOUT_REVISION_DAY_NOT_FOUND: '原计划没有对应训练日，请重新选择',
  WORKOUT_REVISION_DAY_CONFLICT: '目标星期已经安排训练，请选择其他星期；暂不支持合并或交换',
  WORKOUT_ADJUSTMENT_UNAVAILABLE: '这条反馈或原计划暂不能用于调整，请检查训练记录',
  WORKOUT_ADJUSTMENT_INSUFFICIENT_HISTORY: '这次还没有三次可比较的记录。请在同一计划的同一训练日继续记录该动作。',
  WORKOUT_ADJUSTMENT_NO_CHANGE: '当前训练记录和计划没有符合组数调整条件的动作。',
  PLAN_DAY_MISMATCH: '所选训练日不属于当前训练计划，请重新选择',
  DUPLICATE_SET_INDEX: '同一动作的组序号不能重复，请检查训练记录',
  FOOD_UNIT_NOT_SUPPORTED: '该食物不支持所选单位，请重新选择',
  FOOD_ALLERGEN_CONFLICT: '所选食物与健康档案中的过敏原冲突，请更换食物',
  BUSINESS_RULE_VIOLATION: '不满足训练、营养或安全规则',
  CONFIRMATION_REQUIRED: '该操作需要先确认',
  IDEMPOTENCY_CONFLICT: '重复提交且请求内容不一致',
  IDEMPOTENCY_KEY_REUSED: '提交标识与原请求不一致，请先核实草稿状态',
  IDEMPOTENCY_IN_PROGRESS: '上一次操作仍在处理，请稍后核实结果',
  AGENT_CONFIRMATION_CONDITIONS_CHANGED: '健康档案、器械或动作条件已变化，本次未保存。请检查档案后重试，或重新生成计划',
  AGENT_CONFIRMATION_CONFLICT: '该草稿已被处理，正在核实最终结果',
  AGENT_DRAFT_EXPIRED: '草稿已过期，请重新生成训练计划',
  AGENT_DRAFT_INVALID: '草稿内容无法保存，请重新生成训练计划',
  AGENT_DRAFT_TYPE_UNSUPPORTED: '该类型方案暂时仅支持预览',
  AGENT_DRAFT_TYPE_MISMATCH: '草稿类型与服务端记录不一致，请刷新会话',
  AGENT_RUN_INVALID_STATE: '该草稿目前无法确认，请核实状态或刷新会话',
  CONFIRMATION_RECOVERY_REQUIRED: '检测到尚未核实的操作，请先查询结果；如仍待确认，可重试原操作',
  CONFIRMATION_RESULT_UNKNOWN: '暂时无法确认操作结果，请查询状态或重试原操作',
  AGENT_MESSAGE_ID_REUSED: '这条消息的提交标识已用于其他内容，请重新发送',
  AGENT_MESSAGE_LEGACY_REPLAY_UNSUPPORTED: '该历史消息无法自动重试，请先查看会话中的原结果',
  AGENT_MESSAGE_STATE_INVALID: '消息关联状态异常，请刷新会话后检查结果',
  AGENT_RUN_NOT_FOUND: 'Agent 运行记录不存在',
  AGENT_OUTPUT_INVALID: '模型输出无法解析，请重试',
  AGENT_FEEDBACK_ALREADY_SUBMITTED: '该回答已评价，暂不支持修改',
  AGENT_FEEDBACK_MESSAGE_INVALID: '只能评价 Agent 的回答',
  AGENT_CONVERSATION_BUSY: '对话仍在生成回复，请稍后重试',
  AGENT_CONVERSATION_ARCHIVED: '请先恢复会话，再处理草稿',
  AGENT_BUSY: '当前任务较多，请稍后重试',
  AGENT_INTERRUPTED: '任务被中断，请稍后重试',
  AGENT_EXECUTION_FAILED: '智能回复生成失败，请稍后重试',
  AGENT_TOOL_LIMIT_EXCEEDED: '本轮数据查询次数已达上限，请简化问题后重试',
  AGENT_TOOL_EXECUTION_FAILED: '读取个人数据失败，请稍后重试',
  AGENT_EXECUTION_INTERRUPTED: '本次执行已中断，请重新发送消息',
  AGENT_TASK_PAYLOAD_INVALID: '本次任务无法恢复，请重新发送消息',
  SAFETY_BLOCKED: '该请求存在健康风险，已被拦截',
  MODEL_AUTH_FAILED: '智能服务认证失败，请联系管理员',
  MODEL_QUOTA_EXHAUSTED: '智能服务额度不足，请联系管理员处理',
  MODEL_UNAVAILABLE: '智能服务暂时不可用，请稍后重试',
  RATE_LIMITED: '操作过于频繁，请稍后再试',
  INTERNAL_ERROR: '服务开小差了，请稍后重试',
  // 请求层生成的本地错误码，不是后端业务错误码。
  NETWORK_ERROR: '网络异常或请求超时，请检查网络后重试',
}

export const UNKNOWN_ERROR_MESSAGE = '请求失败，请稍后重试'

export function errorMessageOf(code?: string, detail?: string | null): string {
  // 修订错误由后端构造可操作的业务原因；其他错误继续使用既有映射。
  if (code === 'WORKOUT_REVISION_UNAVAILABLE' && typeof detail === 'string' && detail.trim()) {
    return detail.trim().slice(0, 1000)
  }
  if (code && ERROR_MESSAGES[code]) return ERROR_MESSAGES[code]
  if (code?.startsWith('HTTP_')) return `请求失败（${code.slice(5)}）`
  return UNKNOWN_ERROR_MESSAGE
}

/** VALIDATION_ERROR 时 ApiError.data 的结构（接口文档 1.3） */
export interface FieldError {
  field: string
  reason: string
}
