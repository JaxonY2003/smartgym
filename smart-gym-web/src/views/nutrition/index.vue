<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { useRoute } from 'vue-router'
import * as nutritionApi from '@/api/nutrition'
import MealPlanPanel from './MealPlanPanel.vue'
import CatalogCoverImage from '@/components/CatalogCoverImage.vue'
import {
  FOOD_CATEGORY_LABELS,
  MEAL_TYPE_LABELS,
  NUTRITION_SOURCE_LABELS,
  toOptions,
} from '@/constants/dictionaries'
import { toLocalIso } from '@/utils/datetime'
import HomeNav from '@/components/HomeNav.vue'
import type {
  DailySummary,
  Food,
  FoodCategory,
  MealRecord,
  MealType,
} from '@/types/api/nutrition'

/* ==================== 日期 ==================== */

function two(value: number) {
  return String(value).padStart(2, '0')
}

function localDateKey(date: Date) {
  return `${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())}`
}

function dateParts(iso: string) {
  const date = new Date(`${iso}T00:00:00`)
  if (Number.isNaN(date.getTime())) return { day: '—', month: '—', weekday: '' }
  const dow = date.getDay() === 0 ? 7 : date.getDay()
  return {
    day: two(date.getDate()),
    month: `${date.getMonth() + 1} 月`,
    weekday: ['周一', '周二', '周三', '周四', '周五', '周六', '周日'][dow - 1] ?? '',
  }
}

function timeOnly(iso: string) {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return '—'
  return `${two(date.getHours())}:${two(date.getMinutes())}`
}

function localDateTimeValue(dateKey: string) {
  const now = new Date()
  return `${dateKey}T${two(now.getHours())}:${two(now.getMinutes())}:${two(now.getSeconds())}`
}

const today = localDateKey(new Date())
const selectedDate = ref(today)
const selectedDateParts = computed(() => dateParts(selectedDate.value))
const isToday = computed(() => selectedDate.value === today)

function disableFutureDate(value: Date) {
  return value.getTime() > Date.now()
}

/* ==================== 今日饮食 ==================== */

const summary = ref<DailySummary | null>(null)
const records = ref<MealRecord[]>([])
const todayLoading = ref(false)
const todayError = ref(false)
let todayRequestVersion = 0

const waterTotalMl = ref(0)
const waterTargetMl = ref(2000)

async function loadTodayData() {
  const requestVersion = ++todayRequestVersion
  todayLoading.value = true
  todayError.value = false
  try {
    const [dailySummary, mealRecords, water] = await Promise.all([
      nutritionApi.getDailySummary(selectedDate.value),
      nutritionApi.getMealRecords({ date: selectedDate.value, page: 1, pageSize: 100 }),
      nutritionApi.getWaterRecords(selectedDate.value),
    ])
    if (requestVersion !== todayRequestVersion) return
    summary.value = dailySummary
    records.value = mealRecords.items ?? []
    waterTotalMl.value = water.totalMl ?? 0
  } catch {
    if (requestVersion !== todayRequestVersion) return
    summary.value = null
    records.value = []
    waterTotalMl.value = 0
    todayError.value = true
  } finally {
    if (requestVersion === todayRequestVersion) todayLoading.value = false
  }
}

watch(selectedDate, () => {
  void loadTodayData()
})

const groupedRecords = computed(() => {
  const order: MealType[] = ['BREAKFAST', 'LUNCH', 'DINNER', 'SNACK']
  return order
    .map((type) => ({ type, items: records.value.filter((record) => record.mealType === type) }))
    .filter((group) => group.items.length > 0)
})

const macroCards = computed(() => {
  if (!summary.value) return []
  const s = summary.value
  return [
    { key: 'protein', label: '蛋白质', consumed: s.consumed.proteinG, target: s.target.proteinG, rate: s.completionRate.protein },
    { key: 'carbohydrate', label: '碳水', consumed: s.consumed.carbohydrateG, target: s.target.carbohydrateG, rate: s.completionRate.carbohydrate },
    { key: 'fat', label: '脂肪', consumed: s.consumed.fatG, target: s.target.fatG, rate: s.completionRate.fat },
  ]
})

const caloriePercent = computed(() => {
  if (!summary.value) return 0
  return Math.min(100, Math.round(summary.value.completionRate.calories * 100))
})

const waterPercent = computed(() =>
  waterTargetMl.value > 0 ? Math.min(100, Math.round((waterTotalMl.value / waterTargetMl.value) * 100)) : 0,
)

function groupCalories(group: { items: MealRecord[] }) {
  return Math.round(group.items.reduce((sum, record) => sum + (record.totalNutrition?.calories ?? 0), 0))
}

function recordCalories(record: MealRecord) {
  return Math.round(record.totalNutrition?.calories ?? 0)
}

function macroPercent(rate: number) {
  return Math.min(100, Math.round(rate * 100))
}

function isOver(rate: number) {
  return rate > 1.1
}

/* ==================== 添加饮食记录 ==================== */

const recordDialogVisible = ref(false)
const recordFormRef = ref<FormInstance>()
const recordSaving = ref(false)

const recordForm = reactive({
  mealType: 'BREAKFAST' as MealType,
  eatenAt: '',
  note: '',
  items: [] as { foodId: number | undefined; foodName: string; amount: number; unit: string }[],
})

const recordRules: FormRules = {
  mealType: [{ required: true, message: '请选择餐次', trigger: 'change' }],
  eatenAt: [{ required: true, message: '请选择时间', trigger: 'change' }],
}

const foodOptions = ref<Food[]>([])
const foodSearching = ref(false)
let foodTimer: ReturnType<typeof setTimeout> | null = null

async function searchFoods(keyword: string) {
  foodSearching.value = true
  try {
    const data = await nutritionApi.getFoods({ keyword: keyword || undefined, page: 1, pageSize: 20 })
    foodOptions.value = data.items
  } catch {
    foodOptions.value = []
  } finally {
    foodSearching.value = false
  }
}

function debouncedSearchFoods(keyword: string) {
  if (foodTimer) clearTimeout(foodTimer)
  foodTimer = setTimeout(() => searchFoods(keyword), 300)
}

function addRecordItem() {
  recordForm.items.push({ foodId: undefined, foodName: '', amount: 100, unit: 'g' })
}

function removeRecordItem(index: number) {
  recordForm.items.splice(index, 1)
}

function onFoodSelect(index: number, foodId: number | undefined) {
  const food = foodOptions.value.find((item) => item.id === foodId)
  const item = recordForm.items[index]
  if (food && item) {
    item.foodName = food.name
    item.unit = food.defaultServingUnit
  }
}

function openRecordDialog(presetMeal?: MealType) {
  Object.assign(recordForm, {
    mealType: presetMeal ?? 'BREAKFAST',
    eatenAt: localDateTimeValue(selectedDate.value),
    note: '',
    items: [{ foodId: undefined, foodName: '', amount: 100, unit: 'g' }],
  })
  searchFoods('')
  recordDialogVisible.value = true
}

async function submitRecord() {
  const valid = await recordFormRef.value?.validate().catch(() => false)
  if (!valid) return
  const validItems = recordForm.items.filter((item) => item.foodId && item.amount > 0)
  if (validItems.length === 0) {
    ElMessage.warning('请至少添加一个有效食物条目')
    return
  }
  recordSaving.value = true
  try {
    await nutritionApi.createMealRecord({
      eatenAt: toLocalIso(new Date(recordForm.eatenAt)),
      mealType: recordForm.mealType,
      items: validItems.map((item) => ({
        foodId: item.foodId!,
        amount: item.amount,
        unit: item.unit,
        confirmedByUser: true,
      })),
      inputSource: 'MANUAL',
      note: recordForm.note || undefined,
    })
    ElMessage.success('饮食记录已保存')
    recordDialogVisible.value = false
    await loadTodayData()
  } catch {
    // 拦截器已提示
  } finally {
    recordSaving.value = false
  }
}

