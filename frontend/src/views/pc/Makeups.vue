<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">补课管理</div>
        <div class="page-sub">请假审批通过自动建补课单，排课后完成核销；补课不重复扣课时</div>
      </div>
      <div class="page-actions">
        <button class="btn" @click="load">刷新</button>
        <button class="btn btn-primary" @click="openCreate">手动建补课单</button>
      </div>
    </div>

    <div class="row" style="gap: 8px; flex-wrap: wrap; margin-bottom: 12px">
      <button
        v-for="tab in statusTabs"
        :key="tab.value"
        class="btn btn-sm"
        :class="{ 'btn-primary': status === tab.value }"
        @click="setStatus(tab.value)"
      >
        {{ tab.label }}
      </button>
      <span class="spacer"></span>
      <span class="muted small">
        待排课 {{ counts.PENDING }} · 已排课 {{ counts.SCHEDULED }} · 已完成 {{ counts.DONE }}
      </span>
    </div>

    <div class="table-wrap table-scroll makeup-table-wrap">
      <table class="table makeup-table">
        <colgroup>
          <col class="col-student" />
          <col class="col-source" />
          <col class="col-source-lesson" />
          <col class="col-makeup" />
          <col class="col-deduct" />
          <col class="col-status" />
          <col class="col-actions" />
        </colgroup>
        <thead>
          <tr>
            <th>学员</th>
            <th>来源</th>
            <th>原课次</th>
            <th>补课安排</th>
            <th>扣课时</th>
            <th>状态</th>
            <th class="col-actions">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in items" :key="row.id">
            <td class="cell-student">{{ row.studentName || ('#' + row.studentId) }}</td>
            <td>
              <div>{{ row.leaveId ? '请假自动建单' : '手动建单' }}</div>
              <div v-if="row.leaveId && !row.lessonId" class="muted small">待排补课</div>
            </td>
            <td class="small">
              <template v-if="row.sourceLessonDate">
                <div class="nowrap mono">{{ row.sourceLessonDate }} {{ row.sourceLessonStartTime || '' }}<span v-if="row.sourceLessonEndTime">-{{ row.sourceLessonEndTime }}</span></div>
                <div class="muted cell-sub" :title="[row.sourceLessonClassName || '未分班', row.sourceLessonTeacherName || '未指定老师', row.sourceLessonCourseName].filter(Boolean).join(' · ')">
                  {{ row.sourceLessonClassName || '未分班' }} · {{ row.sourceLessonTeacherName || '未指定老师' }}
                  <span v-if="row.sourceLessonCourseName"> · {{ row.sourceLessonCourseName }}</span>
                </div>
              </template>
              <span v-else class="muted">{{ row.lessonId ? ('课次 #' + row.lessonId) : '—' }}</span>
            </td>
            <td>
              <template v-if="row.makeupDate">
                <span class="nowrap mono">{{ row.makeupDate }} {{ row.startTime || '' }}<span v-if="row.endTime">-{{ row.endTime }}</span></span>
              </template>
              <span v-else class="muted">未排课</span>
            </td>
            <td class="small muted nowrap">{{ row.deductText }}</td>
            <td><span class="tag" :class="tagClass(row.status)">{{ statusLabel(row.status) }}</span></td>
            <td class="col-actions cell-actions">
              <button v-if="row.status === 'PENDING'" class="btn btn-sm" @click="openSchedule(row)">排课</button>
              <button v-if="row.status === 'SCHEDULED'" class="btn btn-sm btn-primary" @click="done(row)">核销</button>
              <button
                v-if="row.status === 'PENDING' || row.status === 'SCHEDULED'"
                class="btn btn-sm"
                @click="cancel(row)"
              >
                取消
              </button>
            </td>
          </tr>
          <tr v-if="!items.length">
            <td colspan="7" class="empty-cell">
              <div class="empty">
                <b>暂无补课单</b>
                <span>请假审批通过后会自动生成；匹配不到课次的请假会在待办里生成「待排补课」</span>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-if="show" class="qm-mask" @click.self="show = false">
      <div class="qm-panel">
        <div class="qm-panel-head">{{ editing ? '安排补课' : '手动建补课单' }}</div>
        <div class="qm-panel-body">
          <div v-if="editing && editing.sourceLessonDate" class="small muted" style="margin-bottom: 8px">
            原课：{{ editing.sourceLessonDate }} {{ editing.sourceLessonStartTime || '' }}<span v-if="editing.sourceLessonEndTime">-{{ editing.sourceLessonEndTime }}</span>
            · {{ editing.sourceLessonClassName || '未分班' }} · {{ editing.sourceLessonTeacherName || '未指定老师' }}
          </div>
          <div v-if="!editing" class="field">
            <label>学员</label>
            <select v-model="form.studentId" @change="loadLessonOptions">
              <option value="">请选择学员</option>
              <option v-for="student in students" :key="student.id" :value="student.id">{{ student.name }}</option>
            </select>
          </div>
          <div v-if="!editing" class="field">
            <label>原课次（可选，关联请假与原课）</label>
            <select v-model="form.lessonId" @change="applyLesson">
              <option value="">不关联原课次</option>
              <option v-for="lesson in lessonOptions" :key="lesson.id" :value="lesson.id">{{ lesson.label }}</option>
            </select>
            <div v-if="form.studentId && !lessonOptions.length" class="small muted">
              该学员所在班近 30 天没有可关联课次，可直接手动填写补课时间
            </div>
          </div>
          <div v-if="!editing" class="field">
            <label>补课主题</label>
            <input v-model="form.title" placeholder="如 Unit 3 一般过去时 补课" />
          </div>
          <div class="field">
            <label>补课日期</label>
            <input v-model="form.makeupDate" type="date" />
          </div>
          <div class="field">
            <label>开始时间</label>
            <input v-model="form.startTime" type="time" />
          </div>
          <div class="field">
            <label>结束时间</label>
            <input v-model="form.endTime" type="time" />
          </div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="show = false">取消</button>
          <button class="btn btn-primary" :disabled="saving" @click="submit">{{ saving ? '提交中' : '确定' }}</button>
        </div>
      </div>
    </div>

    <Toast ref="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const items = ref([])
