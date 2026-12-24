<template>
  <!-- 移动端两层结构：第一层只做「找人」，第二层只做「这段会话」。
       高度由 MobileLayout 的 flex 分配（路由 meta.fill），页面内部不再用视口减固定像素 -->
  <div class="wecom-page">
    <template v-if="!active">
      <div class="list-head">
        <div class="search-row">
          <input v-model="keyword" class="input" placeholder="搜索家长昵称" />
          <button class="mark-read-btn" :disabled="!totalUnread" aria-label="全部标记为已读" title="全部标记为已读"
                  @click="markAllRead">
            <Icon name="check" :size="15" /> 全部已读
          </button>
          <button class="icon-btn" :disabled="listLoading" aria-label="刷新会话" title="刷新会话" @click="loadConversations()">
            <Icon name="renew" :size="18" />
          </button>
        </div>
        <div v-if="agentOnly" class="scope-hint">{{ scopeHintText }}</div>
        <div v-if="listError && conversations.length" class="inline-error" role="alert">
          <span>会话刷新失败：{{ listError }}</span>
          <button class="link-btn" @click="loadConversations()">重试</button>
        </div>
        <div v-else-if="totalUnread" class="unread-summary">
          有 <b>{{ totalUnread }}</b> 条未读家长消息，已按未读优先排序
        </div>
      </div>

      <div v-if="listLoading && !conversations.length" class="list-scroll" aria-busy="true" aria-label="会话加载中">
        <div class="m-list">
          <div v-for="n in 4" :key="n" class="m-row sk-row">
            <span class="sk-avatar"></span>
            <div class="sk-body">
              <span class="sk-line w60"></span>
              <span class="sk-line w90"></span>
              <span class="sk-line w40"></span>
            </div>
          </div>
        </div>
      </div>

      <div v-else-if="listError && !conversations.length" class="list-scroll">
        <div class="state-box" role="alert">
          <b>会话加载失败</b>
          <span>{{ listError }}</span>
          <button class="btn btn-sm retry-btn" @click="loadConversations()">重试</button>
        </div>
      </div>

      <div v-else ref="listScroll" class="list-scroll">
        <div class="m-list">
          <button v-for="c in filtered" :key="c.externalUserId + '|' + c.openKfId" class="m-row conv-item"
                  :aria-label="`${c.nickname}${c.unread ? '，' + c.unread + ' 条未读' : ''}`"
                  @click="openConversation(c)">
            <div class="avatar" :style="{ background: 'var(--pine)' }">{{ initial(c) }}</div>
            <div class="meta">
              <div class="conv-line">
                <b>{{ c.nickname }}</b>
                <time class="conv-time">{{ shortTime(c.lastMessageTime) }}</time>
              </div>
              <span class="ellipsis">{{ c.lastMessage || '暂无消息' }}</span>
              <em v-if="c.replyStatus === 'PENDING'" class="tag conv-tag tag-amber">待回复</em>
              <em v-else-if="c.replyStatus === 'AI_REPLIED'" class="tag conv-tag tag-plain">AI 已回</em>
              <em v-else-if="c.replyStatus === 'REPLIED'" class="tag conv-tag tag-jade">已回复</em>
              <em v-if="c.platformHandoff && c.handoffStatus === 'QUEUED'" class="tag conv-tag tag-amber">待认领</em>
              <em v-else-if="c.handoffStatus === 'HUMAN'" class="tag conv-tag tag-jade">
                人工接待{{ c.assignedAgentName ? ' · ' + c.assignedAgentName : '' }}
              </em>
              <em v-else-if="c.platformHandoff && c.handoffStatus === 'CLOSED'" class="tag conv-tag tag-plain">人工已结束</em>
              <em class="tag conv-tag tag-plain">{{ kfLabel(c) }}</em>
              <em class="tag conv-tag" :class="c.leadId ? 'tag-jade' : 'tag-plain'">
                {{ c.leadId ? '线索 · ' + c.leadName : '未关联线索' }}
              </em>
            </div>
            <span v-if="c.unread" class="unread">{{ c.unread > 99 ? '99+' : c.unread }}</span>
          </button>
          <div v-if="!filtered.length" class="empty">
            <b>{{ keyword.trim() ? '没有匹配的会话' : '还没有家长会话' }}</b>
            {{ keyword.trim() ? '换个昵称关键词试试' : '家长给客服发消息后会自动出现在这里' }}
          </div>
        </div>
      </div>
    </template>

    <template v-else>
      <header class="chat-bar">
        <button class="icon-btn back" aria-label="返回会话列表" @click="back">
          <Icon name="arrow" :size="19" />
        </button>
        <div class="avatar chat-avatar" :style="{ background: 'var(--pine)' }">{{ initial(active) }}</div>
        <div class="chat-user">
          <b>{{ active.nickname }}</b>
          <span>{{ kfLabel(active) }}</span>
        </div>
        <button class="bar-action" :disabled="analyzing" :aria-label="analyzing ? 'AI 分析中' : 'AI 分析'"
                :title="analyzing ? '分析中…' : 'AI 分析'" @click="analyze">
          <Icon name="spark" :size="15" /> {{ analyzing ? '分析中' : 'AI 分析' }}
        </button>
        <button class="icon-btn" aria-label="刷新消息" title="刷新消息" @click="loadMessages(active, true, true)">
          <Icon name="renew" :size="18" />
        </button>
      </header>

      <div class="chat-sub">
        <button class="lead-chip" :class="{ bound: active.leadId }"
                @click="active.leadId ? goLead(active.leadId) : openPicker(active)">
          {{ active.leadId ? '线索：' + active.leadName + ' →' : '未关联线索 · 点击关联' }}
        </button>
        <span class="spacer"></span>
        <button class="link-btn" @click="openCard">发名片</button>
        <button v-if="active.platformHandoff && activeHandoff === 'AI'" class="link-btn"
                :disabled="handoffBusy" @click="claimHandoff">转人工</button>
      </div>

      <!-- 独立版平台内转人工状态条：AI 暂停，坐席认领 / 结束 / 交回 AI -->
      <div v-if="active.platformHandoff && activeHandoff !== 'AI'" class="m-handoff-bar"
           :class="'hs-' + activeHandoff.toLowerCase()">
        <span class="handoff-text">
          <b>{{ handoffLabel(activeHandoff) }}</b>
          <template v-if="active.assignedAgentName"> · {{ active.assignedAgentName }}</template>
          · AI 已暂停
        </span>
        <span class="spacer"></span>
        <button v-if="canClaimActive" class="btn btn-sm btn-primary" :disabled="handoffBusy" @click="claimHandoff">认领</button>
        <button v-if="activeHandoff === 'HUMAN'" class="btn btn-sm" :disabled="handoffBusy" @click="closeHandoff">结束</button>
        <button class="btn btn-sm" :disabled="handoffBusy" @click="resumeHandoff">交回 AI</button>
      </div>

      <div v-if="analysis" class="analysis">
        <div class="analysis-head">
          <span class="ai-label">AI 会话分析</span>
          <span class="tag tag-amber">意向 {{ analysis.intentLevel }}</span>
          <span class="spacer"></span>
          <button class="icon-btn tiny" aria-label="收起分析" @click="analysis = null">
            <Icon name="close" :size="14" />
          </button>
        </div>
        <p class="small analysis-text">{{ analysis.summary }}</p>
        <div class="reply-list">
          <button v-for="(r, i) in analysis.suggestedReplies || []" :key="i" class="reply-chip" @click="draft = r">
            {{ r }}
          </button>
        </div>
      </div>

      <div v-if="messagesError && messages.length" class="inline-error msg-inline-error" role="alert">
        <span>刷新失败：{{ messagesError }}</span>
        <button class="link-btn" @click="loadMessages(active, true)">重试</button>
      </div>
      <div ref="scrollBox" class="msg-scroll" aria-live="polite" @scroll="onMessagesScroll">
        <template v-if="messagesLoading">
          <div v-for="n in 3" :key="'sk' + n" class="sk-bubble" :class="{ out: n === 2 }">
            <span class="sk-line w70"></span>
            <span class="sk-line w40"></span>
          </div>
        </template>
        <div v-else-if="messagesError && !messages.length" class="state-box" role="alert">
          <b>消息加载失败</b>
          <span>{{ messagesError }}</span>
          <button class="btn btn-sm retry-btn" @click="loadMessages(active, true, true)">重试</button>
        </div>
        <template v-else>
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
              <div v-else-if="m.msgType === 'business_card'" class="msg-card">
                <b><Icon name="work" :size="14" /> 企业微信名片</b>
                <span>{{ (m.content || '').replace(/^企业微信名片\s*·\s*/, '') }}</span>
                <em>点击名片可添加员工企业微信</em>
              </div>
              <p v-else class="msg-text" v-html="chatHtml(m.content)"></p>
              <span class="msg-time">
                <em v-if="m.sendStatus === 'FAILED'" class="auto-mark fail-mark">发送失败</em>
                <em v-else-if="m.sendStatus === 'RECALLED'" class="auto-mark">已撤回</em>
                <em v-if="m.senderName" class="auto-mark">{{ m.senderName }}</em>
                <em v-if="m.autoReply" class="auto-mark">AI 自动</em>
                {{ shortTime(m.sendTime) }}
              </span>
            </div>
          </div>
          <div v-if="!messages.length" class="empty">
            <b>还没有消息</b>对方发来消息后可在下方直接回复
          </div>
        </template>
      </div>

      <div v-if="active && suggestEnabled" class="ai-suggest">
        <div class="ai-suggest-head">
          <span class="ai-label"><Icon name="spark" :size="12" /> AI 建议回复</span>
          <span class="small muted suggest-tip">点击填入可修改</span>
          <span class="spacer"></span>
          <button class="suggest-btn" :disabled="suggestLoading" @click="loadSuggestions(true)">
            {{ suggestLoading ? '生成中…' : (suggestions.length ? '换一换' : '生成建议') }}
          </button>
          <button v-if="suggestions.length > 1" class="suggest-btn" @click="suggestExpanded = !suggestExpanded">
            {{ suggestExpanded ? '收起' : `展开更多（${suggestions.length}）` }}
          </button>
        </div>
        <div v-if="suggestError" class="small muted suggest-err">{{ suggestError }}</div>
        <div v-else-if="suggestions.length" class="ai-suggest-list" :class="{ expanded: suggestExpanded }">
          <button v-for="(s, i) in visibleSuggestions" :key="i" class="suggest-chip" @click="useSuggestion(s)">{{ s }}</button>
        </div>
      </div>

      <div class="composer">
        <button class="icon-btn attach" :disabled="fileSending" aria-label="发送图片或文件" title="发送图片或文件"
                @click="pickFile">
          <Icon name="paperclip" :size="19" />
        </button>
        <button class="icon-btn attach" :aria-expanded="String(emojiOpen)" aria-label="插入表情" title="插入表情"
                @click="emojiOpen = !emojiOpen">😊</button>
        <input ref="fileInput" type="file" hidden
               accept="image/*,video/*,audio/*,.pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.zip,.txt"
               @change="sendFile" />
        <textarea ref="composerInput" v-model="draft" class="textarea chat-input" rows="1"
                  placeholder="输入回复…" @input="autoGrow"
                  @keydown.enter.exact.prevent="send"></textarea>
        <button class="btn btn-primary send" :disabled="!draft.trim() || sending" @click="send">
          {{ sending ? '发送中' : '发送' }}
        </button>
        <div v-if="emojiOpen" class="emoji-panel">
          <button v-for="emoji in quickEmojis" :key="emoji" class="emoji-item"
                  @click="insertEmoji(emoji)">{{ emoji }}</button>
        </div>
      </div>
    </template>

    <Teleport to="body">
      <div v-if="cardOpen" class="picker-mask" @click.self="cardOpen = false">
        <div class="picker-card">
          <div class="row">
            <b style="color: var(--pine-deep)">发送企业微信名片</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="cardOpen = false"><Icon name="close" :size="14" /></button>
          </div>
          <div v-if="cardLoading" class="small muted" style="margin-top: 10px">加载发送条件中…</div>
          <template v-else-if="cardOptions">
            <div class="info-line" style="margin-top: 10px">
              本轮可发额度：剩余 {{ cardOptions.remainingQuota }} / {{ cardOptions.quotaLimit }} 条
              <template v-if="!cardOptions.withinWindow"> · 家长 48 小时内未主动发消息</template>
              <template v-else-if="!cardOptions.cardAvailable"> · 48 小时内已发过名片</template>
            </div>
            <div class="field" style="margin-top: 10px">
              <label>选择员工</label>
              <select v-model="cardStaffId" class="select" @change="onCardStaffChange">
                <option v-for="s in cardOptions.staffOptions" :key="s.id" :value="s.id">
                  {{ s.name }}（{{ s.roleLabel }}）{{ s.wecomUserIdConfigured ? ' · 企微名片' : '' }}{{ s.qrConfigured ? ' · 二维码' : '' }}
                </option>
              </select>
            </div>
            <div v-if="cardOptions.guideText" class="small muted card-guide">{{ cardOptions.guideText }}</div>
            <div v-if="cardOptions.blockReason" class="small card-block">{{ cardOptions.blockReason }}</div>
            <div class="row" style="margin-top: 10px; gap: 8px; flex-wrap: wrap">
              <button class="btn btn-primary" :disabled="cardSending || !cardOptions.canSendAuto" @click="sendCard('AUTO')">
                {{ cardSending ? '发送中…' : (cardOptions.recommendedMode === 'QR' ? '发送二维码' : '发送名片') }}
              </button>
              <button class="btn" :disabled="cardSending || !cardOptions.canSendQr" @click="sendCard('QR')">发二维码</button>
            </div>
          </template>
        </div>
      </div>
    </Teleport>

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
// AI 建议回复：仅本平台聊天界面底部展示，点击只填入输入框，不自动发送
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import { chatHtml, QUICK_EMOJIS } from '../../utils/chat'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'
import VoicePlayer from '../../components/VoicePlayer.vue'

