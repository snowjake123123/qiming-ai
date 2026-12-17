<template>
  <div class="m-page">
    <button v-if="!active" class="btn btn-sm btn-ghost" style="margin-top: 4px" @click="router.back()">返回</button>

    <template v-if="!active">
      <div class="hero-card">
        <div class="row">
          <div>
            <div class="small" style="opacity: .8">课后动态测评</div>
            <b style="font-size: 18px">{{ childName }} 的学习报告</b>
          </div>
          <span class="spacer"></span>
          <div style="text-align: right">
            <b class="mono" style="font-size: 26px">{{ report.averageScore ?? '--' }}</b>
            <div class="small" style="opacity: .75">测评平均</div>
          </div>
        </div>
        <div class="hero-line" style="margin-top: 10px">{{ report.summary || '完成课后测评后，这里会显示孩子的阶段学习趋势。' }}</div>
        <div class="row" style="gap: 8px; margin-top: 10px; flex-wrap: wrap">
          <span class="hero-tag">剩余 {{ report.remainingLessons ?? '--' }} 节</span>
          <span class="hero-tag">到期 {{ report.daysLeft ?? '--' }} 天</span>
          <span v-if="report.weakDimensions?.length" class="hero-tag">
            薄弱：{{ dimensionLabel(report.weakDimensions[0].dimension) }}
          </span>
        </div>
      </div>

      <div v-if="report.renewalHint" class="m-card" style="margin-top: 10px">
        <div class="small" style="line-height: 1.7">{{ report.renewalHint }}</div>
        <button class="btn btn-sm btn-block" style="margin-top: 10px" @click="router.push('/m/child/orders')">
          查看课时与续费
        </button>
      </div>

      <div class="row" style="margin: 20px 2px 9px">
        <span class="m-sec" style="margin: 0">待完成（{{ pending.length }}）</span>
        <span class="spacer"></span>
        <button class="btn btn-sm btn-ghost" :disabled="loading" @click="load">{{ loading ? '刷新中…' : '刷新' }}</button>
      </div>
      <div class="m-list" style="gap: 9px">
        <div v-for="task in pending" :key="task.id" class="m-card task-card">
          <div class="row">
            <b style="font-size: 14px">{{ task.title }}</b>
            <span class="spacer"></span>
            <span class="tag" :class="task.overdue ? 'tag-cinnabar' : 'tag-amber'">
              {{ task.overdue ? '已过期' : '待完成' }}
            </span>
          </div>
          <div class="small muted" style="margin-top: 5px">
            {{ task.typeLabel }} · {{ task.questionCount }} 道题 · 截止 {{ task.dueDate || '—' }}
          </div>
          <button class="btn btn-sm btn-primary btn-block" style="margin-top: 10px" @click="start(task)">
            开始测评
          </button>
        </div>
        <div v-if="!pending.length" class="empty">
          <b>没有待完成的测评</b>老师结课后会自动下发，完成后这里会显示成绩
        </div>
      </div>

      <div class="m-sec">已完成（{{ done.length }}）</div>
      <div class="m-list" style="gap: 9px">
        <div v-for="task in done" :key="task.id" class="m-card task-card">
          <div class="row">
            <b style="font-size: 14px">{{ task.title }}</b>
            <span class="spacer"></span>
            <b class="mono" :style="{ color: scoreColor(task.score) }">{{ task.score ?? '—' }}</b>
          </div>
          <div class="small muted" style="margin-top: 4px">
            {{ task.typeLabel }} · 完成于 {{ formatTime(task.doneAt) }}
          </div>
        </div>
        <div v-if="!done.length" class="empty">
          <b>还没有完成记录</b>完成一次测评后，老师会看到结果并给出建议
        </div>
      </div>

      <Toast :text="toast" />
    </template>

    <template v-else>
      <div class="quiz-head">
        <button class="btn btn-sm btn-ghost" @click="closeQuiz">退出</button>
        <div class="quiz-progress">
          <b>{{ active.title }}</b>
          <span class="small muted">{{ index + 1 }} / {{ questions.length }}</span>
        </div>
        <span class="mono small">{{ answers.filter(Boolean).length }}/{{ questions.length }}</span>
      </div>

      <div v-if="result" class="m-card result-card">
        <div class="small muted">本次得分</div>
        <b class="mono" style="font-size: 40px" :style="{ color: scoreColor(result.score) }">{{ result.score }}</b>
        <div class="small muted">答对 {{ result.correctCount }} / {{ result.total }} 题</div>
        <div class="quiz-comment">{{ result.aiComment }}</div>
        <button class="btn btn-primary btn-block" style="margin-top: 12px" @click="finish">完成</button>
      </div>

      <template v-else>
        <div class="m-card question-card">
          <div class="small muted">第 {{ index + 1 }} 题 · {{ active.typeLabel }}</div>
          <template v-if="active.type === 'DICTATION'">
            <div class="word-play">
              <button class="play-btn" @click="playWord">▶</button>
              <div>
                <b>听发音，选单词</b>
                <div class="small muted">{{ current.hint || '点击播放，可重复听' }}</div>
              </div>
            </div>
            <div class="options">
              <button v-for="option in current.options || []" :key="option" class="option"
                      :class="{ on: answers[index] === option }" @click="pick(option)">{{ option }}</button>
            </div>
          </template>
          <template v-else-if="active.type === 'SENTENCE'">
            <b style="font-size: 16px">{{ current.sentence }}</b>
            <div class="small muted" style="margin-top: 4px">{{ current.hint }}</div>
            <div class="options">
              <button v-for="option in current.options || []" :key="option" class="option"
                      :class="{ on: answers[index] === option }" @click="pick(option)">{{ option }}</button>
            </div>
          </template>
          <template v-else-if="active.type === 'CHOICE'">
            <b style="font-size: 16px">{{ current.question }}</b>
            <div class="small muted" style="margin-top: 4px">{{ current.hint }}</div>
            <div class="options">
              <button v-for="option in current.options || []" :key="option" class="option"
                      :class="{ on: answers[index] === option }" @click="pick(option)">{{ option }}</button>
            </div>
          </template>
          <template v-else-if="active.type === 'JUDGE'">
            <b style="font-size: 16px">{{ current.question }}</b>
            <div class="small muted" style="margin-top: 4px">{{ current.hint }}</div>
            <div class="options">
              <button class="option" :class="{ on: answers[index] === '正确' }" @click="pick('正确')">正确</button>
              <button class="option" :class="{ on: answers[index] === '错误' }" @click="pick('错误')">错误</button>
            </div>
          </template>
          <template v-else-if="active.type === 'QA'">
            <b style="font-size: 16px">{{ current.question }}</b>
            <input v-model.trim="answers[index]" class="input" style="margin-top: 12px" placeholder="输入孩子的回答" />
          </template>
          <template v-else>
            <b style="font-size: 16px">{{ current.task }}</b>
            <div class="small muted" style="margin-top: 4px">{{ current.tip }}</div>
            <button class="btn btn-sm" style="margin-top: 12px" @click="pick('已完成')">标记已完成</button>
          </template>
        </div>

        <div class="row" style="gap: 8px; margin-top: 12px">
          <button class="btn btn-sm" :disabled="index === 0" @click="index--">上一题</button>
          <span class="spacer"></span>
          <button v-if="index < questions.length - 1" class="btn btn-sm btn-primary" @click="next">下一题</button>
          <button v-else class="btn btn-sm btn-primary" :disabled="submitting" @click="submit">
            {{ submitting ? '提交中…' : '提交测评' }}
          </button>
        </div>
      </template>
    </template>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../../api'
