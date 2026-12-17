<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">消息</div>
        <div class="page-sub">我的通知是我收到的站内信；发送记录是系统 / 员工发出的消息，仅管理员可见</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="loading" @click="loadAll">刷新</button>
      </div>
    </div>

    <div v-if="alerts.length" class="alert-bar">
      <b>消息发送异常</b>
      <span v-for="(a, i) in alerts" :key="i">{{ a.message }}</span>
    </div>

    <div class="tabs-row">
      <button v-for="t in tabs" :key="t.key" class="btn btn-sm"
              :class="{ 'btn-primary': tab === t.key }" @click="tab = t.key">{{ t.label }}</button>
    </div>

    <!-- 渠道配置 -->
    <template v-if="tab === 'config'">
      <div class="grid grid-2">
        <div class="card pad-sm">
          <div class="row">
            <b class="card-title">阿里云短信</b>
            <span class="spacer"></span>
            <span class="tag" :class="config.sms?.ready ? 'tag-jade' : 'tag-amber'">
              {{ config.sms?.ready ? '已配置' : '未配置（发送记 SKIPPED）' }}
            </span>
          </div>
          <div class="form-grid" style="margin-top: 10px">
            <label>启用<input v-model="sms.enabled" type="checkbox" /></label>
            <label>AccessKey ID
              <input v-model="sms.accessKeyId" class="input" :placeholder="config.sms?.accessKeyId || '未配置'" />
            </label>
            <label>AccessKey Secret
              <input v-model="sms.accessKeySecret" class="input" type="password"
                     :placeholder="config.sms?.accessKeySecretFilled ? '已配置（' + config.sms.accessKeySecretMasked + '），留空不修改' : '未配置'" />
            </label>
            <label>短信签名<input v-model="sms.signName" class="input" placeholder="如 启明AI" /></label>
            <label>静默开始<input v-model="sms.quietStart" class="input" placeholder="21:00" /></label>
            <label>静默结束<input v-model="sms.quietEnd" class="input" placeholder="08:00" /></label>
            <label>顺延到<input v-model="sms.deferTo" class="input" placeholder="08:30" /></label>
            <label>每分钟上限<input v-model.number="sms.ratePerMinute" class="input" type="number" min="1" /></label>
            <label v-if="config.mockEnabled"><input v-model="sms.mock" type="checkbox" /> 本地模拟发送</label>
            <label v-if="config.mockEnabled && sms.mock"><input v-model="sms.mockFail" type="checkbox" /> 模拟失败</label>
          </div>
        </div>
        <div class="card pad-sm">
          <div class="row">
            <b class="card-title">服务号模板消息</b>
            <span class="spacer"></span>
            <span class="tag" :class="config.wechat?.ready ? 'tag-jade' : 'tag-amber'">
              {{ config.wechat?.ready ? '已配置' : '未配置（发送记 SKIPPED）' }}
            </span>
          </div>
          <div class="form-grid" style="margin-top: 10px">
            <label>启用<input v-model="wechat.enabled" type="checkbox" /></label>
            <label>AppID<input v-model="wechat.appId" class="input" :placeholder="config.wechat?.appId || '未配置'" /></label>
            <label>AppSecret
              <input v-model="wechat.appSecret" class="input" type="password"
                     :placeholder="config.wechat?.appSecretFilled ? '已配置（' + config.wechat.appSecretMasked + '），留空不修改' : '未配置'" />
            </label>
            <label v-if="config.mockEnabled"><input v-model="wechat.mock" type="checkbox" /> 本地模拟发送</label>
            <label v-if="config.mockEnabled && wechat.mock"><input v-model="wechat.mockFail" type="checkbox" /> 模拟失败</label>
          </div>
          <p class="small muted" style="margin-top: 10px">
            服务号模板消息只按 errcode 记 SENT / FAILED，不写「送达」；短信未配置时自动降级站内信。
          </p>
        </div>
      </div>
      <div class="row" style="margin-top: 12px">
        <span class="small muted">站内信始终可用，无需配置</span>
        <span class="spacer"></span>
        <button class="btn btn-primary" :disabled="saving" @click="saveConfig">
          {{ saving ? '保存中…' : '保存消息配置' }}
        </button>
      </div>
    </template>

    <!-- 模板 -->
    <div v-if="tab === 'templates'" class="card pad-sm">
      <div class="row" style="margin-bottom: 8px">
        <b class="card-title">模板列表（{{ templates.length }}）</b>
        <span class="spacer"></span>
        <span v-if="!config.sms?.ready" class="tag tag-amber">短信未配置：模板置灰，发送自动降级</span>
      </div>
      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr><th>编码</th><th>名称</th><th>渠道链</th><th>第三方模板 ID</th><th>启用</th><th>变量</th><th></th></tr>
          </thead>
          <tbody>
            <tr v-for="t in templates" :key="t.id" :class="{ 'row-disabled': !config.sms?.ready && (t.channels || '').includes('SMS') }">
              <td class="mono">{{ t.code }}</td>
              <td>{{ t.name }}</td>
              <td class="small">{{ t.channels }}</td>
              <td><input v-model="t.thirdCode" class="input" style="width: 150px" placeholder="报备后填写" /></td>
              <td><input v-model="t.enabled" type="checkbox" /></td>
              <td class="small muted">{{ t.variables }}</td>
              <td><button class="btn btn-sm" @click="saveTemplate(t)">保存</button></td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- 发送日志 -->
    <template v-if="tab === 'logs'">
      <div class="card pad-sm">
        <div class="row" style="flex-wrap: wrap; gap: 8px">
          <select v-model="filters.templateCode" class="input" style="width: 190px">
            <option value="">全部模板</option>
            <option v-for="t in templates" :key="t.code" :value="t.code">{{ t.code }}</option>
          </select>
          <select v-model="filters.channel" class="input" style="width: 130px">
            <option value="">全部渠道</option><option>SMS</option><option>WECHAT_MP</option><option>INBOX</option>
          </select>
          <select v-model="filters.status" class="input" style="width: 130px">
            <option value="">全部状态</option>
            <option>SENT</option><option>DELIVERED</option><option>FAILED</option><option>SKIPPED</option><option>PENDING</option>
          </select>
          <input v-model="filters.keyword" class="input" style="width: 170px" placeholder="手机号 / 业务单号" />
          <button class="btn btn-sm btn-primary" @click="loadLogs">筛选</button>
          <span class="spacer"></span>
          <span class="small muted">共 {{ logs.total }} 条</span>
        </div>
        <div class="table-wrap" style="margin-top: 10px">
          <table class="table">
            <thead>
              <tr><th>时间</th><th>模板</th><th>渠道</th><th>接收人</th><th>状态</th><th>重试</th><th>失败原因</th><th></th></tr>
            </thead>
            <tbody>
              <tr v-for="row in logs.items" :key="row.id">
                <td class="mono small">{{ row.createdAt }}</td>
                <td class="mono small">{{ row.templateCode }}</td>
                <td>{{ row.channel }}</td>
                <td class="small">{{ row.phone || row.receiverType }}<span v-if="row.refType"> · {{ row.refType }}#{{ row.refId }}</span></td>
                <td><span class="tag" :class="statusTone(row.status)">{{ row.status }}</span></td>
                <td>{{ row.retryCount || 0 }}</td>
                <td class="small muted">{{ row.errorCode ? row.errorCode + ' · ' : '' }}{{ row.errorMsg || (row.errorCode ? '' : '-') }}</td>
                <td><button class="btn btn-sm" :disabled="resendingId === row.id" @click="resend(row)">重发</button></td>
              </tr>
              <tr v-if="!logs.items.length"><td colspan="8" class="empty">暂无发送记录</td></tr>
            </tbody>
          </table>
        </div>
        <div class="row" style="margin-top: 8px">
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="logs.page <= 1" @click="changePage(-1)">上一页</button>
          <span class="small muted">{{ logs.page }} / {{ Math.max(1, Math.ceil(logs.total / logs.size)) }}</span>
          <button class="btn btn-sm" :disabled="logs.page * logs.size >= logs.total" @click="changePage(1)">下一页</button>
        </div>
      </div>
    </template>

    <!-- 站内信 = 我的通知：所有角色都能看，未读数与顶部 badge 同源 -->
    <div v-if="tab === 'inbox'" class="card pad-sm">
      <div class="row" style="margin-bottom: 8px">
        <b class="card-title">我的通知</b>
        <span class="spacer"></span>
        <span class="small muted">未读 {{ inbox.unread || 0 }} 条</span>
      </div>
      <div class="m-list">
        <div v-for="item in inbox.items" :key="item.id" class="inbox-row" :class="{ unread: !item.read }">
          <div>
            <b>{{ item.title || item.templateCode }}</b>
            <p class="small">{{ item.content }}</p>
            <span class="small muted">{{ item.createdAt }}</span>
          </div>
          <button v-if="!item.read" class="btn btn-sm btn-ghost" @click="markRead(item)">标记已读</button>
        </div>
        <div v-if="!inbox.items.length" class="empty">暂无站内信</div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
