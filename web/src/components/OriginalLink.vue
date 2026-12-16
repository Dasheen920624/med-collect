<script setup>
import { computed } from 'vue'
import { FileText } from '@lucide/vue'
import { original } from '../api'

const props = defineProps({ material: { type: Object, required: true }, withDownload: Boolean })
const readable = computed(() => props.material.formatCode !== 'METADATA')
const name = computed(() => props.material.displayFileName || props.material.fileName || props.material.title)
</script>

<template>
  <a class="original-link" :href="original(material.id, readable)" :target="readable ? '_blank' : undefined"
    :title="name" rel="noopener noreferrer"><FileText :size="15" aria-hidden="true"/><span>{{ name }}</span></a>
  <a v-if="withDownload && readable" class="link original-download" :href="original(material.id)" :aria-label="'下载原件：'+name">下载原件</a>
</template>

<style scoped>
.original-download { margin-inline-start: 10px; }
</style>
