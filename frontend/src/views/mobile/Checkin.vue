<template>
  <div class="m-page">
    <div class="summary">
      <div><b class="mono">{{ items.length }}</b><span>今日打卡</span></div>
      <div><b class="mono">{{ pending }}</b><span>待确认点评</span></div>
      <div><b class="mono">{{ avg }}</b><span>平均分</span></div>
    </div>

    <button class="record-btn" @click="openRecord">
      <Icon :name="modeIcon" :size="18" />
      {{ modeLabel }}打卡
    </button>

    <div class="m-sec">今日打卡记录</div>
    <div class="m-list">
      <button v-for="c in items" :key="c.id" class="m-row" @click="openComment(c)">
        <div class="avatar" :style="{ background: c.avatarColor || 'var(--pine)' }">{{ c.studentName.slice(0, 1) }}</div>
        <div class="meta">
          <b>{{ c.studentName }}</b>
          <span>{{ c.className }} · {{ typeLabel(c.type) }}<template v-if="c.durationSec"> · {{ durationText(c.durationSec) }}</template><template v-else> · 已提交作品</template></span>
        </div>
        <div class="score" :class="scoreTone(c.score)">{{ c.score == null ? '--' : c.score }}</div>
      </button>
      <div v-if="!items.length" class="empty">今天还没有打卡</div>
    </div>

    <!-- 点评 -->
    <Teleport to="body">
      <div v-if="commentItem" class="sheet-mask" @click.self="commentItem = null">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <div class="avatar lg" :style="{ background: commentItem.avatarColor || 'var(--pine)' }">{{ commentItem.studentName.slice(0, 1) }}</div>
            <div>
              <b style="font-size: 16px">{{ commentItem.studentName }}</b>
              <div class="small muted">
                评测 {{ commentItem.score == null ? '待老师评分' : commentItem.score + ' 分' }}
                <template v-if="commentItem.type !== 'IMAGE' && commentItem.type !== 'VIDEO'">
                  · 薄弱点 {{ commentItem.errorWords || '无明显薄弱点' }}
                </template>
              </div>
            </div>
          </div>
          <div v-if="commentItem.imageKey" style="margin-top: 10px">
            <img v-if="commentItem.type === 'IMAGE'" :src="api.fileUrl(commentItem.imageKey)"
                 style="width: 100%; border-radius: 12px" alt="打卡作品" />
            <video v-else :src="api.fileUrl(commentItem.imageKey)" controls style="width: 100%; border-radius: 12px"></video>
          </div>
          <div v-if="commentItem.audioKey" style="margin-top: 10px">
            <audio :src="api.fileUrl(commentItem.audioKey)" controls style="width: 100%; height: 34px"></audio>
          </div>
          <div v-if="commentItem.transcript || commentItem.asrStatus === 'FAILED'"
               style="margin-top: 10px; background: #FBF8EF; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 11px">
            <div class="row">
              <span class="small muted">语音识别</span>
              <span v-if="commentItem.asrStatus === 'FAILED'" class="tag tag-cinnabar">未识别到语音，请人工评分</span>
              <span v-else class="tag tag-jade">已转写</span>
            </div>
            <div v-if="commentItem.transcript" class="small" style="margin-top: 4px; line-height: 1.6; word-break: break-word">
              {{ commentItem.transcript }}
            </div>
          </div>
          <div style="margin-top: 12px">
            <textarea v-if="editing" v-model="editText" class="textarea" rows="5"></textarea>
            <AiBlock v-else :text="commentItem.teacherComment || commentItem.aiComment" />
          </div>
          <div class="row" style="margin-top: 12px">
            <button class="btn btn-sm" @click="editing = !editing">{{ editing ? '预览' : '修改' }}</button>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-primary" @click="confirm">
              {{ commentItem.commentStatus === 'PENDING' ? '确认发送' : '再次保存' }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>

    <!-- 录音 -->
    <Teleport to="body">
      <div v-if="recordOpen" class="sheet-mask" @click.self="!recording && !submitting && closeRecord()">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <b style="font-size: 16px">{{ modeLabel }}打卡</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="closeRecord" :disabled="recording || submitting">关闭</button>
          </div>

          <div v-if="modes.length > 1" class="mode-tabs">
            <button v-for="m in modes" :key="m" class="mode-tab" :class="{ on: mode === m }"
                    :disabled="recording || submitting || Boolean(result)" @click="switchMode(m)">
              {{ typeLabel(m) }}
            </button>
          </div>

          <div class="field" style="margin-top: 12px">
            <label>选择学员</label>
            <select v-model="studentId" class="select" :disabled="recording || submitting || Boolean(result)">
              <option v-for="s in students" :key="s.id" :value="s.id">{{ s.name }} · {{ s.className }}</option>
            </select>
          </div>

          <div v-if="mode === 'AUDIO'" class="record-area">
            <div class="wave" :class="{ on: recording }">
              <i v-for="n in 16" :key="n" :style="{ animationDelay: (n * 0.06) + 's' }"></i>
            </div>
            <div class="record-status">
              {{ recording ? '正在跟读… ' + secondsText : audioUrl ? '录音完成，可试听后提交' : '准备好后点击开始' }}
            </div>
            <div class="row" style="justify-content: center; margin-top: 10px">
              <button v-if="!recording && !audioUrl" class="btn btn-sm btn-primary" :disabled="!studentId" @click="startRecord">开始录音</button>
              <button v-if="recording" class="btn btn-sm btn-primary" @click="stopRecord">结束录音</button>
              <button v-if="!recording && audioUrl" class="btn btn-sm" @click="resetTake">重新录制</button>
            </div>
            <audio v-if="audioUrl && !recording" :src="audioUrl" controls style="width: 100%; margin-top: 10px"></audio>
          </div>

          <div v-else class="visual-area">
            <label class="visual-pick">
              <input type="file" :accept="mode === 'IMAGE' ? 'image/*' : 'video/*'" hidden @change="pickVisual" />
              <Icon :name="mode === 'IMAGE' ? 'image' : 'video'" :size="22" />
              <span>{{ mode === 'IMAGE' ? '拍照或选择作品图片' : '选择练习视频' }}</span>
            </label>
            <img v-if="mode === 'IMAGE' && visualUrl" :src="visualUrl" class="visual-preview" alt="作品预览" />
            <video v-if="mode === 'VIDEO' && visualUrl" :src="visualUrl" controls class="visual-preview"></video>
            <div class="small muted" style="margin-top: 6px">提交后 AI 会按画面写点评，老师可修改后再发送</div>
          </div>

          <button v-if="!result" class="btn btn-primary btn-block" style="margin-top: 12px"
                  :disabled="!canSubmit || recording || submitting || !studentId" @click="submit">
            {{ submitting ? '正在提交…' : '提交打卡' }}
          </button>

          <div v-if="result" style="margin-top: 14px">
            <div class="result-score">
              <div class="score-big">{{ result.checkin.score == null ? '已提交' : result.checkin.score }}</div>
              <div class="small muted">
                {{ typeLabel(result.checkin.type) }}
                <template v-if="result.checkin.durationSec"> · {{ durationText(result.checkin.durationSec) }}</template>
                <template v-if="result.checkin.errorWords"> · 薄弱点 {{ result.checkin.errorWords }}</template>
              </div>
            </div>
            <AiBlock :text="result.ai.draft" :evidences="result.ai.evidences" :source="result.ai.source" />
            <div class="row" style="margin-top: 12px">
              <span class="spacer"></span>
              <button class="btn btn-sm" @click="closeRecord">稍后确认</button>
              <button class="btn btn-sm btn-primary" @click="confirmRecord">确认并发送</button>
            </div>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import AiBlock from '../../components/AiBlock.vue'
import Toast from '../../components/Toast.vue'
import { toWav } from '../../utils/audio'

const items = ref([])
const students = ref([])
const commentItem = ref(null)
const editing = ref(false)
const editText = ref('')
const recordOpen = ref(false)
const studentId = ref(null)
const recording = ref(false)
const submitting = ref(false)
const seconds = ref(0)
const audioUrl = ref('')
const audioBlob = ref('')
const result = ref(null)
const toast = ref('')
const modes = ref(['AUDIO'])
const mode = ref('AUDIO')
const visualFile = ref(null)
const visualUrl = ref('')

const TYPE_LABELS = { AUDIO: '语音', IMAGE: '图片', VIDEO: '视频', WORD: '文字', QUIZ: '测验' }
const typeLabel = (type) => `${TYPE_LABELS[type] || '文字'}打卡`
const modeLabel = computed(() => (TYPE_LABELS[mode.value] || '文字') + '')
const modeIcon = computed(() => (mode.value === 'IMAGE' ? 'image' : mode.value === 'VIDEO' ? 'video' : 'mic'))
const canSubmit = computed(() => (mode.value === 'AUDIO' ? Boolean(audioBlob.value) : Boolean(visualFile.value)))

const switchMode = (value) => {
  mode.value = value
  result.value = null
}

const pickVisual = (event) => {
  const file = event.target.files?.[0]
  if (!file) return
  if (visualUrl.value) URL.revokeObjectURL(visualUrl.value)
  visualFile.value = file
  visualUrl.value = URL.createObjectURL(file)
}

let recorder = null
let chunks = []
let tick = null
let stream = null

const pending = computed(() => items.value.filter((i) => i.commentStatus === 'PENDING').length)
const avg = computed(() => {
  const scored = items.value.filter((c) => c.score != null)
  if (!scored.length) return '--'
  return Math.round(scored.reduce((sum, c) => sum + c.score, 0) / scored.length)
})
const secondsText = computed(() => {
  const m = Math.floor(seconds.value / 60)
  const s = seconds.value % 60
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
})

const durationText = (sec) => {
  const total = Number(sec || 0)
  if (total < 60) return `${total} 秒`
  return `${Math.floor(total / 60)} 分 ${total % 60} 秒`
}
const scoreTone = (score) => (score == null ? 'none' : score >= 85 ? 'good' : score >= 70 ? 'mid' : 'low')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const load = async () => {
  try {
    items.value = await api.checkins({})
  } catch (e) {
    notify(e.message)
  }
}

const openComment = (item) => {
  commentItem.value = item
  editing.value = false
  editText.value = item.teacherComment || item.aiComment || ''
}

const confirm = async () => {
  try {
    const comment = editing.value ? editText.value : commentItem.value.teacherComment || commentItem.value.aiComment
    await api.confirmCheckin(commentItem.value.id, { comment, edited: editing.value })
    commentItem.value.teacherComment = comment
    commentItem.value.commentStatus = editing.value ? 'EDITED' : 'CONFIRMED'
    commentItem.value = null
    notify('点评已确认')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const openRecord = async () => {
  recordOpen.value = true
  result.value = null
  resetTake()
  if (!students.value.length) {
    try {
      students.value = await api.students({})
      if (students.value.length) studentId.value = students.value[0].id
    } catch (e) {
      notify(e.message)
    }
  }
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

const startRecord = async () => {
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    notify('当前浏览器不支持录音，请用系统浏览器打开')
    return
  }
  try {
    stream = await navigator.mediaDevices.getUserMedia({ audio: true })
  } catch (e) {
    notify('无法访问麦克风，请允许麦克风权限后重试')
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
  if (visualUrl.value) URL.revokeObjectURL(visualUrl.value)
  visualUrl.value = ''
  visualFile.value = null
}

const closeRecord = () => {
  resetTake()
  recordOpen.value = false
  result.value = null
}

const submit = async () => {
  if (!studentId.value) {
    notify('请选择学员')
    return
  }
  submitting.value = true
  try {
    if (mode.value === 'AUDIO') {
      if (!audioBlob.value) {
        notify('请先录制录音')
        submitting.value = false
        return
      }
      const ext = audioBlob.value.type.includes('mp4') ? 'm4a' : 'webm'
      let file
      try {
        const wav = await toWav(audioBlob.value)
        file = new File([wav], `checkin-${Date.now()}.wav`, { type: 'audio/wav' })
      } catch (e) {
        file = new File([audioBlob.value], `checkin-${Date.now()}.${ext}`, { type: audioBlob.value.type })
      }
      const uploaded = await api.uploadFile(file)
      result.value = await api.recordCheckin({
        studentId: studentId.value,
        type: 'AUDIO',
        durationSec: Math.max(1, seconds.value),
        audioUrl: uploaded.url
      })
    } else {
      if (!visualFile.value) {
        notify('请先上传作品或练习视频')
        submitting.value = false
        return
      }
      const uploaded = await api.uploadFile(visualFile.value)
      result.value = await api.recordCheckin({
        studentId: studentId.value,
        type: mode.value,
        durationSec: 0,
        imageUrl: uploaded.url
      })
    }
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

const confirmRecord = async () => {
  if (!result.value) return
  try {
    await api.confirmCheckin(result.value.checkin.id, {
      comment: result.value.ai.draft,
      edited: false
    })
    notify('打卡与点评已发送')
    closeRecord()
    load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  try {
    const profile = await api.subjectProfile()
    const allowed = (profile.checkinTypes || []).filter((t) => ['AUDIO', 'IMAGE', 'VIDEO', 'WORD'].includes(t))
    modes.value = allowed.length ? allowed : ['AUDIO']
    mode.value = modes.value.includes('AUDIO') ? 'AUDIO' : modes.value[0]
  } catch (e) { /* ignore */ }
  await load()
})
onUnmounted(releaseStream)
</script>

<style scoped>
.summary { display: grid; grid-template-columns: repeat(3, 1fr); text-align: center; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 13px 0; }
.summary b { display: block; font-size: 23px; color: var(--pine-deep); }
.summary span { font-size: 10.5px; color: var(--ink-3); }
.record-btn { width: 100%; margin-top: 12px; border: none; background: linear-gradient(135deg, var(--cinnabar), var(--btn-primary-hover)); color: #fff; border-radius: var(--r-lg); height: 50px; font-size: 15px; display: flex; align-items: center; justify-content: center; gap: 8px; }
.score { width: 42px; height: 42px; border-radius: 50%; display: grid; place-items: center; font-family: var(--num); font-size: 15px; flex: none; }
.score.good { background: var(--jade-soft); color: var(--jade); }
.score.mid { background: var(--amber-soft); color: var(--amber); }
.score.low { background: var(--cinnabar-soft); color: var(--cinnabar); }
.score.none { background: var(--line); color: var(--ink-3); font-size: 13px; }
.record-area { text-align: center; padding: 18px 0 8px; }
.wave { display: flex; align-items: center; justify-content: center; gap: 3px; height: 46px; }
.wave i { width: 4px; height: 10px; border-radius: 2px; background: var(--line-2); }
.wave.on i { background: var(--cinnabar); animation: wave .7s infinite ease-in-out; }
@keyframes wave { 0%, 100% { height: 8px; } 50% { height: 34px; } }
.record-status { font-size: 12px; color: var(--ink-3); margin-top: 8px; }
.result-score { display: flex; align-items: baseline; gap: 10px; margin-bottom: 10px; }
.score-big { font-family: var(--num); font-size: 44px; color: var(--pine-deep); line-height: 1; }
.mode-tabs { display: flex; gap: 6px; margin-top: 12px; }
.mode-tab { flex: 1; border: 1px solid var(--line); background: var(--card); border-radius: var(--r-sm); padding: 7px 0; font-size: 12.5px; color: var(--ink-2); }
.mode-tab.on { border-color: var(--pine); background: var(--jade-soft); color: var(--pine-deep); font-weight: 600; }
.visual-area { margin-top: 12px; text-align: center; }
.visual-pick { display: flex; flex-direction: column; align-items: center; gap: 6px; border: 1px dashed var(--pine); border-radius: 12px; padding: 18px 10px; background: var(--jade-soft); color: var(--pine-deep); font-size: 12.5px; }
.visual-preview { width: 100%; border-radius: 12px; margin-top: 10px; max-height: 320px; object-fit: contain; }
</style>
