<template>
  <div class="m-page">
    <!-- 统计三卡与阶段筛选合并成一行 chips，首屏只留一条筛选带 -->
    <div class="filter-chips">
      <button v-for="c in chips" :key="c.value" class="chip" :class="{ on: priority === c.value }"
              :aria-pressed="priority === c.value" @click="setPriority(c.value)">
        {{ c.label }}<b v-if="chipCount(c) !== null">{{ chipCount(c) }}</b>
      </button>
    </div>
    <p class="scope-hint">{{ scopeHint }}</p>

    <div class="search-row">
      <label class="search-box">
        <Icon name="search" :size="15" />
        <input v-model.trim="keyword" type="search" class="search-input" placeholder="搜索孩子 / 家长 / 电话"
               aria-label="搜索线索：孩子姓名、家长称呼或电话" />
      </label>
      <button class="btn btn-sm sort-btn" :class="{ 'btn-pine': sortDir }" :aria-label="sortLabel" @click="toggleSort">
        {{ sortLabel }}
      </button>
    </div>

    <div class="m-list">
      <div v-for="lead in sortedItems" :key="lead.id" class="m-row lead-row"
           :class="'p-' + (lead.priority || 'normal').toLowerCase()">
        <button class="lead-main" @click="goDetail(lead)">
          <div class="avatar" :style="{ background: lead.intentLevel === 'A' ? 'var(--cinnabar)' : 'var(--pine)' }">
            {{ (lead.childName || '?').slice(0, 1) }}
          </div>
          <div class="meta">
            <b>
              {{ lead.childName }}
              <span class="tag" :class="stageClass(lead.stage)">{{ stageName(lead.stage) }}</span>
              <span v-if="lead.priority === 'URGENT' && (lead.overdueDays || 0) >= 3" class="tag tag-cinnabar">急</span>
              <span v-else-if="lead.priority === 'NEW'" class="tag tag-amber">新</span>
            </b>
            <span>{{ lead.parentName }} · {{ sourceName(lead.source) }} · {{ lead.intentLevel }} 级 · {{ lead.intentScore || 0 }} 分<template v-if="showOwner(lead)"> · 负责人 {{ lead.ownerName }}</template></span>
            <span class="follow-line" :class="{ overdue: lead.overdueDays > 0 }">
              {{ followText(lead) }}
            </span>
          </div>
        </button>
        <div class="right">
          <span class="tag tag-amber" v-if="lead.inPool">公海未分配</span>
          <span class="small muted">{{ (lead.nextFollowDate || '').slice(5) }}</span>
          <button class="quick-follow" :aria-label="'快速记跟进：' + lead.childName" title="快速记跟进" @click="openFollow(lead)">
            <Icon name="feedback" :size="13" />
          </button>
        </div>
      </div>
      <div v-if="!sortedItems.length" class="empty">{{ priority || keyword ? '没有符合条件的线索' : '还没有线索' }}</div>
    </div>

    <Teleport to="body">
      <div v-if="current" class="sheet-mask" @click.self="closeFollow">
        <div class="sheet follow-sheet" role="dialog" aria-modal="true" aria-labelledby="follow-sheet-title">
          <div class="sheet-grip"></div>
          <div class="row">
            <div class="avatar lg" :style="{ background: 'var(--pine)' }">{{ (current.childName || '?').slice(0, 1) }}</div>
            <div style="min-width: 0">
              <b id="follow-sheet-title" class="sheet-title">
                {{ current.childName }}
                <span class="tag" :class="stageClass(current.stage)">{{ stageName(current.stage) }}</span>
                <span class="tag tag-plain">意向 {{ current.intentScore || 0 }} 分</span>
              </b>
              <div class="small muted">{{ current.parentName }} · <span class="mono">{{ current.phone || '未留电话' }}</span></div>
              <div v-if="current.phoneHistory && current.phoneHistory.length" class="small muted" style="line-height: 1.6">
                历史号码：
                <template v-for="(h, idx) in current.phoneHistory" :key="idx">
                  <a :href="'tel:' + h.phone" class="mono" style="color: var(--pine); text-decoration: underline">{{ h.phone }}</a>
                  <span v-if="idx < current.phoneHistory.length - 1">、</span>
                </template>
              </div>
            </div>
            <span class="spacer"></span>
            <a v-if="current.phone" :href="'tel:' + current.phone" class="btn btn-pine btn-sm"><Icon name="phone" :size="14" /> 拨号</a>
          </div>
          <p class="small muted" style="margin: 10px 0 0">{{ current.remark || '暂无备注' }}</p>

          <div class="row" style="margin-bottom: 8px; margin-top: 14px">
            <b class="small">AI 首响话术</b>
            <span class="spacer"></span>
            <button class="btn btn-sm" @click="opening('warm')">亲切</button>
            <button class="btn btn-sm" @click="opening('pro')">专业</button>
          </div>
          <AiBlock :text="script" :evidences="evidences" :source="source" :loading="openingLoading" />

          <div class="m-sec">通话小结</div>
          <div class="result-grid">
            <button v-for="r in callResults" :key="r.value" class="result-btn" :class="{ on: callForm.result === r.value }" @click="callForm.result = r.value">{{ r.label }}</button>
          </div>
          <div class="row" style="margin-top: 10px">
            <button v-for="f in followOptions" :key="f.label" class="btn btn-sm" :class="{ 'btn-pine': callForm.followLabel === f.label }" @click="pickFollow(f)">{{ f.label }}</button>
          </div>
          <textarea v-model="callForm.remark" class="textarea" style="margin-top: 10px" placeholder="备注（选填）：记录家长关注点、顾虑或约定事项"></textarea>
          <button class="btn btn-primary btn-block" style="margin-top: 10px" :disabled="!callForm.result || saving" @click="submit">
            {{ saving ? '保存中…' : '保存小结' }}
          </button>
          <div v-if="!callForm.result" class="disabled-reason">请先选择通话结果</div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import AiBlock from '../../components/AiBlock.vue'
