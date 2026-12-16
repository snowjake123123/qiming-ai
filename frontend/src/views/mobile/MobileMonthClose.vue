<template>
  <div class="m-page">
    <div class="row" style="gap: 8px; margin-bottom: 12px">
      <input v-model="month" type="month" class="input" style="flex: 1" @change="loadPrecheck" />
      <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="loadPrecheck">
        {{ loading ? '加载中…' : '预检' }}
      </button>
    </div>

    <div v-if="precheck" class="m-card">
      <div class="row">
        <b class="small" style="flex: 1">{{ month }} 快照</b>
        <span class="tag" :class="precheck.status === 'LOCKED' ? 'tag-jade' : 'tag-amber'">
          {{ precheck.status === 'LOCKED' ? '已锁定' : '未锁定' }}
        </span>
      </div>
      <div class="row small muted" style="gap: 12px; margin-top: 8px; flex-wrap: wrap">
        <span>毛实收 ￥{{ money(precheck.snapshot?.grossReceived) }}</span>
        <span>退费 ￥{{ money(precheck.snapshot?.refunded) }}</span>
        <span>有效订单 {{ precheck.snapshot?.orderCount || 0 }}</span>
      </div>
      <div class="mono" style="font-size: 24px; font-weight: 700; color: var(--pine-deep); margin-top: 6px">
        ￥{{ money(precheck.snapshot?.netReceived) }}
      </div>
      <div v-if="(precheck.warnings || []).length" class="small" style="margin-top: 8px; color: var(--cinnabar)">
        <div v-for="w in precheck.warnings" :key="w.code">{{ w.message }}（{{ w.count }} 项）</div>
      </div>
      <div v-else class="small muted" style="margin-top: 6px">没有预检警告</div>
    </div>

    <div class="m-sec">月结记录</div>
    <div class="m-list">
      <div v-for="row in rows" :key="row.month" class="m-card">
        <div class="row">
          <b class="small mono" style="flex: 1">{{ row.month }}</b>
          <span class="tag" :class="row.status === 'LOCKED' ? 'tag-jade' : 'tag-plain'">
            {{ row.status === 'LOCKED' ? '已锁定' : '已解锁' }}
          </span>
        </div>
        <div class="row small muted" style="gap: 12px; margin-top: 6px; flex-wrap: wrap">
          <span>毛实收 ￥{{ money(row.grossReceived) }}</span>
          <span>退费 ￥{{ money(row.refunded) }}</span>
          <span>净营收 ￥{{ money(row.netReceived) }}</span>
        </div>
        <div class="small muted" style="margin-top: 4px">
          {{ (row.lockedAt || '').replace('T', ' ').slice(0, 16) || '—' }}
          <template v-if="Number(row.relockCount) > 0"> · 重锁 {{ row.relockCount }} 次</template>
        </div>
      </div>
      <div v-if="!rows.length && !loading" class="empty">还没有月结记录，电脑端锁定后这里只读展示</div>
    </div>

    <div class="small muted" style="margin-top: 14px; line-height: 1.7">
      手机端只做查看：锁定、解锁与日志请在电脑端「月结锁定」操作。
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { api } from '../../api'

const month = ref(new Date().toISOString().slice(0, 7))
const rows = ref([])
const precheck = ref(null)
const loading = ref(false)

const money = (value) => Number(value || 0).toFixed(2)

const loadPrecheck = async () => {
  if (!month.value) return
  loading.value = true
  try {
    precheck.value = await api.monthClosePrecheck(month.value)
  } catch (e) {
    precheck.value = null
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  try {
    rows.value = await api.monthCloseList({})
    if (rows.value.length) month.value = rows.value[rows.value.length - 1].month
  } catch (e) {
    rows.value = []
  }
  await loadPrecheck()
})
</script>
