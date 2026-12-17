<template>
  <div class="m-page">
    <div class="row" style="margin-bottom: 12px">
      <div class="chip-tabs" style="flex: 1; overflow-x: auto">
        <button v-for="t in tabs" :key="t.value" :class="{ on: status === t.value }" @click="status = t.value">
          {{ t.label }}
        </button>
      </div>
      <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
    </div>

    <div class="m-list">
      <button v-for="item in items" :key="item.id" class="m-row homework" @click="openDetail(item)">
        <div class="avatar" :style="{ background: item.avatarColor || 'var(--pine)' }">{{ item.studentName.slice(0, 1) }}</div>
        <div class="meta">
          <b>{{ item.studentName }} · {{ item.title }}</b>
          <span>{{ item.className || '未分班' }} · {{ formatTime(item.createdAt) }} · {{ item.images?.length || 0 }} 张</span>
          <span class="small muted">{{ item.aiComment || '等待 AI 批改' }}</span>
        </div>
        <div class="right">
          <b class="mono">{{ scoreText(item) }}</b>
          <span class="tag" :class="statusTone(item.status)">{{ statusLabel(item.status) }}</span>
        </div>
      </button>
      <div v-if="!items.length" class="empty">
        <b>{{ loading ? '正在加载作业…' : '没有作业' }}</b>
        {{ loading ? '请稍候' : '家长提交作业后会出现在这里' }}
      </div>
    </div>

    <Teleport to="body">
      <div v-if="detail" class="sheet-mask" @click.self="detail = null">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <div>
              <b style="font-size: 16px">{{ detail.studentName }} · {{ detail.title }}</b>
              <div class="small muted">{{ detail.className || '未分班' }} · {{ formatTime(detail.createdAt) }}</div>
            </div>
            <span class="spacer"></span>
            <span class="tag" :class="statusTone(detail.status)">{{ statusLabel(detail.status) }}</span>
          </div>

          <div class="photo-grid">
            <a v-for="(url, i) in detail.images || []" :key="i" :href="api.fileUrl(url)" target="_blank" class="photo">
              <img :src="api.fileUrl(url)" alt="" />
            </a>
          </div>
          <div v-if="detail.requirement" class="small muted" style="margin-top: 8px">作业要求：{{ detail.requirement }}</div>
          <div v-if="detail.note" class="small muted" style="margin-top: 4px">家长说明：{{ detail.note }}</div>

          <div class="ai-block" style="margin-top: 12px">
            <div class="ai-head">
              <span class="ai-label">AI 批改建议</span>
              <span class="spacer"></span>
              <b class="mono">{{ detail.commentStatus === 'NEED_REVIEW' ? '待人工复核' : (detail.aiScore ?? '--') + ' 分' }}</b>
              <span class="tag tag-amber">{{ detail.aiLevel || '待批改' }}</span>
            </div>
            <div class="ai-text">{{ detail.aiComment || '暂无 AI 批改结果，可点下方「重新 AI 批改」' }}</div>
            <div v-if="detail.aiDetail?.strengths?.length" class="ai-part good">
              <b>亮点</b>
              <div v-for="(s, i) in detail.aiDetail.strengths" :key="i">· {{ s }}</div>
            </div>
            <div v-if="detail.aiDetail?.issues?.length" class="ai-part warn">
              <b>问题</b>
              <div v-for="(s, i) in detail.aiDetail.issues" :key="i">· {{ s }}</div>
            </div>
            <div v-if="detail.aiDetail?.suggestions?.length" class="ai-part">
              <b>建议</b>
              <div v-for="(s, i) in detail.aiDetail.suggestions" :key="i">· {{ s }}</div>
            </div>
          </div>

          <div class="row" style="margin-top: 12px">
            <div class="field" style="width: 96px">
              <label>评分</label>
              <input v-model="review.score" type="number" min="0" max="100" class="input" placeholder="0-100" />
            </div>
            <button class="btn btn-sm" :disabled="saving" @click="useAiScore">用 AI 分数</button>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>老师评语（家长可见）</label>
            <textarea v-model="review.comment" class="textarea" :placeholder="detail.aiComment || '写一句给家长的批改反馈'"></textarea>
          </div>
          <div class="row" style="margin-top: 12px">
            <button class="btn btn-sm" :disabled="saving" @click="aiAgain">重新 AI 批改</button>
            <span class="spacer"></span>
            <button class="btn btn-primary" :disabled="saving" @click="saveReview">{{ saving ? '保存中…' : '保存并发送' }}</button>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref, watch } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const tabs = [
  { value: 'AI_DONE', label: '待复核' },
  { value: 'SUBMITTED', label: '待 AI 批改' },
  { value: 'REVIEWED', label: '已批改' },
  { value: 'ALL', label: '全部' }
]

const status = ref('AI_DONE')
const items = ref([])
const detail = ref(null)
const loading = ref(false)
const saving = ref(false)
const toast = ref('')
const review = reactive({ score: '', comment: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(5, 16) : '')
const statusLabel = (s) => ({ SUBMITTED: '待 AI 批改', AI_DONE: '待复核', REVIEWED: '已批改' }[s] || s)
const statusTone = (s) => ({ SUBMITTED: 'tag-amber', AI_DONE: 'tag-jade', REVIEWED: 'tag-plain' }[s] || 'tag-plain')
const scoreText = (item) => (item.commentStatus === 'NEED_REVIEW' && item.score == null
  ? '待复核'
  : (item.score ?? item.aiScore ?? '--'))

const load = async () => {
  loading.value = true
  try {
    items.value = await api.homeworks({ status: status.value })
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const openDetail = async (item) => {
  try {
    detail.value = await api.homework(item.id)
    review.score = detail.value.score != null ? detail.value.score : (detail.value.aiScore ?? '')
    review.comment = detail.value.teacherComment || ''
  } catch (e) {
    notify(e.message)
  }
}

const useAiScore = () => {
  if (detail.value?.aiScore != null) review.score = detail.value.aiScore
}

const aiAgain = async () => {
  saving.value = true
  try {
    detail.value = await api.aiHomeworkReview(detail.value.id)
    notify('AI 已重新批改')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const saveReview = async () => {
  saving.value = true
  try {
    await api.reviewHomework(detail.value.id, {
      score: review.score === '' ? null : Number(review.score),
      comment: review.comment
    })
    notify('批改已保存，家长端可见')
    detail.value = null
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

watch(status, load)
onMounted(load)
</script>

<style scoped>
.homework { width: 100%; text-align: left; align-items: flex-start; }
.right { display: flex; flex-direction: column; align-items: flex-end; gap: 3px; }
.right b { font-size: 15px; color: var(--pine-deep); }
.photo-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; margin-top: 12px; }
.photo { aspect-ratio: 1; border-radius: var(--r-sm); overflow: hidden; border: 1px solid var(--line); background: var(--c-surface-2); }
.photo img { width: 100%; height: 100%; object-fit: cover; }
.ai-part { margin-top: 9px; font-size: 12.5px; line-height: 1.7; color: var(--ink-2); }
.ai-part b { display: block; color: var(--ink); margin-bottom: 2px; }
.ai-part.good b { color: var(--jade); }
.ai-part.warn b { color: var(--cinnabar); }
</style>
