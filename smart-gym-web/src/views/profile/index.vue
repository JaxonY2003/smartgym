<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import * as memberApi from '@/api/member'
import TrainingPreferences from './TrainingPreferences.vue'
import {
  ALLERGEN_LABELS,
  BODY_PART_LABELS,
  CONSTRAINT_TYPE_LABELS,
  DIET_TYPE_LABELS,
  EXPERIENCE_LABELS,
  GENDER_LABELS,
  GOAL_LABELS,
  RESTRICTION_LABELS,
  SEVERITY_LABELS,
  toOptions,
} from '@/constants/dictionaries'
import { ApiError } from '@/utils/request'
import { formatDate, formatDateTime, toLocalIso } from '@/utils/datetime'
import HomeNav from '@/components/HomeNav.vue'
import type {
  AllergenCode,
  BodyMetric,
  DietType,
  DietaryRestriction,
  FitnessGoal,
  Gender,
  HealthConstraint,
  MemberProfile,
  TrainingExperience,
} from '@/types/api/member'

/* ==================== 基础档案 ==================== */

const profileFormRef = ref<FormInstance>()
const profileLoading = ref(false)
const profileSaving = ref(false)
const profileError = ref(false)
const profileExists = ref(false)
const profileRecord = ref<MemberProfile | null>(null)
let profileRequestVersion = 0

const profileForm = reactive({
  gender: 'UNKNOWN' as Gender,
  birthDate: '',
  heightCm: 170,
  weightKg: 65,
  trainingExperience: 'BEGINNER' as TrainingExperience,
  weeklyTrainingDays: 3,
  maxSessionMinutes: 60,
  goals: [] as FitnessGoal[],
})

const profileRules: FormRules = {
  birthDate: [{ required: true, message: '请选择出生日期', trigger: 'change' }],
  heightCm: [
    { required: true, message: '请输入身高', trigger: 'blur' },
    { type: 'number', min: 50, max: 250, message: '身高范围为 50～250 cm', trigger: 'blur' },
  ],
  weightKg: [
    { required: true, message: '请输入体重', trigger: 'blur' },
    { type: 'number', min: 25, max: 300, message: '体重范围为 25～300 kg', trigger: 'blur' },
  ],
  weeklyTrainingDays: [
    { required: true, message: '请选择每周训练天数', trigger: 'change' },
    { type: 'number', min: 1, max: 7, message: '每周 1～7 天', trigger: 'change' },
  ],
  maxSessionMinutes: [
    { required: true, message: '请输入单次训练时长', trigger: 'blur' },
    { type: 'number', min: 15, max: 240, message: '单次 15～240 分钟', trigger: 'blur' },
  ],
  goals: [
    { type: 'array', required: true, min: 1, message: '至少选择一个训练目标', trigger: 'change' },
  ],
}

const goalOptions = toOptions(GOAL_LABELS)
const genderOptions = toOptions(GENDER_LABELS)
const experienceOptions = toOptions(EXPERIENCE_LABELS)
const dayOptions = Array.from({ length: 7 }, (_, i) => ({ label: `${i + 1} 天`, value: i + 1 }))

async function loadProfile() {
  const requestVersion = ++profileRequestVersion
  profileLoading.value = true
  profileError.value = false
  try {
    const data = await memberApi.getProfile()
    if (requestVersion !== profileRequestVersion) return
    profileExists.value = true
    profileRecord.value = data
    Object.assign(profileForm, {
      gender: data.gender ?? 'UNKNOWN',
      birthDate: data.birthDate ?? '',
      heightCm: data.heightCm ?? 170,
      weightKg: data.weightKg ?? 65,
      trainingExperience: data.trainingExperience ?? 'BEGINNER',
      weeklyTrainingDays: data.weeklyTrainingDays ?? 3,
      maxSessionMinutes: data.maxSessionMinutes ?? 60,
      goals: data.goals ?? [],
    })
  } catch (error) {
    if (requestVersion !== profileRequestVersion) return
    // 404 表示尚未建档，属于正常状态；其他错误需要给出重试入口。
    const notFound = error instanceof ApiError
      && (error.code === 'RESOURCE_NOT_FOUND' || error.status === 404)
    profileExists.value = false
    profileRecord.value = null
    profileError.value = !notFound
  } finally {
    if (requestVersion === profileRequestVersion) profileLoading.value = false
  }
}

async function saveProfile() {
  const valid = await profileFormRef.value?.validate().catch(() => false)
  if (!valid) return
  profileSaving.value = true
  try {
    const saved = await memberApi.updateProfile({
      gender: profileForm.gender,
      birthDate: profileForm.birthDate,
      heightCm: profileForm.heightCm,
      weightKg: profileForm.weightKg,
      trainingExperience: profileForm.trainingExperience,
      weeklyTrainingDays: profileForm.weeklyTrainingDays,
      maxSessionMinutes: profileForm.maxSessionMinutes,
      goals: profileForm.goals,
    })
    profileExists.value = true
    profileError.value = false
    profileRecord.value = saved ?? null
    ElMessage.success('健康档案已保存')
  } catch {
    // 拦截器已弹出错误提示
  } finally {
    profileSaving.value = false
  }
}

/** 年龄由出生日期推算，仅用于登记表上的概览，不提交服务端。 */
const profileAge = computed(() => {
  const birth = profileForm.birthDate
  if (!birth) return null
  const date = new Date(`${birth}T00:00:00`)
  if (Number.isNaN(date.getTime())) return null
  const now = new Date()
  let age = now.getFullYear() - date.getFullYear()
  const beforeBirthday = now.getMonth() < date.getMonth()
    || (now.getMonth() === date.getMonth() && now.getDate() < date.getDate())
  if (beforeBirthday) age -= 1
  return age >= 0 && age <= 130 ? age : null
})

const bmi = computed(() => {
  const height = profileForm.heightCm
  const weight = profileForm.weightKg
  if (!height || !weight) return null
  const value = weight / (height / 100) ** 2
  return Number.isFinite(value) && value > 0 ? value : null
})

/** BMI 只做区间标注，不给出医学结论。 */
const bmiBand = computed(() => {
  const value = bmi.value
  if (value === null) return ''
  if (value < 18.5) return '偏低'
  if (value < 24) return '正常区间'
  if (value < 28) return '偏高'
  return '较高'
})

const goalLabels = computed(() => profileForm.goals.map((goal) => GOAL_LABELS[goal] ?? goal))
const experienceLabel = computed(() => EXPERIENCE_LABELS[profileForm.trainingExperience] ?? '—')
const profileUpdatedText = computed(() => (profileRecord.value?.updatedAt
  ? `${formatDate(profileRecord.value.updatedAt)} 更新`
  : '尚未保存'))

/* ==================== 身体指标 ==================== */

const metrics = ref<BodyMetric[]>([])
const metricsLoading = ref(false)
const metricsError = ref(false)
const metricsTotal = ref(0)
const metricsPage = ref(1)
const METRICS_PAGE_SIZE = 10
let metricsRequestVersion = 0

const metricDialogVisible = ref(false)
const metricFormRef = ref<FormInstance>()
const metricSaving = ref(false)