const conversations = ref([])
const messages = ref([])
const active = ref(null)
const keyword = ref('')
const draft = ref('')
const suggestions = ref([])
const suggestLoading = ref(false)
const suggestError = ref('')
const suggestEnabled = ref(true)
// 移动端默认也只展示 1 条最佳建议，避免长建议卡挤占聊天高度
const suggestExpanded = ref(false)
const visibleSuggestions = computed(() => (suggestExpanded.value ? suggestions.value : suggestions.value.slice(0, 1)))
let suggestKey = ''
const auth = useAuthStore()
// 招生顾问与老师都可以作为客服坐席查看并回复会话，口径与电脑端一致
const agentOnly = computed(() => ['SALES', 'TEACHER'].includes(auth.user?.role))
const scopeHintText = computed(() => (auth.user?.role === 'TEACHER'
  ? `我的会话（${conversations.value.length}）· 仅显示分配给我、我带班学员家长及未分配、待认领会话`
  : `我的会话（${conversations.value.length}）· 仅显示我负责的线索/学员及未分配、待认领会话`))
const analysis = ref(null)
const analyzing = ref(false)
const listLoading = ref(false)
const listError = ref('')
const messagesLoading = ref(false)
const messagesError = ref('')
const sending = ref(false)
const toast = ref('')
const scrollBox = ref(null)
const composerInput = ref(null)
const listScroll = ref(null)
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
let savedListScroll = 0
let lastConversation = null
let readChannel = null
// 本轮已推进过的个人水位，避免轮询重复请求；服务端水位才是唯一事实来源
const readMarks = new Map()

