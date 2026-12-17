<template>
  <div class="m-page">
    <div class="m-card head-card">
      <div class="row">
        <div>
          <b style="font-size: 15px">{{ dateLabel }}</b>
          <div class="small muted">{{ scopeHint }}</div>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="refresh">
          {{ loading ? '刷新中…' : '刷新' }}
        </button>
      </div>
      <div class="stat-row">
        <div><b class="mono">{{ headerTotal }}</b><span>当天课次</span></div>
        <div><b class="mono">{{ headerFinished }}</b><span>已完成</span></div>
        <div><b class="mono">{{ pendingCount }}</b><span>待点名</span></div>
      </div>
    </div>

    <div class="day-wrap">
      <div class="day-strip">
        <button v-for="d in days" :key="d.date" class="day-chip" :class="{ on: d.date === selected }" @click="selected = d.date">
          <span>{{ d.week }}</span>
          <b class="mono">{{ d.day }}</b>
        </button>
      </div>
    </div>

    <div class="m-list">
      <button v-for="l in lessons" :key="l.id" class="m-row lesson" :class="{ trial: l.isTrial }" @click="open(l)">
        <div class="time">
          <b class="mono">{{ l.startTime }}</b>
          <span>{{ l.endTime }}</span>
        </div>
        <div class="meta">
          <b>{{ l.className }}<span v-if="l.isTrial" class="tag tag-cinnabar" style="margin-left: 5px">试听</span><span v-if="l.isOneOnOne" class="tag tag-jade" style="margin-left: 5px">1对1</span></b>
          <span>{{ l.unitName || l.courseName || '未填写内容' }} · {{ l.teacherName || '待分配老师' }}</span>
          <span class="small muted">{{ l.isTrial ? '试听不计课时，到店后可转学员'
            : l.isMakeup ? (l.studentName ? '学员 ' + l.studentName + ' · 补课' : '补课')
              : (l.roomName || '教室待定') }}</span>
        </div>
        <div class="right">
          <span class="tag" :class="statusTone(l)">{{ statusLabel(l) }}</span>
          <span v-if="!l.isTrial && !l.isMakeup && !l.isOneOnOne" class="small muted">到 {{ l.present || 0 }} / {{ l.studentCount ?? '—' }}</span>
        </div>
      </button>
      <div v-if="!lessons.length" class="empty">
        <b>当天没有排课</b>
        可以切换到其他日期，或到电脑版排课
      </div>
    </div>

    <Teleport to="body">
      <div v-if="activeMakeup" class="sheet-mask" @click.self="activeMakeup = null">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <b style="font-size: 16px">补课安排</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="activeMakeup = null">关闭</button>
          </div>
          <div class="stack" style="margin-top: 12px; gap: 8px">
            <div class="row">
              <span class="small muted" style="width: 56px; flex: none">学员</span>
              <b>{{ activeMakeup.studentName || '—' }}</b>
            </div>
            <div class="row">
              <span class="small muted" style="width: 56px; flex: none">班级</span>
              <b>{{ activeMakeup.className || '—' }}</b>
            </div>
            <div class="row">
              <span class="small muted" style="width: 56px; flex: none">时间</span>
              <b>{{ activeMakeup.lessonDate }} {{ activeMakeup.startTime }}-{{ activeMakeup.endTime }}</b>
            </div>
            <div class="row">
              <span class="small muted" style="width: 56px; flex: none">内容</span>
              <b>{{ activeMakeup.courseName || '补课' }}</b>
            </div>
            <div class="row">
              <span class="small muted" style="width: 56px; flex: none">状态</span>
              <span class="tag" :class="activeMakeup.status === 'DONE' ? 'tag-jade' : 'tag-amber'">
                {{ statusLabel(activeMakeup) }}
              </span>
            </div>
            <div v-if="activeMakeup.remark" class="small muted">备注：{{ activeMakeup.remark }}</div>
            <div class="small muted">补课点名与核销请在电脑端「补课管理」操作。</div>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const router = useRouter()
