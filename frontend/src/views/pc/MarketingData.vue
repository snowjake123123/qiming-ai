<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">营销数据</div>
        <div class="page-sub">渠道来源、意向分布与顾问业绩，一眼看清谁引流多、谁转化好</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load">刷新</button>
      </div>
    </div>

    <div class="grid grid-4">
      <div class="metric accent">
        <div class="m-label">线索总数</div>
        <div class="m-value">{{ summary.total || 0 }}<small>条</small></div>
        <div class="m-hint">公海待认领 {{ summary.publicCount || 0 }} 条</div>
      </div>
      <div class="metric">
        <div class="m-label">本月新增</div>
        <div class="m-value">{{ summary.monthNew || 0 }}<small>条</small></div>
        <div class="m-hint">今日待跟进 {{ summary.todayFollow || 0 }} 条</div>
      </div>
      <div class="metric">
        <div class="m-label">已签约</div>
        <div class="m-value">{{ summary.signed || 0 }}<small>人</small></div>
        <div class="m-hint">整体转化率 {{ summary.rate || 0 }}%</div>
      </div>
      <div class="metric">
        <div class="m-label">高意向 A 级</div>
        <div class="m-value">{{ summary.intent?.A || 0 }}<small>条</small></div>
        <div class="m-hint">B 级 {{ summary.intent?.B || 0 }} 条</div>
      </div>
    </div>

    <div class="split" style="margin-top: 14px">
      <div class="stack">
        <div class="card">
          <div class="card-title">渠道转化</div>
          <div class="card-hint">扫码进入的家长自动归因到对应渠道</div>
          <div class="table-wrap" style="margin-top: 10px">
            <table class="table">
              <thead>
                <tr><th>渠道</th><th>校区</th><th>负责人</th><th>扫码</th><th>线索</th><th>成交</th><th>转化率</th></tr>
              </thead>
              <tbody>
                <tr v-for="channel in channels" :key="channel.id">
                  <td>
                    <span class="name">{{ channel.name }}</span>
                    <span class="tag tag-plain" style="margin-left: 6px">{{ channel.code }}</span>
                  </td>
                  <td class="small">{{ channel.campusName || '总部' }}</td>
                  <td class="small">{{ channel.ownerName || '—' }}</td>
                  <td class="mono">{{ channel.scanCount || 0 }}</td>
                  <td class="mono">{{ channel.leadCount }}</td>
                  <td class="mono">{{ channel.signedCount }}</td>
                  <td class="mono">{{ channel.conversion }}%</td>
                </tr>
                <tr v-if="!channels.length">
                  <td colspan="7"><div class="empty"><b>还没有渠道数据</b>先到「渠道活码」建一个专属码</div></td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <div class="card">
          <div class="card-title">意向分布</div>
          <div class="intent-list">
            <div v-for="row in intentRows" :key="row.level" class="intent-row">
              <span class="intent-label">{{ row.level }} 级</span>
              <div class="intent-bar"><i :style="{ width: row.percent + '%', background: row.color }"></i></div>
              <span class="mono small">{{ row.count }}</span>
            </div>
          </div>
          <div class="small muted" style="margin-top: 10px">
            意向分由阶段、通话次数、跟进时效与画像完整度综合计算，每次跟进后自动更新并写入曲线。
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-title">顾问业绩</div>
        <div class="card-hint">按成交数排序，可直接看到引流与转化差距</div>
        <div class="table-wrap" style="margin-top: 10px">
          <table class="table">
            <thead>
              <tr><th>顾问</th><th>线索</th><th>本月新增</th><th>成交</th><th>转化率</th></tr>
            </thead>
            <tbody>
              <tr v-for="(row, index) in leaderboard" :key="row.ownerId">
                <td>
                  <span class="rank" :class="{ top: index < 3 }">{{ index + 1 }}</span>
                  <span class="name">{{ row.ownerName }}</span>
                </td>
                <td class="mono">{{ row.leads }}</td>
                <td class="mono">{{ row.monthNew }}</td>
                <td class="mono">{{ row.signed }}</td>
                <td class="mono">{{ row.rate }}%</td>
              </tr>
              <tr v-if="!leaderboard.length">
                <td colspan="5"><div class="empty"><b>还没有业绩数据</b>线索分配或认领后自动统计</div></td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const toast = ref('')
const summary = ref({})
const channels = ref([])
const leaderboard = ref([])

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const intentRows = computed(() => {
  const intent = summary.value.intent || {}
  const total = ['A', 'B', 'C', 'D'].reduce((sum, level) => sum + (intent[level] || 0), 0)
  const colors = { A: 'var(--cinnabar)', B: 'var(--amber)', C: 'var(--jade)', D: 'var(--line-2)' }
  return ['A', 'B', 'C', 'D'].map((level) => ({
    level,
    count: intent[level] || 0,
    percent: total ? Math.round((intent[level] || 0) * 100 / total) : 0,
    color: colors[level]
  }))
})

const load = async () => {
  try {
    const data = await api.marketingOverview()
    summary.value = data.summary || {}
    channels.value = data.channels || []
    leaderboard.value = data.leaderboard || []
  } catch (e) {
    notify(e.message)
  }
}

onMounted(load)
</script>

<style scoped>
.intent-list { display: flex; flex-direction: column; gap: 10px; margin-top: 12px; }
.intent-row { display: grid; grid-template-columns: 42px 1fr 34px; align-items: center; gap: 10px; }
.intent-label { font-size: 12.5px; color: var(--ink-2); }
.intent-bar { height: 8px; background: var(--c-surface-3); border-radius: 4px; overflow: hidden; }
.intent-bar i { display: block; height: 100%; border-radius: 4px; }
.rank { display: inline-grid; place-items: center; width: 18px; height: 18px; border-radius: var(--r-sm); font-size: 10.5px; background: #F1EEE3; color: var(--ink-2); margin-right: 6px; }
.rank.top { background: var(--amber-soft); color: var(--amber); font-weight: 600; }
</style>
