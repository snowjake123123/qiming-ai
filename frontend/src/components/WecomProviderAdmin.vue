<template>
  <div class="stack provider-admin">
    <div class="row" style="flex-wrap: wrap; gap: 8px">
      <div class="chip-tabs" role="tablist" aria-label="微信客服服务商分区">
        <button type="button" role="tab" :aria-selected="subTab === 'config'"
                :class="{ on: subTab === 'config' }" @click="subTab = 'config'">服务商设置</button>
        <button type="button" role="tab" :aria-selected="subTab === 'monitor'"
                :class="{ on: subTab === 'monitor' }" @click="subTab = 'monitor'">
          运行监控<span v-if="alertCount" class="tab-badge">{{ alertCount }}</span>
        </button>
        <button type="button" role="tab" :aria-selected="subTab === 'auth'"
                :class="{ on: subTab === 'auth' }" @click="subTab = 'auth'"
                :title="pendingCleanupCount ? `有 ${pendingCleanupCount} 条授权待清理` : '授权列表（无待清理记录）'">
          授权绑定与批量运维<span v-if="pendingCleanupCount" class="tab-badge">{{ pendingCleanupCount }}</span>
        </button>
      </div>
      <span class="spacer"></span>
      <button type="button" class="btn btn-sm" :disabled="loading" @click="loadAll">
        <Icon name="renew" :size="13" /> {{ loading ? '加载中…' : '刷新' }}
      </button>
    </div>

    <div class="info-line">
      平台级微信客服服务商配置与跨机构运维：这里的服务凭据、回调事件与授权列表对所有机构生效，
      操作前请核对机构名与授权企业，避免误改或误清理其他机构数据。
    </div>

    <!-- 服务商设置：凭据与回调 -->
    <template v-if="subTab === 'config'">
      <div class="info-line">
        服务ID / Secret / 回调 Token / EncodingAESKey 数据库加密存储、接口脱敏只写不读。
        保存服务配置并完成测试服务联调 → 微信客服管理后台提交上线审核 → 审核通过后发布到现网。
      </div>
      <div class="field">
        <label>服务ID（suite_id）</label>
        <input v-model.trim="providerForm.suiteId" class="input" placeholder="微信客服后台「配置服务」中的服务ID" />
      </div>
      <div class="field-row">
        <div class="field">
          <label>服务 Secret（已脱敏，留空不改）</label>
          <input v-model.trim="providerForm.secret" class="input" :placeholder="providerConfig.secret || '微信客服独立版服务商 Secret'" />
        </div>
        <div class="field">
          <label>回调 Token（已脱敏，留空不改）</label>
          <input v-model.trim="providerForm.token" class="input" :placeholder="providerConfig.token || '数据/指令回调共用 Token'" />
        </div>
      </div>
      <div class="field">
        <label>EncodingAESKey（已脱敏，留空不改）</label>
        <input v-model.trim="providerForm.encodingAesKey" class="input" :placeholder="providerConfig.encodingAesKey || '43 位 EncodingAESKey'" />
      </div>
      <div class="field">
        <label>数据回调URL（填到微信客服后台「数据回调URL」）</label>
        <input v-model.trim="providerForm.dataCallbackUrl" class="input mono" :placeholder="providerConfig.defaultDataCallbackUrl || ''" />
      </div>
      <div class="field">
        <label>指令回调URL（填到微信客服后台「指令回调URL」）</label>
        <input v-model.trim="providerForm.commandCallbackUrl" class="input mono" :placeholder="providerConfig.defaultCommandCallbackUrl || ''" />
        <div class="field-hint">
          默认地址：数据 <code>{{ providerConfig.defaultDataCallbackUrl || '—' }}</code>；指令 <code>{{ providerConfig.defaultCommandCallbackUrl || '—' }}</code>。
          请<strong>先在本页填写服务ID / Secret / Token / EncodingAESKey 并保存</strong>，再到微信客服后台填好回调地址并保存。
          保存后企微每 10 分钟推送一次 suite_ticket。
        </div>
      </div>
      <div class="info-line">
        <b>取消授权后数据处理：固定彻底删除。</b>
        按微信客服官方要求，收到企业取消授权通知后，将删除该企业全部相关数据：授权信息与 token、客服账号路由、消息、会话、已读与链接记录，不做脱敏或保留。
      </div>
      <div class="row">
        <span class="spacer"></span>
        <button type="button" class="btn btn-primary" :disabled="providerSaving" @click="saveProvider">
          {{ providerSaving ? '保存中…' : '保存服务商设置' }}
        </button>
      </div>
    </template>

    <!-- 运行监控：告警、状态与回调事件 -->
    <template v-else-if="subTab === 'monitor'">
      <div v-if="providerMonitor.alerts && providerMonitor.alerts.length" class="info-line alert-box">
        <b>监控告警</b>
        <ul class="alert-list">
          <li v-for="(alert, idx) in providerMonitor.alerts" :key="idx">{{ alert }}</li>
        </ul>
      </div>
      <div v-else class="info-line">当前没有监控告警，服务商凭据与回调运行正常。</div>
      <div v-if="providerMonitor.notices && providerMonitor.notices.length" class="info-line notice-box">
        <b>运行提示</b>
        <ul class="alert-list">
          <li v-for="(notice, idx) in providerMonitor.notices" :key="idx">{{ notice }}</li>
        </ul>
      </div>

      <div class="row" style="gap: 8px; flex-wrap: wrap">
        <span class="small muted">
          最近刷新：{{ lastRefreshedLabel }}
          <template v-if="tokenLastErrorCode"> · 上次刷新失败：{{ tokenLastErrorCode }}（{{ shortTime(tokenLastErrorAt) }}）</template>
        </span>
        <span class="spacer"></span>
        <button type="button" class="btn btn-sm" :disabled="tokenRefreshing" @click="refreshSuiteToken">
          {{ tokenRefreshing ? '刷新中…' : '立即刷新 token' }}
        </button>
      </div>
      <div v-if="tokenLastErrorCode || tokenLastErrorMsg" class="info-line alert-box">
        <b>上次刷新失败{{ tokenLastErrorCode ? '（' + tokenLastErrorCode + '）' : '' }}</b>
        <template v-if="tokenLastErrorAt"> · {{ shortTime(tokenLastErrorAt) }}</template>
        <div class="event-error">{{ tokenLastErrorMsg || '请检查服务ID / Secret / 服务器出口 IP 白名单后重试' }}</div>
      </div>

      <div class="mon-grid">
        <div class="mon-item">
          <span class="small muted">suite_ticket</span>
          <b :class="providerConfig.suiteTicketReady ? 'ok' : 'warn'">{{ providerConfig.suiteTicketReady ? '已收到' : '未收到' }}</b>
          <em v-if="providerConfig.suiteTicketAt">{{ shortTime(providerConfig.suiteTicketAt) }}</em>
        </div>
        <div class="mon-item">
          <span class="small muted">服务商 token</span>
          <b :class="tokenState === 'READY' ? 'ok' : 'warn'">{{ tokenStateLabel }}</b>
          <em v-if="tokenState === 'READY' && tokenRemainingText">{{ tokenRemainingText }}</em>
        </div>
        <div class="mon-item">
          <span class="small muted">回调验签失败</span>
          <b>{{ providerMonitor.callbackVerifyFailCount || 0 }} 次</b>
        </div>
        <div class="mon-item">
          <span class="small muted">未绑定 / 非活跃回调</span>
          <b>{{ providerMonitor.callbackUnboundCorpCount || 0 }} / {{ providerMonitor.callbackInactiveAuthCount || 0 }} 次</b>
        </div>
      </div>
      <div class="small muted">
        待处理指令事件 {{ providerMonitor.pendingEvents || 0 }} 条 · 失败事件 {{ providerMonitor.failedEvents || 0 }} 条
        · 待清理授权 {{ providerMonitor.pendingCleanup || 0 }} 条
        <template v-if="providerMonitor.checkedAt"> · 检查时间 {{ shortTime(providerMonitor.checkedAt) }}</template>
      </div>

      <div class="divider"></div>
      <div class="row">
        <b class="small">指令回调事件（失败 / 待处理可重放）</b>
        <span class="spacer"></span>
        <button type="button" class="btn btn-sm btn-ghost" :disabled="loading" @click="loadAll">刷新</button>
      </div>
      <div v-if="!providerEvents.length" class="small muted">暂无失败、待处理或忽略的事件</div>
      <div v-for="ev in activeEvents" :key="ev.id" class="info-line event-row">
        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <span>#{{ ev.id }} {{ ev.eventType }} · <b>{{ eventStatusLabel(ev.status) }}</b></span>
          <span class="small muted">重试 {{ ev.retryCount || 0 }} 次 · {{ shortTime(ev.createdAt) }}</span>
          <span class="spacer"></span>
          <button v-if="ev.status === 'FAILED' || ev.status === 'IGNORED'" type="button" class="btn btn-sm"
                  @click="replayProviderEvent(ev)">重放</button>
        </div>
        <div v-if="ev.error" class="small muted event-error">{{ ev.error }}</div>
      </div>
      <details v-if="archivedEvents.length" class="ev-archive">
        <summary>已归档的忽略事件（{{ archivedEvents.length }} 条，点击展开查看/重放）</summary>
        <div v-for="ev in archivedEvents" :key="ev.id" class="info-line event-row">
          <div class="row" style="gap: 8px; flex-wrap: wrap">
            <span>#{{ ev.id }} {{ ev.eventType }} · <b>{{ eventStatusLabel(ev.status) }}</b></span>
            <span class="small muted">重试 {{ ev.retryCount || 0 }} 次 · {{ shortTime(ev.createdAt) }}</span>
            <span class="spacer"></span>
            <button type="button" class="btn btn-sm" @click="replayProviderEvent(ev)">重放</button>
          </div>
          <div v-if="ev.error" class="small muted event-error">{{ ev.error }}</div>
        </div>
      </details>

      <div class="divider"></div>
      <div class="card pad-sm">
        <div class="field">
          <label>监控告警 Webhook（企业微信群机器人，留空不改）</label>
          <input v-model.trim="providerForm.alertWebhook" class="input mono"
                 :placeholder="providerConfig.alertWebhook || 'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=...'" />
          <div v-if="providerConfig.alertWebhook" class="row" style="gap: 6px; margin-top: 4px">
            <input id="clear-provider-webhook" v-model="providerForm.clearAlertWebhook" type="checkbox" />
            <label for="clear-provider-webhook" class="small muted" style="cursor: pointer">清除已配置的告警 Webhook</label>
          </div>
          <div class="field-hint">服务商健康检查发现异常时推送告警；同一告警会节流，避免刷屏。</div>
        </div>
        <div class="row">
          <span class="spacer"></span>
          <button type="button" class="btn btn-primary" :disabled="providerSaving" @click="saveProvider">
            {{ providerSaving ? '保存中…' : '保存告警设置' }}
          </button>
        </div>
      </div>
    </template>

    <!-- 平台管理员：授权绑定与批量运维 -->
    <template v-else>
      <div class="info-line">
        跨机构授权运维列表：共 {{ providerAuths.length }} 条授权记录，其中待清理 {{ pendingCleanupCount }} 条。
        停用会将该机构切回自营并保留历史数据；执行清理会按微信客服官方要求彻底删除该机构相关数据，且不可恢复。
      </div>
      <div v-if="focusActive && focusOrgId" class="info-line focus-box">
        已定位企业授权：
        <b>{{ displayedAuths[0]?.orgName || ('机构#' + focusOrgId) }}</b>
        <span class="spacer"></span>
        <button type="button" class="btn btn-sm btn-ghost" @click="focusActive = false">查看全部授权</button>
      </div>
      <div v-if="!displayedAuths.length" class="small muted">
        {{ providerAuths.length ? '该企业暂无服务商授权记录' : '暂无授权绑定记录' }}
      </div>
      <div v-for="a in displayedAuths" :key="a.id" class="info-line auth-row">
        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <b>{{ a.orgName || ('机构#' + a.orgId) }}</b>
          <span class="small muted">{{ a.corpName || a.authorizedCorpId || '未绑定授权企业' }}</span>
          <span class="tag" :class="authStatusClass(a.status)">{{ authStatusLabel(a.status) }}</span>
          <span v-if="a.status === 'ACTIVE'" class="tag" :class="a.tokenValid ? 'tag-jade' : 'tag-amber'">
            {{ a.tokenValid ? 'Token 有效' : 'Token 过期/缺失' }}
          </span>
          <span v-if="a.enterpriseSidePending" class="tag tag-amber">待企业侧处理</span>
          <span v-if="a.status !== 'ACTIVE' && a.cleanupStatus === 'DONE'" class="tag tag-jade">已清理</span>
          <span v-if="a.status !== 'ACTIVE' && a.cleanupStatus === 'FAILED'" class="tag tag-cinnabar">清理失败</span>
          <span class="spacer"></span>
          <button v-if="a.status === 'ACTIVE'" type="button" class="btn btn-sm" @click="syncProviderAuth(a)">同步账号</button>
          <button v-if="a.status === 'ACTIVE'" type="button" class="btn btn-sm" @click="disableProviderAuth(a)">停用</button>
          <button v-if="needsCleanup(a)" type="button" class="btn btn-sm" @click="cleanupProviderAuth(a)">
            {{ a.cleanupStatus === 'FAILED' ? '重试清理' : '执行清理' }}
          </button>
        </div>
        <div class="small muted" style="margin-top: 4px">
          机构 #{{ a.orgId || '—' }} · 策略 {{ a.dataPolicy || 'DELETE' }} · 清理状态 {{ a.cleanupStatus || 'NONE' }}
          <template v-if="a.cleanupAt"> · 清理时间 {{ shortTime(a.cleanupAt) }}</template>
          <template v-if="a.authTime"> · 授权时间 {{ shortTime(a.authTime) }}</template>
          <template v-if="a.lastError"> · 最近异常：{{ a.lastError }}</template>
        </div>
      </div>
    </template>

    <RiskConfirm :open="confirmOpen" :title="confirmState.title" :description="confirmState.description"
                 :impact="confirmState.impact" :confirm-label="confirmState.confirmLabel"
                 :placeholder="confirmState.placeholder" :busy="confirmBusy"
                 @close="confirmOpen = false" @confirm="onConfirm" />
    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { api } from '../api'
