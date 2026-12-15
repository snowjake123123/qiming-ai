<template>
  <Teleport to="body">
    <div v-if="text" class="toast" role="status" aria-live="polite">{{ text }}</div>
  </Teleport>
</template>

<script setup>
import { watch } from 'vue'

const props = defineProps({ text: { type: String, default: '' } })

// 文案变为非空时派发全局播报事件，由布局层的 aria-live 区域朗读；
// 可见 toast 仍由本组件负责，二者互不重复。
watch(() => props.text, (text) => {
  const value = String(text || '').trim()
  if (!value) return
  window.dispatchEvent(new CustomEvent('qm-announce', { detail: value }))
})
</script>
