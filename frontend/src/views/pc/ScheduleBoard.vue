<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">智能排课</div>
        <div class="page-sub">
          按星期批量生成课次；PC 端拖动课程卡片即可调课，手机端用「调课」按钮；老师、教室时间冲突会自动拦下并给出原因
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm btn-primary" @click="openPlan">智能排课</button>
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row board-toolbar" style="gap: 8px; flex-wrap: wrap">
        <button class="btn btn-sm btn-ghost" @click="shiftWeek(-1)">上一周</button>
        <b class="week-range">{{ rangeText }}</b>
        <button class="btn btn-sm btn-ghost" @click="shiftWeek(1)">下一周</button>
        <button class="btn btn-sm" @click="goThisWeek">本周</button>
        <span class="spacer"></span>
        <select v-model="classFilter" class="select" style="width: 180px">
          <option :value="null">全部班级</option>
          <option v-for="item in classes" :key="item.id" :value="item.id">{{ item.name }}</option>
        </select>
        <span class="small muted">本周 {{ totalLessons }} 节课</span>
      </div>
    </div>

    <div v-if="!isMobile" class="card board-card" style="margin-top: 14px">
      <div class="board-scroll">
        <div class="board">
          <div class="board-corner"></div>
          <div v-for="day in visibleDays" :key="'head-' + day.date" class="board-day-head"
               :class="{ today: day.date === todayStr }">
            <b>{{ weekdayLabel(day.weekday) }}</b>
            <span>{{ shortDate(day.date) }}</span>
          </div>
          <template v-for="hour in hourRows" :key="'row-' + hour">
            <div class="board-hour">{{ hourLabel(hour) }}</div>
            <div v-for="day in visibleDays" :key="day.date + '-' + hour" class="board-cell"
                 :class="{ over: overKey === day.date + '#' + hour }"
                 @dragenter.prevent="onDragOver(day.date, hour)"
                 @dragover.prevent="onDragOver($event, day.date, hour)"
                 @drop.prevent="onDrop($event, day.date, hour)">
              <div v-for="l in lessonsAt(day, hour)" :key="l.id" class="lesson-card"
                   :class="toneOf(l.status)"
                   :draggable="l.status !== 'FINISHED'"
                   :title="l.status === 'FINISHED' ? '已结课，不能拖动调课' : '拖动到目标日期与时间调课'"
                   @dragstart="onDragStart($event, l)" @dragend="onDragEnd">
                <b>{{ l.startTime }}-{{ l.endTime }}</b>
                <span class="lc-name">{{ l.className || '未分班' }}</span>
                <span class="lc-meta">
                  {{ l.teacherName || '未分配老师' }}<template v-if="l.roomName"> · {{ l.roomName }}</template>
                </span>
              </div>
            </div>
          </template>
        </div>
      </div>
      <div class="small muted" style="padding: 0 12px 12px">
        提示：把课程卡片拖到目标日期的整点格子里，会弹出确认框让你微调时间、老师与教室；已结课的课次不能拖动。
      </div>
    </div>

    <div v-else class="card pad-sm" style="margin-top: 14px">
      <div class="day-tabs">
        <button v-for="day in visibleDays" :key="'tab-' + day.date" class="day-tab"
                :class="{ on: mobileDate === day.date, today: day.date === todayStr }"
                @click="mobileDate = day.date">
          <b>{{ weekdayLabel(day.weekday) }}</b>
          <span>{{ shortDate(day.date) }}</span>
        </button>
      </div>
      <div class="m-list">
        <div v-for="l in mobileLessons" :key="l.id" class="m-item">
          <div class="m-time">
            <b>{{ l.startTime }}</b>
            <span>{{ l.endTime }}</span>
          </div>
          <div class="m-main">
            <div class="row" style="gap: 6px">
              <b class="small">{{ l.className || '未分班' }}</b>
              <span class="tag" :class="tagOf(l.status)">{{ statusLabel(l.status) }}</span>
            </div>
            <div class="small muted">
              {{ l.teacherName || '未分配老师' }}<template v-if="l.roomName"> · {{ l.roomName }}</template>
              · {{ l.studentCount || 0 }} 人
            </div>
          </div>
          <button class="btn btn-sm btn-ghost" :disabled="l.status === 'FINISHED'" @click="openMove(l)">调课</button>
        </div>
        <div v-if="!mobileLessons.length" class="empty">这一天还没有安排课程</div>
      </div>
    </div>

    <Drawer :open="moveOpen" title="调课确认" @close="moveOpen = false">
      <div v-if="moveTarget" class="stack">
        <div class="small muted">
          当前：{{ moveTarget.className || '未分班' }} · {{ moveTarget.lessonDate }}
          {{ moveTarget.startTime }}-{{ moveTarget.endTime }}
        </div>
        <div class="field">
          <label>上课日期</label>
          <input v-model="moveForm.lessonDate" type="date" class="input" />
        </div>
        <div class="field-row">
          <div class="field"><label>开始时间</label><input v-model="moveForm.startTime" type="time" class="input" /></div>
          <div class="field"><label>结束时间</label><input v-model="moveForm.endTime" type="time" class="input" /></div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>老师（留空保持不变）</label>
            <select v-model="moveForm.teacherId" class="select">
              <option :value="null">保持不变</option>
              <option v-for="m in members" :key="m.id" :value="m.id">{{ m.name }}（{{ m.title || m.role }}）</option>
            </select>
          </div>
          <div class="field">
            <label>教室（留空保持不变）</label>
            <select v-model="moveForm.roomId" class="select">
              <option :value="null">保持不变</option>
              <option v-for="r in rooms" :key="r.id" :value="r.id">{{ r.name }}</option>
            </select>
          </div>
        </div>
        <div class="row" style="gap: 8px">
          <button class="btn" @click="moveOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="moving" @click="submitMove">
            {{ moving ? '提交中…' : '确认调课' }}
          </button>
        </div>
        <div class="small muted">老师或教室在该时间段已有课时，会直接提示冲突原因，不会强行排上。</div>
      </div>
    </Drawer>

    <Drawer :open="planOpen" title="智能排课" @close="planOpen = false">
      <div class="stack">
        <div class="field">
          <label>班级</label>
          <select v-model="plan.classId" class="select" @change="onPlanClass">
            <option :value="null">请选择班级</option>
            <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
          </select>
        </div>
        <div v-if="!classes.length" class="info-line">
          当前校区还没有班级：可以在顶部切换为「全部校区」，或先在「班级与排课」里创建班级。
        </div>
        <div class="field-row">
          <div class="field">
            <label>课程</label>
            <select v-model="plan.courseId" class="select">
              <option :value="null">跟随班级</option>
              <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>老师</label>
            <select v-model="plan.teacherId" class="select">
              <option :value="null">跟随班级</option>
              <option v-for="m in members" :key="m.id" :value="m.id">{{ m.name }}</option>
            </select>
          </div>
        </div>
        <div class="field">
          <label>教室</label>
          <select v-model="plan.roomId" class="select">
            <option :value="null">跟随班级 / 不指定</option>
            <option v-for="r in rooms" :key="r.id" :value="r.id">{{ r.name }}</option>
          </select>
        </div>
        <div class="field">
          <label>上课星期（可多选）</label>
          <div class="row" style="gap: 6px; flex-wrap: wrap">
            <button v-for="d in weekdays" :key="d.value" class="tag weekday-btn"
                    :class="plan.weekdays.includes(d.value) ? 'tag-jade' : 'tag-plain'"
                    @click="toggleWeekday(d.value)">{{ d.label }}</button>
          </div>
        </div>
        <div class="field-row">
          <div class="field"><label>开始时间</label><input v-model="plan.startTime" type="time" class="input" /></div>
          <div class="field"><label>结束时间</label><input v-model="plan.endTime" type="time" class="input" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>起始日期</label><input v-model="plan.startDate" type="date" class="input" /></div>
          <div class="field"><label>连排周数</label>
            <input v-model.number="plan.weeks" type="number" min="1" max="26" class="input" />
          </div>
        </div>
        <div class="small muted">将生成 {{ planPreview }} 节课；同一班级同一时间已有课、老师或教室冲突的课次会自动跳过。</div>
        <div v-if="planResult" class="info-line">
          已生成 {{ planResult.created || 0 }} 节，跳过 {{ planResult.skipped || 0 }} 节
          <div v-for="(c, index) in (planResult.conflicts || []).slice(0, 3)" :key="index" class="small" style="margin-top: 4px">
            · {{ c.date }} {{ c.startTime }}：{{ c.reason }}
          </div>
        </div>
        <div class="row" style="gap: 8px">
          <button class="btn" @click="planOpen = false">关闭</button>
          <button class="btn btn-primary" :disabled="planning" @click="submitPlan">
            {{ planning ? '生成中…' : '生成课次' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const weekdays = [
  { value: 1, label: '周一' }, { value: 2, label: '周二' }, { value: 3, label: '周三' },
  { value: 4, label: '周四' }, { value: 5, label: '周五' }, { value: 6, label: '周六' },
  { value: 7, label: '周日' }
]

const loading = ref(false)
const moving = ref(false)
const planning = ref(false)
const toast = ref('')
const days = ref([])
const classes = ref([])
const courses = ref([])
const members = ref([])
const rooms = ref([])

function pad(value) {
  return String(value).padStart(2, '0')
}
function fmtDate(date) {
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}
function toDate(date) {
  return new Date(`${date}T00:00:00`)
}
function shiftDate(date, delta) {
  const d = toDate(date)
  d.setDate(d.getDate() + delta)
  return fmtDate(d)
}
function startOfWeek(date) {
  return shiftDate(date, -((toDate(date).getDay() + 6) % 7))
}
function shortDate(date) {
  return date ? `${date.slice(5, 7)}-${date.slice(8, 10)}` : ''
}
function minutesOf(time) {
  const [h, m] = String(time || '').split(':').map(Number)
  if (Number.isNaN(h)) return 0
  return h * 60 + (Number.isNaN(m) ? 0 : m)
}
function hourOf(time) {
  return Math.floor(minutesOf(time) / 60)
}
function addMinutes(time, delta) {
  const total = Math.min(23 * 60 + 59, minutesOf(time) + delta)
  return `${pad(Math.floor(total / 60))}:${pad(total % 60)}`
}
const hourLabel = (hour) => `${pad(hour)}:00`

const todayStr = fmtDate(new Date())
const weekStart = ref(startOfWeek(todayStr))
const classFilter = ref(null)
const mobileDate = ref(todayStr)
const isMobile = ref(false)
const dragging = ref(null)
const overKey = ref('')

const moveOpen = ref(false)
const moveTarget = ref(null)
const moveForm = reactive({ lessonDate: '', startTime: '', endTime: '', teacherId: null, roomId: null })

const planOpen = ref(false)
const planResult = ref(null)
const plan = reactive({
  classId: null, courseId: null, teacherId: null, roomId: null,
  weekdays: [], startTime: '18:00', endTime: '19:00', startDate: todayStr, weeks: 8
})

let toastTimer = null
const notify = (text) => {
  toast.value = text
  // 连续操作时（如成功后又遇到冲突）清掉上一条的定时器，避免旧定时器提前清空新提示
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => (toast.value = ''), 2400)
}

const visibleDays = computed(() => days.value.map((day) => ({
  ...day,
  lessons: classFilter.value
    ? (day.lessons || []).filter((l) => l.classId === classFilter.value)
    : (day.lessons || [])
})))

const totalLessons = computed(() => visibleDays.value.reduce((sum, day) => sum + (day.lessons || []).length, 0))

const rangeText = computed(() => `${weekStart.value} ~ ${shiftDate(weekStart.value, 6)}`)

// 08:00-21:00 每小时一行；课次落在 8~20 点之外的也补一行，避免卡片凭空消失
const hourRows = computed(() => {
  const hours = new Set()
  for (let h = 8; h <= 20; h += 1) hours.add(h)
  visibleDays.value.forEach((day) => (day.lessons || []).forEach((l) => {
    const h = hourOf(l.startTime)
    if (h >= 0 && h <= 23) hours.add(h)
  }))
  return [...hours].sort((a, b) => a - b)
})

const mobileLessons = computed(() => {
  const day = visibleDays.value.find((item) => item.date === mobileDate.value)
  return (day?.lessons || []).slice().sort((a, b) => String(a.startTime).localeCompare(String(b.startTime)))
})

const planPreview = computed(() => {
  const count = plan.weekdays.length
  const weeks = Math.max(1, Number(plan.weeks) || 1)
  return count === 0 ? 1 : count * weeks
})

const lessonsAt = (day, hour) => (day.lessons || []).filter((l) => hourOf(l.startTime) === hour)
const weekdayLabel = (weekday) => (weekdays[weekday - 1]?.label || '')
const statusLabel = (status) => ({
  PLANNED: '待上课', ONGOING: '进行中', PENDING_ROLLCALL: '待点名',
  MISSED: '已结束未点名', PENDING_FINISH: '已点名待结课', FINISHED: '已结课', CANCELED: '已取消'
}[status] || status || '')
const toneOf = (status) => (status === 'FINISHED' ? 'done'
  : status === 'MISSED' ? 'missed' : status === 'CANCELED' ? 'canceled' : 'planned')
const tagOf = (status) => (status === 'MISSED' ? 'tag-cinnabar'
  : status === 'ONGOING' || status === 'PENDING_ROLLCALL' || status === 'PENDING_FINISH' ? 'tag-amber'
    : status === 'FINISHED' || status === 'CANCELED' ? 'tag-plain' : 'tag-jade')

const load = async () => {
  loading.value = true
  try {
    const data = await api.scheduleBoard({ start: weekStart.value, end: shiftDate(weekStart.value, 6) })
    days.value = data?.days || []
    if (!days.value.some((day) => day.date === mobileDate.value)) {
      const today = days.value.find((day) => day.date === todayStr)
      mobileDate.value = today?.date || days.value[0]?.date || ''
    }
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const shiftWeek = (delta) => {
  weekStart.value = shiftDate(weekStart.value, delta * 7)
  load()
}

const goThisWeek = () => {
  weekStart.value = startOfWeek(todayStr)
  load()
}

// 拖拽以 HTML5 DnD 为主：dragstart 必须同步写入 dataTransfer，
// 否则 Firefox / Safari（含部分触控板手势）不会真正进入拖拽态，Chrome 之外的浏览器会表现为「拖不动」。
const onDragStart = (event, lesson) => {
  if (lesson.status === 'FINISHED') {
    event.preventDefault()
    return
  }
  dragging.value = lesson
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'move'
    event.dataTransfer.setData('text/plain', String(lesson.id))
    event.dataTransfer.setData('application/x-qm-lesson', String(lesson.id))
  }
}

const onDragEnd = () => {
  dragging.value = null
  overKey.value = ''
}

const onDragOver = (event, date, hour) => {
  if (!dragging.value) return
  overKey.value = `${date}#${hour}`
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move'
}

const findLessonById = (id) => {
  for (const day of days.value) {
    const found = (day.lessons || []).find((item) => String(item.id) === String(id))
    if (found) return found
  }
  return null
}

const onDrop = (event, date, hour) => {
  let lesson = dragging.value
  dragging.value = null
  overKey.value = ''
  if (!lesson && event.dataTransfer) {
    // 跨组件/跨窗口拖入时以 dataTransfer 兜底，仍按课次 id 查找
    lesson = findLessonById(event.dataTransfer.getData('application/x-qm-lesson'))
  }
  if (!lesson) return
  if (lesson.status === 'FINISHED') {
    notify('已结课不能调课')
    return
  }
  if (lesson.lessonDate === date && hourOf(lesson.startTime) === hour) return
  openMove(lesson, date, hourLabel(hour))
}

const openMove = (lesson, date, startTime) => {
  moveTarget.value = lesson
  const start = startTime || lesson.startTime || '18:00'
  const duration = Math.max(30, minutesOf(lesson.endTime) - minutesOf(lesson.startTime))
  Object.assign(moveForm, {
    lessonDate: date || lesson.lessonDate,
    startTime: start,
    endTime: addMinutes(start, duration),
    teacherId: null,
    roomId: null
  })
  moveOpen.value = true
}

const submitMove = async () => {
  if (!moveForm.lessonDate) {
    notify('请选择调课日期')
    return
  }
  if (!moveForm.startTime || !moveForm.endTime) {
    notify('请填写开始与结束时间')
    return
  }
  moving.value = true
  try {
    const payload = {
      lessonDate: moveForm.lessonDate,
      startTime: moveForm.startTime,
      endTime: moveForm.endTime
    }
    if (moveForm.teacherId) payload.teacherId = moveForm.teacherId
    if (moveForm.roomId) payload.roomId = moveForm.roomId
    await api.moveLesson(moveTarget.value.id, payload)
    notify(`已调到 ${shortDate(moveForm.lessonDate)} ${moveForm.startTime}-${moveForm.endTime}`)
    moveOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    moving.value = false
  }
}

const openPlan = () => {
  planResult.value = null
  if (classFilter.value) plan.classId = classFilter.value
  onPlanClass()
  planOpen.value = true
}

const onPlanClass = () => {
  const clazz = classes.value.find((item) => item.id === plan.classId)
  plan.courseId = clazz?.courseId ?? null
  plan.teacherId = clazz?.teacherId ?? null
  plan.roomId = clazz?.roomId ?? null
}

const toggleWeekday = (value) => {
  const index = plan.weekdays.indexOf(value)
  if (index >= 0) plan.weekdays.splice(index, 1)
  else plan.weekdays.push(value)
}

const submitPlan = async () => {
  if (!plan.classId) {
    notify('请选择班级')
    return
  }
  if (!plan.weekdays.length) {
    notify('请选择上课星期')
    return
  }
  if (!plan.startDate) {
    notify('请选择起始日期')
    return
  }
  if (!plan.startTime || !plan.endTime) {
    notify('请填写上课时间')
    return
  }
  planning.value = true
  try {
    const result = await api.autoPlanLessons({
      classId: plan.classId,
      courseId: plan.courseId || null,
      teacherId: plan.teacherId || null,
      roomId: plan.roomId || null,
      weekdays: plan.weekdays.slice().sort((a, b) => a - b),
      startTime: plan.startTime,
      endTime: plan.endTime,
      startDate: plan.startDate,
      weeks: Number(plan.weeks) || 1
    })
    planResult.value = result || {}
    notify(`生成 ${planResult.value.created || 0} 节，跳过 ${planResult.value.skipped || 0} 节`)
    weekStart.value = startOfWeek(plan.startDate)
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    planning.value = false
  }
}

const onMqChange = (event) => {
  isMobile.value = event.matches
}

let mq = null

onMounted(async () => {
  mq = window.matchMedia('(max-width: 860px)')
  isMobile.value = mq.matches
  mq.addEventListener('change', onMqChange)
  try {
    const [classRes, courseRes, memberRes, roomRes] = await Promise.allSettled([
      api.classes(), api.courses({ status: 'ACTIVE' }), api.members(), api.classrooms()
    ])
    classes.value = classRes.status === 'fulfilled' ? (classRes.value || []) : []
    courses.value = courseRes.status === 'fulfilled' ? (courseRes.value || []) : []
    members.value = memberRes.status === 'fulfilled' ? (memberRes.value || []) : []
    rooms.value = roomRes.status === 'fulfilled' ? (roomRes.value || []) : []
  } catch (e) {
    /* 下拉数据加载失败不影响看板 */
  }
  await load()
})

onBeforeUnmount(() => {
  mq?.removeEventListener('change', onMqChange)
  clearTimeout(toastTimer)
})
</script>

<style scoped>
/* 页面根容器不设最小宽度，避免内部固定宽度网格把整页撑出横向滚动 */
.page { min-width: 0; }
.week-range { font-size: 13px; color: var(--pine-deep); }
/* 筛选工具条：允许换行并限制最大宽度，窄屏时下拉不再顶破容器 */
.board-toolbar { max-width: 100%; row-gap: 8px; }
.board-toolbar .select { flex: 0 1 180px; min-width: 0; max-width: 100%; }
.board-card { padding: 0; overflow: hidden; min-width: 0; max-width: 100%; }
/* 横向滚动只发生在这里，容器自身不超出父级 */
.board-scroll { max-width: 100%; overflow-x: auto; padding: 12px; }
.board { display: grid; grid-template-columns: 54px repeat(7, minmax(118px, 1fr)); gap: 4px; min-width: 880px; }
.board-day-head { display: flex; flex-direction: column; align-items: center; gap: 1px; padding: 4px 2px; border-radius: var(--r-sm); background: var(--paper); }
.board-day-head b { font-size: 12px; color: var(--ink); }
.board-day-head span { font-size: 12px; color: var(--ink-3); font-family: var(--num); }
.board-day-head.today { background: var(--jade-soft); }
.board-day-head.today b { color: var(--pine-deep); }
.board-hour { font-size: 12px; color: var(--ink-3); font-family: var(--num); text-align: right; padding: 6px 4px 0 0; }
.board-cell { min-height: 44px; border-top: 1px dashed var(--line); border-radius: 6px; padding: 2px; display: flex; flex-direction: column; gap: 3px; }
.board-cell.over { background: var(--jade-soft); border-top-color: var(--pine); }
/* 字号提到 12px 后压缩内边距与行高，保证卡片整体高度不增加 */
.lesson-card { border: 1px solid var(--line); border-left: 3px solid var(--pine); border-radius: 8px; background: var(--card); padding: 2px 5px; display: flex; flex-direction: column; gap: 0; line-height: 1.3; min-width: 0; cursor: grab; -webkit-user-drag: element; }
.lesson-card:active { cursor: grabbing; }
.lesson-card b { font-size: 12px; color: var(--ink); font-family: var(--num); }
.lc-name { font-size: 12px; color: var(--ink-2); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.lc-meta { font-size: 12px; color: var(--ink-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.lesson-card.done { border-left-color: var(--ink-3); opacity: .68; cursor: default; }
.lesson-card.canceled { border-left-color: var(--amber); }

.weekday-btn { border: none; cursor: pointer; height: 28px; padding: 0 11px; border-radius: var(--r-sm); font-size: 12px; }

.day-tabs { display: flex; gap: 6px; overflow-x: auto; padding-bottom: 6px; }
.day-tab { flex: none; display: flex; flex-direction: column; align-items: center; gap: 1px; border: 1px solid var(--line); background: var(--card); border-radius: var(--r-sm); padding: 6px 10px; min-width: 58px; }
.day-tab b { font-size: 12px; color: var(--ink); }
.day-tab span { font-size: 12px; color: var(--ink-3); font-family: var(--num); }
.day-tab.on { border-color: var(--pine); background: var(--jade-soft); }
.day-tab.on b { color: var(--pine-deep); }
.m-list { margin-top: 8px; display: flex; flex-direction: column; gap: 6px; }
.m-item { display: flex; align-items: center; gap: 10px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 8px 10px; background: var(--card); }
.m-time { display: flex; flex-direction: column; align-items: center; min-width: 44px; }
.m-time b { font-size: 13px; color: var(--ink); font-family: var(--num); }
.m-time span { font-size: 12px; color: var(--ink-3); font-family: var(--num); }
.m-main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
</style>
