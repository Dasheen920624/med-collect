<script setup>
import { computed, ref } from 'vue'
import { Search, X } from '@lucide/vue'

const props = defineProps({
  options: { type: Array, default: () => [] },
  modelValue: { type: Array, default: () => [] },
  multiple: { type: Boolean, default: true },
  placeholder: { type: String, default: '搜索选项' },
  emptyText: { type: String, default: '暂无可选条目' },
  disabled: Boolean,
})
const emit = defineEmits(['update:modelValue'])
const query = ref('')

const selectedSet = computed(() => new Set(props.modelValue || []))
const selectedItems = computed(() => {
  const byValue = new Map(props.options.map(option => [option.value, option]))
  return (props.modelValue || []).map(value => byValue.get(value) || { value, label: value })
})
const filtered = computed(() => {
  const term = query.value.trim().toLowerCase()
  if (!term) return props.options
  return props.options.filter(option =>
    (option.label + ' ' + (option.sublabel || '')).toLowerCase().includes(term))
})

function toggle(value) {
  if (props.disabled) return
  if (!props.multiple) {
    emit('update:modelValue', selectedSet.value.has(value) ? [] : [value])
    return
  }
  const next = selectedSet.value.has(value)
    ? (props.modelValue || []).filter(item => item !== value)
    : [...(props.modelValue || []), value]
  emit('update:modelValue', next)
}

function remove(value) {
  if (props.disabled) return
  emit('update:modelValue', (props.modelValue || []).filter(item => item !== value))
}

function clear() {
  if (props.disabled) return
  emit('update:modelValue', [])
}
</script>

<template>
  <div class="option-picker">
    <div v-if="selectedItems.length" class="picker-selected">
      <div class="selected-values">
        <span v-for="item in selectedItems" :key="item.value">
          {{ item.label }}
          <button v-if="!disabled" type="button" class="icon-button" :aria-label="'移除 ' + item.label" @click="remove(item.value)">
            <X :size="13" />
          </button>
        </span>
      </div>
      <button v-if="!disabled" type="button" class="link picker-clear" @click="clear">清空</button>
    </div>
    <div v-if="options.length > 6" class="search picker-search">
      <Search :size="15" />
      <input v-model.trim="query" type="search" :placeholder="placeholder" :aria-label="placeholder" :disabled="disabled" />
    </div>
    <div class="picker-list" role="listbox" :aria-multiselectable="multiple">
      <label v-for="option in filtered" :key="option.value" class="picker-row" :class="{ checked: selectedSet.has(option.value) }">
        <input :type="multiple ? 'checkbox' : 'radio'" :checked="selectedSet.has(option.value)" :disabled="disabled || option.disabled"
          @change="toggle(option.value)" @click="!multiple && selectedSet.has(option.value) && toggle(option.value)" />
        <span class="picker-label">
          <span>{{ option.label }}</span>
          <small v-if="option.sublabel" class="muted">{{ option.sublabel }}</small>
        </span>
      </label>
      <p v-if="!filtered.length" class="picker-empty muted">{{ query ? '没有匹配选项' : emptyText }}</p>
    </div>
  </div>
</template>
