<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import * as nutritionApi from '@/api/nutrition'
import {
  GOAL_LABELS,
  MEAL_TYPE_LABELS,
  PLAN_STATUS_LABELS,
  toOptions,
} from '@/constants/dictionaries'
import { formatDate } from '@/utils/datetime'
import type { Food, MealType } from '@/types/api/nutrition'
import type { FitnessGoal } from '@/types/api/member'
import type { MealPlan } from '@/types/api/meal-plan'
import { mealsOf } from '@/types/api/meal-plan'

function two(value: number) {
  return String(value).padStart(2, '0')
}

function localDateKey(date: Date) {
  return `${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())}`
}

function dateParts(iso: string) {
  const date = new Date(`${iso}T00:00:00`)
  if (Number.isNaN(date.getTime())) return { day: '—', month: '—' }
  return { day: two(date.getDate()), month: `${date.getMonth() + 1} 月` }
}

/* ==================== 列表 ==================== */

const plans = ref<MealPlan[]>([])
const listLoading = ref(false)
const listError = ref(false)
let listRequestVersion = 0

async function loadPlans() {
  const requestVersion = ++listRequestVersion
  listLoading.value = true
  listError.value = false
  try {
    const data = await nutritionApi.getMealPlans({ page: 1, pageSize: 20 })
    if (requestVersion !== listRequestVersion) return
    plans.value = data.items
  } catch {
    if (requestVersion !== listRequestVersion) return
    plans.value = []
    listError.value = true
  } finally {
    if (requestVersion === listRequestVersion) listLoading.value = false
  }
}

const activateVisible = ref(false)
const activateTarget = ref<MealPlan | null>(null)
const activating = ref(false)

function handleActivate(plan: MealPlan) {
  activateTarget.value = plan
  activateVisible.value = true
}

async function confirmActivate() {
  if (!activateTarget.value) return
  activating.value = true
  try {
    await nutritionApi.activateMealPlan(activateTarget.value.id)
    ElMessage.success('计划已激活')
    activateVisible.value = false
    activateTarget.value = null
    await loadPlans()
  } catch {
    // 拦截器已提示
  } finally {
    activating.value = false
  }
}

async function handleArchive(plan: MealPlan) {
  try {
    await nutritionApi.patchMealPlan(plan.id, { status: 'ARCHIVED' })
    ElMessage.success('计划已归档')
    await loadPlans()
  } catch {
    // 拦截器已提示
  }
}

/* ==================== 展开详情 / 替换 ==================== */

const expandedIds = ref<number[]>([])
const detailCache = ref<Record<number, MealPlan>>({})
const detailLoadingIds = ref<number[]>([])

function isExpanded(id: number) {
  return expandedIds.value.includes(id)
}

function planMeals(plan: MealPlan) {
  return mealsOf(detailCache.value[plan.id] ?? plan)
}

function planMealCount(plan: MealPlan) {
  return planMeals(plan).length
}

function mealCalories(meal: ReturnType<typeof mealsOf>[number]) {
  return Math.round(meal.estimatedNutrition?.calories ?? 0)
}

function planCalories(plan: MealPlan) {
  const detailed = detailCache.value[plan.id]
  if (detailed?.totalNutrition?.calories != null) return Math.round(detailed.totalNutrition.calories)
  return Math.round(planMeals(plan).reduce((sum, meal) => sum + mealCalories(meal), 0))
}

function planDate(plan: MealPlan) {
  return dateParts(plan.date)
}

function statusLabel(status: string) {
  return PLAN_STATUS_LABELS[status] ?? status
}

function statusClass(status: string) {
  return `status-${status.toLowerCase()}`
}

function goalLabel(goal: MealPlan['goal']) {
  return goal ? GOAL_LABELS[goal] ?? goal : '—'
}

function sourceLabel(source?: MealPlan['source']) {
  if (source === 'AGENT') return 'AI 生成'
  if (source === 'MANUAL') return '手动创建'
  if (source === 'SMARTGYM_SEED') return '系统预置'
  return '—'
}

