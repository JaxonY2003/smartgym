<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getExercises } from '@/api/exercise'
import { addAvoidedExercise, getAvoidedExercises, removeAvoidedExercise } from '@/api/member'
import type { Exercise } from '@/types/api/exercise'
import type { AvoidedExercise } from '@/types/api/member'
import { ApiError } from '@/utils/request'

const props = defineProps<{ active: boolean }>()
const preferences = ref<AvoidedExercise[]>([])
const loaded = ref(false)
const loading = ref(false)
const loadFailed = ref(false)
const savedIds = computed(() => new Set(preferences.value.map((item) => item.exerciseId)))

const selectedExercise = ref<Exercise>()
const options = ref<Exercise[]>([])
const searching = ref(false)
const searchFailed = ref(false)
let searchVersion = 0

const adding = ref(false)
const removingId = ref<number>()
const busy = computed(() => loading.value || adding.value || removingId.value !== undefined)
const actionError = ref('')

async function loadPreferences() {
  if (busy.value) return
  loading.value = true
  loadFailed.value = false
  actionError.value = ''
  try {
    preferences.value = await getAvoidedExercises()
    loaded.value = true
  } catch {
    loadFailed.value = true
  } finally {
    loading.value = false
  }
}

async function searchExercises(value: string) {
  const keyword = value.trim()
  const version = ++searchVersion
  options.value = []
  searchFailed.value = false
  searching.value = !!keyword
  if (!keyword) return

  try {
    const result = await getExercises({ keyword, page: 1, pageSize: 20 })
    if (version === searchVersion) options.value = result.items
  } catch {
    if (version === searchVersion) searchFailed.value = true
  } finally {
    if (version === searchVersion) searching.value = false
  }
}

async function addExercise() {
  const exercise = selectedExercise.value
  if (!exercise || !loaded.value || loadFailed.value || busy.value || savedIds.value.has(exercise.id)) return

  adding.value = true
  actionError.value = ''
  try {
    await addAvoidedExercise(exercise.id)
    preferences.value.push({ exerciseId: exercise.id, exerciseName: exercise.name })
    selectedExercise.value = undefined
    ElMessage.success('已添加长期避开动作')
  } catch (error) {
    actionError.value = error instanceof ApiError && error.code === 'EXERCISE_NOT_FOUND'
      ? '该动作已不在目录中，请重新搜索并选择。'
      : '添加失败，请重试。'
  } finally {
    adding.value = false
  }
}

async function removeExercise(item: AvoidedExercise) {
  if (busy.value || loadFailed.value) return
  removingId.value = item.exerciseId
  actionError.value = ''
  try {
    await removeAvoidedExercise(item.exerciseId)
    preferences.value = preferences.value.filter((row) => row.exerciseId !== item.exerciseId)
    ElMessage.success('已移除长期避开动作')
  } catch {
    actionError.value = `暂时无法移除「${item.exerciseName}」，请重试。`
  } finally {
    removingId.value = undefined
  }
}

watch(() => props.active, (active) => {
  if (active) void loadPreferences()
}, { immediate: true })
</script>

<template>
  <el-card shadow="never">
    <template #header>
      <h3 class="preferences-heading">长期避开的动作</h3>
    </template>
    <p class="preferences-description">之后生成或调整训练计划时，Agent 会避开这些动作。</p>

    <div v-if="loadFailed" class="preferences-feedback">
      <span role="alert">暂时无法加载训练偏好。</span>
      <el-button size="small" @click="loadPreferences">重试</el-button>
    </div>
    <p v-else-if="loading" role="status" class="preferences-description">正在加载训练偏好…</p>

    <template v-if="loaded">
      <div class="preference-picker">
        <el-select
          v-model="selectedExercise"
          aria-label="搜索动作"
          value-key="id"
          remote
          filterable
          clearable
          :disabled="busy || loadFailed"
          :remote-method="searchExercises"
          :loading="searching"
          :no-match-text="searchFailed ? '搜索失败，请重新输入动作名称' : '没有匹配的动作'"
          placeholder="输入动作名称搜索"
        >
          <el-option
            v-for="exercise in options"
            :key="exercise.id"
            :label="exercise.name"
            :value="exercise"
            :disabled="savedIds.has(exercise.id)"
          >
            {{ exercise.name }}{{ savedIds.has(exercise.id) ? '（已添加）' : '' }}
          </el-option>
        </el-select>
        <el-button
          type="primary"
          :loading="adding"
          :disabled="busy || loadFailed || !selectedExercise || savedIds.has(selectedExercise.id)"
          @click="addExercise"
        >添加</el-button>
      </div>
      <p v-if="actionError" class="preferences-feedback" role="alert">{{ actionError }}</p>

      <ul v-if="preferences.length" aria-label="长期避开动作" class="preference-list">
        <li v-for="item in preferences" :key="item.exerciseId" class="preference-row">
          <span>{{ item.exerciseName }}</span>
          <el-button
            text
            type="danger"
            :aria-label="`移除 ${item.exerciseName}`"
            :loading="removingId === item.exerciseId"
            :disabled="busy || loadFailed"
            @click="removeExercise(item)"
          >移除</el-button>
        </li>
      </ul>
      <el-empty v-else-if="!loadFailed" description="还没有长期避开的动作" :image-size="72" />
    </template>
  </el-card>
</template>

<style scoped>
.preferences-heading {
  font-size: 1rem;
  margin: 0;
}
.preferences-description {
  margin: 0 0 16px;
  color: var(--el-text-color-secondary);
}
.preference-picker,
.preferences-feedback {
  display: flex;
  align-items: center;
  gap: 12px;
}
.preferences-feedback {
  color: var(--el-color-danger);
}
.preference-picker .el-select {
  flex: 1;
  min-width: 0;
  max-width: 360px;
}
.preference-list {
  padding: 0;
  margin: 16px 0 0;
  list-style: none;
  border-top: 1px solid var(--el-border-color-lighter);
}
.preference-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
  overflow-wrap: anywhere;
}
</style>
