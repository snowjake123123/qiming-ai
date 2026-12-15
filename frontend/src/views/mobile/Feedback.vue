<template>
  <div class="m-page">
    <div class="m-sec" style="margin-top: 4px">选择学员</div>
    <div class="student-scroll">
      <button v-for="s in students" :key="s.id" class="student-chip" :class="{ on: selected?.id === s.id }" @click="select(s)">
        <div class="avatar sm" :style="{ background: s.avatarColor || 'var(--pine)' }">{{ s.name.slice(0, 1) }}</div>
        <span>{{ s.name }}</span>
      </button>
    </div>

    <div class="m-card" style="margin-top: 14px">
      <div class="row">
        <b style="font-size: 15px">{{ selected?.name || '请选择学员' }}</b>
        <span class="tag tag-plain" v-if="selected">{{ selected.className }}</span>
        <span class="spacer"></span>
        <span class="tag tag-amber" v-if="selected">连续 {{ selected.continueSignDays }} 天</span>
      </div>

      <div class="field" style="margin-top: 12px">
        <label>今天想反馈什么？说一句就行</label>
        <textarea v-model="note" class="textarea" rows="3" placeholder="例如：今天状态好，过去时句型掌握不错，thirty 发音还要练"></textarea>
      </div>

      <div class="row" style="margin-top: 10px">
        <span class="small muted">直接写几句，AI 会整理成家长能读的反馈</span>
        <span class="spacer"></span>
        <div class="chip-tabs">
          <button :class="{ on: length === 'short' }" @click="length = 'short'">简短</button>
          <button :class="{ on: length === 'long' }" @click="length = 'long'">详细</button>
        </div>
      </div>

      <button class="btn btn-primary btn-block" style="margin-top: 12px" :disabled="!selected || loading" @click="generate">
        <Icon name="spark" :size="14" /> {{ loading ? '生成中…' : 'AI 生成反馈' }}
      </button>

      <div style="margin-top: 14px" v-if="draft || loading">
        <textarea v-if="editing" v-model="draft" class="textarea" rows="5"></textarea>
        <AiBlock v-else :text="draft" :evidences="evidences" :source="source" :loading="loading" />
        <div class="row" style="margin-top: 10px" v-if="draft">
          <button class="btn btn-sm" @click="editing = !editing">{{ editing ? '预览' : '修改' }}</button>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-pine" @click="send"><Icon name="send" :size="13" /> 确认并发送</button>
        </div>
      </div>
    </div>

    <div class="m-sec">反馈记录</div>
    <div class="m-list">
      <div v-for="f in feedbacks" :key="f.id" class="fb-item">
        <div class="row">
          <div class="avatar sm" :style="{ background: f.avatarColor || 'var(--pine)' }">{{ f.studentName.slice(0, 1) }}</div>
          <b>{{ f.studentName }}</b>
          <span class="small muted">{{ f.feedbackDate }}</span>
          <span class="spacer"></span>
          <span class="tag" :class="f.status === 'SENT' ? 'tag-jade' : (f.status === 'RECALLED' ? 'tag-plain' : 'tag-amber')">{{ statusName(f.status) }}</span>
          <span v-if="f.status === 'SENT'" class="tag" :class="f.viewed ? 'tag-jade' : 'tag-amber'">{{ f.viewed ? '已读' : '未读' }}</span>
        </div>
        <p class="fb-text" :class="{ emptyText: !contentOf(f) }">{{ contentOf(f) || '这条反馈没有内容，点「编辑」补上文字' }}</p>
        <div class="row" style="margin-top: 8px">
          <button class="btn btn-sm" @click="loadFeedback(f)">编辑</button>
          <button v-if="f.status === 'SENT'" class="btn btn-sm btn-ghost" @click="recall(f)">
            {{ recallId === f.id ? '确认撤回' : '撤回' }}
          </button>
          <button v-else class="btn btn-sm btn-pine" :disabled="!contentOf(f)" @click="resend(f)">重新发送</button>
          <span class="spacer"></span>
          <button v-if="f.shareToken" class="btn btn-sm btn-ghost" @click="copyShare(f.shareToken)">家长链接</button>
        </div>
      </div>
      <div v-if="!feedbacks.length" class="empty">今天还没有发送反馈</div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import AiBlock from '../../components/AiBlock.vue'
import Toast from '../../components/Toast.vue'

