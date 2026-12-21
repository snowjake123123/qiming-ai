<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">
          积分与套餐
          <span v-if="currentOrgName" class="org-current">
            {{ isPlatformAdmin ? '当前企业：' : '本机构：' }}{{ currentOrgName }}
          </span>
        </div>
        <div class="page-sub">
          <template v-if="isPlatformAdmin && !selectedOrg">
            平台管理员请先选择企业，再查看和调整该企业的积分与套餐
          </template>
          <template v-else>
            AI 接待、质检、备课、改版、批改、出题、语音评测按规则扣积分；余额为 0 时只停 AI 功能，教务不受影响
          </template>
        </div>
      </div>
      <div class="page-actions">
        <button v-if="canLoad" class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <!-- 平台管理员：先选企业，支持按名称 / 编码搜索；切换后立即重新加载 -->
    <div v-if="isPlatformAdmin" class="card org-picker">
      <div class="row" style="gap: 10px; flex-wrap: wrap; align-items: flex-start">
        <div>
          <b>选择企业</b>
          <div class="small muted">支持按企业名称或编码搜索；选中后页面展示该企业的积分、套餐和调整入口</div>
        </div>
        <span class="spacer"></span>
        <span v-if="selectedOrg" class="tag tag-cinnabar">当前企业：{{ selectedOrg.name }}（{{ selectedOrg.code }}）</span>
      </div>
      <div class="row" style="margin-top: 10px; gap: 10px; align-items: center">
        <input v-model.trim="orgKeyword" class="input" style="max-width: 340px" placeholder="输入企业名称或编码搜索" />
        <span class="small muted">{{ orgsLoading ? '加载中…' : filteredOrgs.length + ' 家企业' }}</span>
      </div>
      <div class="org-list">
        <button v-for="org in filteredOrgs" :key="org.id" type="button" class="org-option"
                :class="{ on: selectedOrg && selectedOrg.id === org.id }" @click="selectOrg(org)">
          <span class="org-option-name">
            <b>{{ org.name }}</b>
            <span class="small muted mono">{{ org.code }}</span>
          </span>
          <span class="tag" :class="selectedOrg && selectedOrg.id === org.id ? 'tag-jade' : 'tag-plain'">
            {{ selectedOrg && selectedOrg.id === org.id ? '当前选择' : '选择' }}
          </span>
        </button>
        <div v-if="!orgsLoading && !filteredOrgs.length" class="empty small">没有匹配的企业，请调整搜索关键词</div>
      </div>
    </div>

    <!-- 平台管理员未选企业：空态，不渲染任何调整入口 -->
    <div v-if="isPlatformAdmin && !selectedOrg" class="card empty-state">
      <div class="empty">
        <b>请先选择企业</b>
        <div class="small muted">选择企业后才能查看该企业的积分余额、套餐和扣分规则</div>
      </div>
    </div>

    <template v-else>
      <div class="grid grid-4">
        <div class="metric accent">
          <div class="m-label">当前积分余额</div>
          <div class="m-value">{{ overview.remaining ?? '--' }}<small>分</small></div>
          <div class="m-hint">{{ overview.packageName || '—' }} · {{ resetText }}</div>
        </div>
        <div class="metric">
          <div class="m-label">本月已用</div>
          <div class="m-value">{{ overview.used ?? 0 }}<small>分</small></div>
          <div class="m-hint">占总积分 {{ overview.usedPercent ?? 0 }}%</div>
        </div>
        <div class="metric">
          <div class="m-label">充值 / 赠送余额</div>
          <div class="m-value">{{ overview.bonus ?? 0 }}<small>分</small></div>
          <div class="m-hint">月度重置不清零</div>
        </div>
        <div class="metric">
          <div class="m-label">套餐月额度</div>
          <div class="m-value">{{ overview.total ?? 0 }}<small>分</small></div>
          <div class="m-hint">每月自动重置</div>
        </div>
      </div>

      <div v-if="alertText" class="card pad-sm" style="margin-top: 12px; border-color: var(--cinnabar)">
        <b style="color: var(--cinnabar)">{{ alertText }}</b>
        <div class="small muted" style="margin-top: 4px">充值或升级套餐后立即恢复 AI 功能，历史教务数据不受影响。</div>
      </div>

      <div class="grid grid-2" style="margin-top: 14px">
        <div class="card">
          <div class="card-title">套餐与功能开关<span class="spacer"></span>
            <span class="tag tag-plain">{{ overview.packageName }}</span>
          </div>
          <div class="card-hint">后端按套餐校验接口，前端菜单按开通情况显示</div>
          <div class="stack" style="margin-top: 12px">
            <div v-for="plan in plans" :key="plan.code" class="plan-row" :class="{ on: plan.code === overview.packageCode }">
              <div class="plan-meta">
                <b>{{ plan.name }}</b>
                <span class="small muted">{{ plan.description }}</span>
                <div class="small muted">月额度 {{ plan.monthlyCredits }} 分 · {{ (plan.featureNames || []).join(' / ') }}</div>
              </div>
              <button v-if="canAdjust && plan.code !== overview.packageCode" class="btn btn-sm" :disabled="saving"
                      @click="activate(plan)">开通</button>
              <span v-else-if="plan.code === overview.packageCode" class="tag tag-jade">当前套餐</span>
              <span v-else-if="!isIncludedLowerPlan(plan)" class="tag tag-plain">未开通</span>
            </div>
          </div>
          <div class="feature-list" style="margin-top: 12px">
            <span v-for="feature in featureCatalog" :key="feature.code" class="tag"
                  :class="flags[feature.code] === false ? 'tag-plain' : 'tag-jade'">
              {{ feature.name }}{{ flags[feature.code] === false ? '（未开通）' : '' }}
            </span>
          </div>
        </div>

        <div v-if="canAdjust" class="card">
          <div class="card-title">充值 / 赠送积分<span class="spacer"></span>
            <span class="small muted">充值余额不随月度重置清零</span>
          </div>
          <div class="stack" style="margin-top: 12px">
            <div class="seg">
              <button :class="{ on: recharge.type === 'RECHARGE' }" @click="recharge.type = 'RECHARGE'">充值</button>
              <button :class="{ on: recharge.type === 'GIFT' }" @click="recharge.type = 'GIFT'">赠送</button>
            </div>
            <div class="field">
              <label>积分数量</label>
              <input v-model.number="recharge.credits" type="number" min="1" class="input" placeholder="如 10000" />
            </div>
            <div class="field">
              <label>金额（可选，仅记录）</label>
              <input v-model="recharge.amount" class="input" placeholder="如 990.00" />
            </div>
            <div class="field">
              <label>备注</label>
              <input v-model.trim="recharge.note" class="input" placeholder="如 旗舰版年费赠送 / 渠道充值" />
            </div>
            <button class="btn btn-primary" :disabled="saving" @click="submitRecharge">
              {{ saving ? '提交中…' : '确认入账' }}
            </button>
          </div>
          <div class="small muted" style="margin-top: 12px">
            余额低于 20% / 10% 会生成预警待办；用完后 AI 接待、质检、备课、测评暂停，排课收费不受影响。
          </div>
        </div>

        <div v-else class="card">
          <div class="card-title">充值 / 赠送积分</div>
          <div class="card-hint">充值、赠送与套餐调整仅平台管理员可操作，校长仅可查看本机构数据</div>
          <div class="stack" style="margin-top: 12px">
            <div class="small muted">
              本机构当前充值 / 赠送余额 {{ overview.bonus ?? 0 }} 分；历史记录可在下方「充值记录」查看。
              如需充值或调整套餐，请联系平台管理员。
            </div>
          </div>
        </div>
      </div>

      <div class="card" style="margin-top: 14px; padding: 0; overflow: hidden">
        <div class="row" style="padding: 12px 16px; border-bottom: 1px solid var(--line)">
          <div class="seg">
            <button :class="{ on: tab === 'rules' }" @click="tab = 'rules'">扣分规则</button>
            <button :class="{ on: tab === 'logs' }" @click="tab = 'logs'">积分明细</button>
            <button :class="{ on: tab === 'recharges' }" @click="tab = 'recharges'">充值记录</button>
          </div>
          <span class="spacer"></span>
          <span class="small muted">{{ canAdjust ? '规则可按企业单独调整，改完立即生效' : '规则由平台管理员按企业统一维护' }}</span>
        </div>

        <div v-if="tab === 'rules'" class="table-wrap">
          <table class="table">
            <thead>
            <tr>
              <th>动作</th>
              <th>说明</th>
              <th style="width: 130px">每次扣分</th>
              <th style="width: 100px">状态</th>
              <th v-if="canAdjust" style="width: 90px; text-align: right">操作</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="rule in rules" :key="rule.action">
              <td><b>{{ rule.name }}</b><div class="small muted mono">{{ rule.action }}</div></td>
              <td class="small muted">{{ rule.description }}</td>
              <td>
                <input v-if="canAdjust" v-model.number="rule.credits" type="number" min="0" class="input" style="width: 90px" />
                <span v-else class="mono">{{ rule.credits }}</span>
              </td>
              <td>
                <button v-if="canAdjust" class="tag" :class="rule.enabled ? 'tag-jade' : 'tag-plain'"
                        @click="rule.enabled = !rule.enabled">
                  {{ rule.enabled ? '已启用' : '已停用' }}
                </button>
                <span v-else class="tag" :class="rule.enabled ? 'tag-jade' : 'tag-plain'">
                  {{ rule.enabled ? '已启用' : '已停用' }}
                </span>
              </td>
              <td v-if="canAdjust" style="text-align: right">
                <button class="btn btn-sm" @click="saveRule(rule)">保存</button>
              </td>
            </tr>
            </tbody>
          </table>
        </div>

        <div v-else-if="tab === 'logs'" class="table-wrap">
          <table class="table">
            <thead>
            <tr>
              <th>时间</th>
              <th>动作</th>
              <th>业务</th>
              <th>模型</th>
              <th>Token</th>
              <th>扣分</th>
              <th>余额</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="row in logs" :key="row.id">
              <td class="small muted">{{ formatTime(row.createdAt) }}</td>
              <td><b>{{ actionName(row.action) }}</b><div class="small muted mono">{{ row.action }}</div></td>
              <td class="small">{{ bizLabel(row.bizType) }}</td>
              <td class="small muted">{{ row.model || '—' }}</td>
              <td class="mono">{{ row.tokens }}</td>
              <td><span class="tag" :class="row.credits > 0 ? 'tag-cinnabar' : 'tag-plain'">-{{ row.credits }}</span></td>
              <td class="mono">{{ row.balanceAfter }}</td>
            </tr>
            <tr v-if="!logs.length"><td colspan="7"><div class="empty">还没有积分明细</div></td></tr>
            </tbody>
          </table>
        </div>

        <div v-else class="table-wrap">
          <table class="table">
            <thead>
            <tr>
              <th>时间</th>
              <th>类型</th>
              <th>积分</th>
              <th>金额</th>
              <th>入账后余额</th>
              <th>备注</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="row in recharges" :key="row.id">
              <td class="small muted">{{ formatTime(row.createdAt) }}</td>
              <td><span class="tag" :class="row.type === 'GIFT' ? 'tag-amber' : 'tag-jade'">{{ rechargeLabel(row.type) }}</span></td>
              <td><b class="mono">+{{ row.credits }}</b></td>
              <td class="mono">{{ row.amount || '—' }}</td>
              <td class="mono">{{ row.balanceAfter }}</td>
              <td class="small muted">{{ row.note || '—' }}</td>
            </tr>
            <tr v-if="!recharges.length"><td colspan="6"><div class="empty">还没有充值或赠送记录</div></td></tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const loading = ref(false)
