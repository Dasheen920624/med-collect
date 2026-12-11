<script setup>
import { Clock3 } from '@lucide/vue'
import { actions, businessText, date } from '../labels'
defineProps({ events: Array })
function note(event) {
  if (event.action==='MODEL_PDF_EXCERPT') {
    const entry=JSON.parse(event.note)
    return entry.page ? ['PDF 第 '+entry.page+' 页',entry.section].filter(Boolean).join(' · ') : '模型未提供定位页'
  }
  if (event.action==='PARSED_CITATION') {
    return JSON.parse(event.note).citation
  }
  if (event.action==='AUTO_CLASSIFIED') {
    const entry=JSON.parse(event.note)
    return [entry.path,entry.code,entry.reason].filter(Boolean).join(' · ')
  }
  if (event.action==='REVISION_PDF_PAGES') {
    const pages=JSON.parse(event.note).pages
    return pages.length ? 'PDF 第 '+pages.join('、')+' 页' : ''
  }
  return event.action.startsWith('SYNC') || event.entityType==='RUN' ? businessText(event.note) : event.note
}
</script>

<template>
  <section class="form-section">
    <h3><Clock3 :size="17" /> 操作记录</h3>
    <p v-if="!events?.length" class="muted">暂无记录</p>
    <ol v-else class="events">
      <li v-for="event in events" :key="event.id">
        <div><strong>{{ actions[event.action] || event.action }}</strong><span>{{ event.actor }} · {{ date(event.occurredAt, true) }}</span></div>
        <p v-if="event.note">{{ note(event) }}</p>
      </li>
    </ol>
  </section>
</template>
