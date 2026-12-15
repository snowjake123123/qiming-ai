<template>
  <div class="m-page">
    <div class="row" style="gap: 8px; margin-bottom: 12px">
      <input v-model="month" type="month" class="input" style="flex: 1" @change="load" />
      <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="load">
        {{ loading ? '加载中…' : '刷新' }}
      </button>
    </div>

    <div class="m-card">
      <div class="small muted">{{ isTeacher ? '我的应发合计（已确认 / 已发放）' : '应发合计' }}</div>
      <div class="mono" style="font-size: 26px; font-weight: 700; color: var(--pine-deep)">
        ￥{{ money(data.summary?.totalAmount) }}
      </div>
      <div class="row small muted" style="gap: 14px; margin-top: 6px; flex-wrap: wrap">
        <span v-if="!isTeacher">计酬老师 {{ data.summary?.teacherCount || 0 }} 位</span>
        <span>已确认 {{ data.summary?.confirmedCount || 0 }}</span>
        <span>待复核 {{ data.summary?.pendingReviewCount || 0 }}</span>
        <span>课消 {{ data.summary?.consumedCount || 0 }} 节</span>
      </div>
    </div>

    <div class="m-sec">{{ isTeacher ? '我的工资条' : '老师明细' }}</div>
    <div class="m-list">
      <div v-for="row in items" :key="row.id" class="m-card">
        <div class="row">
          <b class="small" style="flex: 1; min-width: 0">{{ row.teacherName }}</b>
          <span class="tag" :class="statusTone(row.status)">{{ row.statusLabel }}</span>
        </div>
        <div class="row small muted" style="margin-top: 6px; gap: 12px; flex-wrap: wrap">
          <span>{{ row.lessonTypeLabel || '班级课' }}</span>
          <span>课时 {{ row.lessonCount || 0 }}</span>
          <span>课消 {{ row.consumedCount || 0 }}</span>
          <span>到课 {{ row.attendanceCount || 0 }}</span>
          <span>{{ row.ruleTypeLabel || '' }} · ￥{{ money(row.unitPrice) }}/单位</span>
        </div>
        <div class="mono" style="margin-top: 6px; font-weight: 600">￥{{ money(row.amount) }}</div>
        <div v-if="row.version > 1" class="small muted">v{{ row.version }}{{ Number(row.amount) < 0 ? ' · 冲正' : (row.supplement ? ' · 补发' : '') }}</div>
      </div>
      <div v-if="!items.length && !loading" class="empty">{{ isTeacher ? '暂无已确认 / 已发放的工资条' : '本月还没有课酬记录，电脑端生成后这里会自动同步' }}</div>
    </div>

    <div class="small muted" style="margin-top: 14px; line-height: 1.7">
      手机端用于随时核对金额与状态；生成、确认与撤回仍在电脑端「教师课酬」操作。
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { payrollApi } from '../../api/payroll'
import { useAuthStore } from '../../stores/auth'

const auth = useAuthStore()
const isTeacher = auth.user?.role === 'TEACHER'
const month = ref(new Date().toISOString().slice(0, 7))
const loading = ref(false)
const data = ref({})
const items = ref([])

const money = (value) => {
  const num = Number(value || 0)
  return num.toFixed(2)
}

const statusTone = (status) => (status === 'PAID' ? 'tag-jade'
  : status === 'CONFIRMED' ? 'tag-amber' : 'tag-plain')

const load = async () => {
  loading.value = true
  try {
    if (isTeacher) {
      // 老师只看本人 CONFIRMED / PAID：后端 /payroll/me 已按登录人过滤
      const res = await payrollApi.mine(month.value)
      items.value = res?.items || []
      data.value = {
        summary: {
          totalAmount: res?.total || 0,
          confirmedCount: items.value.length,
          pendingReviewCount: 0,
          consumedCount: items.value.reduce((sum, row) => sum + Number(row.consumedCount || 0), 0)
        }
      }
      return
    }
    const res = await payrollApi.list(month.value)
    data.value = res || {}
    items.value = res?.items || []
  } catch (e) {
    data.value = {}
    items.value = []
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>
