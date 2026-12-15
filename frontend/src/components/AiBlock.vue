<template>
  <div v-if="loading" class="loading-inline"><span class="dot-pulse"></span>AI 正在生成，通常需要 3-10 秒</div>
  <div v-else-if="text" class="ai-block">
    <div class="ai-head">
      <span class="ai-label">AI 草稿</span>
      <span class="tag tag-amber" v-if="source === 'TEMPLATE'">基础文案</span>
      <span class="tag tag-jade" v-else-if="source === 'MODEL'">模型生成</span>
      <span class="spacer"></span>
      <span class="small muted">需老师确认后发送</span>
    </div>
    <p class="ai-text">{{ text }}</p>
    <div class="evidence" v-if="evidences?.length">
      <span v-for="item in evidences" :key="item">{{ item }}</span>
    </div>
  </div>
</template>

<script setup>
defineProps({
  text: { type: String, default: '' },
  evidences: { type: Array, default: () => [] },
  source: { type: String, default: '' },
  loading: { type: Boolean, default: false }
})
</script>