const lessons = ref([])
// 接口汇总值：老师课表接口已按课次 + 补课 + 试听去重统计，页头优先用它，
// 避免前端把 1对1 课次合并两遍后页头数字被放大
const summary = ref(null)
const loading = ref(false)
const toast = ref('')
const activeMakeup = ref(null)
const selected = ref(todayText())

const weekNames = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

// 校长 / 平台管理员看全机构课表（含试听与补课），老师只看自己
const isManager = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const scopeHint = computed(() => {
  if (auth.user?.role === 'TEACHER') return '只显示我带的课'
  if (isManager.value) return '本机构全部课程（含试听与补课）'
  return '本校区全部课程'
})

function todayText() {
  const now = new Date()
  const offset = now.getTimezoneOffset() * 60000
  return new Date(now.getTime() - offset).toISOString().slice(0, 10)
}

const days = computed(() => {
  const base = new Date(`${todayText()}T00:00:00`)
  return Array.from({ length: 10 }).map((_, i) => {
    const d = new Date(base.getTime() + i * 86400000)
    const date = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
    return { date, week: i === 0 ? '今天' : weekNames[d.getDay()], day: String(d.getDate()).padStart(2, '0') }
  })
})

const dateLabel = computed(() => {
  const d = new Date(`${selected.value}T00:00:00`)
  return `${d.getMonth() + 1}月${d.getDate()}日 ${weekNames[d.getDay()]}`
})
// 已结束口径：课次 FINISHED，试听到店（DONE / 已转化）与已核销补课也算完成
const isDone = (lesson) => lesson.status === 'FINISHED'
  || (lesson.isTrial && (lesson.status === 'DONE' || lesson.status === 'CONVERTED'))
  || (lesson.isMakeup && lesson.status === 'DONE')
const finishedCount = computed(() => lessons.value.filter(isDone).length)
const headerTotal = computed(() => summary.value?.total ?? lessons.value.length)
const headerFinished = computed(() => summary.value?.finished ?? finishedCount.value)
const pendingCount = computed(() => Math.max(0, headerTotal.value - headerFinished.value))

const statusLabel = (lesson) => {
  if (lesson.isTrial) {
    return { BOOKED: '试听待上', DONE: '已到店', CONVERTED: '已转化', CANCELED: '已取消' }[lesson.status] || '试听'
  }
  if (lesson.isMakeup) return lesson.status === 'DONE' ? '补课已完成' : '待补课'
  return {
    FINISHED: '已结束',
    ONGOING: '进行中',
    PENDING_ROLLCALL: '待点名',
    MISSED: '已结束未点名',
    PENDING_FINISH: '已点名待结课',
    CANCELED: '已取消'
  }[lesson.status] || '待上课'
}
const statusTone = (lesson) => {
  if (lesson.isTrial) return 'tag-cinnabar'
  if (lesson.status === 'MISSED') return 'tag-cinnabar'
  if (lesson.status === 'ONGOING' || lesson.status === 'PENDING_ROLLCALL' || lesson.status === 'PENDING_FINISH') return 'tag-amber'
  return isDone(lesson) ? 'tag-plain' : 'tag-jade'
}

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const load = async () => {
  loading.value = true
  let ok = true
  try {
    const list = await loadDayLessons()
    lessons.value = dedupeById(list).sort((a, b) => String(a.startTime || '').localeCompare(String(b.startTime || '')))
  } catch (e) {
    ok = false
    notify(e.message)
  } finally {
    loading.value = false
  }
  return ok
}

// 同一课次 id 只保留一张卡片：老师课表接口与班级课次接口都会带出 1对1 课次，
// 合并后必须按 id 去重，否则 5 个时段会渲染成 10 张卡片
const dedupeById = (list) => {
  const seen = new Set()
  return (list || []).filter((lesson) => {
    const key = String(lesson.id)
    if (seen.has(key)) return false
    seen.add(key)
    return true
  })
}

