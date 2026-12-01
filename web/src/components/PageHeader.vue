<script setup>
defineProps({ title: { type: String, required: true } })
</script>

<template>
  <Teleport defer to="#workspace-page-header">
    <div class="page-head">
      <div>
        <slot name="context" />
        <h1 id="workspace-page-title">{{ title }}</h1>
        <slot name="description" />
      </div>
      <slot />
    </div>
  </Teleport>
</template>
