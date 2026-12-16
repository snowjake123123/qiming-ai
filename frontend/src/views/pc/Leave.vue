<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">请假审批</div>
        <div class="page-sub">家长提交的请假在这里审批，通过后该节课记为请假且不扣课时</div>
      </div>
      <div class="page-actions">
        <span class="tag tag-cinnabar">{{ counts.pending }} 条待审批</span>
        <button class="btn btn-sm" @click="load">刷新</button>
        <button class="btn btn-sm btn-primary" @click="openApply"><Icon name="plus" :size="14" /> 代学员请假</button>
      </div>
    </div>

    <div class="seg" style="margin-bottom: 14px">
      <button :class="{ on: status === 'PENDING' }" @click="status = 'PENDING'; load()">待审批 ({{ counts.pending }})</button>
      <button :class="{ on: status === 'ALL' }" @click="status = 'ALL'; load()">全部记录 ({{ counts.all }})</button>
      <button :class="{ on: status === 'APPROVED' }" @click="status = 'APPROVED'; load()">已通过 ({{ counts.approved }})</button>
      <button :class="{ on: status === 'REJECTED' }" @click="status = 'REJECTED'; load()">已驳回 ({{ counts.rejected }})</button>
    </div>

    <div class="card pad-sm">
      <div v-if="!items.length" class="empty">
        <b>没有需要处理的请假</b>
        家长在手机端提交，或教务在这里代请假
      </div>
      <div v-else class="leave-list">
        <div v-for="item in items" :key="item.id" class="leave-item">
          <span class="avatar" :style="{ background: item.avatarColor || 'var(--pine)' }">{{ item.studentName?.slice(0, 1) }}</span>
          <div class="leave-main">
            <div class="row" style="gap: 6px">
              <b class="small">{{ item.studentName }}</b>
              <span class="tag tag-plain">{{ item.className || '未分班' }}</span>
              <span class="tag" :class="item.applyBy === 'PARENT' ? 'tag-amber' : 'tag-plain'">
                {{ item.applyBy === 'PARENT' ? '家长申请' : '教务代请' }}
              </span>
              <span class="tag" :class="statusTone(item.status)">{{ statusLabel(item.status) }}</span>
              <span v-if="item.needsLesson" class="tag tag-amber">待排补课</span>
            </div>
            <div class="small muted" style="margin-top: 3px">
              请假日期 {{ item.leaveDate }}<template v-if="item.lessonTime"> · 课程 {{ item.lessonTime }} 开始</template>
              · 提交于 {{ (item.createdAt || '').replace('T', ' ').slice(0, 16) }}
            </div>
            <div class="small" style="margin-top: 2px">原因：{{ item.reason || '未填写' }}</div>
          </div>
          <div class="row" style="gap: 5px">
            <template v-if="item.status === 'PENDING'">
              <button class="btn btn-sm btn-primary" :disabled="reviewing" @click="review(item, 'APPROVED')">通过</button>
              <button class="btn btn-sm btn-ghost" :disabled="reviewing" @click="review(item, 'REJECTED')">驳回</button>
            </template>
            <span v-else class="small muted">{{ (item.reviewedAt || '').replace('T', ' ').slice(0, 16) }}</span>
          </div>
        </div>
      </div>
    </div>

    <Drawer :open="applyOpen" title="代学员请假" @close="applyOpen = false">
      <div class="stack">
        <div class="field">
          <label>学员</label>
          <select v-model="form.studentId" class="select">
            <option :value="null">选择学员</option>
            <option v-for="s in students" :key="s.id" :value="s.id">{{ s.name }}（{{ s.className || '未分班' }}）</option>
          </select>
        </div>
        <div class="field"><label>请假日期</label><input v-model="form.leaveDate" type="date" class="input" /></div>
        <div class="field"><label>请假原因</label><input v-model="form.reason" class="input" placeholder="如 发烧在家休息" /></div>
        <div class="info-line">提交后进入待审批；审批通过会把当天该学员的课记为请假，不扣课时。当天没有课次时，提交后会在审批通过时生成待排补课待办。</div>
        <div class="row">
          <button class="btn" @click="applyOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.studentId" @click="submitApply">
            {{ saving ? '提交中…' : '提交请假' }}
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
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const toast = ref('')
const status = ref('PENDING')
const items = ref([])
const counts = ref({ all: 0, pending: 0, approved: 0, rejected: 0 })
const students = ref([])
const reviewing = ref(false)
const saving = ref(false)
const applyOpen = ref(false)

const today = () => {
  const d = new Date()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return d.getFullYear() + '-' + m + '-' + day
}
const form = reactive({ studentId: null, leaveDate: today(), reason: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}
const statusLabel = (s) => ({ PENDING: '待审批', APPROVED: '已通过', REJECTED: '已驳回' }[s] || s)
const statusTone = (s) => ({ PENDING: 'tag-cinnabar', APPROVED: 'tag-jade', REJECTED: 'tag-plain' }[s] || 'tag-plain')

const load = async () => {
  try {
    const data = await api.leaves({ status: status.value })
    items.value = data.items || []
    counts.value = data.counts || { all: 0, pending: 0, approved: 0, rejected: 0 }
  } catch (e) {
    notify(e.message)
  }
}

const loadStudents = async () => {
  try {
    students.value = await api.students({})
  } catch (e) { /* ignore */ }
}

const review = async (item, result) => {
  reviewing.value = true
  try {
    await api.reviewLeave(item.id, { status: result })
    notify(result === 'APPROVED' ? '已通过，该节课记为请假' : '已驳回')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    reviewing.value = false
  }
}

const openApply = async () => {
  if (!students.value.length) await loadStudents()
  Object.assign(form, { studentId: null, leaveDate: today(), reason: '' })
  applyOpen.value = true
}

const submitApply = async () => {
  saving.value = true
  try {
    const res = await api.applyLeave({ studentId: form.studentId, leaveDate: form.leaveDate, reason: form.reason })
    notify(res && res.needsLesson
      ? '请假已提交：当天没有课次，审批通过后将生成待排补课待办'
      : '请假已提交，等待审批')
    applyOpen.value = false
    status.value = 'PENDING'
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  await Promise.all([load(), loadStudents()])
})
</script>

<style scoped>
.leave-list { display: flex; flex-direction: column; gap: 8px; }
.leave-item { display: flex; align-items: center; gap: 10px; border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: var(--card); }
.leave-main { flex: 1; min-width: 0; }
@media (max-width: 860px) {
  .leave-item { flex-wrap: wrap; align-items: flex-start; }
  .leave-item > .row { width: 100%; justify-content: flex-end; }
}
</style>
