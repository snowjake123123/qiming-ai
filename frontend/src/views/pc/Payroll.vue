<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">教师课酬</div>
        <div class="page-sub">按课时 / 课消 / 到课人次规则生成月度课酬，校长复核确认后导出结算</div>
      </div>
      <div class="page-actions">
        <input v-model="month" type="month" class="input" style="width: 150px" @change="loadList" />
        <button class="btn btn-sm" :disabled="exporting" @click="exportCsv">
          {{ exporting ? '导出中…' : '导出 CSV' }}
        </button>
        <button class="btn btn-sm btn-primary" :disabled="generating" @click="generate">
          {{ generating ? '生成中…' : '生成课酬表' }}
        </button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">计酬老师</div>
        <div class="m-value">{{ summary.teacherCount || 0 }}<small>位</small></div>
        <div class="m-hint muted">已发放 {{ summary.paidCount || 0 }} · 已确认 {{ summary.confirmedCount || 0 }} · 待复核 {{ summary.pendingReviewCount || 0 }} · 待提交 {{ summary.draftCount || 0 }}</div>
      </div>
      <div class="metric">
        <div class="m-label">应发合计</div>
        <div class="m-value">￥{{ money(summary.totalAmount) }}</div>
        <div class="m-hint muted">{{ month }} 月度课酬</div>
      </div>
      <div class="metric">
        <div class="m-label">课时 / 课消</div>
        <div class="m-value">{{ summary.lessonCount || 0 }}<small>节 / 消 {{ summary.consumedCount || 0 }}</small></div>
        <div class="m-hint muted">只统计已结束课次</div>
      </div>
      <div class="metric accent">
        <div class="m-label">到课人次</div>
        <div class="m-value">{{ summary.attendanceCount || 0 }}<small>人次</small></div>
        <div class="m-hint">到课 + 迟到，请假 / 旷课不计</div>
      </div>
    </div>

    <details class="card rules-fold" style="margin-bottom: 14px">
      <summary class="rules-summary">
        计酬规则（机构默认 / 老师覆盖）
        <span class="small muted">复核发钱不用改规则，需要时再展开</span>
      </summary>
    <div class="rules-inner">
      <div class="row">
        <b class="card-title">机构默认规则</b>
        <span class="spacer"></span>
        <span class="small muted">未单独设置覆盖的老师按这条规则计费</span>
      </div>
      <div class="field-row" style="margin-top: 14px">
        <div class="field">
          <label>计费口径</label>
          <select v-model="orgForm.ruleType" class="select">
            <option v-for="item in RULE_OPTIONS" :key="item.value" :value="item.value">{{ item.label }}</option>
          </select>
        </div>
        <div class="field">
          <label>单价（元 / 单位）</label>
          <input v-model.number="orgForm.unitPrice" type="number" min="0" step="1" class="input" />
        </div>
        <div class="field">
          <label>1对1 单价（元 / 单位，留空按 {{ orgForm.oneOnOneCoefficient || 1.5 }} 倍）</label>
          <input v-model.number="orgForm.oneOnOneUnitPrice" type="number" min="0" step="1" class="input"
                 placeholder="留空按默认系数换算" />
        </div>
        <div class="field">
          <label>生效月份（可空，留空立即生效）</label>
          <input v-model="orgForm.effectiveFrom" type="month" class="input" />
        </div>
        <div class="field" style="max-width: 150px">
          <label>&nbsp;</label>
          <button class="btn" :disabled="savingOrg" @click="saveRule(null)">
            {{ savingOrg ? '保存中…' : '保存默认规则' }}
          </button>
        </div>
      </div>
      <div class="info-line" style="margin-top: 12px">{{ orgHint }}</div>
    </div>

    <div class="rules-inner" style="margin-top: 18px; border-top: 1px dashed var(--line); padding-top: 14px">
      <div class="row">
        <b class="card-title">老师级覆盖</b>
        <span class="spacer"></span>
        <span class="small muted">给个别老师单独定价，未到生效月份时仍按机构默认</span>
      </div>
      <div class="field-row" style="margin-top: 14px">
        <div class="field">
          <label>选择老师</label>
          <select v-model="overrideTeacherId" class="select" @change="loadTeacherRule">
            <option value="">不指定（仅编辑机构默认）</option>
            <option v-for="teacher in teachers" :key="teacher.id" :value="teacher.id">
              {{ teacher.name }}{{ teacher.title ? ' · ' + teacher.title : '' }}
            </option>
          </select>
        </div>
        <div class="field">
          <label>计费口径</label>
          <select v-model="teacherForm.ruleType" class="select" :disabled="!overrideTeacherId">
            <option v-for="item in RULE_OPTIONS" :key="item.value" :value="item.value">{{ item.label }}</option>
          </select>
        </div>
        <div class="field">
          <label>单价（元 / 单位）</label>
          <input v-model.number="teacherForm.unitPrice" type="number" min="0" step="1" class="input"
                 :disabled="!overrideTeacherId" />
        </div>
        <div class="field">
          <label>1对1 单价（留空按默认系数）</label>
          <input v-model.number="teacherForm.oneOnOneUnitPrice" type="number" min="0" step="1" class="input"
                 :disabled="!overrideTeacherId" />
        </div>
        <div class="field">
          <label>生效月份（可空）</label>
          <input v-model="teacherForm.effectiveFrom" type="month" class="input" :disabled="!overrideTeacherId" />
        </div>
        <div class="field" style="max-width: 150px">
          <label>&nbsp;</label>
          <button class="btn" :disabled="savingTeacher || !overrideTeacherId" @click="saveRule(overrideTeacherId)">
            {{ savingTeacher ? '保存中…' : '保存老师覆盖' }}
          </button>
        </div>
      </div>
      <div class="small muted" style="margin-top: 10px">
        {{ teacherRule
          ? `当前按老师覆盖：${teacherRule.ruleTypeLabel} · ${teacherRule.unitPrice} 元${teacherRule.effectiveFrom ? ' · 自 ' + teacherRule.effectiveFrom + ' 起生效' : ''}`
          : '该老师未设置覆盖规则，按机构默认规则计费' }}
      </div>
    </div>
    </details>

    <div class="card" style="margin-top: 14px">
      <div class="row">
        <b class="card-title">{{ month }} 课酬表</b>
        <span class="spacer"></span>
        <span class="small muted">改金额 / 备注后失焦即保存；确认后重复生成不会覆盖</span>
      </div>
      <div v-if="items.length" class="table-wrap" style="margin-top: 8px">
        <table class="table">
          <thead>
            <tr>
              <th>老师</th>
              <th>类型</th>
              <th>规则</th>
              <th>课时</th>
              <th>课消</th>
              <th>人次</th>
              <th>金额（元）</th>
              <th>备注</th>
              <th>状态</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in items" :key="row.id">
              <td class="name">{{ row.teacherName || ('老师 #' + row.teacherId) }}
                <div v-if="row.version > 1" class="small muted">v{{ row.version }}{{ Number(row.amount) < 0 ? ' · 冲正' : (row.supplement ? ' · 补发' : '') }}</div>
              </td>
              <td class="small">{{ row.lessonTypeLabel }}</td>
              <td>{{ row.ruleTypeLabel }} · {{ row.unitPrice }} 元</td>
              <td class="mono">{{ row.lessonCount }}</td>
              <td class="mono">{{ row.consumedCount }}</td>
              <td class="mono">{{ row.attendanceCount }}</td>
              <td>
                <input v-model.number="row.amount" type="number" min="0" step="0.01" class="input cell-input"
                       :disabled="!editable(row)"
                       :title="editable(row) ? '' : '当前状态不可直接改金额，请重算生成新版本'"
                       @change="saveRow(row, { amount: row.amount })" />
                <div v-if="!editable(row)" class="small locked-hint">{{ row.statusLabel }}</div>
              </td>
              <td>
                <input v-model="row.remark" type="text" maxlength="60" class="input cell-remark"
                       :disabled="!editable(row)"
                       :placeholder="editable(row) ? '复核备注' : row.statusLabel"
                       :title="editable(row) ? '' : '当前状态不可直接改备注'"
                       @change="saveRow(row, { remark: row.remark })" />
              </td>
              <td>
                <span class="tag" :class="statusTone(row.status)">{{ row.statusLabel }}</span>
                <button v-if="row.status === 'DRAFT'" class="btn btn-sm btn-ghost" @click="toggleStatus(row)">提交复核</button>
                <button v-if="row.status === 'PENDING_REVIEW'" class="btn btn-sm btn-primary" @click="toggleStatus(row)">确认</button>
                <button v-if="row.status === 'CONFIRMED'" class="btn btn-sm btn-primary" @click="payRow(row)">发放</button>
                <button v-if="row.status === 'CONFIRMED'" class="btn btn-sm btn-ghost" @click="toggleStatus(row)">撤回作废</button>
                <button v-if="row.status === 'PAID'" class="btn btn-sm btn-ghost" v-action="'payroll.reverse'" @click="reverseRow(row)">冲正补发</button>
                <button v-if="['CONFIRMED', 'PAID'].includes(row.status)" class="btn btn-sm btn-ghost" @click="supplementRow(row)">跨月补发</button>
                <button v-if="['DRAFT', 'VOID'].includes(row.status)" class="btn btn-sm btn-ghost" @click="removeRow(row)">
                  删除
                </button>
                <div v-if="row.updatedByName" class="small muted">
                  {{ row.updatedByName }}{{ (row.updatedAt || '').slice(5, 16).replace('T', ' ') }}
                </div>
              </td>
            </tr>
          </tbody>
          <tfoot>
            <tr>
              <td class="name">合计</td>
              <td colspan="2" class="small muted">{{ items.length }} 条 · {{ summary.teacherCount || 0 }} 位老师</td>
              <td class="mono">{{ summary.lessonCount || 0 }}</td>
              <td class="mono">{{ summary.consumedCount || 0 }}</td>
              <td class="mono">{{ summary.attendanceCount || 0 }}</td>
              <td class="mono name">￥{{ money(summary.totalAmount) }}</td>
              <td colspan="2" class="small muted">
                已发放 {{ summary.paidCount || 0 }} · 已确认 {{ summary.confirmedCount || 0 }} · 待复核 {{ summary.pendingReviewCount || 0 }} · 待提交 {{ summary.draftCount || 0 }}
              </td>
            </tr>
          </tfoot>
        </table>
      </div>
      <div v-else class="empty">
        <b>本月还没有课酬数据</b>先把该月的课上完并结课，再点右上角「生成课酬表」
      </div>
    </div>

    <Drawer :open="dialogOpen" :title="dialogTitle" @close="closeDialog">
      <div class="stack">
        <label v-if="dialog.mode === 'reverse' || dialog.mode === 'pay'" class="field">
          <span>{{ dialog.mode === 'pay' ? '发放原因（必填，不少于 5 个字）' : '冲正原因（必填，不少于 5 个字）' }}</span>
          <textarea v-model.trim="dialog.reason" class="input" rows="3"
                    placeholder="如：课时 / 金额有误"></textarea>
        </label>
        <template v-else>
          <label class="field">
            <span>引用原结算月份</span>
            <input v-model.trim="dialog.sourceMonth" class="input" placeholder="yyyy-MM" inputmode="numeric" />
          </label>
          <label class="field">
            <span>本次补发差额（元，可为负数）</span>
            <input v-model.trim="dialog.amount" class="input" placeholder="0" inputmode="decimal" />
          </label>
        </template>
        <div class="row">
          <span class="small muted">{{ dialogHint }}</span>
          <span class="spacer"></span>
          <button class="btn" @click="closeDialog">取消</button>
          <button class="btn btn-primary" :disabled="!canSubmitDialog" @click="submitDialog">
            {{ dialog.mode === 'reverse' ? '确认冲正' : dialog.mode === 'pay' ? '确认发放' : '生成补发单' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { exportPayrollCsv, payrollApi } from '../../api/payroll'
import Toast from '../../components/Toast.vue'
import Drawer from '../../components/Drawer.vue'

// 三种计费口径与后端口径一一对应
const RULE_OPTIONS = [
  { value: 'LESSON', label: '按课时（已结束课次）' },
  { value: 'CONSUMED', label: '按课消（到课学员 × 课次）' },
  { value: 'ATTENDANCE', label: '按到课人次（到课 + 迟到）' }
]

const currentMonth = () => {
  const now = new Date()
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`
}

const month = ref(currentMonth())
const items = ref([])
const summary = ref({})
const teachers = ref([])
const orgForm = reactive({ ruleType: 'LESSON', unitPrice: 100, oneOnOneUnitPrice: null, oneOnOneCoefficient: 1.5, effectiveFrom: '' })
const teacherForm = reactive({ ruleType: 'LESSON', unitPrice: 100, oneOnOneUnitPrice: null, oneOnOneCoefficient: 1.5, effectiveFrom: '' })
const overrideTeacherId = ref('')
const teacherRule = ref(null)
const generating = ref(false)
const exporting = ref(false)
const savingOrg = ref(false)
const savingTeacher = ref(false)
const toast = ref('')

const orgHint = computed(() => {
  const text = {
    LESSON: '金额 = 已结束课次 × 单价',
    CONSUMED: '金额 = 课消节数（到课学员 × 课次）× 单价',
    ATTENDANCE: '金额 = 到课人次（到课 + 迟到）× 单价'
  }
  return `当前口径：${text[orgForm.ruleType]}；生效月份留空表示立即生效，填了之后从该月开始生效`
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const money = (value) => Number(value || 0).toFixed(2)

const applyRule = (form, rule) => {
  if (!rule) return
  form.ruleType = rule.ruleType || 'LESSON'
  form.unitPrice = Number(rule.unitPrice ?? 0)
  form.oneOnOneUnitPrice = rule.oneOnOneUnitPrice == null ? null : Number(rule.oneOnOneUnitPrice)
  form.oneOnOneCoefficient = Number(rule.oneOnOneCoefficient || 1.5)
  form.effectiveFrom = rule.effectiveFrom || ''
}

const loadList = async () => {
  try {
    const data = await payrollApi.list(month.value)
    items.value = data.items || []
    summary.value = data.summary || {}
  } catch (e) {
    notify(e.message)
  }
}

const loadRules = async () => {
  try {
    const data = await payrollApi.rules(null)
    applyRule(orgForm, data.org)
  } catch (e) {
    notify(e.message)
  }
}

const loadTeachers = async () => {
  try {
    const data = await api.members()
    teachers.value = (data || []).filter((user) => user.role === 'TEACHER')
  } catch (e) {
    // 老师列表加载失败不影响规则与课酬表查看
  }
}

const loadTeacherRule = async () => {
  teacherRule.value = null
  if (!overrideTeacherId.value) return
  try {
    const data = await payrollApi.rules(overrideTeacherId.value)
    teacherRule.value = data.teacher || null
    applyRule(teacherForm, data.teacher || data.org)
  } catch (e) {
    notify(e.message)
  }
}

const saveRule = async (teacherId) => {
  const form = teacherId ? teacherForm : orgForm
  const saving = teacherId ? savingTeacher : savingOrg
  saving.value = true
  try {
    const data = await payrollApi.saveRules(teacherId || undefined, {
      ruleType: form.ruleType,
      unitPrice: form.unitPrice,
      oneOnOneUnitPrice: form.oneOnOneUnitPrice === null || form.oneOnOneUnitPrice === ''
        ? null : form.oneOnOneUnitPrice,
      effectiveFrom: form.effectiveFrom || null
    })
    if (teacherId) {
      teacherRule.value = data.teacher
      notify('老师覆盖规则已保存')
    } else {
      applyRule(orgForm, data.org)
      notify('机构默认规则已保存')
    }
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const generate = async () => {
  generating.value = true
  try {
    const data = await payrollApi.generate(month.value)
    items.value = data.items || []
    summary.value = data.summary || {}
    const skipped = data.skipped || []
    const done = Number(data.created || 0) + Number(data.updated || 0)
    if (skipped.length) {
      notify(`已生成 ${done} 条，跳过 ${skipped.length} 条（${skipped[0].teacherName}：${skipped[0].reason}）`)
    } else {
      notify(`已生成 ${done} 条课酬记录`)
    }
  } catch (e) {
    notify(e.message)
  } finally {
    generating.value = false
  }
}

const editable = (row) => ['DRAFT', 'PENDING_REVIEW'].includes(row.status)
const statusTone = (status) => ({
  DRAFT: 'tag-plain', PENDING_REVIEW: 'tag-amber', CONFIRMED: 'tag-jade',
  PAID: 'tag-jade', VOID: 'tag-plain', SUPERSEDED: 'tag-plain'
}[status] || 'tag-plain')

// 行内保存：金额 / 备注失焦或回车时提交，成功后回填后端最新数据
const saveRow = async (row, patch) => {
  if (!editable(row)) {
    notify('当前状态不可直接修改，请重算生成新版本或走冲正补发')
    await loadList()
    return
  }
  try {
    const data = await payrollApi.update(row.id, patch)
    Object.assign(row, data)
    notify('已保存')
  } catch (e) {
    notify(e.message)
    await loadList()
  }
}

const toggleStatus = async (row) => {
  try {
    if (row.status === 'CONFIRMED') {
      // 撤回按状态机作废，不覆盖历史版本；重新生成会产生新版本
      const data = await payrollApi.reset(row.id)
      Object.assign(row, data)
      notify('已撤回作废，可重新生成新版本')
    } else if (row.status === 'DRAFT') {
      const data = await payrollApi.update(row.id, { status: 'PENDING_REVIEW' })
      Object.assign(row, data)
      notify('已提交复核')
    } else {
      const data = await payrollApi.update(row.id, { status: 'CONFIRMED' })
      Object.assign(row, data)
      notify('已确认该月课酬')
    }
    await loadList()
  } catch (e) {
    notify(e.message)
  }
}

const payRow = async (row) => {
  dialog.mode = 'pay'
  dialog.row = row
  dialog.reason = '课酬核对无误，同意发放'
}

// 冲正 / 跨月补发统一走页面内表单：字段必填校验在按钮上禁用提交，便于留痕与自动化回归
const dialog = reactive({ mode: '', row: null, reason: '', sourceMonth: '', amount: '0' })
const dialogOpen = computed(() => !!dialog.mode)
const dialogTitle = computed(() => (dialog.mode === 'reverse'
  ? `冲正课酬 · ${dialog.row?.teacherName || ''} ${dialog.row?.month || ''}`
  : dialog.mode === 'pay'
    ? `确认发放 · ${dialog.row?.teacherName || ''} ${dialog.row?.month || ''} ￥${money(dialog.row?.amount || 0)}`
    : `跨月补发 · ${dialog.row?.teacherName || ''}`))
const dialogHint = computed(() => (dialog.mode === 'reverse'
  ? '冲正会生成负数冲正单与待确认补发单，原单保持已发放'
  : dialog.mode === 'pay'
    ? '发放后只能冲正补发，请确认金额与老师无误'
    : `补发单生成在 ${month.value}，需引用其他结算月份`))
const canSubmitDialog = computed(() => {
  if (dialog.mode === 'reverse' || dialog.mode === 'pay') return (dialog.reason || '').trim().length >= 5
  if (!/^\d{4}-\d{2}$/.test(dialog.sourceMonth)) return false
  if (dialog.sourceMonth === month.value) return false
  return dialog.amount !== '' && Number.isFinite(Number(dialog.amount))
})

const closeDialog = () => {
  dialog.mode = ''
  dialog.row = null
  dialog.reason = ''
  dialog.sourceMonth = ''
  dialog.amount = '0'
}

const reverseRow = (row) => {
  dialog.mode = 'reverse'
  dialog.row = row
  dialog.reason = '课时 / 金额有误'
}

// 跨月改课时：在发现月生成补发单，sourceMonth 引用原结算月份
const supplementRow = (row) => {
  dialog.mode = 'supplement'
  dialog.row = row
  dialog.sourceMonth = row.month || ''
  dialog.amount = '0'
}

const submitDialog = async () => {
  if (!canSubmitDialog.value) return
  const row = dialog.row
  try {
    if (dialog.mode === 'reverse') {
      await payrollApi.reverse(row.id, dialog.reason)
      notify('已生成冲正单与补发单，请核对补发金额后重新确认')
    } else if (dialog.mode === 'pay') {
      await payrollApi.pay(row.id, dialog.reason)
      notify('已标记发放')
    } else {
      await payrollApi.supplement({
        teacherId: row.teacherId,
        month: month.value,
        sourceMonth: dialog.sourceMonth,
        lessonType: row.lessonType,
        amount: Number(dialog.amount),
        remark: `跨月补发，引用原月 ${dialog.sourceMonth}`
      })
      notify('补发单已生成，请核对后提交复核')
    }
    closeDialog()
    await loadList()
  } catch (e) {
    notify(e.message)
  }
}

const removeRow = async (row) => {
  if (!window.confirm(`确认删除 ${row.teacherName || '该老师'} 的这条课酬记录？删除后可重新生成。`)) return
  try {
    await payrollApi.remove(row.id)
    await loadList()
    notify('课酬记录已删除')
  } catch (e) {
    notify(e.message)
  }
}

const exportCsv = async () => {
  exporting.value = true
  try {
    await exportPayrollCsv(month.value)
    notify('课酬表已导出')
  } catch (e) {
    notify(e.message)
  } finally {
    exporting.value = false
  }
}

onMounted(async () => {
  await Promise.all([loadList(), loadRules(), loadTeachers()])
})
</script>

<style scoped>
.cell-input { width: 108px; }
.cell-remark { min-width: 140px; }
.locked-hint { margin-top: 3px; color: var(--ink-3); white-space: nowrap; }
.rules-fold { padding: 0; overflow: hidden; }
.rules-summary { display: flex; align-items: baseline; gap: 10px; padding: 14px 16px; cursor: pointer; font-weight: 600; color: var(--pine-deep); list-style: none; }
.rules-summary::-webkit-details-marker { display: none; }
.rules-summary::before { content: '▸'; color: var(--ink-3); font-size: 12px; }
.rules-fold[open] .rules-summary::before { content: '▾'; }
.rules-summary .small { font-weight: 400; }
.rules-inner { padding: 0 16px 16px; }
.input:disabled { cursor: not-allowed; opacity: 0.68; }
/* 合计行加底色，避免和明细混在一起看错 */
tfoot td { background: #FBF8EF; font-weight: 600; }
tfoot td.mono { color: var(--pine-deep); }
@media (max-width: 860px) {
  .cell-remark { min-width: 110px; }
}
</style>
