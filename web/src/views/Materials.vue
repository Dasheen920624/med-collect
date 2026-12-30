<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { Download, ExternalLink, FileText, Search, Sparkles, Upload } from '@lucide/vue'
import { api, categoryOptions, original, send } from '../api'
import { usePagedList } from '../usePagedList'
import { businessText, date, dateRange, knowledgeStates, materialStates, modes, parseLanguages, relations, selection, size } from '../labels'
import PdfReader from '../components/PdfReader.vue'
import DirectoryTree from '../components/DirectoryTree.vue'
import UploadOriginal from '../components/UploadOriginal.vue'
import Drawer from '../components/Drawer.vue'
import EmptyState from '../components/EmptyState.vue'
import Events from '../components/Events.vue'
import Pagination from '../components/Pagination.vue'
import ListViewport from '../components/ListViewport.vue'
import StateBadge from '../components/StateBadge.vue'
import OriginalLink from '../components/OriginalLink.vue'
import PageHeader from '../components/PageHeader.vue'
import ProcessingMode from '../components/ProcessingMode.vue'
import BusinessRelation from '../components/BusinessRelation.vue'
import MaterialTools from '../components/MaterialTools.vue'
import OptionPicker from '../components/OptionPicker.vue'
import RelatedOriginals from '../components/RelatedOriginals.vue'
import Knowledge from './Knowledge.vue'

const props = defineProps({ session: Object, detail: String, parseOnly: Boolean, directory: Array, subjectId: String })
const emit = defineEmits(['navigate', 'notice', 'scope', 'directory-changed'])
const freshFilters = () => ({ query: '', status: '', format: '', classId: '', originalsOnly: false,
  domainId: '', materialTypeId: '', acquireMode: '', parsed: '', parseState:'', from: '', until: '', runId: '' })
const parseStates = { UNPARSED:'未解析', RUNNING:'处理中', COMPLETED:'已完成', CHECK:'需核对', FAILED:'失败' }
const filters = ref(freshFilters())
const detailMode = ref('original')
const flow = ref('single'), resultId = ref(''), forceNew=ref(false)
const targetRelation=ref(''), targetValues=ref([]), targetNames=ref({})
const targetKeys=computed(()=>category.value?.relations || [])
function resetTargets() {
  targetRelation.value=targetKeys.value[0] || ''
  targetValues.value=[]; targetNames.value={}
}
function chooseStep(key) {
  if (key==='original') {
    detailMode.value='original'
    preview.value=item.value.material.formatCode==='PDF'
    return
  }
  if (key==='results' && item.value.parseState==='RUNNING') { detailMode.value='progress';return }
  if (item.value.knowledge.total) showResult(item.value.knowledge.rows[0].id,key==='review')
  else openMaterial(item.value.material.id,'append')
}
const startReview=ref(false)
function showResult(id,review=false) {
  resultId.value=id; startReview.value=review; detailMode.value='results'
}
const parseFocus = computed(() => ['parse','results','progress'].includes(detailMode.value))
const actionLabels = { progress:'查看进度', results:'查看解析结果', review:'审核原文', check:'核对原文', retry:'重试解析', parse:'AI解析' }
function parseAction(state, count, status) {
  if (state === 'RUNNING') return 'progress'
  if (count) return 'results'
  if (status !== 'APPROVED') return status === 'RETURNED' ? 'check' : 'review'
  if (state === 'FAILED') return 'retry'
  return 'parse'
}
const rowAction = row => parseAction(row.parseState, row.knowledgeCount, row.status)
const jobStates = { QUEUED:'排队中', RUNNING:'解析中', COMPLETED:'已完成', FAILED:'失败' }
const refreshingProgress = ref(false)
let detailRequest = 0, poll
let nextScopeClass = ''
const groups = { SUBJECT: '学科病种', DOMAIN: '知识类别', MATERIAL: '资料类型' }
const formats = ['PDF', 'DOC', 'DOCX', 'PNG', 'JPG', 'JPEG', 'GIF', 'BMP', 'HTML', 'TXT', 'CSV', 'XLS', 'XLSX', 'METADATA']
const classifications = computed(() => props.directory || [])
const groupNodes = key => classifications.value.filter(n => n.groupCode === key)
const visibleSubjects = computed(() => {
  const all = groupNodes('SUBJECT')
  const show = n => n.enabled || n.materialCount > 0 || n.id === props.subjectId
  return all.filter(n => show(n) || (!n.parentId && all.some(c => c.parentId === n.id && show(c))))
})
const activeClassName = computed(() => {
  if (!filters.value.classId) return ''
  if (filters.value.classId === 'unlinked') return '未关联病种'
  return classifications.value.find(n => n.id === filters.value.classId)?.name || '当前分类'
})
const namesOf = (row, group) => groupNodes(group).filter(n => row.classIds.includes(n.id)).map(n => n.name).join('、')
  || (group==='MATERIAL' ? '其他资料' : '其他类别')
const selectedRows = ref([])
const classificationForm = ref(null)
const classificationError = ref('')
const categories = ref([])
const classes = ref([])
const chosen = ref({ typeCode: '', knowledgeClasses: [] })
const loadingClasses = ref(false), classError = ref('')
const queue = ref([])
const automaticClass = computed(() => classes.value.length > 1 && !chosen.value.knowledgeClasses.length)
const canAdd = computed(() => category.value && !loadingClasses.value && !classError.value &&
  (!category.value.classRequired || chosen.value.knowledgeClasses.length || automaticClass.value))
const canHandDraft = computed(() => !queue.value.some(row => row.autoClass) && (chosen.value.typeCode
  ? canAdd.value && (!category.value.classRequired || chosen.value.knowledgeClasses.length)
  : queue.value.length > 0))
