<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">课后反馈</div>
        <div class="page-sub">老师写 10 秒，AI 补成家长看得懂的话</div>
      </div>
      <div class="page-actions">
        <span class="tag tag-plain">共 {{ feedbacks.length }} 条反馈</span>
      </div>
    </div>

    <div class="split">
      <div class="stack">
        <div class="card">
          <div class="row">
            <div class="avatar lg" :style="{ background: selected?.avatarColor || 'var(--pine)' }">{{ selected?.name?.slice(0, 1) || '学' }}</div>
            <div>
              <b style="font-size: 16px">{{ selected?.name || '选择一名学员' }}</b>
              <div class="small muted">{{ selected?.className }} · {{ selected?.rankLevel }}</div>
            </div>
            <span class="spacer"></span>
            <span class="tag tag-amber" v-if="selected">连续打卡 {{ selected.continueSignDays }} 天</span>
          </div>

          <div class="field" style="margin-top: 14px">
            <label>老师课堂观察（一句话也行）</label>
            <textarea v-model="note" class="textarea" placeholder="例如：今天状态好，过去时句型掌握不错，thirty 发音还要练"></textarea>
            <div class="row" style="margin-top: 6px">
              <button v-for="tag in quickTags" :key="tag" class="btn btn-sm" @click="note = note ? note + '，' + tag : tag">+ {{ tag }}</button>
            </div>
          </div>

          <div class="row" style="margin-top: 12px">
            <div class="chip-tabs">
              <button :class="{ on: length === 'short' }" @click="length = 'short'">简短版</button>
              <button :class="{ on: length === 'long' }" @click="length = 'long'">详细版</button>
            </div>
            <span class="spacer"></span>
            <button class="btn btn-primary" :disabled="!selected || loading" @click="generate">
              <Icon name="spark" :size="14" /> {{ loading ? '生成中…' : 'AI 生成反馈' }}
            </button>
          </div>

          <div style="margin-top: 14px">
            <AiBlock v-if="!editing" :text="draft" :evidences="evidences" :source="source" :loading="loading" />
            <div v-else class="field">
              <label>修改后发送</label>
              <textarea v-model="draft" class="textarea" rows="5"></textarea>
            </div>
            <div class="row" style="margin-top: 10px" v-if="draft">
              <button class="btn btn-sm" @click="editing = !editing">{{ editing ? '预览' : '修改' }}</button>
              <span class="spacer"></span>
              <button class="btn btn-sm" @click="save('DRAFT')">存草稿</button>
              <button class="btn btn-sm btn-pine" :disabled="!draft.trim()" @click="save('SENT')">
                <Icon name="send" :size="13" /> 确认并发送
              </button>
            </div>
            <div class="row" style="margin-top: 8px" v-if="shareToken">
              <button class="btn btn-sm" @click="copyShare(shareToken)">复制家长查看链接</button>
              <span class="small muted">家长打开即可看到这条反馈，无需登录</span>
            </div>
          </div>
        </div>

        <div class="card">
          <div class="card-title">
            反馈记录
            <span class="spacer"></span>
            <span class="small muted">草稿可编辑，已发送可撤回后重发</span>
          </div>
          <div class="fb-list">
            <div v-for="f in feedbacks" :key="f.id" class="fb-row">
              <div class="row">
                <b class="small">{{ f.studentName }}</b>
                <span class="small muted">{{ f.feedbackDate }}</span>
                <span class="tag" :class="statusTone(f.status)">{{ statusName(f.status) }}</span>
                <span v-if="f.status === 'SENT'" class="tag" :class="f.viewed ? 'tag-jade' : 'tag-amber'"
                      :title="f.viewedAt ? '家长已打开查看链接' : '家长还没有打开查看链接'">
                  {{ f.viewed ? '已读' : '未读' }}
                </span>
                <span class="spacer"></span>
                <button class="btn btn-sm" @click="loadFeedback(f)">编辑</button>
                <button v-if="f.status === 'SENT'" class="btn btn-sm btn-ghost" @click="askRecall(f)">撤回</button>
                <button v-else class="btn btn-sm btn-pine" :disabled="!contentOf(f)" @click="resend(f)">重新发送</button>
                <button v-if="f.shareToken" class="btn btn-sm" @click.stop="copyShare(f.shareToken)">家长链接</button>
              </div>
              <p class="fb-text" :class="{ emptyText: !contentOf(f) }">{{ contentOf(f) || '这条反馈没有内容，点「编辑」补上文字后再发送' }}</p>
            </div>
            <div v-if="!feedbacks.length" class="empty">今天还没有反馈记录</div>
          </div>
        </div>
      </div>

      <div class="card" style="padding: 12px">
        <div class="field" style="margin-bottom: 10px">
          <input v-model="keyword" class="input" placeholder="搜索学员" />
        </div>
        <div class="student-list">
          <button v-for="s in filteredStudents" :key="s.id" class="student-item" :class="{ on: selected?.id === s.id }" @click="select(s)">
            <div class="avatar sm" :style="{ background: s.avatarColor || 'var(--pine)' }">{{ s.name.slice(0, 1) }}</div>
            <div class="meta">
              <b>{{ s.name }}</b>
              <span>{{ s.className }} · 剩 {{ s.remainingLessons }} 课时</span>
            </div>
            <span class="tag" :class="s.status === 'RISK' ? 'tag-cinnabar' : 'tag-plain'">{{ s.status === 'RISK' ? '风险' : '在读' }}</span>
          </button>
        </div>
      </div>
    </div>

    <Teleport to="body">
      <div v-if="recallOpen" class="confirm-mask" @click.self="recallOpen = false">
        <div class="confirm-card">
          <div class="row">
            <div class="confirm-icon"><Icon name="bell" :size="17" /></div>
            <div>
              <b style="font-size: 15px">撤回这条课后反馈？</b>
              <div class="small muted" style="margin-top: 3px">
                「{{ recallTarget?.studentName }} · {{ recallTarget?.feedbackDate }}」撤回后家长链接立即失效
              </div>
            </div>
          </div>
          <p class="small muted" style="margin-top: 12px; line-height: 1.6">
            撤回后记录回到草稿，可以修改内容后重新发送，重发会生成新的家长链接。
          </p>
          <div class="row" style="margin-top: 14px">
            <span class="spacer"></span>
            <button class="btn" :disabled="recalling" @click="recallOpen = false">取消</button>
            <button class="btn btn-primary" :disabled="recalling" @click="confirmRecall">
              {{ recalling ? '撤回中…' : '确认撤回' }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import AiBlock from '../../components/AiBlock.vue'
import Toast from '../../components/Toast.vue'

const students = ref([])
const feedbacks = ref([])
const selected = ref(null)
const keyword = ref('')
const note = ref('')
const length = ref('short')
const draft = ref('')
const evidences = ref([])
const source = ref('')
const loading = ref(false)
const editing = ref(false)
const savedId = ref(null)
const shareToken = ref('')
const toast = ref('')
const recallOpen = ref(false)
const recallTarget = ref(null)
const recalling = ref(false)

const quickTags = ['状态好', '注意力分散', '发音进步', '句型熟练', '需要多练']

const filteredStudents = computed(() => {
  const kw = keyword.value.trim()
  return kw ? students.value.filter((s) => s.name.includes(kw) || (s.parentName || '').includes(kw)) : students.value
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const copyShare = async (token) => {
  const url = location.origin + api.shareUrl('feedback', token)
  try {
    await navigator.clipboard.writeText(url)
    notify('家长查看链接已复制')
  } catch (e) {
    notify(url)
  }
}

const statusName = (s) => ({ DRAFT: '草稿', CONFIRMED: '已确认', SENT: '已发送', RECALLED: '已撤回' }[s] || s)
const statusTone = (s) => ({ SENT: 'tag-jade', RECALLED: 'tag-plain', CONFIRMED: 'tag-amber' }[s] || 'tag-amber')
const contentOf = (f) => (f.draftShort || f.draftLong || f.rawNote || '').trim()

const loadFeedbacks = async () => {
  try {
    feedbacks.value = await api.feedbacks({})
  } catch (e) {
    notify(e.message)
  }
}

const select = (student) => {
  selected.value = student
  note.value = ''
  draft.value = ''
  evidences.value = []
  savedId.value = null
  shareToken.value = ''
  editing.value = false
}

const generate = async () => {
  loading.value = true
  draft.value = ''
  savedId.value = null
  shareToken.value = ''
  try {
    const data = await api.feedbackDraft({
      studentId: selected.value.id,
      note: note.value,
      length: length.value
    })
    draft.value = data.draft
    evidences.value = data.evidences || []
    source.value = data.source
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

/**
 * 把历史反馈载入编辑器：草稿补内容、已发送改完可重发
 */
const loadFeedback = (f) => {
  const student = students.value.find((s) => s.id === f.studentId)
  if (student) {
    select(student)
  }
  selected.value = student || selected.value
  note.value = f.rawNote || ''
  draft.value = f.draftShort || f.draftLong || ''
  length.value = f.draftShort ? 'short' : 'long'
  savedId.value = f.id
  shareToken.value = f.shareToken || ''
  evidences.value = []
  source.value = ''
  editing.value = false
  notify(`已载入「${f.studentName}」${f.feedbackDate} 的反馈，可修改后发送`)
}

const askRecall = (f) => {
  recallTarget.value = f
  recallOpen.value = true
}

const confirmRecall = async () => {
  if (!recallTarget.value) return
  recalling.value = true
  try {
    await api.recallFeedback(recallTarget.value.id)
    recallOpen.value = false
    notify('已撤回，家长链接已失效，可修改后重新发送')
    await loadFeedbacks()
  } catch (e) {
    notify(e.message)
  } finally {
    recalling.value = false
  }
}

const resend = async (f) => {
  const content = contentOf(f)
  if (!content) {
    notify('这条反馈没有内容，请先编辑补上文字')
    return
  }
  try {
    await api.updateFeedback(f.id, { draftShort: content, draftLong: f.draftLong || content, status: 'SENT' })
    notify('已重新发送，家长链接已更新')
    await loadFeedbacks()
  } catch (e) {
    notify(e.message)
  }
}

const save = async (status) => {
  if (!selected.value) {
    notify('请先选择学员')
    return
  }
  const content = draft.value.trim()
  if (status === 'SENT' && !content) {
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
    const updated = await api.updateFeedback(savedId.value, {
      draftShort: content,
      draftLong: content,
      status
    })
    if (updated?.shareToken) shareToken.value = updated.shareToken
    notify(status === 'SENT' ? '反馈已发送，可复制家长查看链接' : '草稿已保存')
    loadFeedbacks()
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
.fb-row { padding: 10px 0; border-bottom: 1px dashed var(--line); }
.fb-row:last-child { border-bottom: none; }
.fb-list { max-height: 460px; overflow-y: auto; }
.fb-text { margin-top: 4px; font-size: 12px; color: var(--ink-2); line-height: 1.65; display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }
.fb-text.emptyText { color: var(--cinnabar); }
.confirm-mask { position: fixed; inset: 0; z-index: 70; background: rgba(28, 36, 30, .45); display: grid; place-items: center; padding: 20px; }
.confirm-card { width: min(400px, 100%); background: var(--paper); border-radius: 16px; padding: 20px; box-shadow: 0 24px 60px -24px rgba(0, 0, 0, .5); }
.confirm-icon { width: 34px; height: 34px; border-radius: var(--r-sm); background: var(--cinnabar-soft); color: var(--cinnabar); display: grid; place-items: center; margin-right: 9px; }
.student-list { display: flex; flex-direction: column; gap: 6px; max-height: 620px; overflow-y: auto; }
.student-item { display: flex; align-items: center; gap: 9px; text-align: left; border: 1px solid transparent; background: transparent; border-radius: var(--r-sm); padding: 8px 9px; transition: .15s; }
.student-item:hover { background: var(--table-hover); }
.student-item.on { background: var(--pine-soft); border-color: #CFE0D6; }
.student-item .meta { flex: 1; min-width: 0; }
.student-item .meta b { display: block; font-size: 13px; }
.student-item .meta span { font-size: 10.5px; color: var(--ink-3); display: block; }
</style>
