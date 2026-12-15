<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">积分与套餐</div>
        <div class="page-sub">
          AI 接待、质检、备课、改版、批改、出题、语音评测按规则扣积分；余额为 0 时只停 AI 功能，教务不受影响
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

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
            <button v-if="plan.code !== overview.packageCode" class="btn btn-sm" :disabled="saving"
                    @click="activate(plan)">开通</button>
            <span v-else class="tag tag-jade">当前套餐</span>
          </div>
        </div>
        <div class="feature-list" style="margin-top: 12px">
          <span v-for="feature in featureCatalog" :key="feature.code" class="tag"
                :class="flags[feature.code] === false ? 'tag-plain' : 'tag-jade'">
            {{ feature.name }}{{ flags[feature.code] === false ? '（未开通）' : '' }}
          </span>
        </div>
      </div>

      <div class="card">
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
          余额低于 20% / 10% 会生成预警待办给校长；用完后 AI 接待、质检、备课、测评暂停，排课收费不受影响。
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
        <span class="small muted">规则可按机构单独调整，改完立即生效</span>
      </div>

      <div v-if="tab === 'rules'" class="table-wrap">
        <table class="table">
          <thead>
          <tr>
            <th>动作</th>
            <th>说明</th>
            <th style="width: 130px">每次扣分</th>
            <th style="width: 100px">状态</th>
            <th style="width: 90px; text-align: right">操作</th>
          </tr>
          </thead>
          <tbody>
          <tr v-for="rule in rules" :key="rule.action">
            <td><b>{{ rule.name }}</b><div class="small muted mono">{{ rule.action }}</div></td>
            <td class="small muted">{{ rule.description }}</td>
            <td><input v-model.number="rule.credits" type="number" min="0" class="input" style="width: 90px" /></td>
            <td>
              <button class="tag" :class="rule.enabled ? 'tag-jade' : 'tag-plain'" @click="rule.enabled = !rule.enabled">
                {{ rule.enabled ? '已启用' : '已停用' }}
              </button>
            </td>
            <td style="text-align: right">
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

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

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

const load = async () => {
  loading.value = true
  try {
    const [summary, plansData, featureData, logData, rechargeData] = await Promise.all([
      api.creditsOverview(), api.packages(), api.features(), api.creditLogs(50), api.creditRecharges(30)
    ])
    overview.value = summary || {}
    rules.value = (summary?.rules || []).map((rule) => ({ ...rule }))
    logs.value = logData || []
    recharges.value = rechargeData || []
    plans.value = plansData?.items || []
    flags.value = featureData?.flags || {}
    featureCatalog.value = featureData?.catalog || []
    if (!recharge.credits) recharge.credits = summary?.monthlyCredits || 10000
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const saveRule = async (rule) => {
  try {
    await api.updateCreditRule(rule.action, {
      name: rule.name, credits: Number(rule.credits), enabled: rule.enabled, description: rule.description
    })
    notify(`「${rule.name}」已按 ${rule.credits} 分/次执行`)
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const submitRecharge = async () => {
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
      note: recharge.note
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
  saving.value = true
  try {
    const result = await api.activatePackage({ code: plan.code })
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

onMounted(load)
</script>

<style scoped>
.grid-2 { display: grid; grid-template-columns: 1.15fr 1fr; gap: 14px; }
.plan-row { display: flex; align-items: center; gap: 12px; border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; background: #fff; }
.plan-row.on { border-color: var(--jade); background: var(--jade-soft); }
.plan-meta { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.plan-meta b { font-size: 14px; color: var(--pine-deep); }
.feature-list { display: flex; flex-wrap: wrap; gap: 6px; }
@media (max-width: 1100px) { .grid-2 { grid-template-columns: 1fr; } }
</style>
