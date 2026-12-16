<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">打卡纠音</div>
        <div class="page-sub">{{ filter === 'PENDING' ? '全部日期待确认打卡' : date }} · {{ items.length }} 条打卡，{{ pendingCount }} 条待确认</div>
      </div>
      <div class="page-actions">
        <input v-model="date" type="date" class="input" style="width: 160px" @change="load" />
        <div class="chip-tabs">
          <button :class="{ on: filter === 'PENDING' }" @click="filter = 'PENDING'">待确认</button>
          <button :class="{ on: filter === 'ALL' }" @click="filter = 'ALL'">全部</button>
        </div>
        <button v-if="canRecord" class="btn btn-sm" @click="openRecord"><Icon name="mic" :size="14" /> 录制打卡</button>
      </div>
    </div>

    <div v-if="filtered.length" class="batch-bar">
      <label class="pick-box">
        <input type="checkbox" :checked="allSelected" @change="toggleAll" /> 全选
      </label>
      <span class="small muted">已选 {{ selected.length }} 条</span>
      <span class="spacer"></span>
      <button class="btn btn-sm btn-pine" :disabled="!selected.length || batchLoading" @click="batchGenerate">
        <Icon name="spark" :size="13" /> {{ batchLoading ? '批量生成中…' : '批量生成 AI 点评' }}
      </button>
      <button class="btn btn-sm btn-primary" :disabled="!selected.length || batchConfirming" @click="batchConfirm">
        {{ batchConfirming ? '确认中…' : '批量确认发送' }}
      </button>
    </div>

    <div class="grid grid-2">
      <div v-for="item in filtered" :key="item.id" class="card">
        <div class="row" style="flex-wrap: nowrap">
          <label class="pick-box" @click.stop>
            <input v-model="selected" type="checkbox" :value="item.id" />
          </label>
          <div class="avatar" :style="{ background: item.avatarColor || 'var(--pine)' }">{{ item.studentName.slice(0, 1) }}</div>
          <div style="flex: 1; min-width: 0">
            <b style="font-size: 14.5px">{{ item.studentName }}</b>
            <div class="small muted">{{ item.className }} · {{ item.checkinDate || '—' }} · {{ typeName(item.type) }}</div>
          </div>
          <div class="score-ring" :style="ringStyle(item)">
            <span class="mono">{{ item.score == null ? '--' : item.score }}</span>
          </div>
        </div>

        <div class="row small muted" style="margin-top: 8px">
          <span v-if="item.mode === 'QUIZ'">测验 {{ item.quizTitle || '互动测验' }}</span>
          <span v-else>时长 {{ durationText(item.durationSec) }}</span>
          <span>·</span>
          <span>{{ item.mode === 'QUIZ' ? '得分 ' + (item.score == null ? '--' : item.score) : '开口 ' + item.speakCount + ' 次' }}</span>
          <span class="spacer"></span>
          <span class="tag" :class="item.commentStatus === 'PENDING' ? 'tag-amber' : 'tag-jade'">
            {{ item.commentStatus === 'PENDING' ? '待确认' : item.commentStatus === 'EDITED' ? '已修改' : '已确认' }}
          </span>
        </div>

        <div class="row" style="margin-top: 8px" v-if="item.errorWords">
          <span class="small muted">薄弱词</span>
          <span v-for="w in item.errorWords.split(',')" :key="w" class="tag tag-cinnabar">{{ w.trim() }}</span>
        </div>

        <div class="row" style="margin-top: 8px" v-if="item.audioKey">
          <audio :src="api.fileUrl(item.audioKey)" controls preload="none" style="height: 32px; max-width: 100%"></audio>
        </div>

        <div v-if="item.transcript || item.asrStatus === 'FAILED'" class="transcript-box">
          <div class="row">
            <span class="small muted">语音识别</span>
            <span v-if="item.asrStatus === 'FAILED'" class="tag tag-cinnabar">未识别到语音，请听录音后人工评分</span>
            <span v-else class="tag tag-jade">已转写</span>
          </div>
          <p v-if="item.transcript" class="small transcript-text">{{ item.transcript }}</p>
          <p v-if="item.expectedText" class="small muted" style="margin-top: 3px">本课参考：{{ item.expectedText }}</p>
        </div>

        <div class="row" style="margin-top: 8px">
          <span class="small muted">老师评分</span>
          <input v-model.number="scoreDraft[item.id]" type="number" min="0" max="100" class="input"
                 style="width: 88px" placeholder="0-100" />
          <button class="btn btn-sm" @click="saveScore(item)">保存评分</button>
          <span v-if="item.scoreEstimated" class="tag tag-amber">待评分</span>
          <span v-else class="tag tag-jade">已评分</span>
        </div>

        <div style="margin-top: 10px">
          <div v-if="editingId === item.id">
            <textarea v-model="editText" class="textarea" rows="4"></textarea>
            <div class="row" style="margin-top: 8px">
              <button class="btn btn-sm btn-primary" @click="saveComment(item, true)">保存并确认</button>
              <button class="btn btn-sm" @click="editingId = null">取消</button>
            </div>
          </div>
          <template v-else>
            <AiBlock :text="item.teacherComment || item.aiComment" />
            <div class="row" style="margin-top: 10px">
              <button class="btn btn-sm" :disabled="busyId === item.id" @click="regenerate(item)">
                <Icon name="spark" :size="13" /> {{ busyId === item.id ? '生成中…' : '重新生成' }}
              </button>
              <button class="btn btn-sm" @click="startEdit(item)">修改</button>
              <button v-if="item.shareToken" class="btn btn-sm" @click="copyShare(item)">复制家长链接</button>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-primary" v-if="item.commentStatus === 'PENDING'" @click="saveComment(item, false)">确认发送</button>
              <span v-else class="tag tag-jade tag-dot">已确认</span>
            </div>
          </template>
        </div>
      </div>
      <div v-if="!filtered.length" class="card" style="grid-column: 1 / -1">
        <div class="empty"><b>这一天还没有打卡</b>{{ canRecord ? '点右上角「录制打卡」，用麦克风录一段跟读即可提交' : '家长在手机端提交打卡后会显示在这里，请在此点评' }}</div>
      </div>
    </div>

    <Drawer :open="recordOpen" title="录制打卡" @close="closeRecord">
      <div class="stack">
        <div class="field">
          <label>学员</label>
          <select v-model="recordForm.studentId" class="select" :disabled="recording || submitting || Boolean(audioUrl)">
            <option v-for="s in students" :key="s.id" :value="s.id">{{ s.name }} · {{ s.className }}</option>
          </select>
        </div>
        <div class="field-row">
          <div class="field"><label>打卡类型</label>
            <select v-model="recordForm.type" class="select" :disabled="recording || submitting">
              <option value="AUDIO">绘本跟读</option><option value="VIDEO">视频打卡</option>
              <option value="WORD">单词练习</option><option value="QUIZ">小测验</option>
            </select>
          </div>
          <div class="field"><label>开口次数（可选）</label><input v-model.number="recordForm.speakCount" type="number" class="input" placeholder="默认按时长估算" /></div>
        </div>

        <div class="record-area">
          <div class="wave" :class="{ on: recording }">
            <i v-for="n in 18" :key="n" :style="{ animationDelay: (n * 0.06) + 's' }"></i>
          </div>
          <div class="record-status">
            {{ recording ? '录音中… ' + secondsText : audioUrl ? '录音完成，可试听后提交' : '点击开始，用麦克风录制学员跟读' }}
          </div>
          <div class="row" style="justify-content: center; margin-top: 10px">
            <button v-if="!recording && !audioUrl" class="btn btn-primary" @click="startRecord">
              <Icon name="mic" :size="14" /> 开始录音
            </button>
            <button v-if="recording" class="btn btn-primary" @click="stopRecord">结束录音</button>
            <button v-if="!recording && audioUrl" class="btn" @click="resetTake">重新录制</button>
          </div>
          <audio v-if="audioUrl && !recording" :src="audioUrl" controls style="margin-top: 12px; width: 100%"></audio>
        </div>

        <div class="info-line">
          录音会按企业隔离保存在服务器，可直接回放；评分由老师填写或由第三方语音评测回填，不做自动猜测。
        </div>

        <button class="btn btn-primary btn-block" :disabled="!audioUrl || submitting" @click="submit">
          {{ submitting ? '正在提交并生成 AI 点评…' : '提交打卡并生成 AI 点评' }}
        </button>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import AiBlock from '../../components/AiBlock.vue'
