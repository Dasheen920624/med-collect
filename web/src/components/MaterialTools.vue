<script setup>
import { reactive, ref } from 'vue'
import { send } from '../api'
import { businessText, date, knowledgeStates, materialStates } from '../labels'
import Drawer from './Drawer.vue'
import OriginalLink from './OriginalLink.vue'
import StateBadge from './StateBadge.vue'

const props = defineProps({ record: Object, mode: String, directory: Array })
const emit = defineEmits(['close', 'saved', 'navigate'])
const material = props.record.material
const groups = { MATERIAL: '资料类型', SUBJECT: '学科与疾病', DOMAIN: '知识类别' }
const title = { info: '资料信息', edit: '编辑资料', usage: '使用记录' }[props.mode]
const nodes = new Map(props.directory.map(node => [node.id,node]))
const enabled = node => node.enabled && (!node.parentId || nodes.get(node.parentId)?.enabled)
const optionGroups = Object.fromEntries(Object.keys(groups).map(group =>
  [group, props.directory.filter(node => node.groupCode===group && enabled(node))]))
const classPath = node => [nodes.get(node.parentId)?.name,node.name].filter(Boolean).join(' / ')
const assigned = group => props.record.classificationIds.map(id => nodes.get(id)).filter(node => node?.groupCode===group)
const shownClasses = group => assigned(group).map(classPath).join('、')
  || (group==='MATERIAL' ? '其他资料' : group==='DOMAIN' ? '其他类别' : '未关联学科')
const initial = Object.fromEntries(Object.keys(groups).map(group =>
  [group, assigned(group).filter(enabled).map(node => node.id).sort()]))
const choices = reactive(Object.fromEntries(Object.entries(initial).map(([key, values]) => [key,[...values]])))
const materialType = ref(choices.MATERIAL[0] || '')
const form = reactive({ title:material.title, authors:material.authors || '', publisher:material.publisher || '', published:material.published || '' })
const queries = reactive({ SUBJECT:'', DOMAIN:'' })
const error = ref(''), busy = ref(false)
function options(group) {
  const query = queries[group].trim().toLowerCase()
  return optionGroups[group].filter(node => !query || (classPath(node)+' '+(node.businessCode || '')).toLowerCase().includes(query))
}

async function save() {
  if (busy.value) return
  choices.MATERIAL = materialType.value ? [materialType.value] : []
  const classifications = Object.fromEntries(Object.entries(choices).filter(([key, values]) =>
    [...values].sort().join(',') !== initial[key].join(',')))
  busy.value = true
  error.value = ''
  try {
    await send('/materials/'+material.id+'/metadata',{ ...form, classifications, revision:material.revision },'PUT')
    emit('saved',material.id)
  } catch (e) { error.value = e.message }
  finally { busy.value = false }
}
</script>

<template>
  <Drawer :title="title" :subtitle="material.title" wide :busy="busy" @close="emit('close')">
    <form v-if="mode==='edit'" id="material-edit-form" class="form-grid" @submit.prevent="save">
      <label>资料名称<input v-model.trim="form.title" required maxlength="400" :disabled="busy" /></label>
      <div class="two-fields">
        <label>作者<input v-model.trim="form.authors" maxlength="600" :disabled="busy" /></label>
        <label>发布机构<input v-model.trim="form.publisher" maxlength="320" :disabled="busy" /></label>
        <label>发表日期<input v-model.trim="form.published" maxlength="50" :disabled="busy" /></label>
        <label>资料类型<select v-model="materialType" :disabled="busy">
          <option value="">按其他资料归类</option>
          <option v-for="node in optionGroups.MATERIAL" :key="node.id" :value="node.id">{{ node.name }}</option>
        </select></label>
      </div>
      <details v-for="group in ['SUBJECT','DOMAIN']" :key="group" class="material-class-picker">
        <summary>{{ groups[group] }} · 已选 {{ choices[group].length }} 项</summary>
        <input v-model="queries[group]" type="search" :aria-label="'搜索'+groups[group]" placeholder="搜索名称或编码" />
        <div class="material-class-options">
          <label v-for="node in options(group)" :key="node.id" class="check">
            <input v-model="choices[group]" type="checkbox" :value="node.id" :disabled="busy" />{{ classPath(node) }}
          </label>
          <p v-if="!options(group).length" class="muted">没有匹配分类</p>
        </div>
      </details>
      <p v-if="error" class="message error" role="alert">{{ error }}</p>
    </form>
    <template v-else-if="mode==='info'">
      <div class="original-file-line"><OriginalLink :material="material" />
        <StateBadge :state="material.status" :labels="materialStates" /></div>
      <dl class="metadata">
        <div><dt>来源</dt><dd>{{ businessText(material.sourceName) || '—' }} <a v-if="material.sourceUrl" :href="material.sourceUrl" target="_blank" rel="noopener noreferrer">查看原始来源</a></dd></div>
        <div><dt>作者</dt><dd>{{ material.authors || '—' }}</dd></div>
        <div><dt>发布机构</dt><dd>{{ material.publisher || '—' }}</dd></div>
        <div><dt>发表日期</dt><dd>{{ material.published || '—' }}</dd></div>
        <div><dt>采集时间</dt><dd>{{ date(material.capturedAt,true) }}</dd></div>
        <div v-for="(label,group) in groups" :key="group"><dt>{{ label }}</dt><dd>{{ shownClasses(group) }}</dd></div>
        <div><dt>SHA-256</dt><dd class="hash">{{ material.sha256 }}</dd></div>
      </dl>
    </template>
    <template v-else>
      <section class="form-section">
        <h3>采集记录</h3>
        <ul v-if="record.runs.length" class="simple-list"><li v-for="run in record.runs" :key="run.id">
          <button class="link" @click="emit('navigate','tasks','run:'+run.id)">{{ date(run.startedAt,true) }}</button><span>{{ run.actor }}</span>
        </li></ul>
        <p v-else class="muted">暂无采集记录</p>
      </section>
      <section class="form-section">
        <h3>关联知识 · {{ record.knowledge.total }} 条</h3>
        <ul v-if="record.knowledge.rows.length" class="simple-list"><li v-for="entry in record.knowledge.rows" :key="entry.id">
          <button class="link" @click="emit('navigate','knowledge',entry.id)">{{ entry.title }}</button>
          <StateBadge :state="entry.status" :labels="knowledgeStates" /><span>{{ date(entry.updatedAt,true) }}</span>
        </li></ul>
        <p v-else class="muted">暂无关联知识</p>
        <button v-if="record.knowledge.total>record.knowledge.rows.length" class="link"
          @click="emit('navigate','knowledge','material:'+material.id)">查看全部关联知识</button>
      </section>
    </template>
    <template #footer>
      <button class="button secondary" :disabled="busy" @click="emit('close')">{{ mode==='edit' ? '取消' : '关闭' }}</button>
      <button v-if="mode==='edit'" class="button primary" form="material-edit-form" :disabled="busy">保存资料</button>
    </template>
  </Drawer>
</template>
