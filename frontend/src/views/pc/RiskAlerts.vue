<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="row" style="gap: 8px; align-items: center; flex-wrap: wrap">
          <div class="page-title">学员风险预警</div>
          <span v-if="risk.source" class="tag tag-plain">规则分析</span>
        </div>
        <div class="page-sub">按打卡、近 14 天评分、剩余课时与到期时间自动识别，优先处理 P0 学员</div>
      </div>
      <div class="page-actions">
        <router-link to="/pc/dashboard" class="btn btn-sm">← 返回工作台</router-link>
        <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="load">
          <span v-if="loading" class="spin" aria-hidden="true"></span>
          <Icon name="renew" :size="14" /> {{ loading ? '分析中…' : '刷新' }}
        </button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">风险学员</div>
        <div class="m-value">{{ loaded ? totalCount : '—' }}<small>人</small></div>
        <div class="m-hint">存在至少 1 项风险信号</div>
      </div>
      <div class="metric accent">
        <div class="m-label">P0 优先处理</div>
        <div class="m-value">{{ loaded ? risk.p0 || 0 : '—' }}<small>人</small></div>
        <div class="m-hint">多项风险信号叠加</div>
      </div>
      <div class="metric">
        <div class="m-label">P1 需要关注</div>
        <div class="m-value">{{ loaded ? risk.p1 || 0 : '—' }}<small>人</small></div>
        <div class="m-hint">单项风险信号</div>
      </div>
      <div class="metric">
        <div class="m-label">当前筛选</div>
        <div class="m-value">{{ loaded ? filtered.length : '—' }}<small>人</small></div>
        <div class="m-hint">{{ priority === 'ALL' ? '全部风险等级' : priority + ' 风险等级' }}</div>
      </div>
    </div>

    <div v-if="risk.summary" class="info-line" style="margin-bottom: 14px">{{ risk.summary }}</div>

    <div class="row" style="margin-bottom: 14px; gap: 8px; flex-wrap: wrap">
      <div class="chip-tabs">
        <button v-for="tab in priorityTabs" :key="tab.value" :class="{ on: priority === tab.value }"
                @click="priority = tab.value">{{ tab.label }}</button>
      </div>
      <span class="spacer"></span>
      <input v-model.trim="keyword" class="input risk-search" placeholder="搜索学员 / 班级" />
    </div>

    <div v-if="error" class="card">
      <div class="empty">
        <b>风险名单加载失败</b>
        <span>{{ error }}</span>
        <button class="btn btn-sm" style="margin-top: 8px" @click="load">重试</button>
      </div>
    </div>

    <div v-else-if="loading && !allItems.length" class="risk-grid" aria-busy="true">
      <div v-for="n in 6" :key="n" class="card risk-skeleton"></div>
    </div>

    <div v-else-if="!filtered.length" class="card">
      <div class="empty">
        <b>{{ allItems.length ? '没有匹配的风险学员' : '暂无风险学员' }}</b>
        <template v-if="allItems.length">换个关键词或风险等级试试</template>
        <template v-else>当前没有发现明显风险，保持现有跟进节奏即可</template>
      </div>
    </div>

    <div v-else class="risk-grid">
      <div v-for="item in filtered" :key="item.studentId" class="card risk-card"
           :class="{ highlight: Number(route.query.studentId) === Number(item.studentId) }">
        <div class="row" style="flex-wrap: nowrap; gap: 8px">
          <span class="tag" :class="item.priority === 'P0' ? 'tag-cinnabar' : 'tag-amber'">{{ item.priority }}</span>
          <b style="font-size: 15px">{{ item.studentName }}</b>
          <span class="small muted ellipsis">{{ item.className }}</span>
          <span class="spacer"></span>
          <span class="small muted">剩 {{ item.remainingLessons ?? 0 }} 课时</span>
        </div>
        <div class="risk-stats">
          <span>近 14 天均分 <b>{{ item.avgScore ?? 0 }}</b></span>
          <span>最近打卡 <b>{{ item.lastActive || '无' }}</b></span>
          <span v-if="item.daysToExpire >= 0">距到期 <b>{{ item.daysToExpire }} 天</b></span>
        </div>
        <div class="risk-signals">
          <span v-for="(signal, idx) in item.signals || []" :key="idx" class="risk-signal">{{ signal }}</span>
        </div>
        <div class="risk-suggest">
          <div class="small muted" style="margin-bottom: 4px">建议动作</div>
          <ul>
            <li v-for="(suggestion, idx) in item.suggestions || []" :key="idx">{{ suggestion }}</li>
          </ul>
        </div>
        <div class="row">
          <span class="spacer"></span>
          <router-link to="/pc/students" class="btn btn-sm">查看学员档案 →</router-link>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'

const route = useRoute()
const loading = ref(false)
const loaded = ref(false)
const error = ref('')
const risk = ref({ items: [], summary: '', p0: 0, p1: 0, total: 0, source: '' })
const priority = ref('ALL')
const keyword = ref('')

const priorityTabs = [
  { value: 'ALL', label: '全部' },
  { value: 'P0', label: 'P0 优先处理' },
  { value: 'P1', label: 'P1 需要关注' }
]

const allItems = computed(() => Array.isArray(risk.value.items) ? risk.value.items : [])
const totalCount = computed(() => Number(risk.value.total || allItems.value.length || 0))
const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return allItems.value.filter((item) => {
    if (priority.value !== 'ALL' && item.priority !== priority.value) return false
    if (!kw) return true
    return String(item.studentName || '').toLowerCase().includes(kw)
      || String(item.className || '').toLowerCase().includes(kw)
  })
})

const load = async () => {
  if (loading.value) return
  loading.value = true
  error.value = ''
  try {
    risk.value = (await api.aiRiskAlerts()) || { items: [] }
  } catch (e) {
    error.value = e.message || '风险分析暂时不可用，请稍后重试'
  } finally {
    loading.value = false
    loaded.value = true
  }
}

onMounted(load)
</script>

<style scoped>
.risk-search { width: 220px; }
.risk-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.risk-card { display: flex; flex-direction: column; gap: 9px; }
.risk-card.highlight { border-color: var(--pine); box-shadow: 0 0 0 2px var(--pine-soft); }
.risk-skeleton { height: 178px; background: linear-gradient(90deg, #F1EEE3 25%, #FAF7EE 50%, #F1EEE3 75%); background-size: 200% 100%; animation: risk-shimmer 1.2s ease-in-out infinite; }
@keyframes risk-shimmer { from { background-position: 200% 0; } to { background-position: -200% 0; } }
@media (prefers-reduced-motion: reduce) { .risk-skeleton { animation: none; } }
.ellipsis { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.risk-stats { display: flex; flex-wrap: wrap; gap: 12px; font-size: 12px; color: var(--ink-3); }
.risk-stats b { color: var(--ink); font-weight: 600; }
.risk-signals { display: flex; flex-wrap: wrap; gap: 6px; }
.risk-signal { font-size: 11.5px; line-height: 1.5; padding: 2px 8px; border-radius: 999px; background: #FDF3E1; color: #8A5A12; }
.risk-suggest { border-left: 2px solid var(--cinnabar); padding-left: 9px; font-size: 12px; color: var(--ink-2); }
.risk-suggest ul { margin: 0; padding-left: 16px; display: flex; flex-direction: column; gap: 3px; line-height: 1.6; }
@media (max-width: 860px) {
  .risk-grid { grid-template-columns: 1fr; }
  .risk-search { width: 100%; }
}
</style>