const goLead = (id) => {
  // 老师没有线索池菜单，避免点线索跳转后被越权拦截
  if (!['BOSS', 'SALES', 'PLATFORM_ADMIN'].includes(auth.user?.role)) {
    notify('线索池由招生顾问查看，可直接在会话里回复家长')
    return
  }
  router.push({ path: '/m/leads', query: { open: id } })
}

// 客服名可能是内部 id（kf_demo_1 / wm_demo_new），手机上不展示运维字段
const kfLabel = (conversation) => {
  const name = String(conversation?.kfName || '').trim()
  const internal = !name || /^(kf|wm)[_-]/i.test(name) || /(^|[_-])demo([_-]|$)/i.test(name)
  return internal ? '客服会话' : name
}

// 群名常以「【…】」开头，头像取第一个有效字符，避免显示成「【」
const initial = (conversation) => {
  const name = String(conversation?.nickname || '').replace(/^[^\u4e00-\u9fa5A-Za-z0-9]+/, '').trim()
  return (name || '微').slice(0, 1)
}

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
    await loadConversations(true)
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

// 独立版平台内转人工状态
const handoffBusy = ref(false)
const cardOpen = ref(false)
const cardOptions = ref(null)
const cardLoading = ref(false)
const cardSending = ref(false)
const cardStaffId = ref('')
const activeHandoff = computed(() => active.value?.handoffStatus || 'AI')
const canClaimActive = computed(() => {
  if (!active.value || !active.value.platformHandoff) return false
  if (activeHandoff.value === 'HUMAN') return !active.value.assignedAgentId
  return true
})