const metricForm = reactive({
  measuredAt: '',
  weightKg: null as number | null,
  bodyFatPercent: null as number | null,
  waistCm: null as number | null,
  note: '',
})

const metricRules: FormRules = {
  measuredAt: [{ required: true, message: '请选择测量时间', trigger: 'change' }],
  weightKg: [
    { required: true, message: '请输入体重', trigger: 'blur' },
    { type: 'number', min: 25, max: 300, message: '体重范围为 25～300 kg', trigger: 'blur' },
  ],
  bodyFatPercent: [{ type: 'number', min: 1, max: 60, message: '体脂率范围为 1～60 %', trigger: 'blur' }],
  waistCm: [{ type: 'number', min: 40, max: 200, message: '腰围范围为 40～200 cm', trigger: 'blur' }],
}

const metricsPages = computed(() => Math.max(1, Math.ceil(metricsTotal.value / METRICS_PAGE_SIZE)))
const latestMetric = computed(() => metrics.value[0] ?? null)

async function loadMetrics() {
  const requestVersion = ++metricsRequestVersion
  metricsLoading.value = true
  metricsError.value = false
  try {
    const data = await memberApi.getBodyMetrics({
      page: metricsPage.value,
      pageSize: METRICS_PAGE_SIZE,
    })
    if (requestVersion !== metricsRequestVersion) return
    metrics.value = data.items
    metricsTotal.value = data.total
  } catch {
    if (requestVersion !== metricsRequestVersion) return
    metrics.value = []
    metricsTotal.value = 0
    metricsError.value = true
  } finally {
    if (requestVersion === metricsRequestVersion) metricsLoading.value = false
  }
}

function goMetricsPage(page: number) {
  if (page < 1 || page > metricsPages.value || page === metricsPage.value) return
  metricsPage.value = page
  void loadMetrics()
}

function openMetricDialog() {
  metricForm.measuredAt = ''
  metricForm.weightKg = profileForm.weightKg ?? null
  metricForm.bodyFatPercent = null
  metricForm.waistCm = null
  metricForm.note = ''
  metricDialogVisible.value = true
}

async function submitMetric() {
  const valid = await metricFormRef.value?.validate().catch(() => false)
  if (!valid) return
  metricSaving.value = true
  try {
    await memberApi.createBodyMetric({
      measuredAt: toLocalIso(new Date(metricForm.measuredAt)),
      weightKg: metricForm.weightKg!,
      bodyFatPercent: metricForm.bodyFatPercent,
      waistCm: metricForm.waistCm,
      note: metricForm.note || undefined,
    })
    ElMessage.success('记录已添加')
    metricDialogVisible.value = false
    metricsPage.value = 1
    await loadMetrics()
  } catch {
    // 拦截器已提示
  } finally {
    metricSaving.value = false
  }
}

/** 指标行的时间拆成日期与时刻两段，台账更好扫读。 */
function metricDate(iso: string) {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return { date: iso, time: '' }
  return {
    date: `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`,
    time: `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`,
  }
}

function showMetric(value: number | null | undefined, unit: string) {
  if (value === null || value === undefined) return '—'
  return `${value}${unit}`
}

/* ==================== 健康限制 ==================== */

const constraintsLoading = ref(false)
const constraintsSaving = ref(false)
const constraintsError = ref(false)
let constraintsRequestVersion = 0

const constraintsForm = reactive({
  constraints: [] as HealthConstraint[],
  medicalNotice: '',
})

const constraintTypeOptions = toOptions(CONSTRAINT_TYPE_LABELS)
const severityOptions = toOptions(SEVERITY_LABELS)
const bodyPartOptions = toOptions(BODY_PART_LABELS)

const activeConstraints = computed(() => constraintsForm.constraints.filter((item) => item.active))
const inactiveConstraints = computed(() => constraintsForm.constraints.filter((item) => !item.active))

function addConstraint() {
  constraintsForm.constraints.push({
    type: 'PAIN',
    bodyPart: 'KNEE',
    severity: 'MILD',
    description: '',
    active: true,
  })
}

function removeConstraint(index: number) {
  constraintsForm.constraints.splice(index, 1)
}

async function loadConstraints() {
  const requestVersion = ++constraintsRequestVersion
  constraintsLoading.value = true
  constraintsError.value = false
  try {
    const data = await memberApi.getHealthConstraints()
    if (requestVersion !== constraintsRequestVersion) return
    constraintsForm.constraints = data.constraints ?? []
    constraintsForm.medicalNotice = data.medicalNotice ?? ''
  } catch {
    if (requestVersion !== constraintsRequestVersion) return
    constraintsForm.constraints = []
    constraintsForm.medicalNotice = ''
    constraintsError.value = true
  } finally {
    if (requestVersion === constraintsRequestVersion) constraintsLoading.value = false
  }
}

async function saveConstraints() {
  constraintsSaving.value = true
  try {
    await memberApi.updateHealthConstraints({
      constraints: constraintsForm.constraints,
      medicalNotice: constraintsForm.medicalNotice || null,
    })
    ElMessage.success('健康限制已保存')
  } catch {
    // 拦截器已提示
  } finally {
    constraintsSaving.value = false
  }
}

function severityClass(severity: HealthConstraint['severity']) {
  return `severity-${severity.toLowerCase()}`
}

/* ==================== 饮食档案 ==================== */

const nutritionLoading = ref(false)
const nutritionSaving = ref(false)
const nutritionError = ref(false)
const nutritionFormRef = ref<FormInstance>()
let nutritionRequestVersion = 0

const nutritionForm = reactive({
  dietType: 'OMNIVORE' as DietType,
  allergies: [] as AllergenCode[],
  restrictions: [] as DietaryRestriction[],
  dislikedFoodsText: '',
  preferredCuisinesText: '',
  dailyWaterMlTarget: 2000,
})

const nutritionRules: FormRules = {
  dailyWaterMlTarget: [
    { required: true, message: '请输入每日饮水目标', trigger: 'blur' },
    { type: 'number', min: 500, max: 5000, message: '饮水目标为 500～5000 ml', trigger: 'blur' },
  ],
}

const dietTypeOptions = toOptions(DIET_TYPE_LABELS)
const allergenOptions = toOptions(ALLERGEN_LABELS)
const restrictionOptions = toOptions(RESTRICTION_LABELS)

async function loadNutrition() {
  const requestVersion = ++nutritionRequestVersion
  nutritionLoading.value = true
  nutritionError.value = false
  try {
    const data = await memberApi.getNutritionProfile()
    if (requestVersion !== nutritionRequestVersion) return
    nutritionForm.dietType = data.dietType ?? 'OMNIVORE'
    nutritionForm.allergies = data.allergies ?? []
    nutritionForm.restrictions = data.restrictions ?? []
    nutritionForm.dislikedFoodsText = (data.dislikedFoods ?? []).join('、')
    nutritionForm.preferredCuisinesText = (data.preferredCuisines ?? []).join('、')
    nutritionForm.dailyWaterMlTarget = data.dailyWaterMlTarget ?? 2000
  } catch {
    if (requestVersion !== nutritionRequestVersion) return
    // 保留默认值供首次填写，同时标记读取失败，避免误以为已读到旧档案。
    nutritionError.value = true
  } finally {
    if (requestVersion === nutritionRequestVersion) nutritionLoading.value = false
  }
}

