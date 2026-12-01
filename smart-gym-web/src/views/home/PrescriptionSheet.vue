<script setup lang="ts">
import { computed } from 'vue'
import type { TodayWorkout } from '@/types/api/dashboard'
import type { WorkoutPlanDayView } from '@/api/workout'

const props = defineProps<{
  plan: WorkoutPlanDayView | null
  status: TodayWorkout['status'] | null
  hasWorkout?: boolean
}>()

const emit = defineEmits<{
  (event: 'start'): void
  (event: 'ask'): void
  (event: 'reload'): void
}>()

const STATUS_TEXT: Record<TodayWorkout['status'], string> = {
  NOT_STARTED: '待开始',
  IN_PROGRESS: '进行中',
  COMPLETED: '已完成',
  REST_DAY: '休息日',
}

const stampText = computed(() => {
  if (props.status) return STATUS_TEXT[props.status]
  if (props.plan || props.hasWorkout) return '待开始'
  return '休息日'
})
const stampTone = computed(() => {
  if (props.status === 'COMPLETED') return 'done'
  if (props.status === 'IN_PROGRESS') return 'running'
  if (props.status === 'REST_DAY' || (!props.plan && !props.hasWorkout)) return 'rest'
  return 'pending'
})
const totalSets = computed(() =>
  props.plan?.exercises.reduce((sum, exercise) => sum + (exercise.sets || 0), 0) ?? 0,
)
const firstNote = computed(
  () => props.plan?.exercises.find((exercise) => exercise.notes?.trim())?.notes ?? '',
)
const actionText = computed(() => {
  if (!props.plan && !props.hasWorkout) return '问教练怎么安排'
  if (props.status === 'COMPLETED') return '查看这次训练'
  if (props.status === 'IN_PROGRESS') return '继续这次训练'
  if (!props.plan) return '前往训练记录'
  return '开始这次训练'
})
const emptyText = computed(() => {
  if (props.plan) return '今天的训练日没有动作安排。'
  if (props.hasWorkout) return '动作明细暂时没有加载出来，可以先查看训练记录。'
  return '今天没有安排训练。可以让教练根据你的状态安排一次恢复或轻量训练。'
})
const setsOf = (sets: number) => Math.min(Math.max(sets, 0), 8)
</script>

<template>
  <section class="sheet" aria-labelledby="hp-sheet-title">
    <header class="sheet__head">
      <h2 id="hp-sheet-title" class="sheet__label">训练处方</h2>
      <span v-if="plan" class="sheet__code">编号 {{ plan.planId }}</span>
    </header>

    <div class="stamp" :class="`stamp--${stampTone}`" role="status">{{ stampText }}</div>

    <div v-if="plan" class="sheet__summary" role="group" aria-label="本次训练摘要">
      <div class="summary__item">
        <span class="summary__label">动作</span>
        <b class="summary__value sg-display">{{ plan?.exercises.length ?? '—' }}</b>
      </div>
      <div class="summary__item">
        <span class="summary__label">总组数</span>
        <b class="summary__value sg-display">{{ plan ? totalSets : '—' }}</b>
      </div>
      <div class="summary__item">
        <span class="summary__label">预计用时</span>
        <b class="summary__value sg-display">
          {{ plan?.estimatedMinutes ?? '—' }}<small v-if="plan?.estimatedMinutes"> 分钟</small>
        </b>
      </div>
    </div>

    <template v-if="plan && plan.exercises.length">
      <table class="sheet__table">
        <thead>
          <tr>
            <th scope="col" class="col-index">序号</th>
            <th scope="col">动作</th>
            <th scope="col" class="col-sets">组数</th>
            <th scope="col" class="col-reps">次数</th>
            <th scope="col" class="col-rest">休息</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(exercise, index) in plan.exercises" :key="`${exercise.exerciseId}-${index}`">
            <td class="col-index sg-display" data-label="序号">
              {{ String(index + 1).padStart(2, '0') }}
            </td>
            <td class="cell-name" data-label="动作">{{ exercise.exerciseName }}</td>
            <td class="cell-sets" data-label="组数">
              <span class="set-boxes" :aria-label="`${exercise.sets} 组`">
                <span
                  v-for="set in setsOf(exercise.sets)"
                  :key="set"
                  class="set-box"
                  aria-hidden="true"
                ></span>
                <span v-if="exercise.sets > 8" class="set-more" aria-hidden="true">
                  +{{ exercise.sets - 8 }}
                </span>
              </span>
              <span class="cell-sets__num">{{ exercise.sets }}</span>
            </td>
            <td class="cell-reps sg-display" data-label="次数">{{ exercise.targetReps || '—' }}</td>
            <td class="cell-rest sg-display" data-label="休息">
              {{ exercise.restSeconds ? `${exercise.restSeconds} 秒` : '—' }}
            </td>
          </tr>
        </tbody>
      </table>

      <p v-if="firstNote" class="sheet__note">备注：{{ firstNote }}</p>
    </template>

    <div v-else class="sheet__empty">
      <p>{{ emptyText }}</p>
      <button v-if="hasWorkout" type="button" class="sheet__retry" @click="emit('reload')">
        重新加载动作
      </button>
    </div>

    <div class="sheet__actions">
      <button
        type="button"
        class="btn-primary"
        @click="plan || hasWorkout ? emit('start') : emit('ask')"
      >
        {{ actionText }}
      </button>
      <router-link v-if="plan" to="/workout-plan" class="link-quiet">查看完整计划</router-link>
    </div>
  </section>
