<script setup>
import { computed, ref, watch } from 'vue'
const props = defineProps({ page: Number, total: Number, size: Number, resizable: Boolean, pinned: Boolean, busy: Boolean })
const emit = defineEmits(['change','resize'])
const pages = computed(() => Math.max(1, Math.ceil(props.total / props.size)))
const jump = ref(1)
watch(() => props.page, p => { jump.value = p }, { immediate: true })
function go(page) {
  if (props.busy) return
  const target = Math.max(1, Math.min(pages.value, Math.trunc(Number(page)) || 1))
  jump.value = target
  if (target !== props.page) emit('change',target)
}
</script>
<template>
  <Teleport defer to="#workspace-page-pagination" :disabled="!pinned">
    <nav v-if="pinned || total > 0" class="pagination" aria-label="列表分页" :aria-busy="busy">
      <span class="pager-summary" role="status">共 <b>{{ total }}</b> 条
        <template v-if="total"> · {{ (page - 1) * size + 1 }}–{{ Math.min(page * size,total) }} 条</template>
        <small v-if="busy"> · 正在查询</small>
      </span>
      <div class="pager-controls">
        <div class="pager-navigation">
          <button class="button secondary" :disabled="busy || page <= 1" @click="go(page - 1)">上一页</button>
          <span class="pager-position" aria-current="page">{{ page }} / {{ pages }} 页</span>
          <button class="button secondary" :disabled="busy || page >= pages" @click="go(page + 1)">下一页</button>
        </div>
        <label v-if="resizable" class="pager-field">每页<select :value="size" :disabled="busy" aria-label="每页条数" @change="emit('resize',Number($event.target.value))">
        <option v-for="n in [10,20,50,100]" :key="n" :value="n">{{ n }} 条</option></select></label>
        <form v-if="pages>1" class="jump-form" @submit.prevent="go(jump)"><label class="pager-field">前往<input v-model.number="jump" type="number" min="1" :max="pages" :disabled="busy" aria-label="跳转页码" />页</label>
          <button class="button secondary" :disabled="busy">确定</button></form>
      </div>
    </nav>
  </Teleport>
</template>
