<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">月结锁定</div>
        <div class="page-sub">锁定已结束月份后报表读快照，锁定月的退费自动进入调整期</div>
      </div>
      <div class="page-actions">
        <input v-model="month" type="month" class="input" style="width: 150px" />
        <button class="btn btn-sm" :disabled="loading" @click="runPrecheck">预检</button>
        <button v-if="canLock && !monthLocked" v-action="'monthClose.lock'" class="btn btn-sm btn-primary" :disabled="loading" @click="openLock">
          锁定该月
        </button>
      </div>
    </div>

    <div v-if="financeOnly" class="card pad-sm" style="margin-bottom: 12px">
      <span class="small muted">财务角色只读：可查看预检、快照与日志，锁定 / 解锁由校长或平台管理员操作。</span>
    </div>

    <div v-if="precheck" class="card pad-sm" style="margin-bottom: 14px">
      <div class="row">
        <b class="card-title">预检结果 · {{ month }}</b>
        <span class="spacer"></span>
        <span class="tag" :class="precheck.status === 'LOCKED' ? 'tag-jade' : 'tag-amber'">
          {{ precheck.status === 'LOCKED' ? '已锁定' : '未锁定' }}
        </span>
      </div>
      <div v-if="precheck.snapshot" class="grid grid-4" style="margin-top: 10px">
        <div class="metric">
          <div class="m-label">毛实收</div>
          <div class="m-value">￥{{ money(precheck.snapshot.grossReceived) }}</div>
        </div>
        <div class="metric">
          <div class="m-label">退费</div>
          <div class="m-value">￥{{ money(precheck.snapshot.refunded) }}</div>
        </div>
        <div class="metric accent">
          <div class="m-label">净营收</div>
          <div class="m-value">￥{{ money(precheck.snapshot.netReceived) }}</div>
        </div>
        <div class="metric">
          <div class="m-label">有效订单</div>
          <div class="m-value">{{ precheck.snapshot.orderCount || 0 }}<small>单</small></div>
        </div>
      </div>
      <div v-if="(precheck.warnings || []).length" class="stack" style="margin-top: 10px">
        <div v-for="w in precheck.warnings" :key="w.code" class="row"
             :style="{ color: w.level === 'WARN' || w.level === 'BLOCK' ? 'var(--cinnabar)' : 'inherit' }">
          <span class="tag" :class="w.level === 'INFO' ? 'tag-plain' : 'tag-cinnabar'">{{ w.level }}</span>
          <span class="small">{{ w.message }}（{{ w.count }} 项）</span>
        </div>
      </div>
      <div v-else class="small muted" style="margin-top: 8px">没有预检警告，可直接锁定。</div>
    </div>

    <div class="card pad-sm">
      <div class="row">
        <b class="card-title">月结记录</b>
        <span class="spacer"></span>
        <span class="small muted">锁定后报表读快照，解锁需写明原因并留痕</span>
      </div>
      <div v-if="rows.length" class="table-wrap" style="margin-top: 10px">
        <table class="table">
          <thead>
            <tr>
              <th>月份</th><th>状态</th><th>毛实收</th><th>退费</th><th>净营收</th>
              <th>有效订单</th><th>锁定时间</th><th>重锁次数</th><th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.month">
              <td class="mono">{{ row.month }}</td>
              <td>
                <span class="tag" :class="row.status === 'LOCKED' ? 'tag-jade' : 'tag-plain'">
                  {{ row.status === 'LOCKED' ? '已锁定' : '已解锁' }}
                </span>
              </td>
              <td class="mono">￥{{ money(row.grossReceived) }}</td>
              <td class="mono" style="color: var(--cinnabar)">￥{{ money(row.refunded) }}</td>
              <td class="mono">￥{{ money(row.netReceived) }}</td>
              <td class="mono">{{ row.orderCount || 0 }}</td>
              <td class="small muted">{{ (row.lockedAt || '').replace('T', ' ').slice(0, 16) || '-' }}</td>
              <td class="mono">{{ row.relockCount || 0 }}</td>
              <td>
                <div class="row" style="gap: 4px">
                  <button class="btn btn-sm btn-ghost" @click="viewLogs(row.month)">日志</button>
                  <button v-if="canLock && row.status === 'LOCKED'" class="btn btn-sm"
                          :disabled="loading" v-action="'monthClose.unlock'" @click="openUnlock(row)">解锁</button>
                  <button v-if="canLock && row.status === 'OPEN'" class="btn btn-sm btn-primary"
                          :disabled="loading" v-action="'monthClose.lock'" @click="relock(row)">重新锁定</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">还没有月结记录，选择月份预检后即可锁定</div>
    </div>

    <Drawer :open="lockOpen" :title="'锁定月结 · ' + month" @close="lockOpen = false">
      <div class="stack">
        <div class="info-line">锁定后该月订单禁止补录、课酬禁止生成 / 确认 / 发放，报表改为读取快照。</div>
        <div class="field">
          <label>锁定原因{{ forceRequired ? '（必填，存在预检提醒）' : '（可选）' }}</label>
          <textarea v-model.trim="lockForm.reason" class="input" rows="3"
                    placeholder="如：11 月账已核对完毕"></textarea>
        </div>
        <div class="row">
          <span class="small muted">锁定后报表读快照，如需重算可先解锁（需填写不少于 10 个字的原因）</span>
          <span class="spacer"></span>
          <button class="btn" @click="lockOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="loading || (forceRequired && !lockForm.reason)"
                  @click="submitLock">确认锁定</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="unlockOpen" :title="'解锁月结 · ' + (unlockTarget?.month || '')" @close="unlockOpen = false">
      <div class="stack">
        <div class="info-line">解锁后该月恢复实时计算，历史快照仍保留在日志中。</div>
        <div class="field">
          <label>解锁原因（不少于 10 个字）</label>
          <textarea v-model.trim="unlockForm.reason" class="input" rows="3"
                    placeholder="如：11 月发现漏录一单，需要解锁后补录并重新锁定"></textarea>
        </div>
        <div class="row">
          <span class="small muted">{{ unlockForm.reason.length }} / 10</span>
          <span class="spacer"></span>
          <button class="btn" @click="unlockOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="loading || unlockForm.reason.length < 10"
                  @click="submitUnlock">确认解锁</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="logsOpen" :title="'月结日志 · ' + logsMonth" width="620px" @close="logsOpen = false">
      <div v-if="logs.length" class="stack">
        <div v-for="log in logs" :key="log.id" class="card pad-sm">
          <div class="row">
            <span class="tag" :class="log.action === 'UNLOCK' ? 'tag-amber' : 'tag-jade'">
              {{ log.action === 'UNLOCK' ? '解锁' : (log.action === 'RELOCK' ? '重锁' : '锁定') }}
            </span>
            <span class="small muted">{{ (log.createdAt || '').replace('T', ' ').slice(0, 16) }}</span>
            <span class="spacer"></span>
            <span class="small muted">操作人 {{ log.operatorName || log.operatorId }}</span>
          </div>
          <div class="small" style="margin-top: 4px">{{ log.reason || '—' }}</div>
          <details v-if="log.snapshotJson" class="small muted" style="margin-top: 4px">
            <summary style="cursor: pointer">快照明细（点击展开）</summary>
            <pre class="mono" style="white-space: pre-wrap; word-break: break-all; margin: 6px 0 0">{{ prettyJson(log.snapshotJson) }}</pre>
          </details>
        </div>
      </div>
      <div v-else class="empty">该月还没有操作日志</div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
