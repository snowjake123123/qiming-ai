<template>
  <Drawer :open="open" title="企业微信客户联系" width="860px" @close="emit('close')">
    <div class="stack">
      <div class="customer-head">
        <div class="seg" role="tablist" aria-label="客户联系">
          <button v-if="canConfig" type="button" role="tab" :aria-selected="customerTab === 'config'"
                  :class="{ on: customerTab === 'config' }" @click="customerTab = 'config'">对接配置</button>
          <button type="button" role="tab" :aria-selected="customerTab === 'contacts'"
                  :class="{ on: customerTab === 'contacts' }" @click="switchTab('contacts')">客户列表</button>
          <button type="button" role="tab" :aria-selected="customerTab === 'group'"
                  :class="{ on: customerTab === 'group' }" @click="switchTab('group')">企业群发</button>
        </div>
        <span class="spacer"></span>
        <span v-if="canConfig" class="tag" :class="customerConfig.configured ? 'tag-jade' : 'tag-plain'">
          {{ customerConfig.configured ? (customerConfig.enabled === 1 ? '已启用' : '未启用') : '未配置' }}
        </span>
      </div>

      <template v-if="customerTab === 'config' && canConfig">
        <div class="info-line">
          客户联系用于渠道活码加员工企微好友、加好友回调入线索池、自动欢迎语和企业群发。
          <div style="margin-top: 6px">
            企微主体与能力凭据已统一维护：
            <router-link to="/pc/wecom-access" class="btn-link">前往「企业微信接入」配置</router-link>
          </div>
        </div>
        <div v-if="accessOverview && accessOverview.entity" class="config-summary-box">
          <div class="row" style="gap: 8px; flex-wrap: wrap">
            <span class="small muted">企业主体</span>
            <b class="mono">{{ accessOverview.entity.corpId || '未配置' }}</b>
            <span class="tag" :class="accessOverview.entity.configured ? 'tag-jade' : 'tag-amber'">
              {{ accessOverview.entity.configured ? '已接入' : '未配置' }}
            </span>
            <span v-if="accessOverview.entity.providerManaged" class="tag tag-plain">服务商代管</span>
          </div>
          <div v-if="accessOverview.capabilities" class="small" style="margin-top: 6px">
            <template v-for="cap in accessOverview.capabilities" :key="cap.capability">
              <span v-if="cap.capability === 'CUSTOMER_CONTACT'">
                客户联系状态：{{ cap.statusLabel }} · 使用范围：{{ cap.scopeStatus === 'OK' ? '正常' : (cap.scopeStatus || '待检测') }}
                <template v-if="cap.secretMode === 'UNIFIED'"> · 使用统一自建应用 Secret</template>
              </span>
            </template>
          </div>
          <div v-if="corpMismatchWarning" class="small" style="color: var(--cinnabar); margin-top: 6px; line-height: 1.6">
            {{ corpMismatchWarning }}
          </div>
          <div v-if="configIssues.length" class="small" style="margin-top: 6px; line-height: 1.6">
            <div v-for="issue in configIssues" :key="issue.code" :style="{ color: issue.level === 'ERROR' ? 'var(--cinnabar)' : 'var(--amber)' }">
              · {{ issue.title }}：{{ issue.fix }}
            </div>
          </div>
        </div>
        <div v-if="customerConfig.providerManaged" class="info-line">
          回调入口：{{ customerConfig.callbackUrl }}
          <button class="btn-link" @click="copyText(customerConfig.callbackUrl)">复制</button>
          <div style="margin-top: 6px">服务商授权：{{ customerConfig.providerAuthorized ? '已授权' : '未授权' }}
            <template v-if="customerConfig.providerCorpName"> · {{ customerConfig.providerCorpName }}</template>
          </div>
        </div>
        <div style="display: flex; flex-direction: column; gap: 6px; padding: 10px 12px; border: 1px solid var(--line); border-radius: 10px; background: #FBFAF5">
          <div class="row" style="gap: 8px; flex-wrap: wrap">
            <span class="small muted">接口权限</span>
            <span class="tag" :class="permissionTone">{{ permissionLabel }}</span>
            <span class="small muted" style="margin-left: 10px">客户联系使用范围</span>
            <span class="tag" :class="scopeTone">{{ scopeLabel }}</span>
            <span class="spacer"></span>
            <span v-if="!customerConfig.permissionStatus && !customerConfig.scopeStatus && !customerConfig.lastError" class="small muted">
              尚未检测，点击下方「测试接口并刷新权限状态」
            </span>
          </div>
          <div v-if="customerConfig.lastError" class="small" style="color: var(--cinnabar); line-height: 1.6">
            最近错误：{{ customerConfig.lastError }}
          </div>
        </div>
        <div class="row" style="gap: 16px; flex-wrap: wrap">
          <label class="checkbox-item"><input type="checkbox" v-model="customerForm.enabled" /> 启用客户联系</label>
          <label class="checkbox-item"><input type="checkbox" v-model="customerForm.welcomeEnabled" /> 加好友自动欢迎语</label>
        </div>
        <div class="field">
          <label>默认欢迎语（使用平台 API 发送欢迎语时请关闭企业微信管理端欢迎语，避免冲突）</label>
          <textarea v-model="customerForm.welcomeText" class="textarea" rows="2" placeholder="您好，欢迎添加企业微信，后续由我为您服务～"></textarea>
          <div class="field-hint">
            WelcomeCode 仅在收到加好友事件后 20 秒内有效且只能调用一次；若已在企业微信管理端配置成员欢迎语，事件不会返回 WelcomeCode，本平台会自动跳过并记录状态。
          </div>
        </div>
        <div class="field">
          <label>默认欢迎语链接（可选，H5/资料链接；留空时自动使用该渠道落地页便于补全手机号）</label>
          <input v-model.trim="customerForm.welcomeLink" class="input" placeholder="https://..." />
        </div>
        <div class="row" style="flex-wrap: wrap">
          <button class="btn btn-sm" @click="memberSyncOpen = true">同步企微组织与成员</button>
          <button class="btn btn-sm" :disabled="customerBusy" @click="testCustomerConfig">测试接口并刷新权限状态</button>
          <router-link to="/pc/wecom-access" class="btn btn-sm">企业微信接入配置</router-link>
          <span class="spacer"></span>
          <button class="btn btn-primary btn-sm" :disabled="customerBusy" @click="saveCustomerConfig">
            {{ customerBusy ? '处理中…' : '保存欢迎语与开关' }}
          </button>
        </div>
      </template>

      <template v-else-if="customerTab === 'contacts'">
        <div class="contact-toolbar">
          <input v-model.trim="contactFilter.keyword" class="input contact-search" placeholder="搜索客户 / 线索 / 手机号" @keyup.enter="searchCustomerContacts" />
          <select v-model="contactFilter.status" class="select contact-status" @change="searchCustomerContacts">
            <option value="ACTIVE">已添加</option>
            <option value="PENDING_VERIFY">待验证</option>
            <option value="DELETED">已删除</option>
            <option value="">全部</option>
          </select>
          <button class="btn btn-sm contact-query" @click="searchCustomerContacts">查询</button>
          <button class="btn btn-sm btn-pine contact-sync"
                  :disabled="customerBusy || !canSyncCustomer"
                  :title="!canSyncCustomer ? '请先在「企业微信接入」完成客户联系配置并启用' : '从企微同步客户'"
                  @click="syncCustomerContacts">从企微同步客户</button>
        </div>
        <div v-if="!customerContacts.length" class="empty" style="padding: 18px">
          暂无客户。客户扫「加企微好友」渠道码后会自动进入；也可点击「从企微同步客户」补拉历史客户。
        </div>
        <div v-else class="customer-list">
          <div v-for="c in customerContacts" :key="c.id" class="customer-row">
            <div style="min-width: 0; flex: 1">
              <b>{{ c.parentName || c.name || ('客户 ' + (c.externalUserId || '').slice(-6)) }}</b>
              <span class="tag tag-plain" style="margin-left: 6px">{{ c.status === 'ACTIVE' ? '已添加' : c.status === 'PENDING_VERIFY' ? '待验证' : '非好友/已删除' }}</span>
              <div class="small muted">
                <template v-if="!c.leadId">线索：{{ c.childName || '-' }} · </template>{{ c.phone || '未留手机' }} · 阶段 {{ c.stage || '-' }} · 意向 {{ c.intentLevel || '-' }} · 负责人 {{ c.ownerName || '未分配' }}
              </div>
              <div class="small muted">
                接待员工 {{ c.staffName }} · 渠道 {{ c.channelName || '-' }} · 添加于 {{ (c.addTime || c.createdAt || '').replace('T', ' ').slice(0, 16) }}
                · 欢迎语 {{ welcomeLabel(c.welcomeStatus, c.welcomeError) }}
              </div>
            </div>
            <div class="row lead-row-actions" style="gap: 4px; flex-wrap: wrap; align-items: center">
              <button v-if="c.leadId" class="btn btn-sm lead-preview-btn" :title="'查看线索：' + leadName(c)"
                      @click="openLeadFromContact(c)">{{ leadName(c) }}</button>
              <button v-if="c.status === 'ACTIVE' && c.welcomeStatus !== 'SUCCESS'" class="btn btn-sm" :disabled="customerBusy"
                      @click="resendWelcome(c.id)">补发欢迎语</button>
            </div>
          </div>
        </div>
        <div v-if="contactTotal > 0" class="contact-pager">
          <span class="small muted">共 {{ contactTotal }} 位客户 · 第 {{ contactPage }} / {{ contactTotalPages }} 页</span>
          <span class="spacer"></span>
          <select v-model.number="contactPageSize" class="select pager-size" aria-label="每页条数" @change="changeContactPageSize">
            <option :value="20">20 条/页</option>
            <option :value="50">50 条/页</option>
            <option :value="100">100 条/页</option>
          </select>
          <button class="btn btn-sm" :disabled="contactPage <= 1 || customerBusy" @click="loadCustomerContacts(contactPage - 1)">上一页</button>
          <button class="btn btn-sm" :disabled="contactPage >= contactTotalPages || customerBusy" @click="loadCustomerContacts(contactPage + 1)">下一页</button>
        </div>
      </template>

      <template v-else-if="customerTab === 'group'">
        <div class="info-line">
          企业群发会在企业微信创建群发任务，对应员工需在企业微信客户端「群发助手」确认发送，平台不能代为静默发送；
          发送对象仅限已添加的企微客户，已成交或已删除好友的客户自动跳过。同一客户被多个员工添加时只选最近互动的唯一员工发送；
          群发额度由企业微信按客户维度配置（每天 / 每周 / 每月），平台记录不一定完整，实际是否发送成功以结果回执为准；任务的到期时间仅作为平台内部员工确认提醒 SLA。
        </div>
        <div class="group-compose">
          <div class="field-row">
            <div class="field"><label>任务标题</label><input v-model.trim="groupForm.title" class="input" placeholder="如 暑期试听邀请" /></div>
            <div class="field"><label>链接标题</label><input v-model.trim="groupForm.linkTitle" class="input" placeholder="默认同任务标题" /></div>
          </div>
          <div class="field">
            <label>群发文本</label>
            <textarea v-model="groupForm.content" class="textarea" rows="3" placeholder="给家长的群发内容，建议引导点击 H5 查看详情"></textarea>
          </div>
          <div class="field">
            <label>H5 / 落地页链接（可选，作为链接卡片附件）</label>
            <input v-model.trim="groupForm.linkUrl" class="input" placeholder="https://..." />
            <div class="small muted" style="margin-top: 4px; line-height: 1.6">
              填写渠道落地页链接（/c/渠道码）时，系统会自动为每位客户生成带专属 cc 参数的链接，客户在落地页填手机号会合并到当前客户线索，不重复建线索；普通链接仍由客户共用。
            </div>
          </div>
          <div class="field-row">
            <div class="field">
              <label>按渠道筛选（可选）</label>
              <select v-model="groupForm.channelId" class="select">
                <option value="">全部渠道</option>
                <option v-for="ch in customerChannels" :key="ch.id" :value="ch.id">{{ ch.name }}</option>
              </select>
            </div>
            <div class="field">
              <label>按接待员工筛选（可选）</label>
              <select v-model="groupForm.staffId" class="select">
                <option value="">全部员工</option>
                <option v-for="s in staffOptions" :key="s.id" :value="s.id">{{ s.name }}（{{ s.wecomUserId }}）</option>
              </select>
            </div>
          </div>
          <div class="row" style="gap: 8px; flex-wrap: wrap">
            <button class="btn btn-sm" :disabled="customerBusy" @click="previewGroupSend">预览人数</button>
            <span v-if="groupPreview" class="small muted">符合条件客户 {{ groupPreview.contactCount }} 位，涉及 {{ groupPreview.staffCount }} 位员工<template v-if="groupPreview.perCustomerLink">（落地页链接将按客户生成专属 cc 链接，每位客户一个任务）</template></span>
            <span class="spacer"></span>
            <button class="btn btn-primary btn-sm" :disabled="customerBusy || !groupForm.content.trim()" @click="createGroupSend">
              {{ customerBusy ? '提交中…' : '创建群发任务' }}
            </button>
          </div>
        </div>

        <div class="divider"></div>
        <div class="row">
          <b class="small">群发任务</b>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="customerBusy" @click="loadGroupTasks">刷新</button>
          <button class="btn btn-sm" :disabled="customerBusy" @click="syncAllTasks">同步全部结果</button>
        </div>
        <div v-if="!groupTasks.length" class="empty" style="padding: 16px">暂无群发任务</div>
        <div v-for="t in groupTasks" :key="t.id" class="customer-row" style="margin-top: 8px">
          <div style="min-width: 0; flex: 1">
            <b>{{ t.title }}</b>
            <span class="tag" :class="taskTagClass(t.status)" style="margin-left: 6px">{{ taskStatusLabel(t.status) }}</span>
            <div class="small muted">
              执行员工 {{ t.senderName }} · 共 {{ t.totalCount }} · 员工{{ t.confirmedCount ? '已确认' : '待确认' }} · 已发成功 {{ t.sentCount }} · 失败 {{ t.failedCount }} · 未发送 {{ t.pendingCount }}
              · 创建 {{ (t.createdAt || '').replace('T', ' ').slice(0, 16) }}
            </div>
            <div class="small muted">{{ t.content }}</div>
          </div>
          <div class="row" style="gap: 4px; flex-wrap: wrap">
            <button class="btn btn-sm" @click="openTaskDetail(t)">详情</button>
            <button class="btn btn-sm" :disabled="customerBusy" @click="syncOneTask(t.id)">同步</button>
            <button v-if="t.status === 'WAITING_STAFF_CONFIRM' || t.status === 'PARTIAL'" class="btn btn-sm" :disabled="customerBusy" @click="remindTask(t.id)">提醒员工</button>
          </div>
        </div>
      </template>
    </div>
  </Drawer>

  <Drawer :open="taskDetailOpen" title="群发任务详情" width="720px" @close="taskDetailOpen = false">
    <div v-if="taskDetail" class="stack">
      <div class="info-line">
        任务：{{ taskDetail.title }} · 员工 {{ taskDetail.senderName }} · 状态 {{ taskStatusLabel(taskDetail.status) }} · 员工{{ taskDetail.confirmedCount ? '已确认' : '待确认' }} · 已发成功 {{ taskDetail.sentCount }} / {{ taskDetail.totalCount }}
        <div v-if="taskDetail.linkUrl" class="small muted" style="margin-top: 4px; word-break: break-all">链接：{{ taskDetail.linkUrl }}</div>
        <div v-if="taskDetail.linkUrl && taskDetail.linkUrl.includes('/c/') && !/[?&]cc=/.test(taskDetail.linkUrl) && taskDetail.totalCount > 1"
             class="small" style="margin-top: 4px; color: var(--amber)">
          该任务使用历史通用落地页链接（未带客户专属 cc 参数），客户留资可能无法合并到原线索；建议重新创建群发以生成每位客户专属链接。
        </div>
      </div>
      <div v-for="r in taskDetail.results || []" :key="r.id" class="customer-row">
        <div style="flex: 1; min-width: 0">
          <b>{{ r.parentName || r.externalUserId }}</b>
          <div class="small muted">{{ r.childName }} · {{ r.phone || '未留手机' }} {{ r.failReason ? '· ' + r.failReason : '' }}</div>
        </div>
        <span class="tag" :class="r.sendStatus === 'SENT' ? 'tag-jade' : r.sendStatus === 'FAILED' ? 'tag-cinnabar' : 'tag-plain'">
          {{ r.sendStatus === 'SENT' ? '已发送' : r.sendStatus === 'FAILED' ? '发送失败' : '未发送' }}
        </span>
      </div>
    </div>
  </Drawer>

  <WecomMemberSyncDrawer :open="memberSyncOpen" @close="memberSyncOpen = false" @synced="loadCustomerConfig" />

  <Toast :text="toast" />
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { api } from '../api'
import { useAuthStore } from '../stores/auth'
import Drawer from './Drawer.vue'
import Toast from './Toast.vue'
import WecomMemberSyncDrawer from './WecomMemberSyncDrawer.vue'

