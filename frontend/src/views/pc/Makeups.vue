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

    <div class="table-wrap">
      <table class="table">
        <thead>
          <tr>
            <th>学员</th>
            <th>来源</th>
            <th>补课安排</th>
            <th>状态</th>
            <th style="width: 220px">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in items" :key="row.id">
            <td>{{ row.studentName || ('#' + row.studentId) }}</td>
            <td>
              {{ row.leaveId ? '请假自动建单' : '手动建单' }}
              <span v-if="row.leaveId && !row.lessonId" class="muted small"> · 待排补课</span>
              <span v-else-if="row.lessonId" class="muted small"> · 课次 #{{ row.lessonId }}</span>
            </td>
            <td>
              <template v-if="row.makeupDate">
                {{ row.makeupDate }} {{ row.startTime || '' }}<span v-if="row.endTime">-{{ row.endTime }}</span>
              </template>
              <span v-else class="muted">未排课</span>
            </td>
            <td><span class="tag" :class="tagClass(row.status)">{{ statusLabel(row.status) }}</span></td>
            <td>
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
            <td colspan="5" class="muted">暂无补课单，请假审批通过后会自动生成；匹配不到课次的请假会在待办里生成「待排补课」</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-if="show" class="qm-mask" @click.self="show = false">
      <div class="qm-panel">
        <div class="qm-panel-head">{{ editing ? '安排补课' : '手动建补课单' }}</div>
        <div class="qm-panel-body">
          <div v-if="!editing" class="field">
            <label>学员</label>
            <select v-model="form.studentId">
              <option value="">请选择学员</option>
              <option v-for="student in students" :key="student.id" :value="student.id">{{ student.name }}</option>
            </select>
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
const form = ref({ studentId: '', title: '', makeupDate: '', startTime: '', endTime: '' })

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
  form.value = { studentId: '', title: '', makeupDate: '', startTime: '', endTime: '' }
  if (!students.value.length) {
    try {
      students.value = await api.students()
    } catch (e) {
      notify(e.message)
    }
  }
  show.value = true
}

const openSchedule = (row) => {
  editing.value = row
  form.value = {
    studentId: row.studentId,
    title: row.title || '',
    makeupDate: row.makeupDate || '',
    startTime: row.startTime || '',
    endTime: row.endTime || ''
  }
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

@media (max-width: 860px) {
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
