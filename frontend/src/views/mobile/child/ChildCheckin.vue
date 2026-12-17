<template>
  <div class="m-page">
    <div class="m-card hero">
      <div class="small muted">今天的课后任务</div>
      <b class="hero-title">{{ child?.name || '孩子' }} · 打卡</b>
      <p class="small muted">跟着课程和教材完成今天的打卡，AI 只给出点评草稿，老师确认后可见。</p>
      <div v-if="inWechat" class="small"
           style="margin-top: 8px; padding: 8px 10px; border-radius: 9px; background: var(--c-warning-soft); color: var(--c-warning); line-height: 1.6">
        当前在微信内打开，网页录音可能无法使用；请点右上角「…」选择「在浏览器打开」后再录音打卡。
      </div>
      <div class="mode-grid">
        <button v-for="item in modes" :key="item.key" class="mode-item" :class="{ on: mode === item.key }"
                @click="switchMode(item.key)">
          <b>{{ item.label }}</b>
          <span>{{ item.desc }}</span>
        </button>
      </div>
    </div>

    <div v-if="mode === 'AUDIO'" class="m-card" style="margin-top: 10px">
      <div class="row">
        <b style="font-size: 14px">语音跟读</b>
        <span class="spacer"></span>
        <span class="tag tag-plain">录音点评</span>
      </div>
      <p class="small muted" style="margin-top: 6px">录一段今天的跟读，AI 只给出评分建议，老师确认后可见。</p>
      <button class="btn btn-primary btn-block" style="margin-top: 10px" @click="openRecord">
        <Icon name="mic" :size="16" /> 开始录制
      </button>
    </div>

    <div v-else class="m-card" style="margin-top: 10px">
      <div class="row">
        <b style="font-size: 14px">{{ modeLabel }}</b>
        <span class="spacer"></span>
        <button class="btn btn-sm btn-ghost" :disabled="quizLoading" @click="startQuiz">
          {{ quizLoading ? '生成中…' : quiz ? '换一组题' : '开始' }}
        </button>
      </div>
      <p v-if="!quiz && !quizResult" class="small muted" style="margin-top: 6px">
        题目由 AI 根据孩子当前课程和老师上传的教材生成，每次都不一样。
      </p>

      <div v-if="quiz && !quizResult" style="margin-top: 10px">
        <div class="quiz-progress">
          <div class="row">
            <span class="small muted quiz-name">{{ quiz.title }}</span>
            <span class="spacer"></span>
            <span class="quiz-count">{{ quizStep + 1 }} / {{ quiz.questions.length }}</span>
          </div>
          <div class="bar"><i :style="{ width: progressPercent + '%' }"></i></div>
        </div>

        <div v-if="currentQuestion" class="q-card">
          <template v-if="quizType === 'DICTATION'">
            <div class="q-label">听发音，选出正确的单词</div>
            <button class="speak-btn" @click="speak(currentQuestion.word)">
              <Icon name="play" :size="22" />
            </button>
            <div class="q-sub">没听清可以再点一次</div>
            <div v-if="currentQuestion.hint" class="q-hint">{{ currentQuestion.hint }}</div>
            <div class="options">
              <button v-for="(opt, i) in currentQuestion.options" :key="i" class="opt"
                      :class="{ on: answers[quizStep] === opt }" @click="answers[quizStep] = opt">
                <span class="opt-key">{{ optionKey(i) }}</span>
                <b>{{ opt }}</b>
              </button>
            </div>
          </template>

          <template v-else-if="quizType === 'SENTENCE'">
            <div class="q-label">选出合适的单词补全句子</div>
            <div class="q-sentence">{{ currentQuestion.sentence }}</div>
            <div v-if="currentQuestion.hint" class="q-hint">{{ currentQuestion.hint }}</div>
            <div class="options">
              <button v-for="(opt, i) in currentQuestion.options" :key="i" class="opt"
                      :class="{ on: answers[quizStep] === opt }" @click="answers[quizStep] = opt">
                <span class="opt-key">{{ optionKey(i) }}</span>
                <b>{{ opt }}</b>
              </button>
            </div>
          </template>

          <template v-else-if="quizType === 'CHOICE'">
            <div class="q-label">选出正确的答案</div>
            <div class="q-sentence">{{ currentQuestion.question }}</div>
            <div v-if="currentQuestion.hint" class="q-hint">{{ currentQuestion.hint }}</div>
            <div class="options">
              <button v-for="(opt, i) in currentQuestion.options" :key="i" class="opt"
                      :class="{ on: answers[quizStep] === opt }" @click="answers[quizStep] = opt">
                <span class="opt-key">{{ optionKey(i) }}</span>
                <b>{{ opt }}</b>
              </button>
            </div>
          </template>

          <template v-else-if="quizType === 'JUDGE'">
            <div class="q-label">判断下面说法对不对</div>
            <div class="q-sentence">{{ currentQuestion.question }}</div>
            <div v-if="currentQuestion.hint" class="q-hint">{{ currentQuestion.hint }}</div>
            <div class="options">
              <button class="opt" :class="{ on: answers[quizStep] === 'true' }" @click="answers[quizStep] = 'true'">
                <span class="opt-key">✓</span><b>对</b>
              </button>
              <button class="opt" :class="{ on: answers[quizStep] === 'false' }" @click="answers[quizStep] = 'false'">
                <span class="opt-key">✕</span><b>错</b>
              </button>
            </div>
          </template>

          <template v-else-if="quizType === 'PRACTICE'">
            <div class="q-label">完成练习后告诉老师</div>
            <div class="q-sentence">{{ currentQuestion.task }}</div>
            <div v-if="currentQuestion.tip" class="q-hint">{{ currentQuestion.tip }}</div>
            <div class="options">
              <button class="opt" :class="{ on: answers[quizStep] === 'DONE' }" @click="answers[quizStep] = 'DONE'">
                <span class="opt-key">✓</span><b>已完成</b>
              </button>
              <button class="opt" :class="{ on: answers[quizStep] === 'SKIP' }" @click="answers[quizStep] = 'SKIP'">
                <span class="opt-key">…</span><b>还没完成</b>
              </button>
            </div>
          </template>

          <template v-else>
            <div class="q-label">听问题，开口回答</div>
            <div class="q-sentence">{{ currentQuestion.question }}</div>
            <button class="listen-btn" @click="speak(currentQuestion.question)">
              <Icon name="play" :size="15" /> 听题目
            </button>
            <div class="qa-area">
              <button class="mic-btn" :class="{ live: qaRecording, busy: qaBusy || qaStarting }" @click="toggleQaRecord">
                <Icon :name="qaRecording ? 'stop' : 'mic'" :size="26" />
              </button>
              <div class="q-sub">{{ qaStatusText }}</div>
              <div v-if="qaError" class="qa-error">{{ qaError }}</div>
              <button v-if="qaError" class="btn btn-sm" style="margin-top: 6px" @click="toggleQaRecord">重新录一次</button>
            </div>
            <div v-if="quizFeedback[quizStep]" class="qa-result"
                 :class="quizFeedback[quizStep].correct ? 'ok' : 'no'">
              <b>{{ quizFeedback[quizStep].score }} 分</b>
              <span>{{ quizFeedback[quizStep].comment }}</span>
              <button v-if="quizFeedback[quizStep].comment" class="listen-btn small"
                      @click="speak(quizFeedback[quizStep].comment, 'zh')">
                <Icon name="play" :size="14" /> 听点评
              </button>
              <span v-if="quizFeedback[quizStep].heard" class="heard">识别到：{{ quizFeedback[quizStep].heard }}</span>
            </div>
          </template>
        </div>

        <div class="row quiz-actions">
          <button v-if="quizStep > 0" class="btn btn-sm btn-ghost" :disabled="qaBusy" @click="prevStep">上一题</button>
          <span class="spacer"></span>
          <button v-if="quizStep < quiz.questions.length - 1" class="btn btn-primary"
                  :disabled="!answeredCurrent" @click="nextStep">下一题</button>
          <button v-else class="btn btn-primary" :disabled="!allAnswered || quizSubmitting" @click="submitQuiz">
            {{ quizSubmitting ? '正在提交…' : '提交测验' }}
          </button>
        </div>
      </div>

      <div v-if="quizResult" style="margin-top: 12px">
        <div class="result-head">
          <div class="score" :class="scoreTone(quizResult.score)">{{ quizResult.score }}</div>
          <div>
            <b style="font-size: 15px">{{ quizResult.title }}</b>
            <div class="small muted">答对 {{ quizResult.correctCount }} / {{ quizResult.total }} 题</div>
          </div>
        </div>
        <div class="result-list">
          <div v-for="(item, index) in quizResult.details" :key="index" class="result-row">
            <span class="mark" :class="item.correct ? 'ok' : 'no'">{{ item.correct ? '✓' : '✕' }}</span>
            <div>
              <b>{{ index + 1 }}. {{ item.question }}</b>
              <span v-if="item.voiceScore != null" class="small muted">
                语音作答 · {{ item.voiceScore }} 分
                <template v-if="!item.correct"> · 参考表达：{{ item.expected }}</template>
              </span>
              <span v-else class="small muted">
                你的答案：{{ item.answer || '未作答' }}
                <template v-if="!item.correct"> · 正确答案：{{ item.expected }}</template>
              </span>
            </div>
          </div>
        </div>
        <div class="small muted" style="margin-top: 10px">老师确认后可见最终点评</div>
        <button class="btn btn-sm btn-block" style="margin-top: 12px" @click="resetQuiz">再练一组</button>
      </div>
    </div>

    <!-- 老师布置的测验：默认只露 2 条，同名去重，过期标「已截止」 -->
    <div v-if="assignedList.length" class="m-card" style="margin-top: 10px">
      <div class="row">
        <b style="font-size: 14px">老师布置的测验</b>
        <span class="spacer"></span>
        <span class="tag tag-jade">{{ assignedList.length }}</span>
      </div>
      <div v-for="a in assignedVisible" :key="a.id" class="assigned-row" :class="{ expired: isExpired(a) }"
           @click="startAssigned(a)">
        <span class="tag tag-plain">{{ a.typeLabel }}</span>
        <div class="meta">
          <b>{{ a.title }}</b>
          <span class="small muted">
            {{ a.unitName || '本单元' }} · {{ a.questionCount }} 题
            {{ a.lastScore != null ? ' · 上次 ' + a.lastScore + ' 分' : '' }}
          </span>
        </div>
        <span v-if="isExpired(a)" class="tag tag-cinnabar">已截止</span>
        <Icon v-else name="arrow" :size="15" />
      </div>
      <button v-if="assignedList.length > 2" class="btn btn-sm btn-ghost btn-block" style="margin-top: 8px"
              @click="assignedOpen = !assignedOpen">
        {{ assignedOpen ? '收起' : `查看全部（${assignedList.length}）` }}
      </button>
    </div>

    <div class="m-sec">打卡记录</div>
    <div class="m-list">
      <div v-for="c in items" :key="c.id" class="m-row" style="align-items: flex-start">
        <div class="score" :class="scoreTone(c.score)">{{ c.score == null ? '--' : c.score }}</div>
        <div class="meta">
          <b>{{ c.checkinDate }} · {{ c.mode === 'QUIZ' ? (c.quizTitle || '互动测验') : durationText(c.durationSec) }}</b>
          <audio v-if="c.audioKey" :src="api.fileUrl(c.audioKey)" controls style="width: 100%; height: 32px; margin: 4px 0"></audio>
          <span v-if="c.transcript" class="small muted" style="word-break: break-word">识别到：{{ c.transcript }}</span>
          <span style="white-space: pre-wrap">{{ c.teacherComment || c.aiComment || '老师确认后可见' }}</span>
          <span class="tag" :class="c.commentStatus === 'CONFIRMED' ? 'tag-jade' : 'tag-amber'" style="align-self: flex-start">
            {{ c.commentStatus === 'CONFIRMED' ? '老师已确认' : 'AI 反馈待老师确认' }}
          </span>
        </div>
      </div>
      <div v-if="!items.length" class="empty">还没有打卡，先完成一次吧</div>
    </div>

    <Teleport to="body">
      <div v-if="recordOpen" class="sheet-mask" @click.self="!recording && !submitting && closeRecord()">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <b style="font-size: 16px">跟读打卡</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" :disabled="recording || submitting" @click="closeRecord">关闭</button>
          </div>

          <div class="record-area">
            <div class="wave" :class="{ on: recording }">
              <i v-for="n in 16" :key="n" :style="{ animationDelay: (n * 0.06) + 's' }"></i>
            </div>
            <div class="record-status">
              {{ recording ? '正在录音… ' + secondsText
                : audioUrl ? '录音完成，可试听后提交'
                  : recordStarting ? '正在请求麦克风权限…' : '准备好后点击开始' }}
            </div>
            <div v-if="recordError" class="qa-error">{{ recordError }}</div>
            <div class="row" style="justify-content: center; margin-top: 10px">
              <button v-if="!recording && !audioUrl" class="btn btn-sm btn-primary" :disabled="recordStarting" @click="startRecord">
                {{ recordStarting ? '正在请求麦克风…' : '开始录音' }}
              </button>
              <button v-if="recording" class="btn btn-sm btn-primary" @click="stopRecord">结束录音</button>
              <button v-if="!recording && audioUrl" class="btn btn-sm" @click="resetTake">重新录制</button>
            </div>
            <audio v-if="audioUrl && !recording" :src="audioUrl" controls style="width: 100%; margin-top: 10px"></audio>
          </div>

          <button v-if="!result" class="btn btn-primary btn-block" style="margin-top: 12px"
                  :disabled="!audioUrl || recording || submitting" @click="submit">
            {{ submitting ? '正在提交…' : '提交打卡' }}
          </button>

          <div v-if="result" style="margin-top: 14px">
            <div class="row">
              <span class="tag tag-jade">已提交</span>
              <span class="small muted">老师确认后可见最终点评</span>
            </div>
            <div v-if="result.asrMessage" class="small" style="margin-top: 6px; color: var(--cinnabar)">
              {{ result.asrMessage }}
            </div>
            <div v-if="result.transcript" class="small muted" style="margin-top: 6px; word-break: break-word">
              识别到：{{ result.transcript }}
            </div>
            <button class="btn btn-sm btn-block" style="margin-top: 12px" @click="closeRecord">完成</button>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { api } from '../../../api'