</template>

<style scoped>
.sheet {
  position: relative;
  background: var(--sg-surface);
  border: 1px solid var(--sg-rule);
  border-top: 3px solid var(--sg-ink);
  padding: 22px 28px 26px;
}

.sheet__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--sg-rule);
}

.sheet__label {
  margin: 0;
  font-size: 13px;
  font-weight: 500;
  letter-spacing: 0.22em;
  color: var(--sg-ink-2);
}

.sheet__code {
  margin-right: 108px;
  font-family: var(--sg-font-display);
  font-size: 13px;
  letter-spacing: 0.08em;
  color: var(--sg-ink-3);
}

.stamp {
  position: absolute;
  top: 14px;
  right: 18px;
  transform: rotate(-7deg);
  padding: 3px 10px 4px;
  border: 2px solid currentColor;
  outline: 1px solid currentColor;
  outline-offset: 2px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.18em;
  opacity: 0.92;
  animation: stamp-press 280ms cubic-bezier(0.2, 0.8, 0.2, 1) 260ms both;
}

.stamp--pending {
  color: var(--sg-signal);
}

.stamp--running {
  color: var(--sg-yellow);
}

.stamp--done {
  color: var(--sg-positive);
}

.stamp--rest {
  color: var(--sg-ink-3);
}

@keyframes stamp-press {
  from {
    opacity: 0;
    transform: rotate(-13deg) scale(1.3);
  }
  to {
    opacity: 0.92;
    transform: rotate(-7deg) scale(1);
  }
}

.sheet__summary {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
  padding: 18px 0 16px;
  border-bottom: 1px solid var(--sg-rule);
}

.summary__item {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding-left: 14px;
  border-left: 2px solid var(--sg-rule);
}

.summary__label {
  font-size: 12px;
  color: var(--sg-ink-3);
}

.summary__value {
  font-size: 30px;
  font-weight: 600;
  line-height: 1;
}

.summary__value small {
  font-family: var(--sg-font-body);
  font-size: 12px;
  font-weight: 400;
  color: var(--sg-ink-2);
  margin-left: 2px;
}

.sheet__table {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
}

.sheet__table th {
  padding: 14px 8px 9px 0;
  text-align: left;
  font-size: 12px;
  font-weight: 400;
  color: var(--sg-ink-3);
  border-bottom: 1px solid var(--sg-rule-strong);
}

.sheet__table td {
  padding: 13px 8px 13px 0;
  font-size: 14px;
  color: var(--sg-ink);
  border-bottom: 1px solid var(--sg-rule);
  vertical-align: middle;
}

.sheet__table tbody tr:last-child td {
  border-bottom: 0;
}

.col-index {
  width: 46px;
  color: var(--sg-ink-3);
  font-size: 12px;
}

.col-sets {
  width: 150px;
}

.col-reps {
  width: 92px;
}

.col-rest {
  width: 86px;
}

.cell-name {
  font-weight: 500;
}

