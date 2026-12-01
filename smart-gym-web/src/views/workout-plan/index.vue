<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import * as workoutApi from '@/api/workout'
import * as exerciseApi from '@/api/exercise'
import {
  GOAL_LABELS,
  PLAN_SOURCE_LABELS,
  PLAN_STATUS_LABELS,
  WEEKDAY_LABELS,
  toOptions,
} from '@/constants/dictionaries'
import { formatDate } from '@/utils/datetime'
import HomeNav from '@/components/HomeNav.vue'
import type { Exercise } from '@/types/api/exercise'
import type { FitnessGoal } from '@/types/api/member'
import type { PlanExercise, PlanExerciseInput, WorkoutPlan } from '@/types/api/workout'

/* ==================== 计划列表 ==================== */

const plans = ref<WorkoutPlan[]>([])
const listLoading = ref(false)
const listError = ref(false)
const statusFilter = ref('ALL')
const PAGE_SIZE = 10
const planView = ref<'CURRENT' | 'HISTORY'>('CURRENT')
const currentPage = ref(1)
const totalPlans = ref(0)
let listRequestVersion = 0

const statusOptions = [
  { label: '全部状态', value: 'ALL' },
  ...toOptions(PLAN_STATUS_LABELS),
]

const totalPages = computed(() => Math.max(1, Math.ceil(totalPlans.value / PAGE_SIZE)))
const hasStatusFilter = computed(() => statusFilter.value !== 'ALL')
const activePlan = computed(() =>
  planView.value === 'CURRENT' && currentPage.value === 1
    ? plans.value.find((plan) => plan.status === 'ACTIVE' && !plan.supersededByPlanId)
    : undefined,
)

function changePlanView(view: 'CURRENT' | 'HISTORY') {
  planView.value = view
  currentPage.value = 1
  void loadPlans()
}

function changeStatus() {
  currentPage.value = 1
  void loadPlans()
}

function clearStatusFilter() {
  statusFilter.value = 'ALL'
  currentPage.value = 1
  void loadPlans()
}

function goPage(page: number) {
  if (page < 1 || page > totalPages.value || page === currentPage.value) return
  currentPage.value = page
  void loadPlans()
}

async function loadPlans() {
  const requestVersion = ++listRequestVersion
  listLoading.value = true
  listError.value = false
  try {
    const data = await workoutApi.getWorkoutPlans({
      status: statusFilter.value === 'ALL' ? undefined : statusFilter.value,
      view: planView.value,
      page: currentPage.value,
      pageSize: PAGE_SIZE,
    })
    if (requestVersion !== listRequestVersion) return
    plans.value = data.items
    totalPlans.value = data.total
  } catch {
    if (requestVersion !== listRequestVersion) return
    plans.value = []
    totalPlans.value = 0
    listError.value = true
  } finally {
    if (requestVersion === listRequestVersion) listLoading.value = false
  }
}

function statusLabel(status: string) {
  return PLAN_STATUS_LABELS[status] ?? status
}

function statusClass(status: string) {
  return `status-${status.toLowerCase()}`
}

function sourceLabel(source: string) {
  return PLAN_SOURCE_LABELS[source] ?? source
}

function planExerciseCount(plan: WorkoutPlan) {
  return plan.days.reduce((sum, day) => sum + day.exercises.length, 0)
}

function repsLabel(exercise: PlanExercise) {
  if (exercise.targetReps) return exercise.targetReps
  if (exercise.targetRepsMin && exercise.targetRepsMax) {
    return `${exercise.targetRepsMin}–${exercise.targetRepsMax}`
  }
  return '—'
}

function restLabel(exercise: PlanExercise) {
  return exercise.restSeconds ? `${exercise.restSeconds} 秒` : '—'
}

async function refreshOpenDetail(planId: number) {
  if (!drawerVisible.value || currentPlan.value?.id !== planId) return
  try {
    currentPlan.value = await workoutApi.getWorkoutPlan(planId)
  } catch {
    // 列表状态已经更新，详情保留旧内容即可，避免用提示打断操作。
  }
}

async function handleActivate(plan: WorkoutPlan) {
  try {
    await ElMessageBox.confirm(
      `激活「${plan.name}」后，其他进行中的计划将被暂停。确定激活吗？`,
      '激活计划',
      { confirmButtonText: '激活', cancelButtonText: '取消', type: 'info' },
    )
  } catch {
    return
  }
  try {
    await workoutApi.activateWorkoutPlan(plan.id)
    ElMessage.success('计划已激活')
    await loadPlans()
    await refreshOpenDetail(plan.id)
  } catch {
    // 拦截器已提示
  }
}

async function handleTogglePause(plan: WorkoutPlan) {
  const pausing = plan.status === 'ACTIVE'
  try {
    await workoutApi.patchWorkoutPlan(plan.id, { status: pausing ? 'PAUSED' : 'ACTIVE' })
    ElMessage.success(pausing ? '计划已暂停' : '计划已恢复')
    await loadPlans()
    await refreshOpenDetail(plan.id)
  } catch {
    // 拦截器已提示
  }
}