async function saveNutrition() {
  const valid = await nutritionFormRef.value?.validate().catch(() => false)
  if (!valid) return
  nutritionSaving.value = true
  try {
    await memberApi.updateNutritionProfile({
      dietType: nutritionForm.dietType,
      allergies: nutritionForm.allergies,
      restrictions: nutritionForm.restrictions,
      dislikedFoods: splitByDelimiter(nutritionForm.dislikedFoodsText),
      preferredCuisines: splitByDelimiter(nutritionForm.preferredCuisinesText),
      dailyWaterMlTarget: nutritionForm.dailyWaterMlTarget,
    })
    ElMessage.success('饮食档案已保存')
  } catch {
    // 拦截器已提示
  } finally {
    nutritionSaving.value = false
  }
}

function splitByDelimiter(text: string): string[] {
  return text
    .split(/[,，、\s]+/)
    .map((s) => s.trim())
    .filter(Boolean)
}

const allergySummary = computed(() => nutritionForm.allergies.map((code) => ALLERGEN_LABELS[code] ?? code))

/* ==================== 页面骨架 ==================== */

const route = useRoute()
const router = useRouter()
const preferencesTab = 'training-preferences'
const activeTab = ref(route.query.tab === preferencesTab ? preferencesTab : 'basic')

watch(() => route.query.tab, (tab) => {
  if (tab === preferencesTab) activeTab.value = preferencesTab
  else if (activeTab.value === preferencesTab) activeTab.value = 'basic'
})

/** 首次切换到某 tab 时才加载其数据 */
const loadedTabs = new Set<string>(['basic'])

function handleTabChange(name: string | number) {
  const key = String(name)
  if (key === preferencesTab && route.query.tab !== preferencesTab) {
    void router.replace({ query: { ...route.query, tab: preferencesTab } })
  } else if (key !== preferencesTab && route.query.tab === preferencesTab) {
    void router.replace({ query: { ...route.query, tab: undefined } })
  }
  if (loadedTabs.has(key)) return
  loadedTabs.add(key)
  if (key === 'metrics') void loadMetrics()
  else if (key === 'constraints') void loadConstraints()
  else if (key === 'nutrition') void loadNutrition()
}

const profileTitle = computed(() => {
  if (profileError.value) return '健康档案'
  return profileExists.value ? '编辑健康档案' : '建立健康档案'
})

const profileStateLabel = computed(() => {
  if (profileLoading.value) return '读取中'
  if (profileError.value) return '读取失败'
  return profileExists.value ? '已建档' : '未建档'
})

onMounted(() => {
  void loadProfile()
})
</script>

