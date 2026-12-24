<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">消息</div>
        <div class="page-sub">我的通知是我收到的站内信；发送记录是系统 / 员工发出的消息，仅管理员可见</div>
      </div>
      <div class="page-actions">
        <router-link v-if="canManage" to="/pc/wechat-mp" class="btn btn-sm">
          渠道与模板配置（家校触达）→
        </router-link>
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
      <span v-if="canManage" class="small muted" style="align-self: center; margin-left: 4px">
        短信、服务号与模板统一在「家校触达」配置，这里只保留通知与发送记录
      </span>
    </div>

    <!-- 发送日志 -->
    <template v-if="tab === 'logs'">
      <div class="card pad-sm">
        <div class="row" style="flex-wrap: wrap; gap: 8px">
          <select v-model="filters.templateCode" class="input" style="width: 190px">
            <option value="">全部模板</option>
            <option v-for="t in templates" :key="t.code" :value="t.code">{{ t.code }}</option>
          </select>
          <select v-model="filters.channel" class="input" style="width: 150px">
            <option value="">全部渠道</option>
            <option value="SMS">短信</option>
            <option value="WECHAT_MP">服务号模板消息</option>
            <option value="INBOX">站内信</option>
          </select>
          <select v-model="filters.status" class="input" style="width: 130px">
            <option value="">全部状态</option>
            <option value="PENDING">待发送</option>
            <option value="SENT">已发送</option>
            <option value="DELIVERED">已送达</option>
            <option value="FAILED">发送失败</option>
            <option value="SKIPPED">已跳过</option>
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
                <td>{{ channelLabel(row.channel) }}</td>
                <td class="small">{{ row.phone || receiverLabel(row.receiverType) }}<span v-if="row.refType"> · {{ row.refType }}#{{ row.refId }}</span></td>
                <td><span class="tag" :class="statusTone(row.status)">{{ statusLabel(row.status) }}</span></td>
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
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
// 发送记录只对管理员开放；渠道与模板配置已统一收敛到「家校触达」，这里不再重复配置
const canManage = computed(() => ['BOSS', 'FINANCE', 'PLATFORM_ADMIN'].includes(auth.user?.role || ''))

const tabs = computed(() => [
  { key: 'inbox', label: '我的通知' },
  ...(canManage.value ? [{ key: 'logs', label: '发送记录' }] : [])
])
const tab = ref('inbox')
const loading = ref(false)
const resendingId = ref(null)
const toast = ref('')
const alerts = ref([])
const templates = ref([])
const filters = reactive({ templateCode: '', channel: '', status: '', keyword: '' })
const logs = reactive({ items: [], total: 0, page: 1, size: 20 })
const inbox = reactive({ items: [], unread: 0 })

const notify = (text) => { toast.value = text; setTimeout(() => (toast.value = ''), 1800) }

const statusTone = (status) => ({
  SENT: 'tag-jade', DELIVERED: 'tag-jade', FAILED: 'tag-cinnabar', SKIPPED: 'tag-amber', PENDING: 'tag-amber'
}[status] || '')
const channelLabel = (channel) => ({
  SMS: '短信', WECHAT_MP: '服务号模板消息', INBOX: '站内信'
}[channel] || channel || '—')
const statusLabel = (status) => ({
  PENDING: '待发送', SENT: '已发送', DELIVERED: '已送达', FAILED: '发送失败', SKIPPED: '已跳过'
}[status] || status || '—')
const receiverLabel = (type) => ({ PARENT: '家长', STAFF: '员工' }[type] || type || '—')

const loadTemplates = async () => { templates.value = await api.msgTemplates() }
const loadAlerts = async () => { alerts.value = await api.msgAlerts() }
const loadLogs = async () => {
  Object.assign(logs, await api.msgLogs({ ...filters, page: logs.page, size: logs.size }))
}
const loadInbox = async () => { Object.assign(inbox, await api.msgInbox({ page: 1, size: 50 })) }

const loadAll = async () => {
  loading.value = true
  try {
    // 所有角色都能读「我的通知」；发送记录 / 模板筛选只有管理员才有权限
    if (canManage.value) {
      await Promise.all([loadTemplates(), loadAlerts(), loadLogs()])
    }
    await loadInbox()
  } catch (e) {
    notify(e.message || '加载失败')
  } finally {
    loading.value = false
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
.tabs-row { display: flex; gap: 8px; margin-bottom: 12px; flex-wrap: wrap; }
.inbox-row { display: flex; gap: 10px; align-items: flex-start; justify-content: space-between; padding: 10px 4px; border-bottom: 1px solid var(--line); }
.inbox-row.unread b::before { content: '●'; color: var(--cinnabar); margin-right: 6px; font-size: 10px; }
.inbox-row p { margin: 4px 0; }
</style>
