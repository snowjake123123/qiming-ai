<template>
  <div class="m-page">
    <template v-if="!active">
      <div class="search-row">
        <input v-model="keyword" class="input" placeholder="搜索家长昵称" />
        <button class="btn btn-sm" :disabled="loading" @click="loadConversations">
          <Icon name="renew" :size="14" />
        </button>
      </div>

      <div v-if="totalUnread" class="unread-summary">
        有 <b>{{ totalUnread }}</b> 条未读家长消息，已按未读优先排序
      </div>

      <div class="m-list" style="margin-top: 10px">
        <button v-for="c in filtered" :key="c.externalUserId + '|' + c.openKfId" class="m-row" @click="openConversation(c)">
          <div class="avatar" :style="{ background: 'var(--pine)' }">{{ (c.nickname || '微').slice(0, 1) }}</div>
          <div class="meta">
            <b>{{ c.nickname }}</b>
            <span class="ellipsis">{{ c.lastMessage || '暂无消息' }}</span>
            <span class="tag" :class="c.leadId ? 'tag-jade' : 'tag-plain'" style="margin-top: 3px">
              {{ c.leadId ? '线索 · ' + c.leadName : '未关联线索' }}
            </span>
          </div>
          <div class="side">
            <span class="small muted">{{ shortTime(c.lastMessageTime) }}</span>
            <span v-if="c.unread" class="unread">{{ c.unread > 99 ? '99+' : c.unread }}</span>
          </div>
        </button>
        <div v-if="!filtered.length" class="empty">
          <b>还没有家长会话</b>家长给客服发消息后会自动出现在这里
        </div>
      </div>
    </template>

    <template v-else>
      <div class="chat-head">
        <button class="btn btn-sm btn-ghost" @click="back">返回</button>
        <div>
          <b class="small">{{ active.nickname }}</b>
          <div class="small muted">{{ active.kfName }}</div>
          <button class="lead-chip" :class="{ bound: active.leadId }"
                  @click="active.leadId ? goLead(active.leadId) : openPicker(active)">
            {{ active.leadId ? '线索：' + active.leadName + ' →' : '未关联线索 · 点击关联' }}
          </button>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-sm" :disabled="analyzing" @click="analyze">
          {{ analyzing ? '分析中…' : 'AI 分析' }}
        </button>
        <button class="btn btn-sm btn-ghost" @click="loadMessages(active, true)">刷新</button>
      </div>

      <div v-if="analysis" class="analysis">
        <div class="row">
          <span class="ai-label">AI 会话分析</span>
          <span class="tag tag-amber">意向 {{ analysis.intentLevel }}</span>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost" @click="analysis = null">收起</button>
        </div>
        <p class="small" style="margin-top: 5px">{{ analysis.summary }}</p>
        <div class="row" style="margin-top: 8px">
          <button v-for="(r, i) in analysis.suggestedReplies || []" :key="i" class="reply-chip" @click="draft = r">
            {{ r }}
          </button>
        </div>
      </div>

      <div ref="scrollBox" class="messages">
        <div v-for="m in messages" :key="m.id" class="msg-row" :class="m.direction === 'OUT' ? 'out' : 'in'">
          <div class="bubble" :class="[m.direction === 'OUT' ? 'bubble-out' : 'bubble-in',
                                        m.mediaPath && m.msgType !== 'voice' ? 'bubble-media' : '']">
            <img v-if="m.msgType === 'image' && m.mediaPath" class="msg-image"
                 :src="api.fileUrl(m.mediaPath)" alt="图片消息" @click="previewUrl = m.mediaPath" />
            <video v-else-if="m.msgType === 'video' && m.mediaPath" class="msg-video"
                   :src="api.fileUrl(m.mediaPath)" controls></video>
            <VoicePlayer v-else-if="m.msgType === 'voice'"
                         :src="voiceSrc(m)" :name="voiceName(m)" />
            <a v-else-if="m.msgType === 'file' && m.mediaPath" class="msg-file"
               :href="api.fileUrl(m.mediaPath)" :download="m.fileName || ''">
              <Icon name="file" :size="15" />
              <span>{{ m.fileName || '文件' }}</span>
            </a>
            <p v-else class="msg-text" v-html="chatHtml(m.content)"></p>
            <span class="msg-time">
              <em v-if="m.autoReply" class="auto-mark">AI 自动</em>
              {{ shortTime(m.sendTime) }}
            </span>
          </div>
        </div>
        <div v-if="!messages.length" class="empty"><b>还没有消息</b>对方发来消息后可在下方直接回复</div>
      </div>

      <div class="composer">
        <button class="btn attach-btn" :disabled="fileSending" title="发送图片或文件" @click="pickFile">
          <Icon name="paperclip" :size="17" />
        </button>
        <button class="btn attach-btn" title="插入表情" @click="emojiOpen = !emojiOpen">😊</button>
        <input ref="fileInput" type="file" hidden
               accept="image/*,video/*,audio/*,.pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.zip,.txt"
               @change="sendFile" />
        <textarea v-model="draft" class="textarea" rows="1" placeholder="输入回复…" @keydown.enter.exact.prevent="send"></textarea>
        <button class="btn btn-primary" :disabled="!draft.trim() || sending" @click="send">
          {{ sending ? '发送中' : '发送' }}
        </button>
        <div v-if="emojiOpen" class="emoji-panel">
          <button v-for="emoji in quickEmojis" :key="emoji" class="emoji-item"
                  @click="insertEmoji(emoji)">{{ emoji }}</button>
        </div>
      </div>
    </template>

    <Teleport to="body">
      <div v-if="previewUrl" class="image-mask" @click="previewUrl = ''">
        <img :src="api.fileUrl(previewUrl)" class="image-preview" alt="查看大图" />
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="pickerOpen" class="picker-mask" @click.self="pickerOpen = false">
        <div class="picker-card">
          <div class="row">
            <b style="color: var(--pine-deep)">关联线索客户</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="pickerOpen = false"><Icon name="close" :size="14" /></button>
          </div>
          <p class="small muted" style="margin-top: 2px">微信客户：{{ pickerConv?.nickname }}</p>
          <div class="row" style="margin-top: 10px">
            <input v-model="leadKeyword" class="input" placeholder="搜索孩子 / 家长 / 手机号" @keyup.enter="loadCandidates" />
            <button class="btn btn-sm" :disabled="candidateLoading" @click="loadCandidates">搜索</button>
          </div>
          <div class="picker-list">
            <button v-for="lead in candidates" :key="lead.id" class="picker-item" @click="bindLead(lead)">
              <b>{{ lead.childName }}</b>
              <span class="small muted">{{ lead.parentName || '未填家长' }} · {{ lead.stageLabel }} · 意向 {{ lead.intentScore || 0 }} 分</span>
            </button>
            <div v-if="!candidateLoading && !candidates.length" class="empty">没有可关联的线索</div>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { chatHtml, QUICK_EMOJIS } from '../../utils/chat'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'
