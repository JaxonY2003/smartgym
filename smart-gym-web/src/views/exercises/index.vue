<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import * as exerciseApi from '@/api/exercise'
import CatalogCoverImage from '@/components/CatalogCoverImage.vue'
import EquipmentCoverImage from '@/components/EquipmentCoverImage.vue'
import {
  DIFFICULTY_LABELS,
  EQUIPMENT_CATEGORY_LABELS,
  EQUIPMENT_STATUS_LABELS,
  MUSCLE_GROUP_LABELS,
} from '@/constants/dictionaries'
import HomeNav from '@/components/HomeNav.vue'
import type { Equipment, Exercise, MuscleGroup, MuscleGroupCode } from '@/types/api/exercise'

/* ==================== 动作索引 ==================== */

const exercises = ref<Exercise[]>([])
const listLoading = ref(false)
const listError = ref(false)
const total = ref(0)
const PAGE_SIZE = 12
let listRequestVersion = 0

const filters = reactive({
  keyword: '',
  muscleGroup: undefined as MuscleGroupCode | undefined,
  page: 1,
})

const muscleGroups = ref<MuscleGroup[]>([])
const muscleOptions = computed(() => {
  const source = muscleGroups.value.length
    ? muscleGroups.value
    : Object.entries(MUSCLE_GROUP_LABELS).map(([code, name]) => ({ code, name }))
  return source.map((group) => ({ label: group.name, value: group.code as MuscleGroupCode }))
})
const muscleLabelMap = computed<Record<string, string>>(() => ({
  ...MUSCLE_GROUP_LABELS,
  ...Object.fromEntries(muscleGroups.value.map((group) => [group.code, group.name])),
}))

async function loadMuscleGroups() {
  try {
    const data = await exerciseApi.getMuscleGroups({ page: 1, pageSize: 100 })
    muscleGroups.value = data.items
  } catch {
    muscleGroups.value = []
  }
}

/** 输入防抖：停止输入 400ms 后再查询 */
let keywordTimer: ReturnType<typeof setTimeout> | null = null
function onKeywordInput() {
  if (keywordTimer) clearTimeout(keywordTimer)
  keywordTimer = setTimeout(() => {
    filters.page = 1
    void loadExercises()
  }, 400)
}

function onFilterChange() {
  filters.page = 1
  void loadExercises()
}

function pickMuscle(code?: MuscleGroupCode) {
  filters.muscleGroup = filters.muscleGroup === code ? undefined : code
  onFilterChange()
}

const hasFilter = computed(() => filters.keyword.trim() !== '' || filters.muscleGroup !== undefined)

function clearFilters() {
  filters.keyword = ''
  filters.muscleGroup = undefined
  filters.page = 1
  void loadExercises()
}

const exercisePages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))

async function loadExercises() {
  const requestVersion = ++listRequestVersion
  listLoading.value = true
  listError.value = false
  try {
    const data = await exerciseApi.getExercises({
      keyword: filters.keyword || undefined,
      muscleGroup: filters.muscleGroup,
      page: filters.page,
      pageSize: PAGE_SIZE,
    })
    if (requestVersion !== listRequestVersion) return
    exercises.value = data.items
    total.value = data.total
  } catch {
    if (requestVersion !== listRequestVersion) return
    exercises.value = []
    total.value = 0
    listError.value = true
  } finally {
    if (requestVersion === listRequestVersion) listLoading.value = false
  }
}

function goExercisePage(page: number) {
  if (page < 1 || page > exercisePages.value || page === filters.page) return
  filters.page = page
  void loadExercises()
}

/** 动作编号：按分页连续性生成 001、002 …，像一本索引手册的页码 */
function indexNo(index: number) {
  return String((filters.page - 1) * PAGE_SIZE + index + 1).padStart(3, '0')
}

/* ==================== 动作详情 ==================== */

const drawerVisible = ref(false)
const detailLoading = ref(false)
const detailError = ref(false)
const currentDetail = ref<Exercise | null>(null)
let detailRequestVersion = 0

async function openDetail(ex: Exercise) {
  const requestVersion = ++detailRequestVersion
  currentDetail.value = ex
  detailError.value = false
  drawerVisible.value = true
  detailLoading.value = true
  try {
    const detail = await exerciseApi.getExercise(ex.id)
    if (requestVersion !== detailRequestVersion) return
    // 详情为空时保留列表快照，避免抽屉被清空。
    if (detail) currentDetail.value = detail
  } catch {
    if (requestVersion !== detailRequestVersion) return
    // 详情失败时保留列表快照，并给出可重试提示。
    detailError.value = true
  } finally {
    if (requestVersion === detailRequestVersion) detailLoading.value = false
  }
}

