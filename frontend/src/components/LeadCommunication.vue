<template>
  <Drawer :open="open" :title="lead ? lead.childName + ' · 沟通记录' : '沟通记录'" width="640px" @close="close">
    <div v-if="lead" class="stack">
      <div class="card flat pad-sm bind-bar">
        <template v-if="data.bound">
          <span class="tag tag-jade">已绑定微信客服会话</span>
          <b class="bind-name">{{ data.nickname }}</b>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="syncing" @click="sync()">
            {{ syncing ? '同步中…' : '同步企微聊天' }}
          </button>
          <button class="btn btn-sm btn-ghost" @click="confirmUnbind = true">解绑</button>
        </template>
        <template v-else>
          <span class="tag tag-amber">未绑定微信客服会话</span>
          <span class="small muted">绑定后可同步企微客服聊天、AI 回复也能直接发到家长微信</span>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-pine" @click="openBind">绑定微信客服会话</button>
        </template>
      </div>

      <div v-if="confirmUnbind" class="card flat pad-sm unbind-bar">
        <span class="small">解绑后不会删除已有沟通记录，只是不再同步新的聊天。</span>
        <span class="spacer"></span>
        <button class="btn btn-sm" @click="confirmUnbind = false">取消</button>
        <button class="btn btn-sm btn-danger" @click="unbind">确认解绑</button>
      </div>

      <div class="comm-head">
        <b>沟通时间线</b>
        <span class="small muted">{{ data.items?.length || 0 }} 条 · 聊天 {{ data.chatCount || 0 }} 条</span>
        <span class="spacer"></span>
        <button class="btn btn-sm btn-ghost" :disabled="loading" @click="load">刷新</button>
      </div>

      <div class="comm-timeline">
        <div v-for="item in data.items" :key="item.id" class="comm-item" :class="'dir-' + item.direction">
          <div class="comm-meta">
            <span class="tag" :class="tagOf(item)">{{ item.directionLabel }}</span>
            <span class="small muted">{{ item.channelLabel }} · {{ item.sourceLabel }}</span>
            <span class="spacer"></span>
            <span class="small muted">{{ timeText(item.happenedAt) }}</span>
            <button v-if="item.source !== 'CHAT_SYNC'" class="btn btn-sm btn-ghost danger del-btn"
                    @click="confirmDeleteId = confirmDeleteId === item.id ? null : item.id">删除</button>
          </div>
          <p class="comm-text">{{ item.content }}</p>
          <div v-if="item.createdByName" class="small muted">记录人：{{ item.createdByName }}</div>
          <div v-if="confirmDeleteId === item.id" class="row" style="margin-top: 6px">
            <span class="small muted">删除这条记录？</span>
            <span class="spacer"></span>
            <button class="btn btn-sm" @click="confirmDeleteId = null">取消</button>
            <button class="btn btn-sm btn-danger" @click="removeRecord(item)">确认删除</button>
          </div>
        </div>
        <div v-if="!loading && !(data.items || []).length" class="empty">
          <b>还没有沟通记录</b>{{ data.bound ? '打开时已自动同步，也可点上方「同步企微聊天」重试' : '先绑定微信客服会话，或手动补录一条沟通' }}
        </div>
        <div v-if="loading" class="empty">加载中…</div>
      </div>

      <div class="card flat pad-sm">
        <b style="font-size: 15px">补录沟通</b>
        <div class="small muted" style="margin: 4px 0 8px">电话、面谈、家长会等线下沟通都可以记在这里，后续画像和 AI 分析会一起参考</div>
        <textarea v-model="note.content" class="input note-input" rows="3" placeholder="如：电话沟通 8 分钟，家长关心上课时间，约周六上午到店试听"></textarea>
        <div class="row" style="margin-top: 8px">
          <select v-model="note.channel" class="select" style="width: 140px">
            <option value="MANUAL">手动记录</option>
            <option value="PHONE">电话</option>
            <option value="VISIT">到店面谈</option>
          </select>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-primary" :disabled="noteSaving || !note.content.trim()" @click="saveNote">
            {{ noteSaving ? '保存中…' : '保存记录' }}
          </button>
        </div>
      </div>

      <div class="card flat pad-sm ai-panel">
        <div class="row">
          <b style="font-size: 15px">AI 回复建议</b>
          <span v-if="suggestion" class="tag" :class="suggestion.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">
            {{ suggestion.source === 'MODEL' ? '模型生成' : '规则生成' }}
          </span>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="suggestLoading" @click="generate">
            {{ suggestLoading ? '生成中…' : suggestion ? '重新生成' : '生成回复建议' }}
          </button>
        </div>
        <p v-if="suggestion?.summary" class="small muted" style="margin-top: 8px">{{ suggestion.summary }}</p>
        <textarea v-model="reply" class="input note-input" rows="4" style="margin-top: 8px"
                  placeholder="点「生成回复建议」后可直接修改，再一键发到家长微信"></textarea>
        <div v-if="suggestion?.tips?.length" class="tips">
          <span v-for="(tip, i) in suggestion.tips" :key="i">{{ tip }}</span>
        </div>
        <div class="row" style="margin-top: 10px">
          <span class="small muted">发送渠道：企业微信客服消息</span>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-pine" :disabled="sending || !reply.trim() || !data.bound" @click="sendReply">
            {{ sending ? '发送中…' : '一键发送给家长' }}
          </button>
        </div>
        <div v-if="!data.bound" class="small muted" style="margin-top: 6px">绑定微信客服会话后才能直接发送</div>
      </div>
    </div>

    <Toast :text="toast" />
  </Drawer>

  <Teleport to="body">
    <div v-if="bindOpen" class="bind-mask" @click.self="bindOpen = false">
      <div class="bind-card">
        <div class="row">
          <h3 style="font-size: 16px; color: var(--pine-deep)">绑定微信客服会话</h3>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost" @click="bindOpen = false"><Icon name="close" :size="14" /></button>
        </div>
        <div class="row" style="margin-top: 10px">
          <input v-model="bindKeyword" class="input" placeholder="搜索微信昵称或 external_userid" @keyup.enter="loadCandidates" />
          <button class="btn btn-sm" :disabled="candidateLoading" @click="loadCandidates">搜索</button>
        </div>
        <div class="candidate-list">
          <button v-for="c in candidates" :key="c.externalUserId" class="candidate" :disabled="!!c.leadId && c.leadId !== lead?.id" @click="bind(c)">
            <div class="row">
              <b>{{ c.nickname }}</b>
              <span class="spacer"></span>
              <span v-if="c.leadId && c.leadId !== lead?.id" class="tag tag-plain">已绑定 {{ c.leadName }}</span>
              <span v-else class="tag tag-jade">可绑定</span>
            </div>
            <div class="small muted">{{ c.lastMessage || '暂无消息' }} · {{ timeText(c.lastMessageTime) }}</div>
          </button>
          <div v-if="!candidateLoading && !candidates.length" class="empty">没有匹配的微信客服会话，请先在微信客服会话里同步消息</div>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup>
