<template>
  <!-- 直接挂到 body，避开 PcLayout 祖先的 transform / filter / contain 对 fixed 层叠上下文的影响 -->
  <Teleport to="body">
    <div ref="root" class="tv" role="region" aria-label="经营数据大屏">
    <header class="tv-head">
      <div class="brand">
        <span class="seal" aria-hidden="true">启明</span>
        <div class="brand-text">
          <h1>经营数据大屏</h1>
          <p>
            {{ data.campusName || '全部校区' }}<i class="dot" aria-hidden="true"></i>
            近 {{ data.days || 7 }} 天 · 截至 {{ rangeEnd }}
          </p>
        </div>
      </div>

      <div class="clock" aria-hidden="true">
        <b>{{ clockTime }}</b>
        <span>{{ clockDate }}</span>
      </div>

      <div class="tools">
        <button type="button" class="tool" @click="togglePlay">{{ playing ? '暂停轮播' : '继续轮播' }}</button>
        <button type="button" class="tool" title="上一屏" @click="prev">‹ 上一屏</button>
        <button type="button" class="tool" title="下一屏" @click="next">下一屏 ›</button>
        <button type="button" class="tool" @click="toggleFullscreen">{{ fullscreen ? '退出全屏' : '全屏显示' }}</button>
        <button v-if="canManageShare && !shareMode" type="button" class="tool"
                :disabled="shareLoading" @click="openSharePanel">
          投屏链接
        </button>
        <button type="button" class="tool primary" :disabled="loading" @click="load()">
          {{ loading ? '刷新中…' : '立即刷新' }}
        </button>
        <span v-if="shareMode" class="share-badge" role="status">投屏只读</span>
        <button v-else type="button" class="tool" @click="exitBoard">退出大屏</button>
      </div>
    </header>

    <div v-if="sharePanelOpen" class="share-mask" @click.self="sharePanelOpen = false">
      <div class="share-panel" role="dialog" aria-modal="true" aria-label="投屏链接管理">
        <div class="share-panel-head">
          <b>投屏链接管理</b>
          <button type="button" class="tool" @click="sharePanelOpen = false">关闭</button>
        </div>
        <p class="share-panel-tip">
          电视浏览器打开链接即可免登录只读查看本机构全部校区；链接包含机构只读凭证，请勿公开传播。
        </p>
        <input class="share-input" :value="shareUrl" readonly placeholder="点击「刷新链接」生成" aria-label="投屏链接" />
        <div class="share-actions">
          <button type="button" class="tool" :disabled="shareLoading" @click="loadShareLink">
            {{ shareLoading ? '生成中…' : '刷新链接' }}
          </button>
          <button type="button" class="tool" :disabled="shareLoading || !shareUrl" @click="copyShareUrl">复制链接</button>
          <button type="button" class="tool danger" :disabled="shareResetting" @click="resetShareLink">
            {{ shareResetting ? '重置中…' : '重置投屏码' }}
          </button>
        </div>
        <p class="share-panel-tip">重置后旧链接立即失效，电视需重新打开新链接；不影响账号登录与校区锁定。</p>
      </div>
    </div>

    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="notice" role="status">{{ notice }}</p>

    <main class="tv-body">
      <section class="stage panel">
        <nav class="tabs" aria-label="大屏轮播内容">
          <button v-for="(slide, index) in slides" :key="slide.key" type="button" class="tab"
                  :class="{ on: active === index }" :aria-current="active === index ? 'true' : 'false'"
                  @click="jump(index)">
            <i class="bar" aria-hidden="true"></i>{{ slide.label }}
          </button>
          <span class="tabs-tip">{{ playing ? '自动轮播 · 每 15 秒切屏' : '已暂停轮播' }}</span>
        </nav>

        <div class="stage-body">
          <!-- ① 概览：核心 KPI + 风险提醒 -->
          <div v-show="active === 0" class="slide">
            <div class="kpi-grid">
              <div v-for="item in kpiCards" :key="item.key" class="kpi" :class="item.tone">
                <span class="kpi-label">{{ item.label }}</span>
                <strong class="kpi-value">{{ item.value }}<small>{{ item.unit }}</small></strong>
                <span class="kpi-hint">{{ item.hint }}</span>
              </div>
            </div>
            <div class="risk-block">
              <h2 class="block-title">风险提醒 <em>需要校长关注 {{ visibleRiskCards.length }} 件事</em></h2>
              <div class="risk-grid">
                <div v-for="item in visibleRiskCards" :key="item.key" class="risk warn">
                  <span class="risk-label">{{ item.label }}</span>
                  <b class="risk-value">{{ item.value }}<small>{{ item.unit }}</small></b>
                  <span class="risk-hint">{{ item.hint }}</span>
                </div>
                <p v-if="!visibleRiskCards.length" class="empty risk-empty">当前没有需要校长重点关注的风险项</p>
              </div>
            </div>
          </div>

          <!-- ② 趋势：近 N 天线索 / 试听 / 报名 / 实收 -->
          <div v-show="active === 1" class="slide trend">
            <h2 class="block-title">近 {{ data.days || 7 }} 天经营趋势 <em>柱状为数量，折线为实收（元）</em></h2>
            <div class="chart-box">
              <Chart v-if="active === 1" :option="trendOption" :height="chartHeight" />
            </div>
            <div class="trend-total">
              <div v-for="item in trendTotals" :key="item.key" class="tt">
                <span>{{ item.label }}</span><b>{{ item.value }}</b>
              </div>
            </div>
          </div>

          <!-- ③ 今日课程 -->
          <div v-show="active === 2" class="slide">
            <h2 class="block-title">
              今日课程 <em>共 {{ todayLessonRows.length }} 节 · 已点名 {{ checkedCount }} 节</em>
            </h2>
            <div class="lesson-head">
              <span>上课时间</span><span>班级 / 内容</span><span>老师</span><span>到课情况</span>
            </div>
            <div class="lesson-list">
              <div v-for="row in todayLessonRows" :key="row.id" class="lesson-row">
                <span class="l-time">
                  <b>{{ row.startTime || '--' }}</b>
                  <em>{{ row.endTime || '' }}</em>
                </span>
                <span class="l-main">
                  <b>{{ row.className }}</b>
                  <em>{{ row.unitName || row.courseName || '常规课' }}</em>
                </span>
                <span class="l-teacher">{{ row.teacherName || '--' }}</span>
                <span class="l-check">
                  <b :class="Number(row.present) >= Number(row.total) && Number(row.total) > 0 ? 'ok' : 'warn'">
                    {{ row.present }}/{{ row.total }}
                  </b>
                  <em>{{ lessonStatus(row) }}</em>
                </span>
              </div>
              <p v-if="!todayLessonRows.length" class="empty">今天还没有排课</p>
            </div>
          </div>

          <!-- ④ 榜单：老师课时 + 渠道转化 -->
          <div v-show="active === 3" class="slide rank">
            <div class="rank-col">
              <h2 class="block-title">老师课时 Top5 <em>近 {{ data.days || 7 }} 天</em></h2>
              <div v-for="(row, index) in teacherRows" :key="'t' + row.teacherId" class="rank-row">
                <i class="rk">{{ index + 1 }}</i>
                <span class="rk-name">{{ row.teacherName }}</span>
                <span class="rk-bar"><i :style="{ width: barWidth(row.hours, teacherMax) }"></i></span>
                <span class="rk-val">{{ fmtNum(row.hours) }}<small>课时</small></span>
              </div>
              <p v-if="!teacherRows.length" class="empty">暂无课时数据</p>
            </div>
            <div class="rank-col">
              <h2 class="block-title">渠道转化 Top5 <em>近 {{ data.days || 7 }} 天</em></h2>
              <div v-for="(row, index) in channelRows" :key="'c' + row.code" class="rank-row">
                <i class="rk">{{ index + 1 }}</i>
                <span class="rk-name">{{ row.name }}</span>
                <span class="rk-bar"><i :style="{ width: barWidth(row.leads, channelMax) }"></i></span>
                <span class="rk-val">{{ fmtRate(row.rate) }}<small>%</small></span>
              </div>
              <p v-if="!channelRows.length" class="empty">暂无渠道线索</p>
            </div>
          </div>
        </div>

        <div v-if="!loaded" class="mask">{{ loading ? '数据加载中…' : '暂无数据' }}</div>
      </section>

      <aside class="rail panel" aria-label="实时榜单">
        <h2 class="block-title">实时榜单 <em>老师课时 · 渠道转化</em></h2>
        <div class="rail-scroll" :class="{ auto: railRows.length > 6 }">
          <div class="rail-track">
            <div v-for="(row, index) in railLoop" :key="row.key + '-' + index" class="rail-row">
              <i class="rk" :class="row.type">{{ row.rank }}</i>
              <span class="rail-main">
                <b>{{ row.name }}</b>
                <em>{{ row.typeLabel }} · {{ row.sub }}</em>
              </span>
              <span class="rail-val">{{ row.value }}</span>
            </div>
            <p v-if="!railRows.length" class="empty">暂无榜单数据</p>
          </div>
        </div>
        <div class="rail-foot">最后刷新 {{ lastRefreshText }}</div>
      </aside>
    </main>

    <footer class="tv-foot">
      <span>{{ data.campusName || '全部校区' }} · 数据口径与教务报表一致</span>
      <span>最后刷新 {{ lastRefreshText }} · 每 60 秒自动刷新</span>
    </footer>
    </div>
  </Teleport>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Chart from '../../components/Chart.vue'
