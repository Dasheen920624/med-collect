<script setup>
import { computed, ref } from 'vue'
import { Info, Upload } from '@lucide/vue'
import { send, uploadWithProgress } from '../api'
import { size as formatBytes } from '../labels'
import Drawer from './Drawer.vue'

const props = defineProps({ taskId: String, sourceUrl: String, directory: Array, uploadLimits: Object })
const emit = defineEmits(['close','complete','notice'])
const files = ref([])
const task = ref(props.taskId || '')
const title = ref('')
const materialTypeId = ref('')
const url = ref(props.sourceUrl || '')
const busy = ref(false)
const error = ref('')
const currentUpload = ref(null)
const receipts = []
const fileLimit = computed(() => props.uploadLimits?.fileBytes ?? 3 * 1024 ** 3)
const limitHelp = computed(() => `手工上传和业务附件同步的单份上限均为 ${formatBytes(fileLimit.value)}（${fileLimit.value.toLocaleString('zh-CN')} 字节）。每次可上传 1 至 20 份原件。`)
const percent = computed(() => currentUpload.value ? Math.floor(currentUpload.value.loaded / currentUpload.value.size * 100) : 0)

function uploadIssue(file) {
  if (!file.size) return '原件为空'
  return file.size > fileLimit.value ? '超过单份 ' + formatBytes(fileLimit.value) + ' 的上限' : ''
}

function selectFiles(event) {
  files.value = Array.from(event.target.files)
  error.value = files.value.flatMap(file => {
    const issue = uploadIssue(file)
    return issue ? [file.name + ' · ' + issue] : []
  }).join('\n')
}

async function upload() {
  if (!files.value.length || files.value.length > 20) { error.value = '请选择 1 至 20 份原件'; return }
  const accepted = []
  const failed = []
  const issues = []
  for (const file of files.value) {
    const issue = uploadIssue(file)
    if (issue) {
      failed.push(file)
      issues.push(file.name + ' · ' + issue)
    } else accepted.push(file)
  }
  error.value = issues.join('\n')
  if (!accepted.length) return
  busy.value = true
  try {
    if (!task.value) {
      const name = '手工上传：' + (title.value || accepted[0].name) + (accepted.length > 1 ? ' 等 ' + accepted.length + ' 份' : '')
      task.value = (await send('/tasks', { name: Array.from(name).slice(0,120).join(''), mode: 'UPLOAD', enabled: true,
        captureMode: 'SINGLE', resultLimit: 1, intervalMinutes: 0, scheduleMode: 'MANUAL' })).id
    }
    for (const [index, file] of accepted.entries()) {
      currentUpload.value = { name: file.name, index: index + 1, count: accepted.length,
        loaded: 0, size: file.size, saving: false }
      const progress = currentUpload.value
      const data = new FormData()
      data.append('file', file)
      data.append('taskId', task.value)
      if (materialTypeId.value) data.append('materialTypeId',materialTypeId.value)
      if (files.value.length === 1 && !receipts.length && title.value) data.append('title',title.value)
      if (url.value) data.append('sourceUrl',url.value)
      try {
        const receipt = await uploadWithProgress('/materials/upload', data,
          (loaded, total) => { progress.loaded = Math.min(progress.size, Math.floor(loaded / total * progress.size)) },
          () => { progress.loaded = progress.size; progress.saving = true })
        receipts.push(receipt)
      }
      catch (e) {
        failed.push(file)
        issues.push(file.name + ' · ' + e.message)
        error.value = issues.join('\n')
      }
    }
    if (failed.length) { files.value = failed; return }
    const duplicate = receipts.filter(r => r.duplicate).length
    emit('notice','新增 ' + (receipts.length - duplicate) + ' 份，重复 ' + duplicate + ' 份')
    emit('complete', { taskId: task.value, receipts })
  } catch (e) { error.value = e.message }
  finally { busy.value = false; currentUpload.value = null }
}
</script>
<template>
  <Drawer title="手工上传" :busy="busy" @close="emit('close')">
    <form id="upload-form" class="form-grid" @submit.prevent="upload">
      <label class="file-picker"><Upload :size="26" /><strong>{{ files.length ? '已选择 ' + files.length + ' 份原件' : '选择原件文件' }}</strong>
        <span>单份最多 {{ formatBytes(fileLimit) }}，支持 PDF、Word、图片、TXT、CSV、Excel 和 HTML。</span>
        <input type="file" multiple accept=".pdf,.doc,.docx,.png,.jpg,.jpeg,.gif,.bmp,.txt,.csv,.xls,.xlsx,.htm,.html" :disabled="busy" @change="selectFiles" />
      </label>
      <div class="upload-limit">
        <span class="upload-limit-trigger" tabindex="0" aria-label="上传限制" aria-describedby="original-upload-limit">
          <Info :size="15" aria-hidden="true" /> 上传限制
        </span>
        <span id="original-upload-limit" class="upload-limit-tip" role="tooltip">{{ limitHelp }}</span>
      </div>
      <label v-if="files.length <= 1">资料名称<input v-model.trim="title" maxlength="400" placeholder="留空时使用文件中的标题或文件名" /></label>
      <label>资料类型<select v-model="materialTypeId"><option value="">自动识别</option>
        <option v-for="n in (directory || []).filter(n=>n.groupCode==='MATERIAL' && n.enabled)" :key="n.id" :value="n.id">{{ n.name }}</option></select></label>
      <label>来源网址<input v-model.trim="url" type="url" maxlength="1000" placeholder="原文下载页或发布机构地址" /></label>
      <section v-if="currentUpload" class="upload-progress">
        <div class="toolbar"><span class="upload-file-name" :title="currentUpload.name">{{ currentUpload.name }}</span>
          <span>{{ percent }}%</span>
        </div>
        <progress :value="currentUpload.loaded" :max="currentUpload.size" aria-label="当前文件上传进度" />
        <div class="toolbar muted">
          <span role="status">{{ currentUpload.saving ? '上传完成，正在校验并入库…' : '正在上传 ' + currentUpload.index + ' / ' + currentUpload.count }}</span>
          <span>{{ formatBytes(currentUpload.loaded) }} / {{ formatBytes(currentUpload.size) }}</span>
        </div>
      </section>
      <p v-if="error" role="alert" class="message error">{{ error }}</p>
    </form>
    <template #footer><button class="button secondary" :disabled="busy" @click="emit('close')">关闭</button>
      <button class="button primary" form="upload-form" :disabled="busy">{{ busy ? (currentUpload?.saving ? '正在入库…' : '正在上传…') : '上传入库' }}</button></template>
  </Drawer>
</template>

<style scoped>
.upload-limit { position: relative; justify-self: start; margin-top: -8px; }
.upload-limit-trigger { display: inline-flex; align-items: center; gap: 5px; color: var(--muted); font-size: .85rem; cursor: help; }
.upload-limit-tip { position: absolute; z-index: 1; top: calc(100% + 4px); inset-inline-start: 0;
  width: min(290px, calc(100vw - 90px)); padding: 8px 10px; border-radius: 6px; background: #19344f; color: #fff;
  font-size: .85rem; line-height: 1.55; opacity: 0; pointer-events: none; }
.upload-limit:hover .upload-limit-tip, .upload-limit:focus-within .upload-limit-tip { opacity: 1; }
.upload-progress { display: grid; gap: 7px; padding: 10px 12px; border: 1px solid var(--line); border-radius: 6px; }
.upload-progress progress { width: 100%; height: 10px; accent-color: var(--blue); }
.upload-file-name { min-width: 0; overflow-wrap: anywhere; }
</style>