async function toggleExpand(plan: MealPlan) {
  if (isExpanded(plan.id)) {
    expandedIds.value = expandedIds.value.filter((id) => id !== plan.id)
    return
  }
  expandedIds.value = [...expandedIds.value, plan.id]
  if (detailCache.value[plan.id]) return
  detailLoadingIds.value = [...detailLoadingIds.value, plan.id]
  try {
    detailCache.value[plan.id] = await nutritionApi.getMealPlan(plan.id)
  } catch {
    // 展开失败时保留列表数据，不打断计划浏览。
  } finally {
    detailLoadingIds.value = detailLoadingIds.value.filter((id) => id !== plan.id)
  }
}

const replaceVisible = ref(false)
const replaceSaving = ref(false)
const replacePlanId = ref(0)
const replaceItemName = ref('')
const replaceFormRef = ref<FormInstance>()

const replaceForm = reactive({
  itemId: 0,
  replacementFoodId: undefined as number | undefined,
  reason: '',
})

const replaceRules: FormRules = {
  replacementFoodId: [{ required: true, message: '请选择替换食物', trigger: 'change' }],
}

const replaceFoodOptions = ref<Food[]>([])
const replaceSearching = ref(false)

async function searchReplaceFoods(keyword: string) {
  replaceSearching.value = true
  try {
    const data = await nutritionApi.getFoods({ keyword: keyword || undefined, page: 1, pageSize: 20 })
    replaceFoodOptions.value = data.items
  } catch {
    replaceFoodOptions.value = []
  } finally {
    replaceSearching.value = false
  }
}

function openReplace(plan: MealPlan, itemId: number, foodName: string) {
  replacePlanId.value = plan.id
  replaceForm.itemId = itemId
  replaceForm.replacementFoodId = undefined
  replaceForm.reason = ''
  replaceItemName.value = foodName
  searchReplaceFoods('')
  replaceVisible.value = true
}

async function submitReplace() {
  const valid = await replaceFormRef.value?.validate().catch(() => false)
  if (!valid) return
  replaceSaving.value = true
  try {
    const updated = await nutritionApi.replaceMealPlanItem(replacePlanId.value, {
      itemId: replaceForm.itemId,
      replacementFoodId: replaceForm.replacementFoodId!,
      reason: replaceForm.reason || undefined,
    })
    ElMessage.success('食物已替换，营养总量已重算')
    detailCache.value[updated.id] = updated
    replaceVisible.value = false
    await loadPlans()
  } catch {
    // 拦截器已提示（含过敏原拦截）
  } finally {
    replaceSaving.value = false
  }
}

/* ==================== 创建计划 ==================== */

const createVisible = ref(false)
const createSaving = ref(false)
const createFormRef = ref<FormInstance>()

const createForm = reactive({
  name: '',
  date: localDateKey(new Date()),
  goal: 'FAT_LOSS' as FitnessGoal,
  meals: [] as {
    mealType: MealType
    time: string
    items: { foodId: number | undefined; foodName: string; amount: number; unit: string }[]
  }[],
})

const createRules: FormRules = {
  name: [
    { required: true, message: '请输入计划名称', trigger: 'blur' },
    { min: 2, max: 50, message: '名称为 2～50 个字符', trigger: 'blur' },
  ],
  date: [{ required: true, message: '请选择日期', trigger: 'change' }],
}

const goalOptions = toOptions(GOAL_LABELS)
const mealTypeOptions = toOptions(MEAL_TYPE_LABELS)

const createFoodOptions = ref<Food[]>([])
const createSearching = ref(false)

async function searchCreateFoods(keyword: string) {
  createSearching.value = true
  try {
    const data = await nutritionApi.getFoods({ keyword: keyword || undefined, page: 1, pageSize: 20 })
    createFoodOptions.value = data.items
  } catch {
    createFoodOptions.value = []
  } finally {
    createSearching.value = false
  }
}

function addMeal() {
  createForm.meals.push({ mealType: 'BREAKFAST', time: '08:00', items: [] })
}

function removeMeal(index: number) {
  createForm.meals.splice(index, 1)
}