const props = defineProps({ open: Boolean })
const emit = defineEmits(['close', 'open-lead'])
const auth = useAuthStore()
const canConfig = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

const toast = ref('')
const customerTab = ref('config')
const memberSyncOpen = ref(false)
const customerBusy = ref(false)
const customerConfig = ref({})
const accessOverview = ref(null)
const staffOptions = ref([])
const customerForm = reactive({
  corpId: '', contactSecret: '', token: '', encodingAesKey: '', callbackUrl: '',
  enabled: false, welcomeEnabled: true, welcomeText: '', welcomeLink: ''
})
const customerContacts = ref([])
const contactTotal = ref(0)
const contactPage = ref(1)
const contactPageSize = ref(20)
const contactTotalPages = computed(() => Math.max(1, Math.ceil(contactTotal.value / contactPageSize.value)))
const contactFilter = reactive({ keyword: '', status: 'ACTIVE' })
const customerChannels = ref([])
const groupForm = reactive({ title: '', content: '', linkUrl: '', linkTitle: '', channelId: '', staffId: '' })
const groupPreview = ref(null)
const groupTasks = ref([])
const taskDetailOpen = ref(false)
const taskDetail = ref(null)

const permissionLabel = computed(() => ({
  OK: '正常',
  NO_PERMISSION: '无接口权限',
  NO_SCOPE: '无接口权限 / 使用范围受限',
  ERROR: '检测失败',
  PENDING: '待检测'
}[customerConfig.value.permissionStatus] || '待检测'))
const scopeLabel = computed(() => ({
  OK: '正常',
  EMPTY: '使用范围内暂无成员',
  NO_SCOPE: '成员未加入使用范围或账号不一致',
  PENDING: '待检测'
}[customerConfig.value.scopeStatus] || '待检测'))
const permissionTone = computed(() => ({
  OK: 'tag-jade', NO_PERMISSION: 'tag-cinnabar', NO_SCOPE: 'tag-cinnabar', ERROR: 'tag-cinnabar', PENDING: 'tag-amber'
}[customerConfig.value.permissionStatus] || 'tag-plain'))
const scopeTone = computed(() => ({
  OK: 'tag-jade', EMPTY: 'tag-amber', NO_SCOPE: 'tag-cinnabar', PENDING: 'tag-amber'
}[customerConfig.value.scopeStatus] || 'tag-plain'))

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const copyText = async (text) => {
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    notify('已复制')
  } catch (e) {
    notify('复制失败，请手动复制')
  }
}

