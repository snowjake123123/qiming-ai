<template>
  <div class="m-page calm-m-renewal">
    <!-- 汇总卡：待跟进作为卡片标题，下面两个数值并列，避免标签夹在两个 0 之间读错 -->
    <div class="overview">
      <div class="overview-head">
        <span>待跟进</span>
        <b class="mono">{{ statusCount.TODO }}</b>
      </div>
      <div class="overview-stats">
        <div><b class="mono">{{ highRisk }}</b><span>高风险</span></div>
        <div><b class="mono">{{ dueSoon }}</b><span>7 天内到期</span></div>
      </div>
    </div>

    <!-- 状态筛选：默认只看待跟进，标记联系后这条会从当前列表移出，避免「点完没变化」 -->
    <div class="status-chips">
      <button v-for="c in chips" :key="c.value" class="chip" :class="{ on: filter === c.value }"
              :aria-pressed="filter === c.value" @click="filter = c.value">
        {{ c.label }}<b>{{ c.count }}</b>
      </button>
    </div>

    <div class="m-sec" style="display: flex; align-items: center">
      <span>续费行动名单</span>
      <span style="flex: 1"></span>
      <button class="btn btn-sm" :disabled="refreshing" @click="refresh">刷新任务</button>
    </div>
    <div class="m-list">
      <button v-for="r in visible" :key="r.id" class="m-row renew-row" @click="open(r)">
        <div class="avatar" :style="{ background: r.avatarColor || 'var(--pine)' }">{{ r.studentName.slice(0, 1) }}</div>
        <div class="meta">
          <b>{{ r.studentName }}
            <span class="tag" :class="statusMeta[r.status]?.tag || 'tag-plain'">{{ statusMeta[r.status]?.label || r.status }}</span>
            <span class="tag" :class="r.riskLevel === 'HIGH' ? 'tag-cinnabar' : r.riskLevel === 'FOCUS' ? 'tag-amber' : 'tag-jade'">{{ r.riskLevel === 'HIGH' ? '高风险' : r.riskLevel === 'FOCUS' ? '关注' : '正常' }}</span>
          </b>
          <span>剩 {{ r.remainingLessons }} 课时 · {{ r.daysLeft }} 天后到期</span>
        </div>
        <Icon name="arrow" :size="16" />
      </button>
      <div v-if="!visible.length" class="empty"><b>{{ emptyText }}</b>切换上方筛选可查看其他状态的续费任务</div>
    </div>

    <Teleport to="body">
      <div v-if="current" class="sheet-mask" @click.self="current = null">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <div class="avatar lg" :style="{ background: current.avatarColor || 'var(--pine)' }">{{ current.studentName.slice(0, 1) }}</div>
            <div>
              <b style="font-size: 17px">{{ current.studentName }}</b>
              <div class="small muted">剩 {{ current.remainingLessons }} 课时 · {{ current.daysLeft }} 天到期</div>
            </div>
            <span class="spacer"></span>
            <a :href="'tel:' + current.parentPhone" class="btn btn-pine btn-sm"><Icon name="phone" :size="14" /> 家长</a>
          </div>

          <div class="row" style="margin-top: 12px">
            <span class="tag" :class="statusMeta[current.status]?.tag || 'tag-plain'">{{ statusMeta[current.status]?.label || current.status }}</span>
          </div>
          <div class="warn-line" style="margin-top: 8px">{{ current.reason }}</div>
          <p class="small muted" style="margin-top: 8px">建议动作：{{ current.suggestion }}</p>

          <div class="m-sec">AI 续费方案</div>
          <button class="btn btn-sm" :disabled="loading" @click="plan">{{ loading ? '生成中…' : planData ? '重新生成' : '生成三档方案' }}</button>

          <div v-if="planData" style="margin-top: 12px">
            <p class="ai-text small">{{ planData.suggestion }}</p>
            <div class="tiers">
              <div v-for="(t, i) in planData.tiers || []" :key="i" class="tier" :class="{ hot: i === 1 }">
                <b>{{ t.name }}</b>
                <div class="mono tier-num">{{ t.lessons }}<small>课时</small></div>
                <p class="small muted">{{ t.desc }}</p>
              </div>
            </div>
            <div class="row" style="margin-top: 12px">
              <span class="tag" :class="planData.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">{{ planData.source === 'MODEL' ? '模型生成' : '基础文案' }}</span>
            </div>
          </div>

          <div class="row" style="margin-top: 16px">
            <button v-if="current.status === 'TODO'" class="btn btn-sm btn-block" @click="mark('CONTACTED')">标记已联系</button>
            <button v-else-if="current.status === 'CONTACTED'" class="btn btn-sm btn-block" disabled>已标记联系</button>
            <button v-else class="btn btn-sm btn-block" disabled>{{ statusMeta[current.status]?.label || '已完成' }}</button>
            <button v-if="current.status !== 'DONE'" class="btn btn-sm btn-pine btn-block" @click="doneOpen = !doneOpen">续费开单</button>
          </div>

          <div v-if="doneOpen" class="renew-form">
            <div class="field">
              <label>续报课时</label>
              <input v-model.number="renewLessons" type="number" class="input" placeholder="例如 40" />
            </div>
            <div class="row">
              <div class="field" style="flex: 1">
                <label>应收金额</label>
                <input v-model.number="renewAmount" type="number" class="input" placeholder="0" />
              </div>
              <div class="field" style="flex: 1">
                <label>实收金额</label>
                <input v-model.number="renewPaid" type="number" class="input" placeholder="0" />
              </div>
            </div>
            <div class="field">
              <label>收款方式</label>
              <select v-model="renewMethod" class="select">
                <option value="WECHAT">微信</option>
                <option value="ALIPAY">支付宝</option>
                <option value="CASH">现金</option>
                <option value="CARD">刷卡</option>
                <option value="TRANSFER">转账</option>
              </select>
            </div>
            <p class="small muted">收清后自动发放课时并完成续费；未收清只生成待收款单，课时等收款到账再发。</p>
            <div class="row">
              <button class="btn btn-sm" @click="doneOpen = false">取消</button>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-pine" :disabled="!renewLessons || renewing" @click="renew">
                {{ renewing ? '开单中…' : '开单并收款' }}
              </button>
            </div>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const items = ref([])