function addMealItem(meal: (typeof createForm.meals)[number]) {
  meal.items.push({ foodId: undefined, foodName: '', amount: 100, unit: 'g' })
}

function removeMealItem(meal: (typeof createForm.meals)[number], index: number) {
  meal.items.splice(index, 1)
}

function onCreateFoodSelect(meal: (typeof createForm.meals)[number], index: number, foodId: number | undefined) {
  const food = createFoodOptions.value.find((item) => item.id === foodId)
  const item = meal.items[index]
  if (food && item) {
    item.foodName = food.name
    item.unit = food.defaultServingUnit
  }
}

function openCreate() {
  Object.assign(createForm, {
    name: '',
    date: localDateKey(new Date()),
    goal: 'FAT_LOSS',
    meals: [],
  })
  searchCreateFoods('')
  createVisible.value = true
}

const createValid = () =>
  createForm.meals.length > 0 &&
  createForm.meals.every((meal) => meal.items.length > 0 && meal.items.every((item) => item.foodId && item.amount > 0))

async function submitCreate() {
  const valid = await createFormRef.value?.validate().catch(() => false)
  if (!valid) return
  if (!createValid()) {
    ElMessage.warning('请为每个餐次至少安排一个有效食物')
    return
  }
  createSaving.value = true
  try {
    await nutritionApi.createMealPlan({
      name: createForm.name,
      date: createForm.date,
      goal: createForm.goal,
      meals: createForm.meals.map((meal) => ({
        mealType: meal.mealType,
        time: meal.time,
        items: meal.items.map((item) => ({ foodId: item.foodId!, amount: item.amount, unit: item.unit })),
      })),
      assumptions: ['食物份量按默认份量估算'],
    })
    ElMessage.success('饮食计划已创建')
    createVisible.value = false
    await loadPlans()
  } catch {
    // 拦截器已提示
  } finally {
    createSaving.value = false
  }
}

onMounted(() => {
  void loadPlans()
})
</script>