import Icon from './Icon.vue'
import Toast from './Toast.vue'
import RiskConfirm from './RiskConfirm.vue'

const props = defineProps({
  focusOrgId: { type: Number, default: null }
})

const loading = ref(false)
const toast = ref('')
const subTab = ref(props.focusOrgId ? 'auth' : 'config')
const focusActive = ref(Boolean(props.focusOrgId))
const providerConfig = ref({})
const providerForm = reactive({
  suiteId: '', secret: '', token: '', encodingAesKey: '', dataCallbackUrl: '', commandCallbackUrl: '',
  cancelDataPolicy: 'DELETE', alertWebhook: '', clearAlertWebhook: false
})
const providerMonitor = ref({ alerts: [], notices: [], recentEvents: [] })
const providerEvents = ref([])
const providerAuths = ref([])
const providerSaving = ref(false)
const tokenRefreshing = ref(false)
const now = ref(Date.now())
let clockTimer = null
// 平台级高危操作统一使用「填写事由」确认弹窗，事由进入审计详情
const confirmOpen = ref(false)
const confirmBusy = ref(false)
const confirmState = reactive({
  title: '', description: '', impact: [], confirmLabel: '确认执行', placeholder: '', action: null
})

const alertCount = computed(() => (providerMonitor.value.alerts || []).length)
const activeEvents = computed(() => providerEvents.value.filter((ev) => ev.status !== 'IGNORED'))
const archivedEvents = computed(() => providerEvents.value.filter((ev) => ev.status === 'IGNORED'))
// 待清理：已取消/停用/需重新授权且清理未完成；已清理 DONE 不再可点、也不计入角标
const needsCleanup = (a) => a?.needsCleanup === true || (
  ['CANCELED', 'DISABLED', 'REAUTH_REQUIRED'].includes(a?.status) && a?.cleanupStatus !== 'DONE'
)
const pendingCleanupCount = computed(() => providerAuths.value.filter(needsCleanup).length)
const displayedAuths = computed(() => (focusActive.value && props.focusOrgId
  ? providerAuths.value.filter((a) => Number(a.orgId) === Number(props.focusOrgId))
  : providerAuths.value))