const current = ref(null)
const planData = ref(null)
const loading = ref(false)
const toast = ref('')
const doneOpen = ref(false)
const renewLessons = ref(40)
const renewAmount = ref(0)
const renewPaid = ref(0)
const renewMethod = ref('WECHAT')
const renewing = ref(false)
const refreshing = ref(false)
// 默认只看「待跟进」：标记联系后该条会从当前列表移出，校长能立刻看到变化
const filter = ref('TODO')

const statusMeta = {
  TODO: { label: '待跟进', tag: 'tag-amber' },
  CONTACTED: { label: '已联系', tag: 'tag-jade' },
  DONE: { label: '已完成', tag: 'tag-plain' },
  IGNORED: { label: '已关闭', tag: 'tag-plain' }
}

// 顶部三个数字与筛选条共用同一套状态枚举：待跟进只算 TODO，
// 已联系、已完成、已关闭分别独立统计，IGNORED 不再混进 DONE
const statusCount = computed(() => items.value.reduce((acc, r) => {
  acc[r.status] = (acc[r.status] || 0) + 1
  return acc
}, {}))
const highRisk = computed(() => items.value
  .filter((r) => !['DONE', 'IGNORED'].includes(r.status))
  .filter((r) => r.riskLevel === 'HIGH').length)
const dueSoon = computed(() => items.value
  .filter((r) => !['DONE', 'IGNORED'].includes(r.status))
  .filter((r) => Number(r.daysLeft ?? 999) <= 7).length)

const chips = computed(() => [
  { value: 'TODO', label: '待跟进', count: statusCount.value.TODO || 0 },
  { value: 'CONTACTED', label: '已联系', count: statusCount.value.CONTACTED || 0 },
  { value: 'DONE', label: '已完成', count: statusCount.value.DONE || 0 },
  { value: 'IGNORED', label: '已关闭', count: statusCount.value.IGNORED || 0 }
])