import { isWechatBrowser, startRecorder, toWav } from '../../../utils/audio'
import { playTts, stopTts } from '../../../utils/tts'
import Icon from '../../../components/Icon.vue'
import Toast from '../../../components/Toast.vue'

const modes = ref([
  { key: 'AUDIO', label: '语音跟读', desc: '录一段发音' },
  { key: 'DICTATION', label: '听写训练', desc: '听音选词' },
  { key: 'SENTENCE', label: '句子测验', desc: '选词填空' },
  { key: 'QA', label: '语音问答', desc: '开口说完直接打分' }
])

const child = ref(null)
const items = ref([])
const assigned = ref([])
const assignedOpen = ref(false)
const toast = ref('')

const mode = ref('AUDIO')
const modeLabel = computed(() => modes.value.find((item) => item.key === mode.value)?.label || '互动打卡')

const quiz = ref(null)
const quizType = ref('')
const quizLoading = ref(false)
const quizSubmitting = ref(false)
const answers = ref([])
const quizScores = ref([])
const quizFeedback = ref([])
const quizStep = ref(0)
const quizResult = ref(null)
const qaRecording = ref(false)
const qaBusy = ref(false)
const qaStarting = ref(false)
const qaSeconds = ref(0)
const qaError = ref('')

const recordOpen = ref(false)
const recording = ref(false)
const recordStarting = ref(false)
const recordError = ref('')
const submitting = ref(false)
const seconds = ref(0)
const audioUrl = ref('')
const audioBlob = ref(null)
const result = ref(null)
const inWechat = isWechatBrowser()

