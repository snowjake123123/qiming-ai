<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">家校触达</div>
        <div class="page-sub">服务号模板消息、订阅号客服消息、短信三层通道，按顺序自动降级，保证家长收得到</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load">刷新</button>
        <button class="btn btn-sm" :disabled="testing" @click="test">{{ testing ? '测试中…' : '测试发送' }}</button>
        <button class="btn btn-sm btn-primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存配置' }}</button>
      </div>
    </div>

    <div class="info-line" style="margin-bottom: 14px">
      本页统一维护消息渠道与模板配置：上方是服务号凭据与家校提醒模板 ID，下方是阿里云短信与业务消息模板（与「消息 → 发送记录」共用同一份凭据），不再在其他页面重复配置。
      发送顺序：服务号模板消息 → 失败或订阅号时用公众号客服消息（家长 48 小时内互动过）→ 仍未送达按配置发短信。
    </div>

    <div class="split">
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">服务号配置</b>
          <span class="spacer"></span>
          <span class="tag" :class="config.enabled && config.configured ? 'tag-jade' : 'tag-amber'">
            {{ config.enabled && config.configured ? '已启用' : config.configured ? '已配置未启用' : '未配置' }}
          </span>
        </div>
        <div class="stack" style="margin-top: 12px">
          <div class="field">
            <label>公众号类型</label>
            <select v-model="form.mpType" class="select">
              <option value="SERVICE">服务号（优先模板消息）</option>
              <option value="SUBSCRIPTION">订阅号（只能客服消息）</option>
            </select>
          </div>
          <div class="field-row">
            <div class="field">
              <label>AppID</label>
              <input v-model="form.appId" class="input" placeholder="wx 开头的 AppID" />
            </div>
            <div class="field">
              <label>AppSecret</label>
              <input v-model="form.appSecret" class="input" type="password"
                     :placeholder="config.appSecretMasked || '微信公众平台 → 基本配置'" />
            </div>
          </div>
          <div class="field">
            <label>上课提醒模板 ID</label>
            <input v-model="form.lessonTemplateId" class="input" placeholder="如 AbCdEf123..." />
          </div>
          <div class="field-row">
            <div class="field">
              <label>课评分享模板 ID（可选）</label>
              <input v-model="form.feedbackTemplateId" class="input" />
            </div>
            <div class="field">
              <label>满意度调查模板 ID（可选）</label>
              <input v-model="form.surveyTemplateId" class="input" />
            </div>
          </div>
          <div class="field-row">
            <div class="field">
              <label>测试 openid</label>
              <input v-model="form.testOpenid" class="input" placeholder="先关注服务号，再填自己的 openid" />
            </div>
            <div class="field" style="justify-content: flex-end">
              <label>启用家校触达</label>
              <label class="switch-row">
                <input v-model="form.enabled" type="checkbox" />
                <span class="small">{{ form.enabled ? '已开启，消息中心会触达家长' : '已关闭' }}</span>
              </label>
            </div>
          </div>
          <div class="field">
            <label>客服消息兜底（订阅号建议开启）</label>
            <label class="switch-row">
              <input v-model="form.kfFallback" type="checkbox" />
              <span class="small">
                {{ form.kfFallback ? '模板消息不可用时自动发客服消息（需家长 48 小时内互动过）' : '已关闭' }}
              </span>
            </label>
          </div>
          <div class="info-line">密钥保存后只回显后 4 位；修改 AppID 会自动刷新 access_token 缓存。</div>
        </div>
      </div>

      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">一键推送待发送提醒</b>
          <span class="spacer"></span>
        </div>
        <div class="small muted" style="margin-top: 6px; line-height: 1.7">
          和「上课提醒」共用一份数据：这里会把「待发送」的上课提醒通过模板消息推给已绑定 openid 的家长，
          没有绑定 openid 的会跳过并提示，不会影响其他家长。
        </div>
        <button class="btn btn-primary btn-block" style="margin-top: 12px" :disabled="pushing" @click="pushNotices">
          {{ pushing ? '推送中…' : '推送上课提醒' }}
        </button>
        <div v-if="pushResult" class="push-result">
          <div class="row small">
            <span>共 {{ pushResult.total || 0 }} 条</span>
            <span class="spacer"></span>
            <span style="color: var(--jade)">成功 {{ pushResult.sent || 0 }}</span>
            <span class="muted">跳过 {{ pushResult.skipped || 0 }}</span>
            <span style="color: var(--cinnabar)">失败 {{ pushResult.failed || 0 }}</span>
          </div>
          <div v-if="pushResult.message" class="small muted" style="margin-top: 6px">{{ pushResult.message }}</div>
          <ul v-if="pushResult.details && pushResult.details.length" class="detail-list">
            <li v-for="(line, index) in pushResult.details" :key="index" class="small muted">{{ line }}</li>
          </ul>
        </div>
      </div>
    </div>

    <div class="card pad-sm" style="margin-top: 14px">
      <div class="row">
        <b class="card-title">短信触达（阿里云短信）</b>
        <span class="spacer"></span>
        <span class="tag" :class="config.smsEnabled ? 'tag-jade' : 'tag-plain'">
          {{ config.smsEnabled ? '已启用' : '未启用' }}
        </span>
      </div>
      <div class="stack" style="margin-top: 12px">
        <div class="field-row">
          <div class="field" style="justify-content: flex-end">
            <label>启用短信</label>
            <label class="switch-row">
              <input v-model="form.smsEnabled" type="checkbox" />
              <span class="small">{{ form.smsEnabled ? '已开启' : '已关闭' }}</span>
            </label>
          </div>
          <div class="field" style="justify-content: flex-end">
            <label>发送策略</label>
            <label class="switch-row">
              <input v-model="form.smsFallbackOnly" type="checkbox" />
              <span class="small">{{ form.smsFallbackOnly ? '微信未送达才发短信' : '每条消息都发短信' }}</span>
            </label>
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>AccessKeyId</label>
            <input v-model="form.smsAccessKey" class="input" placeholder="阿里云 AccessKeyId" />
          </div>
          <div class="field">
            <label>AccessKeySecret</label>
            <input v-model="form.smsAccessSecret" type="password" class="input"
                   :placeholder="config.smsAccessSecretMasked || '阿里云 AccessKeySecret'" />
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>短信签名</label>
            <input v-model="form.smsSignName" class="input" placeholder="如 启明AI" />
          </div>
          <div class="field">
            <label>模板 CODE</label>
            <input v-model="form.smsTemplateCode" class="input" placeholder="SMS_123456789" />
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>模板变量名</label>
            <input v-model="form.smsParamKey" class="input" placeholder="content" />
          </div>
          <div class="field">
            <label>测试手机号</label>
            <input v-model="form.testPhone" class="input" placeholder="11 位手机号" />
          </div>
        </div>
        <div class="row">
          <span class="small muted">短信模板内容需包含 ${content} 变量，发送时把标题和正文拼进去。</span>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="smsTesting" @click="testSms">
            {{ smsTesting ? '发送中…' : '发送测试短信' }}
          </button>
        </div>
      </div>
    </div>

    <div class="card pad-sm" style="margin-top: 14px">
      <div class="row">
        <b class="card-title">业务消息模板</b>
        <span class="small muted">「消息 → 发送记录」里的报名、合同、退费、课酬等通知按这里的渠道链发送</span>
        <span class="spacer"></span>
        <button class="btn btn-sm btn-ghost" :disabled="msgTemplatesLoading" @click="loadMsgTemplates">刷新</button>
      </div>
      <div v-if="msgTemplates.length" class="table-wrap" style="margin-top: 8px">
        <table class="table">
          <thead>
            <tr><th>编码</th><th>名称</th><th>渠道链</th><th>第三方模板 ID</th><th>启用</th><th></th></tr>
          </thead>
          <tbody>
            <tr v-for="t in msgTemplates" :key="t.id">
              <td class="mono small">{{ t.code }}</td>
              <td>{{ t.name }}</td>
              <td class="small">{{ channelsLabel(t.channels) }}</td>
              <td><input v-model="t.thirdCode" class="input" style="width: 160px" placeholder="短信/服务号模板 ID" /></td>
              <td><input v-model="t.enabled" type="checkbox" /></td>
              <td>
                <button class="btn btn-sm" :disabled="msgTplSavingId === t.id" @click="saveMsgTemplate(t)">
                  {{ msgTplSavingId === t.id ? '保存中…' : '保存' }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty" style="padding: 14px">{{ msgTemplatesLoading ? '加载中…' : '暂无业务消息模板' }}</div>
      <div class="small muted" style="margin-top: 8px">
        渠道链按配置顺序自动降级（如 服务号模板消息 → 短信 → 站内信）；第三方模板 ID 为空时该渠道自动跳过，不影响站内信送达。
        短信 / 服务号凭据与上方「服务号配置」「短信触达」共用同一份，无需重复填写。
      </div>
    </div>

    <div class="card pad-sm" style="margin-top: 14px">
      <div class="row">
        <b class="card-title">发送日志</b>
        <span class="spacer"></span>
        <span class="small muted">最近 50 条</span>
      </div>
      <div v-if="logs.length" class="table-wrap" style="margin-top: 8px">
        <table class="table">
          <thead><tr><th>时间</th><th>标题</th><th>openid</th><th>状态</th><th>失败原因</th></tr></thead>
          <tbody>
            <tr v-for="log in logs" :key="log.id">
              <td class="small muted">{{ (log.createdAt || '').slice(0, 16).replace('T', ' ') }}</td>
              <td>{{ log.title }}</td>
              <td class="small mono">{{ log.openid }}</td>
              <td>
                <span class="tag" :class="log.status === 'SENT' ? 'tag-jade' : 'tag-cinnabar'">
                  {{ log.status === 'SENT' ? '已发送' : '失败' }}
                </span>
              </td>
              <td class="small muted">{{ log.error || '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">还没有发送记录</div>
    </div>

    <div class="card pad-sm" style="margin-top: 14px">
      <div class="row">
        <b class="card-title">短信发送日志</b>
        <span class="spacer"></span>
        <span class="small muted">最近 50 条</span>
      </div>
      <div v-if="smsLogs.length" class="table-wrap" style="margin-top: 8px">
        <table class="table">
          <thead><tr><th>时间</th><th>手机号</th><th>标题</th><th>状态</th><th>失败原因</th></tr></thead>
          <tbody>
            <tr v-for="log in smsLogs" :key="log.id">
              <td class="small muted">{{ (log.createdAt || '').slice(0, 16).replace('T', ' ') }}</td>
              <td class="small mono">{{ log.phone }}</td>
              <td>{{ log.title }}</td>
              <td>
                <span class="tag" :class="log.status === 'SENT' ? 'tag-jade' : 'tag-cinnabar'">
                  {{ log.status === 'SENT' ? '已发送' : '失败' }}
                </span>
              </td>
              <td class="small muted">{{ log.error || '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">还没有短信发送记录</div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const config = ref({})
const logs = ref([])
const smsLogs = ref([])
const saving = ref(false)
const testing = ref(false)
const smsTesting = ref(false)
const pushing = ref(false)
const pushResult = ref(null)
const toast = ref('')
const msgTemplates = ref([])
const msgTemplatesLoading = ref(false)
const msgTplSavingId = ref(null)
const form = reactive({
  appId: '',
  appSecret: '',
  enabled: false,
  mpType: 'SERVICE',
  kfFallback: false,
  lessonTemplateId: '',
  feedbackTemplateId: '',
  surveyTemplateId: '',
  testOpenid: '',
  smsEnabled: false,
  smsProvider: 'ALIYUN',
  smsAccessKey: '',
  smsAccessSecret: '',
  smsSignName: '',
  smsTemplateCode: '',
  smsParamKey: 'content',
  smsFallbackOnly: true,
  testPhone: ''
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2600)
}

const load = async () => {
  try {
    config.value = (await api.wechatMpConfig()) || {}
    Object.assign(form, {
      appId: config.value.appId || '',
      appSecret: config.value.appSecretMasked || '',
      enabled: !!config.value.enabled,
      mpType: config.value.mpType || 'SERVICE',
      kfFallback: !!config.value.kfFallback,
      lessonTemplateId: config.value.lessonTemplateId || '',
      feedbackTemplateId: config.value.feedbackTemplateId || '',
      surveyTemplateId: config.value.surveyTemplateId || '',
      testOpenid: config.value.testOpenid || '',
      smsEnabled: !!config.value.smsEnabled,
      smsProvider: config.value.smsProvider || 'ALIYUN',
      smsAccessKey: config.value.smsAccessKey || '',
      smsAccessSecret: config.value.smsAccessSecretMasked || '',
      smsSignName: config.value.smsSignName || '',
      smsTemplateCode: config.value.smsTemplateCode || '',
      smsParamKey: config.value.smsParamKey || 'content',
      smsFallbackOnly: config.value.smsFallbackOnly !== false,
      testPhone: config.value.testPhone || ''
    })
    logs.value = (await api.wechatMpLogs(50)) || []
    smsLogs.value = (await api.wechatMpSmsLogs(50)) || []
  } catch (e) {
    notify(e.message)
  }
}

const save = async () => {
  saving.value = true
  try {
    config.value = await api.saveWechatMpConfig({ ...form })
    if (form.enabled && !form.appId) {
      notify('已保存，但还没填写 AppID，暂时无法发送')
    } else {
      notify('配置已保存')
    }
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const test = async () => {
  testing.value = true
  try {
    const result = await api.testWechatMp()
    notify(result.message || '测试完成')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    testing.value = false
  }
}

const testSms = async () => {
  smsTesting.value = true
  try {
    const result = await api.testWechatMpSms(form.testPhone)
    notify(result.message || '测试完成')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    smsTesting.value = false
  }
}

const CHANNEL_NAMES = { WECHAT_MP: '服务号模板消息', SMS: '短信', INBOX: '站内信' }
const channelsLabel = (channels) => String(channels || '')
  .split(',').map((c) => c.trim()).filter(Boolean)
  .map((c) => CHANNEL_NAMES[c] || c).join(' → ')

const loadMsgTemplates = async () => {
  msgTemplatesLoading.value = true
  try {
    msgTemplates.value = (await api.msgTemplates()) || []
  } catch (e) {
    msgTemplates.value = []
    notify(e.message)
  } finally {
    msgTemplatesLoading.value = false
  }
}

const saveMsgTemplate = async (t) => {
  msgTplSavingId.value = t.id
  try {
    await api.updateMsgTemplate(t.id, { thirdCode: t.thirdCode, enabled: t.enabled })
    notify('模板已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    msgTplSavingId.value = null
  }
}

const pushNotices = async () => {  pushing.value = true
  try {
    pushResult.value = await api.sendWechatMpNotices()
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    pushing.value = false
  }
}

onMounted(() => {
  load()
  loadMsgTemplates()
})
</script>

<style scoped>
.switch-row { display: flex; align-items: center; gap: 8px; height: 38px; }
.push-result { margin-top: 12px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; background: #FBF8EF; }
.detail-list { margin: 8px 0 0; padding-left: 18px; display: flex; flex-direction: column; gap: 3px; max-height: 160px; overflow-y: auto; }
</style>
