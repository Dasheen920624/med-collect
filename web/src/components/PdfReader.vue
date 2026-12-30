<script setup>
import { ref, watch } from 'vue'
import { ChevronLeft, ChevronRight, RotateCw, ZoomIn, ZoomOut } from '@lucide/vue'
import { api, original } from '../api'

const props = defineProps({ materialId: String, title: String })
const pages = ref(0)
const page = ref(1)
const input = ref(1)
const zoom = ref('page')
const zoomSteps = ['page', 'width', 125, 150, 200]
const error = ref('')
const revision = ref(0)
const imageRevision = ref(0)
const loading = ref(true)
const viewport = ref(null)
watch(() => [props.materialId, revision.value], async ([id], _, onCleanup) => {
  let active = true
  onCleanup(() => { active = false })
  pages.value = 0
  error.value = ''
  loading.value = true
  try {
    const info = await api('/materials/' + id + '/pdf-preview')
    if (active) {
      pages.value = info.pages
      if (!info.pages) throw Error('原件中没有可显示的页面')
      go(page.value)
    }
  } catch (e) { if (active) { error.value = e.message; loading.value = false } }
}, { immediate: true })
watch(() => props.materialId, () => { page.value = 1; input.value = 1; zoom.value = 'page'; imageRevision.value = 0 })
watch(zoom, () => viewport.value?.scrollTo(0, 0))
function go(value, exact = false) {
  const requested = Math.trunc(Number(value)) || 1
  const next = Math.max(1, Math.min(pages.value || Infinity, requested))
  if (exact && next !== requested) return false
  input.value = next
  if (page.value === next) return true
  error.value = ''
  loading.value = true
  page.value = next
  viewport.value?.scrollTo(0, 0)
  return true
}
function retry() {
  error.value = ''
  loading.value = true
  if (pages.value) imageRevision.value++
  else revision.value++
}
function stepZoom(delta) {
  const idx = zoomSteps.indexOf(zoom.value)
  const next = Math.max(0, Math.min(zoomSteps.length - 1, (idx < 0 ? 0 : idx) + delta))
  zoom.value = zoomSteps[next]
}
function onKey(event) {
  if (['INPUT', 'TEXTAREA', 'SELECT'].includes(event.target?.tagName)) return
  if (event.key === 'ArrowLeft' && page.value > 1) { event.preventDefault(); go(page.value - 1) }
  else if (event.key === 'ArrowRight' && page.value < pages.value) { event.preventDefault(); go(page.value + 1) }
}
defineExpose({ go })
</script>
<template>
  <section class="pdf-reader" aria-label="PDF 原文阅读器" tabindex="0" @keydown="onKey">
    <div class="pdf-controls"><button class="icon-button" :disabled="page<=1" aria-label="上一页原文" @click="go(page-1)"><ChevronLeft :size="17" /></button>
      <form class="pdf-page" @submit.prevent="go(input)"><label>第<input v-model.number="input" type="number" :min="1" :max="pages || 1" aria-label="原文页码" @change="go(input)" /></label>
        <span>/ {{ pages || '—' }} 页</span></form>
      <button class="icon-button" :disabled="page>=pages" aria-label="下一页原文" @click="go(page+1)"><ChevronRight :size="17" /></button>
      <button class="icon-button" :disabled="zoom===zoomSteps[0]" aria-label="缩小原文" title="缩小" @click="stepZoom(-1)"><ZoomOut :size="15" /></button>
      <select v-model="zoom" aria-label="原文缩放">
        <option value="page">适合整页</option><option value="width">适合宽度</option>
        <option v-for="n in [125,150,200]" :key="n" :value="n">{{ n }}%</option>
      </select>
      <button class="icon-button" :disabled="zoom===zoomSteps[zoomSteps.length-1]" aria-label="放大原文" title="放大" @click="stepZoom(1)"><ZoomIn :size="15" /></button>
      <a :href="original(materialId,true)" target="_blank" rel="noopener noreferrer">打开 PDF ↗</a>
    </div>
    <div ref="viewport" class="pdf-page-scroll" :class="{ 'fit-page':zoom==='page' }" :aria-busy="loading">
      <p v-if="error" role="alert" class="message error">{{ error }} <button class="link" @click="retry"><RotateCw :size="14" />重试</button></p>
      <p v-else-if="loading" class="pdf-loading" role="status">正在读取第 {{ page }} 页…</p>
      <img v-if="pages && !error" :key="materialId + '/' + page + '/' + revision + '/' + imageRevision" :style="{width:typeof zoom==='number' ? zoom+'%' : '100%'}"
        :src="'/api/materials/'+materialId+'/pdf-preview/'+page + (imageRevision ? '?r=' + imageRevision : '')" :alt="title+'，第 '+page+' 页原文'"
        @load="loading=false" @error="loading=false; error='页面预览暂不可用，可重试或打开 PDF 原件。'" />
    </div>
  </section>
</template>