const tokenExpireAt = computed(() => providerMonitor.value.suiteTokenExpireAt || providerConfig.value.suiteTokenExpireAt || '')
const tokenState = computed(() => providerMonitor.value.suiteTokenState
  || providerConfig.value.suiteTokenState
  || (providerConfig.value.suiteTokenReady ? 'READY' : 'NONE'))
const tokenStateLabel = computed(() => {
  if (tokenState.value === 'READY') return '可用'
  if (tokenState.value === 'EXPIRED') return '已过期'
  return '未获取'
})
const lastRefreshedAt = computed(() => providerMonitor.value.suiteTokenRefreshedAt || providerConfig.value.suiteTokenRefreshedAt || '')
const lastRefreshedLabel = computed(() => lastRefreshedAt.value ? shortTime(lastRefreshedAt.value) : '从未成功刷新')
const tokenLastErrorCode = computed(() => providerMonitor.value.suiteTokenLastErrorCode || providerConfig.value.suiteTokenLastErrorCode || '')
const tokenLastErrorMsg = computed(() => providerMonitor.value.suiteTokenLastErrorMsg || providerConfig.value.suiteTokenLastErrorMsg || '')
const tokenLastErrorAt = computed(() => providerMonitor.value.suiteTokenLastErrorAt || providerConfig.value.suiteTokenLastErrorAt || '')
const tokenRemainingText = computed(() => {
  if (tokenState.value !== 'READY' || !tokenExpireAt.value) return ''
  const end = new Date(String(tokenExpireAt.value).replace(' ', 'T')).getTime()
  if (!Number.isFinite(end)) return ''
  const diff = Math.max(0, Math.floor((end - now.value) / 1000))
  if (diff <= 0) return ''
  const minutes = Math.floor(diff / 60)
  const seconds = diff % 60
  if (minutes >= 60) return `剩余 ${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分`
  return `剩余 ${minutes} 分 ${String(seconds).padStart(2, '0')} 秒`
})

