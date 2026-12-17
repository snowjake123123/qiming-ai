<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">续费管理</div>
        <div class="page-sub">续费开单 → 收款到账自动发课时 → 续费任务自动完成</div>
      </div>
      <div class="page-actions">
        <button v-if="isBoss" class="btn btn-sm" :disabled="refreshing" @click="refresh">
          <Icon name="renew" :size="14" /> {{ refreshing ? '刷新中…' : '刷新续费任务' }}
        </button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="收费模块" />

    <div class="stat-row">
      <div class="card stat"><span class="small muted">待跟进</span><b class="mono">{{ counts.todo }}</b></div>
      <div class="card stat"><span class="small muted">高风险</span><b class="mono danger">{{ counts.high }}</b></div>
      <div class="card stat"><span class="small muted">已联系</span><b class="mono">{{ counts.contacted }}</b></div>
      <div class="card stat"><span class="small muted">已完成</span><b class="mono">{{ counts.done }}</b></div>
    </div>

    <div class="source-note">
      <b>续费名单怎么来的</b>
      <span>
        系统每天 03:20 与手动刷新时扫描在读学员：剩余课时 ≤2 或 7 天内到期 → 高风险；≤5 或 30 天内到期 → 关注。
        续费收款到账后课时恢复，任务自动关闭；学员流失或结业也会自动关闭，不再占用名单。
      </span>
    </div>

    <div class="card">
      <div class="row" style="margin-bottom: 12px; flex-wrap: wrap">
        <button v-for="t in tabs" :key="t.value" class="btn btn-sm" :class="tab === t.value ? 'btn-pine' : 'btn-ghost'"
                @click="tab = t.value">{{ t.label }}</button>
        <span class="spacer"></span>
        <span class="small muted">共 {{ filtered.length }} 条</span>
      </div>
      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr><th>学员</th><th>风险</th><th>剩余课时</th><th>到期</th><th>续费原因</th><th>状态</th><th>订单</th><th></th></tr>
          </thead>
          <tbody>
            <tr v-for="r in filtered" :key="r.id">
              <td>
                <b>{{ r.studentName }}</b>
                <div class="small muted">{{ r.parentPhone || '—' }}</div>
              </td>
              <td><span class="tag" :class="r.riskLevel === 'HIGH' ? 'tag-cinnabar' : r.riskLevel === 'FOCUS' ? 'tag-amber' : 'tag-jade'">{{ r.riskLevel === 'HIGH' ? '高风险' : r.riskLevel === 'FOCUS' ? '关注' : '正常' }}</span></td>
              <td class="mono">{{ r.remainingLessons }}</td>
              <td>
                <span :class="{ danger: r.daysLeft <= 7 }">{{ r.daysLeft }} 天</span>
                <div class="small muted">{{ r.dueDate || '—' }}</div>
              </td>
              <td class="reason">{{ r.reason }}</td>
              <td><span class="tag" :class="statusTone(r.status)">{{ statusLabel(r.status) }}</span></td>
              <td>
                <template v-if="r.orderId">
                  <span class="small mono">{{ r.orderNo }}</span>
                  <div class="small muted" :style="{ color: Number(r.orderUnpaid) > 0 ? 'var(--cinnabar)' : 'var(--pine)' }">
                    {{ Number(r.orderUnpaid) > 0 ? '待收 ' + money(r.orderUnpaid) : '已收清' }}
                  </div>
                </template>
                <span v-else class="small muted">未开单</span>
              </td>
              <td class="actions">
                <button class="btn btn-sm" @click="openPlan(r)">AI 方案</button>
                <button v-if="isBoss" class="btn btn-sm" :disabled="r.status === 'DONE'" @click="openRenew(r)">续费开单</button>
                <button v-if="r.status === 'TODO'" class="btn btn-sm btn-ghost" @click="markContacted(r)">标记已联系</button>
                <button v-if="['TODO', 'CONTACTED'].includes(r.status)" class="btn btn-sm btn-ghost"
                        @click="closeTask(r)">关闭任务</button>
                <button v-if="r.status === 'IGNORED'" class="btn btn-sm btn-ghost"
                        @click="reopenTask(r)">重新打开</button>
              </td>
            </tr>
            <tr v-if="!filtered.length"><td colspan="8"><div class="empty">当前没有续费任务</div></td></tr>
          </tbody>
        </table>
      </div>
    </div>

    <Drawer :open="renewOpen" :title="'续费开单 · ' + (renewTarget?.studentName || '')" @close="renewOpen = false">
      <div class="stack">
        <div class="card flat pad-sm">
          <div class="small muted">剩余 {{ renewTarget?.remainingLessons }} 课时 · {{ renewTarget?.daysLeft }} 天后到期</div>
          <p class="small" style="margin-top: 6px">{{ renewTarget?.reason }}</p>
        </div>
        <div class="field-row">
          <div class="field">
            <label>课程</label>
            <select v-model="form.courseId" class="select" @change="applyCourse">
              <option :value="null">按学员所在班级</option>
              <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>续报课时</label>
            <input v-model.number="form.lessons" type="number" min="1" class="input" />
          </div>
        </div>
        <div class="field-row">
          <div class="field"><label>应收金额</label><input v-model.number="form.amount" type="number" min="0" class="input" /></div>
          <div class="field"><label>优惠金额</label><input v-model.number="form.discount" type="number" min="0" class="input" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>本次实收</label><input v-model.number="form.paid" type="number" min="0" class="input" /></div>
          <div class="field">
            <label>收款方式</label>
            <select v-model="form.payMethod" class="select">
              <option value="WECHAT">微信</option><option value="ALIPAY">支付宝</option>
              <option value="CASH">现金</option><option value="CARD">刷卡</option><option value="TRANSFER">转账</option>
            </select>
          </div>
        </div>
        <div class="info-line">
          实收 ≥ 应收时立即发课时并完成续费；未收清只生成待收款单，课时等收款到账再发放。
        </div>
        <div class="row">
          <span class="small muted">应收净额 {{ money(netAmount) }}</span>
          <span class="spacer"></span>
          <button class="btn" @click="renewOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="saving || !form.lessons" @click="submitRenew">
            {{ saving ? '开单中…' : '开单并收款' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="!!closeTarget" :title="'关闭续费任务 · ' + (closeTarget?.studentName || '')" @close="closeTarget = null">
      <div class="stack">
        <label class="field">
          <span>关闭原因</span>
          <textarea v-model.trim="closeReason" class="input" rows="3"
                    placeholder="如：家长已明确不再续费 / 已转班"></textarea>
        </label>
        <div class="row">
          <span class="small muted">关闭后可在「已关闭」页签查看并重新打开</span>
          <span class="spacer"></span>
          <button class="btn" @click="closeTarget = null">取消</button>
          <button class="btn btn-primary" :disabled="!closeReason" @click="confirmClose">确认关闭</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="planOpen" title="AI 续费方案" @close="planOpen = false">
      <div v-if="planLoading" class="empty">正在生成…</div>
      <div v-else-if="plan" class="stack">
        <p class="ai-text small">{{ plan.suggestion }}</p>
        <div class="tiers">
          <div v-for="(t, i) in plan.tiers || []" :key="i" class="tier" :class="{ hot: i === 1 }">
            <b>{{ t.name }}</b>
            <div class="mono tier-num">{{ t.lessons }}<small>课时</small></div>
            <p class="small muted">{{ t.desc }}</p>
            <button class="btn btn-sm" style="margin-top: 8px" @click="useTier(t)">用这档开单</button>
          </div>
        </div>
        <div class="row">
          <span class="tag" :class="plan.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">{{ plan.source === 'MODEL' ? '模型生成' : '基础文案' }}</span>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

const moduleTabs = [
  { label: '收费与课时', to: '/pc/orders' },
  { label: '续费管理', to: '/pc/renewals' }
]

const auth = useAuthStore()
const isBoss = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const tabs = [
  { value: 'TODO', label: '待跟进' },
  { value: 'CONTACTED', label: '已联系' },
  { value: 'DONE', label: '已完成' },
  { value: 'IGNORED', label: '已关闭' },
  { value: 'ALL', label: '全部' }
]
const tab = ref('TODO')
const items = ref([])
const courses = ref([])
const toast = ref('')
const refreshing = ref(false)
const saving = ref(false)
const renewOpen = ref(false)
const renewTarget = ref(null)
const form = reactive({ courseId: null, lessons: 40, amount: 0, discount: 0, paid: 0, payMethod: 'WECHAT' })
const planOpen = ref(false)
const plan = ref(null)
const planLoading = ref(false)
const planTarget = ref(null)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const counts = computed(() => ({
  todo: items.value.filter((r) => r.status === 'TODO').length,
  contacted: items.value.filter((r) => r.status === 'CONTACTED').length,
  done: items.value.filter((r) => r.status === 'DONE').length,
  high: items.value.filter((r) => r.riskLevel === 'HIGH' && !['DONE', 'IGNORED'].includes(r.status)).length
}))

const filtered = computed(() => tab.value === 'ALL'
  ? items.value : items.value.filter((r) => r.status === tab.value))

const netAmount = computed(() => Math.max(0,
  (Number(form.amount) || 0) - (Number(form.discount) || 0)))

const money = (v) => '¥' + (Number(v) || 0).toFixed(2)
const statusLabel = (s) => ({ TODO: '待跟进', CONTACTED: '已联系', DONE: '已完成', IGNORED: '已关闭' }[s] || s)
const statusTone = (s) => ({ TODO: 'tag-amber', CONTACTED: 'tag-plain', DONE: 'tag-jade', IGNORED: 'tag-plain' }[s] || 'tag-plain')

const load = async () => {
  try {
    items.value = await api.renewals({ status: 'ALL' })
  } catch (e) {
    notify(e.message)
  }
}

const refresh = async () => {
  refreshing.value = true
  try {
    const result = await api.refreshRenewals()
    notify('已刷新，新增 ' + (result.renewalCreated ?? 0) + ' 条续费任务')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    refreshing.value = false
  }
}

const markContacted = async (row) => {
  try {
    await api.updateRenewal(row.id, { status: 'CONTACTED' })
    notify('已标记联系')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

// 关闭续费任务改成页面内表单：原因必填，便于留痕与自动化回归
const closeTarget = ref(null)
const closeReason = ref('')

const closeTask = (row) => {
  closeTarget.value = row
  closeReason.value = ''
}

const confirmClose = async () => {
  if (!closeTarget.value || !closeReason.value) {
    notify('请填写关闭原因')
    return
  }
  try {
    await api.ignoreRenewal(closeTarget.value.id, closeReason.value)
    notify('续费任务已关闭，可在「已关闭」页签查看')
    closeTarget.value = null
    await load()
  } catch (e) {
    notify(e.message)
  }
}

// 已关闭任务重新打开：状态回到待跟进，统计卡片会同步恢复
const reopenTask = async (row) => {
  try {
    await api.updateRenewal(row.id, { status: 'TODO' })
    notify('续费任务已重新打开')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const applyCourse = () => {  const course = courses.value.find((c) => c.id === form.courseId)
  if (course && course.totalLessons) {
    form.lessons = course.totalLessons
  }
}

const openRenew = (row) => {
  renewTarget.value = row
  Object.assign(form, { courseId: null, lessons: 40, amount: 0, discount: 0, paid: 0, payMethod: 'WECHAT' })
  planOpen.value = false
  renewOpen.value = true
}

const useTier = (tier) => {
  form.lessons = tier.lessons || form.lessons
  planOpen.value = false
  renewOpen.value = true
}

const submitRenew = async () => {
  saving.value = true
  try {
    const result = await api.renewRenewal(renewTarget.value.id, { ...form })
    notify(result.activated ? '已收款，课时已发放，续费任务已完成' : '已开单，待收款到账后自动发课时')
    renewOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openPlan = async (row) => {
  planTarget.value = row
  planOpen.value = true
  plan.value = null
  planLoading.value = true
  try {
    plan.value = await api.aiRenewalPlan(row.id)
  } catch (e) {
    notify(e.message)
    planOpen.value = false
  } finally {
    planLoading.value = false
  }
}

onMounted(async () => {
  await load()
  try {
    courses.value = await api.courses()
  } catch (e) { /* 无课程权限时忽略 */ }
})
</script>

<style scoped>
.stat-row { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin: 14px 0; }
.stat { padding: 12px 14px; }
.stat b { display: block; font-size: 24px; color: var(--pine-deep); margin-top: 2px; }
.danger { color: var(--cinnabar); }
.source-note { display: flex; gap: 10px; align-items: flex-start; background: var(--jade-soft); border: 1px solid var(--line); border-radius: 12px; padding: 10px 13px; margin-top: 2px; font-size: 12.5px; color: var(--ink-2); line-height: 1.65; }
.source-note b { color: var(--pine-deep); white-space: nowrap; }
.reason { max-width: 260px; font-size: 12.5px; color: var(--ink-2); }
.actions { display: flex; gap: 6px; flex-wrap: wrap; justify-content: flex-end; }
.tiers { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; }
.tier { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 11px; }
.tier.hot { border: 1.5px solid var(--cinnabar); background: #FFF8F4; }
.tier-num { font-size: 22px; color: var(--pine-deep); margin: 2px 0; }
.tier-num small { font-size: 10px; color: var(--ink-3); margin-left: 2px; }
@media (max-width: 860px) {
  .stat-row { grid-template-columns: repeat(2, 1fr); }
  .tiers { grid-template-columns: 1fr; }
}
</style>
