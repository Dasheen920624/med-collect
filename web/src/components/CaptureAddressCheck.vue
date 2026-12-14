<script setup>
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { api } from '../api'
import Drawer from './Drawer.vue'
import StateBadge from './StateBadge.vue'

const props = defineProps({ targets: { type: Array, required: true }, captureMode: { type: String, required: true } })
const emit = defineEmits(['close', 'upload'])
const rows = ref(props.targets.map(target => ({ ...target, status: 'PENDING', message: '' })))
const states = { PENDING: '待检测', RUNNING: '检测中', SUCCEEDED: '可读取', FAILED: '检测失败' }
const passed = computed(() => rows.value.filter(row => row.status === 'SUCCEEDED').length)
const failed = computed(() => rows.value.filter(row => row.status === 'FAILED').length)
const controller = new AbortController()

async function checkAddresses() {
  for (const row of rows.value) {
    if (controller.signal.aborted) return
    row.status = 'RUNNING'
    const input = row.sourceId ? { sourceId: row.sourceId } : { url: row.url }
    try {
      const result = await api('/tasks/check-target', {
        method: 'POST', body: { ...input, captureMode: props.captureMode }, signal: controller.signal,
      })
      row.status = 'SUCCEEDED'
      row.message = result.message
    } catch (e) {
      if (controller.signal.aborted) return
      row.status = 'FAILED'
      row.message = e.message
    }
  }
}

onMounted(checkAddresses)
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <Drawer title="地址检测结果" @close="emit('close')">
    <p class="muted" role="status">已检测 {{ passed + failed }} / {{ rows.length }} 个地址 · 可读取 {{ passed }} 个 · 失败 {{ failed }} 个</p>
    <ul class="simple-list address-results">
      <li v-for="row in rows" :key="row.sourceId || row.url">
        <div class="toolbar"><strong :title="row.url">{{ row.name || row.url }}</strong>
          <StateBadge :state="row.status" :labels="states" />
        </div>
        <p v-if="row.message" class="message" :class="{ error: row.status === 'FAILED' }">{{ row.message }}</p>
        <div class="address-result-actions">
          <a v-if="/^https?:\/\/[^\s]+$/i.test(row.url)" :href="row.url" target="_blank" rel="noopener noreferrer" class="link">打开网页 ↗</a>
          <button v-if="row.status === 'FAILED'" type="button" class="link" @click="emit('upload', row.url)">手工上传原件</button>
        </div>
      </li>
    </ul>
    <template #footer><button type="button" class="button secondary" @click="emit('close')">关闭</button></template>
  </Drawer>
</template>

<style scoped>
.address-results li { display: grid; grid-template-columns: minmax(0, 1fr); gap: 8px; }
.address-results strong { min-width: 0; overflow-wrap: anywhere; }
.address-results .message { margin: 0; overflow-wrap: anywhere; }
.address-results .address-result-actions { display: flex; flex-wrap: wrap; gap: 6px 12px; }
.address-results .address-result-actions:empty { display: none; }
</style>
