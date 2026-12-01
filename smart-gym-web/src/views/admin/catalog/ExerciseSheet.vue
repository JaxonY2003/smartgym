<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminApi,
  type AdminExerciseDetail,
  type CatalogOption,
  type ExerciseReviewStatus,
  type MuscleRole,
  type SaveExerciseInput,
} from '@/api/admin'
import { DIFFICULTY_LABELS, EQUIPMENT_CATEGORY_LABELS } from '@/constants/dictionaries'
import { ApiError } from '@/utils/request'
import { errorMessageOf } from '@/constants/errorMessages'
import { textOf } from '../adminList'

const props = defineProps<{ exerciseId?: number; reviewIntent?: 'approve' | 'revoke' }>()
const emit = defineEmits<{ close: []; saved: [] }>()

const BODYWEIGHT = 'BODYWEIGHT'
const MAX_ITEMS = 100

const REVIEW_LABELS: Record<ExerciseReviewStatus, string> = {
  ELIGIBLE: '已审核，可进入 AI 候选筛选',
  READY_FOR_REVIEW: '资料完整，待审核',
  INCOMPLETE: '资料待完善',
  INACTIVE: '动作已停用',
}
const REVIEW_STAMPS: Record<ExerciseReviewStatus, string> = {
  ELIGIBLE: 'stamp--ok', READY_FOR_REVIEW: 'stamp--hold', INCOMPLETE: 'stamp--wait', INACTIVE: 'stamp--off',
}
const ROLE_LABELS: Record<MuscleRole, string> = { PRIMARY: '主要', SECONDARY: '辅助' }

interface MuscleRow {
  key: number
  muscleGroupId: number | null
  muscleRole: MuscleRole
  inactive: boolean
}
interface EquipmentRow {
  key: number
  equipmentId: number | null
  required: boolean
  requiredQuantity: number | null
  category: string
  inactive: boolean
}
interface ContraindicationRow {
  key: number
  value: string
}

let rowKey = 0
const nextKey = () => ++rowKey

const form = reactive({
  name: '',
  englishName: '',
  description: '',
  difficulty: 'BEGINNER' as AdminExerciseDetail['difficulty'],
  defaultRestSeconds: 90 as number | null,
  instructions: '',
  noKnownContraindications: false,
  contraindications: [] as ContraindicationRow[],
  muscles: [] as MuscleRow[],
  equipment: [] as EquipmentRow[],
})

const detail = ref<AdminExerciseDetail | null>(null)
/** 新建成功后保留服务端 ID，后续保存与审核都走已保存的这条动作，不会重复 POST */
const currentId = ref<number | undefined>(props.exerciseId)
const loading = ref(!!props.exerciseId)
const loadError = ref('')
const saveError = ref('')
const saving = ref(false)
const reviewError = ref('')
const reviewing = ref(false)
const reviewReason = ref('')
const reviewAction = ref<'approve' | 'revoke' | null>(null)
const reviewPanel = ref<HTMLElement>()
const baseline = ref('')

const muscleOptions = ref<CatalogOption[]>([])
const equipmentOptions = ref<CatalogOption[]>([])
const optionsLoading = ref(false)
const optionsError = ref('')

const controller = new AbortController()
let loadToken = 0
onBeforeUnmount(() => controller.abort())

const title = computed(() => props.exerciseId ? `编辑动作 · ${detail.value?.name ?? ''}` : '新增动作')
const busy = computed(() => saving.value || reviewing.value)

onMounted(async () => {
  await loadOptions()
  if (currentId.value) await loadDetail()
  else baseline.value = snapshot()
})

async function loadOptions() {
  optionsLoading.value = true
  optionsError.value = ''
  try {
    const [muscles, equipment] = await Promise.all([
      adminApi.catalogOptions('MUSCLES', controller.signal),
      adminApi.catalogOptions('EQUIPMENT', controller.signal),
    ])
    muscleOptions.value = muscles
    equipmentOptions.value = equipment
  } catch (failure) {
    if (!controller.signal.aborted) optionsError.value = textOf(failure)
  } finally {
    optionsLoading.value = false
  }
}

async function loadDetail() {
  if (!currentId.value) return
  const token = ++loadToken
  loading.value = true
  loadError.value = ''
  try {
    const result = await adminApi.exerciseDetail(currentId.value, controller.signal)
    if (token !== loadToken) return
    applyDetail(result)
    if (props.reviewIntent) startReview(props.reviewIntent)
  } catch (failure) {
    if (token === loadToken && !controller.signal.aborted) loadError.value = textOf(failure)
  } finally {
    if (token === loadToken) loading.value = false
  }
}