const refreshSuiteToken = async () => {
  if (tokenRefreshing.value) return
  tokenRefreshing.value = true
  try {
    await api.wecomProviderRefreshSuiteToken()
    await loadAll()
    notify('服务商 token 已刷新')
  } catch (e) {
    await loadAll()
    notify(e.message)
  } finally {
    tokenRefreshing.value = false
  }
}

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const shortTime = (value) => {
  if (!value) return ''
  const text = String(value).replace('T', ' ')
  return text.length >= 16 ? text.slice(5, 16) : text
}

const eventStatusLabel = (status) => ({
  PENDING: '待处理',
  PROCESSING: '处理中',
  RETRY: '重试中',
  FAILED: '失败',
  IGNORED: '已忽略',
  DONE: '已完成'
}[status] || status || '未知')

const authStatusLabel = (status) => ({
  ACTIVE: '已授权',
  CANCELED: '已取消授权',
  DISABLED: '已停用服务商授权',
  REAUTH_REQUIRED: '权限被收回，需重新授权',
  PENDING: '待绑定机构'
}[status] || status || '尚未授权')

const authStatusClass = (status) => {
  if (status === 'ACTIVE') return 'tag-jade'
  if (status === 'REAUTH_REQUIRED') return 'tag-cinnabar'
  if (status === 'PENDING') return 'tag-amber'
  return 'tag-plain'
}