import Toast from '../../components/Toast.vue'
import { toWav } from '../../utils/audio'
import { useAuthStore } from '../../stores/auth'

const auth = useAuthStore()
const canRecord = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

const today = (() => {
  const d = new Date()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return d.getFullYear() + '-' + m + '-' + day
})()
const date = ref(today)
const items = ref([])
const filter = ref('PENDING')
const editingId = ref(null)
const editText = ref('')
const busyId = ref(null)
const toast = ref('')
const scoreDraft = reactive({})
const selected = ref([])
const batchLoading = ref(false)
const batchConfirming = ref(false)

const recordOpen = ref(false)
const recording = ref(false)
const submitting = ref(false)
const seconds = ref(0)
const students = ref([])
const recordForm = reactive({ studentId: null, type: 'AUDIO', speakCount: null })
const audioUrl = ref('')
const audioBlob = ref(null)

let recorder = null
let chunks = []
let tick = null
let stream = null

const pendingCount = computed(() => items.value.filter((i) => i.commentStatus === 'PENDING').length)
const filtered = computed(() => (filter.value === 'PENDING' ? items.value.filter((i) => i.commentStatus === 'PENDING') : items.value))
const allSelected = computed(() => filtered.value.length > 0 && filtered.value.every((i) => selected.value.includes(i.id)))
const secondsText = computed(() => {
  const m = Math.floor(seconds.value / 60)
  const s = seconds.value % 60
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const durationText = (sec) => {
  const total = Number(sec || 0)
  if (total < 60) return `${total} 秒`
  return `${Math.floor(total / 60)} 分 ${total % 60} 秒`
}

const ringStyle = (item) => {
  const score = item.score
  const color = score == null ? 'var(--line-2)' : score >= 85 ? 'var(--jade)' : score >= 70 ? 'var(--amber)' : 'var(--cinnabar)'
  return { '--p': score == null ? 0 : score, '--c': color }
}

const load = async () => {
  selected.value = []
  try {
    // 待确认与移动端「待点评」共用同一个数据源：pendingOnly 跨日期取全部待确认记录；
    // 全部视图仍按所选日期取当天打卡，避免 PC 当天 0 条时误以为没有待点评
    items.value = filter.value === 'PENDING'
      ? await api.checkins({ pendingOnly: true })
      : await api.checkins({ date: date.value })
    items.value.forEach((item) => {
      scoreDraft[item.id] = item.score
    })
  } catch (e) {
    notify(e.message)
  }
}

const typeName = (t) => ({ AUDIO: '绘本跟读', VIDEO: '视频打卡', WORD: '单词练习', QUIZ: '小测验' }[t] || t)

const regenerate = async (item) => {
  busyId.value = item.id
  try {
    const data = await api.aiCheckinComment(item.id)
    item.aiComment = data.draft
    item.commentStatus = 'PENDING'
    notify('已重新生成，请确认')
  } catch (e) {
    notify(e.message)
  } finally {
    busyId.value = null
  }
}

const startEdit = (item) => {
  editingId.value = item.id
  editText.value = item.teacherComment || item.aiComment || ''
}

const saveComment = async (item, edited) => {
  try {
    const comment = edited ? editText.value : item.teacherComment || item.aiComment
    const saved = await api.confirmCheckin(item.id, { comment, edited })
    item.teacherComment = comment
    item.commentStatus = edited ? 'EDITED' : 'CONFIRMED'
    item.shareToken = saved.shareToken
    editingId.value = null
    notify('点评已确认，可复制家长查看链接')
  } catch (e) {
    notify(e.message)
  }
}

const toggleAll = () => {
  selected.value = allSelected.value ? [] : filtered.value.map((i) => i.id)
}

const batchGenerate = async () => {
  const ids = selected.value.slice(0, 10)
  if (!ids.length) return
  batchLoading.value = true
  try {
    const rows = await api.aiBatchCheckinComment(ids)
    let ok = 0
    rows.forEach((row) => {
      const item = items.value.find((i) => i.id === row.checkinId)
      if (item && row.ok) {
        item.aiComment = row.draft
        item.commentStatus = 'PENDING'
        ok += 1
      }
    })
    notify(`已生成 ${ok} 条点评，确认无误后批量发送`)
  } catch (e) {
    notify(e.message)
  } finally {
    batchLoading.value = false
  }
}

const batchConfirm = async () => {
  const targets = items.value.filter((i) => selected.value.includes(i.id)
    && (i.teacherComment || i.aiComment))
  if (!targets.length) {
    notify('所选打卡还没有点评内容，请先生成')
    return
  }
  batchConfirming.value = true
  let ok = 0
  for (const item of targets) {
    try {
      const comment = item.teacherComment || item.aiComment
      const saved = await api.confirmCheckin(item.id, { comment, edited: false })
      item.teacherComment = comment
      item.commentStatus = 'CONFIRMED'
      item.shareToken = saved.shareToken
      ok += 1
    } catch (e) {
      /* 单条失败不阻断其余 */
    }
  }
  batchConfirming.value = false
  selected.value = []
  notify(`已确认发送 ${ok} 条点评`)
}

const copyShare = async (item) => {
  const url = location.origin + api.shareUrl('checkin', item.shareToken)
  try {
    await navigator.clipboard.writeText(url)
    notify('家长查看链接已复制')
  } catch (e) {
    notify(url)
  }
}

const saveScore = async (item) => {
  const value = Number(scoreDraft[item.id])
  if (!Number.isFinite(value) || value < 0 || value > 100) {
    notify('评分需在 0-100 之间')
    return
  }
  try {
    await api.scoreCheckin(item.id, Math.round(value))
    item.score = Math.round(value)
    item.scoreEstimated = 0
    notify('评分已保存')
  } catch (e) {
    notify(e.message)
  }
}

const openRecord = async () => {
  recordOpen.value = true
  resetTake()
  if (!students.value.length) {
    try {
      students.value = await api.students({})
      if (students.value.length) recordForm.studentId = students.value[0].id
    } catch (e) {
      notify(e.message)
    }
  }
}

const startRecord = async () => {
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    notify('当前浏览器不支持录音，请使用 Chrome / Edge 最新版')
    return
  }
  try {
    stream = await navigator.mediaDevices.getUserMedia({ audio: true })
  } catch (e) {
    notify('无法访问麦克风，请在浏览器地址栏允许麦克风权限')
    return
  }
  const mimeType = ['audio/webm;codecs=opus', 'audio/webm', 'audio/mp4']
    .find((type) => MediaRecorder.isTypeSupported(type)) || ''
  recorder = mimeType ? new MediaRecorder(stream, { mimeType }) : new MediaRecorder(stream)
  chunks = []
  recorder.ondataavailable = (event) => {
    if (event.data && event.data.size) chunks.push(event.data)
  }
  recorder.start()
  recording.value = true
  seconds.value = 0
  tick = setInterval(() => (seconds.value += 1), 1000)
}

const releaseStream = () => {
  if (tick) {
    clearInterval(tick)
    tick = null
  }
  if (stream) {
    stream.getTracks().forEach((track) => track.stop())
    stream = null
  }
  recording.value = false
}

const stopRecord = () => {
  if (!recorder || recorder.state === 'inactive') {
    releaseStream()
    return
  }
  const mimeType = recorder.mimeType || 'audio/webm'
  recorder.onstop = () => {
    const blob = new Blob(chunks, { type: mimeType })
    releaseStream()
    recorder = null
    if (!blob.size) {
      notify('没有录到声音，请重试')
      return
    }
    if (seconds.value < 1) seconds.value = 1
    audioBlob.value = blob
    if (audioUrl.value) URL.revokeObjectURL(audioUrl.value)
    audioUrl.value = URL.createObjectURL(blob)
  }
  recorder.stop()
}

const resetTake = () => {
  if (recording.value) stopRecord()
  if (audioUrl.value && audioUrl.value.startsWith('blob:')) URL.revokeObjectURL(audioUrl.value)
  audioUrl.value = ''
  audioBlob.value = null
  seconds.value = 0
}

const closeRecord = () => {
  resetTake()
  recordOpen.value = false
}

const submit = async () => {
  if (!recordForm.studentId) {
    notify('请选择学员')
    return
  }
  if (!audioBlob.value) {
    notify('请先录制录音')
    return
  }
  submitting.value = true
  try {
    const ext = audioBlob.value.type.includes('mp4') ? 'm4a' : 'webm'
    let file
    try {
      const wav = await toWav(audioBlob.value)
      file = new File([wav], `checkin-${Date.now()}.wav`, { type: 'audio/wav' })
    } catch (e) {
      file = new File([audioBlob.value], `checkin-${Date.now()}.${ext}`, { type: audioBlob.value.type })
    }
    const uploaded = await api.uploadFile(file)
    await api.recordCheckin({
      studentId: recordForm.studentId,
      type: recordForm.type,
      durationSec: Math.max(1, seconds.value),
      speakCount: recordForm.speakCount || null,
      audioUrl: uploaded.url
    })
    notify('打卡已提交，AI 点评已生成')
    closeRecord()
    filter.value = 'ALL'
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

onMounted(load)
watch(filter, load)
onUnmounted(releaseStream)
</script>

<style scoped>
.transcript-box { margin-top: 10px; background: #FBF8EF; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 11px; }
.transcript-text { margin-top: 4px; color: var(--ink-2); line-height: 1.6; word-break: break-word; }
.score-ring { width: 46px; height: 46px; border-radius: 50%; display: grid; place-items: center; flex: none;
  background: conic-gradient(var(--c) calc(var(--p) * 1%), var(--c-surface-3) 0); position: relative; }
.score-ring::before { content: ""; position: absolute; inset: 4px; border-radius: 50%; background: var(--card); }
.score-ring span { position: relative; font-size: 15px; color: var(--ink); }
.record-area { text-align: center; border: 1px dashed var(--line-2); border-radius: 12px; padding: 16px 12px; background: #FCFAF3; }
.wave { display: flex; align-items: center; justify-content: center; gap: 3px; height: 40px; }
.wave i { width: 4px; height: 9px; border-radius: 2px; background: var(--line-2); }
.wave.on i { background: var(--cinnabar); animation: wave .7s infinite ease-in-out; }
@keyframes wave { 0%, 100% { height: 8px; } 50% { height: 30px; } }
.record-status { font-size: 12.5px; color: var(--ink-3); margin-top: 8px; }
.batch-bar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 12px; padding: 9px 12px; background: var(--card); border: 1px solid var(--line); border-radius: 12px; }
.pick-box { display: inline-flex; align-items: center; gap: 6px; font-size: 12.5px; color: var(--ink-2); flex: none; }
.pick-box input { width: 16px; height: 16px; accent-color: var(--cinnabar); }
@media (max-width: 640px) {
  .batch-bar .btn { flex: 1; }
}
</style>
