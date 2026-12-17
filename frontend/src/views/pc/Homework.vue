<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">作业批改</div>
        <div class="page-sub">家长拍照提交 → AI 批改 → 老师复核后家长端可见</div>
      </div>
      <div class="page-actions">
        <div class="chip-tabs">
          <button v-for="t in tabs" :key="t.value" :class="{ on: status === t.value }" @click="status = t.value">
            {{ t.label }}<template v-if="countOf(t.value)"> {{ countOf(t.value) }}</template>
          </button>
        </div>
        <button class="btn" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <div class="card">
      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>学员</th>
              <th>作业</th>
              <th>班级</th>
              <th>图片</th>
              <th>AI 分</th>
              <th>老师分</th>
              <th>状态</th>
              <th>提交时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in items" :key="item.id" @click="open(item)">
              <td class="name">{{ item.studentName }}</td>
              <td>{{ item.title }}</td>
              <td>{{ item.className || '—' }}</td>
              <td>{{ item.images?.length || 0 }} 张</td>
              <td class="mono">{{ aiScoreText(item) }}</td>
              <td class="mono">{{ item.score ?? '—' }}</td>
              <td><span class="tag" :class="tone(item.status)">{{ label(item.status) }}</span></td>
              <td class="small muted">{{ formatTime(item.createdAt) }}</td>
            </tr>
            <tr v-if="!items.length">
              <td colspan="8"><div class="empty">当前筛选下没有作业</div></td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <Drawer :open="!!detail" :title="detail ? detail.studentName + ' · ' + detail.title : '作业批改'" @close="detail = null">
      <div v-if="detail" class="stack">
        <div class="row">
          <span class="tag" :class="tone(detail.status)">{{ label(detail.status) }}</span>
          <span class="small muted">{{ detail.className || '未分班' }} · {{ formatTime(detail.createdAt) }}</span>
          <span class="spacer"></span>
          <a v-if="detail.images?.length" :href="api.fileUrl(detail.images[0])" target="_blank" class="btn btn-sm">查看原图</a>
        </div>

        <div class="photo-grid">
          <a v-for="(url, i) in detail.images || []" :key="i" :href="api.fileUrl(url)" target="_blank" class="photo">
            <img :src="api.fileUrl(url)" alt="" />
          </a>
        </div>

        <div v-if="detail.requirement" class="info-line">作业要求：{{ detail.requirement }}</div>
        <div v-if="detail.note" class="small muted">家长说明：{{ detail.note }}</div>

        <div class="ai-block">
          <div class="ai-head">
            <span class="ai-label">AI 批改</span>
            <span class="spacer"></span>
            <b class="mono">{{ needReview(detail) ? '待人工复核' : (detail.aiScore ?? '--') + ' 分' }}</b>
            <span class="tag tag-amber">{{ detail.aiLevel || '待批改' }}</span>
          </div>
          <div class="ai-text">{{ detail.aiComment || '暂无 AI 批改结果' }}</div>
          <div v-if="needReview(detail)" class="small" style="color: var(--cinnabar); margin-top: 6px">
            疑似非本学科作业，已暂停自动评分，请老师确认后人工评分
          </div>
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
          <div class="evidence">
            <span>来源 {{ detail.aiSource || 'TEMPLATE' }}</span>
            <span v-if="detail.aiAt">AI 时间 {{ formatTime(detail.aiAt) }}</span>
          </div>
        </div>

        <div class="field-row">
          <div class="field" style="max-width: 130px">
            <label>老师评分</label>
            <input v-model="review.score" type="number" min="0" max="100" class="input" placeholder="0-100" />
          </div>
          <div class="field" style="max-width: 150px">
            <label>&nbsp;</label>
            <button class="btn" @click="useAiScore">使用 AI 分数</button>
          </div>
        </div>
        <div class="field">
          <label>老师评语（家长可见）</label>
          <textarea v-model="review.comment" class="textarea" :placeholder="detail.aiComment || '写一句给家长的批改反馈'"></textarea>
        </div>
        <div class="row">
          <button class="btn" :disabled="saving" @click="aiAgain">重新 AI 批改</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving" @click="saveReview">{{ saving ? '保存中…' : '保存批改' }}</button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref, watch } from 'vue'
import { api } from '../../api'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const tabs = [
  { value: 'AI_DONE', label: '待复核' },
  { value: 'SUBMITTED', label: '待 AI' },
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

const label = (s) => ({ SUBMITTED: '待 AI 批改', AI_DONE: '待复核', REVIEWED: '已批改' }[s] || s)
const tone = (s) => ({ SUBMITTED: 'tag-amber', AI_DONE: 'tag-jade', REVIEWED: 'tag-plain' }[s] || 'tag-plain')
const needReview = (item) => item?.commentStatus === 'NEED_REVIEW'
const aiScoreText = (item) => (needReview(item) ? '待人工复核' : (item.aiScore ?? '—'))
const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(5, 16) : '')
const countOf = (value) => (value === 'ALL' ? 0 : items.value.filter((i) => i.status === value).length)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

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

const open = async (item) => {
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
    notify('批改已保存')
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
.photo-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; }
.photo { aspect-ratio: 1; border-radius: var(--r-sm); overflow: hidden; border: 1px solid var(--line); background: var(--c-surface-2); }
.photo img { width: 100%; height: 100%; object-fit: cover; }
.ai-part { margin-top: 9px; font-size: 12.5px; line-height: 1.7; color: var(--ink-2); }
.ai-part b { display: block; color: var(--ink); margin-bottom: 2px; }
.ai-part.good b { color: var(--jade); }
.ai-part.warn b { color: var(--cinnabar); }
</style>
