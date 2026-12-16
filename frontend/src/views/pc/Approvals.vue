<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">审批中心</div>
        <div class="page-sub">请假、退费、学员异动统一在这里审批，通过后自动联动点名、课时与学籍</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 16px">
      <div class="metric accent">
        <div class="m-label">待审批总数</div>
        <div class="m-value">{{ stats.pendingTotal }}<small>条</small></div>
        <div class="m-hint">今日通过 {{ stats.todayApproved }} · 驳回 {{ stats.todayRejected }}</div>
      </div>
      <div class="metric">
        <div class="m-label">请假待审批</div>
        <div class="m-value">{{ stats.pendingLeave }}<small>条</small></div>
        <div class="m-hint">通过后记请假并生成补课单</div>
      </div>
      <div class="metric">
        <div class="m-label">退费待审批</div>
        <div class="m-value">{{ stats.pendingRefund }}<small>条</small></div>
        <div class="m-hint">通过后扣回课时并登记退款</div>
      </div>
      <div class="metric">
        <div class="m-label">异动待审批</div>
        <div class="m-value">{{ stats.pendingChange }}<small>条</small></div>
        <div class="m-hint">通过后才真正改学籍</div>
      </div>
    </div>

    <div class="row filters">
      <div class="seg">
        <button
          v-for="tab in typeTabs"
          :key="tab.value"
          :class="{ on: type === tab.value }"
          @click="setType(tab.value)"
        >
          {{ tab.label }}
        </button>
      </div>
      <div class="seg">
        <button
          v-for="tab in statusTabs"
          :key="tab.value"
          :class="{ on: status === tab.value }"
          @click="setStatus(tab.value)"
        >
          {{ tab.label }}
        </button>
      </div>
      <span class="spacer"></span>
      <span class="muted small">共 {{ items.length }} 条</span>
    </div>

    <div class="card pad-sm">
      <div v-if="!items.length" class="empty">
        <b>{{ status === 'DONE' ? '还没有已处理的单据' : '没有需要处理的审批' }}</b>
        {{ status === 'DONE' ? '处理完的请假、退费与异动都会留在这里' : '家长请假、退费申请与学员异动提交后会出现在这里' }}
      </div>
      <div v-else class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>类型</th>
              <th>学员</th>
              <th>摘要</th>
              <th>申请人</th>
              <th>提交时间</th>
              <th>状态</th>
              <th style="width: 150px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in items" :key="row.type + '-' + row.id">
              <td><span class="tag" :class="typeTone(row.type)">{{ row.typeLabel }}</span></td>
              <td class="name">{{ row.studentName || '学员' }}</td>
              <td>
                <div class="small">{{ row.title }}</div>
                <div class="small muted">{{ row.summary }}</div>
                <span
                  v-if="row.type === 'LEAVE' && row.status !== 'REJECTED' && !(row.extra && row.extra.lessonId)"
                  class="tag tag-amber"
                  style="margin-top: 4px"
                >未绑定课次</span>
              </td>
              <td class="small">{{ row.applicantName || '—' }}</td>
              <td class="small muted">{{ formatTime(row.createdAt) }}</td>
              <td><span class="tag" :class="statusTone(row.status)">{{ statusLabel(row.status) }}</span></td>
              <td>
                <template v-if="row.status === 'PENDING' && canReview">
                  <button class="btn btn-sm btn-primary" :disabled="submitting" @click="openReview(row, true)">通过</button>
                  <button class="btn btn-sm" :disabled="submitting" @click="openReview(row, false)">驳回</button>
                </template>
                <span v-else-if="row.status === 'PENDING'" class="muted small">待校长审批</span>
                <div v-else class="row" style="gap: 6px; align-items: center">
                  <button
                    v-if="row.type === 'LEAVE' && row.status === 'APPROVED' && !(row.extra && row.extra.lessonId)"
                    class="btn btn-sm"
                    @click="openBind(row)"
                  >补选课次</button>
                  <span class="muted small">{{ formatTime(row.extra && row.extra.reviewedAt) }}</span>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div v-if="reviewTarget" class="qm-mask" @click.self="closeReview">
      <div class="qm-panel">
        <div class="qm-panel-head">{{ approveFlag ? '通过' : '驳回' }}{{ reviewTarget.typeLabel }}</div>
        <div class="qm-panel-body">
          <div class="review-summary">
            <div class="small">{{ reviewTarget.studentName }} · {{ reviewTarget.title }}</div>
            <div class="small muted">{{ reviewTarget.summary }}</div>
          </div>
          <div v-if="reviewNeedsLesson && approveFlag" class="bind-box">
            <div class="small"><b>该请假未绑定课次</b></div>
            <div class="small muted">
              通过时会按「学员 + 日期」唯一匹配课次并自动绑定；匹配不到或当天有多节课时，会提示补选后再生成补课。
            </div>
            <select v-model="selectedLessonId" class="select">
              <option :value="null">不指定（按请假日期自动匹配）</option>
              <option v-for="opt in lessonOptions" :key="opt.id" :value="opt.id">
                {{ opt.label }}{{ opt.sameDay ? '（请假当天）' : '' }}
              </option>
            </select>
            <div v-if="lessonOptionsLoading" class="small muted">课次加载中…</div>
            <div v-else-if="!lessonOptions.length" class="small muted">
              该学员当天及近期没有课次，通过后可到补课管理手工建单。
            </div>
          </div>
          <div v-if="reviewTarget.type === 'REFUND' && approveFlag" class="refund-box">
            <div class="small muted">
              申请退款 ￥{{ money(refundForm.appliedAmount) }} · 退回 {{ reviewTarget.extra?.lessons || 0 }} 课时；
              通过前请确认退款方式，默认线下现金。
            </div>
            <div class="field-row">
              <div class="field">
                <label>实退金额</label>
                <input v-model.number="refundForm.amount" type="number" min="0" class="input" />
              </div>
              <div class="field">
                <label>扣回课时</label>
                <input v-model.number="refundForm.refundLessons" type="number" min="0" class="input" />
              </div>
            </div>
            <div class="field-row">
              <div class="field">
                <label>退款方式</label>
                <select v-model="refundForm.refundMethod" class="select">
                  <option v-for="m in refundMethods" :key="m.value" :value="m.value">{{ m.label }}</option>
                </select>
              </div>
              <div class="field">
                <label>退款流水号</label>
                <input v-model.trim="refundForm.refundNo" class="input"
                       :placeholder="refundNeedsNo ? '线下非现金方式必填' : '选填，财务凭证号'" />
              </div>
            </div>
          </div>
          <div class="field">
            <label>审批备注</label>
            <textarea
              v-model="reviewRemark"
              class="textarea"
              rows="3"
              placeholder="可填写审批说明，备注会记录到单据上"
            ></textarea>
          </div>
          <div v-if="reviewError" class="warn-line" role="alert" aria-live="assertive">{{ reviewError }}</div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="closeReview">取消</button>
          <button class="btn btn-primary" :disabled="submitting" @click="submitReview">
            {{ submitting ? '处理中…' : (approveFlag ? '确认通过' : '确认驳回') }}
          </button>
        </div>
      </div>
    </div>

    <div v-if="bindTarget" class="qm-mask" @click.self="closeBind">
      <div class="qm-panel">
        <div class="qm-panel-head">补选课次</div>
        <div class="qm-panel-body">
          <div class="review-summary">
            <div class="small">{{ bindTarget.studentName }} · {{ bindTarget.summary }}</div>
            <div class="small muted">该请假已通过但未绑定课次，补选后立即补建补课单（已生成过的不会重复建单）</div>
          </div>
          <div class="field">
            <label>选择课次</label>
            <select v-model="bindLessonId" class="select">
              <option :value="null">请选择课次</option>
              <option v-for="opt in lessonOptions" :key="opt.id" :value="opt.id">
                {{ opt.label }}{{ opt.sameDay ? '（请假当天）' : '' }}
              </option>
            </select>
            <div v-if="lessonOptionsLoading" class="small muted">课次加载中…</div>
            <div v-else-if="!lessonOptions.length" class="small muted">
              该学员当天及近期没有课次，可到补课管理手工建单。
            </div>
          </div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="closeBind">取消</button>
          <button class="btn btn-primary" :disabled="submitting || !bindLessonId" @click="submitBind">
            {{ submitting ? '处理中…' : '确认补选' }}
          </button>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const canReview = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role || ''))