/* ==================== 饮水 ==================== */

const waterSaving = ref(false)
const quickWaterAmounts = [200, 300, 500]

async function addWater(amountMl: number) {
  waterSaving.value = true
  try {
    await nutritionApi.createWaterRecord(toLocalIso(new Date(localDateTimeValue(selectedDate.value))), amountMl)
    ElMessage.success(`已记录 ${amountMl}ml 饮水`)
    const water = await nutritionApi.getWaterRecords(selectedDate.value)
    waterTotalMl.value = water.totalMl ?? waterTotalMl.value + amountMl
  } catch {
    // 拦截器已提示
  } finally {
    waterSaving.value = false
  }
}

/* ==================== 食物库 ==================== */

const foods = ref<Food[]>([])
const foodsLoading = ref(false)
const foodsError = ref(false)
const foodsTotal = ref(0)
const foodsPage = ref(1)
const FOODS_PAGE_SIZE = 12
let foodsRequestVersion = 0

const foodFilters = reactive({
  keyword: '',
  category: undefined as FoodCategory | undefined,
})

let foodKeywordTimer: ReturnType<typeof setTimeout> | null = null
function onFoodKeywordInput() {
  if (foodKeywordTimer) clearTimeout(foodKeywordTimer)
  foodKeywordTimer = setTimeout(() => {
    foodsPage.value = 1
    void loadFoods()
  }, 400)
}

function onFoodFilterChange() {
  foodsPage.value = 1
  void loadFoods()
}

function clearFoodFilters() {
  foodFilters.keyword = ''
  foodFilters.category = undefined
  foodsPage.value = 1
  void loadFoods()
}

const foodsPages = computed(() => Math.max(1, Math.ceil(foodsTotal.value / FOODS_PAGE_SIZE)))

async function loadFoods() {
  const requestVersion = ++foodsRequestVersion
  foodsLoading.value = true
  foodsError.value = false
  try {
    const data = await nutritionApi.getFoods({
      keyword: foodFilters.keyword || undefined,
      category: foodFilters.category,
      page: foodsPage.value,
      pageSize: FOODS_PAGE_SIZE,
    })
    if (requestVersion !== foodsRequestVersion) return
    foods.value = data.items
    foodsTotal.value = data.total
  } catch {
    if (requestVersion !== foodsRequestVersion) return
    foods.value = []
    foodsTotal.value = 0
    foodsError.value = true
  } finally {
    if (requestVersion === foodsRequestVersion) foodsLoading.value = false
  }
}

function goFoodsPage(page: number) {
  if (page < 1 || page > foodsPages.value || page === foodsPage.value) return
  foodsPage.value = page
  void loadFoods()
}

const foodDrawerVisible = ref(false)
const currentFood = ref<Food | null>(null)
const foodRecordAmount = ref(100)

function openFoodDetail(food: Food) {
  currentFood.value = food
  foodRecordAmount.value = food.defaultServingAmount
  foodDrawerVisible.value = true
}

async function recordThisFood(mealType: MealType) {
  if (!currentFood.value) return
  try {
    await nutritionApi.createMealRecord({
      eatenAt: toLocalIso(new Date(localDateTimeValue(selectedDate.value))),
      mealType,
      items: [
        {
          foodId: currentFood.value.id,
          amount: foodRecordAmount.value,
          unit: currentFood.value.defaultServingUnit,
          confirmedByUser: true,
        },
      ],
      inputSource: 'MANUAL',
    })
    ElMessage.success(`已记录到${MEAL_TYPE_LABELS[mealType]}`)
    foodDrawerVisible.value = false
    await loadTodayData()
  } catch {
    // 拦截器已提示
  }
}

function scaledNutrition(food: Food, amount: number) {
  const nutrition = food.nutritionPer100g
  const factor = amount / 100
  return {
    calories: Math.round(nutrition.calories * factor),
    protein: +(nutrition.protein * factor).toFixed(1),
    carbohydrate: +(nutrition.carbohydrate * factor).toFixed(1),
    fat: +(nutrition.fat * factor).toFixed(1),
  }
}

/* ==================== 营养目标 ==================== */

const targetLoading = ref(false)
const targetSaving = ref(false)
const targetError = ref(false)
const targetFormRef = ref<FormInstance>()

const targetForm = reactive({
  calories: 2000,
  proteinG: 120,
  carbohydrateG: 220,
  fatG: 60,
  fiberG: 25,
  source: 'USER_CONFIRMED',
})

const macroCalories = computed(() => ({
  protein: Math.round(targetForm.proteinG * 4),
  carbohydrate: Math.round(targetForm.carbohydrateG * 4),
  fat: Math.round(targetForm.fatG * 9),
}))

const macroCaloriesTotal = computed(() => macroCalories.value.protein + macroCalories.value.carbohydrate + macroCalories.value.fat)
const calorieGap = computed(() => Math.round(targetForm.calories - macroCaloriesTotal.value))
const calorieGapLabel = computed(() => {
  if (calorieGap.value === 0) return '与目标刚好持平'
  return calorieGap.value > 0 ? `距离热量目标还剩 ${calorieGap.value} kcal` : `比热量目标多出 ${Math.abs(calorieGap.value)} kcal`
})

const targetRules: FormRules = {
  calories: [
    { required: true, message: '请输入热量目标', trigger: 'blur' },
    { type: 'number', min: 800, max: 5000, message: '热量目标 800～5000 kcal', trigger: 'blur' },
  ],
  proteinG: [{ type: 'number', min: 20, max: 400, message: '蛋白质 20～400 g', trigger: 'blur' }],
  carbohydrateG: [{ type: 'number', min: 0, max: 800, message: '碳水 0～800 g', trigger: 'blur' }],
  fatG: [{ type: 'number', min: 10, max: 250, message: '脂肪 10～250 g', trigger: 'blur' }],
}

async function loadTarget() {
  targetLoading.value = true
  targetError.value = false
  try {
    const target = await nutritionApi.getNutritionTarget()
    Object.assign(targetForm, {
      calories: target.calories,
      proteinG: target.proteinG,
      carbohydrateG: target.carbohydrateG,
      fatG: target.fatG,
      fiberG: target.fiberG ?? 25,
      source: target.source,
    })
  } catch {
    targetError.value = true
  } finally {
    targetLoading.value = false
  }
}

async function saveTarget() {
  const valid = await targetFormRef.value?.validate().catch(() => false)
  if (!valid) return
  targetSaving.value = true
  try {
    await nutritionApi.updateNutritionTarget({
      calories: targetForm.calories,
      proteinG: targetForm.proteinG,
      carbohydrateG: targetForm.carbohydrateG,
      fatG: targetForm.fatG,
      fiberG: targetForm.fiberG,
      source: 'USER_CONFIRMED',
    })
    ElMessage.success('营养目标已保存')
  } catch {
    // 拦截器已提示
  } finally {
    targetSaving.value = false
  }
}

/* ==================== 页面骨架 ==================== */

const route = useRoute()
const activeTab = ref(route.query.tab === 'meal-plan' ? 'meal-plan' : 'today')
watch(() => route.query.tab, (tab) => {
  if (tab === 'meal-plan') activeTab.value = 'meal-plan'
})

const loadedTabs = new Set<string>(['today'])

function handleTabChange(name: string | number) {
  const key = String(name)
  if (loadedTabs.has(key)) return
  loadedTabs.add(key)
  if (key === 'foods') void loadFoods()
  else if (key === 'target') void loadTarget()
}

const mealTypeOptions = toOptions(MEAL_TYPE_LABELS)
const categoryOptions = toOptions(FOOD_CATEGORY_LABELS)

function categoryLabel(category: FoodCategory) {
  return FOOD_CATEGORY_LABELS[category] ?? category
}

onMounted(() => {
  void loadTodayData()
})
</script>