import { tvApi } from '../../api/tv'
import { tvShareApi } from '../../api/tvShare'

const router = useRouter()
const route = useRoute()

// 轮播 15 秒切屏、数据 60 秒刷新：电视墙上既不闪得太频繁，也不会看到过期数据
const SLIDE_MS = 15000
const REFRESH_MS = 60000
const slides = [
  { key: 'overview', label: '概览' },
  { key: 'trend', label: '趋势' },
  { key: 'today', label: '今日课程' },
  { key: 'rank', label: '榜单' }
]

const root = ref(null)
const data = ref({})
const loading = ref(false)
const loaded = ref(false)
const error = ref('')
const active = ref(0)
const playing = ref(true)
const fullscreen = ref(false)
const lastRefresh = ref(null)
const now = ref(new Date())
const chartHeight = ref(360)
// 投屏模式只由 URL query token 决定；无登录态的新标签由主代理补充的公开路由承载同一组件。
const shareToken = computed(() => String(route.query.token || '').trim())
const shareMode = computed(() => Boolean(shareToken.value))
const canManageShare = computed(() => {
  try {
    const user = JSON.parse(localStorage.getItem('qm_user') || 'null')
    return ['BOSS', 'PLATFORM_ADMIN'].includes(user?.role)
  } catch (e) {
    return false
  }
})
const shareLoading = ref(false)
const sharePanelOpen = ref(false)
const shareUrl = ref('')
const shareResetting = ref(false)
const notice = ref('')
let noticeTimer = null

let slideTimer = null
let refreshTimer = null
let clockTimer = null
let bodyOverflow = ''

const pad = (value) => String(value).padStart(2, '0')

const clockTime = computed(() => {
  const d = now.value
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
})
const clockDate = computed(() => now.value.toLocaleDateString('zh-CN', {
  year: 'numeric', month: 'long', day: 'numeric', weekday: 'long'
}))
const todayText = computed(() => now.value.toLocaleDateString('zh-CN', { month: '2-digit', day: '2-digit' }))
// 区间截止日：优先用后端返回的统计区间，避免前端时区与服务端不一致
const rangeEnd = computed(() => (data.value.range && data.value.range.to) || todayText.value)
const lastRefreshText = computed(() => {
  const value = lastRefresh.value
  return value ? `${pad(value.getHours())}:${pad(value.getMinutes())}:${pad(value.getSeconds())}` : '--:--:--'
})

const fmtNum = (value) => {
  if (value === null || value === undefined || value === '') return '--'
  const num = Number(value)
  if (!Number.isFinite(num)) return '--'
  return num.toLocaleString('zh-CN', { maximumFractionDigits: 1 })
}
const fmtRate = (value) => {
  const num = Number(value)
  return Number.isFinite(num) ? (Math.round(num * 10) / 10).toFixed(1) : '0.0'
}
const safeNum = (value) => (value === null || value === undefined ? 0 : value)
// 金额按万 / 亿缩写，电视上 8 位数横排会挤爆卡片
const moneyOf = (value) => {
  const num = Number(value || 0)
  if (num >= 100000000) return { value: (num / 100000000).toFixed(2), unit: '亿元' }
  if (num >= 10000) return { value: (num / 10000).toFixed(2), unit: '万元' }
  return { value: num.toFixed(0), unit: '元' }
}

