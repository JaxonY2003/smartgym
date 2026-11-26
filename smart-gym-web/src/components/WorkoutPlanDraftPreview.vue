<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { getExercise } from '@/api/exercise'
import { GOAL_LABELS, WEEKDAY_LABELS } from '@/constants/dictionaries'
import type { AgentWorkoutPlanDraft, AgentWorkoutPlanDraftExercise } from '@/types/api/agent'
import type { FitnessGoal } from '@/types/api/member'

const props = defineProps<{ plan: AgentWorkoutPlanDraft }>()
const days = computed(() => Array.isArray(props.plan.days) ? props.plan.days : [])
const goal = computed(() => props.plan.goal ? GOAL_LABELS[props.plan.goal as FitnessGoal] ?? props.plan.goal : '未指定')
const exerciseNames = ref<Record<number, string>>({})
const loadingNames = ref(false)
const failedNames = ref<number[]>([])
let nameRequest: AbortController | undefined

async function loadExerciseNames() {
  nameRequest?.abort()
  const controller = new AbortController()
  nameRequest = controller
  const isCurrent = () => nameRequest === controller && !controller.signal.aborted
  const ids = [...new Set(days.value.flatMap((day) => (day.exercises ?? []).map((exercise) => exercise.exerciseId)))]
    .filter((id) => Number.isSafeInteger(id) && id > 0 && !exerciseNames.value[id])
  loadingNames.value = ids.length > 0
  failedNames.value = []

  // 同一草稿内重复动作只查一次；限制并行请求数，切换会话/卸载时取消。
  async function worker() {
    while (isCurrent()) {
      const id = ids.shift()
      if (id === undefined) return
      try {
        const exercise = await getExercise(id, controller.signal)
        if (!isCurrent()) return
        if (exercise.id === id && exercise.name?.trim()) exerciseNames.value[id] = exercise.name
        else failedNames.value.push(id)
      } catch {
        if (!isCurrent()) return
        failedNames.value.push(id)
      }
    }
  }
  await Promise.all(Array.from({ length: Math.min(4, ids.length) }, worker))
  if (isCurrent()) loadingNames.value = false
}

watch(() => props.plan, () => {
  exerciseNames.value = {}
  void loadExerciseNames()
}, { immediate: true })

onBeforeUnmount(() => nameRequest?.abort())

function exerciseName(id: number): string {
  if (exerciseNames.value[id]) return exerciseNames.value[id]
  return `动作 #${id}（${loadingNames.value && !failedNames.value.includes(id) ? '名称加载中' : '名称暂不可用'}）`
}

function reps(exercise: AgentWorkoutPlanDraftExercise): string {
  const min = exercise.targetRepsMin
  const max = exercise.targetRepsMax
  if (min != null && max != null) return min === max ? `${min} 次` : `${min}–${max} 次`
  if (min != null) return `至少 ${min} 次`
  if (max != null) return `最多 ${max} 次`
  return '未指定'
}
</script>

