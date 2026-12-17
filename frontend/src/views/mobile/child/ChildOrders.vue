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
      需要续费、补缴或退费，请直接联系校区老师，由老师在系统中开单处理。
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
</style>