<template>
  <div class="sg-home nutrition-page">
    <HomeNav />

    <main class="nutrition-main">
      <header class="nutrition-head">
        <div class="nutrition-head__copy">
          <p class="nutrition-kicker">饮食日志</p>
          <h1>饮食管理</h1>
          <p class="nutrition-lede">把每一餐记下来。热量、蛋白质和水分，构成今天身体的底稿。</p>
        </div>
        <button type="button" class="btn btn--ink" @click="openRecordDialog()">记录一餐</button>
      </header>

      <el-tabs v-model="activeTab" class="ledger-tabs" @tab-change="handleTabChange">
        <!-- 今日饮食 -->
        <el-tab-pane label="今日饮食" name="today">
          <section class="day-ledger" aria-label="每日饮食">
            <header class="day-head">
              <div class="day-date">
                <span class="day-date__day">{{ selectedDateParts.day }}</span>
                <span class="day-date__month">{{ selectedDateParts.month }}</span>
                <span class="day-date__weekday">{{ selectedDateParts.weekday }}</span>
              </div>
              <div class="day-copy">
                <p class="section-kicker">今日摄入</p>
                <h2>{{ isToday ? '今天的摄入' : '这一天的摄入' }}</h2>
                <p v-if="summary" class="day-meta">
                  目标 {{ summary.target.calories }} kcal
                  <span>已记录 {{ summary.mealCount }} 餐</span>
                </p>
                <p v-else class="day-meta">记录每一餐，看到这一天的全貌。</p>
              </div>
              <label class="date-field">
                <span>查看日期</span>
                <el-date-picker
                  v-model="selectedDate"
                  type="date"
                  value-format="YYYY-MM-DD"
                  :clearable="false"
                  :disabled-date="disableFutureDate"
                  class="date-picker"
                  aria-label="查看日期"
                />
              </label>
            </header>

            <div v-if="todayLoading" class="day-skeleton" aria-busy="true" aria-label="正在加载饮食记录">
              <span class="skeleton-line skeleton-line--wide"></span>
              <span class="skeleton-line skeleton-line--block"></span>
            </div>

            <div v-else-if="todayError" class="day-state" role="alert">
              <p class="section-kicker">连接中断</p>
              <h2>这一天的饮食没有加载出来。</h2>
              <p>检查网络后重试；已保存的饮食记录不会丢失。</p>
              <button type="button" class="btn btn--ink" @click="loadTodayData">重新加载</button>
            </div>

            <template v-else>
              <div v-if="summary" class="calorie-ledger">
                <div class="calorie-main">
                  <p class="section-kicker">全天热量</p>
                  <div class="calorie-value">
                    <b>{{ Math.round(summary.consumed.calories) }}</b>
                    <span>/ {{ summary.target.calories }} kcal</span>
                  </div>
                  <div class="calorie-track" aria-hidden="true">
                    <span
                      :class="{ 'is-over': isOver(summary.completionRate.calories) }"
                      :style="{ width: `${caloriePercent}%` }"
                    ></span>
                  </div>
                  <p class="calorie-foot">
                    已记录 {{ summary.mealCount }} 餐
                    <span>记录完整度 {{ Math.round(summary.recordCompleteness * 100) }}%</span>
                  </p>
                </div>

                <div class="macro-ledger">
                  <div v-for="macro in macroCards" :key="macro.key" class="macro-item">
                    <div class="macro-head">
                      <span>{{ macro.label }}</span>
                      <b>{{ macro.consumed }}<small> / {{ macro.target }} g</small></b>
                    </div>
                    <div class="macro-track" aria-hidden="true">
                      <span
                        :class="{ 'is-over': isOver(macro.rate) }"
                        :style="{ width: `${macroPercent(macro.rate)}%` }"
                      ></span>
                    </div>
                    <span class="macro-rate" :class="{ 'is-over': isOver(macro.rate) }">
                      {{ Math.round(macro.rate * 100) }}%
                    </span>
                  </div>
                </div>
              </div>

              <div v-else-if="records.length === 0" class="day-empty">
                <p class="section-kicker">还没有记录</p>
                <h2>这一天还没有饮食记录。</h2>
                <p>记录一餐后，这里会出现热量和三大营养素的完成情况。</p>
                <button type="button" class="btn btn--ink" @click="openRecordDialog()">记录一餐</button>
              </div>

              <p v-else class="day-summary-note">
                这一天的营养汇总还没有生成；下方记录已经保存，汇总会在服务端重算后出现。
              </p>

              <section class="water-strip" aria-label="饮水记录">
                <div class="water-head">
                  <div>
                    <p class="section-kicker">饮水</p>
                    <div class="water-value">
                      <b>{{ waterTotalMl }}</b>
                      <span>/ {{ waterTargetMl }} ml</span>
                    </div>
                  </div>
                  <span class="water-rate">{{ waterPercent }}%</span>
                </div>
                <div class="water-track" aria-hidden="true">
                  <span :style="{ width: `${waterPercent}%` }"></span>
                </div>
                <div class="water-scale" aria-hidden="true">
                  <span>0</span>
                  <span>1000</span>
                  <span>2000 ml</span>
                </div>
                <div class="water-actions">
                  <button
                    v-for="amount in quickWaterAmounts"
                    :key="amount"
                    type="button"
                    class="btn btn--line btn--small"
                    :disabled="waterSaving"
                    @click="addWater(amount)"
                  >+{{ amount }} ml</button>
                </div>
              </section>

              <section class="meals-ledger" aria-label="饮食记录">
                <header class="section-head">
                  <div>
                    <p class="section-kicker">餐次</p>
                    <h2>这一天吃了什么</h2>
                  </div>
                  <span class="section-count">{{ records.length }} 条记录</span>
                </header>

                <div v-if="groupedRecords.length === 0" class="inline-empty">
                  <h3>还没有记录任何一餐。</h3>
                  <p>早餐、午餐、晚餐或加餐，记下第一笔就能开始追踪。</p>
                </div>

                <article v-for="group in groupedRecords" :key="group.type" class="meal-group">
                  <header class="meal-group-head">
                    <div class="meal-group-title">
                      <h3>{{ MEAL_TYPE_LABELS[group.type] }}</h3>
                      <span>{{ group.items.length }} 条记录</span>
                    </div>
                    <div class="meal-group-total">
                      <b>{{ groupCalories(group) }}</b>
                      <span>kcal</span>
                    </div>
                  </header>

                  <div v-for="record in group.items" :key="record.id" class="meal-record">
                    <div class="record-meta">
                      <span class="record-time">{{ timeOnly(record.eatenAt) }}</span>
                      <span v-if="record.note" class="record-note">{{ record.note }}</span>
                      <span v-if="group.items.length > 1" class="record-kcal">{{ recordCalories(record) }} kcal</span>
                    </div>
                    <div v-if="record.items.length" class="meal-items">
                      <div v-for="(item, index) in record.items" :key="index" class="meal-item-row">
                        <span class="item-name">{{ item.foodNameSnapshot }}</span>
                        <span class="item-portion">{{ item.amount }}{{ item.unit }}</span>
                        <span class="item-energy">{{ Math.round(item.estimatedNutrition.calories) }} kcal</span>
                        <span class="item-macros">
                          蛋白 {{ item.estimatedNutrition.proteinG }}g
                          <span>碳水 {{ item.estimatedNutrition.carbohydrateG }}g</span>
                          <span>脂肪 {{ item.estimatedNutrition.fatG }}g</span>
                        </span>
                      </div>
                    </div>
                    <p v-else class="record-empty">这条记录还没有食物明细。</p>
                  </div>
                </article>
              </section>
            </template>
          </section>
        </el-tab-pane>

        <!-- 食物库 -->
        <el-tab-pane label="食物库" name="foods" lazy>
          <section class="food-library" aria-label="食物库">
            <header class="section-head section-head--library">
              <div>
                <p class="section-kicker">食物库</p>
                <h2>手边有什么，先查一查</h2>
              </div>
              <span class="section-count">{{ foodsTotal }} 种食物</span>
            </header>

            <div class="food-tools">
              <el-input
                v-model="foodFilters.keyword"
                placeholder="搜索食物，如：鸡蛋"
                clearable
                class="food-search"
                aria-label="搜索食物"
                @input="onFoodKeywordInput"
                @clear="onFoodFilterChange"
              />
              <el-select
                v-model="foodFilters.category"
                placeholder="全部类别"
                clearable
                class="food-category"
                aria-label="食物类别"
                @change="onFoodFilterChange"
              >
                <el-option v-for="option in categoryOptions" :key="option.value" :label="option.label" :value="option.value" />
              </el-select>
            </div>

            <div v-if="foodsLoading" class="food-grid-skeleton" aria-busy="true" aria-label="正在加载食物库">
              <span v-for="n in 6" :key="n" class="food-skeleton-card"></span>
            </div>

            <div v-else-if="foodsError" class="day-state" role="alert">
              <p class="section-kicker">连接中断</p>
              <h2>食物库暂时没有加载出来。</h2>
              <p>检查网络后重试，已经保存的饮食记录不受影响。</p>
              <button type="button" class="btn btn--ink" @click="loadFoods">重新加载</button>
            </div>

            <div v-else-if="foods.length === 0" class="inline-empty">
              <h3>{{ foodFilters.keyword || foodFilters.category ? '没有匹配的食物。' : '食物库暂时是空的。' }}</h3>
              <p v-if="foodFilters.keyword || foodFilters.category">换一个关键词或类别，再看看。</p>
              <p v-else>目录添加食物后，这里会出现可以记录的条目。</p>
              <button
                v-if="foodFilters.keyword || foodFilters.category"
                type="button"
                class="btn btn--line btn--small"
                @click="clearFoodFilters"
              >清除筛选</button>
            </div>

            <div v-else class="food-grid">
              <button
                v-for="food in foods"
                :key="food.id"
                type="button"
                class="food-card"
                @click="openFoodDetail(food)"
              >
                <div class="food-cover">
                  <CatalogCoverImage
                    catalog="FOODS"
                    :item-id="food.id"
                    :name="food.name"
                    presentation="card"
                    :preview="false"
                    :cover-asset-id="food.coverAssetId"
                    :cover-url="food.coverUrl"
                    :cover-url-expires-at="food.coverUrlExpiresAt"
                  />
                </div>
                <div class="food-card-body">
                  <div class="food-title-row">
                    <h3>{{ food.name }}</h3>
                    <span class="category-stamp">{{ categoryLabel(food.category) }}</span>
                  </div>
                  <div class="food-energy">
                    <b>{{ food.nutritionPer100g.calories }}</b>
                    <span>kcal / 100{{ food.defaultServingUnit }}</span>
                  </div>
                  <div class="food-macros">
                    <span>蛋白 {{ food.nutritionPer100g.protein }}g</span>
                    <span>碳水 {{ food.nutritionPer100g.carbohydrate }}g</span>
                    <span>脂肪 {{ food.nutritionPer100g.fat }}g</span>
                  </div>
                  <p v-if="food.allergens.length" class="food-allergens">含 {{ food.allergens.join('、') }}</p>
                </div>
              </button>
            </div>

            <div v-if="!foodsLoading && !foodsError && foodsPages > 1" class="pager">
              <button type="button" class="text-link" :disabled="foodsPage <= 1" @click="goFoodsPage(foodsPage - 1)">上一页</button>
              <span>第 {{ foodsPage }} / {{ foodsPages }} 页</span>
              <button type="button" class="text-link" :disabled="foodsPage >= foodsPages" @click="goFoodsPage(foodsPage + 1)">下一页</button>
            </div>
          </section>
        </el-tab-pane>

        <!-- 饮食计划 -->
        <el-tab-pane label="饮食计划" name="meal-plan" lazy>
          <MealPlanPanel />
        </el-tab-pane>

        <!-- 营养目标 -->
        <el-tab-pane label="营养目标" name="target" lazy>
          <section class="target-sheet" aria-label="营养目标">
            <header class="section-head">
              <div>
                <p class="section-kicker">每日目标</p>
                <h2>给今天定一条基准线</h2>
              </div>
              <span v-if="targetForm.source" class="source-stamp">
                {{ NUTRITION_SOURCE_LABELS[targetForm.source] ?? targetForm.source }}
              </span>
            </header>

            <div v-if="targetLoading" class="target-skeleton" aria-busy="true">
              <span class="skeleton-line skeleton-line--wide"></span>
              <span class="skeleton-line skeleton-line--block"></span>
            </div>

            <div v-else-if="targetError" class="day-state" role="alert">
              <p class="section-kicker">连接中断</p>
              <h2>营养目标暂时没有加载出来。</h2>
              <p>可以重新加载，或先记录今天的饮食。</p>
              <button type="button" class="btn btn--ink" @click="loadTarget">重新加载</button>
            </div>

            <template v-else>
              <div class="target-layout">
                <el-form ref="targetFormRef" :model="targetForm" :rules="targetRules" label-position="top" class="target-form">
                  <div class="target-grid">
                  <el-form-item label="热量 / kcal" prop="calories">
                    <el-input-number v-model="targetForm.calories" :min="800" :max="5000" :step="50" controls-position="right" class="target-input" aria-label="热量目标" />
                  </el-form-item>
                  <el-form-item label="蛋白质 / g" prop="proteinG">
                    <el-input-number v-model="targetForm.proteinG" :min="20" :max="400" :step="5" controls-position="right" class="target-input" aria-label="蛋白质目标" />
                  </el-form-item>
                  <el-form-item label="碳水 / g" prop="carbohydrateG">
                    <el-input-number v-model="targetForm.carbohydrateG" :min="0" :max="800" :step="10" controls-position="right" class="target-input" aria-label="碳水目标" />
                  </el-form-item>
                  <el-form-item label="脂肪 / g" prop="fatG">
                    <el-input-number v-model="targetForm.fatG" :min="10" :max="250" :step="5" controls-position="right" class="target-input" aria-label="脂肪目标" />
                  </el-form-item>
                  <el-form-item label="膳食纤维 / g">
                    <el-input-number v-model="targetForm.fiberG" :min="0" :max="80" controls-position="right" class="target-input" aria-label="膳食纤维目标" />
                  </el-form-item>
                </div>
                  <div class="target-footer">
                    <p>目标只影响每日汇总，不会自动修改饮食计划。保存后从下一餐开始按新目标计算。</p>
                    <button type="button" class="btn btn--ink" :disabled="targetSaving" @click="saveTarget">
                      {{ targetSaving ? '正在保存…' : '保存目标' }}
                    </button>
                  </div>
                </el-form>

                <aside class="target-aside" aria-label="目标热量换算">
                  <p class="section-kicker">换算核对</p>
                  <div class="aside-row">
                    <span>蛋白质</span>
                    <b>{{ macroCalories.protein }}<small> kcal</small></b>
                  </div>
                  <div class="aside-row">
                    <span>碳水</span>
                    <b>{{ macroCalories.carbohydrate }}<small> kcal</small></b>
                  </div>
                  <div class="aside-row">
                    <span>脂肪</span>
                    <b>{{ macroCalories.fat }}<small> kcal</small></b>
                  </div>
                  <div class="aside-total">
                    <span>宏量合计</span>
                    <b>{{ macroCaloriesTotal }}<small> kcal</small></b>
                  </div>
                  <p class="aside-gap" :class="{ 'is-over': calorieGap < 0 }">{{ calorieGapLabel }}</p>
                  <p class="aside-note">按蛋白质与碳水 4 kcal/g、脂肪 9 kcal/g 估算。差值留给膳食纤维、食物热效应和记录误差。</p>
                </aside>
              </div>
            </template>
          </section>
        </el-tab-pane>
      </el-tabs>
    </main>

    <!-- 添加饮食记录 -->
    <el-dialog
      v-model="recordDialogVisible"
      class="nutrition-dialog"
      width="700px"
      :close-on-click-modal="false"
    >
      <template #header>
        <div class="dialog-head">
          <p class="section-kicker">补记一餐</p>
          <h2>记录饮食</h2>
          <p>选好时间与食物，份量按实际吃的填写。</p>
        </div>
      </template>

      <el-form ref="recordFormRef" :model="recordForm" :rules="recordRules" label-position="top">
        <div class="dialog-grid dialog-grid--two">
          <el-form-item label="餐次" prop="mealType">
            <el-select v-model="recordForm.mealType" class="dialog-control" aria-label="餐次">
              <el-option v-for="option in mealTypeOptions" :key="option.value" :label="option.label" :value="option.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="用餐时间" prop="eatenAt">
            <el-date-picker
              v-model="recordForm.eatenAt"
              type="datetime"
              value-format="YYYY-MM-DDTHH:mm:ss"
              placeholder="选择时间"
              class="dialog-control"
              aria-label="用餐时间"
            />
          </el-form-item>
        </div>

        <el-form-item label="食物条目">
          <div class="record-items">
            <div v-if="recordForm.items.length === 0" class="record-items-empty">
              还没有食物条目。添加食物后，保存这次记录。
            </div>
            <div v-for="(item, index) in recordForm.items" :key="index" class="record-item-row">
              <el-select
                :model-value="item.foodId"
                filterable
                remote
                :remote-method="debouncedSearchFoods"
                :loading="foodSearching"
                placeholder="搜索食物"
                class="record-food"
                aria-label="食物"
                @change="(value: number | undefined) => { item.foodId = value; onFoodSelect(index, value) }"
              >
                <el-option v-for="food in foodOptions" :key="food.id" :label="food.name" :value="food.id" />
              </el-select>
              <el-input-number v-model="item.amount" :min="1" :max="2000" controls-position="right" class="record-amount" aria-label="份量" />
              <el-input v-model="item.unit" class="record-unit" placeholder="单位" aria-label="单位" />
              <button type="button" class="row-remove" @click="removeRecordItem(index)">移除</button>
            </div>
            <button type="button" class="text-link add-food-link" @click="addRecordItem">添加食物</button>
          </div>
        </el-form-item>

        <el-form-item label="备注（选填）">
          <el-input v-model="recordForm.note" maxlength="50" placeholder="如：食堂午餐" />
        </el-form-item>
      </el-form>

      <template #footer>
        <div class="dialog-footer">
          <button type="button" class="btn btn--quiet" @click="recordDialogVisible = false">取消</button>
          <button type="button" class="btn btn--ink" :disabled="recordSaving" @click="submitRecord">
            {{ recordSaving ? '正在保存…' : '保存记录' }}
          </button>
        </div>
      </template>
    </el-dialog>

    <!-- 食物详情 -->
    <el-drawer v-model="foodDrawerVisible" class="nutrition-drawer" size="440px">
      <template #header>
        <div class="drawer-head">
          <p class="section-kicker">食物详情</p>
          <h2>{{ currentFood?.name ?? '食物' }}</h2>
        </div>
      </template>

      <div v-if="currentFood" class="food-detail">
        <CatalogCoverImage
          catalog="FOODS"
          :item-id="currentFood.id"
          :name="currentFood.name"
          presentation="card"
          :cover-asset-id="currentFood.coverAssetId"
          :cover-url="currentFood.coverUrl"
          :cover-url-expires-at="currentFood.coverUrlExpiresAt"
        />

        <div class="detail-tags">
          <span class="category-stamp">{{ categoryLabel(currentFood.category) }}</span>
          <span v-for="allergen in currentFood.allergens" :key="allergen" class="allergen-stamp">{{ allergen }}</span>
        </div>

        <div class="detail-amount">
          <label>
            <span class="detail-label">份量</span>
            <span class="detail-amount-value">{{ foodRecordAmount }}{{ currentFood.defaultServingUnit }}</span>
          </label>
          <el-input-number
            v-model="foodRecordAmount"
            :min="1"
            :max="2000"
            :step="10"
            controls-position="right"
            class="detail-amount-input"
            aria-label="食物份量"
          />
        </div>

        <div class="detail-nutrition">
          <p class="section-kicker">按当前份量估算</p>
          <div class="nutrition-grid">
            <div class="nutrition-item">
              <b>{{ scaledNutrition(currentFood, foodRecordAmount).calories }}</b>
              <span>热量 kcal</span>
            </div>
            <div class="nutrition-item">
              <b>{{ scaledNutrition(currentFood, foodRecordAmount).protein }}</b>
              <span>蛋白质 g</span>
            </div>
            <div class="nutrition-item">
              <b>{{ scaledNutrition(currentFood, foodRecordAmount).carbohydrate }}</b>
              <span>碳水 g</span>
            </div>
            <div class="nutrition-item">
              <b>{{ scaledNutrition(currentFood, foodRecordAmount).fat }}</b>
              <span>脂肪 g</span>
            </div>
          </div>
        </div>

        <p class="detail-source">
          数据来源：{{ currentFood.source ?? '—' }}
          <span v-if="currentFood.sourceVersion">（{{ currentFood.sourceVersion }}）</span>
        </p>

        <div class="detail-actions">
          <button
            v-for="option in mealTypeOptions"
            :key="option.value"
            type="button"
            class="btn btn--line btn--small"
            @click="recordThisFood(option.value as MealType)"
          >记到{{ option.label }}</button>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
