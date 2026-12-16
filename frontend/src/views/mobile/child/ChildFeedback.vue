<template>
  <div class="m-page">
    <div class="m-card" style="margin-top: 4px">
      <b style="font-size: 15px">{{ child?.name || '孩子' }} 的课后反馈</b>
      <div class="small muted">老师确认后可见，只读</div>
    </div>

    <div class="m-list" style="margin-top: 12px">
      <div v-for="f in items" :key="f.id" class="feedback-card">
        <div class="row">
          <span class="tag tag-jade">{{ f.feedbackDate }}</span>
          <span class="spacer"></span>
          <span class="small muted">已发送</span>
        </div>
        <p class="feedback-text">{{ f.draftLong || f.draftShort }}</p>
      </div>
      <div v-if="!items.length" class="empty">老师还没有发送课后反馈</div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { api } from '../../../api'
import Toast from '../../../components/Toast.vue'

const child = ref(null)
const items = ref([])
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

onMounted(async () => {
  try {
    const [info, list] = await Promise.all([api.parentChild(), api.parentFeedbacks()])
    child.value = info
    items.value = list
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
.feedback-card { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 13px 14px; }
.feedback-text { margin-top: 8px; font-size: 13px; line-height: 1.85; white-space: pre-wrap; color: var(--ink-2); }
</style>
