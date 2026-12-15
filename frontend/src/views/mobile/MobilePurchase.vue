<template>
  <div class="m-page">
    <div class="row" style="gap: 8px; margin-bottom: 12px">
      <div class="chip-tabs" style="flex: 1; overflow-x: auto">
        <button v-for="t in tabs" :key="t.value" :class="{ on: status === t.value }" @click="setStatus(t.value)">
          {{ t.label }}
        </button>
      </div>
      <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="load">
        {{ loading ? '加载中…' : '刷新' }}
      </button>
    </div>

    <div v-if="error" class="m-card"><div class="empty">{{ error }}</div></div>

    <div class="m-list">
      <div v-for="row in rows" :key="row.id" class="m-card">
        <div class="row">
          <b class="small" style="flex: 1; min-width: 0">{{ row.supplierName || '未填写供应商' }}</b>
          <span class="tag" :class="statusClass(row.status)">{{ statusLabel(row.status) }}</span>
        </div>
        <div class="row small muted" style="margin-top: 6px; gap: 12px; flex-wrap: wrap">
          <span class="mono">{{ row.orderNo }}</span>
          <span>{{ formatTime(row.createdAt) }}</span>
        </div>
        <div class="row" style="margin-top: 6px">
          <span class="mono" :class="{ muted: isClosed(row.status) }" style="font-weight: 600">
            ￥{{ money(row.totalAmount) }}<span v-if="isClosed(row.status)" class="small">（原金额）</span>
          </span>
          <span class="spacer"></span>
          <!-- 已取消 / 已作废不再展示付款状态，避免「未付款」被误读成还欠款 -->
          <span v-if="!isClosed(row.status)" class="small"
                :style="{ color: row.payStatus === 'PAID' ? 'var(--pine)' : 'var(--cinnabar)' }">
            {{ row.payStatusLabel || '未付款' }}
          </span>
        </div>
      </div>
      <div v-if="!rows.length && !loading && !error" class="empty">还没有采购单，电脑端下单后这里同步查看</div>
    </div>

    <div class="small muted" style="margin-top: 14px; line-height: 1.7">
      手机端只读查看采购进度；新建、入库、付款与作废请在电脑端「采购单」操作。
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { purchaseApi } from '../../api/purchase'

const tabs = [
  { value: '', label: '全部' },
  { value: 'DRAFT', label: '草稿' },
  { value: 'SUBMITTED', label: '已提交' },
  { value: 'RECEIVED', label: '已入库' },
  { value: 'CANCELED', label: '已取消' },
  { value: 'VOIDED', label: '已作废' }
]

const status = ref('')
const loading = ref(false)
const error = ref('')
const rows = ref([])

const money = (value) => Number(value || 0).toFixed(2)

const statusLabel = (value) => ({ DRAFT: '草稿', SUBMITTED: '已提交', RECEIVED: '已入库', CANCELED: '已取消', VOIDED: '已作废' }[value] || value || '')

// 终止状态：没有付款动作，不再展示付款标签
const isClosed = (value) => value === 'CANCELED' || value === 'VOIDED'

const statusClass = (value) => {
  if (value === 'RECEIVED') return 'tag-jade'
  if (value === 'CANCELED' || value === 'VOIDED') return 'tag-plain'
  return 'tag-amber'
}

const pad = (value) => String(value).padStart(2, '0')

const formatTime = (value) => {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return String(value)
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

const setStatus = (value) => {
  status.value = value
  load()
}

const load = async () => {
  loading.value = true
  error.value = ''
  try {
    const res = await purchaseApi.list({ status: status.value || undefined, page: 1, size: 50 })
    rows.value = res?.items || []
  } catch (e) {
    rows.value = []
    error.value = e?.message || '采购单读取失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>
