<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">企微 AI 质检</div>
        <div class="page-sub">
          自动检查顾问与家长的会话：评分、风险词、回复及时性与违规承诺，发现问题可直接生成跟进待办并推荐话术
        </div>
      </div>
      <div class="page-actions">
        <label class="row small" style="gap: 6px">
          <input v-model="useAi" type="checkbox" /> 使用 AI 评分
        </label>
        <button class="btn btn-sm" :disabled="batchLoading" @click="batchCheck">
          {{ batchLoading ? '质检中…' : '一键质检最近会话' }}
        </button>
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <div class="grid grid-4">
      <div class="metric accent">
        <div class="m-label">近 7 天已质检</div>
        <div class="m-value">{{ stats.checked || 0 }}<small>个会话</small></div>
        <div class="m-hint">共执行 {{ stats.totalChecks || 0 }} 次质检</div>
      </div>
      <div class="metric">
        <div class="m-label">平均得分</div>
        <div class="m-value">{{ stats.averageScore || 0 }}<small>分</small></div>
        <div class="m-hint">A {{ stats.grade?.A || 0 }} / B {{ stats.grade?.B || 0 }} / C {{ stats.grade?.C || 0 }} / D {{ stats.grade?.D || 0 }}</div>
      </div>
      <div class="metric">
        <div class="m-label">命中风险词的会话</div>
        <div class="m-value">{{ stats.riskConversations || 0 }}<small>个</small></div>
        <div class="m-hint">优先处理 C / D 级会话</div>
      </div>
      <div class="metric">
        <div class="m-label">待质检会话</div>
        <div class="m-value">{{ unchecked.length }}<small>个</small></div>
        <div class="m-hint">有消息但还没质检过</div>
      </div>
    </div>

    <div class="grid grid-2" style="margin-top: 14px">
      <div class="card">
        <div class="card-title">近 7 天质检得分趋势</div>
        <Chart :option="trendOption" :height="220" />
      </div>
      <div class="card">
        <div class="card-title">高频风险词</div>
        <div class="card-hint">命中后质检自动扣分，可到「风险词」页维护</div>
        <div class="risk-cloud" style="margin-top: 12px">
          <span v-for="item in stats.topRiskWords || []" :key="item.word" class="tag tag-cinnabar">
            {{ item.word }} · {{ item.count }}
          </span>
          <span v-if="!(stats.topRiskWords || []).length" class="small muted">近 7 天没有命中风险词</span>
        </div>
      </div>
    </div>

    <div class="card" style="margin-top: 14px; padding: 0; overflow: hidden">
      <div class="row" style="padding: 12px 16px; border-bottom: 1px solid var(--line)">
        <div class="seg">
          <button :class="{ on: tab === 'list' }" @click="tab = 'list'">会话质检</button>
          <button :class="{ on: tab === 'words' }" @click="tab = 'words'">风险词</button>
        </div>
        <span class="spacer"></span>
        <input v-if="tab === 'list'" v-model.trim="keyword" class="input" style="width: 210px" placeholder="搜索客户 / 最近消息" />
      </div>

      <div v-if="tab === 'list'" class="table-wrap">
        <table class="table">
          <thead>
          <tr>
            <th>客户</th>
            <th>最近消息</th>
            <th>质检得分</th>
            <th>风险词</th>
            <th>问题</th>
            <th>质检时间</th>
            <th style="text-align: right">操作</th>
          </tr>
          </thead>
          <tbody>
          <tr v-for="row in filteredConversations" :key="row.externalUserId + (row.openKfId || '')">
            <td>
              <div class="name">{{ row.nickname || '微信客户' }}</div>
              <div class="small muted">
                {{ row.check ? row.check.source === 'AI' ? 'AI 评分' : '规则评分' : '未质检' }}
                <template v-if="row.unread"> · {{ row.unread }} 条未读</template>
              </div>
            </td>
            <td class="small muted" style="max-width: 260px">
              <div style="overflow: hidden; text-overflow: ellipsis; white-space: nowrap">{{ row.lastMessage || '暂无消息' }}</div>
              <div>{{ formatTime(row.lastMessageTime) }}</div>
            </td>
            <td>
              <template v-if="row.check">
                <b class="mono" :style="{ color: gradeColor(row.check.grade) }">{{ row.check.score }}</b>
                <span class="tag" :class="gradeTag(row.check.grade)" style="margin-left: 6px">{{ row.check.grade }}</span>
              </template>
              <span v-else class="small muted">—</span>
            </td>
            <td>
              <template v-if="row.check && (row.check.riskWords || []).length">
                <span class="tag tag-cinnabar">{{ (row.check.riskWords || []).length }} 个</span>
              </template>
              <span v-else class="small muted">{{ row.check ? '无' : '—' }}</span>
            </td>
            <td class="small muted">
              {{ row.check ? (row.check.issues || []).length + ' 项' : '—' }}
            </td>
            <td class="small muted">{{ row.check ? formatTime(row.check.checkedAt) : '—' }}</td>
            <td style="text-align: right">
              <div class="row" style="gap: 5px; justify-content: flex-end">
                <button class="btn btn-sm btn-primary" :disabled="checkingId === row.externalUserId"
                        @click="check(row)">
                  {{ checkingId === row.externalUserId ? '质检中…' : (row.check ? '重新质检' : '立即质检') }}
                </button>
                <button v-if="row.check" class="btn btn-sm" @click="openDetail(row.check)">详情</button>
              </div>
            </td>
          </tr>
          <tr v-if="!filteredConversations.length">
            <td colspan="7"><div class="empty">{{ emptyText }}</div></td>
          </tr>
          </tbody>
        </table>
      </div>

      <div v-else>
        <div class="card pad-sm" style="margin: 12px 16px 0; border: 1px dashed var(--line)">
          <div class="row" style="gap: 8px; flex-wrap: wrap">
            <input v-model.trim="wordForm.word" class="input" style="width: 160px" placeholder="风险词，如 保证提分" />
            <select v-model="wordForm.category" class="select" style="width: 130px">
              <option value="VIOLATION">违规承诺</option>
              <option value="COMPLAINT">投诉维权</option>
              <option value="PRICE">价格敏感</option>
              <option value="OBJECTION">异议</option>
              <option value="OTHER">其他</option>
            </select>
            <select v-model="wordForm.level" class="select" style="width: 100px">
              <option value="HIGH">高</option>
              <option value="MEDIUM">中</option>
              <option value="LOW">低</option>
            </select>
            <select v-model="wordForm.action" class="select" style="width: 110px">
              <option value="WARN">提醒</option>
              <option value="BLOCK">禁止发送</option>
            </select>
            <button class="btn btn-sm btn-primary" @click="addWord">添加</button>
            <span class="small muted">命中高风险词每个扣 15 分，中 8 分，低 4 分</span>
          </div>
        </div>
        <div class="table-wrap">
          <table class="table">
            <thead>
            <tr>
              <th>风险词</th>
              <th>分类</th>
              <th>等级</th>
              <th>处理</th>
              <th>状态</th>
              <th style="text-align: right">操作</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="word in riskWords" :key="word.id">
              <td><b>{{ word.word }}</b></td>
              <td class="small">{{ categoryLabel(word.category) }}</td>
              <td><span class="tag" :class="levelTag(word.level)">{{ levelLabel(word.level) }}</span></td>
              <td class="small">{{ word.action === 'BLOCK' ? '禁止发送' : '提醒' }}</td>
              <td>
                <button class="tag" :class="word.enabled ? 'tag-jade' : 'tag-plain'" @click="toggleWord(word)">
                  {{ word.enabled ? '已启用' : '已停用' }}
                </button>
              </td>
              <td style="text-align: right">
                <button class="btn btn-sm btn-ghost" @click="removeWord(word)">删除</button>
              </td>
            </tr>
            <tr v-if="!riskWords.length"><td colspan="6"><div class="empty">还没有配置风险词</div></td></tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <Drawer :open="detailOpen" title="质检详情" @close="detailOpen = false">
      <div v-if="detail" class="stack">
        <div class="row">
          <div>
            <b style="font-size: 16px">{{ detail.nickname || '微信客户' }}</b>
            <div class="small muted">质检时间 {{ formatTime(detail.checkedAt) }} · {{ detail.source === 'AI' ? 'AI 评分' : '规则评分' }}</div>
          </div>
          <span class="spacer"></span>
          <b class="mono" style="font-size: 30px" :style="{ color: gradeColor(detail.grade) }">{{ detail.score }}</b>
          <span class="tag" :class="gradeTag(detail.grade)">{{ detail.grade }}</span>
        </div>

        <div class="info-line">{{ detail.summary || '暂无摘要' }}</div>

        <div v-if="(detail.riskWords || []).length">
          <div class="card-title">命中风险词</div>
          <div class="row" style="gap: 6px; flex-wrap: wrap; margin-top: 8px">
            <span v-for="risk in detail.riskWords" :key="risk.word" class="tag tag-cinnabar">
              {{ risk.word }} · {{ levelLabel(risk.level) }} × {{ risk.count }}
            </span>
          </div>
        </div>

        <div v-if="(detail.issues || []).length">
          <div class="card-title">问题</div>
          <div v-for="(issue, index) in detail.issues" :key="index" class="todo-line">
            <span class="tag tag-amber">问题 {{ index + 1 }}</span>
            <span>{{ issue }}</span>
          </div>
        </div>

        <div v-if="(detail.suggestions || []).length">
          <div class="card-title">改进建议</div>
          <div v-for="(suggestion, index) in detail.suggestions" :key="index" class="todo-line">
            <span class="tag tag-jade">建议 {{ index + 1 }}</span>
            <span>{{ suggestion }}</span>
          </div>
        </div>

        <div v-if="detail.nextAction" class="info-line">
          <b>下一步：</b>{{ detail.nextAction }}
        </div>

        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <button class="btn btn-primary btn-sm" :disabled="savingTodo" @click="createTodo">
            {{ savingTodo ? '生成中…' : '生成跟进待办' }}
          </button>
          <button class="btn btn-sm" :disabled="suggestLoading" @click="recommend">
            {{ suggestLoading ? '生成中…' : 'AI 生成推荐话术' }}
          </button>
          <span v-if="detail.todoAssigneeName" class="small muted">
            待办指派给：{{ detail.todoAssigneeName }}（{{ detail.todoAssigneeReason || '负责人' }}）
          </span>
        </div>

        <div v-if="todoResult" class="info-line">
          已生成跟进待办，负责人：<b>{{ todoResult.assigneeName || '未分配' }}</b>
          <template v-if="todoResult.assigneeReason">（{{ todoResult.assigneeReason }}）</template>
          ，可在「待办」里处理。
        </div>

        <div v-if="scripts.length" class="stack" style="gap: 8px">
          <div class="row">
            <div class="card-title" style="margin: 0">AI 推荐话术</div>
            <span v-if="suggestSource" class="tag" :class="suggestSource === 'MODEL' ? 'tag-jade' : 'tag-plain'">
              {{ suggestSource === 'MODEL' ? '模型生成' : '规则生成' }}
            </span>
          </div>
          <div v-for="(script, index) in scripts" :key="script.id || index" class="script-card">
            <div class="row">
              <b class="small">{{ script.title }}</b>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-ghost" @click="copyScript(script)">复制</button>
            </div>
            <div class="small" style="white-space: pre-wrap; margin-top: 4px">{{ script.content }}</div>
          </div>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Chart from '../../components/Chart.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import { cssColor } from '../../theme'