import Toast from '../../../components/Toast.vue'

const router = useRouter()
const tasks = ref([])
const report = ref({})
const active = ref(null)
const questions = ref([])
const answers = ref([])
const index = ref(0)
const result = ref(null)
const submitting = ref(false)
const loading = ref(false)
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}
const pending = computed(() => tasks.value.filter((task) => task.status !== 'DONE'))
const done = computed(() => tasks.value.filter((task) => task.status === 'DONE'))
const childName = computed(() => report.value.studentName || '孩子')
const current = computed(() => questions.value[index.value] || {})
const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '—')
const scoreColor = (score) => (score == null ? 'var(--ink-2)' : score >= 85 ? 'var(--jade)' : score >= 60 ? 'var(--amber)' : 'var(--cinnabar)')
const dimensionLabel = (value) => ({
  READING: '阅读', WRITING: '写作', LISTENING: '听力', SPEAKING: '口语'
}[value] || value || '—')

const load = async () => {
  loading.value = true
  try {
    const [taskData, reportData] = await Promise.all([api.parentAssessments(), api.parentLearningReport()])
    tasks.value = taskData || []
    report.value = reportData || {}
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const start = async (task) => {
  try {
    const quiz = await api.parentQuiz(task.quizId)
    active.value = { ...task, title: quiz.title || task.title }
    questions.value = quiz.questions || []
    answers.value = new Array(questions.value.length).fill('')
    index.value = 0
    result.value = null
  } catch (e) {
    notify(e.message)
  }
}

const pick = (value) => {
  answers.value[index.value] = value
}

const next = () => {
  if (index.value < questions.value.length - 1) index.value++
}

const playWord = () => {
  const word = current.value.word || current.value.hint
  if (!word) {
    notify('这道题没有发音')
    return
  }
  const url = api.ttsUrl(word, 'en')
  if (url) new Audio(url).play().catch(() => notify('播放失败，请检查网络'))
}

const submit = async () => {
  if (!active.value) return
  if (answers.value.some((answer) => !answer)) {
    notify('还有题目没有作答')
    return
  }
  submitting.value = true
  try {
    result.value = await api.parentSubmitQuiz(active.value.quizId, answers.value, [])
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

const closeQuiz = () => {
  active.value = null
  result.value = null
}

const finish = async () => {
  closeQuiz()
  await load()
}

// 手机端从后台切回页面时不会重新挂载，回到前台再拉一次，保证老师刚下发的测评能出现在「待完成」里
const onVisible = () => {
  if (document.visibilityState === 'visible' && !active.value) load()
}

onMounted(() => {
  load()
  document.addEventListener('visibilitychange', onVisible)
})

onBeforeUnmount(() => document.removeEventListener('visibilitychange', onVisible))
</script>

<style scoped>
.hero-card {
  border-radius: 16px;
  padding: 16px;
  background: linear-gradient(135deg, var(--pine), var(--jade) 65%, #3C8B65);
  color: #F6F1E4;
  box-shadow: 0 10px 24px rgba(23, 82, 74, .24);
  margin-top: 8px;
}
.hero-tag {
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(255, 255, 255, .16);
  font-size: 11.5px;
}
.hero-line { font-size: 13px; line-height: 1.7; opacity: .92; }
.task-card { display: flex; flex-direction: column; }
.quiz-head { display: flex; align-items: center; gap: 10px; margin-top: 6px; }
.quiz-progress { flex: 1; text-align: center; display: flex; flex-direction: column; gap: 2px; }
.question-card { margin-top: 12px; }
.word-play { display: flex; align-items: center; gap: 12px; margin-top: 14px; }
.play-btn {
  width: 54px; height: 54px; border-radius: 50%; border: none;
  background: var(--pine); color: #fff; font-size: 20px;
}
.options { display: flex; flex-direction: column; gap: 8px; margin-top: 14px; }
.option {
  padding: 12px 14px; border-radius: var(--r-sm); border: 1px solid var(--line);
  background: #fff; text-align: left; font-size: 14px; color: var(--ink);
}
.option.on { border-color: var(--jade); background: var(--jade-soft); color: var(--pine-deep); font-weight: 600; }
.result-card { margin-top: 14px; text-align: center; }
.quiz-comment {
  margin-top: 10px; padding: 10px 12px; border-radius: var(--r-sm);
  background: var(--paper); font-size: 12.5px; line-height: 1.7; text-align: left; color: var(--ink-2);
}
</style>