const stats = ref({
  pendingTotal: 0,
  pendingLeave: 0,
  pendingRefund: 0,
  pendingChange: 0,
  todayApproved: 0,
  todayRejected: 0
})
const items = ref([])
const type = ref('')
const status = ref('PENDING')
const loading = ref(false)
const submitting = ref(false)
const reviewTarget = ref(null)
const approveFlag = ref(true)
const reviewRemark = ref('')
const lessonOptions = ref([])
const lessonOptionsLoading = ref(false)
const selectedLessonId = ref(null)
const bindTarget = ref(null)
const bindLessonId = ref(null)
const toast = ref('')

// 退费审批：默认线下现金，与原「退费台账」入口的必填口径保持一致
const refundMethods = [
  { value: 'CASH', label: '线下现金' },
  { value: 'TRANSFER', label: '银行转账（线下）' },
  { value: 'WECHAT_ONLINE', label: '微信原路退回' }
]
const refundForm = reactive({ appliedAmount: 0, amount: 0, refundLessons: 0, refundMethod: 'CASH', refundNo: '' })
const reviewError = ref('')
const money = (value) => Number(value || 0).toFixed(2)
const refundNeedsNo = computed(() => !['CASH', 'WECHAT_ONLINE'].includes(refundForm.refundMethod))

