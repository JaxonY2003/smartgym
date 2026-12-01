<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import { GridComponent, MarkPointComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import type { TrendData, TrendMetric } from '@/types/api/dashboard'

echarts.use([LineChart, GridComponent, MarkPointComponent, TooltipComponent, CanvasRenderer])

const props = defineProps<{
  metric: TrendMetric
  data: TrendData | null
  loading: boolean
  error: boolean
}>()

const emit = defineEmits<{
  (event: 'change', metric: TrendMetric): void
  (event: 'retry'): void
}>()

const METRICS: { key: TrendMetric; label: string }[] = [
  { key: 'WEIGHT', label: '体重' },
  { key: 'TRAINING_VOLUME', label: '训练容量' },
  { key: 'NUTRITION', label: '热量' },
]

const METRIC_TITLE: Record<TrendMetric, string> = {
  WEIGHT: '30 天体重',
  TRAINING_VOLUME: '30 天训练容量',
  NUTRITION: '30 天热量摄入',
}

const SERIES_COLOR: Record<TrendMetric, string> = {
  WEIGHT: '#16201b',
  TRAINING_VOLUME: '#376a9c',
  NUTRITION: '#b07d1f',
}

const chartEl = ref<HTMLDivElement>()
let chart: echarts.ECharts | null = null
let observer: ResizeObserver | null = null

function applyOption() {
  if (!chart) return
  const points = props.data?.points ?? []
  const color = SERIES_COLOR[props.metric]
  const last = points[points.length - 1]

  chart.setOption(
    {
      animationDuration: 420,
      grid: { left: 40, right: 14, top: 18, bottom: 26 },
      tooltip: {
        trigger: 'axis',
        backgroundColor: '#ffffff',
        borderColor: '#d9ddd4',
        borderWidth: 1,
        padding: [8, 10],
        extraCssText: 'box-shadow:none;border-radius:0;',
        textStyle: { color: '#16201b', fontSize: 12 },
        formatter: (params: unknown) => {
          const list = params as { name: string; value: number }[]
          const point = list[0]
          if (!point) return ''
          return `${point.name}<br/><b style="font-size:15px">${point.value}</b> ${props.data?.unit ?? ''}`
        },
      },
      xAxis: {
        type: 'category',
        boundaryGap: false,
        data: points.map((point) => point.date.slice(5).replace('-', '.')),
        axisLine: { lineStyle: { color: '#d9ddd4' } },
        axisTick: { show: false },
        axisLabel: {
          color: '#6e7971',
          fontSize: 10,
          margin: 10,
          interval: 0,
          formatter: (value: string, index: number) => {
            const total = points.length
            const step = Math.max(1, Math.ceil(total / 5))
            if (index === 0 || index === total - 1 || index % step === 0) return value
            return ''
          },
        },
      },
      yAxis: {
        type: 'value',
        scale: true,
        splitNumber: 3,
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { color: '#6e7971', fontSize: 10 },
        splitLine: { lineStyle: { color: '#e4e7de', type: 'dashed' } },
      },
      series: [
        {
          type: 'line',
          data: points.map((point) => point.value),
          showSymbol: false,
          smooth: false,
          lineStyle: { width: 1.8, color },
          itemStyle: { color },
          emphasis: { scale: 1.4, itemStyle: { borderWidth: 2, borderColor: '#ffffff' } },
          markPoint: last
            ? {
                symbol: 'circle',
                symbolSize: 7,
                itemStyle: { color: '#c33a2d' },
                label: { show: false },
                data: [{ coord: [points.length - 1, last.value] }],
              }
            : undefined,
        },
      ],
    },
    true,
  )
}

function render() {
  if (!props.data?.points.length) {
    observer?.disconnect()
    observer = null
    chart?.dispose()
    chart = null
    return
  }
  if (!chartEl.value) return
  if (!chart) {
    observer?.disconnect()
    chart = echarts.init(chartEl.value)
    observer = new ResizeObserver(() => chart?.resize())
    observer.observe(chartEl.value)
  }
  applyOption()
  chart.resize()
}

async function scheduleRender() {
  await nextTick()
  requestAnimationFrame(() => render())
}

watch(
  () => props.data,
  () => scheduleRender(),
)
watch(
  () => props.metric,
  () => applyOption(),
)

onMounted(scheduleRender)

onBeforeUnmount(() => {
  observer?.disconnect()
  observer = null
  chart?.dispose()
  chart = null
})

const ariaLabel = () => {
  const points = props.data?.points ?? []
  if (!points.length) return `${METRIC_TITLE[props.metric]}暂无数据`
  const first = points[0]
  const last = points[points.length - 1]
  return `${METRIC_TITLE[props.metric]}，从 ${first.date} 的 ${first.value} 到 ${last.date} 的 ${last.value} ${props.data?.unit ?? ''}`
}
</script>

<template>
  <section class="trend" aria-labelledby="hp-trend-title">
    <header class="trend__head">
      <div class="trend__title-wrap">
        <h2 id="hp-trend-title" class="trend__title">{{ METRIC_TITLE[metric] }}</h2>
        <span class="trend__unit">{{ data?.unit ?? '' }}</span>
      </div>
      <div class="trend__tabs" role="group" aria-label="趋势指标">
        <button
          v-for="item in METRICS"
          :key="item.key"
          type="button"
          class="trend__tab"
          :class="{ 'is-active': metric === item.key }"
          :aria-pressed="metric === item.key"
          @click="emit('change', item.key)"
        >
          {{ item.label }}
        </button>
      </div>
    </header>

    <div class="trend__body" :class="{ 'is-loading': loading }">
      <div v-if="error" class="trend__state">
        <p>趋势暂时没有加载出来。</p>
        <button type="button" class="trend__retry" @click="emit('retry')">重新加载</button>
      </div>
      <div v-else-if="!data?.points.length && !loading" class="trend__state">
        <p>还没有足够的数据。记录两次以上就能看到走势。</p>
      </div>
      <div
        v-show="data?.points.length"
        ref="chartEl"
        class="trend__chart"
        role="img"
        :aria-label="ariaLabel()"
      ></div>
      <div v-if="loading && !data" class="trend__skeleton" aria-hidden="true"></div>
    </div>
  </section>
</template>

<style scoped>
.trend {
  border-top: 1px solid var(--sg-rule-strong);
  padding-top: 20px;
  min-width: 0;
}

.trend__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.trend__title-wrap {
  display: flex;
  align-items: baseline;
  gap: 6px;
}

.trend__title {
  margin: 0;
  font-size: 13px;
  font-weight: 500;
  letter-spacing: 0.14em;
  color: var(--sg-ink-2);
}

.trend__unit {
  font-family: var(--sg-font-display);
  font-size: 13px;
  color: var(--sg-ink-3);
}

.trend__tabs {
  display: flex;
  gap: 14px;
}

.trend__tab {
  position: relative;
  display: inline-flex;
  align-items: center;
  min-height: 32px;
  border: 0;
  padding: 2px 0 4px;
  background: transparent;
  font-family: inherit;
  font-size: 12px;
  color: var(--sg-ink-3);
  cursor: pointer;
}

.trend__tab:hover {
  color: var(--sg-ink);
}

.trend__tab.is-active {
  color: var(--sg-ink);
  font-weight: 500;
}

.trend__tab.is-active::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 1.5px;
  background: var(--sg-signal);
}

