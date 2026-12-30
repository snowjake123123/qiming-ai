<template>
  <div class="m-page">
    <div class="m-card hours">
      <div class="row">
        <b style="font-size: 15px">剩余课时</b>
        <span class="spacer"></span>
        <span class="small muted">课时到期 {{ data.hours?.expireDate || '未设置' }}</span>
      </div>
      <div class="hours-main">
        <b class="mono">{{ data.hours?.remaining ?? '--' }}</b>
        <span>已上 {{ data.hours?.used ?? 0 }} / 共 {{ data.hours?.total ?? 0 }}</span>
      </div>
      <div class="progress" style="margin-top: 8px">
        <i :style="{ width: usedPercent + '%', background: 'var(--cinnabar)' }"></i>
      </div>
    </div>

    <div class="grid-2 grid" style="margin-top: 12px">
      <div class="m-metric">
        <span class="small muted">累计已缴</span>
        <b class="mono">¥{{ data.summary?.paidTotal ?? 0 }}</b>
      </div>
      <div class="m-metric">
        <span class="small muted">待缴金额</span>
        <b class="mono" :style="{ color: Number(data.summary?.unpaidTotal) > 0 ? 'var(--cinnabar)' : 'var(--pine-deep)' }">
          ¥{{ data.summary?.unpaidTotal ?? 0 }}
        </b>
      </div>
    </div>

    <div class="m-sec">账单记录</div>
    <div class="m-list">
      <div v-for="o in data.items || []" :key="o.id" class="m-card order">
        <div class="row">
          <b class="small" style="flex: 1">{{ o.courseName || '课程费用' }}</b>
          <span class="tag" :class="tone(o.status)">{{ statusLabel(o.status) }}</span>
        </div>
        <div class="small muted" style="margin-top: 3px">
          {{ (o.createdAt || '').replace('T', ' ').slice(0, 16) }} · {{ o.lessons }} 课时 · {{ o.payMethod || '未登记方式' }}
        </div>
        <div class="order-money">
          <span>应收 <b class="mono">¥{{ o.amount }}</b></span>
          <span>已缴 <b class="mono">¥{{ o.paid }}</b></span>
          <span v-if="Number(o.unpaid) > 0">待缴 <b class="mono" style="color: var(--cinnabar)">¥{{ o.unpaid }}</b></span>
        </div>
        <div v-if="o.orderNo" class="small muted" style="margin-top: 3px">单号 {{ o.orderNo }}</div>
        <div v-if="o.refundStatus && o.refundStatus !== 'REJECTED'" class="small" style="margin-top: 6px">
          <span class="tag" :class="refundTone(o.refundStatus)">{{ refundLabel(o.refundStatus) }}</span>
          <span v-if="o.refundStatus === 'PENDING'" class="small muted" style="margin-left: 6px">等待校区审核</span>
          <span v-else-if="['APPROVED', 'PROCESSING'].includes(o.refundStatus)" class="small muted" style="margin-left: 6px">退款处理中，到账后课时自动更新</span>
          <span v-else-if="['FAILED', 'ABNORMAL'].includes(o.refundStatus)" class="small muted" style="margin-left: 6px">请联系校区老师处理</span>
        </div>
        <div v-if="o.cancellable" class="order-cancel">
          <template v-if="confirmId === o.id">
            <button class="btn btn-sm btn-pine" :disabled="cancellingId === o.id" @click="cancel(o)">
              {{ cancellingId === o.id ? '取消中…' : '确认取消报名' }}
            </button>
            <button class="btn btn-sm" :disabled="cancellingId === o.id" @click="confirmId = null">再想想</button>
          </template>
          <template v-else>
            <button class="btn btn-sm" @click="confirmId = o.id">取消报名</button>
            <span class="small muted">未缴费且未上课的报名可自助取消</span>
          </template>
        </div>
        <div v-else-if="o.refundable && data.refundPolicy?.parentApplyEnabled !== false" class="order-refund">
          <template v-if="refundOrderId === o.id">
            <textarea v-model.trim="refundReason" class="m-textarea" rows="2" maxlength="200"
                      :placeholder="`请填写退费原因（不少于 ${data.refundPolicy?.minReasonLength || 2} 个字）`"></textarea>
            <div class="row" style="gap: 8px">
              <button class="btn btn-sm btn-pine" :disabled="refunding" @click="submitRefund(o)">
                {{ refunding ? '提交中…' : '提交退费申请' }}
              </button>
              <button class="btn btn-sm" :disabled="refunding" @click="refundOrderId = null">取消</button>
            </div>
            <div class="small muted">
              提交后由校区审核；线上支付订单审核通过后按原路退回，现金/转账等由校区线下退款。
              <template v-if="Number(data.refundPolicy?.maxDays) > 0">支付后 {{ data.refundPolicy.maxDays }} 天内可申请。</template>
            </div>
          </template>
          <template v-else>
            <button class="btn btn-sm" @click="openRefund(o)">申请退费</button>
            <span class="small muted">已缴费订单可申请退费，校区审核后办理</span>
          </template>
        </div>
      </div>
      <div v-if="!(data.items || []).length" class="empty">暂无账单记录</div>
    </div>

    <div class="m-sec">课时流水</div>
    <div class="m-list">
      <div v-for="log in data.logs || []" :key="log.id" class="m-row">
        <div class="meta">
          <b class="small">{{ log.remark || log.type }}</b>
          <span>{{ (log.createdAt || '').replace('T', ' ').slice(0, 16) }}</span>
        </div>
        <b class="mono" :style="{ color: Number(log.hours) >= 0 ? 'var(--jade)' : 'var(--cinnabar)' }">
          {{ Number(log.hours) >= 0 ? '+' : '' }}{{ log.hours }}
        </b>
      </div>
      <div v-if="!(data.logs || []).length" class="empty">暂无课时流水</div>
    </div>

    <div class="info-line" style="margin-top: 12px">
      需要续费或补缴，请直接联系校区老师；已缴费订单可在上方账单记录中申请退费，由校区审核后办理。
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../../api'
import Toast from '../../../components/Toast.vue'