const fillProviderForm = () => {
  const cfg = providerConfig.value || {}
  providerForm.suiteId = cfg.suiteId || ''
  // 接口只返回脱敏值，留空提交表示不修改
  providerForm.secret = ''
  providerForm.token = ''
  providerForm.encodingAesKey = ''
  providerForm.dataCallbackUrl = cfg.dataCallbackUrl || cfg.defaultDataCallbackUrl || ''
  providerForm.commandCallbackUrl = cfg.commandCallbackUrl || cfg.defaultCommandCallbackUrl || ''
  providerForm.cancelDataPolicy = 'DELETE'
  providerForm.alertWebhook = ''
  providerForm.clearAlertWebhook = false
}

const loadAll = async () => {
  loading.value = true
  try {
    const [cfg, monitor, events, auths] = await Promise.allSettled([
      api.wecomProviderConfig(),
      api.wecomProviderMonitor(),
      api.wecomProviderEvents('', 50),
      api.wecomProviderAuths()
    ])
    if (cfg.status === 'fulfilled') {
      providerConfig.value = cfg.value || {}
      fillProviderForm()
    } else {
      notify(cfg.reason?.message || '服务商配置加载失败')
    }
    providerMonitor.value = monitor.status === 'fulfilled'
      ? (monitor.value || { alerts: [], notices: [], recentEvents: [] })
      : { alerts: [], notices: [], recentEvents: [] }
    providerEvents.value = events.status === 'fulfilled' ? (events.value || []) : []
    providerAuths.value = auths.status === 'fulfilled' ? (auths.value || []) : []
  } finally {
    loading.value = false
  }
}