// 请假没绑课次时，审批人需要能看到风险并可以补选课次
const reviewNeedsLesson = computed(() => {
  const target = reviewTarget.value
  return !!target && target.type === 'LEAVE' && !(target.extra && target.extra.lessonId)
})

const typeTabs = [
  { value: '', label: '全部' },
  { value: 'LEAVE', label: '请假' },
  { value: 'REFUND', label: '退费' },
  { value: 'CHANGE', label: '异动' }
]

const statusTabs = [
  { value: 'PENDING', label: '待审批' },
  { value: 'DONE', label: '已处理' }
]

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const typeTone = (value) => ({ LEAVE: 'tag-jade', REFUND: 'tag-amber', CHANGE: 'tag-cinnabar' }[value] || 'tag-plain')
const statusLabel = (value) => ({ PENDING: '待审批', APPROVED: '已通过', REJECTED: '已驳回' }[value] || value)
const statusTone = (value) => ({
  PENDING: 'tag-amber',
  APPROVED: 'tag-jade',
  REJECTED: 'tag-cinnabar'
}[value] || 'tag-plain')
const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '-')

const load = async () => {
  loading.value = true
  try {
    const [list, summary] = await Promise.all([
      api.approvals({ status: status.value, type: type.value || undefined }),
      api.approvalStats()
    ])
    items.value = Array.isArray(list) ? list : (list?.items || [])
    stats.value = { ...stats.value, ...(summary || {}) }
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const setType = (value) => {
  type.value = value
  load()
}

const setStatus = (value) => {
  status.value = value
  load()
}

const openReview = (row, approve) => {
  reviewTarget.value = row
  approveFlag.value = approve
  reviewRemark.value = ''
  reviewError.value = ''
  lessonOptions.value = []
  selectedLessonId.value = row.extra && row.extra.lessonId ? row.extra.lessonId : null
  if (row.type === 'REFUND') {
    const extra = row.extra || {}
    refundForm.appliedAmount = Number(extra.amount) || 0
    refundForm.amount = Number(extra.amount) || 0
    refundForm.refundLessons = Number(extra.lessons) || 0
    // 原路退回必须是申请时就选好的；其余情况默认线下现金
    refundForm.refundMethod = extra.refundMethod === 'WECHAT_ONLINE' ? 'WECHAT_ONLINE' : 'CASH'
    refundForm.refundNo = extra.refundNo || ''
  }
  // 未绑定课次的请假：通过前拉一次可补选的课次，方便审批人直接指定
  if (row.type === 'LEAVE' && approve && !selectedLessonId.value) {
    loadLessonOptions(row.id)
  }
}

const loadLessonOptions = async (id) => {
  lessonOptionsLoading.value = true
  try {
    const data = await api.leaveLessonOptions(id)
    lessonOptions.value = (data && data.options) || []
  } catch (e) {
    notify(e.message)
  } finally {
    lessonOptionsLoading.value = false
  }
}

const closeReview = () => {
  reviewTarget.value = null
  reviewRemark.value = ''
  selectedLessonId.value = null
  reviewError.value = ''
}

// 已通过但没绑定课次的请假：补选后立即补建补课单
const openBind = (row) => {
  bindTarget.value = row
  bindLessonId.value = null
  lessonOptions.value = []
  loadLessonOptions(row.id)
}

const closeBind = () => {
  bindTarget.value = null
  bindLessonId.value = null
}

const submitBind = async () => {
  if (!bindTarget.value || !bindLessonId.value) return
  submitting.value = true
  try {
    const res = await api.bindLeaveLesson(bindTarget.value.id, bindLessonId.value)
    notify((res && res.notice) || '已补选课次')
    closeBind()
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

const submitReview = async () => {
  if (!reviewTarget.value) return
  reviewError.value = ''
  const isRefundApprove = reviewTarget.value.type === 'REFUND' && approveFlag.value
  if (isRefundApprove) {
    // 前端先做必填校验并就地提示，避免请求被后端 400 后只有一句 toast
    if (!(Number(refundForm.amount) > 0)) {
      reviewError.value = '请填写实退金额（大于 0）'
      return
    }
    if (Number(refundForm.refundLessons) < 0) {
      reviewError.value = '扣回课时不能为负'
      return
    }
    if (!refundForm.refundMethod) {
      reviewError.value = '请选择退款方式'
      return
    }
    if (refundNeedsNo.value && !refundForm.refundNo) {
      reviewError.value = '该退款方式必须填写退款流水号 / 凭证号'
      return
    }
  }
  submitting.value = true
  try {
    const payload = { approve: approveFlag.value, remark: reviewRemark.value }
    // 请假补选课次：带上后审批通过即按该课次生成补课单
    if (reviewTarget.value.type === 'LEAVE' && approveFlag.value && selectedLessonId.value) {
      payload.lessonId = selectedLessonId.value
    }
    if (isRefundApprove) {
      payload.amount = Number(refundForm.amount) || 0
      payload.refundLessons = Number(refundForm.refundLessons) || 0
      payload.refundMethod = refundForm.refundMethod
      payload.refundNo = refundForm.refundNo
    }
    const res = await api.reviewApproval(reviewTarget.value.type, reviewTarget.value.id, payload)
    notify((res && res.notice) || (approveFlag.value ? '已通过' : '已驳回'))
    closeReview()
    await load()
  } catch (e) {
    reviewError.value = e.message || '审批失败，请重试'
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.filters { gap: 8px; flex-wrap: wrap; margin-bottom: 12px; }
.review-summary { background: var(--table-hover); border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; display: grid; gap: 3px; }
.bind-box { background: #FFF7E6; border: 1px solid #F0D9A8; border-radius: var(--r-sm); padding: 10px 12px; display: grid; gap: 6px; }
.refund-box { background: var(--table-hover); border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; display: grid; gap: 8px; }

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

@media (max-width: 860px) {
  .filters { flex-direction: column; align-items: stretch; }
  .filters .seg { width: 100%; }
  .qm-mask { align-items: flex-end; }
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
  .qm-panel-foot .btn { flex: 1; }
}
</style>
