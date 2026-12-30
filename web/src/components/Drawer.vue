<script setup>
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { X } from '@lucide/vue'

const props = defineProps({ title: String, subtitle: String, wide: Boolean, workbench: Boolean, busy: Boolean, embedded:Boolean })
const emit = defineEmits(['close'])
const dialog = ref()
let opener
function present() {
  const element=dialog.value
  const focus=element.contains(document.activeElement) ? document.activeElement : null
  if (element.open) element.close()
  if (props.embedded) element.show()
  else {
    element.showModal()
    window.dispatchEvent(new Event('medcollect:modal-opened'))
  }
  focus?.focus({preventScroll:true})
}
onMounted(()=>{ opener=document.activeElement; present() })
watch(()=>props.embedded,present,{flush:'post'})
onBeforeUnmount(()=>{
  if (!dialog.value?.open) return
  const restore=dialog.value.contains(document.activeElement)
  dialog.value.close()
  if (restore) nextTick(()=>{ if (opener?.isConnected && document.activeElement===document.body) opener.focus({preventScroll:true}) })
})
function close() {
  if (!props.busy) emit('close')
}
</script>

<template>
  <dialog ref="dialog" class="drawer" :class="{ wide, 'review-workbench': workbench, 'embedded-reader':embedded }" :aria-label="title"
    @cancel.prevent="close" @keydown.esc="embedded && !$event.defaultPrevented && ($event.preventDefault(),close())">
    <header class="drawer-head">
      <slot name="back" />
      <div class="drawer-heading"><h2>{{ title }}</h2><p v-if="subtitle">{{ subtitle }}</p></div>
      <slot name="tools" />
      <button class="icon-button" type="button" aria-label="关闭" :disabled="busy" @click="close"><X :size="21" /></button>
    </header>
    <div class="drawer-scroll"><slot /></div>
    <footer v-if="$slots.footer" class="drawer-foot"><slot name="footer" /></footer>
  </dialog>
</template>