const saving = ref(false)
const tab = ref('rules')
const overview = ref({})
const logs = ref([])
const recharges = ref([])
const plans = ref([])
const rules = ref([])
const flags = ref({})
const featureCatalog = ref([])
const toast = ref('')
const recharge = reactive({ type: 'RECHARGE', credits: 10000, amount: '', note: '' })

// 平台管理员必须先选企业；校长只读本机构
const orgs = ref([])
const orgsLoading = ref(false)
const orgKeyword = ref('')
const selectedOrg = ref(null)
// 企业切换时的请求序号，保证只展示最后一次选择的企业数据
let loadSeq = 0
const isPlatformAdmin = computed(() => auth.user?.role === 'PLATFORM_ADMIN')
const canAdjust = computed(() => isPlatformAdmin.value)
const canLoad = computed(() => !isPlatformAdmin.value || Boolean(selectedOrg.value))
const currentOrgName = computed(() => isPlatformAdmin.value
  ? (selectedOrg.value?.name || '')
  : (auth.user?.orgName || ''))
const targetOrgId = () => (isPlatformAdmin.value ? selectedOrg.value?.id : undefined)
// 已开通更高版本套餐时，低版本套餐属于已包含能力，不再显示「未开通」
const PLAN_LEVEL = { BASIC: 1, STANDARD: 2, FLAGSHIP: 3 }
const isIncludedLowerPlan = (plan) => {
  const currentLevel = PLAN_LEVEL[overview.value.packageCode] || 0
  const planLevel = PLAN_LEVEL[plan?.code] || 0
  return currentLevel > 0 && planLevel > 0 && planLevel < currentLevel
}

