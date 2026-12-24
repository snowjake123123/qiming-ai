<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">{{ greeting }}，{{ auth.user?.name }}</div>
        <div class="page-sub">{{ subtitle }}</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="refreshing" :aria-busy="refreshing" @click="refresh">
          <span v-if="refreshing" class="spin" aria-hidden="true"></span>
          <Icon name="renew" :size="14" /> {{ refreshing ? '刷新中…' : '刷新' }}
        </button>
        <router-link v-if="isTeacher" to="/pc/checkin" class="btn btn-primary btn-sm">
          <Icon name="checkin" :size="14" /> 去确认点评
        </router-link>
        <router-link v-else-if="isSales || isBoss" to="/pc/leads" class="btn btn-primary btn-sm">
          <Icon name="plus" :size="14" /> 录线索
        </router-link>
      </div>
    </div>

    <div class="grid grid-4">
      <div v-for="(m, i) in visibleMetrics" :key="m.key" class="metric" :class="{ accent: i === 0 }">
        <div class="m-label">{{ m.label }}</div>
        <div class="m-value">{{ m.value }}<small>{{ m.unit }}</small></div>
        <div class="m-hint">{{ m.hint }}</div>
      </div>
      <div v-if="loading" class="metric"><div class="m-label">加载中…</div><div class="m-value">--</div></div>
    </div>

    <div v-if="canAsk" class="card ask-card">
      <h2 class="card-title">
        <span class="ai-label">问 AI</span> 经营数据随手问
        <span class="spacer"></span>
        <span v-if="askResult.source" class="tag" :class="askResult.source === 'MODEL' ? 'tag-jade' : 'tag-amber'">
          {{ askResult.source === 'MODEL' ? '模型生成' : '基础文案' }}
        </span>
      </h2>
      <div class="ask-row">
        <input v-model="askText" class="input" placeholder="例如：本周新增了多少线索？哪些学员要续费？"
               @keyup.enter="runAsk" />
        <button class="btn btn-primary" :disabled="!askText.trim() || askLoading" @click="runAsk">
          {{ askLoading ? '分析中…' : '提问' }}
        </button>
      </div>
      <div class="ask-chips">
        <button v-for="q in quickAsks" :key="q" class="ask-chip" @click="askQuick(q)">{{ q }}</button>
      </div>
      <div v-if="askLoading" class="loading-inline" style="margin-top: 10px">
        <span class="dot-pulse"></span>正在结合最新经营数据计算…
      </div>
      <div v-else-if="askResult.answer" class="ai-block" style="margin-top: 10px">
        <p class="ai-text">{{ askResult.answer }}</p>
        <ul v-if="askResult.bullets?.length" class="ask-bullets">
          <li v-for="b in askResult.bullets" :key="b">{{ b }}</li>
        </ul>
        <div class="row" style="margin-top: 8px">
          <router-link v-for="l in askResult.links || []" :key="l.path" :to="l.path" class="btn btn-sm">
            {{ l.label }} →
          </router-link>
          <span class="spacer"></span>
          <span v-if="askResult.suggestions?.length" class="small muted">{{ askResult.suggestions[0] }}</span>
        </div>
      </div>
    </div>

    <div class="split" style="margin-top: 16px">
      <div class="stack">
        <div v-if="isSales" class="card">
          <h2 class="card-title">今日待处理 <span class="spacer"></span>
            <router-link to="/pc/leads" class="btn-link">全部 →</router-link>
          </h2>
          <div class="stack" style="gap: 8px; margin-top: 10px">
            <button v-for="lead in data.todayFollows || []" :key="lead.id" class="follow-row" @click="goLeads">
              <div class="row">
                <b style="font-size: 13.5px">{{ lead.childName }}</b>
                <span class="tag tag-plain">{{ lead.intentLevel }} 级</span>
                <span class="spacer"></span>
                <span class="tag" :class="lead.overdueDays > 0 ? 'tag-cinnabar' : 'tag-amber'">
                  {{ lead.overdueDays > 0 ? '逾期 ' + lead.overdueDays + ' 天' : '今日到期' }}
                </span>
              </div>
              <p class="small muted" style="margin-top: 3px">
                {{ lead.parentName }} · {{ lead.stageLabel }} · 意向 {{ lead.intentScore || 0 }} 分
              </p>
            </button>
            <div v-if="!data.todayFollows?.length" class="empty" style="padding: 14px">
              <b>今天没有到期或逾期跟进</b>去公海挑一条高意向线索
            </div>
          </div>
        </div>

        <div v-if="!isTeacher" class="card">
          <h2 class="card-title">{{ isSales ? '我的招生漏斗' : '累计招生漏斗' }} <span class="spacer"></span><span class="small muted" :title="funnelScope.hint">{{ funnelScope.text }}</span></h2>
          <div class="funnel">
            <div v-for="stage in data.funnel || []" :key="stage.stage" class="funnel-row">
              <span class="f-label">{{ stage.label }}</span>
              <div class="f-bar"><i :style="{ width: barWidth(stage.count) + '%' }"></i></div>
              <span class="f-count mono">{{ stage.count }}</span>
            </div>
          </div>
        </div>

        <div v-if="!isSales" class="card">
          <h2 class="card-title">今日课程与出勤 <span class="spacer"></span>
            <router-link to="/pc/lessons" class="btn-link">备课 →</router-link>
          </h2>
          <div class="table-wrap only-pc">
            <table class="table">
              <thead><tr><th>时间</th><th>班级 / 内容</th><th>老师</th><th>出勤</th><th></th></tr></thead>
              <tbody>
                <tr v-for="lesson in data.todayLessons || []" :key="lesson.id">
                  <td class="mono">{{ lesson.startTime }}<br><span class="small muted">{{ lesson.endTime }}</span></td>
                  <td><span class="name">{{ lesson.className }}</span><br><span class="small muted">{{ lesson.unitName }}</span></td>
                  <td>{{ lesson.teacherName }}</td>
                  <td><span class="tag" :class="lesson.present === lesson.total ? 'tag-jade' : 'tag-amber'">{{ lesson.present }}/{{ lesson.total }}</span></td>
                  <td><button class="btn btn-sm" @click="openLesson(lesson)">点名</button></td>
                </tr>
                <tr v-if="!data.todayLessons?.length"><td colspan="5"><div class="empty"><b>今天没有排课</b>{{ isTeacher ? '可以看看学员打卡和待确认点评' : '可以去线索池跟进新线索' }}</div></td></tr>
              </tbody>
            </table>
          </div>
          <div class="lesson-cards">
            <button v-for="lesson in data.todayLessons || []" :key="lesson.id" class="lesson-card" @click="openLesson(lesson)">
              <div class="lc-time mono">{{ lesson.startTime }}<small>{{ lesson.endTime }}</small></div>
              <div class="lc-main">
                <b>{{ lesson.className }}</b>
                <span class="small muted">{{ lesson.unitName }}</span>
              </div>
              <div class="lc-side">
                <span class="tag" :class="lesson.present === lesson.total ? 'tag-jade' : 'tag-amber'">{{ lesson.present }}/{{ lesson.total }}</span>
                <span class="lc-go">点名 →</span>
              </div>
            </button>
            <div v-if="!data.todayLessons?.length" class="empty"><b>今天没有排课</b>{{ isTeacher ? '可以看看学员打卡和待确认点评' : '可以去线索池跟进新线索' }}</div>
          </div>
        </div>

        <div v-if="!isSales" class="card">
          <h2 class="card-title">今日打卡</h2>
          <div class="checkin-stats">
            <div><span class="mono">{{ data.checkin?.total ?? 0 }}</span><small>人已打卡</small></div>
            <div><span class="mono">{{ data.checkin?.avgScore ?? 0 }}</span><small>平均分</small></div>
            <div><span class="mono" style="color: var(--cinnabar)">{{ data.checkin?.pending ?? 0 }}</span><small>待确认点评</small></div>
          </div>
          <router-link to="/pc/checkin" class="btn btn-block btn-sm" style="margin-top: 12px">去确认点评</router-link>
        </div>

        <div v-if="!isSales" class="card ai-block">
          <div class="ai-head"><span class="ai-label">今日建议</span></div>
          <p class="ai-text small">
            <template v-if="isTeacher">
              1. 先确认 {{ pending }} 条待点评，家长当天看到反馈，续费意愿明显更高。<br>
              2. 今天 {{ data.todayLessons?.length || 0 }} 节课，课前过一遍备课要点和上次作业。<br>
              3. 连续几天没打卡的学员，单独发一条鼓励比群发更有效。
            </template>
            <template v-else>
              1. 优先处理 {{ pending }} 条待确认点评，家长当天看到反馈，续费率明显更高。<br>
              2. 高风险续费学员建议先由老师发学习回顾，再由顾问电话跟进。<br>
              3. 新线索尽量 10 分钟内首响，夜间线索第二天早上第一件事处理。
            </template>
          </p>
        </div>
      </div>

      <div class="stack">
        <div v-if="canSeeRisk" class="card">
          <h2 class="card-title">AI 风险预警 <span class="spacer"></span>
            <span v-if="risk.p0" class="tag tag-cinnabar">P0 {{ risk.p0 }}</span>
            <span v-if="risk.p1" class="tag tag-amber">P1 {{ risk.p1 }}</span>
            <router-link v-if="riskTotal > 0" to="/pc/risk-alerts" class="btn-link">查看全部（{{ riskTotal }}）→</router-link>
            <button class="btn btn-sm" :disabled="riskLoading" :aria-busy="riskLoading" @click="loadRisk">
              <span v-if="riskLoading" class="spin" aria-hidden="true"></span>
              {{ riskLoading ? '分析中…' : '刷新' }}
            </button>
          </h2>
          <p v-if="risk.summary" class="small muted" style="margin: 6px 0 8px">{{ risk.summary }}</p>
          <div class="stack" style="gap: 8px">
            <!-- 风险预警在主数据渲染完后异步加载，加载中先给骨架，不阻塞首屏 -->
            <template v-if="riskLoading && !(risk.items || []).length">
              <div v-for="n in 3" :key="n" class="risk-skeleton"></div>
            </template>
            <button v-for="r in riskPreview" :key="r.studentId" class="risk-item" @click="goRiskItem(r)">
              <div class="row" style="flex-wrap: nowrap">
                <span class="tag" :class="r.priority === 'P0' ? 'tag-cinnabar' : 'tag-amber'">{{ r.priority }}</span>
                <b style="font-size: 13.5px">{{ r.studentName }}</b>
                <span class="small muted">{{ r.className }}</span>
                <span class="spacer"></span>
                <span class="small muted">剩 {{ r.remainingLessons }} 课时</span>
              </div>
              <p class="small muted" style="margin-top: 2px">{{ (r.signals || []).join(' · ') }}</p>
              <p class="small" style="color: var(--cinnabar); margin-top: 2px">{{ (r.suggestions || [])[0] }}</p>
            </button>
            <div v-if="riskLoading && (risk.items || []).length" class="loading-inline"><span class="dot-pulse"></span>正在分析…</div>
            <div v-else-if="riskError" class="empty" style="padding: 14px">{{ riskError }}</div>
            <div v-else-if="!(risk.items || []).length" class="empty" style="padding: 14px">暂无风险学员</div>
            <div v-else-if="riskTotal > riskPreview.length" class="row" style="margin-top: 2px">
              <span class="small muted">首页仅显示风险最高的前 {{ riskPreview.length }} 名</span>
              <span class="spacer"></span>
              <router-link to="/pc/risk-alerts" class="btn btn-sm">查看全部 {{ riskTotal }} 名 →</router-link>
            </div>
          </div>
        </div>

        <div class="card">
          <h2 class="card-title">我的待办 <span class="spacer"></span>
            <router-link to="/pc/todos" class="btn-link">全部 →</router-link>
          </h2>
          <!-- 概览卡只读：与侧栏 badge、待办 Tab、消息未读同源，点进去才处理 -->
          <div class="todo-overview">
            <router-link :to="{ path: '/pc/todos', query: { tab: 'approval' } }" class="todo-cell">
              <b class="mono">{{ summary.todo.byCategory?.APPROVAL || 0 }}</b><span>审批</span>
            </router-link>
            <router-link :to="{ path: '/pc/todos', query: { tab: 'teaching' } }" class="todo-cell">
              <b class="mono">{{ summary.todo.byCategory?.TEACHING || 0 }}</b><span>教务</span>
            </router-link>
            <router-link :to="{ path: '/pc/todos', query: { tab: 'finance' } }" class="todo-cell">
              <b class="mono">{{ summary.todo.byCategory?.FINANCE || 0 }}</b><span>财务</span>
            </router-link>
            <router-link :to="{ path: '/pc/todos', query: { tab: 'contract' } }" class="todo-cell">
              <b class="mono">{{ summary.todo.byCategory?.CONTRACT || 0 }}</b><span>合同</span>
            </router-link>
          </div>
          <div class="row small muted" style="margin-top: 10px">
            <span>待处理 {{ summary.todo.total }} 条</span>
            <span v-if="summary.todo.overdue">· 逾期 {{ summary.todo.overdue }} 条</span>
            <span class="spacer"></span>
            <router-link to="/pc/message-center" class="btn-link">消息未读 {{ summary.message.unread }} 条</router-link>
          </div>
        </div>

        <div v-if="isBoss" class="card">
          <h2 class="card-title">续费行动名单 <span class="spacer"></span>
            <router-link to="/pc/students" class="btn-link">全部 →</router-link>
          </h2>
          <div class="stack" style="gap: 10px; margin-top: 10px">
            <div v-for="item in data.renewals || []" :key="item.id" class="renew-row">
              <div class="row">
                <span class="tag" :class="item.riskLevel === 'HIGH' ? 'tag-cinnabar' : item.riskLevel === 'FOCUS' ? 'tag-amber' : 'tag-jade'">
                  {{ item.riskLevel === 'HIGH' ? '高风险' : item.riskLevel === 'FOCUS' ? '关注' : '正常' }}
                </span>
                <b style="font-size: 13.5px">{{ item.studentName }}</b>
                <span class="spacer"></span>
                <span class="small muted">{{ item.daysLeft }} 天后到期</span>
              </div>
              <p class="small muted" style="margin-top: 4px">剩 {{ item.remainingLessons }} 课时 · {{ item.reason }}</p>
            </div>
            <div v-if="!data.renewals?.length" class="empty">暂无续费风险</div>
          </div>
        </div>

        <div v-if="isSales" class="card ai-block">
          <div class="ai-head"><span class="ai-label">今日建议</span></div>
          <p class="ai-text small">
            1. 先处理 {{ data.todayFollows?.length || 0 }} 条待处理线索，逾期越久越难约到店。<br>
            2. 公海优先挑意向 A/B 级线索认领，当天完成首响。<br>
            3. 试听一定要约到具体时段，别只问「什么时候方便」。
          </p>
        </div>
      </div>
    </div>

    <Drawer :open="lessonOpen" :title="currentLesson?.className + ' · 点名'" @close="lessonOpen = false">
      <div v-if="currentLesson" class="stack">
        <div class="info-line">{{ currentLesson.unitName }} · {{ currentLesson.startTime }}-{{ currentLesson.endTime }}</div>
        <div v-for="student in lessonStudents" :key="student.id" class="attend-item">
          <div class="attend-row">
            <div class="avatar sm" :style="{ background: student.avatarColor || 'var(--pine)' }">{{ student.name.slice(0, 1) }}</div>
            <b>{{ student.name }}</b>
            <span class="spacer"></span>
            <div class="chip-tabs">
              <button v-for="opt in attendOptions" :key="opt.value"
                      :class="{ on: attendance[student.id] === opt.value }"
                      @click="attendance[student.id] = opt.value">{{ opt.label }}</button>
            </div>
          </div>
          <div class="attend-extra">
            <img v-if="photos[student.id]" :src="api.fileUrl(photos[student.id])" class="att-photo" alt="点名照片" />
            <label class="att-btn att-upload">
              <input type="file" accept="image/*" hidden @change="uploadStudentPhoto(student.id, $event)" />
              {{ photos[student.id] ? '更换照片' : '拍照/上传' }}
            </label>
            <button v-if="photos[student.id]" class="att-btn" @click="photos[student.id] = ''">删除照片</button>
            <span class="spacer"></span>
            <span v-if="checkIn[student.id]" class="small muted">到校 {{ hm(checkIn[student.id]) }}</span>
            <input v-model="checkInInput[student.id]" type="time" class="input att-time" />
            <button class="att-btn" @click="markCheckIn(student)">到校</button>
          </div>
        </div>
        <div v-if="!lessonStudents.length" class="empty">该班级暂无学员</div>
        <button class="btn btn-primary btn-block" @click="saveAttendance">保存点名（{{ Object.keys(attendance).length }} 人）</button>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import { holdMin } from '../../utils/feedback'

