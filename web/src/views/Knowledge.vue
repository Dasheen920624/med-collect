<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ExternalLink, FileText, RefreshCw, Search, Send, Sparkles, Trash2 } from '@lucide/vue'
import { api, categoryOptions, list, send } from '../api'
import { usePagedList } from '../usePagedList'
import { aiRecommendations, businessText, date, knowledgeStates, parseLanguages, relations, size } from '../labels'
import Drawer from '../components/Drawer.vue'
import AiReviewPanel from '../components/AiReviewPanel.vue'
import EmptyState from '../components/EmptyState.vue'
import BusinessRelation from '../components/BusinessRelation.vue'
import BusinessTargetPicker from '../components/BusinessTargetPicker.vue'
import BusinessSyncReceipt from '../components/BusinessSyncReceipt.vue'
import BusinessProperty from '../components/BusinessProperty.vue'
import BusinessReference from '../components/BusinessReference.vue'
import OriginalLink from '../components/OriginalLink.vue'
import PdfReader from '../components/PdfReader.vue'
import Events from '../components/Events.vue'
import KnowledgeDifferences from '../components/KnowledgeDifferences.vue'
import Pagination from '../components/Pagination.vue'
import ListViewport from '../components/ListViewport.vue'
import StateBadge from '../components/StateBadge.vue'
import PageHeader from '../components/PageHeader.vue'
import ProcessingMode from '../components/ProcessingMode.vue'
import DraftEvidence from '../components/DraftEvidence.vue'
import RelatedOriginals from '../components/RelatedOriginals.vue'

const props = defineProps({ session: Object, detail: String, subjectId: String, directory: Array, materialData:Object,
  initialFlow:{type:String,default:'single'}, startReview:Boolean, backLabel:{type:String,default:'返回审核列表'} })
const emit = defineEmits(['navigate', 'notice','close','reparse','parse-history','flow','changed'])
const flow = ref(props.initialFlow)
const resultsView = ref(!!props.materialData && !props.startReview)
const expanded = ref(false)
const showResultRelations=ref(false)
const bodyPane = ref(null), metadata = ref(null)
const citationInput = ref(null)
const suggestedCitation = ref(null), citationMessage = ref('')
const classificationInput = ref(null), suggestedClass = ref(null), classificationMessage = ref('')
const sourceWidth=ref(48)
function setWidth(value) { sourceWidth.value=Math.max(30,Math.min(70,value)) }
function resizePanes(event) {
  const handle=event.currentTarget
  if (event.type==='pointerdown') handle.setPointerCapture(event.pointerId)
  if (!handle.hasPointerCapture(event.pointerId)) return
  const bounds=handle.parentElement.getBoundingClientRect()
  setWidth(Math.round(100*(event.clientX-bounds.left)/bounds.width))
}
function chooseFlow(value) { flow.value=value; emit('flow',value) }
function step(key) {
  if (key==='original') { reading.value='source'; return }
  resultsView.value=key==='results'
  reading.value='split'
}
function scrollSection(event) {
  const target=bodyPane.value?.querySelector('[data-chapter="'+event.target.value+'"]')
  if (target?.tagName==='DETAILS') target.open=true
  target?.scrollIntoView({block:'start'})
  event.target.value=''
}
const workQueues = { REVIEW:'待审核', DELIVERY:'同步办理', EDIT:'草稿与退回', RECORDS:'办理记录', '':'全部' }
const freshFilters = (queue = 'REVIEW') => ({ query: '', queue, outcome: '', materialId: '', submission:'', publication:'',
  classificationId:'', typeCode:'', knowledgeClass:'', includeHistory:false })
