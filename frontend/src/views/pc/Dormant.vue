<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">沉睡客户</div>
        <div class="page-sub">
          超过 {{ stats.inactiveDays || 30 }} 天未跟进且未成交、试听后 {{ stats.trialDays || 14 }} 天未转化的客户自动进入沉睡；
          可一键生成待办、推荐话术，并按开关通过企微、短信触达家长
        </div>
      </div>
      <div class="page-actions">
        <button v-if="isManager" class="btn btn-sm" :disabled="previewLoading" @click="openPreview">
          {{ previewLoading ? '计算中…' : '影响面预览' }}
        </button>
        <button v-if="isManager" class="btn btn-sm" :disabled="scanning" @click="scan">
          {{ scanning ? '扫描中…' : '立即扫描' }}
        </button>
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <div class="grid grid-4">
      <div class="metric accent">
        <div class="m-label">沉睡客户</div>
        <div class="m-value">{{ stats.total || 0 }}<small>人</small></div>
        <div class="m-hint">仍在负责人名下，等待唤醒</div>
      </div>
      <div class="metric">
        <div class="m-label">长期未跟进</div>
        <div class="m-value">{{ stats.inactive || 0 }}<small>人</small></div>
        <div class="m-hint">超过 {{ stats.inactiveDays || 30 }} 天没有有效跟进</div>
      </div>
      <div class="metric">
        <div class="m-label">试听未转化</div>
        <div class="m-value">{{ stats.trial || 0 }}<small>人</small></div>
        <div class="m-hint">试听后 {{ stats.trialDays || 14 }} 天仍未报名</div>
      </div>
      <div class="metric">
        <div class="m-label">本月已唤醒</div>
        <div class="m-value">{{ stats.wokenThisMonth || 0 }}<small>人</small></div>
        <div class="m-hint">待办 {{ stats.pendingTodos || 0 }} 条待跟进</div>
      </div>
    </div>

    <div class="card pad-sm" style="margin-top: 14px">
      <div class="row" style="gap: 10px; flex-wrap: wrap">
        <div class="seg">
          <button :class="{ on: filter.type === 'ALL' }" @click="setType('ALL')">全部沉睡</button>
          <button :class="{ on: filter.type === 'INACTIVE' }" @click="setType('INACTIVE')">长期未跟进</button>
          <button :class="{ on: filter.type === 'TRIAL' }" @click="setType('TRIAL')">试听未转化</button>
        </div>
        <select v-if="isManager" v-model="filter.ownerId" class="select" style="width: 160px" @change="search">
          <option :value="null">全部负责人</option>
          <option v-for="m in staffList" :key="m.id" :value="m.id">{{ m.name }}</option>
        </select>
        <input v-model.trim="filter.keyword" class="input" style="width: 200px"
               placeholder="孩子 / 家长 / 手机号" @keyup.enter="search" />
        <button class="btn btn-sm btn-primary" @click="search">查询</button>
        <button class="btn btn-sm" @click="reset">重置</button>
        <span class="spacer"></span>
      </div>
      <!-- 当前生效策略：自动触达开关、回收天数与判定规则一眼可见 -->
      <div class="row" style="gap: 8px; flex-wrap: wrap; margin-top: 10px; padding-top: 10px; border-top: 1px dashed var(--line-2)">
        <span class="small muted">当前策略</span>
        <span class="tag" :class="stats.wakeWecomEnabled ? 'tag-jade' : 'tag-plain'">
          企微自动触达：{{ stats.wakeWecomEnabled ? '已开启' : '关闭' }}
        </span>
        <span class="tag" :class="stats.wakeSmsEnabled ? 'tag-jade' : 'tag-plain'">
          短信自动触达：{{ stats.wakeSmsEnabled ? '已开启' : '关闭' }}
        </span>
        <span class="tag" :class="Number(stats.recycleDays) > 0 ? 'tag-amber' : 'tag-plain'">
          回收天数：{{ Number(stats.recycleDays) > 0 ? stats.recycleDays + ' 天' : '不回收' }}
        </span>
        <span class="small muted">
          判定：{{ stats.inactiveDays || 30 }} 天未跟进且未成交 / 试听后 {{ stats.trialDays || 14 }} 天未转化
        </span>
      </div>
      <div v-if="onlyRemind" class="info-line" style="margin-top: 8px">
        当前仅提醒，不会自动触达/回收
      </div>
    </div>

    <div class="card" style="margin-top: 14px; padding: 0; overflow: hidden">
      <div class="table-wrap">
        <table class="table">
          <thead>
          <tr>
            <th>客户</th>
            <th>负责人</th>
            <th>来源 / 阶段</th>
            <th>沉睡类型</th>
            <th>沉睡天数</th>
            <th>最近跟进</th>
            <th>唤醒</th>
            <th style="text-align: right">操作</th>
          </tr>
          </thead>
          <tbody>
          <tr v-for="row in items" :key="row.id">
            <td>
              <div class="name">{{ row.childName }}</div>
              <div class="small muted">
                {{ row.parentName || '未填家长' }} · {{ row.phone || '无手机号' }}
              </div>
            </td>
            <td class="small">{{ row.ownerName || '—' }}</td>
            <td>
              <div class="small">{{ row.source || '未知来源' }}</div>
              <div class="small muted">{{ stageName(row.stage) }}</div>
            </td>
            <td>
              <span class="tag" :class="row.dormantType === 'TRIAL' ? 'tag-cinnabar' : 'tag-amber'">
                {{ row.dormantTypeName }}
              </span>
              <div v-if="row.trialDate" class="small muted" style="margin-top: 3px">
                试听 {{ String(row.trialDate).slice(0, 10) }}
              </div>
            </td>
            <td>
              <b class="mono">{{ row.dormantDays }}</b><span class="small muted"> 天</span>
            </td>
            <td class="small muted">
              {{ formatTime(row.lastFollowAt) || '从未跟进' }}
            </td>
            <td class="small">
              <span v-if="row.wakeCount">已唤醒 {{ row.wakeCount }} 次</span>
              <span v-else class="muted">未唤醒</span>
              <div v-if="row.wakeAt" class="small muted" style="margin-top: 3px">{{ formatTime(row.wakeAt) }}</div>
            </td>
            <td style="text-align: right">
              <div class="row" style="gap: 5px; justify-content: flex-end">
                <button class="btn btn-sm btn-primary" @click="openWake(row)">唤醒</button>
                <button class="btn btn-sm" @click="goLead(row)">去跟进</button>
                <button class="btn btn-sm btn-ghost" @click="dismiss(row)">忽略</button>
              </div>
            </td>
          </tr>
          <tr v-if="!items.length">
            <td colspan="8">
              <div class="empty">
                <b>暂无沉睡客户</b>
                <template v-if="isManager">点右上角「立即扫描」，按设置里的天数识别沉睡客户</template>
                <template v-else>你负责的客户都还在正常跟进中</template>
              </div>
            </td>
          </tr>
          </tbody>
        </table>
      </div>
      <div v-if="total > 0" class="row" style="padding: 10px 14px; border-top: 1px solid var(--line)">
        <span class="small muted">共 {{ total }} 人 · 第 {{ page }} 页</span>
        <span class="spacer"></span>
        <button class="btn btn-sm" :disabled="page <= 1" @click="turn(-1)">上一页</button>
        <button class="btn btn-sm" :disabled="page * size >= total" @click="turn(1)">下一页</button>
      </div>
    </div>

    <Drawer :open="wakeOpen" title="唤醒沉睡客户" @close="wakeOpen = false">
      <div v-if="current" class="stack">
        <div class="info-line">
          {{ current.childName }} · {{ current.parentName || '未填家长' }} · {{ current.phone || '无手机号' }}<br />
          {{ current.dormantTypeName }} {{ current.dormantDays }} 天，负责人在「{{ current.ownerName || '未分配' }}」
        </div>

        <div class="field">
          <label>唤醒方式</label>
          <div class="stack" style="gap: 8px">
            <button type="button" class="switch-row on" disabled>
              <span class="switch on"><i></i></span>
              <span class="switch-text">
                <b>站内待办 + 话术推荐</b>
                <em class="small muted">生成一条跟进待办，话术在下单可复制</em>
              </span>
            </button>
            <button type="button" class="switch-row" :class="{ on: channels.includes('WECOM'), disabled: !current.externalUserId }"
                    :disabled="!current.externalUserId"
                    @click="toggleChannel('WECOM')">
              <span class="switch" :class="{ on: channels.includes('WECOM') }"><i></i></span>
              <span class="switch-text">
                <b>企微消息</b>
                <em class="small muted">
                  {{ current.externalUserId ? '给已绑定的家长微信发一条唤醒消息' : '该客户还没有绑定企微，无法发送' }}
                </em>
              </span>
            </button>
            <button type="button" class="switch-row" :class="{ on: channels.includes('SMS'), disabled: !validPhone }"
                    :disabled="!validPhone" @click="toggleChannel('SMS')">
              <span class="switch" :class="{ on: channels.includes('SMS') }"><i></i></span>
              <span class="switch-text">
                <b>短信</b>
                <em class="small muted">{{ validPhone ? '给家长手机号发一条唤醒短信' : '手机号无效，无法发送短信' }}</em>
              </span>
            </button>
          </div>
        </div>

        <div class="field">
          <div class="row">
            <label style="margin: 0">推荐话术</label>
            <span class="spacer"></span>
            <button class="btn btn-sm" @click="copyScript">复制话术</button>
          </div>
          <textarea class="textarea" rows="10" readonly :value="current.script"></textarea>
        </div>

        <div class="row">
          <button class="btn" @click="wakeOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="waking" @click="confirmWake">
            {{ waking ? '执行中…' : '确认唤醒' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="previewOpen" title="沉睡规则影响面预览" width="760px" @close="previewOpen = false">
      <div class="stack">
        <div class="info-line">
          按当前规则试算会命中多少客户、名单前 20 条。只读取数据，不会标记沉睡、不会回收，也不会给家长发消息。
        </div>
        <template v-if="preview">
          <div class="grid grid-3">
            <div class="metric accent">
              <div class="m-label">命中沉睡</div>
              <div class="m-value">{{ preview.total || 0 }}<small>人</small></div>
              <div class="m-hint">按当前天数规则命中</div>
            </div>
            <div class="metric">
              <div class="m-label">将新标记沉睡</div>
              <div class="m-value">{{ preview.toFlag || 0 }}<small>人</small></div>
              <div class="m-hint">下次扫描会打沉睡标记并生成待办</div>
            </div>
            <div class="metric">
              <div class="m-label">将回收公海</div>
              <div class="m-value">{{ preview.toRecycle || 0 }}<small>人</small></div>
              <div class="m-hint">
                {{ Number(preview.recycleDays) > 0 ? '沉睡满 ' + preview.recycleDays + ' 天自动回收' : '当前不回收' }}
              </div>
            </div>
          </div>
          <div class="small muted">
            判定：{{ preview.inactiveDays }} 天未跟进且未成交 / 试听后 {{ preview.trialDays }} 天未转化；
            自动触达{{ preview.autoTouch ? '已开启' : '未开启' }}（企微{{ preview.wakeWecomEnabled ? '开' : '关' }}、短信{{ preview.wakeSmsEnabled ? '开' : '关' }}）
          </div>
          <div class="table-wrap">
            <table class="table">
              <thead>
                <tr><th>客户</th><th>负责人</th><th>沉睡类型</th><th>沉睡天数</th><th>本次动作</th></tr>
              </thead>
              <tbody>
                <tr v-for="row in preview.items || []" :key="row.id">
                  <td>
                    <div class="name">{{ row.childName }}</div>
                    <div class="small muted">{{ row.parentName || '未填家长' }} · {{ row.phone || '无手机号' }}</div>
                  </td>
                  <td class="small">{{ row.ownerName || '—' }}</td>
                  <td>
                    <span class="tag" :class="row.dormantType === 'TRIAL' ? 'tag-cinnabar' : 'tag-amber'">
                      {{ row.dormantTypeName }}
                    </span>
                  </td>
                  <td><b class="mono">{{ row.dormantDays }}</b><span class="small muted"> 天</span></td>
                  <td class="small">{{ row.action }}</td>
                </tr>
                <tr v-if="!(preview.items || []).length">
                  <td colspan="5"><div class="empty">当前规则下没有命中沉睡客户</div></td>
                </tr>
              </tbody>
            </table>
          </div>
          <div v-if="Number(preview.total) > (preview.items || []).length" class="small muted">
            仅展示前 {{ (preview.items || []).length }} 条，共命中 {{ preview.total }} 人
          </div>
        </template>
        <div v-else class="empty" style="padding: 16px">正在按当前规则试算…</div>
        <div class="row">
          <span class="spacer"></span>
          <button class="btn" @click="previewOpen = false">关闭</button>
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
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const router = useRouter()
const auth = useAuthStore()
const items = ref([])
const stats = ref({})
const staffList = ref([])
const total = ref(0)
const page = ref(1)
const size = 20
const loading = ref(false)
const scanning = ref(false)
const waking = ref(false)
const wakeOpen = ref(false)
const current = ref(null)
const channels = ref(['TODO'])
const toast = ref('')
const filter = reactive({ type: 'ALL', ownerId: null, keyword: '' })
const previewOpen = ref(false)
const previewLoading = ref(false)
const preview = ref(null)

const isManager = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const validPhone = computed(() => /^1\d{10}$/.test(current.value?.phone || ''))
// 自动触达关闭或回收天数为 0 时，系统只会提醒，不会自动触达/回收
const onlyRemind = computed(() => !(stats.value.wakeWecomEnabled || stats.value.wakeSmsEnabled)
  || !(Number(stats.value.recycleDays) > 0))

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2600)
}