<template>
  <div class="sg-home profile-page">
    <HomeNav />

    <main class="profile-main">
      <header class="profile-head">
        <div class="profile-head__copy">
          <p class="profile-kicker">体质档案</p>
          <h1>健康档案</h1>
          <p class="profile-lede">基础信息、身体指标、伤病限制与饮食边界，是教练判断强度与动作的依据，也决定哪些动作不该出现在你的计划里。</p>
        </div>
        <div class="profile-summary" aria-label="档案概况">
          <div class="summary-row">
            <span>建档状态</span>
            <b class="summary-state">{{ profileStateLabel }}</b>
          </div>
          <div class="summary-row">
            <span>最近更新</span>
            <b class="summary-date">{{ profileError ? '—' : profileUpdatedText }}</b>
          </div>
        </div>
      </header>

      <p class="privacy-note">
        健康限制等敏感信息仅用于安全判断与强度调整，不会作为医疗诊断依据。
      </p>

      <el-tabs v-model="activeTab" class="profile-tabs" @tab-change="handleTabChange">
        <!-- 基础档案 -->
        <el-tab-pane label="基础档案" name="basic">
          <section class="record-sheet" aria-label="基础档案">
            <header class="sheet-head">
              <div>
                <p class="section-kicker">登记表</p>
                <h2>{{ profileTitle }}</h2>
              </div>
            </header>

            <div v-if="profileLoading" class="sheet-skeleton" aria-busy="true" aria-label="正在加载健康档案">
              <span class="skeleton-line skeleton-line--wide"></span>
              <span class="skeleton-line skeleton-line--block"></span>
            </div>

            <div v-else-if="profileError" class="sheet-state" role="alert">
              <p class="section-kicker">连接中断</p>
              <h2>档案没有加载出来。</h2>
              <p>检查网络后重新加载。已保存的档案不会因为这次失败而丢失。</p>
              <button type="button" class="btn btn--ink" @click="loadProfile">重新加载</button>
            </div>

            <template v-else>
              <div class="identity-strip" aria-label="档案概览">
                <div class="identity-item">
                  <span>年龄</span>
                  <b>{{ profileAge !== null ? profileAge : '—' }}<small v-if="profileAge !== null"> 岁</small></b>
                </div>
                <div class="identity-item">
                  <span>身高</span>
                  <b>{{ profileForm.heightCm }}<small> cm</small></b>
                </div>
                <div class="identity-item">
                  <span>体重</span>
                  <b>{{ profileForm.weightKg }}<small> kg</small></b>
                </div>
                <div class="identity-item">
                  <span>BMI</span>
                  <b>{{ bmi !== null ? bmi.toFixed(1) : '—' }}<small v-if="bmiBand"> {{ bmiBand }}</small></b>
                </div>
                <div class="identity-item">
                  <span>训练经验</span>
                  <b class="identity-text">{{ experienceLabel }}</b>
                </div>
              </div>

              <el-form
                ref="profileFormRef"
                :model="profileForm"
                :rules="profileRules"
                label-position="top"
                class="record-form"
              >
                <div class="field-grid">
                  <el-form-item label="性别" prop="gender">
                    <el-select v-model="profileForm.gender" class="field-control" aria-label="性别">
                      <el-option v-for="o in genderOptions" :key="o.value" :label="o.label" :value="o.value" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="出生日期" prop="birthDate">
                    <el-date-picker
                      v-model="profileForm.birthDate"
                      type="date"
                      value-format="YYYY-MM-DD"
                      placeholder="选择日期"
                      :disabled-date="(d: Date) => d.getTime() > Date.now()"
                      class="field-control"
                      aria-label="出生日期"
                    />
                  </el-form-item>
                  <el-form-item label="训练经验" prop="trainingExperience">
                    <el-select v-model="profileForm.trainingExperience" class="field-control" aria-label="训练经验">
                      <el-option v-for="o in experienceOptions" :key="o.value" :label="o.label" :value="o.value" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="身高（cm）" prop="heightCm">
                    <el-input-number
                      v-model="profileForm.heightCm"
                      :min="50"
                      :max="250"
                      :step="1"
                      :precision="1"
                      controls-position="right"
                      class="field-control"
                      aria-label="身高"
                    />
                  </el-form-item>
                  <el-form-item label="体重（kg）" prop="weightKg">
                    <el-input-number
                      v-model="profileForm.weightKg"
                      :min="25"
                      :max="300"
                      :step="0.5"
                      :precision="1"
                      controls-position="right"
                      class="field-control"
                      aria-label="体重"
                    />
                  </el-form-item>
                  <el-form-item label="每周训练天数" prop="weeklyTrainingDays">
                    <el-select v-model="profileForm.weeklyTrainingDays" class="field-control" aria-label="每周训练天数">
                      <el-option v-for="o in dayOptions" :key="o.value" :label="o.label" :value="o.value" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="单次最长训练时长（分钟）" prop="maxSessionMinutes">
                    <el-input-number
                      v-model="profileForm.maxSessionMinutes"
                      :min="15"
                      :max="240"
                      :step="5"
                      controls-position="right"
                      class="field-control"
                      aria-label="单次最长训练时长"
                    />
                  </el-form-item>
                  <el-form-item label="训练目标（可多选）" prop="goals" class="field-wide">
                    <el-select
                      v-model="profileForm.goals"
                      multiple
                      class="field-control"
                      aria-label="训练目标"
                      placeholder="至少选择一个目标"
                    >
                      <el-option v-for="o in goalOptions" :key="o.value" :label="o.label" :value="o.value" />
                    </el-select>
                  </el-form-item>
                </div>

                <div class="goal-line">
                  <span class="goal-line__label">当前目标</span>
                  <div class="stamp-row">
                    <span v-for="goal in goalLabels" :key="goal" class="stamp stamp--goal">{{ goal }}</span>
                    <span v-if="!goalLabels.length" class="muted">还没有选择训练目标</span>
                  </div>
                </div>

                <footer class="sheet-actions">
                  <p class="sheet-hint">保存后，AI 教练会按最新的身高、体重与目标重算训练与饮食建议。</p>
                  <button type="button" class="btn btn--ink" :disabled="profileSaving" @click="saveProfile">
                    {{ profileSaving ? '保存中…' : profileExists ? '保存修改' : '建立档案' }}
                  </button>
                </footer>
              </el-form>
            </template>
          </section>
        </el-tab-pane>

        <!-- 身体指标 -->
        <el-tab-pane label="身体指标" name="metrics" lazy>
          <section class="record-sheet" aria-label="身体指标">
            <header class="sheet-head">
              <div>
                <p class="section-kicker">指标台账</p>
                <h2>身体指标</h2>
              </div>
              <button type="button" class="btn btn--line btn--small" @click="openMetricDialog">添加记录</button>
            </header>

            <p class="sheet-lede">按测量时间倒序记录体重、体脂与腰围，用于观察趋势而不是单次数字。</p>

            <div v-if="metricsLoading" class="sheet-skeleton" aria-busy="true" aria-label="正在加载身体指标">
              <span v-for="n in 4" :key="n" class="skeleton-row"></span>
            </div>

            <div v-else-if="metricsError" class="sheet-state" role="alert">
              <p class="section-kicker">连接中断</p>
              <h2>指标记录没有加载出来。</h2>
              <p>检查网络后重新加载；已保存的记录不会丢失。</p>
              <button type="button" class="btn btn--ink" @click="loadMetrics">重新加载</button>
            </div>

            <div v-else-if="metrics.length === 0" class="sheet-state sheet-state--empty">
              <p class="section-kicker">台账为空</p>
              <h2>还没有身体指标记录。</h2>
              <p>添加第一条记录后，这里会按时间列出体重、体脂率与腰围。</p>
              <button type="button" class="btn btn--ink" @click="openMetricDialog">添加记录</button>
            </div>

            <template v-else>
              <div v-if="latestMetric" class="latest-strip" aria-label="最近一次测量">
                <div class="latest-copy">
                  <p class="section-kicker">最近一次</p>
                  <p class="latest-date">{{ formatDateTime(latestMetric.measuredAt) }}</p>
                </div>
                <div class="latest-figures">
                  <div class="latest-figure">
                    <span>体重</span>
                    <b>{{ latestMetric.weightKg }}<small> kg</small></b>
                  </div>
                  <div class="latest-figure">
                    <span>体脂率</span>
                    <b>{{ showMetric(latestMetric.bodyFatPercent, ' %') }}</b>
                  </div>
                  <div class="latest-figure">
                    <span>腰围</span>
                    <b>{{ showMetric(latestMetric.waistCm, ' cm') }}</b>
                  </div>
                </div>
              </div>

              <table class="metric-table">
                <thead>
                  <tr>
                    <th class="col-when" scope="col">测量时间</th>
                    <th scope="col">体重</th>
                    <th scope="col">体脂率</th>
                    <th scope="col">腰围</th>
                    <th class="col-note" scope="col">备注</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="row in metrics" :key="row.id">
                    <td class="col-when">
                      <span class="metric-date">{{ metricDate(row.measuredAt).date }}</span>
                      <span class="metric-time">{{ metricDate(row.measuredAt).time }}</span>
                    </td>
                    <td class="metric-value">{{ row.weightKg }}<small> kg</small></td>
                    <td class="metric-value">{{ showMetric(row.bodyFatPercent, ' %') }}</td>
                    <td class="metric-value">{{ showMetric(row.waistCm, ' cm') }}</td>
                    <td class="col-note">{{ row.note || '—' }}</td>
                  </tr>
                </tbody>
              </table>

              <div v-if="metricsPages > 1" class="pager">
                <button type="button" class="text-link" :disabled="metricsPage <= 1" @click="goMetricsPage(metricsPage - 1)">上一页</button>
                <span>第 {{ metricsPage }} / {{ metricsPages }} 页 · 共 {{ metricsTotal }} 条</span>
                <button type="button" class="text-link" :disabled="metricsPage >= metricsPages" @click="goMetricsPage(metricsPage + 1)">下一页</button>
              </div>
            </template>
          </section>
        </el-tab-pane>

        <!-- 健康限制 -->
        <el-tab-pane label="健康限制" name="constraints" lazy>
          <section class="record-sheet" aria-label="健康限制">
            <header class="sheet-head">
              <div>
                <p class="section-kicker">安全边界</p>
                <h2>身体限制与伤病</h2>
              </div>
              <button type="button" class="btn btn--line btn--small" @click="addConstraint">添加限制</button>
            </header>

            <p class="sheet-lede">疼痛、伤病和特殊情况会直接改变动作选择与强度上限。关闭「生效」可以暂时停用一条记录，而不删除它。</p>

            <div v-if="constraintsLoading" class="sheet-skeleton" aria-busy="true" aria-label="正在加载健康限制">
              <span v-for="n in 3" :key="n" class="skeleton-row"></span>
            </div>

            <div v-else-if="constraintsError" class="sheet-state" role="alert">
              <p class="section-kicker">连接中断</p>
              <h2>健康限制没有加载出来。</h2>
              <p>为避免在看不到旧记录的情况下覆盖保存，这里暂不显示编辑表单。</p>
              <button type="button" class="btn btn--ink" @click="loadConstraints">重新加载</button>
            </div>

            <template v-else>
              <div class="constraint-summary">
                <span class="stamp stamp--active">生效中 {{ activeConstraints.length }}</span>
                <span class="stamp">已停用 {{ inactiveConstraints.length }}</span>
              </div>

              <div v-if="constraintsForm.constraints.length === 0" class="sheet-state sheet-state--empty">
                <p class="section-kicker">没有记录</p>
                <h2>目前没有身体限制。</h2>
                <p>如有疼痛、伤病或特殊情况，请添加一条；AI 会据此调整训练方案。</p>
                <button type="button" class="btn btn--ink" @click="addConstraint">添加限制</button>
              </div>

              <ol v-else class="constraint-list">
                <li
                  v-for="(c, index) in constraintsForm.constraints"
                  :key="index"
                  class="constraint-row"
                  :class="{ 'is-inactive': !c.active }"
                >
                  <div class="constraint-index" aria-hidden="true">{{ String(index + 1).padStart(2, '0') }}</div>
                  <div class="constraint-body">
                    <div class="constraint-title">
                      <span class="stamp" :class="severityClass(c.severity)">
                        {{ SEVERITY_LABELS[c.severity] ?? c.severity }}
                      </span>
                      <b>{{ CONSTRAINT_TYPE_LABELS[c.type] ?? c.type }} · {{ BODY_PART_LABELS[c.bodyPart] ?? c.bodyPart }}</b>
                      <span v-if="!c.active" class="constraint-off">已停用</span>
                    </div>

                    <div class="constraint-fields">
                      <label class="field">
                        <span>类型</span>
                        <el-select v-model="c.type" class="field-control field-control--sm" aria-label="限制类型">
                          <el-option v-for="o in constraintTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
                        </el-select>
                      </label>
                      <label class="field">
                        <span>部位</span>
                        <el-select v-model="c.bodyPart" class="field-control field-control--sm" aria-label="限制部位">
                          <el-option v-for="o in bodyPartOptions" :key="o.value" :label="o.label" :value="o.value" />
                        </el-select>
                      </label>
                      <label class="field">
                        <span>严重程度</span>
                        <el-select v-model="c.severity" class="field-control field-control--sm" aria-label="严重程度">
                          <el-option v-for="o in severityOptions" :key="o.value" :label="o.label" :value="o.value" />
                        </el-select>
                      </label>
                      <label class="field field--wide">
                        <span>说明</span>
                        <el-input
                          v-model="c.description"
                          maxlength="100"
                          placeholder="如：深蹲时膝盖不适"
                          class="field-control"
                          aria-label="限制说明"
                        />
                      </label>
                    </div>

                    <div class="constraint-foot">
                      <label class="switch-line">
                        <el-switch v-model="c.active" size="small" aria-label="是否生效" />
                        <span>{{ c.active ? '生效中' : '已停用' }}</span>
                      </label>
                      <button type="button" class="text-link text-link--danger" @click="removeConstraint(index)">
                        删除这条
                      </button>
                    </div>
                  </div>
                </li>
              </ol>

              <div class="notice-field">
                <label for="medical-notice">医疗情况说明（选填）</label>
                <el-input
                  id="medical-notice"
                  v-model="constraintsForm.medicalNotice"
                  type="textarea"
                  :rows="2"
                  maxlength="200"
                  show-word-limit
                  placeholder="如已知慢性疾病、手术史等。该信息仅用于安全判断"
                />
              </div>

              <footer class="sheet-actions">
                <p class="sheet-hint">保存会提交当前整份限制清单，包括已停用的记录。</p>
                <button type="button" class="btn btn--ink" :disabled="constraintsSaving" @click="saveConstraints">
                  {{ constraintsSaving ? '保存中…' : '保存健康限制' }}
                </button>
              </footer>
            </template>
          </section>
        </el-tab-pane>

        <!-- 饮食档案 -->
        <el-tab-pane label="饮食档案" name="nutrition" lazy>
          <section class="record-sheet" aria-label="饮食档案">
            <header class="sheet-head">
              <div>
                <p class="section-kicker">饮食边界</p>
                <h2>饮食偏好与过敏</h2>
              </div>
              <span v-if="allergySummary.length" class="stamp stamp--alert">过敏 {{ allergySummary.length }}</span>
            </header>

            <p class="sheet-lede">过敏原会被严格排除；饮食限制和偏好用于在可选范围内调整方案。分隔符可以是顿号、逗号或空格。</p>

            <div v-if="nutritionLoading" class="sheet-skeleton" aria-busy="true" aria-label="正在加载饮食档案">
              <span class="skeleton-line skeleton-line--wide"></span>
              <span class="skeleton-line skeleton-line--block"></span>
            </div>

            <div v-else>
              <div v-if="nutritionError" class="inline-alert" role="alert">
                <span>饮食档案没有读取成功，下面显示的是默认值；直接保存会覆盖服务端原有记录。</span>
                <button type="button" class="text-link" @click="loadNutrition">重新读取</button>
              </div>

              <el-form
                ref="nutritionFormRef"
                :model="nutritionForm"
                :rules="nutritionRules"
                label-position="top"
                class="record-form"
              >
                <div class="field-grid">
                  <el-form-item label="饮食类型" prop="dietType">
                    <el-select v-model="nutritionForm.dietType" class="field-control" aria-label="饮食类型">
                      <el-option v-for="o in dietTypeOptions" :key="o.value" :label="o.label" :value="o.value" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="每日饮水目标（ml）" prop="dailyWaterMlTarget">
                    <el-input-number
                      v-model="nutritionForm.dailyWaterMlTarget"
                      :min="500"
                      :max="5000"
                      :step="100"
                      controls-position="right"
                      class="field-control"
                      aria-label="每日饮水目标"
                    />
                  </el-form-item>
                  <el-form-item label="食物过敏（可多选）" prop="allergies" class="field-wide">
                    <el-select
                      v-model="nutritionForm.allergies"
                      multiple
                      class="field-control"
                      aria-label="食物过敏"
                      placeholder="没有过敏原可留空"
                    >
                      <el-option v-for="o in allergenOptions" :key="o.value" :label="o.label" :value="o.value" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="饮食限制（可多选）" prop="restrictions" class="field-wide">
                    <el-select
                      v-model="nutritionForm.restrictions"
                      multiple
                      class="field-control"
                      aria-label="饮食限制"
                      placeholder="没有额外限制可留空"
                    >
                      <el-option v-for="o in restrictionOptions" :key="o.value" :label="o.label" :value="o.value" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="不喜欢的食物">
                    <el-input
                      v-model="nutritionForm.dislikedFoodsText"
                      class="field-control"
                      placeholder="如：香菜、动物内脏、芹菜"
                    />
                  </el-form-item>
                  <el-form-item label="偏好的菜系">
                    <el-input
                      v-model="nutritionForm.preferredCuisinesText"
                      class="field-control"
                      placeholder="如：家常菜、粤菜、日料"
                    />
                  </el-form-item>
                </div>

                <div class="goal-line">
                  <span class="goal-line__label">过敏原</span>
                  <div class="stamp-row">
                    <span v-for="item in allergySummary" :key="item" class="stamp stamp--alert">{{ item }}</span>
                    <span v-if="!allergySummary.length" class="muted">没有登记过敏原</span>
                  </div>
                </div>

                <footer class="sheet-actions">
                  <p class="sheet-hint">过敏原与饮食限制会直接进入餐食筛选条件。</p>
                  <button type="button" class="btn btn--ink" :disabled="nutritionSaving" @click="saveNutrition">
                    {{ nutritionSaving ? '保存中…' : '保存饮食档案' }}
                  </button>
                </footer>
              </el-form>
            </div>
          </section>
        </el-tab-pane>

        <el-tab-pane label="训练偏好" :name="preferencesTab" lazy>
          <TrainingPreferences :active="activeTab === preferencesTab" />
        </el-tab-pane>
      </el-tabs>
    </main>

    <!-- 添加身体指标 -->
    <el-dialog
      v-model="metricDialogVisible"
      class="metric-dialog"
      width="500px"
      :close-on-click-modal="false"
    >
      <template #header>
        <div class="dialog-head">
          <p class="section-kicker">补记一次测量</p>
          <h2>添加身体指标</h2>
          <p>体脂率与腰围可以留空，只记体重也能看到趋势。</p>
        </div>
      </template>

      <el-form ref="metricFormRef" :model="metricForm" :rules="metricRules" label-position="top">
        <div class="field-grid field-grid--two">
          <el-form-item label="测量时间" prop="measuredAt" class="field-wide">
            <el-date-picker
              v-model="metricForm.measuredAt"
              type="datetime"
              placeholder="选择时间"
              class="field-control"
              aria-label="测量时间"
            />
          </el-form-item>
          <el-form-item label="体重（kg）" prop="weightKg">
            <el-input-number
              v-model="metricForm.weightKg"
              :min="25"
              :max="300"
              :step="0.1"
              :precision="1"
              controls-position="right"
              class="field-control"
              aria-label="体重"
            />
          </el-form-item>
          <el-form-item label="体脂率（%）" prop="bodyFatPercent">
            <el-input-number
              v-model="metricForm.bodyFatPercent"
              :min="1"
              :max="60"
              :step="0.1"
              :precision="1"
              controls-position="right"
              class="field-control"
              aria-label="体脂率"
            />
          </el-form-item>
          <el-form-item label="腰围（cm）" prop="waistCm">
            <el-input-number
              v-model="metricForm.waistCm"
              :min="40"
              :max="200"
              :step="0.5"
              :precision="1"
              controls-position="right"
              class="field-control"
              aria-label="腰围"
            />
          </el-form-item>
          <el-form-item label="备注">
            <el-input v-model="metricForm.note" maxlength="50" placeholder="如：晨起空腹" class="field-control" />
          </el-form-item>
        </div>
      </el-form>

      <template #footer>
        <div class="dialog-footer">
          <button type="button" class="btn btn--quiet" @click="metricDialogVisible = false">取消</button>
          <button type="button" class="btn btn--ink" :disabled="metricSaving" @click="submitMetric">
            {{ metricSaving ? '保存中…' : '保存记录' }}
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* ==================== 页面骨架 ==================== */

