<script setup lang="ts">
import type { AgentMealPlanDraft, AgentMealNutrition } from '@/types/api/agent'

const labels: Record<AgentMealPlanDraft['meals'][number]['mealType'], string> = {
  BREAKFAST: '早餐',
  LUNCH: '午餐',
  DINNER: '晚餐',
}

defineProps<{ draft: AgentMealPlanDraft }>()

function macros(nutrition: AgentMealNutrition) {
  return `蛋白质 ${nutrition.proteinG} g · 碳水 ${nutrition.carbohydrateG} g · 脂肪 ${nutrition.fatG} g · 膳食纤维 ${nutrition.fiberG} g`
}
</script>

<template>
  <section class="meal-plan-draft" aria-label="单日饮食计划预览">
    <p><strong>{{ draft.name }}</strong></p>
    <section v-for="meal in draft.meals" :key="meal.mealType" class="meal-plan-draft__meal">
      <p><strong>{{ labels[meal.mealType] }}</strong> · {{ meal.estimatedNutrition.calories }} kcal</p>
      <ul>
        <li v-for="item in meal.items" :key="item.foodId">
          {{ item.foodNameSnapshot }} · {{ item.amount }} {{ item.unit }} · {{ item.estimatedNutrition.calories }} kcal
        </li>
      </ul>
      <p>{{ macros(meal.estimatedNutrition) }}</p>
    </section>
    <p><strong>全天估算 {{ draft.totalNutrition.calories }} kcal</strong></p>
    <p>{{ macros(draft.totalNutrition) }}</p>
  </section>
</template>

<style scoped>
.meal-plan-draft { display: grid; gap: 0.45rem; margin-block: 0.5rem; overflow-wrap: anywhere; }
.meal-plan-draft__meal { display: grid; gap: 0.25rem; border-inline-start: 2px solid var(--el-border-color); padding-inline-start: 0.65rem; }
.meal-plan-draft :is(p, ul) { margin: 0; }
.meal-plan-draft ul { padding-inline-start: 1.3rem; }
</style>