let recordSession = null
let tick = null
let qaSession = null
let qaTimer = null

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

const currentQuestion = computed(() => quiz.value?.questions?.[quizStep.value] || null)
const progressPercent = computed(() => {
  const total = quiz.value?.questions?.length || 0
  return total ? Math.round(((quizStep.value + 1) / total) * 100) : 0
})
const answeredCurrent = computed(() => {
  if (!quiz.value) return false
  if (quizType.value === 'QA') return quizScores.value[quizStep.value] != null
  return !!answers.value[quizStep.value]
})
const allAnswered = computed(() => {
  const total = quiz.value?.questions?.length || 0
  if (!total) return false
  return Array.from({ length: total }).every((_, i) =>
    quizType.value === 'QA' ? quizScores.value[i] != null : !!answers.value[i])
})
const qaStatusText = computed(() => {
  if (qaBusy.value) return 'AI 正在识别并判断答得对不对…'
  if (qaStarting.value) return '正在请求麦克风权限…'
  if (qaRecording.value) return `正在录音 ${qaSeconds.value} 秒，说完点一下停止`
  if (quizFeedback.value[quizStep.value]) return '还想说得更好？点麦克风重新回答'
  return '点麦克风开口回答，说完再点一下停止'
})
const optionKey = (index) => 'ABCD'[index] || String(index + 1)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

