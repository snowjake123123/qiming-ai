<template>
  <div class="m-page">
    <div class="m-card">
      <div class="row">
        <div>
          <b style="font-size: 16px">{{ schedule.studentName || '孩子的课表' }}</b>
          <div class="small muted">{{ schedule.className || '未分班' }} · 剩余 {{ schedule.remaining ?? '--' }} 课时</div>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-sm btn-primary" @click="openApply">请假</button>
      </div>
    </div>

    <div class="m-sec">近期课表</div>
    <div class="m-list">
      <div v-for="day in upcomingDays" :key="day.date" class="m-card day-card">
        <div class="day-head">
          <b class="day-date">{{ shortDate(day.date) }}</b>
          <span class="small muted">{{ weekLabel(day.date) }}</span>
          <span class="spacer"></span>
          <span class="small muted">{{ day.lessons.length }} 节</span>
        </div>
        <div v-for="l in day.lessons" :key="l.id" class="lesson-line">
          <b class="mono lesson-time">{{ l.startTime }}-{{ l.endTime }}</b>
          <span class="lesson-sep">·</span>
          <span class="lesson-text">{{ l.className }}</span>
          <template v-if="lessonNo(l)">
            <span class="lesson-sep">·</span>
            <span class="lesson-text muted">{{ lessonNo(l) }}</span>
          </template>
          <span class="spacer"></span>
          <span class="tag lesson-tag" :class="lessonTone(l.status)">
            {{ lessonStatusLabel(l.status) }}
          </span>
        </div>
      </div>
      <div v-if="!upcomingDays.length" class="empty">暂时没有排课，老师排课后会显示在这里</div>
    </div>

    <div class="m-sec">到校 / 签退记录</div>
    <div class="m-list">
      <div v-for="row in attendanceRows" :key="row.key" class="m-row att-item">
        <img v-if="row.photoUrl" :src="api.fileUrl(row.photoUrl)" class="att-thumb" alt="点名照片" />
        <div class="meta">
          <b>{{ row.dateLabel }} {{ row.className }}</b>
          <span>到校 {{ hm(row.checkInTime) || '未记录' }} · 签退 {{ hm(row.checkOutTime) || '未记录' }}</span>
        </div>
        <span class="tag" :class="attTone(row.status)">{{ attLabel(row.status) }}</span>
      </div>
      <div v-if="!attendanceRows.length" class="empty">还没有到校记录，老师点名后会显示在这里</div>
    </div>

    <div class="m-sec">我的请假记录</div>
    <div class="m-list">
      <div v-for="l in leaves" :key="l.id" class="m-row">
        <div class="meta">
          <b>{{ l.leaveDate }} 请假</b>
          <span>{{ l.reason || '未填写原因' }}</span>
        </div>
        <span class="tag" :class="statusTone(l.status)">{{ statusLabel(l.status) }}</span>
      </div>
      <div v-if="!leaves.length" class="empty">还没有请假记录</div>
    </div>

    <Teleport to="body">
      <div v-if="applyOpen" class="sheet-mask" @click.self="!saving && (applyOpen = false)">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <b style="font-size: 16px">请假申请</b>
          <div class="stack" style="margin-top: 12px">
            <div class="field">
              <label>选择课程（默认最近一节未上课次）</label>
              <select v-model="form.lessonId" class="select" @change="onLessonChange">
                <option :value="null">不指定课程，按日期请假</option>
                <option v-for="l in upcomingLessons" :key="l.id" :value="l.id">
                  {{ l.date }} {{ l.startTime }} {{ l.className }}
                </option>
              </select>
            </div>
            <div class="field" v-if="!form.lessonId">
              <label>请假日期</label>
              <input ref="dateInput" v-model="form.leaveDate" type="date" class="input" @change="onFieldChange" />
            </div>
            <div v-if="!form.lessonId && !dateHasLesson" class="info-line warn">
              <Icon name="warn" :size="14" />
              <span>当天没有课次，将生成待排补课待办</span>
            </div>
            <div class="field">
              <label>请假原因 <i class="req">*</i>（必填，至少 2 个字）</label>
              <input v-model="form.reason" class="input" placeholder="如 孩子发烧，需在家休息" @input="onFieldChange" />
            </div>
            <div v-if="repeatTip" class="info-line warn">
              <Icon name="warn" :size="14" />
              <span>{{ repeatTip }}</span>
            </div>
            <!-- 页面内二次确认：部分移动浏览器会拦截 window.confirm，导致点击后没有任何提示 -->
            <div v-if="confirming" class="confirm-card">
              <b class="small">请确认请假信息</b>
              <div class="confirm-row"><span>课程</span><b>{{ confirmTip.course }}</b></div>
              <div class="confirm-row"><span>日期</span><b>{{ confirmTip.date }}</b></div>
              <div class="confirm-row"><span>原因</span><b>{{ confirmTip.reason }}</b></div>
            </div>
            <div class="info-line" v-if="!confirming">提交后等待老师审批；审批通过后这节课不扣课时。</div>
            <div class="row" v-if="!confirming">
              <button class="btn" @click="applyOpen = false">取消</button>
              <span class="spacer"></span>
              <button class="btn btn-primary" @click="submit">提交请假</button>
            </div>
            <div class="row" v-else>
              <button class="btn" :disabled="saving" @click="cancelConfirm">取消</button>
              <span class="spacer"></span>
              <button class="btn btn-primary" :disabled="saving" @click="doSubmit">
                {{ saving ? '提交中…' : '确认提交' }}
              </button>
            </div>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { api } from '../../../api'