.profile-page {
  min-height: 100vh;
  background: var(--sg-paper);
  color: var(--sg-ink);
  font-family: var(--sg-font-body);
}

.profile-main {
  width: min(100% - 80px, var(--sg-container));
  margin: 0 auto;
  padding: 38px 0 72px;
}

.profile-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 28px;
  padding-bottom: 25px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.profile-kicker,
.section-kicker {
  margin: 0 0 7px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.16em;
}

.profile-head h1 {
  margin: 0;
  font-size: clamp(36px, 4.4vw, 54px);
  font-weight: 600;
  letter-spacing: -0.045em;
  line-height: 1;
}

.profile-lede {
  max-width: 620px;
  margin: 14px 0 0;
  color: var(--sg-ink-2);
  font-size: 13.5px;
  line-height: 1.8;
}

.profile-summary {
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
  font-size: 26px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  line-height: 1;
  white-space: nowrap;
}

.summary-state {
  letter-spacing: 0.02em;
}

.summary-date {
  font-size: 17px !important;
  letter-spacing: 0.01em;
}

.privacy-note {
  margin: 0;
  padding: 13px 0;
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-ink-3);
  font-size: 11px;
  line-height: 1.7;
}

.privacy-note::before {
  content: '说明';
  display: inline-block;
  margin-right: 9px;
  padding: 1px 5px;
  border: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-2);
  font-size: 8.5px;
  letter-spacing: 0.08em;
  vertical-align: 1px;
}

