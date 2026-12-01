<script setup lang="ts">
// 归档：改版前的后台「公共目录」页（Element Plus 表格 + 弹窗）。
// 现行页面见 views/admin/catalog/index.vue，本文件不注册路由、不参与构建。
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi, type Catalog, type CatalogItem } from '@/api/admin'
import CatalogCreateDialog from './CatalogCreateDialog.vue'
import CatalogCoverDialog from './CatalogCoverDialog.vue'
import CatalogExerciseDialog from './CatalogExerciseDialog.vue'
import CatalogCoverImage from '@/components/CatalogCoverImage.vue'
import { askReason, textOf, useAdminList } from './adminList'

const catalogs: { label: string; value: Catalog }[] = [
  { label: '动作', value: 'EXERCISES' }, { label: '肌群', value: 'MUSCLES' },
  { label: '器械', value: 'EQUIPMENT' }, { label: '食物', value: 'FOODS' },
]
const catalog = ref<Catalog>('EXERCISES')
const status = ref('')
const keyword = ref('')
const statusLabels: Record<string, string> = { ACTIVE: '启用', INACTIVE: '停用', MAINTENANCE: '维护中' }
const statuses = computed(() => catalog.value === 'EQUIPMENT' ? Object.keys(statusLabels) : ['ACTIVE', 'INACTIVE'])
const { page, pageSize, rows, total, loading, error, load } = useAdminList((page, pageSize, signal) =>
  adminApi.catalog(catalog.value, { keyword: keyword.value.trim() || undefined, status: status.value || undefined, page, pageSize }, signal))
const busy = ref(false)
const createOpen = ref(false)
const coverTarget = ref<CatalogItem>()
const coverCatalog = computed(() => catalog.value === 'MUSCLES' ? undefined : catalog.value)
const exerciseTarget = ref<{ id?: number; reviewIntent?: 'approve' | 'revoke' } | null>(null)
const actionWidth = computed(() => catalog.value === 'EXERCISES' ? 430 : coverCatalog.value ? 320 : 230)

function openCreate() {
  if (catalog.value === 'EXERCISES') exerciseTarget.value = {}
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

function coverSaved() {
  coverTarget.value = undefined
  return load()
}
const catalogLabel = computed(() => catalogs.find((item) => item.value === catalog.value)?.label ?? '')
const mutationError = ref('')

onMounted(() => load())

function switchCatalog() {
  coverTarget.value = undefined
  exerciseTarget.value = null
  status.value = ''
  keyword.value = ''
  mutationError.value = ''
  return load(1)
}

function catalogCreated() {
  createOpen.value = false
  keyword.value = ''
  status.value = ''
  mutationError.value = ''
  ElMessage.success('目录条目已新增')
  return load(1)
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
  <section class="admin-page" aria-label="公共目录">
    <h1>公共目录</h1>
    <el-tabs v-model="catalog" @tab-change="switchCatalog">
      <el-tab-pane v-for="item in catalogs" :key="item.value" :label="item.label" :name="item.value" />
    </el-tabs>
    <el-form inline class="admin-filters" @submit.prevent="load(1)">
      <el-form-item label="名称"><el-input v-model="keyword" clearable maxlength="128" /></el-form-item>
      <el-form-item label="状态"><el-select v-model="status" clearable placeholder="全部状态">
        <el-option v-for="item in statuses" :key="item" :label="statusLabels[item]" :value="item" />
      </el-select></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询</el-button></el-form-item>
      <el-form-item><el-button type="primary" plain :disabled="busy" @click="openCreate">新增{{ catalogLabel }}</el-button></el-form-item>
    </el-form>
    <CatalogCreateDialog v-if="createOpen" :catalog="catalog" :label="catalogLabel" @close="createOpen = false" @created="catalogCreated" />
    <CatalogExerciseDialog v-if="exerciseTarget" :key="`${exerciseTarget.id ?? 'new'}-${exerciseTarget.reviewIntent ?? ''}`"
      :exercise-id="exerciseTarget.id" :review-intent="exerciseTarget.reviewIntent"
      @close="exerciseTarget = null" @saved="exerciseSaved" />
    <CatalogCoverDialog v-if="coverTarget && coverCatalog" :item="coverTarget" :catalog="coverCatalog" :label="catalogLabel" @close="coverTarget = undefined" @saved="coverSaved" />
    <el-alert v-if="error || mutationError" :title="error || mutationError" type="error" :closable="false" />
    <el-table v-loading="loading" :data="rows" row-key="id" empty-text="没有匹配的目录条目">
      <el-table-column v-if="coverCatalog" label="封面" width="116"><template #default="{ row }">
        <CatalogCoverImage :catalog="coverCatalog" :item-id="row.id" :name="row.name" :cover-asset-id="row.coverAssetId" :cover-url="row.coverUrl" :cover-url-expires-at="row.coverUrlExpiresAt" />
      </template></el-table-column>
      <el-table-column prop="id" label="ID" width="90" /><el-table-column prop="name" label="名称" min-width="170" />
      <el-table-column prop="detail" :label="{ EXERCISES: '难度', MUSCLES: '编码', EQUIPMENT: '类型', FOODS: '来源' }[catalog]" min-width="140" />
      <el-table-column label="状态" width="130"><template #default="{ row }">{{ statusLabels[row.status] ?? row.status }}</template></el-table-column>
      <el-table-column v-if="catalog === 'EXERCISES'" label="AI 编排审核" width="120"><template #default="{ row }">
        <el-tag :type="row.agentPlanEligible ? 'success' : 'info'">{{ row.agentPlanEligible ? '已审核' : '未审核' }}</el-tag>
      </template></el-table-column>
      <el-table-column label="操作" :width="actionWidth"><template #default="{ row }">
        <el-button v-if="coverCatalog" link type="primary" :disabled="busy" @click="coverTarget = row">{{ row.coverAssetId ? '管理封面' : '上传封面' }}</el-button>
        <template v-if="catalog === 'EXERCISES'">
          <el-button link type="primary" :disabled="busy" @click="openExercise(row)">编辑资料</el-button>
          <el-button link :type="row.agentPlanEligible ? 'warning' : 'success'" :disabled="busy" @click="openReview(row)">
            {{ row.agentPlanEligible ? '撤销审核' : '审核通过' }}
          </el-button>
        </template>
        <el-button v-for="next in statuses.filter((item) => item !== row.status)" :key="next" link :type="next === 'INACTIVE' ? 'danger' : 'primary'" :disabled="busy" @click="changeStatus(row, next)">
          {{ next === 'MAINTENANCE' ? '设为维护中' : statusLabels[next] }}
        </el-button>
      </template></el-table-column>
    </el-table>
    <el-pagination v-if="total > pageSize" :current-page="page" :page-size="pageSize" :total="total" layout="prev, pager, next, total" @current-change="load" />
  </section>
</template>