.trend__body {
  position: relative;
  min-height: 220px;
  transition: opacity 160ms ease;
}

.trend__body.is-loading {
  opacity: 0.55;
}

.trend__chart {
  width: 100%;
  height: 232px;
}

.trend__state {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 10px;
  padding: 62px 0 40px;
}

.trend__state p {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--sg-ink-2);
}

.trend__retry {
  border: 0;
  padding: 0;
  background: transparent;
  color: var(--sg-ink);
  font-family: inherit;
  font-size: 13px;
  text-decoration: underline;
  text-underline-offset: 4px;
  text-decoration-color: var(--sg-rule-strong);
  cursor: pointer;
}

.trend__retry:hover {
  color: var(--sg-signal);
}

.trend__skeleton {
  height: 190px;
  margin-top: 18px;
  background: repeating-linear-gradient(
    180deg,
    transparent 0,
    transparent 30px,
    var(--sg-rule) 30px,
    var(--sg-rule) 31px
  );
  opacity: 0.55;
}

@media (max-width: 720px) {
  .trend__head {
    gap: 10px;
  }

  .trend__tabs {
    gap: 14px;
  }

  .trend__tab {
    min-height: 40px;
    padding: 8px 0;
  }

  .trend__chart {
    height: 204px;
  }
}
</style>