const handoffLabel = (status) => {
  if (status === 'QUEUED') return '待人工认领'
  if (status === 'HUMAN') return '人工接待中'
  if (status === 'CLOSED') return '人工已结束'
  return 'AI 自动接待'
}

const applyHandoff = (result) => {
  if (!active.value || !result) return
  const patch = {}
  ;['handoffStatus', 'handoffServicerUserId', 'assignedAgentId', 'assignedAgentName', 'handoffAt',
    'claimedAt', 'handoffNote', 'replyStatus'].forEach((key) => {
    if (result[key] !== undefined) patch[key] = result[key]
  })
  Object.assign(active.value, patch)
  const matched = conversations.value.find((c) => c.externalUserId === active.value.externalUserId
    && (c.openKfId || '') === (active.value.openKfId || ''))
  if (matched) Object.assign(matched, patch)
}

const handoffPayload = () => ({ openKfId: active.value?.openKfId || '' })

const claimHandoff = async () => {
  if (!active.value || handoffBusy.value) return
  handoffBusy.value = true
  try {
    applyHandoff(await api.wecomHandoffClaim(active.value.externalUserId, handoffPayload()))
    notify('已接管会话，AI 自动回复已暂停')
  } catch (e) {
    notify(e.message)
  } finally {
    handoffBusy.value = false
  }
}

const closeHandoff = async () => {
  if (!active.value || handoffBusy.value) return
  handoffBusy.value = true
  try {
    applyHandoff(await api.wecomHandoffClose(active.value.externalUserId, handoffPayload()))
    notify('已结束人工接待')
  } catch (e) {
    notify(e.message)
  } finally {
    handoffBusy.value = false
  }
}

const loadCardOptions = async (staffId) => {
  if (!active.value) return
  const params = { openKfId: active.value.openKfId || '' }
  if (staffId) params.staffId = staffId
  const data = await api.wecomCardOptions(active.value.externalUserId, params)
  cardOptions.value = data
  cardStaffId.value = data?.staff?.id || staffId || ''
}

const openCard = async () => {
  if (!active.value) return
  cardOpen.value = true
  cardOptions.value = null
  cardStaffId.value = ''
  cardLoading.value = true
  try {
    await loadCardOptions()
  } catch (e) {
    notify(e.message)
    cardOpen.value = false
  } finally {
    cardLoading.value = false
  }
}

const onCardStaffChange = async () => {
  try {
    await loadCardOptions(cardStaffId.value)
  } catch (e) {
    notify(e.message)
  }
}

const sendCard = async (mode) => {
  if (!active.value || cardSending.value) return
  cardSending.value = true
  try {
    const result = await api.sendWecomBusinessCard(active.value.externalUserId, {
      openKfId: active.value.openKfId || '',
      staffId: cardStaffId.value || null,
      mode
    })
    notify(result?.message || (result?.mode === 'QR' ? '已发送员工二维码' : '已发送企业微信名片'))
    cardOpen.value = false
    await loadMessages(active.value, true, true)
    await loadConversations(true)
  } catch (e) {
    notify(e.message)
  } finally {
    cardSending.value = false
  }
}

const resumeHandoff = async () => {
  if (!active.value || handoffBusy.value) return
  handoffBusy.value = true
  try {
    applyHandoff(await api.wecomHandoffResume(active.value.externalUserId, handoffPayload()))
    notify('已交回 AI 自动接待')
  } catch (e) {
    notify(e.message)
  } finally {
    handoffBusy.value = false
  }
}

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

// silent=true 用于轮询/返回刷新：不显示整页骨架，也不把后台失败提示成业务为空
const loadConversations = async (silent = false) => {
  if (!silent) {
    listLoading.value = true
    listError.value = ''
  }
  try {
    conversations.value = await api.wecomConversations()
    // 同步当前会话的转人工状态 / 已回复状态，另一坐席认领或 AI 转人工后能及时反映
    if (active.value) {
      const matched = conversations.value.find((c) => c.externalUserId === active.value.externalUserId
        && (c.openKfId || '') === (active.value.openKfId || ''))
      if (matched) {
        ;['platformHandoff', 'handoffStatus', 'handoffServicerUserId', 'assignedAgentId', 'assignedAgentName',
          'handoffAt', 'claimedAt', 'handoffNote', 'replyStatus', 'mode'].forEach((key) => {
          if (matched[key] !== undefined) active.value[key] = matched[key]
        })
      }
    }
  } catch (e) {
    if (!silent) listError.value = e.message || '网络异常，请稍后重试'
  } finally {
    if (!silent) listLoading.value = false
  }
}

const openConversation = async (conversation) => {
  savedListScroll = listScroll.value ? listScroll.value.scrollTop : 0
  lastConversation = conversation
  active.value = conversation
  messages.value = []
  analysis.value = null
  suggestions.value = []
  suggestExpanded.value = false
  suggestError.value = ''
  suggestKey = ''
  emojiOpen.value = false
  messagesError.value = ''
  // 进入会话层压入一条历史：安卓返回先回列表，而不是直接离开站点
  if (!window.history.state?.wecomChat) {
    window.history.pushState({ ...(window.history.state || {}), wecomChat: true }, '')
  }
  await loadMessages(conversation, true, true)
  await maybeMarkRead()
  loadSuggestions()
}