async function retryDetail() {
  if (!currentDetail.value) return
  await openDetail(currentDetail.value)
}

/* ==================== 器械清单 ==================== */

const equipmentList = ref<Equipment[]>([])
const equipmentLoading = ref(false)
const equipmentError = ref(false)
const equipmentTotal = ref(0)
const equipmentPage = ref(1)
const EQUIPMENT_PAGE_SIZE = 20
let equipmentRequestVersion = 0

const equipmentPages = computed(() => Math.max(1, Math.ceil(equipmentTotal.value / EQUIPMENT_PAGE_SIZE)))

async function loadEquipment() {
  const requestVersion = ++equipmentRequestVersion
  equipmentLoading.value = true
  equipmentError.value = false
  try {
    const data = await exerciseApi.getEquipment({
      page: equipmentPage.value,
      pageSize: EQUIPMENT_PAGE_SIZE,
    })
    if (requestVersion !== equipmentRequestVersion) return
    equipmentList.value = data.items
    equipmentTotal.value = data.total
  } catch {
    if (requestVersion !== equipmentRequestVersion) return
    equipmentList.value = []
    equipmentTotal.value = 0
    equipmentError.value = true
  } finally {
    if (requestVersion === equipmentRequestVersion) equipmentLoading.value = false
  }
}

function goEquipmentPage(page: number) {
  if (page < 1 || page > equipmentPages.value || page === equipmentPage.value) return
  equipmentPage.value = page
  void loadEquipment()
}

function equipmentCategoryLabel(category: Equipment['category']) {
  return EQUIPMENT_CATEGORY_LABELS[category] ?? category
}

function equipmentStatusLabel(status: Equipment['status']) {
  return EQUIPMENT_STATUS_LABELS[status] ?? status
}

function statusClass(status: Equipment['status']) {
  return `status-${status.toLowerCase()}`
}

/* ==================== 页面骨架 ==================== */

const activeTab = ref('exercises')
const loadedTabs = new Set<string>(['exercises'])

function handleTabChange(name: string | number) {
  const key = String(name)
  if (loadedTabs.has(key)) return
  loadedTabs.add(key)
  if (key === 'equipment') void loadEquipment()
}

onMounted(() => {
  void loadMuscleGroups()
  void loadExercises()
})

onBeforeUnmount(() => {
  if (keywordTimer) clearTimeout(keywordTimer)
})
</script>