async function handleDelete(plan: WorkoutPlan) {
  try {
    await ElMessageBox.confirm(
      `确定删除「${plan.name}」吗？已产生训练记录的计划将归档处理。`,
      '删除计划',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await workoutApi.deleteWorkoutPlan(plan.id)
    ElMessage.success('计划已删除')
    if (currentPlan.value?.id === plan.id) drawerVisible.value = false
    await loadPlans()
  } catch {
    // 拦截器已提示
  }
}

/* ==================== 详情抽屉 ==================== */

const router = useRouter()

function canRevisePlan(plan: WorkoutPlan) {
  return !plan.supersededByPlanId
    && ['DRAFT', 'ACTIVE', 'PAUSED'].includes(plan.status)
    && Number.isSafeInteger(plan.version)
    && plan.version >= 1
}

function revisePlan(plan: WorkoutPlan) {
  if (!canRevisePlan(plan)) return
  void router.push({
    path: '/agent',
    query: {
      revisionPlanId: String(plan.id),
      revisionPlanVersion: String(plan.version),
    },
  })
}

const drawerVisible = ref(false)
const currentPlan = ref<WorkoutPlan | null>(null)

async function openRelatedPlan(planId: number) {
  try {
    openDetail(await workoutApi.getWorkoutPlan(planId))
  } catch {
    ElMessage.warning('该版本暂时无法查看')
  }
}

function openDetail(plan: WorkoutPlan) {
  currentPlan.value = plan
  drawerVisible.value = true
}

// 确认接口返回计划 ID 时直接打开详情，不依赖它是否在列表第一页。
const route = useRoute()
let detailRequestVersion = 0
watch(() => route.query.planId, async (value) => {
  const version = ++detailRequestVersion
  if (typeof value !== 'string' || !/^[1-9]\d*$/.test(value)) return
  const planId = Number(value)
  if (!Number.isSafeInteger(planId)) return
  try {
    const plan = await workoutApi.getWorkoutPlan(planId)
    if (version === detailRequestVersion) openDetail(plan)
  } catch {
    if (version === detailRequestVersion) ElMessage.warning('计划详情暂时无法加载，请在列表中重试')
  }
}, { immediate: true })
onBeforeUnmount(() => { detailRequestVersion++ })

/* ==================== 新建向导 ==================== */

const wizardVisible = ref(false)
const wizardStep = ref(0)
const wizardSubmitting = ref(false)
const basicFormRef = ref<FormInstance>()

const wizardForm = reactive({
  name: '',
  goal: 'FAT_LOSS' as FitnessGoal,
  durationWeeks: 4,
  trainingDaysPerWeek: 3,
  days: [] as {
    dayOfWeek: number
    title: string
    estimatedMinutes: number
    exercises: PlanExerciseInput[]
  }[],
})

const basicRules: FormRules = {
  name: [
    { required: true, message: '请输入计划名称', trigger: 'blur' },
    { min: 2, max: 50, message: '名称为 2～50 个字符', trigger: 'blur' },
  ],
  durationWeeks: [
    { required: true, message: '请填写周期', trigger: 'blur' },
    { type: 'number', min: 1, max: 24, message: '周期为 1～24 周', trigger: 'blur' },
  ],
  trainingDaysPerWeek: [
    { required: true, message: '请选择训练频率', trigger: 'change' },
    { type: 'number', min: 1, max: 7, message: '每周 1～7 天', trigger: 'change' },
  ],
}

const goalOptions = toOptions(GOAL_LABELS)

/** 动作搜索缓存：向导里远程搜索 */
const exerciseOptions = ref<Exercise[]>([])
const exerciseSearching = ref(false)

async function searchExercises(keyword: string) {
  exerciseSearching.value = true
  try {
    const data = await exerciseApi.getExercises({ keyword: keyword || undefined, page: 1, pageSize: 20 })
    exerciseOptions.value = data.items
  } catch {
    exerciseOptions.value = []
  } finally {
    exerciseSearching.value = false
  }
}

/** 第一步确认时，按频率自动生成 N 个空训练日 */
function confirmBasic() {
  const n = wizardForm.trainingDaysPerWeek
  const usedDays = new Set(wizardForm.days.map((d) => d.dayOfWeek))
  const preferred = [1, 3, 5, 2, 4, 6, 7]
  for (const dow of preferred) {
    if (wizardForm.days.length >= n) break
    if (!usedDays.has(dow)) {
      wizardForm.days.push({
        dayOfWeek: dow,
        title: `训练日 ${wizardForm.days.length + 1}`,
        estimatedMinutes: 45,
        exercises: [],
      })
      usedDays.add(dow)
    }
  }
  wizardForm.days = wizardForm.days.slice(0, n)
  wizardStep.value = 1
}

async function nextWizardStep() {
  try {
    await basicFormRef.value?.validate()
  } catch {
    return
  }
  confirmBasic()
}

function addExercise(day: (typeof wizardForm.days)[number]) {
  day.exercises.push({
    exerciseId: undefined as unknown as number,
    sets: 3,
    targetRepsMin: 10,
    targetRepsMax: 12,
    restSeconds: 90,
    notes: '',
  })
}

function removeExercise(day: (typeof wizardForm.days)[number], index: number) {
  day.exercises.splice(index, 1)
}

const daysValid = computed(() =>
  wizardForm.days.length > 0
  && wizardForm.days.every(
    (day) =>
      day.title.trim() !== ''
      && day.exercises.length > 0
      && day.exercises.every((exercise) =>
        exercise.exerciseId
        && exercise.sets > 0
        && exercise.targetRepsMin > 0
        && exercise.targetRepsMax >= exercise.targetRepsMin,
      ),
  ),
)

function openWizard() {
  wizardStep.value = 0
  Object.assign(wizardForm, {
    name: '',
    goal: 'FAT_LOSS',
    durationWeeks: 4,
    trainingDaysPerWeek: 3,
    days: [],
  })
  void searchExercises('')
  wizardVisible.value = true
}

function goToAgent() {
  wizardVisible.value = false
  void router.push('/agent')
}

async function submitWizard() {
  if (!daysValid.value) {
    ElMessage.warning('请为每个训练日填写名称，并至少安排一个有效动作')
    return
  }
  wizardSubmitting.value = true
  try {
    await workoutApi.createWorkoutPlan({
      name: wizardForm.name,
      goal: wizardForm.goal,
      durationWeeks: wizardForm.durationWeeks,
      trainingDaysPerWeek: wizardForm.trainingDaysPerWeek,
      days: wizardForm.days.map((day) => ({
        dayOfWeek: day.dayOfWeek,
        title: day.title,
        estimatedMinutes: day.estimatedMinutes,
        exercises: day.exercises.map((exercise) => ({
          exerciseId: exercise.exerciseId,
          sets: exercise.sets,
          targetRepsMin: exercise.targetRepsMin,
          targetRepsMax: exercise.targetRepsMax,
          restSeconds: exercise.restSeconds,
          notes: exercise.notes || undefined,
        })),
      })),
    })
    ElMessage.success('计划创建成功')
    wizardVisible.value = false
    await loadPlans()
  } catch {
    // 拦截器已提示
  } finally {
    wizardSubmitting.value = false
  }
}

onMounted(() => {
  void loadPlans()
})
</script>

<template>
  <div class="sg-home plan-page">
    <HomeNav />

    <main class="plan-main">
      <header class="plan-head">
        <div class="plan-head__copy">
          <p class="plan-kicker">训练周期</p>
          <h1>训练计划</h1>
          <p class="plan-lede">按周安排动作、组数和休息。当前激活的计划，决定今天练什么。</p>
        </div>
        <div class="plan-head__actions">
          <router-link class="btn btn--line" to="/agent">让 AI 排一份</router-link>
          <button type="button" class="btn btn--ink" @click="openWizard">新建计划</button>
        </div>
      </header>

      <section v-if="activePlan" class="current-ribbon" aria-label="当前执行的计划">
        <p class="current-ribbon__label">当前执行</p>
        <div class="current-ribbon__title">
          <button type="button" class="current-ribbon__name" @click="openDetail(activePlan)">{{ activePlan.name }}</button>
          <span class="current-ribbon__meta">#{{ activePlan.id }} · 版本 {{ activePlan.version }} · {{ activePlan.durationWeeks }} 周 · 每周 {{ activePlan.trainingDaysPerWeek }} 练</span>
        </div>
        <div class="current-ribbon__days">
          <span v-for="day in activePlan.days" :key="day.id">
            {{ WEEKDAY_LABELS[day.dayOfWeek] }} {{ day.exercises.length }} 个动作
          </span>
        </div>
        <button type="button" class="text-link current-ribbon__open" @click="openDetail(activePlan)">打开计划</button>
      </section>

      <section class="plan-ledger" aria-label="训练计划列表">
        <div class="ledger-bar">
          <el-radio-group
            :model-value="planView"
            class="view-tabs"
            aria-label="计划版本视图"
            @change="changePlanView($event as 'CURRENT' | 'HISTORY')"
          >
            <el-radio-button value="CURRENT">当前计划</el-radio-button>
            <el-radio-button value="HISTORY">历史版本</el-radio-button>
          </el-radio-group>
          <div class="ledger-tools">
            <el-select
              v-model="statusFilter"
              class="status-select"
              aria-label="按计划状态筛选"
              @change="changeStatus"
            >
              <el-option v-for="option in statusOptions" :key="option.value" :label="option.label" :value="option.value" />
            </el-select>
            <span class="ledger-count">{{ totalPlans }} 个{{ planView === 'HISTORY' ? '版本' : '计划' }}</span>
          </div>
        </div>

        <div v-if="listLoading" class="plan-skeleton" aria-busy="true" aria-label="正在加载训练计划">
          <div v-for="n in 3" :key="n" class="plan-skeleton__row">
            <span class="skeleton-line skeleton-line--title"></span>
            <span class="skeleton-line skeleton-line--meta"></span>
            <span class="skeleton-line skeleton-line--chips"></span>
          </div>
        </div>

        <div v-else-if="listError" class="plan-state plan-state--error" role="alert">
          <p class="plan-state__kicker">连接中断</p>
          <h2>训练计划暂时没有加载出来。</h2>
          <p>检查网络后重试；已经激活的计划不会受影响。</p>
          <button type="button" class="btn btn--ink" @click="loadPlans">重新加载</button>
        </div>

        <div v-else-if="plans.length === 0" class="plan-state plan-state--empty el-empty">
          <p class="plan-state__kicker">{{ hasStatusFilter ? '筛选结果' : planView === 'HISTORY' ? '版本记录' : '开始安排' }}</p>
          <h2>{{ hasStatusFilter
            ? (planView === 'HISTORY' ? '没有符合条件的历史版本。' : '没有符合条件的计划。')
            : (planView === 'HISTORY' ? '还没有历史版本。' : '还没有训练计划。') }}</h2>
          <p>{{ hasStatusFilter
            ? '换一个状态，或清除筛选查看全部。'
            : planView === 'HISTORY'
              ? '计划被替换或修订后，旧版本会留在这里，训练记录也会跟着保留。'
              : '可以自己排一周，也可以让 AI 结合你的目标、时间和器械先给一版。' }}</p>
          <div class="plan-state__actions">
            <button v-if="hasStatusFilter" type="button" class="btn btn--ink" @click="clearStatusFilter">清除筛选</button>
            <button v-if="!hasStatusFilter && planView === 'CURRENT'" type="button" class="btn btn--ink" @click="openWizard">新建第一份计划</button>
            <router-link v-if="!hasStatusFilter && planView === 'CURRENT'" class="btn btn--line" to="/agent">让 AI 排一份</router-link>
          </div>
        </div>

        <div v-else class="plan-list">
          <article
            v-for="plan in plans"
            :key="plan.id"
            class="plan-card"
            :class="{ 'is-active': plan.status === 'ACTIVE' && !plan.supersededByPlanId }"
          >
            <div class="plan-card__top">
              <div class="plan-card__identity">
                <div class="plan-card__title-row">
                  <span class="plan-stamp" :class="statusClass(plan.status)">{{ statusLabel(plan.status) }}</span>
                  <h2>
                    <button type="button" class="plan-name" @click="openDetail(plan)">{{ plan.name }}</button>
                  </h2>
                </div>
                <p class="plan-card__meta">
                  <span>#{{ plan.id }} · 版本 {{ plan.version }}</span>
                  <span>{{ sourceLabel(plan.source) }}</span>
                  <span v-if="plan.goal">{{ GOAL_LABELS[plan.goal] }}</span>
                  <span>{{ plan.durationWeeks }} 周 · 每周 {{ plan.trainingDaysPerWeek }} 练</span>
                  <span>创建于 {{ formatDate(plan.createdAt) }}</span>
                </p>
                <div v-if="plan.revisionParentPlanId || plan.supersededByPlanId" class="plan-card__links">
                  <button
                    v-if="plan.revisionParentPlanId"
                    type="button"
                    class="text-link"
                    @click="openRelatedPlan(plan.revisionParentPlanId)"
                  >来源计划 #{{ plan.revisionParentPlanId }}</button>
                  <button
                    v-if="plan.supersededByPlanId"
                    type="button"
                    class="text-link"
                    @click="openRelatedPlan(plan.supersededByPlanId)"
                  >查看新版 #{{ plan.supersededByPlanId }}</button>
                </div>
              </div>

              <div class="plan-card__actions">
                <button type="button" class="btn btn--small btn--quiet" @click="openDetail(plan)">查看详情</button>
                <button
                  v-if="!plan.supersededByPlanId && plan.status === 'DRAFT'"
                  type="button"
                  class="btn btn--small btn--ink"
                  @click="handleActivate(plan)"
                >激活</button>
                <button
                  v-if="!plan.supersededByPlanId && plan.status === 'PAUSED'"
                  type="button"
                  class="btn btn--small btn--line"
                  @click="handleTogglePause(plan)"
                >恢复</button>
                <button
                  v-if="!plan.supersededByPlanId && plan.status === 'ACTIVE'"
                  type="button"
                  class="btn btn--small btn--line"
                  @click="handleTogglePause(plan)"
                >暂停</button>
                <button type="button" class="btn btn--small btn--quiet" @click="handleDelete(plan)">删除</button>
              </div>
            </div>

            <div class="plan-card__summary">
              <span>{{ planExerciseCount(plan) }} 个动作</span>
              <span>{{ plan.days.length }} 个训练日</span>
              <span v-if="plan.warnings?.length">{{ plan.warnings.length }} 条提醒</span>
            </div>

            <div class="day-chips" aria-label="训练日安排">
              <span v-for="day in plan.days" :key="day.id" class="day-chip">
                <b>{{ WEEKDAY_LABELS[day.dayOfWeek] }}</b>
                <span class="day-chip__title">{{ day.title }}</span>
                <span class="day-chip__count">{{ day.exercises.length }} 个动作</span>
              </span>
              <span v-if="plan.days.length === 0" class="day-chip day-chip--empty">还没有训练日</span>
            </div>

            <div v-if="plan.warnings?.length" class="plan-warnings">
              <p v-for="(warning, index) in plan.warnings" :key="index" class="plan-warning">{{ warning }}</p>
            </div>
          </article>
        </div>

        <div v-if="!listLoading && !listError && totalPages > 1" class="ledger-pager">
          <button type="button" class="text-link" :disabled="currentPage <= 1" @click="goPage(currentPage - 1)">上一页</button>
          <span>第 {{ currentPage }} / {{ totalPages }} 页</span>
          <button type="button" class="text-link" :disabled="currentPage >= totalPages" @click="goPage(currentPage + 1)">下一页</button>
        </div>
      </section>
    </main>

    <!-- 计划详情 -->
    <el-drawer
      v-model="drawerVisible"
      class="plan-drawer"
      size="580px"
      :with-header="false"
      append-to-body
    >
      <div v-if="currentPlan" class="folio">
        <header class="folio__top">
          <div>
            <p class="folio__kicker">计划档案</p>
            <h2>{{ currentPlan.name }}</h2>
          </div>
          <button type="button" class="folio__close" aria-label="关闭计划详情" @click="drawerVisible = false">×</button>
        </header>

        <div class="folio__status">
          <span class="plan-stamp" :class="statusClass(currentPlan.status)">{{ statusLabel(currentPlan.status) }}</span>
          <span>{{ sourceLabel(currentPlan.source) }}</span>
          <span>#{{ currentPlan.id }} · 版本 {{ currentPlan.version }}</span>
        </div>

        <p v-if="currentPlan.supersededByPlanId" class="folio__notice">
          这是历史版本，训练记录保留在本版本中。
        </p>

        <div class="folio__links">
          <button
            v-if="currentPlan.supersededByPlanId"
            type="button"
            class="text-link"
            @click="openRelatedPlan(currentPlan.supersededByPlanId)"
          >查看新版 #{{ currentPlan.supersededByPlanId }}</button>
          <button
            v-if="currentPlan.revisionParentPlanId"
            type="button"
            class="text-link"
            @click="openRelatedPlan(currentPlan.revisionParentPlanId)"
          >查看来源计划 #{{ currentPlan.revisionParentPlanId }}</button>
        </div>

        <div class="folio__actions">
          <button
            v-if="canRevisePlan(currentPlan)"
            type="button"
            class="btn btn--line btn--small"
            @click="revisePlan(currentPlan)"
          >让 Agent 调整训练日</button>
          <button
            v-if="!currentPlan.supersededByPlanId && currentPlan.status === 'DRAFT'"
            type="button"
            class="btn btn--ink btn--small"
            @click="handleActivate(currentPlan)"
          >激活</button>
          <button
            v-if="!currentPlan.supersededByPlanId && currentPlan.status === 'PAUSED'"
            type="button"
            class="btn btn--line btn--small"
            @click="handleTogglePause(currentPlan)"
          >恢复</button>
          <button
            v-if="!currentPlan.supersededByPlanId && currentPlan.status === 'ACTIVE'"
            type="button"
            class="btn btn--line btn--small"
            @click="handleTogglePause(currentPlan)"
          >暂停</button>
          <button type="button" class="text-link folio__delete" @click="handleDelete(currentPlan)">删除计划</button>
        </div>

        <dl class="folio__facts">
          <div>
            <dt>目标</dt>
            <dd>{{ currentPlan.goal ? GOAL_LABELS[currentPlan.goal] : '未指定' }}</dd>
          </div>
          <div>
            <dt>周期</dt>
            <dd>{{ currentPlan.durationWeeks }} 周</dd>
          </div>
          <div>
            <dt>频率</dt>
            <dd>每周 {{ currentPlan.trainingDaysPerWeek }} 练</dd>
          </div>
          <div>
            <dt>创建日期</dt>
            <dd>{{ formatDate(currentPlan.createdAt) }}</dd>
          </div>
        </dl>

        <div v-if="currentPlan.warnings?.length" class="plan-warnings folio__warnings">
          <p v-for="(warning, index) in currentPlan.warnings" :key="index" class="plan-warning">{{ warning }}</p>
        </div>

        <section v-for="day in currentPlan.days" :key="day.id" class="folio-day">
          <header class="folio-day__head">
            <span class="folio-day__dow">{{ WEEKDAY_LABELS[day.dayOfWeek] }}</span>
            <h3>{{ day.title }}</h3>
            <span v-if="day.estimatedMinutes" class="folio-day__minutes">约 {{ day.estimatedMinutes }} 分钟</span>
          </header>

          <div class="exercise-head" aria-hidden="true">
            <span>动作</span>
            <span>组</span>
            <span>次数</span>
            <span>休息</span>
          </div>
          <div v-for="(exercise, exerciseIndex) in day.exercises" :key="`${exercise.exerciseId}-${exerciseIndex}`" class="exercise-row">
            <div class="exercise-row__name">
              <strong>{{ exercise.exerciseName }}</strong>
              <span v-if="exercise.notes">{{ exercise.notes }}</span>
            </div>
            <span class="exercise-metric"><b>{{ exercise.sets }}</b><em>组</em></span>
            <span class="exercise-metric"><b>{{ repsLabel(exercise) }}</b><em>次</em></span>
            <span class="exercise-metric"><b>{{ restLabel(exercise) }}</b><em>休息</em></span>
          </div>
          <p v-if="day.exercises.length === 0" class="folio-day__empty">这个训练日还没有动作。</p>
        </section>

        <p v-if="currentPlan.days.length === 0" class="folio__empty">这份计划还没有安排训练日。</p>
      </div>
    </el-drawer>

    <!-- 新建训练计划 -->
    <el-dialog
      v-model="wizardVisible"
      class="plan-wizard"
      width="760px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <template #header>
        <div class="wizard-head">
          <p class="wizard-kicker">起草计划</p>
          <h2>{{ wizardStep === 0 ? '先定目标和周期' : '把每一练排进去' }}</h2>
        </div>
      </template>

      <div class="wizard-steps" aria-label="新建计划步骤">
        <span :class="{ 'is-current': wizardStep === 0, 'is-done': wizardStep > 0 }"><b>1</b> 基本信息</span>
        <span :class="{ 'is-current': wizardStep === 1 }"><b>2</b> 训练日安排</span>
      </div>

      <div v-if="wizardStep === 0" class="wizard-step">
        <el-form ref="basicFormRef" :model="wizardForm" :rules="basicRules" label-position="top">
          <el-form-item label="计划名称" prop="name">
            <el-input v-model="wizardForm.name" maxlength="50" placeholder="如：减脂四日训练计划" />
          </el-form-item>
          <div class="wizard-grid">
            <el-form-item label="训练目标">
              <el-select v-model="wizardForm.goal" class="wizard-control">
                <el-option v-for="option in goalOptions" :key="option.value" :label="option.label" :value="option.value" />
              </el-select>
            </el-form-item>
            <el-form-item label="周期（周）" prop="durationWeeks">
              <el-input-number v-model="wizardForm.durationWeeks" :min="1" :max="24" class="wizard-control" />
            </el-form-item>
            <el-form-item label="每周训练天数" prop="trainingDaysPerWeek">
              <el-input-number v-model="wizardForm.trainingDaysPerWeek" :min="1" :max="7" class="wizard-control" />
            </el-form-item>
          </div>
        </el-form>
        <p class="wizard-aside">
          还不确定怎么排？<button type="button" class="text-link" @click="goToAgent">让 AI 先给一版</button>
        </p>
      </div>

      <div v-else class="wizard-step">
        <p class="wizard-tip">每个训练日至少安排一个动作；次数填写区间，例如 10～12 次。</p>
        <div v-for="(day, dayIndex) in wizardForm.days" :key="dayIndex" class="wizard-day">
          <div class="wizard-day__head">
            <span class="wizard-day__number">训练日 {{ dayIndex + 1 }}</span>
            <el-select v-model="day.dayOfWeek" class="dow-select" aria-label="星期">
              <el-option v-for="(label, value) in WEEKDAY_LABELS" :key="value" :label="label" :value="Number(value)" />
            </el-select>
            <el-input v-model="day.title" class="day-title" maxlength="30" placeholder="训练日标题，如：腿部训练" aria-label="训练日标题" />
            <el-input-number v-model="day.estimatedMinutes" :min="15" :max="180" :step="5" controls-position="right" class="day-minutes" aria-label="预计分钟" />
            <span class="wizard-unit">分钟</span>
          </div>

          <div v-if="day.exercises.length" class="wizard-exercise-list">
            <div v-for="(exercise, exerciseIndex) in day.exercises" :key="exerciseIndex" class="wizard-exercise">
              <el-select
                v-model="exercise.exerciseId"
                filterable
                remote
                :remote-method="searchExercises"
                :loading="exerciseSearching"
                placeholder="搜索并选择动作"
                class="ex-select"
                aria-label="动作"
              >
                <el-option v-for="option in exerciseOptions" :key="option.id" :label="option.name" :value="option.id" />
              </el-select>
              <label class="wizard-field wizard-field--sets">
                <span>组</span>
                <el-input-number v-model="exercise.sets" :min="1" :max="10" controls-position="right" class="wizard-number" />
              </label>
              <label class="wizard-field wizard-field--reps">
                <span>次数</span>
                <span class="wizard-reps">
                  <el-input-number v-model="exercise.targetRepsMin" :min="1" :max="50" controls-position="right" class="wizard-number" />
                  <i>至</i>
                  <el-input-number v-model="exercise.targetRepsMax" :min="1" :max="50" controls-position="right" class="wizard-number" />
                </span>
              </label>
              <label class="wizard-field wizard-field--rest">
                <span>休息（秒）</span>
                <el-input-number v-model="exercise.restSeconds" :min="15" :max="300" :step="15" controls-position="right" class="wizard-number" />
              </label>
              <button type="button" class="text-link wizard-remove" @click="removeExercise(day, exerciseIndex)">移除</button>
            </div>
          </div>
          <p v-else class="day-empty">还没有动作。添加一个动作后，这个训练日才可以保存。</p>

          <button type="button" class="btn btn--line btn--small wizard-add" @click="addExercise(day)">添加动作</button>
        </div>
      </div>

      <template #footer>
        <div class="wizard-footer">
          <button v-if="wizardStep === 1" type="button" class="btn btn--quiet" @click="wizardStep = 0">上一步</button>
          <button v-if="wizardStep === 0" type="button" class="btn btn--ink" @click="nextWizardStep">下一步：安排训练日</button>
          <button
            v-else
            type="button"
            class="btn btn--ink"
            :disabled="wizardSubmitting || !daysValid"
            @click="submitWizard"
          >{{ wizardSubmitting ? '正在创建…' : '创建计划' }}</button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* ==================== 页面骨架 ==================== */

.plan-page {
  min-height: 100vh;
  background: var(--sg-paper);
  color: var(--sg-ink);
  font-family: var(--sg-font-body);
}

.plan-main {
  width: min(100% - 80px, var(--sg-container));
  margin: 0 auto;
  padding: 38px 0 72px;
}

.plan-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 30px;
  padding-bottom: 26px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.plan-kicker {
  margin: 0 0 8px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.16em;
}

.plan-head h1 {
  margin: 0;
  font-size: clamp(36px, 4.4vw, 54px);
  font-weight: 600;
  letter-spacing: -0.045em;
  line-height: 1;
}

.plan-lede {
  max-width: 520px;
  margin: 14px 0 0;
  color: var(--sg-ink-2);
  font-size: 13.5px;
  line-height: 1.8;
}

.plan-head__actions {
  display: flex;
  flex: none;
  gap: 8px;
  align-items: center;
}

/* ==================== 当前执行 ==================== */

.current-ribbon {
  display: grid;
  grid-template-columns: 92px minmax(0, 1fr) auto auto;
  align-items: center;
  gap: 18px;
  margin-top: 26px;
  padding: 13px 0 13px 15px;
  border-left: 3px solid var(--sg-signal);
  border-bottom: 1px solid var(--sg-rule);
}

.current-ribbon__label {
  margin: 0;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.12em;
}

.current-ribbon__title {
  min-width: 0;
}

.current-ribbon__name {
  display: block;
  max-width: 100%;
  overflow: hidden;
  border: 0;
  padding: 0;
  background: none;
  color: var(--sg-ink);
  font: inherit;
  font-size: 17px;
  font-weight: 600;
  letter-spacing: -0.02em;
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.current-ribbon__name:hover {
  color: var(--sg-signal);
}

.current-ribbon__meta {
  display: block;
  margin-top: 4px;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

.current-ribbon__days {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  justify-content: flex-end;
}

.current-ribbon__days span {
  padding-left: 7px;
  border-left: 1px solid var(--sg-rule);
  color: var(--sg-ink-2);
  font-size: 10.5px;
  white-space: nowrap;
}

.current-ribbon__open {
  white-space: nowrap;
}

/* ==================== 列表工具条 ==================== */

.plan-ledger {
  margin-top: 34px;
}

.ledger-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding-bottom: 9px;
  border-bottom: 2px solid var(--sg-ink);
}

.view-tabs {
  display: flex;
  align-items: center;
}

.view-tabs :deep(.el-radio-button) {
  margin-right: 22px;
}

.view-tabs :deep(.el-radio-button__inner) {
  padding: 7px 0;
  border: 0;
  border-bottom: 2px solid transparent;
  border-radius: 0;
  outline: none;
  background: none;
  box-shadow: none;
  color: var(--sg-ink-3);
  font: inherit;
  font-size: 13px;
}

.view-tabs :deep(.el-radio-button:first-child .el-radio-button__inner),
.view-tabs :deep(.el-radio-button:last-child .el-radio-button__inner) {
  border-radius: 0;
}

.view-tabs :deep(.el-radio-button.is-active .el-radio-button__inner) {
  border-bottom-color: var(--sg-signal);
  background: none;
  box-shadow: none;
  color: var(--sg-ink);
}

.view-tabs :deep(.el-radio-button__original-radio:focus-visible + .el-radio-button__inner) {
  outline: 2px solid var(--sg-signal);
  outline-offset: 2px;
}

.ledger-tools {
  display: flex;
  align-items: center;
  gap: 14px;
}

.status-select {
  width: 128px;
}

.status-select :deep(.el-select__wrapper) {
  min-height: 32px;
  border: 1px solid var(--sg-rule);
  border-radius: 0;
  background: var(--sg-surface);
  box-shadow: none;
}

.status-select :deep(.el-select__wrapper.is-focused) {
  border-color: var(--sg-ink);
  box-shadow: none;
}

.status-select :deep(.el-select__placeholder) {
  color: var(--sg-ink-2);
  font-size: 11.5px;
}

.ledger-count {
  color: var(--sg-ink-3);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

/* ==================== 加载 / 空 / 错误 ==================== */

.plan-skeleton {
  padding-top: 5px;
}

.plan-skeleton__row {
  display: flex;
  flex-direction: column;
  gap: 11px;
  padding: 22px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.skeleton-line {
  display: block;
  height: 10px;
  background: var(--sg-rule);
  opacity: 0.55;
  animation: skeleton-pulse 1.4s ease-in-out infinite;
}

.skeleton-line--title {
  width: 32%;
  height: 18px;
}

.skeleton-line--meta {
  width: 52%;
}

.skeleton-line--chips {
  width: 76%;
  height: 27px;
}

@keyframes skeleton-pulse {
  0%, 100% { opacity: 0.35; }
  50% { opacity: 0.7; }
}

.plan-state {
  padding: 60px 0 62px;
  border-bottom: 1px solid var(--sg-rule);
}

.plan-state__kicker {
  margin: 0 0 10px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.14em;
}

.plan-state h2 {
  margin: 0;
  font-size: clamp(24px, 3vw, 32px);
  font-weight: 600;
  letter-spacing: -0.035em;
}

.plan-state > p:not(.plan-state__kicker) {
  max-width: 480px;
  margin: 13px 0 0;
  color: var(--sg-ink-2);
  font-size: 13px;
  line-height: 1.8;
}

.plan-state__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 22px;
}

.plan-state.el-empty {
  display: block;
  padding: 60px 0 62px;
  text-align: left;
}

/* ==================== 计划条目 ==================== */

.plan-card {
  position: relative;
  padding: 22px 0 23px;
  border-bottom: 1px solid var(--sg-rule);
}

.plan-card.is-active {
  padding-left: 15px;
  border-left: 3px solid var(--sg-signal);
}

.plan-card__top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24px;
}

.plan-card__identity {
  min-width: 0;
  flex: 1;
}

.plan-card__title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.plan-card__title-row h2 {
  min-width: 0;
  margin: 0;
}

.plan-name {
  display: block;
  max-width: 100%;
  overflow: hidden;
  border: 0;
  padding: 0;
  background: none;
  color: var(--sg-ink);
  font: inherit;
  font-size: 19px;
  font-weight: 600;
  letter-spacing: -0.025em;
  line-height: 1.3;
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
}

.plan-name:hover {
  color: var(--sg-signal);
}

.plan-stamp {
  flex: none;
  display: inline-block;
  padding: 3px 7px;
  border: 1px solid currentColor;
  color: var(--sg-ink-3);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.1em;
  line-height: 1.2;
  transform: rotate(-2deg);
  white-space: nowrap;
}

.plan-stamp.status-active {
  color: var(--sg-positive);
}

.plan-stamp.status-draft {
  color: var(--sg-yellow);
}

.plan-stamp.status-paused {
  color: var(--sg-blue);
}

.plan-stamp.status-archived {
  color: var(--sg-ink-3);
}

.plan-card__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 7px 15px;
  margin: 9px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  line-height: 1.5;
}

.plan-card__meta span + span {
  position: relative;
}

.plan-card__meta span + span::before {
  position: absolute;
  top: 0;
  left: -8px;
  color: var(--sg-rule-strong);
  content: '/';
}

.plan-card__links {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-top: 8px;
}

.plan-card__actions {
  display: flex;
  flex: none;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 4px;
}

.plan-card__summary {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-top: 15px;
  color: var(--sg-ink-3);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
}

.plan-card__summary span + span {
  position: relative;
}

.plan-card__summary span + span::before {
  position: absolute;
  top: 0;
  left: -9px;
  color: var(--sg-rule-strong);
  content: '/';
}

.day-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}