<template>
  <div class="meal-plan-module">
    <header class="plan-head">
      <div>
        <p class="section-kicker">饮食计划</p>
        <h2>哪几天已经安排好了</h2>
        <p class="plan-lede">给特定日期排一张菜单；激活后，当天的饮食就有据可依。</p>
      </div>
      <button type="button" class="btn btn--ink" @click="openCreate">新建计划</button>
    </header>

    <div v-if="listLoading" class="plan-skeleton" aria-busy="true" aria-label="正在加载饮食计划">
      <div v-for="n in 3" :key="n" class="plan-skeleton__row">
        <span class="skeleton-line skeleton-line--date"></span>
        <span class="skeleton-line skeleton-line--wide"></span>
      </div>
    </div>

    <div v-else-if="listError" class="plan-state" role="alert">
      <p class="section-kicker">连接中断</p>
      <h3>饮食计划暂时没有加载出来。</h3>
      <p>检查网络后重试；已经激活的计划不会受影响。</p>
      <button type="button" class="btn btn--ink btn--small" @click="loadPlans">重新加载</button>
    </div>

    <div v-else-if="plans.length === 0" class="plan-state plan-state--empty">
      <p class="section-kicker">还没有计划</p>
      <h3>先为某一天排一张菜单。</h3>
      <p>手动安排，或让 AI 助理根据训练日和营养目标生成一份。</p>
      <button type="button" class="btn btn--ink btn--small" @click="openCreate">新建计划</button>
    </div>

    <div v-else class="plan-list">
      <article v-for="plan in plans" :key="plan.id" class="plan-row">
        <div class="plan-date">
          <span class="plan-date__day">{{ planDate(plan).day }}</span>
          <span class="plan-date__month">{{ planDate(plan).month }}</span>
          <span class="plan-date__year">{{ plan.date.slice(0, 4) }}</span>
        </div>

        <div class="plan-body">
          <header class="plan-title-row">
            <span class="status-stamp" :class="statusClass(plan.status)">{{ statusLabel(plan.status) }}</span>
            <h3>{{ plan.name }}</h3>
            <span class="plan-id">#{{ plan.id }}</span>
          </header>

          <div class="plan-meta">
            <span>{{ formatDate(plan.date) }}</span>
            <span>{{ goalLabel(plan.goal) }}</span>
            <span>{{ planMealCount(plan) }} 餐</span>
            <span v-if="planCalories(plan)">{{ planCalories(plan) }} kcal</span>
            <span>{{ sourceLabel(plan.source) }}</span>
          </div>

          <div class="plan-actions">
            <button type="button" class="text-link" @click="toggleExpand(plan)">
              {{ isExpanded(plan.id) ? '收起菜单' : '查看菜单' }}
            </button>
            <button
              v-if="plan.status !== 'ACTIVE'"
              type="button"
              class="btn btn--line btn--small"
              @click="handleActivate(plan)"
            >激活</button>
            <button
              v-else
              type="button"
              class="btn btn--quiet btn--small"
              @click="handleArchive(plan)"
            >归档</button>
          </div>

          <div v-if="isExpanded(plan.id)" class="plan-detail">
            <div v-if="detailLoadingIds.includes(plan.id)" class="plan-detail-loading">
              正在打开菜单…
            </div>

            <template v-else-if="planMeals(plan).length">
              <section v-for="meal in planMeals(plan)" :key="`${meal.mealType}-${meal.time}`" class="menu-meal">
                <header class="menu-meal-head">
                  <div>
                    <h4>{{ MEAL_TYPE_LABELS[meal.mealType] }}</h4>
                    <span>{{ meal.time }}</span>
                  </div>
                  <b v-if="mealCalories(meal)">{{ mealCalories(meal) }} <small>kcal</small></b>
                </header>

                <div class="menu-items">
                  <div v-for="item in meal.items" :key="item.id ?? `${item.foodId}-${item.amount}`" class="menu-item">
                    <span class="menu-item__name">{{ item.foodName ?? item.foodNameSnapshot ?? `食物 #${item.foodId}` }}</span>
                    <span class="menu-item__portion">{{ item.amount }}{{ item.unit }}</span>
                    <button
                      v-if="item.id"
                      type="button"
                      class="text-link menu-item__replace"
                      @click="openReplace(plan, item.id, item.foodName ?? item.foodNameSnapshot ?? `食物 #${item.foodId}`)"
                    >替换</button>
                  </div>
                </div>
              </section>

              <div v-if="(detailCache[plan.id] ?? plan).assumptions?.length" class="plan-assumptions">
                <span class="section-kicker">计划假设</span>
                <p v-for="(assumption, index) in (detailCache[plan.id] ?? plan).assumptions" :key="index">{{ assumption }}</p>
              </div>
            </template>

            <p v-else class="plan-detail-empty">这份计划还没有餐次。可以替换食物，或重新生成一份。</p>
          </div>
        </div>
      </article>
    </div>

    <!-- 激活计划 -->
    <el-dialog
      v-model="activateVisible"
      class="nutrition-dialog"
      width="460px"
      :close-on-click-modal="false"
    >
      <template #header>
        <div class="dialog-head">
          <p class="section-kicker">切换现行菜单</p>
          <h2>激活这份计划？</h2>
          <p>{{ activateTarget?.name }}</p>
        </div>
      </template>

      <div class="activate-body">
        <p>激活后，{{ formatDate(activateTarget?.date ?? '') }} 的饮食会以这份菜单为准；其他进行中的计划将转入历史。</p>
        <dl>
          <div>
            <dt>日期</dt>
            <dd>{{ activateTarget ? formatDate(activateTarget.date) : '—' }}</dd>
          </div>
          <div>
            <dt>餐次</dt>
            <dd>{{ activateTarget ? planMealCount(activateTarget) : 0 }} 餐</dd>
          </div>
          <div>
            <dt>来源</dt>
            <dd>{{ sourceLabel(activateTarget?.source) }}</dd>
          </div>
        </dl>
      </div>

      <template #footer>
        <div class="dialog-footer">
          <button type="button" class="btn btn--quiet" @click="activateVisible = false">取消</button>
          <button type="button" class="btn btn--ink" :disabled="activating" @click="confirmActivate">
            {{ activating ? '正在激活…' : '确认激活' }}
          </button>
        </div>
      </template>
    </el-dialog>

    <!-- 替换食物 -->
    <el-dialog
      v-model="replaceVisible"
      class="nutrition-dialog"
      width="480px"
      :close-on-click-modal="false"
    >
      <template #header>
        <div class="dialog-head">
          <p class="section-kicker">调整菜单</p>
          <h2>替换食物</h2>
          <p>将替换「{{ replaceItemName }}」。服务端会重新计算整份计划营养，并执行过敏原检查。</p>
        </div>
      </template>

      <el-form ref="replaceFormRef" :model="replaceForm" :rules="replaceRules" label-position="top">
        <el-form-item label="替换为" prop="replacementFoodId">
          <el-select
            v-model="replaceForm.replacementFoodId"
            filterable
            remote
            :remote-method="searchReplaceFoods"
            :loading="replaceSearching"
            placeholder="搜索食物"
            class="dialog-control"
            aria-label="替换食物"
          >
            <el-option v-for="food in replaceFoodOptions" :key="food.id" :label="food.name" :value="food.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="替换原因（选填）">
          <el-input v-model="replaceForm.reason" maxlength="100" placeholder="如：不含花生且蛋白质接近" />
        </el-form-item>
      </el-form>

      <template #footer>
        <div class="dialog-footer">
          <button type="button" class="btn btn--quiet" @click="replaceVisible = false">取消</button>
          <button type="button" class="btn btn--ink" :disabled="replaceSaving" @click="submitReplace">
            {{ replaceSaving ? '正在替换…' : '确认替换' }}
          </button>
        </div>
      </template>
    </el-dialog>

    <!-- 新建计划 -->
    <el-dialog
      v-model="createVisible"
      class="nutrition-dialog"
      width="720px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <template #header>
        <div class="dialog-head">
          <p class="section-kicker">菜单起草</p>
          <h2>新建饮食计划</h2>
          <p>先定日期与目标，再把每个餐次安排到具体食物。</p>
        </div>
      </template>

      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-position="top">
        <div class="create-basics">
          <el-form-item label="计划名称" prop="name">
            <el-input v-model="createForm.name" maxlength="50" placeholder="如：减脂训练日饮食计划" />
          </el-form-item>
          <el-form-item label="日期" prop="date">
            <el-date-picker
              v-model="createForm.date"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="选择日期"
              class="dialog-control"
              aria-label="计划日期"
            />
          </el-form-item>
          <el-form-item label="目标">
            <el-select v-model="createForm.goal" class="dialog-control" aria-label="计划目标">
              <el-option v-for="option in goalOptions" :key="option.value" :label="option.label" :value="option.value" />
            </el-select>
          </el-form-item>
        </div>

        <div class="create-meals-head">
          <span class="section-kicker">餐次安排</span>
          <button type="button" class="text-link" @click="addMeal">添加餐次</button>
        </div>

        <div v-for="(meal, mealIndex) in createForm.meals" :key="mealIndex" class="create-meal">
          <div class="create-meal-head">
            <el-select v-model="meal.mealType" size="small" class="create-meal-type" aria-label="餐次">
              <el-option v-for="option in mealTypeOptions" :key="option.value" :label="option.label" :value="option.value" />
            </el-select>
            <el-time-select
              v-model="meal.time"
              start="06:00"
              end="22:00"
              step="00:30"
              size="small"
              placeholder="时间"
              class="create-meal-time"
              aria-label="餐次时间"
            />
            <div class="create-meal-actions">
              <button type="button" class="text-link" @click="addMealItem(meal)">添加食物</button>
              <button type="button" class="text-link text-link--danger" @click="removeMeal(mealIndex)">删除餐次</button>
            </div>
          </div>

          <div v-for="(item, itemIndex) in meal.items" :key="itemIndex" class="create-item-row">
            <el-select
              :model-value="item.foodId"
              filterable
              remote
              :remote-method="searchCreateFoods"
              :loading="createSearching"
              placeholder="搜索食物"
              size="small"
              class="create-food-select"
              aria-label="食物"
              @change="(value: number | undefined) => { item.foodId = value; onCreateFoodSelect(meal, itemIndex, value) }"
            >
              <el-option v-for="food in createFoodOptions" :key="food.id" :label="food.name" :value="food.id" />
            </el-select>
            <el-input-number v-model="item.amount" :min="1" :max="2000" size="small" controls-position="right" class="create-amount" aria-label="份量" />
            <el-input v-model="item.unit" size="small" class="create-unit" aria-label="单位" />
            <button type="button" class="row-remove" @click="removeMealItem(meal, itemIndex)">移除</button>
          </div>

          <p v-if="meal.items.length === 0" class="create-empty">还没有安排食物。</p>
        </div>

        <p v-if="createForm.meals.length === 0" class="create-no-meals">先添加一个餐次，再为它选择食物。</p>
      </el-form>

      <template #footer>
        <div class="dialog-footer">
          <button type="button" class="btn btn--quiet" @click="createVisible = false">取消</button>
          <button type="button" class="btn btn--ink" :disabled="createSaving || !createValid()" @click="submitCreate">
            {{ createSaving ? '正在创建…' : '创建计划' }}
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.meal-plan-module {
  color: var(--sg-ink);
}

