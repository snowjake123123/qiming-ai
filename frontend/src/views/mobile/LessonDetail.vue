<template>
  <div class="m-page">
    <div class="m-card">
      <div class="row">
        <div>
          <b style="font-size: 16px">{{ lesson.className || '课堂点名' }}</b>
          <div class="small muted">{{ lesson.lessonDate }} {{ lesson.startTime }}-{{ lesson.endTime }} · {{ lesson.teacherName || '老师' }}</div>
          <div class="small muted">{{ lesson.unitName || lesson.courseName || '未填写教学内容' }} · {{ lesson.roomName || '教室待定' }}</div>
        </div>
        <span class="spacer"></span>
        <span class="tag" :class="lessonTone(lesson.status)">
          {{ lessonStatusLabel(lesson.status) }}
        </span>
      </div>
    </div>

    <div class="m-sec">
      学员点名
      <span class="small muted" style="margin-left: 6px">{{ students.length }} 人</span>
    </div>
    <div class="m-list">
      <div v-for="s in students" :key="s.id" class="m-row stu">
        <div class="stu-main">
          <div class="avatar" :style="{ background: s.avatarColor || 'var(--pine)' }">{{ s.name.slice(0, 1) }}</div>
          <div class="meta">
            <b>{{ s.name }}</b>
            <span v-if="checkIn[s.id] || checkOut[s.id]">
              到校 {{ hm(checkIn[s.id]) || '--' }} · 签退 {{ hm(checkOut[s.id]) || '--' }}
            </span>
            <span v-if="abnormalTag(s.id)" class="tag" :class="abnormalTag(s.id).tone" style="margin-top: 2px">
              {{ abnormalTag(s.id).label }}
            </span>
          </div>
          <div class="seg stu-seg">
            <button v-for="opt in options" :key="opt.value" :class="{ on: state[s.id] === opt.value }"
                    :style="state[s.id] === opt.value ? { background: opt.color, borderColor: opt.color, color: '#fff' } : null"
                    @click="state[s.id] = opt.value">{{ opt.label }}</button>
          </div>
        </div>
        <div class="stu-extra">
          <img v-if="photos[s.id]" :src="api.fileUrl(photos[s.id])" class="stu-photo" alt="点名照片" />
          <label class="mini-btn">
            <input type="file" accept="image/*" hidden @change="uploadPhoto(s.id, $event)" />
            {{ photos[s.id] ? '换照片' : '拍照点名' }}
          </label>
          <button class="mini-btn" @click="markCheck(s, 'CHECK_IN')">到校</button>
          <button class="mini-btn" @click="markCheck(s, 'CHECK_OUT')">签退</button>
        </div>
      </div>
      <div v-if="!students.length" class="empty">这个班级还没有学员</div>
    </div>

    <div class="attend-summary">
      <button class="btn btn-sm" :disabled="!students.length" @click="markAll('PRESENT')">全部到课</button>
      <div class="summary-counts">
        <span><b>{{ countOf('PRESENT') }}</b> 到</span>
        <span><b>{{ countOf('LATE') }}</b> 迟</span>
        <span><b>{{ countOf('LEAVE') }}</b> 假</span>
        <span><b>{{ countOf('ABSENT') }}</b> 旷</span>
      </div>
    </div>

    <button class="btn btn-primary btn-block" style="margin-top: 12px" :disabled="saving || !students.length" @click="save">
      {{ saving ? '保存中…' : '保存点名结果' }}
    </button>
    <button v-if="lesson.status !== 'FINISHED'" class="btn btn-block finish-btn" style="margin-top: 8px" @click="finishOpen = true">
      结束课程并扣课时
    </button>
    <div class="small muted" style="text-align: center; margin-top: 10px">
      到课 / 迟到 / 旷课各扣 1 课时，请假不扣
    </div>

    <Teleport to="body">
      <div v-if="finishOpen" class="sheet-mask" @click.self="finishOpen = false">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <b style="font-size: 16px">结束课程</b>
          <p class="small muted" style="margin-top: 6px">
            结束后将按点名结果扣减课时：到 {{ countOf('PRESENT') }} 人、迟到 {{ countOf('LATE') }} 人、旷课 {{ countOf('ABSENT') }} 人，请假不扣。
          </p>
          <div class="row" style="margin-top: 12px">
            <button class="btn" @click="finishOpen = false">再检查一下</button>
            <span class="spacer"></span>
            <button class="btn btn-primary" :disabled="saving" @click="finish">确认结束</button>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../../api'

const lessonStatusLabel = (s) => ({
  PLANNED: '待上课', ONGOING: '进行中', PENDING_ROLLCALL: '待点名',
  MISSED: '已结束未点名', PENDING_FINISH: '已点名待结课', FINISHED: '已结束', CANCELED: '已取消'
}[s] || '待上课')
const lessonTone = (s) => (s === 'MISSED' ? 'tag-cinnabar'
  : s === 'ONGOING' || s === 'PENDING_ROLLCALL' || s === 'PENDING_FINISH' ? 'tag-amber'
    : s === 'FINISHED' || s === 'CANCELED' ? 'tag-plain' : 'tag-jade')
import Toast from '../../components/Toast.vue'

const route = useRoute()
const lesson = ref({})
const students = ref([])
const state = reactive({})
// 拍照点名与到校/签退：照片随点名保存，到校/签退即时落库并通知家长
const photos = reactive({})
const checkIn = reactive({})
const checkOut = reactive({})
const saving = ref(false)
const finishOpen = ref(false)
const toast = ref('')