const auth = useAuthStore()

const loading = ref(false)
const batchLoading = ref(false)
const checkingId = ref('')
const tab = ref('list')
const keyword = ref('')
const useAi = ref(true)
const stats = ref({})
const conversations = ref([])
const checks = ref([])
const riskWords = ref([])
const detailOpen = ref(false)
const detail = ref(null)
const scripts = ref([])
const suggestLoading = ref(false)
const suggestSource = ref('')
const todoResult = ref(null)
const savingTodo = ref(false)
const toast = ref('')
const wordForm = reactive({ word: '', category: 'VIOLATION', level: 'HIGH', action: 'WARN' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}
// 图表容器的 ResizeObserver 在布局收敛过程中产生的循环告警属于浏览器误报，
// 页面级忽略该条告警，避免控制台报错，同时不影响图表本身的重绘逻辑
const ignoreResizeLoop = (event) => {
  if (String(event?.message || '').includes('ResizeObserver loop')) {
    event.preventDefault()
    event.stopImmediatePropagation()
  }
}
const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '—')
const gradeColor = (grade) => ({ A: cssColor('--jade'), B: cssColor('--pine'), C: cssColor('--amber'), D: cssColor('--cinnabar') }[grade] || cssColor('--ink-2'))
const gradeTag = (grade) => ({ A: 'tag-jade', B: 'tag', C: 'tag-amber', D: 'tag-cinnabar' }[grade] || 'tag-plain')
const levelLabel = (level) => ({ HIGH: '高', MEDIUM: '中', LOW: '低' }[level] || level)
const levelTag = (level) => ({ HIGH: 'tag-cinnabar', MEDIUM: 'tag-amber', LOW: 'tag-plain' }[level] || 'tag-plain')
const categoryLabel = (category) => ({
  VIOLATION: '违规承诺', COMPLAINT: '投诉维权', PRICE: '价格敏感', OBJECTION: '异议', OTHER: '其他'
}[category] || category)

