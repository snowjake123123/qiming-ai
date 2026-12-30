<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">支付对账</div>
        <div class="page-sub">按校区 / 渠道分别拉取 T-1 账单（微信 / 支付宝），五类差异逐笔处理；差异清零后才能关闭该校区批次</div>
      </div>
      <div class="page-actions">
        <select v-model="campusFilter" class="select" style="width: 150px" @change="onCampusChange">
          <option value="">全部校区</option>
          <option v-for="c in campuses" :key="c.id" :value="String(c.id)">{{ c.name }}</option>
          <option v-if="!campuses.length" value="0">总部（未分校区）</option>
        </select>
        <select v-model="billType" class="select" style="width: 130px">
          <option value="ALL">微信账单</option>
          <option value="ALIPAY">支付宝账单</option>
        </select>
        <input v-model="billDate" type="date" class="input" style="width: 160px" />
        <button class="btn btn-sm btn-primary" :disabled="loading" @click="runReconcile">
          {{ loading ? '对账中…' : '立即对账' }}
        </button>
        <button class="btn btn-sm" :disabled="loading" @click="exportCsv">导出差异 CSV</button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">未处理差异</div>
        <div class="m-value" :style="{ color: summary.openDiffs > 0 ? 'var(--cinnabar)' : 'inherit' }">
          {{ summary.openDiffs || 0 }}<small>笔</small>
        </div>
      </div>
      <div class="metric">
        <div class="m-label">最近批次</div>
        <div class="m-value">{{ latestBatch ? latestBatch.billDate : '-' }}</div>
      </div>
      <div class="metric">
        <div class="m-label">账单笔数</div>
        <div class="m-value">{{ latestBatch ? latestBatch.totalCount : 0 }}<small>笔</small></div>
      </div>
      <div class="metric accent">
        <div class="m-label">账单金额</div>
        <div class="m-value">￥{{ money(latestBatch ? latestBatch.totalAmount : 0) }}</div>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row">
        <b class="card-title">对账批次</b>
        <span class="spacer"></span>
        <span v-if="mockEnabled" class="tag tag-amber">模拟支付已开启</span>
        <button v-if="mockEnabled" class="btn btn-sm btn-ghost" :disabled="loading" @click="mockCompensate">
          跑一次查单补偿
        </button>
        <button v-if="mockEnabled" class="btn btn-sm btn-ghost" :disabled="loading" @click="mockInjectLong">
          注入长款样例
        </button>
      </div>
      <div v-if="batches.length" class="table-wrap" style="margin-top: 10px">
        <table class="table">
          <thead>
            <tr>
              <th>校区</th><th>商户号 / 应用ID</th><th>账单日</th><th>类型</th><th>账单笔数</th><th>账单金额</th>
              <th>本地笔数</th><th>差异</th><th>状态</th><th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in batches" :key="row.id">
              <td>{{ row.campusName }}</td>
              <td class="mono small">{{ row.mchId || '-' }}</td>
              <td class="mono">{{ row.billDate }}</td>
              <td>{{ billTypeLabel(row.billType) }}</td>
              <td class="mono">{{ row.totalCount }}</td>
              <td class="mono">￥{{ money(row.totalAmount) }}</td>
              <td class="mono">{{ row.localCount }}</td>
              <td class="mono" :style="{ color: row.diffCount > 0 ? 'var(--cinnabar)' : 'inherit' }">
                {{ row.diffCount }}
              </td>
              <td>
                <span class="tag" :class="row.status === 'CLOSED' ? 'tag-jade' : (row.status === 'FAILED' ? 'tag-cinnabar' : 'tag-plain')">
                  {{ row.statusLabel }}
                </span>
              </td>
              <td>
                <div class="row" style="gap: 4px">
                  <button class="btn btn-sm btn-ghost" @click="viewDiffs(row)">差异</button>
                  <button v-if="['PARSED', 'FAILED'].includes(row.status)" class="btn btn-sm"
                          :disabled="loading" @click="rerun(row)">重跑</button>
                  <button v-if="row.status !== 'CLOSED'" class="btn btn-sm"
                          :disabled="loading || row.diffCount > 0" @click="closeBatch(row)">关批</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">还没有对账批次，选择日期后点「立即对账」</div>
    </div>

    <div class="card pad-sm" style="margin-top: 14px">
      <div class="row">
        <b class="card-title">差异列表</b>
        <span class="spacer"></span>
        <select v-model="statusFilter" class="select" style="width: 130px" @change="loadDiffs">
          <option value="">全部状态</option>
          <option value="OPEN">未处理</option>
          <option value="HANDLED">已处理</option>
          <option value="IGNORED">已忽略</option>
        </select>
        <span class="small muted">{{ selectedBatchId ? '批次 #' + selectedBatchId : '全部批次' }}</span>
      </div>
      <div v-if="diffs.length" class="table-wrap" style="margin-top: 10px">
        <table class="table">
          <thead>
            <tr>
              <th>校区</th><th>类型</th><th>商户单号</th><th>订单</th><th>渠道金额</th><th>本地金额</th>
              <th>状态</th><th>说明</th><th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in diffs" :key="row.id">
              <td>{{ row.campusName }}</td>
              <td>
                <span class="tag" :class="diffTag(row.diffType)">{{ row.diffTypeLabel }}</span>
              </td>
              <td class="mono small">{{ row.outTradeNo || '-' }}</td>
              <td class="mono small">{{ row.orderNo || row.orderId || '-' }}</td>
              <td class="mono">{{ row.wechatAmount == null ? '-' : '￥' + money(row.wechatAmount) }}</td>
              <td class="mono">{{ row.localAmount == null ? '-' : '￥' + money(row.localAmount) }}</td>
              <td>{{ statusLabel(row.status) }}</td>
              <td class="small muted" style="max-width: 260px">{{ row.remark || '-' }}</td>
              <td>
                <div v-if="row.status === 'OPEN'" class="row" style="gap: 4px">
                  <button v-if="['LONG', 'ONE_SIDE'].includes(row.diffType)" class="btn btn-sm btn-primary"
                          :disabled="loading" @click="supplement(row)">补单</button>
                  <button v-if="row.diffType === 'SHORT'" class="btn btn-sm"
                          :disabled="loading" @click="reverse(row)">冲正</button>
                  <button v-if="row.diffType === 'REFUND_LONG' && row.localAmount != null" class="btn btn-sm btn-primary"
                          :disabled="loading" @click="confirmRefund(row)">补记退款</button>
                  <button v-if="['AMOUNT', 'REFUND_LONG', 'REFUND_SHORT', 'REFUND_AMOUNT', 'REFUND_ONE_SIDE'].includes(row.diffType)"
                          class="btn btn-sm" :disabled="loading" @click="resolveDiff(row)">核对确认</button>
                  <button v-if="row.diffType === 'FEE'" class="btn btn-sm"
                          :disabled="loading" @click="ignore(row)">忽略</button>
                </div>
                <span v-else class="small muted">{{ row.handleType || '-' }}</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">没有差异记录</div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const billDate = ref(yesterday())