import Icon from '../../../components/Icon.vue'
import Toast from '../../../components/Toast.vue'

const formatDate = (d) => {
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return d.getFullYear() + '-' + m + '-' + day
}
const today = () => formatDate(new Date())
const tomorrow = () => {
  const d = new Date()
  d.setDate(d.getDate() + 1)
  return formatDate(d)
}

const schedule = ref({})
const leaves = ref([])
const applyOpen = ref(false)
const saving = ref(false)
const toast = ref('')
const repeatTip = ref('')
const dateInput = ref(null)
const form = reactive({ lessonId: null, leaveDate: tomorrow(), reason: '' })
// 页面内二次确认状态，替代会被移动浏览器拦截的 window.confirm
const confirming = ref(false)
const confirmTip = reactive({ course: '', date: '', reason: '' })
const pending = ref(null)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}
const weekLabel = (date) => {
  const d = new Date(`${date}T00:00:00`)
  return ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][d.getDay()] || ''
}
// 紧凑日期：今天/明天优先，其余只显示月-日，减少单行占位
const shortDate = (date) => {
  if (date === today()) return '今天'
  if (date === tomorrow()) return '明天'
  return String(date).slice(5)
}
// 课次：优先单元名，其次课程名
const lessonNo = (l) => l.unitName || l.courseName || ''
const statusLabel = (s) => ({ PENDING: '待审批', APPROVED: '已通过', REJECTED: '已驳回' }[s] || s)
const statusTone = (s) => ({ PENDING: 'tag-amber', APPROVED: 'tag-jade', REJECTED: 'tag-plain' }[s] || 'tag-plain')
// 家长端课次状态：过点未点名的课次不能再显示「待上」
const lessonStatusLabel = (s) => ({
  PLANNED: '待上',
  ONGOING: '进行中',
  PENDING_ROLLCALL: '待点名',
  MISSED: '已结束未点名',
  PENDING_FINISH: '已点名待结课',
  FINISHED: '已上',
  CANCELED: '已取消'
}[s] || '待上')
const lessonTone = (s) => (s === 'MISSED' ? 'tag-cinnabar'
  : s === 'ONGOING' || s === 'PENDING_ROLLCALL' || s === 'PENDING_FINISH' ? 'tag-amber'
    : s === 'FINISHED' || s === 'CANCELED' ? 'tag-plain' : 'tag-jade')

const upcomingDays = computed(() => (schedule.value.days || [])
  .filter((day) => day.date >= today())
  .slice(0, 8))

const upcomingLessons = computed(() => upcomingDays.value.flatMap((day) => day.lessons
  .filter((l) => !['FINISHED', 'MISSED', 'PENDING_FINISH', 'CANCELED'].includes(l.status))
  .map((l) => ({ ...l, date: day.date }))))

// 到校 / 签退：把有考勤时间的课次挑出来（含已上课次），家长能看到孩子几点到、几点走以及点名照片
const attendanceRows = computed(() => (schedule.value.days || [])
  .flatMap((day) => (day.lessons || []).map((l) => ({ ...l, day: day.date })))
  .filter((l) => l.checkInTime || l.checkOutTime || l.photoUrl)
  .sort((a, b) => String(b.day).localeCompare(String(a.day)))
  .slice(0, 8)
  .map((l) => ({
    key: `${l.day}-${l.id}`,
    dateLabel: String(l.day).slice(5),
    className: l.className || '',
    checkInTime: l.checkInTime,
    checkOutTime: l.checkOutTime,
    photoUrl: l.photoUrl,
    status: l.attendanceStatus
  })))

const hm = (value) => (value ? String(value).slice(11, 16) : '')
const attLabel = (s) => ({ PRESENT: '已到课', LATE: '迟到', LEAVE: '请假', ABSENT: '缺勤' }[s] || '已点名')
const attTone = (s) => ({ PRESENT: 'tag-jade', LATE: 'tag-amber', LEAVE: 'tag-plain', ABSENT: 'tag-cinnabar' }[s] || 'tag-plain')

// 按日期请假时提示家长：当天没有课次，审批通过后会转成待排补课待办
const dateHasLesson = computed(() => (schedule.value.days || [])
  .some((day) => day.date === form.leaveDate && (day.lessons || []).length > 0))

const load = async () => {
  try {
    const [s, l] = await Promise.all([api.parentSchedule(), api.parentLeaves()])
    schedule.value = s || {}
    leaves.value = l || []
  } catch (e) {
    notify(e.message)
  }
}

