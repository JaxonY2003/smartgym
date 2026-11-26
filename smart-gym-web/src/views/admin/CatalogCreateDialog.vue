<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { adminApi, type Catalog, type CatalogAllergen, type CreateCatalogItem } from '@/api/admin'
import { DIFFICULTY_LABELS, EQUIPMENT_CATEGORY_LABELS } from '@/constants/dictionaries'
import { textOf } from './adminList'

const props = defineProps<{ catalog: Catalog; label: string }>()
const emit = defineEmits<{ close: []; created: [] }>()

const form = reactive({
  name: '', code: '', difficulty: 'BEGINNER', defaultRestSeconds: 90 as number | undefined,
  category: '', description: '',
  calories: undefined as number | undefined, proteinG: undefined as number | undefined,
  carbohydrateG: undefined as number | undefined, fatG: undefined as number | undefined,
  allergenIds: [] as number[], noKnownAllergens: false,
})
const nutritionFields = [
  { key: 'calories', label: '热量（kcal）' }, { key: 'proteinG', label: '蛋白质（g）' },
  { key: 'carbohydrateG', label: '碳水化合物（g）' }, { key: 'fatG', label: '脂肪（g）' },
] as const
const allergens = ref<CatalogAllergen[]>([])
const loadingAllergens = ref(false)
const allergenError = ref('')
const error = ref('')
const saving = ref(false)
const allergenRequest = new AbortController()

onMounted(() => { if (props.catalog === 'FOODS') void loadAllergens() })
onBeforeUnmount(() => allergenRequest.abort())

async function loadAllergens() {
  loadingAllergens.value = true
  allergenError.value = ''
  try {
    allergens.value = await adminApi.catalogAllergens(allergenRequest.signal)
  } catch (failure) {
    if (!allergenRequest.signal.aborted) allergenError.value = textOf(failure)
  } finally {
    loadingAllergens.value = false
  }
}

async function submit() {
  if (saving.value) return
  error.value = ''
  const name = form.name.trim()
  const description = form.description.trim() || undefined
  if (!name) {
    error.value = '请输入名称。'
    return
  }

  let body: CreateCatalogItem
  switch (props.catalog) {
    case 'EXERCISES':
      body = { name, description, difficulty: form.difficulty, defaultRestSeconds: form.defaultRestSeconds }
      break
    case 'MUSCLES': {
      const code = form.code.trim().toUpperCase()
      if (!/^[A-Z][A-Z0-9_]{0,63}$/.test(code)) {
        error.value = '肌群编码须以字母开头，可包含字母、数字和下划线。'
        return
      }
      body = { name, code }
      break
    }
    case 'EQUIPMENT':
      if (!form.category) {
        error.value = '请选择器械类型。'
        return
      }
      body = { name, description, category: form.category }
      break
    case 'FOODS': {
      const { calories, proteinG, carbohydrateG, fatG, allergenIds, noKnownAllergens } = form
      if ([calories, proteinG, carbohydrateG, fatG].some((value) => value == null || !Number.isFinite(value) || value < 0)
          || calories == null || proteinG == null || carbohydrateG == null || fatG == null) {
        error.value = '请填写每 100 克的热量、蛋白质、碳水化合物和脂肪。'
        return
      }
      if (loadingAllergens.value || allergenError.value || (!allergenIds.length && !noKnownAllergens)) {
        error.value = '请选择过敏原，或确认未发现目录所列过敏原。'
        return
      }
      body = { name, description, nutrition: { calories, proteinG, carbohydrateG, fatG, allergenIds } }
      break
    }
  }

  saving.value = true
  try {
    await adminApi.createCatalogItem(props.catalog, body)
    emit('created')
  } catch (failure) {
    error.value = textOf(failure)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog :model-value="true" :title="`新增${label}`" width="min(560px, calc(100vw - 32px))"
    :show-close="!saving" :close-on-click-modal="false" :close-on-press-escape="!saving" @close="emit('close')">
    <el-form id="catalog-create-form" label-position="top" :disabled="saving" @submit.prevent="submit">
      <el-alert v-if="error" :title="error" type="error" :closable="false" class="catalog-create-error" />
      <el-form-item label="名称" required>
        <el-input v-model="form.name" maxlength="128" />
      </el-form-item>
      <template v-if="catalog === 'EXERCISES'">
        <el-form-item label="动作难度" required>
          <el-select v-model="form.difficulty">
            <el-option v-for="(title, value) in DIFFICULTY_LABELS" :key="value" :label="title" :value="value" />
          </el-select>
        </el-form-item>
        <el-form-item label="默认休息时间（秒）">
          <el-input-number v-model="form.defaultRestSeconds" :min="0" :max="3600" :precision="0" />
        </el-form-item>
      </template>
      <el-form-item v-if="catalog === 'MUSCLES'" label="肌群编码" required>
        <el-input v-model="form.code" maxlength="64" placeholder="例如 UPPER_BACK" />
      </el-form-item>
      <el-form-item v-if="catalog === 'EQUIPMENT'" label="器械类型" required>
        <el-select v-model="form.category" placeholder="选择类型">
          <el-option v-for="(title, value) in EQUIPMENT_CATEGORY_LABELS" :key="value" :label="title" :value="value" />
        </el-select>
      </el-form-item>
      <template v-if="catalog === 'FOODS'">
        <p class="catalog-nutrition-label">每 100 克营养数据</p>
        <div class="catalog-nutrition-fields">
          <el-form-item v-for="field in nutritionFields" :key="field.key" :label="field.label" required>
            <el-input-number v-model="form[field.key]" :min="0" :max="99999999.99" :precision="2" :controls="false" />
          </el-form-item>
        </div>
        <el-form-item label="过敏原" required>
          <el-select v-model="form.allergenIds" multiple :loading="loadingAllergens" :disabled="!!allergenError"
            placeholder="选择含有的过敏原">
            <el-option v-for="item in allergens" :key="item.id" :label="item.name" :value="item.id" />
          </el-select>
          <el-button v-if="allergenError" link type="primary" @click="loadAllergens">过敏原加载失败，重试</el-button>
          <el-checkbox v-else-if="!form.allergenIds.length" v-model="form.noKnownAllergens" :disabled="loadingAllergens">
            未发现目录所列过敏原
          </el-checkbox>
        </el-form-item>
      </template>
      <el-form-item v-if="catalog !== 'MUSCLES'" label="说明">
        <el-input v-model="form.description" type="textarea" :rows="2" maxlength="1000" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button :disabled="saving" @click="emit('close')">取消</el-button>
      <el-button type="primary" native-type="submit" form="catalog-create-form" :loading="saving"
        :disabled="loadingAllergens || !!allergenError">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.catalog-create-error { margin-bottom: 16px; }
.catalog-nutrition-label { margin: 0 0 8px; font-weight: 600; }
.catalog-nutrition-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 12px; }
.catalog-nutrition-fields .el-input-number { width: 100%; }
</style>
