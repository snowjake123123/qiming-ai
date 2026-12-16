<template>
  <div class="m-page">
    <div class="row" style="margin-bottom: 12px">
      <div class="chip-tabs" style="flex: 1; overflow-x: auto">
        <button v-for="t in tabs" :key="t.value" :class="{ on: tab === t.value }" @click="tab = t.value">{{ t.label }}</button>
      </div>
      <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
    </div>

    <div class="m-card hero">
      <div class="small" style="color: #B9C7BE">{{ rangeLabel }}</div>
      <div class="hero-main">
        <b class="mono">{{ mainValue }}</b>
        <span>{{ mainLabel }}</span>
      </div>
      <div class="hero-sub">
        <span v-for="(s, i) in subStats" :key="i">{{ s.label }} <b>{{ s.value }}</b></span>
      </div>
    </div>

    <div class="m-sec">{{ current.title }}</div>
    <div class="m-list">
      <div v-for="(row, i) in rows" :key="i" class="m-card row-card">
        <div class="row">
          <b class="small" style="flex: 1; min-width: 0">{{ row.name }}</b>
          <span class="mono small" :style="{ color: row.tone || 'var(--pine-deep)', fontWeight: 600 }">{{ row.highlight }}</span>
        </div>
        <div class="progress" style="margin-top: 7px">
          <i :style="{ width: row.percent + '%', background: row.barColor || 'var(--pine)' }"></i>
        </div>
        <div class="row small muted" style="margin-top: 6px; gap: 12px">
          <span v-for="(m, j) in row.meta" :key="j">{{ m }}</span>
        </div>
      </div>
      <div v-if="!rows.length" class="empty">
        {{ tab === 'assess' ? '还没有测评任务，老师结课后会自动生成' : '暂无数据，换个时间范围试试' }}
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const tabs = [
  { value: 'campus', label: '校区对比' },
  { value: 'channel', label: '渠道 ROI' },
  { value: 'teacher', label: '教师绩效' },
  { value: 'fill', label: '满班率' },
  { value: 'assess', label: '测评完成' }
]

const tab = ref('campus')
const loading = ref(false)
const toast = ref('')
const data = ref({})
const rows = ref([])

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const current = computed(() => tabs.find((t) => t.value === tab.value) || tabs[0])
const rangeLabel = computed(() => {
  if (tab.value === 'assess') return '全部已下发测评'
  return data.value.from && data.value.to ? `${data.value.from} 至 ${data.value.to}` : '本月'
})

const mainValue = computed(() => {
  if (tab.value === 'campus') return data.value.summary?.received ?? 0
  if (tab.value === 'channel') return data.value.summary?.roi ?? '—'
  if (tab.value === 'teacher') return data.value.summary?.finishedLessons ?? 0
  if (tab.value === 'assess') return `${data.value.completionRate ?? 0}%`
  return `${data.value.summary?.avgFillRate ?? 0}%`
})
const mainLabel = computed(() => ({
  campus: '净营收（毛实收 − 退费）', channel: '整体投入产出比', teacher: '完成课次', fill: '平均满班率',
  assess: '测评完成率（已完成 / 已下发）'
}[tab.value]))

const subStats = computed(() => {
  const s = data.value.summary || {}
  if (tab.value === 'campus') {
    return [
      { label: '在读', value: s.students ?? 0 },
      { label: '线索', value: s.newLeads ?? 0 },
      { label: '试听', value: s.trials ?? 0 },
      { label: '毛实收', value: s.grossReceived ?? 0 },
      { label: '退费', value: s.refunded ?? 0 }
    ]
  }
  if (tab.value === 'channel') {
    return [
      { label: '投入', value: s.totalCost ?? 0 },
      { label: '回收', value: s.totalRevenue ?? 0 },
      { label: '净增', value: s.netGain ?? 0 }
    ]
  }
  if (tab.value === 'teacher') {
    return [
      { label: '教师', value: s.teacherCount ?? 0 },
      { label: '人均课次', value: s.avgLessons ?? 0 }
    ]
  }
  if (tab.value === 'assess') {
    return [
      { label: '已下发', value: data.value.issued ?? 0 },
      { label: '已完成', value: data.value.done ?? 0 },
      { label: '待完成', value: data.value.pending ?? 0 }
    ]
  }
  return [
    { label: '班级', value: s.classCount ?? 0 },
    { label: '满班', value: s.fullClasses ?? 0 },
    { label: '低满', value: s.lowClasses ?? 0 }
  ]
})

