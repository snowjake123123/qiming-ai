<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">成长档案</div>
        <div class="page-sub">把一个学期的变化，变成家长看得懂的图</div>
      </div>
      <div class="page-actions">
        <select v-model="studentId" class="select" style="width: 170px" @change="load">
          <option v-for="s in students" :key="s.id" :value="s.id">{{ s.name }} · {{ s.className }}</option>
        </select>
        <button class="btn btn-sm" @click="printPage"><Icon name="chart" :size="14" /> 打印档案</button>
      </div>
    </div>

    <div class="grid grid-3" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">能力均分</div>
        <div class="m-value">{{ currentAvg }}<small>分</small></div>
        <div class="m-hint">六维平均</div>
      </div>
      <div class="metric">
        <div class="m-label">进步最快</div>
        <div class="m-value" style="font-size: 22px">{{ fastest.label || '—' }}</div>
        <div class="m-hint">+{{ fastest.delta || 0 }} 分</div>
      </div>
      <div class="metric">
        <div class="m-label">连续打卡</div>
        <div class="m-value">{{ student?.continueSignDays ?? 0 }}<small>天</small></div>
        <div class="m-hint">{{ student?.rankLevel || '' }}</div>
      </div>
    </div>

    <div class="split">
      <div class="stack">
        <div class="card">
          <div class="card-title">能力雷达 <span class="spacer"></span><span class="small muted">{{ term }}</span></div>
          <Chart v-if="radarOption" :option="radarOption" :height="300" />
          <div v-else class="empty">暂无能力数据</div>
        </div>
        <div class="card">
          <div class="card-title">学期趋势 <span class="spacer"></span><span class="small muted">每周综合能力</span></div>
          <Chart v-if="trendOption" :option="trendOption" :height="240" />
          <div v-else class="empty">暂无趋势数据</div>
        </div>
      </div>

      <div class="stack">
        <div class="card">
          <div class="card-title">六维得分</div>
          <div class="dim-list">
            <div v-for="dim in radar" :key="dim.dimension" class="dim-row">
              <span class="dim-name">{{ dim.label }}</span>
              <div class="progress"><i :style="{ width: dim.score + '%', background: dim.score >= 80 ? cssColor('--jade') : dim.score >= 65 ? cssColor('--amber') : cssColor('--cinnabar') }"></i></div>
              <span class="mono dim-score">{{ dim.score }}</span>
            </div>
          </div>
        </div>

        <div class="card">
          <div class="card-title">打卡评分走势</div>
          <Chart v-if="checkinOption" :option="checkinOption" :height="190" />
          <div v-else class="empty">暂无打卡数据</div>
        </div>

        <div class="card">
          <div class="row" style="margin-bottom: 8px">
            <b style="font-size: 13.5px">AI 学期总结</b>
            <span class="spacer"></span>
            <button class="btn btn-sm" :disabled="aiLoading" @click="generateSummary">
              {{ aiLoading ? '生成中…' : '生成总结' }}
            </button>
          </div>
          <AiBlock :text="summary" :source="summarySource" :loading="aiLoading" />
          <div v-if="!summary && !aiLoading" class="empty" style="padding: 16px">生成一段可直接发给家长的学期总结</div>
          <ul v-if="suggestions.length" class="suggest-list">
            <li v-for="s in suggestions" :key="s">{{ s }}</li>
          </ul>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Chart from '../../components/Chart.vue'
import AiBlock from '../../components/AiBlock.vue'
import Toast from '../../components/Toast.vue'
import { cssColor } from '../../theme'

const students = ref([])
const studentId = ref(null)
const student = ref(null)
const radar = ref([])
const trend = ref([])
const checkinTrend = ref([])
const term = ref('本学期')
const summary = ref('')
const suggestions = ref([])
const summarySource = ref('')
const aiLoading = ref(false)
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const currentAvg = computed(() => {
  if (!radar.value.length) return 0
  return Math.round(radar.value.reduce((s, d) => s + d.score, 0) / radar.value.length)
})

const fastest = computed(() => {
  if (!trend.value.length) return {}
  const first = trend.value[0]?.score || 0
  const last = trend.value[trend.value.length - 1]?.score || 0
  return { label: '综合能力', delta: Math.round(last - first) }
})

