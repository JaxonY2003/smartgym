<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import * as workoutApi from '@/api/workout'
import * as exerciseApi from '@/api/exercise'
import {
  BODY_PART_LABELS,
  SESSION_STATUS_LABELS,
  WEEKDAY_LABELS,
  toOptions,
} from '@/constants/dictionaries'
import { useRestTimer } from '@/composables/useRestTimer'
import { formatDateTime, toLocalIso } from '@/utils/datetime'
import HomeNav from '@/components/HomeNav.vue'
import type { Exercise } from '@/types/api/exercise'
import type { WorkoutSession } from '@/types/api/workout'

function two(value: number) {
  return String(value).padStart(2, '0')
}

function localDateKey(date: Date) {
  return `${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())}`
}

function dateParts(iso: string | null | undefined) {
  const date = iso ? new Date(iso) : null
  if (!date || Number.isNaN(date.getTime())) {
    return { day: '—', month: '—', time: '—', weekday: '' }
  }
  const dow = date.getDay() === 0 ? 7 : date.getDay()
  return {
    day: two(date.getDate()),
    month: `${date.getMonth() + 1} 月`,
    time: `${two(date.getHours())}:${two(date.getMinutes())}`,
    weekday: WEEKDAY_LABELS[dow] ?? '',
  }
}

const todayDate = localDateKey(new Date())
const todayParts = dateParts(todayDate)

/* ==================== 今日训练单 ==================== */

const todayView = ref<workoutApi.WorkoutPlanDayView | null>(null)
const todayLoading = ref(false)
const todayError = ref(false)

interface EntryRow {
  exerciseId: number
  exerciseName: string
  targetSets: number
  targetReps: string
  restSeconds: number | null
  setEntries: { weightKg: number | null; reps: number | null; completed: boolean }[]
}

const entryRows = ref<EntryRow[]>([])
const sessionSaving = ref(false)
const fatigueLevel = ref(5)
const painLevel = ref(0)
const sessionNote = ref('')
const {
  state: restState,
  label: restLabel,
  seconds: restSecondsLeft,
  start: startRest,
  pause: pauseRest,
  resume: resumeRest,
  reset: resetRest,
} = useRestTimer()

async function loadToday() {
  todayLoading.value = true
  todayError.value = false
  try {
    const data = await workoutApi.getTodayPlan()
    todayView.value = data
    entryRows.value = (data?.exercises ?? []).map((exercise) => ({
      exerciseId: exercise.exerciseId,
      exerciseName: exercise.exerciseName,
      targetSets: exercise.sets,
      targetReps: exercise.targetReps,
      restSeconds: exercise.restSeconds,
      setEntries: Array.from({ length: exercise.sets }, () => ({
        weightKg: null,
        reps: null,
        completed: false,
      })),
    }))
  } catch {
    todayView.value = null
    entryRows.value = []
    todayError.value = true
  } finally {
    todayLoading.value = false
  }
}

const weekdayLabel = computed(() => {
  const dow = new Date().getDay()
  return WEEKDAY_LABELS[dow === 0 ? 7 : dow] ?? ''
})

const completion = computed(() => {
  const total = entryRows.value.reduce((sum, row) => sum + row.setEntries.length, 0)
  const done = entryRows.value.reduce(
    (sum, row) => sum + row.setEntries.filter((entry) => entry.completed).length,
    0,
  )
  return { total, done, rate: total === 0 ? 0 : done / total }
})

const completionPercent = computed(() => Math.round(completion.value.rate * 100))

const totalVolume = computed(() =>
  entryRows.value.reduce(
    (sum, row) =>
      sum + row.setEntries.reduce(
        (inner, entry) => inner + (entry.completed && entry.weightKg && entry.reps ? entry.weightKg * entry.reps : 0),
        0,
      ),
    0,
  ),
)

function beginRest(row: EntryRow) {
  if (row.restSeconds == null || row.restSeconds <= 0) return
  startRest(row.restSeconds, row.exerciseName)
}

async function saveSession() {
  const hasAnySet = entryRows.value.some((row) => row.setEntries.some((entry) => entry.completed))
  if (!hasAnySet) {
    ElMessage.warning('请至少勾选完成一组训练')
    return
  }
  sessionSaving.value = true
  const now = new Date()
  try {
    await workoutApi.createWorkoutSession({
      id: 0,
      planId: todayView.value?.planId ?? null,
      planDayId: todayView.value?.dayId ?? null,
      startedAt: toLocalIso(now),
      endedAt: toLocalIso(now),
      status: 'COMPLETED',
      sets: entryRows.value.flatMap((row) =>
        row.setEntries
          .filter((entry) => entry.completed)
          .map((entry, index) => ({
            exerciseId: row.exerciseId,
            setIndex: index + 1,
            weightKg: entry.weightKg,
            reps: entry.reps,
            completed: true,
            restSeconds: row.restSeconds,
          })),
      ),
      fatigueLevel: fatigueLevel.value,
      painBodyPart: null,
      painLevel: painLevel.value,
      note: sessionNote.value || null,
    })
    ElMessage.success('训练记录已保存')
    sessionNote.value = ''
    resetRest()
    await loadToday()
    await loadHistory()
  } catch {
    // 拦截器已提示
  } finally {
    sessionSaving.value = false
  }
}

/* ==================== 自由训练 ==================== */

const freeDialogVisible = ref(false)
const freeFormRef = ref<FormInstance>()
const freeSaving = ref(false)
const exerciseOptions = ref<Exercise[]>([])
const exerciseSearching = ref(false)

const freeForm = reactive({
  exerciseId: undefined as number | undefined,
  exerciseName: '',
  sets: 3,
  entries: [
    { weightKg: null as number | null, reps: null as number | null, completed: true },
    { weightKg: null as number | null, reps: null as number | null, completed: true },
    { weightKg: null as number | null, reps: null as number | null, completed: true },
  ],
  fatigueLevel: 5,
  note: '',
})

const freeRules: FormRules = {
  exerciseId: [{ required: true, message: '请选择动作', trigger: 'change' }],
}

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

function syncFreeSets() {
  const count = freeForm.sets
  while (freeForm.entries.length < count) {
    freeForm.entries.push({ weightKg: null, reps: null, completed: true })
  }
  freeForm.entries = freeForm.entries.slice(0, count)
}

function onFreeExerciseChange(id: number | undefined) {
  freeForm.exerciseName = exerciseOptions.value.find((exercise) => exercise.id === id)?.name ?? ''
}