const selectedClasses = computed(() => classes.value.filter(entry => chosen.value.knowledgeClasses.includes(entry.code)))
function requestId() {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  const hex = Array.from(bytes,b => b.toString(16).padStart(2,'0')).join('')
  return [hex.slice(0,8),hex.slice(8,12),hex.slice(12,16),hex.slice(16,20),hex.slice(20)].join('-')
}
function addTemplate(useAi = true) {
  if (!canAdd.value) return true
  const { typeCode, knowledgeClasses } = chosen.value
  const autoClass = useAi && automaticClass.value
  const additions = []
  const targets = targetValues.value.length ? targetValues.value : [null]
  for (const knowledgeClass of knowledgeClasses.length ? knowledgeClasses : ['']) {
    const sub = autoClass ? '模型自动匹配子类' : classes.value.find(entry => entry.code === knowledgeClass)?.name
    for (const value of targets) {
      const target=value ? {relation:targetRelation.value,value} : null
      if (queue.value.some(row=>row.typeCode===typeCode && row.knowledgeClass===knowledgeClass && row.autoClass===autoClass
         && row.target?.relation===target?.relation && row.target?.value===target?.value)) continue
      const label=[category.value.name,sub,target && (targetNames.value[value] || value)].filter(Boolean).join(' / ')
      additions.push({ typeCode, knowledgeClass, target, autoClass, label, requestId:requestId() })
    }
  }
  if (queue.value.length + additions.length > 50) {
    panelError.value = '每次可提交 50 个解析项，已选项目可以分批提交'
    return false
  }
  queue.value.push(...additions)
  chosen.value = { typeCode:'', knowledgeClasses:[] }
  classes.value = []
  resetTargets()
  return true
}
const item = ref(null)
const historicalOriginal = computed(() => !!(item.value?.material.archivedAt || item.value?.material.mergedIntoId))
const moreMenu = ref(null), moreRow = ref(null), morePosition = ref({})
const materialTool = ref(null)
let toolRequest = 0

function closeMore() {
  if (moreMenu.value?.matches(':popover-open')) moreMenu.value.hidePopover()
}

function chooseMore(event, row) {
  moreRow.value = row
  const box = event.currentTarget.getBoundingClientRect()
  const flip = window.innerHeight - box.bottom < (props.session.admin ? 180 : 146)
  morePosition.value = { right:Math.max(10,window.innerWidth-box.right)+'px',
    ...(flip ? {bottom:window.innerHeight-box.top+4+'px'} : {top:box.bottom+4+'px'}) }
}

async function openTool(mode) {
  const id = moreRow.value?.id
  if (!id) return
  closeMore()
  const seq = ++toolRequest
  try {
    const record = await api('/materials/'+id)
    if (seq!==toolRequest) return
    if (mode==='edit' && !props.session.admin) editClassifications([id],record.classificationIds,'编辑资料')
    else materialTool.value = { mode, record }
  } catch (e) { if (seq===toolRequest) error.value = e.message }
}

async function materialSaved() {
  materialTool.value = null
  await load(table.value.page)
  emit('directory-changed')
  emit('notice','资料已保存')
}
const uploadForm = ref(null)
const notes = ref('')
const summary = ref('')
const reviewedTitle = ref('')
const preview = ref(false)
const showExtract = ref(false)
const error = ref('')
const panelError = ref('')
const { table, loading, scrollKey, search, load, resize } = usePagedList('/materials', 10, error, (result, replaced) => {
  selectedRows.value = replaced ? [] : selectedRows.value.filter(id => result.rows.some(row => row.id === id))
})
const busy = ref(false)
const removalForm = ref(null)
const unsavedReview = computed(() => Boolean(item.value && !historicalOriginal.value
  && item.value.material.status !== 'APPROVED' && (reviewedTitle.value !== item.value.material.title
    || summary.value !== (item.value.material.sourceAbstract || '') || notes.value.trim() !== '')))
const category = computed(() => categories.value.find(entry => entry.code === chosen.value.typeCode))
const currentClassOptions = computed(() => classifications.value.filter(node => node.groupCode === classificationForm.value?.groupCode
  && node.enabled && (!node.parentId || classifications.value.some(parent => parent.id === node.parentId && parent.enabled))))

function classPath(node) {
  const parent = classifications.value.find(entry => entry.id === node.parentId)
  return parent ? parent.name + ' / ' + node.name : node.name
}

function confirmRemoval(rows) {
  if (!rows.length || busy.value) return
  closeMore()
  removalForm.value = { rows, reason: '', error: '', report: null }
}

async function archiveSelection() {
  const form = removalForm.value
  if (!form.reason.trim() || busy.value) return
  busy.value = true
  form.error = ''
  try {
    const items = form.rows.map(({ id, revision }) => ({ id, revision }))
    const outcomes = await send('/materials/batch-archive', { items, reason: form.reason.trim() })
    const removed = outcomes.filter(row => row.archived)
    if (removed.some(row => row.id === item.value?.material.id)) closeMaterial(true)
    if (removed.length) {
      emit('directory-changed')
      emit('notice', `已移出工作台 ${removed.length} 份资料`)
    }
    const skipped = outcomes.filter(row => !row.archived)
      .map(row => ({ ...row, title: form.rows.find(entry => entry.id === row.id)?.title || '所选资料' }))
    if (skipped.length) form.report = { removed: removed.length, skipped }
    else removalForm.value = null
    await load()
  } catch (e) { form.error = e.message }
  finally { busy.value = false }
}

function editClassifications(materialIds, current = [], title = '') {
  classificationForm.value = { materialIds, groupCode: 'SUBJECT', classIds: [], current, title }
  classificationError.value = ''
  chooseClassGroup()
}

function chooseClassGroup() {
  const form = classificationForm.value
  form.classIds = form.current.filter(id => currentClassOptions.value.some(node => node.id === id))
}

async function saveClassifications() {
  busy.value = true
  classificationError.value = ''
  try {
    const { groupCode, materialIds, classIds } = classificationForm.value
    await send('/materials/classifications', { groupCode, materialIds, classIds }, 'PUT')
    classificationForm.value = null
    if (item.value && materialIds.includes(item.value.material.id)) await openMaterial(item.value.material.id)
    await load(table.value.page)
    emit('directory-changed')
    emit('notice', '资料分类已保存')
  } catch (e) { classificationError.value = e.message }
  finally { busy.value = false }
}