const options = [
  { value: 'PRESENT', label: '到', color: 'var(--jade)' },
  { value: 'LATE', label: '迟', color: '#A97417' },
  { value: 'LEAVE', label: '假', color: 'var(--pine)' },
  { value: 'ABSENT', label: '旷', color: 'var(--cinnabar)' }
]

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const countOf = (value) => students.value.filter((s) => state[s.id] === value).length

// 当天异常标记：缺勤与迟到在点名页直接提示，晚间定时任务会再生成老师待办
const abnormalTag = (studentId) => {
  const status = state[studentId]
  if (status === 'ABSENT') {
    return { label: '缺勤待核实', tone: 'tag-cinnabar' }
  }
  if (status === 'LATE') {
    return { label: '迟到待核实', tone: 'tag-amber' }
  }
  return null
}

const hm = (value) => (value ? String(value).slice(11, 16) : '')

const nowHm = () => {
  const d = new Date()
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

const uploadPhoto = async (studentId, event) => {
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

// 到校 / 签退：手机端按当前时间记录，家长会收到一条消息
const markCheck = async (student, action) => {
  try {
    const res = await api.attendanceCheck(route.params.id, {
      studentId: student.id, action, time: nowHm()
    })
    if (action === 'CHECK_IN') checkIn[student.id] = res.checkInTime
    else checkOut[student.id] = res.checkOutTime
    if (res.status) state[student.id] = res.status
    notify(`${student.name} 已记录${action === 'CHECK_IN' ? '到校' : '签退'}${res.notified ? '，已通知家长' : ''}`)
  } catch (e) {
    notify(e.message)
  }
}

const markAll = (value) => {
  students.value.forEach((s) => { state[s.id] = value })
}

const load = async () => {
  try {
    if (!/^\d+$/.test(String(route.params.id || ''))) {
      notify('该课次不存在，请从课表重新进入')
      return
    }
    const data = await api.lesson(route.params.id)
    lesson.value = data
    students.value = data.students || []
    students.value.forEach((s) => {
      state[s.id] = s.attendance || 'PRESENT'
      if (s.photoKey) photos[s.id] = s.photoKey
      if (s.checkInTime) checkIn[s.id] = s.checkInTime
      if (s.checkOutTime) checkOut[s.id] = s.checkOutTime
    })
  } catch (e) {
    notify(e.message)
  }
}

const payload = () => students.value
  .filter((s) => state[s.id])
  .map((s) => ({
    studentId: s.id,
    status: state[s.id],
    lateMinutes: state[s.id] === 'LATE' ? 10 : null,
    photoKey: photos[s.id] || ''
  }))

const save = async () => {
  saving.value = true
  try {
    await api.saveAttendance(route.params.id, payload())
    notify('点名结果已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const finish = async () => {
  saving.value = true
  try {
    await api.saveAttendance(route.params.id, payload())
    let result
    try {
      result = await api.finishLesson(route.params.id)
    } catch (e) {
      if (!String(e.message || '').includes('课时不足')) throw e
      if (!window.confirm(`${e.message}\n\n仍然结束课程吗？`)) return
      result = await api.finishLesson(route.params.id, true)
    }
    finishOpen.value = false
    const warning = (result?.warnings && result.warnings[0]) || ''
    const assessed = result?.assessmentCreated ? `，已下发 ${result.assessmentCreated} 份课后测评` : ''
    notify((result?.alreadyFinished ? '这节课已经结束过了' : `课程已结束，扣减 ${result?.deducted ?? 0} 人课时${assessed}`)
      + (warning ? `；${warning}` : ''))
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.stu { padding: 12px !important; flex-direction: column; align-items: stretch; gap: 10px; }
.stu-main { display: flex; align-items: center; gap: 10px; min-width: 0; }
.stu-main .avatar { flex: none; }
.stu-main .meta { flex: 1; min-width: 0; }
.stu-main .meta b { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.stu-main .meta span { line-height: 1.45; }
.stu-main .meta span.tag { display: inline-flex; width: fit-content; }
.stu-main .seg.stu-seg { display: inline-flex !important; align-items: center; gap: 4px; width: auto !important; flex: none; overflow: visible !important; padding: 0 !important; background: transparent !important; border: 0 !important; border-radius: 0 !important; }
.stu-main .seg.stu-seg button { width: 34px !important; min-width: 34px !important; height: 36px !important; min-height: 36px !important; padding: 0 !important; border: 1px solid var(--line-2); border-radius: 9px; background: #fff; font-size: 13px !important; color: var(--ink-2); box-shadow: none !important; }
.stu-main .seg.stu-seg button.on { border-color: transparent; font-weight: 600; }
.stu-extra { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; padding-top: 2px; }
.stu-photo { width: 36px; height: 36px; object-fit: cover; border-radius: 8px; border: 1px solid var(--line-2); }
.mini-btn { min-height: 34px; display: inline-flex; align-items: center; justify-content: center; border: 1px solid var(--line-2); background: #fff; border-radius: 9px; padding: 0 12px; font-size: 12.5px; color: var(--ink-2); cursor: pointer; }
.attend-summary { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-top: 14px; padding: 8px 10px; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); }
.summary-counts { flex: 1; display: flex; align-items: center; justify-content: flex-end; gap: 10px; font-size: 12px; color: var(--ink-3); white-space: nowrap; }
.summary-counts b { font-size: 13px; font-weight: 600; color: var(--ink); margin-right: 1px; }
.finish-btn { background: #fff; border-color: var(--pine); color: var(--pine-deep); font-weight: 600; }
.finish-btn:active { background: var(--pine-soft); }
</style>