.plan-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  padding-bottom: 22px;
  border-bottom: 2px solid var(--sg-ink);
}

.plan-head h2 {
  margin: 0;
  font-size: clamp(25px, 3vw, 32px);
  font-weight: 600;
  letter-spacing: -0.04em;
  line-height: 1.1;
}

.plan-head .section-kicker {
  margin-bottom: 7px;
}

.plan-lede {
  max-width: 520px;
  margin: 9px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.7;
}

.plan-head > .btn {
  flex: none;
}

.plan-list {
  border-bottom: 1px solid var(--sg-rule);
}

.plan-row {
  display: grid;
  grid-template-columns: 90px minmax(0, 1fr);
  gap: 22px;
  padding: 18px 0 19px;
  border-bottom: 1px solid var(--sg-rule);
}

.plan-date {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding-top: 1px;
}

.plan-date__day {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 35px;
  font-weight: 500;
  line-height: 0.9;
}

.plan-date__month {
  color: var(--sg-ink-2);
  font-size: 10px;
}

.plan-date__year {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 9px;
  font-variant-numeric: tabular-nums;
}

.plan-body {
  min-width: 0;
}

.plan-title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 11px;
}

.plan-title-row h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: -0.02em;
}

.plan-id {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.status-stamp {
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

.status-active {
  color: var(--sg-positive);
}

.status-draft {
  color: var(--sg-signal);
}

.status-archived {
  color: var(--sg-ink-3);
}

.plan-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 5px 13px;
  margin-top: 7px;
  color: var(--sg-ink-3);
  font-size: 9.5px;
  font-variant-numeric: tabular-nums;
}

.plan-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
}

