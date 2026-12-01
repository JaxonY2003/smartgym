<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import ConsolePager from '../ConsolePager.vue'
import { ElMessage } from 'element-plus'
import { adminApi, type Catalog, type CatalogItem } from '@/api/admin'
import {
  DIFFICULTY_LABELS,
  EQUIPMENT_CATEGORY_LABELS,
  NUTRITION_SOURCE_LABELS,
} from '@/constants/dictionaries'
import CatalogCoverImage from '@/components/CatalogCoverImage.vue'
import CatalogCreateDialog from '../CatalogCreateDialog.vue'
import CatalogCoverDialog from '../CatalogCoverDialog.vue'
import ExerciseSheet from './ExerciseSheet.vue'
import { askReason, textOf, useAdminList } from '../adminList'

const catalogs: { label: string; value: Catalog; kicker: string }[] = [
  { label: '动作', value: 'EXERCISES', kicker: '训练动作' },
  { label: '肌群', value: 'MUSCLES', kicker: '肌群字典' },
  { label: '器械', value: 'EQUIPMENT', kicker: '器械台账' },
  { label: '食物', value: 'FOODS', kicker: '食物库' },
]
const statusLabels: Record<string, string> = { ACTIVE: '启用', INACTIVE: '停用', MAINTENANCE: '维护中' }
/** 后台目录录入的食物来源固定是 ADMIN_MANUAL，其余来源沿用营养模块的字典 */
const foodSourceLabels: Record<string, string> = { ADMIN_MANUAL: '后台录入', ...NUTRITION_SOURCE_LABELS }
const detailLabels: Record<Catalog, string> = {
  EXERCISES: '难度', MUSCLES: '编码', EQUIPMENT: '类型', FOODS: '来源',
}

const catalog = ref<Catalog>('EXERCISES')
const keyword = ref('')
const status = ref('')
const { page, pageSize, rows, total, loading, error, load } = useAdminList((page, pageSize, signal) =>
  adminApi.catalog(catalog.value, {
    keyword: keyword.value.trim() || undefined,
    status: status.value || undefined,
    page,
    pageSize,
  }, signal))

const busy = ref(false)
const mutationError = ref('')
const createOpen = ref(false)
const coverTarget = ref<CatalogItem>()
/** 动作资料与审核共用同一个弹窗：{ id } 为编辑，{ reviewIntent } 为直接审核 */
const exerciseTarget = ref<{ id?: number; reviewIntent?: 'approve' | 'revoke' } | null>(null)

const isExercises = computed(() => catalog.value === 'EXERCISES')
const coverCatalog = computed(() => catalog.value === 'MUSCLES' ? undefined : catalog.value)
const catalogLabel = computed(() => catalogs.find((item) => item.value === catalog.value)?.label ?? '')
const catalogKicker = computed(() => catalogs.find((item) => item.value === catalog.value)?.kicker ?? '')
const statuses = computed(() => catalog.value === 'EQUIPMENT'
  ? Object.keys(statusLabels)
  : ['ACTIVE', 'INACTIVE'])
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))

onMounted(() => load())

function switchCatalog() {
  coverTarget.value = undefined
  exerciseTarget.value = null
  status.value = ''
  keyword.value = ''
  mutationError.value = ''
  return load(1)
}

function itemDetail(row: CatalogItem) {
  if (catalog.value === 'EXERCISES') return DIFFICULTY_LABELS[row.detail as keyof typeof DIFFICULTY_LABELS] ?? row.detail
  if (catalog.value === 'EQUIPMENT') return EQUIPMENT_CATEGORY_LABELS[row.detail as keyof typeof EQUIPMENT_CATEGORY_LABELS] ?? row.detail
  if (catalog.value === 'FOODS') return foodSourceLabels[row.detail] ?? (row.detail || '—')
  return row.detail || '—'
}

function statusClass(value: string) {
  if (value === 'ACTIVE') return 'stamp--ok'
  if (value === 'MAINTENANCE') return 'stamp--hold'
  return 'stamp--off'
}

function indexNo(id: number) {
  return String(id).padStart(3, '0')
}

function openCreate() {
  if (busy.value) return
  if (isExercises.value) exerciseTarget.value = {}
  else createOpen.value = true
}

function openExercise(row: CatalogItem) {
  if (busy.value) return
  exerciseTarget.value = { id: row.id }
}

function openReview(row: CatalogItem) {
  if (busy.value) return
  exerciseTarget.value = { id: row.id, reviewIntent: row.agentPlanEligible ? 'revoke' : 'approve' }
}