import Toast from '../../components/Toast.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

// 筛选 chips：全部 / 逾期 / 今日 / 待首响 / 公海。
// 个人待办（逾期、今日、待首响）与角标、PC 线索页头共用后端同一组统计字段，
// 公海只作为可认领资源单独展示，不计入任何顾问的个人逾期
const chips = [
  { value: '', label: '全部' },
  { value: 'URGENT', label: '逾期', countKey: 'leadsUrgent' },
  { value: 'TODAY', label: '今日', countKey: 'leadsToday' },
  { value: 'FIRST_RESPONSE', label: '待首响', countKey: 'leadsFirstResponse' },
  { value: 'PUBLIC', label: '公海', countKey: 'publicCount', pool: 'PUBLIC' }
]
const callResults = [
  { value: 'connected_intent', label: '接通 · 有意向' },
  { value: 'connected_no_intent', label: '接通 · 暂无意向' },
  { value: 'no_answer', label: '未接通' },
  { value: 'wechat_added', label: '已加微信' }
]
const followOptions = [
  { label: '明天', days: 1 }, { label: '3 天后', days: 3 }, { label: '下周', days: 7 }, { label: '不跟了', days: null }
]

const priority = ref('')
const keyword = ref('')
// 排序三态：默认（后端按着急/新线索排）→ 意向分高到低 → 意向分低到高
const sortDir = ref('')
const counts = ref({})
const items = ref([])
const current = ref(null)
const script = ref('')
const evidences = ref([])
const source = ref('')
const openingLoading = ref(false)
const saving = ref(false)
const toast = ref('')
const callForm = reactive({ result: '', followLabel: '', nextFollow: '', remark: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const sortLabel = computed(() => ({ '': '意向分排序', desc: '意向分 高→低', asc: '意向分 低→高' }[sortDir.value]))

const sortedItems = computed(() => {
  if (!sortDir.value) return items.value
  const dir = sortDir.value === 'desc' ? -1 : 1
  return [...items.value].sort((a, b) => (Number(a.intentScore || 0) - Number(b.intentScore || 0)) * dir)
})

const load = async () => {
  try {
    const isPublic = chips.find((c) => c.value === priority.value)?.pool === 'PUBLIC'
    const page = await api.leads({
      priority: isPublic ? 'PUBLIC_OPEN' : (priority.value || undefined),
      pool: isPublic ? 'PUBLIC' : undefined,
      keyword: keyword.value || undefined,
      page: 1,
      size: 100
    })
    items.value = page.items || []
  } catch (e) {
    notify(e.message)
  }
}

const loadCounts = async () => {
  try {
    counts.value = await api.mobileBadges()
  } catch (e) {
    counts.value = {}
  }
}

// 全部 chip 不显示数量，其余直接取移动端角标里的同名统计
const chipCount = (chip) => (chip.countKey ? Number(counts.value[chip.countKey] || 0) : null)

// 口径说明写在 chips 下方，顾问不用猜 6 和 1 的关系
const scopeHint = computed(() => {
  const team = ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role)
  if (priority.value === 'PUBLIC') return '公海线索未分配负责人，只做认领与滞留提醒，不计入任何人的逾期'
  if (priority.value === 'URGENT') return team ? '校区口径：含所有顾问与公海未分配的已逾期任务' : '只看我负责的线索，公海不计入我的逾期'
  if (priority.value === 'TODAY') return team ? '校区口径：今天到期的跟进任务' : '只看我负责、今天到期的跟进任务'
  if (priority.value === 'FIRST_RESPONSE') return team ? '校区口径：新线索还没完成第一次有效联系' : '只看我负责、还没完成首次有效联系的新线索'
  return team ? '全部线索：含我的、其他顾问与公海未分配' : '我的线索 + 公海未分配；公海会在行内标注'
})

const showOwner = (lead) => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role)
  && !lead.inPool && lead.ownerName

