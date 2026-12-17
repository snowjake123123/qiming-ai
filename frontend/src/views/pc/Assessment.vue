<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">新生潜能测评</div>
        <div class="page-sub">六维打分，生成可直接给家长看的测评报告</div>
      </div>
      <div class="page-actions">
        <select v-model="studentId" class="select" style="width: 180px" @change="loadHistory">
          <option v-for="s in students" :key="s.id" :value="s.id">{{ s.name }} · {{ s.className }}</option>
        </select>
        <button class="btn btn-primary btn-sm" :disabled="loading || !studentId" @click="create">
          <Icon name="spark" :size="14" /> {{ loading ? '生成中…' : '生成测评报告' }}
        </button>
      </div>
    </div>

    <div class="split">
      <div class="card">
        <div class="card-title">六维打分 <span class="spacer"></span><span class="small muted">拖动滑块或直接输入</span></div>
        <div class="slider-list">
          <div v-for="dim in dims" :key="dim.key" class="slider-row">
            <span class="dim-label">{{ dim.label }}</span>
            <input type="range" min="0" max="100" v-model.number="scores[dim.key]" class="range" />
            <input type="number" min="0" max="100" v-model.number="scores[dim.key]" class="input num-input" />
          </div>
        </div>
        <div class="info-line" style="margin-top: 14px">
          总分 {{ average }} 分 · 预计等级：{{ predictedLevel }}
        </div>
        <div class="stack" style="margin-top: 16px">
          <div class="card-title">历史测评</div>
          <button v-for="a in history" :key="a.id" class="history-item" @click="showHistory(a)">
            <div class="row">
              <b class="small">{{ a.studentName }}</b>
              <span class="spacer"></span>
              <span class="tag tag-amber">{{ a.total }} 分</span>
            </div>
            <div class="small muted">{{ a.assessDate }} · {{ a.level }}</div>
          </button>
          <div v-if="!history.length" class="empty" style="padding: 18px">暂无历史测评</div>
        </div>
      </div>

      <div class="stack">
        <div class="card">
          <div class="row">
            <div>
              <div class="small muted">测评报告</div>
              <b style="font-size: 16px">{{ report?.studentName || '待生成' }}</b>
            </div>
            <span class="spacer"></span>
            <span v-if="report" class="tag tag-jade">{{ report.level }}</span>
          </div>
          <Chart v-if="radarOption" :option="radarOption" :height="280" />
          <div v-else class="empty" style="padding: 40px 12px">
            <b>报告预览</b>生成后显示能力雷达、AI 解读与建议
          </div>
        </div>

        <div class="card" v-if="report">
          <div class="card-title">AI 解读</div>
          <AiBlock :text="report.aiReview" />
          <div class="suggest" v-if="report.suggestions?.length">
            <b class="small">给家长的建议</b>
            <ol>
              <li v-for="(s, i) in report.suggestions" :key="i">{{ s }}</li>
            </ol>
          </div>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Chart from '../../components/Chart.vue'
import AiBlock from '../../components/AiBlock.vue'
import Toast from '../../components/Toast.vue'
import { cssColor } from '../../theme'

const dims = [
  { key: 'listening', label: '听力理解' },
  { key: 'speaking', label: '口语表达' },
  { key: 'reading', label: '阅读解码' },
  { key: 'phonics', label: '自然拼读' },
  { key: 'confidence', label: '表达自信' },
  { key: 'habit', label: '学习习惯' }
]

const students = ref([])
const studentId = ref(null)
const scores = reactive({ listening: 78, speaking: 80, reading: 70, phonics: 74, confidence: 76, habit: 82 })
const report = ref(null)
const history = ref([])
const loading = ref(false)
const toast = ref('')

const average = computed(() => Math.round(dims.reduce((sum, d) => sum + Number(scores[d.key] || 0), 0) / dims.length))
const predictedLevel = computed(() => (average.value >= 85 ? '优势突出 · 进阶型' : average.value >= 72 ? '稳步上升 · 潜力型' : average.value >= 60 ? '基础巩固 · 待唤醒' : '启蒙起步 · 需陪伴'))

const radarOption = computed(() => {
  const data = report.value?.scores
  if (!data) return null
  return {
    radar: {
      indicator: dims.map((d) => ({ name: d.label, max: 100 })),
      radius: '64%',
      splitArea: { areaStyle: { color: [cssColor('--table-hover'), cssColor('--card')] } },
      axisName: { color: '#5A6358', fontSize: 11 },
      splitLine: { lineStyle: { color: cssColor('--line') } },
      axisLine: { lineStyle: { color: cssColor('--line') } }
    },
    series: [{
      type: 'radar',
      data: [{ value: dims.map((d) => data[d.key] || 0), name: '六维得分' }],
      lineStyle: { color: cssColor('--cinnabar'), width: 2 },
      itemStyle: { color: cssColor('--cinnabar') },
      areaStyle: { color: 'rgba(192,69,47,.16)' }
    }]
  }
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const loadHistory = async () => {
  try {
    history.value = await api.potentialAssessments({ studentId: studentId.value || undefined })
  } catch (e) {
    notify(e.message)
  }
}

const create = async () => {
  loading.value = true
  try {
    report.value = await api.createPotentialAssessment({ studentId: studentId.value, scores: { ...scores } })
    notify('测评报告已生成')
    loadHistory()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const showHistory = (a) => {
  report.value = a
}

onMounted(async () => {
  try {
    students.value = await api.students({})
    if (students.value.length) studentId.value = students.value[0].id
    await loadHistory()
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
.slider-list { display: flex; flex-direction: column; gap: 14px; margin-top: 16px; }
.slider-row { display: grid; grid-template-columns: 72px 1fr 62px; align-items: center; gap: 12px; }
.dim-label { font-size: 12.5px; color: var(--ink-2); }
.range { width: 100%; accent-color: var(--cinnabar); }
.num-input { text-align: center; padding: 5px 6px; }
.history-item { text-align: left; border: 1px solid var(--line); background: #fff; border-radius: var(--r-sm); padding: 9px 11px; }
.history-item:hover { border-color: var(--pine); }
.suggest { margin-top: 12px; }
.suggest ol { margin-top: 6px; display: flex; flex-direction: column; gap: 5px; counter-reset: item; }
.suggest li { font-size: 12.5px; color: var(--ink-2); padding-left: 18px; position: relative; }
.suggest li::before { counter-increment: item; content: counter(item); position: absolute; left: 0; top: 1px; width: 14px; height: 14px; border-radius: 4px; background: var(--pine-soft); color: var(--pine); font-size: 10px; display: grid; place-items: center; }
</style>
