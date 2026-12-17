<script setup>
import { computed, ref } from 'vue'
import { ExternalLink } from '@lucide/vue'
import { api, send } from '../api'
import KnowledgeDifferences from './KnowledgeDifferences.vue'

const props = defineProps({ draft: Object, canRepairOriginal: Boolean })
const emit = defineEmits(['changed'])
const result = ref(null)
const busy = ref(false)
const error = ref('')
const baseline = computed(() => {
  if (result.value?.baseline === 'VERSION') return '同步第 ' + result.value.versionNo + ' 版'
  if (result.value?.baseline === 'REVIEW') return '已审核的查重记录'
  return '已审核的采集稿'
})
const checks = computed(() => {
  if (!result.value) return []
  const r = result.value
  return [
    ['业务类别 ' + [r.type, r.childType, r.knowledgeClass].filter(Boolean).join(' / '), r.categoryMatches],
    ['标题', r.titleMatches],
    ['已审摘要', r.summaryMatches],
    ['业务来源机构', r.sourceMatches],
    ['业务正文栏目', r.fieldsMatch],
    ['业务字典关联', r.relationsMatch],
    ['采集端原件 SHA-256', r.originalMatches],
    ['业务端原件 SHA-256', r.attachmentMatches ?? r.pdfMatches],
    ['业务知识页原件链接', r.attachmentLinkMatches]
  ].filter(([, matches]) => typeof matches === 'boolean')
})
const enabled = computed(() => ({ '1': '启用', '0': '停用' })[result.value?.enabled] || '未返回')
const publication = computed(() => ({ '1': '已发布', '0': '未发布', '2': '已撤回' })[result.value?.publication] || '未返回')

async function verify() {
  busy.value = true; error.value = ''; result.value = null
  try { result.value = await api('/knowledge/' + props.draft.id + '/sync-receipt') }
  catch (e) { error.value = e.message }
  finally { busy.value = false }
}

async function repairOriginal() {
  busy.value = true
  error.value = ''
  try {
    await send('/knowledge/' + props.draft.id + '/original-attachment', { revision: props.draft.revision })
    emit('changed')
    await verify()
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}
</script>
<template>
  <section class="form-section form-grid">
    <div class="toolbar"><h3>业务同步回执</h3>
      <a class="link" :href="draft.remoteUrl" target="_blank" rel="noopener noreferrer">打开业务知识 <ExternalLink :size="14"/></a></div>
    <p class="hash">业务 ID {{ draft.remoteId }}</p>
    <button class="button secondary" :disabled="busy" @click="verify">{{ busy ? '正在回读业务记录…' : '核验业务当前内容' }}</button>
    <p v-if="error" class="message error" role="alert">{{ error }}</p>
    <template v-if="result">
      <dl class="metadata">
        <div><dt>核验依据</dt><dd>{{ baseline }}</dd></div>
        <div><dt>业务来源</dt><dd>{{ result.source || '未填写' }}</dd></div>
        <div><dt>业务状态</dt><dd>{{ enabled }} · {{ publication }}<span v-if="result.validFlag === '9'"> · 已作废</span></dd></div>
        <div v-for="[label, matches] in checks" :key="label">
          <dt>{{ label }}</dt><dd>{{ matches ? '一致' : '有差异或缺失' }}</dd>
        </div>
      </dl>
      <a v-if="result.attachmentUrl" class="link" :href="result.attachmentUrl" target="_blank" rel="noopener noreferrer">
        {{ result.attachmentName }} <ExternalLink :size="14" />
      </a>
      <KnowledgeDifferences :differences="result.differences ?? []" :expected-label="baseline" />
      <button v-if="canRepairOriginal && result.collectorCreated && (result.attachmentMatches === false || result.attachmentLinkMatches === false)
                     && result.enabled === '0' && result.publication === '0'"
        type="button" class="button secondary" :disabled="busy" @click="repairOriginal">修复业务原件链接</button>
      <div v-if="result.qualityIssues?.length" class="message">
        <strong>待复核事项</strong>
        <ul><li v-for="issue in result.qualityIssues" :key="issue">{{ issue }}</li></ul>
      </div>
    </template>
  </section>
</template>