const kpiCards = computed(() => {
  const kpi = data.value.kpi || {}
  const days = data.value.days || 7
  const cash = moneyOf(kpi.received)
  return [
    { key: 'students', label: '在读学员', value: fmtNum(kpi.students), unit: '人', hint: '在读学员总数' },
    { key: 'leads', label: '本月新线索', value: fmtNum(kpi.newLeads), unit: '条', hint: `今日新增 ${fmtNum(safeNum(kpi.todayLeads))} 条` },
    { key: 'trials', label: '试听数', value: fmtNum(kpi.trials), unit: '人', hint: `近 ${days} 天到店试听` },
    { key: 'enroll', label: '报名单数', value: fmtNum(kpi.enrollOrders), unit: '单', hint: `近 ${days} 天新签` },
    { key: 'received', label: '实收金额', value: cash.value, unit: cash.unit, hint: `近 ${days} 天到账`, tone: 'money' },
    { key: 'consumed', label: '课消节数', value: fmtNum(kpi.consumedLessons), unit: '节', hint: `近 ${days} 天消课` },
    { key: 'attendance', label: '出勤率', value: fmtRate(kpi.attendanceRate), unit: '%', hint: `近 ${days} 天到课` },
    { key: 'renewal', label: '续费完成率', value: fmtRate(kpi.renewalRate), unit: '%', hint: `续费待处理 ${fmtNum(safeNum(kpi.renewalPending))} 个` }
  ]
})

const riskCards = computed(() => {
  const risks = data.value.risks || {}
  return [
    { key: 'lowHours', label: '课时不足学员', value: fmtNum(safeNum(risks.lowHoursStudents)), unit: '人', hint: '剩余 ≤ 5 节' },
    { key: 'overdue', label: '逾期跟进线索', value: fmtNum(safeNum(risks.overdueLeads)), unit: '条', hint: '跟进日期已过' },
    { key: 'attendance', label: '今日考勤异常', value: fmtNum(safeNum(risks.attendanceExceptions)), unit: '人次', hint: '缺勤 / 迟到' },
    { key: 'renewal', label: '续费待处理', value: fmtNum(safeNum(risks.pendingRenewals)), unit: '个', hint: '待处理 + 已联系未成交' }
  ]
})

// 0 值风险项在投屏远看只是噪声：直接隐藏，只保留需要校长处理的项
const visibleRiskCards = computed(() => riskCards.value.filter((item) => {
  const num = Number(String(item.value).replace(/,/g, ''))
  return Number.isFinite(num) && num > 0
}))

const todayLessonRows = computed(() => data.value.todayLessons || [])
const checkedCount = computed(() => todayLessonRows.value.filter((row) => Number(row.present) > 0).length)
const teacherRows = computed(() => data.value.teacherRank || [])
const channelRows = computed(() => data.value.channelRank || [])
const teacherMax = computed(() => Math.max(1, ...teacherRows.value.map((row) => Number(row.hours) || 0)))
const channelMax = computed(() => Math.max(1, ...channelRows.value.map((row) => Number(row.leads) || 0)))

// 右侧滚动榜单：老师课时与渠道转化合成一条榜单，超过一屏时循环滚动
const railRows = computed(() => {
  const teacher = teacherRows.value.map((row, index) => ({
    key: `t-${row.teacherId}`,
    rank: index + 1,
    type: 'teacher',
    typeLabel: '老师课时',
    name: row.teacherName,
    sub: `${fmtNum(row.lessons)} 节课`,
    value: `${fmtNum(row.hours)} 课时`
  }))
  const channel = channelRows.value.map((row, index) => ({
    key: `c-${row.code}`,
    rank: index + 1,
    type: 'channel',
    typeLabel: '渠道转化',
    name: row.name,
    sub: `${fmtNum(row.signed)} / ${fmtNum(row.leads)} 条报名`,
    value: `${fmtRate(row.rate)}%`
  }))
  return [...teacher, ...channel]
})
const railLoop = computed(() => (railRows.value.length > 6
  ? [...railRows.value, ...railRows.value]
  : railRows.value))

const trendOption = computed(() => {
  const trend = data.value.trend || {}
  const calm = document.documentElement.getAttribute('data-theme') === 'calm'
  const palette = calm
    ? { legend: '#C7D8F7', axis: '#2C4470', axisLabel: '#9DB4DC', name: '#86A3D3', grid: 'rgba(140, 170, 255, .10)', bar1: '#5B8CFF', bar2: '#F5B84B', bar3: '#A78BFA' }
    : { legend: '#B9D6CF', axis: '#2C4744', axisLabel: '#9DB8B3', name: '#7EA39B', grid: 'rgba(255, 255, 255, .08)', bar1: '#38D6C8', bar2: '#F5B84B', bar3: '#7C9CFF' }
  return {
    backgroundColor: 'transparent',
    animationDuration: 700,
    grid: { left: '2%', right: '3%', top: 56, bottom: 12, containLabel: true },
    tooltip: { trigger: 'axis' },
    legend: {
      top: 4,
      itemWidth: 14,
      itemHeight: 8,
      textStyle: { color: palette.legend, fontSize: 14 }
    },
    xAxis: {
      type: 'category',
      data: trend.days || [],
      axisLine: { lineStyle: { color: palette.axis } },
      axisTick: { show: false },
      axisLabel: { color: palette.axisLabel, fontSize: 14 }
    },
    yAxis: [
      {
        type: 'value',
        name: '数量',
        nameTextStyle: { color: palette.name, fontSize: 13 },
        splitLine: { lineStyle: { color: palette.grid } },
        axisLabel: { color: palette.axisLabel, fontSize: 13 }
      },
      {
        type: 'value',
        name: '实收（元）',
        nameTextStyle: { color: palette.name, fontSize: 13 },
        splitLine: { show: false },
        axisLabel: { color: palette.axisLabel, fontSize: 13 }
      }
    ],
    series: [
      { name: '线索', type: 'bar', barMaxWidth: 26, data: trend.leads || [], itemStyle: { color: palette.bar1 } },
      { name: '试听', type: 'bar', barMaxWidth: 26, data: trend.trials || [], itemStyle: { color: palette.bar2 } },
      { name: '报名', type: 'bar', barMaxWidth: 26, data: trend.enrolls || [], itemStyle: { color: palette.bar3 } },
      {
        name: '实收',
        type: 'line',
        yAxisIndex: 1,
        smooth: true,
        symbolSize: 8,
        data: trend.received || [],
        itemStyle: { color: '#FF8A6B' },
        lineStyle: { width: 3 },
        areaStyle: { color: 'rgba(255, 138, 107, .16)' }
      }
    ]
  }
})