function openFreeDialog() {
  Object.assign(freeForm, {
    exerciseId: undefined,
    exerciseName: '',
    sets: 3,
    entries: [
      { weightKg: null, reps: null, completed: true },
      { weightKg: null, reps: null, completed: true },
      { weightKg: null, reps: null, completed: true },
    ],
    fatigueLevel: 5,
    note: '',
  })
  void searchExercises('')
  freeDialogVisible.value = true
}

async function submitFreeSession() {
  const valid = await freeFormRef.value?.validate().catch(() => false)
  if (!valid) return
  freeSaving.value = true
  const now = new Date()
  try {
    await workoutApi.createWorkoutSession({
      id: 0,
      planId: null,
      planDayId: null,
      startedAt: toLocalIso(now),
      endedAt: toLocalIso(now),
      status: 'COMPLETED',
      sets: freeForm.entries
        .filter((entry) => entry.completed)
        .map((entry, index) => ({
          exerciseId: freeForm.exerciseId!,
          setIndex: index + 1,
          weightKg: entry.weightKg,
          reps: entry.reps,
          completed: true,
          restSeconds: null,
        })),
      fatigueLevel: freeForm.fatigueLevel,
      painBodyPart: null,
      painLevel: 0,
      note: freeForm.note || null,
    })
    ElMessage.success('自由训练已记录')
    freeDialogVisible.value = false
    await loadHistory()
  } catch {
    // 拦截器已提示
  } finally {
    freeSaving.value = false
  }
}

/* ==================== 历史记录 ==================== */

const sessions = ref<WorkoutSession[]>([])
const historyLoading = ref(false)
const historyError = ref(false)
const historyTotal = ref(0)
const historyPage = ref(1)
const HISTORY_PAGE_SIZE = 10
let historyRequestVersion = 0

const historyPages = computed(() => Math.max(1, Math.ceil(historyTotal.value / HISTORY_PAGE_SIZE)))

async function loadHistory() {
  const requestVersion = ++historyRequestVersion
  historyLoading.value = true
  historyError.value = false
  try {
    const data = await workoutApi.getWorkoutSessions({
      page: historyPage.value,
      pageSize: HISTORY_PAGE_SIZE,
    })
    if (requestVersion !== historyRequestVersion) return
    sessions.value = data.items
    historyTotal.value = data.total
  } catch {
    if (requestVersion !== historyRequestVersion) return
    sessions.value = []
    historyTotal.value = 0
    historyError.value = true
  } finally {
    if (requestVersion === historyRequestVersion) historyLoading.value = false
  }
}

function goHistoryPage(page: number) {
  if (page < 1 || page > historyPages.value || page === historyPage.value) return
  historyPage.value = page
  void loadHistory()
}

function sessionVolume(session: WorkoutSession) {
  return (session.sets ?? []).reduce(
    (sum, entry) => sum + (entry.completed && entry.weightKg && entry.reps ? entry.weightKg * entry.reps : 0),
    0,
  )
}

function sessionExerciseCount(session: WorkoutSession) {
  return new Set((session.sets ?? []).map((entry) => entry.exerciseId)).size
}

function sessionDuration(session: WorkoutSession) {
  if (session.durationMinutes != null) return session.durationMinutes
  if (!session.startedAt || !session.endedAt) return null
  const start = new Date(session.startedAt).getTime()
  const end = new Date(session.endedAt).getTime()
  if (Number.isNaN(start) || Number.isNaN(end) || end <= start) return null
  return Math.round((end - start) / 60000)
}

function sessionDate(session: WorkoutSession) {
  return dateParts(session.startedAt)
}

function statusLabel(status: string) {
  return SESSION_STATUS_LABELS[status] ?? status
}

function statusClass(status: string) {
  return `status-${status.toLowerCase()}`
}

function canAdjust(session: WorkoutSession) {
  return session.status === 'COMPLETED'
    && Boolean(session.planId)
    && Boolean(session.planDayId)
    && session.feedback?.[0]?.shouldAdjustNextPlan === true
}

/* ==================== 训练反馈 ==================== */

const feedbackVisible = ref(false)
const feedbackSaving = ref(false)
const feedbackSessionId = ref(0)
const feedbackSession = ref<WorkoutSession | null>(null)
const feedbackFormRef = ref<FormInstance>()

const feedbackForm = reactive({
  fatigueLevel: 5,
  painBodyPart: 'KNEE' as string,
  painLevel: 0,
  feeling: '',
  shouldAdjustNextPlan: false,
})

const feedbackRules: FormRules = {
  feeling: [{ required: true, message: '请描述训练感受', trigger: 'blur' }],
}

const bodyPartOptions = toOptions(BODY_PART_LABELS)

function openFeedback(session: WorkoutSession) {
  feedbackSessionId.value = session.id
  feedbackSession.value = session
  Object.assign(feedbackForm, {
    fatigueLevel: session.fatigueLevel ?? 5,
    painBodyPart: 'KNEE',
    painLevel: 0,
    feeling: '',
    shouldAdjustNextPlan: false,
  })
  feedbackVisible.value = true
}

async function submitFeedback() {
  const valid = await feedbackFormRef.value?.validate().catch(() => false)
  if (!valid) return
  feedbackSaving.value = true
  try {
    await workoutApi.submitWorkoutFeedback(feedbackSessionId.value, {
      fatigueLevel: feedbackForm.fatigueLevel,
      painBodyPart: feedbackForm.painLevel > 0 ? feedbackForm.painBodyPart : null,
      painLevel: feedbackForm.painLevel,
      feeling: feedbackForm.feeling,
      shouldAdjustNextPlan: feedbackForm.shouldAdjustNextPlan,
    })
    ElMessage.success('反馈已提交')
    feedbackVisible.value = false
    await loadHistory()
  } catch {
    // 拦截器已提示
  } finally {
    feedbackSaving.value = false
  }
}

onMounted(() => {
  void loadToday()
  void loadHistory()
})
</script>

