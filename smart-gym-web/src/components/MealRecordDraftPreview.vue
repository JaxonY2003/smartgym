<script setup lang="ts">
import type { AgentMealRecordDraft } from '@/types/api/agent'

const meals: Record<AgentMealRecordDraft['mealType'], string> = {
  BREAKFAST: '早餐',
  LUNCH: '午餐',
  DINNER: '晚餐',
  SNACK: '加餐',
}

defineProps<{ draft: AgentMealRecordDraft }>()
</script>

<template>
  <section class="meal-draft" aria-label="饮食记录预览">
    <p><time :datetime="draft.eatenAt">{{ draft.eatenAt.replace('T', ' ') }}</time> · {{ meals[draft.mealType] }}</p>
    <ul>
      <li v-for="(item, index) in draft.items" :key="`${item.foodId}-${index}`">
        {{ item.foodNameSnapshot }} · {{ item.amount }} {{ item.unit }} · {{ item.estimatedNutrition.calories }} kcal
      </li>
    </ul>
    <div v-if="draft.portionNotes?.length" class="portion-notes" role="region" aria-label="份量换算依据">
      <p v-for="note in draft.portionNotes" :key="note">{{ note }}</p>
    </div>
    <p>
      <strong>估算合计 {{ draft.totalNutrition.calories }} kcal</strong>
      · 蛋白质 {{ draft.totalNutrition.proteinG }} g
      · 碳水 {{ draft.totalNutrition.carbohydrateG }} g
      · 脂肪 {{ draft.totalNutrition.fatG }} g
      · 膳食纤维 {{ draft.totalNutrition.fiberG }} g
    </p>
  </section>
</template>

<style scoped>
.meal-draft { display: grid; gap: 0.4rem; margin-block: 0.5rem; }
.meal-draft :is(p, ul) { margin: 0; }
.portion-notes { padding: 0.6rem; border-radius: 6px; background: var(--el-fill-color-light); color: var(--el-text-color-secondary); font-size: 0.85rem; }
.meal-draft ul { padding-inline-start: 1.4rem; }
</style>
