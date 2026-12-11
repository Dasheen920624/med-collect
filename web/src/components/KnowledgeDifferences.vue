<script setup>
defineProps({
  differences: { type: Array, required: true },
  expectedLabel: { type: String, default: '采集稿内容' }
})
</script>

<template>
  <div v-if="differences.length" class="table-wrap">
    <table class="difference-table">
      <thead><tr><th scope="col">字段</th><th scope="col">业务当前内容</th><th scope="col">{{ expectedLabel }}</th></tr></thead>
      <tbody>
        <tr v-for="(item, index) in differences" :key="index">
          <th scope="row">{{ item.field }}</th><td>{{ item.before==='4.23 未分类' ? '业务记录未分类' : item.before || '—' }}</td><td>{{ item.after || '—' }}</td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style scoped>
.difference-table { table-layout: fixed; min-width: 560px; }
.difference-table th:first-child { width: 22%; }
.difference-table td { white-space: pre-wrap; overflow-wrap: anywhere; vertical-align: top; }
.difference-table th[scope='row'] { white-space: normal; vertical-align: top; }
</style>
