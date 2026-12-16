<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">课后测验成绩</div>
        <div class="page-sub">
          老师结课后自动按班级出题并下发给家长，家长完成后回写成绩；结果直接进入学情与续费支撑，形成「上课—测评—反馈—续费」闭环
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="reminding" @click="remindAll">{{ reminding ? '发送中…' : '一键提醒未完成' }}</button>
        <button class="btn btn-sm btn-primary" @click="openManual">手动布置测评</button>
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <div class="grid grid-4">
      <div class="metric accent">
        <div class="m-label">待完成</div>
        <div class="m-value">{{ stats.pending || 0 }}<small>份</small></div>
        <div class="m-hint">已过期 {{ stats.expired || 0 }} 份待补交</div>
      </div>
      <div class="metric">
        <div class="m-label">完成率</div>
        <div class="m-value">{{ stats.completionRate || 0 }}<small>%</small></div>
        <div class="m-hint muted">已完成 {{ stats.done || 0 }} / 已下发 {{ stats.issued ?? stats.total ?? 0 }} 份</div>
      </div>
      <div class="metric">
        <div class="m-label">平均分</div>
        <div class="m-value">{{ stats.averageScore || 0 }}<small>分</small></div>
        <div class="m-hint">已完成 {{ stats.done || 0 }} 份</div>
      </div>
      <div class="metric">
        <div class="m-label">需重点关注</div>
        <div class="m-value">{{ stats.atRisk || 0 }}<small>人</small></div>
        <div class="m-hint">低分或超期未完成</div>
      </div>
    </div>

    <div class="card pad-sm" style="margin-top: 14px">
      <div class="row" style="gap: 10px; flex-wrap: wrap">
        <div class="seg">
          <button :class="{ on: filter.status === 'ALL' }" @click="setStatus('ALL')">全部</button>
          <button :class="{ on: filter.status === 'PENDING' }" @click="setStatus('PENDING')">待完成</button>
          <button :class="{ on: filter.status === 'EXPIRED' }" @click="setStatus('EXPIRED')">已过期</button>
          <button :class="{ on: filter.status === 'DONE' }" @click="setStatus('DONE')">已完成</button>
        </div>
        <select v-model="filter.classId" class="select" style="width: 190px" @change="load">
          <option :value="null">全部班级</option>
          <option v-for="item in classes" :key="item.id" :value="item.id">{{ item.name }}</option>
        </select>
        <span class="spacer"></span>
        <span class="small muted">测评由结课自动生成，缺测评的课次系统每 10 分钟自动补一次；也可以手动布置一次</span>
      </div>
    </div>

    <div class="card" style="margin-top: 14px; padding: 0; overflow: hidden">
      <div class="table-wrap">
        <table class="table">
          <thead>
          <tr>
            <th>学员</th>
            <th>班级</th>
            <th>测评</th>
            <th>截止</th>
            <th>状态 / 得分</th>
            <th>来源</th>
            <th style="text-align: right">操作</th>
          </tr>
          </thead>
          <tbody>
          <tr v-for="row in items" :key="row.id">
            <td>
              <div class="name">{{ row.studentName || '—' }}</div>
              <div class="small muted">{{ row.typeLabel }} · {{ row.questionCount }} 道题</div>
            </td>
            <td class="small">{{ row.className || '未分班' }}</td>
            <td>
              <b class="small">{{ row.title }}</b>
            </td>
            <td class="small" :class="{ 'text-danger': row.overdue }">
              {{ row.dueDate || '—' }}
              <div v-if="row.overdue" class="small" style="color: var(--cinnabar)">已过期</div>
            </td>
            <td>
              <template v-if="row.status === 'DONE'">
                <b class="mono" :style="{ color: scoreColor(row.score) }">{{ row.score ?? '—' }}</b>
                <span class="tag tag-jade" style="margin-left: 6px">已完成</span>
              </template>
              <template v-else-if="row.status === 'EXPIRED'">
                <span class="tag" style="background: rgba(200, 60, 50, 0.12); color: var(--cinnabar)">已过期</span>
              </template>
              <span v-else class="tag tag-amber">待完成</span>
            </td>
            <td class="small muted">{{ row.source === 'LESSON' ? '结课自动' : '手动布置' }}</td>
            <td style="text-align: right">
              <div class="row" style="gap: 5px; justify-content: flex-end">
                <button v-if="row.status !== 'DONE'" class="btn btn-sm" @click="remind(row)">提醒家长</button>
                <button class="btn btn-sm" @click="openReport(row)">续费支撑</button>
              </div>
            </td>
          </tr>
          <tr v-if="!items.length">
            <td colspan="7">
              <div class="empty">
                <b>还没有测评任务</b>
                结束一节课后会自动生成课后测评；也可以点右上角「手动布置测评」
              </div>
            </td>
          </tr>
          </tbody>
        </table>
      </div>
    </div>

    <Drawer :open="reportOpen" title="续费支撑报告" @close="reportOpen = false">
      <div v-if="report" class="stack">
        <div class="row">
          <div>
            <b style="font-size: 16px">{{ report.studentName }}</b>
            <div class="small muted">{{ report.className || '未分班' }} · 剩余 {{ report.remainingLessons }} 节 · 到期 {{ report.daysLeft }} 天</div>
          </div>
          <span class="spacer"></span>
          <span class="tag" :class="riskTag(report.riskLevel)">{{ riskLabel(report.riskLevel) }}</span>
        </div>

        <div class="grid grid-3" style="gap: 8px">
          <div class="card pad-sm">
            <div class="small muted">测评平均</div>
            <b class="mono" style="font-size: 22px">{{ report.averageScore }}</b>
          </div>
          <div class="card pad-sm">
            <div class="small muted">最近一次</div>
            <b class="mono" style="font-size: 22px">{{ report.latestScore }}</b>
          </div>
          <div class="card pad-sm">
            <div class="small muted">薄弱项</div>
            <b class="small">{{ (report.weakDimensions || [])[0]?.dimension || '—' }}</b>
          </div>
        </div>

        <div>
          <div class="card-title">测评趋势</div>
          <Chart :option="reportOption" :height="180" />
        </div>

        <div>
          <div class="card-title">续费判断</div>
          <div class="info-line" style="margin-top: 8px">{{ report.reason }}</div>
          <div class="info-line" style="margin-top: 8px"><b>建议动作：</b>{{ report.suggestion }}</div>
          <div class="small muted" style="margin-top: 8px">系统已生成续费任务与负责人待办，可在「续费管理 / 待办中心」继续跟进。</div>
        </div>

        <div class="row" style="gap: 8px">
          <button class="btn btn-sm btn-primary" @click="goRenewals">去续费管理</button>
          <button class="btn btn-sm" @click="goStudent">查看学员档案</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="manualOpen" title="手动布置课后测评" @close="manualOpen = false">
      <div class="stack">
        <div class="field">
          <label>班级</label>
          <select v-model="manual.classId" class="select">
            <option :value="null">请选择班级</option>
            <option v-for="item in classes" :key="item.id" :value="item.id">{{ item.name }}</option>
          </select>
        </div>
        <div class="field">
          <label>测评类型</label>
          <select v-model="manual.type" class="select">
            <option value="DICTATION">听写</option>
            <option value="CHOICE">选择题</option>
            <option value="SENTENCE">句子练习</option>
            <option value="PRACTICE">口语练习</option>
          </select>
        </div>
        <div class="field">
          <label>测评标题（可选）</label>
          <input v-model.trim="manual.title" class="input" placeholder="如 Unit 3 课后巩固" />
        </div>
        <button class="btn btn-primary" :disabled="generating" @click="submitManual">
          {{ generating ? '生成中，请稍候…' : '生成并下发给家长' }}
        </button>
        <div class="small muted">系统会按班级教材生成一份测评，并给每位在读学员下发任务与家长消息。</div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import Chart from '../../components/Chart.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import { cssColor } from '../../theme'