.plan-actions .btn {
  order: 2;
}

.plan-actions .text-link {
  order: 1;
}

.plan-detail {
  margin-top: 13px;
  padding-top: 12px;
  border-top: 1px solid var(--sg-rule);
}

.plan-detail-loading,
.plan-detail-empty {
  margin: 0;
  padding: 4px 0 7px;
  color: var(--sg-ink-3);
  font-size: 10px;
}

.menu-meal {
  padding: 5px 0 8px;
}

.menu-meal-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 14px;
  padding-bottom: 5px;
  border-bottom: 1px solid var(--sg-rule);
}

.menu-meal-head > div {
  display: flex;
  align-items: baseline;
  gap: 9px;
}

.menu-meal-head h4 {
  margin: 0;
  font-size: 12px;
  font-weight: 600;
}

.menu-meal-head span {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
}

.menu-meal-head b {
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 14px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}

.menu-meal-head b small {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-body);
  font-size: 8.5px;
  font-weight: 400;
}

.menu-items {
  display: flex;
  flex-direction: column;
}

.menu-item {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 6px 0;
  border-bottom: 1px solid var(--sg-rule);
  font-size: 10.5px;
}

.menu-item__name {
  min-width: 0;
  color: var(--sg-ink-2);
}

.menu-item__portion {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 10px;
  font-variant-numeric: tabular-nums;
}

