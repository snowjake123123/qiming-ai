<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">转介绍奖励</div>
        <div class="page-sub">老带新：登记推荐 → 自动进线索池跟进 → 签约后给推荐人发课时 / 礼金</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load">刷新</button>
        <button class="btn btn-sm btn-primary" @click="openCreate"><Icon name="plus" :size="14" /> 发起转介绍</button>
      </div>
    </div>

    <div class="stat-grid">
      <div class="stat-card">
        <span>累计推荐</span><b>{{ summary.total || 0 }}</b><i>条</i>
      </div>
      <div class="stat-card">
        <span>待跟进</span><b>{{ summary.pending || 0 }}</b><i>条</i>
      </div>
      <div class="stat-card">
        <span>已签约待奖励</span><b>{{ summary.signed || 0 }}</b><i>条</i>
      </div>
      <div class="stat-card">
        <span>已发奖励</span><b>{{ summary.rewarded || 0 }}</b><i>条</i>
      </div>
      <div class="stat-card">
        <span>累计赠课时</span><b>{{ summary.rewardedHours || 0 }}</b><i>课时</i>
      </div>
      <div class="stat-card">
        <span>累计礼金</span><b>{{ summary.rewardedAmount || 0 }}</b><i>元</i>
      </div>
    </div>

    <div class="card" style="margin-top: 16px">
      <div class="row" style="gap: 8px; flex-wrap: wrap">
        <div class="seg">
          <button v-for="tab in tabs" :key="tab.value" :class="{ on: status === tab.value }" @click="switchStatus(tab.value)">
            {{ tab.label }}
          </button>
        </div>
        <span class="spacer"></span>
        <input v-model="keyword" class="input" style="max-width: 200px" placeholder="搜推荐人 / 好友 / 手机号"
               @keyup.enter="load" />
        <button class="btn btn-sm" @click="load">查询</button>
      </div>

      <div v-if="!items.length" class="empty" style="margin-top: 12px">
        <b>还没有转介绍记录</b>
        点右上角「发起转介绍」登记，系统会自动建一条线索跟进
      </div>
      <div v-else class="table-wrap" style="margin-top: 10px">
        <table class="table">
          <thead>
          <tr>
            <th>推荐人</th>
            <th>被推荐学员</th>
            <th>状态</th>
            <th>奖励</th>
            <th>发起时间</th>
            <th style="text-align: right">操作</th>
          </tr>
          </thead>
          <tbody>
          <tr v-for="item in items" :key="item.id">
            <td>
              <div class="name">{{ item.referrerName || '—' }}</div>
              <div class="small muted">
                {{ item.referrerPhone || '未填手机号' }}
                <template v-if="item.referrerCode"> · 推荐码 {{ item.referrerCode }}</template>
              </div>
            </td>
            <td>
              <div>{{ item.friendName }}</div>
              <div class="small muted">{{ item.friendPhone }}</div>
            </td>
            <td>
              <span class="tag" :class="tone(item.status)">{{ item.statusLabel }}</span>
              <div v-if="item.studentName" class="small muted" style="margin-top: 3px">
                已签约：{{ item.studentName }}
              </div>
            </td>
            <td>
              <div class="small">{{ rewardText(item) }}</div>
              <div v-if="item.rewardedAt" class="small muted">{{ item.rewardedAt }}</div>
            </td>
            <td class="small muted">{{ formatTime(item.createdAt) }}</td>
            <td style="text-align: right">
              <div class="row" style="gap: 5px; justify-content: flex-end">
                <button v-if="item.leadId" class="btn btn-sm" @click="goLead(item.leadId)">看线索</button>
                <button v-if="canManage && item.status === 'PENDING'" class="btn btn-sm"
                        @click="markArrived(item)">标记到访</button>
                <button v-if="canManage && ['PENDING', 'ARRIVED'].includes(item.status)" class="btn btn-sm"
                        @click="markInvalid(item)">标记失效</button>
                <button v-if="canManage && item.canReward" class="btn btn-sm btn-primary" @click="openReward(item)">
                  发放奖励
                </button>
                <span v-else-if="item.status === 'PENDING'" class="small muted">等签约</span>
              </div>
            </td>
          </tr>
          </tbody>
        </table>
      </div>
    </div>

    <Drawer :open="createOpen" title="发起转介绍" @close="createOpen = false">
      <div class="stack">
        <div class="field">
          <label>推荐人（在读学员）</label>
          <select v-model="form.referrerStudentId" class="select">
            <option :value="null">非在读学员，手动填写</option>
            <option v-for="s in students" :key="s.id" :value="s.id">
              {{ s.name }} · {{ s.parentName || '家长' }} {{ s.parentPhone || '' }}
            </option>
          </select>
          <div class="small muted" style="margin-top: 4px">
            选择在读学员后，推荐码会随线索带出，奖励课时直接打到该学员账户
          </div>
        </div>
        <div v-if="!form.referrerStudentId" class="field-row">
          <div class="field"><label>推荐人姓名</label><input v-model="form.referrerName" class="input" placeholder="如 乐乐妈妈" /></div>
          <div class="field"><label>推荐人电话</label><input v-model="form.referrerPhone" class="input" placeholder="手机号" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>被推荐学员姓名</label><input v-model="form.friendName" class="input" placeholder="如 小雨" /></div>
          <div class="field"><label>被推荐家长电话</label><input v-model="form.friendPhone" class="input" placeholder="手机号" /></div>
        </div>
        <div class="field">
          <label>奖励形式</label>
          <select v-model="form.rewardType" class="select">
            <option value="HOURS">赠课时（默认 {{ summary.defaultRewardHours || 0 }} 课时）</option>
            <option value="CASH">现金红包（默认 {{ summary.defaultRewardAmount || 0 }} 元）</option>
            <option value="GIFT">礼品</option>
          </select>
        </div>
        <div class="field"><label>备注</label><input v-model="form.remark" class="input" placeholder="如 家长转介绍，已约周末试听" /></div>
        <div class="info-line">保存后会立即生成一条「转介绍」来源的线索，顾问在公海/私海直接跟进，签约后回到这里发奖励。</div>
        <div class="row">
          <button class="btn" @click="createOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.friendName.trim() || !form.friendPhone.trim()"
                  @click="submitCreate">
            {{ saving ? '保存中…' : '保存并建线索' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="rewardOpen" title="发放转介绍奖励" @close="rewardOpen = false">
      <div class="stack" v-if="current">
        <div class="info-line">
          推荐人 {{ current.referrerName || '—' }} · 被推荐学员 {{ current.friendName }} 已签约
        </div>
        <div class="field">
          <label>奖励形式</label>
          <select v-model="rewardForm.rewardType" class="select">
            <option value="HOURS">赠课时</option>
            <option value="CASH">现金红包</option>
            <option value="GIFT">礼品</option>
          </select>
        </div>
        <div v-if="rewardForm.rewardType === 'HOURS'" class="field">
          <label>奖励课时</label>
          <input v-model.number="rewardForm.rewardHours" type="number" min="1" class="input" />
          <div class="small muted" style="margin-top: 4px">发放后直接进入推荐学员的课时账户，可在「收费与课时」查流水</div>
        </div>
        <div v-if="rewardForm.rewardType === 'CASH'" class="field">
          <label>礼金金额（元）</label>
          <input v-model.number="rewardForm.rewardAmount" type="number" min="1" class="input" />
        </div>
        <div class="field"><label>发放备注</label><input v-model="rewardForm.rewardRemark" class="input" placeholder="如 转介绍奖励已发" /></div>
        <div class="row">
          <button class="btn" @click="rewardOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving" @click="submitReward">
            {{ saving ? '发放中…' : '确认发放' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const router = useRouter()
const auth = useAuthStore()
const toast = ref('')
const status = ref('ALL')
const keyword = ref('')
const items = ref([])
const summary = ref({})
const students = ref([])
const createOpen = ref(false)
const rewardOpen = ref(false)
const saving = ref(false)
const current = ref(null)

const tabs = [
  { value: 'ALL', label: '全部' },
  { value: 'PENDING', label: '待跟进' },
  { value: 'ARRIVED', label: '已到访' },
  { value: 'SIGNED', label: '待奖励' },
  { value: 'REWARDED', label: '已奖励' },
  { value: 'INVALID', label: '已失效' }
]

const form = reactive({
  referrerStudentId: null, referrerName: '', referrerPhone: '',
  friendName: '', friendPhone: '', rewardType: 'HOURS', remark: ''
})
const rewardForm = reactive({ rewardType: 'HOURS', rewardHours: 4, rewardAmount: 0, rewardRemark: '' })

const canManage = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}
const tone = (s) => ({
  PENDING: 'tag-plain', ARRIVED: 'tag-amber', SIGNED: 'tag-jade', REWARDED: 'tag-jade', INVALID: 'tag-cinnabar'
}[s] || 'tag-plain')

const formatTime = (value) => {
  if (!value) return '—'
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return String(value).replace('T', ' ').slice(0, 16)
  const pad = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

const rewardText = (item) => {
  if (item.status !== 'REWARDED') {
    return item.rewardType === 'HOURS' ? `计划赠 ${item.rewardHours || 0} 课时`
      : item.rewardType === 'CASH' ? `计划礼金 ${item.rewardAmount || 0} 元` : '计划送礼品'
  }
  if (item.rewardType === 'HOURS') return `已赠 ${item.rewardHours || 0} 课时`
  if (item.rewardType === 'CASH') return `已发礼金 ${item.rewardAmount || 0} 元`
  return '已送礼品'
}

const load = async () => {
  try {
    const data = await api.referrals({ status: status.value, keyword: keyword.value || undefined })
    items.value = data.items || []
    summary.value = data.summary || {}
  } catch (e) {
    notify(e.message)
  }
}

const switchStatus = (value) => {
  status.value = value
  load()
}

const openCreate = async () => {
  Object.assign(form, {
    referrerStudentId: null, referrerName: '', referrerPhone: '',
    friendName: '', friendPhone: '', rewardType: 'HOURS', remark: ''
  })
  createOpen.value = true
  if (!students.value.length) {
    try {
      students.value = await api.students({})
    } catch (e) { /* 学员列表加载失败时仍可手工填写 */ }
  }
}

const submitCreate = async () => {
  saving.value = true
  try {
    await api.createReferral({ ...form })
    notify('转介绍已登记，线索已进入线索池')
    createOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openReward = (item) => {
  current.value = item
  rewardForm.rewardType = item.rewardType || 'HOURS'
  rewardForm.rewardHours = item.rewardHours || summary.value.defaultRewardHours || 4
  rewardForm.rewardAmount = item.rewardAmount || summary.value.defaultRewardAmount || 0
  rewardForm.rewardRemark = ''
  rewardOpen.value = true
}

const submitReward = async () => {
  saving.value = true
  try {
    await api.rewardReferral(current.value.id, { ...rewardForm })
    notify('奖励已发放')
    rewardOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const markArrived = async (item) => {
  try {
    await api.updateReferralStatus(item.id, 'ARRIVED')
    notify('已标记到访')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const markInvalid = async (item) => {
  if (!window.confirm(`把「${item.friendName}」这条转介绍标记为失效？`)) return
  try {
    await api.updateReferralStatus(item.id, 'INVALID')
    notify('已标记失效')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const goLead = (leadId) => router.push({ path: '/pc/leads', query: { leadId } })

onMounted(load)
</script>

<style scoped>
.stat-grid { display: grid; grid-template-columns: repeat(6, 1fr); gap: 10px; }
.stat-card { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; display: flex; align-items: baseline; gap: 6px; flex-wrap: wrap; }
.stat-card span { font-size: 11.5px; color: var(--ink-3); width: 100%; }
.stat-card b { font-family: var(--num); font-size: 21px; color: var(--pine-deep); }
.stat-card i { font-style: normal; font-size: 11px; color: var(--ink-3); }
@media (max-width: 1100px) {
  .stat-grid { grid-template-columns: repeat(3, 1fr); }
}
@media (max-width: 860px) {
  .stat-grid { grid-template-columns: repeat(2, 1fr); }
  .seg button { flex: 1 0 auto; }
}
</style>
