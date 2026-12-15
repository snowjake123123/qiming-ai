<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">优惠方案</div>
        <div class="page-sub">
          满减 / 满折 / 满赠 / 限时四类价格策略，审批通过后才可开单使用；一张订单只用一条优惠，不做叠加
        </div>
      </div>
      <div class="page-actions">
        <input v-model.trim="keyword" class="input" style="width: 180px" placeholder="搜索方案名称"
               @keyup.enter="load" />
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '查询' }}</button>
        <button class="btn btn-sm btn-primary" @click="openCreate"><Icon name="plus" :size="14" /> 新建方案</button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">方案总数</div>
        <div class="m-value">{{ summary.count || 0 }}<small>个</small></div>
        <div class="m-hint muted">当前筛选范围</div>
      </div>
      <div class="metric">
        <div class="m-label">待审批</div>
        <div class="m-value">{{ summary.pending || 0 }}<small>个</small></div>
        <div class="m-hint">审批通过后才能用于开单</div>
      </div>
      <div class="metric">
        <div class="m-label">可用方案</div>
        <div class="m-value" style="color: var(--jade)">{{ summary.approved || 0 }}<small>个</small></div>
        <div class="m-hint muted">已通过且未过期</div>
      </div>
      <div class="metric accent">
        <div class="m-label">已优惠金额</div>
        <div class="m-value">￥{{ money(summary.totalDiscount) }}</div>
        <div class="m-hint">{{ summary.usedPromotions || 0 }} 个方案已被订单使用</div>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row">
        <b class="card-title">优惠方案</b>
        <div class="chip-tabs" style="margin-left: 6px">
          <button v-for="s in statusTabs" :key="s.value" :class="{ on: status === s.value }"
                  @click="status = s.value; load()">
            {{ s.label }}
          </button>
        </div>
        <span class="spacer"></span>
        <span class="small muted">用过的方案只能停用，不能删除</span>
      </div>

      <div v-if="items.length" class="table-wrap" style="margin-top: 10px">
        <table class="table">
          <thead>
            <tr>
              <th>方案</th><th>类型</th><th>优惠规则</th><th>有效期</th>
              <th>使用情况</th><th>状态</th><th>审批人</th><th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="p in items" :key="p.id">
              <td>
                <b class="name">{{ p.name }}</b>
                <div class="small muted">{{ p.createdByName || '—' }} 创建</div>
              </td>
              <td><span class="tag tag-plain">{{ p.typeLabel }}</span></td>
              <td class="small">{{ displayRuleText(p) }}</td>
              <td class="small muted">{{ rangeText(p) }}</td>
              <td class="small">
                <span class="mono">{{ p.usedCount }}</span> 张单
                <div v-if="p.usedCount" class="small muted">已优惠 ￥{{ money(p.usedAmount) }}</div>
              </td>
              <td><span class="tag" :class="statusTone(p.status)">{{ p.statusLabel }}</span></td>
              <td class="small muted">{{ p.approverName || '—' }}</td>
              <td>
                <div class="row" style="gap: 4px">
                  <button v-if="p.status === 'PENDING'" class="btn btn-sm btn-primary" @click="openReview(p)">审批</button>
                  <button v-if="canEdit(p)" class="btn btn-sm btn-ghost" @click="openEdit(p)">编辑</button>
                  <button v-if="p.status !== 'EXPIRED'" class="btn btn-sm btn-ghost" @click="stop(p)">停用</button>
                  <button v-if="!p.usedCount" class="btn btn-sm btn-ghost" @click="remove(p)">删除</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">
        <b>还没有优惠方案</b>
        点右上角「新建方案」配置满减 / 满折 / 满赠 / 限时活动，提交后由校长审批
      </div>
    </div>

    <Drawer :open="formOpen" :title="form.id ? '编辑优惠方案' : '新建优惠方案'" @close="formOpen = false">
      <div class="stack">
        <div class="field">
          <label>方案名称 <i class="req-mark" aria-hidden="true">*</i></label>
          <input v-model.trim="form.name" class="input" required aria-required="true"
                 :class="{ 'input-error': nameError }" placeholder="如 春季班报名满 5000 减 500"
                 @blur="nameTouched = true" />
          <div v-if="nameError" class="field-error">请填写方案名称</div>
        </div>
        <div class="field">
          <label>优惠类型</label>
          <div class="seg">
            <button v-for="t in typeOptions" :key="t.value" :class="{ on: form.type === t.value }"
                    @click="changeType(t.value)">
              {{ t.label }}
            </button>
          </div>
          <div class="small muted" style="margin-top: 6px">{{ typeHint }}</div>
        </div>

        <div class="field-row">
          <div class="field">
            <label>门槛金额（元，0 表示无门槛）</label>
            <input v-model.number="form.thresholdAmount" type="number" min="0" class="input" />
          </div>
          <div v-if="form.type === 'FULL_CUT' || form.type === 'LIMITED'" class="field">
            <label>减免金额（元） <i class="req-mark" aria-hidden="true">*</i></label>
            <input v-model.number="form.discountAmount" type="number" min="0" class="input"
                   required aria-required="true" />
          </div>
          <div v-if="form.type === 'FULL_DISCOUNT'" class="field">
            <label>折扣率（如 85 表示 8.5 折） <i class="req-mark" aria-hidden="true">*</i></label>
            <input v-model.number="form.discountRate" type="number" min="1" max="99" class="input"
                   required aria-required="true" />
          </div>
        </div>

        <div v-if="form.type === 'GIFT'" class="field">
          <label>赠品内容 <i class="req-mark" aria-hidden="true">*</i></label>
          <input v-model.trim="form.giftDesc" class="input" required aria-required="true"
                 placeholder="如 赠教材一套 + 4 节赠课" />
        </div>

        <div class="field-row">
          <div class="field">
            <label>
              生效日期
              <i v-if="form.type === 'LIMITED'" class="req-mark" aria-hidden="true">*</i>
              <span v-else class="small muted">（可空）</span>
            </label>
            <input v-model="form.startAt" type="date" class="input"
                   :class="{ 'input-error': dateErrors.startAt }"
                   :aria-required="form.type === 'LIMITED' ? 'true' : null"
                   :aria-invalid="dateErrors.startAt ? 'true' : null"
                   @input="clearDateError('startAt')" />
            <div v-if="dateErrors.startAt" class="field-error">{{ dateErrors.startAt }}</div>
          </div>
          <div class="field">
            <label>
              结束日期
              <i v-if="form.type === 'LIMITED'" class="req-mark" aria-hidden="true">*</i>
              <span v-else class="small muted">（可空）</span>
            </label>
            <input v-model="form.endAt" type="date" class="input"
                   :class="{ 'input-error': dateErrors.endAt }"
                   :aria-required="form.type === 'LIMITED' ? 'true' : null"
                   :aria-invalid="dateErrors.endAt ? 'true' : null"
                   @input="clearDateError('endAt')" />
            <div v-if="dateErrors.endAt" class="field-error">{{ dateErrors.endAt }}</div>
          </div>
        </div>
        <div v-if="form.type === 'LIMITED'" class="small req-hint">
          <i class="req-mark" aria-hidden="true">*</i> 限时方案必须填写起止日期；结束日期需晚于开始日期。
        </div>

        <div v-if="!form.name" class="small req-hint">
          <i class="req-mark" aria-hidden="true">*</i> 请填写方案名称后再提交审批。
        </div>
        <div class="info-line">
          {{ formHint }}提交后为「待审批」，校长审批通过且未过期才能在开单 / 收款时选用；
          限时活动到期后自动失效。
        </div>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.name" @click="submitForm">
            {{ saving ? '保存中…' : '保存并提交审批' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="reviewOpen" :title="'优惠方案审批'" @close="reviewOpen = false">
      <div class="stack" v-if="reviewTarget">
        <div class="info-line">
          {{ reviewTarget.name }} · {{ reviewTarget.typeLabel }} · {{ displayRuleText(reviewTarget) }}<br />
          有效期 {{ rangeText(reviewTarget) }} · 提交人 {{ reviewTarget.createdByName || '—' }}
        </div>
        <div class="field">
          <label>审批备注（选填，会记入操作审计）</label>
          <input v-model.trim="reviewRemark" class="input" placeholder="如 毛利率偏低，驳回重报" />
        </div>
        <div class="row">
          <button class="btn" @click="reviewOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn" :disabled="saving" @click="submitReview('REJECTED')">驳回</button>
          <button class="btn btn-primary" :disabled="saving" @click="submitReview('APPROVED')">
            {{ saving ? '提交中…' : '通过审批' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { promotionApi } from '../../api/promotion'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import { discountText, promotionRuleText } from '../../utils/promotion'

const loading = ref(false)
const saving = ref(false)
const toast = ref('')
const status = ref('ALL')
const keyword = ref('')
const items = ref([])
const summary = ref({})

const statusTabs = [
  { value: 'ALL', label: '全部' },
  { value: 'PENDING', label: '待审批' },
  { value: 'APPROVED', label: '已通过' },
  { value: 'REJECTED', label: '已驳回' },
  { value: 'EXPIRED', label: '已停用' }
]

const typeOptions = [
  { value: 'FULL_CUT', label: '满减' },
  { value: 'FULL_DISCOUNT', label: '满折' },
  { value: 'GIFT', label: '满赠' },
  { value: 'LIMITED', label: '限时' }
]

const formOpen = ref(false)
const form = reactive({
  id: null, name: '', type: 'FULL_CUT', thresholdAmount: 0, discountAmount: 0,
  discountRate: 85, giftDesc: '', startAt: '', endAt: ''
})
const dateErrors = reactive({ startAt: '', endAt: '' })
const nameTouched = ref(false)
const nameError = computed(() => nameTouched.value && !String(form.name || '').trim())

const displayRuleText = promotionRuleText

const reviewOpen = ref(false)
const reviewTarget = ref(null)
const reviewRemark = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}
const money = (value) => Number(value || 0).toFixed(2)

const statusTone = (s) => ({
  PENDING: 'tag-amber', APPROVED: 'tag-jade', REJECTED: 'tag-cinnabar'
}[s] || 'tag-plain')

const rangeText = (p) => {
  if (!p.startAt && !p.endAt) return '长期有效'
  const fmt = (v) => (v ? String(v).replace('T', ' ').slice(0, 16) : '不限')
  return `${fmt(p.startAt)} 至 ${fmt(p.endAt)}`
}

const typeHint = computed(() => ({
  FULL_CUT: '满减：订单原价达到门槛后直减固定金额，如满 5000 减 500',
  FULL_DISCOUNT: '满折：订单原价达到门槛后按折扣率打折，如满 3000 打 8.5 折',
  GIFT: '满赠：订单原价达到门槛后赠送礼品或课时，不改变订单金额',
  LIMITED: '限时：在指定时间窗口内立减固定金额，到期自动失效，必须填写起止日期'
}[form.type] || ''))

const formHint = computed(() => {
  const amount = Number(form.thresholdAmount) || 0
  if (form.type === 'FULL_CUT') {
    return `满 ${amount} 元减 ${Number(form.discountAmount) || 0} 元。`
  }
  if (form.type === 'FULL_DISCOUNT') {
    return `满 ${amount} 元打 ${discountText(form.discountRate)}（如 85 表示 8.5 折，优惠比例为 100 - 85 = 15%）。`
  }
  if (form.type === 'GIFT') {
    return `满 ${amount} 元赠「${form.giftDesc || '赠品'}」，订单金额不变。`
  }
  return `限时立减 ${Number(form.discountAmount) || 0} 元，仅在起止日期内可用。`
})

// 已通过 / 已停用的方案不允许改优惠口径，避免历史订单优惠对不上账
const canEdit = (p) => ['PENDING', 'REJECTED'].includes(p.status) && !p.usedCount

const load = async () => {
  loading.value = true
  try {
    const data = await promotionApi.list({ status: status.value, keyword: keyword.value || undefined })
    items.value = data?.items || []
    summary.value = data?.summary || {}
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const clearDateError = (field) => {
  if (field) dateErrors[field] = ''
  else {
    dateErrors.startAt = ''
    dateErrors.endAt = ''
  }
}

const changeType = (type) => {
  form.type = type
  clearDateError()
}

const validateDates = () => {
  clearDateError()
  if (form.type !== 'LIMITED') return true
  if (!form.startAt) dateErrors.startAt = '请选择生效日期，限时方案必须填写开始时间'
  if (!form.endAt) dateErrors.endAt = '请选择结束日期，限时方案必须填写结束时间'
  // 同一天时后端结束补到 23:59:59、开始补到 00:00:00，属于合法的单日活动
  if (form.startAt && form.endAt && form.endAt < form.startAt) {
    dateErrors.endAt = '结束日期不能早于开始日期'
  }
  return !dateErrors.startAt && !dateErrors.endAt
}

const openCreate = () => {
  Object.assign(form, {
    id: null, name: '', type: 'FULL_CUT', thresholdAmount: 0, discountAmount: 0,
    discountRate: 85, giftDesc: '', startAt: '', endAt: ''
  })
  clearDateError()
  nameTouched.value = false
  formOpen.value = true
}

const openEdit = (p) => {
  Object.assign(form, {
    id: p.id,
    name: p.name,
    type: p.type,
    thresholdAmount: Number(p.thresholdAmount) || 0,
    discountAmount: Number(p.discountAmount) || 0,
    discountRate: p.discountRate === null || p.discountRate === undefined ? 85 : Number(p.discountRate),
    giftDesc: p.giftDesc || '',
    startAt: p.startAt ? String(p.startAt).slice(0, 10) : '',
    endAt: p.endAt ? String(p.endAt).slice(0, 10) : ''
  })
  clearDateError()
  nameTouched.value = false
  formOpen.value = true
}

const payload = () => ({
  name: form.name,
  type: form.type,
  thresholdAmount: Number(form.thresholdAmount) || 0,
  discountAmount: Number(form.discountAmount) || 0,
  discountRate: form.type === 'FULL_DISCOUNT' ? Number(form.discountRate) || 0 : null,
  giftDesc: form.giftDesc || null,
  startAt: form.startAt || null,
  endAt: form.endAt || null
})

const submitForm = async () => {
  if (!form.name) {
    notify('请填写方案名称')
    return
  }
  if (!validateDates()) {
    notify('请先补全限时方案的起止日期')
    return
  }
  saving.value = true
  try {
    if (form.id) {
      await promotionApi.update(form.id, payload())
      notify('方案已保存，重新进入待审批')
    } else {
      await promotionApi.create(payload())
      notify('方案已提交，等待校长审批')
    }
    formOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openReview = (p) => {
  reviewTarget.value = p
  reviewRemark.value = ''
  reviewOpen.value = true
}

const submitReview = async (result) => {
  saving.value = true
  try {
    await promotionApi.review(reviewTarget.value.id, { status: result, remark: reviewRemark.value })
    notify(result === 'APPROVED' ? '方案已审批通过，可在开单时选用' : '已驳回该方案')
    reviewOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const stop = async (p) => {
  try {
    await promotionApi.stop(p.id)
    notify(`「${p.name}」已停用，不再用于新订单`)
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const remove = async (p) => {
  try {
    await promotionApi.remove(p.id)
    notify('方案已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(load)
</script>

<style scoped>
.seg { flex-wrap: wrap; }
/* 限时日期必填校验：红星 + 红边 + 行内原因 */
.input-error,
.input-error:focus { border-color: var(--cinnabar); }
.field-error { margin-top: 4px; color: var(--cinnabar); font-size: 12px; }
.req-mark { color: var(--cinnabar); margin-left: 2px; font-style: normal; }
.req-hint { margin-bottom: -4px; }
</style>