.day-chip {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  align-items: baseline;
  column-gap: 8px;
  min-width: 138px;
  max-width: 220px;
  padding: 7px 10px 7px 0;
  border-top: 1px solid var(--sg-rule);
}

.day-chip b {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 17px;
  font-weight: 500;
  letter-spacing: 0.01em;
  line-height: 1.15;
}

.day-chip__title {
  overflow: hidden;
  color: var(--sg-ink-2);
  font-size: 10.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.day-chip__count {
  grid-column: 2;
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.day-chip--empty {
  display: block;
  color: var(--sg-ink-3);
  font-size: 11px;
}

.plan-warnings {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 13px;
}

.plan-warning {
  margin: 0;
  padding: 7px 10px;
  border-left: 2px solid var(--sg-yellow);
  background: #f8f2e4;
  color: var(--sg-ink-2);
  font-size: 11px;
  line-height: 1.7;
}

.ledger-pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

/* ==================== 按钮 ==================== */

.btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 38px;
  padding: 0 16px;
  border: 1px solid transparent;
  border-radius: 1px;
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0.01em;
  line-height: 1.2;
  text-decoration: none;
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
  background: transparent;
  color: var(--sg-ink);
}

.btn--line:hover {
  border-color: var(--sg-ink);
}

.btn--quiet {
  background: transparent;
  color: var(--sg-ink-2);
}

.btn--quiet:hover {
  color: var(--sg-ink);
}

.btn--small {
  min-height: 31px;
  padding: 0 10px;
  font-size: 11px;
}

.btn:disabled {
  opacity: 0.42;
  cursor: not-allowed;
}

.text-link {
  border: 0;
  padding: 0;
  background: none;
  color: var(--sg-ink-2);
  font: inherit;
  font-size: 11px;
  line-height: 1.5;
  text-decoration: underline;
  text-decoration-color: var(--sg-rule-strong);
  text-underline-offset: 3px;
  cursor: pointer;
}

.text-link:hover {
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal);
}