// 后端课表接口已把课次、补课、试听合并成课表项，这里按角色取用
const fetchScheduleItems = async () => {
  const schedule = await api.teacherSchedule({ from: selected.value, to: selected.value })
  summary.value = {
    total: Number(schedule?.total ?? 0),
    finished: Number(schedule?.finished ?? 0)
  }
  return (schedule?.days || []).flatMap((day) => day.lessons || [])
}

// 校长 / 平台管理员 / 老师统一用课表接口取当天的课次 + 补课 + 试听，
// 不再和 /lessons 拼接，从数据源上避免 1对1 重复；页头直接用接口汇总值
const loadDayLessons = async () => {
  summary.value = null
  if (isManager.value || auth.user?.role === 'TEACHER') {
    try {
      return await fetchScheduleItems()
    } catch (e) {
      // 后端未放开该角色时接口会报错，回退 /lessons，保证页面照常可用
      summary.value = null
    }
  }
  return (await api.lessons({ date: selected.value })) || []
}

// 手动刷新才提示结果，切换日期等自动加载保持安静
const refresh = async () => {
  if (loading.value) return
  if (await load()) notify('课表已刷新')
}

watch(selected, load)
// 试听没有课次详情，直接跳到试听跟进页处理到店与转化；
// 补课 id 是 "makeup-xxx"，不能当课次 id 去查点名详情，改成在课表页弹出补课安排
const open = (lesson) => {
  if (lesson.isMakeup) {
    activeMakeup.value = lesson
    return
  }
  if (lesson.isTrial) {
    router.push('/m/trials')
    return
  }
  if (!/^\d+$/.test(String(lesson.id || ''))) {
    notify('课次信息异常，请刷新课表后再试')
    return
  }
  router.push(`/m/lesson/${lesson.id}`)
}

onMounted(load)
</script>

<style scoped>
.head-card { margin-top: 2px; }
.stat-row { display: grid; grid-template-columns: repeat(3, 1fr); text-align: center; margin-top: 12px; border-top: 1px dashed var(--line); padding-top: 10px; }
.stat-row b { display: block; font-size: 19px; color: var(--pine-deep); }
.stat-row span { font-size: 10.5px; color: var(--ink-3); }
.day-wrap { position: relative; }
/* 右侧渐隐，提示日期条还能继续往左滑 */
.day-wrap::after { content: ''; position: absolute; right: 0; top: 0; bottom: 0; width: 16px; pointer-events: none; background: linear-gradient(90deg, rgba(245, 242, 233, 0), var(--paper)); }
/* 末尾留足内边距，最后一天滑出来后不会被右侧渐隐挡住 */
.day-strip { display: flex; gap: 7px; overflow-x: auto; padding: 12px 40px 4px 0; scrollbar-width: none; scroll-snap-type: x proximity; }
.day-strip::-webkit-scrollbar { display: none; }
.day-chip { flex: none; width: 50px; padding: 7px 0; border-radius: 12px; border: 1px solid var(--line); background: var(--card); display: flex; flex-direction: column; align-items: center; gap: 1px; color: var(--ink-2); scroll-snap-align: start; }
.day-chip span { font-size: 10px; }
.day-chip b { font-size: 15px; color: var(--pine-deep); }
.day-chip.on { background: var(--pine); border-color: var(--pine); }
.day-chip.on span, .day-chip.on b { color: var(--on-dark); }
.lesson { text-align: left; width: 100%; cursor: pointer; }
/* 试听和课次用不同左侧色条区分，扫一眼就知道今天还要带试听 */
.lesson.trial { border-left: 3px solid var(--cinnabar); }
.time { width: 52px; flex: none; display: flex; flex-direction: column; }
.time b { font-size: 15px; color: var(--pine-deep); }
.time span { font-size: 10.5px; color: var(--ink-3); }
.right { display: flex; flex-direction: column; align-items: flex-end; gap: 3px; }
</style>