const suggestionKey = () => {
  if (!active.value) return ''
  const last = messages.value[messages.value.length - 1]
  return `${active.value.externalUserId}|${active.value.openKfId || ''}|${last?.id || 0}`
}

const loadSuggestions = async (force = false) => {
  if (!active.value || !suggestEnabled.value) return
  const key = suggestionKey()
  if (!force && key === suggestKey && suggestions.value.length) return
  suggestLoading.value = true
  suggestError.value = ''
  try {
    const res = await api.wecomAiSuggestions(active.value.externalUserId, { openKfId: active.value.openKfId })
    if (res?.enabled === false) {
      suggestEnabled.value = false
      suggestions.value = []
      return
    }
    suggestions.value = res?.suggestions || []
    suggestExpanded.value = false
    suggestKey = key
  } catch (e) {
    suggestions.value = []
    suggestExpanded.value = false
    suggestError.value = e.message || 'AI 建议生成失败'
  } finally {
    suggestLoading.value = false
  }
}

const useSuggestion = (text) => {
  draft.value = text
  nextTick(() => {
    const el = composerInput.value
    if (el) {
      el.focus()
      el.setSelectionRange?.(el.value.length, el.value.length)
    }
  })
}

// 同一客户可能对应多个客服会话：传了 openKfId 就只更新对应客服会话
const applyUnread = (externalUserId, unread, total, openKfId) => {
  conversations.value.forEach((c) => {
    if (c.externalUserId === externalUserId && (!openKfId || c.openKfId === openKfId)) c.unread = unread
  })
  if (active.value && active.value.externalUserId === externalUserId
      && (!openKfId || active.value.openKfId === openKfId)) {
    active.value.unread = unread
  }
  window.dispatchEvent(new Event('qm-badges-refresh'))
  if (typeof total === 'number') {
    window.dispatchEvent(new CustomEvent('qm-wecom-unread', { detail: total }))
  }
}

const latestMessageId = () => messages.value.reduce((max, m) => Math.max(max, Number(m.id) || 0), 0)

// 只有滚动条在底部才算看到最新消息，上翻历史不推进水位
const isAtBottom = () => {
  const el = scrollBox.value
  if (!el) return true
  return el.scrollHeight - el.scrollTop - el.clientHeight <= 12
}

const canAutoRead = () => document.visibilityState === 'visible' && document.hasFocus()

const maybeMarkRead = async () => {
  if (!active.value) return
  if (!canAutoRead() || !isAtBottom()) return
  const externalUserId = active.value.externalUserId
  const openKfId = active.value.openKfId || ''
  const newest = latestMessageId()
  if (!newest) return
  if ((readMarks.get(externalUserId) || 0) >= newest) return
  try {
    const result = await api.readWecom(externalUserId, newest, openKfId)
    readMarks.set(externalUserId, newest)
    applyUnread(externalUserId, result?.unread ?? 0, result?.total, openKfId)
    readChannel?.postMessage({
      type: 'read',
      externalUserId,
      openKfId,
      unread: result?.unread ?? 0,
      total: result?.total
    })
  } catch (e) { /* 已读失败不打断聊天 */ }
}

const markAllRead = async () => {
  try {
    const result = await api.wecomReadAll()
    conversations.value.forEach((c) => { c.unread = 0 })
    if (active.value) active.value.unread = 0
    window.dispatchEvent(new Event('qm-badges-refresh'))
    window.dispatchEvent(new CustomEvent('qm-wecom-unread', { detail: result?.total ?? 0 }))
    readChannel?.postMessage({ type: 'read-all', total: result?.total ?? 0 })
    notify('已全部标记为已读')
  } catch (e) {
    notify(e.message)
  }
}

const onMessagesScroll = () => {
  if (isAtBottom()) maybeMarkRead()
}

// scroll=true 时才滚到底：轮询刷新不能把正在翻历史的用户拽回底部；
// 原本就在底部时保持贴底，避免新消息进来后还要手动滑
const loadMessages = async (conversation, scroll = false, showLoading = false) => {
  const initial = showLoading && !messages.value.length
  if (initial) messagesLoading.value = true
  // 已有消息时刷新失败只显示顶部错误条，不能把旧消息替换成错误卡片
  messagesError.value = ''
  const stick = scroll || isAtBottom()
  try {
    messages.value = await api.wecomMessages(conversation.externalUserId, conversation.openKfId)
    if (suggestKey && suggestionKey() !== suggestKey) {
      suggestions.value = []
      suggestExpanded.value = false
      suggestKey = ''
    }
    if (stick) await scrollBottom()
  } catch (e) {
    messagesError.value = e.message || '网络异常，请稍后重试'
  } finally {
    if (initial) messagesLoading.value = false
  }
}

const closeConversation = () => {
  active.value = null
  messages.value = []
  suggestions.value = []
  suggestError.value = ''
  suggestKey = ''
  analysis.value = null
  emojiOpen.value = false
  messagesError.value = ''
  messagesLoading.value = false
  loadConversations(true)
  // 返回列表时保留原滚动位置，不把用户拉回顶部
  nextTick(() => {
    if (listScroll.value) listScroll.value.scrollTop = savedListScroll
  })
}

const onPopState = () => {
  // 前进回到会话历史时恢复会话层；后退回列表时关闭会话层
  if (window.history.state?.wecomChat) {
    if (!active.value && lastConversation) {
      active.value = lastConversation
      messagesError.value = ''
      loadMessages(lastConversation, true, true)
    }
    return
  }
  if (active.value) closeConversation()
}