.text-link:disabled {
  opacity: 0.35;
  cursor: default;
}

/* ==================== 详情档案 ==================== */

:global(.plan-drawer) {
  background: var(--sg-paper);
  color: var(--sg-ink);
}

:global(.plan-drawer .el-drawer__body) {
  padding: 0;
}

.folio {
  min-height: 100%;
  padding: 28px 32px 46px;
}

.folio__top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.folio__kicker {
  margin: 0 0 7px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.14em;
}

.folio__top h2 {
  margin: 0;
  font-size: clamp(25px, 4vw, 34px);
  font-weight: 600;
  letter-spacing: -0.04em;
  line-height: 1.15;
}

.folio__close {
  flex: none;
  width: 36px;
  height: 36px;
  margin: -5px -7px 0 0;
  border: 0;
  background: none;
  color: var(--sg-ink-2);
  font: inherit;
  font-size: 23px;
  line-height: 1;
  cursor: pointer;
}

.folio__close:hover {
  color: var(--sg-signal);
}

.folio__status {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 11px;
  padding: 13px 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

.folio__notice {
  margin: 0 0 4px;
  padding: 9px 11px;
  border-left: 2px solid var(--sg-blue);
  background: #eaf0f5;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.7;
}

.folio__links {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-top: 8px;
}

.folio__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
}

