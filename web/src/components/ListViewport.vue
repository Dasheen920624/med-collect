<script setup>
import { ref, watch } from 'vue'

const props = defineProps({ label: String, resetKey: [Number, String], busy: Boolean })
const viewport = ref(null)
watch(() => props.resetKey, () => { if (viewport.value) viewport.value.scrollTop = 0 }, { flush: 'post' })
</script>

<template>
  <div ref="viewport" class="table-wrap list-scroll" role="region" :aria-label="label" :aria-busy="busy" tabindex="0">
    <slot />
  </div>
</template>