<template>
  <div class="sg-home exercises-page">
    <HomeNav />

    <main class="exercises-main">
      <header class="exercises-head">
        <div class="exercises-head__copy">
          <p class="exercises-kicker">动作图谱</p>
          <h1>动作库</h1>
          <p class="exercises-lede">按目标肌群翻查动作与器械。看清步骤、所需器械和禁忌，再决定今天练什么。</p>
        </div>
        <div class="exercises-summary" aria-label="目录概况">
          <div class="summary-row">
            <span>收录动作</span>
            <b>{{ total }}</b>
          </div>
          <div class="summary-row">
            <span>本页</span>
            <b>{{ exercises.length }}</b>
          </div>
        </div>
      </header>

      <el-tabs v-model="activeTab" class="index-tabs" @tab-change="handleTabChange">
        <!-- 训练动作 -->
        <el-tab-pane label="训练动作" name="exercises">
          <section class="exercise-index" aria-label="训练动作">
            <header class="section-head">
              <div>
                <p class="section-kicker">检索</p>
                <h2>按肌群翻查</h2>
              </div>
              <span class="section-count">{{ hasFilter ? `筛选出 ${total} 个动作` : `共 ${total} 个动作` }}</span>
            </header>

            <div class="search-row">
              <el-input
                v-model="filters.keyword"
                class="keyword-input"
                placeholder="搜索动作名称，如：深蹲"
                clearable
                aria-label="搜索动作"
                @input="onKeywordInput"
                @clear="onFilterChange"
              />
              <el-select
                v-model="filters.muscleGroup"
                class="muscle-select"
                placeholder="目标肌群"
                clearable
                aria-label="目标肌群"
                @change="onFilterChange"
              >
                <el-option v-for="o in muscleOptions" :key="o.value" :label="o.label" :value="o.value" />
              </el-select>
            </div>

            <div class="muscle-index" role="group" aria-label="按肌群筛选">
              <button type="button" class="muscle-chip" :class="{ 'is-active': !filters.muscleGroup }" @click="pickMuscle()">
                全部
              </button>
              <button
                v-for="o in muscleOptions"
                :key="o.value"
                type="button"
                class="muscle-chip"
                :class="{ 'is-active': filters.muscleGroup === o.value }"
                @click="pickMuscle(o.value)"
              >
                {{ o.label }}
              </button>
            </div>

            <div v-if="listLoading" class="card-grid card-grid--skeleton" aria-busy="true" aria-label="正在加载动作">
              <span v-for="n in 6" :key="n" class="exercise-skeleton"></span>
            </div>

            <div v-else-if="listError" class="sheet-state" role="alert">
              <p class="section-kicker">连接中断</p>
              <h2>动作库暂时没有加载出来。</h2>
              <p>检查网络后重新加载；已经生成的训练计划和记录不会受影响。</p>
              <button type="button" class="btn btn--ink" @click="loadExercises">重新加载</button>
            </div>

            <div v-else-if="exercises.length === 0" class="sheet-state sheet-state--empty">
              <p class="section-kicker">{{ hasFilter ? '没有匹配' : '目录为空' }}</p>
              <h2>{{ hasFilter ? '没有符合条件的动作。' : '动作库暂时是空的。' }}</h2>
              <p v-if="hasFilter">换一个关键词或肌群再看看；也可以清除筛选回到全部动作。</p>
              <p v-else>目录添加动作后，这里会出现可查看的动作卡片。</p>
              <button v-if="hasFilter" type="button" class="btn btn--line" @click="clearFilters">清除筛选</button>
            </div>

            <div v-else class="card-grid">
              <button
                v-for="(ex, i) in exercises"
                :key="ex.id"
                type="button"
                class="exercise-card"
                :aria-label="`查看 ${ex.name} 详情`"
                @click="openDetail(ex)"
              >
                <div class="card-cover">
                  <CatalogCoverImage
                    catalog="EXERCISES"
                    :item-id="ex.id"
                    :name="ex.name"
                    presentation="card"
                    :preview="false"
                    :cover-asset-id="ex.coverAssetId"
                    :cover-url="ex.coverUrl ?? ex.thumbnailUrl"
                    :cover-url-expires-at="ex.coverUrlExpiresAt"
                  />
                  <span class="card-no" aria-hidden="true">{{ indexNo(i) }}</span>
                </div>

                <div class="card-body">
                  <div class="card-title-row">
                    <h3>{{ ex.name }}</h3>
                    <span class="stamp stamp--difficulty">{{ DIFFICULTY_LABELS[ex.difficulty] ?? ex.difficulty }}</span>
                  </div>
                  <p v-if="ex.englishName" class="english-name">{{ ex.englishName }}</p>

                  <div class="muscle-tags">
                    <span v-for="m in ex.primaryMuscles" :key="m" class="stamp stamp--muscle">
                      {{ muscleLabelMap[m] ?? m }}
                    </span>
                    <span v-if="!ex.primaryMuscles.length" class="muted">未标注肌群</span>
                  </div>

                  <p class="equipment-line">
                    <template v-if="ex.equipment.length">
                      {{ ex.equipment.slice(0, 3).map((e) => e.name).join(' / ') }}
                      <span v-if="ex.equipment.length > 3"> 等 {{ ex.equipment.length }} 项</span>
                    </template>
                    <template v-else>徒手动作</template>
                  </p>
                </div>
              </button>
            </div>

            <div v-if="!listLoading && !listError && exercisePages > 1" class="pager">
              <button type="button" class="text-link" :disabled="filters.page <= 1" @click="goExercisePage(filters.page - 1)">上一页</button>
              <span>第 {{ filters.page }} / {{ exercisePages }} 页</span>
              <button type="button" class="text-link" :disabled="filters.page >= exercisePages" @click="goExercisePage(filters.page + 1)">下一页</button>
            </div>
          </section>
        </el-tab-pane>

        <!-- 健身器械 -->
        <el-tab-pane label="健身器械" name="equipment" lazy>
          <section class="equipment-ledger" aria-label="健身器械">
            <header class="section-head">
              <div>
                <p class="section-kicker">器械清单</p>
                <h2>馆里有什么可用</h2>
              </div>
              <span class="section-count">共 {{ equipmentTotal }} 件器械</span>
            </header>

            <div v-if="equipmentLoading" class="ledger-skeleton" aria-busy="true" aria-label="正在加载器械">
              <span v-for="n in 5" :key="n" class="ledger-skeleton__row"></span>
            </div>

            <div v-else-if="equipmentError" class="sheet-state" role="alert">
              <p class="section-kicker">连接中断</p>
              <h2>器械清单暂时没有加载出来。</h2>
              <p>检查网络后重新加载；已有的训练安排不会受影响。</p>
              <button type="button" class="btn btn--ink" @click="loadEquipment">重新加载</button>
            </div>

            <div v-else-if="equipmentList.length === 0" class="sheet-state sheet-state--empty">
              <p class="section-kicker">目录为空</p>
              <h2>器械清单里还没有记录。</h2>
              <p>管理员录入器械后，这里会显示类别、状态、品牌和说明。</p>
            </div>

            <template v-else>
              <table class="equipment-table">
                <thead>
                  <tr>
                    <th class="col-cover" scope="col">封面</th>
                    <th class="col-no" scope="col">编号</th>
                    <th class="col-name" scope="col">器械</th>
                    <th class="col-category" scope="col">类别</th>
                    <th class="col-status" scope="col">状态</th>
                    <th class="col-brand" scope="col">品牌</th>
                    <th class="col-desc" scope="col">说明</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="item in equipmentList" :key="item.id">
                    <td class="col-cover">
                      <EquipmentCoverImage
                        :equipment-id="item.id"
                        :name="item.name"
                        :cover-asset-id="item.coverAssetId"
                        :cover-url="item.coverUrl"
                        :cover-url-expires-at="item.coverUrlExpiresAt"
                      />
                    </td>
                    <td class="col-no">
                      <span class="equipment-id">{{ String(item.id).padStart(3, '0') }}</span>
                    </td>
                    <td class="col-name">
                      <span class="equipment-name">{{ item.name }}</span>
                      <span class="equipment-sub">{{ equipmentCategoryLabel(item.category) }}</span>
                    </td>
                    <td class="col-category">{{ equipmentCategoryLabel(item.category) }}</td>
                    <td class="col-status">
                      <span class="stamp" :class="statusClass(item.status)">{{ equipmentStatusLabel(item.status) }}</span>
                    </td>
                    <td class="col-brand">{{ item.brand || '—' }}</td>
                    <td class="col-desc">{{ item.description || '—' }}</td>
                  </tr>
                </tbody>
              </table>

              <div v-if="equipmentPages > 1" class="pager">
                <button type="button" class="text-link" :disabled="equipmentPage <= 1" @click="goEquipmentPage(equipmentPage - 1)">上一页</button>
                <span>第 {{ equipmentPage }} / {{ equipmentPages }} 页</span>
                <button type="button" class="text-link" :disabled="equipmentPage >= equipmentPages" @click="goEquipmentPage(equipmentPage + 1)">下一页</button>
              </div>
            </template>
          </section>
        </el-tab-pane>
      </el-tabs>
    </main>

    <!-- 动作详情 -->
    <el-drawer v-model="drawerVisible" class="exercise-drawer" size="440px">
      <template #header>
        <div class="drawer-head">
          <p class="section-kicker">动作详情</p>
          <h2>{{ currentDetail?.name ?? '动作' }}</h2>
          <p v-if="currentDetail?.englishName" class="drawer-sub">{{ currentDetail.englishName }}</p>
        </div>
      </template>

      <div v-if="currentDetail" class="exercise-detail">
        <CatalogCoverImage
          catalog="EXERCISES"
          :item-id="currentDetail.id"
          :name="currentDetail.name"
          presentation="card"
          :cover-asset-id="currentDetail.coverAssetId"
          :cover-url="currentDetail.coverUrl ?? currentDetail.thumbnailUrl"
          :cover-url-expires-at="currentDetail.coverUrlExpiresAt"
        />

        <div class="detail-facts">
          <div class="detail-fact">
            <span>难度</span>
            <b>{{ DIFFICULTY_LABELS[currentDetail.difficulty] ?? currentDetail.difficulty }}</b>
          </div>
          <div class="detail-fact">
            <span>组间休息</span>
            <b>{{ currentDetail.defaultRestSeconds ? `${currentDetail.defaultRestSeconds} 秒` : '—' }}</b>
          </div>
          <div class="detail-fact">
            <span>器械</span>
            <b>{{ currentDetail.equipment.length ? `${currentDetail.equipment.length} 项` : '徒手' }}</b>
          </div>
        </div>

        <div v-if="detailLoading" class="detail-loading" aria-busy="true" aria-label="正在加载动作详情">
          正在补齐动作详情…
        </div>

        <div v-else-if="detailError" class="detail-error" role="alert">
          <p>详情没有加载出来，当前显示的是列表快照。</p>
          <button type="button" class="text-link" @click="retryDetail">重新加载详情</button>
        </div>

        <section v-if="currentDetail.description" class="detail-section">
          <p class="section-kicker">动作描述</p>
          <p class="detail-text">{{ currentDetail.description }}</p>
        </section>

        <section v-if="currentDetail.instructions" class="detail-section">
          <p class="section-kicker">动作步骤</p>
          <p class="detail-text">{{ currentDetail.instructions }}</p>
        </section>

        <section class="detail-section">
          <p class="section-kicker">目标肌群</p>
          <div class="muscle-tags">
            <span v-for="m in currentDetail.primaryMuscles" :key="m" class="stamp stamp--muscle">
              {{ muscleLabelMap[m] ?? m }}
            </span>
            <span v-if="!currentDetail.primaryMuscles.length" class="muted">未标注肌群</span>
          </div>
        </section>

        <section class="detail-section">
          <p class="section-kicker">所需器械</p>
          <div v-if="currentDetail.equipment.length" class="muscle-tags">
            <span v-for="e in currentDetail.equipment" :key="e.id" class="stamp">{{ e.name }}</span>
          </div>
          <p v-else class="muted">徒手动作，无需器械</p>
        </section>

        <section class="detail-section">
          <p class="section-kicker">注意事项</p>
          <ul v-if="currentDetail.contraindications.length" class="contra-list">
            <li v-for="(c, i) in currentDetail.contraindications" :key="i">{{ c }}</li>
          </ul>
          <p v-else class="muted">暂无特别禁忌说明</p>
        </section>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