const auth = useAuthStore()
const router = useRouter()
const data = ref({})
const loading = ref(false)
const refreshing = ref(false)
const toast = ref('')
const lessonOpen = ref(false)
const currentLesson = ref(null)
const lessonStudents = ref([])
const attendance = reactive({})
// 快速点名同样支持拍照与到校时间：照片随点名一起保存，到校点一下即时落库并通知家长
const photos = reactive({})
const checkIn = reactive({})
const checkInInput = reactive({})

const askText = ref('')
const askLoading = ref(false)
const askResult = ref({})
const risk = ref({})
const riskLoading = ref(false)
const riskError = ref('')
const quickAsks = [
  '本周新增了多少线索',
  '今天有多少人打卡、多少条待点评',
  '哪些学员有续费风险',
  '今天有几节课'
]
const canAsk = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const canSeeRisk = computed(() => !['SALES', 'PARENT'].includes(auth.user?.role))
const isSales = computed(() => auth.user?.role === 'SALES')
const isTeacher = computed(() => auth.user?.role === 'TEACHER')
const isBoss = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
// 问候语按当前时间动态显示，并随分钟/切回页面刷新，避免下午、晚上仍显示「早上好」
const now = ref(new Date())
const syncNow = () => { now.value = new Date() }
const onPageVisible = () => { if (!document.hidden) syncNow() }
let clockTimer = null
const greeting = computed(() => {
  const hour = now.value.getHours()
  if (hour < 12) return '上午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})
const subtitle = computed(() => {
  if (isSales.value) {
    return `${today} · 今天待跟进 ${data.value.todayFollows?.length || 0} 条线索，公海还有机会`
  }
  if (isTeacher.value) {
    return `${today} · 今天有 ${data.value.todayLessons?.length || 0} 节课，${pending.value} 条点评待确认`
  }
  return `${today} · 今天有 ${data.value.todayLessons?.length || 0} 节课，${pending.value} 条 AI 点评待确认`
})

const attendOptions = [
  { value: 'PRESENT', label: '到课' },
  { value: 'LEAVE', label: '请假' },
  { value: 'ABSENT', label: '缺勤' }
]

const today = new Date().toLocaleDateString('zh-CN', { year: 'numeric', month: 'long', day: 'numeric', weekday: 'long' })
const pending = computed(() => data.value.checkin?.pending || 0)
// 待办 / 消息概览卡：读 /api/workbench/summary，与侧栏 badge、待办 Tab 同源
const summary = ref({ todo: { total: 0, overdue: 0, byCategory: {} }, message: { unread: 0 } })
// 逾期数字已并入「今日待跟进」的提示文案，指标卡不再重复出第二张
const visibleMetrics = computed(() => (data.value.metrics || []).filter((m) => m.key !== 'followOverdue'))
// 漏斗总数取后端与线索池同口径的去重线索数（销售仅本人线索、不含公海），
// 不再把各阶段累计到达数相加，避免同一线索被重复计数导致总数偏大
const funnelTotal = computed(() => {
  if (data.value.funnelTotal != null) return Number(data.value.funnelTotal)
  return (data.value.funnel || []).reduce((sum, s) => sum + Number(s.count), 0)
})
const funnelScope = computed(() => (isSales.value
  ? {
      text: `我的线索 ${funnelTotal.value} 条（不含公海）`,
      hint: '与线索池「我的」同口径，不含公海线索；各阶段为累计到达数，同一条线索会出现在多个阶段，阶段之和会大于线索数'
    }
  : {
      text: `累计线索 ${funnelTotal.value} 条`,
      hint: '累计线索按去重后的线索条数统计；各阶段为累计到达数，同一条线索会出现在多个阶段，阶段之和会大于线索数'
    }))
const maxFunnel = computed(() => Math.max(1, ...(data.value.funnel || []).map((s) => Number(s.count))))

const barWidth = (count) => Math.max(4, Math.round((Number(count) / maxFunnel.value) * 100))
const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

// 返回是否加载成功，供刷新按钮判断是否提示「已刷新」
const load = async () => {
  loading.value = true
  try {
    data.value = await api.dashboard()
    try {
      summary.value = await api.workbenchSummary()
    } catch (e) {
      /* 概览卡失败不影响工作台主体 */
    }
    return true
  } catch (e) {
    notify(e.message)
    return false
  } finally {
    loading.value = false
  }
}

// 顶栏刷新：带按钮反馈，成功才提示，失败由 load 内部提示
const refresh = async () => {
  if (refreshing.value) return
  const started = Date.now()
  refreshing.value = true
  try {
    if (await load()) notify('已刷新')
  } finally {
    await holdMin(started, 900)
    refreshing.value = false
  }
}

const runAsk = async () => {
  if (!askText.value.trim()) return
  askLoading.value = true
  askResult.value = {}
  try {
    askResult.value = await api.aiAsk(askText.value.trim())
  } catch (e) {
    notify(e.message)
  } finally {
    askLoading.value = false
  }
}

const askQuick = (q) => {
  askText.value = q
  runAsk()
}

const loadRisk = async () => {
  if (!canSeeRisk.value || riskLoading.value) return
  // 缓存命中时接口很快，保证「分析中…」至少可见 900ms，否则用户看不到任何反馈
  const started = Date.now()
  riskLoading.value = true
  riskError.value = ''
  try {
    risk.value = (await api.aiRiskAlerts()) || {}
  } catch (e) {
    // 无权限、额度不足或超时都只在卡片里提示，不弹全局错误，也不影响已渲染的主数据
    riskError.value = '风险分析暂时不可用，稍后点「刷新」重试'
  } finally {
    await holdMin(started, 900)
    riskLoading.value = false
  }
}

// 首页只展示风险最高的前 3 名，避免右列被风险卡拉得过长
const riskPreview = computed(() => (risk.value.items || []).slice(0, 3))
const riskTotal = computed(() => Number(risk.value.total || (risk.value.items || []).length || 0))
const goRiskItem = (item) => router.push({ path: '/pc/risk-alerts', query: { studentId: item?.studentId } })
const goStudents = () => router.push('/pc/students')
const goLeads = () => router.push('/pc/leads')

const openLesson = async (lesson) => {
  currentLesson.value = lesson
  lessonOpen.value = true
  Object.keys(attendance).forEach((k) => delete attendance[k])
  Object.keys(photos).forEach((k) => delete photos[k])
  Object.keys(checkIn).forEach((k) => delete checkIn[k])
  Object.keys(checkInInput).forEach((k) => delete checkInInput[k])
  try {
    const detail = await api.lesson(lesson.id)
    lessonStudents.value = detail.students || []
    lessonStudents.value.forEach((s) => {
      attendance[s.id] = s.attendance || 'PRESENT'
      if (s.photoKey) photos[s.id] = s.photoKey
      if (s.checkInTime) checkIn[s.id] = s.checkInTime
    })
  } catch (e) {
    notify(e.message)
  }
}

// 当前时间 HH:mm，老师不选时间时点「到校」直接按现在记
const nowHm = () => {
  const d = new Date()
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

// 后端返回的完整时间只展示时分
const hm = (value) => (value ? String(value).slice(11, 16) : '')

const uploadStudentPhoto = async (studentId, event) => {
  const file = event.target.files && event.target.files[0]
  if (!file) return
  if (file.size > 20 * 1024 * 1024) {
    notify('照片不能超过 20MB')
    event.target.value = ''
    return
  }
  try {
    const uploaded = await api.uploadFile(file)
    photos[studentId] = uploaded.url
    notify('照片已上传，保存点名后生效')
  } catch (e) {
    notify(e.message)
  } finally {
    event.target.value = ''
  }
}

// 到校：立即落库并通知家长，与班级页点名抽屉共用同一个接口
const markCheckIn = async (student) => {
  const time = checkInInput[student.id] || nowHm()
  try {
    const res = await api.attendanceCheck(currentLesson.value.id, { studentId: student.id, action: 'CHECK_IN', time })
    checkIn[student.id] = res.checkInTime
    checkInInput[student.id] = time
    if (res.status) attendance[student.id] = res.status
    notify(`${student.name} 已记录到校 ${time}` + (res.notified ? '，已通知家长' : ''))
  } catch (e) {
    notify(e.message)
  }
}

const saveAttendance = async () => {
  if (!currentLesson.value) return
  try {
    const items = Object.entries(attendance).map(([studentId, status]) => ({
      studentId: Number(studentId),
      status,
      // 不传表示保持原照片，传空串表示清空
      photoKey: photos[studentId] || '',
      // 只提交老师填了时间的学员，已经记过到校的不会被清掉
      checkInTime: checkInInput[studentId] || undefined
    }))
    await api.saveAttendance(currentLesson.value.id, items)
    notify('点名已保存')
    lessonOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(() => {
  syncNow()
  clockTimer = setInterval(syncNow, 60 * 1000)
  document.addEventListener('visibilitychange', onPageVisible)
})

onBeforeUnmount(() => {
  clearInterval(clockTimer)
  document.removeEventListener('visibilitychange', onPageVisible)
})

onMounted(async () => {
  // 先拿经营概览等主数据渲染首屏，风险预警在主数据完成后再异步加载，避免同步等待拖慢首屏
  await load()
  loadRisk()
})
</script>

<style scoped>
.funnel { display: flex; flex-direction: column; gap: 9px; margin-top: 12px; }
.funnel-row { display: grid; grid-template-columns: 74px 1fr 40px; align-items: center; gap: 10px; }
.f-label { font-size: 12px; color: var(--ink-2); }
.f-bar { height: 16px; background: #F1EEE3; border-radius: var(--r-sm); overflow: hidden; }
.f-bar > i { display: block; height: 100%; background: linear-gradient(90deg, var(--pine-hover), var(--jade)); border-radius: var(--r-sm); transition: width .4s; }
.funnel-row:first-child .f-bar > i { background: linear-gradient(90deg, var(--cinnabar), var(--seal-border)); }
.f-count { text-align: right; font-size: 13px; color: var(--pine-deep); }
.renew-row { border-bottom: 1px dashed var(--line-2); padding-bottom: 9px; }
.follow-row { width: 100%; text-align: left; background: #fff; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 11px; }
.follow-row:active { background: var(--table-hover); }
.renew-row:last-child { border-bottom: none; padding-bottom: 0; }
.checkin-stats { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; margin-top: 12px; text-align: center; }
.checkin-stats span { display: block; font-size: 22px; color: var(--pine-deep); }
.checkin-stats small { font-size: 11px; color: var(--ink-3); }
.attend-row { display: flex; align-items: center; gap: 9px; padding: 9px 0; }
/* 快速点名的拍照与到校：点名下第二行，与班级页点名抽屉保持一致的样式 */
.attend-item { border-bottom: 1px dashed var(--line); }
.attend-extra { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; padding: 0 0 9px; }
.att-photo { width: 34px; height: 34px; object-fit: cover; border-radius: 8px; border: 1px solid var(--line); }
.att-upload { cursor: pointer; }
.att-time { width: 92px; padding: 4px 6px; font-size: 12px; }
.att-btn { border: 1px solid var(--line); background: var(--card); border-radius: 8px; padding: 4px 10px; font-size: 12px; color: var(--ink-2); cursor: pointer; }

.ask-card { margin-top: 14px; }
.ask-row { display: flex; gap: 8px; margin-top: 10px; }
.ask-row .input { flex: 1; }
.ask-chips { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 8px; }
.ask-chip { border: 1px dashed var(--line-2); background: #FCFAF3; color: var(--ink-2); border-radius: 999px; min-height: 32px; padding: 3px 11px; font-size: 12px; }
.ask-chip:hover { border-color: var(--pine); color: var(--pine); }
.ask-bullets { margin: 6px 0 0 16px; list-style: disc; }
.ask-bullets li { font-size: 12.5px; color: var(--ink-2); line-height: 1.75; }
.risk-item { width: 100%; text-align: left; background: #fff; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 11px; }
.risk-item:active { background: var(--table-hover); }
/* 风险预警骨架屏：主数据已渲染，风险数据异步补位 */
.risk-skeleton { height: 54px; border-radius: var(--r-sm); background: linear-gradient(90deg, #F1EEE3 25%, #FAF7EE 50%, #F1EEE3 75%); background-size: 200% 100%; animation: risk-shimmer 1.2s ease-in-out infinite; }
@keyframes risk-shimmer { from { background-position: 200% 0; } to { background-position: -200% 0; } }

/* 移动端：今日课程改卡片式，便于点按点名 */
.lesson-cards { display: none; flex-direction: column; gap: 8px; margin-top: 10px; }
.lesson-card { display: flex; align-items: center; gap: 10px; width: 100%; padding: 11px 12px; border: 1px solid var(--line); border-radius: 12px; background: #fff; text-align: left; }
.lesson-card:active { background: var(--table-hover); }
.lc-time { flex: none; width: 52px; font-size: 14px; color: var(--pine-deep); line-height: 1.25; }
.lc-time small { display: block; font-size: 10.5px; color: var(--ink-3); }
.lc-main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.lc-main b { font-size: 14px; color: var(--pine-deep); }
.lc-main span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.lc-side { flex: none; display: flex; flex-direction: column; align-items: flex-end; gap: 4px; }
.lc-go { font-size: 11.5px; color: var(--cinnabar); }
/* 待办概览卡：四个分类是同源计数，样式与指标卡一致但不抢主视觉 */
.todo-overview { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; margin-top: 10px; }
.todo-cell { display: flex; flex-direction: column; align-items: center; gap: 2px; padding: 10px 6px; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--card); }
.todo-cell b { font-size: 20px; color: var(--pine-deep); }
.todo-cell span { font-size: 11.5px; color: var(--ink-3); }
@media (max-width: 860px) {
  .lesson-cards { display: flex; }
  .ask-row { flex-direction: column; }
  .ask-row .btn { width: 100%; }
  .page-actions { width: 100%; }
  .page-actions .btn { flex: 1; }
  .metric { padding: 13px 14px; }
  .metric .m-value { font-size: 25px; }
  .funnel-row { grid-template-columns: 64px 1fr 34px; gap: 8px; }
  .attend-row { flex-wrap: wrap; }
  .attend-row .chip-tabs { margin-left: auto; }
  .checkin-stats span { font-size: 20px; }
}
</style>