const back = () => {
  // 有会话历史时先走浏览器返回，让页面层级与历史栈一致；异常情况下兜底直接关层
  if (window.history.state?.wecomChat) {
    window.history.back()
    setTimeout(() => {
      if (active.value) closeConversation()
    }, 250)
    return
  }
  closeConversation()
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
  const content = draft.value.trim()
  sending.value = true
  try {
    // 发送前风险词预检：命中拦截词直接不发
    try {
      const check = await api.qualityPrecheck(content)
      if (check?.blocked) {
        notify(check.message || '消息包含风险词，请调整表述后再发送')
        return
      }
      if (check?.warnWords?.length) {
        notify(check.message)
      }
    } catch (e) {
      // 预检异常不阻断发送，后端发送时还会再校验一次
    }
    const message = await api.sendWecom({
      externalUserId: active.value.externalUserId,
      openKfId: active.value.openKfId,
      content
    })
    messages.value.push(message)
    draft.value = ''
    suggestions.value = []
    suggestExpanded.value = false
    suggestKey = ''
    resetComposer()
    await scrollBottom()
    await maybeMarkRead()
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
    await maybeMarkRead()
    notify('已发送')
  } catch (e) {
    notify(e.message)
  } finally {
    fileSending.value = false
    event.target.value = ''
  }
}

// 消息区自己滚动，滚动的是 .msg-scroll 而不是整个页面
const scrollBottom = async () => {
  await nextTick()
  const box = scrollBox.value
  if (!box) return
  const toBottom = () => { box.scrollTop = box.scrollHeight }
  toBottom()
  requestAnimationFrame(toBottom)
  setTimeout(toBottom, 160)
  setTimeout(toBottom, 420)
}

// 全局 [data-theme] .textarea 的 min-height:88px!important 会压过普通 scoped 高度，
// 这里用更高权重 + CSS 变量控制实际高度：默认 44，输入多行最多 96
const autoGrow = (event) => {
  const el = event.target
  el.style.setProperty('--chat-input-h', '44px')
  const next = Math.min(Math.max(el.scrollHeight, 44), 96)
  el.style.setProperty('--chat-input-h', `${next}px`)
}

const resetComposer = () => {
  if (composerInput.value) composerInput.value.style.setProperty('--chat-input-h', '44px')
}

const insertEmoji = (emoji) => {
  draft.value += emoji
  emojiOpen.value = false
}

onMounted(async () => {
  await loadConversations()
  window.addEventListener('popstate', onPopState)
  timer = setInterval(async () => {
    try {
      // 会话中也刷新一次列表，保证转人工状态（待认领 / 人工接待 / 已结束）及时更新
      await loadConversations(true)
      if (active.value) {
        await loadMessages(active.value)
        await maybeMarkRead()
      }
    } catch (e) { /* 静默 */ }
  }, 20000)
  // 跨标签页 / 跨窗口同步已读
  if (typeof BroadcastChannel !== 'undefined') {
    readChannel = new BroadcastChannel('qm-wecom-read')
    readChannel.onmessage = (event) => {
      const data = event.data || {}
      if (data.type === 'read') {
        applyUnread(data.externalUserId, data.unread, data.total, data.openKfId)
      } else if (data.type === 'read-all') {
        conversations.value.forEach((c) => { c.unread = 0 })
        if (active.value) active.value.unread = 0
        window.dispatchEvent(new Event('qm-badges-refresh'))
      }
    }
  }
  document.addEventListener('visibilitychange', onVisibilityRefresh)
  window.addEventListener('focus', onVisibilityRefresh)
})

// 聚焦 / 切回前台：拉一次最新数据并补一次自动已读
const onVisibilityRefresh = async () => {
  if (document.visibilityState !== 'visible') return
  try {
    await loadConversations(true)
    if (active.value) {
      await loadMessages(active.value)
      await maybeMarkRead()
    }
  } catch (e) { /* 静默 */ }
}

onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
  if (readChannel) readChannel.close()
  document.removeEventListener('visibilitychange', onVisibilityRefresh)
  window.removeEventListener('focus', onVisibilityRefresh)
  window.removeEventListener('popstate', onPopState)
})
</script>