const build = (raw) => {
  const items = raw?.items || []
  if (tab.value === 'assess') {
    // 按班级看测评完成率：已完成 / 已下发（已下发 = 已完成 + 待完成 + 已过期）
    return (raw?.byClass || []).map((r) => {
      const rate = r.completionRate ?? 0
      return {
        name: r.className,
        highlight: `${rate}%`,
        percent: Math.min(100, rate),
        barColor: rate >= 80 ? 'var(--jade)' : rate >= 50 ? 'var(--amber)' : 'var(--cinnabar)',
        meta: [`已下发 ${r.issued ?? 0}`, `已完成 ${r.done ?? 0}`, `待完成 ${r.pending ?? 0}`, `已过期 ${r.expired ?? 0}`]
      }
    })
  }
  if (tab.value === 'campus') {
    return items.map((r) => ({
      name: r.campusName,
      highlight: `¥${r.received}`,
      percent: Math.min(100, Math.round((Number(r.received) || 0) / Math.max(1, Number(items[0]?.received) || 1) * 100)),
      meta: [`在读 ${r.students}`, `线索 ${r.newLeads}`, `试听 ${r.trials}`, `出勤 ${r.attendanceRate}%`]
    }))
  }
  if (tab.value === 'channel') {
    const max = Math.max(1, ...items.map((r) => Number(r.revenue) || 0))
    return items.map((r) => ({
      name: r.name,
      highlight: r.roi == null ? '未投成本' : `ROI ${r.roi}`,
      percent: Math.round((Number(r.revenue) || 0) / max * 100),
      barColor: Number(r.roi) >= 1 ? 'var(--jade)' : 'var(--amber)',
      meta: [`投入 ${r.cost}`, `线索 ${r.leads}`, `签约 ${r.signed}`, `回收 ${r.revenue}`]
    }))
  }
  if (tab.value === 'teacher') {
    return items.map((r) => ({
      name: r.teacherName,
      highlight: `${r.finishedLessons} 节 · ${r.hours}h`,
      percent: Math.min(100, Math.round(r.attendanceRate || 0)),
      meta: [`学员 ${r.students}`, `出勤 ${r.attendanceRate}%`, `打卡均分 ${r.avgCheckinScore}`, `反馈 ${r.feedbackCount}`]
    }))
  }
  return items.map((r) => ({
    name: r.name,
    highlight: `${r.students}/${r.capacity} · ${r.fillRate}%`,
    percent: Math.min(100, r.fillRate || 0),
    barColor: r.status === 'FULL' ? 'var(--cinnabar)' : r.status === 'LOW' ? 'var(--amber)' : 'var(--jade)',
    meta: [r.campusName, r.teacherName || '待分配', r.courseName || ''].filter(Boolean)
  }))
}

const load = async () => {
  loading.value = true
  try {
    let raw
    if (tab.value === 'campus') raw = await api.campusCompare()
    else if (tab.value === 'channel') raw = await api.channelRoi()
    else if (tab.value === 'teacher') raw = await api.teacherPerformance()
    else if (tab.value === 'assess') raw = await api.assessmentStats()
    else raw = await api.fillRate()
    data.value = raw || {}
    rows.value = build(raw)
  } catch (e) {
    rows.value = []
    notify(e.message)
  } finally {
    loading.value = false
  }
}

watch(tab, load)
onMounted(load)
</script>

<style scoped>
.hero { background: linear-gradient(150deg, var(--pine-hover), var(--pine-deep)); color: var(--on-dark); border: none; }
.hero-main { display: flex; align-items: baseline; gap: 8px; margin-top: 6px; }
.hero-main b { font-size: 30px; }
.hero-main span { font-size: 12px; color: #B9C7BE; }
.hero-sub { display: flex; gap: 16px; margin-top: 10px; flex-wrap: wrap; font-size: 11.5px; color: #B9C7BE; }
.hero-sub b { color: var(--on-dark); margin-left: 3px; }
.row-card { padding: 12px 14px; }
</style>
