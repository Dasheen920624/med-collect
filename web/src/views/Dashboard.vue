<script setup>
import { ref, watch } from 'vue'
import { ArrowRight } from '@lucide/vue'
import { list } from '../api'
import { modes, runStates, scheduleText } from '../labels'
import PageHeader from '../components/PageHeader.vue'
import StateBadge from '../components/StateBadge.vue'

const props = defineProps({ subjectId: String })
const emit = defineEmits(['navigate'])
const stats = ref({}), recent = ref([]), error = ref(''), loading = ref(false)
const steps = [
  ['知识采集管理','取得文件和网页正文','tasks','个任务','tasks',''],
  ['文献原文管理','查看原文、分类和来源','materials','份原文','materials','originals'],
  ['静态知识解析','按知识模板整理内容','unparsed','份未解析','production','unparsed'],
  ['知识审核管理','审核生成内容并同步至业务系统','pendingKnowledge','条待审核','knowledge','pending'],
]
const configuration = [
  ['知识来源配置','维护采集网址、授权和启用状态','sources'],
  ['知识分类配置','维护学科病种和资料分类','classifications'],
  ['知识生成模板','维护知识属性和内容结构','templates'],
]
watch(() => props.subjectId, async (subjectId, _, cleanup) => {
  let active = true
  cleanup(() => { active = false })
  loading.value = true; error.value = ''; stats.value = {}; recent.value = []
  try {
    const [summary, tasks] = await Promise.all([list('/dashboard',{subjectId}),list('/tasks',{subjectId,size:4})])
    if (active) { stats.value = summary; recent.value = tasks.rows }
  } catch (e) { if (active) error.value = e.message }
  finally { if (active) loading.value = false }
}, {immediate:true})
</script>
<template>
  <PageHeader title="知识采集概览" />
  <p v-if="error" class="message error" role="alert">{{ error }}</p>
  <section class="desk-panel flow-panel">
    <header><h2>知识采集与处理</h2></header>
    <div class="flow-steps">
      <button v-for="([name,description,key,unit,view,detail],index) in steps" :key="view" @click="emit('navigate',view,detail)">
        <span class="flow-number" aria-hidden="true">{{ String(index + 1).padStart(2,'0') }}</span><strong>{{ name }}</strong><small>{{ description }}</small>
        <span class="flow-count"><b>{{ stats[key] ?? '—' }}</b> {{ unit }}
          <em v-if="key === 'materials' && stats.pendingMaterials > 0" class="flow-subcount">其中待审 {{ stats.pendingMaterials }} 份</em>
        </span><span class="flow-enter">进入 <ArrowRight :size="15"/></span>
      </button>
    </div>
  </section>
  <div class="desk-columns">
    <section class="desk-panel recent-work"><header><h2>最近采集任务</h2><button class="link" @click="emit('navigate','tasks')">全部任务 <ArrowRight :size="15"/></button></header>
      <div class="recent-label"><span>任务标题 / 采集方式</span><span>任务状态</span></div>
      <button v-for="task in recent" :key="task.id" class="recent-task" @click="emit('navigate','tasks',task.id)">
        <span><strong>{{ task.name }}</strong><small>{{ modes[task.mode] }} · {{ scheduleText(task) }}<template v-if="!task.enabled"> · 计划已暂停</template></small></span>
        <StateBadge :state="task.latestRun?.status || 'WAITING'" :labels="{ ...runStates, WAITING: '待执行' }" />
      </button>
      <p v-if="!recent.length" class="desk-empty">{{ loading ? '正在读取任务…' : '当前范围暂无采集任务' }}</p>
    </section>
    <section class="desk-panel config-shortcuts"><header><h2>配置入口</h2></header>
      <button v-for="[name,desc,view] in configuration" :key="view" @click="emit('navigate',view)">
        <span><strong>{{ name }}</strong><small>{{ desc }}</small></span><ArrowRight :size="15"/>
      </button>
    </section>
  </div>
</template>
