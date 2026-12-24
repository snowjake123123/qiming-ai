<template>
  <div class="stack channel-auth">
    <div class="row auth-head">
      <span class="tag" :class="status.accessMode === 'PROVIDER' ? 'tag-jade' : 'tag-plain'">
        {{ status.accessMode === 'PROVIDER' ? '服务商代管' : '自营模式' }}
      </span>
      <span class="small muted">{{ modeSummary }}</span>
      <span class="spacer"></span>
      <button type="button" class="btn btn-sm btn-ghost" :disabled="loading" @click="reload">
        {{ loading ? '加载中…' : '刷新状态' }}
      </button>
    </div>

    <div v-if="!loaded" class="info-line">正在加载接入与授权状态…</div>
    <div v-if="loaded && status.enterpriseSidePending" class="info-line warn-box">
      <b>待企业侧处理：</b>本地已停用服务商授权，但企业微信侧的第三方授权仍然存在。
      请企业管理员到微信客服后台完成：①「开发配置 → 授权管理」取消第三方授权；② 重新开启「内部接入」；③ 核对自营回调 URL / Token / EncodingAESKey 与对接配置一致。
      <div style="margin-top: 8px">
        <button type="button" class="btn btn-sm" :disabled="working" @click="enterpriseSideDone">我已完成企业侧处理</button>
      </div>
    </div>

    <!-- 自营模式：默认不显示“未授权”，用步骤清单说明如何启用服务商代管 -->
    <template v-if="loaded && isSelfNoAuth">
      <div class="auth-steps-card">
        <div class="row">
          <b>当前使用机构自营配置</b>
          <span class="tag tag-plain">无需服务商授权</span>
        </div>
        <div class="small muted" style="margin-top: 4px">
          直接在「对接配置」维护企业微信 / 微信客服参数即可；如需由服务商统一代管，按下面 4 步操作：
        </div>
        <ol class="auth-steps">
          <li><b>企业侧关闭内部接入：</b>被授权企业管理员登录微信客服后台 →「开发配置」，关闭「内部接入」</li>
          <li><b>生成授权链接：</b>点击下方按钮生成一次性授权链接（20 分钟内有效，绑定当前机构）</li>
          <li><b>企业管理员确认授权：</b>把链接发给被授权企业的微信客服管理员打开并确认授权</li>
          <li><b>等待回调并自动同步：</b>授权成功后自动切换为服务商代管，并同步授权企业的客服账号</li>
        </ol>
      </div>
      <div class="row auth-actions">
        <button type="button" class="btn btn-primary"
                :disabled="!status.providerConfigured || !status.suiteTicketReady || linkLoading"
                @click="generateLink">
          {{ linkLoading ? '生成中…' : '启用服务商代管（生成授权链接）' }}
        </button>
      </div>
      <div v-if="!status.providerConfigured || !status.suiteTicketReady" class="small muted">
        服务商凭据或 suite_ticket 尚未就绪；如需启用服务商代管，请联系平台管理员在「平台管理 → 微信客服服务商」完成配置并等待企微推送。
      </div>
    </template>

    <template v-else-if="loaded">
      <!-- 代管中：展示授权企业、状态、token、同步时间与账号数 -->
      <div v-if="status.providerAuthorized" class="auth-detail">
        <div class="auth-detail-row">
          <span>授权企业</span>
          <b>{{ status.authorizedCorpName || status.authorizedCorpId || '—' }}</b>
          <em v-if="status.authorizedCorpName && status.authorizedCorpId" class="mono small muted">{{ status.authorizedCorpId }}</em>
        </div>
        <div class="auth-detail-row">
          <span>授权状态</span>
          <span class="tag tag-jade">服务商代管中 · 已授权</span>
          <em v-if="status.authorizedAt" class="small muted">授权时间 {{ shortTime(status.authorizedAt) }}</em>
        </div>
        <div class="auth-detail-row">
          <span>Token 有效性</span>
          <span class="tag" :class="status.tokenValid ? 'tag-jade' : 'tag-amber'">
            {{ status.tokenValid ? '有效' : '已过期 / 待自动刷新' }}
          </span>
          <em v-if="status.corpTokenExpireAt" class="small muted">有效期至 {{ shortTime(status.corpTokenExpireAt) }}</em>
        </div>
        <div class="auth-detail-row">
          <span>最近同步</span>
          <b>{{ status.lastSyncAt ? shortTime(status.lastSyncAt) : '尚未同步' }}</b>
        </div>
        <div class="auth-detail-row">
          <span>已同步客服账号</span>
          <b>{{ status.authorizedKfCount || 0 }} 个</b>
        </div>
      </div>
      <div v-else-if="status.authStatus === 'CANCELED'" class="info-line">
        该机构已取消服务商授权：已删除授权信息与 token，并按微信客服官方要求彻底删除该企业相关数据；
        重新授权后可恢复服务商代管。
      </div>
      <div v-else-if="status.authStatus === 'REAUTH_REQUIRED'" class="info-line warn-box danger">
        授权企业的微信客服权限可能已被收回，已停止同步，请重新生成授权链接完成授权。
        <template v-if="status.lastError">原因：{{ status.lastError }}</template>
      </div>
      <div v-else-if="status.authStatus === 'PENDING'" class="info-line">
        授权记录待绑定机构（授权时未携带有效 state），不会自动绑定；请重新通过授权链接发起授权。
      </div>
      <div v-else-if="status.accessMode !== 'PROVIDER'" class="info-line">
        当前为自营模式：本地服务商授权已停用{{ status.enterpriseSidePending ? '，待企业侧完成后可继续使用自营回调' : '' }}。
      </div>
      <div v-else class="info-line">
        当前接入方式：服务商代管，尚未完成授权。请生成授权链接并发给被授权企业管理员。
      </div>

      <div class="row auth-actions">
        <button v-if="status.accessMode !== 'PROVIDER' && status.providerAuthorized"
                type="button" class="btn btn-sm" :disabled="working" @click="switchMode('PROVIDER')">
          {{ working ? '处理中…' : '切换为服务商代管' }}
        </button>
        <button v-if="status.providerAuthorized" type="button" class="btn btn-sm"
                :disabled="working" @click="syncAccounts">
          {{ working ? '同步中…' : '同步客服账号' }}
        </button>
        <span class="spacer"></span>
        <button type="button" class="btn btn-primary"
                :disabled="!status.providerConfigured || !status.suiteTicketReady || linkLoading"
                @click="generateLink">
          {{ linkLoading ? '生成中…' : linkLabel }}
        </button>
      </div>

      <div v-if="status.accessMode === 'PROVIDER'" class="auth-impact">
        <b>切回自营的影响：</b>本地将停用服务商授权、清空同步游标，并把状态标记为「待企业侧处理」；
        企业微信侧的第三方授权不会自动取消。需要企业管理员到微信客服后台取消第三方授权、重新开启「内部接入」并核对自营回调。
        <div style="margin-top: 8px">
          <button type="button" class="btn btn-sm" :disabled="working" @click="switchMode('SELF')">切回自营模式</button>
        </div>
      </div>
    </template>

    <div v-if="loaded && link.url" class="info-line auth-link-box">
      <div class="row" style="gap: 8px; flex-wrap: wrap">
        <b class="small">授权链接</b>
        <span class="tag" :class="linkExpired ? 'tag-cinnabar' : 'tag-amber'">
          {{ linkExpired ? '已过期，请重新生成' : '剩余 ' + linkRemaining }}
        </span>
        <span class="spacer"></span>
        <button type="button" class="btn btn-sm" @click="copyLink">复制链接</button>
        <a class="btn btn-sm" :href="link.url" target="_blank" rel="noopener">打开授权页</a>
      </div>
      <code class="auth-link-url">{{ link.url }}</code>
      <div class="small muted">有效期至：{{ dateTime(link.expiresAt) }}（一次性使用，state 服务端绑定当前机构）</div>
    </div>

    <div v-if="loaded" class="small muted">
      授权链接 20 分钟内有效；被授权企业授权前需先在微信客服后台关闭「内部接入」。授权成功后会自动切换为服务商代管并同步客服账号。
    </div>
    <div v-if="loaded && (!status.providerConfigured || !status.suiteTicketReady)" class="small muted">
      服务商凭据或 suite_ticket 尚未就绪，请联系平台管理员在「平台管理 → 微信客服服务商」中完成配置并等待企微推送。
    </div>
    <RiskConfirm :open="confirmOpen" :title="confirmState.title" :description="confirmState.description"
                 :impact="confirmState.impact" :confirm-label="confirmState.confirmLabel"
                 :placeholder="confirmState.placeholder" :busy="working"
                 @close="confirmOpen = false" @confirm="onConfirm" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api } from '../api'