<template>
  <div class="sg-home session-page">
    <HomeNav />

    <main class="session-main">
      <header class="session-head">
        <div class="session-head__copy">
          <p class="session-kicker">训练日志</p>
          <h1>训练记录</h1>
          <p class="session-lede">一组一组写下来。今天的重量、次数和感受，会决定下一次怎么练。</p>
        </div>
        <div class="session-head__actions">
          <router-link class="btn btn--line" to="/workout-plan">训练计划</router-link>
          <button type="button" class="btn btn--ink" @click="openFreeDialog">记一笔自由训练</button>
        </div>
      </header>

      <section class="today-sheet" aria-label="今日训练单">
        <header class="sheet-head">
          <div class="sheet-date">
            <span class="sheet-date__day">{{ todayParts.day }}</span>
            <span class="sheet-date__month">{{ todayParts.month }}</span>
            <span class="sheet-date__weekday">{{ weekdayLabel }}</span>
          </div>
          <div class="sheet-heading">
            <p class="sheet-kicker">今日训练单</p>
            <h2 v-if="todayView">{{ todayView.title }}</h2>
            <h2 v-else>休息日</h2>
            <p v-if="todayView" class="sheet-meta">
              <router-link
                class="sheet-plan-link"
                :to="{ path: '/workout-plan', query: { planId: String(todayView.planId) } }"
              >{{ todayView.planName }}</router-link>
              <span v-if="todayView.estimatedMinutes">约 {{ todayView.estimatedMinutes }} 分钟</span>
            </p>
            <p v-else class="sheet-meta">今天没有安排训练，休息也是训练的一部分。</p>
          </div>
          <span v-if="todayView" class="sheet-stamp">今日</span>
        </header>

        <div v-if="todayLoading" class="sheet-skeleton" aria-busy="true" aria-label="正在加载今日训练">
          <span class="skeleton-line skeleton-line--wide"></span>
          <span class="skeleton-line skeleton-line--medium"></span>
          <span class="skeleton-line skeleton-line--block"></span>
        </div>

        <div v-else-if="todayError" class="sheet-state sheet-state--error" role="alert">
          <p class="state-kicker">连接中断</p>
          <h2>今日训练单没有加载出来。</h2>
          <p>检查网络后重试；已保存的训练记录不会受影响。</p>
          <button type="button" class="btn btn--ink" @click="loadToday">重新加载</button>
        </div>

        <div v-else-if="!todayView" class="sheet-state sheet-state--empty">
          <p class="state-kicker">休息日</p>
          <h2>今天没有安排训练。</h2>
          <p>可以休息，也可以补记一次自由训练。自由训练不会写入计划，只留下这次的数据。</p>
          <div class="state-actions">
            <router-link class="btn btn--line" to="/workout-plan">去训练计划</router-link>
            <button type="button" class="btn btn--ink" @click="openFreeDialog">记一笔自由训练</button>
          </div>
        </div>

        <template v-else>
          <div class="sheet-stats">
            <div class="stat">
              <b>{{ completion.done }}<small>/{{ completion.total }}</small></b>
              <span>已完成组数</span>
            </div>
            <div class="stat">
              <b>{{ completionPercent }}<small>%</small></b>
              <span>完成度</span>
            </div>
            <div class="stat">
              <b>{{ totalVolume > 0 ? Math.round(totalVolume) : '—' }}</b>
              <span>训练容量 / kg</span>
            </div>
            <div class="stat-progress" aria-hidden="true">
              <span :style="{ width: `${completionPercent}%` }"></span>
            </div>
          </div>

          <div v-if="restState !== 'idle'" class="rest-timer" aria-label="组间休息倒计时">
            <div class="rest-timer__copy">
              <span class="rest-timer__label">组间休息</span>
              <strong class="rest-timer__exercise">{{ restLabel }}</strong>
            </div>
            <strong v-if="restState === 'finished'" class="rest-timer__clock" role="status">休息结束</strong>
            <strong v-else class="rest-timer__clock" role="timer">{{ restSecondsLeft }} 秒</strong>
            <div class="rest-timer__actions">
              <button v-if="restState === 'running'" type="button" class="btn btn--line btn--small" @click="pauseRest">暂停</button>
              <button v-if="restState === 'paused'" type="button" class="btn btn--line btn--small" @click="resumeRest">继续</button>
              <button type="button" class="btn btn--quiet btn--small" @click="resetRest">
                {{ restState === 'finished' ? '关闭' : '跳过' }}
              </button>
            </div>
          </div>

          <div class="entry-list">
            <article v-for="(row, rowIndex) in entryRows" :key="row.exerciseId" class="entry-block">
              <header class="entry-head">
                <span class="entry-index">{{ two(rowIndex + 1) }}</span>
                <div class="entry-heading">
                  <h3>{{ row.exerciseName }}</h3>
                  <p>
                    {{ row.targetSets }} 组 × {{ row.targetReps || '—' }} 次
                    <span v-if="row.restSeconds"> · 组间休息 {{ row.restSeconds }} 秒</span>
                  </p>
                </div>
                <button
                  v-if="row.restSeconds"
                  type="button"
                  class="btn btn--line btn--small"
                  @click="beginRest(row)"
                >开始休息</button>
              </header>

              <div class="set-table">
                <div class="set-head" aria-hidden="true">
                  <span>完成</span>
                  <span>重量 / kg</span>
                  <span></span>
                  <span>次数</span>
                </div>
                <div
                  v-for="(entry, setIndex) in row.setEntries"
                  :key="setIndex"
                  class="set-row"
                  :class="{ 'is-completed': entry.completed }"
                >
                  <el-checkbox v-model="entry.completed" class="set-check">
                    第 {{ setIndex + 1 }} 组
                  </el-checkbox>
                  <el-input-number
                    v-model="entry.weightKg"
                    :min="0"
                    :max="500"
                    :step="2.5"
                    :precision="1"
                    :disabled="!entry.completed"
                    controls-position="right"
                    class="set-input"
                    placeholder="重量"
                    :aria-label="`第 ${setIndex + 1} 组重量`"
                  />
                  <span class="set-times">×</span>
                  <el-input-number
                    v-model="entry.reps"
                    :min="0"
                    :max="100"
                    :disabled="!entry.completed"
                    controls-position="right"
                    class="set-input"
                    placeholder="次数"
                    :aria-label="`第 ${setIndex + 1} 组次数`"
                  />
                </div>
              </div>
            </article>
          </div>

          <section class="session-feel" aria-label="训练感受">
            <header class="feel-head">
              <p class="state-kicker">收尾</p>
              <h3>今天练得怎么样</h3>
            </header>
            <div class="feel-grid">
              <label class="feel-field">
                <span class="feel-label-row">
                  <span class="feel-label">疲劳程度</span>
                  <b>{{ fatigueLevel }}</b>
                </span>
                <el-slider v-model="fatigueLevel" :min="1" :max="10" aria-label="疲劳程度" />
              </label>
              <label class="feel-field">
                <span class="feel-label-row">
                  <span class="feel-label">疼痛程度</span>
                  <b>{{ painLevel }}</b>
                </span>
                <el-slider v-model="painLevel" :min="0" :max="10" aria-label="疼痛程度" />
              </label>
              <label class="feel-note">
                <span class="feel-label">备注（选填）</span>
                <el-input
                  v-model="sessionNote"
                  maxlength="100"
                  placeholder="如：最后一组动作有点变形，下次减一点重量"
                />
              </label>
            </div>
          </section>

          <div class="save-bar">
            <p>保存后会生成一条训练记录，可以在下面补充反馈。</p>
            <button type="button" class="btn btn--ink" :disabled="sessionSaving" @click="saveSession">
              {{ sessionSaving ? '正在保存…' : '保存今日训练记录' }}
            </button>
          </div>
        </template>
      </section>

      <section class="history-section" aria-label="历史训练记录">
        <header class="history-head">
          <div>
            <p class="state-kicker">训练记录簿</p>
            <h2>过去练过什么</h2>
          </div>
          <span class="history-count">{{ historyTotal }} 次记录</span>
        </header>

        <div v-if="historyLoading" class="history-skeleton" aria-busy="true" aria-label="正在加载历史训练记录">
          <div v-for="n in 3" :key="n" class="history-skeleton__row">
            <span class="skeleton-line skeleton-line--date"></span>
            <span class="skeleton-line skeleton-line--medium"></span>
          </div>
        </div>

        <div v-else-if="historyError" class="history-state" role="alert">
          <p class="state-kicker">连接中断</p>
          <h3>训练记录暂时没有加载出来。</h3>
          <p>检查网络后重试；已保存的记录不会丢失。</p>
          <button type="button" class="btn btn--ink btn--small" @click="loadHistory">重新加载</button>
        </div>

        <div v-else-if="sessions.length === 0" class="history-state history-state--empty">
          <p class="state-kicker">还没有记录</p>
          <h3>完成一次训练后，这里会留下第一条记录。</h3>
          <p>今天没有计划也没关系，可以先记一笔自由训练。</p>
          <button type="button" class="btn btn--ink btn--small" @click="openFreeDialog">记一笔自由训练</button>
        </div>

        <div v-else class="session-list">
          <article v-for="session in sessions" :key="session.id" class="session-row">
            <div class="session-date">
              <span class="session-date__day">{{ sessionDate(session).day }}</span>
              <span class="session-date__month">{{ sessionDate(session).month }}</span>
              <span class="session-date__time">{{ sessionDate(session).time }}</span>
            </div>

            <div class="session-body">
              <header class="session-title-row">
                <span class="session-stamp" :class="statusClass(session.status)">{{ statusLabel(session.status) }}</span>
                <h3>训练记录 <span>#{{ session.id }}</span></h3>
                <router-link
                  v-if="session.planId"
                  class="session-plan-link"
                  :to="{ path: '/workout-plan', query: { planId: String(session.planId) } }"
                >计划 #{{ session.planId }}</router-link>
              </header>
              <div class="session-metrics">
                <span><b>{{ sessionExerciseCount(session) }}</b> 个动作</span>
                <span><b>{{ session.sets?.length ?? 0 }}</b> 组</span>
                <span><b>{{ sessionVolume(session) > 0 ? Math.round(sessionVolume(session)) : '—' }}</b> kg</span>
                <span v-if="session.fatigueLevel != null"><b>{{ session.fatigueLevel }}</b> 疲劳</span>
                <span v-if="sessionDuration(session)"><b>{{ sessionDuration(session) }}</b> 分钟</span>
              </div>
              <p v-if="session.note" class="session-note">{{ session.note }}</p>
            </div>

            <div class="session-actions">
              <button type="button" class="btn btn--small btn--line" @click="openFeedback(session)">反馈</button>
              <router-link
                v-if="canAdjust(session)"
                class="text-link adjustment-link"
                :to="{
                  path: '/agent',
                  query: {
                    workoutSessionId: String(session.id),
                    workoutFeedbackId: String(session.feedback?.[0]?.id),
                  },
                }"
              >根据反馈调整</router-link>
            </div>
          </article>
        </div>

        <div v-if="!historyLoading && !historyError && historyPages > 1" class="history-pager">
          <button type="button" class="text-link" :disabled="historyPage <= 1" @click="goHistoryPage(historyPage - 1)">上一页</button>
          <span>第 {{ historyPage }} / {{ historyPages }} 页</span>
          <button type="button" class="text-link" :disabled="historyPage >= historyPages" @click="goHistoryPage(historyPage + 1)">下一页</button>
        </div>
      </section>
    </main>

    <!-- 自由训练 -->
    <el-dialog
      v-model="freeDialogVisible"
      class="session-dialog"
      width="640px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <template #header>
        <div class="dialog-head">
          <p class="state-kicker">补记一练</p>
          <h2>记录自由训练</h2>
          <p>不写入计划，只留下这次的动作和感受。</p>
        </div>
      </template>

      <el-form ref="freeFormRef" :model="freeForm" :rules="freeRules" label-position="top">
        <el-form-item label="动作" prop="exerciseId">
          <el-select
            v-model="freeForm.exerciseId"
            filterable
            remote
            :remote-method="searchExercises"
            :loading="exerciseSearching"
            placeholder="搜索并选择动作"
            class="dialog-control"
            aria-label="动作"
            @change="onFreeExerciseChange"
          >
            <el-option v-for="option in exerciseOptions" :key="option.id" :label="option.name" :value="option.id" />
          </el-select>
        </el-form-item>

        <el-form-item label="组数">
          <el-input-number
            v-model="freeForm.sets"
            :min="1"
            :max="10"
            class="sets-input"
            aria-label="组数"
            @change="syncFreeSets"
          />
        </el-form-item>

        <div class="free-set-list">
          <div v-for="(entry, index) in freeForm.entries" :key="index" class="free-set-row">
            <el-checkbox v-model="entry.completed">第 {{ index + 1 }} 组</el-checkbox>
            <el-input-number
              v-model="entry.weightKg"
              :min="0"
              :max="500"
              :step="2.5"
              :precision="1"
              controls-position="right"
              class="free-set-input"
              placeholder="重量"
              :aria-label="`第 ${index + 1} 组重量`"
            />
            <span class="set-times">×</span>
            <el-input-number
              v-model="entry.reps"
              :min="0"
              :max="100"
              controls-position="right"
              class="free-set-input"
              placeholder="次数"
              :aria-label="`第 ${index + 1} 组次数`"
            />
          </div>
        </div>

        <el-form-item label="疲劳程度" class="dialog-slider-item">
          <div class="dialog-slider">
            <el-slider v-model="freeForm.fatigueLevel" :min="1" :max="10" aria-label="疲劳程度" />
            <b>{{ freeForm.fatigueLevel }}</b>
          </div>
        </el-form-item>
        <el-form-item label="备注（选填）">
          <el-input v-model="freeForm.note" maxlength="100" placeholder="今天的状态、动作感受或下次注意点" />
        </el-form-item>
      </el-form>

      <template #footer>
        <div class="dialog-footer">
          <button type="button" class="btn btn--quiet" @click="freeDialogVisible = false">取消</button>
          <button type="button" class="btn btn--ink" :disabled="freeSaving" @click="submitFreeSession">
            {{ freeSaving ? '正在保存…' : '保存自由训练' }}
          </button>
        </div>
      </template>
    </el-dialog>

    <!-- 训练反馈 -->
    <el-dialog
      v-model="feedbackVisible"
      class="session-dialog"
      width="620px"
      :close-on-click-modal="false"
    >
      <template #header>
        <div class="dialog-head">
          <p class="state-kicker">训练反馈</p>
          <h2>这次练得怎么样</h2>
          <p v-if="feedbackSession">
            训练于 {{ formatDateTime(feedbackSession.startedAt) }}，记录 #{{ feedbackSession.id }}
          </p>
        </div>
      </template>

      <el-form ref="feedbackFormRef" :model="feedbackForm" :rules="feedbackRules" label-position="top">
        <el-form-item label="疲劳程度">
          <div class="dialog-slider">
            <el-slider v-model="feedbackForm.fatigueLevel" :min="1" :max="10" aria-label="疲劳程度" />
            <b>{{ feedbackForm.fatigueLevel }}</b>
          </div>
        </el-form-item>

        <el-form-item label="疼痛部位与程度">
          <div class="pain-row">
            <el-select
              v-model="feedbackForm.painBodyPart"
              :disabled="feedbackForm.painLevel === 0"
              class="pain-select"
              aria-label="疼痛部位"
            >
              <el-option v-for="option in bodyPartOptions" :key="option.value" :label="option.label" :value="option.value" />
            </el-select>
            <el-slider v-model="feedbackForm.painLevel" :min="0" :max="10" aria-label="疼痛程度" />
            <b class="pain-value">{{ feedbackForm.painLevel }}</b>
          </div>
        </el-form-item>

        <el-form-item label="训练感受" prop="feeling">
          <el-input
            v-model="feedbackForm.feeling"
            type="textarea"
            :rows="4"
            maxlength="200"
            show-word-limit
            placeholder="如：右膝在下蹲时轻微不适，整体状态不错"
          />
        </el-form-item>

        <el-form-item>
          <el-checkbox v-model="feedbackForm.shouldAdjustNextPlan">希望下一阶段计划据此调整</el-checkbox>
        </el-form-item>
      </el-form>

      <template #footer>
        <div class="dialog-footer">
          <button type="button" class="btn btn--quiet" @click="feedbackVisible = false">取消</button>
          <button type="button" class="btn btn--ink" :disabled="feedbackSaving" @click="submitFeedback">
            {{ feedbackSaving ? '正在提交…' : '提交反馈' }}
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* ==================== 页面骨架 ==================== */