// 截止时间：接口暂未下发时返回空，避免把正常测验误判成已截止
const dueOf = (item) => item.dueDate || item.deadline || item.dueAt || ''
const isExpired = (item) => {
  const raw = dueOf(item)
  if (!raw) return false
  const end = new Date(String(raw).replace(' ', 'T'))
  if (Number.isNaN(end.getTime())) return false
  // 只给日期时按当天 23:59 截止
  if (String(raw).length <= 10) end.setHours(23, 59, 59, 999)
  return end.getTime() < Date.now()
}

// 同名测验去重：标题 + 班级 + 截止日一致视为同一条
const assignedList = computed(() => {
  const seen = new Set()
  const list = []
  for (const item of assigned.value) {
    const key = [item.title || '', item.className || '', dueOf(item)].join('|')
    if (seen.has(key)) continue
    seen.add(key)
    list.push(item)
  }
  return list
})

// 默认只显示 2 条，点「查看全部」再展开
const assignedVisible = computed(() => (assignedOpen.value ? assignedList.value : assignedList.value.slice(0, 2)))

const load = async () => {
  try {
    const [info, list, quizList] = await Promise.all([
      api.parentChild(), api.parentCheckins(), api.parentQuizzes()
    ])
    child.value = info
    items.value = list
    assigned.value = quizList || []
  } catch (e) {
    notify(e.message)
  }
}