/** 详情里的关联可能已停用，补进选项列表，避免下拉无法显示名称或被静默丢弃 */
function mergeOptions(list: CatalogOption[], id: number, name: string, detailText: string, status: string) {
  if (!list.some((option) => option.id === id)) list.push({ id, name, detail: detailText, status })
}

function applyDetail(data: AdminExerciseDetail) {
  detail.value = data
  form.name = data.name
  form.englishName = data.englishName ?? ''
  form.description = data.description ?? ''
  form.difficulty = data.difficulty
  form.defaultRestSeconds = data.defaultRestSeconds ?? 90
  form.instructions = data.instructions ?? ''
  // null = 尚未维护；[] = 已确认无已知禁忌；非空 = 已维护条目
  form.noKnownContraindications = Array.isArray(data.contraindications) && data.contraindications.length === 0
  form.contraindications = (data.contraindications ?? []).map((value) => ({ key: nextKey(), value }))
  form.muscles = data.muscles.map((item) => {
    mergeOptions(muscleOptions.value, item.muscleGroupId, item.name, '', item.status)
    return {
      key: nextKey(), muscleGroupId: item.muscleGroupId, muscleRole: item.muscleRole,
      inactive: item.status !== 'ACTIVE',
    }
  })
  form.equipment = data.equipment.map((item) => {
    mergeOptions(equipmentOptions.value, item.equipmentId, item.name, item.category, item.status)
    return {
      key: nextKey(), equipmentId: item.equipmentId, required: item.required,
      requiredQuantity: item.requiredQuantity, category: item.category,
      inactive: item.status !== 'ACTIVE',
    }
  })
  baseline.value = snapshot()
}

/** 审核失败后只回填审核状态，保留表单内容与已保存的 ID */
function applyReviewState(data: AdminExerciseDetail) {
  detail.value = data
}

function snapshot() {
  return JSON.stringify({
    name: form.name.trim(),
    englishName: form.englishName.trim(),
    description: form.description.trim(),
    difficulty: form.difficulty,
    defaultRestSeconds: form.defaultRestSeconds,
    instructions: form.instructions.trim(),
    noKnown: form.noKnownContraindications,
    contraindications: form.noKnownContraindications
      ? []
      : form.contraindications.map((row) => row.value.trim()).filter(Boolean),
    muscles: form.muscles.map((row) => [row.muscleGroupId, row.muscleRole]),
    equipment: form.equipment.map((row) => [row.equipmentId, row.required, row.requiredQuantity, row.category]),
  })
}

const dirty = computed(() => snapshot() !== baseline.value)
const canReview = computed(() => !!detail.value && !dirty.value && !busy.value)

function categoryOf(equipmentId: number | null) {
  if (equipmentId == null) return ''
  return equipmentOptions.value.find((option) => option.id === equipmentId)?.detail ?? ''
}

function optionLabel(option: CatalogOption) {
  const category = EQUIPMENT_CATEGORY_LABELS[option.detail as keyof typeof EQUIPMENT_CATEGORY_LABELS]
  const suffix = option.status && option.status !== 'ACTIVE' ? '（已停用）' : ''
  return category ? `${option.name} · ${category}${suffix}` : `${option.name}${suffix}`
}

function onEquipmentChange(row: EquipmentRow) {
  row.category = categoryOf(row.equipmentId)
  row.inactive = equipmentOptions.value.find((option) => option.id === row.equipmentId)?.status !== 'ACTIVE'
  if (row.category === BODYWEIGHT) {
    row.required = true
    row.requiredQuantity = null
  }
}

function onEquipmentRequiredChange(row: EquipmentRow) {
  if (!row.required) row.requiredQuantity = null
  else if (row.category === BODYWEIGHT) row.requiredQuantity = null
}

function onMuscleChange(row: MuscleRow) {
  row.inactive = muscleOptions.value.find((option) => option.id === row.muscleGroupId)?.status !== 'ACTIVE'
}