const filteredOrgs = computed(() => {
  const keyword = orgKeyword.value.trim().toLowerCase()
  if (!keyword) return orgs.value
  return orgs.value.filter((org) => String(org.name || '').toLowerCase().includes(keyword)
    || String(org.code || '').toLowerCase().includes(keyword))
})

const resetText = computed(() => (overview.value.resetDate ? `${overview.value.resetDate} 重置` : '—'))
const alertText = computed(() => {
  const level = overview.value.alertLevel
  if (level === 'EMPTY') return 'AI 积分已用完：AI 接待、质检、备课、测评已暂停'
  if (level === 'CRITICAL') return 'AI 积分低于 10%，很快会用完'
  if (level === 'WARN') return 'AI 积分低于 20%，建议提前充值'
  return ''
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}
const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '—')
const actionName = (action) => rules.value.find((rule) => rule.action === action)?.name || action
const rechargeLabel = (type) => ({ RECHARGE: '充值', GIFT: '赠送', ADJUST: '调整' }[type] || type)
const bizLabel = (biz) => ({
  RECEPTION: '接待', LESSON_PLAN: '备课', COURSEWARE: '课件', HOMEWORK: '作业',
  ASSESSMENT: '测评', TEACHING: '教学', OPERATION: '经营', AI: 'AI'
}[biz] || '—')