const students = ref([])
const selected = ref(null)
const note = ref('')
const length = ref('short')
const draft = ref('')
const evidences = ref([])
const source = ref('')
const loading = ref(false)
const editing = ref(false)
const feedbacks = ref([])
const toast = ref('')
const savedId = ref(null)
const recallId = ref(null)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const statusName = (s) => ({ DRAFT: '草稿', CONFIRMED: '已确认', SENT: '已发送', RECALLED: '已撤回' }[s] || s)
const contentOf = (f) => (f.draftShort || f.draftLong || f.rawNote || '').trim()

const copyShare = async (token) => {
  const url = location.origin + api.shareUrl('feedback', token)
  try {
    await navigator.clipboard.writeText(url)
    notify('家长查看链接已复制')
  } catch (e) {
    notify(url)
  }
}

const loadFeedback = (f) => {
  const student = students.value.find((s) => s.id === f.studentId)
  if (student) select(student)
  note.value = f.rawNote || ''
  draft.value = f.draftShort || f.draftLong || ''
  length.value = f.draftShort ? 'short' : 'long'
  savedId.value = f.id
  recallId.value = null
  editing.value = false
  notify(`已载入「${f.studentName}」的反馈，可修改后发送`)
}

const resend = async (f) => {
  const content = contentOf(f)
  if (!content) {
    notify('这条反馈没有内容，请先编辑补上文字')
    return
  }
  try {
    await api.updateFeedback(f.id, { draftShort: content, draftLong: f.draftLong || content, status: 'SENT' })
    notify('已重新发送')
    recallId.value = null
    loadFeedbacks()
  } catch (e) {
    notify(e.message)
  }
}

const recall = async (f) => {
  if (recallId.value !== f.id) {
    recallId.value = f.id
    notify('再点一次「确认撤回」，家长链接会立即失效')
    return
  }
  try {
    await api.recallFeedback(f.id)
    notify('已撤回，可修改后重新发送')
    recallId.value = null
    loadFeedbacks()
  } catch (e) {
    notify(e.message)
  }
}

const select = (student) => {
  selected.value = student
  note.value = ''
  draft.value = ''
  savedId.value = null
  editing.value = false
}

const generate = async () => {
  loading.value = true
  draft.value = ''
  savedId.value = null
  try {
    const data = await api.feedbackDraft({ studentId: selected.value.id, note: note.value, length: length.value })
    draft.value = data.draft
    evidences.value = data.evidences || []
    source.value = data.source
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const send = async () => {
  const content = draft.value.trim()
  if (!content) {
    notify('请先生成或填写反馈内容再发送')
    return
  }
  try {
    if (!savedId.value) {
      const saved = await api.saveFeedback({
        studentId: selected.value.id,
        rawNote: note.value,
        draftShort: content,
        draftLong: content,
        evidences: JSON.stringify(evidences.value)
      })
      savedId.value = saved.id
    }
    await api.updateFeedback(savedId.value, {
      draftShort: content,
      draftLong: content,
      status: 'SENT'
    })
    notify('反馈已发送')
    draft.value = ''
    savedId.value = null
    loadFeedbacks()
  } catch (e) {
    notify(e.message)
  }
}

const loadFeedbacks = async () => {
  try {
    feedbacks.value = await api.feedbacks({})
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  try {
    students.value = await api.students({})
    if (students.value.length) select(students.value[0])
  } catch (e) {
    notify(e.message)
  }
  loadFeedbacks()
})
</script>

<style scoped>
.student-scroll { display: flex; gap: 8px; overflow-x: auto; padding-bottom: 4px; }
.student-chip { display: flex; align-items: center; gap: 6px; border: 1px solid var(--line); background: var(--card); border-radius: 999px; padding: 5px 11px 5px 5px; white-space: nowrap; font-size: 12.5px; }
.student-chip.on { border-color: var(--cinnabar); background: var(--cinnabar-soft); color: var(--cinnabar); }
.ellipsis { display: -webkit-box; -webkit-line-clamp: 1; -webkit-box-orient: vertical; overflow: hidden; }
.fb-item { border: 1px solid var(--line); border-radius: 12px; background: var(--card); padding: 11px 12px; }
.fb-text { margin-top: 6px; font-size: 12.5px; color: var(--ink-2); line-height: 1.6; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.fb-text.emptyText { color: var(--cinnabar); }
</style>