import { reactive, ref, watch } from 'vue'
import { api } from '../api'
import Drawer from './Drawer.vue'
import Icon from './Icon.vue'
import Toast from './Toast.vue'

const props = defineProps({
  open: { type: Boolean, default: false },
  lead: { type: Object, default: null }
})
const emit = defineEmits(['close', 'updated'])

const data = reactive({ items: [], bound: false, externalUserId: '', nickname: '', chatCount: 0 })
const loading = ref(false)
const syncing = ref(false)
const confirmUnbind = ref(false)
const confirmDeleteId = ref(null)
const toast = ref('')
const note = reactive({ content: '', channel: 'MANUAL' })
const noteSaving = ref(false)
const suggestion = ref(null)
const suggestLoading = ref(false)
const reply = ref('')
const sending = ref(false)
const bindOpen = ref(false)
const bindKeyword = ref('')
const candidates = ref([])
const candidateLoading = ref(false)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const close = () => emit('close')

const load = async () => {
  if (!props.lead) return
  loading.value = true
  try {
    Object.assign(data, await api.leadCommunications(props.lead.id))
    confirmUnbind.value = false
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const sync = async (silent = false) => {
  if (syncing.value || !props.lead) return
  syncing.value = true
  try {
    const result = await api.syncLeadCommunications(props.lead.id)
    if (!silent) notify(result.added ? `已同步 ${result.added} 条聊天记录` : '没有新的聊天记录')
    await load()
    emit('updated')
  } catch (e) {
    if (!silent) notify(e.message)
  } finally {
    syncing.value = false
  }
}

// 打开沟通记录时先加载已有记录，已绑定微信客户则自动把最新聊天同步进来，不再需要每次手动点同步
const autoLoad = async () => {
  if (!props.lead?.id) return
  await load()
  if (data.bound) await sync(true)
}

const unbind = async () => {
  try {
    await api.unbindLeadWecom(props.lead.id)
    notify('已解绑')
    suggestion.value = null
    reply.value = ''
    await load()
    emit('updated')
  } catch (e) {
    notify(e.message)
  }
}

const saveNote = async () => {
  if (!note.content.trim()) return
  noteSaving.value = true
  try {
    await api.addLeadCommunication(props.lead.id, { content: note.content, channel: note.channel })
    note.content = ''
    notify('已保存沟通记录')
    await load()
    emit('updated')
  } catch (e) {
    notify(e.message)
  } finally {
    noteSaving.value = false
  }
}

const removeRecord = async (item) => {
  try {
    await api.deleteLeadCommunication(props.lead.id, item.id)
    confirmDeleteId.value = null
    notify('已删除')
    await load()
    emit('updated')
  } catch (e) {
    notify(e.message)
  }
}

const generate = async () => {  suggestLoading.value = true
  try {
    suggestion.value = await api.leadReplySuggestion(props.lead.id)
    reply.value = suggestion.value.draft || ''
  } catch (e) {
    notify(e.message)
  } finally {
    suggestLoading.value = false
  }
}

const sendReply = async () => {
  if (!reply.value.trim()) return
  sending.value = true
  try {
    await api.sendLeadReply(props.lead.id, { content: reply.value })
    notify('已发送给家长，并记入沟通记录')
    reply.value = ''
    suggestion.value = null
    await load()
    emit('updated')
  } catch (e) {
    notify(e.message)
  } finally {
    sending.value = false
  }
}

const openBind = () => {
  bindOpen.value = true
  bindKeyword.value = ''
  loadCandidates()
}

const loadCandidates = async () => {
  candidateLoading.value = true
  try {
    candidates.value = await api.leadWecomCandidates(props.lead.id, bindKeyword.value)
  } catch (e) {
    notify(e.message)
  } finally {
    candidateLoading.value = false
  }
}

const bind = async (candidate) => {
  try {
    const result = await api.bindLeadWecom(props.lead.id, candidate.externalUserId)
    notify(result.added ? `绑定成功，已同步 ${result.added} 条聊天` : '绑定成功')
    bindOpen.value = false
    await load()
    emit('updated')
  } catch (e) {
    notify(e.message)
  }
}

const tagOf = (item) => {
  if (item.direction === 'IN') return 'tag-plain'
  if (item.direction === 'OUT') return 'tag-jade'
  return 'tag-amber'
}

const timeText = (value) => {
  if (!value) return ''
  return String(value).replace('T', ' ').slice(0, 16)
}

watch(() => props.open, (open) => {
  if (open) autoLoad()
})
watch(() => props.lead?.id, () => {
  if (props.open) autoLoad()
})
</script>

<style scoped>
.bind-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.bind-name { font-size: 15px; color: var(--pine-deep); }
.unbind-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; border: 1px solid var(--warn-border); }
.comm-head { display: flex; align-items: center; gap: 8px; }
.comm-timeline { max-height: 320px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; padding-right: 4px; }
.comm-item { border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: #fff; }
.comm-item.dir-IN { background: #FBF8EF; }
.comm-item.dir-OUT { border-color: #CFE0DA; }
.comm-item.dir-NOTE { border-style: dashed; }
.comm-meta { display: flex; align-items: center; gap: 8px; }
.comm-text { margin-top: 6px; font-size: 13.5px; line-height: 1.7; color: var(--ink); white-space: pre-wrap; word-break: break-word; }
.note-input { width: 100%; resize: vertical; font-size: 14px; }
.tips { display: flex; flex-direction: column; gap: 4px; margin-top: 8px; }
.tips span { font-size: 12.5px; color: var(--ink-2); background: var(--pine-soft); border-radius: 8px; padding: 6px 10px; }
.btn-danger { border-color: var(--cinnabar); color: #fff; background: var(--cinnabar); }
.danger { color: var(--cinnabar); }
.del-btn { padding: 2px 6px; }
.bind-mask { position: fixed; inset: 0; background: rgba(30, 41, 38, .34); display: grid; place-items: center; z-index: 1400; padding: 18px; }
.bind-card { width: 100%; max-width: 520px; max-height: 76vh; display: flex; flex-direction: column; background: #fff; border-radius: 16px; padding: 18px; box-shadow: 0 22px 48px rgba(20, 40, 34, .2); }
.candidate-list { margin-top: 12px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
.candidate { text-align: left; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; background: #fff; cursor: pointer; }
.candidate:disabled { opacity: .55; cursor: not-allowed; }
.candidate:hover:not(:disabled) { border-color: var(--pine); }
</style>