// 财务只读：锁定 / 解锁只给校长与平台管理员
const canLock = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const financeOnly = computed(() => auth.user?.role === 'FINANCE')

const previousMonth = () => {
  const d = new Date()
  d.setDate(1)
  d.setMonth(d.getMonth() - 1)
  return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0')
}

const month = ref(previousMonth())
const rows = ref([])
const precheck = ref(null)
const loading = ref(false)
const toast = ref('')
const lockOpen = ref(false)
const unlockOpen = ref(false)
const logsOpen = ref(false)
const logs = ref([])
const logsMonth = ref('')
const unlockTarget = ref(null)
const lockForm = reactive({ reason: '' })
const unlockForm = reactive({ reason: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => { if (toast.value === text) toast.value = '' }, 2600)
}
const money = (value) => Number(value || 0).toFixed(2)
const forceRequired = computed(() => (precheck.value?.warnings || [])
  .some((w) => w.level === 'WARN' || w.level === 'BLOCK'))
// 当前月份已锁定时不再显示「锁定该月」，避免重复锁定入口
const monthLocked = computed(() => precheck.value?.month === month.value && precheck.value?.status === 'LOCKED')
const prettyJson = (value) => {
  try {
    return JSON.stringify(typeof value === 'string' ? JSON.parse(value) : value, null, 2)
  } catch (e) {
    return value
  }
}

const loadList = async () => {
  try {
    rows.value = await api.monthCloseList({})
  } catch (e) {
    notify(e.message)
  }
}

const runPrecheck = async () => {
  if (!month.value) {
    notify('请选择月份')
    return null
  }
  loading.value = true
  try {
    precheck.value = await api.monthClosePrecheck(month.value)
    return precheck.value
  } catch (e) {
    notify(e.message)
    precheck.value = null
    return null
  } finally {
    loading.value = false
  }
}

// 已解锁的月份重新锁定：先把月份切过去并预检，预检通过后直接打开锁定抽屉
const relock = async (row) => {
  month.value = row.month
  const data = await runPrecheck()
  if (data) openLock()
}

const openLock = () => {
  if (!canLock.value) return
  if (!precheck.value || precheck.value.month !== month.value) {
    runPrecheck().then((data) => { if (data) openLock() })
    return
  }
  if (precheck.value.status === 'LOCKED') {
    notify('该月已锁定')
    return
  }
  lockForm.reason = ''
  lockOpen.value = true
}

const submitLock = async () => {
  loading.value = true
  try {
    await api.lockMonth(month.value, { force: forceRequired.value, reason: lockForm.reason || null })
    notify(`${month.value} 已锁定`)
    lockOpen.value = false
    await Promise.all([loadList(), runPrecheck()])
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const openUnlock = (row) => {
  unlockTarget.value = row
  unlockForm.reason = ''
  unlockOpen.value = true
}

const submitUnlock = async () => {
  if (!unlockTarget.value || unlockForm.reason.length < 10) {
    notify('解锁原因不少于 10 个字')
    return
  }
  loading.value = true
  try {
    await api.unlockMonth(unlockTarget.value.month, { reason: unlockForm.reason })
    notify(`${unlockTarget.value.month} 已解锁`)
    unlockOpen.value = false
    await loadList()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const viewLogs = async (targetMonth) => {
  logsMonth.value = targetMonth
  logsOpen.value = true
  logs.value = []
  try {
    logs.value = await api.monthCloseLogs(targetMonth)
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  await loadList()
  const locked = rows.value.find((row) => row.status === 'LOCKED')
  if (locked) month.value = locked.month
  await runPrecheck()
})
</script>
