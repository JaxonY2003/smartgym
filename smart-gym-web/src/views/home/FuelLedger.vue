<script setup lang="ts">
import { computed } from 'vue'
import type { DashboardOverview } from '@/types/api/dashboard'

const props = defineProps<{
  nutrition: DashboardOverview['nutrition']
  latestWeightKg: number | null
  weightChangeKg7d: number | null
}>()

const emit = defineEmits<{
  (event: 'log-meal'): void
  (event: 'record-weight'): void
}>()

const TICKS = 26

const calorieRate = computed(() => {
  const target = props.nutrition.caloriesTarget
  if (!target) return 0
  return Math.min(props.nutrition.caloriesConsumed / target, 1)
})
const proteinRate = computed(() => {
  const target = props.nutrition.proteinTargetG
  if (!target) return 0
  return Math.min(props.nutrition.proteinConsumedG / target, 1)
})
const caloriePercent = computed(() => {
  const target = props.nutrition.caloriesTarget
  if (!target) return 0
  return Math.round((props.nutrition.caloriesConsumed / target) * 100)
})
const proteinPercent = computed(() => {
  const target = props.nutrition.proteinTargetG
  if (!target) return 0
  return Math.round((props.nutrition.proteinConsumedG / target) * 100)
})

const calorieFilled = computed(() => Math.round(calorieRate.value * TICKS))
const proteinFilled = computed(() => Math.round(proteinRate.value * TICKS))

const calorieRemaining = computed(() =>
  Math.max(0, Math.round(props.nutrition.caloriesTarget - props.nutrition.caloriesConsumed)),
)
const calorieOver = computed(() =>
  Math.max(0, Math.round(props.nutrition.caloriesConsumed - props.nutrition.caloriesTarget)),
)
const proteinRemaining = computed(() =>
  Math.max(0, Math.round(props.nutrition.proteinTargetG - props.nutrition.proteinConsumedG)),
)
const proteinOver = computed(() =>
  Math.max(0, Math.round(props.nutrition.proteinConsumedG - props.nutrition.proteinTargetG)),
)

const weightText = computed(() =>
  props.latestWeightKg == null ? '尚未记录' : props.latestWeightKg.toFixed(1),
)
const weightDelta = computed(() => {
  if (props.latestWeightKg == null || props.weightChangeKg7d == null) return null
  const value = props.weightChangeKg7d
  if (Math.abs(value) < 0.05) return '7 天基本持平'
  return `7 天 ${value > 0 ? '+' : '−'}${Math.abs(value).toFixed(1)} kg`
})

</script>

<template>
  <section class="ledger" aria-labelledby="hp-ledger-title">
    <header class="ledger__head">
      <h2 id="hp-ledger-title" class="ledger__title">今日摄入</h2>
      <button type="button" class="ledger__action" @click="emit('log-meal')">记录饮食</button>
    </header>

    <div class="metric">
      <div class="metric__row">
        <span class="metric__label">热量</span>
        <span class="metric__percent sg-display">{{ caloriePercent }}%</span>
      </div>
      <p class="metric__value">
        <b class="sg-display">{{ Math.round(nutrition.caloriesConsumed) }}</b>
        <span class="metric__target sg-display">/ {{ nutrition.caloriesTarget || '—' }} 千卡</span>
      </p>
      <div
        class="meter"
        role="progressbar"
        :aria-valuenow="Math.min(caloriePercent, 100)"
        aria-valuemin="0"
        aria-valuemax="100"
        aria-label="今日热量完成度"
        :style="{ '--rate': `${calorieRate * 100}%` }"
      >
        <span
          v-for="tick in TICKS"
          :key="`cal-${tick}`"
          class="meter__tick"
          :class="{ 'is-filled': tick <= calorieFilled }"
          aria-hidden="true"
        ></span>
        <span v-if="nutrition.caloriesTarget" class="meter__marker" aria-hidden="true"></span>
      </div>
      <p class="metric__foot">
        <template v-if="!nutrition.caloriesTarget">还没有设置热量目标</template>
        <template v-else-if="calorieOver > 0">已超出 {{ calorieOver }} 千卡</template>
        <template v-else>还差 {{ calorieRemaining }} 千卡</template>
      </p>
    </div>

    <div class="metric">
      <div class="metric__row">
        <span class="metric__label">蛋白质</span>
        <span class="metric__percent sg-display">{{ proteinPercent }}%</span>
      </div>
      <p class="metric__value">
        <b class="sg-display">{{ Math.round(nutrition.proteinConsumedG) }}</b>
        <span class="metric__target sg-display">/ {{ nutrition.proteinTargetG || '—' }} g</span>
      </p>
      <div
        class="meter"
        role="progressbar"
        :aria-valuenow="Math.min(proteinPercent, 100)"
        aria-valuemin="0"
        aria-valuemax="100"
        aria-label="今日蛋白质完成度"
        :style="{ '--rate': `${proteinRate * 100}%` }"
      >
        <span
          v-for="tick in TICKS"
          :key="`pro-${tick}`"
          class="meter__tick"
          :class="{ 'is-filled': tick <= proteinFilled }"
          aria-hidden="true"
        ></span>
        <span v-if="nutrition.proteinTargetG" class="meter__marker" aria-hidden="true"></span>
      </div>
      <p class="metric__foot">
        <template v-if="!nutrition.proteinTargetG">还没有设置蛋白质目标</template>
        <template v-else-if="proteinOver > 0">已超出 {{ proteinOver }} g</template>
        <template v-else>还差 {{ proteinRemaining }} g</template>
      </p>
    </div>

    <div class="weight">
      <div class="weight__head">
        <span class="weight__label">体重</span>
        <button type="button" class="weight__action" @click="emit('record-weight')">记录</button>
      </div>
      <p v-if="latestWeightKg != null" class="weight__value">
        <b class="sg-display">{{ weightText }}</b>
        <span class="weight__unit">kg</span>
      </p>
      <p v-else class="weight__empty">还没有记录体重</p>
      <p class="weight__delta">{{ weightDelta ?? '记录两次以上可查看变化' }}</p>
    </div>
  </section>