.folio__delete {
  margin-left: 6px;
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal-soft);
}

.folio__facts {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin: 22px 0 0;
  padding: 13px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
}

.folio__facts dt {
  color: var(--sg-ink-3);
  font-size: 9.5px;
  letter-spacing: 0.08em;
}

.folio__facts dd {
  margin: 5px 0 0;
  color: var(--sg-ink);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.folio__warnings {
  margin-top: 18px;
}

.folio-day {
  margin-top: 27px;
  padding-top: 14px;
  border-top: 1px solid var(--sg-ink);
}

.folio-day__head {
  display: grid;
  grid-template-columns: 52px minmax(0, 1fr) auto;
  align-items: baseline;
  gap: 9px;
}

.folio-day__dow {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 25px;
  font-weight: 500;
  letter-spacing: 0.02em;
  line-height: 1;
  white-space: nowrap;
}

.folio-day__head h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
}

.folio-day__minutes {
  color: var(--sg-ink-3);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.exercise-head,
.exercise-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 38px 66px 58px;
  gap: 7px;
  align-items: baseline;
}

.exercise-head {
  margin-top: 14px;
  padding: 5px 0;
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-ink-3);
  font-size: 9px;
  letter-spacing: 0.08em;
}

.exercise-head span:not(:first-child) {
  text-align: right;
}