function showUnlinked() {
  const parent = groupNodes('SUBJECT').find(n=>n.id===props.subjectId)?.parentId
  if (parent || props.subjectId==='unassigned') {
    nextScopeClass = 'unlinked'
    emit('scope',parent || '')
    return
  }
  filters.value.classId='unlinked'
  searchMaterials()
}

function searchMaterials() {
  closeMore()
  const { from, until, ...rest } = filters.value
  return search({ ...rest, ...dateRange(from,until), subjectId: props.subjectId, originalsOnly: props.parseOnly || rest.originalsOnly })
}

async function openMaterial(id, purpose = '') {
  const seq = ++detailRequest
  if (!item.value || item.value.material.id!==id) flow.value=props.parseOnly && !props.detail?.startsWith('parse:') ? 'single':'guided'
  try {
    const detail = await api('/materials/' + id)
    if (seq !== detailRequest) return
    item.value = detail
    reviewedTitle.value = detail.material.title
    summary.value = item.value.material.sourceAbstract || ''
    notes.value = ''
    queue.value = []
    const action = parseAction(detail.parseState, detail.knowledge.total, detail.material.status)
    if (detail.material.archivedAt || detail.material.mergedIntoId) detailMode.value = 'original'
    else if (purpose === 'results' && detail.knowledge.total) detailMode.value = 'results'
    else if (purpose === 'history') detailMode.value = 'progress'
    else if (['append','reparse'].includes(purpose) && detail.material.status === 'APPROVED' && action !== 'progress') detailMode.value = 'parse'
    else if (purpose === 'preview') detailMode.value = 'original'
    else if (purpose || props.parseOnly) detailMode.value = action === 'retry' ? (detail.parseJobs.length ? 'progress' : 'parse') : action
    else detailMode.value = 'original'
    forceNew.value=purpose==='reparse'
    if (detailMode.value==='results' && detail.knowledge.rows.length) showResult(detail.knowledge.rows[0].id)
    preview.value = !parseFocus.value && detail.material.formatCode === 'PDF'
    showExtract.value = !parseFocus.value && !preview.value
    chosen.value = { typeCode: '', knowledgeClasses: [] }
    loadingClasses.value = false
    classError.value = ''
    classes.value = []
    resetTargets()
    panelError.value = ''
    if (detailMode.value === 'parse') {
      const material=item.value.material
      const source=material.sourceName==='4.23 知识管理' && /^CDSS:([^: ]+):[^: ]+:([^ ]*)/.exec(material.externalRef || '')
      const marked=classifications.value.filter(n=>item.value.classificationIds?.includes(n.id) && n.enabled && n.remoteKey)
      const domains=marked.filter(n=>n.groupCode==='DOMAIN')
      const subjects=marked.filter(n=>n.groupCode==='SUBJECT' && n.parentId)
      const type=source?.[1] || (domains.length===1 ? domains[0].businessCode : '')
      if(type && categories.value.some(c=>c.code===type)) {
        chosen.value.typeCode=type
        await chooseType()
        const sub=source?.[2] || (subjects.length===1 ? subjects[0].businessCode : '')
        if(seq===detailRequest && chosen.value.typeCode===type && classes.value.some(n=>n.code===sub)) {
          chosen.value.knowledgeClasses=[sub]
        }
      }
    }
  } catch (e) {
    if (item.value) panelError.value = e.message
    else error.value = e.message
  }
}

let classRequest = 0
async function chooseType() {
  const seq = ++classRequest
  const materialRequest = detailRequest
  const code = chosen.value.typeCode
  chosen.value.knowledgeClasses = []
  classes.value = []
  resetTargets()
  panelError.value = ''
  classError.value = ''
  loadingClasses.value = !!code
  if (!code) return
  try {
    const options = await categoryOptions('/categories/' + code + '/classes')
    if (seq===classRequest && materialRequest===detailRequest) {
      classes.value = options
      if (options.length===1) chosen.value.knowledgeClasses=[options[0].code]
    }
  } catch (e) { if (seq===classRequest && materialRequest===detailRequest) classError.value = e.message }
  finally { if (seq===classRequest && materialRequest===detailRequest) loadingClasses.value = false }
}

function openUpload(taskId = '') { uploadForm.value = { taskId } }

async function uploaded(result) {
  uploadForm.value = null
  await load(1)
  if (result.receipts.length === 1) await openMaterial(result.receipts[0].materialId)
}

async function review(approved) {
  if (!reviewedTitle.value.trim()) {
    panelError.value = '请填写原件名称'
    return
  }
  if (!approved && !notes.value.trim()) {
    panelError.value = '退回时请填写审核意见'
    return
  }
  busy.value = true
  panelError.value = ''
  try {
    const { id, revision } = item.value.material
    await send('/materials/' + id + '/decision', {
      approved, revision, note: notes.value, sourceAbstract: summary.value, title: reviewedTitle.value,
    })
    await openMaterial(id, approved && (props.parseOnly || flow.value==='guided') ? 'parse' : '')
    await load(table.value.page)
    emit('notice', approved ? '原文审核通过，可以解析知识' : '原文已退回')
  } catch (e) { panelError.value = e.message }
  finally { busy.value = false }
}

async function draft(useAi) {
  if (!useAi && !canHandDraft.value) return
  if (!addTemplate(useAi) || !queue.value.length) return
  busy.value = true
  panelError.value = ''
  const materialId = item.value.material.id
  try {
    const entries = queue.value.map(({ label, ...draft }) => ({ label, draft:{ ...draft, useAi, reuseExisting:!forceNew.value } }))
    const progress = await send('/materials/' + materialId + '/parse-jobs', { entries })
    if (item.value?.material.id !== materialId) return
    applyProgress(progress)
    queue.value = []
    detailMode.value = 'progress'
    if (progress.parseState!=='RUNNING' && progress.jobs.some(job=>job.resultId)) {
      await openMaterial(materialId,'results')
    } else {
      emit('notice', '解析任务已保存，可关闭窗口继续处理其他资料')
    }
    load(table.value.page)
  } catch (e) { panelError.value = e.message }
  finally { busy.value = false }
}