const router = useRouter()
const loading = ref(false)
const reminding = ref(false)
const generating = ref(false)
const items = ref([])
const classes = ref([])
const stats = ref({})
const reportOpen = ref(false)
const report = ref(null)
const manualOpen = ref(false)
const toast = ref('')
const filter = reactive({ status: 'ALL', classId: null })
const manual = reactive({ classId: null, type: 'DICTATION', title: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}
const scoreColor = (score) => (score == null ? cssColor('--ink-2') : score >= 85 ? cssColor('--jade') : score >= 60 ? cssColor('--amber') : cssColor('--cinnabar'))
const riskLabel = (risk) => ({ HIGH: '高流失风险', MID: '需关注', LOW: '稳定' }[risk] || risk)
const riskTag = (risk) => ({ HIGH: 'tag-cinnabar', MID: 'tag-amber', LOW: 'tag-jade' }[risk] || 'tag-plain')

const reportOption = computed(() => {
  const trend = (report.value?.trend || []).slice().reverse()
  return {
    grid: { left: 32, right: 12, top: 16, bottom: 24 },
    tooltip: { trigger: 'axis' },
    xAxis: {
      type: 'category',
      data: trend.map((point) => (point.date ? String(point.date).slice(5) : '')),
      axisLabel: { fontSize: 10, color: '#7A7A6E' },
      axisLine: { lineStyle: { color: '#D8D2C0' } }
    },
    yAxis: {
      type: 'value', min: 0, max: 100,
      splitLine: { lineStyle: { color: '#EDE7D8' } },
      axisLabel: { fontSize: 10, color: '#7A7A6E' }
    },
    series: [{
      type: 'line', smooth: true, symbolSize: 6,
      data: trend.map((point) => point.score),
      lineStyle: { color: cssColor('--pine-hover'), width: 2 },
      itemStyle: { color: '#C25B3F' }
    }]
  }
})

const load = async () => {
  loading.value = true
  try {
    const [listData, statsData] = await Promise.all([
      api.assessments({
        status: filter.status === 'ALL' ? undefined : filter.status,
        classId: filter.classId || undefined
      }),
      api.assessmentStats()
    ])
    items.value = listData || []
    stats.value = statsData || {}
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const setStatus = (status) => {
  filter.status = status
  load()
}

const remind = async (row) => {
  try {
    await api.remindAssessments(row.id)
    notify('已给家长发送测评提醒')
  } catch (e) {
    notify(e.message)
  }
}

const remindAll = async () => {
  reminding.value = true
  try {
    const result = await api.remindAssessments()
    notify(`已提醒 ${result.sent || 0} 份未完成测评的家长`)
  } catch (e) {
    notify(e.message)
  } finally {
    reminding.value = false
  }
}

const openReport = async (row) => {
  try {
    report.value = await api.renewalSupport(row.studentId)
    reportOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

const openManual = async () => {
  manual.classId = filter.classId || classes.value[0]?.id || null
  manualOpen.value = true
}

const submitManual = async () => {
  if (!manual.classId) {
    notify('请选择班级')
    return
  }
  generating.value = true
  try {
    const result = await api.generateAssessment({
      classId: manual.classId, type: manual.type, title: manual.title
    })
    notify(`已生成并下发 ${result.created || 0} 份测评`)
    manualOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    generating.value = false
  }
}

const goRenewals = () => router.push('/pc/renewals')
const goStudent = () => router.push('/pc/students')

onMounted(async () => {
  try {
    classes.value = await api.classes()
  } catch (e) {
    /* 班级加载失败不影响看板 */
  }
  await load()
})
</script>