/* ==================== 页签 ==================== */

.profile-tabs :deep(.el-tabs__header) {
  margin: 0 0 26px;
  border-bottom: 1px solid var(--sg-rule);
}

.profile-tabs :deep(.el-tabs__nav-wrap::after) {
  display: none;
}

.profile-tabs :deep(.el-tabs__item) {
  height: 46px;
  padding: 0 23px 0 0;
  color: var(--sg-ink-3);
  font-size: 11.5px;
  font-weight: 400;
}

.profile-tabs :deep(.el-tabs__item:first-child) {
  padding-left: 0;
}

.profile-tabs :deep(.el-tabs__item.is-active) {
  color: var(--sg-ink);
  font-weight: 600;
}

.profile-tabs :deep(.el-tabs__active-bar) {
  height: 2px;
  background: var(--sg-signal);
}

/* ==================== 登记表 ==================== */

.record-sheet {
  padding-bottom: 4px;
}

.sheet-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
  padding-bottom: 12px;
  border-bottom: 2px solid var(--sg-ink);
}

.sheet-head h2 {
  margin: 0;
  font-size: clamp(25px, 3vw, 32px);
  font-weight: 600;
  letter-spacing: -0.04em;
  line-height: 1.1;
}

.sheet-lede {
  max-width: 640px;
  margin: 13px 0 0;
  color: var(--sg-ink-3);
  font-size: 11.5px;
  line-height: 1.8;
}

/* ==================== 概览条 ==================== */

.identity-strip {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 1px;
  margin-top: 18px;
  border: 1px solid var(--sg-rule);
  background: var(--sg-rule);
}

.identity-item {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 12px 14px;
  background: var(--sg-surface);
}

.identity-item span {
  color: var(--sg-ink-3);
  font-size: 9px;
  letter-spacing: 0.04em;
}

.identity-item b {
  font-family: var(--sg-font-display);
  font-size: 24px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  line-height: 1;
}

.identity-item b small {
  margin-left: 3px;
  color: var(--sg-ink-3);
  font-family: var(--sg-font-body);
  font-size: 9px;
  font-weight: 400;
}

.identity-item .identity-text {
  font-family: var(--sg-font-body);
  font-size: 12px;
  font-weight: 500;
  line-height: 1.4;
}

/* ==================== 表单 ==================== */

.record-form {
  margin-top: 20px;
}

.field-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 0 20px;
}

.field-wide {
  grid-column: span 2;
}

.record-form :deep(.el-form-item) {
  margin-bottom: 16px;
}

.record-form :deep(.el-form-item__label) {
  padding-bottom: 5px;
  color: var(--sg-ink-3);
  font-size: 9.5px;
  font-weight: 400;
  letter-spacing: 0.04em;
  line-height: 1.4;
}

.record-form :deep(.el-form-item__error) {
  padding-top: 3px;
  font-size: 9px;
}

:deep(.field-control) {
  width: 100%;
}