.exercise-row {
  padding: 9px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.exercise-row__name {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.exercise-row__name strong {
  overflow-wrap: anywhere;
  font-size: 12.5px;
  font-weight: 500;
}

.exercise-row__name span {
  color: var(--sg-ink-3);
  font-size: 10px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.exercise-metric {
  color: var(--sg-ink);
  font-variant-numeric: tabular-nums;
  text-align: right;
}

.exercise-metric b {
  font-family: var(--sg-font-display);
  font-size: 17px;
  font-weight: 500;
  letter-spacing: 0.01em;
}

.exercise-metric em {
  display: none;
  margin-left: 2px;
  color: var(--sg-ink-3);
  font-size: 9px;
  font-style: normal;
}

.folio-day__empty,
.folio__empty {
  margin: 12px 0 0;
  color: var(--sg-ink-3);
  font-size: 11.5px;
}

/* ==================== 新建向导 ==================== */

:global(.plan-wizard) {
  display: flex;
  flex-direction: column;
  max-height: calc(100vh - 24px);
  border: 1px solid var(--sg-rule-strong);
  border-radius: 2px;
  background: var(--sg-paper);
  color: var(--sg-ink);
}

:global(.plan-wizard .el-dialog__header) {
  flex: none;
  margin: 0;
  padding: 24px 28px 0;
}

:global(.plan-wizard .el-dialog__body) {
  flex: 1 1 auto;
  overflow-y: auto;
  padding: 0 28px 24px;
}

:global(.plan-wizard .el-dialog__footer) {
  flex: none;
  padding: 0 28px 24px;
}

.wizard-head {
  padding-bottom: 16px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.wizard-kicker {
  margin: 0 0 7px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.14em;
}

.wizard-head h2 {
  margin: 0;
  font-size: clamp(24px, 3vw, 32px);
  font-weight: 600;
  letter-spacing: -0.04em;
  line-height: 1.15;
}

.wizard-steps {
  display: flex;
  gap: 24px;
  padding: 13px 0;
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-ink-3);
  font-size: 10.5px;
}

.wizard-steps span {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.wizard-steps b {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 17px;
  height: 17px;
  border: 1px solid var(--sg-rule-strong);
  border-radius: 50%;
  font-family: var(--sg-font-display);
  font-size: 12px;
  font-weight: 500;
}

.wizard-steps .is-current {
  color: var(--sg-ink);
}

.wizard-steps .is-current b {
  border-color: var(--sg-ink);
  background: var(--sg-ink);
  color: var(--sg-surface);
}

.wizard-steps .is-done b {
  border-color: var(--sg-positive);
  color: var(--sg-positive);
}

.wizard-step {
  padding-top: 20px;
}

.wizard-grid {
  display: grid;
  grid-template-columns: 1.1fr 1fr 1fr;
  gap: 16px;
}

.wizard-control {
  width: 100%;
}

.wizard-aside {
  margin: 18px 0 0;
  color: var(--sg-ink-3);
  font-size: 11px;
}

.wizard-tip {
  margin: 0 0 14px;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.7;
}

.wizard-day {
  margin-bottom: 12px;
  padding: 13px 14px 14px;
  border: 1px solid var(--sg-rule);
  background: var(--sg-surface);
}

.wizard-day__head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
}

.wizard-day__number {
  flex: none;
  margin-right: 4px;
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 16px;
  letter-spacing: 0.02em;
}

.dow-select {
  width: 82px;
}

.day-title {
  flex: 1;
  min-width: 150px;
}

.day-minutes {
  width: 100px;
}

.wizard-unit {
  color: var(--sg-ink-3);
  font-size: 10px;
}

.wizard-exercise-list {
  margin-top: 12px;
  border-top: 1px solid var(--sg-rule);
}

.wizard-exercise {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 7px;
  padding: 11px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.ex-select {
  width: 190px;
}

.wizard-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
  color: var(--sg-ink-3);
  font-size: 9px;
}

.wizard-number {
  width: 76px;
}

.wizard-reps {
  display: flex;
  align-items: center;
  gap: 3px;
}

.wizard-reps i {
  color: var(--sg-ink-3);
  font-size: 9px;
  font-style: normal;
}

.wizard-remove {
  margin-bottom: 7px;
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal-soft);
}

.wizard-add {
  margin-top: 11px;
}

.day-empty {
  margin: 12px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
}

.wizard-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

/* ==================== Element 表单与输入 ==================== */

.plan-page :deep(.el-form-item) {
  margin-bottom: 16px;
}

.plan-page :deep(.el-form-item__label) {
  padding-bottom: 5px;
  color: var(--sg-ink-2);
  font-size: 10.5px;
  line-height: 1.4;
}

.plan-page :deep(.el-input__wrapper),
.plan-page :deep(.el-select__wrapper),
.plan-page :deep(.el-input-number .el-input__wrapper) {
  min-height: 34px;
  border-radius: 1px;
  background: var(--sg-surface);
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

.plan-page :deep(.el-input__wrapper.is-focus),
.plan-page :deep(.el-select__wrapper.is-focused),
.plan-page :deep(.el-input-number .el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px var(--sg-ink) inset;
}

.plan-page :deep(.el-input__inner) {
  color: var(--sg-ink);
  font-size: 12px;
}

.plan-page :deep(.el-input-number .el-input__inner) {
  font-variant-numeric: tabular-nums;
}

.plan-page :deep(.el-form-item__error) {
  color: var(--sg-signal);
  font-size: 10px;
}

.plan-page :deep(.el-overlay) {
  background: rgba(22, 32, 27, 0.34);
}

.plan-page :deep(.el-message-box) {
  border-radius: 2px;
  border-top: 3px solid var(--sg-ink);
  background: var(--sg-paper);
}

.plan-page :deep(.el-message-box__title) {
  font-family: var(--sg-font-body);
}

:global(.el-overlay.is-message-box) {
  background: rgba(22, 32, 27, 0.34);
}

:global(.plan-wizard .el-input__wrapper),
:global(.plan-wizard .el-select__wrapper),
:global(.plan-wizard .el-input-number .el-input__wrapper) {
  min-height: 34px;
  border-radius: 1px;
  background: var(--sg-surface);
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

:global(.plan-wizard .el-input__wrapper.is-focus),
:global(.plan-wizard .el-select__wrapper.is-focused),
:global(.plan-wizard .el-input-number .el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px var(--sg-ink) inset;
}

:global(.plan-wizard .el-input__inner) {
  color: var(--sg-ink);
  font-size: 12px;
}

:global(.plan-drawer :focus-visible),
:global(.plan-wizard :focus-visible) {
  outline: 2px solid var(--sg-signal);
  outline-offset: 3px;
}

/* ==================== 响应式 ==================== */

@media (max-width: 1080px) {
  .plan-main {
    width: min(100% - 56px, var(--sg-container));
  }

  .current-ribbon {
    grid-template-columns: 82px minmax(0, 1fr) auto auto;
  }

  .folio {
    padding-right: 26px;
    padding-left: 26px;
  }
}

@media (max-width: 900px) {
  .plan-main {
    width: min(100% - 36px, var(--sg-container));
    padding-top: 28px;
    padding-bottom: 52px;
  }

  .plan-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 18px;
  }

  .plan-head__actions {
    width: 100%;
  }

  .plan-head__actions .btn {
    flex: 1;
  }

  .current-ribbon {
    grid-template-columns: 78px minmax(0, 1fr);
    gap: 12px;
  }

  .current-ribbon__days {
    display: none;
  }

  .current-ribbon__open {
    display: none;
  }

  .ledger-bar {
    align-items: flex-start;
    flex-direction: column;
    gap: 8px;
  }

  .ledger-tools {
    width: 100%;
    justify-content: space-between;
  }

  .plan-card__top {
    flex-direction: column;
    gap: 14px;
  }

  .plan-card__actions {
    justify-content: flex-start;
  }

  .folio {
    padding: 24px 22px 38px;
  }

  .folio__facts {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  :global(.plan-drawer) {
    width: 100% !important;
  }

  :global(.plan-wizard) {
    width: calc(100% - 28px) !important;
    max-width: 760px;
  }
}

@media (max-width: 600px) {
  .plan-main {
    width: calc(100% - 32px);
    padding-top: 22px;
  }

  .plan-kicker {
    font-size: 9.5px;
  }

  .plan-head h1 {
    font-size: 36px;
  }

  .plan-lede {
    margin-top: 10px;
    font-size: 12.5px;
  }

  .plan-head__actions .btn {
    min-height: 36px;
    padding: 0 10px;
    font-size: 11px;
  }

  .current-ribbon {
    margin-top: 20px;
    padding-left: 12px;
  }

  .current-ribbon__label {
    font-size: 9px;
  }

  .current-ribbon__name {
    font-size: 15px;
  }

  .current-ribbon__meta {
    font-size: 9.5px;
  }

  .plan-ledger {
    margin-top: 26px;
  }

  .view-tabs :deep(.el-radio-button) {
    margin-right: 15px;
  }

  .status-select {
    width: 116px;
  }

  .plan-card {
    padding-top: 18px;
    padding-bottom: 19px;
  }

  .plan-card.is-active {
    padding-left: 11px;
  }

  .plan-card__title-row {
    align-items: flex-start;
    flex-direction: column;
    gap: 7px;
  }

  .plan-name {
    font-size: 17px;
    white-space: normal;
    overflow-wrap: anywhere;
  }

  .plan-card__meta {
    gap: 5px 10px;
    font-size: 9.5px;
  }

  .plan-card__meta span + span::before {
    left: -6px;
  }

  .plan-card__actions {
    gap: 2px;
  }

  .plan-card__actions .btn {
    min-height: 29px;
    padding: 0 8px;
    font-size: 10.5px;
  }

  .day-chip {
    flex: 1 1 138px;
    max-width: none;
  }

  .plan-state,
  .plan-state.el-empty {
    padding: 44px 0 46px;
  }

  .plan-state h2 {
    font-size: 25px;
  }

  .folio {
    padding: 22px 18px 34px;
  }

  .folio__top h2 {
    font-size: 25px;
  }

  .folio__facts {
    gap: 12px;
  }

  .folio-day__head {
    grid-template-columns: 52px minmax(0, 1fr);
    gap: 7px;
  }

  .folio-day__dow {
    font-size: 21px;
    white-space: nowrap;
  }

  .folio-day__head h3 {
    font-size: 13.5px;
  }

  .folio-day__minutes {
    grid-column: 2;
    font-size: 9.5px;
  }

  .exercise-head {
    display: none;
  }

  .exercise-row {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 4px 7px;
    padding: 11px 0;
  }

  .exercise-row__name {
    grid-column: 1 / -1;
  }

  .exercise-metric {
    display: flex;
    align-items: baseline;
    gap: 3px;
    text-align: left;
  }

  .exercise-metric em {
    display: inline;
  }

  .exercise-metric b {
    font-size: 16px;
  }

  .wizard-grid {
    grid-template-columns: 1fr;
    gap: 0;
  }

  .wizard-day__head {
    align-items: stretch;
  }

  .wizard-day__number {
    width: 100%;
  }

  .dow-select {
    width: 78px;
  }

  .day-title {
    min-width: 120px;
  }

  .day-minutes {
    width: 88px;
  }

  .wizard-exercise {
    display: grid;
    grid-template-columns: 1fr 1fr;
    align-items: end;
    gap: 9px 8px;
  }

  .ex-select {
    grid-column: 1 / -1;
    width: 100%;
  }

  .wizard-field {
    min-width: 0;
  }

  .wizard-field--sets {
    grid-column: 1;
    grid-row: 2;
  }

  .wizard-field--rest {
    grid-column: 2;
    grid-row: 2;
  }

  .wizard-field--reps {
    grid-column: 1 / -1;
    grid-row: 3;
  }

  .wizard-field--reps .wizard-reps {
    width: 100%;
  }

  .wizard-field--reps .wizard-number {
    flex: 1 1 0;
    width: auto;
    min-width: 0;
  }

  .wizard-field--sets .wizard-number,
  .wizard-field--rest .wizard-number {
    width: 100%;
  }

  .wizard-remove {
    grid-column: 1 / -1;
    grid-row: 4;
    margin-bottom: 0;
    text-align: left;
  }

  .wizard-footer {
    flex-direction: column;
  }

  .wizard-footer .btn {
    width: 100%;
  }

  :global(.plan-wizard) {
    width: calc(100% - 20px) !important;
    margin: 10px auto;
  }

  :global(.plan-wizard .el-dialog__header) {
    padding: 20px 18px 0;
  }

  :global(.plan-wizard .el-dialog__body) {
    padding: 0 18px 18px;
  }

  :global(.plan-wizard .el-dialog__footer) {
    padding: 0 18px 18px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .skeleton-line {
    animation: none;
  }

  .btn,
  .text-link,
  .plan-name {
    transition: none;
  }
}
</style>