const loadOrgs = async () => {
  if (!isPlatformAdmin.value) return
  orgsLoading.value = true
  try {
    orgs.value = (await api.switchableOrgs()) || []
  } catch (e) {
    notify(e.message)
  } finally {
    orgsLoading.value = false
  }
}

const selectOrg = (org) => {
  if (selectedOrg.value?.id === org.id) return
  selectedOrg.value = org
  orgKeyword.value = ''
  load()
}

const clearData = () => {
  overview.value = {}
  rules.value = []
  logs.value = []
  recharges.value = []
  plans.value = []
  flags.value = {}
  featureCatalog.value = []
}

const load = async () => {
  // 切换企业时若上一次请求还没回来，用序号丢弃旧响应，避免把 A 的数据显示到 B 上
  const seq = ++loadSeq
  // 平台管理员未选企业：保持空态，不去读取任意企业数据
  if (isPlatformAdmin.value && !selectedOrg.value) {
    clearData()
    loading.value = false
    return
  }
  loading.value = true
  try {
    const orgId = targetOrgId()
    const [summary, plansData, featureData, logData, rechargeData] = await Promise.all([
      api.creditsOverview(orgId), api.packages(orgId), api.features(orgId),
      api.creditLogs(50, orgId), api.creditRecharges(30, orgId)
    ])
    if (seq !== loadSeq) return
    overview.value = summary || {}
    rules.value = (summary?.rules || []).map((rule) => ({ ...rule }))
    logs.value = logData || []
    recharges.value = rechargeData || []
    plans.value = plansData?.items || []
    flags.value = featureData?.flags || {}
    featureCatalog.value = featureData?.catalog || []
    if (!recharge.credits) recharge.credits = summary?.monthlyCredits || 10000
  } catch (e) {
    if (seq === loadSeq) notify(e.message)
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

// 所有调整动作统一校验：仅平台管理员，且必须已选企业
const ensureWritable = () => {
  if (!canAdjust.value) {
    notify('仅平台管理员可调整积分与套餐')
    return false
  }
  if (isPlatformAdmin.value && !selectedOrg.value) {
    notify('请先选择企业')
    return false
  }
  return true
}

const saveRule = async (rule) => {
  if (!ensureWritable()) return
  try {
    await api.updateCreditRule(rule.action, {
      name: rule.name, credits: Number(rule.credits), enabled: rule.enabled, description: rule.description,
      orgId: targetOrgId()
    })
    notify(`「${rule.name}」已按 ${rule.credits} 分/次执行`)
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const submitRecharge = async () => {
  if (!ensureWritable()) return
  if (!recharge.credits || Number(recharge.credits) <= 0) {
    notify('请填写要充值的积分数量')
    return
  }
  saving.value = true
  try {
    const result = await api.rechargeCredits({
      type: recharge.type,
      credits: Number(recharge.credits),
      amount: recharge.amount ? Number(recharge.amount) : null,
      note: recharge.note,
      orgId: targetOrgId()
    })
    notify(`已入账，当前余额 ${result.balance} 分`)
    recharge.note = ''
    recharge.amount = ''
    await load()
    tab.value = 'recharges'
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const activate = async (plan) => {
  if (!ensureWritable()) return
  saving.value = true
  try {
    const result = await api.activatePackage({ code: plan.code, orgId: targetOrgId() })
    const impact = result && result.impact
    if (impact && impact.disabledFeatures && impact.disabledFeatures.length) {
      const detail = impact.disabledFeatures.map((item) => `${item.name}${item.dataCount ? '(' + item.dataCount + ')' : ''}`).join('、')
      notify(`已切换到${result.packageName || plan.name}，${impact.message || '历史数据保留'}：${detail}`)
    } else {
      notify(`已开通${plan.name}`)
    }
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  await loadOrgs()
  await load()
})
</script>

<style scoped>
.grid-2 { display: grid; grid-template-columns: 1.15fr 1fr; gap: 14px; }
.plan-row { display: flex; align-items: center; gap: 12px; border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; background: #fff; }
.plan-row.on { border-color: var(--jade); background: var(--jade-soft); }
.plan-meta { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.plan-meta b { font-size: 14px; color: var(--pine-deep); }
.feature-list { display: flex; flex-wrap: wrap; gap: 6px; }
.org-current { margin-left: 10px; font-size: 13px; color: var(--cinnabar); font-weight: 500; }
.org-picker { margin-bottom: 14px; }
.org-list { display: flex; flex-direction: column; gap: 8px; margin-top: 10px; max-height: 240px; overflow: auto; }
.org-option { display: flex; align-items: center; justify-content: space-between; gap: 12px; width: 100%; text-align: left; border: 1px solid var(--line); background: #fff; border-radius: 10px; padding: 10px 12px; cursor: pointer; }
.org-option:hover { border-color: var(--jade); }
.org-option.on { border-color: var(--jade); background: var(--jade-soft); }
.org-option-name { display: flex; align-items: baseline; gap: 8px; min-width: 0; }
.empty-state { margin-top: 14px; }
@media (max-width: 1100px) { .grid-2 { grid-template-columns: 1fr; } }
</style>