const students = ref([])
const status = ref('')
const show = ref(false)
const editing = ref(null)
const saving = ref(false)
const toast = ref(null)
const form = ref({ studentId: '', lessonId: '', title: '', makeupDate: '', startTime: '', endTime: '' })
const lessonOptions = ref([])

const statusTabs = [
  { value: '', label: '全部' },
  { value: 'PENDING', label: '待排课' },
  { value: 'SCHEDULED', label: '已排课' },
  { value: 'DONE', label: '已完成' },
  { value: 'CANCELED', label: '已取消' }
]

const notify = (text) => {
  if (toast.value && toast.value.show) {
    toast.value.show(text)
  }
}

const statusLabel = (value) => {
  const map = { PENDING: '待排课', SCHEDULED: '已排课', DONE: '已完成', CANCELED: '已取消' }
  return map[value] || value
}

const tagClass = (value) => {
  if (value === 'DONE') return 'tag-jade'
  if (value === 'CANCELED') return 'tag-cinnabar'
  return 'tag-amber'
}

const counts = computed(() => {
  const result = { PENDING: 0, SCHEDULED: 0, DONE: 0 }
  items.value.forEach((row) => {
    if (result[row.status] !== undefined) result[row.status] += 1
  })
  return result
})

const load = async () => {
  try {
    items.value = await api.makeups({ status: status.value || undefined })
  } catch (e) {
    notify(e.message)
  }
}

const setStatus = async (value) => {
  status.value = value
  await load()
}

const openCreate = async () => {
  editing.value = null
  form.value = { studentId: '', lessonId: '', title: '', makeupDate: '', startTime: '', endTime: '' }
  lessonOptions.value = []
  if (!students.value.length) {
    try {
      students.value = await api.students()
    } catch (e) {
      notify(e.message)
    }
  }
  show.value = true
}

// 选择学员后拉该班近 30 天课次，手工建单可以直接挂到原课次上
const loadLessonOptions = async () => {
  form.value.lessonId = ''
  lessonOptions.value = []
  if (!form.value.studentId) return
  try {
    lessonOptions.value = await api.makeupLessonOptions(Number(form.value.studentId))
  } catch (e) {
    notify(e.message)
  }
}

const applyLesson = () => {
  const lesson = lessonOptions.value.find((item) => String(item.id) === String(form.value.lessonId))
  if (!lesson) return
  form.value.makeupDate = lesson.lessonDate || form.value.makeupDate
  form.value.startTime = lesson.startTime || form.value.startTime
  form.value.endTime = lesson.endTime || form.value.endTime
  if (!form.value.title) {
    form.value.title = lesson.courseName ? `补课：${lesson.courseName}` : form.value.title
  }
}

