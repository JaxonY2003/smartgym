<script setup lang="ts">
import { computed } from 'vue'
import { marked } from 'marked'
import DOMPurify from 'dompurify'

const props = defineProps<{ text: string }>()

marked.setOptions({ gfm: true, breaks: true })

DOMPurify.addHook('afterSanitizeAttributes', (node) => {
  if (node.tagName === 'A') {
    node.setAttribute('target', '_blank')
    node.setAttribute('rel', 'noopener noreferrer')
  }
})

function escapeHtml(value: string) {
  return value
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll("'", '&#39;')
}

const html = computed(() => {
  if (!props.text) return ''
  try {
    const parsed = marked.parse(props.text, { async: false }) as string
    return DOMPurify.sanitize(parsed, {
      FORBID_TAGS: ['style', 'form', 'input', 'button', 'textarea', 'select', 'option', 'img', 'iframe', 'object', 'embed'],
      FORBID_ATTR: ['style'],
    })
  } catch {
    return escapeHtml(props.text)
  }
})
</script>

<template>
  <div class="md" v-html="html"></div>
</template>

<style scoped>
.md {
  font-size: 15px;
  line-height: 1.85;
  color: var(--sg-ink);
  overflow-wrap: anywhere;
}

.md :deep(p) {
  margin: 0 0 0.85em;
}

.md :deep(p:last-child) {
  margin-bottom: 0;
}

.md :deep(strong) {
  font-weight: 600;
  color: var(--sg-ink);
}

.md :deep(em) {
  font-style: italic;
}

.md :deep(a) {
  color: var(--sg-ink);
  text-decoration: underline;
  text-underline-offset: 3px;
  text-decoration-color: var(--sg-rule-strong);
}

.md :deep(a:hover) {
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal);
}

.md :deep(ul),
.md :deep(ol) {
  margin: 0 0 0.9em;
  padding-left: 1.35em;
}

.md :deep(li) {
  margin: 0.25em 0;
}

.md :deep(li::marker) {
  color: var(--sg-ink-3);
}

.md :deep(h1),
.md :deep(h2),
.md :deep(h3),
.md :deep(h4) {
  margin: 1.2em 0 0.45em;
  font-weight: 600;
  line-height: 1.45;
  letter-spacing: -0.005em;
}

.md :deep(h1:first-child),
.md :deep(h2:first-child),
.md :deep(h3:first-child),
.md :deep(h4:first-child) {
  margin-top: 0;
}

.md :deep(h1) {
  font-size: 20px;
}

.md :deep(h2) {
  font-size: 18px;
}

.md :deep(h3) {
  font-size: 16px;
}

.md :deep(h4) {
  font-size: 15px;
}

.md :deep(code) {
  padding: 0.12em 0.35em;
  background: var(--sg-paper);
  border: 1px solid var(--sg-rule);
  border-radius: 2px;
  font-family: ui-monospace, SFMono-Regular, 'SF Mono', Menlo, monospace;
  font-size: 0.88em;
}

.md :deep(pre) {
  margin: 0 0 0.9em;
  padding: 12px 14px;
  background: var(--sg-paper);
  border-left: 2px solid var(--sg-ink);
  overflow-x: auto;
}

.md :deep(pre code) {
  padding: 0;
  border: 0;
  background: transparent;
  font-size: 12.5px;
  line-height: 1.7;
}

.md :deep(blockquote) {
  margin: 0 0 0.9em;
  padding: 2px 0 2px 14px;
  border-left: 2px solid var(--sg-signal);
  color: var(--sg-ink-2);
}

.md :deep(table) {
  width: 100%;
  margin: 0 0 1em;
  border-collapse: collapse;
  font-size: 13px;
}

.md :deep(th),
.md :deep(td) {
  padding: 7px 8px;
  border-bottom: 1px solid var(--sg-rule);
  text-align: left;
}

.md :deep(th) {
  font-weight: 500;
  color: var(--sg-ink-2);
  border-bottom-color: var(--sg-rule-strong);
}

.md :deep(hr) {
  margin: 1.2em 0;
  border: 0;
  border-top: 1px solid var(--sg-rule);
}

.md :deep(del) {
  color: var(--sg-ink-3);
}
</style>