const billType = ref('ALL')
const loading = ref(false)
const toast = ref('')
const batches = ref([])
const diffs = ref([])
const campuses = ref([])
const campusFilter = ref('')
const selectedBatchId = ref(null)
const statusFilter = ref('')
const summary = ref({ openDiffs: 0 })
const mockEnabled = ref(false)

// 空字符串 = 全部校区；数字为真实校区 ID（机构还没建校区时才用 0 表示未分校区）
const campusParam = () => (campusFilter.value === '' ? undefined : Number(campusFilter.value))

const notify = (text) => {
  toast.value = text
  setTimeout(() => { if (toast.value === text) toast.value = '' }, 2800)
}
const money = (value) => Number(value || 0).toFixed(2)
const latestBatch = computed(() => batches.value[0] || null)
const statusLabel = (status) => ({ OPEN: '未处理', HANDLED: '已处理', IGNORED: '已忽略' }[status] || status)
const billTypeLabel = (type) => ({ ALL: '微信', ALIPAY: '支付宝' }[type] || type)
const diffTag = (type) => ({
  LONG: 'tag-cinnabar', SHORT: 'tag-cinnabar', ONE_SIDE: 'tag-amber',
  AMOUNT: 'tag-cinnabar', FEE: 'tag-plain',
  REFUND_LONG: 'tag-cinnabar', REFUND_SHORT: 'tag-cinnabar', REFUND_AMOUNT: 'tag-cinnabar', REFUND_ONE_SIDE: 'tag-amber'
}[type] || 'tag-plain')

function yesterday() {
  const date = new Date()
  date.setDate(date.getDate() - 1)
  return date.toISOString().slice(0, 10)
}

const loadAll = async () => {
  try {
    const params = campusParam() === undefined ? {} : { campusId: campusParam() }
    const [batchRows, diffRows, summaryData, channels] = await Promise.all([
      api.payReconcileBatches(params),
      api.payReconcileDiffs({ ...params, status: statusFilter.value || undefined }),
      api.payReconcileSummary(params),
      api.payChannels().catch(() => ({}))
    ])
    batches.value = batchRows || []
    diffs.value = diffRows || []
    summary.value = summaryData || { openDiffs: 0 }
    mockEnabled.value = Boolean(channels && channels.mock)
  } catch (e) {
    notify(e.message)
  }
}

const loadCampuses = async () => {
  try {
    const data = await api.campuses()
    campuses.value = data.items || []
  } catch (e) { /* 未配置校区时忽略 */ }
}

const onCampusChange = async () => {
  selectedBatchId.value = null
  await loadAll()
  await loadDiffs()
}