.cell-sets {
  display: flex;
  align-items: center;
  gap: 10px;
}

.cell-sets__num {
  font-family: var(--sg-font-display);
  font-size: 13px;
  color: var(--sg-ink-3);
}

.set-boxes {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}

.set-box {
  width: 11px;
  height: 11px;
  border: 1.5px solid var(--sg-ink-2);
}

.set-more {
  font-family: var(--sg-font-display);
  font-size: 12px;
  color: var(--sg-ink-3);
}

.cell-reps,
.cell-rest {
  font-size: 15px;
  letter-spacing: 0.02em;
}

.sheet__note {
  margin: 12px 0 0;
  padding-top: 12px;
  border-top: 1px solid var(--sg-rule);
  font-size: 12px;
  line-height: 1.7;
  color: var(--sg-ink-2);
}

.sheet__empty {
  padding: 26px 0 8px;
}

.sheet__empty p {
  margin: 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--sg-ink-2);
}

.sheet__retry {
  margin-top: 8px;
  padding: 0;
  border: 0;
  background: transparent;
  font-family: inherit;
  font-size: 12px;
  color: var(--sg-ink-3);
  text-decoration: underline;
  text-underline-offset: 4px;
  cursor: pointer;
}

.sheet__retry:hover {
  color: var(--sg-signal);
}

.sheet__actions {
  display: flex;
  align-items: center;
  gap: 22px;
  padding-top: 22px;
}

.btn-primary {
  min-height: 48px;
  padding: 0 24px;
  border: 0;
  border-radius: 2px;
  background: var(--sg-ink);
  color: var(--sg-surface);
  font-family: inherit;
  font-size: 15px;
  font-weight: 500;
  cursor: pointer;
  transition: background 140ms ease;
}

.btn-primary:hover {
  background: var(--sg-signal);
}

.link-quiet {
  display: inline-flex;
  align-items: center;
  min-height: 44px;
  font-size: 13px;
  color: var(--sg-ink-2);
  text-decoration: underline;
  text-underline-offset: 4px;
  text-decoration-color: var(--sg-rule-strong);
}

.link-quiet:hover {
  color: var(--sg-ink);
  text-decoration-color: var(--sg-ink);
}

@media (max-width: 900px) {
  .sheet {
    padding: 18px 20px 22px;
  }

  .sheet__code {
    display: none;
  }
}

@media (max-width: 720px) {
  .sheet__summary {
    gap: 12px;
  }

  .summary__value {
    font-size: 24px;
  }

  .sheet__table thead {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip: rect(0 0 0 0);
  }

  .sheet__table,
  .sheet__table tbody,
  .sheet__table tr,
  .sheet__table td {
    display: block;
    width: auto;
  }

  .sheet__table tr {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 6px 12px;
    padding: 14px 0;
    border-bottom: 1px solid var(--sg-rule);
  }

  .sheet__table tbody tr:last-child {
    border-bottom: 0;
  }

  .sheet__table td {
    padding: 0;
    border: 0;
  }

  .sheet__table .col-index {
    display: none;
  }

  .sheet__table .cell-name {
    grid-column: 1 / -1;
    font-size: 16px;
  }

  .sheet__table .cell-reps,
  .sheet__table .cell-rest {
    display: block;
    font-size: 14px;
  }

  .sheet__table .cell-sets::before,
  .sheet__table .cell-reps::before,
  .sheet__table .cell-rest::before {
    content: attr(data-label);
    display: block;
    margin-bottom: 3px;
    font-family: var(--sg-font-body);
    font-size: 11px;
    color: var(--sg-ink-3);
  }

  .sheet__table .cell-sets {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 6px;
  }

  .sheet__table .cell-sets::before {
    flex-basis: 100%;
  }

  .cell-sets__num {
    font-size: 12px;
  }

  .sheet__actions {
    flex-direction: column;
    align-items: stretch;
    gap: 14px;
  }

  .btn-primary {
    width: 100%;
  }

  .link-quiet {
    text-align: center;
  }

  .stamp {
    font-size: 12px;
    letter-spacing: 0.12em;
  }
}

@media (prefers-reduced-motion: reduce) {
  .stamp {
    animation: none;
  }
}
</style>