/* ==================== 页面骨架 ==================== */

.exercises-page {
  min-height: 100vh;
  background: var(--sg-paper);
  color: var(--sg-ink);
  font-family: var(--sg-font-body);
}

.exercises-main {
  width: min(100% - 80px, var(--sg-container));
  margin: 0 auto;
  padding: 38px 0 72px;
}

.exercises-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 28px;
  padding-bottom: 25px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.exercises-kicker,
.section-kicker {
  margin: 0 0 7px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.16em;
}

.exercises-head h1 {
  margin: 0;
  font-size: clamp(36px, 4.4vw, 54px);
  font-weight: 600;
  letter-spacing: -0.045em;
  line-height: 1;
}

.exercises-lede {
  max-width: 590px;
  margin: 14px 0 0;
  color: var(--sg-ink-2);
  font-size: 13.5px;
  line-height: 1.8;
}

.exercises-summary {
  display: flex;
  flex: none;
  gap: 26px;
  padding-left: 26px;
  border-left: 1px solid var(--sg-rule);
}

.summary-row {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.summary-row span {
  color: var(--sg-ink-3);
  font-size: 9.5px;
  letter-spacing: 0.04em;
}

.summary-row b {
  font-family: var(--sg-font-display);
  font-size: 32px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  line-height: 0.9;
}

/* ==================== 页签 ==================== */

.index-tabs :deep(.el-tabs__header) {
  margin: 0 0 28px;
  border-bottom: 1px solid var(--sg-rule);
}

.index-tabs :deep(.el-tabs__nav-wrap::after) {
  display: none;
}

.index-tabs :deep(.el-tabs__item) {
  height: 46px;
  padding: 0 23px 0 0;
  color: var(--sg-ink-3);
  font-size: 11.5px;
  font-weight: 400;
}

.index-tabs :deep(.el-tabs__item:first-child) {
  padding-left: 0;
}

.index-tabs :deep(.el-tabs__item.is-active) {
  color: var(--sg-ink);
  font-weight: 600;
}

.index-tabs :deep(.el-tabs__active-bar) {
  height: 2px;
  background: var(--sg-signal);
}

/* ==================== 区块抬头 ==================== */

.section-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
  padding-bottom: 12px;
  border-bottom: 2px solid var(--sg-ink);
}