const corpMismatchWarning = computed(() => {
  const issue = (accessOverview.value?.issues || []).find(i => i.code === 'CORP_MISMATCH')
  return issue ? issue.impact + '，请前往「企业微信接入」统一企业主体。' : ''
})
const configIssues = computed(() => {
  const list = accessOverview.value?.issues || []
  return list.filter(i => ['CORP_MISMATCH', 'DISCONNECTED', 'CALLBACK_PENDING_CUSTOMER_CONTACT', 'PROVIDER_UNAUTHORIZED'].includes(i.code)
    || (i.code && i.code.startsWith('CAP_CUSTOMER_CONTACT')))
})
const canSyncCustomer = computed(() => {
  const cap = accessOverview.value?.capabilities?.find(c => c.capability === 'CUSTOMER_CONTACT')
  if (cap) return !!cap.enabled && cap.status === 'OK'
  return !!customerConfig.value.configured && customerConfig.value.enabled === 1
})

const loadAccessOverview = async () => {
  try {
    accessOverview.value = await api.wecomAccessOverview()
  } catch (e) {
    accessOverview.value = null
  }
}

const loadCustomerConfig = async () => {
  if (!canConfig.value) return
  const data = await api.wecomCustomerConfig()
  customerConfig.value = data || {}
  staffOptions.value = data?.staffOptions || []
  await loadAccessOverview()
  const useCustom = data.callbackUrl && data.defaultCallbackUrl && data.callbackUrl !== data.defaultCallbackUrl
    ? data.callbackUrl : ''
  Object.assign(customerForm, {
    corpId: data.corpId || '',
    contactSecret: data.contactSecret || '',
    token: data.token || '',
    encodingAesKey: data.encodingAesKey || '',
    callbackUrl: useCustom,
    enabled: data.enabled === 1,
    welcomeEnabled: data.welcomeEnabled !== 0,
    welcomeText: data.welcomeText || '',
    welcomeLink: data.welcomeLink || ''
  })
}

