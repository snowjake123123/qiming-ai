<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">学员异动</div>
        <div class="page-sub">转班、退班、休学、复学统一走审批，通过后自动联动班级人数、课时与续费任务</div>
      </div>
      <div class="page-actions">
        <button class="btn" @click="load">刷新</button>
        <button class="btn btn-primary" @click="openApply">提交异动</button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="学员模块" />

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
      <span class="muted small">待审批 {{ pendingCount }} 条</span>
    </div>

    <div class="table-wrap">
      <table class="table">
        <thead>
          <tr>
            <th>学员</th>
            <th>异动类型</th>
            <th>班级变化</th>
            <th>生效日期</th>
            <th>状态</th>
            <th>审批备注</th>
            <th style="width: 190px">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in items" :key="row.id">
            <td>{{ row.studentName || ('#' + row.studentId) }}</td>
            <td>{{ typeLabel(row.type) }}</td>
            <td>
              <span v-if="row.type === 'TRANSFER'">
                {{ row.fromClassName || '未分班' }} → {{ row.toClassName || '未选班级' }}
              </span>
              <span v-else class="muted">{{ row.fromClassName || '未分班' }}</span>
            </td>
            <td>{{ row.effectiveDate || '-' }}</td>
            <td><span class="tag" :class="tagClass(row.status)">{{ statusLabel(row.status) }}</span></td>
            <td class="small muted">{{ row.reviewRemark || '-' }}</td>
            <td>
              <template v-if="row.status === 'PENDING' && canReview">
                <button class="btn btn-sm btn-primary" @click="openReview(row, true)">通过</button>
                <button class="btn btn-sm" @click="openReview(row, false)">驳回</button>
              </template>
              <span v-else-if="row.status === 'PENDING'" class="muted small">待校长审批</span>
              <span v-else class="muted small">{{ row.reviewerName || '-' }}</span>
            </td>
          </tr>
          <tr v-if="!items.length">
            <td colspan="7" class="muted">暂无学员异动记录</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-if="showApply" class="qm-mask" @click.self="showApply = false">
      <div class="qm-panel">
        <div class="qm-panel-head">提交学员异动</div>
        <div class="qm-panel-body">
          <div class="field">
            <label>学员</label>
            <select v-model="form.studentId">
              <option value="">请选择学员</option>
              <option v-for="student in students" :key="student.id" :value="student.id">
                {{ student.name }}<template v-if="student.className">（{{ student.className }}）</template>
              </option>
            </select>
          </div>
          <div class="field">
            <label>异动类型</label>
            <select v-model="form.type">
              <option value="TRANSFER">转班</option>
              <option value="QUIT">退班</option>
              <option value="SUSPEND">休学</option>
              <option value="RESUME">复学</option>
            </select>
          </div>
          <div v-if="form.type === 'TRANSFER'" class="field">
            <label>转入班级</label>
            <select v-model="form.toClassId">
              <option value="">请选择班级</option>
              <option v-for="item in classes" :key="item.id" :value="item.id">{{ item.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>生效日期</label>
            <input v-model="form.effectiveDate" type="date" />
          </div>
          <div class="field">
            <label>原因</label>
            <input v-model="form.reason" placeholder="如 家长申请调整上课时间" />
          </div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="showApply = false">取消</button>
          <button class="btn btn-primary" :disabled="saving" @click="submitApply">{{ saving ? '提交中' : '提交' }}</button>
        </div>
      </div>
    </div>

    <div v-if="reviewing" class="qm-mask" @click.self="reviewing = null">
      <div class="qm-panel">
        <div class="qm-panel-head">{{ reviewApprove ? '通过异动' : '驳回异动' }}</div>
        <div class="qm-panel-body">
          <div class="muted small">
            {{ reviewing.studentName }} · {{ typeLabel(reviewing.type) }} · 生效 {{ reviewing.effectiveDate || '-' }}
          </div>
          <div class="field">
            <label>审批备注</label>
            <input v-model="reviewRemark" placeholder="可填写调整说明，家长端可见" />
          </div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="reviewing = null">取消</button>
          <button class="btn btn-primary" :disabled="saving" @click="submitReview">{{ saving ? '处理中' : '确定' }}</button>
        </div>
      </div>
    </div>

    <Toast ref="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

const moduleTabs = [
  { label: '学员档案', to: '/pc/students' },
  { label: '学员异动', to: '/pc/student-changes' }
]

const auth = useAuthStore()
const canReview = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role || ''))

