<script setup>
import { computed, onMounted, ref } from 'vue'
import { Cable, Database, Languages, Sparkles } from '@lucide/vue'
import { api, send } from '../api'
import { businessText } from '../labels'
import PageHeader from '../components/PageHeader.vue'

const emit = defineEmits(['notice'])
const form = ref(null)
const saved = ref(null)
const collection = ref(null)
const issue = ref('')
const busy = ref('')
const modelResult = ref('')
const targetResult = ref('')

const dirty = computed(() => {
  if (!form.value || !saved.value) return false
  return form.value.baseUrl !== saved.value.baseUrl
    || form.value.model !== saved.value.model
    || Number(form.value.temperature) !== Number(saved.value.temperature)
    || Number(form.value.timeoutSeconds) !== Number(saved.value.timeoutSeconds)
    || Boolean(form.value.apiKey)
    || Boolean(form.value.clearKey)
})

function apply(settings) {
  saved.value = settings
  form.value = { ...settings, apiKey: '', clearKey: false }
}

async function load() {
  const [settings, options] = await Promise.all([api('/settings'), api('/settings/collection')])
  apply(settings)
  collection.value = options
}

async function save() {
  busy.value = 'save'
  issue.value = ''
  try {
    const { baseUrl, model, temperature, timeoutSeconds, apiKey, clearKey } = form.value
    const next = await send('/settings', { baseUrl, model, temperature, timeoutSeconds, apiKey, clearKey }, 'PUT')
    apply(next)
    modelResult.value = ''
    emit('notice', '模型配置已保存')
  } catch (e) { issue.value = e.message }
  finally { busy.value = '' }
}

async function saveCollection() {
  busy.value = 'collection'
  issue.value = ''
  try {
    collection.value = await send('/settings/collection', { translateToChinese: collection.value.translateToChinese }, 'PUT')
    emit('notice', '采集配置已保存')
  } catch (e) { issue.value = e.message }
  finally { busy.value = '' }
}

async function test(target) {
  busy.value = target
  issue.value = ''
  if (target === 'model') modelResult.value = ''
  else targetResult.value = ''
  try {
    const result = await send('/settings/' + target + '-test')
    if (target === 'model') modelResult.value = result.message + ' · ' + result.model
    else targetResult.value = businessText(result.message) + ' · ' + result.categories.length + ' 个业务类别入口'
  } catch (e) { issue.value = e.message }
  finally { busy.value = '' }
}

onMounted(async () => {
  try { await load() } catch (e) { issue.value = e.message }
})
</script>

<template>
  <PageHeader title="系统设置">
    <template #description><p>设置知识生成语言、解析模型和业务连接。</p></template>
  </PageHeader>
  <p v-if="issue" class="message error" role="alert">{{ issue }}</p>
  <div v-if="form" class="settings-grid">
    <section class="panel collection-settings">
      <div class="panel-head"><h2><Languages :size="20" /> 采集配置</h2></div>
      <form class="form-grid panel-body" @submit.prevent="saveCollection">
        <label class="check"><input v-model="collection.translateToChinese" type="checkbox" role="switch"
          aria-describedby="knowledge-language-help" :disabled="Boolean(busy)" /> 多语言知识翻译成中文</label>
        <small id="knowledge-language-help" class="muted">开启后，英文 PDF 等资料的知识题名、摘要和正文以简体中文生成。关闭后，按原文语言生成。保存后对新提交的模型解析生效。</small>
        <button class="button primary fit" :disabled="Boolean(busy)">{{ busy === 'collection' ? '正在保存…' : '保存采集配置' }}</button>
      </form>
    </section>
    <section class="panel">
      <div class="panel-head"><h2><Sparkles :size="20" /> 大模型配置</h2><span class="badge blue">OpenAI 兼容</span></div>
      <form id="settings-form" class="form-grid panel-body" @submit.prevent="save">
        <label>API 地址<input v-model.trim="form.baseUrl" type="url" required maxlength="1000" placeholder="http://服务地址/v1" /></label>
        <label>模型名称<input v-model.trim="form.model" required maxlength="160" /></label>
        <label>API 密钥<input v-model="form.apiKey" type="password" autocomplete="new-password" maxlength="2000"
          :disabled="!form.keyEditable" :placeholder="form.keyConfigured ? '已配置，留空保留' : '输入网关的 API 密钥'" />
          <small v-if="!form.keyEditable">服务端当前通过环境变量管理密钥。</small></label>
        <label v-if="form.savedKey" class="check"><input v-model="form.clearKey" type="checkbox" /> 清除已保存的密钥，使用环境密钥</label>
        <div class="two-fields">
          <label>温度<input v-model.number="form.temperature" type="number" min="0" max="2" step=".1" required /></label>
          <label>超时（秒）<input v-model.number="form.timeoutSeconds" type="number" min="10" max="180" required /></label>
        </div>
        <p v-if="modelResult" class="message success" role="status">{{ modelResult }}</p>
        <div class="actions">
          <button class="button primary" :disabled="Boolean(busy) || !dirty">保存模型配置</button>
          <button type="button" class="button secondary" :disabled="Boolean(busy) || dirty" @click="test('model')"><Cable :size="17" />
            {{ busy === 'model' ? '正在测试…' : '测试已保存配置' }}</button>
          <small v-if="dirty" class="muted">有未保存修改，保存后可测试</small>
        </div>
      </form>
    </section>
    <section class="panel settings-connection">
      <div class="panel-head"><h2><Database :size="20" /> 知识管理连接</h2></div>
      <div class="panel-body form-grid">
        <dl class="metadata">
          <div><dt>业务账户</dt><dd>{{ form.cdssConfigured ? '已配置' : '待配置' }}</dd></div>
          <div><dt>同步开关</dt><dd>{{ form.cdssSyncEnabled ? '已启用' : '未启用' }}</dd></div>
          <div><dt>全网搜索</dt><dd>{{ form.webSearchEnabled ? 'SearXNG 已配置' : 'SearXNG 待配置' }}</dd></div>
        </dl>
        <button class="button secondary fit" :disabled="!form.cdssConfigured || Boolean(busy)" @click="test('cdss')">
          <Cable :size="17" /> {{ busy === 'cdss' ? '正在验证…' : '测试连接并刷新模板' }}
        </button>
        <p v-if="targetResult" class="message success" role="status">{{ targetResult }}</p>
      </div>
    </section>
  </div>
</template>
