<script setup lang="ts">
/**
 * 会员首页（/）
 *
 * 设计概念：教练每天早上递来的一张训练处方。
 * 视觉语言来自训练日志与处方笺：纸面、细规则线、动作/组数/次数/休息表格、
 * 举重片色只用于数据编码，状态用一枚倾斜的印章表达。
 */
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import * as dashboardApi from '@/api/dashboard'
import * as memberApi from '@/api/member'
import * as workoutApi from '@/api/workout'
import { GOAL_LABELS } from '@/constants/dictionaries'
import HomeNav from '@/components/HomeNav.vue'
import PrescriptionSheet from './PrescriptionSheet.vue'
import FuelLedger from './FuelLedger.vue'
import WeekStrip from './WeekStrip.vue'
import type { WeekDayView } from './types'
import TrendPanel from './TrendPanel.vue'
import CoachNotes from './CoachNotes.vue'
import type { DashboardOverview, TrendData, TrendMetric, TodayWorkout } from '@/types/api/dashboard'
import type { MemberProfile } from '@/types/api/member'
import type { WorkoutSession } from '@/types/api/workout'

const router = useRouter()
const auth = useAuthStore()

const loading = ref(true)
const fatal = ref(false)
const overview = ref<DashboardOverview | null>(null)
const profile = ref<MemberProfile | null>(null)
const todayPlan = ref<Awaited<ReturnType<typeof workoutApi.getTodayPlan>>>(null)
const sessions = ref<WorkoutSession[]>([])
const weekUnavailable = ref(false)

const metric = ref<TrendMetric>('WEIGHT')
const trend = ref<TrendData | null>(null)
const trendLoading = ref(false)
const trendError = ref(false)
const trendFrom = ref('')
const trendTo = ref('')

const todayDate = ref(new Date())
const weekStartDate = ref(mondayOf(new Date()))
let loadVersion = 0
let trendVersion = 0

const WEEKDAY_CN = ['日', '一', '二', '三', '四', '五', '六']
const WEEKDAY_SHORT = ['一', '二', '三', '四', '五', '六', '日']

function pad(n: number) {
  return String(n).padStart(2, '0')
}