import RiskConfirm from './RiskConfirm.vue'

const props = defineProps({
  active: { type: Boolean, default: true }
})
const emit = defineEmits(['notify', 'config-changed'])

const status = ref({})
const loaded = ref(false)
const loading = ref(false)
const working = ref(false)
const linkLoading = ref(false)
const link = ref({ url: '', expiresAt: '' })
const confirmOpen = ref(false)
const confirmState = ref({ title: '', description: '', impact: [], confirmLabel: '确认执行', placeholder: '', action: null })
const now = ref(Date.now())
let tick = null

const notify = (text) => emit('notify', text)

const isSelfNoAuth = computed(() => {
  const s = status.value || {}
  if (s.accessMode === 'PROVIDER' || s.providerAuthorized || s.enterpriseSidePending) return false
  return !['CANCELED', 'DISABLED', 'REAUTH_REQUIRED', 'PENDING'].includes(s.authStatus)
})

const modeSummary = computed(() => {
  const s = status.value || {}
  if (s.accessMode === 'PROVIDER') {
    if (s.providerAuthorized) return `已授权${s.authorizedCorpName ? ' · ' + s.authorizedCorpName : ''}`
    if (s.authStatus === 'CANCELED') return '已取消授权'
    if (s.authStatus === 'REAUTH_REQUIRED') return '权限被收回，需重新授权'
    if (s.authStatus === 'PENDING') return '授权待绑定机构'
    return '尚未完成服务商授权'
  }
  if (s.enterpriseSidePending) return '服务商授权已在本地停用，待企业侧处理'
  if (s.authStatus === 'CANCELED') return '已取消服务商授权'
  if (s.authStatus === 'DISABLED') return '服务商授权已停用'
  return '未启用服务商代管，无需服务商授权'
})

