<template>
  <div class="m-page calm-m-home">
    <div class="greet">
      <div class="small muted">{{ today }}</div>
      <h1 class="m-greet">{{ greeting }}，{{ auth.user?.name }}</h1>
      <p class="small muted">{{ auth.user?.orgName }}</p>
    </div>

    <div v-if="isBoss" class="brief">
      <div class="row">
        <span class="ai-label">AI 早报</span>
        <span class="spacer"></span>
        <button class="btn-link" :disabled="briefLoading" :aria-busy="briefLoading" @click="loadBrief(true)">
          {{ briefLoading ? '刷新中…' : '重新生成' }}
        </button>
      </div>
      <h2 class="brief-headline">{{ brief.headline || '正在整理今天的重点…' }}</h2>
      <div class="brief-actions">
        <div v-for="(a, i) in brief.actions || []" :key="i" class="brief-action">
          <span class="mono">{{ i + 1 }}</span>{{ a }}
        </div>
      </div>
    </div>

    <div v-else class="brief">
      <div class="row">
        <span class="ai-label">{{ isSales ? '招生工作台' : '教学工作台' }}</span>
      </div>
      <h2 class="brief-headline">
        {{ isSales
          ? `今日待跟进 ${followToday}${followOverdue > 0 ? ' · 逾期 ' + followOverdue : ''}`
          : `今天有 ${data.todayLessons?.length || 0} 节课，${data.checkin?.pending || 0} 条点评待确认` }}
      </h2>
      <div class="brief-actions">
        <router-link :to="isSales ? '/m/leads' : '/m/review'" class="brief-action">
          <span class="mono">1</span>{{ isSales ? '先处理逾期任务，再把今天到期的跟进做完' : '先处理待确认点评，家长当天看到反馈更愿意续费' }}
        </router-link>
        <router-link v-if="isSales && publicPool > 0" to="/m/leads" class="brief-action">
          <span class="mono">2</span>公海另有 {{ publicPool }} 条可认领，挑高意向的先完成首响
        </router-link>
      </div>
    </div>

    <div class="grid-2 grid metrics">
      <div v-for="m in visibleMetrics" :key="m.key" class="m-metric">
        <span class="small muted">{{ m.label }}</span>
        <b class="mono">{{ m.value }}<small>{{ m.unit }}</small></b>
        <span class="small" style="color: var(--cinnabar)">{{ m.hint }}</span>
      </div>
    </div>

    <!-- 快捷入口只放底栏没有的动作，并上移到今日清单之前，手机首屏就能点到 -->
    <template v-if="quicks.length">
      <h2 class="m-sec">快捷入口</h2>
      <div class="quick-grid">
        <router-link v-for="q in quicks" :key="q.path" :to="q.path" class="quick-item">
          <Icon :name="q.icon" :size="20" />
          <b>{{ q.label }}</b>
          <span>{{ q.sub }}</span>
        </router-link>
      </div>
    </template>

    <template v-if="isSales">
      <h2 class="m-sec">今日待处理</h2>
      <div class="m-list">
        <router-link v-for="lead in data.todayFollows || []" :key="lead.id" to="/m/leads" class="m-row">
          <div class="meta">
            <b>{{ lead.childName }}</b>
            <span>{{ lead.parentName }} · {{ lead.stageLabel }} · 意向 {{ lead.intentScore || 0 }} 分</span>
          </div>
          <span class="tag" :class="lead.overdueDays > 0 ? 'tag-cinnabar' : 'tag-amber'">
            {{ lead.overdueDays > 0 ? '逾期 ' + lead.overdueDays + ' 天' : '今日到期' }}
          </span>
        </router-link>
        <div v-if="!data.todayFollows?.length" class="empty">今天没有到期跟进，去公海挑一条</div>
      </div>
    </template>

    <template v-else>
      <h2 class="m-sec">今日课程</h2>
      <div class="m-list">
        <div v-for="l in data.todayLessons || []" :key="l.id" class="m-row">
          <div class="time mono">{{ l.startTime }}</div>
          <div class="meta">
            <b>{{ l.className }}</b>
            <span>{{ l.unitName }} · {{ l.teacherName }}</span>
          </div>
          <span class="tag" :class="l.present === l.total ? 'tag-jade' : 'tag-amber'">出勤 {{ l.present }}/{{ l.total }}</span>
        </div>
        <div v-if="!data.todayLessons?.length" class="empty">今天没有排课</div>
      </div>
    </template>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const data = ref({})
const brief = ref({})
const briefLoading = ref(false)
const toast = ref('')

const isSales = computed(() => auth.user?.role === 'SALES')
const isBoss = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

// 首页口径与线索页 chips、后端统一统计一致：个人待办只算自己负责的线索，
// 公海只作为可认领资源单独提示，不计入个人逾期
const metricValue = (key) => {
  const metric = (data.value.metrics || []).find((m) => m.key === key)
  return Number(metric?.value || 0)
}
const followToday = computed(() => metricValue('followToday'))
const followOverdue = computed(() => metricValue('followOverdue'))
const publicPool = computed(() => metricValue('publicPool'))
// 首页只在标题出现一次「今日待跟进 X · 逾期 Y」，指标卡不再重复这两个数字
const visibleMetrics = computed(() => (data.value.metrics || [])
  .filter((m) => !['followToday', 'followOverdue'].includes(m.key)))