const checkByUser = computed(() => {
  const map = {}
  checks.value.forEach((item) => {
    const key = item.externalUserId || ''
    if (!map[key]) map[key] = item
  })
  return map
})

const merged = computed(() => conversations.value.map((conversation) => ({
  ...conversation,
  check: checkByUser.value[conversation.externalUserId] || null
})))

const unchecked = computed(() => merged.value.filter((row) => !row.check))

// 招生顾问只看到自己负责的客户，空列表并不代表没接入企微，提示要区分开
const emptyText = computed(() => (auth.user?.role === 'SALES'
  ? '暂无可质检会话（仅显示你负责的客户）'
  : '还没有微信客服会话，先在「微信客服会话」页接入企业微信'))

const filteredConversations = computed(() => {
  const key = keyword.value.trim().toLowerCase()
  if (!key) return merged.value
  return merged.value.filter((row) => [row.nickname, row.lastMessage]
    .some((value) => String(value || '').toLowerCase().includes(key)))
})

const trendOption = computed(() => ({
  grid: { left: 36, right: 16, top: 20, bottom: 26 },
  tooltip: { trigger: 'axis' },
  xAxis: {
    type: 'category',
    data: (stats.value.trend?.labels || []).map((item) => item.label),
    axisLine: { lineStyle: { color: '#D8D2C0' } },
    axisLabel: { color: '#7A7A6E', fontSize: 11 }
  },
  yAxis: {
    type: 'value', min: 0, max: 100,
    splitLine: { lineStyle: { color: '#EDE7D8' } },
    axisLabel: { color: '#7A7A6E', fontSize: 11 }
  },
  series: [{
    type: 'line', smooth: true,
    data: stats.value.trend?.values || [],
    symbolSize: 6,
    lineStyle: { color: cssColor('--pine-hover'), width: 2 },
    itemStyle: { color: '#C25B3F' },
    areaStyle: {
      color: {
        type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
        colorStops: [{ offset: 0, color: 'rgba(30,99,89,.22)' }, { offset: 1, color: 'rgba(30,99,89,0)' }]
      }
    }
  }]
}))

