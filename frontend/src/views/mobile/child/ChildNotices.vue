<template>
  <div class="m-page">
    <div class="row" style="margin-bottom: 10px">
      <div class="chip-tabs notice-tabs">
        <button v-for="t in tabs" :key="t.value" :class="{ on: status === t.value }" @click="status = t.value">
          {{ t.label }}
        </button>
      </div>
      <button class="btn btn-sm" :disabled="loading" @click="refresh">{{ loading ? '…' : '刷新' }}</button>
    </div>

    <div v-if="children.length > 1" class="chip-tabs notice-tabs" style="margin-bottom: 10px">
      <button :class="{ on: !studentId }" @click="setChild(null)">全部孩子</button>
      <button v-for="c in children" :key="c.id" :class="{ on: studentId === c.id }" @click="setChild(c.id)">
        {{ c.name }}
      </button>
    </div>

    <div v-if="unread > 0" class="row" style="margin-bottom: 10px">
      <span class="small muted">有 {{ unread }} 条未读消息</span>
      <span class="spacer"></span>
      <button class="btn btn-sm btn-ghost" @click="readAll">全部已读</button>
    </div>

    <!-- 请求失败显示错误态，不能伪装成「没有消息」 -->
    <div v-if="error" class="empty load-error">
      <b>消息加载失败</b>
      <span class="small">{{ error }}</span>
      <button class="btn btn-sm btn-primary" style="margin-top: 10px" :disabled="loading" @click="retry">
        {{ loading ? '重试中…' : '重试' }}
      </button>
    </div>

    <div v-else class="m-list">
      <div v-for="n in filtered" :key="n.key" class="m-card notice" @click="openMessage(n)">
        <div class="row">
          <span class="tag" :class="typeClass(n.type)">{{ typeLabel(n.type) }}</span>
          <i v-if="n.unread" class="unread-dot"></i>
          <span class="spacer"></span>
          <span v-if="dueState(n.due)" class="small due-text" :class="{ passed: dueState(n.due).expired }">
            {{ dueState(n.due).text }}
          </span>
          <span v-else class="small muted">{{ (n.createdAt || '').replace('T', ' ').slice(5, 16) }}</span>
        </div>
        <b class="small" style="display: block; margin-top: 6px">{{ n.title }}</b>
        <p class="small content">{{ n.content }}</p>
        <div v-if="n.studentName" class="small muted" style="margin-top: 4px">{{ n.studentName }}</div>
      </div>
      <div v-if="!filtered.length" class="empty">
        <b>没有消息</b>
        老师反馈、作业批改、相册、问卷和上课提醒会显示在这里
      </div>
    </div>

    <button v-if="!error && messages.length < total" class="btn btn-block" style="margin-top: 10px"
            :disabled="loading" @click="loadMore">
      {{ loading ? '加载中…' : `加载更多（已加载 ${messages.length} / 共 ${total}）` }}
    </button>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../../api'
import Toast from '../../../components/Toast.vue'

const tabs = [
  { value: 'ALL', label: '全部' },
  { value: 'UNREAD', label: '未读' },
  { value: 'HOMEWORK', label: '作业' },
  { value: 'FEEDBACK', label: '反馈' },
  { value: 'ALBUM', label: '相册' },
  { value: 'SURVEY', label: '问卷' },
  { value: 'LESSON', label: '上课提醒' }
]

const messages = ref([])
const notices = ref([])
const children = ref([])
const studentId = ref(null)
const page = ref(1)
const total = ref(0)
const unread = ref(0)
const status = ref('ALL')
const loading = ref(false)
const error = ref('')
const toast = ref('')

const merged = computed(() => {
  const list = [
    ...notices.value.map((n) => ({
      key: 'n' + n.id,
      id: n.id,
      source: 'NOTICE',
      type: 'LESSON',
      title: n.title,
      content: n.content,
      studentName: '',
      unread: false,
      createdAt: n.createdAt,
      due: n.dueAt || n.dueDate || ''
    })),
    ...messages.value
  ]
  list.sort((a, b) => String(b.createdAt || '').localeCompare(String(a.createdAt || '')))
  return list
})