.section-head h2 {
  margin: 0;
  font-size: clamp(25px, 3vw, 32px);
  font-weight: 600;
  letter-spacing: -0.04em;
  line-height: 1.1;
}

.section-count {
  color: var(--sg-ink-3);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

/* ==================== 检索 ==================== */

.search-row {
  display: flex;
  gap: 8px;
  margin-top: 18px;
}

.keyword-input {
  max-width: 320px;
}

.muscle-select {
  width: 152px;
}

.muscle-index {
  display: flex;
  flex-wrap: wrap;
  gap: 0 18px;
  margin: 14px 0 18px;
  padding-bottom: 13px;
  border-bottom: 1px solid var(--sg-rule);
}

.muscle-chip {
  border: 0;
  padding: 2px 0;
  background: none;
  color: var(--sg-ink-3);
  font: inherit;
  font-size: 11px;
  line-height: 1.5;
  cursor: pointer;
  transition: color 0.15s ease;
}

.muscle-chip:hover {
  color: var(--sg-ink);
}

.muscle-chip.is-active {
  color: var(--sg-ink);
  font-weight: 600;
  text-decoration: underline;
  text-decoration-color: var(--sg-signal);
  text-decoration-thickness: 2px;
  text-underline-offset: 5px;
}

/* ==================== 动作卡片 ==================== */

.card-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.exercise-card {
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding: 0;
  overflow: hidden;
  border: 1px solid var(--sg-rule);
  border-radius: 1px;
  background: var(--sg-surface);
  color: var(--sg-ink);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease;
}

.exercise-card:hover,
.exercise-card:focus-visible {
  border-color: var(--sg-ink-2);
  outline: none;
}

.card-cover {
  position: relative;
  background: var(--sg-paper);
}

.card-cover :deep(.equipment-cover) {
  border: 0;
  border-radius: 0;
  background: var(--sg-paper);
}

.card-cover :deep(.el-image),
.card-cover :deep(.el-image__inner) {
  pointer-events: none;
}

.card-cover :deep(.cover-placeholder) {
  color: var(--sg-ink-3);
  font-size: 10px;
}

.card-no {
  position: absolute;
  top: 0;
  left: 0;
  padding: 3px 7px;
  background: var(--sg-paper);
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.06em;
}

.card-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 13px 13px;
}