.profile-page :deep(.el-input__wrapper),
.profile-page :deep(.el-select__wrapper),
.profile-page :deep(.el-textarea__inner) {
  border-radius: 1px;
  background: var(--sg-surface);
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

.profile-page :deep(.el-input__wrapper),
.profile-page :deep(.el-select__wrapper) {
  min-height: 34px;
}

.profile-page :deep(.el-input__wrapper.is-focus),
.profile-page :deep(.el-select__wrapper.is-focused),
.profile-page :deep(.el-textarea__inner:focus) {
  box-shadow: 0 0 0 1px var(--sg-ink) inset;
}

.profile-page :deep(.el-input__inner),
.profile-page :deep(.el-textarea__inner) {
  color: var(--sg-ink);
  font-size: 12px;
}

.profile-page :deep(.el-input-number .el-input__inner) {
  font-variant-numeric: tabular-nums;
  text-align: left;
}

.profile-page :deep(.el-input-number__decrease),
.profile-page :deep(.el-input-number__increase) {
  border-radius: 0;
  background: var(--sg-paper);
}

.profile-page :deep(.el-form-item.is-error .el-input__wrapper),
.profile-page :deep(.el-form-item.is-error .el-select__wrapper) {
  box-shadow: 0 0 0 1px var(--sg-signal) inset;
}

.goal-line {
  display: flex;
  align-items: baseline;
  gap: 14px;
  margin-top: 4px;
  padding: 13px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
}

.goal-line__label {
  flex: none;
  color: var(--sg-ink-3);
  font-size: 9.5px;
  letter-spacing: 0.04em;
}

.stamp-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.sheet-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  padding-top: 16px;
}

.sheet-hint {
  max-width: 520px;
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 10px;
  line-height: 1.7;
}

/* ==================== 印章 / 标签 ==================== */

.stamp {
  display: inline-block;
  padding: 2px 6px;
  border: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 9px;
  letter-spacing: 0.05em;
  line-height: 1.3;
  white-space: nowrap;
}

.stamp--active {
  border-color: var(--sg-positive);
  color: var(--sg-positive);
  transform: rotate(-1.5deg);
}

.stamp--alert {
  border-color: var(--sg-signal);
  color: var(--sg-signal);
  transform: rotate(-1.5deg);
}

.stamp--goal {
  color: var(--sg-ink-2);
}

.severity-mild {
  border-color: var(--sg-rule-strong);
  color: var(--sg-ink-2);
}

.severity-moderate {
  border-color: var(--sg-yellow);
  color: var(--sg-yellow);
}

.severity-severe {
  border-color: var(--sg-signal);
  color: var(--sg-signal);
  transform: rotate(-2deg);
}

.muted {
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 10px;
  line-height: 1.6;
}

/* ==================== 加载 / 空 / 错误 ==================== */

.sheet-skeleton {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 22px 0;
}

.skeleton-line {
  display: block;
  height: 12px;
  background: var(--sg-rule);
  opacity: 0.6;
  animation: skeleton-pulse 1.4s ease-in-out infinite;
}

.skeleton-line--wide {
  width: 62%;
}

.skeleton-line--block {
  height: 148px;
}

.skeleton-row {
  display: block;
  height: 46px;
  border-bottom: 1px solid var(--sg-rule);
  background: var(--sg-surface);
  opacity: 0.55;
  animation: skeleton-pulse 1.4s ease-in-out infinite;
}

@keyframes skeleton-pulse {
  0%, 100% { opacity: 0.3; }
  50% { opacity: 0.62; }
}

.sheet-state {
  padding: 34px 0 36px;
  border-bottom: 1px solid var(--sg-rule);
}

.sheet-state h2 {
  margin: 0;
  font-size: clamp(23px, 2.8vw, 29px);
  font-weight: 600;
  letter-spacing: -0.035em;
}

.sheet-state > p:not(.section-kicker) {
  max-width: 520px;
  margin: 11px 0 0;
  color: var(--sg-ink-2);
  font-size: 12.5px;
  line-height: 1.8;
}

.sheet-state .btn {
  margin-top: 17px;
}

.inline-alert {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  margin-top: 16px;
  padding: 11px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-signal);
  font-size: 10.5px;
  line-height: 1.7;
}

/* ==================== 身体指标 ==================== */

.latest-strip {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  margin-top: 18px;
  padding: 15px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
}

.latest-copy .section-kicker {
  margin-bottom: 5px;
}

.latest-date {
  margin: 0;
  font-family: var(--sg-font-display);
  font-size: 21px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.01em;
}

.latest-figures {
  display: flex;
  gap: 34px;
}

.latest-figure {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.latest-figure span {
  color: var(--sg-ink-3);
  font-size: 9px;
}

.latest-figure b {
  font-family: var(--sg-font-display);
  font-size: 25px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  line-height: 1;
}

.latest-figure b small {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-body);
  font-size: 9px;
  font-weight: 400;
}

.metric-table {
  width: 100%;
  margin-top: 4px;
  border-collapse: collapse;
  table-layout: fixed;
  text-align: left;
}

.metric-table th {
  padding: 9px 14px 9px 0;
  border-bottom: 1px solid var(--sg-rule-strong);
  color: var(--sg-ink-3);
  font-size: 9.5px;
  font-weight: 400;
  letter-spacing: 0.06em;
}

.metric-table td {
  padding: 11px 14px 11px 0;
  border-bottom: 1px solid var(--sg-rule);
  vertical-align: baseline;
  color: var(--sg-ink-2);
  font-size: 11px;
  line-height: 1.5;
}

.metric-table tbody tr:hover {
  background: rgba(217, 221, 212, 0.28);
}

.metric-table th:last-child,
.metric-table td:last-child {
  padding-right: 0;
}

.col-when {
  width: 26%;
}

.col-note {
  width: 30%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.metric-date {
  display: block;
  color: var(--sg-ink);
  font-family: var(--sg-font-display);
  font-size: 14px;
  font-variant-numeric: tabular-nums;
}

.metric-time {
  color: var(--sg-ink-3);
  font-size: 9px;
  font-variant-numeric: tabular-nums;
}

.metric-value {
  font-family: var(--sg-font-display);
  font-size: 16px !important;
  font-variant-numeric: tabular-nums;
}

.metric-value small {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-body);
  font-size: 9px;
}

/* ==================== 健康限制 ==================== */

.constraint-summary {
  display: flex;
  gap: 7px;
  padding: 14px 0 0;
}

.constraint-list {
  margin: 16px 0 0;
  padding: 0;
  list-style: none;
}

.constraint-row {
  display: grid;
  grid-template-columns: 46px minmax(0, 1fr);
  gap: 0 14px;
  padding: 15px 0 13px;
  border-bottom: 1px solid var(--sg-rule);
}

.constraint-row.is-inactive {
  opacity: 0.6;
}

.constraint-index {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 15px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.04em;
}

.constraint-body {
  min-width: 0;
}

.constraint-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.constraint-title b {
  font-size: 12.5px;
  font-weight: 600;
}

.constraint-off {
  color: var(--sg-ink-3);
  font-size: 9.5px;
}

.constraint-fields {
  display: grid;
  grid-template-columns: 120px 110px 110px minmax(0, 1fr);
  gap: 10px 12px;
  margin-top: 10px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.field > span {
  color: var(--sg-ink-3);
  font-size: 9px;
  letter-spacing: 0.04em;
}

:deep(.field-control--sm .el-select__wrapper) {
  min-height: 30px;
}

.constraint-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-top: 11px;
}