/* ==================== 页面骨架 ==================== */

.nutrition-page {
  min-height: 100vh;
  background: var(--sg-paper);
  color: var(--sg-ink);
  font-family: var(--sg-font-body);
}

.nutrition-main {
  width: min(100% - 80px, var(--sg-container));
  margin: 0 auto;
  padding: 38px 0 72px;
}

.nutrition-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 28px;
  padding-bottom: 25px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.nutrition-kicker,
.section-kicker {
  margin: 0 0 7px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.16em;
}

.nutrition-head h1 {
  margin: 0;
  font-size: clamp(36px, 4.4vw, 54px);
  font-weight: 600;
  letter-spacing: -0.045em;
  line-height: 1;
}

.nutrition-lede {
  max-width: 590px;
  margin: 14px 0 0;
  color: var(--sg-ink-2);
  font-size: 13.5px;
  line-height: 1.8;
}

.nutrition-head > .btn {
  flex: none;
}

/* ==================== 页签 ==================== */

.ledger-tabs :deep(.el-tabs__header) {
  margin: 0 0 28px;
  border-bottom: 1px solid var(--sg-rule);
}

.ledger-tabs :deep(.el-tabs__nav-wrap::after) {
  display: none;
}

.ledger-tabs :deep(.el-tabs__item) {
  height: 46px;
  padding: 0 23px 0 0;
  color: var(--sg-ink-3);
  font-size: 11.5px;
  font-weight: 400;
}