<template>
  <section class="workout-draft-detail" aria-label="训练计划草稿详情">
    <h4 class="draft-heading">计划详情</h4>
    <dl class="draft-overview">
      <div><dt>训练目标</dt><dd>{{ goal }}</dd></div>
      <div><dt>计划周期</dt><dd>{{ plan.durationWeeks != null ? `${plan.durationWeeks} 周` : '未指定' }}</dd></div>
      <div><dt>每周训练</dt><dd>{{ plan.trainingDaysPerWeek != null ? `${plan.trainingDaysPerWeek} 天` : '未指定' }}</dd></div>
      <div v-if="plan.startsOn || plan.endsOn" class="draft-date-range">
        <dt>计划日期</dt><dd>{{ plan.startsOn ?? '开始日期未指定' }} 至 {{ plan.endsOn ?? '结束日期未指定' }}</dd>
      </div>
    </dl>
    <p class="draft-caption">以下为每周训练安排，请查看具体动作和训练量后再决定是否保存。</p>
    <p v-if="!days.length" class="draft-caption">草稿未包含训练日明细，请重新生成后再确认。</p>
    <article v-for="(day, dayIndex) in days" :key="dayIndex" class="draft-day">
      <div class="draft-day-head">
        <h5>{{ WEEKDAY_LABELS[day.dayOfWeek] ?? `训练日 ${dayIndex + 1}` }} · {{ day.title || '训练安排' }}</h5>
        <span v-if="day.estimatedMinutes != null" class="draft-duration">预计 {{ day.estimatedMinutes }} 分钟</span>
      </div>
      <p v-if="day.notes" class="draft-note">训练日备注：{{ day.notes }}</p>
      <p v-if="!day.exercises?.length" class="draft-caption">此训练日没有动作明细。</p>
      <ol v-else class="draft-exercises">
        <li v-for="(exercise, exerciseIndex) in day.exercises" :key="exerciseIndex" class="draft-exercise">
          <div class="draft-exercise-head">
            <span class="draft-exercise-order">{{ exerciseIndex + 1 }}</span>
            <strong>{{ exerciseName(exercise.exerciseId) }}</strong>
          </div>
          <dl class="draft-exercise-metrics">
            <div><dt>组数</dt><dd>{{ exercise.sets != null ? `${exercise.sets} 组` : '未指定' }}</dd></div>
            <div><dt>每组次数</dt><dd>{{ reps(exercise) }}</dd></div>
            <div><dt>目标重量</dt><dd>{{ exercise.targetWeightKg != null ? `${exercise.targetWeightKg} kg` : '未指定' }}</dd></div>
            <div><dt>组间休息</dt><dd>{{ exercise.restSeconds != null ? `${exercise.restSeconds} 秒` : '未指定' }}</dd></div>
            <div><dt>动作节奏</dt><dd>{{ exercise.tempo || '未指定' }}</dd></div>
          </dl>
          <p v-if="exercise.notes" class="draft-note">动作备注：{{ exercise.notes }}</p>
        </li>
      </ol>
    </article>
    <p v-if="loadingNames" class="draft-caption" role="status">正在加载动作名称…</p>
    <div v-if="failedNames.length" class="draft-name-warning" role="status">
      <span>部分动作名称暂时无法获取，已保留动作编号和训练参数。</span>
      <button type="button" :disabled="loadingNames" @click="loadExerciseNames">重新加载动作名称</button>
    </div>
  </section>
</template>

<style scoped>
.workout-draft-detail { min-width: 0; border-top: 1px solid var(--el-border-color-lighter); padding-top: 10px; font-size: 13px; }
.draft-heading { margin: 0 0 8px; font-size: 14px; }
.draft-overview, .draft-exercise-metrics { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px 12px; margin: 0; }
.draft-overview > div, .draft-exercise-metrics > div { min-width: 0; }
.draft-overview dt, .draft-exercise-metrics dt { color: var(--el-text-color-secondary); font-size: 12px; }
.draft-overview dd, .draft-exercise-metrics dd { margin: 2px 0 0; color: var(--el-text-color-primary); overflow-wrap: anywhere; }
.draft-date-range { grid-column: 1 / -1; }
.draft-caption { margin: 10px 0; color: var(--el-text-color-secondary); font-size: 12px; }
.draft-day { margin-top: 12px; border: 1px solid var(--el-border-color-lighter); border-radius: 8px; padding: 10px; background: var(--el-bg-color); }
.draft-day-head { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 4px 10px; }
.draft-day-head h5 { margin: 0; font-size: 13px; min-width: 0; overflow-wrap: anywhere; }
.draft-duration { color: var(--el-text-color-secondary); font-size: 12px; }
.draft-exercises { list-style: none; padding: 0; margin: 8px 0 0; }
.draft-exercise + .draft-exercise { margin-top: 10px; padding-top: 10px; border-top: 1px dashed var(--el-border-color-lighter); }
.draft-exercise-head { display: flex; align-items: baseline; gap: 7px; margin-bottom: 7px; }
.draft-exercise-head strong { min-width: 0; overflow-wrap: anywhere; }
.draft-exercise-order { color: var(--el-text-color-secondary); font-size: 12px; flex: none; }
.draft-note { margin: 7px 0 0; color: var(--el-text-color-regular); font-size: 12px; white-space: pre-wrap; overflow-wrap: anywhere; }
.draft-name-warning { display: flex; flex-wrap: wrap; gap: 4px 8px; margin-top: 10px; color: var(--el-text-color-secondary); font-size: 12px; }
.draft-name-warning button { border: 0; background: none; padding: 0; color: var(--el-color-primary); font: inherit; cursor: pointer; }
.draft-name-warning button:disabled { cursor: default; opacity: 0.6; }
@media (max-width: 600px) {
  .draft-overview, .draft-exercise-metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; }
  .draft-day { padding: 8px; }
}
</style>
