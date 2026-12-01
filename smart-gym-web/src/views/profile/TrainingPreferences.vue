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
  <section class="record-sheet" aria-label="训练偏好">
    <header class="sheet-head">
      <div>
        <p class="section-kicker">长期避开</p>
        <h2>训练偏好</h2>
      </div>
      <span class="stamp">避开 {{ preferences.length }} 个</span>
    </header>

    <p class="sheet-lede">
      这里登记的动作会被长期排除。之后生成或调整训练计划时，AI 教练不会把它们排进来。
    </p>

    <div v-if="loadFailed" class="invalid-state" role="alert">
      <span>暂时无法加载训练偏好。</span>
      <button type="button" class="text-link" @click="loadPreferences">重试</button>
    </div>
    <p v-else-if="loading" class="loading-line" role="status">正在加载训练偏好…</p>

    <template v-if="loaded">
      <div class="preference-picker">
        <div class="picker-field">
          <span class="picker-label">搜索动作</span>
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
            class="picker-control"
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
        </div>
        <button
          type="button"
          class="btn btn--ink btn--small"
          :disabled="busy || loadFailed || !selectedExercise || savedIds.has(selectedExercise.id)"
          @click="addExercise"
        >
          {{ adding ? '添加中…' : '添加' }}
        </button>
      </div>

      <p v-if="actionError" class="preference-error" role="alert">{{ actionError }}</p>

      <ul v-if="preferences.length" aria-label="长期避开动作" class="preference-list">
        <li v-for="(item, index) in preferences" :key="item.exerciseId" class="preference-row">
          <span class="preference-no" aria-hidden="true">{{ String(index + 1).padStart(2, '0') }}</span>
          <span class="preference-name">{{ item.exerciseName }}</span>
          <button
            type="button"
            class="text-link text-link--danger"
            :aria-label="`移除 ${item.exerciseName}`"
            :disabled="busy || loadFailed"
            @click="removeExercise(item)"
          >
            {{ removingId === item.exerciseId ? '移除中…' : '移除' }}
          </button>
        </li>
      </ul>
      <div v-else-if="!loadFailed" class="empty-note">
        <p class="empty-title">还没有长期避开的动作</p>
        <p class="empty-copy">如果某个动作练过之后不舒服，或者器械条件不允许，可以在上面搜索并添加。</p>
      </div>
    </template>
  </section>
</template>

<style scoped>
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

.section-kicker {
  margin: 0 0 7px;
  color: var(--sg-signal);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 0.16em;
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

.invalid-state {
  display: flex;
  align-items: baseline;
  gap: 12px;
  margin-top: 18px;
  padding: 12px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-signal);
  font-size: 10.5px;
}

.loading-line {
  margin: 18px 0 0;
  padding: 12px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-ink-3);
  font-size: 10.5px;
}

.preference-picker {
  display: flex;
  align-items: flex-end;
  gap: 10px;
  margin-top: 18px;
}

.picker-field {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
  max-width: 380px;
}

.picker-label {
  color: var(--sg-ink-3);
  font-size: 9.5px;
  letter-spacing: 0.04em;
}

.picker-control {
  width: 100%;
}

.preference-error {
  margin: 12px 0 0;
  padding: 9px 0;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-signal);
  font-size: 10.5px;
  line-height: 1.7;
}

.preference-list {
  margin: 16px 0 0;
  padding: 0;
  list-style: none;
  border-top: 1px solid var(--sg-rule-strong);
}

.preference-row {
  display: grid;
  grid-template-columns: 34px minmax(0, 1fr) auto;
  align-items: baseline;
  gap: 12px;
  padding: 11px 0;
  border-bottom: 1px solid var(--sg-rule);
}

.preference-no {
  color: var(--sg-ink-3);
  font-family: var(--sg-font-display);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.04em;
}

.preference-name {
  min-width: 0;
  overflow-wrap: anywhere;
  font-size: 12px;
  line-height: 1.5;
}

.empty-note {
  margin-top: 18px;
  padding: 20px 0 22px;
  border-top: 1px solid var(--sg-rule);
  border-bottom: 1px solid var(--sg-rule);
}

.empty-title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
}

.empty-copy {
  margin: 6px 0 0;
  color: var(--sg-ink-3);
  font-size: 10.5px;
  line-height: 1.7;
}

.btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 34px;
  padding: 0 16px;
  border: 1px solid transparent;
  border-radius: 1px;
  background: transparent;
  color: var(--sg-ink);
  font: inherit;
  font-size: 11.5px;
  font-weight: 500;
  line-height: 1.2;
  white-space: nowrap;
  cursor: pointer;
  transition: background-color 0.15s ease, opacity 0.15s ease;
}

.btn--ink {
  background: var(--sg-ink);
  color: var(--sg-surface);
}

.btn--ink:hover {
  background: #26332d;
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

.text-link--danger {
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal-soft);
}

.text-link--danger:hover {
  text-decoration-color: var(--sg-signal);
}

:deep(.picker-control .el-select__wrapper) {
  min-height: 34px;
  border-radius: 1px;
  background: var(--sg-surface);
  box-shadow: 0 0 0 1px var(--sg-rule) inset;
}

:deep(.picker-control .el-select__wrapper.is-focused) {
  box-shadow: 0 0 0 1px var(--sg-ink) inset;
}

:deep(.picker-control .el-select__placeholder) {
  font-size: 12px;
}

@media (max-width: 600px) {
  .sheet-head {
    align-items: flex-start;
    flex-direction: column;
    gap: 10px;
  }

  .sheet-head h2 {
    font-size: 25px;
  }

  .preference-picker {
    align-items: stretch;
    flex-direction: column;
    gap: 8px;
  }

  .picker-field {
    max-width: none;
  }

  .preference-picker .btn {
    width: 100%;
  }

  .preference-row {
    grid-template-columns: 26px minmax(0, 1fr) auto;
    gap: 9px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .btn {
    transition: none;
  }
}
</style>