const visible = computed(() => items.value.filter((r) => r.status === filter.value))

const emptyText = computed(() => ({
  TODO: '暂无待跟进的续费任务',
  CONTACTED: '还没有标记联系的记录',
  DONE: '暂无已完成的续费任务',
  IGNORED: '暂无已关闭的续费任务'
}[filter.value] || '暂无续费任务'))

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const load = async () => {
  try {
    items.value = await api.renewals({ status: 'ALL' })
  } catch (e) {
    notify(e.message)
  }
}

const open = (item) => {
  current.value = item
  planData.value = null
  doneOpen.value = false
  renewLessons.value = 40
  renewAmount.value = 0
  renewPaid.value = 0
  renewMethod.value = 'WECHAT'
}

const refresh = async () => {
  refreshing.value = true
  try {
    const data = await api.refreshRenewals()
    notify('已按课时/到期日刷新，新增 ' + (data.renewalCreated ?? 0) + ' 条任务')
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    refreshing.value = false
  }
}

const plan = async () => {
  loading.value = true
  try {
    planData.value = await api.aiRenewalPlan(current.value.id)
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const mark = async (status) => {
  try {
    await api.updateRenewal(current.value.id, { status })
    notify('已标记联系')
    current.value = null
    load()
  } catch (e) {
    notify(e.message)
  }
}

const renew = async () => {
  renewing.value = true
  try {
    const result = await api.renewRenewal(current.value.id, {
      lessons: renewLessons.value,
      amount: renewAmount.value,
      paid: renewPaid.value,
      payMethod: renewMethod.value
    })
    notify(result.activated ? '收款完成，课时已发放' : '已开单，待收款到账后发课时')
    current.value = null
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    renewing.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.overview { display: flex; align-items: center; gap: 12px; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 12px 14px; }
.overview-head { display: flex; flex-direction: column; gap: 2px; padding-right: 12px; border-right: 1px solid var(--line); }
.overview-head span { font-size: 12px; color: var(--ink-3); }
.overview-head b { font-size: 26px; color: var(--pine-deep); line-height: 1.15; }
.overview-stats { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; flex: 1; text-align: center; }
.overview b { display: block; font-size: 21px; color: var(--pine-deep); line-height: 1.2; }
.overview div:first-child b { color: var(--cinnabar); }
.overview span { font-size: 12px; color: var(--ink-3); }
.status-chips { display: flex; gap: 8px; overflow-x: auto; margin-bottom: 8px; }
/* chips 命中区统一 44px，与线索页筛选带一致 */
.status-chips .chip { flex: none; display: inline-flex; align-items: center; justify-content: center; gap: 4px; height: 44px; min-width: 44px; padding: 0 14px; border-radius: 999px; border: 1px solid var(--line); background: var(--card); color: var(--ink-2); font-size: 12.5px; }
.status-chips .chip b { font-family: var(--num); font-size: 12.5px; color: var(--ink-3); }
.status-chips .chip.on { border-color: var(--pine); background: var(--pine); color: var(--on-dark); font-weight: 600; }
.status-chips .chip.on b { color: var(--on-dark); }
.renew-row { width: 100%; text-align: left; border: 1px solid var(--line); }
.renew-row .meta b { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; }
.tiers { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; margin-top: 10px; }
.tier { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 11px; }
.tier.hot { border: 1.5px solid var(--cinnabar); background: #FFF8F4; }
.tier b { font-size: 12.5px; }
.renew-form { margin-top: 10px; border: 1px dashed var(--line-2); border-radius: var(--r-sm); padding: 10px 11px; display: flex; flex-direction: column; gap: 8px; }
.tier-num { font-size: 22px; color: var(--pine-deep); margin: 2px 0; }
.tier-num small { font-size: 10px; color: var(--ink-3); margin-left: 2px; }
</style>