const linkLabel = computed(() => {
  const s = status.value || {}
  if (s.providerAuthorized || s.accessMode === 'PROVIDER'
      || s.authStatus === 'CANCELED' || s.authStatus === 'REAUTH_REQUIRED') {
    return '重新授权（生成新链接）'
  }
  if (s.authStatus === 'DISABLED') return '重新授权（切回服务商代管）'
  return '生成授权链接'
})

const linkRemaining = computed(() => {
  if (!link.value.expiresAt) return ''
  const end = new Date(String(link.value.expiresAt).replace(' ', 'T')).getTime()
  if (!Number.isFinite(end)) return ''
  const diff = Math.max(0, Math.floor((end - now.value) / 1000))
  const mm = String(Math.floor(diff / 60)).padStart(2, '0')
  const ss = String(diff % 60).padStart(2, '0')
  return `${mm}:${ss}`
})

const linkExpired = computed(() => {
  if (!link.value.url) return false
  if (!link.value.expiresAt) return false
  const end = new Date(String(link.value.expiresAt).replace(' ', 'T')).getTime()
  return Number.isFinite(end) && end <= now.value
})

const shortTime = (value) => {
  if (!value) return ''
  const text = String(value).replace('T', ' ')
  return text.length >= 16 ? text.slice(5, 16) : text
}

const dateTime = (value) => {
  if (!value) return '—'
  return String(value).replace('T', ' ').slice(0, 19)
}

const reload = async () => {
  loading.value = true
  try {
    status.value = await api.wecomProviderStatus()
  } catch (e) {
    status.value = {}
  } finally {
    loaded.value = true
    loading.value = false
  }
}

const generateLink = async () => {
  linkLoading.value = true
  try {
    link.value = await api.wecomProviderAuthLink({})
    await reload()
    notify('授权链接已生成，20 分钟内有效')
  } catch (e) {
    notify(e.message)
  } finally {
    linkLoading.value = false
  }
}

const copyLink = async () => {
  const text = link.value?.url || ''
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    notify('授权链接已复制')
  } catch (e) {
    notify('复制失败，请手动选择文本')
  }
}

const askConfirm = (options) => {
  confirmState.value = {
    title: options.title || '确认操作',
    description: options.description || '',
    impact: options.impact || [],
    confirmLabel: options.confirmLabel || '确认执行',
    placeholder: options.placeholder || '请填写本次操作的原因，便于后续审计追溯',
    action: options.action || null
  }
  confirmOpen.value = true
}

const onConfirm = async (reason) => {
  const action = confirmState.value.action
  if (!action || working.value) return
  working.value = true
  try {
    await action(reason)
  } catch (e) {
    notify(e.message)
  } finally {
    working.value = false
    confirmOpen.value = false
  }
}

