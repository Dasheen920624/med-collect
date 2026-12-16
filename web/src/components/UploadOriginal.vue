<script setup>
import { ref } from 'vue'
import { Upload } from '@lucide/vue'
import { send } from '../api'
import Drawer from './Drawer.vue'

const props = defineProps({ taskId: String, sourceUrl: String, directory: Array })
const emit = defineEmits(['close','complete','notice'])
const files = ref([])
const task = ref(props.taskId || '')
const title = ref('')
const materialTypeId = ref('')
const url = ref(props.sourceUrl || '')
const busy = ref(false)
const error = ref('')
const uploading = ref('')
const receipts = []

function uploadIssue(file) {
  const pdf = /\.pdf$/i.test(file.name) || file.type === 'application/pdf'
  const limit = pdf ? 100 : 20
  if (!file.size) return '原件为空'
  return file.size > limit * 1024 * 1024 ? '超过单份 ' + limit + ' MB 的上限' : ''
}

function selectFiles(event) {
  files.value = Array.from(event.target.files)
  error.value = ''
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
      uploading.value = '正在上传 ' + (index + 1) + ' / ' + accepted.length + ' · ' + file.name
      const data = new FormData()
      data.append('file', file)
      data.append('taskId', task.value)
      if (materialTypeId.value) data.append('materialTypeId',materialTypeId.value)
      if (files.value.length === 1 && !receipts.length && title.value) data.append('title',title.value)
      if (url.value) data.append('sourceUrl',url.value)
      try { receipts.push(await send('/materials/upload',data)) }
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
  finally { busy.value = false; uploading.value = '' }
}
</script>
<template>
  <Drawer title="手工上传" :busy="busy" @close="emit('close')">
    <form id="upload-form" class="form-grid" @submit.prevent="upload">
      <label class="file-picker"><Upload :size="26" /><strong>{{ files.length ? '已选择 ' + files.length + ' 份原件' : '选择原件文件' }}</strong>
        <span>PDF 每份最多 100 MB。DOCX、TXT、CSV、XLS、XLSX、HTML 每份最多 20 MB。</span>
        <input type="file" multiple accept=".pdf,.docx,.txt,.csv,.xls,.xlsx,.htm,.html" :disabled="busy" @change="selectFiles" />
      </label>
      <label v-if="files.length <= 1">资料名称<input v-model.trim="title" maxlength="400" placeholder="留空时使用文件中的标题或文件名" /></label>
      <label>资料类型<select v-model="materialTypeId"><option value="">自动识别</option>
        <option v-for="n in (directory || []).filter(n=>n.groupCode==='MATERIAL' && n.enabled)" :key="n.id" :value="n.id">{{ n.name }}</option></select></label>
      <label>来源网址<input v-model.trim="url" type="url" maxlength="1000" placeholder="原文下载页或发布机构地址" /></label>
      <p v-if="uploading" role="status" class="message">{{ uploading }}</p>
      <p v-if="error" role="alert" class="message error">{{ error }}</p>
    </form>
    <template #footer><button class="button secondary" :disabled="busy" @click="emit('close')">关闭</button>
      <button class="button primary" form="upload-form" :disabled="busy">{{ busy ? '正在上传…' : '上传入库' }}</button></template>
  </Drawer>
</template>