function addMuscle() {
  if (form.muscles.length >= MAX_ITEMS) return
  form.muscles.push({ key: nextKey(), muscleGroupId: null, muscleRole: 'PRIMARY', inactive: false })
}
function addEquipment() {
  if (form.equipment.length >= MAX_ITEMS) return
  form.equipment.push({ key: nextKey(), equipmentId: null, required: true, requiredQuantity: null, category: '', inactive: false })
}
function addContraindication() {
  if (form.contraindications.length >= MAX_ITEMS) return
  form.contraindications.push({ key: nextKey(), value: '' })
}

function buildPayload(): SaveExerciseInput | null {
  const name = form.name.trim()
  if (!name) {
    saveError.value = '请输入动作名称。'
    return null
  }
  if (!form.difficulty) {
    saveError.value = '请选择动作难度。'
    return null
  }
  const muscles = form.muscles
  if (muscles.some((row) => row.muscleGroupId == null)) {
    saveError.value = '有肌群行尚未选择肌群，请选择或删除该行。'
    return null
  }
  if (new Set(muscles.map((row) => row.muscleGroupId)).size !== muscles.length) {
    saveError.value = '同一个肌群不能重复关联。'
    return null
  }
  const equipment = form.equipment
  if (equipment.some((row) => row.equipmentId == null)) {
    saveError.value = '有器械行尚未选择器械，请选择或删除该行。'
    return null
  }
  if (new Set(equipment.map((row) => row.equipmentId)).size !== equipment.length) {
    saveError.value = '同一个器械不能重复关联。'
    return null
  }
  const quantityRow = equipment.find((row) => row.category !== BODYWEIGHT && row.required
    && row.requiredQuantity != null
    && (!Number.isInteger(row.requiredQuantity) || row.requiredQuantity < 1 || row.requiredQuantity > 1000))
  if (quantityRow) {
    saveError.value = '实体必需器械的数量须为 1 至 1000 的整数。'
    return null
  }
  const items = form.noKnownContraindications
    ? []
    : form.contraindications.map((row) => row.value.trim()).filter(Boolean)
  if (!form.noKnownContraindications && form.contraindications.some((row) => row.value.trim() && row.value.length > 200)) {
    saveError.value = '单条禁忌说明不得超过 200 个字符。'
    return null
  }

  return {
    name,
    englishName: form.englishName.trim() || null,
    description: form.description.trim() || null,
    difficulty: form.difficulty,
    defaultRestSeconds: form.defaultRestSeconds ?? null,
    instructions: form.instructions.trim() || null,
    // 未确认时提交 null，表示尚未维护；不要自动变成 []
    contraindications: form.noKnownContraindications ? [] : (items.length ? items : null),
    muscles: muscles.map((row) => ({ muscleGroupId: row.muscleGroupId!, muscleRole: row.muscleRole })),
    equipment: equipment.map((row) => ({
      equipmentId: row.equipmentId!,
      required: row.category === BODYWEIGHT ? true : row.required,
      requiredQuantity: row.category === BODYWEIGHT || !row.required ? null : row.requiredQuantity,
    })),
  }
}

async function save() {
  if (busy.value || loading.value) return
  saveError.value = ''
  reviewError.value = ''
  const payload = buildPayload()
  if (!payload) return
  saving.value = true
  try {
    const saved = currentId.value
      ? await adminApi.updateExercise(currentId.value, payload)
      : await adminApi.createExercise(payload)
    currentId.value = saved.id
    applyDetail(saved)
    ElMessage.success('资料已保存，需要重新审核')
    emit('saved')
  } catch (failure) {
    saveError.value = textOf(failure)
  } finally {
    saving.value = false
  }
}

function startReview(action: 'approve' | 'revoke') {
  if (!detail.value || busy.value) return
  if (dirty.value) {
    reviewError.value = '有未保存的修改，请先保存资料再审核。'
    scrollToReview()
    return
  }
  if (action === 'approve' && !detail.value.reviewReady) {
    reviewError.value = '资料尚未完善或已停用，不能提交审核。请先按提示补全资料。'
    scrollToReview()
    return
  }
  reviewError.value = ''
  reviewReason.value = ''
  reviewAction.value = action
  scrollToReview()
}

async function scrollToReview() {
  await nextTick()
  reviewPanel.value?.scrollIntoView({ block: 'nearest' })
}