// 发送记录 / 渠道配置 / 模板管理只对管理员开放；顾问、老师只有「我的通知」
const canManage = computed(() => ['BOSS', 'FINANCE', 'PLATFORM_ADMIN'].includes(auth.user?.role || ''))

const allTabs = [
  { key: 'inbox', label: '我的通知', manager: false },
  { key: 'logs', label: '发送记录', manager: true },
  { key: 'config', label: '渠道配置', manager: true },
  { key: 'templates', label: '模板管理', manager: true }
]
const tabs = computed(() => allTabs.filter((t) => !t.manager || canManage.value))
// 一级入口默认落在「我的通知」，发送记录是第二个视图
const tab = ref('inbox')
const loading = ref(false)
const saving = ref(false)
const resendingId = ref(null)
const toast = ref('')
const alerts = ref([])
const config = ref({})
const templates = ref([])
const sms = reactive({ enabled: false, accessKeyId: '', accessKeySecret: '', signName: '', quietStart: '21:00', quietEnd: '08:00', deferTo: '08:30', ratePerMinute: 60, mock: false, mockFail: false })
const wechat = reactive({ enabled: false, appId: '', appSecret: '', mock: false, mockFail: false })
const filters = reactive({ templateCode: '', channel: '', status: '', keyword: '' })
const logs = reactive({ items: [], total: 0, page: 1, size: 20 })
const inbox = reactive({ items: [], unread: 0 })