const radarOption = computed(() => {
  if (!radar.value.length) return null
  return {
    radar: {
      indicator: radar.value.map((d) => ({ name: d.label, max: 100 })),
      radius: '66%',
      splitArea: { areaStyle: { color: [cssColor('--table-hover'), cssColor('--card')] } },
      axisName: { color: '#5A6358', fontSize: 12 },
      splitLine: { lineStyle: { color: cssColor('--line') } },
      axisLine: { lineStyle: { color: cssColor('--line') } }
    },
    series: [{
      type: 'radar',
      data: [{ value: radar.value.map((d) => d.score), name: '当前能力' }],
      symbolSize: 5,
      lineStyle: { color: cssColor('--cinnabar'), width: 2 },
      itemStyle: { color: cssColor('--cinnabar') },
      areaStyle: { color: 'rgba(192,69,47,.16)' }
    }]
  }
})

const trendOption = computed(() => {
  if (!trend.value.length) return null
  return {
    grid: { left: 38, right: 16, top: 20, bottom: 28 },
    xAxis: { type: 'category', data: trend.value.map((t) => t.date.slice(5)), axisLine: { lineStyle: { color: cssColor('--line-2') } }, axisLabel: { color: cssColor('--c-muted'), fontSize: 11 } },
    yAxis: { type: 'value', min: 40, max: 100, splitLine: { lineStyle: { color: cssColor('--c-surface-3') } }, axisLabel: { color: cssColor('--c-muted'), fontSize: 11 } },
    tooltip: { trigger: 'axis' },
    series: [{
      type: 'line', smooth: true, data: trend.value.map((t) => t.score),
      lineStyle: { color: cssColor('--pine'), width: 2.5 }, itemStyle: { color: cssColor('--pine') },
      areaStyle: { color: 'rgba(23,82,74,.10)' }
    }]
  }
})

const checkinOption = computed(() => {
  if (!checkinTrend.value.length) return null
  return {
    grid: { left: 34, right: 12, top: 14, bottom: 24 },
    xAxis: { type: 'category', data: checkinTrend.value.map((t) => t.date.slice(5)), axisLabel: { color: cssColor('--c-muted'), fontSize: 10 }, axisLine: { lineStyle: { color: cssColor('--line-2') } } },
    yAxis: { type: 'value', min: 40, max: 100, splitLine: { lineStyle: { color: cssColor('--c-surface-3') } }, axisLabel: { color: cssColor('--c-muted'), fontSize: 10 } },
    tooltip: { trigger: 'axis' },
    series: [{
      type: 'line', smooth: true, data: checkinTrend.value.map((t) => t.score),
      lineStyle: { color: '#A97417', width: 2 }, itemStyle: { color: '#A97417' },
      areaStyle: { color: 'rgba(169,116,23,.12)' }
    }]
  }
})

const load = async () => {
  if (!studentId.value) return
  try {
    const list = students.value
    student.value = list.find((s) => s.id === Number(studentId.value)) || null
    const data = await api.growth(studentId.value)
    radar.value = data.radar || []
    trend.value = data.trend || []
    checkinTrend.value = data.checkinTrend || []
    term.value = data.term || '本学期'
    summary.value = ''
    suggestions.value = []
  } catch (e) {
    notify(e.message)
  }
}

const generateSummary = async () => {
  if (!radar.value.length) return
  aiLoading.value = true
  summary.value = ''
  try {
    const scores = {}
    radar.value.forEach((d) => (scores[d.dimension.toLowerCase()] = d.score))
    const data = await api.aiAssessmentReview({ studentId: Number(studentId.value), scores })
    summary.value = data.review
    suggestions.value = data.suggestions || []
    summarySource.value = data.source
  } catch (e) {
    notify(e.message)
  } finally {
    aiLoading.value = false
  }
}

const printPage = () => window.print()

onMounted(async () => {
  try {
    students.value = await api.students({})
    if (students.value.length) {
      studentId.value = students.value[0].id
      await load()
    }
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
.dim-list { display: flex; flex-direction: column; gap: 10px; margin-top: 12px; }
.dim-row { display: grid; grid-template-columns: 44px 1fr 32px; align-items: center; gap: 10px; }
.dim-name { font-size: 12.5px; color: var(--ink-2); }
.dim-score { text-align: right; font-size: 13px; color: var(--pine-deep); }
.suggest-list { margin-top: 10px; display: flex; flex-direction: column; gap: 6px; }
.suggest-list li { font-size: 12.5px; color: var(--ink-2); padding-left: 14px; position: relative; }
.suggest-list li::before { content: ""; position: absolute; left: 2px; top: 8px; width: 5px; height: 5px; border-radius: 50%; background: var(--cinnabar); }
</style>
