<script setup lang="ts">
import type { WeekDayView } from './types'

defineProps<{
  days: WeekDayView[]
  completed: number
  target: number | null
  lastSession: string | null
  unavailable?: boolean
}>()
</script>

<template>
  <section class="week" aria-labelledby="hp-week-title">
    <header class="week__head">
      <div class="week__heading">
        <h2 id="hp-week-title" class="week__title">本周执行</h2>
        <p class="week__summary">
          完成 <b class="sg-display">{{ completed }}</b>
          <template v-if="target"> / {{ target }}</template> 天
        </p>
      </div>
      <p v-if="unavailable" class="week__last">本周记录暂时无法加载</p>
      <p v-else-if="lastSession" class="week__last">最近一次 {{ lastSession }}</p>
    </header>

    <ol class="week__days">
      <li
        v-for="day in days"
        :key="day.date"
        class="week__day"
        :class="{ 'is-today': day.isToday, 'is-done': day.done }"
      >
        <span class="week__weekday">{{ day.weekday }}</span>
        <span class="week__date sg-display">{{ day.dayOfMonth }}</span>
        <span class="plate" :class="{ 'is-done': day.done, 'is-today': day.isToday }">
          <span class="plate__hole" aria-hidden="true"></span>
          <span class="sg-sr-only">
            {{ day.done ? `已完成 ${day.sessions} 次训练` : '没有训练记录' }}
          </span>
        </span>
      </li>
    </ol>
  </section>
</template>

<style scoped>
.week {
  border-top: 1px solid var(--sg-rule-strong);
  padding: 22px 0 20px;
}

.week__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 18px;
  margin-bottom: 16px;
}

.week__heading {
  display: flex;
  align-items: baseline;
  gap: 16px;
}

.week__title {
  margin: 0;
  font-size: 13px;
  font-weight: 500;
  letter-spacing: 0.22em;
  color: var(--sg-ink-2);
}

.week__summary {
  margin: 0;
  font-size: 13px;
  color: var(--sg-ink-3);
}

.week__summary b {
  font-size: 20px;
  font-weight: 600;
  color: var(--sg-ink);
}

.week__last {
  margin: 0;
  font-size: 12px;
  color: var(--sg-ink-3);
}

.week__days {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 8px;
}

.week__day {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding: 4px 0 6px 12px;
  border-left: 1px solid var(--sg-rule);
}

.week__day:first-child {
  border-left: 0;
  padding-left: 0;
}

.week__weekday {
  font-size: 12px;
  color: var(--sg-ink-3);
}

.week__date {
  font-size: 22px;
  line-height: 1.1;
  color: var(--sg-ink-2);
}

.week__day.is-today .week__weekday,
.week__day.is-today .week__date {
  color: var(--sg-signal);
}

.plate {
  position: relative;
  display: inline-grid;
  place-items: center;
  width: 22px;
  height: 22px;
  margin-top: 6px;
  border: 1.5px solid var(--sg-rule-strong);
  border-radius: 999px;
}

.plate__hole {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--sg-rule);
}

.plate.is-done {
  border-color: var(--sg-ink);
  background: var(--sg-ink);
}

.plate.is-done .plate__hole {
  background: var(--sg-paper);
}

.plate.is-today {
  border-color: var(--sg-signal);
  box-shadow: 0 0 0 3px var(--sg-signal-soft);
}

.plate.is-done.is-today {
  background: var(--sg-signal);
  border-color: var(--sg-signal);
}

@media (max-width: 1080px) {
  .week__head {
    flex-direction: column;
    gap: 6px;
  }

  .week__heading {
    width: 100%;
    justify-content: space-between;
  }
}

@media (max-width: 720px) {

  .week__heading {
    width: 100%;
    justify-content: space-between;
  }

  .week__days {
    gap: 0;
  }

  .week__day {
    padding-left: 7px;
    gap: 1px;
  }

  .week__date {
    font-size: 18px;
  }

  .plate {
    width: 18px;
    height: 18px;
    margin-top: 4px;
  }

  .plate__hole {
    width: 5px;
    height: 5px;
  }
}
</style>