const items = ref([])
const students = ref([])
const classes = ref([])
const status = ref('')
const showApply = ref(false)
const saving = ref(false)
const reviewing = ref(null)
const reviewApprove = ref(true)
const reviewRemark = ref('')
const toast = ref(null)
const form = ref({ studentId: '', type: 'TRANSFER', toClassId: '', effectiveDate: '', reason: '' })

const statusTabs = [
  { value: '', label: '全部' },
  { value: 'PENDING', label: '待审批' },
  { value: 'APPROVED', label: '已通过' },
  { value: 'REJECTED', label: '已驳回' }
]

const notify = (text) => {
  if (toast.value && toast.value.show) {
    toast.value.show(text)
  }
}

const typeLabel = (value) => {
  const map = { TRANSFER: '转班', QUIT: '退班', SUSPEND: '休学', RESUME: '复学' }
  return map[value] || value
}

const statusLabel = (value) => {
  const map = { PENDING: '待审批', APPROVED: '已通过', REJECTED: '已驳回' }
  return map[value] || value
}

const tagClass = (value) => {
  if (value === 'APPROVED') return 'tag-jade'
  if (value === 'REJECTED') return 'tag-cinnabar'
  return 'tag-amber'
}

const pendingCount = computed(() => items.value.filter((row) => row.status === 'PENDING').length)

const load = async () => {
  try {
    items.value = await api.studentChanges({ status: status.value || undefined })
  } catch (e) {
    notify(e.message)
  }
}

const setStatus = async (value) => {
  status.value = value
  await load()
}

const openApply = async () => {
  form.value = {
    studentId: '',
    type: 'TRANSFER',
    toClassId: '',
    effectiveDate: new Date().toISOString().slice(0, 10),
    reason: ''
  }
  try {
    if (!students.value.length) students.value = await api.students()
    if (!classes.value.length) {
      const res = api.classes ? await api.classes() : []
      classes.value = Array.isArray(res) ? res : (res.items || [])
    }
  } catch (e) {
    notify(e.message)
  }
  showApply.value = true
}

const submitApply = async () => {
  if (!form.value.studentId) {
    notify('请选择学员')
    return
  }
  if (form.value.type === 'TRANSFER' && !form.value.toClassId) {
    notify('请选择转入班级')
    return
  }
  if (['TRANSFER', 'QUIT'].includes(form.value.type) && (form.value.reason || '').trim().length < 5) {
    notify(form.value.type === 'QUIT' ? '退班原因不少于 5 个字' : '转班原因不少于 5 个字')
    return
  }
  saving.value = true
  try {
    await api.applyStudentChange({
      studentId: Number(form.value.studentId),
      type: form.value.type,
      toClassId: form.value.toClassId ? Number(form.value.toClassId) : null,
      effectiveDate: form.value.effectiveDate || null,
      reason: form.value.reason
    })
    notify('异动已提交，待校长审批')
    showApply.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openReview = (row, approve) => {
  reviewing.value = row
  reviewApprove.value = approve
  reviewRemark.value = ''
}

const submitReview = async () => {
  saving.value = true
  try {
    await api.reviewStudentChange(reviewing.value.id, {
      approve: reviewApprove.value,
      remark: reviewRemark.value
    })
    notify(reviewApprove.value ? '异动已通过' : '异动已驳回')
    reviewing.value = null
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
  width: 440px;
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