const openApply = () => {
  // 默认选中最近一节还没上的课；没有可请假课次时退回按日期请假，默认明天
  const next = upcomingLessons.value[0]
  repeatTip.value = ''
  confirming.value = false
  pending.value = null
  Object.assign(form, {
    lessonId: next ? next.id : null,
    leaveDate: next ? next.date : tomorrow(),
    reason: ''
  })
  applyOpen.value = true
}

const onLessonChange = () => {
  repeatTip.value = ''
  confirming.value = false
  // 切到按日期请假时不要默认今天，避免家长误提交当天请假
  if (!form.lessonId && form.leaveDate <= today()) form.leaveDate = tomorrow()
}

// 表单内容变化后旧确认信息作废，避免确认卡展示的与将要提交的不一致
const onFieldChange = () => {
  repeatTip.value = ''
  confirming.value = false
  pending.value = null
}

const focusDate = async () => {
  await nextTick()
  dateInput.value?.focus()
  dateInput.value?.scrollIntoView({ block: 'center' })
}

// 第一步：校验通过后只展示确认信息卡，不再调用系统弹窗
const submit = () => {
  repeatTip.value = ''
  if (saving.value) return
  const lesson = form.lessonId ? upcomingLessons.value.find((l) => l.id === form.lessonId) : null
  if (!lesson && !form.leaveDate) {
    notify('请选择要请假的课程或填写请假日期')
    return
  }
  const reason = (form.reason || '').trim()
  if (reason.length < 2) {
    notify('请填写请假原因，至少 2 个字')
    return
  }
  Object.assign(confirmTip, {
    course: lesson ? `${lesson.className} · ${lesson.startTime}-${lesson.endTime}` : '不指定课程',
    date: lesson ? lesson.date : form.leaveDate,
    reason
  })
  pending.value = {
    lessonId: lesson ? lesson.id : null,
    leaveDate: lesson ? null : form.leaveDate,
    lessonDate: lesson ? lesson.date : ''
  }
  confirming.value = true
}

const cancelConfirm = () => {
  if (saving.value) return
  confirming.value = false
  pending.value = null
}

// 第二步：确认后才真正提交；任何失败都 toast 并保留表单内容
const doSubmit = async () => {
  const payload = pending.value
  if (!payload || saving.value) return
  saving.value = true
  try {
    const res = await api.parentApplyLeave({
      lessonId: payload.lessonId,
      leaveDate: payload.leaveDate,
      reason: (form.reason || '').trim()
    })
    notify(res && res.needsLesson
      ? '请假已提交：当天没有课次，审批通过后将生成待排补课待办'
      : '请假已提交，等待老师审批')
    confirming.value = false
    pending.value = null
    applyOpen.value = false
    await load()
  } catch (e) {
    const msg = e.message || '提交失败，请稍后重试'
    notify(msg)
    // 失败回到可编辑的表单态，保留已填课程/日期/原因
    confirming.value = false
    if (msg.includes('已经提交过请假')) {
      // 一天只能有一条待审批请假：切到按日期请假并聚焦日期，方便换一天再提交
      repeatTip.value = `${msg}，请选择其他日期或等待审批`
      if (payload.lessonId) {
        form.lessonId = null
        form.leaveDate = payload.lessonDate
      }
      focusDate()
    }
  } finally {
    saving.value = false
    pending.value = null
  }
}

onMounted(load)
</script>

<style scoped>
/* 课表按日期分组，单行「时间 · 班级 · 课次」，状态右对齐，压缩空白 */
.day-card { padding: 10px 12px 6px; }
.day-head { display: flex; align-items: center; gap: 6px; padding-bottom: 3px; }
.day-date { font-size: 13px; color: var(--pine-deep); }
.lesson-line { display: flex; align-items: center; gap: 5px; min-width: 0; padding: 5px 0; border-bottom: 1px dashed var(--line); font-size: 12px; }
.lesson-line:last-child { border-bottom: none; padding-bottom: 2px; }
.lesson-time { flex: none; font-size: 11.5px; color: var(--ink-2); }
.lesson-sep { flex: none; color: var(--ink-3); }
.lesson-text { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.lesson-tag { flex: none; font-size: 11px; padding: 1px 7px; }
.req { color: var(--cinnabar); font-style: normal; }
/* 到校 / 签退记录：左侧点名照片缩略图，右侧时间，状态右对齐 */
.att-item { padding: 10px 12px; }
.att-thumb { width: 38px; height: 38px; object-fit: cover; border-radius: 8px; border: 1px solid var(--line-2); flex: none; }
.info-line.warn { display: flex; align-items: flex-start; gap: 5px; background: #FFF8F5; border-color: var(--warn-border); color: var(--cinnabar); }
/* 页面内二次确认卡 */
.confirm-card { display: flex; flex-direction: column; gap: 6px; background: #F5F1E4; border: 1px solid var(--line-2); border-radius: var(--r-sm); padding: 11px 13px; }
.confirm-row { display: flex; gap: 8px; font-size: 12.5px; line-height: 1.5; }
.confirm-row span { flex: none; color: var(--ink-3); }
.confirm-row b { color: var(--ink); word-break: break-word; }
</style>