import VoicePlayer from '../../components/VoicePlayer.vue'

const conversations = ref([])
const messages = ref([])
const active = ref(null)
const keyword = ref('')
const draft = ref('')
const analysis = ref(null)
const analyzing = ref(false)
const loading = ref(false)
const sending = ref(false)
const toast = ref('')
const scrollBox = ref(null)
const fileInput = ref(null)
const fileSending = ref(false)
const previewUrl = ref('')
const emojiOpen = ref(false)
const quickEmojis = QUICK_EMOJIS
const router = useRouter()
const pickerOpen = ref(false)
const pickerConv = ref(null)
const leadKeyword = ref('')
const candidates = ref([])
const candidateLoading = ref(false)
let timer = null

const goLead = (id) => router.push({ path: '/m/leads', query: { open: id } })

const openPicker = (conversation) => {
  pickerConv.value = conversation
  leadKeyword.value = ''
  pickerOpen.value = true
  loadCandidates()
}

const loadCandidates = async () => {
  if (!pickerConv.value) return
  candidateLoading.value = true
  try {
    candidates.value = await api.wecomLeadCandidates(pickerConv.value.externalUserId, leadKeyword.value)
  } catch (e) {
    notify(e.message)
  } finally {
    candidateLoading.value = false
  }
}

const bindLead = async (lead) => {
  const conversation = pickerConv.value
  try {
    const result = await api.bindWecomLead(conversation.externalUserId, lead.id)
    notify(result.added ? `已关联「${lead.childName}」，同步 ${result.added} 条聊天` : `已关联「${lead.childName}」`)
    pickerOpen.value = false
    await loadConversations()
    const matched = conversations.value.find((c) => c.externalUserId === conversation.externalUserId)
    if (matched && active.value) {
      active.value = { ...active.value, leadId: matched.leadId, leadName: matched.leadName }
    }
  } catch (e) {
    notify(e.message)
  }
}

const totalUnread = computed(() =>
  conversations.value.reduce((sum, c) => sum + Number(c.unread || 0), 0))

