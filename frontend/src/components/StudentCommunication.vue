<template>
  <div class="stu-comm">
    <div class="comm-head">
      <b style="font-size: 13.5px">沟通记录</b>
      <span class="small muted">{{ data.items?.length || 0 }} 条 · 聊天 {{ data.chatCount || 0 }} 条</span>
      <span class="spacer"></span>
      <span v-if="syncing" class="small muted">同步中…</span>
      <button class="btn btn-sm btn-ghost" :disabled="loading" @click="refresh">刷新</button>
    </div>
    <div v-if="!loading && !data.bound" class="small muted comm-tip">关联企微微信后会自动同步家长聊天记录</div>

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
      <div v-if="loading && !(data.items || []).length" class="empty" style="padding: 14px">加载中…</div>
      <div v-else-if="!(data.items || []).length" class="empty" style="padding: 14px">
        <b>还没有沟通记录</b>{{ data.bound ? '打开时已自动同步，家长发消息或发送提醒后会沉淀在这里' : '先在上方关联企微微信，或手动补录一条沟通' }}
      </div>
    </div>

    <div class="note-add">
      <textarea v-model="note.content" class="input note-input" rows="2"
                placeholder="补录电话、面谈等线下沟通，如：电话沟通 8 分钟，家长关注上课时间"></textarea>
      <div class="row" style="margin-top: 6px">
        <select v-model="note.channel" class="select" style="width: 124px">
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

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { reactive, ref, watch } from 'vue'
import { api } from '../api'
import Toast from './Toast.vue'

const props = defineProps({
  studentId: { type: Number, default: null }
})

const data = reactive({ items: [], bound: false, externalUserId: '', nickname: '', chatCount: 0 })
const loading = ref(false)
const syncing = ref(false)
const confirmDeleteId = ref(null)
const toast = ref('')
const note = reactive({ content: '', channel: 'MANUAL' })
const noteSaving = ref(false)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const load = async () => {
  if (!props.studentId) return
  loading.value = true
  try {
    Object.assign(data, await api.studentCommunications(props.studentId))
    confirmDeleteId.value = null
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const sync = async (silent = false) => {
  if (!props.studentId || syncing.value || !data.bound) return
  syncing.value = true
  try {
    const result = await api.syncStudentCommunications(props.studentId)
    if (!silent) notify(result.added ? `已同步 ${result.added} 条聊天记录` : '没有新的聊天记录')
    if (result.added) await load()
  } catch (e) {
    if (!silent) notify(e.message)
  } finally {
    syncing.value = false
  }
}

// 打开学员详情时自动加载并同步最新聊天，不需要手动点同步
const refresh = async () => {
  if (!props.studentId) return
  await load()
  if (data.bound) await sync(true)
}

const saveNote = async () => {
  if (!props.studentId || !note.content.trim()) return
  noteSaving.value = true
  try {
    await api.addStudentCommunication(props.studentId, { content: note.content, channel: note.channel })
    note.content = ''
    notify('已保存沟通记录')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    noteSaving.value = false
  }
}

const removeRecord = async (item) => {
  if (!props.studentId) return
  try {
    await api.deleteStudentCommunication(props.studentId, item.id)
    confirmDeleteId.value = null
    notify('已删除')
    await load()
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

watch(() => props.studentId, async (id) => {
  if (!id) return
  data.items = []
  data.bound = false
  data.nickname = ''
  data.chatCount = 0
  await refresh()
}, { immediate: true })

defineExpose({ refresh })
</script>

<style scoped>
.stu-comm { display: flex; flex-direction: column; gap: 8px; }
.comm-head { display: flex; align-items: center; gap: 8px; }
.comm-tip { margin-top: -2px; }
.comm-timeline { max-height: 260px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; padding-right: 4px; }
.comm-item { border: 1px solid var(--line); border-radius: 12px; padding: 9px 11px; background: #fff; }
.comm-item.dir-IN { background: #FBF8EF; }
.comm-item.dir-OUT { border-color: #CFE0DA; }
.comm-item.dir-NOTE { border-style: dashed; }
.comm-meta { display: flex; align-items: center; gap: 8px; }
.comm-text { margin-top: 5px; font-size: 13px; line-height: 1.65; color: var(--ink); white-space: pre-wrap; word-break: break-word; }
.del-btn { padding: 2px 6px; }
.danger { color: var(--cinnabar); }
.btn-danger { border-color: var(--cinnabar); color: #fff; background: var(--cinnabar); }
.note-add { margin-top: 2px; }
.note-input { width: 100%; resize: vertical; font-size: 13px; }
</style>
