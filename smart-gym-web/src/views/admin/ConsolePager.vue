<script setup lang="ts">
/** 后台台账统一分页：上一页 / 页码 / 下一页，纸面样式见 styles/console.css */
defineProps<{ page: number; pageCount: number }>()
const emit = defineEmits<{ change: [page: number] }>()
</script>

<template>
  <el-pagination v-if="pageCount > 1" class="console-pager" :current-page="page" :page-count="pageCount"
    :pager-count="5" layout="prev, pager, next" background @current-change="emit('change', $event)" />
</template>