.ledger-tabs :deep(.el-tabs__item:first-child) {
  padding-left: 0;
}

.ledger-tabs :deep(.el-tabs__item.is-active) {
  color: var(--sg-ink);
  font-weight: 600;
}

.ledger-tabs :deep(.el-tabs__active-bar) {
  height: 2px;
  background: var(--sg-signal);
}

.ledger-tabs :deep(.el-tabs__nav) {
  gap: 0;
}

/* ==================== 当日 ==================== */

.day-ledger {
  border-top: 2px solid var(--sg-ink);
}

.day-head {
  display: grid;
  grid-template-columns: 86px minmax(0, 1fr) 152px;
  align-items: center;
  gap: 20px;
  padding: 17px 0 18px;
  border-bottom: 1px solid var(--sg-rule);
}

.day-date {
  display: grid;
  grid-template-columns: auto auto;
  align-items: baseline;
  column-gap: 6px;
  padding-right: 15px;
  border-right: 1px solid var(--sg-rule);
}

.day-date__day {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 42px;
  font-weight: 500;
  letter-spacing: -0.02em;
  line-height: 0.95;
}

.day-date__month {
  color: var(--sg-ink-2);
  font-size: 10px;
  white-space: nowrap;
}

.day-date__weekday {
  grid-column: 1 / -1;
  margin-top: 5px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.08em;
}