const prepareQuiz = (data) => {
  const total = data.questions?.length || 0
  quiz.value = data
  quizType.value = data.type
  quizResult.value = null
  quizStep.value = 0
  answers.value = new Array(total).fill('')
  quizScores.value = new Array(total).fill(null)
  quizFeedback.value = new Array(total).fill(null)
}

const startAssigned = async (item) => {
  if (isExpired(item)) {
    notify('这条测验已截止，等老师重新布置')
    return
  }
  try {
    const data = await api.parentQuiz(item.id)
    mode.value = data.type
    prepareQuiz(data)
  } catch (e) {
    notify(e.message)
  }
}

const switchMode = (key) => {
  if (mode.value === key) return
  mode.value = key
  resetQuiz()
}

const startQuiz = async () => {
  if (quiz.value && !window.confirm('重新生成会清空当前作答，确定吗？')) return
  quizLoading.value = true
  quizResult.value = null
  try {
    const data = await api.parentGenerateQuiz(mode.value)
    prepareQuiz(data)
  } catch (e) {
    notify(e.message)
  } finally {
    quizLoading.value = false
  }
}

const nextStep = () => {
  if (!quiz.value) return
  if (quizStep.value < quiz.value.questions.length - 1) quizStep.value += 1
}

const prevStep = () => {
  if (quizStep.value > 0) quizStep.value -= 1
}

const submitQuiz = async () => {
  if (!quiz.value || !allAnswered.value) return
  quizSubmitting.value = true
  try {
    quizResult.value = await api.parentSubmitQuiz(quiz.value.id, answers.value, quizScores.value)
    quiz.value = null
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    quizSubmitting.value = false
  }
}