const loadDiffs = async () => {
  try {
    diffs.value = await api.payReconcileDiffs({
      batchId: selectedBatchId.value || undefined,
      status: statusFilter.value || undefined,
      ...(campusParam() === undefined ? {} : { campusId: campusParam() })
    })
  } catch (e) {
    notify(e.message)
  }
}

const runReconcile = async () => {
  if (!billDate.value) {
    notify('请选择账单日期')
    return
  }
  if (campusFilter.value === '') {
    notify('请先选择校区：对账按校区 / 商户分别进行，不能跨校区合并')
    return
  }
  loading.value = true
  try {
    const result = await api.payReconcileRun({
      billDate: billDate.value, billType: billType.value, campusId: Number(campusFilter.value)
    })
    notify(`${result.campusName || '该校区'}对账完成：差异 ${result.diffCount || 0} 笔`)
    selectedBatchId.value = result.id
    await loadAll()
    await loadDiffs()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const viewDiffs = async (row) => {
  selectedBatchId.value = row.id
  await loadDiffs()
}

const rerun = async (row) => {
  loading.value = true
  try {
    await api.payReconcileRerun(row.id)
    notify('已重新对账')
    await loadAll()
    await loadDiffs()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const closeBatch = async (row) => {
  loading.value = true
  try {
    await api.payReconcileClose(row.id)
    notify('批次已关闭')
    await loadAll()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const supplement = async (row) => {
  const orderText = row.orderId ? String(row.orderId) : window.prompt('补单需要关联订单 ID（留空则挂「无主收款」待办）：', '')
  if (orderText === null) return
  const remark = window.prompt('补单备注（可选）：', '对账补单') || ''
  loading.value = true
  try {
    const result = await api.payReconcileSupplement(row.id, {
      orderId: orderText ? Number(orderText) : null,
      remark
    })
    notify(result.handled ? (result.adjustment ? '补单成功，已记入调整期' : '补单成功') : (result.message || '已生成待办'))
    await loadAll()
    await loadDiffs()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const reverse = async (row) => {
  const reason = window.prompt('冲正原因（不少于 5 个字，冲正会回收课时并释放座位）：', '')
  if (reason === null) return
  loading.value = true
  try {
    await api.payReconcileReverse(row.id, { reason })
    notify('已冲正')
    await loadAll()
    await loadDiffs()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const ignore = async (row) => {
  const reason = window.prompt('忽略原因（仅手续费差异允许忽略）：', '')
  if (reason === null) return
  loading.value = true
  try {
    await api.payReconcileIgnore(row.id, { reason })
    notify('已忽略')
    await loadAll()
    await loadDiffs()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const resolveDiff = async (row) => {
  const reason = window.prompt('人工核对确认原因（不少于 3 个字，请先核对渠道与本地流水）：', '')
  if (reason === null) return
  loading.value = true
  try {
    await api.payReconcileResolve(row.id, { reason })
    notify('已标记为已处理')
    await loadAll()
    await loadDiffs()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const confirmRefund = async (row) => {
  const reason = window.prompt('补记退款成功原因（不少于 3 个字，将把本地退款单置为成功并回收权益）：', '')
  if (reason === null) return
  loading.value = true
  try {
    await api.payReconcileConfirmRefund(row.id, { reason })
    notify('已补记退款成功')
    await loadAll()
    await loadDiffs()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const exportCsv = async () => {
  try {
    const blob = await api.payReconcileExport(selectedBatchId.value || undefined, campusParam())
    const url = URL.createObjectURL(new Blob([blob], { type: 'text/csv;charset=utf-8' }))
    const link = document.createElement('a')
    link.href = url
    link.download = `pay-diffs-${billDate.value}.csv`
    link.click()
    URL.revokeObjectURL(url)
  } catch (e) {
    notify(e.message)
  }
}

const mockCompensate = async () => {
  loading.value = true
  try {
    const result = await api.mockCompensate()
    notify(`补偿完成：修复 ${result.compensate?.fixed || 0} 笔，关单 ${result.expired?.closed || 0} 笔`)
    await loadAll()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

// 本地联调用：注入一条微信侧才有的账单行，复现「长款」
const mockInjectLong = async () => {
  const orderId = window.prompt('关联订单 ID（用于补单回填）：', '')
  if (orderId === null) return
  const amount = window.prompt('微信侧金额（元）：', '0.01')
  if (amount === null) return
  loading.value = true
  try {
    const outTradeNo = `MOCKLONG${Date.now()}`
    await api.mockBill({
      billDate: billDate.value,
      outTradeNo,
      amount: Number(amount),
      orderId: orderId ? Number(orderId) : null,
      campusId: campusFilter.value === '' ? 0 : Number(campusFilter.value)
    })
    notify(`已注入长款样例 ${outTradeNo}，请点立即对账`)
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  await loadCampuses()
  await loadAll()
})
</script>