const filtered = computed(() => {
  const kw = keyword.value.trim()
  const list = kw ? conversations.value.filter((c) => (c.nickname || '').includes(kw)) : conversations.value
  return [...list].sort((a, b) => {
    const diff = Number(b.unread || 0) - Number(a.unread || 0)
    if (diff) return diff
    return String(b.lastMessageTime || '').localeCompare(String(a.lastMessageTime || ''))
  })
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const shortTime = (value) => {
  if (!value) return ''
  // 后端返回 ISO 时间，先换成「日期 时间」再截断，页面不再出现 12-14T18:14
  const text = String(value).replace('T', ' ')
  return text.length >= 16 ? text.slice(5, 16) : text
}

// 语音走按消息鉴权的媒体接口：format=wav 让后端把 AMR 转成浏览器可直接播放的 WAV
const voiceSrc = (message) => {
  if (message.id) return api.fileUrl(`/api/wecom/messages/${message.id}/media?format=wav`)
  return message.mediaPath ? api.fileUrl(message.mediaPath) : ''
}

const voiceName = (message) => {
  const name = message.fileName || message.mediaPath || ''
  return /\.(amr|awb)$/i.test(name) ? 'voice.wav' : name
}

const loadConversations = async () => {
  loading.value = true
  try {
    conversations.value = await api.wecomConversations()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const openConversation = async (conversation) => {
  active.value = conversation
  analysis.value = null
  // 首次进入会话直接定位到最新一条消息
  await loadMessages(conversation, true)
  if (conversation.unread) {
    try {
      await api.readWecom(conversation.externalUserId, conversation.openKfId)
      conversation.unread = 0
    } catch (e) { /* 忽略已读失败 */ }
  }
}

// scroll=true 时才滚到底：轮询刷新不能把正在翻历史的用户拽回底部
const loadMessages = async (conversation, scroll = false) => {
  try {
    messages.value = await api.wecomMessages(conversation.externalUserId, conversation.openKfId)
    if (scroll) await scrollBottom()
  } catch (e) {
    notify(e.message)
  }
}

const back = () => {
  active.value = null
  messages.value = []
  analysis.value = null
  loadConversations()
}

const analyze = async () => {
  analyzing.value = true
  try {
    analysis.value = await api.analyzeWecom(active.value.externalUserId, active.value.openKfId)
  } catch (e) {
    notify(e.message)
  } finally {
    analyzing.value = false
  }
}

const send = async () => {
  if (!active.value || !draft.value.trim()) return
  sending.value = true
  try {
    const message = await api.sendWecom({
      externalUserId: active.value.externalUserId,
      openKfId: active.value.openKfId,
      content: draft.value.trim()
    })
    messages.value.push(message)
    draft.value = ''
    await scrollBottom()
  } catch (e) {
    notify(e.message)
  } finally {
    sending.value = false
  }
}

const pickFile = () => fileInput.value?.click()

const sendFile = async (event) => {
  const file = event.target.files?.[0]
  if (!file || !active.value) return
  if (file.size > 20 * 1024 * 1024) {
    notify('文件不能超过 20MB')
    event.target.value = ''
    return
  }
  fileSending.value = true
  try {
    const message = await api.sendWecomMedia(file, active.value.externalUserId, active.value.openKfId)
    messages.value.push(message)
    await scrollBottom()
    notify('已发送')
  } catch (e) {
    notify(e.message)
  } finally {
    fileSending.value = false
    event.target.value = ''
  }
}

// 页面整体由 body 滚动（.messages 没有自己的滚动条），给 scrollTop 赋值是无效的，
// 用 scrollIntoView + 窗口滚动才能保证打开会话就停在最新一条；
// 消息里的图片/视频加载后会继续撑高页面，所以补两次延时滚动兜底
const scrollBottom = async () => {
  await nextTick()
  const box = scrollBox.value
  if (!box) return
  const toBottom = () => {
    const last = box.lastElementChild || box
    if (last.scrollIntoView) last.scrollIntoView({ block: 'end' })
    window.scrollTo(0, document.body.scrollHeight)
  }
  toBottom()
  requestAnimationFrame(toBottom)
  setTimeout(toBottom, 160)
  setTimeout(toBottom, 420)
}

const insertEmoji = (emoji) => {
  draft.value += emoji
  emojiOpen.value = false
}

onMounted(async () => {
  await loadConversations()
  timer = setInterval(async () => {
    try {
      if (active.value) {
        await loadMessages(active.value)
      } else {
        await loadConversations()
      }
    } catch (e) { /* 静默 */ }
  }, 20000)
})

onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
})
</script>

<style scoped>
.unread-summary { margin-top: 9px; background: var(--c-warning-soft); border: 1px solid var(--c-border); color: var(--c-warning); border-radius: var(--r-sm); padding: 8px 11px; font-size: 11.5px; }
.unread-summary b { color: var(--c-warning); }
.search-row { display: flex; gap: 6px; }
.m-row { width: 100%; text-align: left; border: 1px solid var(--line); }
/* 会话行：正文自适应，时间/未读数固定宽度，避免正文被挤成逐字换行 */
.m-row .meta { min-width: 0; overflow: hidden; }
.m-row .meta b { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.side { display: flex; flex-direction: column; align-items: flex-end; gap: 3px; flex: 0 0 auto; max-width: 84px; }
.side .small { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 84px; }
.ellipsis { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; overflow-wrap: anywhere; word-break: break-word; }
.unread { background: var(--cinnabar); color: #fff; font-size: 10px; border-radius: 999px; padding: 0 6px; line-height: 16px; }
.chat-head { display: flex; align-items: center; gap: 8px; padding: 2px 0 10px; }
.lead-chip { border: 1px solid var(--line); background: #fff; border-radius: var(--r-sm); padding: 1px 7px; font-size: 11px; color: var(--ink-3); margin-top: 2px; }
.lead-chip.bound { border-color: #CFE0DA; color: var(--pine); background: var(--pine-soft); }
.picker-mask { position: fixed; inset: 0; background: rgba(10, 16, 12, .5); z-index: 100; display: flex; align-items: flex-end; }
.picker-card { width: 100%; max-height: 76vh; display: flex; flex-direction: column; background: #fff; border-radius: 16px 16px 0 0; padding: 16px; }
.picker-list { margin-top: 10px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
.picker-item { text-align: left; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 11px; background: #fff; display: flex; flex-direction: column; gap: 2px; }
.messages { display: flex; flex-direction: column; gap: 10px; padding: 12px 2px; min-height: calc(100vh - 320px); }
.analysis { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; margin-bottom: 10px; }
.reply-chip { text-align: left; border: 1px dashed var(--line-2); background: #fff; border-radius: 8px; padding: 5px 9px; font-size: 11.5px; color: var(--ink-2); }
.msg-row { display: flex; }
.msg-row.out { justify-content: flex-end; }
.bubble { max-width: 78%; padding: 9px 12px; border-radius: 12px; font-size: 13px; line-height: 1.7; word-break: break-word; }
.bubble-media { padding: 4px; }
.msg-text { white-space: pre-wrap; }
.msg-image { max-width: 200px; width: 100%; border-radius: 8px; display: block; }
.msg-video { max-width: 220px; width: 100%; border-radius: 8px; display: block; }
.msg-file { display: flex; align-items: center; gap: 6px; padding: 5px 2px; word-break: break-all; }
.composer { position: sticky; bottom: 64px; display: flex; gap: 8px; align-items: flex-end; background: var(--paper); padding: 8px 0; }
.composer .textarea { height: 40px; min-height: 40px; max-height: 40px; padding: 7px 10px; line-height: 24px; resize: none; }
.composer .btn { height: 40px; }
.attach-btn { height: 40px; width: 42px; padding: 0; flex: none; }
.emoji-panel { position: absolute; bottom: 58px; left: 0; width: min(300px, 92vw); display: grid; grid-template-columns: repeat(8, 1fr); gap: 2px; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 8px; box-shadow: 0 12px 30px -14px rgba(0, 0, 0, .35); z-index: 10; }
.emoji-item { border: none; background: transparent; font-size: 20px; line-height: 32px; border-radius: 6px; }
.image-mask { position: fixed; inset: 0; background: rgba(10, 16, 12, .8); z-index: 100; display: grid; place-items: center; padding: 18px; }
.image-preview { max-width: 94vw; max-height: 88vh; border-radius: 8px; }
.bubble-in { background: #fff; border: 1px solid var(--line); border-top-left-radius: 4px; }
.bubble-out { background: var(--pine); color: var(--on-dark); border-top-right-radius: 4px; }
.msg-time { display: block; font-size: 10px; opacity: .6; margin-top: 3px; }
.auto-mark { font-style: normal; font-size: 9.5px; background: rgba(255,255,255,.22); border-radius: 4px; padding: 0 4px; margin-right: 4px; }
</style>