const saveProvider = async () => {
  if (!String(providerForm.suiteId || '').trim()) {
    notify('请填写服务ID（suite_id）')
    return
  }
  providerSaving.value = true
  try {
    providerConfig.value = await api.saveWecomProviderConfig({ ...providerForm, cancelDataPolicy: 'DELETE' })
    fillProviderForm()
    await loadAll()
    notify('服务商设置已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    providerSaving.value = false
  }
}

const askConfirm = (options) => {
  Object.assign(confirmState, {
    title: options.title || '确认操作',
    description: options.description || '',
    impact: options.impact || [],
    confirmLabel: options.confirmLabel || '确认执行',
    placeholder: options.placeholder || '请填写本次操作的原因，便于后续审计追溯',
    action: options.action || null
  })
  confirmOpen.value = true
}

const onConfirm = async (reason) => {
  if (!confirmState.action || confirmBusy.value) return
  confirmBusy.value = true
  try {
    await confirmState.action(reason)
  } catch (e) {
    notify(e.message)
  } finally {
    confirmBusy.value = false
    confirmOpen.value = false
  }
}

const replayProviderEvent = (ev) => askConfirm({
  title: `重放事件 #${ev.id}`,
  description: `确认重放指令回调事件 #${ev.id}（${ev.eventType}）？`,
  impact: ['事件会重置为待处理并重新入队执行', '如果仍然失败会重新进入失败状态，请留意运行监控'],
  confirmLabel: '确认重放',
  placeholder: '例如：修复回调配置后补处理该授权事件',
  action: async (reason) => {
    await api.wecomProviderReplayEvent(ev.id, { reason })
    await loadAll()
    notify('事件已重新入队')
  }
})

const syncProviderAuth = (auth) => askConfirm({
  title: `批量同步客服账号 · ${auth.orgName || auth.orgId}`,
  description: '将从该授权企业重新拉取微信客服账号，并修复该机构的默认客服账号路由。',
  impact: ['仅影响该授权机构，不会改动其他机构数据', '同步期间该机构的客服账号列表可能短暂刷新'],
  confirmLabel: '确认同步',
  placeholder: '例如：企业微信新增客服账号后同步更新',
  action: async (reason) => {
    const list = await api.wecomProviderAuthSync(auth.id, { reason })
    await loadAll()
    notify(`已同步 ${Array.isArray(list) ? list.length : 0} 个客服账号`)
  }
})

const disableProviderAuth = (auth) => askConfirm({
  title: `停用服务商授权 · ${auth.orgName || auth.orgId}`,
  description: '确认停用该机构的服务商授权？本地将停用服务商授权并切回自营模式。',
  impact: [
    '本地保留历史数据，但会清空同步游标，该机构不再由服务商代管',
    '企业微信侧的第三方授权不会自动取消，需企业管理员自行取消并重新开启「内部接入」'
  ],
  confirmLabel: '确认停用授权',
  placeholder: '例如：机构要求切回自营模式',
  action: async (reason) => {
    await api.wecomProviderAuthDisable(auth.id, { reason })
    await loadAll()
    notify('授权已停用')
  }
})

const cleanupProviderAuth = (auth) => askConfirm({
  title: `执行取消授权数据清理 · ${auth.orgName || auth.orgId}`,
  description: '将按微信客服官方要求彻底删除该机构与取消授权相关的全部数据。',
  impact: ['删除授权信息、token、客服账号路由、消息、会话、已读与链接记录', '删除后不可恢复，请先核对机构名称与授权企业'],
  confirmLabel: '彻底删除并清理',
  placeholder: '例如：确认取消授权并完成数据清理',
  action: async (reason) => {
    await api.wecomProviderAuthCleanup(auth.id, { policy: 'DELETE', reason })
    await loadAll()
    notify('已按官方要求彻底删除相关数据')
  }
})

// 从「企业与账号 → 查看授权」进入时，直接切到授权 Tab 并定位到该机构
watch(() => props.focusOrgId, (value) => {
  if (value) {
    subTab.value = 'auth'
    focusActive.value = true
  }
})
onMounted(() => {
  loadAll()
  clockTimer = setInterval(() => { now.value = Date.now() }, 1000)
})
onBeforeUnmount(() => {
  if (clockTimer) clearInterval(clockTimer)
})
</script>

<style scoped>
.provider-admin { gap: 12px; }
.provider-admin .field-hint { font-size: 12.5px; line-height: 1.7; color: var(--ink-2); }
.provider-admin .field-hint code { font-size: 12px; padding: 1px 4px; border-radius: 4px; background: rgba(0, 0, 0, .05); word-break: break-all; }
.provider-admin .small.muted { color: var(--ink-2); }
.provider-admin .info-line { line-height: 1.7; }
.tab-badge { display: inline-block; margin-left: 5px; min-width: 16px; padding: 0 5px; border-radius: 999px; background: var(--cinnabar); color: #fff; font-size: 10px; line-height: 16px; text-align: center; }
.tab-badge.plain { background: var(--ink-3); }
.alert-box { border-color: #f5c2c0; background: #fff5f5; color: #a94442; }
.notice-box { border-color: var(--info-border); background: var(--info-bg); color: var(--info-text); }
.focus-box { border-color: #c99a3e; background: #fffaf0; }
.alert-list { margin: 6px 0 0 18px; padding: 0; display: flex; flex-direction: column; gap: 3px; }
.mon-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; }
.mon-item { border: 1px solid var(--line); border-radius: 10px; background: var(--card); padding: 9px 11px; display: flex; flex-direction: column; gap: 2px; }
.mon-item b { font-size: 14px; color: var(--ink); }
.mon-item b.ok { color: var(--pine); }
.mon-item b.warn { color: var(--cinnabar); }
.mon-item em { font-style: normal; font-size: 10.5px; color: var(--ink-3); }
.mon-item em.warn { color: var(--cinnabar); }
.event-row { word-break: break-word; }
.event-error { margin-top: 4px; word-break: break-all; }
.ev-archive { border: 1px solid var(--line); border-radius: 10px; padding: 8px 10px; background: #FAF9F4; }
.ev-archive summary { cursor: pointer; font-size: 12px; font-weight: 600; color: var(--ink-2); }
.ev-archive .event-row { margin-top: 8px; }
.auth-row { word-break: break-word; }
@media (max-width: 860px) {
  .mon-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