const setPriority = (value) => {
  priority.value = value
  load()
}

const toggleSort = () => {
  sortDir.value = sortDir.value === '' ? 'desc' : (sortDir.value === 'desc' ? 'asc' : '')
}

const followText = (lead) => {
  if (lead.overdueDays > 0) return `逾期 ${lead.overdueDays} 天未跟进`
  if (lead.dueToday) return '今日需回访'
  if (lead.firstResponse) return '新线索，待首次响应'
  if (lead.lastFollowAt) return '已跟进，等待下次回访'
  return '新线索，还没联系过'
}

const goDetail = (lead) => {
  router.push(`/m/leads/${lead.id}`)
}

// 快速记跟进：进入跟进抽屉，仍复用原来的通话小结链路
const openFollow = async (lead) => {
  script.value = ''
  evidences.value = []
  Object.assign(callForm, { result: '', followLabel: '', nextFollow: '', remark: '' })
  current.value = lead
  try {
    current.value = await api.lead(lead.id)
  } catch (e) {
    notify(e.message)
  }
}

const closeFollow = () => {
  current.value = null
}

const opening = async (tone) => {
  openingLoading.value = true
  try {
    const data = await api.salesOpening({ leadId: current.value.id, tone })
    script.value = data.script
    evidences.value = data.evidences || []
    source.value = data.source
  } catch (e) {
    notify(e.message)
  } finally {
    openingLoading.value = false
  }
}

const pickFollow = (f) => {
  callForm.followLabel = f.label
  if (f.days === null) {
    callForm.nextFollow = ''
    return
  }
  const d = new Date()
  d.setDate(d.getDate() + f.days)
  callForm.nextFollow = d.toISOString().slice(0, 10)
}

