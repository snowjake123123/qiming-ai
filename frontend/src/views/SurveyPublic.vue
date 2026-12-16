<template>
  <div class="survey">
    <div v-if="loading" class="survey-card"><div class="empty">正在打开问卷…</div></div>
    <div v-else-if="error" class="survey-card">
      <div class="empty"><b>链接已失效</b>{{ error }}</div>
    </div>
    <div v-else-if="info" class="survey-card">
      <div class="survey-head">
        <div class="seal">启明</div>
        <div>
          <b>{{ info.orgName }}</b>
          <span>课程满意度调查</span>
        </div>
      </div>

      <div class="survey-title">{{ info.title }}</div>
      <div class="small muted" style="margin-top: 4px">
        学员 {{ info.studentName }}<template v-if="info.teacherName"> · 任课老师 {{ info.teacherName }}</template>
      </div>

      <template v-if="submitted">
        <div class="done-box">
          <div class="done-stars">{{ '★'.repeat(info.score || 0) }}</div>
          <b>感谢你的反馈</b>
          <div class="small muted">{{ info.comment || '这份问卷已经提交过了' }}</div>
        </div>
      </template>

      <template v-else>
        <div class="survey-body">
          <div class="survey-label">请给本次课程打分</div>
          <div class="star-picker">
            <button v-for="star in 5" :key="star" class="star-btn" :class="{ on: star <= score }"
                    type="button" @click="score = star">★</button>
          </div>
          <div class="small muted score-hint">{{ scoreText }}</div>

          <div class="survey-label" style="margin-top: 16px">想对老师说点什么（选填）</div>
          <textarea v-model="comment" class="survey-input" rows="4"
                    placeholder="孩子这段时间的进步、喜欢的环节，或者希望老师改进的地方"></textarea>
        </div>

        <button class="btn btn-primary btn-block" :disabled="submitting || !score" @click="submit">
          {{ submitting ? '提交中…' : '提交反馈' }}
        </button>
      </template>

      <div class="survey-foot">本问卷由启明AI 生成，仅用于课程满意度回访</div>
    </div>
    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'
import Toast from '../components/Toast.vue'

const route = useRoute()
const loading = ref(true)
const error = ref('')
const info = ref(null)
const score = ref(0)
const comment = ref('')
const submitting = ref(false)
const submitted = ref(false)
const toast = ref('')

const scoreText = computed(() => {
  if (!score.value) return '点星星选分数'
  return ['', '很不满意', '不太满意', '一般', '满意', '非常满意'][score.value]
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const submit = async () => {
  if (!score.value) {
    notify('请先选择满意度')
    return
  }
  submitting.value = true
  try {
    await api.submitSurvey(route.params.token, { score: score.value, comment: comment.value })
    info.value = { ...info.value, score: score.value, comment: comment.value }
    submitted.value = true
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  try {
    info.value = await api.publicSurvey(route.params.token)
    submitted.value = !!info.value.submitted
    score.value = info.value.score || 0
  } catch (e) {
    error.value = e.message
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.survey { min-height: 100vh; background: var(--paper); padding: 24px 14px 40px; display: flex; justify-content: center; }
.survey-card { width: 100%; max-width: 520px; background: var(--card); border: 1px solid var(--line); border-radius: 16px; padding: 20px; height: fit-content; }
.survey-head { display: flex; align-items: center; gap: 10px; padding-bottom: 14px; border-bottom: 1px dashed var(--line-2); }
.survey-head .seal { width: 36px; height: 36px; border: 1.4px solid var(--seal-border); color: var(--cinnabar); border-radius: var(--r-sm); display: grid; place-items: center; font-family: var(--kai); font-size: 14px; transform: rotate(-4deg); }
.survey-head b { display: block; font-size: 15px; color: var(--pine-deep); }
.survey-head span { font-size: 11px; color: var(--ink-3); }
.survey-title { margin-top: 16px; font-size: 17px; font-weight: 600; color: var(--pine-deep); }
.survey-body { margin-top: 16px; background: #FBF8EF; border-radius: 12px; padding: 14px; }
.survey-label { font-size: 12px; color: var(--ink-3); }
.star-picker { display: flex; gap: 6px; margin-top: 8px; }
.star-btn { background: none; border: none; cursor: pointer; font-size: 34px; line-height: 1; color: #E3DCC8; padding: 0; transition: transform .12s ease, color .12s ease; }
.star-btn.on { color: #E0A400; }
.star-btn:active { transform: scale(1.12); }
.score-hint { margin-top: 4px; }
.survey-input { width: 100%; margin-top: 8px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; font-size: 14px; line-height: 1.7; resize: vertical; background: #fff; color: var(--ink); }
.survey-input:focus { outline: none; border-color: var(--jade); }
.survey-card .btn-block { margin-top: 16px; width: 100%; }
.done-box { margin-top: 20px; background: var(--jade-soft); border-radius: var(--r-lg); padding: 22px 16px; text-align: center; display: flex; flex-direction: column; gap: 6px; }
.done-stars { font-size: 30px; color: #E0A400; letter-spacing: 4px; }
.survey-foot { margin-top: 16px; font-size: 10.5px; color: var(--ink-3); text-align: center; }
</style>