.day-copy {
  min-width: 0;
}

.day-copy h2 {
  margin: 0;
  font-size: clamp(23px, 2.8vw, 30px);
  font-weight: 600;
  letter-spacing: -0.035em;
  line-height: 1.2;
}

.day-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  margin: 7px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
}

.date-field {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
}

.date-field > span {
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.date-field :deep(.date-picker) {
  width: 148px !important;
}

/* ==================== 热量与宏量 ==================== */

.calorie-ledger {
  display: grid;
  grid-template-columns: minmax(260px, 0.9fr) minmax(0, 1.1fr);
  gap: 30px;
  padding: 24px 0 23px;
  border-bottom: 1px solid var(--sg-rule);
}

.calorie-main {
  padding-right: 30px;
  border-right: 1px solid var(--sg-rule);
}

.calorie-value {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.calorie-value b {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: clamp(48px, 5vw, 64px);
  font-weight: 500;
  letter-spacing: -0.02em;
  line-height: 0.9;
}

.calorie-value span {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 15px;
  font-variant-numeric: tabular-nums;
}

.calorie-track,
.macro-track,
.water-track {
  height: 4px;
  overflow: hidden;
  background: var(--sg-rule);
}

.calorie-track {
  margin-top: 17px;
}

.calorie-track span,
.macro-track span,
.water-track span {
  display: block;
  height: 100%;
  background: var(--sg-signal);
  transition: width 0.25s ease;
}

.calorie-track span.is-over,
.macro-track span.is-over {
  background: var(--sg-yellow);
}

.calorie-foot {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 14px;
  margin: 10px 0 0;
  color: var(--sg-ink-3);
  font-size: 10px;
}

.calorie-foot span {
  padding-left: 14px;
  border-left: 1px solid var(--sg-rule);
}

.macro-ledger {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 20px;
  align-content: center;
}

.macro-item {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-top: 2px;
}

.macro-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.macro-head > span {
  color: var(--sg-ink-3);
  font-size: 10px;
}

.macro-head b {
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 22px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}

.macro-head b small {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-body);
  font-size: 9.5px;
  font-weight: 400;
}

.macro-rate {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.macro-rate.is-over {
  color: var(--sg-yellow);
}

/* ==================== 饮水 ==================== */

.water-strip {
  display: grid;
  grid-template-columns: 150px minmax(160px, 1fr) auto;
  align-items: center;
  gap: 20px;
  padding: 17px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.water-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 10px;
}

.water-head .section-kicker {
  margin-bottom: 4px;
}

.water-value {
  display: flex;
  align-items: baseline;
  gap: 4px;
}

.water-value b {
  font-family: var(--sg-font-display);
  font-size: 26px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  line-height: 1;
}

.water-value span {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.water-rate {
  color: var(--sg-blue);
  font-family: var(--sg-font-display);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.water-track {
  height: 6px;
  background: #e4e9ee;
}

.water-track span {
  background: var(--sg-blue);
}

.water-scale {
  display: flex;
  justify-content: space-between;
  grid-column: 2;
  margin-top: -15px;
  padding-top: 10px;
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 9px;
  font-variant-numeric: tabular-nums;
}

.water-actions {
  display: flex;
  gap: 5px;
  grid-column: 3;
  grid-row: 1 / span 2;
}

/* ==================== 餐次 ==================== */

.meals-ledger {
  margin-top: 30px;
}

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

.meal-group {
  border-bottom: 1px solid var(--sg-rule);
}

.meal-group-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 18px;
  padding: 18px 0 10px;
}

.meal-group-title {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.meal-group-title h3 {
  margin: 0;
  font-size: 19px;
  font-weight: 600;
  letter-spacing: -0.025em;
}

.meal-group-title span {
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.meal-group-total {
  display: flex;
  align-items: baseline;
  gap: 4px;
}

.meal-group-total b {
  font-family: var(--sg-font-display);
  font-size: 24px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}

.meal-group-total span {
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.meal-record {
  padding: 0 0 14px;
}

.record-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 7px 13px;
  padding: 5px 0 8px;
  border-top: 1px solid var(--sg-rule);
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.record-time {
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.record-note {
  color: var(--sg-ink-3);
}

.record-kcal {
  margin-left: auto;
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.meal-items {
  display: flex;
  flex-direction: column;
}

.meal-item-row {
  display: grid;
  grid-template-columns: minmax(150px, 1.2fr) 80px 90px minmax(260px, 1.8fr);
  gap: 16px;
  align-items: baseline;
  padding: 9px 0;
  border-top: 1px solid var(--sg-rule);
}

.item-name {
  font-size: 12.5px;
  font-weight: 500;
}

.item-portion,
.item-energy {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.item-energy {
  color: var(--sg-ink-2);
}

.item-macros {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 10px;
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.record-empty {
  margin: 0;
  padding: 5px 0 10px;
  color: var(--sg-ink-3);
  font-size: 10px;
}

/* ==================== 状态 ==================== */

.day-state {
  padding: 42px 0 44px;
  border-bottom: 1px solid var(--sg-rule);
}

.day-state h2 {
  margin: 0;
  font-size: clamp(23px, 2.8vw, 29px);
  font-weight: 600;
  letter-spacing: -0.035em;
}

.day-state > p:not(.section-kicker) {
  max-width: 500px;
  margin: 11px 0 0;
  color: var(--sg-ink-2);
  font-size: 12.5px;
  line-height: 1.8;
}

.day-state .btn,
.day-empty .btn,
.inline-empty .btn {
  margin-top: 17px;
}

.day-summary-note {
  margin: 0;
  padding: 18px 0;
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.7;
}

.day-empty {
  padding: 34px 0 36px;
  border-bottom: 1px solid var(--sg-rule);
}

.day-empty h2 {
  margin: 0;
  font-size: clamp(24px, 3vw, 30px);
  font-weight: 600;
  letter-spacing: -0.035em;
}

.day-empty > p:not(.section-kicker) {
  max-width: 510px;
  margin: 10px 0 0;
  color: var(--sg-ink-2);
  font-size: 12.5px;
  line-height: 1.8;
}

.inline-empty {
  padding: 26px 0 28px;
  border-bottom: 1px solid var(--sg-rule);
}

.inline-empty h3 {
  margin: 0;
  font-size: 17px;
  font-weight: 600;
  letter-spacing: -0.025em;
}

.inline-empty p {
  max-width: 510px;
  margin: 7px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.7;
}

/* ==================== 加载 ==================== */

.day-skeleton,
.target-skeleton {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 28px 0 32px;
  border-bottom: 1px solid var(--sg-rule);
}

.skeleton-line {
  display: block;
  height: 10px;
  background: var(--sg-rule);
  opacity: 0.55;
  animation: skeleton-pulse 1.4s ease-in-out infinite;
}

.skeleton-line--wide {
  width: 34%;
  height: 23px;
}

.skeleton-line--block {
  width: 100%;
  height: 58px;
}

@keyframes skeleton-pulse {
  0%, 100% { opacity: 0.35; }
  50% { opacity: 0.7; }
}

/* ==================== 食物库 ==================== */

.section-head--library {
  margin-bottom: 18px;
}

.food-tools {
  display: flex;
  gap: 8px;
  margin-bottom: 17px;
}

.food-search {
  max-width: 300px;
}

.food-category {
  width: 145px;
}

.food-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.food-card {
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

.food-card:hover {
  border-color: var(--sg-ink-2);
}

.food-cover {
  background: var(--sg-paper);
}

.food-card :deep(.equipment-cover) {
  border: 0;
  border-radius: 0;
  background: var(--sg-paper);
}

.food-card .food-cover :deep(.el-image),
.food-card .food-cover :deep(.el-image__inner) {
  pointer-events: none;
}

.food-card :deep(.cover-placeholder) {
  color: var(--sg-ink-3);
  font-size: 10px;
}

.food-card-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 13px 13px;
}

.food-title-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.food-title-row h3 {
  min-width: 0;
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  letter-spacing: -0.02em;
  line-height: 1.35;
}

.category-stamp {
  flex: none;
  display: inline-block;
  padding: 2px 5px;
  border: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 8.5px;
  letter-spacing: 0.06em;
  line-height: 1.2;
  transform: rotate(-1.5deg);
  white-space: nowrap;
}

.food-energy {
  display: flex;
  align-items: baseline;
  gap: 4px;
}

.food-energy b {
  font-family: var(--sg-font-display);
  font-size: 25px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  line-height: 1;
}

.food-energy span {
  color: var(--sg-ink-3);
  font-size: 9px;
}

.food-macros {
  display: flex;
  flex-wrap: wrap;
  gap: 3px 9px;
  color: var(--sg-ink-3);
  font-size: 9px;
}

.food-allergens {
  margin: 0;
  padding-top: 6px;
  border-top: 1px solid var(--sg-rule);
  color: var(--sg-yellow);
  font-size: 9px;
}

.food-grid-skeleton {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.food-skeleton-card {
  display: block;
  height: 256px;
  border: 1px solid var(--sg-rule);
  background: var(--sg-surface);
  opacity: 0.55;
  animation: skeleton-pulse 1.4s ease-in-out infinite;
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

/* ==================== 目标 ==================== */

.target-sheet {
  max-width: 100%;
}

.target-layout {
  display: grid;
  grid-template-columns: minmax(0, 760px) minmax(230px, 280px);
  justify-content: space-between;
  gap: 42px;
  align-items: start;
}

.target-form {
  padding-top: 22px;
}

.target-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px 26px;
}

.target-input {
  width: 100%;
}

.target-sheet :deep(.target-input .el-input__inner) {
  font-family: var(--sg-font-display);
  font-size: 18px;
  font-variant-numeric: tabular-nums;
  text-align: left;
}

.target-footer {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 26px;
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--sg-rule-strong);
}

.target-footer p {
  max-width: 430px;
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.7;
}

.target-aside {
  margin-top: 22px;
  padding: 15px 0 0 26px;
  border-left: 1px solid var(--sg-rule-strong);
}

.target-aside .section-kicker {
  margin-bottom: 11px;
}

.aside-row,
.aside-total {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 14px;
  padding: 7px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.aside-row span,
.aside-total span {
  color: var(--sg-ink-3);
  font-size: 10px;
}

.aside-row b,
.aside-total b {
  font-family: var(--sg-font-display);
  font-size: 20px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}

.aside-row b small,
.aside-total b small {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-body);
  font-size: 8.5px;
  font-weight: 400;
}

.aside-total {
  margin-top: 7px;
  padding-top: 10px;
  border-top: 1px solid var(--sg-ink);
  border-bottom: 0;
}

.aside-gap {
  margin: 9px 0 0;
  color: var(--sg-positive);
  font-size: 10px;
}

.aside-gap.is-over {
  color: var(--sg-signal);
}

.aside-note {
  margin: 12px 0 0;
  padding-top: 10px;
  border-top: 1px solid var(--sg-rule);
  color: var(--sg-ink-3);
  font-size: 9.5px;
  line-height: 1.75;
}

.source-stamp {
  padding: 3px 7px;
  border: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 9px;
  letter-spacing: 0.06em;
  transform: rotate(-1.5deg);
}

/* ==================== 按钮 / 表单 ==================== */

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

.text-link:disabled {
  opacity: 0.35;
  cursor: default;
}

.nutrition-page :deep(.el-form-item) {
  margin-bottom: 17px;
}

.nutrition-page :deep(.el-form-item__label) {
  padding-bottom: 5px;
  color: var(--sg-ink-2);
  font-size: 10.5px;
  line-height: 1.4;
}

.nutrition-page :deep(.el-input__wrapper),
.nutrition-page :deep(.el-select__wrapper),
.nutrition-page :deep(.el-input-number .el-input__wrapper),
.nutrition-page :deep(.el-textarea__inner) {
  min-height: 34px;
  border-radius: 1px;
  background: var(--sg-surface);
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

.nutrition-page :deep(.el-input__wrapper.is-focus),
.nutrition-page :deep(.el-select__wrapper.is-focused),
.nutrition-page :deep(.el-input-number .el-input__wrapper.is-focus),
.nutrition-page :deep(.el-textarea__inner:focus) {
  box-shadow: 0 0 0 1px var(--sg-ink) inset;
}

.nutrition-page :deep(.el-input__inner),
.nutrition-page :deep(.el-textarea__inner) {
  color: var(--sg-ink);
  font-size: 12px;
}

.nutrition-page :deep(.el-input-number .el-input__inner) {
  font-variant-numeric: tabular-nums;
}

.nutrition-page :deep(.el-date-editor .el-input__wrapper) {
  min-height: 34px;
}

.nutrition-page :deep(.el-form-item__error) {
  color: var(--sg-signal);
  font-size: 10px;
}

.nutrition-page :deep(.el-slider__runway) {
  background: var(--sg-rule);
}

.nutrition-page :deep(.el-slider__bar) {
  background: var(--sg-ink);
}

/* ==================== 弹层 ==================== */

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

.dialog-grid {
  display: grid;
  gap: 0 16px;
}

.dialog-grid--two {
  grid-template-columns: 1fr 1fr;
}

:deep(.dialog-control) {
  width: 100%;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.record-items {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}

.record-items-empty {
  padding: 12px 0;
  color: var(--sg-ink-3);
  font-size: 10px;
}

.record-item-row {
  display: grid;
  grid-template-columns: minmax(150px, 1fr) 105px 70px auto;
  gap: 7px;
  align-items: center;
}

.record-food {
  min-width: 0;
}

.record-amount {
  width: 100%;
}

.record-unit {
  width: 100%;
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

.add-food-link {
  align-self: flex-start;
  margin-top: 2px;
}

/* ==================== 食物详情 ==================== */

:global(.nutrition-drawer) {
  background: var(--sg-paper);
  color: var(--sg-ink);
}

:global(.nutrition-drawer .el-drawer__header) {
  margin-bottom: 0;
  padding: 24px 24px 0;
}

:global(.nutrition-drawer .el-drawer__body) {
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

.food-detail {
  display: flex;
  flex-direction: column;
  gap: 17px;
  padding-top: 17px;
}

.food-detail :deep(.equipment-cover) {
  border-radius: 0;
  background: var(--sg-surface);
}

.detail-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.allergen-stamp {
  display: inline-block;
  padding: 2px 5px;
  border: 1px solid var(--sg-yellow);
  color: var(--sg-yellow);
  font-size: 8.5px;
  line-height: 1.2;
}

.detail-amount {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
  padding: 11px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
}

.detail-amount label {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.detail-label {
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.detail-amount-value {
  font-family: var(--sg-font-display);
  font-size: 22px;
  font-variant-numeric: tabular-nums;
}

.detail-amount-input {
  width: 130px;
}

.detail-nutrition .section-kicker {
  margin-bottom: 9px;
}

.nutrition-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 1px;
  background: var(--sg-rule);
  border: 1px solid var(--sg-rule);
}

.nutrition-item {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 10px 9px;
  background: var(--sg-surface);
}

.nutrition-item b {
  font-family: var(--sg-font-display);
  font-size: 22px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}

.nutrition-item span {
  color: var(--sg-ink-3);
  font-size: 8.5px;
}

.detail-source {
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.detail-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

/* ==================== 响应式 ==================== */

@media (max-width: 1080px) {
  .target-layout {
    grid-template-columns: minmax(0, 1fr) 240px;
    gap: 30px;
  }

  .nutrition-main {
    width: min(100% - 56px, var(--sg-container));
  }

  .day-head {
    grid-template-columns: 78px minmax(0, 1fr) 146px;
    gap: 17px;
  }

  .calorie-ledger {
    grid-template-columns: minmax(220px, 0.85fr) minmax(0, 1.15fr);
    gap: 24px;
  }

  .calorie-main {
    padding-right: 24px;
  }

  .food-grid,
  .food-grid-skeleton {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .meal-item-row {
    grid-template-columns: minmax(130px, 1.1fr) 70px 84px minmax(220px, 1.7fr);
    gap: 12px;
  }
}

@media (max-width: 900px) {
  .nutrition-main {
    width: min(100% - 36px, var(--sg-container));
    padding-top: 28px;
    padding-bottom: 52px;
  }

  .day-head {
    grid-template-columns: 70px minmax(0, 1fr) 146px;
    gap: 14px;
  }

  .date-field {
    align-items: flex-end;
  }

  .calorie-ledger {
    grid-template-columns: 1fr;
    gap: 22px;
  }

  .calorie-main {
    padding-right: 0;
    padding-bottom: 20px;
    border-right: 0;
    border-bottom: 1px solid var(--sg-rule);
  }

  .macro-ledger {
    gap: 18px;
  }

  .water-strip {
    grid-template-columns: 130px minmax(0, 1fr);
    gap: 10px 16px;
  }

  .water-actions {
    grid-column: 1 / -1;
    grid-row: auto;
  }

  .water-scale {
    grid-column: 2;
  }

  .meal-item-row {
    grid-template-columns: minmax(120px, 1fr) 70px 84px;
  }

  .item-macros {
    grid-column: 1 / -1;
    padding-bottom: 2px;
  }

  .target-grid {
    gap: 4px 20px;
  }

  .target-layout {
    grid-template-columns: 1fr;
    gap: 0;
  }

  .target-aside {
    margin-top: 4px;
    padding: 16px 0 0;
    border-top: 1px solid var(--sg-rule-strong);
    border-left: 0;
  }

  :global(.nutrition-dialog) {
    width: calc(100% - 28px) !important;
    max-width: 700px;
  }

  :global(.nutrition-drawer) {
    width: min(440px, 100%) !important;
  }
}

@media (max-width: 600px) {
  .nutrition-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 18px;
  }

  .nutrition-head > .btn {
    width: 100%;
  }

  .nutrition-main {
    width: calc(100% - 32px);
    padding-top: 22px;
  }

  .nutrition-kicker,
  .section-kicker {
    font-size: 9.5px;
  }

  .nutrition-head h1 {
    font-size: 36px;
  }

  .nutrition-lede {
    margin-top: 10px;
    font-size: 12.5px;
  }

  .ledger-tabs :deep(.el-tabs__header) {
    margin-bottom: 22px;
  }

  .ledger-tabs :deep(.el-tabs__item) {
    height: 42px;
    padding-right: 16px;
    font-size: 10.5px;
  }

  .day-ledger {
    margin-top: 21px;
  }

  .day-head {
    grid-template-columns: 60px minmax(0, 1fr);
    gap: 11px;
    padding: 13px 0 14px;
  }

  .day-date {
    padding-right: 9px;
  }

  .day-date__day {
    font-size: 35px;
  }

  .day-date__month,
  .day-date__weekday {
    font-size: 9px;
  }

  .day-copy h2 {
    font-size: 22px;
  }

  .date-field {
    grid-column: 1 / -1;
    flex-direction: row;
    align-items: center;
    gap: 9px;
    margin-top: 2px;
  }

  .date-field > span {
    white-space: nowrap;
  }

  .date-field :deep(.date-picker) {
    width: 146px !important;
  }

  .calorie-ledger {
    padding: 18px 0;
    gap: 18px;
  }

  .calorie-value b {
    font-size: 53px;
  }

  .calorie-value span {
    font-size: 13px;
  }

  .macro-ledger {
    gap: 11px;
  }

  .macro-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 1px;
  }

  .macro-head b {
    font-size: 20px;
  }

  .water-strip {
    grid-template-columns: 1fr auto;
    gap: 7px 12px;
    padding: 14px 0;
  }

  .water-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 2px;
  }

  .water-rate {
    justify-self: end;
  }

  .water-track {
    grid-column: 1 / -1;
    grid-row: 2;
  }

  .water-scale {
    grid-column: 1 / -1;
    grid-row: 3;
    margin-top: -11px;
    padding-top: 7px;
  }

  .water-actions {
    grid-column: 1 / -1;
    grid-row: 4;
    flex-wrap: wrap;
  }

  .meals-ledger {
    margin-top: 24px;
  }

  .section-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 5px;
  }

  .section-head h2 {
    font-size: 25px;
  }

  .source-stamp {
    align-self: flex-end;
    margin-top: -2px;
  }

  .section-count {
    align-self: flex-end;
  }

  .meal-group-head {
    padding-top: 14px;
  }

  .meal-group-title h3 {
    font-size: 17px;
  }

  .meal-group-total b {
    font-size: 21px;
  }

  .record-kcal {
    margin-left: 0;
  }

  .meal-item-row {
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 4px 10px;
    padding: 9px 0 10px;
  }

  .item-name {
    font-size: 12px;
  }

  .item-portion {
    grid-column: 1;
    grid-row: 2;
    text-align: left;
  }

  .item-energy {
    grid-column: 2;
    grid-row: 1;
    text-align: right;
  }

  .item-macros {
    grid-column: 1 / -1;
    grid-row: 3;
    gap: 3px 9px;
  }

  .food-tools {
    flex-wrap: wrap;
  }

  .food-search {
    flex: 1 1 100%;
    max-width: none;
  }

  .food-category {
    width: 140px;
  }

  .food-grid,
  .food-grid-skeleton {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }

  .food-skeleton-card {
    height: 220px;
  }

  .food-card-body {
    gap: 6px;
    padding: 9px 9px 10px;
  }

  .food-title-row {
    gap: 5px;
  }

  .food-title-row h3 {
    font-size: 12px;
  }

  .category-stamp {
    font-size: 8px;
    padding: 2px 4px;
  }

  .food-energy b {
    font-size: 22px;
  }

  .food-macros {
    gap: 2px 6px;
    font-size: 8.5px;
  }

  .food-allergens {
    font-size: 8.5px;
  }

  .target-grid {
    grid-template-columns: 1fr;
  }

  .target-footer {
    align-items: stretch;
    flex-direction: column;
    gap: 13px;
  }

  .target-footer .btn {
    width: 100%;
  }

  .dialog-grid--two {
    grid-template-columns: 1fr;
  }

  .record-item-row {
    grid-template-columns: minmax(0, 1fr) 88px 58px;
    gap: 6px;
  }

  .row-remove {
    grid-column: 1 / -1;
    justify-self: end;
  }

  .dialog-footer {
    flex-direction: row;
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

  .nutrition-grid {
    grid-template-columns: 1fr 1fr;
  }

  .detail-amount-input {
    width: 112px;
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

  :global(.nutrition-drawer .el-drawer__header) {
    padding: 20px 18px 0;
  }

  :global(.nutrition-drawer .el-drawer__body) {
    padding: 0 18px 24px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .skeleton-line,
  .food-skeleton-card {
    animation: none;
  }

  .btn,
  .text-link,
  .calorie-track span,
  .macro-track span,
  .water-track span,
  .food-card {
    transition: none;
  }
}
</style>