const openSchedule = (row) => {
  editing.value = row
  form.value = {
    studentId: row.studentId,
    lessonId: '',
    title: row.title || '',
    makeupDate: row.makeupDate || '',
    startTime: row.startTime || '',
    endTime: row.endTime || ''
  }
  lessonOptions.value = []
  show.value = true
}

const submit = async () => {
  if (!form.value.makeupDate) {
    notify('请选择补课日期')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await api.scheduleMakeup(editing.value.id, {
        makeupDate: form.value.makeupDate,
        startTime: form.value.startTime,
        endTime: form.value.endTime
      })
      notify('已排课')
    } else {
      if (!form.value.studentId) {
        notify('请选择学员')
        return
      }
      await api.createMakeup({
        studentId: Number(form.value.studentId),
        lessonId: form.value.lessonId ? Number(form.value.lessonId) : null,
        title: form.value.title,
        makeupDate: form.value.makeupDate,
        startTime: form.value.startTime,
        endTime: form.value.endTime
      })
      notify('已创建补课单')
    }
    show.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const done = async (row) => {
  try {
    await api.doneMakeup(row.id)
    notify('补课已核销')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const cancel = async (row) => {
  try {
    await api.cancelMakeup(row.id)
    notify('补课单已取消')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(load)
</script>

<style scoped>
.qm-mask {
  position: fixed;
  inset: 0;
  background: rgba(17, 24, 39, 0.45);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 2000;
}
.qm-panel {
  width: 420px;
  max-width: 92vw;
  background: #fff;
  border-radius: 12px;
  overflow: hidden;
  box-shadow: 0 18px 48px rgba(0, 0, 0, 0.18);
}
.qm-panel-head {
  padding: 14px 18px;
  font-weight: 600;
  border-bottom: 1px solid rgba(0, 0, 0, 0.06);
}
.qm-panel-body {
  padding: 16px 18px;
  display: grid;
  gap: 12px;
}
.qm-panel-foot {
  padding: 12px 18px;
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  border-top: 1px solid rgba(0, 0, 0, 0.06);
}
.field {
  display: grid;
  gap: 6px;
}
.field label {
  font-size: 12px;
  color: var(--muted, #6b7280);
}
.field input,
.field select {
  height: 34px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid rgba(0, 0, 0, 0.14);
}

/* 列宽按内容分配：日期/时间不换行，班级/老师/课程只做单行省略，避免窄屏把行撑成多行锯齿 */
.makeup-table { min-width: 860px; }
.makeup-table .col-student { width: 88px; }
.makeup-table .col-source { width: 108px; }
.makeup-table .col-source-lesson { width: 260px; }
.makeup-table .col-makeup { width: 168px; }
.makeup-table .col-deduct { width: 76px; }
.makeup-table .col-status { width: 78px; }
.makeup-table .col-actions { width: 156px; }
.makeup-table .cell-student { font-weight: 500; white-space: nowrap; }
.makeup-table .cell-sub { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; margin-top: 2px; }
.makeup-table .nowrap { white-space: nowrap; }
/* 操作按钮与表头统一靠右，窄屏时操作列吸右，避免横向滚动后找不到按钮 */
.makeup-table th.col-actions { text-align: right; }
.makeup-table .cell-actions { text-align: right; }
.makeup-table .cell-actions .btn { margin-left: 4px; margin-right: 0; }
/* 空态沿用全局 .empty 结构，去掉 td 默认大内边距与 nowrap，避免双份留白和文案被裁切 */
.makeup-table .empty-cell { padding: 0 !important; }
.makeup-table .empty-cell,
.makeup-table .empty-cell .empty,
.makeup-table .empty-cell .empty span { white-space: normal; }
.makeup-table .empty span { display: block; margin-top: 4px; line-height: 1.6; }

@media (max-width: 860px) {
  /* 窄屏空态：表格仍保留最小宽度以便横向滚动，空态文案固定在可视区左侧，避免被表格宽度裁切 */
  .makeup-table .empty-cell .empty { position: sticky; left: 0; width: calc(100vw - 32px); }
  .qm-mask {
    align-items: flex-end;
  }
  .qm-panel {
    width: 100% !important;
    max-width: 100%;
    max-height: 92dvh;
    overflow-y: auto;
    border-radius: 20px 20px 0 0;
  }
  .qm-panel-foot {
    position: sticky;
    bottom: 0;
    background: #fff;
    padding-bottom: calc(12px + env(safe-area-inset-bottom));
  }
  .qm-panel-foot .btn {
    flex: 1;
  }
  .row {
    width: 100%;
  }
}
</style>