async function submitReview() {
  if (!detail.value || !reviewAction.value || reviewing.value) return
  const reason = reviewReason.value.trim()
  if (!reason) {
    reviewError.value = '请填写审核说明。'
    return
  }
  if (reason.length > 500) {
    reviewError.value = '审核说明不得超过 500 个字符。'
    return
  }
  const eligible = reviewAction.value === 'approve'
  reviewing.value = true
  reviewError.value = ''
  try {
    const saved = await adminApi.reviewExercise(detail.value.id, eligible, reason)
    applyReviewState(saved)
    reviewAction.value = null
    reviewReason.value = ''
    ElMessage.success(eligible ? '已通过审核' : '已撤销审核')
    emit('saved')
  } catch (failure) {
    // 审核失败不重新创建动作：保留已保存的 ID 与表单，只重新拉取审核状态
    reviewError.value = failure instanceof ApiError
      ? errorMessageOf(failure.code, failure.message)
      : textOf(failure)
    if (currentId.value) {
      try {
        const fresh = await adminApi.exerciseDetail(currentId.value, controller.signal)
        applyReviewState(fresh)
      } catch {
        // 详情刷新失败时保留当前状态，错误提示已经给出
      }
    }
  } finally {
    reviewing.value = false
  }
}

async function close() {
  if (busy.value) return
  if (dirty.value) {
    try {
      await ElMessageBox.confirm('有未保存的修改，关闭后不会保留。', '放弃修改？', {
        customClass: 'sg-messagebox',
        confirmButtonText: '放弃并关闭', cancelButtonText: '继续编辑', type: 'warning',
      })
    } catch {
      return
    }
  }
  emit('close')
}
</script>