const load = async () => {
  loading.value = true
  try {
    const [statsData, checkData, wordData, conversationData] = await Promise.all([
      api.qualityStats(), api.qualityList(), api.riskWords(), api.wecomConversations()
    ])
    stats.value = statsData || {}
    checks.value = checkData || []
    riskWords.value = wordData || []
    conversations.value = conversationData || []
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const check = async (row) => {
  checkingId.value = row.externalUserId
  try {
    const result = await api.qualityCheck({
      externalUserId: row.externalUserId, openKfId: row.openKfId, useAi: useAi.value
    })
    notify(`质检完成：${result.score} 分（${result.grade}）`)
    await load()
    openDetail(result)
  } catch (e) {
    notify(e.message)
  } finally {
    checkingId.value = ''
  }
}

const batchCheck = async () => {
  batchLoading.value = true
  try {
    const result = await api.qualityBatchCheck({ limit: 5, useAi: useAi.value })
    if (!result.checkedCount && result.message) {
      notify(result.message)
    } else {
      notify(`已质检 ${result.checkedCount} 个会话${result.skippedRecent ? `，${result.skippedRecent} 个 24 小时内已质检已跳过` : ''}`)
    }
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    batchLoading.value = false
  }
}

const openDetail = async (row) => {
  detail.value = row
  scripts.value = []
  suggestSource.value = ''
  todoResult.value = null
  detailOpen.value = true
  if (row?.id) {
    try {
      detail.value = await api.qualityDetail(row.id)
    } catch (e) {
      /* 详情加载失败时保留列表行数据 */
    }
  }
}

const createTodo = async () => {
  if (!detail.value) return
  savingTodo.value = true
  todoResult.value = null
  try {
    const result = await api.qualityTodo(detail.value.id)
    todoResult.value = result || { created: true }
    const who = result?.assigneeName ? `，负责人：${result.assigneeName}（${result.assigneeReason || '负责人'}）` : ''
    notify(`已生成跟进待办${who}`)
  } catch (e) {
    notify(e.message)
  } finally {
    savingTodo.value = false
  }
}

const recommend = async () => {
  if (!detail.value?.id) return
  suggestLoading.value = true
  scripts.value = []
  suggestSource.value = ''
  try {
    const result = await api.qualitySuggestReplies(detail.value.id)
    scripts.value = result?.items || []
    suggestSource.value = result?.source || ''
    if (!scripts.value.length) notify('暂未生成推荐话术，请稍后重试')
  } catch (e) {
    notify(e.message)
  } finally {
    suggestLoading.value = false
  }
}

const copyScript = async (script) => {
  try {
    await navigator.clipboard.writeText(script.content)
    if (script.id) await api.useScript(script.id)
    notify('话术已复制')
  } catch (e) {
    notify('复制失败，请手动选择文本复制')
  }
}

const addWord = async () => {
  if (!wordForm.word) {
    notify('请填写风险词')
    return
  }
  try {
    await api.saveRiskWord({ ...wordForm })
    wordForm.word = ''
    notify('风险词已添加')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const toggleWord = async (word) => {
  try {
    await api.saveRiskWord({ id: word.id, word: word.word, category: word.category, level: word.level,
      action: word.action, enabled: !word.enabled })
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const removeWord = async (word) => {
  try {
    await api.deleteRiskWord(word.id)
    notify('已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(() => {
  window.addEventListener('error', ignoreResizeLoop)
  load()
})

onBeforeUnmount(() => {
  window.removeEventListener('error', ignoreResizeLoop)
})
</script>

<style scoped>
.grid-2 { display: grid; grid-template-columns: 1.2fr 1fr; gap: 14px; }
.risk-cloud { display: flex; flex-wrap: wrap; gap: 7px; }
.todo-line { display: flex; align-items: flex-start; gap: 8px; padding: 7px 0; border-bottom: 1px dashed var(--line); line-height: 1.6; }
.todo-line:last-child { border-bottom: none; }
.script-card { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; background: #fff; }
@media (max-width: 1100px) { .grid-2 { grid-template-columns: 1fr; } }
</style>