const loadStaffOptions = async () => {
  try {
    staffOptions.value = (await api.marketingWecomStaffOptions()) || []
  } catch (e) {
    staffOptions.value = []
  }
}

const loadCustomerChannels = async () => {
  try {
    customerChannels.value = (await api.marketingChannels()) || []
  } catch (e) {
    customerChannels.value = []
  }
}

const init = async () => {
  customerTab.value = canConfig.value ? 'config' : 'contacts'
  customerBusy.value = true
  try {
    await loadCustomerChannels()
    if (canConfig.value) {
      await loadCustomerConfig()
    } else {
      await loadStaffOptions()
      await loadCustomerContacts(1)
    }
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const switchTab = (tab) => {
  if (tab === 'config' && !canConfig.value) return
  customerTab.value = tab
  if (tab === 'contacts') {
    loadCustomerContacts(1)
  } else if (tab === 'group') {
    loadGroupTasks()
  }
}

watch(() => props.open, (value) => {
  if (value) {
    init()
  } else {
    taskDetailOpen.value = false
    memberSyncOpen.value = false
  }
})

const saveCustomerConfig = async () => {
  customerBusy.value = true
  try {
    // 凭证类字段统一在「企业微信接入」维护，这里只保存欢迎语与启用开关
    await api.saveWecomCustomerConfig({
      enabled: customerForm.enabled,
      welcomeEnabled: customerForm.welcomeEnabled,
      welcomeText: customerForm.welcomeText,
      welcomeLink: customerForm.welcomeLink
    })
    await loadCustomerConfig()
    notify('客户联系开关与欢迎语已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const testCustomerConfig = async () => {
  customerBusy.value = true
  try {
    const result = await api.testWecomCustomerConfig()
    notify(result?.message || (result?.tokenOk ? '客户联系接口连通正常' : '测试失败'))
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
    try { await loadCustomerConfig() } catch (e) { /* 状态刷新失败不影响测试结果提示 */ }
  }
}

const loadCustomerContacts = async (targetPage) => {
  if (typeof targetPage === 'number' && targetPage >= 1) contactPage.value = targetPage
  customerBusy.value = true
  try {
    const params = { page: contactPage.value, size: contactPageSize.value }
    if (contactFilter.keyword) params.keyword = contactFilter.keyword.trim()
    if (contactFilter.status) params.status = contactFilter.status
    const data = await api.wecomCustomerContacts(params)
    customerContacts.value = data?.items || []
    contactTotal.value = Number(data?.total || 0)
    const maxPage = Math.max(1, Math.ceil(contactTotal.value / contactPageSize.value))
    if (contactPage.value > maxPage) {
      contactPage.value = maxPage
      await loadCustomerContacts()
    }
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const searchCustomerContacts = () => loadCustomerContacts(1)
const changeContactPageSize = () => loadCustomerContacts(1)

const leadName = (contact) => contact.childName || contact.parentName || contact.name || '查看线索'
const openLeadFromContact = (contact) => {
  if (contact?.leadId) {
    emit('open-lead', contact.leadId)
  }
}

const syncCustomerContacts = async () => {
  customerBusy.value = true
  try {
    const result = await api.syncWecomCustomerContacts()
    notify(`同步完成：客户 ${result.synced || 0} 位，新建线索 ${result.leadsCreated || 0} 条`)
    await loadCustomerContacts(1)
    if (canConfig.value) await loadCustomerConfig()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const welcomeLabel = (status, error) => {
  if (status === 'SUCCESS') return '已发送'
  if (status === 'PENDING') return '待员工在企微确认'
  if (status === 'FAILED') return '失败' + (error ? `（${error}）` : '')
  if (status === 'SKIPPED') return '已跳过' + (error ? `（${error}）` : '')
  return '未发送'
}

const resendWelcome = async (id) => {
  customerBusy.value = true
  try {
    const result = await api.resendWecomCustomerWelcome(id)
    notify(result?.message || '已创建欢迎语补发任务')
    await loadCustomerContacts()
    if (canConfig.value) await loadCustomerConfig()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const previewGroupSend = async () => {
  customerBusy.value = true
  try {
    groupPreview.value = await api.wecomCustomerGroupPreview({ ...groupForm })
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const createGroupSend = async () => {
  customerBusy.value = true
  try {
    const result = await api.createWecomCustomerGroupSend({ ...groupForm })
    notify(result?.message || '群发任务已创建')
    groupPreview.value = null
    await loadGroupTasks()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const loadGroupTasks = async () => {
  customerBusy.value = true
  try {
    groupTasks.value = (await api.wecomGroupSendTasks()) || []
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const syncOneTask = async (id) => {
  customerBusy.value = true
  try {
    taskDetail.value = await api.syncWecomGroupSendTask(id)
    notify('群发结果已同步')
    await loadGroupTasks()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const syncAllTasks = async () => {
  customerBusy.value = true
  try {
    const result = await api.syncWecomGroupSendTasks()
    notify(`已同步 ${result.synced || 0} 个任务${result.errors ? '，失败 ' + result.errors + ' 个' : ''}`)
    await loadGroupTasks()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const remindTask = async (id) => {
  customerBusy.value = true
  try {
    const result = await api.remindWecomGroupSendTask(id)
    notify(result?.message || '已提醒执行员工')
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const openTaskDetail = async (task) => {
  try {
    taskDetail.value = await api.wecomGroupSendTaskDetail(task.id)
    taskDetailOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

const taskStatusLabel = (status) => ({
  WAITING_STAFF_CONFIRM: '待员工确认发送',
  SENDING: '员工已确认，等待回执',
  PARTIAL: '部分已发送',
  SENT: '已发送',
  FAILED: '发送失败',
  EXPIRED: '已过期'
}[status] || status || '-')

const taskTagClass = (status) => ({
  WAITING_STAFF_CONFIRM: 'tag-amber',
  SENDING: 'tag-amber',
  PARTIAL: 'tag-amber',
  SENT: 'tag-jade',
  FAILED: 'tag-cinnabar',
  EXPIRED: 'tag-plain'
}[status] || 'tag-plain')
</script>

<style scoped>
.config-summary-box {
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #fbfaf5;
}
.customer-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.customer-head .seg { flex-wrap: wrap; }
.contact-toolbar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.contact-search { flex: 1; min-width: 160px; }
.contact-status { width: 140px; }
.customer-list { display: flex; flex-direction: column; gap: 8px; }
.customer-row { display: flex; align-items: flex-start; gap: 10px; padding: 11px 12px; border: 1px solid var(--line); border-radius: 10px; background: var(--card); transition: border-color .15s, box-shadow .15s; }
.lead-row-actions { flex: none; max-width: 220px; justify-content: flex-end; }
.lead-preview-btn { max-width: 180px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; border-color: #CFE0D4; background: #F4F8F4; color: var(--pine-deep); font-weight: 500; }
.lead-preview-btn:hover { border-color: var(--pine); background: var(--jade-soft); }
.contact-pager { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; padding: 12px 4px 2px; border-top: 1px dashed var(--line-2); margin-top: 4px; }
.pager-size { width: auto; min-width: 104px; height: 32px; font-size: 12.5px; padding: 0 8px; }
.customer-row:hover { border-color: #C9D9CE; box-shadow: 0 4px 12px -10px rgba(23, 82, 74, .4); }
.customer-row b { font-size: 13.5px; color: var(--ink); }
.checkbox-item { display: inline-flex; align-items: center; gap: 7px; padding: 6px 11px; border: 1px solid var(--line); border-radius: 999px; background: var(--card); font-size: 13px; cursor: pointer; transition: .15s; }
.checkbox-item:hover { border-color: #B9CFC4; }
.checkbox-item:has(input:checked) { border-color: var(--pine); background: var(--pine-soft); color: var(--pine-deep); }
.checkbox-item input { width: 15px; height: 15px; accent-color: var(--pine); cursor: pointer; }
.field-hint { margin-top: 2px; font-size: 11.5px; line-height: 1.65; color: var(--ink-3); }
.group-compose { display: flex; flex-direction: column; gap: 10px; padding: 12px; border: 1px solid var(--line); border-radius: 12px; background: #FBFCFA; }

@media (max-width: 860px) {
  .customer-head .seg { flex-wrap: wrap; overflow-x: visible; width: 100%; }
  .contact-toolbar { display: grid; grid-template-columns: 1fr auto; gap: 8px; }
  .contact-search { grid-column: 1 / -1; width: 100%; min-width: 0; height: 42px; }
  .contact-status { width: 100%; height: 42px; }
  .contact-query { height: 42px !important; padding: 0 18px !important; }
  .contact-sync { grid-column: 1 / -1; width: 100%; height: 44px !important; font-size: 14px !important; }
  .customer-row { flex-direction: column; align-items: stretch; gap: 8px; padding: 12px; border-radius: 12px; }
  .customer-row > div:first-child { width: 100%; min-width: 0; }
  .customer-row > .row { width: 100%; }
  .customer-row b { font-size: 15px; }
  .customer-row .small { font-size: 12px !important; line-height: 1.7; }
  .lead-row-actions { max-width: none; width: 100%; justify-content: flex-start; flex-wrap: wrap; gap: 8px !important; }
  .lead-row-actions .btn { height: 38px !important; font-size: 13px !important; padding: 0 12px !important; }
  .lead-preview-btn { flex: 1 1 auto; max-width: 100%; min-width: 0; text-align: left; }
  .contact-pager { gap: 6px; }
  .contact-pager .btn { height: 38px !important; }
  .pager-size { height: 38px !important; }
}
</style>