<template>
  <el-dialog class="sg-sheet" :model-value="true" :title="title" width="min(900px, 96vw)"
    :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" @close="close">
    <div v-loading="loading" class="sheet-body">
      <p v-if="loadError" class="sheet-error" role="alert">
        {{ loadError }}
        <button type="button" class="text-link" @click="loadDetail">重新加载</button>
      </p>
      <p v-if="optionsError" class="sheet-error" role="alert">
        肌群／器械选项加载失败：{{ optionsError }}
        <button type="button" class="text-link" @click="loadOptions">重新加载选项</button>
      </p>

      <template v-if="!loadError">
        <section class="sheet-section">
          <header class="sheet-section__head">
            <div>
              <p class="sheet-kicker">01 · 资料</p>
              <h3>动作基础资料</h3>
            </div>
            <span class="sheet-note">保存即撤销此前的编排审核</span>
          </header>
          <el-form label-position="top" :disabled="busy" @submit.prevent="save">
            <div class="grid-2">
              <el-form-item label="命名" required>
                <el-input v-model="form.name" maxlength="128" aria-label="动作名称" />
              </el-form-item>
              <el-form-item label="英文名">
                <el-input v-model="form.englishName" maxlength="128" aria-label="英文名" />
              </el-form-item>
              <el-form-item label="难度" required>
                <el-select v-model="form.difficulty" aria-label="动作难度">
                  <el-option v-for="(text, value) in DIFFICULTY_LABELS" :key="value" :label="text" :value="value" />
                </el-select>
              </el-form-item>
              <el-form-item label="默认休息时间（秒）">
                <el-input-number v-model="form.defaultRestSeconds" :min="0" :max="3600" :precision="0" />
              </el-form-item>
            </div>
            <el-form-item label="动作描述">
              <el-input v-model="form.description" type="textarea" :rows="2" maxlength="1000" show-word-limit
                aria-label="动作描述" />
            </el-form-item>
            <el-form-item label="动作执行说明">
              <el-input v-model="form.instructions" type="textarea" :rows="4" maxlength="10000" show-word-limit
                aria-label="动作执行说明" placeholder="分步说明动作要领；审核通过要求已填写" />
            </el-form-item>
          </el-form>
        </section>

        <section class="sheet-section">
          <header class="sheet-section__head">
            <div>
              <p class="sheet-kicker">02 · 关系</p>
              <h3>肌群关系</h3>
            </div>
            <button type="button" class="text-link" :disabled="busy" @click="addMuscle">添加肌群</button>
          </header>
          <p class="sheet-note">至少关联一个「主要」肌群才能通过审核；只有辅助肌群属于资料不完整。</p>
          <p v-if="!form.muscles.length" class="sheet-note">尚未关联肌群。</p>
          <div v-for="row in form.muscles" :key="row.key" class="sheet-row">
            <el-select v-model="row.muscleGroupId" filterable :loading="optionsLoading" placeholder="选择肌群"
              aria-label="肌群" class="row-grow" @change="onMuscleChange(row)">
              <el-option v-for="option in muscleOptions" :key="option.id" :label="optionLabel(option)" :value="option.id" />
            </el-select>
            <el-select v-model="row.muscleRole" aria-label="肌群角色" class="row-role">
              <el-option v-for="(text, value) in ROLE_LABELS" :key="value" :label="text" :value="value" />
            </el-select>
            <span v-if="row.inactive" class="stamp stamp--off">已停用</span>
            <button type="button" class="text-link text-link--danger" :disabled="busy"
              @click="form.muscles = form.muscles.filter((item) => item.key !== row.key)">删除</button>
          </div>
        </section>

        <section class="sheet-section">
          <header class="sheet-section__head">
            <div>
              <p class="sheet-kicker">03 · 依赖</p>
              <h3>器械依赖</h3>
            </div>
            <button type="button" class="text-link" :disabled="busy" @click="addEquipment">添加器械</button>
          </header>
          <p class="sheet-note">
            徒手动作必须显式关联「自重」分类的器械，自动记为必需且不占数量；实体必需器械需填写正整数数量。
          </p>
          <p v-if="!form.equipment.length" class="sheet-note">尚未关联器械。</p>
          <div v-for="row in form.equipment" :key="row.key" class="sheet-row">
            <el-select v-model="row.equipmentId" filterable :loading="optionsLoading" placeholder="选择器械"
              aria-label="器械" class="row-grow" @change="onEquipmentChange(row)">
              <el-option v-for="option in equipmentOptions" :key="option.id" :label="optionLabel(option)" :value="option.id" />
            </el-select>
            <el-checkbox v-model="row.required" :disabled="row.category === BODYWEIGHT" @change="onEquipmentRequiredChange(row)">
              必需
            </el-checkbox>
            <el-input-number v-model="row.requiredQuantity" :min="1" :max="1000" :precision="0" :controls="false"
              :disabled="!row.required || row.category === BODYWEIGHT" placeholder="数量" aria-label="必需数量"
              class="row-qty" />
            <span v-if="row.inactive" class="stamp stamp--off">已停用</span>
            <button type="button" class="text-link text-link--danger" :disabled="busy"
              @click="form.equipment = form.equipment.filter((item) => item.key !== row.key)">删除</button>
          </div>
        </section>

        <section class="sheet-section">
          <header class="sheet-section__head">
            <div>
              <p class="sheet-kicker">04 · 安全</p>
              <h3>禁忌信息</h3>
            </div>
            <button type="button" class="text-link" :disabled="busy || form.noKnownContraindications"
              @click="addContraindication">添加条目</button>
          </header>
          <el-checkbox v-model="form.noKnownContraindications" :disabled="busy" class="contra-confirm">
            确认该动作没有已知禁忌条目
          </el-checkbox>
          <p class="sheet-note">未勾选且不填条目时保存为「尚未维护」，会阻止审核通过；勾选后保存为「已确认无已知禁忌」。</p>
          <template v-if="!form.noKnownContraindications">
            <p v-if="!form.contraindications.length" class="sheet-note">尚未维护禁忌条目。</p>
            <div v-for="row in form.contraindications" :key="row.key" class="sheet-row">
              <el-input v-model="row.value" maxlength="200" placeholder="例如：严重膝关节疼痛" aria-label="禁忌条目"
                class="row-grow" />
              <button type="button" class="text-link text-link--danger" :disabled="busy"
                @click="form.contraindications = form.contraindications.filter((item) => item.key !== row.key)">删除</button>
            </div>
          </template>
        </section>

        <section v-if="detail" class="sheet-section" aria-label="Agent 编排审核">
          <header class="sheet-section__head">
            <div>
              <p class="sheet-kicker">05 · 审核</p>
              <h3>Agent 编排审核</h3>
            </div>
            <span class="stamp" :class="REVIEW_STAMPS[detail.reviewStatus]">{{ REVIEW_LABELS[detail.reviewStatus] }}</span>
          </header>
          <p class="sheet-note">
            审核通过只表示该动作可以进入 AI 候选筛选，不代表适用于每一位用户；Agent 仍会按经验、器械数量、健康限制和避开偏好筛选。
          </p>
          <ul v-if="detail.reviewIssues.length" class="issues" aria-label="待完善提示">
            <li v-for="issue in detail.reviewIssues" :key="issue.code">{{ issue.message }}</li>
          </ul>
          <p v-if="dirty" class="sheet-note sheet-note--warn">有未保存的修改，保存后才能提交审核。</p>

          <div v-if="!reviewAction" ref="reviewPanel" class="review-actions">
            <button v-if="!detail.agentPlanEligible" type="button" class="btn btn--ink"
              :disabled="!canReview || !detail.reviewReady" @click="startReview('approve')">审核通过</button>
            <button v-else type="button" class="btn btn--line" :disabled="!canReview" @click="startReview('revoke')">
              撤销审核
            </button>
            <span v-if="!detail.agentPlanEligible && !detail.reviewReady" class="sheet-note">
              资料尚未完善，暂时不能提交审核。
            </span>
          </div>

          <div v-else ref="reviewPanel" class="review-form">
            <p class="sheet-note">审核前请核对动作变式是否适合按组数／次数编排，纯计时动作不应通过审核。</p>
            <el-input v-model="reviewReason" type="textarea" :rows="3" maxlength="500" show-word-limit
              aria-label="审核说明" placeholder="填写审核说明，会写入审计日志" />
            <div class="review-actions">
              <button type="button" class="btn btn--ink" :disabled="reviewing" @click="submitReview">
                {{ reviewAction === 'approve' ? '确认通过审核' : '确认撤销审核' }}
              </button>
              <button type="button" class="btn btn--line" :disabled="reviewing" @click="reviewAction = null">返回</button>
            </div>
          </div>
          <p v-if="reviewError" class="sheet-error" role="alert">{{ reviewError }}</p>
        </section>

        <p v-if="saveError" class="sheet-error" role="alert">{{ saveError }}</p>
      </template>
    </div>

    <template #footer>
      <el-button :disabled="busy" @click="close">关闭</el-button>
      <el-button type="primary" :loading="saving"
        :disabled="busy || loading || !!loadError || optionsLoading || !!optionsError" @click="save">
        保存资料
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.sheet-body {
  max-height: min(66vh, 690px);
  min-height: 120px;
  padding-right: 4px;
  overflow-y: auto;
}

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 16px;
}