const syncAccounts = () => askConfirm({
  title: '同步服务商客服账号',
  description: '将重新拉取授权企业的微信客服账号，并修复默认客服账号路由。',
  impact: ['仅影响当前机构，不会改动其他机构数据', '同步期间客服账号列表可能短暂刷新'],
  confirmLabel: '确认同步',
  placeholder: '例如：企业微信新增客服账号后同步更新',
  action: async (reason) => {
    const list = await api.wecomProviderSyncAccounts({ reason })
    await reload()
    emit('config-changed')
    notify(`已同步 ${Array.isArray(list) ? list.length : 0} 个客服账号`)
  }
})

const switchMode = (target) => {
  const label = target === 'PROVIDER' ? '服务商代管' : '自营模式'
  const toSelf = target === 'SELF'
  askConfirm({
    title: toSelf ? '切回自营模式' : '切换为服务商代管',
    description: toSelf
      ? '确认切回自营模式？本地将停用服务商授权、清空同步游标并保留历史数据，状态会标记「待企业侧处理」。'
      : '切换为服务商代管会停用自营回调并清空旧同步游标，再重新同步服务商客服账号。',
    impact: toSelf
      ? [
          '企业管理员需到微信客服后台「开发配置 → 授权管理」取消第三方授权',
          '重新开启「内部接入」，并核对自营回调 URL / Token / EncodingAESKey 与对接配置一致',
          '确认对接配置里的独立版 CorpID / Secret 可用'
        ]
      : ['停用当前自营回调，后续消息由服务商代管通道接收', '清空旧同步游标并重新同步服务商客服账号'],
    confirmLabel: toSelf ? '确认切回自营' : '确认切换代管',
    placeholder: toSelf ? '例如：企业要求改回自营接入' : '例如：企业已完成微信客服服务商授权',
    action: async (reason) => {
      status.value = await api.wecomProviderSwitch({ accessMode: target, reason })
      emit('config-changed')
      notify(`已切换为${label}`)
    }
  })
}

const enterpriseSideDone = () => askConfirm({
  title: '确认企业侧处理完成',
  description: '确认企业侧已在微信客服后台取消第三方授权、重新开启内部接入并核对自营回调？',
  impact: ['标记后本地状态将视为已完成企业侧处理', '请确保自营回调与独立版凭据已经验证可用'],
  confirmLabel: '确认已完成',
  placeholder: '例如：企业管理员反馈已完成取消授权与内部接入',
  action: async (reason) => {
    status.value = await api.wecomProviderEnterpriseSideDone({ reason })
    notify('已标记企业侧处理完成')
  }
})

watch(() => props.active, (value) => {
  if (value) reload()
})
onMounted(() => {
  if (props.active) reload()
  tick = setInterval(() => { now.value = Date.now() }, 1000)
})
onBeforeUnmount(() => {
  if (tick) clearInterval(tick)
})

defineExpose({ reload })
</script>

<style scoped>
.channel-auth { gap: 12px; }
.auth-head { flex-wrap: wrap; gap: 8px; }
.auth-steps-card { border: 1px solid var(--line); border-radius: 10px; background: var(--card); padding: 12px; }
.auth-steps { margin: 8px 0 0 18px; padding: 0; display: flex; flex-direction: column; gap: 7px; font-size: 12px; color: var(--ink-2); line-height: 1.6; }
.auth-steps b { color: var(--ink-1); }
.auth-actions { flex-wrap: wrap; gap: 8px; }
.auth-detail { border: 1px solid var(--line); border-radius: 10px; background: var(--card); padding: 10px 12px; display: flex; flex-direction: column; gap: 7px; }
.auth-detail-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 12px; }
.auth-detail-row > span:first-child { width: 92px; flex: none; color: var(--ink-3); }
.auth-detail-row b { color: var(--ink-1); }
.auth-detail-row em { font-style: normal; }
.auth-impact { border: 1px solid #F0D9A8; background: #FFFBF2; border-radius: 10px; padding: 10px 12px; font-size: 12px; color: var(--ink-2); line-height: 1.6; }
.warn-box { border-color: #f5d79b; background: #fffaf0; }
.warn-box.danger { border-color: #f5c2c0; background: #fff5f5; color: #a94442; }
.auth-link-box { word-break: break-all; }
.auth-link-url { display: block; margin-top: 6px; font-size: 11.5px; word-break: break-all; }
</style>