.session-page {
  min-height: 100vh;
  background: var(--sg-paper);
  color: var(--sg-ink);
  font-family: var(--sg-font-body);
}

.session-main {
  width: min(100% - 80px, var(--sg-container));
  margin: 0 auto;
  padding: 38px 0 72px;
}

.session-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 30px;
  padding-bottom: 26px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.session-kicker,
.state-kicker {
  margin: 0 0 8px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.16em;
}

.session-head h1 {
  margin: 0;
  font-size: clamp(36px, 4.4vw, 54px);
  font-weight: 600;
  letter-spacing: -0.045em;
  line-height: 1;
}

.session-lede {
  max-width: 550px;
  margin: 14px 0 0;
  color: var(--sg-ink-2);
  font-size: 13.5px;
  line-height: 1.8;
}

.session-head__actions {
  display: flex;
  flex: none;
  align-items: center;
  gap: 8px;
}

/* ==================== 今日训练单 ==================== */

.today-sheet {
  margin-top: 30px;
  border-top: 2px solid var(--sg-ink);
}

.sheet-head {
  display: grid;
  grid-template-columns: 86px minmax(0, 1fr) auto;
  align-items: center;
  gap: 20px;
  padding: 17px 0 18px;
  border-bottom: 1px solid var(--sg-rule);
}