const resetQuiz = () => {
  stopQaRecord(true)
  stopTts()
  quiz.value = null
  quizResult.value = null
  answers.value = []
  quizScores.value = []
  quizFeedback.value = []
  quizStep.value = 0
}

const speak = (text, lang) => {
  if (!text) return
  playTts(text, { lang, onError: () => notify('语音加载失败，请检查网络后再点一次') })
}

const stopQaRecord = (cancel = false) => {
  const session = qaSession
  qaSession = null
  qaRecording.value = false
  qaStarting.value = false
  if (qaTimer) {
    clearInterval(qaTimer)
    qaTimer = null
  }
  if (!session) return
  if (cancel) {
    session.cancel()
    return
  }
  session.stop().then((blob) => {
    if (!blob.size) {
      notify('没有录到声音，请靠近麦克风再说一次')
      return
    }
    scoreVoiceAnswer(blob)
  }).catch(() => {
    qaError.value = '录音处理失败，请重新录一次'
    notify(qaError.value)
  })
}

const toggleQaRecord = async () => {
  if (qaBusy.value || qaStarting.value) return
  qaError.value = ''
  if (qaRecording.value) {
    stopQaRecord()
    return
  }
  qaStarting.value = true
  try {
    qaSession = await startRecorder()
    qaRecording.value = true
    qaSeconds.value = 0
    qaTimer = setInterval(() => {
      qaSeconds.value += 1
      if (qaSeconds.value >= 30) stopQaRecord()
    }, 1000)
  } catch (e) {
    qaRecording.value = false
    qaError.value = e?.message || '无法访问麦克风，请允许麦克风权限后重试'
    notify(qaError.value)
  } finally {
    qaStarting.value = false
  }
}

const scoreVoiceAnswer = async (blob) => {
  qaBusy.value = true
  try {
    const wav = await toWav(blob)
    const file = new File([wav], `answer-${Date.now()}.wav`, { type: 'audio/wav' })
    const res = await api.parentVoiceScoreAudio(quiz.value.id, quizStep.value, file)
    answers.value[quizStep.value] = res.heard || ''
    quizScores.value[quizStep.value] = res.score
    quizFeedback.value[quizStep.value] = res
  } catch (e) {
    qaError.value = e.message
    notify(e.message)
  } finally {
    qaBusy.value = false
  }
}

const openRecord = () => {
  recordOpen.value = true
  result.value = null
  resetTake()
}

const releaseStream = () => {
  if (tick) {
    clearInterval(tick)
    tick = null
  }
  if (recordSession) {
    recordSession.cancel()
    recordSession = null
  }
  recording.value = false
  recordStarting.value = false
}

const startRecord = async () => {
  if (recording.value || recordStarting.value) return
  recordError.value = ''
  recordStarting.value = true
  try {
    recordSession = await startRecorder()
    recording.value = true
    seconds.value = 0
    tick = setInterval(() => (seconds.value += 1), 1000)
  } catch (e) {
    recording.value = false
    recordError.value = e?.message || '无法访问麦克风，请允许麦克风权限后重试'
    notify(recordError.value)
  } finally {
    recordStarting.value = false
  }
}

const stopRecord = () => {
  if (tick) {
    clearInterval(tick)
    tick = null
  }
  const session = recordSession
  recordSession = null
  recording.value = false
  if (!session) return
  session.stop().then((blob) => {
    if (!blob.size) {
      recordError.value = '没有录到声音，请靠近麦克风再说一次'
      notify(recordError.value)
      return
    }
    if (seconds.value < 1) seconds.value = 1
    audioBlob.value = blob
    if (audioUrl.value) URL.revokeObjectURL(audioUrl.value)
    audioUrl.value = URL.createObjectURL(blob)
  }).catch(() => {
    recordError.value = '录音保存失败，请重新录制'
    notify(recordError.value)
  })
}

const resetTake = () => {
  if (recordSession) {
    if (tick) {
      clearInterval(tick)
      tick = null
    }
    recordSession.cancel()
    recordSession = null
    recording.value = false
  }
  if (audioUrl.value && audioUrl.value.startsWith('blob:')) URL.revokeObjectURL(audioUrl.value)
  audioUrl.value = ''
  audioBlob.value = null
  seconds.value = 0
  recordError.value = ''
  recordStarting.value = false
}