const filters = ref(freshFilters())
const materialChoices = ref([])
const materialQuery = ref('')
const content = ref(null)
const reading = ref('split')
const comparisonHeading = ref(null)
async function showComparison() {
  if (reading.value === 'source') {
    reading.value = 'split'
    await nextTick()
  }
  comparisonHeading.value?.scrollIntoView({ block:'start' })
  comparisonHeading.value?.focus({ preventScroll:true })
}
const sourceText = ref('')
const sourceError = ref('')
const evidenceQuery=ref(''), evidenceMessage=ref(''), hit=ref(null), pdfReader=ref(null), marked=ref(null)
const lastEvidenceTerm = ref(''), evidenceHits = ref([]), evidenceHitIndex = ref(-1)
let evidenceRequest=0
async function showOriginalPage(page) {
  const seq=++evidenceRequest
  evidenceQuery.value=''; hit.value=null; lastEvidenceTerm.value=''; evidenceHits.value=[]; evidenceHitIndex.value=-1
  if (reading.value==='knowledge') reading.value='split'
  await nextTick()
  if (seq!==evidenceRequest) return
  evidenceMessage.value=pdfReader.value?.go(page,true) ? '已定位到第 '+page+' 页' : '依据页码超出原件范围'
}
function findTextMatches(haystack, needle) {
  const matches = []
  const lower = haystack.toLowerCase(), q = needle.toLowerCase()
  let pos = 0
  while ((pos = lower.indexOf(q, pos)) >= 0) {
    matches.push({ at: pos, end: pos + needle.length })
    pos += Math.max(1, needle.length)
  }
  if (matches.length) return matches
  const escaped = needle.trim().split(/\s+/).map(part => part.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('\\s+')
  if (!escaped) return []
  const re = new RegExp(escaped, 'gi')
  for (const m of haystack.matchAll(re)) matches.push({ at: m.index, end: m.index + m[0].length })
  return matches
}
async function locateEvidence(query=evidenceQuery.value) {
  const term=query.trim(), id=content.value?.material.id, seq=++evidenceRequest
  if (!id || !term) return
  evidenceQuery.value=term; evidenceMessage.value=''
  if (reading.value==='knowledge') reading.value='split'
  try {
    if (content.value.material.formatCode==='PDF') {
      hit.value=null; lastEvidenceTerm.value=''; evidenceHits.value=[]; evidenceHitIndex.value=-1
      const result=await list('/materials/'+id+'/pdf-preview/locate',{q:term})
      if (seq!==evidenceRequest) return
      if (result.page) { pdfReader.value?.go(result.page); evidenceMessage.value='已定位到第 '+result.page+' 页' }
      else evidenceMessage.value='原件文字层中未找到该片段'
    } else {
      if (term === lastEvidenceTerm.value && evidenceHits.value.length > 1) {
        evidenceHitIndex.value = (evidenceHitIndex.value + 1) % evidenceHits.value.length
      } else {
        evidenceHits.value = findTextMatches(sourceText.value, term)
        lastEvidenceTerm.value = term
        evidenceHitIndex.value = evidenceHits.value.length ? 0 : -1
      }
      if (!evidenceHits.value.length) {
        hit.value = null
        evidenceMessage.value = '原文中未找到该片段'
      } else {
        hit.value = evidenceHits.value[evidenceHitIndex.value]
        evidenceMessage.value = evidenceHits.value.length > 1
          ? `已定位到第 ${evidenceHitIndex.value + 1} / ${evidenceHits.value.length} 处匹配（再次点击查看下一处）`
          : '已定位到原文片段'
        await nextTick(); marked.value?.scrollIntoView({ block: 'center' })
      }
    }
  } catch(e) { if(seq===evidenceRequest) evidenceMessage.value=e.message }
}
const siblings = ref(null)
const switchBusy = ref(false)
let detailRequest = 0
const siblingIndex = computed(()=>siblings.value?.rows.findIndex(r=>r.id===draft.value?.id) ?? -1)
const position = computed(()=>siblingIndex.value<0 ? 0 : (siblings.value.page-1)*siblings.value.size+siblingIndex.value+1)
async function adjacent(offset) {
  if (!position.value || switchBusy.value) return
  const target = position.value+offset
  if (target<1 || target>siblings.value.total) return
  const page = Math.ceil(target/siblings.value.size)
  switchBusy.value=true
  try {
    const items = page===siblings.value.page ? siblings.value : await list('/knowledge/'+draft.value.id+'/siblings',{page})
    const row=items.rows[(target-1)%items.size]
    if (row) await openDraft(row.id,items)
  } catch(e) { panelIssue.value=e.message }
  finally { switchBusy.value=false }
}
const classLabel = ref('')
const classOptions = ref([])
watch([() => content.value?.knowledge?.typeCode,() => content.value?.knowledge?.knowledgeClass], async ([type,code], _, onCleanup) => {
  let active = true
  onCleanup(() => { active = false })
  classLabel.value = ''
  classOptions.value = []
  if (!type) return
  try {
    const options = await categoryOptions('/categories/'+type+'/classes')
    if (active) { classOptions.value = options; classLabel.value = options.find(c => c.code === code)?.name || '' }
  } catch { /* The stored business code remains visible when the directory is unavailable. */ }
})
const processLabels = { DRAFT:'草稿', PENDING:'待审核', READY:'待同步', RETURNED:'已退回', SYNCING:'同步中',
  SYNCED:'已同步', SKIPPED:'相同已跳过', SYNC_FAILED:'同步异常', REFERENCE_ONLY:'仅供对照', SYNC_DECLINED:'不予同步' }
const queueStates = { REVIEW:[], DELIVERY:['READY','SYNCING','SYNC_FAILED'], EDIT:['DRAFT','RETURNED'],
  RECORDS:['SYNCED','SKIPPED','REFERENCE_ONLY','SYNC_DECLINED'], '':Object.keys(processLabels) }
const listActions = { DRAFT:'编辑', RETURNED:'修改', PENDING:'审核', APPROVED:'办理同步', SYNC_FAILED:'处理' }
const processState = row => row.syncPhase === 'SKIPPED' ? 'SKIPPED' : row.status === 'APPROVED' ? 'READY' : row.status
const latestAdvice = computed(() => content.value?.events?.find(e => e.action === 'AI_REVIEW'
  && e.note?.startsWith('版本 ' + content.value.knowledge.revision + ' · ')))
let choiceRequest = 0
let choiceTimer
let choicesLoaded = false, choiceController
async function loadChoices() {
  const seq = ++choiceRequest
  choiceController?.abort()
  choiceController = new AbortController()
  try {
    const items = await list('/materials/choices', { query: materialQuery.value, size: 50, subjectId: props.subjectId },{signal:choiceController.signal})
    if (seq===choiceRequest) choicesLoaded = true
    if (seq === choiceRequest) materialChoices.value = items.rows
  } catch (e) { if (seq === choiceRequest && e.name!=='AbortError') issue.value = e.message }
}
function searchChoices() {
  choicesLoaded = false
  clearTimeout(choiceTimer)
  choiceTimer = setTimeout(loadChoices,180)
}
function clearChoices() {
  clearTimeout(choiceTimer)
  choiceRequest++
  choiceController?.abort()
  choicesLoaded = false
  materialQuery.value = ''
  materialChoices.value = []
}
const categories = ref({})
const scopedList = computed(() => {
  const { classificationId, typeCode, knowledgeClass } = filters.value
  if (classificationId) return props.directory?.find(node => node.id === classificationId)?.name || '当前资料分类'
  if (typeCode) return [categories.value[typeCode] || typeCode, knowledgeClass].filter(Boolean).join(' · ')
  return ''
})
const form = ref(null)
const evidencePageInput = ref('')
const isPdf = computed(() => content.value?.material?.formatCode === 'PDF')
const suggestedPages = computed(() => content.value?.revisionEvidence?.pagesSaved ? [] : content.value?.parsedEvidencePages || [])
const displayedEvidencePages = computed(() => (content.value?.revisionEvidence?.pagesSaved
  ? content.value.revisionEvidence.pages : suggestedPages.value).join('、'))
const note = ref('')
const noteInput = ref(null)
const removeReason = ref('')
const acceptSimilar = ref(false)
const issue = ref('')
const panelIssue = ref('')
const comparisonIssue = ref('')
const advice = ref(null)
const adviceBusy = ref(false), adviceIssue = ref('')
const aiReviewSection = ref(null)
let adviceRequest = 0
const versions = ref(null)
const versionDetail = ref(null)
const busy = ref(false)
const { table, loading, scrollKey, load: loadPage, search, resize } = usePagedList('/knowledge', 10, issue)
let poll

const draft = computed(() => content.value?.knowledge)
const review = computed(() => content.value?.syncReview)
const archived = computed(() => !!content.value?.material.archivedAt)
const pending = computed(() => !archived.value && draft.value?.status === 'PENDING')
const editable = computed(() => !resultsView.value && !archived.value && ['DRAFT', 'RETURNED'].includes(draft.value?.status))
const canAiReview = computed(() => !archived.value && ['DRAFT', 'RETURNED', 'PENDING'].includes(draft.value?.status))
const aiReview = computed(() => advice.value || content.value?.aiReview || null)
const aiTone = code => code === 'PASS' ? 'green' : code === 'REJECT' ? 'red' : 'amber'
const canEditEvidence = computed(() => editable.value || (!resultsView.value && pending.value))
const canEditClass = computed(() => canEditEvidence.value && content.value?.classificationEditable)
const classChanged = computed(() => canEditClass.value && (form.value?.knowledgeClass || '') !== (draft.value?.knowledgeClass || ''))
const selectedClassification = computed(() => {
  const selection = suggestedClass.value || content.value?.parsedClassification
  return selection?.code === form.value?.knowledgeClass ? selection : null
})
const citationChanged = computed(() => (form.value?.fields.laiyuan || '').trim() !== (draft.value?.fields.laiyuan || '').trim())
const pagesChanged = computed(() => isPdf.value && evidencePageInput.value !== displayedEvidencePages.value)
const pendingReviewChanged = computed(() => pending.value && (citationChanged.value || pagesChanged.value || classChanged.value))
const parsedCitation = computed(() => {
  const suggestion = suggestedCitation.value || content.value?.parsedCitation
  return suggestion && form.value?.fields.laiyuan?.includes(suggestion.citation) ? suggestion : null
})
const removableDraft = computed(() => props.session.admin && !archived.value && draft.value?.status === 'DRAFT'
  && !draft.value.remoteId && !draft.value.syncPhase && !draft.value.updateTargetId)
const changedFields = computed(() => pendingReviewChanged.value || (editable.value && form.value && (form.value.title !== draft.value.title
  || form.value.knowledgeClass !== (draft.value.knowledgeClass || '') || form.value.summary !== (draft.value.summary || '') || JSON.stringify(form.value.fields) !== JSON.stringify(draft.value.fields)
  || pagesChanged.value
  || Object.entries(form.value.relations).some(([k,v]) => JSON.stringify(v) !== JSON.stringify(draft.value.relations[k] || [])))))
const duplicateDraft = computed(() => !changedFields.value && content.value?.duplicateDraft)
const otherFields = computed(() => draft.value?.schema.fields.filter(field => field.id !== draft.value.schema.summaryKey
  && !['laiyuan','references'].includes(field.id)) || [])
const canSync = computed(() => !archived.value && (['APPROVED', 'SYNC_FAILED'].includes(draft.value?.status)
  || (draft.value?.status === 'SYNCING' && draft.value.syncLease < Date.now())))
const businessOriginal = computed(() => !!props.session.businessOriginalFormats?.includes(content.value?.material?.formatCode))
const businessTransferError = computed(() => {
  if (!businessOriginal.value || review.value?.uploadOriginal === false || !content.value) return ''
  const maximum = props.session.businessOriginalBytes
  return maximum && content.value.material.sizeBytes > maximum
    ? `这份原件超过业务系统 ${size(maximum)} 的附件上限，可在采集系统下载。` : ''
})
const unconfirmedCreate = computed(() => draft.value?.syncPhase === 'POSTING'
  && content.value?.events.some(event => event.action === 'SYNC_CREATE_REQUESTED'))
const canReopen = computed(() => !archived.value
  && ['APPROVED', 'SYNC_FAILED', 'REFERENCE_ONLY', 'SYNC_DECLINED'].includes(draft.value?.status)
  && !draft.value?.remoteId && !draft.value?.syncPhase)
const canCompare = computed(() => !archived.value && props.session.cdssConfigured && !draft.value?.remoteId && !draft.value?.syncPhase
  && ['PENDING', 'APPROVED', 'SYNC_FAILED', 'REFERENCE_ONLY','SYNC_DECLINED'].includes(draft.value?.status))
const needsReview = computed(() => !review.value?.approved && !draft.value?.remoteId && !draft.value?.syncPhase)
const approveReady = computed(() => !props.session.cdssConfigured || (!review.value?.qualityIssues?.length
  && (['UPDATE','SKIP'].includes(review.value?.operation) || (review.value?.operation === 'CREATE' && review.value.similarityChecked))))
const citationLinks = computed(() => {
  const value = form.value?.fields?.laiyuan || ''
  const links = new Map()
  for (const line of value.split(/\r?\n/)) {
    const title = line.match(/《([^》]+)》/)?.[1]
    for (const match of line.matchAll(/https?:\/\/[^\s<>"'，。；、]+/gi)) {
      try {
        const url = new URL(match[0].replace(/[）)；;。]+$/, ''))
        if (['http:','https:'].includes(url.protocol) && !url.username && !url.password) links.set(url.href, title || url.hostname)
      } catch { /* Unusable citations remain visible in the original note. */ }
    }
    const doi = line.match(/\b10\.\d{4,9}\/[-._;()/:a-z0-9]+/i)?.[0].replace(/[.;]+$/, '')
    if (doi && ![...links.keys()].some(url => url.includes(doi))) links.set('https://doi.org/' + doi, title || ('DOI ' + doi))
  }
  return [...links].map(([href, label]) => ({ href, label }))
})
const similar = computed(() => review.value?.related || [])
const canDecline = computed(() => canCompare.value && ['PENDING','REFERENCE_ONLY'].includes(draft.value?.status)
  && (review.value?.target || review.value?.candidates?.length || similar.value.length))
const declined = computed(() => draft.value?.status === 'SYNC_DECLINED' ? content.value?.events.find(e => e.action==='SYNC_DECLINED') : null)
const linkedRecord = computed(() => {
  if (!draft.value?.remoteId || review.value?.target?.id === draft.value.remoteId) return null
  return { id:draft.value.remoteId, title:draft.value.title, url:draft.value.remoteUrl }
})
const hasVersionTarget = computed(() => draft.value?.remoteId || draft.value?.updateTargetId || review.value?.target)
const reviewMessages = {
  CREATE: '未发现重复。审核通过后可新增到业务系统。',
  UPDATE: '这条知识由采集系统新增。人工审核通过后，沿用原业务 ID 更新并保存版本记录。',
  SKIP: '匹配内容一致。审核通过后可登记跳过。',
  CHOOSE: '找到多个匹配记录。请选择对应的业务知识，核对来源和差异。',
  REFERENCE_ONLY: '这条业务知识缺少采集系统的新增回执。可查看业务原文与差异，稿件已归入「业务原有 · 仅对照」。',
}

function load(page) {
  if (props.materialData) { emit('changed'); return }
  return loadPage(page)
}

function searchKnowledge() {
  const { outcome, includeHistory, ...rest } = filters.value
  const sync = ['READY','SYNCED','SKIPPED'].includes(outcome) ? outcome : ''
  return search({ ...rest, status:sync ? '' : outcome, sync, includeHistory:includeHistory || undefined, subjectId:props.subjectId })
}

function selectQueue(queue) {
  if (filters.value.queue === queue) return
  filters.value.queue = queue
  filters.value.outcome = ''
  filters.value.submission = ''
  filters.value.publication = ''
  filters.value.includeHistory = false
  searchKnowledge()
}

function clearSearch() {
  filters.value = freshFilters(filters.value.queue)
  clearChoices()
  searchKnowledge()
}

function setDraft(data, resetNote) {
  if (draft.value?.id !== data.knowledge.id) {
    versions.value = null
    versionDetail.value = null
    showResultRelations.value=false
    reading.value = 'split'
    ++evidenceRequest
    evidenceQuery.value=''; evidenceMessage.value=''; hit.value=null
  }
  if (draft.value?.id !== data.knowledge.id || draft.value?.revision !== data.knowledge.revision) {
    ++adviceRequest
    advice.value = null; adviceBusy.value = false; adviceIssue.value = ''
    suggestedCitation.value = null; citationMessage.value = ''
    suggestedClass.value = null; classificationMessage.value = ''; comparisonIssue.value = ''
    acceptSimilar.value = false
  }
  content.value = data
  evidencePageInput.value=displayedEvidencePages.value
  const knowledge = data.knowledge
  form.value = {
    title: knowledge.title, knowledgeClass:knowledge.knowledgeClass || '', summary: knowledge.summary || '', fields: { ...knowledge.fields },
    relations: Object.fromEntries(Object.entries(knowledge.relations).map(([key, values]) => [key, [...values]])),
  }
  if (resetNote) note.value = ''
}

watch(() => content.value?.material?.id, async (id, _, onCleanup) => {
  let active = true
  onCleanup(() => { active = false })
  sourceText.value = ''
  sourceError.value = ''
  ++evidenceRequest; evidenceQuery.value=''; evidenceMessage.value=''; hit.value=null
  if (!id || content.value.material.formatCode === 'PDF') return
  if (props.materialData?.material.id===id) {
    sourceText.value=props.materialData.material.rawText || props.materialData.material.sourceAbstract || '此格式请下载原件查看。'
    return
  }
  try {
    const data = await api('/materials/' + id)
    if (active) sourceText.value = data.material.rawText || data.material.sourceAbstract || '此格式请下载原件查看。'
  } catch (e) { if (active) sourceError.value = e.message }
})

async function preReview() {
  if (changedFields.value) {
    adviceIssue.value = '请先保存修改后再发起 AI 知识审核'
    return
  }
  const seq = ++adviceRequest
  const id = draft.value.id
  adviceBusy.value = true
  adviceIssue.value = ''
  try {
    const result = await send('/knowledge/' + id + '/pre-review', { revision: draft.value.revision })
    if (seq === adviceRequest) {
      advice.value = result
      if (content.value?.knowledge?.id === id) content.value.aiReview = result
      load(table.value.page)
      api('/knowledge/' + id).then(data => {
        if (seq === adviceRequest && draft.value?.id === id) {
          content.value.events = data.events
          content.value.aiReview = data.aiReview || result
        }
      }).catch(() => { /* Keep advice visible even if audit log refresh fails. */ })
    }
  } catch (e) {
    if (seq === adviceRequest) adviceIssue.value = e.message
  } finally {
    if (seq === adviceRequest) adviceBusy.value = false
  }
}

async function adoptAiReview(text) {
  note.value = text
  if (reading.value === 'source') { reading.value = 'split'; await nextTick() }
  noteInput.value?.scrollIntoView({ block: 'center' })
  noteInput.value?.focus({ preventScroll: true })
}

function closeDraft() {
  if (changedFields.value && !window.confirm('放弃尚未保存的修改并返回列表？')) return
  detailRequest++
  adviceRequest++
  content.value=null; siblings.value=null; expanded.value=false; resultsView.value=!!props.materialData
  if (props.materialData) emit('close')
}

async function openDraft(id, page, focusAi = false) {
  const seq=++detailRequest
  try {
    const data=await api('/knowledge/' + id)
    if (seq!==detailRequest) return
    const kept=page || (siblings.value?.rows.some(r=>r.id===id) ? siblings.value : null)
    siblings.value=kept
    setDraft(data, true)
    removeReason.value=''
    panelIssue.value = ''
    if (focusAi) {
      resultsView.value = false
      await nextTick()
      aiReviewSection.value?.scrollIntoView({ block: 'start' })
    }
    if (!kept) {
      const result=await api('/knowledge/'+id+'/siblings')
      if (seq===detailRequest) siblings.value=result
    } else {
      const entry=kept.rows.find(row=>row.id===id)
      if (entry) Object.assign(entry,{title:data.knowledge.title,status:data.knowledge.status,revision:data.knowledge.revision})
    }
  } catch (e) { if (seq===detailRequest) { issue.value = e.message; panelIssue.value=e.message } }
}

async function compare(targetId, manual = false) {
  if (pendingReviewChanged.value) return
  busy.value = true
  panelIssue.value = ''
  comparisonIssue.value = ''
  const { id, revision } = draft.value
  try {
    await send('/knowledge/' + id + '/sync-review', { revision, targetId, manual })
    setDraft(await api('/knowledge/' + id), false)
    await load(table.value.page)
  } catch (e) { comparisonIssue.value = e.message }
  finally { busy.value = false }
}

async function revise() {
  busy.value = true
  panelIssue.value = ''
  try {
    const result = await send('/knowledge/' + draft.value.id + '/revisions', { revision: draft.value.revision })
    await openDraft(result.id)
    await load(table.value.page)
    emit('notice', '已打开新版本草稿')
  } catch (e) { panelIssue.value = e.message }
  finally { busy.value = false }
}

async function reparseRevision() {
  busy.value = true
  panelIssue.value = ''
  try {
    const result = await send('/knowledge/' + draft.value.id + '/reparse', { revision: draft.value.revision })
    await openDraft(result.id)
    await load(table.value.page)
    emit('notice', '已从原件生成待审核修订稿')
  } catch (e) { panelIssue.value = e.message }
  finally { busy.value = false }
}

async function loadVersions(page = 1) {
  busy.value = true
  panelIssue.value = ''
  try {
    versions.value = await list('/knowledge/' + draft.value.id + '/sync-versions', { page, size: 10 })
    versionDetail.value = null
  } catch (e) { panelIssue.value = e.message }
  finally { busy.value = false }
}

async function openVersion(version) {
  busy.value = true
  panelIssue.value = ''
  try {
    const detail = await api('/knowledge/' + draft.value.id + '/sync-versions/' + version.id)
    versionDetail.value = { ...detail, versionNo: version.versionNo }
  } catch (e) { panelIssue.value = e.message }
  finally { busy.value = false }
}

function snapshotText(snapshot) {
  let layout = snapshot.content
  if (typeof layout === 'string') {
    try { layout = JSON.parse(layout) } catch { /* Older records can store plain text. */ }
  }
  return JSON.stringify({ ...snapshot, content: layout }, null, 2)
}

function inputPages() {
  if (!pagesChanged.value) return undefined
  const entries=evidencePageInput.value.split(/[\s,，、]+/).filter(Boolean)
  if (entries.some(page => !/^[1-9]\d{0,4}$/.test(page)) || new Set(entries).size>20) {
    throw Error('请输入最多 20 个有效的 PDF 页码，用顿号或逗号分隔')
  }
  return [...new Set(entries.map(Number))]
}

async function extractCitation() {
  busy.value = true
  citationMessage.value = ''
  try {
    const result = await api('/knowledge/' + draft.value.id + '/citation-suggestion')
    if (!result.citation) {
      citationMessage.value = '未提取到完整题录。可对照原件补录，并继续人工审核。'
      return
    }
    const existing = (form.value.fields.laiyuan || '').trim()
    if (!existing.split(/\r?\n/).includes(result.citation)) {
      form.value.fields.laiyuan = [existing, result.citation].filter(Boolean).join('\n')
    }
    suggestedCitation.value = result
  } catch (e) { citationMessage.value = e.message + '。可对照原件继续人工审核。' }
  finally { busy.value = false }
}

async function showReviewField(field) {
  if (reading.value === 'source') {
    reading.value = 'split'
    await nextTick()
  }
  field?.focus()
}

async function suggestClassification() {
  busy.value = true
  classificationMessage.value = ''
  try {
    const result = await send('/knowledge/' + draft.value.id + '/classification-suggestion', { revision: draft.value.revision })
    if (!result?.code) {
      classificationMessage.value = '模型未找到明确的子类，请按原文选择。'
      return
    }
    if (!classOptions.value.some(option => option.code === result.code)) {
      classOptions.value = await api('/categories/' + draft.value.typeCode + '/classes')
    }
    suggestedClass.value = result
    form.value.knowledgeClass = result.code
  } catch (e) { classificationMessage.value = e.message }
  finally { busy.value = false }
}

async function saveReviewEvidence() {
  if (busy.value || !pendingReviewChanged.value) return
  busy.value = true
  panelIssue.value = ''
  const id = draft.value.id
  try {
    await send('/knowledge/' + id + '/review-evidence', {
      revision: draft.value.revision, citation: form.value.fields.laiyuan, evidencePages: inputPages(),
      knowledgeClass: classChanged.value ? form.value.knowledgeClass : undefined
    }, 'PUT')
    setDraft(await api('/knowledge/' + id), false)
    await load(table.value.page)
    emit('notice', props.session.cdssConfigured ? '已保存，稿件仍待审核。审批前请重新查重。' : '已保存，稿件仍待审核。')
  } catch (e) { panelIssue.value = e.message }
  finally { busy.value = false }
}

async function persist() {
  const payload = { ...form.value, revision:draft.value.revision, evidencePages:inputPages() }
  const data = await send('/knowledge/' + draft.value.id, payload, 'PUT')
  return data.revision
}

async function save(submit) {
  if (submit && !form.value.summary.trim()) {
    panelIssue.value = '请填写摘要后再提交审核'
    return
  }
  busy.value = true
  panelIssue.value = ''
  const id = draft.value.id
  try {
    const revision = submit && !changedFields.value ? draft.value.revision : await persist()
    if (submit) await send('/knowledge/' + id + '/submit', { revision })
    await openDraft(id)
    await load(table.value.page)
    emit('notice', submit ? '知识已提交人工审核' : '草稿已保存')
  } catch (e) {
    panelIssue.value = e.message
    // Saving the fields can succeed before submitting. Retain the current version for retry.
    try {
      const current = await api('/knowledge/' + id)
      content.value = current
    } catch { /* Keep the existing form available. */ }
  } finally { busy.value = false }
}

async function removeDraft() {
  const reason = removeReason.value.trim()
  if (!removableDraft.value || !reason) return
  if (!window.confirm('移除这条未提交草稿？原文和同一原文的其他知识稿会保留。')) return
  busy.value = true
  panelIssue.value = ''
  try {
    await send('/knowledge/' + draft.value.id, { revision: draft.value.revision, reason }, 'DELETE')
    emit('notice', '未提交草稿已移除，原件已保留')
    content.value = null
    await load(table.value.page)
    if (props.materialData) emit('close')
    else emit('navigate', 'knowledge')
  } catch (e) { panelIssue.value = e.message }
  finally { busy.value = false }
}

async function act(action, approved) {
  const needsNote = action === 'reopen' || action === 'sync-reset' || action === 'sync-decline' || (action === 'decision' && !approved)
  if (needsNote && !note.value.trim()) {
    panelIssue.value = '请填写审核意见或复核结果'
    if (reading.value === 'source') { reading.value = 'split'; await nextTick() }
    noteInput.value?.scrollIntoView({ block: 'center' })
    noteInput.value?.focus({ preventScroll: true })
    return
  }
  busy.value = true
  panelIssue.value = ''
  const id = draft.value.id
  try {
    await send('/knowledge/' + id + '/' + action, {
      revision: draft.value.revision, approved, note: note.value, reviewId: review.value?.id, acceptSimilar: acceptSimilar.value,
    })
    await openDraft(id)
    await load(table.value.page)
    const message = action === 'sync' ? '已发起同步，请查看同步记录'
      : action === 'sync-reset' ? '复核结果已登记，可重新发起同步'
      : action === 'sync-decline' ? '已记录不予同步' : approved ? '人工审核通过' : '知识已退回'
    emit('notice', message)
  } catch (e) { panelIssue.value = e.message }
  finally { busy.value = false }
}

async function applyDetail(value) {
  if (props.materialData) {
    if (value) await openDraft(value)
    return
  }
  filters.value = freshFilters()
  clearChoices()
  if (value === 'drafts') {
    filters.value.queue = 'EDIT'
  } else if (['ready','failed'].includes(value)) {
    Object.assign(filters.value, {queue:'DELIVERY', outcome:value==='ready' ? 'READY' : 'SYNC_FAILED'})
  } else if (['synced','skipped','reference'].includes(value)) {
    Object.assign(filters.value, {queue:'RECORDS', outcome:{synced:'SYNCED', skipped:'SKIPPED', reference:'REFERENCE_ONLY'}[value]})
  } else if (value?.startsWith('class:')) {
    Object.assign(filters.value, {queue:'', classificationId:value.slice(6)})
  } else if (value?.startsWith('type:')) {
    const [, typeCode, knowledgeClass = ''] = value.split(':')
    Object.assign(filters.value,{queue:'',typeCode,knowledgeClass})
  } else if (value?.startsWith('material:')) {
    Object.assign(filters.value,{queue:'',materialId:value.slice(9)})
  } else if (value && value !== 'pending') {
    await Promise.all([searchKnowledge(),openDraft(value)])
    return
  }
  await searchKnowledge()
}

onMounted(() => {
  categoryOptions().then(items=>{categories.value=Object.fromEntries(items.map(item=>[item.code,item.name]))}).catch(e=>{issue.value=e.message})
  applyDetail(props.detail)
  poll = setInterval(async () => {
    if (document.hidden || busy.value) return
    const id = draft.value?.id
    if (id && draft.value?.status === 'SYNCING') {
      try {
        const data = await api('/knowledge/' + id)
        if (draft.value?.id === id) setDraft(data, false)
        if (data.knowledge.status !== 'SYNCING') await load(table.value.page)
      } catch (e) { panelIssue.value = e.message }
    } else if (!id && !props.materialData && !loading.value && table.value.rows.some(r => r.status === 'SYNCING')) {
      await load(table.value.page)
    }
  }, 2400)
})
onUnmounted(() => { detailRequest++; clearInterval(poll); clearChoices() })
watch(() => props.subjectId, () => {
  filters.value.materialId = ''
  clearChoices()
  if (!props.materialData) searchKnowledge()
})
watch(() => props.detail, applyDetail)
</script>

<template>
  <PageHeader v-if="!materialData" title="知识审核管理" />
  <p v-if="issue" class="message error" role="alert">{{ issue }}</p>
  <button v-if="materialData && !draft && issue" class="button secondary" @click="closeDraft">返回列表</button>
  <section v-if="!materialData" class="panel list-panel">
    <div class="review-queues">
      <nav class="tab-buttons" aria-label="知识办理列表">
        <button v-for="(label,key) in workQueues" :key="key" :aria-pressed="filters.queue===key" type="button"
          @click="selectQueue(key)">{{ label }}</button>
      </nav>
      <div class="actions">
        <label v-if="filters.queue==='RECORDS'" class="check history-toggle">
          <input v-model="filters.includeHistory" type="checkbox" @change="searchKnowledge" />
          显示历史版本
        </label>
        <button class="icon-button" type="button" aria-label="刷新列表" :disabled="loading" @click="load(table.value.page)"><RefreshCw :size="15" /></button>
      </div>
    </div>
    <form class="filters review-filters" @submit.prevent="searchKnowledge">
      <label class="search"><Search :size="16" /><input v-model.trim="filters.query" maxlength="400" aria-label="搜索知识" placeholder="搜索本栏知识或来源原文" /></label>
      <select v-if="queueStates[filters.queue].length" v-model="filters.outcome" aria-label="办理状态">
        <option value="">全部办理状态</option><option v-for="state in queueStates[filters.queue]" :key="state" :value="state">{{ processLabels[state] }}</option>
      </select>
      <button class="button primary" :disabled="loading">查询</button>
      <button class="button secondary" type="button" @click="clearSearch">重置</button>
      <button v-if="scopedList" class="link" type="button" @click="filters.classificationId=''; filters.typeCode=''; filters.knowledgeClass=''; searchKnowledge()">清除筛选 · {{ scopedList }}</button>
      <details class="extra-filters"><summary>更多筛选</summary><div class="actions">
      <input v-model.trim="materialQuery" type="search" maxlength="400" aria-label="搜索原文选项" placeholder="搜索原文选项" @input="searchChoices" />
      <select v-model="filters.materialId" aria-label="来源原文" @focus="!choicesLoaded && loadChoices()"><option value="">全部来源原文</option>
        <option v-if="filters.materialId && !materialChoices.some(m => m.id === filters.materialId)" :value="filters.materialId">当前来源原文</option>
        <option v-for="m in materialChoices" :key="m.id" :value="m.id">{{ m.title }}</option></select>
      <select v-if="filters.queue===''" v-model="filters.submission" aria-label="提交状态"><option value="">全部提交状态</option>
        <option value="SUBMITTED">已提交</option><option value="UNSUBMITTED">未提交</option></select>
      <select v-if="filters.queue==='RECORDS' || filters.queue===''" v-model="filters.publication" aria-label="发布状态"><option value="">全部发布状态</option>
        <option value="PUBLISHED">已发布</option><option value="UNPUBLISHED">未发布</option><option value="UNKNOWN">待核验</option></select>
      </div></details>
    </form>
    <ListViewport v-if="table.rows.length" label="知识审核列表" :reset-key="scrollKey" :busy="loading">
      <table class="knowledge-list"><thead><tr><th>序号</th><th>知识名称</th><th>类别</th><th>来源原文</th><th>办理状态</th><th>审核信息</th><th class="actions-cell">操作</th></tr></thead>
        <tbody><tr v-for="(row,i) in table.rows" :key="row.id">
          <td>{{ (table.page-1)*table.size+i+1 }}</td><td><button class="link record-title" @click="openDraft(row.id)">{{ row.title }}</button><small v-if="row.versionNo" class="subline">V{{ row.versionNo }}</small></td>
          <td>{{ categories[row.typeCode] || row.typeCode }}</td>
          <td><button class="link record-title" @click="emit('navigate','materials',row.materialId)">{{ row.materialTitle }}</button></td>
          <td><StateBadge :state="processState(row)" :labels="processLabels" />
            <span v-if="row.aiRecommendation && row.aiReviewRevision === row.revision" class="badge ai-list-badge" :class="aiTone(row.aiRecommendation)">AI {{ aiRecommendations[row.aiRecommendation] || row.aiRecommendation }}</span>
            <small v-else-if="row.aiRecommendation && ['DRAFT','RETURNED','PENDING'].includes(row.status)" class="subline">AI 审核待更新</small></td>
          <td>{{ row.reviewer || '—' }}<small v-if="row.reviewedAt" class="subline">{{ date(row.reviewedAt,true) }}</small></td>
          <td class="actions-cell"><div class="table-actions">
            <button class="link" @click="openDraft(row.id)">{{ listActions[row.status] || '详情' }}</button>
            <button v-if="row.aiReviewedAt && ['DRAFT','RETURNED','PENDING'].includes(row.status)" class="link" @click="openDraft(row.id, null, true)">AI 建议</button>
          </div></td>
        </tr></tbody></table>
    </ListViewport>
    <EmptyState v-else :title="loading ? '正在查询知识' : filters.queue==='REVIEW' && !filters.query ? '暂无待审核知识' : '暂无匹配知识'" />
    <Pagination v-bind="table" pinned resizable :busy="loading" @change="load" @resize="resize" />
  </section>

  <Teleport v-if="draft" to="#workspace-reader">
  <Drawer :title="resultsView?'解析结果':'知识审核'" :subtitle="content.material.title" workbench :class="{'expanded-reader':expanded}"
    :embedded="!expanded && !busy && (resultsView || (!editable && !pending && !canSync && !canDecline && !canReopen))" :busy="busy || switchBusy" @close="closeDraft">
    <template #back><button class="link" :disabled="busy || switchBusy" @click="closeDraft">← {{ backLabel }}</button></template>
    <template #tools>
      <button v-if="materialData?.parseJobs?.length && resultsView" class="link" :disabled="busy || switchBusy" @click="emit('parse-history')">解析记录</button>
      <button v-if="materialData && resultsView && !archived && content.material.status==='APPROVED' && materialData.parseState!=='RUNNING'"
        class="link" :disabled="busy || switchBusy" @click="emit('reparse')">重新解析</button>
    </template>
    <ProcessingMode :model-value="flow" :stage="reading==='source'?'original':resultsView?'results':'review'" :busy="busy || switchBusy || changedFields"
      has-results :results="siblings?.total" :review-label="knowledgeStates[draft.status]" :approved="content.material.status==='APPROVED'" @update:model-value="chooseFlow" @step="step" />
    <div class="reader-bar">
      <div class="sibling-picker">
        <span>知识内容</span><button class="button secondary" :disabled="busy || switchBusy || changedFields || position<=1" @click="adjacent(-1)">上一条</button>
        <select :value="draft.id" aria-label="切换知识" :disabled="busy || switchBusy || changedFields || !siblings" @change="openDraft($event.target.value)">
          <option v-if="!siblings?.rows.some(k=>k.id===draft.id)" :value="draft.id">{{ draft.title }}</option>
          <option v-for="(k,i) in siblings?.rows" :key="k.id" :value="k.id">{{ (siblings.page-1)*siblings.size+i+1 }}. {{ k.title }} · {{ knowledgeStates[k.status] }}</option></select>
        <span v-if="position">{{ position }} / {{ siblings.total }}</span>
        <button class="button secondary" :disabled="busy || switchBusy || changedFields || !position || position>=siblings.total" @click="adjacent(1)">下一条</button>
        <small>稿件 V{{ draft.revision }}</small><small v-if="changedFields">保存修改后可切换</small>
      </div>
      <button v-if="!resultsView && (similar.length || review?.target || review?.candidates?.length || linkedRecord)"
        type="button" class="link" @click="showComparison"><Search :size="15" />
        {{ similar.length ? '查看相似业务资料（' + similar.length + '）' : '查看业务对照' }}
      </button>
      <StateBadge v-if="resultsView" :state="processState(draft)" :labels="processLabels" />
    </div>
    <div class="review-columns" :style="{'--source-share':sourceWidth+'%'}" :class="{single:reading !== 'split'}">
      <section v-show="reading !== 'knowledge'" class="source-column">
        <div class="reader-title"><h3>来源原文</h3></div>
        <p class="original-title"><OriginalLink :material="content.material" with-download /></p>
        <form class="evidence-search" @submit.prevent="locateEvidence()"><input type="search" v-model="evidenceQuery" maxlength="300" placeholder="查找原文片段" aria-label="原文片段"/>
          <button class="button secondary" :disabled="!evidenceQuery.trim()">定位原文</button></form><small role="status">{{ evidenceMessage }}</small>
        <PdfReader v-if="content.material.formatCode === 'PDF'" ref="pdfReader" :material-id="content.material.id" :title="content.material.title" />
        <p v-else-if="sourceError" class="message error">{{ sourceError }}</p><pre v-else class="original-text"><template v-if="hit">{{ sourceText.slice(0,hit.at) }}<mark ref="marked">{{ sourceText.slice(hit.at,hit.end) }}</mark>{{ sourceText.slice(hit.end) }}</template><template v-else>{{ sourceText || '正在读取原文…' }}</template></pre>
      </section>
      <div v-if="reading==='split'" class="reading-divider" role="separator" tabindex="0" aria-label="调整原文与知识宽度" aria-orientation="vertical"
        :aria-valuenow="sourceWidth" aria-valuemin="30" aria-valuemax="70" @pointerdown.prevent="resizePanes" @pointermove="resizePanes"
        @keydown.left.prevent="setWidth(sourceWidth-2)" @keydown.right.prevent="setWidth(sourceWidth+2)"
        @keydown.home.prevent="setWidth(30)" @keydown.end.prevent="setWidth(70)"></div>
      <section v-show="reading !== 'source'" ref="bodyPane" class="knowledge-column">
    <template v-if="resultsView">
      <div class="toolbar"><h3>{{ draft.schema.category.name }}</h3><div class="actions">
        <select aria-label="内容目录" value="" @change="scrollSection"><option value="" disabled>内容目录</option>
          <option value="summary">摘要</option><option v-for="f in otherFields.filter(f=>draft.fields[f.id])" :value="f.id" :key="f.id">{{ f.label }}</option>
          <option v-if="content.modelExcerpts?.length" value="model-evidence">模型原始摘录</option>
          <option v-if="isPdf" value="revision-evidence">修订稿依据</option>
          <option value="info">资料信息</option></select><button class="link" @click="metadata.open=true;metadata.scrollIntoView({block:'nearest'})">资料信息</button></div></div>
      <AiReviewPanel v-if="canAiReview || aiReview || latestAdvice" compact :review="aiReview" :legacy-note="latestAdvice?.note"
        :current-revision="draft.revision" :can-run="canAiReview" :disabled="busy || changedFields"
        :disabled-hint="changedFields ? '请先保存修改后再发起 AI 审核' : ''" :busy="adviceBusy" :error="adviceIssue"
        @run="preReview" @locate="locateEvidence" />
      <article data-chapter="summary" class="form-section"><h3>{{ draft.title }}</h3><h4>摘要</h4><p class="reading-text">{{ draft.summary || '待补充摘要' }}</p></article>
      <section v-for="f in otherFields.filter(f=>draft.fields[f.id])" :data-chapter="f.id" :key="f.id" class="form-section">
        <h4>{{ f.label }}</h4><p class="reading-text">{{ draft.fields[f.id] }}</p></section>
      <DraftEvidence :excerpts="content.modelExcerpts" :revised="content.revisionEvidence" :pdf="isPdf"
        @page="showOriginalPage" @find="locateEvidence" />
      <details ref="metadata" data-chapter="info" class="review-metadata"><summary>资料信息</summary>
        <dl class="metadata"><div><dt>来源原文</dt><dd><OriginalLink :material="content.material"/></dd></div>
          <div><dt>知识类别</dt><dd>{{ draft.schema.category.name }} · {{ classLabel || draft.knowledgeClass || '子类待确认' }}</dd></div>
          <div><dt>知识出处</dt><dd>{{ form.fields.laiyuan || content.material.citation || '待核实' }}</dd></div>
          <div><dt>生成方式</dt><dd>{{ draft.modelName || '手工建稿' }}</dd></div>
          <div v-if="draft.parseLanguage"><dt>生成语言</dt><dd>{{ parseLanguages[draft.parseLanguage] }}</dd></div></dl></details>
      <details v-if="Object.values(draft.relations).some(v=>v.length)" :key="draft.id" class="review-metadata" @toggle="showResultRelations=$event.target.open">
        <summary>关联业务字典</summary><div v-if="showResultRelations" class="form-grid">
          <BusinessRelation v-for="key in Object.keys(draft.relations).filter(k=>draft.relations[k].length)" :key="key" :type="draft.typeCode"
            :relation="key" :label="relations[key] || key" :model-value="draft.relations[key]" /></div></details>
    </template>
    <template v-else>
    <div class="toolbar">
      <StateBadge v-if="archived" state="ARCHIVED" :labels="{ARCHIVED:'原文已移除'}" />
      <span v-else-if="draft.syncPhase === 'SKIPPED'" class="message success">内容一致，已跳过</span>
      <StateBadge v-else :state="draft.status" :labels="knowledgeStates" />
      <strong>{{ draft.schema.category.name }}<span v-if="draft.knowledgeClass"> › {{ classLabel || draft.knowledgeClass }}</span></strong>
    </div>
    <p v-if="archived" class="message">移除时间 {{ date(content.material.archivedAt,true) }} · {{ content.material.archivedBy }}<br>{{ content.material.archiveReason }}</p>
    <p v-if="content.libraryMaterialId && content.libraryMaterialId !== content.material.id" class="message">
      来源已合并，当前稿件保留原有出处。<button type="button" class="link" :disabled="busy || changedFields"
        @click="emit('navigate','materials',content.libraryMaterialId)">查看合并后的原文</button>
    </p>
    <div v-if="!archived && duplicateDraft" class="message" role="status">
      同一原文已有内容和字典关联一致的稿件，状态为「{{ knowledgeStates[duplicateDraft.status] }}」。
      <button type="button" class="link" :disabled="busy || switchBusy" @click="openDraft(duplicateDraft.id)">打开已有稿件</button>
    </div>
    <p v-if="declined" class="message"><strong>已决定不予同步</strong> · {{ declined.actor }} · {{ date(declined.occurredAt,true) }}<br>{{ declined.note }}</p>
    <BusinessSyncReceipt v-if="draft.remoteUrl && draft.status === 'SYNCED'" :key="draft.id" :draft="draft"
      :can-repair-original="session.admin && session.cdssSync && businessOriginal"
      @changed="openDraft(draft.id); emit('changed')" />
    <details class="review-metadata"><summary>资料信息</summary>
    <dl class="metadata">
      <div><dt>知识目标</dt><dd>{{ draft.schema.category.name }}<span v-if="draft.knowledgeClass"> · {{ classLabel ? classLabel + '（' + draft.knowledgeClass + '）' : draft.knowledgeClass }}</span></dd></div>
      <div><dt>模板</dt><dd>{{ draft.schema.origin }} · 规则版本 {{ draft.schema.profileRevision || 0 }}</dd></div>
      <div><dt>来源原文</dt><dd>{{ content.material.title }}</dd></div>
      <div v-if="draft.modelName"><dt>解析模型</dt><dd><Sparkles :size="14" /> {{ draft.modelName }}</dd></div>
      <div v-if="draft.parseLanguage"><dt>生成语言</dt><dd>{{ parseLanguages[draft.parseLanguage] }}</dd></div>
      <div v-if="draft.remoteId"><dt>业务主键</dt><dd class="hash">{{ draft.remoteId }}</dd></div>
      <div v-else-if="draft.updateTargetId"><dt>版本更新目标</dt><dd class="hash">{{ draft.updateTargetId }}</dd></div>
      <div v-if="draft.remoteUrl"><dt>业务预览</dt><dd><a :href="draft.remoteUrl" target="_blank" rel="noopener noreferrer">打开业务知识 <ExternalLink :size="14" /></a></dd></div>
    </dl>
    <button class="link" @click="emit('navigate','materials',content.material.id)"><FileText :size="16" /> 查看原文详情</button></details>
    <p v-if="draft.syncError" class="message error" role="alert">{{ businessText(draft.syncError) }}</p>
    <p v-if="businessTransferError && draft.status !== 'SYNCED'" class="message">{{ businessTransferError }}</p>
    <p v-else-if="businessOriginal && ['PENDING','APPROVED','SYNC_FAILED'].includes(draft.status)" class="muted">
      业务附件单份上限 {{ size(session.businessOriginalBytes) }}
    </p>
    <p v-if="!businessOriginal && draft.status !== 'SYNCED' && ['PENDING','APPROVED','SYNC_FAILED'].includes(draft.status)" class="message">
      同步时写入审核后的知识内容。此格式的原件保留在采集系统，可在原文详情中下载。
    </p>
    <p v-if="canSync && !session.cdssSync" class="message">服务端尚未启用业务同步。</p>
    <form id="knowledge-form" class="form-section form-grid" @submit.prevent="pending ? saveReviewEvidence() : editable && save(false)">
      <h3>采集来源</h3>
      <dl class="metadata provenance-block">
        <div><dt>来源站点</dt><dd>{{ businessText(content.material.sourceName) || '未登记' }}</dd></div>
        <div><dt>采集原件</dt><dd><OriginalLink :material="content.material" /></dd></div>
        <div v-if="content.material.sourceUrl"><dt>原始来源</dt><dd><a :href="content.material.sourceUrl" :title="content.material.sourceUrl" target="_blank" rel="noopener noreferrer">查看原发布页</a></dd></div>
        <div v-if="content.material.fetchedUrl && content.material.fetchedUrl!==content.material.sourceUrl"><dt>获取来源</dt><dd><a :href="content.material.fetchedUrl" :title="content.material.fetchedUrl" target="_blank" rel="noopener noreferrer">查看实际获取页面</a></dd></div>
        <div v-if="content.material.citation"><dt>原件题录</dt><dd>{{ content.material.citation }}</dd></div>
      </dl>
      <RelatedOriginals :rows="content.relatedOriginals" :disabled="busy || changedFields" @open="emit('navigate','materials',$event)" />
      <div class="toolbar">
        <h3>知识出处</h3>
        <button v-if="canEditEvidence && (!content.deliverySource || !form.fields.laiyuan)" type="button" class="button secondary"
          :disabled="busy" @click="extractCitation">从原文提取出处</button>
      </div>
      <p v-if="content.deliveryCitation" class="reading-text">{{ content.deliveryCitation }}</p>
      <p v-else class="muted">暂无已核验出处</p>
      <label v-if="canEditEvidence || form.fields.laiyuan">出处补充<textarea ref="citationInput" v-model="form.fields.laiyuan" rows="2" maxlength="12000"
        :readonly="!canEditEvidence || busy"></textarea>
        <small v-if="canEditEvidence" class="muted">可补录已核验的发布机构《题名》及 DOI 或原文网址。原文网址保留在采集系统。</small>
      </label>
      <div v-if="parsedCitation" class="toolbar">
        <small class="muted">{{ suggestedCitation ? '已提取题录，请核对后保存。' : '解析已带入题录，请与原件核对。' }}</small>
        <button v-if="parsedCitation.pdfPage" type="button" class="link" @click="showOriginalPage(parsedCitation.pdfPage)">查看题录所在的 PDF 第 {{ parsedCitation.pdfPage }} 页</button>
      </div>
      <p v-if="citationMessage" class="message" role="status">{{ citationMessage }}</p>
      <label v-if="isPdf && canEditEvidence">原件依据页码<input v-model.trim="evidencePageInput" placeholder="如 7、8、9" maxlength="120"
        :readonly="busy" aria-label="原件依据页码" />
        <small class="muted">{{ suggestedPages.length ? '已带入解析定位页，可按原件修正。' : '可填写 PDF 阅读器页码。留空也可继续审核。' }}</small>
      </label>
      <ul v-if="citationLinks.length" class="simple-list" aria-label="待核对的出处原文">
        <li v-for="link in citationLinks" :key="link.href"><a :href="link.href" :title="link.href" target="_blank"
          rel="noopener noreferrer">{{ link.label }} <ExternalLink :size="14" /></a></li>
      </ul>
      <label v-if="content.material.formatCode!=='PDF' && (editable || form.fields.references)">参考文献<textarea v-model="form.fields.references" rows="2" maxlength="12000" :readonly="!editable"></textarea></label>
      <h3>知识正文</h3>
      <div v-if="canEditClass && classOptions.length" class="form-grid">
        <label>目标知识子类<select ref="classificationInput" v-model="form.knowledgeClass" :disabled="busy">
          <option value="" disabled>请选择业务知识子类</option><option v-for="c in classOptions" :key="c.code" :value="c.code">{{ c.name }} · {{ c.code }}</option>
        </select></label>
        <div class="toolbar">
          <button v-if="classOptions.length>1" type="button" class="button secondary" :disabled="busy" @click="suggestClassification"><Sparkles :size="16" /> 模型匹配子类</button>
          <small v-if="selectedClassification" class="muted">模型建议 {{ selectedClassification.path }}<template v-if="selectedClassification.reason"> · {{ selectedClassification.reason }}</template></small>
          <small v-else-if="!form.knowledgeClass && draft.schema.category.classRequired" class="muted">请核对并选择子类后提交审核。</small>
        </div>
        <p v-if="classificationMessage" class="message" role="status">{{ classificationMessage }}</p>
      </div>
      <label>标题<input v-model="form.title" required maxlength="100" :readonly="!editable" /></label>
      <label>摘要<textarea v-model="form.summary" rows="7" maxlength="12000" :readonly="!editable"></textarea></label>
      <p v-if="!archived && content.material.formatCode === 'PDF'" class="muted">同步时保留摘要，并绑定 PDF 原件。</p>
      <details v-else-if="otherFields.some(field => editable || draft.fields[field.id])"
        :key="draft.id + '-fields'" :open="editable || otherFields.some(field => Boolean(draft.fields[field.id]))" class="raw-text">
        <summary>模板字段</summary>
        <div class="form-grid inset">
          <label v-for="field in otherFields.filter(field => editable || draft.fields[field.id])" :key="field.id">
            {{ field.label }}{{ draft.schema.rules?.[field.id]?.required ? '（必填）' : '' }}
            <BusinessProperty v-if="field.dictionary" :dictionary="field.dictName || draft.schema.layout.properties.find(p=>p.id===field.id)?.dictName" :label="field.label" v-model="form.fields[field.id]" :editable="editable" />
            <input v-else-if="field.property" v-model="form.fields[field.id]" maxlength="12000" :readonly="!editable" />
            <textarea v-else v-model="form.fields[field.id]" rows="3" maxlength="12000" :readonly="!editable"></textarea>
          </label>
        </div>
      </details>
      <details v-if="draft.schema.category.relations.length"
        :key="draft.id + '-relations'" :open="editable || draft.schema.category.relations.some(k => (draft.relations[k] || []).length > 0)" class="raw-text">
        <summary>关联业务字典</summary>
        <div class="form-grid inset">
          <BusinessRelation v-for="key in draft.schema.category.relations" :key="draft.id+'/'+key" :type="draft.typeCode" :relation="key"
            :label="relations[key] || key" v-model="form.relations[key]" :editable="editable" />
        </div>
      </details>
    </form>
    <DraftEvidence :excerpts="content.modelExcerpts" :revised="content.revisionEvidence" :pdf="isPdf"
      @page="showOriginalPage" @find="locateEvidence" />
    <section v-if="canCompare || review || linkedRecord" class="form-section form-grid" aria-label="同步前查重与差异">
      <div class="toolbar">
        <h3 ref="comparisonHeading" tabindex="-1">同步前查重与差异</h3>
        <button v-if="canCompare" class="button secondary" :disabled="busy || pendingReviewChanged" @click="compare()">
          <Search :size="16" /> {{ review ? '重新查重' : '核对重复与相似资料' }}
        </button>
      </div>
      <p v-if="canCompare && !review" class="muted">审核前核对业务系统现有知识。</p>
      <div v-if="comparisonIssue" class="message error" role="alert">
        <p>{{ comparisonIssue }}</p>
        <button v-if="canEditClass && classOptions.length && /候选范围过大|类别字典/.test(comparisonIssue)" type="button" class="link"
          @click="showReviewField(classificationInput)">核对目标知识子类</button>
      </div>
      <BusinessTargetPicker v-if="canCompare && !draft.updateTargetId && draft.knowledgeClass" :key="draft.id" :draft-id="draft.id" :busy="busy || pendingReviewChanged" @select="id => compare(id,true)" />
      <BusinessReference v-if="linkedRecord" :key="draft.id + '/' + linkedRecord.id" :draft-id="draft.id" :candidate="linkedRecord" />
      <p v-if="pending && !content.deliverySource" class="message" role="status">
        尚未登记已核验的出处，可以继续人工审核。
        <button v-if="canEditEvidence" type="button" class="link" @click="showReviewField(citationInput)">补录知识出处</button>
      </p>
      <template v-if="review">
        <p v-if="pending && review.operation === 'CREATE' && !review.similarityChecked" class="message">这份稿件已有查重记录，请重新查重以补查相似资料。</p>
        <p v-else-if="!archived && !declined && draft.syncPhase !== 'SKIPPED' && draft.status !== 'SYNCED' && !similar.length">{{ review.operation==='REFERENCE_ONLY' && !review.target?.knowledgeClass ? '业务记录缺少有效类别，已归入只读对照。' : reviewMessages[review.operation] }}</p>
        <p v-if="review.mayResetBusinessReview && draft.status !== 'SYNCED'" class="message">
          业务系统可能按权限重置原记录的审核或发布状态，并停用该知识。
        </p>
        <p v-if="review.doi" class="muted">DOI {{ review.doi }}</p>
        <div v-if="pending && review.qualityIssues?.length" class="message error" role="alert">
          <strong>审批前需补正</strong>
          <ul><li v-for="problem in review.qualityIssues" :key="problem">{{ problem }}</li></ul>
        </div>
        <ul v-if="review.operation === 'CHOOSE'" class="business-references">
          <li v-for="candidate in review.candidates" :key="review.id + '/' + candidate.id">
            <BusinessReference :draft-id="draft.id" :candidate="candidate" />
            <button v-if="canCompare && !declined" class="button secondary" :disabled="busy || pendingReviewChanged" @click="compare(candidate.id)">选择并对比</button>
          </li>
        </ul>
        <BusinessReference v-if="review.target" :key="review.id + '/' + review.target.id" :draft-id="draft.id" :candidate="review.target" />
        <section v-if="similar.length" class="form-grid" aria-label="相似业务资料">
          <p class="message"><strong>发现 {{ similar.length }} 条相似业务资料</strong><br>核对业务资料后选择是否按新知识同步。</p>
          <ul class="business-references"><li v-for="candidate in similar" :key="review.id + '/' + candidate.id"><BusinessReference :draft-id="draft.id" :candidate="candidate" /></li></ul>
          <label v-if="pending" class="check"><input v-model="acceptSimilar" type="checkbox" :disabled="busy" /> 已核对相似资料，同意将本稿作为新知识同步</label>
        </section>
        <KnowledgeDifferences :differences="review.differences" />
      </template>
    </section>
    <section v-if="hasVersionTarget" class="form-section form-grid">
      <div class="toolbar">
        <h3>版本记录</h3>
        <div class="actions">
          <button class="button secondary" :disabled="busy" @click="loadVersions()">查看版本记录</button>
          <button v-if="content.canRevise" class="button secondary" :disabled="busy" @click="revise">发起新版本</button>
          <button v-if="content.canRevise" class="button secondary" :disabled="busy" @click="reparseRevision"><Sparkles :size="16" />AI 重新解析</button>
        </div>
      </div>
      <template v-if="versions">
        <ul v-if="versions.rows.length" class="simple-list">
          <li v-for="version in versions.rows" :key="version.id">
            <button class="link" :disabled="busy" @click="openVersion(version)">版本 {{ version.versionNo }}</button>
            <span>{{ version.operation === 'CREATE' ? '新增' : '更新' }} · 审核人 {{ version.reviewer }} · {{ date(version.syncedAt, true) }}</span>
          </li>
        </ul>
        <p v-else class="muted">暂无采集系统记录的版本。</p>
        <Pagination v-bind="versions" @change="loadVersions" />
      </template>
      <section v-if="versionDetail" class="form-grid inset">
        <h4>版本 {{ versionDetail.versionNo }}</h4>
        <KnowledgeDifferences :differences="versionDetail.differences" />
        <details v-if="versionDetail.before" class="raw-text"><summary>更新前快照</summary><pre>{{ snapshotText(versionDetail.before) }}</pre></details>
        <details v-if="versionDetail.after" class="raw-text"><summary>同步后快照</summary><pre>{{ snapshotText(versionDetail.after) }}</pre></details>
      </section>
    </section>
    <div v-if="canAiReview || aiReview || latestAdvice" ref="aiReviewSection" class="form-section">
      <AiReviewPanel :review="aiReview" :legacy-note="latestAdvice?.note"
        :current-revision="draft.revision" :can-run="canAiReview" :disabled="busy || changedFields"
        :disabled-hint="changedFields ? '请先保存当前修改后再发起 AI 知识审核' : ''" :busy="adviceBusy" :error="adviceIssue"
        :can-adopt="pending || canDecline || canReopen"
        @run="preReview" @locate="locateEvidence" @adopt="adoptAiReview" />
    </div>
    <div v-if="pending || canDecline || canReopen || (canSync && draft.syncPhase === 'POSTING')" class="form-section form-grid">
      <h3>{{ draft.syncPhase === 'POSTING' ? '业务记录复核' : '人工审核' }}</h3>
      <label>意见<textarea ref="noteInput" v-model.trim="note" rows="3" maxlength="1000" placeholder="填写审核意见、退回原因或复核结果"></textarea></label>
      <p v-if="draft.syncPhase === 'POSTING'" class="muted">{{ unconfirmedCreate
        ? '请按标题及 DOI 核对业务系统的保存日志。确认无记录后登记复核结果。'
        : '若确认业务系统未生成记录，可登记复核结果后重新发起。' }}</p>
    </div>
    <details v-if="removableDraft" class="raw-text"><summary>移除未提交草稿</summary>
      <label>移除原因<textarea v-model.trim="removeReason" rows="2" maxlength="400" /></label>
      <button class="button secondary" :disabled="busy || !removeReason.trim()" @click="removeDraft"><Trash2 :size="16" /> 移除未提交草稿</button></details>
    <details class="raw-text"><summary>操作记录</summary><Events :events="content.events" /></details>
    </template>
    <p v-if="panelIssue" class="message error" role="alert">{{ panelIssue }}</p>
      </section>
    </div>
    <template #footer>
      <div class="reader-controls"><div class="tab-buttons" aria-label="阅读方式">
        <button v-for="(label,key) in {split:'对照查看',knowledge:'只看知识',source:'只看原文'}" :key="key" :aria-pressed="reading===key" @click="reading=key">{{ label }}</button></div>
        <button class="link" :aria-pressed="expanded" @click="expanded=!expanded">{{ expanded?'还原':'展开' }}</button></div>
      <span v-if="!resultsView && changedFields" class="badge amber">有未保存修改</span>
      <button v-if="resultsView" class="button primary" @click="step('review')">{{ ['DRAFT','PENDING','RETURNED'].includes(draft.status)?'继续审核':draft.status==='SYNCED'?'查看同步结果':'查看审核详情' }}</button>
      <template v-else-if="editable">
        <button class="button secondary" form="knowledge-form" :disabled="busy">保存草稿</button>
        <button class="button primary" :disabled="busy || duplicateDraft || !form.title.trim() || !form.summary.trim() || (draft.schema.category.classRequired && !form.knowledgeClass)" @click="save(true)"><Send :size="16" /> 保存并提交审核</button>
      </template>
      <template v-else-if="pending || canDecline">
        <button v-if="pending" class="button secondary" :disabled="busy || pendingReviewChanged" @click="act('decision', false)">退回修改</button>
        <button v-else-if="canReopen" class="button secondary" :disabled="busy" @click="act('reopen')">退回修改</button>
        <button v-if="pending && pendingReviewChanged" class="button primary" :disabled="busy" @click="saveReviewEvidence">
          {{ classChanged ? (citationChanged || pagesChanged ? '保存审核资料' : '保存知识子类') : isPdf ? '保存出处与页码' : '保存出处' }}
        </button>
        <button v-if="canDecline" class="button secondary" :disabled="busy || pendingReviewChanged" @click="act('sync-decline')">不予同步</button>
        <button v-if="pending && !approveReady && !pendingReviewChanged && canCompare" class="button primary" :disabled="busy"
          @click="review?.operation === 'CHOOSE' ? showComparison() : compare()">
          <Search :size="16" /> {{ review?.operation === 'CHOOSE' ? '选择匹配记录' : review ? '重新查重' : '核对重复与相似资料' }}
        </button>
        <button v-if="pending && approveReady && !pendingReviewChanged" class="button primary" :disabled="busy || (similar.length > 0 && !acceptSimilar)" @click="act('decision', true)">{{ similar.length ? '审核通过并同意同步' : '人工审核通过' }}</button>
      </template>
      <template v-else-if="canSync || canReopen">
        <button v-if="canReopen" class="button secondary" :disabled="busy" @click="act('reopen')">退回修改</button>
        <button v-if="canSync && draft.status === 'SYNC_FAILED' && draft.syncPhase === 'POSTING'" class="button secondary" :disabled="busy" @click="act('sync-reset')">登记复核结果</button>
        <button v-if="canSync && session.cdssSync && !needsReview && !unconfirmedCreate" class="button primary"
          :title="businessTransferError || undefined" :disabled="busy || !!businessTransferError" @click="act('sync')">
          {{ draft.syncPhase === 'POSTING' ? '核实新增回执' : draft.status !== 'APPROVED' ? '重试同步' : review?.operation === 'SKIP' ? '登记跳过' : '同步至业务系统' }}
        </button>
      </template>
    </template>
  </Drawer>
  </Teleport>
</template>