.sheet-date {
  display: grid;
  grid-template-columns: auto auto;
  align-items: baseline;
  column-gap: 7px;
  padding-right: 16px;
  border-right: 1px solid var(--sg-rule);
}

.sheet-date__day {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 42px;
  font-weight: 500;
  letter-spacing: -0.02em;
  line-height: 0.95;
}

.sheet-date__month {
  color: var(--sg-ink-2);
  font-size: 10px;
  white-space: nowrap;
}

.sheet-date__weekday {
  grid-column: 1 / -1;
  margin-top: 5px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.08em;
}

.sheet-heading {
  min-width: 0;
}

.sheet-kicker {
  margin: 0 0 5px;
  color: var(--sg-ink-3);
  font-size: 9.5px;
  letter-spacing: 0.12em;
}

.sheet-heading h2 {
  margin: 0;
  font-size: clamp(23px, 2.8vw, 30px);
  font-weight: 600;
  letter-spacing: -0.035em;
  line-height: 1.2;
}

.sheet-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 7px 14px;
  margin: 7px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
}

.sheet-plan-link {
  color: var(--sg-ink-2);
  text-decoration: underline;
  text-decoration-color: var(--sg-rule-strong);
  text-underline-offset: 3px;
}

.sheet-plan-link:hover {
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal);
}

.sheet-stamp {
  padding: 4px 8px;
  border: 1px solid var(--sg-signal);
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.12em;
  transform: rotate(-2deg);
}

.sheet-stats {
  display: grid;
  grid-template-columns: 150px 130px 170px minmax(100px, 1fr);
  align-items: end;
  gap: 22px;
  padding: 17px 0 16px;
  border-bottom: 1px solid var(--sg-rule);
}