.row-grow {
  flex: 1 1 240px;
  min-width: 0;
}

.row-role {
  width: 108px;
}

.row-qty {
  width: 96px;
}

.contra-confirm {
  margin-bottom: 6px;
}

.issues {
  margin: 0 0 10px;
  padding-left: 18px;
  color: var(--sg-signal);
  font-size: 11px;
  line-height: 1.6;
}

.issues li::marker {
  color: var(--sg-signal);
}

.review-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 10px;
}

.review-form {
  display: grid;
  gap: 8px;
  margin-top: 4px;
}

.stamp {
  display: inline-block;
  padding: 2px 6px;
  border: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 8.5px;
  letter-spacing: 0.06em;
  line-height: 1.25;
  white-space: nowrap;
  transform: rotate(-1.5deg);
}

.stamp--ok {
  border-color: var(--sg-positive);
  color: var(--sg-positive);
}

.stamp--hold {
  border-color: var(--sg-yellow);
  color: var(--sg-yellow);
}

.stamp--wait {
  border-color: var(--sg-rule-strong);
  color: var(--sg-ink-3);
}

.stamp--off {
  color: var(--sg-ink-3);
}

.btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 34px;
  padding: 0 15px;
  border: 1px solid transparent;
  border-radius: 1px;
  background: transparent;
  color: var(--sg-ink);
  font: inherit;
  font-size: 11.5px;
  font-weight: 500;
  line-height: 1.2;
  white-space: nowrap;
  cursor: pointer;
  transition: background-color 0.15s ease, border-color 0.15s ease, color 0.15s ease;
}

.btn--ink {
  background: var(--sg-ink);
  color: var(--sg-surface);
}

.btn--ink:hover {
  background: #26332d;
}

.btn--line {
  border-color: var(--sg-rule-strong);
  color: var(--sg-ink-2);
}

.btn--line:hover {
  border-color: var(--sg-ink);
  color: var(--sg-ink);
}

.btn:disabled {
  opacity: 0.42;
  cursor: not-allowed;
}

@media (max-width: 640px) {
  .grid-2 {
    grid-template-columns: minmax(0, 1fr);
  }

  .row-role {
    width: 88px;
  }
}
</style>