async function exerciseSaved() {
  mutationError.value = ''
  await load()
}

function catalogCreated() {
  createOpen.value = false
  keyword.value = ''
  status.value = ''
  mutationError.value = ''
  ElMessage.success('目录条目已新增')
  return load(1)
}

function coverSaved() {
  coverTarget.value = undefined
  return load()
}

async function changeStatus(row: CatalogItem, next: string) {
  if (busy.value || row.status === next) return
  const targetCatalog = catalog.value
  busy.value = true
  mutationError.value = ''
  try {
    const reason = await askReason(`${row.name} · ${statusLabels[next]}`)
    if (!reason) return
    await adminApi.catalogStatus(targetCatalog, row.id, next, reason)
    ElMessage.success('目录状态已更新')
    await load()
  } catch (failure) {
    mutationError.value = textOf(failure)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="sg-home sg-console console-page">
    <main class="console-main">
      <header class="console-head">
        <div class="console-head__copy">
          <p class="console-kicker">资料台账 · 管理员</p>
          <h1>公共目录</h1>
          <p class="console-lede">
            动作、肌群、器械与食物的公共资料。动作资料补齐后还要通过 Agent 编排审核，才会进入 AI 的候选筛选。
          </p>
        </div>
        <dl class="console-figures" aria-label="目录概况">
          <div class="console-figure">
            <dt>当前分类</dt>
            <dd class="console-figure__text">{{ catalogKicker }}</dd>
          </div>
          <div class="console-figure">
            <dt>收录</dt>
            <dd>{{ total }}</dd>
          </div>
          <div class="console-figure">
            <dt>本页</dt>
            <dd>{{ rows.length }}</dd>
          </div>
        </dl>
      </header>

      <el-tabs v-model="catalog" class="console-tabs" @tab-change="switchCatalog">
        <el-tab-pane v-for="item in catalogs" :key="item.value" :label="item.label" :name="item.value" />
      </el-tabs>

      <section class="console-body" :aria-label="`${catalogLabel}目录`">
        <header class="section-head">
          <div>
            <p class="section-kicker">{{ catalogKicker }}· 台账</p>
            <h2>{{ catalogLabel }}维护</h2>
          </div>
          <span class="section-count">{{ keyword || status ? `筛选出 ${total} 条` : `共 ${total} 条` }}</span>
        </header>

        <div class="console-toolbar">
          <form class="console-filters" @submit.prevent="load(1)">
            <label class="field">
              <span class="field__label">名称</span>
              <el-input v-model="keyword" class="field__input" clearable maxlength="128" placeholder="按名称筛选" aria-label="名称" />
            </label>
            <label class="field">
              <span class="field__label">状态</span>
              <el-select v-model="status" class="field__select" clearable placeholder="全部状态" aria-label="状态">
                <el-option v-for="item in statuses" :key="item" :label="statusLabels[item]" :value="item" />
              </el-select>
            </label>
            <button class="btn btn--ink" type="submit">查询</button>
          </form>
          <button class="btn btn--line" type="button" :disabled="busy" @click="openCreate">新增{{ catalogLabel }}</button>
        </div>

        <p v-if="error || mutationError" class="console-error" role="alert">{{ error || mutationError }}</p>

        <CatalogCreateDialog v-if="createOpen" :catalog="catalog" :label="catalogLabel" class="sg-sheet"
          @close="createOpen = false" @created="catalogCreated" />
        <ExerciseSheet v-if="exerciseTarget" :key="`${exerciseTarget.id ?? 'new'}-${exerciseTarget.reviewIntent ?? ''}`"
          :exercise-id="exerciseTarget.id" :review-intent="exerciseTarget.reviewIntent"
          @close="exerciseTarget = null" @saved="exerciseSaved" />
        <CatalogCoverDialog v-if="coverTarget && coverCatalog" :item="coverTarget" :catalog="coverCatalog"
          :label="catalogLabel" class="sg-sheet" @close="coverTarget = undefined" @saved="coverSaved" />

        <div v-if="loading" class="console-skeleton" aria-busy="true" aria-label="正在加载目录">
          <span v-for="n in 6" :key="n" class="console-skeleton__row"></span>
        </div>

        <div v-else-if="!rows.length" class="sheet-state">
          <p class="section-kicker">{{ keyword || status ? '没有匹配' : '目录为空' }}</p>
          <h2>{{ keyword || status ? '没有符合条件的条目。' : '这个目录还没有记录。' }}</h2>
          <p v-if="keyword || status">换一个关键词或状态再看看，也可以清除筛选回到全部条目。</p>
          <p v-else>新增{{ catalogLabel }}后，这里会出现可维护的台账行。</p>
          <button v-if="keyword || status" type="button" class="btn btn--line" @click="keyword = ''; status = ''; load(1)">清除筛选</button>
        </div>

        <div v-else class="ledger-scroll">
          <table class="ledger">
            <thead>
              <tr>
                <th v-if="coverCatalog" class="col-cover" scope="col">封面</th>
                <th class="col-no" scope="col">编号</th>
                <th class="col-name" scope="col">名称</th>
                <th class="col-detail" scope="col">{{ detailLabels[catalog] }}</th>
                <th class="col-status" scope="col">状态</th>
                <th v-if="isExercises" class="col-review" scope="col">AI 编排审核</th>
                <th class="col-ops" scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in rows" :key="row.id">
                <td v-if="coverCatalog" class="col-cover">
                  <CatalogCoverImage :catalog="coverCatalog" :item-id="row.id" :name="row.name"
                    :cover-asset-id="row.coverAssetId" :cover-url="row.coverUrl"
                    :cover-url-expires-at="row.coverUrlExpiresAt" presentation="card" />
                </td>
                <td class="col-no"><span class="ledger-no">{{ indexNo(row.id) }}</span></td>
                <td class="col-name"><span class="ledger-name">{{ row.name }}</span></td>
                <td class="col-detail">{{ itemDetail(row) }}</td>
                <td class="col-status">
                  <span class="stamp" :class="statusClass(row.status)">{{ statusLabels[row.status] ?? row.status }}</span>
                </td>
                <td v-if="isExercises" class="col-review">
                  <span class="stamp" :class="row.agentPlanEligible ? 'stamp--ok' : 'stamp--wait'">
                    {{ row.agentPlanEligible ? '已审核' : '未审核' }}
                  </span>
                </td>
                <td class="col-ops">
                  <div class="ops">
                    <button v-if="coverCatalog" type="button" class="text-link" :disabled="busy" @click="coverTarget = row">
                      {{ row.coverAssetId ? '管理封面' : '上传封面' }}
                    </button>
                    <template v-if="isExercises">
                      <button type="button" class="text-link" :disabled="busy" @click="openExercise(row)">编辑资料</button>
                      <button type="button" class="text-link"
                        :class="row.agentPlanEligible ? 'text-link--hold' : 'text-link--ok'"
                        :disabled="busy" @click="openReview(row)">
                        {{ row.agentPlanEligible ? '撤销审核' : '审核通过' }}
                      </button>
                    </template>
                    <button v-for="next in statuses.filter((item) => item !== row.status)" :key="next" type="button"
                      class="text-link" :class="next === 'INACTIVE' ? 'text-link--danger' : ''" :disabled="busy"
                      @click="changeStatus(row, next)">
                      {{ next === 'MAINTENANCE' ? '设为维护中' : statusLabels[next] }}
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <ConsolePager v-if="!loading && rows.length" :page="page" :page-count="pageCount" @change="load" />
      </section>
    </main>
  </div>
</template>

<style scoped>
/* 通用纸面样式见 styles/console.css，这里只放本页的列宽与封面尺寸 */

.col-cover {
  width: 96px;
}

.col-no {
  width: 64px;
}

.col-name {
  width: 26%;
}

.col-detail {
  width: 108px;
  color: var(--sg-ink-2);
  font-size: 11px;
}

.col-status {
  width: 92px;
}

.col-review {
  width: 108px;
}

.col-ops {
  width: 300px;
}

.ledger :deep(.equipment-cover) {
  width: 68px;
  height: 50px;
  border: 1px solid var(--sg-rule);
  border-radius: 1px;
  background: var(--sg-paper);
}

.ledger :deep(.cover-placeholder) {
  padding: 0 2px;
  color: var(--sg-ink-3);
  font-size: 9px;
  line-height: 1.3;
  text-align: center;
}

@media (max-width: 1100px) {
  .col-ops {
    width: 240px;
  }
}

@media (max-width: 900px) {
  .col-cover,
  .col-detail {
    display: none;
  }

  .ledger {
    min-width: 520px;
  }

  .col-name {
    width: 34%;
  }

  .col-review {
    width: 92px;
  }

  .col-ops {
    width: auto;
  }
}

@media (max-width: 640px) {
  .col-no {
    width: 52px;
  }
}
</style>