function applyProgress(progress) {
  item.value.parseJobs = progress.jobs
  item.value.parseState = progress.parseState
}

async function refreshProgress() {
  if (refreshingProgress.value || busy.value) return
  const seq = detailRequest
  const id = item.value.material.id
  refreshingProgress.value = true
  try {
    const progress = await api('/materials/' + id + '/parse-jobs')
    if (seq !== detailRequest || detailMode.value !== 'progress') return
    const finished = item.value.parseState === 'RUNNING' && progress.parseState !== 'RUNNING'
    applyProgress(progress)
    panelError.value = ''
    if (finished) {
      await openMaterial(id, progress.jobs.some(job=>job.resultId) ? 'results' : 'history')
      load(table.value.page)
    }
  } catch (e) { if (seq === detailRequest) panelError.value = e.message }
  finally { refreshingProgress.value = false }
}

async function retryJob(job) {
  const id = item.value.material.id
  const seq = ++detailRequest
  busy.value = true
  panelError.value = ''
  try {
    const progress = await send('/materials/' + id + '/parse-jobs/' + job.id + '/retry', {})
    if (seq === detailRequest) { applyProgress(progress); load(table.value.page) }
  } catch (e) { if (seq === detailRequest) panelError.value = e.message }
  finally { busy.value = false }
}

function listFilter(detail) {
  if (detail === 'pending' || detail === 'approved') {
    filters.value.status = detail.toUpperCase()
  } else if (detail === 'ready') {
    filters.value.status='APPROVED'; filters.value.parsed='false'
  } else if (detail === 'unparsed') {
    filters.value.parsed = 'false'
  } else if (detail?.startsWith('class:')) filters.value.classId=detail.slice(6)
  else if (detail?.startsWith('run:')) filters.value.runId=detail.slice(4)
  else if (detail==='originals') filters.value.originalsOnly=true
  else return false
  return true
}
async function openRoute(detail) {
  if (detail?.startsWith('upload') && props.session.admin) {
    openUpload(detail.split(':')[1])
  } else if (detail?.startsWith('parse:')) {
    await openMaterial(detail.slice(6),'parse')
  } else if (detail) await openMaterial(detail)
}

onMounted(async () => {
  poll = window.setInterval(async () => {
    if (document.hidden || busy.value || loading.value) return
    if (item.value && detailMode.value === 'progress' && item.value.parseState === 'RUNNING') {
      await refreshProgress()
    } else if (!item.value && table.value.rows.some(row => row.parseState === 'RUNNING')) await load(table.value.page)
  }, 5000)
  const filtered=listFilter(props.detail)
  const detail=props.detail
  await Promise.all([searchMaterials(), categoryOptions().then(value => { categories.value = value }).catch(e => { error.value = e.message })])
  if (!filtered && detail===props.detail) await openRoute(detail)
})
onUnmounted(() => { clearInterval(poll); detailRequest++; toolRequest++ })
function closeMaterial(force = false) {
  if (!force && unsavedReview.value && !window.confirm('原文审核意见或摘要尚未保存，确定放弃并关闭吗？')) return
  detailRequest++
  item.value = null
  resultId.value = ''
}
watch(() => props.detail, async detail => {
  closeMaterial(true)
  uploadForm.value = null
  classificationForm.value = null
  materialTool.value = null
  removalForm.value = null
  toolRequest++
  filters.value = freshFilters()
  if (listFilter(detail) || !detail) await searchMaterials()
  else await Promise.all([searchMaterials(),openRoute(detail)])
})
watch(() => props.subjectId, () => {
  filters.value.classId = nextScopeClass
  nextScopeClass = ''
  searchMaterials()
})
</script>