const notify = (text) => { toast.value = text; setTimeout(() => (toast.value = ''), 1800) }

const statusTone = (status) => ({
  SENT: 'tag-jade', DELIVERED: 'tag-jade', FAILED: 'tag-cinnabar', SKIPPED: 'tag-amber', PENDING: 'tag-amber'
}[status] || '')

const loadConfig = async () => {
  config.value = await api.msgConfig()
  const s = config.value.sms || {}
  Object.assign(sms, {
    enabled: !!s.enabled, accessKeyId: s.accessKeyId || '', accessKeySecret: '', signName: s.signName || '',
    quietStart: s.quietStart || '21:00', quietEnd: s.quietEnd || '08:00', deferTo: s.deferTo || '08:30',
    ratePerMinute: s.ratePerMinute || 60, mock: !!s.mock, mockFail: !!s.mockFail
  })
  const w = config.value.wechat || {}
  Object.assign(wechat, { enabled: !!w.enabled, appId: w.appId || '', appSecret: '', mock: !!w.mock, mockFail: !!w.mockFail })
}

const loadTemplates = async () => { templates.value = await api.msgTemplates() }
const loadAlerts = async () => { alerts.value = await api.msgAlerts() }
const loadLogs = async () => {
  Object.assign(logs, await api.msgLogs({ ...filters, page: logs.page, size: logs.size }))
}
const loadInbox = async () => { Object.assign(inbox, await api.msgInbox({ page: 1, size: 50 })) }

const loadAll = async () => {
  loading.value = true
  try {
    // 所有角色都能读「我的通知」；配置 / 模板 / 发送记录只有管理员才有权限
    if (canManage.value) {
      await Promise.all([loadConfig(), loadTemplates(), loadAlerts(), loadLogs()])
    }
    await loadInbox()
  } catch (e) {
    notify(e.message || '加载失败')
  } finally {
    loading.value = false
  }
}

const saveConfig = async () => {
  saving.value = true
  try {
    config.value = await api.saveMsgConfig({ sms: { ...sms }, wechat: { ...wechat } })
    await loadAlerts()
    notify('消息配置已保存')
  } catch (e) {
    notify(e.message || '保存失败')
  } finally {
    saving.value = false
  }
}

const saveTemplate = async (t) => {
  try {
    await api.updateMsgTemplate(t.id, { thirdCode: t.thirdCode, enabled: t.enabled })
    notify('模板已保存')
  } catch (e) {
    notify(e.message || '保存失败')
  }
}

const resend = async (row) => {
  resendingId.value = row.id
  try {
    const result = await api.resendMsg(row.id)
    notify(result.status === 'SENT' ? '已重发' : '重发未成功：' + (result.reason || result.status))
    await loadLogs()
  } catch (e) {
    notify(e.message || '重发失败')
  } finally {
    resendingId.value = null
  }
}

const changePage = async (delta) => {
  logs.page = Math.max(1, logs.page + delta)
  await loadLogs()
}

const markRead = async (item) => {
  await api.readMsg(item.id)
  item.read = true
  inbox.unread = Math.max(0, inbox.unread - 1)
}

onMounted(loadAll)
</script>

<style scoped>
.alert-bar { display: flex; flex-direction: column; gap: 4px; padding: 10px 14px; margin-bottom: 12px; border-radius: var(--r-sm); background: #FFF6D9; border: 1px solid #F0C36D; color: #7A5200; font-size: 13px; }
.tabs-row { display: flex; gap: 8px; margin-bottom: 12px; }
.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px 16px; font-size: 13px; }
.form-grid label { display: flex; flex-direction: column; gap: 4px; }
.form-grid label input[type='checkbox'] { align-self: flex-start; }
.row-disabled { opacity: .55; }
.inbox-row { display: flex; gap: 10px; align-items: flex-start; justify-content: space-between; padding: 10px 4px; border-bottom: 1px solid var(--line); }
.inbox-row.unread b::before { content: '●'; color: var(--cinnabar); margin-right: 6px; font-size: 10px; }
.inbox-row p { margin: 4px 0; }
</style>