const now = ref(new Date())
const syncNow = () => { now.value = new Date() }
const onPageVisible = () => { if (!document.hidden) syncNow() }
let clockTimer = null

// 日期与问候语都基于 now 这个响应式时间：computed 里直接 new Date() 没有依赖，
// 页面从后台切回来时不会重算，早上打开会一整天都显示「早上好」
const today = computed(() => now.value.toLocaleDateString('zh-CN', { month: 'long', day: 'numeric', weekday: 'long' }))

const greeting = computed(() => {
  const hour = now.value.getHours()
  if (hour < 6) return '夜深了'
  if (hour < 12) return '早上好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

// 快捷入口只保留底栏 tab 之外的动作：线索跟进、企微消息已与底部导航重复，改由「记跟进」「约试听」等动作承担
const allQuicks = [
  { path: '/m/leads', label: '记跟进', sub: '首响 · 拨号', icon: 'leads', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { path: '/m/trials', label: '约试听', sub: '邀约 · 到店', icon: 'target', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { path: '/m/checkin', label: '打卡纠音', sub: '录音 · 评分', icon: 'checkin', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { path: '/m/homework', label: '作业批改', sub: '拍照 · 复核', icon: 'check', roles: ['BOSS', 'PLATFORM_ADMIN', 'TEACHER'] },
  { path: '/m/feedback', label: '课后反馈', sub: '说一句就够', icon: 'feedback', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { path: '/m/renewal', label: '续费方案', sub: '风险 · 话术', icon: 'renew', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { path: '/m/album', label: '课堂相册', sub: '照片 · 视频', icon: 'image', roles: ['TEACHER'] },
  { path: '/m/coursewares', label: '在线课件', sub: '上课直接打开', icon: 'book', roles: ['TEACHER'] },
  { path: '/m/wecom', label: '家长会话', sub: '微信客服回复', icon: 'chat', roles: ['TEACHER'] }
]

const quicks = computed(() => allQuicks.filter((q) => q.roles.includes(auth.user?.role)))

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

// manual 为 true 表示用户点「重新生成」，只有手动刷新才提示结果，首次进入不打扰
const loadBrief = async (manual = false) => {
  if (briefLoading.value) return
  briefLoading.value = true
  try {
    brief.value = await api.mobileBrief()
    if (manual) notify('早报已刷新')
  } catch (e) {
    notify(e.message)
  } finally {
    briefLoading.value = false
  }
}

// 每分钟与每次回到前台都刷新时间，跨中午/傍晚和跨天都能立即显示正确问候
onMounted(() => {
  syncNow()
  clockTimer = setInterval(syncNow, 60 * 1000)
  document.addEventListener('visibilitychange', onPageVisible)
  window.addEventListener('focus', syncNow)
})

onBeforeUnmount(() => {
  clearInterval(clockTimer)
  document.removeEventListener('visibilitychange', onPageVisible)
  window.removeEventListener('focus', syncNow)
})

onMounted(async () => {
  if (isBoss.value) loadBrief()
  try {
    data.value = await api.mobileHome()
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
/* 首页纵向节奏统一 16px，区块之间不再忽宽忽窄 */
.greet { padding: 10px 2px 16px; }
.m-greet { font-family: var(--kai); font-size: 26px; color: var(--pine-deep); letter-spacing: 2px; margin-top: 2px; }
.metrics { margin-top: 16px; }
.m-sec { margin: 16px 2px 9px; }
.brief { background: linear-gradient(150deg, var(--pine-hover), var(--pine-deep)); color: var(--on-dark); border-radius: 16px; padding: 16px 17px; }
.brief .ai-label { color: var(--seal-accent); }
.brief .btn-link { color: #B9C7BE; }
.brief-headline { font-family: var(--kai); font-size: 19px; font-weight: 400; letter-spacing: 1px; line-height: 1.55; margin: 8px 0 12px; }
.brief-actions { display: flex; flex-direction: column; gap: 8px; }
.brief-action { background: rgba(255, 255, 255, .08); border-radius: var(--r-sm); padding: 8px 11px; font-size: 12.5px; color: #E4EBE5; display: flex; gap: 8px; align-items: flex-start; }
.brief-action span { color: var(--seal-accent); font-size: 12px; }
a.brief-action { color: #E4EBE5; text-decoration: none; }
.m-metric { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 13px 14px; display: flex; flex-direction: column; gap: 2px; }
.m-metric b { font-size: 26px; color: var(--pine-deep); line-height: 1.2; }
.m-metric b small { font-size: 11px; color: var(--ink-3); margin-left: 3px; }
.time { font-size: 13px; color: var(--pine-deep); width: 44px; }
.quick-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
.quick-item { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 14px; display: flex; flex-direction: column; gap: 3px; color: var(--pine); }
.quick-item b { font-size: 14px; color: var(--ink); }
.quick-item span { font-size: 11px; color: var(--ink-3); }
</style>