const submit = async () => {
  saving.value = true
  try {
    await api.addCall(current.value.id, { ...callForm })
    notify('通话小结已保存')
    closeFollow()
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const sourceName = (s) => ({ DOUYIN: '抖音', WECHAT: '微信', REFERRAL: '转介绍', WALKIN: '到店', MEITUAN: '美团' }[s] || s)
const stageName = (s) => ({ NEW: '新线索', CONTACTED: '已联系', BOOKED: '已约试听', ARRIVED: '已到店', TRIAL: '试听', SIGNED: '已报名', LOST: '流失' }[s] || s)
const stageClass = (s) => ({ SIGNED: 'tag-jade', NEW: 'tag-cinnabar', LOST: 'tag-plain' }[s] || 'tag-amber')

// 搜索防抖：输入停顿 300ms 再请求，避免每敲一个字都打一次接口
let searchTimer = null
watch(keyword, () => {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(load, 300)
})

onMounted(async () => {
  window.addEventListener('keydown', onKeydown)
  await Promise.all([load(), loadCounts()])
  // 从企微聊天跳转过来时进入线索详情页
  const openId = route.query.open
  if (openId) {
    router.replace(`/m/leads/${Number(openId)}`)
  }
})

// 跟进抽屉支持 Esc 关闭，键盘用户不必只能点遮罩
const onKeydown = (e) => {
  if (e.key === 'Escape' && current.value) closeFollow()
}

onBeforeUnmount(() => {
  clearTimeout(searchTimer)
  window.removeEventListener('keydown', onKeydown)
})
</script>

<style scoped>
.filter-chips { display: flex; gap: 8px; overflow-x: auto; padding-bottom: 2px; margin-bottom: 8px; }
/* 筛选 chips 命中区统一 44px（宽高都不小于 44），横向滚动不会被挤坏 */
.chip { flex: none; display: inline-flex; align-items: center; justify-content: center; gap: 4px; height: 44px; min-height: 44px; min-width: 44px; padding: 0 14px; border-radius: 999px; border: 1px solid var(--line); background: var(--card); color: var(--ink-2); font-size: 12.5px; }
.chip b { font-family: var(--num); font-size: 12.5px; color: var(--ink-3); }
.chip.on { border-color: var(--pine); background: var(--jade-soft); color: var(--pine-deep); font-weight: 600; }
.chip.on b { color: var(--pine-deep); }
.scope-hint { margin: -2px 2px 8px; font-size: 10.5px; line-height: 1.6; color: var(--ink-3); }
.search-row { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; }
.search-box { flex: 1; min-width: 0; display: flex; align-items: center; gap: 6px; height: 36px; padding: 0 10px; border: 1px solid var(--line-2); border-radius: var(--r-sm); background: #fff; color: var(--ink-3); }
.search-box:focus-within { border-color: var(--pine); box-shadow: 0 0 0 3px var(--pine-soft); }
.search-input { flex: 1; min-width: 0; border: none; outline: none; background: transparent; font-size: 13px; color: var(--ink); }
/* 去掉 type=search 自带的清除图标，保持输入框干净 */
.search-input::-webkit-search-cancel-button { display: none; }
.sort-btn { flex: none; height: 36px; }
.lead-row { width: 100%; align-items: stretch; padding: 0; gap: 0; }
.lead-main { flex: 1; min-width: 0; display: flex; align-items: center; gap: 11px; min-height: 44px; padding: 13px 6px 13px 14px; border: none; background: none; text-align: left; color: inherit; }
.lead-main:focus-visible { outline: 2px solid var(--pine); outline-offset: -2px; border-radius: 12px; }
.lead-row.p-urgent { border-left: 3px solid var(--cinnabar); background: #FFFBF8; }
.lead-row.p-today { border-left: 3px solid #C08A2E; }
.lead-row.p-new { border-left: 3px solid #C08A2E; }
.lead-main .meta b { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; }
.lead-row .right { display: flex; flex-direction: column; align-items: flex-end; justify-content: center; gap: 3px; padding: 8px 10px 8px 0; }
.quick-follow { width: 44px; height: 44px; border-radius: var(--r-sm); border: 1px solid var(--line-2); background: #fff; color: var(--pine); display: grid; place-items: center; }
.quick-follow:active { transform: translateY(1px); }
.follow-line { font-size: 10.5px; color: var(--ink-3); }
.follow-line.overdue { color: var(--cinnabar); font-weight: 600; }
.sheet-title { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; font-size: 17px; }
.result-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
.result-btn { border: 1px solid var(--line-2); background: #fff; border-radius: var(--r-sm); padding: 11px 8px; font-size: 12px; }
.result-btn.on { border-color: var(--cinnabar); background: var(--cinnabar-soft); color: var(--cinnabar); font-weight: 600; }
/* 跟进抽屉里的结果卡、跟进 chips 与主按钮统一到 44px 触控高度 */
.follow-sheet .btn, .follow-sheet .result-btn { min-height: 44px; }
.disabled-reason { margin-top: 6px; font-size: 12px; color: var(--cinnabar); text-align: center; }
</style>
