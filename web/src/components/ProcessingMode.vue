<script setup>
defineProps({ modelValue: String, stage: String, busy: Boolean, hasResults: Boolean, approved: Boolean, results:Number, reviewLabel:String })
const emit = defineEmits(['update:modelValue','step'])
const stages = [['original','原文资料'],['results','静态知识解析'],['review','知识审核与同步']]
</script>
<template>
  <div class="processing-mode">
    <div class="tab-buttons" role="group" aria-label="办理模式">
      <button v-for="[value,label] in [['guided','引导办理'],['single','单步处理']]" :key="value"
        :disabled="busy" :aria-pressed="modelValue===value" @click="emit('update:modelValue',value)">{{ label }}</button>
    </div>
    <nav v-if="modelValue==='guided'" class="process-steps" aria-label="办理步骤">
      <button v-for="([key,label],i) in stages" :key="key" :aria-current="stage===key?'step':undefined"
        :disabled="busy || (key==='review' && !hasResults) || (key==='results' && !approved)" @click="emit('step',key)">{{ i+1 }}. {{ label }}
        <small>{{ key==='original' ? (approved?'已核验':'待核验') : key==='results' ? (hasResults ? (results?'已生成 '+results+' 条':'已生成') : '待解析') : reviewLabel || (hasResults?'查看审核':'待解析') }}</small></button>
    </nav>
  </div>
</template>
