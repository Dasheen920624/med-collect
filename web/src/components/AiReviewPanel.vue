<script setup>
import { computed } from 'vue'
import { Sparkles } from '@lucide/vue'
import { aiRecommendations, aiSeverities, date } from '../labels'

const props = defineProps({
  review: Object,
  legacyNote: String,
  currentRevision: Number,
  canRun: Boolean,
  disabled: Boolean,
  disabledHint: String,
  busy: Boolean,
  error: String,
  canAdopt: Boolean,
  compact: Boolean,
})
const emit = defineEmits(['run', 'locate', 'adopt'])

const stale = computed(() => Boolean(props.review && props.currentRevision && props.review.draftRevision !== props.currentRevision))
const items = computed(() => {
  if (!props.review) return []
  if (props.review.items?.length) return props.review.items
  return (props.review.findings || []).map((note, index) => ({
    field: '整体',
    severity: 'MEDIUM',
    note,
    quote: props.review.quotes?.[index] || '',
  }))
})

const recommendationTone = code => code === 'PASS' ? 'green' : code === 'REJECT' ? 'red' : 'amber'
const severityTone = level => level === 'HIGH' ? 'red' : level === 'LOW' ? 'gray' : 'amber'

function adoptReview() {
  if (!props.review) return
  const label = aiRecommendations[props.review.recommendation] || props.review.recommendation
  const details = items.value.map(item => `（${item.field}）${item.note}`).join('；')
  const text = `【AI 审核建议：${label}】${props.review.conclusion}${details ? ' 主要核对项：' + details : ''}`
  emit('adopt', text.slice(0, 950))
}
</script>

<template>
  <section class="ai-review-card" :class="{ compact }" aria-label="AI 知识审核">
    <div class="toolbar">
      <div class="ai-review-heading">
        <h3>AI 知识审核</h3>
        <span v-if="review?.recommendation" class="badge" :class="recommendationTone(review.recommendation)">
          {{ aiRecommendations[review.recommendation] || review.recommendation }}
        </span>
        <span v-if="stale" class="badge gray">基于 V{{ review.draftRevision }}</span>
      </div>
      <div class="actions">
        <button v-if="canAdopt && review && !compact" type="button" class="link" :disabled="busy" @click="adoptReview">填入人工审核意见</button>
        <button v-if="canRun" type="button" class="button secondary" :disabled="busy || disabled" :title="disabledHint || undefined" @click="emit('run')">
          <Sparkles :size="15" />
          {{ busy ? '正在对照原文档审核…' : (review || legacyNote) ? '重新 AI 审核' : '发起 AI 审核' }}
        </button>
      </div>
    </div>

    <p v-if="canRun && disabledHint" class="muted">{{ disabledHint }}</p>
    <p v-if="stale" class="message" role="status">
      当前 AI 建议基于稿件 V{{ review.draftRevision }}，稿件已更新至 V{{ currentRevision }}，建议重新发起 AI 审核。
    </p>
    <p v-if="error" class="message error" role="status">{{ error }}。可对照原文档继续人工审核。</p>

    <template v-if="review">
      <div class="ai-review-summary" :class="recommendationTone(review.recommendation)">
        <strong>结果建议：</strong>
        <span>{{ review.conclusion }}</span>
      </div>
      <ul v-if="items.length" class="simple-list ai-review-items">
        <li v-for="(item, index) in items" :key="index" class="ai-review-item">
          <div class="ai-item-head">
            <span class="ai-item-field">{{ item.field || '整体' }}</span>
            <span class="badge" :class="severityTone(item.severity)">{{ aiSeverities[item.severity] || '需核对' }}</span>
          </div>
          <p class="reading-text">{{ item.note }}</p>
          <div v-if="item.quote" class="ai-item-quote">
            <span>原文依据：「{{ item.quote }}」</span>
            <button type="button" class="link" @click="emit('locate', item.quote)">定位原文</button>
          </div>
        </li>
      </ul>
      <p v-else class="muted">对照原文档未发现明显差异或风险项。</p>
      <small class="muted ai-review-meta">
        基于稿件 V{{ review.draftRevision }} · 模型 {{ review.model }}
        <template v-if="review.actor"> · {{ review.actor }}</template>
        <template v-if="review.reviewedAt"> · {{ date(review.reviewedAt, true) }}</template>
      </small>
    </template>
    <p v-else-if="legacyNote" class="reading-text">{{ legacyNote }}</p>
    <p v-else-if="canRun && !busy" class="muted">点击「发起 AI 审核」，由 AI 对照原文档核验标题、摘要和模板字段，并提出结果建议。</p>
  </section>
</template>
