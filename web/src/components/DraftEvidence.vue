<script setup>
defineProps({ excerpts:Array, revised:Object, pdf:Boolean })
const emit = defineEmits(['page','find'])
</script>

<template>
  <section v-if="excerpts?.length" class="form-section" data-chapter="model-evidence" aria-label="模型原始摘录">
    <h4>模型原始摘录</h4>
    <ul class="simple-list evidence-excerpts">
      <li v-for="excerpt in excerpts" :key="excerpt.page+'/'+excerpt.text">
        <div class="evidence-head">
          <span v-if="excerpt.section">{{ excerpt.section }}</span>
          <span v-if="excerpt.ocr" class="muted">OCR 识别</span>
          <button v-if="excerpt.page" type="button" class="link" @click="emit('page',excerpt.page)">跳到 PDF 第 {{ excerpt.page }} 页</button>
          <button v-else type="button" class="link" @click="emit('find',excerpt.text)">在原文中查找摘录</button>
        </div>
        <p class="reading-text">{{ excerpt.text }}</p>
      </li>
    </ul>
  </section>
  <section v-if="pdf" class="form-section" data-chapter="revision-evidence" aria-label="修订稿依据">
    <h4>修订稿依据</h4>
    <p v-if="revised?.citation" class="reading-text">{{ revised.citation }}</p>
    <div v-if="revised?.pages?.length" class="evidence-head">
      <button v-for="page in revised.pages" :key="page" type="button" class="link" @click="emit('page',page)">跳到 PDF 第 {{ page }} 页</button>
    </div>
    <span v-if="!revised?.citation && !revised?.pages?.length" class="muted">暂无修订稿依据</span>
  </section>
</template>