const data = ref({})
const toast = ref('')
const cancellingId = ref(null)
// 行内二次确认：先点「取消报名」再点「确认取消报名」，避免误触直接作废报名
const confirmId = ref(null)
const refundOrderId = ref(null)
const refundReason = ref('')
const refunding = ref(false)

const openRefund = (order) => {
  confirmId.value = null
  refundOrderId.value = order.id
  refundReason.value = ''
}

const submitRefund = async (order) => {
  const reason = (refundReason.value || '').trim()
  const minLen = Math.max(1, Number(data.value.refundPolicy?.minReasonLength || 2))
  if (reason.length < minLen) {
    notify(`请填写退费原因（不少于 ${minLen} 个字）`)
    return
  }
  refunding.value = true
  try {
    const result = await api.applyParentRefund(order.id, { reason })
    notify(`退费申请已提交（申请退 ￥${result?.amount ?? '--'} / ${result?.lessons ?? 0} 课时），等待校区审核`)
    refundOrderId.value = null
    refundReason.value = ''
    data.value = await api.parentOrders()
  } catch (e) {
    notify(e.message)
  } finally {
    refunding.value = false
  }
}

const refundLabel = (s) => ({
  PENDING: '退费待审核', APPROVED: '已审批待退款', PROCESSING: '退款处理中',
  FAILED: '退款失败', ABNORMAL: '退款异常', DONE: '已退费', REJECTED: '已驳回'
}[s] || s)
const refundTone = (s) => ({
  PENDING: 'tag-amber', APPROVED: 'tag-amber', PROCESSING: 'tag-amber',
  FAILED: 'tag-cinnabar', ABNORMAL: 'tag-cinnabar', DONE: 'tag-jade', REJECTED: 'tag-plain'
}[s] || 'tag-plain')

// 取消报名：确认后调用后端，课时与名额由后端同步回收，成功后重新拉取账单
const cancel = async (order) => {
  cancellingId.value = order.id
  try {
    const result = await api.cancelParentOrder(order.id)
    notify(result?.alreadyCancelled ? '该报名已取消' : `报名已取消${Number(result?.revokedLessons) > 0 ? '，回收 ' + result.revokedLessons + ' 课时' : ''}`)
    confirmId.value = null
    data.value = await api.parentOrders()
  } catch (e) {
    notify(e.message)
  } finally {
    cancellingId.value = null
  }
}

const usedPercent = computed(() => {
  const total = Number(data.value.hours?.total || 0)
  const used = Number(data.value.hours?.used || 0)
  return total > 0 ? Math.min(100, Math.round(used / total * 100)) : 0
})

const statusLabel = (s) => ({ PAID: '已缴清', PARTIAL: '部分缴', UNPAID: '待缴', REFUNDED: '已退费', CANCELLED: '已取消' }[s] || s)
const tone = (s) => ({ PAID: 'tag-jade', PARTIAL: 'tag-amber', UNPAID: 'tag-cinnabar', REFUNDED: 'tag-plain', CANCELLED: 'tag-plain' }[s] || 'tag-plain')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

onMounted(async () => {
  try {
    data.value = await api.parentOrders()
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
.hours { padding: 14px 16px; }
.hours-main { display: flex; align-items: baseline; gap: 10px; margin-top: 6px; }
.hours-main b { font-size: 30px; color: var(--pine-deep); }
.hours-main span { font-size: 11.5px; color: var(--ink-3); }
.m-metric { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 12px 14px; display: flex; flex-direction: column; gap: 2px; }
.m-metric b { font-size: 20px; color: var(--pine-deep); }
.order { padding: 12px 14px; }
.order-money { display: flex; gap: 14px; margin-top: 6px; font-size: 11.5px; color: var(--ink-3); }
.order-money b { color: var(--ink); }
.order-cancel { display: flex; align-items: center; gap: 8px; margin-top: 9px; }
.order-refund { display: flex; flex-direction: column; gap: 7px; margin-top: 9px; }
.m-textarea { width: 100%; box-sizing: border-box; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 8px 10px; font-size: 12.5px; color: var(--ink); background: var(--card); resize: vertical; }
</style>