const stageName = (stage) => ({
  NEW: '新线索', CONTACTED: '已联系', BOOKED: '已约试听', ARRIVED: '已到店',
  TRIAL: '试听完成', SIGNED: '已报名', LOST: '已流失'
}[stage] || stage || '—')

const formatTime = (value) => String(value || '').slice(0, 16).replace('T', ' ')

const load = async () => {
  loading.value = true
  try {
    const data = await api.dormantLeads({
      type: filter.type,
      ownerId: filter.ownerId || undefined,
      keyword: filter.keyword || undefined,
      page: page.value,
      size
    })
    items.value = data.items || []
    total.value = data.total || 0
    stats.value = { ...stats.value, ...data }
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const loadStats = async () => {
  try {
    stats.value = { ...stats.value, ...(await api.dormantStats()) }
  } catch (e) {
    if (e.message) notify(e.message)
  }
}

const loadStaff = async () => {
  if (!isManager.value) return
  try {
    const data = await api.staff()
    staffList.value = data.items || []
  } catch (e) { /* 无权限时忽略 */ }
}

const search = () => {
  page.value = 1
  load()
}

const reset = () => {
  filter.type = 'ALL'
  filter.ownerId = null
  filter.keyword = ''
  page.value = 1
  load()
}

const setType = (type) => {
  filter.type = type
  page.value = 1
  load()
}

const turn = (delta) => {
  page.value += delta
  load()
}

const openPreview = async () => {
  previewOpen.value = true
  previewLoading.value = true
  preview.value = null
  try {
    preview.value = await api.dormantPreview()
  } catch (e) {
    notify(e.message)
    previewOpen.value = false
  } finally {
    previewLoading.value = false
  }
}

const scan = async () => {
  scanning.value = true
  try {
    const data = await api.dormantScan()
    notify(`扫描完成：新识别 ${data.flagged || 0} 人，恢复 ${data.recovered || 0} 人，生成待办 ${data.todoCreated || 0} 条`)
    await Promise.all([load(), loadStats()])
  } catch (e) {
    notify(e.message)
  } finally {
    scanning.value = false
  }
}

const openWake = (row) => {
  current.value = row
  // 默认只走站内待办，企微、短信由用户按需勾选，避免一打开就误触达
  channels.value = ['TODO']
  wakeOpen.value = true
}

const toggleChannel = (channel) => {
  if (channel === 'TODO') return
  const index = channels.value.indexOf(channel)
  if (index >= 0) {
    channels.value.splice(index, 1)
  } else {
    channels.value.push(channel)
  }
}

const copyScript = async () => {
  try {
    await navigator.clipboard.writeText(current.value?.script || '')
    notify('话术已复制')
  } catch (e) {
    notify('复制失败，请手动选择文本')
  }
}

const confirmWake = async () => {
  if (!current.value) return
  waking.value = true
  try {
    const data = await api.dormantWake(current.value.id, { channels: channels.value })
    const parts = [data.todo, data.wecom, data.sms].filter(Boolean)
    notify(parts.join('；') || '已生成唤醒待办')
    wakeOpen.value = false
    await Promise.all([load(), loadStats()])
  } catch (e) {
    notify(e.message)
  } finally {
    waking.value = false
  }
}

const dismiss = async (row) => {
  if (!window.confirm(`忽略「${row.childName}」本轮唤醒？仍不跟进，下一个周期会重新进入沉睡。`)) return
  try {
    await api.dormantDismiss(row.id)
    notify('已忽略，本轮不再提醒')
    await Promise.all([load(), loadStats()])
  } catch (e) {
    notify(e.message)
  }
}

const goLead = (row) => router.push({ path: '/pc/leads', query: { open: row.id } })

onMounted(async () => {
  await Promise.all([load(), loadStats(), loadStaff()])
})
</script>