const closeRecord = () => {
  resetTake()
  recordOpen.value = false
  result.value = null
}

const submit = async () => {
  if (!audioBlob.value) {
    notify('请先录制录音')
    return
  }
  submitting.value = true
  try {
    let file
    try {
      const wav = await toWav(audioBlob.value)
      file = new File([wav], `checkin-${Date.now()}.wav`, { type: 'audio/wav' })
    } catch (e) {
      const ext = audioBlob.value.type.includes('mp4') ? 'm4a' : 'webm'
      file = new File([audioBlob.value], `checkin-${Date.now()}.${ext}`, { type: audioBlob.value.type })
    }
    const uploaded = await api.uploadFile(file)
    result.value = await api.parentRecordCheckin({
      type: 'AUDIO',
      durationSec: Math.max(1, seconds.value),
      audioUrl: uploaded.url
    })
    if (result.value.asrMessage) {
      notify(result.value.asrMessage)
    }
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

// 家长端不再请求 /api/subject-profile：该接口仅对员工开放，家长账号访问会返回 403。
// 打卡模式直接使用上方 modes 的内置默认值，保证任务列表、打卡记录、录音提交流程不受影响。
onMounted(async () => {
  await load()
})
onUnmounted(() => {
  releaseStream()
  stopQaRecord(true)
  stopTts()
  if ('speechSynthesis' in window) window.speechSynthesis.cancel()
})
</script>

<style scoped>
.hero { margin-top: 4px; }
.hero-title { display: block; font-family: var(--kai); font-size: 20px; color: var(--pine-deep); letter-spacing: 1px; margin: 3px 0 6px; }
.mode-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 8px; margin-top: 12px; }
.assigned-row { display: flex; align-items: center; gap: 9px; margin-top: 8px; padding: 9px 10px; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--card); cursor: pointer; }
.assigned-row .meta { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.assigned-row .meta b { font-size: 13px; color: var(--ink); }
.assigned-row .meta span { font-size: 11px; }
/* 已截止的测验弱化展示，点击只提示不进入答题 */
.assigned-row.expired { opacity: .62; }
.assigned-row.expired .meta b { color: var(--ink-3); }.mode-item { text-align: left; background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 9px 10px; display: flex; flex-direction: column; gap: 2px; }
.mode-item b { font-size: 13px; color: var(--ink); }
.mode-item span { font-size: 10.5px; color: var(--ink-3); }
.mode-item.on { border-color: var(--pine); background: var(--jade-soft); }
.mode-item.on b { color: var(--pine-deep); }
.quiz-name { max-width: 58%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.quiz-count { font-size: 11.5px; font-weight: 600; color: var(--pine-deep); }
.quiz-progress { display: flex; flex-direction: column; gap: 6px; }
.bar { height: 5px; border-radius: 3px; background: var(--line); overflow: hidden; }
.bar i { display: block; height: 100%; border-radius: 3px; background: linear-gradient(90deg, var(--pine), var(--jade)); transition: width .25s ease; }
.q-card { margin-top: 12px; border: 1px solid var(--line); border-radius: var(--r-lg); padding: 14px 13px; background: var(--card); display: flex; flex-direction: column; align-items: center; text-align: center; }
.q-label { font-size: 12px; color: var(--ink-3); }
.q-sentence { margin-top: 10px; font-family: var(--kai); font-size: 19px; line-height: 1.6; color: var(--pine-deep); word-break: break-word; }
.q-hint { font-size: 11.5px; color: var(--ink-3); margin-top: 6px; }
.q-sub { font-size: 11.5px; color: var(--ink-3); margin-top: 6px; }
.speak-btn { margin-top: 12px; width: 62px; height: 62px; border-radius: 50%; border: none; background: var(--pine); color: #fff; display: grid; place-items: center; box-shadow: 0 6px 16px rgba(23, 82, 74, .24); transition: .15s; }
.speak-btn:active { transform: scale(.95); }
.listen-btn { margin-top: 10px; min-height: 34px; padding: 0 14px; border-radius: 17px; border: 1px solid var(--pine); background: var(--jade-soft); color: var(--pine-deep); font-size: 12.5px; display: inline-flex; align-items: center; gap: 5px; align-self: center; }
.listen-btn:active { opacity: .75; }
.listen-btn.small { min-height: 30px; padding: 0 11px; font-size: 11.5px; margin-top: 6px; }
.options { margin-top: 14px; width: 100%; display: grid; grid-template-columns: repeat(2, 1fr); gap: 8px; }
.opt { display: flex; align-items: center; gap: 8px; border: 1px solid var(--line); background: var(--card); border-radius: 12px; padding: 11px 10px; text-align: left; cursor: pointer; transition: .15s; }
.opt b { font-size: 14px; color: var(--ink); word-break: break-word; }
.opt-key { width: 20px; height: 20px; border-radius: 6px; background: var(--jade-soft); color: var(--pine-deep); font-size: 11px; display: grid; place-items: center; flex: none; }
.opt.on { border-color: var(--pine); background: var(--jade-soft); }
.opt.on .opt-key { background: var(--pine); color: #fff; }
.qa-area { margin-top: 14px; display: flex; flex-direction: column; align-items: center; }
.mic-btn { width: 78px; height: 78px; border-radius: 50%; border: none; background: var(--cinnabar); color: #fff; display: grid; place-items: center; box-shadow: 0 8px 20px rgba(192, 69, 47, .26); transition: .15s; }
.mic-btn.live { background: #8B3A26; animation: pulse 1.1s infinite; }
.mic-btn.busy { opacity: .6; }
@keyframes pulse { 0%, 100% { box-shadow: 0 0 0 0 rgba(192, 69, 47, .35); } 50% { box-shadow: 0 0 0 12px rgba(192, 69, 47, 0); } }
.qa-result { margin-top: 12px; width: 100%; border-radius: var(--r-sm); padding: 9px 11px; display: flex; flex-direction: column; gap: 2px; text-align: left; }
.qa-result b { font-size: 15px; }
.qa-result span { font-size: 11.5px; line-height: 1.5; }
.qa-result .heard { color: var(--ink-3); font-size: 10.5px; margin-top: 2px; word-break: break-word; }
.qa-error { margin-top: 6px; font-size: 11.5px; color: var(--cinnabar); line-height: 1.5; max-width: 280px; }
.qa-result.ok { background: var(--jade-soft); color: var(--pine-deep); }
.qa-result.no { background: var(--cinnabar-soft); color: #8B3A26; }
.quiz-actions { margin-top: 14px; }
.result-head { display: flex; align-items: center; gap: 11px; }
.result-list { margin-top: 10px; display: flex; flex-direction: column; gap: 8px; }
.result-row { display: flex; gap: 8px; align-items: flex-start; font-size: 12px; }
.result-row b { display: block; font-size: 12.5px; color: var(--ink); line-height: 1.5; }
.result-row .small { display: block; margin-top: 2px; }
.mark { width: 18px; height: 18px; border-radius: 50%; display: grid; place-items: center; font-size: 11px; flex: none; }
.mark.ok { background: var(--jade-soft); color: var(--jade); }
.mark.no { background: var(--cinnabar-soft); color: var(--cinnabar); }
.record-area { text-align: center; padding: 18px 0 8px; }
.wave { display: flex; align-items: center; justify-content: center; gap: 3px; height: 46px; }
.wave i { width: 4px; height: 10px; border-radius: 2px; background: var(--line-2); }
.wave.on i { background: var(--cinnabar); animation: wave .7s infinite ease-in-out; }
@keyframes wave { 0%, 100% { height: 8px; } 50% { height: 34px; } }
.record-status { font-size: 12px; color: var(--ink-3); margin-top: 8px; }
.score { width: 42px; height: 42px; border-radius: 50%; display: grid; place-items: center; font-family: var(--num); font-size: 15px; flex: none; }
.score.good { background: var(--jade-soft); color: var(--jade); }
.score.mid { background: var(--amber-soft); color: var(--amber); }
.score.low { background: var(--cinnabar-soft); color: var(--cinnabar); }
.score.none { background: var(--line); color: var(--ink-3); font-size: 13px; }
</style>
