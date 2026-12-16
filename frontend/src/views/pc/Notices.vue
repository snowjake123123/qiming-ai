<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">提醒中心</div>
        <div class="page-sub">按课表生成上课提醒，发送时按「微信模板消息 → 企微客服消息 → 短信」自动降级，失败行可展开看每个通道的原因</div>
      </div>
      <div class="page-actions">
        <span class="tag tag-cinnabar">{{ counts.pending }} 条待发送</span>
        <button class="btn btn-sm" @click="load">刷新</button>
        <button class="btn btn-sm" :disabled="sending" @click="sendAll">
          <Icon name="send" :size="14" /> {{ sending ? '发送中…' : '一键发送（自动降级）' }}
        </button>
        <button class="btn btn-sm" :disabled="wechatSending" @click="sendWechatMp">
          {{ wechatSending ? '推送中…' : '微信模板消息推送' }}
        </button>
        <button class="btn btn-sm btn-primary" :disabled="generating" @click="generate">
          <Icon name="clock" :size="14" /> {{ generating ? '生成中…' : '生成上课提醒' }}
        </button>
      </div>
    </div>

    <div class="channel-bar" :class="channelStatus.insiteOnly ? 'warn' : 'ok'">
      <Icon name="bell" :size="14" />
      <span>{{ channelStatus.message || '正在读取提醒渠道…' }}</span>
      <span class="spacer"></span>
      <span v-for="c in channelStatus.channels || []" :key="c.code" class="tag"
            :class="c.available ? 'tag-jade' : 'tag-plain'" :title="c.detail">
        {{ c.name }}{{ c.available ? '可用' : '未配置' }}
      </span>
    </div>

    <div class="seg" style="margin-bottom: 14px">
      <button :class="{ on: status === 'PENDING' }" @click="switchStatus('PENDING')">待发送 ({{ counts.pending }})</button>
      <button :class="{ on: status === 'SENT' }" @click="switchStatus('SENT')">已发送 ({{ counts.sent }})</button>
      <button :class="{ on: status === 'FAILED' }" @click="switchStatus('FAILED')">发送失败 ({{ counts.failed || 0 }})</button>
      <button :class="{ on: status === 'ALL' }" @click="switchStatus('ALL')">全部 ({{ counts.all }})</button>
    </div>

    <div class="card pad-sm">
      <div v-if="!items.length" class="empty">
        <b>暂时没有提醒</b>
        点右上角「生成上课提醒」，会按明天的课表给每位学员生成一条提醒
      </div>
      <div v-else class="list">
        <div v-for="item in items" :key="item.id" class="item">
          <div class="main">
            <div class="row" style="gap: 6px">
              <b class="small">{{ item.title || item.typeLabel }}</b>
              <span class="tag tag-plain">{{ item.typeLabel }}</span>
              <span v-if="item.parentPhone" class="small muted">{{ item.parentPhone }}</span>
              <span class="spacer"></span>
              <span class="tag" :class="deliverTone(item)">{{ deliverName(item) }}</span>
            </div>
            <div class="small content">{{ item.content }}</div>
            <div class="row meta">
              <span class="small muted">通道：{{ item.channelLabel || '未发送' }}</span>
              <span v-if="item.sentAt" class="small muted">{{ formatTime(item.sentAt) }} 发送</span>
              <span v-if="item.clickedAt" class="small muted">{{ formatTime(item.clickedAt) }} 家长已打开</span>
              <span v-if="(item.attempts || []).length" class="small link" @click="toggle(item.id)">
                {{ expanded === item.id ? '收起通道明细' : `通道明细（${item.attempts.length}）` }}
              </span>
            </div>
            <div v-if="expanded === item.id" class="trace">
              <div v-for="(a, i) in item.attempts" :key="i" class="trace-row">
                <span class="tag" :class="attemptTone(a.status)">{{ a.channelName }} · {{ attemptName(a.status) }}</span>
                <span class="small muted">{{ a.at }}</span>
                <span v-if="a.reason" class="small error">{{ a.reason }}</span>
                <span v-if="a.messageId" class="small muted">msgid {{ a.messageId }}</span>
              </div>
            </div>
            <div v-if="item.deliverError" class="small error">全部通道失败：{{ item.deliverError }}</div>
          </div>
          <div class="row" style="gap: 5px">
            <button class="btn btn-sm" @click="copy(item)">复制文案</button>
            <button v-if="item.status !== 'SENT'" class="btn btn-sm btn-pine" :disabled="sending"
                    @click="sendOne(item)">{{ item.status === 'FAILED' ? '重试发送' : '发送' }}</button>
            <button v-if="item.status !== 'SENT'" class="btn btn-sm btn-primary" @click="markSent(item)">标记已发送</button>
            <span v-if="item.status === 'SENT'" class="small muted">{{ channelName(item.channel) }}</span>
          </div>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const toast = ref('')
const status = ref('PENDING')
const items = ref([])
const counts = ref({ all: 0, pending: 0, sent: 0, failed: 0 })
const channelStatus = ref({ channels: [], insiteOnly: true, message: '' })
const generating = ref(false)
const sending = ref(false)
const wechatSending = ref(false)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const statusName = (s) => ({ SENT: '已发送', FAILED: '发送失败', STALE: '已失效' }[s] || '待发送')
const statusTone = (s) => (s === 'SENT' ? 'tag-jade' : s === 'FAILED' ? 'tag-cinnabar' : s === 'STALE' ? 'tag-plain' : 'tag-amber')
const channelName = (c) => ({
  WECOM: '已通过企微客服送达',
  WECHAT_MP: '已通过微信模板消息送达',
  INAPP: '站内提醒已送达',
  SMS: '已通过短信送达'
}[c] || '已标记发送')

