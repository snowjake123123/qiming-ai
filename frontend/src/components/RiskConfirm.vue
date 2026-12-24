<template>
  <Drawer :open="open" :title="title" width="520px" @close="onClose">
    <div class="stack">
      <div v-if="description || impact.length" class="info-line warn-box">
        <b v-if="description">{{ description }}</b>
        <ul v-if="impact.length" class="impact-list">
          <li v-for="(line, idx) in impact" :key="idx">{{ line }}</li>
        </ul>
      </div>
      <div class="field">
        <label>操作事由（必填，不少于 5 个字）</label>
        <textarea ref="inputRef" v-model="reason" class="textarea" rows="3"
                  :placeholder="placeholder" :aria-required="true"></textarea>
        <div class="small muted" style="margin-top: 4px">
          已填写 {{ reason.trim().length }} 字{{ reason.trim().length < 5 ? '，至少 5 个字' : '' }}
        </div>
      </div>
      <div class="row">
        <button type="button" class="btn" :disabled="busy" @click="onClose">取消</button>
        <span class="spacer"></span>
        <button type="button" class="btn confirm-btn" :class="danger ? 'danger' : 'btn-primary'"
                :disabled="reason.trim().length < 5 || busy" @click="submit">
          {{ busy ? '处理中…' : confirmLabel }}
        </button>
      </div>
    </div>
  </Drawer>
</template>

<script setup>
import { nextTick, ref, watch } from 'vue'
import Drawer from './Drawer.vue'

const props = defineProps({
  open: { type: Boolean, default: false },
  title: { type: String, default: '确认操作' },
  description: { type: String, default: '' },
  impact: { type: Array, default: () => [] },
  confirmLabel: { type: String, default: '确认执行' },
  placeholder: { type: String, default: '请填写本次操作的原因，便于后续审计追溯' },
  busy: { type: Boolean, default: false },
  danger: { type: Boolean, default: true }
})
const emit = defineEmits(['close', 'confirm'])

const reason = ref('')
const inputRef = ref(null)

watch(() => props.open, (open) => {
  if (!open) return
  reason.value = ''
  nextTick(() => inputRef.value?.focus())
})

const onClose = () => {
  if (props.busy) return
  emit('close')
}

const submit = () => {
  const text = reason.value.trim()
  if (text.length < 5 || props.busy) return
  emit('confirm', text)
}
</script>

<style scoped>
.warn-box { border-color: #f5d79b; background: #fffaf0; color: var(--ink-2); line-height: 1.65; }
.impact-list { margin: 6px 0 0 18px; padding: 0; display: flex; flex-direction: column; gap: 3px; font-size: 12.5px; }
.confirm-btn.danger { background: var(--cinnabar); border-color: var(--cinnabar); color: #fff; }
.confirm-btn.danger:hover:not(:disabled) { filter: brightness(0.95); }
</style>