.menu-item__replace {
  margin-left: auto;
  font-size: 9.5px;
}

.plan-assumptions {
  padding: 9px 0 2px;
}

.plan-assumptions .section-kicker {
  margin-bottom: 4px;
}

.plan-assumptions p {
  margin: 2px 0;
  color: var(--sg-ink-3);
  font-size: 9.5px;
  line-height: 1.6;
}

/* ==================== 状态 ==================== */

.plan-state {
  padding: 34px 0 36px;
  border-bottom: 1px solid var(--sg-rule);
}

.plan-state h3 {
  margin: 0;
  font-size: 23px;
  font-weight: 600;
  letter-spacing: -0.035em;
}

.plan-state > p:not(.section-kicker) {
  max-width: 500px;
  margin: 9px 0 0;
  color: var(--sg-ink-3);
  font-size: 11px;
  line-height: 1.75;
}

.plan-state .btn {
  margin-top: 15px;
}

.plan-skeleton {
  padding-top: 3px;
}

.plan-skeleton__row {
  display: flex;
  align-items: flex-start;
  gap: 24px;
  padding: 21px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.skeleton-line {
  display: block;
  height: 10px;
  background: var(--sg-rule);
  opacity: 0.55;
  animation: skeleton-pulse 1.4s ease-in-out infinite;
}

.skeleton-line--date {
  width: 45px;
  height: 28px;
}

.skeleton-line--wide {
  width: 42%;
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

.text-link--danger {
  color: var(--sg-signal);
}

/* ==================== 弹层表单 ==================== */

.meal-plan-module :deep(.el-form-item) {
  margin-bottom: 16px;
}

.meal-plan-module :deep(.el-form-item__label) {
  padding-bottom: 5px;
  color: var(--sg-ink-2);
  font-size: 10.5px;
  line-height: 1.4;
}

.meal-plan-module :deep(.el-input__wrapper),
.meal-plan-module :deep(.el-select__wrapper),
.meal-plan-module :deep(.el-input-number .el-input__wrapper),
.meal-plan-module :deep(.el-textarea__inner) {
  min-height: 34px;
  border-radius: 1px;
  background: var(--sg-surface);
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

.meal-plan-module :deep(.el-input__wrapper.is-focus),
.meal-plan-module :deep(.el-select__wrapper.is-focused),
.meal-plan-module :deep(.el-input-number .el-input__wrapper.is-focus),
.meal-plan-module :deep(.el-textarea__inner:focus) {
  box-shadow: 0 0 0 1px var(--sg-ink) inset;
}

.meal-plan-module :deep(.el-input__inner),
.meal-plan-module :deep(.el-textarea__inner) {
  color: var(--sg-ink);
  font-size: 12px;
}

.meal-plan-module :deep(.el-input-number .el-input__inner) {
  font-variant-numeric: tabular-nums;
}

.meal-plan-module :deep(.el-form-item__error) {
  color: var(--sg-signal);
  font-size: 10px;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

:deep(.dialog-control) {
  width: 100%;
}

.activate-body > p {
  margin: 16px 0 0;
  color: var(--sg-ink-2);
  font-size: 11.5px;
  line-height: 1.8;
}

.activate-body dl {
  margin: 17px 0 0;
  border-top: 1px solid var(--sg-rule-strong);
}

.activate-body dl > div {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 18px;
  padding: 8px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.activate-body dt {
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.activate-body dd {
  margin: 0;
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
}

.create-basics {
  display: grid;
  grid-template-columns: 1.4fr 0.8fr 0.8fr;
  gap: 0 16px;
}

.create-meals-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  margin: 4px 0 9px;
  padding-top: 13px;
  border-top: 1px solid var(--sg-rule-strong);
}

.create-meals-head .section-kicker {
  margin: 0;
}

.create-meal {
  margin-bottom: 10px;
  padding: 10px 11px;
  border: 1px solid var(--sg-rule);
  background: var(--sg-surface);
}

.create-meal-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 8px;
}

.create-meal-type {
  width: 94px;
}

.create-meal-time {
  width: 106px;
}

.create-meal-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
}

.create-item-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  margin-bottom: 7px;
}

.create-food-select {
  flex: 1;
  min-width: 150px;
}

.create-amount {
  width: 104px;
}

.create-unit {
  width: 62px;
}

.create-empty,
.create-no-meals {
  margin: 3px 0 0;
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.create-no-meals {
  padding: 13px 0 2px;
  border-top: 1px solid var(--sg-rule);
}

.row-remove {
  border: 0;
  padding: 0 2px;
  background: none;
  color: var(--sg-signal);
  font: inherit;
  font-size: 10px;
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
  white-space: nowrap;
}

:global(.nutrition-dialog) {
  display: flex;
  flex-direction: column;
  max-height: calc(100vh - 24px);
  border: 1px solid var(--sg-rule-strong);
  border-radius: 2px;
  background: var(--sg-paper);
  color: var(--sg-ink);
}

:global(.nutrition-dialog .el-dialog__header) {
  flex: none;
  margin: 0;
  padding: 24px 28px 0;
}

:global(.nutrition-dialog .el-dialog__body) {
  flex: 1 1 auto;
  overflow-y: auto;
  padding: 0 28px 22px;
}

:global(.nutrition-dialog .el-dialog__footer) {
  flex: none;
  padding: 0 28px 24px;
}

.dialog-head {
  padding-bottom: 16px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.dialog-head .section-kicker {
  margin-bottom: 6px;
}

.dialog-head h2 {
  margin: 0;
  font-size: clamp(24px, 3vw, 32px);
  font-weight: 600;
  letter-spacing: -0.04em;
  line-height: 1.15;
}

.dialog-head > p:not(.section-kicker) {
  margin: 8px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.6;
}

/* ==================== 响应式 ==================== */

@media (max-width: 900px) {
  .plan-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 16px;
  }

  .plan-head > .btn {
    width: 100%;
  }

  .create-basics {
    grid-template-columns: 1fr 1fr;
  }

  .create-basics > :first-child {
    grid-column: 1 / -1;
  }

  :global(.nutrition-dialog) {
    width: calc(100% - 28px) !important;
    max-width: 720px;
  }
}

@media (max-width: 600px) {
  .plan-head {
    padding-bottom: 18px;
  }

  .plan-head h2 {
    font-size: 25px;
  }

  .plan-row {
    grid-template-columns: 52px minmax(0, 1fr);
    gap: 11px;
    padding: 15px 0;
  }

  .plan-date__day {
    font-size: 29px;
  }

  .plan-title-row {
    gap: 6px 8px;
  }

  .plan-title-row h3 {
    font-size: 13.5px;
  }

  .plan-meta {
    gap: 4px 9px;
    font-size: 9px;
  }

  .plan-actions {
    gap: 7px;
    margin-top: 8px;
  }

  .plan-actions .btn {
    min-height: 29px;
  }

  .plan-detail {
    margin-top: 10px;
  }

  .create-basics {
    grid-template-columns: 1fr;
  }

  .create-meal-head {
    display: grid;
    grid-template-columns: 94px minmax(0, 1fr);
  }

  .create-meal-actions {
    grid-column: 1 / -1;
    justify-content: flex-end;
    margin-left: 0;
  }

  .create-item-row {
    display: grid;
    grid-template-columns: 1fr 88px 56px;
    gap: 6px;
  }

  .create-food-select {
    grid-column: 1 / -1;
    width: 100%;
  }

  .row-remove {
    grid-column: 1 / -1;
    justify-self: end;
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

  :global(.nutrition-dialog) {
    width: calc(100% - 20px) !important;
    margin: 10px auto;
  }

  :global(.nutrition-dialog .el-dialog__header) {
    padding: 20px 18px 0;
  }

  :global(.nutrition-dialog .el-dialog__body) {
    padding: 0 18px 18px;
  }

  :global(.nutrition-dialog .el-dialog__footer) {
    padding: 0 18px 18px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .skeleton-line {
    animation: none;
  }

  .btn,
  .text-link {
    transition: none;
  }
}
</style>