</template>

<style scoped>
.ledger {
  border-top: 3px solid var(--sg-ink);
  padding-top: 14px;
}

.ledger__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--sg-rule);
}

.ledger__title {
  margin: 0;
  font-size: 13px;
  font-weight: 500;
  letter-spacing: 0.22em;
  color: var(--sg-ink-2);
}

.ledger__action,
.weight__action {
  border: 0;
  padding: 0;
  background: transparent;
  color: var(--sg-ink-2);
  font-family: inherit;
  font-size: 12px;
  text-decoration: underline;
  text-underline-offset: 4px;
  text-decoration-color: var(--sg-rule-strong);
  cursor: pointer;
}

.ledger__action:hover,
.weight__action:hover {
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal);
}

.metric {
  padding: 18px 0 16px;
  border-bottom: 1px solid var(--sg-rule);
}

.metric__row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.metric__label {
  font-size: 14px;
  color: var(--sg-ink-2);
}

.metric__percent {
  font-size: 14px;
  color: var(--sg-ink-3);
}

.metric__value {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin: 2px 0 10px;
}

.metric__value b {
  font-size: 50px;
  font-weight: 600;
  line-height: 1;
  letter-spacing: 0.005em;
}

.metric__target {
  font-size: 17px;
  color: var(--sg-ink-3);
}

.meter {
  position: relative;
  display: flex;
  align-items: flex-end;
  gap: 3px;
  height: 16px;
}

.meter__tick {
  flex: 1;
  height: 9px;
  background: var(--sg-rule);
}

.meter__tick.is-filled {
  height: 16px;
  background: var(--sg-ink);
}

.meter__marker {
  position: absolute;
  top: -3px;
  bottom: -3px;
  left: var(--rate);
  width: 2px;
  background: var(--sg-signal);
  transform: translateX(-1px);
}

.metric__foot {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--sg-ink-3);
}

.weight {
  padding-top: 18px;
}

.weight__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.weight__label {
  font-size: 14px;
  color: var(--sg-ink-2);
}

.weight__value {
  display: flex;
  align-items: baseline;
  gap: 4px;
  margin: 2px 0 2px;
}

.weight__value b {
  font-size: 42px;
  font-weight: 600;
  line-height: 1.05;
}

.weight__unit {
  font-family: var(--sg-font-display);
  font-size: 16px;
  color: var(--sg-ink-3);
}

.weight__empty {
  margin: 8px 0 2px;
  font-size: 15px;
  color: var(--sg-ink-2);
}

.weight__delta {
  margin: 0;
  font-size: 12px;
  color: var(--sg-ink-3);
}

@media (max-width: 720px) {
  .ledger {
    display: grid;
    grid-template-columns: 1fr 1fr;
    column-gap: 20px;
  }

  .ledger__head,
  .weight {
    grid-column: 1 / -1;
  }

  .metric {
    border-bottom: 0;
    padding-bottom: 0;
  }

  .metric__value b {
    font-size: 40px;
  }
}
</style>
