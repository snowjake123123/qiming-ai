<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">1 对 1 排课</div>
        <div class="page-sub">按老师查看当天可用空档，点空档给学员排 1对1 课；也可把已有课次拖到空档改期，老师不限校区，跨校区时按校区筛选教室</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row" style="gap: 10px">
        <div class="field" style="width: 200px">
          <label>老师</label>
          <select v-model="teacherId" class="select" :disabled="isTeacher">
            <option value="">请选择老师</option>
            <option v-for="t in teachers" :key="t.id" :value="String(t.id)">{{ t.name }}</option>
          </select>
        </div>
        <div class="field" style="width: 160px">
          <label>日期</label>
          <input v-model="date" type="date" class="input" />
        </div>
        <div class="field" style="width: 180px">
          <label>校区（教室资源）</label>
          <select v-model="campusId" class="select">
            <option value="">全部校区</option>
            <option v-for="c in campuses" :key="c.id" :value="String(c.id)">{{ c.name }}</option>
          </select>
        </div>
        <span class="spacer"></span>
        <div class="small muted" style="align-self: flex-end; padding-bottom: 8px">
          可排空档 {{ freeSlots }} 个 · 当天 1对1 课次 {{ lessons.length }} 节
        </div>
      </div>
    </div>

    <div class="split" style="margin-top: 14px">
      <div class="card pad-sm">
        <div class="card-title">
          <span>老师时间轴</span>
          <span class="spacer"></span>
          <span class="small muted">{{ availability.windowStart || '09:00' }} - {{ availability.windowEnd || '21:00' }}</span>
        </div>
        <div v-if="!teacherId" class="empty"><b>请先选择老师</b>选中老师后展示当天已被占用的课次、补课、试听与可排空档</div>
        <div v-else-if="!timeline.length" class="empty">当天没有可排时段，换个日期试试</div>
        <div v-else class="timeline">
          <div v-for="row in timeline" :key="row.kind + '-' + row.startTime + '-' + (row.title || '')" class="tl-row">
            <span class="tl-time mono">{{ row.startTime }}</span>
            <button v-if="row.kind === 'free'" class="tl-slot"
                    :class="{ 'drop-over': dropKey === row.startTime }"
                    @click="openCreate(row)"
                    @dragenter.prevent="onSlotDragOver($event, row)"
                    @dragover.prevent="onSlotDragOver($event, row)"
                    @dragleave="onSlotDragLeave($event, row)"
                    @drop.prevent="onSlotDrop($event, row)">
              <span>空闲 · 点击排课</span>
              <span class="small muted mono">{{ row.startTime }}-{{ row.endTime }}</span>
            </button>
            <div v-else class="tl-busy" :class="[row.type.toLowerCase(), { dragging: draggingId === row.lesson?.id }]"
                 :draggable="canDragRow(row)"
                 :title="canDragRow(row) ? '拖动到空闲时段改期' : ''"
                 @dragstart="onRowDragStart($event, row)" @dragend="onDragEnd">
              <b>{{ row.title }}</b>
              <span class="small muted mono">{{ row.startTime }}-{{ row.endTime }} · {{ typeLabel(row.type) }}</span>
            </div>
          </div>
        </div>
      </div>

      <div class="card pad-sm">
        <div class="card-title">
          <span>当天 1对1 课次</span>
          <span class="spacer"></span>
          <span class="small muted">{{ date }}</span>
        </div>
        <div class="small muted" style="margin: 4px 0 8px">拖动课次到左侧空闲时段可改期，确认保存前仍会校验老师、教室与学员冲突；已结课的课次不能拖动。</div>
        <div class="table-wrap">
          <table class="table">
            <thead>
              <tr>
                <th>时间</th>
                <th>学员</th>
                <th>课程</th>
                <th>教室 / 校区</th>
                <th>状态</th>
                <th style="width: 130px">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in lessons" :key="row.id"
                  :draggable="row.status !== 'FINISHED'"
                  :class="{ 'drag-source': draggingId === row.id }"
                  :title="row.status === 'FINISHED' ? '已结课，不能拖动改期' : '拖动到左侧空闲时段改期'"
                  @dragstart="onLessonDragStart($event, row)" @dragend="onDragEnd">
                <td class="mono">{{ row.startTime }}-{{ row.endTime }}</td>
                <td>{{ row.studentName || ('#' + row.studentId) }}</td>
                <td>{{ row.courseName || '1对1 定制课' }}</td>
                <td>
                  {{ row.roomName || '教室待定' }}
                  <span v-if="row.campusName" class="small muted"> · {{ row.campusName }}</span>
                </td>
                <td>
                  <span class="tag" :class="lessonTone(row.status)">
                    {{ lessonStatusLabel(row.status) }}
                  </span>
                </td>
                <td>
                  <button class="btn btn-sm" :disabled="row.status === 'FINISHED'" @click="openEdit(row)">改期</button>
                  <button v-if="row.status !== 'FINISHED'" class="btn btn-sm btn-primary" @click="finishLesson(row)">
                    完课
                  </button>
                  <button class="btn btn-sm" :disabled="row.status === 'FINISHED'" @click="cancel(row)">取消</button>
                </td>
              </tr>
              <tr v-if="!lessons.length">
                <td colspan="6">当天还没有 1对1 课次，点左侧空档即可排课</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <div v-if="show" class="qm-mask" @click.self="show = false">
      <div class="qm-panel">
        <div class="qm-panel-head">{{ editing ? '调整 1对1 课次' : '排 1对1 课' }}</div>
        <div class="qm-panel-body">
          <div class="field">
            <label>学员</label>
            <select v-model="form.studentId" class="select">
              <option value="">请选择学员</option>
              <option v-for="s in selectableStudents" :key="s.id" :value="String(s.id)">{{ s.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>老师</label>
            <select v-model="form.teacherId" class="select" :disabled="isTeacher">
              <option value="">请选择老师</option>
              <option v-for="t in teachers" :key="t.id" :value="String(t.id)">{{ t.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>教室（可空）</label>
            <select v-model="form.roomId" class="select">
              <option value="">不指定教室</option>
              <option v-for="r in rooms" :key="r.id" :value="String(r.id)">{{ r.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>课程名</label>
            <input v-model="form.courseName" class="input" maxlength="64" placeholder="如 牛津树 1对1 精读" />
          </div>
          <div class="field">
            <label>日期</label>
            <input v-model="form.lessonDate" type="date" class="input" />
          </div>
          <div class="field-row">
            <div class="field"><label>开始时间</label><input v-model="form.startTime" type="time" class="input" @change="syncEndByDuration" /></div>
            <div class="field">
              <label>时长</label>
              <select v-model.number="duration" class="select" @change="syncEndByDuration">
                <option :value="30">30 分钟</option>
                <option :value="45">45 分钟</option>
                <option :value="60">60 分钟</option>
                <option :value="90">90 分钟</option>
              </select>
            </div>
            <div class="field"><label>结束时间</label><input v-model="form.endTime" type="time" class="input" /></div>
          </div>
          <div class="small muted">
            老师与教室同一时段只能有一节课，学员同一时段也不能重复排课；1对1 课次不占班级容量。
          </div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="show = false">取消</button>
          <button class="btn btn-primary" :disabled="saving" @click="submit">{{ saving ? '提交中…' : '保存' }}</button>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'

const lessonStatusLabel = (s) => ({
  PLANNED: '待上课', ONGOING: '进行中', PENDING_ROLLCALL: '待点名',
  MISSED: '已结束未点名', FINISHED: '已结课', CANCELED: '已取消'
}[s] || '待上课')
const lessonTone = (s) => (s === 'MISSED' ? 'tag-cinnabar'
  : s === 'ONGOING' || s === 'PENDING_ROLLCALL' ? 'tag-amber'
    : s === 'FINISHED' || s === 'CANCELED' ? 'tag-plain' : 'tag-jade')
import { api } from '../../api'
import { oneOnOneApi } from '../../api/oneOnOne'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const isTeacher = computed(() => auth.user?.role === 'TEACHER')

const loading = ref(false)
const saving = ref(false)
const show = ref(false)
const editing = ref(null)
const toast = ref('')
// 拖拽改期：从右侧课次表或左侧时间轴的 1对1 占用块拖到空闲时段
const draggingId = ref(null)
const draggingLesson = ref(null)
const dropKey = ref('')
let suppressSlotClick = 0

const teachers = ref([])
const campuses = ref([])
const students = ref([])
const rooms = ref([])
const lessons = ref([])
const availability = ref({})
const teacherId = ref('')
const campusId = ref('')
const date = ref(todayText())

const form = ref({ studentId: '', teacherId: '', roomId: '', courseName: '', lessonDate: '', startTime: '', endTime: '' })
const duration = ref(30)
// 1对1 学员下拉只展示真实在读学员：过滤历代测试数据，避免 20 多条【闭环】【对标测试】混进来
const selectableStudents = computed(() => students.value.filter((s) => {
  const name = String(s.name || '')
  if (['LOST', 'QUIT'].includes(s.status)) return false
  return !/【闭环】|【对标测试】|【复测】|^QA/i.test(name)
}))

function todayText() {
  const now = new Date()
  const offset = now.getTimezoneOffset() * 60000
  return new Date(now.getTime() - offset).toISOString().slice(0, 10)
}

const pad = (value) => String(value).padStart(2, '0')
const toMinutes = (time) => {
  const [hour, minute] = String(time || '').split(':').map(Number)
  if (Number.isNaN(hour)) return 0
  return hour * 60 + (Number.isNaN(minute) ? 0 : minute)
}
const toHHmm = (minutes) => `${pad(Math.floor(minutes / 60))}:${pad(minutes % 60)}`

let toastTimer = null
const notify = (text) => {
  toast.value = text
  // 拖拽后连续提示时清掉旧定时器，避免上一条提示提前吞掉冲突原因
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => (toast.value = ''), 2400)
}

const typeLabel = (type) => ({ LESSON: '课次', MAKEUP: '补课', TRIAL: '试听' }[type] || type)

const freeSlots = computed(() => (availability.value.slots || []).length)

// 时间轴：把已占用时段与可排空档合并后按开始时间排序，点空档即创建
const timeline = computed(() => {
  const rows = []
  ;(availability.value.occupied || []).forEach((item) => rows.push({
    kind: 'busy',
    type: item.type || 'LESSON',
    title: item.title || typeLabel(item.type),
    startTime: item.startTime,
    endTime: item.endTime,
    sourceId: item.sourceId,
    // 教师时间轴里只有 1对1 课次可以拖动改期；补课 / 试听 / 班级课次只展示占用
    lesson: item.isOneOnOne ? lessons.value.find((lesson) => String(lesson.id) === String(item.sourceId)) : null
  }))
  ;(availability.value.slots || []).forEach((slot) => rows.push({
    kind: 'free',
    startTime: slot.startTime,
    endTime: slot.endTime
  }))
  return rows.sort((a, b) => String(a.startTime).localeCompare(String(b.startTime)))
})

// ===== 拖拽改期 =====
// 说明：1对1 课次的时间轴 / 表格都使用原生 HTML5 拖拽。
// dragstart 必须同步写入 dataTransfer，Firefox / Safari（以及部分触控板拖动）才会进入拖拽态。
const canDragRow = (row) => Boolean(row.lesson) && row.lesson.status !== 'FINISHED'

const startDrag = (event, lesson) => {
  draggingLesson.value = lesson
  draggingId.value = lesson.id
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'move'
    event.dataTransfer.setData('text/plain', String(lesson.id))
    event.dataTransfer.setData('application/x-qm-one-on-one', String(lesson.id))
  }
}

const onLessonDragStart = (event, row) => {
  // 表格行里的「改期 / 完课 / 取消」按钮不参与拖拽，避免点按钮时误触发整行拖动
  if (row.status === 'FINISHED' || (event.target instanceof Element && event.target.closest('button'))) {
    event.preventDefault()
    return
  }
  startDrag(event, row)
}

const onRowDragStart = (event, row) => {
  if (!canDragRow(row)) {
    event.preventDefault()
    return
  }
  startDrag(event, row.lesson)
}

const onDragEnd = () => {
  draggingId.value = null
  draggingLesson.value = null
  dropKey.value = ''
}

const onSlotDragOver = (event, slot) => {
  if (!draggingLesson.value) return
  dropKey.value = slot.startTime
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move'
}

const onSlotDragLeave = (event, slot) => {
  // 指针从按钮移到内部文字时也会触发 dragleave，只有真正离开整个空档才清除高亮
  if (event.relatedTarget instanceof Node && event.currentTarget.contains(event.relatedTarget)) return
  if (dropKey.value === slot.startTime) dropKey.value = ''
}

const onSlotDrop = (event, slot) => {
  const id = event.dataTransfer?.getData('application/x-qm-one-on-one')
  let lesson = draggingLesson.value
  if (!lesson && id) lesson = lessons.value.find((item) => String(item.id) === id) || null
  const targetStart = slot.startTime
  onDragEnd()
  if (!lesson) return
  if (lesson.status === 'FINISHED') {
    notify('已结课的课次不能拖动改期')
    return
  }
  const duration = Math.max(15, toMinutes(lesson.endTime) - toMinutes(lesson.startTime) || 30)
  const windowEnd = toMinutes(availability.value.windowEnd || '21:00')
  const targetEnd = Math.min(toMinutes(targetStart) + duration, windowEnd)
  if (targetEnd <= toMinutes(targetStart)) {
    notify('这个空档放不下原课时长，请换一个空档')
    return
  }
  if (lesson.lessonDate === date.value && lesson.startTime === targetStart) {
    notify('已经是当前时段，无需改期')
    return
  }
  // 拖拽只负责预填，仍走原有编辑弹层与保存接口，老师 / 教室 / 学员冲突校验全部保留
  suppressSlotClick = Date.now()
  openEdit(lesson, { lessonDate: date.value, startTime: targetStart, endTime: toHHmm(targetEnd) })
  notify(`已拖到 ${targetStart}-${toHHmm(targetEnd)}，确认后保存`)
}

const loadMeta = async () => {
  const [memberRes, campusRes, studentRes] = await Promise.allSettled([
    api.members(), api.campuses(), api.students()
  ])
  teachers.value = memberRes.status === 'fulfilled'
    ? (memberRes.value || []).filter((item) => item.role === 'TEACHER') : []
  campuses.value = campusRes.status === 'fulfilled' ? (campusRes.value?.items || []) : []
  students.value = studentRes.status === 'fulfilled' ? (studentRes.value || []) : []
  if (isTeacher.value) {
    teacherId.value = String(auth.user?.id || '')
  } else if (!teacherId.value && teachers.value.length) {
    teacherId.value = String(teachers.value[0].id)
  }
}

const load = async () => {
  if (!teacherId.value) {
    lessons.value = []
    availability.value = {}
    rooms.value = []
    return
  }
  loading.value = true
  try {
    const [avail, list] = await Promise.all([
      oneOnOneApi.availability({
        teacherId: teacherId.value,
        date: date.value,
        campusId: campusId.value || undefined
      }),
      oneOnOneApi.lessons({
        teacherId: teacherId.value,
        date: date.value,
        campusId: campusId.value || undefined
      })
    ])
    availability.value = avail || {}
    rooms.value = avail?.rooms || []
    lessons.value = list || []
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const defaultEnd = (start) => {
  const windowEnd = toMinutes(availability.value.windowEnd || '21:00')
  // 空档是 30 分钟粒度：默认按一个空档结束，避免 30 分钟空档保存成 60 分钟
  const end = Math.min(toMinutes(start) + 30, windowEnd)
  return toHHmm(end > toMinutes(start) ? end : toMinutes(start) + 30)
}

// 选择开始时间或时长后自动算结束时间，30 分钟空档默认只占 30 分钟
const syncEndByDuration = () => {
  if (!form.value.startTime) return
  const windowEnd = toMinutes(availability.value.windowEnd || '21:00')
  const target = Math.min(toMinutes(form.value.startTime) + Number(duration.value || 30), windowEnd)
  if (target > toMinutes(form.value.startTime)) {
    form.value.endTime = toHHmm(target)
  }
}

const formatDuration = (start, end) => {
  if (!start || !end) return 30
  const minutes = toMinutes(end) - toMinutes(start)
  return [30, 45, 60, 90].includes(minutes) ? minutes : 30
}

const openCreate = (slot) => {
  // 拖拽落在空档后浏览器可能再补一次 click，这里短暂忽略，避免又弹出新建弹层
  if (Date.now() - suppressSlotClick < 400) return
  editing.value = null
  duration.value = 30
  form.value = {
    studentId: '',
    teacherId: teacherId.value,
    roomId: '',
    courseName: '',
    lessonDate: date.value,
    startTime: slot.startTime,
    endTime: defaultEnd(slot.startTime)
  }
  show.value = true
}

const openEdit = (row, override = null) => {
  editing.value = row
  const startTime = override?.startTime || row.startTime || ''
  const endTime = override?.endTime || row.endTime || ''
  duration.value = formatDuration(startTime, endTime)
  form.value = {
    studentId: String(row.studentId || ''),
    teacherId: String(row.teacherId || ''),
    roomId: row.roomId ? String(row.roomId) : '',
    courseName: row.courseName || '',
    lessonDate: override?.lessonDate || row.lessonDate || date.value,
    startTime,
    endTime
  }
  show.value = true
}

const submit = async () => {
  if (!form.value.studentId) {
    notify('请选择学员')
    return
  }
  if (!form.value.teacherId) {
    notify('请选择老师')
    return
  }
  if (!form.value.lessonDate || !form.value.startTime || !form.value.endTime) {
    notify('请填写上课日期与时间')
    return
  }
  saving.value = true
  try {
    const payload = {
      studentId: Number(form.value.studentId),
      teacherId: Number(form.value.teacherId),
      campusId: campusId.value ? Number(campusId.value) : null,
      courseName: form.value.courseName,
      lessonDate: form.value.lessonDate,
      startTime: form.value.startTime,
      endTime: form.value.endTime
    }
    if (editing.value) {
      // 0 表示清空教室，null 会被后端当成「保持不变」
      payload.roomId = form.value.roomId ? Number(form.value.roomId) : 0
      await oneOnOneApi.update(editing.value.id, payload)
      notify('1对1 课次已调整')
    } else {
      payload.roomId = form.value.roomId ? Number(form.value.roomId) : null
      await oneOnOneApi.create(payload)
      notify('已排好 1对1 课次')
    }
    show.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const finishLesson = async (row) => {
  if (!window.confirm(`确认 ${row.studentName || '该学员'} 的 1对1 课次已上完？确认后将扣 1 节课时并标记已结课。`)) return
  try {
    await oneOnOneApi.finish(row.id)
    notify('已完课，扣 1 节课时')
    await load()
  } catch (e) {
    // 课时不足时后端返回 409：询问是否继续扣课并记欠课时
    if (String(e.message || '').includes('课时')) {
      if (!window.confirm(`${e.message}\n\n仍要完课并记欠课时吗？`)) return
      try {
        await oneOnOneApi.finish(row.id, true)
        notify('已完课，课时不足部分记入欠课时')
        await load()
        return
      } catch (forceError) {
        notify(forceError.message)
        return
      }
    }
    notify(e.message)
  }
}

const cancel = async (row) => {
  try {
    await oneOnOneApi.cancel(row.id)
    notify('1对1 课次已取消')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

// 老师 / 日期 / 校区任一变化都会重新拉取当天占用与空档
watch([teacherId, date, campusId], load)

onMounted(loadMeta)
</script>

<style scoped>
.timeline { display: flex; flex-direction: column; gap: 4px; margin-top: 10px; max-height: 560px; overflow-y: auto; }
.tl-row { display: flex; align-items: stretch; gap: 10px; }
.tl-time { width: 46px; flex: none; font-size: 12px; color: var(--ink-3); padding-top: 9px; text-align: right; }
.tl-slot { flex: 1; min-width: 0; display: flex; align-items: center; justify-content: space-between; gap: 8px; height: 36px; padding: 0 12px; border: 1px dashed var(--line-2); border-radius: var(--r-sm); background: #fff; color: var(--ink-2); font-size: 12.5px; cursor: pointer; transition: .16s; }
.tl-slot:hover { border-color: var(--pine); color: var(--pine); background: var(--jade-soft); }
/* 拖拽悬停：仅高亮当前空档，避免整条时间轴闪烁 */
.tl-slot.drop-over { border-color: var(--pine); border-style: solid; color: var(--pine); background: var(--jade-soft); box-shadow: inset 0 0 0 1px var(--pine); }
.tl-busy { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 1px; padding: 6px 12px; border-radius: var(--r-sm); border: 1px solid var(--line); border-left: 3px solid var(--pine); background: var(--card); }
.tl-busy[draggable="true"] { cursor: grab; -webkit-user-drag: element; }
.tl-busy[draggable="true"]:active { cursor: grabbing; }
.tl-busy.dragging { opacity: .55; }
.table tbody tr.drag-source { opacity: .55; }
.table tbody tr[draggable="true"] { cursor: grab !important; -webkit-user-drag: element; }
.tl-busy b { font-size: 12.5px; color: var(--ink); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tl-busy.makeup { border-left-color: var(--amber); }
.tl-busy.trial { border-left-color: var(--cinnabar); }
.spacer { flex: 1; }
.qm-mask { position: fixed; inset: 0; background: rgba(17, 24, 39, .45); display: flex; align-items: center; justify-content: center; z-index: 2000; }
.qm-panel { width: 440px; max-width: 92vw; background: #fff; border-radius: 12px; overflow: hidden; box-shadow: 0 18px 48px rgba(0, 0, 0, .18); }
.qm-panel-head { padding: 14px 18px; font-weight: 600; border-bottom: 1px solid rgba(0, 0, 0, .06); }
.qm-panel-body { padding: 16px 18px; display: grid; gap: 12px; }
.qm-panel-foot { padding: 12px 18px; display: flex; justify-content: flex-end; gap: 8px; border-top: 1px solid rgba(0, 0, 0, .06); }

@media (max-width: 860px) {
  .qm-mask { align-items: flex-end; }
  .qm-panel { width: 100% !important; max-width: 100%; max-height: 92dvh; overflow-y: auto; border-radius: 20px 20px 0 0; }
  .qm-panel-foot { position: sticky; bottom: 0; background: #fff; padding-bottom: calc(12px + env(safe-area-inset-bottom)); }
}
</style>