const filtered = computed(() => {
  if (status.value === 'ALL') return merged.value
  if (status.value === 'UNREAD') return merged.value.filter((n) => n.unread)
  return merged.value.filter((n) => n.type === status.value)
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const typeLabel = (type) => ({
  HOMEWORK: '作业批改',
  FEEDBACK: '课后反馈',
  ALBUM: '课堂相册',
  SURVEY: '满意度问卷',
  MEETING: '家长会',
  LESSON: '上课提醒'
}[type] || '通知')

const typeClass = (type) => ({
  HOMEWORK: 'tag-amber',
  FEEDBACK: 'tag-jade',
  ALBUM: 'tag-jade',
  SURVEY: 'tag-plain',
  MEETING: 'tag-plain',
  LESSON: 'tag-jade'
}[type] || 'tag-plain')

// 截止时间展示：已过期只显示「已截止」，不再显示过期日期
const dueState = (raw) => {
  if (!raw) return null
  const end = new Date(String(raw).replace(' ', 'T'))
  if (Number.isNaN(end.getTime())) return null
  if (end.getTime() < Date.now()) return { expired: true, text: '已截止' }
  return { expired: false, text: '截止 ' + String(raw).replace('T', ' ').slice(5, 16) }
}

// 首次失败自动重试 1 次（间隔 600ms），仍失败才进入错误态
const loadPage = async (target, allowRetry = true) => {
  loading.value = true
  try {
    const params = { page: target, size: 20 }
    if (studentId.value) params.studentId = studentId.value
    const data = await api.parentMessages(params)
    children.value = data.children || []
    unread.value = data.unread || 0
    total.value = data.total || 0
    const rows = (data.items || []).map((m) => ({
      key: 'm' + m.id,
      id: m.id,
      source: 'MESSAGE',
      type: m.type,
      title: m.title,
      content: m.content,
      studentName: m.studentName,
      unread: !m.read,
      createdAt: m.createdAt,
      due: m.dueAt || m.dueDate || ''
    }))
    if (target === 1) {
      messages.value = rows
    } else {
      messages.value = [...messages.value, ...rows]
    }
    page.value = target
    error.value = ''
  } catch (e) {
    const msg = e.message || '网络异常，请稍后重试'
    if (target === 1 && allowRetry) {
      setTimeout(() => loadPage(1, false), 600)
      return
    }
    if (target === 1) {
      messages.value = []
      total.value = 0
      error.value = msg
    }
    notify(msg)
  } finally {
    loading.value = false
  }
}

const loadNotices = async () => {
  try {
    notices.value = (await api.parentNotices()) || []
  } catch (e) {
    notices.value = []
  }
}

const refresh = () => {
  error.value = ''
  loadPage(1)
}

// 手动重试：重新走一遍「首次加载 + 自动重试一次」
const retry = () => {
  if (loading.value) return
  error.value = ''
  loadPage(1)
}

const setChild = (id) => {
  if (studentId.value === id) return
  studentId.value = id
  error.value = ''
  loadPage(1)
}

const loadMore = () => {
  if (loading.value || messages.value.length >= total.value) return
  loadPage(page.value + 1)
}

const openMessage = async (item) => {
  // 家长打开提醒即回写点击回执，同一条只报一次，失败不阻塞查看
  if (item.source === 'NOTICE') {
    if (!item.clicked) {
      item.clicked = true
      try {
        await api.clickParentNotice(item.id)
      } catch (e) {
        item.clicked = false
      }
    }
    return
  }
  if (!item.unread) return
  try {
    await api.parentMessageRead(item.id)
    item.unread = false
    const row = messages.value.find((m) => m.key === item.key)
    if (row) row.unread = false
    unread.value = Math.max(0, unread.value - 1)
  } catch (e) {
    /* 标记已读失败不阻塞查看 */
  }
}

const readAll = async () => {
  try {
    await api.parentMessageReadAll()
    messages.value.forEach((n) => { n.unread = false })
    unread.value = 0
  } catch (e) {
    notify(e.message)
  }
}

onMounted(() => {
  loadNotices()
  loadPage(1)
})
</script>

<style scoped>
.notice { padding: 12px 14px; }
.content { margin-top: 5px; line-height: 1.7; color: var(--ink-2); }
.unread-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--cinnabar); display: inline-block; }
/* 筛选 chips 横向滚动，字号不低于 12px */
.notice-tabs { flex: 1; min-width: 0; display: flex; flex-wrap: nowrap; gap: 2px; overflow-x: auto; overflow-y: hidden;
  -webkit-overflow-scrolling: touch; scrollbar-width: none; }
.notice-tabs::-webkit-scrollbar { display: none; }
.notice-tabs button { flex: none; font-size: 12.5px; min-height: 32px; white-space: nowrap; }
.load-error { display: flex; flex-direction: column; align-items: center; gap: 4px; }
.load-error .small { color: var(--ink-3); line-height: 1.6; max-width: 260px; }
.due-text { color: var(--ink-3); }
.due-text.passed { color: var(--cinnabar); }
</style>