.stat {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.stat b {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 32px;
  font-weight: 500;
  letter-spacing: -0.01em;
  line-height: 0.95;
}

.stat b small {
  margin-left: 2px;
  color: var(--sg-ink-3);
  font-size: 15px;
}

.stat span {
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.stat-progress {
  height: 4px;
  margin-bottom: 3px;
  background: var(--sg-rule);
}

.stat-progress span {
  display: block;
  height: 100%;
  background: var(--sg-signal);
  transition: width 0.25s ease;
}

/* ==================== 休息计时 ==================== */

.rest-timer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px 18px;
  margin: 17px 0 2px;
  padding: 11px 14px;
  border-left: 3px solid var(--sg-signal);
  background: var(--sg-surface);
}

.rest-timer__copy {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 130px;
}

.rest-timer__label {
  color: var(--sg-signal);
  font-size: 9.5px;
  font-weight: 500;
  letter-spacing: 0.1em;
}

.rest-timer__exercise {
  font-size: 12px;
  font-weight: 500;
}

.rest-timer__clock {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 27px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  line-height: 1;
}

.rest-timer__actions {
  display: flex;
  gap: 5px;
  margin-left: auto;
}

/* ==================== 动作录入 ==================== */

.entry-list {
  border-top: 1px solid var(--sg-ink);
}

.entry-block {
  padding: 20px 0 21px;
  border-bottom: 1px solid var(--sg-rule);
}

.entry-head {
  display: grid;
  grid-template-columns: 28px minmax(0, 1fr) auto;
  align-items: start;
  gap: 10px;
}

.entry-index {
  padding-top: 2px;
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}

.entry-heading {
  min-width: 0;
}

.entry-heading h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.02em;
}

.entry-heading p {
  margin: 5px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

.set-table {
  max-width: 640px;
  margin: 13px 0 0 38px;
}

.set-head,
.set-row {
  display: grid;
  grid-template-columns: 92px minmax(90px, 1fr) 16px minmax(90px, 1fr);
  gap: 8px;
  align-items: center;
}

.set-head {
  padding: 4px 0;
  border-bottom: 1px solid var(--sg-ink);
  color: var(--sg-ink-3);
  font-size: 9px;
  letter-spacing: 0.06em;
}

.set-head span:nth-child(2),
.set-head span:nth-child(4) {
  text-align: right;
}

.set-row {
  padding: 7px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.set-row.is-completed {
  background: linear-gradient(90deg, rgba(195, 58, 45, 0.035), transparent 55%);
}

.set-check {
  min-width: 0;
}

.set-input {
  width: 100%;
}

.set-times {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 15px;
  text-align: center;
}

/* ==================== 收尾 ==================== */

.session-feel {
  margin-top: 26px;
  padding: 18px 0 0;
  border-top: 2px solid var(--sg-ink);
}

.feel-head {
  display: flex;
  align-items: baseline;
  gap: 13px;
}

.feel-head .state-kicker {
  margin: 0;
}

.feel-head h3 {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  letter-spacing: -0.02em;
}

.feel-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 13px 34px;
  margin-top: 16px;
}

.feel-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.feel-note {
  grid-column: 1 / -1;
  display: flex;
  flex-direction: column;
  gap: 5px;
  max-width: 560px;
}

.feel-label {
  color: var(--sg-ink-2);
  font-size: 10.5px;
}

.feel-label-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}

.feel-label-row b {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 20px;
  font-weight: 500;
  line-height: 1;
}

.save-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  margin-top: 24px;
  padding-top: 16px;
  border-top: 1px solid var(--sg-rule-strong);
}

.save-bar p {
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.7;
}

/* ==================== 历史记录 ==================== */

.history-section {
  margin-top: 54px;
}

.history-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
  padding-bottom: 12px;
  border-bottom: 2px solid var(--sg-ink);
}

.history-head .state-kicker {
  margin-bottom: 5px;
}

.history-head h2 {
  margin: 0;
  font-size: clamp(25px, 3vw, 32px);
  font-weight: 600;
  letter-spacing: -0.04em;
  line-height: 1.1;
}

.history-count {
  color: var(--sg-ink-3);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.session-list {
  border-bottom: 1px solid var(--sg-rule);
}

.session-row {
  display: grid;
  grid-template-columns: 94px minmax(0, 1fr) auto;
  align-items: start;
  gap: 22px;
  padding: 18px 0 19px;
  border-bottom: 1px solid var(--sg-rule);
}

.session-date {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding-top: 1px;
}

.session-date__day {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 35px;
  font-weight: 500;
  letter-spacing: -0.02em;
  line-height: 0.9;
}

.session-date__month {
  color: var(--sg-ink-2);
  font-size: 10px;
}

.session-date__time {
  color: var(--sg-ink-3);
  font-size: 9.5px;
  font-variant-numeric: tabular-nums;
}

.session-body {
  min-width: 0;
}

.session-title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 11px;
}

.session-title-row h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  letter-spacing: -0.015em;
}

.session-title-row h3 span {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 12px;
  font-weight: 400;
}

.session-plan-link {
  color: var(--sg-ink-3);
  font-size: 10px;
  text-decoration: underline;
  text-decoration-color: var(--sg-rule-strong);
  text-underline-offset: 2px;
}

.session-plan-link:hover {
  color: var(--sg-signal);
}

.session-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 7px 15px;
  margin-top: 8px;
  color: var(--sg-ink-3);
  font-size: 10px;
}

.session-metrics b {
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 15px;
  font-weight: 500;
}

.session-note {
  max-width: 620px;
  margin: 7px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.7;
}

.session-actions {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 8px;
  min-width: 92px;
}

.adjustment-link {
  color: var(--sg-ink-2);
  font-size: 10.5px;
  text-align: right;
}

.history-pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding-top: 14px;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

/* ==================== 状态 ==================== */

.sheet-state,
.history-state {
  padding: 43px 0 44px;
  border-bottom: 1px solid var(--sg-rule);
}

.sheet-state h2,
.history-state h3 {
  margin: 0;
  font-size: clamp(23px, 2.8vw, 29px);
  font-weight: 600;
  letter-spacing: -0.035em;
}

.sheet-state > p:not(.state-kicker),
.history-state > p:not(.state-kicker) {
  max-width: 510px;
  margin: 11px 0 0;
  color: var(--sg-ink-2);
  font-size: 12.5px;
  line-height: 1.8;
}

.state-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 19px;
}

.history-state {
  padding-top: 38px;
  padding-bottom: 38px;
}

.history-state h3 {
  font-size: 22px;
}

.history-state .btn {
  margin-top: 18px;
}

/* ==================== 加载 ==================== */

.sheet-skeleton {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 30px 0 34px;
  border-bottom: 1px solid var(--sg-rule);
}

.skeleton-line {
  display: block;
  height: 10px;
  background: var(--sg-rule);
  opacity: 0.55;
  animation: skeleton-pulse 1.4s ease-in-out infinite;
}

.skeleton-line--wide {
  width: 34%;
  height: 23px;
}

.skeleton-line--medium {
  width: 52%;
}

.skeleton-line--block {
  width: 100%;
  height: 58px;
}

