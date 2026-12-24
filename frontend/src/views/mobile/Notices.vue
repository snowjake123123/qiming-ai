<template>
  <div class="m-page">
    <div class="m-card head-card">
      <div class="row">
        <div>
          <b style="font-size: 16px">上课提醒</b>
          <div class="small muted">自动生成明日提醒，通过企微 / 家校触达通知家长</div>
        </div>
        <span class="spacer"></span>
        <span class="tag tag-amber" v-if="counts.pending">{{ counts.pending }} 条待发送</span>
      </div>
      <div class="row" style="margin-top: 12px">
        <button class="btn btn-sm" :disabled="busy" @click="generate">{{ busy ? '处理中…' : '生成明日提醒' }}</button>
        <button class="btn btn-sm btn-primary" :disabled="busy || !counts.pending" @click="sendAll">一键发送</button>
      </div>
    </div>

    <div class="row" style="margin: 12px 0">
      <div class="chip-tabs" style="flex: 1">
        <button v-for="t in tabs" :key="t.value" :class="{ on: status === t.value }" @click="status = t.value">
          {{ t.label }}<template v-if="counts[t.key]"> {{ counts[t.key] }}</template>
        </button>
      </div>
    </div>

    <div class="m-list">
      <div v-for="n in items" :key="n.id" class="m-card notice">
        <div class="row">
          <b class="small" style="flex: 1; min-width: 0">{{ n.title }}</b>
          <span class="tag" :class="deliverTone(n)">{{ deliverName(n) }}</span>
        </div>
        <div class="small muted" style="margin-top: 4px">{{ n.studentName }} · {{ n.typeLabel }} · {{ formatTime(n.createdAt) }}</div>
        <div class="row" style="margin-top: 4px; gap: 8px; flex-wrap: wrap">
          <span class="small muted">通道：{{ n.channelLabel || '未发送' }}</span>
          <span v-if="n.clickedAt" class="small muted">家长已打开</span>
        </div>
        <p class="content small">{{ n.content }}</p>
        <div v-if="n.status === 'FAILED' && n.deliverError" class="small error">{{ n.deliverError }}</div>
        <div class="row" style="margin-top: 8px" v-if="n.status !== 'SENT'">
          <button class="btn btn-sm" :disabled="busy" @click="sendOne(n)">{{ n.status === 'FAILED' ? '重试发送' : '单独发送' }}</button>
          <button class="btn btn-sm btn-ghost" :disabled="busy" @click="copy(n)">复制文案</button>
        </div>
      </div>
      <div v-if="!items.length" class="empty">
        <b>暂无提醒</b>
        先点上方「生成明日提醒」把明天的课生成出来
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, ref, watch } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const tabs = [
  { value: 'PENDING', label: '待发送', key: 'pending' },
  { value: 'SENT', label: '已发送', key: 'sent' },
  { value: 'FAILED', label: '发送失败', key: 'failed' },
  { value: 'ALL', label: '全部', key: 'all' }
]

const status = ref('PENDING')
const items = ref([])
const counts = ref({})
const busy = ref(false)
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(5, 16) : '')

// 送达回执：已点击 > 已送达 > 已失败，历史数据没有回执时回落到提醒状态
const deliverName = (n) => {
  const s = n.deliverStatus
  if (s === 'CLICKED') return '已点击'
  if (s === 'SENT' || s === 'DELIVERED') return '已送达'
  if (s === 'FAILED') return '已失败'
  if (n.status === 'SENT') return '已发送'
  if (n.status === 'FAILED') return '发送失败'
  return '待发送'
}
const deliverTone = (n) => {
  const s = n.deliverStatus
  if (s === 'CLICKED' || s === 'SENT' || s === 'DELIVERED') return 'tag-jade'
  if (s === 'FAILED') return 'tag-cinnabar'
  if (n.status === 'SENT') return 'tag-plain'
  if (n.status === 'FAILED') return 'tag-cinnabar'
  return 'tag-amber'
}

const load = async () => {
  try {
    const data = await api.notices({ status: status.value })
    items.value = data?.items || []
    counts.value = data?.counts || {}
  } catch (e) {
    notify(e.message)
  }
}

const generate = async () => {
  busy.value = true
  try {
    const result = await api.generateNotices(1)
    notify(result?.message || `已生成 ${result?.created ?? 0} 条提醒`)
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    busy.value = false
  }
}

const sendAll = async () => {
  busy.value = true
  try {
    const result = await api.sendNotices()
    notify(result?.message || `已送达 ${result?.sent ?? 0} 条，跳过 ${result?.skipped ?? 0} 条`)
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    busy.value = false
  }
}

const sendOne = async (notice) => {
  busy.value = true
  try {
    const result = await api.sendNotices([notice.id])
    notify(result?.sent ? '已发送给家长' : (result?.message || '家长未绑定或渠道未配置，未能发送'))
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    busy.value = false
  }
}

const copy = async (notice) => {
  const text = `${notice.title}\n${notice.content}`
  try {
    await navigator.clipboard.writeText(text)
    notify('文案已复制')
  } catch (e) {
    notify('复制失败，请长按手动复制')
  }
}

watch(status, load)
onMounted(load)
</script>

<style scoped>
.head-card { margin-top: 2px; }
.notice { padding: 12px 14px; }
.content { margin-top: 6px; line-height: 1.7; color: var(--ink-2); }
.error { margin-top: 4px; color: var(--cinnabar); line-height: 1.6; }
</style>