<style scoped>
/* 高度由 .m-fill 的 flex 分配：这里只负责占满剩余空间，不做任何「视口减像素」计算 */
.wecom-page {
  flex: 1;
  min-height: 0;
  width: 100%;
  max-width: 560px;
  margin: 0 auto;
  padding: 10px 16px 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.list-head { flex: none; }
.search-row { display: flex; gap: 6px; align-items: center; }
.search-row .input { flex: 1; min-width: 0; height: 42px; }
.mark-read-btn { flex: none; height: 42px; padding: 0 10px; display: inline-flex; align-items: center; gap: 4px; border: 1px solid var(--line); border-radius: 999px; background: var(--card); color: var(--ink-2); font-size: 12px; white-space: nowrap; cursor: pointer; }
.mark-read-btn:disabled { opacity: .45; cursor: not-allowed; }
.scope-hint { margin-top: 8px; padding: 6px 10px; border-radius: 8px; background: var(--card); border: 1px dashed var(--line-2); font-size: 11px; line-height: 1.5; color: var(--ink-3); }
.list-scroll { flex: 1; min-height: 0; overflow-y: auto; overscroll-behavior: contain; padding: 10px 0 12px; }
.list-scroll .m-list { padding-bottom: 4px; }
.conv-item { position: relative; width: 100%; text-align: left; align-items: flex-start; min-height: 68px; }
.conv-item .meta { min-width: 0; }
.conv-line { display: flex; align-items: baseline; gap: 8px; }
.conv-line b {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.conv-time { flex: none; font-size: 10.5px; color: var(--ink-3); font-variant-numeric: tabular-nums; }
.ellipsis { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; overflow-wrap: anywhere; word-break: break-word; }
.conv-tag { display: block; width: fit-content; max-width: 100%; overflow: hidden; text-overflow: ellipsis; margin-top: 5px; }
.unread { flex: none; align-self: center; background: var(--cinnabar); color: #fff; font-size: 10px; border-radius: 999px; padding: 0 6px; line-height: 17px; }
.unread-summary { margin-top: 9px; background: var(--c-warning-soft); border: 1px solid var(--c-border); color: var(--c-warning); border-radius: var(--r-sm); padding: 8px 11px; font-size: 11.5px; }
.unread-summary b { color: var(--c-warning); }
.inline-error { margin-top: 8px; display: flex; align-items: center; gap: 8px; padding: 4px 4px 4px 10px; border: 1px solid var(--c-danger); background: var(--c-danger-soft); color: var(--c-danger); border-radius: var(--r-sm); font-size: 11.5px; }
.msg-inline-error { margin: 0 0 8px; flex: none; }
.inline-error span { flex: 1; min-width: 0; }
.link-btn { border: 0; background: none; color: var(--c-danger); font-size: 11.5px; font-weight: 600; padding: 0 6px; min-height: 44px; min-width: 44px; }

.chat-bar { flex: none; display: flex; align-items: center; gap: 8px; padding: 2px 0 8px; }
.bar-action { flex: none; height: 40px; padding: 0 10px; display: inline-flex; align-items: center; gap: 4px; border: 1px solid var(--line); border-radius: 999px; background: var(--card); color: var(--pine-deep); font-size: 12px; white-space: nowrap; cursor: pointer; }
.bar-action:disabled { opacity: .6; cursor: not-allowed; }
.chat-avatar { width: 36px; height: 36px; }
.chat-user { flex: 1; min-width: 0; }
.chat-user b { display: block; font-size: 14px; color: var(--ink); overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.chat-user span { display: block; font-size: 11px; color: var(--ink-3); margin-top: 1px; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.icon-btn { width: 44px; height: 44px; flex: none; padding: 0; display: grid; place-items: center; border: 1px solid var(--line); border-radius: 50%; background: var(--card); color: var(--ink-2); font-size: 18px; line-height: 1; cursor: pointer; touch-action: manipulation; }
.icon-btn:disabled { opacity: .5; cursor: not-allowed; }
.icon-btn.back :deep(svg) { transform: rotate(180deg); }
.icon-btn.tiny { width: 44px; height: 44px; border-radius: 50%; }
.chat-sub { flex: none; display: flex; padding-bottom: 8px; }
.lead-chip { position: relative; min-height: 32px; display: inline-flex; align-items: center; max-width: 100%; border: 1px solid var(--line); background: var(--card); border-radius: var(--r-sm); padding: 5px 10px; font-size: 11px; color: var(--ink-3); overflow: hidden; white-space: nowrap; text-overflow: ellipsis; touch-action: manipulation; }
/* 视觉高度 32，命中区补到 44，避免小 chip 难点 */
.lead-chip::after { content: ''; position: absolute; left: 0; right: 0; top: 50%; height: 44px; transform: translateY(-50%); }
.lead-chip.bound { border-color: var(--pine-soft); color: var(--pine); background: var(--pine-soft); }
.m-handoff-bar { flex: none; display: flex; align-items: center; gap: 6px; flex-wrap: wrap; padding: 7px 10px; border-radius: 10px; background: #FFF7E8; border: 1px solid #F3D9A4; color: #7A4B00; margin-bottom: 8px; }
.m-handoff-bar.hs-human { background: #EEF7F1; border-color: #BFE3CC; color: #1E5E3A; }
.m-handoff-bar.hs-closed { background: #F4F4F2; border-color: var(--line); color: var(--ink-2); }
.m-handoff-bar .handoff-text { font-size: 11.5px; line-height: 1.4; }
.m-handoff-bar .btn-sm { height: 30px; min-height: 30px; padding: 0 10px; font-size: 11.5px; }

.analysis { flex: none; max-height: 30%; overflow-y: auto; background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; margin-bottom: 8px; }
.analysis-head { display: flex; align-items: center; gap: 6px; }
.analysis-text { margin: 5px 0 0; line-height: 1.6; }
.reply-list { display: flex; flex-direction: column; gap: 6px; margin-top: 8px; }
.reply-chip { text-align: left; border: 1px dashed var(--line-2); background: var(--card); border-radius: 8px; padding: 6px 9px; font-size: 11.5px; color: var(--ink-2); }
.ai-suggest { flex: none; padding: 6px 2px 0; border-top: 1px dashed var(--line-2); background: var(--paper); }
.ai-suggest-head { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; }
.ai-suggest-head .ai-label { display: inline-flex; align-items: center; gap: 3px; font-size: 11px; }
.suggest-tip { flex: 1; min-width: 0; font-size: 10px; line-height: 1.35; }
.suggest-btn { border: 0; background: none; color: var(--pine); font-size: 11px; padding: 4px 2px; white-space: nowrap; min-height: 28px; cursor: pointer; }
.suggest-btn:disabled { opacity: .55; }
.suggest-err { padding: 4px 0 2px; font-size: 10.5px; color: var(--cinnabar); }
.ai-suggest-list { display: flex; flex-direction: column; gap: 5px; padding: 5px 0 3px; }
.suggest-chip { text-align: left; border: 1px solid #CFE0D3; background: var(--card); border-radius: 9px; padding: 7px 9px; font-size: 11.5px; line-height: 1.45; color: var(--ink-2); }
.suggest-chip:active { border-color: var(--pine); color: var(--pine); background: var(--pine-soft); }

.msg-scroll { flex: 1; min-height: 0; overflow-y: auto; overscroll-behavior: contain; display: flex; flex-direction: column; gap: 10px; padding: 2px 0 12px; }
.msg-row { display: flex; }
.msg-row.out { justify-content: flex-end; }
.bubble { max-width: 80%; padding: 9px 12px; border-radius: 12px; font-size: 13px; line-height: 1.7; word-break: break-word; }
.bubble-media { padding: 4px; }
.msg-text { white-space: pre-wrap; margin: 0; }
.msg-image { max-width: 200px; width: 100%; border-radius: 8px; display: block; }
.msg-video { max-width: 220px; width: 100%; border-radius: 8px; display: block; }
.msg-file { display: flex; align-items: center; gap: 6px; padding: 5px 2px; word-break: break-all; }
.bubble-in { background: var(--card); border: 1px solid var(--line); border-top-left-radius: 4px; }
.bubble-out { background: var(--pine); color: var(--on-dark); border-top-right-radius: 4px; }
.msg-time { display: block; font-size: 10px; opacity: .6; margin-top: 3px; }
.auto-mark { font-style: normal; font-size: 9.5px; background: rgba(255,255,255,.22); border-radius: 4px; padding: 0 4px; margin-right: 4px; }
.auto-mark.fail-mark { color: var(--cinnabar); }
.msg-card { display: flex; flex-direction: column; gap: 2px; padding: 8px 10px; border-radius: 8px; background: rgba(255,255,255,.16); }
.msg-card b { display: inline-flex; align-items: center; gap: 5px; font-size: 13px; }
.msg-card span { font-size: 12.5px; }
.msg-card em { font-style: normal; font-size: 10.5px; opacity: .72; }
.card-guide { margin-top: 8px; padding: 8px 10px; border-radius: 8px; background: var(--paper); border: 1px dashed var(--line-2); line-height: 1.5; }
.card-block { margin-top: 8px; color: #A15C00; line-height: 1.5; }

.composer { flex: none; position: relative; display: flex; gap: 6px; align-items: flex-end; padding: 6px 0 8px; border-top: 1px solid var(--line); background: var(--paper); }
.composer .icon-btn { width: 44px; height: 44px; }
/* 不受全局 [data-theme] .textarea{min-height:88px!important} 影响：一行 44，多行最高 96 */
.composer .chat-input {
  flex: 1;
  min-width: 0;
  height: var(--chat-input-h, 44px) !important;
  min-height: 44px !important;
  max-height: 96px !important;
  padding: 10px 12px !important;
  line-height: 22px !important;
  resize: none !important;
  overflow-y: auto;
}
.composer .send { flex: none; height: 44px !important; min-height: 44px; padding: 0 14px; }
/* 表情面板贴 composer 上沿，不按固定输入框高度算，避免遮挡 */
.emoji-panel {
  position: absolute;
  bottom: calc(100% + 6px);
  left: 0;
  width: min(300px, calc(100vw - 32px));
  max-height: 40vh;
  overflow-y: auto;
  display: grid;
  grid-template-columns: repeat(8, 1fr);
  gap: 2px;
  background: var(--card);
  border: 1px solid var(--line);
  border-radius: 12px;
  padding: 8px;
  box-shadow: 0 12px 30px -14px rgba(0, 0, 0, .35);
  z-index: 10;
}
.emoji-item { border: none; background: transparent; font-size: 20px; line-height: 32px; border-radius: 6px; }

.state-box { margin: 18px 0; padding: 22px 16px; display: flex; flex-direction: column; align-items: center; gap: 8px; text-align: center; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); color: var(--ink-3); }
.state-box b { font-size: 14px; color: var(--ink); }
.state-box span { font-size: 12px; line-height: 1.6; }
.retry-btn { min-height: 44px; margin-top: 4px; }
.sk-row { align-items: flex-start; }
.sk-avatar { width: 34px; height: 34px; border-radius: var(--r-sm); background: var(--c-surface-3); flex: none; animation: skPulse 1.2s ease-in-out infinite; }
.sk-body { flex: 1; display: flex; flex-direction: column; gap: 8px; }
.sk-line { display: block; height: 11px; border-radius: 6px; background: var(--c-surface-3); animation: skPulse 1.2s ease-in-out infinite; }
.sk-line.w40 { width: 40%; }
.sk-line.w60 { width: 60%; }
.sk-line.w70 { width: 70%; }
.sk-line.w90 { width: 90%; }
.sk-bubble { align-self: flex-start; width: 66%; padding: 10px 12px; display: flex; flex-direction: column; gap: 8px; background: var(--card); border: 1px solid var(--line); border-radius: 12px; border-top-left-radius: 4px; }
.sk-bubble.out { align-self: flex-end; border-top-left-radius: 12px; border-top-right-radius: 4px; }
@keyframes skPulse { 0%, 100% { opacity: .45; } 50% { opacity: .9; } }
@media (prefers-reduced-motion: reduce) {
  .sk-avatar, .sk-line { animation: none; }
}

.picker-mask { position: fixed; inset: 0; background: rgba(10, 16, 12, .5); z-index: 100; display: flex; align-items: flex-end; }
.picker-card { width: 100%; max-height: 76vh; display: flex; flex-direction: column; background: var(--card); border-radius: 16px 16px 0 0; padding: 16px; }
.picker-list { margin-top: 10px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
.picker-item { text-align: left; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 11px; background: var(--card); display: flex; flex-direction: column; gap: 2px; }
.image-mask { position: fixed; inset: 0; background: rgba(10, 16, 12, .8); z-index: 100; display: grid; place-items: center; padding: 18px; }
.image-preview { max-width: 94vw; max-height: 88vh; border-radius: 8px; }
</style>