function localDate(date: Date) {
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

function mondayOf(date: Date) {
  const result = new Date(date)
  result.setHours(0, 0, 0, 0)
  const day = result.getDay()
  result.setDate(result.getDate() - (day === 0 ? 6 : day - 1))
  return result
}

function addDays(date: Date, days: number) {
  const result = new Date(date)
  result.setDate(result.getDate() + days)
  return result
}

function last30Days(date: Date) {
  return { from: localDate(addDays(date, -29)), to: localDate(date) }
}

function formatCnDate(date: Date) {
  return `${date.getMonth() + 1} 月 ${date.getDate()} 日，周${WEEKDAY_CN[date.getDay()]}`
}

function formatShortDate(iso: string) {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return iso
  return `${date.getMonth() + 1} 月 ${date.getDate()} 日`
}

const hasTraining = computed(() => {
  if (todayPlan.value) return true
  const workout = overview.value?.todayWorkout
  return !!workout && workout.status !== 'REST_DAY'
})

const effectiveStatus = computed<TodayWorkout['status'] | null>(() => {
  const status = overview.value?.todayWorkout?.status
  if (status) return status
  return todayPlan.value ? 'NOT_STARTED' : null
})

const planTitle = computed(
  () => todayPlan.value?.title ?? overview.value?.todayWorkout?.title ?? '今日训练',
)

const minutes = computed(
  () => todayPlan.value?.estimatedMinutes ?? overview.value?.todayWorkout?.estimatedMinutes ?? null,
)

const dateLabel = computed(() => formatCnDate(todayDate.value))

const goalItems = computed(() => {
  const items: { label: string; value: string }[] = []
  const data = profile.value
  if (!data) return items
  const goals = data.goals.map((goal) => GOAL_LABELS[goal]).filter(Boolean)
  if (goals.length) items.push({ label: '目标', value: goals.join('、') })
  if (data.weeklyTrainingDays) items.push({ label: '频率', value: `每周 ${data.weeklyTrainingDays} 练` })
  if (data.maxSessionMinutes) items.push({ label: '单次', value: `不超过 ${data.maxSessionMinutes} 分钟` })
  return items
})

const weekDays = computed<WeekDayView[]>(() => {
  const byDate = new Map<string, number>()
  for (const session of sessions.value) {
    const key = localDate(new Date(session.startedAt))
    byDate.set(key, (byDate.get(key) ?? 0) + 1)
  }
  return Array.from({ length: 7 }, (_, index) => {
    const date = addDays(weekStartDate.value, index)
    const key = localDate(date)
    const count = byDate.get(key) ?? 0
    return {
      date: key,
      weekday: WEEKDAY_SHORT[index],
      dayOfMonth: String(date.getDate()),
      isToday: key === localDate(todayDate.value),
      done: count > 0,
      sessions: count,
    }
  })
})

const weekCompleted = computed(() => weekDays.value.filter((day) => day.done).length)
const weekTarget = computed(() => profile.value?.weeklyTrainingDays ?? null)

const lastSessionLabel = computed(() => {
  if (!sessions.value.length) return null
  const latest = [...sessions.value].sort(
    (a, b) => new Date(b.startedAt).getTime() - new Date(a.startedAt).getTime(),
  )[0]
  const volume = latest.totalVolumeKg
  const suffix = volume ? `，容量 ${Math.round(volume)} kg` : ''
  return `${formatShortDate(latest.startedAt)}${suffix}`
})

const fallbackQuestions = [
  '今天训练前应该吃什么？',
  '帮我看下今天的蛋白质够不够',
  '膝盖不舒服时，哪些动作可以替换？',
]
const questions = computed(() => {
  const list = overview.value?.quickQuestions ?? []
  return list.length ? list : fallbackQuestions
})

async function loadTrend(next: TrendMetric) {
  const version = ++trendVersion
  trendLoading.value = true
  trendError.value = false
  try {
    const data = await dashboardApi.getTrend(next, trendFrom.value, trendTo.value)
    if (version === trendVersion) trend.value = data
  } catch {
    if (version === trendVersion) {
      trend.value = null
      trendError.value = true
    }
  } finally {
    if (version === trendVersion) trendLoading.value = false
  }
}

async function loadAll() {
  const version = ++loadVersion
  trendVersion++
  loading.value = true
  fatal.value = false
  const activeMetric = metric.value

  const now = new Date()
  todayDate.value = now
  weekStartDate.value = mondayOf(now)
  const today = localDate(now)
  const weekFrom = localDate(weekStartDate.value)
  const weekTo = localDate(addDays(weekStartDate.value, 6))
  const range = last30Days(now)
  trendFrom.value = range.from
  trendTo.value = range.to

  const [overviewResult, profileResult, planResult, sessionsResult, trendResult] =
    await Promise.allSettled([
      dashboardApi.getOverview(today),
      memberApi.getProfile(),
      workoutApi.getTodayPlan(today),
      workoutApi.getWorkoutSessions({
        from: weekFrom,
        to: weekTo,
        status: 'COMPLETED',
        page: 1,
        pageSize: 50,
      }),
      dashboardApi.getTrend(activeMetric, range.from, range.to),
    ])

  if (version !== loadVersion) return

  if (overviewResult.status === 'fulfilled') {
    overview.value = overviewResult.value
  } else {
    overview.value = null
    fatal.value = true
  }

  profile.value = profileResult.status === 'fulfilled' ? profileResult.value : null
  todayPlan.value = planResult.status === 'fulfilled' ? planResult.value : null

  if (sessionsResult.status === 'fulfilled') {
    sessions.value = sessionsResult.value.items
    weekUnavailable.value = false
  } else {
    sessions.value = []
    weekUnavailable.value = true
  }

  if (metric.value === activeMetric) {
    if (trendResult.status === 'fulfilled') {
      trend.value = trendResult.value
      trendError.value = false
    } else {
      trend.value = null
      trendError.value = true
    }
  }

  loading.value = false
}

function changeMetric(next: TrendMetric) {
  if (next === metric.value) return
  metric.value = next
  void loadTrend(next)
}

function retryTrend() {
  void loadTrend(metric.value)
}

function startWorkout() {
  router.push('/workout-session')
}

function askCoach(question: string) {
  router.push({ path: '/agent', query: { q: question } })
}

function logMeal() {
  router.push('/nutrition')
}

function recordWeight() {
  router.push('/profile')
}

onMounted(() => {
  if (!auth.user && auth.isLoggedIn) {
    auth.fetchCurrentUser().catch(() => {
      /* 401 由请求层统一处理 */
    })
  }
  void loadAll()
})
</script>

<template>
  <div class="sg-home">
    <HomeNav />

    <main class="hp-page">
      <div v-if="loading" class="hp-skeleton" aria-busy="true" aria-live="polite">
        <span class="sg-sr-only">正在加载今天的概览</span>
        <div class="sk sk-date"></div>
        <div class="sk sk-title"></div>
        <div class="sk sk-title sk-title--short"></div>
        <div class="hp-skeleton__grid">
          <div class="sk sk-sheet"></div>
          <div class="sk sk-side"></div>
        </div>
      </div>

      <div v-else-if="fatal" class="hp-fatal">
        <h1>今天的概览没能加载。</h1>
        <p>网络或服务暂时不可用，稍后再试一次。</p>
        <button type="button" class="hp-btn" @click="loadAll">重新加载</button>
      </div>

      <div v-else-if="overview" class="hp-content">
        <section class="hp-intro">
          <p class="hp-date">{{ dateLabel }}</p>
          <h1 class="hp-headline">
            <template v-if="hasTraining">
              <template v-if="minutes">
                今天有 <span class="hp-headline__num sg-display">{{ minutes }}</span> 分钟的<br />
                {{ planTitle }}。
              </template>
              <template v-else>
                今天的计划是<br />
                {{ planTitle }}。
              </template>
            </template>
            <template v-else>今天不训练，<br />好好恢复。</template>
          </h1>
          <dl v-if="goalItems.length" class="hp-goals">
            <div v-for="item in goalItems" :key="item.label" class="hp-goals__item">
              <dt>{{ item.label }}</dt>
              <dd>{{ item.value }}</dd>
            </div>
          </dl>
        </section>

        <div class="hp-body">
          <div class="hp-main">
            <PrescriptionSheet
              class="home-sheet"
              :plan="todayPlan"
              :status="effectiveStatus"
              :has-workout="hasTraining"
              @start="startWorkout"
              @ask="askCoach('今天没有安排训练，帮我看看怎么安排恢复或轻量训练')"
              @reload="loadAll"
            />
            <WeekStrip
              class="home-week"
              :days="weekDays"
              :completed="weekCompleted"
              :target="weekTarget"
              :last-session="lastSessionLabel"
              :unavailable="weekUnavailable"
            />
            <TrendPanel
              class="home-trend"
              :metric="metric"
              :data="trend"
              :loading="trendLoading"
              :error="trendError"
              @change="changeMetric"
              @retry="retryTrend"
            />
          </div>
          <aside class="hp-rail">
            <FuelLedger
              class="home-ledger"
              :nutrition="overview.nutrition"
              :latest-weight-kg="overview.latestWeightKg"
              :weight-change-kg7d="overview.weightChangeKg7d"
              @log-meal="logMeal"
              @record-weight="recordWeight"
            />
            <CoachNotes class="home-notes" :questions="questions" @ask="askCoach" />
          </aside>
        </div>

        <footer class="hp-footer">
          本系统提供一般性的健身与健康饮食信息，不能替代医生、注册营养师或其他专业人员的诊断、治疗与建议。
        </footer>
      </div>
    </main>
  </div>
</template>

<style scoped>
.hp-page {
  max-width: var(--sg-container);
  margin: 0 auto;
  padding: 34px var(--sg-gutter) 44px;
}

.hp-content {
  animation: hp-rise 440ms cubic-bezier(0.2, 0.7, 0.2, 1) both;
}

@keyframes hp-rise {
  from {
    opacity: 0;
    transform: translateY(8px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

.hp-intro {
  max-width: 880px;
}

.hp-date {
  margin: 0 0 12px;
  font-size: 12.5px;
  letter-spacing: 0.03em;
  color: var(--sg-ink-3);
}

.hp-headline {
  margin: 0;
  font-size: clamp(34px, 4.2vw, 54px);
  line-height: 1.28;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--sg-ink);
}

.hp-headline__num {
  display: inline-block;
  font-size: 1.12em;
  font-weight: 700;
  line-height: 0.9;
  letter-spacing: 0.005em;
  transform: translateY(0.02em);
}

.hp-goals {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 32px;
  margin: 20px 0 0;
}

.hp-goals__item {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.hp-goals dt {
  font-size: 11px;
  color: var(--sg-ink-3);
}

.hp-goals dd {
  margin: 0;
  font-size: 13px;
  color: var(--sg-ink-2);
}

.hp-body {
  display: grid;
  grid-template-columns: minmax(0, 1.62fr) minmax(300px, 0.92fr);
  gap: 48px;
  align-items: start;
  margin-top: 32px;
}

.hp-main,
.hp-rail {
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.home-week {
  margin-top: 32px;
}

.home-trend {
  margin-top: 30px;
}

.home-notes {
  margin-top: 40px;
}

.hp-footer {
  margin-top: 54px;
  padding-top: 16px;
  border-top: 1px solid var(--sg-rule);
  max-width: 760px;
  font-size: 11px;
  line-height: 1.8;
  color: var(--sg-ink-3);
}

/* 加载骨架 */
.hp-skeleton {
  padding-top: 4px;
}

.sk {
  background: #e6e9e0;
  border-radius: 1px;
  animation: sk-pulse 1.3s ease-in-out infinite alternate;
}

@keyframes sk-pulse {
  from {
    opacity: 0.55;
  }
  to {
    opacity: 0.95;
  }
}

.sk-date {
  width: 116px;
  height: 10px;
  margin-bottom: 22px;
}

.sk-title {
  width: min(640px, 78%);
  height: 46px;
  margin-bottom: 12px;
}

.sk-title--short {
  width: min(400px, 52%);
}

.hp-skeleton__grid {
  display: grid;
  grid-template-columns: minmax(0, 1.62fr) minmax(300px, 0.92fr);
  gap: 48px;
  margin-top: 40px;
}

.sk-sheet {
  height: 540px;
}

.sk-side {
  height: 680px;
}

/* 错误态 */
.hp-fatal {
  padding: 76px 0 60px;
  max-width: 560px;
}

.hp-fatal h1 {
  margin: 0 0 10px;
  font-size: 36px;
  line-height: 1.3;
  font-weight: 600;
  letter-spacing: -0.01em;
}

.hp-fatal p {
  margin: 0 0 26px;
  font-size: 14px;
  line-height: 1.8;
  color: var(--sg-ink-2);
}

.hp-btn {
  min-height: 46px;
  padding: 0 22px;
  border: 0;
  border-radius: 2px;
  background: var(--sg-ink);
  color: var(--sg-surface);
  font-family: inherit;
  font-size: 14px;
  cursor: pointer;
}

.hp-btn:hover {
  background: var(--sg-signal);
}

@media (max-width: 1080px) {
  .hp-body,
  .hp-skeleton__grid {
    gap: 32px;
  }

  .hp-body {
    grid-template-columns: minmax(0, 1.55fr) minmax(280px, 0.95fr);
  }
}

@media (max-width: 900px) {
  .hp-page {
    padding-top: 26px;
  }

  .hp-body {
    display: flex;
    flex-direction: column;
    align-items: stretch;
    gap: 30px;
  }

  .hp-main,
  .hp-rail {
    display: contents;
  }

  .home-sheet {
    order: 1;
  }

  .home-ledger {
    order: 2;
  }

  .home-week {
    order: 3;
    margin-top: 0;
  }

  .home-trend {
    order: 4;
    margin-top: 0;
  }

  .home-notes {
    order: 5;
    margin-top: 0;
  }

  .hp-skeleton__grid {
    grid-template-columns: minmax(0, 1fr);
    gap: 30px;
  }

  .hp-headline {
    font-size: clamp(32px, 7vw, 44px);
  }

  .hp-goals {
    gap: 8px 22px;
  }

  .sk-sheet {
    height: 360px;
  }

  .sk-side {
    height: 300px;
  }

  .hp-footer {
    margin-top: 38px;
  }
}

@media (max-width: 560px) {
  .hp-page {
    padding-bottom: 34px;
  }

  .hp-headline {
    font-size: 31px;
    line-height: 1.32;
  }

  .hp-date {
    margin-bottom: 9px;
  }

  .hp-goals {
    margin-top: 16px;
  }

  .hp-fatal h1 {
    font-size: 28px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .hp-content,
  .sk {
    animation: none;
  }
}
</style>
