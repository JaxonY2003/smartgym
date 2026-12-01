<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{
  questions: string[]
}>()

const emit = defineEmits<{
  (event: 'ask', question: string): void
}>()

const items = computed(() => {
  const seen = new Set<string>()
  return props.questions
    .map((question) => question.trim())
    .filter((question) => question && !seen.has(question) && seen.add(question))
    .slice(0, 4)
})
</script>

<template>
  <section class="notes" aria-labelledby="hp-notes-title">
    <header class="notes__head">
      <h2 id="hp-notes-title" class="notes__title">问教练</h2>
      <p class="notes__sub">用你今天的训练和饮食数据回答。</p>
    </header>

    <div v-if="items.length" class="notes__list">
      <button
        v-for="question in items"
        :key="question"
        type="button"
        class="notes__item"
        @click="emit('ask', question)"
      >
        {{ question }}
      </button>
    </div>
    <p v-else class="notes__empty">暂时没有推荐问题，直接打开助理提问也可以。</p>

    <router-link to="/agent" class="notes__link">打开 AI 助理</router-link>
  </section>
</template>

<style scoped>
.notes {
  border-top: 1px solid var(--sg-rule-strong);
  padding-top: 20px;
  display: flex;
  flex-direction: column;
}

.notes__head {
  margin-bottom: 6px;
}

.notes__title {
  margin: 0 0 4px;
  font-size: 13px;
  font-weight: 500;
  letter-spacing: 0.14em;
  color: var(--sg-ink-2);
}

.notes__sub {
  margin: 0;
  font-size: 12px;
  color: var(--sg-ink-3);
}

.notes__list {
  display: flex;
  flex-direction: column;
}

.notes__item {
  padding: 15px 0;
  border: 0;
  border-bottom: 1px solid var(--sg-rule);
  background: transparent;
  text-align: left;
  font-family: inherit;
  font-size: 14px;
  line-height: 1.55;
  color: var(--sg-ink);
  cursor: pointer;
  transition: color 120ms ease;
}

.notes__item:hover {
  color: var(--sg-signal);
}

.notes__empty {
  margin: 14px 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--sg-ink-3);
}

.notes__link {
  align-self: flex-start;
  margin-top: 16px;
  font-size: 13px;
  color: var(--sg-ink-2);
  text-decoration: underline;
  text-underline-offset: 4px;
  text-decoration-color: var(--sg-rule-strong);
}

.notes__link:hover {
  color: var(--sg-ink);
  text-decoration-color: var(--sg-ink);
}
</style>
