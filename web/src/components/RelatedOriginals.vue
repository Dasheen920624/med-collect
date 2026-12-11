<script setup>
import { date, materialStates } from '../labels'

defineProps({ rows: Array, disabled: Boolean })
const emit = defineEmits(['open'])
const reasons = {
  SAME_CONTENT: '内容相同',
  SAME_ORIGIN: '同一来源地址 · 核对变化',
  SAME_DOI: '同 DOI · 核对版本',
}
</script>

<template>
  <details v-if="rows?.length" class="raw-text">
    <summary>相关原文 · {{ rows.length }} 份</summary>
    <ul class="simple-list"><li v-for="row in rows" :key="row.id">
      <button type="button" class="link" :disabled="disabled" @click="emit('open', row.id)">{{ row.title }}</button>
      <span>{{ reasons[row.matchKind] }} · {{ row.archivedAt ? '已归档' : materialStates[row.status] }} · {{ date(row.capturedAt) }}</span>
    </li></ul>
  </details>
</template>