.skeleton-line--date {
  width: 48px;
  height: 28px;
}

.history-skeleton {
  padding-top: 3px;
}

.history-skeleton__row {
  display: flex;
  align-items: flex-start;
  gap: 28px;
  padding: 20px 0;
  border-bottom: 1px solid var(--sg-rule);
}

@keyframes skeleton-pulse {
  0%, 100% { opacity: 0.35; }
  50% { opacity: 0.7; }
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
  background: transparent;
  color: var(--sg-ink);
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
  color: var(--sg-ink-2);
}

.btn--quiet:hover {
  color: var(--sg-ink);
}

.btn--small {
  min-height: 30px;
  padding: 0 10px;
  font-size: 10.5px;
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
  font-size: 10.5px;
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

/* ==================== 印章 / 表单 ==================== */

.session-stamp {
  flex: none;
  display: inline-block;
  padding: 3px 6px;
  border: 1px solid currentColor;
  color: var(--sg-ink-3);
  font-size: 9px;
  font-weight: 500;
  letter-spacing: 0.08em;
  line-height: 1.2;
  transform: rotate(-2deg);
  white-space: nowrap;
}

.session-stamp.status-completed {
  color: var(--sg-positive);
}

.session-stamp.status-in_progress {
  color: var(--sg-signal);
}

.session-stamp.status-abandoned {
  color: var(--sg-ink-3);
}

.session-page :deep(.el-form-item) {
  margin-bottom: 16px;
}

.session-page :deep(.el-form-item__label) {
  padding-bottom: 5px;
  color: var(--sg-ink-2);
  font-size: 10.5px;
  line-height: 1.4;
}

.session-page :deep(.el-input__wrapper),
.session-page :deep(.el-select__wrapper),
.session-page :deep(.el-input-number .el-input__wrapper),
.session-page :deep(.el-textarea__inner) {
  min-height: 34px;
  border-radius: 1px;
  background: var(--sg-surface);
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

.session-page :deep(.el-input__wrapper.is-focus),
.session-page :deep(.el-select__wrapper.is-focused),
.session-page :deep(.el-input-number .el-input__wrapper.is-focus),
.session-page :deep(.el-textarea__inner:focus) {
  box-shadow: 0 0 0 1px var(--sg-ink) inset;
}

.session-page :deep(.el-input__inner),
.session-page :deep(.el-textarea__inner) {
  color: var(--sg-ink);
  font-size: 12px;
}

.session-page :deep(.el-input-number .el-input__inner) {
  font-variant-numeric: tabular-nums;
}

.session-page :deep(.el-form-item__error) {
  color: var(--sg-signal);
  font-size: 10px;
}

.session-page :deep(.el-checkbox__label) {
  color: var(--sg-ink-2);
  font-size: 11px;
}

.session-page :deep(.el-checkbox__inner) {
  border-radius: 1px;
}

.session-page :deep(.el-checkbox__input.is-checked .el-checkbox__inner),
.session-page :deep(.el-checkbox__input.is-indeterminate .el-checkbox__inner) {
  border-color: var(--sg-ink);
  background-color: var(--sg-ink);
}

.session-page :deep(.el-checkbox__input.is-checked + .el-checkbox__label) {
  color: var(--sg-ink);
}

.session-page :deep(.el-slider__runway) {
  height: 3px;
  background: var(--sg-rule);
}

.session-page :deep(.el-slider__bar) {
  height: 3px;
  background: var(--sg-ink);
}

.session-page :deep(.el-slider__button) {
  width: 13px;
  height: 13px;
  border: 2px solid var(--sg-ink);
}

.session-page :deep(.el-input-number.is-disabled .el-input__wrapper) {
  background: #f7f8f4;
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

/* ==================== 弹层 ==================== */

:global(.session-dialog) {
  display: flex;
  flex-direction: column;
  max-height: calc(100vh - 24px);
  border: 1px solid var(--sg-rule-strong);
  border-radius: 2px;
  background: var(--sg-paper);
  color: var(--sg-ink);
}

:global(.session-dialog .el-dialog__header) {
  flex: none;
  margin: 0;
  padding: 24px 28px 0;
}

:global(.session-dialog .el-dialog__body) {
  flex: 1 1 auto;
  overflow-y: auto;
  padding: 0 28px 22px;
}

:global(.session-dialog .el-dialog__footer) {
  flex: none;
  padding: 0 28px 24px;
}

.dialog-head {
  padding-bottom: 16px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.dialog-head .state-kicker {
  margin-bottom: 6px;
}

.dialog-head h2 {
  margin: 0;
  font-size: clamp(24px, 3vw, 32px);
  font-weight: 600;
  letter-spacing: -0.04em;
  line-height: 1.15;
}

.dialog-head > p:not(.state-kicker) {
  margin: 8px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.6;
}

.dialog-control {
  width: 100%;
}

.sets-input {
  width: 140px;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.free-set-list {
  margin: 3px 0 17px;
  border-top: 1px solid var(--sg-rule);
}

.free-set-row {
  display: grid;
  grid-template-columns: 94px minmax(90px, 1fr) 16px minmax(90px, 1fr);
  gap: 8px;
  align-items: center;
  padding: 7px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.free-set-input {
  width: 100%;
}

.dialog-slider {
  display: flex;
  align-items: center;
  gap: 14px;
  width: 100%;
}

.dialog-slider :deep(.el-slider) {
  flex: 1;
}

.dialog-slider b {
  min-width: 22px;
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 21px;
  font-weight: 500;
  text-align: right;
}

.pain-row {
  display: flex;
  align-items: center;
  gap: 14px;
  width: 100%;
}

.pain-select {
  width: 120px;
  flex: none;
}

.pain-row :deep(.el-slider) {
  flex: 1;
}

.pain-value {
  min-width: 22px;
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 21px;
  font-weight: 500;
  text-align: right;
}

:global(.session-dialog :focus-visible),
.session-page :focus-visible {
  outline: 2px solid var(--sg-signal);
  outline-offset: 3px;
}

/* ==================== 响应式 ==================== */

@media (max-width: 1080px) {
  .session-main {
    width: min(100% - 56px, var(--sg-container));
  }

  .sheet-head {
    grid-template-columns: 78px minmax(0, 1fr) auto;
    gap: 17px;
  }

  .sheet-stats {
    grid-template-columns: 130px 110px 145px minmax(80px, 1fr);
    gap: 18px;
  }

  .session-row {
    grid-template-columns: 84px minmax(0, 1fr) auto;
    gap: 18px;
  }
}

@media (max-width: 900px) {
  .session-main {
    width: min(100% - 36px, var(--sg-container));
    padding-top: 28px;
    padding-bottom: 52px;
  }

  .session-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 18px;
  }

  .session-head__actions {
    width: 100%;
  }

  .session-head__actions .btn {
    flex: 1;
  }

  .sheet-head {
    grid-template-columns: 76px minmax(0, 1fr);
  }

  .sheet-stamp {
    display: none;
  }

  .sheet-stats {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 13px;
    align-items: start;
  }

  .stat-progress {
    grid-column: 1 / -1;
    margin-top: 3px;
  }

  .rest-timer__actions {
    margin-left: 0;
  }

  .session-row {
    grid-template-columns: 72px minmax(0, 1fr);
    gap: 14px;
  }

  .session-actions {
    grid-column: 2;
    flex-direction: row;
    align-items: center;
    justify-content: flex-start;
    padding-top: 3px;
  }

  :global(.session-dialog) {
    width: calc(100% - 28px) !important;
    max-width: 640px;
  }
}

@media (max-width: 600px) {
  .session-main {
    width: calc(100% - 32px);
    padding-top: 22px;
  }

  .session-kicker,
  .state-kicker {
    font-size: 9.5px;
  }

  .session-head h1 {
    font-size: 36px;
  }

  .session-lede {
    margin-top: 10px;
    font-size: 12.5px;
  }

  .session-head__actions .btn {
    min-height: 36px;
    padding: 0 10px;
    font-size: 11px;
  }

  .today-sheet {
    margin-top: 23px;
  }

  .sheet-head {
    grid-template-columns: 62px minmax(0, 1fr);
    gap: 12px;
    padding: 14px 0;
  }

  .sheet-date {
    padding-right: 10px;
  }

  .sheet-date__day {
    font-size: 35px;
  }

  .sheet-date__month {
    font-size: 9px;
  }

  .sheet-date__weekday {
    font-size: 9px;
  }

  .sheet-heading h2 {
    font-size: 22px;
  }

  .sheet-meta {
    gap: 4px 10px;
    font-size: 9.5px;
  }

  .sheet-stats {
    grid-template-columns: 1.15fr 0.85fr 1.2fr;
    gap: 12px 11px;
    padding: 14px 0;
  }

  .stat b {
    font-size: 26px;
  }

  .stat b small {
    font-size: 12px;
  }

  .stat span {
    font-size: 9px;
  }

  .stat-progress {
    grid-column: 1 / -1;
  }

  .rest-timer {
    gap: 8px 12px;
    padding: 10px 11px;
  }

  .rest-timer__copy {
    min-width: 100px;
  }

  .rest-timer__clock {
    font-size: 24px;
  }

  .rest-timer__actions {
    width: 100%;
  }

  .entry-block {
    padding: 17px 0 18px;
  }

  .entry-head {
    grid-template-columns: 22px minmax(0, 1fr);
    gap: 8px;
  }

  .entry-head > .btn {
    grid-column: 2;
    justify-self: start;
    margin-top: 3px;
  }

  .entry-heading h3 {
    font-size: 15px;
  }

  .set-table {
    max-width: none;
    margin-left: 30px;
  }

  .set-head {
    display: none;
  }

  .set-row {
    grid-template-columns: 1fr 1fr;
    gap: 7px 9px;
    padding: 10px 0;
  }

  .set-check {
    grid-column: 1 / -1;
  }

  .set-times {
    display: none;
  }

  .set-input {
    width: 100%;
  }

  .session-feel {
    margin-top: 22px;
  }

  .feel-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 4px;
  }

  .feel-head h3 {
    font-size: 17px;
  }

  .feel-grid {
    grid-template-columns: 1fr;
    gap: 13px;
    margin-top: 14px;
  }

  .feel-note {
    max-width: none;
  }

  .save-bar {
    align-items: flex-start;
    flex-direction: column;
    gap: 13px;
  }

  .save-bar .btn {
    width: 100%;
  }

  .history-section {
    margin-top: 40px;
  }

  .history-head h2 {
    font-size: 25px;
  }

  .session-row {
    grid-template-columns: 54px minmax(0, 1fr);
    gap: 11px;
    padding: 15px 0;
  }

  .session-date__day {
    font-size: 29px;
  }

  .session-date__month {
    font-size: 9px;
  }

  .session-date__time {
    font-size: 9px;
  }

  .session-title-row {
    gap: 6px 8px;
  }

  .session-title-row h3 {
    font-size: 13px;
  }

  .session-metrics {
    gap: 5px 11px;
    font-size: 9.5px;
  }

  .session-metrics b {
    font-size: 14px;
  }

  .session-actions {
    grid-column: 2;
    gap: 7px;
  }

  .sheet-state h2,
  .history-state h3 {
    font-size: 24px;
  }

  .sheet-state,
  .history-state {
    padding: 34px 0 36px;
  }

  .sheet-state > p:not(.state-kicker),
  .history-state > p:not(.state-kicker) {
    font-size: 11.5px;
  }

  .state-actions {
    flex-direction: column;
  }

  .state-actions .btn {
    width: 100%;
  }

  .history-pager {
    padding-top: 12px;
  }

  .free-set-row {
    grid-template-columns: 1fr 1fr;
  }

  .free-set-row .el-checkbox {
    grid-column: 1 / -1;
  }

  .free-set-row .set-times {
    display: none;
  }

  .free-set-input {
    width: 100%;
  }

  .pain-row {
    flex-wrap: nowrap;
    gap: 10px;
    min-width: 0;
  }

  .pain-select {
    width: 108px;
  }

  .pain-row :deep(.el-slider) {
    flex: 1 1 0;
    width: auto;
    min-width: 0;
  }

  .pain-value {
    flex: none;
    width: 16px;
    min-width: 16px;
  }

  .dialog-footer {
    flex-direction: row;
    gap: 8px;
  }

  .dialog-footer .btn {
    width: auto;
  }

  .dialog-footer .btn--quiet {
    flex: 0 0 32%;
  }

  .dialog-footer .btn--ink {
    flex: 1;
  }

  :global(.session-dialog) {
    width: calc(100% - 20px) !important;
    margin: 10px auto;
  }

  :global(.session-dialog .el-dialog__header) {
    padding: 20px 18px 0;
  }

  :global(.session-dialog .el-dialog__body) {
    padding: 0 18px 18px;
  }

  :global(.session-dialog .el-dialog__footer) {
    padding: 0 18px 18px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .skeleton-line {
    animation: none;
  }

  .btn,
  .text-link,
  .stat-progress span {
    transition: none;
  }
}
</style>