const trendTotals = computed(() => {
  const trend = data.value.trend || {}
  const sum = (list) => (list || []).reduce((total, item) => total + (Number(item) || 0), 0)
  const cash = moneyOf(sum(trend.received))
  return [
    { key: 'leads', label: '线索合计', value: fmtNum(sum(trend.leads)) },
    { key: 'trials', label: '试听合计', value: fmtNum(sum(trend.trials)) },
    { key: 'enrolls', label: '报名合计', value: fmtNum(sum(trend.enrolls)) },
    { key: 'received', label: '实收合计', value: `${cash.value} ${cash.unit}` }
  ]
})

const lessonStatus = (row) => {
  if (row.status === 'FINISHED') return '已结课'
  if (row.status === 'CANCELLED') return '已取消'
  const total = Number(row.total) || 0
  const present = Number(row.present) || 0
  if (total > 0 && present >= total) return '已到齐'
  if (present > 0) return '部分到课'
  return '待点名'
}
const barWidth = (value, max) => {
  const ratio = (Number(value) || 0) / (Number(max) || 1)
  return `${Math.max(4, Math.min(100, Math.round(ratio * 100)))}%`
}

const load = async () => {
  if (loading.value) return
  loading.value = true
  try {
    const result = await tvApi.overview({ days: 7, ...(shareToken.value ? { token: shareToken.value } : {}) })
    data.value = result || {}
    loaded.value = true
    lastRefresh.value = new Date()
    error.value = ''
  } catch (e) {
    error.value = e.message || '大屏数据加载失败，稍后会自动重试'
  } finally {
    loading.value = false
  }
}

const restartSlideTimer = () => {
  clearInterval(slideTimer)
  slideTimer = setInterval(() => {
    active.value = (active.value + 1) % slides.length
  }, SLIDE_MS)
}
const jump = (index) => {
  active.value = index
  if (playing.value) restartSlideTimer()
}
const next = () => jump((active.value + 1) % slides.length)
const prev = () => jump((active.value - 1 + slides.length) % slides.length)
const togglePlay = () => {
  playing.value = !playing.value
  if (playing.value) restartSlideTimer()
  else clearInterval(slideTimer)
}

const onFullscreenChange = () => {
  fullscreen.value = Boolean(document.fullscreenElement)
}
const toggleFullscreen = async () => {
  try {
    if (document.fullscreenElement) await document.exitFullscreen()
    else if (root.value?.requestFullscreen) await root.value.requestFullscreen()
    else error.value = '当前浏览器不支持全屏，请按 F11'
  } catch (e) {
    error.value = '全屏切换失败，请按 F11'
  }
}

const syncChartHeight = () => {
  chartHeight.value = Math.max(240, Math.round(window.innerHeight * 0.52))
}

const exitBoard = () => {
  // 只在存在站内上一页时后退；直接打开 / 刷新进入大屏时回工作台，避免退出系统
  if (window.history.state?.back) router.back()
  else router.replace('/pc/dashboard')
}

const copyText = async (text) => {
  if (navigator.clipboard && window.isSecureContext) {
    await navigator.clipboard.writeText(text)
    return
  }
  const input = document.createElement('textarea')
  input.value = text
  input.style.position = 'fixed'
  input.style.opacity = '0'
  document.body.appendChild(input)
  input.select()
  const copied = document.execCommand('copy')
  document.body.removeChild(input)
  if (!copied) throw new Error('copy failed')
}

const flashNotice = (text) => {
  notice.value = text
  clearTimeout(noticeTimer)
  noticeTimer = setTimeout(() => { notice.value = '' }, 5000)
}

const loadShareLink = async () => {
  if (shareLoading.value) return
  shareLoading.value = true
  try {
    const result = await tvShareApi.getLink()
    if (!result?.shareUrl) throw new Error('投屏链接生成失败')
    shareUrl.value = result.shareUrl
  } catch (e) {
    error.value = e.message || '投屏链接读取失败，请稍后重试'
  } finally {
    shareLoading.value = false
  }
}

const openSharePanel = async () => {
  sharePanelOpen.value = true
  if (!shareUrl.value) await loadShareLink()
}

const copyShareUrl = async () => {
  if (!shareUrl.value) return
  try {
    await copyText(shareUrl.value)
    flashNotice('投屏链接已复制，可在电视浏览器直接打开；请勿公开传播。')
  } catch (e) {
    error.value = '自动复制失败，请选中输入框中的链接手动复制'
  }
}

const resetShareLink = async () => {
  if (shareResetting.value) return
  if (!window.confirm('重置后旧投屏链接立即失效，电视需要重新打开新链接。确认重置？')) return
  shareResetting.value = true
  try {
    const result = await tvShareApi.resetLink()
    if (!result?.shareUrl) throw new Error('投屏链接重置失败')
    shareUrl.value = result.shareUrl
    flashNotice('投屏码已重置，请复制新链接并在电视上重新打开。')
  } catch (e) {
    error.value = e.message || '投屏链接重置失败'
  } finally {
    shareResetting.value = false
  }
}

onMounted(() => {
  load()
  restartSlideTimer()
  refreshTimer = setInterval(load, REFRESH_MS)
  clockTimer = setInterval(() => { now.value = new Date() }, 1000)
  document.addEventListener('fullscreenchange', onFullscreenChange)
  syncChartHeight()
  window.addEventListener('resize', syncChartHeight)
  // 大屏整页覆盖：锁掉 body 滚动并隐藏后台页头 / 侧栏，避免「数据大屏」与屏内标题重叠
  bodyOverflow = document.body.style.overflow
  document.body.style.overflow = 'hidden'
  document.body.classList.add('tv-kiosk')
})

