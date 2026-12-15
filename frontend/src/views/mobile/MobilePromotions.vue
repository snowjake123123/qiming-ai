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
      <div v-for="row in items" :key="row.id" class="m-card">
        <div class="row">
          <b class="small" style="flex: 1; min-width: 0">{{ row.name }}</b>
          <span class="tag" :class="tagClass(row.status)">{{ row.statusLabel || row.status }}</span>
        </div>
        <div class="small muted" style="margin-top: 6px">{{ row.ruleText || row.typeLabel || '' }}</div>
        <div class="row small muted" style="margin-top: 6px; gap: 14px; flex-wrap: wrap">
          <span>{{ row.typeLabel || '' }}</span>
          <span>已用 {{ row.usedCount || 0 }} 次</span>
          <span v-if="row.startDate || row.endDate">{{ row.startDate || '—' }} 至 {{ row.endDate || '—' }}</span>
        </div>
      </div>
      <div v-if="!items.length && !loading && !error" class="empty">还没有优惠方案，电脑端创建审批后这里同步查看</div>
    </div>

    <div class="small muted" style="margin-top: 14px; line-height: 1.7">
      手机端用于查看方案规则与使用情况；新建、审批、停用请在电脑端「优惠方案」操作。
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { promotionApi } from '../../api/promotion'

const tabs = [
  { value: 'ALL', label: '全部' },
  { value: 'APPROVED', label: '生效中' },
  { value: 'PENDING', label: '待审批' },
  { value: 'EXPIRED', label: '已过期' }
]

const status = ref('ALL')
const loading = ref(false)
const error = ref('')
const items = ref([])

const tagClass = (value) => {
  if (value === 'APPROVED') return 'tag-jade'
  if (value === 'PENDING') return 'tag-amber'
  return 'tag-plain'
}

const setStatus = (value) => {
  status.value = value
  load()
}

const load = async () => {
  loading.value = true
  error.value = ''
  try {
    const res = await promotionApi.list({ status: status.value })
    items.value = res?.items || []
  } catch (e) {
    items.value = []
    error.value = e?.message || '优惠方案读取失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>