// 送达回执：已点击 > 已送达 > 已失败，历史数据没有回执时回落到提醒状态
const deliverName = (item) => {
  const s = item.deliverStatus
  if (s === 'CLICKED') return '已点击'
  if (s === 'SENT' || s === 'DELIVERED') return '已送达'
  if (s === 'FAILED') return '已失败'
  return statusName(item.status)
}
const deliverTone = (item) => {
  const s = item.deliverStatus
  if (s === 'CLICKED' || s === 'SENT' || s === 'DELIVERED') return 'tag-jade'
  if (s === 'FAILED') return 'tag-cinnabar'
  return statusTone(item.status)
}
const attemptName = (s) => ({ SENT: '成功', FAILED: '失败', SKIPPED: '未发送' }[s] || s)
const attemptTone = (s) => (s === 'SENT' ? 'tag-jade' : s === 'FAILED' ? 'tag-cinnabar' : 'tag-plain')
const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(5, 16) : '')

const expanded = ref(null)
const toggle = (id) => {
  expanded.value = expanded.value === id ? null : id
}

const loadChannels = async () => {
  try {
    channelStatus.value = await api.noticeChannels()
  } catch (e) {
    channelStatus.value = { channels: [], insiteOnly: true, message: e.message }
  }
}

const load = async () => {
  try {
    const data = await api.notices({ status: status.value })
    items.value = data.items || []
    counts.value = data.counts || { all: 0, pending: 0, sent: 0, failed: 0 }
  } catch (e) {
    notify(e.message)
  }
}

const switchStatus = (value) => {
  status.value = value
  load()
}

const generate = async () => {
  generating.value = true
  try {
    const result = await api.generateNotices(7)
    notify(result.message || `已生成 ${result.created || 0} 条提醒`)
    status.value = (result.created || result.updated) ? 'PENDING' : status.value
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    generating.value = false
  }
}

const copy = async (item) => {
  const text = item.content || ''
  try {
    await navigator.clipboard.writeText(text)
    notify('已复制，可直接粘贴到家长群')
  } catch (e) {
    notify('复制失败，请手动选择文本复制')
  }
}

const markSent = async (item) => {
  try {
    await api.markNoticeSent(item.id)
    notify('已标记为已发送')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const summarize = (data) => {
  if (data.message) return data.message
  let text = `已送达 ${data.sent || 0} 条`
  if (data.skipped) text += `，${data.skipped} 条家长未绑定或渠道未配置已跳过`
  if (data.failed) text += `，${data.failed} 条全部通道失败并已生成待办`
  return text
}

const sendAll = async () => {
  sending.value = true
  try {
    const data = await api.sendNotices()
    notify(data.total ? summarize(data) : (data.message || '没有待发送的提醒'))
    // 有全部通道失败的提醒时直接切到失败页签，方便展开看每个通道的原因并重试
    if (data.failed > 0) status.value = 'FAILED'
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    sending.value = false
  }
}

const sendOne = async (item) => {
  sending.value = true
  try {
    const data = await api.sendNotices([item.id])
    notify(data.sent ? '已发送给家长' : summarize(data))
    if (!data.sent && data.failed > 0) status.value = 'FAILED'
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    sending.value = false
  }
}

const sendWechatMp = async () => {
  wechatSending.value = true
  try {
    const data = await api.sendWechatMpNotices()
    if (data.total) {
      let text = `微信模板消息已发送 ${data.sent || 0} 条`
      if (data.skipped) text += `，${data.skipped} 条家长未绑定 openid 已跳过`
      if (data.failed) text += `，${data.failed} 条发送失败并已生成待办`
      notify(text)
    } else {
      notify(data.message || '没有待发送的提醒')
    }
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    wechatSending.value = false
  }
}

onMounted(() => {
  load()
  loadChannels()
})
</script>

<style scoped>
.list { display: flex; flex-direction: column; gap: 8px; }
.item { display: flex; align-items: flex-start; gap: 10px; border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: var(--card); }
.main { flex: 1; min-width: 0; }
.content { margin-top: 4px; line-height: 1.6; color: var(--ink-2); }
.error { margin-top: 4px; color: var(--cinnabar); line-height: 1.6; }
.meta { gap: 10px; flex-wrap: wrap; margin-top: 6px; }
.link { color: var(--pine); cursor: pointer; }
.trace { margin-top: 8px; padding: 8px 10px; border-radius: var(--r-sm); background: var(--paper-2, #F7F4EC); border: 1px solid var(--line); display: flex; flex-direction: column; gap: 6px; }
.trace-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.channel-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-bottom: 12px; padding: 9px 12px; border-radius: 12px; border: 1px solid var(--line); background: var(--card); font-size: 12.5px; }
.channel-bar.warn { border-color: #E7C6A8; background: var(--amber-soft); color: #8A5A1E; }
.channel-bar.ok { border-color: #CFE0D6; background: var(--jade-soft); color: var(--pine-deep); }
@media (max-width: 860px) {
  .item { flex-direction: column; align-items: stretch; }
  .item > .row { justify-content: flex-end; }
  .item .main .row { flex-wrap: wrap; }
  .seg button { flex: 1 0 auto; }
}
</style>
