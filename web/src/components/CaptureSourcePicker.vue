<script setup>
import { computed, ref } from 'vue'
import { Search, X } from '@lucide/vue'

const props = defineProps({ sources: { type: Array, default: () => [] }, disabled: Boolean })
const selectedIds = defineModel({ type: Array, required: true })
const query = ref('')
const byId = computed(() => new Map(props.sources.map(source => [source.id, source])))
const selected = computed(() => selectedIds.value.map(id => byId.value.get(id)).filter(Boolean))
const available = computed(() => props.sources.filter(source => source.enabled && !source.archivedAt && source.accessState !== 'PENDING'))
const visible = computed(() => {
  const term = query.value.trim().toLowerCase()
  return available.value.filter(source => `${source.name} ${source.url}`.toLowerCase().includes(term))
})
function status(source) {
  if (source.archivedAt) return '已归档'
  if (!source.enabled) return '已停用'
  return source.accessState === 'PENDING' ? '待授权' : ''
}

function remove(id) {
  selectedIds.value = selectedIds.value.filter(value => value !== id)
}
</script>

<template>
  <fieldset class="form-choice source-picker" :disabled="disabled">
    <legend>资料来源（可多选）</legend>
    <div v-if="selected.length" class="source-selection-tools">
      <div class="source-selections" aria-label="已选来源">
        <button v-for="source in selected" :key="source.id" type="button" class="source-selection"
          :aria-label="'移除 ' + source.name" :title="source.url" @click="remove(source.id)">
          <span>{{ source.name }}<template v-if="status(source)"> · {{ status(source) }}</template></span><X :size="14" aria-hidden="true" />
        </button>
      </div>
      <slot name="selected-actions" />
    </div>
    <details open>
      <summary>选择资料来源 <span class="muted" aria-live="polite">已选 {{ selectedIds.length }} 项</span></summary>
      <label class="search source-search"><Search :size="16" aria-hidden="true" />
        <input v-model="query" type="search" aria-label="搜索来源名称或网址" placeholder="搜索来源名称或网址" />
      </label>
      <div v-if="visible.length" class="source-options">
        <label v-for="source in visible" :key="source.id" class="check source-option" :title="source.url">
          <input v-model="selectedIds" type="checkbox" :value="source.id" :aria-label="source.name" :aria-description="source.url" />
          <strong>{{ source.name }}</strong>
        </label>
      </div>
      <p v-else class="muted">{{ query ? '未找到匹配的来源' : '暂无可选来源' }}</p>
    </details>
  </fieldset>
</template>

<style scoped>
.source-picker { min-width: 0; }
.source-selection-tools { display: flex; align-items: flex-start; flex-wrap: wrap; gap: 8px; margin: 2px 0 10px; }
.source-selections { flex: 1; min-width: 0; display: flex; flex-wrap: wrap; gap: 6px; }
.source-selection { display: inline-flex; max-width: 100%; align-items: center; gap: 6px; border: 1px solid var(--line);
  border-radius: 6px; padding: 4px 8px; background: #eef5ff; color: var(--ink); cursor: pointer; }
.source-selection span { min-width: 0; overflow-wrap: anywhere; }
.source-selection svg { flex-shrink: 0; }
summary { cursor: pointer; }
summary .muted { margin-left: 8px; }
.source-search { margin: 8px 0; }
.source-options { max-height: 176px; overflow-y: auto; border: 1px solid var(--line); border-radius: 6px; }
.source-option { padding: 7px 9px; cursor: pointer; }
.source-option:not(:last-child) { border-bottom: 1px solid var(--line); }
.source-option strong { min-width: 0; overflow-wrap: anywhere; }
.source-option input { flex: 0 0 auto; }
</style>