onBeforeUnmount(() => {
  clearInterval(slideTimer)
  clearInterval(refreshTimer)
  clearInterval(clockTimer)
  clearTimeout(noticeTimer)
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  window.removeEventListener('resize', syncChartHeight)
  document.body.style.overflow = bodyOverflow
  document.body.classList.remove('tv-kiosk')
  // 只退出本大屏发起的全屏，避免路由切换时误退出其他组件的全屏
  if (document.fullscreenElement && document.fullscreenElement === root.value) {
    document.exitFullscreen().catch(() => {})
  }
})
</script>

<style scoped>
.tv {
  position: fixed;
  inset: 0;
  z-index: 200;
  display: flex;
  flex-direction: column;
  gap: clamp(10px, 0.9vw, 26px);
  padding: clamp(14px, 1.4vw, 44px);
  overflow: hidden;
  color: #E9F2EF;
  font-family: var(--sans);
  background:
    radial-gradient(60% 60% at 8% 0%, #174A44 0%, #0A2024 52%, #061318 100%);
}

.tv-head { display: flex; align-items: center; justify-content: space-between; gap: clamp(12px, 1.2vw, 32px); flex-wrap: wrap; }
.brand { display: flex; align-items: center; gap: clamp(10px, 0.8vw, 20px); min-width: 0; }
.seal {
  display: grid; place-items: center; flex: none;
  width: clamp(38px, 3vw, 74px); height: clamp(38px, 3vw, 74px);
  border: 2px solid var(--seal-border); border-radius: clamp(8px, 0.6vw, 14px);
  color: #F0A47F; font-family: var(--kai); letter-spacing: 2px;
  font-size: clamp(14px, 1.05vw, 28px);
}
.brand-text { min-width: 0; }
.brand-text h1 { font-family: var(--kai); letter-spacing: 2px; color: #F6FBF7; font-size: clamp(20px, 1.75vw, 42px); }
.brand-text p { display: flex; align-items: center; gap: 8px; margin-top: 4px; color: #93B5AD; font-size: clamp(11px, 0.78vw, 19px); }
.dot { display: inline-block; width: 5px; height: 5px; border-radius: 50%; background: #4BD6B8; }

.clock { text-align: right; font-variant-numeric: tabular-nums; }
.clock b { display: block; color: #DFF6EF; font-size: clamp(20px, 1.8vw, 46px); font-weight: 600; letter-spacing: 2px; }
.clock span { color: #8FAFA8; font-size: clamp(11px, 0.75vw, 18px); }

.tools { display: flex; gap: clamp(6px, 0.5vw, 12px); flex-wrap: wrap; }
.tool {
  height: clamp(30px, 2vw, 48px); padding: 0 clamp(10px, 0.9vw, 22px);
  border: 1px solid rgba(120, 214, 193, 0.34); border-radius: 999px;
  background: rgba(21, 68, 62, 0.45); color: #CFEEE5;
  font-size: clamp(11px, 0.72vw, 17px); transition: 0.16s;
}
.tool:hover { border-color: #62D6BC; background: rgba(35, 110, 96, 0.55); }
.tool.primary { background: var(--jade); border-color: #48A57C; color: #fff; }
.tool:disabled { opacity: 0.6; cursor: default; }
.tool:focus-visible { outline: 2px solid #7FE3CC; outline-offset: 2px; }
.share-badge {
  display: inline-flex; align-items: center; height: clamp(30px, 2vw, 48px);
  padding: 0 clamp(12px, 1vw, 24px); border: 1px solid rgba(245, 184, 75, .45);
  border-radius: 999px; background: rgba(120, 82, 25, .35); color: #FFD58A;
  font-size: clamp(11px, .78vw, 18px); white-space: nowrap;
}

.error {
  margin: 0; padding: 6px 12px; border-radius: 8px;
  background: rgba(192, 69, 47, 0.22); color: #FFC3B4;
  font-size: clamp(11px, 0.72vw, 16px);
}
.notice {
  margin: 0; padding: 6px 12px; border-radius: 8px;
  background: rgba(46, 125, 91, .28); color: #BDF2DD;
  font-size: clamp(11px, 0.72vw, 16px);
}

.tv-body {
  flex: 1; min-height: 0;
  display: grid; grid-template-columns: minmax(0, 1fr) clamp(240px, 19vw, 460px);
  gap: clamp(10px, 0.9vw, 26px);
}
.panel {
  border: 1px solid rgba(93, 214, 192, 0.16);
  border-radius: clamp(10px, 0.8vw, 20px);
  background: linear-gradient(150deg, rgba(20, 74, 67, 0.46), rgba(7, 25, 29, 0.62));
}
.stage { position: relative; display: flex; flex-direction: column; min-width: 0; min-height: 0; padding: clamp(10px, 0.9vw, 24px); }

.tabs { display: flex; align-items: center; gap: clamp(6px, 0.6vw, 14px); flex-wrap: wrap; padding-bottom: clamp(8px, 0.7vw, 18px); border-bottom: 1px solid rgba(93, 214, 192, 0.12); }
.tab {
  display: inline-flex; align-items: center; gap: 8px;
  height: clamp(28px, 1.9vw, 44px); padding: 0 clamp(12px, 1vw, 24px);
  border: 1px solid transparent; border-radius: 999px; background: transparent;
  color: #8FB3AC; font-size: clamp(11px, 0.8vw, 19px); transition: 0.16s;
}
.tab:hover { color: #D8F3EC; }
.tab.on { background: linear-gradient(120deg, #63E0C4, #2FAF92); color: #06181A; font-weight: 600; }
.tab .bar { width: 6px; height: 6px; border-radius: 50%; background: currentColor; opacity: 0.8; }
.tabs-tip { margin-left: auto; color: #6F958D; font-size: clamp(10px, 0.68vw, 16px); }

.stage-body { position: relative; flex: 1; min-height: 0; margin-top: clamp(8px, 0.8vw, 20px); }
.slide { display: flex; flex-direction: column; gap: clamp(8px, 0.8vw, 20px); height: 100%; min-height: 0; overflow: hidden; }

.kpi-grid {
  flex: 1; min-height: 0;
  display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); grid-auto-rows: minmax(0, 1fr);
  gap: clamp(8px, 0.7vw, 20px);
}
.kpi {
  display: grid; grid-template-rows: auto auto auto; align-content: center; justify-items: start;
  gap: clamp(2px, 0.2vw, 6px);
  min-height: 0; padding: clamp(8px, 0.9vw, 24px);
  border: 1px solid rgba(93, 214, 192, 0.14); border-radius: clamp(8px, 0.6vw, 16px);
  background: linear-gradient(160deg, rgba(23, 82, 74, 0.32), rgba(6, 22, 26, 0.5));
}
.kpi.money { border-color: rgba(255, 178, 122, 0.35); background: linear-gradient(160deg, rgba(120, 63, 34, 0.35), rgba(20, 20, 18, 0.5)); }
.kpi-label { color: #9BBCB4; font-size: clamp(11px, 0.8vw, 19px); }
.kpi-value { color: #F2FBF7; font-size: clamp(28px, 2.9vw, 70px); font-weight: 700; line-height: 1.05; letter-spacing: 1px; font-variant-numeric: tabular-nums; }
.kpi-value small { margin-left: 4px; color: #8FB3AC; font-size: clamp(11px, 0.75vw, 18px); font-weight: 400; }
.kpi-hint { color: #7EA39B; font-size: clamp(10px, 0.7vw, 16px); }

.risk-block { flex: none; }
.block-title { display: flex; align-items: baseline; gap: 10px; color: #DCF3EC; font-size: clamp(13px, 0.92vw, 22px); font-weight: 600; }
.block-title em { color: #7EA39B; font-size: clamp(10px, 0.68vw, 16px); font-style: normal; font-weight: 400; }
.risk-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: clamp(8px, 0.7vw, 18px); margin-top: clamp(6px, 0.5vw, 12px); }
.risk { display: flex; flex-direction: column; gap: 2px; padding: clamp(8px, 0.7vw, 18px); border-left: 3px solid var(--jade); border-radius: clamp(8px, 0.55vw, 14px); background: rgba(8, 30, 33, 0.55); }
.risk.warn { border-left-color: #E2835B; }
.risk-label { color: #9BBCB4; font-size: clamp(10px, 0.72vw, 17px); }
.risk-value { color: #F4FBF7; font-size: clamp(20px, 1.8vw, 44px); font-variant-numeric: tabular-nums; }
.risk-value small { margin-left: 3px; color: #8FB3AC; font-size: clamp(10px, 0.66vw, 15px); font-weight: 400; }
.risk-hint { color: #71938C; font-size: clamp(9px, 0.62vw, 14px); }
.risk-empty { grid-column: 1 / -1; border: 1px dashed rgba(126, 163, 155, .28); border-radius: 12px; }

.trend .chart-box { flex: 1; min-height: 0; }
.trend-total { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: clamp(8px, 0.7vw, 18px); }
.tt { display: flex; align-items: baseline; justify-content: space-between; gap: 8px; padding: clamp(6px, 0.55vw, 14px) clamp(8px, 0.7vw, 18px); border-radius: clamp(8px, 0.5vw, 14px); background: rgba(8, 30, 33, 0.5); color: #93B5AD; font-size: clamp(11px, 0.75vw, 18px); }
.tt b { color: #EBFBF5; font-size: clamp(15px, 1.2vw, 28px); font-variant-numeric: tabular-nums; }

.lesson-head,
.lesson-row {
  display: grid; align-items: center;
  grid-template-columns: minmax(90px, 0.9fr) minmax(0, 3fr) minmax(80px, 1.1fr) minmax(110px, 1.3fr);
  gap: clamp(8px, 0.7vw, 18px);
}
.lesson-head { padding: 0 clamp(8px, 0.7vw, 18px) clamp(4px, 0.4vw, 10px); border-bottom: 1px solid rgba(93, 214, 192, 0.12); color: #6F958D; font-size: clamp(10px, 0.7vw, 16px); }
.lesson-list { flex: 1; min-height: 0; display: flex; flex-direction: column; gap: clamp(4px, 0.4vw, 10px); overflow-y: auto; padding-top: clamp(4px, 0.4vw, 10px); }
.lesson-row { padding: clamp(7px, 0.6vw, 16px) clamp(8px, 0.7vw, 18px); border-left: 3px solid rgba(75, 214, 184, 0.5); border-radius: clamp(8px, 0.5vw, 14px); background: rgba(9, 34, 36, 0.5); }
.l-time b { color: #EAFBF4; font-size: clamp(15px, 1.2vw, 30px); font-variant-numeric: tabular-nums; }
.l-time em,
.l-main em { display: block; color: #7EA39B; font-size: clamp(9px, 0.64vw, 15px); font-style: normal; }
.l-main { min-width: 0; }
.l-main b { display: block; overflow: hidden; color: #F1FAF6; font-size: clamp(12px, 0.92vw, 22px); text-overflow: ellipsis; white-space: nowrap; }
.l-teacher { color: #C3DDD6; font-size: clamp(11px, 0.82vw, 20px); }
.l-check b { font-size: clamp(14px, 1.15vw, 28px); font-variant-numeric: tabular-nums; }
.l-check b.ok { color: #5FD9B4; }
.l-check b.warn { color: #F0A16F; }
.l-check em { display: block; color: #7EA39B; font-size: clamp(9px, 0.64vw, 14px); font-style: normal; }

.rank { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: clamp(12px, 1vw, 26px); align-content: start; }
.rank-col { display: flex; flex-direction: column; gap: clamp(6px, 0.5vw, 14px); min-height: 0; }
.rank-row {
  display: grid; align-items: center;
  grid-template-columns: clamp(22px, 1.7vw, 40px) minmax(64px, 1.4fr) minmax(60px, 3fr) clamp(64px, 5vw, 120px);
  gap: clamp(6px, 0.6vw, 16px);
  padding: clamp(6px, 0.55vw, 14px) clamp(8px, 0.7vw, 18px);
  border-radius: clamp(8px, 0.5vw, 14px); background: rgba(9, 34, 36, 0.5);
}
.rk {
  display: grid; place-items: center;
  width: clamp(20px, 1.5vw, 36px); height: clamp(20px, 1.5vw, 36px);
  border-radius: 50%; background: rgba(75, 214, 184, 0.16);
  color: #7FE3CC; font-size: clamp(11px, 0.78vw, 18px); font-style: normal;
}
.rk.channel { background: rgba(124, 156, 255, 0.18); color: #A9BEFF; }
.rank-row:first-of-type .rk { background: #F2C15C; color: #3A2A06; }
.rk-name { overflow: hidden; color: #EFFAF5; font-size: clamp(12px, 0.9vw, 22px); text-overflow: ellipsis; white-space: nowrap; }
.rk-bar { height: clamp(6px, 0.5vw, 12px); overflow: hidden; border-radius: 999px; background: rgba(255, 255, 255, 0.08); }
.rk-bar i { display: block; height: 100%; border-radius: 999px; background: linear-gradient(90deg, #33A98C, #6BE6C6); }
.rk-val { color: #DCF3EC; font-size: clamp(13px, 1.05vw, 26px); text-align: right; font-variant-numeric: tabular-nums; }
.rk-val small { margin-left: 3px; color: #7EA39B; font-size: clamp(9px, 0.62vw, 14px); }

.rail { display: flex; flex-direction: column; gap: clamp(6px, 0.5vw, 14px); min-height: 0; padding: clamp(10px, 0.9vw, 24px); }
.rail-scroll { position: relative; flex: 1; min-height: 0; overflow: hidden; }
.rail-track { display: flex; flex-direction: column; gap: clamp(5px, 0.45vw, 12px); }
.rail-scroll.auto .rail-track { animation: rail-marquee 26s linear infinite; }
@keyframes rail-marquee {
  from { transform: translateY(0); }
  to { transform: translateY(-50%); }
}
.rail-row {
  display: grid; align-items: center;
  grid-template-columns: clamp(20px, 1.5vw, 36px) minmax(0, 1fr) auto;
  gap: clamp(6px, 0.5vw, 12px);
  padding: clamp(6px, 0.5vw, 12px) clamp(8px, 0.6vw, 14px);
  border-radius: clamp(8px, 0.5vw, 14px); background: rgba(9, 34, 36, 0.5);
}
.rail-main { min-width: 0; }
.rail-main b { display: block; overflow: hidden; color: #EFFAF5; font-size: clamp(11px, 0.8vw, 19px); text-overflow: ellipsis; white-space: nowrap; }
.rail-main em { display: block; color: #7EA39B; font-size: clamp(9px, 0.62vw, 14px); font-style: normal; }
.rail-val { color: #7FE3CC; font-size: clamp(12px, 0.85vw, 20px); font-variant-numeric: tabular-nums; white-space: nowrap; }
.rail-foot { color: #6F958D; font-size: clamp(9px, 0.62vw, 14px); text-align: right; }

.tv-foot { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 12px; color: #6F958D; font-size: clamp(10px, 0.68vw, 16px); }

.mask {
  position: absolute; inset: 0; display: grid; place-items: center;
  border-radius: inherit; background: rgba(4, 16, 19, 0.72);
  color: #9FC9BF; font-size: clamp(14px, 1.1vw, 26px); letter-spacing: 2px;
}
.empty { padding: clamp(10px, 1vw, 24px); color: #6F958D; font-size: clamp(11px, 0.78vw, 18px); text-align: center; }

/* 窄屏（临时用笔记本看大屏）时收起右侧榜单，KPI 两列铺满 */
@media (max-width: 1100px) {
  .tv-body { grid-template-columns: minmax(0, 1fr); }
  .rail { display: none; }
  .kpi-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .risk-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .rank { grid-template-columns: minmax(0, 1fr); }
}

@media (prefers-reduced-motion: reduce) {
  .rail-scroll.auto .rail-track { animation: none; }
}

/* 投屏链接管理：从系统设置移入数据大屏，保留刷新 / 复制 / 重置完整能力 */
.share-mask { position: fixed; inset: 0; z-index: 60; display: flex; align-items: center; justify-content: center; padding: 24px; background: rgba(4, 12, 9, .66); }
.share-panel { width: min(620px, 100%); display: flex; flex-direction: column; gap: 12px; padding: 20px 22px; border: 1px solid rgba(255, 255, 255, .16); border-radius: 16px; background: #0F1F18; color: #E8F1EC; box-shadow: 0 24px 60px rgba(0, 0, 0, .45); }
.share-panel-head { display: flex; align-items: center; gap: 12px; }
.share-panel-head b { flex: 1; font-size: 17px; }
.share-panel-tip { margin: 0; color: rgba(232, 241, 236, .72); font-size: 13px; line-height: 1.6; }
.share-input { width: 100%; padding: 10px 12px; border: 1px solid rgba(255, 255, 255, .2); border-radius: 9px; background: rgba(255, 255, 255, .06); color: #E8F1EC; font-family: var(--num, monospace); font-size: 12.5px; }
.share-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.share-actions .tool { min-height: 38px; }
.share-actions .danger { border-color: rgba(214, 108, 78, .7); color: #F0B4A0; }

/* 全局主题通用类（[data-theme] .brand/.seal、calm 的 .panel/h1/h2/.empty）会误伤大屏深色舞台，
   这里用 .tv 作用域显式还原，保证两套主题都能正常显示 */
.tv .brand { padding: 0 !important; border: 0 !important; }
.tv .seal {
  width: clamp(38px, 3vw, 74px) !important;
  height: clamp(38px, 3vw, 74px) !important;
  border: 2px solid var(--seal-border) !important;
  border-radius: clamp(8px, 0.6vw, 14px) !important;
  background: transparent !important;
  color: #F0A47F !important;
  font-family: var(--kai) !important;
  font-size: clamp(14px, 1.05vw, 28px) !important;
  letter-spacing: 2px !important;
  transform: none !important;
}
.tv .brand-text h1 { color: #F6FBF7 !important; }
.tv .block-title { color: #DCF3EC !important; }
.tv .brand-text p { color: #93B5AD !important; }
.tv .panel { background: linear-gradient(150deg, rgba(20, 74, 67, 0.46), rgba(7, 25, 29, 0.62)) !important; border-color: rgba(93, 214, 192, 0.16) !important; }
.tv .empty { color: #6F958D !important; }

/* Calm 蓝模式：大屏切到深海蓝舞台，避免蓝主题里仍是松绿旧色 */
[data-theme="calm"] .tv { background: radial-gradient(60% 60% at 8% 0%, #1B3C7A 0%, #0A162E 52%, #060D1C 100%) !important; }
[data-theme="calm"] .tv .brand-text h1 { color: #F4F8FF !important; }
[data-theme="calm"] .tv .block-title { color: #DDE8FF !important; }
[data-theme="calm"] .tv .brand-text p { color: #8FA9D8 !important; }
[data-theme="calm"] .tv .dot { background: #5B8CFF; }
[data-theme="calm"] .tv .seal { border-color: rgba(126, 166, 255, 0.75) !important; color: #9FC0FF !important; }
[data-theme="calm"] .tv .clock b { color: #EAF1FF; }
[data-theme="calm"] .tv .clock span { color: #8FA9D8; }
[data-theme="calm"] .tv .panel { background: linear-gradient(150deg, rgba(28, 59, 112, 0.5), rgba(7, 15, 30, 0.68)) !important; border-color: rgba(112, 156, 255, 0.18) !important; }
[data-theme="calm"] .tv .tool { border-color: rgba(112, 156, 255, 0.34); background: rgba(24, 48, 92, 0.5); color: #D6E4FF; }
[data-theme="calm"] .tv .tool:hover { border-color: #7EA6FF; background: rgba(39, 76, 148, 0.6); }
[data-theme="calm"] .tv .tool.primary { background: #2C5BE0; border-color: #2C5BE0; color: #fff; }
[data-theme="calm"] .tv .tool:focus-visible { outline-color: #9FC0FF; }
[data-theme="calm"] .tv .tab { color: #9BB4E0; }
[data-theme="calm"] .tv .tab:hover { color: #E6F0FF; }
[data-theme="calm"] .tv .tab.on { background: linear-gradient(120deg, #6C95FF, #2C5BE0); color: #fff; }
[data-theme="calm"] .tv .tabs { border-bottom-color: rgba(112, 156, 255, 0.18); }
[data-theme="calm"] .tv .tabs-tip,
[data-theme="calm"] .tv .tv-foot,
[data-theme="calm"] .tv .rail-foot { color: #7F9BC8; }
[data-theme="calm"] .tv .kpi { background: linear-gradient(160deg, rgba(24, 52, 102, 0.4), rgba(6, 14, 28, 0.55)); border-color: rgba(112, 156, 255, 0.16); }
[data-theme="calm"] .tv .kpi.money { background: linear-gradient(160deg, rgba(120, 63, 34, 0.35), rgba(18, 20, 28, 0.55)); border-color: rgba(255, 178, 122, 0.35); }
[data-theme="calm"] .tv .kpi-label,
[data-theme="calm"] .tv .risk-label { color: #9EB8E2; }
[data-theme="calm"] .tv .kpi-value,
[data-theme="calm"] .tv .risk-value { color: #F3F8FF; }
[data-theme="calm"] .tv .kpi-value small,
[data-theme="calm"] .tv .risk-value small { color: #8FA9D8; }
[data-theme="calm"] .tv .kpi-hint,
[data-theme="calm"] .tv .risk-hint,
[data-theme="calm"] .tv .block-title em { color: #7F9BC8; }
[data-theme="calm"] .tv .risk { background: rgba(8, 20, 42, 0.55); border-left-color: #3B6FE8; }
[data-theme="calm"] .tv .risk.warn { border-left-color: #E2835B; }
[data-theme="calm"] .tv .risk-empty { border-color: rgba(126, 155, 200, 0.3); }
[data-theme="calm"] .tv .tt,
[data-theme="calm"] .tv .lesson-row,
[data-theme="calm"] .tv .rank-row,
[data-theme="calm"] .tv .rail-row { background: rgba(8, 22, 46, 0.5); }
[data-theme="calm"] .tv .tt { color: #9BB4E0; }
[data-theme="calm"] .tv .tt b { color: #EAF1FF; }
[data-theme="calm"] .tv .lesson-head { border-bottom-color: rgba(112, 156, 255, 0.14); color: #7F9BC8; }
[data-theme="calm"] .tv .lesson-row { border-left-color: rgba(91, 140, 255, 0.55); }
[data-theme="calm"] .tv .l-time b,
[data-theme="calm"] .tv .l-main b,
[data-theme="calm"] .tv .rk-name,
[data-theme="calm"] .tv .rail-main b { color: #EDF3FF; }
[data-theme="calm"] .tv .l-time em,
[data-theme="calm"] .tv .l-main em,
[data-theme="calm"] .tv .l-check em,
[data-theme="calm"] .tv .rail-main em { color: #7F9BC8; }
[data-theme="calm"] .tv .l-teacher { color: #C5D6F5; }
[data-theme="calm"] .tv .l-check b.ok { color: #62E0B8; }
[data-theme="calm"] .tv .l-check b.warn { color: #F0A16F; }
[data-theme="calm"] .tv .rk { background: rgba(112, 156, 255, 0.16); color: #9FC0FF; }
[data-theme="calm"] .tv .rk.channel { background: rgba(167, 139, 250, 0.18); color: #C4B5FD; }
[data-theme="calm"] .tv .rank-row:first-of-type .rk { background: #F2C15C; color: #3A2A06; }
[data-theme="calm"] .tv .rk-bar { background: rgba(255, 255, 255, 0.09); }
[data-theme="calm"] .tv .rk-bar i { background: linear-gradient(90deg, #3B6FE8, #78A6FF); }
[data-theme="calm"] .tv .rk-val { color: #DCE8FF; }
[data-theme="calm"] .tv .rail-val { color: #9FC0FF; }
[data-theme="calm"] .tv .mask { background: rgba(4, 10, 24, 0.72); color: #A9C0E8; }
[data-theme="calm"] .tv .empty { color: #7F9BC8 !important; }
[data-theme="calm"] .tv .notice { background: rgba(44, 91, 224, 0.28); color: #CFE0FF; }
[data-theme="calm"] .tv .error { background: rgba(180, 35, 24, 0.26); color: #FFC3B4; }
[data-theme="calm"] .tv .share-panel { background: #0B1B36; border-color: rgba(112, 156, 255, 0.25); }
</style>

<style>
/* 大屏挂载时隐藏后台顶栏、侧栏与页面主体，避免与屏内标题重叠 */
body.tv-kiosk .topbar,
body.tv-kiosk .side,
body.tv-kiosk .top,
body.tv-kiosk .shell-body { display: none !important; }
body.tv-kiosk .main { margin-left: 0 !important; padding: 0 !important; }
</style>