.switch-line {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--sg-ink-3);
  font-size: 9.5px;
  cursor: pointer;
}

.profile-page :deep(.el-switch.is-checked .el-switch__core) {
  border-color: var(--sg-positive);
  background: var(--sg-positive);
}

.text-link--danger {
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal-soft);
}

.text-link--danger:hover {
  text-decoration-color: var(--sg-signal);
}

.notice-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--sg-rule);
}

.notice-field > label {
  color: var(--sg-ink-3);
  font-size: 9.5px;
  letter-spacing: 0.04em;
}

/* ==================== 按钮 ==================== */

.btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 38px;
  padding: 0 18px;
  border: 1px solid transparent;
  border-radius: 1px;
  background: transparent;
  color: var(--sg-ink);
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  line-height: 1.2;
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

.btn--quiet {
  color: var(--sg-ink-2);
}

.btn--quiet:hover {
  color: var(--sg-ink);
}

.btn--small {
  min-height: 32px;
  padding: 0 13px;
  font-size: 11px;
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

/* ==================== 弹层 ==================== */

:global(.metric-dialog) {
  display: flex;
  flex-direction: column;
  max-height: calc(100vh - 24px);
  border: 1px solid var(--sg-rule-strong);
  border-radius: 2px;
  background: var(--sg-paper);
  color: var(--sg-ink);
}

:global(.metric-dialog .el-dialog__header) {
  flex: none;
  margin: 0;
  padding: 24px 28px 0;
}

:global(.metric-dialog .el-dialog__body) {
  flex: 1 1 auto;
  overflow-y: auto;
  padding: 0 28px 20px;
}

:global(.metric-dialog .el-dialog__footer) {
  flex: none;
  padding: 0 28px 24px;
}

.dialog-head {
  padding-bottom: 16px;
  border-bottom: 1px solid var(--sg-rule-strong);
}

.dialog-head h2 {
  margin: 0;
  font-size: clamp(24px, 3vw, 30px);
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

.metric-dialog .field-grid--two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  margin-top: 18px;
}

:global(.metric-dialog .el-form-item) {
  margin-bottom: 14px;
}

:global(.metric-dialog .el-form-item__label) {
  padding-bottom: 5px;
  color: var(--sg-ink-3);
  font-size: 9.5px;
  font-weight: 400;
  line-height: 1.4;
}

:global(.metric-dialog .el-form-item__error) {
  padding-top: 3px;
  font-size: 9px;
}

:global(.metric-dialog .el-input__wrapper),
:global(.metric-dialog .el-textarea__inner) {
  border-radius: 1px;
  background: var(--sg-surface);
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

:global(.metric-dialog .el-input__wrapper) {
  min-height: 34px;
}

:global(.metric-dialog .el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px var(--sg-ink) inset;
}

:global(.metric-dialog .el-input__inner) {
  color: var(--sg-ink);
  font-size: 12px;
}

:global(.metric-dialog .el-input-number .el-input__inner) {
  font-variant-numeric: tabular-nums;
  text-align: left;
}

.dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

/* ==================== 响应式 ==================== */

@media (max-width: 1080px) {
  .profile-main {
    width: min(100% - 56px, var(--sg-container));
  }

  .field-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .field-wide {
    grid-column: span 2;
  }

  .identity-strip {
    grid-template-columns: repeat(5, minmax(0, 1fr));
  }

  .constraint-fields {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 900px) {
  .profile-main {
    width: min(100% - 36px, var(--sg-container));
    padding-top: 28px;
    padding-bottom: 52px;
  }

  .profile-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 18px;
  }

  .profile-summary {
    gap: 30px;
    padding-left: 0;
    padding-top: 14px;
    border-top: 1px solid var(--sg-rule);
    border-left: 0;
  }

  .identity-strip {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  /* 5 项在 3 列下把最后一项拉满，避免末行留出空白格 */
  .identity-item:nth-child(5) {
    grid-column: span 2;
  }

  .latest-strip {
    align-items: flex-start;
    flex-direction: column;
    gap: 14px;
  }

  .latest-figures {
    gap: 28px;
  }
}

@media (max-width: 600px) {
  .profile-main {
    width: calc(100% - 32px);
    padding-top: 22px;
  }

  .profile-kicker,
  .section-kicker {
    font-size: 9.5px;
  }

  .profile-head h1 {
    font-size: 36px;
  }

  .profile-lede {
    margin-top: 10px;
    font-size: 12.5px;
  }

  .summary-row b {
    font-size: 22px;
  }

  .summary-date {
    font-size: 15px !important;
  }

  .profile-tabs :deep(.el-tabs__header) {
    margin-bottom: 20px;
  }

  .profile-tabs :deep(.el-tabs__item) {
    height: 42px;
    padding-right: 15px;
    font-size: 10.5px;
  }

  .sheet-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 10px;
  }

  .sheet-head h2 {
    font-size: 25px;
  }

  .identity-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .identity-item {
    padding: 10px 12px;
  }

  .identity-item b {
    font-size: 21px;
  }

  .identity-item:last-child {
    grid-column: span 2;
  }

  .field-grid,
  .metric-dialog .field-grid--two {
    grid-template-columns: minmax(0, 1fr);
  }

  .field-wide {
    grid-column: span 1;
  }

  .goal-line {
    align-items: flex-start;
    flex-direction: column;
    gap: 8px;
  }

  .sheet-actions {
    align-items: stretch;
    flex-direction: column;
    gap: 12px;
  }

  .sheet-actions .btn {
    width: 100%;
  }

  .latest-figures {
    flex-wrap: wrap;
    gap: 20px 26px;
  }

  .metric-table th,
  .metric-table td {
    padding: 9px 8px 9px 0;
  }

  .col-when {
    width: 31%;
  }

  .col-note {
    display: none;
  }

  .metric-date {
    font-size: 12.5px;
  }

  .metric-value {
    font-size: 14px !important;
  }

  .constraint-row {
    grid-template-columns: 30px minmax(0, 1fr);
    gap: 0 10px;
  }

  .constraint-index {
    font-size: 12px;
  }

  .constraint-title b {
    font-size: 12px;
  }

  .constraint-fields {
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
    gap: 9px 10px;
  }

  .constraint-fields .field--wide {
    grid-column: span 2;
  }

  .notice-field {
    margin-top: 15px;
    padding-top: 13px;
  }

  .inline-alert {
    align-items: flex-start;
    flex-direction: column;
    gap: 7px;
  }

  :global(.metric-dialog) {
    width: calc(100% - 24px) !important;
    margin: 12px auto;
  }

  :global(.metric-dialog .el-dialog__header) {
    padding: 20px 18px 0;
  }

  :global(.metric-dialog .el-dialog__body) {
    padding: 0 18px 16px;
  }

  :global(.metric-dialog .el-dialog__footer) {
    padding: 0 18px 20px;
  }

  .dialog-footer .btn {
    flex: 1;
  }
}

@media (prefers-reduced-motion: reduce) {
  .skeleton-line,
  .skeleton-row {
    animation: none;
  }

  .btn,
  .text-link {
    transition: none;
  }
}
</style>
