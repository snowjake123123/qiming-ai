<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">家长会记录</div>
        <div class="page-sub">家长会与一对一面谈的主题、沟通内容和后续待办都留在这里，老师交接不丢信息</div>
      </div>
      <div class="page-actions">
        <input v-model="range.from" type="date" class="input" style="width: 148px" />
        <span class="small muted">至</span>
        <input v-model="range.to" type="date" class="input" style="width: 148px" />
        <button class="btn btn-sm" @click="load">查询</button>
        <button class="btn btn-sm btn-primary" @click="openCreate">记录家长会</button>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row" style="margin-bottom: 8px">
        <b class="card-title">沟通记录</b>
        <span class="spacer"></span>
        <span class="small muted">{{ items.length }} 条</span>
      </div>
      <div v-if="items.length" class="meeting-list">
        <div v-for="item in items" :key="item.id" class="meeting-row">
          <div class="meeting-date">
            <b class="mono">{{ (item.meetingDate || '').slice(5) }}</b>
            <span class="small muted">{{ (item.meetingDate || '').slice(0, 4) }}</span>
          </div>
          <div class="meeting-main">
            <div class="row" style="gap: 8px; flex-wrap: wrap">
              <b>{{ item.topic }}</b>
              <span class="tag tag-plain">{{ item.studentName }}</span>
              <span v-if="item.className" class="tag tag-plain">{{ item.className }}</span>
              <span class="spacer"></span>
              <span class="small muted">{{ item.teacherName || '—' }}</span>
            </div>
            <div class="small muted meeting-content">{{ item.content || '没有填写沟通内容' }}</div>
            <div v-if="item.actionItems" class="todo-line small">
              <b>后续待办：</b>{{ item.actionItems }}
            </div>
          </div>
          <div class="row" style="gap: 6px; flex: none">
            <button class="btn btn-sm" @click="openEdit(item)">编辑</button>
            <button class="btn btn-sm btn-ghost danger" @click="remove(item)">删除</button>
          </div>
        </div>
      </div>
      <div v-else class="empty">这个时间段还没有家长会记录，点右上角「记录家长会」开始</div>
    </div>

    <Drawer :open="formOpen" :title="form.id ? '编辑家长会记录' : '记录家长会'" width="560px" @close="formOpen = false">
      <div class="stack">
        <div class="field-row">
          <div class="field">
            <label>学员</label>
            <select v-model="form.studentId" class="select">
              <option :value="null">请选择学员</option>
              <option v-for="s in students" :key="s.id" :value="s.id">{{ s.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>日期</label>
            <input v-model="form.meetingDate" type="date" class="input" />
          </div>
        </div>
        <div class="field">
          <label>沟通主题</label>
          <input v-model="form.topic" class="input" placeholder="如 期中学习情况沟通" />
        </div>
        <div class="field">
          <label>沟通内容</label>
          <textarea v-model="form.content" class="input" rows="6"
                    placeholder="孩子近期表现、家长关注点、老师建议…"></textarea>
        </div>
        <div class="field">
          <label>后续待办</label>
          <textarea v-model="form.actionItems" class="input" rows="3"
                    placeholder="如 周五前发一份家庭练习清单给家长"></textarea>
        </div>
        <div class="field">
          <label>待办截止日期（留空默认 3 天）</label>
          <input v-model="form.followUpDue" type="date" class="input" />
        </div>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.studentId || !form.meetingDate" @click="submit">
            {{ saving ? '保存中…' : '保存记录' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const items = ref([])
const students = ref([])
const range = reactive({
  from: new Date().getFullYear() + '-' + String(new Date().getMonth() + 1).padStart(2, '0') + '-01',
  to: new Date().toISOString().slice(0, 10)
})
const formOpen = ref(false)
const saving = ref(false)
const toast = ref('')
const blankForm = () => ({
  id: null,
  studentId: null,
  meetingDate: new Date().toISOString().slice(0, 10),
  topic: '',
  content: '',
  actionItems: '',
  followUpDue: ''
})
const form = reactive(blankForm())

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const load = async () => {
  try {
    items.value = (await api.parentMeetings({ from: range.from, to: range.to })) || []
  } catch (e) {
    notify(e.message)
  }
}

const openCreate = () => {
  Object.assign(form, blankForm())
  formOpen.value = true
}

const openEdit = (item) => {
  Object.assign(form, {
    id: item.id,
    studentId: item.studentId,
    meetingDate: item.meetingDate,
    topic: item.topic,
    content: item.content || '',
    actionItems: item.actionItems || '',
    followUpDue: ''
  })
  formOpen.value = true
}

const submit = async () => {
  saving.value = true
  try {
    const payload = {
      studentId: form.studentId,
      meetingDate: form.meetingDate,
      topic: form.topic,
      content: form.content,
      actionItems: form.actionItems,
      followUpDue: form.followUpDue || ''
    }
    if (form.id) {
      await api.updateParentMeeting(form.id, payload)
      notify('记录已更新')
    } else {
      await api.createParentMeeting(payload)
      notify('记录已保存')
    }
    formOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const remove = async (item) => {
  if (!window.confirm(`删除「${item.topic}」这条记录？`)) return
  try {
    await api.deleteParentMeeting(item.id)
    notify('已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  try {
    students.value = (await api.students({ status: 'ACTIVE' })) || []
  } catch (e) {
    /* 无权限时忽略 */
  }
  await load()
})
</script>

<style scoped>
.meeting-list { display: flex; flex-direction: column; gap: 10px; }
.meeting-row { display: flex; gap: 12px; border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; align-items: flex-start; }
.meeting-date { width: 52px; flex: none; text-align: center; border-right: 1px dashed var(--line-2); padding-right: 10px; }
.meeting-date b { display: block; font-size: 15px; color: var(--pine-deep); }
.meeting-main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 5px; }
.meeting-content { white-space: pre-wrap; line-height: 1.7; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.todo-line { background: #FBF8EF; border-radius: 8px; padding: 6px 10px; color: var(--ink-2); white-space: pre-wrap; }
.danger { color: var(--cinnabar); }
@media (max-width: 860px) {
  .meeting-row { flex-wrap: wrap; }
  .meeting-date { width: 100%; border-right: none; border-bottom: 1px dashed var(--line-2); padding: 0 0 6px; display: flex; gap: 6px; align-items: baseline; }
}
</style>