<template>
  <PageHeader :title="parseOnly ? '静态知识解析' : '文献原文管理'">
    <div v-if="!parseOnly" class="actions"><button v-if="session.admin" class="button secondary"
      :disabled="!selectedRows.length || loading" @click="confirmRemoval(table.rows.filter(row => selectedRows.includes(row.id)))">批量移除</button>
      <button class="button secondary" :disabled="!selectedRows.length" @click="editClassifications(selectedRows)">批量分类</button>
      <button v-if="session.admin" class="button primary" @click="openUpload()"><Upload :size="16" /> 手工上传</button></div>
  </PageHeader>
  <p v-if="error" class="message error" role="alert">{{ error }}</p>
  <div :class="parseOnly ? 'single-list-layout' : 'directory-layout'">
    <DirectoryTree v-if="!parseOnly" title="学科与疾病" all-label="全部原文" :nodes="visibleSubjects" :selected="filters.classId==='unlinked' ? 'unlinked' : subjectId" unassigned @select="filters.classId=''; $event===subjectId ? searchMaterials() : emit('scope',$event)">
      <button class="link" @click="emit('navigate','classifications','from-originals')">目录维护</button>
      <template #footer><button class="tree-entry" :class="{chosen:filters.classId==='unlinked'}" @click="showUnlinked">未关联病种</button></template>
    </DirectoryTree>
    <section class="panel list-panel">
      <form class="filters" @submit.prevent="searchMaterials">
        <label class="search"><Search :size="15" /><input v-model.trim="filters.query" maxlength="400" aria-label="检索原文" placeholder="搜索资料名称、来源或 DOI" /></label>
        <select v-model="filters.materialTypeId" aria-label="资料类型"><option value="">全部资料类型</option><option v-for="n in groupNodes('MATERIAL')" :key="n.id" :value="n.id">{{ n.name }}</option></select>
        <select v-model="filters.domainId" aria-label="知识类别"><option value="">全部知识类别</option><option v-for="n in groupNodes('DOMAIN')" :key="n.id" :value="n.id">{{ classPath(n) }}</option><option value="other">其他类别</option></select>
        <select v-if="parseOnly" v-model="filters.parseState" aria-label="解析状态" @change="filters.parsed=''"><option value="">全部解析状态</option><option v-for="(label,key) in parseStates" :key="key" :value="key">{{ label }}</option></select>
        <template v-else><select v-model="filters.format" aria-label="文件格式"><option value="">全部文件格式</option><option v-for="f in formats" :key="f">{{ f }}</option></select>
          <select v-model="filters.acquireMode" aria-label="获取方式"><option value="">全部获取方式</option><option v-for="(name,k) in modes" :key="k" :value="k">{{ name }}</option></select>
          <span class="date-range"><label class="filter-field">采集时间<input v-model="filters.from" aria-label="采集开始日期" type="date" :max="filters.until" /></label>
          <span>至</span><input v-model="filters.until" aria-label="采集结束日期" type="date" :min="filters.from" /></span>
        </template>
        <select v-model="filters.status" aria-label="原文审核状态"><option value="">全部原文审核状态</option><option v-for="s in selection(materialStates)" :key="s.value" :value="s.value">{{ s.label }}</option></select>
        <label v-if="!parseOnly" class="check"><input v-model="filters.originalsOnly" type="checkbox" /> 仅含原件</label>
        <button class="button primary" :disabled="loading">查询</button><button type="button" class="button secondary"
          @click="filters = {...freshFilters(), runId: filters.runId}; searchMaterials()">重置</button>
        <button v-if="filters.classId" type="button" class="link" @click="filters.classId = ''; searchMaterials()">清除筛选 · {{ activeClassName }}</button>
        <button v-if="filters.parsed === 'false'" type="button" class="link" @click="filters.parsed = ''; searchMaterials()">清除筛选 · 仅未解析</button>
        <template v-if="filters.runId">
          <button type="button" class="link" @click="emit('navigate','tasks','run:'+filters.runId)">返回采集批次</button>
          <button type="button" class="link" @click="emit('navigate','materials')">查看全部原文</button>
        </template>
      </form>
      <ListViewport v-if="table.rows.length" :label="parseOnly ? '解析列表' : '原文列表'" :reset-key="scrollKey" :busy="loading" @scroll="closeMore">
        <table :class="parseOnly ? 'production-list' : 'materials-list'"><thead><tr><th v-if="!parseOnly"><input type="checkbox" aria-label="选择当前页资料" :checked="selectedRows.length === table.rows.length"
          :indeterminate="selectedRows.length > 0 && selectedRows.length < table.rows.length"
          @change="selectedRows = $event.target.checked ? table.rows.map(r => r.id) : []" /></th>
          <th>序号</th><th>{{ parseOnly ? '原文资料' : '资料名称' }}</th>
          <template v-if="parseOnly"><th>解析意图 / 已生成</th><th>解析状态</th><th>生成知识</th><th>创建时间</th><th>更新时间</th></template>
          <template v-else><th>资料类型</th><th>知识类别</th><th>文件格式</th><th>获取方式</th><th>采集时间</th></template><th class="actions-cell">操作</th></tr></thead>
          <tbody><tr v-for="(row,i) in table.rows" :key="row.id">
            <td v-if="!parseOnly"><input type="checkbox" v-model="selectedRows" :value="row.id" :aria-label="'选择 ' + row.title" /></td>
            <td>{{ (table.page-1)*table.size+i+1 }}</td>
            <td><button class="link record-title" @click="openMaterial(row.id)">{{ row.title }}</button>
              <small class="subline">{{ parseOnly ? row.formatCode : businessText(row.sourceName) }}</small></td>
            <template v-if="parseOnly"><td>解析意图：{{ namesOf(row,'DOMAIN') }}<small class="subline">已生成：{{ row.generatedTypes.map(code=>categories.find(c=>c.code===code)?.name || code).join('、') || '暂无' }}</small></td><td>{{ row.parseState==='FAILED' && row.knowledgeCount ? '部分完成' : parseStates[row.parseState] }}
              <small v-if="row.status !== 'APPROVED'" class="subline">{{ materialStates[row.status] }}原文</small></td>
              <td><button v-if="row.knowledgeCount" class="link" @click="openMaterial(row.id,'results')">{{ row.knowledgeCount }} 条</button><span v-else>0 条</span></td>
              <td>{{ date(row.capturedAt) }}</td><td>{{ date(row.lastParsedAt) }}</td></template>
            <template v-else><td>{{ namesOf(row,'MATERIAL') }}</td><td>{{ namesOf(row,'DOMAIN') }}</td>
              <td>{{ row.formatCode === 'METADATA' ? '来源记录' : row.formatCode }}</td><td>{{ modes[row.acquireMode] || '—' }}</td><td>{{ date(row.capturedAt) }}</td></template>
            <td class="actions-cell"><div class="table-actions">
              <template v-if="!parseOnly"><button class="link" :aria-label="'查看原文：'+row.title" @click="openMaterial(row.id,'preview')">原文</button>
                <a :href="original(row.id)" :aria-label="(row.formatCode==='METADATA' ? '下载来源记录：' : '下载原件：')+row.title">下载</a></template>
              <button class="link" :aria-label="actionLabels[rowAction(row)]" :title="actionLabels[rowAction(row)]" @click="openMaterial(row.id,rowAction(row))">
                {{ !parseOnly && rowAction(row)==='results' ? '结果' : actionLabels[rowAction(row)] }}
              </button>
              <button v-if="!parseOnly" class="link" popovertarget="material-more" :aria-label="'更多：'+row.title" @click="chooseMore($event,row)">更多</button>
            </div></td>
          </tr></tbody></table></ListViewport>
      <EmptyState v-else :title="loading ? '正在查询原文' : '暂无匹配原文'" />
      <Pagination v-bind="table" pinned resizable :busy="loading" @change="load" @resize="resize" />
    </section>
  </div>
  <div v-if="!parseOnly" id="material-more" ref="moreMenu" class="material-more" popover :style="morePosition">
    <button class="link" @click="openTool('info')">资料信息</button>
    <button class="link" @click="openTool('edit')">编辑资料</button>
    <button class="link" @click="openTool('usage')">使用记录</button>
    <button v-if="session.admin && moreRow && moreRow.parseState !== 'RUNNING'" class="link" @click="confirmRemoval([moreRow])">移除资料</button>
  </div>
  <UploadOriginal v-if="uploadForm" :task-id="uploadForm.taskId" :directory="directory" :upload-limits="session.uploadLimits"
    @close="uploadForm = null" @notice="emit('notice',$event)" @complete="uploaded" />

  <Knowledge v-if="item && detailMode==='results' && resultId" :session="session" :detail="resultId" :material-data="item"
    :initial-flow="flow" :start-review="startReview" :back-label="parseOnly?'返回解析列表':'返回原文列表'" :directory="directory"
    @flow="flow=$event" @reparse="openMaterial(item.material.mergedIntoId || item.material.id,'reparse')" @parse-history="openMaterial(item.material.id,'history')" @close="closeMaterial"
    @changed="load(table.page)" @notice="emit('notice',$event)" @navigate="(view,id)=>emit('navigate',view,id)" />
  <Drawer v-else-if="item" :title="item.material.title" :subtitle="({parse:'AI解析 · 选择知识模板',results:'解析结果',progress:'解析进度'})[detailMode] || '原文详情'" wide :busy="busy" @close="closeMaterial">
    <ProcessingMode v-if="!historicalOriginal" v-model="flow" :stage="parseFocus?'results':'original'" :busy="busy"
      :approved="item.material.status==='APPROVED'" :has-results="!!item.knowledge.total" :results="item.knowledge.total" @step="chooseStep" />
    <div class="toolbar">
      <StateBadge :state="item.material.archivedAt ? 'ARCHIVED' : item.material.mergedIntoId ? 'MERGED' : item.material.status"
        :labels="{...materialStates,ARCHIVED:'已移除',MERGED:'已并入'}" />
      <div class="actions">
        <a v-if="item.material.sourceUrl" class="button secondary" :href="item.material.sourceUrl" target="_blank" rel="noopener noreferrer"><ExternalLink :size="16" /> 原始来源</a>
        <button v-if="item.material.formatCode === 'PDF'" class="button secondary" @click="preview = !preview"><FileText :size="16" /> {{ preview ? '收起 PDF' : '预览 PDF' }}</button>
        <a class="button secondary" :href="original(item.material.id)"><Download :size="16" />
          {{ item.material.formatCode === 'METADATA' ? '下载来源记录' : '下载原件' }}</a>
        <button v-if="!parseFocus && session.admin && item.removal.archive" class="button secondary" :disabled="busy"
          @click="confirmRemoval([item.material])">移除资料</button>
      </div>
    </div>
    <p v-if="item.material.archivedAt" class="message">移除时间 {{ date(item.material.archivedAt,true) }} · {{ item.material.archivedBy }}<br>{{ item.material.archiveReason }}</p>
    <p v-if="item.material.mergedIntoId" class="message">此记录保留为历史来源。<button class="link" @click="openMaterial(item.material.mergedIntoId,'preview')">查看合并后的原文</button></p>
    <RelatedOriginals :rows="item.relatedOriginals" :disabled="busy" @open="openMaterial($event,'preview')" />
    <div class="original-file-line">
      <OriginalLink :material="item.material" />
      <small class="muted">{{ item.material.formatCode }} · {{ size(item.material.sizeBytes) }}</small>
    </div>
    <PdfReader v-if="preview" class="original-pdf" :material-id="item.material.id" :title="item.material.title" />
    <dl v-if="!parseFocus" class="metadata">
      <div><dt>来源</dt><dd>{{ businessText(item.material.sourceName) || '—' }}</dd></div>
      <div><dt>作者 / 机构</dt><dd>{{ [item.material.authors, item.material.publisher].filter(Boolean).join(' · ') || '—' }}</dd></div>
      <div><dt>发表日期</dt><dd>{{ item.material.published || '—' }}</dd></div>
      <div v-if="item.material.externalRef"><dt>DOI / 索引号</dt><dd>{{ item.material.externalRef }}</dd></div>
      <div><dt>采集时间</dt><dd>{{ date(item.material.capturedAt, true) }}</dd></div>
      <div v-if="item.material.fetchedUrl && item.material.fetchedUrl !== item.material.sourceUrl">
        <dt>获取来源</dt><dd><a :href="item.material.fetchedUrl" :title="item.material.fetchedUrl" target="_blank" rel="noopener noreferrer">查看实际获取页面</a></dd></div>
      <div><dt>SHA-256</dt><dd class="hash">{{ item.material.sha256 }}</dd></div>
      <div><dt>资料分类</dt><dd>{{ classifications.filter(node => item.classificationIds.includes(node.id)).map(classPath).join('、') || '未分类' }}
        <button v-if="!historicalOriginal" class="link" @click="editClassifications([item.material.id], item.classificationIds)">修改分类</button></dd></div>
    </dl>
    <section v-if="!parseFocus" class="form-section">
      <h3>原文摘要</h3>
      <p v-if="item.material.status === 'APPROVED' || historicalOriginal" class="reading-text">{{ item.material.sourceAbstract || '暂无原文摘要' }}</p>
      <textarea v-else v-model="summary" aria-label="原文摘要" rows="5" maxlength="12000" placeholder="可根据已核验的原件补充摘要"></textarea>
      <details v-if="item.material.rawText" class="raw-text" :open="showExtract"><summary>提取文本</summary><pre>{{ item.material.rawText }}</pre></details>
    </section>
    <section v-if="detailMode === 'progress'" class="form-section" aria-label="解析记录">
      <div class="toolbar"><h3>解析记录</h3>
        <button class="link" :disabled="refreshingProgress || busy" @click="refreshProgress">刷新进度</button></div>
      <p v-if="item.parseState === 'RUNNING'" class="muted" role="status">解析在后台进行，关闭窗口后可从列表继续查看。</p>
      <ul v-if="item.parseJobs.length" class="simple-list parse-jobs">
        <li v-for="job in item.parseJobs" :key="job.id">
          <div><strong>{{ job.label }}</strong><small class="subline">{{ date(job.queuedAt, true) }} · {{ job.actor }}<template v-if="job.parseLanguage"> · {{ parseLanguages[job.parseLanguage] }}</template></small>
            <p v-if="job.error" class="message error">{{ businessText(job.error) }}</p></div>
          <div class="actions">
            <StateBadge :state="job.state" :labels="jobStates" />
            <button v-if="job.resultId" class="link" :disabled="busy" @click="showResult(job.resultId)">查看知识</button>
            <button v-else-if="job.state === 'FAILED' && !historicalOriginal" class="link" :disabled="busy"
              @click="retryJob(job)">重试此项</button>
            <span v-else-if="job.state === 'COMPLETED'" class="muted">稿件已移除</span>
          </div>
        </li>
      </ul>
      <p v-else-if="item.parseState === 'RUNNING'" class="muted">正在处理本次解析请求。</p>
      <button v-if="!historicalOriginal && item.parseState !== 'RUNNING' && !item.knowledge.total"
        class="button secondary" @click="openMaterial(item.material.id,'append')">选择解析模板</button>
    </section>
    <section v-if="item.knowledge.total && detailMode !== 'parse'" class="form-section" aria-label="已生成的知识">
      <div class="toolbar"><h3>已生成的知识 · {{ item.knowledge.total }} 条</h3>
        <div class="actions">
          <button v-if="item.parseJobs.length && detailMode !== 'progress'" class="link" @click="detailMode='progress'">解析记录</button>
          <button v-if="!historicalOriginal && item.material.status === 'APPROVED' && item.parseState !== 'RUNNING'"
            class="link" @click="openMaterial(item.material.id,'append')">追加解析模板</button>
        </div></div>
      <ul class="simple-list"><li v-for="entry in item.knowledge.rows" :key="entry.id">
        <button class="link" @click="showResult(entry.id)">{{ entry.title }}</button>
        <span>{{ categories.find(c => c.code === entry.typeCode)?.name || entry.typeCode }} · {{ knowledgeStates[entry.status] }} · {{ date(entry.updatedAt) }}</span>
        <button v-if="parseOnly" class="link" @click="emit('navigate','templates',entry.typeCode + ':' + (entry.knowledgeClass || ''))">查看模板</button>
      </li></ul>
      <button v-if="item.knowledge.total > item.knowledge.rows.length" class="link" @click="emit('navigate','knowledge','material:' + item.material.id)">查看全部 {{ item.knowledge.total }} 条</button>
    </section>
    <section v-if="!historicalOriginal && item.material.status !== 'APPROVED'" class="form-section form-grid">
      <h3>原文审核</h3>
      <label>原件显示名称<input v-model.trim="reviewedTitle" maxlength="400" :disabled="busy" /></label>
      <label>审核意见<textarea v-model.trim="notes" rows="3" maxlength="1000" placeholder="退回时需填写原因"></textarea></label>
    </section>
    <section v-else-if="detailMode === 'parse'" class="form-section form-grid">
      <h3><Sparkles :size="18" /> 生成设置</h3>
      <p v-if="item.material.formatCode === 'PDF'" class="muted">扫描页会在模型解析时自动识别文字。请在审核时按依据页码对照原件。</p>
      <p v-if="item.knowledge.total" class="muted">{{ forceNew?'重新解析将生成独立待审稿，已有结果可继续查看。':'模型解析会复用相同模板、对象和输出语言的已有结果。' }}</p>
      <div class="two-fields parse-template-fields">
        <label>知识类型<select v-model="chosen.typeCode" :disabled="busy" @change="chooseType">
          <option value="">选择知识类型</option><option v-for="entry in categories" :key="entry.code" :value="entry.code">{{ entry.name }}</option>
        </select></label>
        <fieldset v-if="chosen.typeCode" class="subclass-choice">
          <legend>知识子类</legend>
          <details v-if="classes.length">
            <summary>{{ selectedClasses.length ? '已选 '+selectedClasses.length+' 项' : '模型自动匹配（可手选多项）' }}</summary>
            <div class="subclass-options">
              <label v-for="entry in classes" :key="entry.code" class="check">
                <input v-model="chosen.knowledgeClasses" type="checkbox" :value="entry.code" :disabled="busy" />{{ entry.name }}（{{ entry.code }}）
              </label>
            </div>
          </details>
          <p v-else-if="classError" class="message error" role="alert">{{ classError }} <button class="link" @click="chooseType">重试</button></p>
          <p v-else class="muted">{{ loadingClasses ? '正在加载知识子类…' : '此类型无可选子类' }}</p>
          <ul v-if="selectedClasses.length" class="subclass-picked" aria-label="已选知识子类">
            <li v-for="entry in selectedClasses" :key="entry.code">{{ entry.name }}</li>
          </ul>
        </fieldset>
      </div>
      <fieldset v-if="canAdd && targetKeys.length" class="form-choice"><legend>解析对象</legend>
        <label v-if="targetKeys.length>1">关联字典<select v-model="targetRelation" :disabled="busy" @change="targetValues=[];targetNames={}">
          <option v-for="key in targetKeys" :key="key" :value="key">{{ relations[key] || key }}</option></select></label>
        <BusinessRelation :key="chosen.typeCode+'/'+targetRelation" :type="chosen.typeCode" :relation="targetRelation"
          :label="relations[targetRelation] || targetRelation" v-model="targetValues" :editable="!busy" @choose="o=>targetNames[o.value]=o.name"/>
        <small class="muted">{{ automaticClass ? '模型按原文和每个解析对象匹配子类，分别建稿。' : '每个子类和对象组合单独建稿。未选对象时，每个子类按整篇原文建稿。' }}</small>
      </fieldset>
      <ul v-if="queue.length" class="simple-list"><li v-for="row in queue" :key="row.requestId">
        <strong>{{ row.label }}</strong><span>待提交</span>
        <button class="link" :disabled="busy" @click="queue=queue.filter(r => r !== row)">移除</button>
      </li></ul>
      <div class="actions">
        <button class="button secondary" :disabled="busy || !canAdd" @click="addTemplate()">加入解析列表</button>
        <button v-if="canAdd && (!category.classRequired || selectedClasses.length===1) && selectedClasses.length<2" class="link" :disabled="busy"
          @click="emit('navigate','templates',chosen.typeCode + ':' + (chosen.knowledgeClasses[0] || ''))">查看模板</button>
        <button v-for="entry in selectedClasses.length>1 ? selectedClasses : []" :key="entry.code" class="link" :disabled="busy"
          @click="emit('navigate','templates',chosen.typeCode + ':' + entry.code)">查看{{ entry.name }}模板</button>
        <button class="button secondary" :disabled="busy || !canHandDraft" @click="draft(false)">手工建稿</button>
        <button class="button primary" :disabled="busy || (!canAdd && !queue.length)" @click="draft(true)">
          <Sparkles :size="17" /> {{ busy ? '正在提交…' : '模型解析' }}
        </button>
        <button v-if="item.knowledge.total" class="link" :disabled="busy" @click="openMaterial(item.material.id,'results')">返回已有结果</button>
      </div>
    </section>
    <p v-if="panelError" class="message error" role="alert">{{ panelError }}</p>
    <section v-if="!parseFocus && item.runs.length" class="form-section">
      <h3>采集任务执行</h3>
      <ul class="simple-list"><li v-for="entry in item.runs" :key="entry.id">
        <button class="link" @click="emit('navigate', 'tasks', 'run:' + entry.id)">{{ date(entry.startedAt, true) }}</button><span>{{ entry.actor }}</span>
      </li></ul>
    </section>
    <Events v-if="!parseFocus" :events="item.events" />
    <template v-if="!historicalOriginal && item.material.status !== 'APPROVED'" #footer>
      <button v-if="item.material.status === 'PENDING'" class="button secondary" :disabled="busy" @click="review(false)">退回原文</button>
      <button class="button primary" :disabled="busy" @click="review(true)">原文审核通过</button>
    </template>
    <template v-else-if="!historicalOriginal && !parseFocus && !item.knowledge.total" #footer>
      <button class="button primary" @click="openMaterial(item.material.id,'parse')">{{ item.parseState === 'RUNNING' ? '查看进度' : item.parseState === 'FAILED' ? '重试解析' : 'AI解析' }}</button>
    </template>
  </Drawer>
  <MaterialTools v-if="materialTool" :record="materialTool.record" :mode="materialTool.mode" :directory="classifications"
    @close="materialTool=null" @saved="materialSaved" @navigate="(view,id)=>{ materialTool=null; emit('navigate',view,id) }" />
  <Drawer v-if="removalForm" :title="removalForm.rows.length === 1 ? '移除资料' : '批量移除资料'" :busy="busy" @close="removalForm=null">
    <template v-if="removalForm.report">
      <p class="message" role="status">已移除 {{ removalForm.report.removed }} 份，未移除 {{ removalForm.report.skipped.length }} 份。</p>
      <ul class="simple-list"><li v-for="row in removalForm.report.skipped" :key="row.id">
        <strong>{{ row.title }}</strong><span>{{ row.message }}</span>
      </li></ul>
    </template>
    <form v-else id="archive-originals" class="form-grid" @submit.prevent="archiveSelection">
      <p>将 {{ removalForm.rows.length }} 份资料及关联稿件移出工作台。历史原件、关联和日志可继续查阅。</p>
      <ul class="simple-list"><li v-for="row in removalForm.rows" :key="row.id">{{ row.title }}</li></ul>
      <label>移除原因<textarea v-model.trim="removalForm.reason" required maxlength="400" rows="2" :disabled="busy"></textarea></label>
      <p v-if="removalForm.error" class="message error" role="alert">{{ removalForm.error }}</p>
    </form>
    <template #footer>
      <button class="button secondary" :disabled="busy" @click="removalForm=null">{{ removalForm.report ? '关闭' : '取消' }}</button>
      <button v-if="!removalForm.report" class="button danger" form="archive-originals" :disabled="busy || !removalForm.reason.trim()">确认移除</button>
    </template>
  </Drawer>
  <Drawer v-if="classificationForm" :title="classificationForm.title || (classificationForm.materialIds.length > 1 ? '批量分类' : '资料分类')"
    :busy="busy" @close="classificationForm = null">
    <form id="assign-classification" class="form-grid" @submit.prevent="saveClassifications">
      <label>分类维度<select v-model="classificationForm.groupCode" @change="chooseClassGroup">
        <option v-for="(label, key) in groups" :key="key" :value="key">{{ label }}</option>
      </select></label>
      <label v-if="classificationForm.groupCode==='MATERIAL'">资料类型<select :value="classificationForm.classIds[0] || ''"
        @change="classificationForm.classIds=$event.target.value ? [$event.target.value] : []">
        <option value="">按其他资料归类</option>
        <option v-for="node in currentClassOptions" :key="node.id" :value="node.id">{{ classPath(node) }}</option>
      </select></label>
      <div v-else class="form-grid">
        <span class="field-caption">分类（未选择时清除此维度）</span>
        <OptionPicker v-model="classificationForm.classIds"
          :options="currentClassOptions.map(node => ({ value: node.id, label: classPath(node), sublabel: node.businessCode }))"
          placeholder="搜索分类名称或编码" :disabled="busy" />
      </div>
      <p v-if="classificationError" class="message error" role="alert">{{ classificationError }}</p>
    </form>
    <template #footer>
      <button class="button secondary" :disabled="busy" @click="classificationForm=null">取消</button>
      <button class="button primary" form="assign-classification" :disabled="busy">保存所选分类</button>
    </template>
  </Drawer>
</template>
