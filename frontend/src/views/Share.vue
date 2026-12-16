<template>
  <div class="share">
    <div v-if="loading" class="share-card"><div class="empty">正在打开…</div></div>
    <div v-else-if="error" class="share-card">
      <div class="empty"><b>链接已失效</b>{{ error }}</div>
    </div>
    <div v-else-if="data" class="share-card">
      <div class="share-head">
        <div class="seal">启明</div>
        <div>
          <b>{{ data.orgName }}</b>
          <span>{{ data.type === 'CHECKIN' ? '打卡点评' : '课后反馈' }}</span>
        </div>
      </div>

      <div class="share-student">
        <div class="avatar" :style="{ background: 'var(--pine)' }">{{ (data.studentName || '学').slice(0, 1) }}</div>
        <div>
          <b>{{ data.studentName }}</b>
          <div class="small muted">{{ data.date }}</div>
        </div>
        <span class="spacer"></span>
        <div v-if="data.type === 'CHECKIN'" class="score" :class="scoreTone">
          {{ data.score == null ? '--' : data.score }}<small>分</small>
        </div>
      </div>

      <div v-if="data.type === 'CHECKIN'" class="row small muted" style="margin-top: 8px">
        <span>开口 {{ data.speakCount }} 次</span>
        <span>·</span>
        <span>{{ durationText(data.durationSec) }}</span>
      </div>

      <audio v-if="data.hasAudio" :src="audioUrl" controls style="width: 100%; margin-top: 14px"></audio>

      <div class="share-body">
        <div class="share-label">老师点评</div>
        <p class="share-text">{{ data.comment || '老师还没有填写点评' }}</p>
        <p v-if="data.type === 'FEEDBACK' && data.detail && data.detail !== data.comment" class="share-text sub">{{ data.detail }}</p>
      </div>

      <div class="share-foot">本页面由启明AI 生成，仅用于家长查看本次{{ data.type === 'CHECKIN' ? '打卡点评' : '课后反馈' }}</div>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'

const route = useRoute()
const loading = ref(true)
const error = ref('')
const data = ref(null)

const audioUrl = computed(() => api.publicAudioUrl(route.params.token))
const scoreTone = computed(() => {
  const score = data.value?.score
  if (score == null) return 'none'
  return score >= 85 ? 'good' : score >= 70 ? 'mid' : 'low'
})

const durationText = (sec) => {
  const total = Number(sec || 0)
  if (total < 60) return total + ' 秒'
  return Math.floor(total / 60) + ' 分 ' + (total % 60) + ' 秒'
}

onMounted(async () => {
  try {
    const type = route.params.type
    data.value = type === 'feedback'
      ? await api.publicFeedback(route.params.token)
      : await api.publicCheckin(route.params.token)
  } catch (e) {
    error.value = e.message
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.share { min-height: 100vh; background: var(--paper); padding: 24px 14px 40px; display: flex; justify-content: center; }
.share-card { width: 100%; max-width: 520px; background: var(--card); border: 1px solid var(--line); border-radius: 16px; padding: 20px; height: fit-content; }
.share-head { display: flex; align-items: center; gap: 10px; padding-bottom: 14px; border-bottom: 1px dashed var(--line-2); }
.share-head .seal { width: 36px; height: 36px; border: 1.4px solid var(--seal-border); color: var(--cinnabar); border-radius: var(--r-sm); display: grid; place-items: center; font-family: var(--kai); font-size: 14px; transform: rotate(-4deg); }
.share-head b { display: block; font-size: 15px; color: var(--pine-deep); }
.share-head span { font-size: 11px; color: var(--ink-3); }
.share-student { display: flex; align-items: center; gap: 10px; margin-top: 16px; }
.share-student b { font-size: 15px; }
.share-student .score { font-family: var(--num); font-size: 30px; line-height: 1; }
.share-student .score small { font-size: 12px; margin-left: 2px; }
.score.good { color: var(--jade); }
.score.mid { color: var(--amber); }
.score.low { color: var(--cinnabar); }
.score.none { color: var(--ink-3); }
.share-body { margin-top: 16px; background: #FBF8EF; border-radius: 12px; padding: 14px; }
.share-label { font-size: 11.5px; color: var(--ink-3); margin-bottom: 6px; }
.share-text { font-size: 14px; line-height: 1.8; color: var(--ink); white-space: pre-wrap; }
.share-text.sub { margin-top: 10px; font-size: 13px; color: var(--ink-2); }
.share-foot { margin-top: 16px; font-size: 10.5px; color: var(--ink-3); text-align: center; }
</style>