.card-title-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.card-title-row h3 {
  min-width: 0;
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  letter-spacing: -0.02em;
  line-height: 1.35;
}

.english-name {
  margin: -3px 0 0;
  overflow: hidden;
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 10.5px;
  letter-spacing: 0.03em;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stamp {
  flex: none;
  display: inline-block;
  padding: 2px 5px;
  border: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 8.5px;
  letter-spacing: 0.06em;
  line-height: 1.2;
  white-space: nowrap;
}

.card-title-row .stamp {
  transform: rotate(-1.5deg);
}

.muscle-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.stamp--muscle {
  color: var(--sg-ink-2);
}

.equipment-line {
  margin: 2px 0 0;
  padding-top: 7px;
  border-top: 1px solid var(--sg-rule);
  overflow: hidden;
  color: var(--sg-ink-3);
  font-size: 9.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.muted {
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 10px;
}

/* ==================== 加载 / 空 / 错误 ==================== */

.exercise-skeleton {
  display: block;
  height: 268px;
  border: 1px solid var(--sg-rule);
  background: var(--sg-surface);
  opacity: 0.55;
  animation: skeleton-pulse 1.4s ease-in-out infinite;
}

.ledger-skeleton {
  display: flex;
  flex-direction: column;
}

.ledger-skeleton__row {
  display: block;
  height: 62px;
  border-bottom: 1px solid var(--sg-rule);
  background: var(--sg-surface);
  opacity: 0.5;
  animation: skeleton-pulse 1.4s ease-in-out infinite;
}

@keyframes skeleton-pulse {
  0%, 100% { opacity: 0.3; }
  50% { opacity: 0.62; }
}

.sheet-state {
  padding: 42px 0 44px;
  border-bottom: 1px solid var(--sg-rule);
}

.sheet-state h2 {
  margin: 0;
  font-size: clamp(23px, 2.8vw, 29px);
  font-weight: 600;
  letter-spacing: -0.035em;
}

.sheet-state > p:not(.section-kicker) {
  max-width: 510px;
  margin: 11px 0 0;
  color: var(--sg-ink-2);
  font-size: 12.5px;
  line-height: 1.8;
}

.sheet-state .btn {
  margin-top: 17px;
}

.pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding-top: 16px;
  color: var(--sg-ink-3);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
}

/* ==================== 器械清单 ==================== */

.equipment-table {
  width: 100%;
  margin-top: 16px;
  border-collapse: collapse;
  table-layout: fixed;
  text-align: left;
}

.equipment-table th {
  padding: 0 14px 9px 0;
  border-bottom: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 9.5px;
  font-weight: 400;
  letter-spacing: 0.06em;
}

.equipment-table td {
  padding: 10px 14px 10px 0;
  border-bottom: 1px solid var(--sg-rule);
  vertical-align: middle;
  color: var(--sg-ink-2);
  font-size: 10.5px;
  line-height: 1.5;
}

.equipment-table tbody tr:hover {
  background: rgba(217, 221, 212, 0.28);
}

.equipment-table th:last-child,
.equipment-table td:last-child {
  padding-right: 0;
}

.col-cover {
  width: 92px;
}

.col-no {
  width: 72px;
}

.col-name {
  width: 24%;
}

.col-category {
  width: 104px;
}

.col-status {
  width: 96px;
}

.col-brand {
  width: 132px;
}

.equipment-table :deep(.equipment-cover) {
  width: 76px;
  height: 58px;
  border-radius: 1px;
  background: var(--sg-paper);
}

.equipment-table :deep(.cover-placeholder) {
  padding: 0 2px;
  color: var(--sg-ink-3);
  font-size: 9px;
  line-height: 1.3;
  text-align: center;
}

.equipment-id {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.equipment-name {
  display: block;
  overflow: hidden;
  color: var(--sg-ink);
  font-size: 12px;
  font-weight: 500;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.equipment-sub {
  display: none;
  margin-top: 3px;
  color: var(--sg-ink-3);
  font-size: 9px;
  line-height: 1.35;
}

.equipment-brand,
.equipment-desc {
  display: block;
  overflow: hidden;
  color: var(--sg-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.status-active {
  border-color: var(--sg-positive);
  color: var(--sg-positive);
  transform: rotate(-1.5deg);
}

.status-inactive {
  color: var(--sg-ink-3);
  transform: rotate(-1.5deg);
}

.status-maintenance {
  border-color: var(--sg-yellow);
  color: var(--sg-yellow);
  transform: rotate(-1.5deg);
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
}

.btn--line:hover {
  border-color: var(--sg-ink);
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

/* ==================== 表单 ==================== */

.exercises-page :deep(.el-input__wrapper),
.exercises-page :deep(.el-select__wrapper) {
  min-height: 34px;
  border-radius: 1px;
  background: var(--sg-surface);
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

.exercises-page :deep(.el-input__wrapper.is-focus),
.exercises-page :deep(.el-select__wrapper.is-focused) {
  box-shadow: 0 0 0 1px var(--sg-ink) inset;
}

.exercises-page :deep(.el-input__inner) {
  color: var(--sg-ink);
  font-size: 12px;
}

/* ==================== 详情抽屉 ==================== */

:global(.exercise-drawer) {
  background: var(--sg-paper);
  color: var(--sg-ink);
}

:global(.exercise-drawer .el-drawer__header) {
  margin-bottom: 0;
  padding: 24px 24px 0;
}

:global(.exercise-drawer .el-drawer__body) {
  padding: 0 24px 30px;
}

.drawer-head {
  padding-bottom: 13px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.drawer-head h2 {
  margin: 0;
  font-size: 28px;
  font-weight: 600;
  letter-spacing: -0.04em;
}

.drawer-sub {
  margin: 4px 0 0;
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 11.5px;
  letter-spacing: 0.03em;
}

.exercise-detail {
  display: flex;
  flex-direction: column;
  gap: 17px;
  padding-top: 17px;
}

.exercise-detail :deep(.equipment-cover) {
  border-radius: 0;
  background: var(--sg-surface);
}

.detail-facts {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 1px;
  background: var(--sg-rule);
  border: 1px solid var(--sg-rule);
}

.detail-fact {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 11px;
  background: var(--sg-surface);
}

.detail-fact span {
  color: var(--sg-ink-3);
  font-size: 9px;
}

.detail-fact b {
  font-size: 12px;
  font-weight: 500;
}

.detail-loading,
.detail-error {
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 10px;
  line-height: 1.7;
}

.detail-error {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  padding: 9px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-signal);
}

.detail-error p {
  margin: 0;
}

.detail-section {
  padding-top: 14px;
  border-top: 1px solid var(--sg-rule);
}

.detail-section .section-kicker {
  margin-bottom: 8px;
}

.detail-text {
  margin: 0;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.85;
  white-space: pre-wrap;
}

.contra-list {
  margin: 0;
  padding-left: 15px;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.9;
}

/* ==================== 响应式 ==================== */

@media (max-width: 1080px) {
  .exercises-main {
    width: min(100% - 56px, var(--sg-container));
  }

  .card-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 900px) {
  .exercises-main {
    width: min(100% - 36px, var(--sg-container));
    padding-top: 28px;
    padding-bottom: 52px;
  }

  .exercises-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 18px;
  }

  .exercises-summary {
    gap: 30px;
    padding-left: 0;
    padding-top: 14px;
    border-top: 1px solid var(--sg-rule);
    border-left: 0;
  }

  .card-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 12px;
  }

  :global(.exercise-drawer) {
    width: min(440px, 100%) !important;
  }
}

@media (max-width: 600px) {
  .exercises-main {
    width: calc(100% - 32px);
    padding-top: 22px;
  }

  .exercises-kicker,
  .section-kicker {
    font-size: 9.5px;
  }

  .exercises-head h1 {
    font-size: 36px;
  }

  .exercises-lede {
    margin-top: 10px;
    font-size: 12.5px;
  }

  .summary-row b {
    font-size: 28px;
  }

  .index-tabs :deep(.el-tabs__header) {
    margin-bottom: 22px;
  }

  .index-tabs :deep(.el-tabs__item) {
    height: 42px;
    padding-right: 16px;
    font-size: 10.5px;
  }

  .section-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 5px;
  }

  .section-head h2 {
    font-size: 25px;
  }

  .section-count {
    align-self: flex-end;
  }

  .search-row {
    flex-wrap: wrap;
    margin-top: 15px;
  }

  .keyword-input {
    flex: 1 1 100%;
    max-width: none;
  }

  .muscle-select {
    width: 100%;
  }

  .muscle-index {
    gap: 0 14px;
    margin: 12px 0 15px;
    padding-bottom: 11px;
  }

  .muscle-chip {
    font-size: 10.5px;
  }

  .card-body {
    gap: 6px;
    padding: 9px 9px 10px;
  }

  .card-title-row {
    gap: 5px;
  }

  .card-title-row h3 {
    font-size: 12px;
  }

  .card-title-row .stamp {
    padding: 2px 4px;
    font-size: 8px;
  }

  .english-name {
    font-size: 9.5px;
  }

  .stamp {
    padding: 2px 4px;
    font-size: 8px;
  }

  .equipment-line {
    font-size: 8.5px;
  }

  .exercise-skeleton {
    height: 224px;
  }

  .sheet-state {
    padding: 30px 0 32px;
  }

  .sheet-state h2 {
    font-size: 22px;
  }

  .equipment-table th {
    padding-bottom: 8px;
  }

  .equipment-table td {
    padding: 9px 8px 9px 0;
    font-size: 9.5px;
  }

  .equipment-table th:last-child,
  .equipment-table td:last-child {
    padding-right: 0;
  }

  .col-cover {
    width: 62px;
  }

  .col-no {
    width: 45px;
  }

  .col-category,
  .col-brand,
  .col-desc {
    display: none;
  }

  .col-status {
    width: 58px;
  }

  .equipment-sub {
    display: block;
  }

  .col-name {
    width: auto;
  }

  .equipment-name {
    white-space: normal;
    line-height: 1.45;
  }

  .equipment-table :deep(.equipment-cover) {
    width: 54px;
    height: 42px;
  }

  :global(.exercise-drawer .el-drawer__header) {
    padding: 20px 18px 0;
  }

  :global(.exercise-drawer .el-drawer__body) {
    padding: 0 18px 24px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .exercise-skeleton,
  .ledger-skeleton__row {
    animation: none;
  }

  .exercise-card,
  .muscle-chip,
  .btn,
  .text-link {
    transition: none;
  }
}
</style>
