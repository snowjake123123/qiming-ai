<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">线索接入</div>
        <div class="page-sub">各平台推送的线索自动进入公海或指定顾问私海，按手机号自动去重</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load"><Icon name="refresh" :size="14" /> 刷新</button>
        <button class="btn btn-primary btn-sm" @click="openCreate"><Icon name="plus" :size="14" /> 新建接入</button>
      </div>
    </div>

    <div class="intake-stats">
      <div class="stat-item"><b>{{ items.length }}</b><span>接入配置</span></div>
      <div class="stat-item"><b>{{ enabledCount }}</b><span>启用中</span></div>
      <div class="stat-item"><b>{{ totalReceived }}</b><span>累计接收线索</span></div>
      <div class="stat-item"><b>{{ lastReceiveText }}</b><span>最近接收时间</span></div>
    </div>

    <div class="card guide-card">
      <b class="small">怎么接</b>
      <div class="guide-steps">
        <div class="step"><span class="step-no">1</span>新建接入，选择平台和导入位置</div>
        <div class="step"><span class="step-no">2</span>复制 Webhook 地址，填到平台后台的线索推送配置</div>
        <div class="step"><span class="step-no">3</span>平台有新线索会自动进池，可在「推送记录」里核对</div>
      </div>
    </div>

    <div v-if="!items.length" class="card empty" style="margin-top: 14px">
      <b>还没有接入任何平台</b>
      点右上角「新建接入」，先把抖音来客或官网表单接进来
    </div>

    <div class="intake-grid">
      <div v-for="item in items" :key="item.id" class="card intake-card" :class="{ off: !item.enabled }">
        <div class="row">
          <span class="platform-badge" :class="'p-' + item.platform.toLowerCase()">{{ platformLabel(item.platform) }}</span>
          <b class="intake-name">{{ item.name }}</b>
          <span class="spacer"></span>
          <button class="switch" :class="{ on: item.enabled }" :title="item.enabled ? '点击停用' : '点击启用'"
                  @click="toggle(item)"><i></i></button>
        </div>

        <div class="intake-meta">
          <span class="tag" :class="item.importPool === 'PRIVATE' ? 'tag-jade' : 'tag-amber'">
            {{ item.importPool === 'PRIVATE' ? '进私海 · ' + (item.ownerName || '未指定') : '进公海 · 待认领' }}
          </span>
          <span class="tag tag-plain">{{ item.defaultSource || item.name }}</span>
          <span v-if="item.channelCode" class="tag tag-plain">渠道 {{ item.channelCode }}</span>
        </div>

        <div class="hook-row">
          <input class="input hook-input" readonly :value="webhookUrl(item, false)" @focus="$event.target.select()" />
          <button class="btn btn-sm" @click="copy(webhookUrl(item, true), 'Webhook 地址')">复制</button>
        </div>

        <div class="small muted hook-tip">
          Token：<span class="mono">{{ maskToken(item.token) }}</span>
          <button class="link-btn" @click="rotate(item)">重新生成</button>
        </div>

        <div class="row intake-foot">
          <span class="small muted">累计 {{ item.receivedCount }} 条</span>
          <span class="small muted" v-if="item.lastReceiveAt">最近 {{ shortTime(item.lastReceiveAt) }}</span>
          <span v-if="item.lastResult" class="tag" :class="resultTone(item.lastResult)">{{ resultLabel(item.lastResult) }}</span>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost" @click="openLogs(item)">推送记录</button>
          <button class="btn btn-sm" @click="openEdit(item)">编辑</button>
          <button class="btn btn-sm btn-ghost" @click="remove(item)">删除</button>
        </div>
      </div>
    </div>

    <Drawer :open="drawerOpen" :title="form.id ? '编辑接入' : '新建接入'" @close="drawerOpen = false">
      <div class="stack">
        <div class="field">
          <label>接入名称</label>
          <input v-model.trim="form.name" class="input" placeholder="如 抖音来客-暑期投放" />
        </div>
        <div class="field-row">
          <div class="field">
            <label>来源平台</label>
            <select v-model="form.platform" class="select" @change="applyPlatform">
              <option v-for="p in platforms" :key="p.value" :value="p.value">{{ p.label }}</option>
            </select>
          </div>
          <div class="field">
            <label>默认来源标签</label>
            <input v-model.trim="form.defaultSource" class="input" placeholder="如 抖音、官网表单" />
          </div>
        </div>

        <div class="field-row">
          <div class="field">
            <label>导入到</label>
            <select v-model="form.importPool" class="select">
              <option value="PUBLIC">公海（销售自行认领）</option>
              <option value="PRIVATE">指定顾问私海</option>
            </select>
          </div>
          <div class="field" v-if="form.importPool === 'PRIVATE'">
            <label>负责顾问</label>
            <select v-model="form.ownerId" class="select">
              <option :value="null">请选择</option>
              <option v-for="m in members" :key="m.id" :value="m.id">{{ m.name }}</option>
            </select>
          </div>
          <div class="field" v-else>
            <label>关联渠道码（选填）</label>
            <input v-model.trim="form.channelCode" class="input" placeholder="用于和渠道活码统计打通" />
          </div>
        </div>

        <div class="field">
          <label>字段映射（平台推送字段名 → 线索字段）</label>
          <div class="mapping-grid">
            <div class="mapping-item">
              <span>手机号</span>
              <input v-model.trim="form.mapping.phone" class="input" placeholder="phone / 手机号" />
            </div>
            <div class="mapping-item">
              <span>联系人</span>
              <input v-model.trim="form.mapping.name" class="input" placeholder="name / 姓名" />
            </div>
            <div class="mapping-item">
              <span>孩子姓名</span>
              <input v-model.trim="form.mapping.childName" class="input" placeholder="child_name / 孩子姓名" />
            </div>
            <div class="mapping-item">
              <span>备注</span>
              <input v-model.trim="form.mapping.remark" class="input" placeholder="remark / message" />
            </div>
          </div>
          <div class="small muted" style="margin-top: 6px">
            留空会自动识别常见字段（phone/mobile/手机号、name/姓名、child_name、remark/message），支持 `data.phone` 这种嵌套路径
          </div>
        </div>

        <div class="field">
          <label>备注</label>
          <input v-model.trim="form.remark" class="input" placeholder="如 暑期投放专用，对接人小王" />
        </div>

        <div class="field">
          <label>接收安全（选填）</label>
          <div class="field-row">
            <div class="field">
              <label>IP 白名单</label>
              <input v-model.trim="form.ipWhitelist" class="input" placeholder="逗号分隔，支持 10.0.0.*" />
            </div>
            <div class="field">
              <label>每分钟上限</label>
              <input v-model.number="form.rateLimitPerMin" class="input" type="number" min="0" placeholder="0 表示不限" />
            </div>
          </div>
          <label class="small" style="display: inline-flex; align-items: center; gap: 6px; margin-top: 8px">
            <input v-model="form.requireSign" type="checkbox" />
            开启签名校验
          </label>
          <div v-if="form.requireSign" class="field" style="margin-top: 8px">
            <label>签名密钥</label>
            <input v-model.trim="form.signSecret" class="input" placeholder="留空则沿用原密钥；填写后平台需按规则签名" />
          </div>
          <div class="small muted" style="margin-top: 6px">
            签名规则：sign = md5(ruleCode + timestamp + 密钥)，时间戳误差 ±5 分钟；请求头 X-Intake-Timestamp、X-Intake-Sign
          </div>
        </div>

        <div v-if="savedHook" class="saved-hook">
          <b class="small">已生成 Webhook 地址</b>
          <input class="input" readonly :value="savedHook" @focus="$event.target.select()" />
          <div class="row" style="margin-top: 8px">
            <button class="btn btn-sm" @click="copy(savedHook, 'Webhook 地址')">复制地址</button>
            <span class="small muted">带上 token，平台侧直接填这个地址即可</span>
          </div>
        </div>

        <div class="row" style="margin-top: 8px">
          <span class="spacer"></span>
          <button class="btn" @click="drawerOpen = false">{{ form.id ? '关闭' : '取消' }}</button>
          <button class="btn btn-primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存接入' }}</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="logsOpen" :title="'推送记录 · ' + (logsConfig?.name || '')" @close="logsOpen = false">
      <div class="row" style="margin-bottom: 10px">
        <span class="small muted">最近 30 条平台推送</span>
        <span class="spacer"></span>
        <button class="btn btn-sm" @click="loadLogs">刷新</button>
      </div>
      <div v-if="!logs.length" class="empty">还没有推送记录</div>
      <div class="log-list">
        <div v-for="log in logs" :key="log.id" class="log-item">
          <div class="row">
            <span class="tag" :class="resultTone(log.status)">{{ resultLabel(log.status) }}</span>
            <b class="small">{{ log.name || '未填姓名' }}</b>
            <span class="small muted mono">{{ log.phone || '无手机号' }}</span>
            <span class="spacer"></span>
            <span class="small muted">{{ shortTime(log.createdAt) }}</span>
          </div>
          <div class="small muted" style="margin-top: 2px">{{ log.message }} · IP {{ log.ip || '—' }}</div>
        </div>
      </div>

      <div class="row" style="margin: 16px 0 8px">
        <b class="small">原始记录与重放</b>
        <span class="spacer"></span>
        <button class="btn btn-sm" @click="loadRaws">刷新</button>
      </div>
      <div v-if="!raws.length" class="empty">还没有原始记录</div>
      <div class="log-list">
        <div v-for="raw in raws" :key="raw.id" class="log-item">
          <div class="row">
            <span class="tag" :class="rawTone(raw.status)">{{ rawLabel(raw.status) }}</span>
            <span class="small muted mono">{{ raw.platformLeadId || '无平台ID' }}</span>
            <span class="spacer"></span>
            <span class="small muted">{{ shortTime(raw.createdAt) }}</span>
            <button class="btn btn-sm" @click="replay(raw)">重放</button>
          </div>
          <div class="small muted" style="margin-top: 2px">{{ raw.error || '接收成功' }} · IP {{ raw.ip || '—' }}</div>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const platforms = [
  { value: 'FEIYU', label: '飞鱼CRM', mapping: { phone: 'telephone', name: 'name', childName: 'child_name', remark: 'remark' } },
  { value: 'DOUYIN', label: '抖音来客', mapping: { phone: 'telephone', name: 'name', childName: 'child_name', remark: 'remark' } },
  { value: 'BAIDU', label: '百度营销', mapping: { phone: 'phone', name: 'name', childName: 'child_name', remark: 'remark' } },
  { value: 'TENCENT', label: '腾讯广告', mapping: { phone: 'phone', name: 'name', childName: 'child_name', remark: 'remark' } },
  { value: 'MEITUAN', label: '美团 / 点评', mapping: { phone: 'phone', name: 'name', childName: 'child_name', remark: 'remark' } },
  { value: 'XIAOHONGSHU', label: '小红书', mapping: { phone: 'phone', name: 'name', childName: 'child_name', remark: 'remark' } },
  { value: 'WECHAT', label: '微信 / 视频号', mapping: { phone: 'phone', name: 'name', childName: 'child_name', remark: 'remark' } },
  { value: 'WEBSITE', label: '官网表单', mapping: { phone: 'phone', name: 'name', childName: 'child_name', remark: 'message' } },
  { value: 'CUSTOM', label: '自定义', mapping: { phone: 'phone', name: 'name', childName: 'child_name', remark: 'remark' } }
]

const items = ref([])
const members = ref([])
const toast = ref('')
const saving = ref(false)
const drawerOpen = ref(false)
const savedHook = ref('')
const logsOpen = ref(false)
const logsConfig = ref(null)
const logs = ref([])
const raws = ref([])
const form = reactive({
  id: null, name: '', platform: 'DOUYIN', importPool: 'PUBLIC', ownerId: null,
  defaultSource: '', channelCode: '', remark: '', enabled: true,
  ipWhitelist: '', rateLimitPerMin: 0, signSecret: '', requireSign: false,
  mapping: { phone: 'telephone', name: 'name', childName: 'child_name', remark: 'remark' }
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const enabledCount = computed(() => items.value.filter((item) => item.enabled).length)
const totalReceived = computed(() => items.value.reduce((sum, item) => sum + (item.receivedCount || 0), 0))
const lastReceiveText = computed(() => {
  const times = items.value.map((item) => item.lastReceiveAt).filter(Boolean).sort()
  return times.length ? shortTime(times[times.length - 1]) : '—'
})

const platformLabel = (value) => platforms.find((p) => p.value === value)?.label || value || '自定义'
const maskToken = (token) => (token ? token.slice(0, 6) + '…' + token.slice(-4) : '未设置')
const shortTime = (value) => (value ? String(value).slice(5, 16) : '')
const resultLabel = (status) => ({ SUCCESS: '成功', DUPLICATE: '重复', FAILED: '失败' }[status] || status)
const resultTone = (status) => ({ SUCCESS: 'tag-jade', DUPLICATE: 'tag-amber', FAILED: 'tag-cinnabar' }[status] || 'tag-plain')

const webhookUrl = (item, withToken) => {
  const base = `${location.origin}${import.meta.env.BASE_URL}api/public/lead-intake/${item.ruleCode}`
  return withToken && item.token ? `${base}?token=${item.token}` : base
}

const copy = async (text, label) => {
  try {
    await navigator.clipboard.writeText(text)
    notify(label + '已复制')
  } catch (e) {
    notify(text)
  }
}

const load = async () => {
  try {
    items.value = await api.leadSources()
  } catch (e) {
    notify(e.message)
  }
}

const loadMembers = async () => {
  try {
    members.value = await api.members()
  } catch (e) { /* 忽略 */ }
}

const applyPlatform = () => {
  const preset = platforms.find((p) => p.value === form.platform)
  if (!preset) return
  form.mapping = { ...preset.mapping }
  const platformLabels = platforms.map((p) => p.label)
  // 来源标签为空或还是某个平台名时，跟随当前平台一起变
  if (!form.defaultSource || platformLabels.includes(form.defaultSource)) {
    form.defaultSource = preset.label
  }
}

const openCreate = () => {
  Object.assign(form, {
    id: null, name: '', platform: 'DOUYIN', importPool: 'PUBLIC', ownerId: null,
    defaultSource: '', channelCode: '', remark: '', enabled: true,
    ipWhitelist: '', rateLimitPerMin: 0, signSecret: '', requireSign: false
  })
  applyPlatform()
  savedHook.value = ''
  drawerOpen.value = true
}

const openEdit = (item) => {
  Object.assign(form, {
    id: item.id, name: item.name, platform: item.platform, importPool: item.importPool,
    ownerId: item.ownerId, defaultSource: item.defaultSource || '', channelCode: item.channelCode || '',
    remark: item.remark || '', enabled: item.enabled,
    ipWhitelist: item.ipWhitelist || '', rateLimitPerMin: item.rateLimitPerMin || 0,
    signSecret: '', requireSign: !!item.requireSign,
    mapping: {
      phone: item.fieldMapping?.phone || '', name: item.fieldMapping?.name || '',
      childName: item.fieldMapping?.childName || '', remark: item.fieldMapping?.remark || ''
    }
  })
  savedHook.value = webhookUrl(item, true)
  drawerOpen.value = true
}

const save = async () => {
  if (!form.name) {
    notify('请填写接入名称')
    return
  }
  saving.value = true
  try {
    const payload = {
      name: form.name,
      platform: form.platform,
      importPool: form.importPool,
      ownerId: form.ownerId,
      defaultSource: form.defaultSource,
      channelCode: form.channelCode,
      remark: form.remark,
      enabled: form.enabled,
      ipWhitelist: form.ipWhitelist,
      rateLimitPerMin: Number(form.rateLimitPerMin) || 0,
      requireSign: form.requireSign,
      fieldMapping: form.mapping
    }
    if (form.requireSign && form.signSecret) {
      payload.signSecret = form.signSecret
    }
    const saved = form.id ? await api.updateLeadSource(form.id, payload) : await api.createLeadSource(payload)
    form.id = saved.id
    savedHook.value = webhookUrl(saved, true)
    notify('接入已保存')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const toggle = async (item) => {
  try {
    await api.updateLeadSource(item.id, {
      name: item.name, platform: item.platform, importPool: item.importPool, ownerId: item.ownerId,
      defaultSource: item.defaultSource, channelCode: item.channelCode, remark: item.remark,
      fieldMapping: item.fieldMapping, enabled: !item.enabled
    })
    item.enabled = !item.enabled
    notify(item.enabled ? '已启用' : '已停用')
  } catch (e) {
    notify(e.message)
  }
}

const rotate = async (item) => {
  if (!window.confirm('重新生成后旧地址会立即失效，平台需要换成新地址，确定继续？')) return
  try {
    const updated = await api.rotateLeadSource(item.id)
    item.token = updated.token
    notify('已生成新 Token')
  } catch (e) {
    notify(e.message)
  }
}

const remove = async (item) => {
  if (!window.confirm(`删除接入「${item.name}」？已接收的线索不会被删除。`)) return
  try {
    await api.deleteLeadSource(item.id)
    notify('已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const openLogs = async (item) => {
  logsConfig.value = item
  logs.value = []
  raws.value = []
  logsOpen.value = true
  await loadLogs()
  await loadRaws()
}

const loadLogs = async () => {
  if (!logsConfig.value) return
  try {
    logs.value = await api.leadSourceLogs(logsConfig.value.id, 30)
  } catch (e) {
    notify(e.message)
  }
}

const loadRaws = async () => {
  if (!logsConfig.value) return
  try {
    raws.value = await api.leadSourceRaws(logsConfig.value.id, 20)
  } catch (e) {
    notify(e.message)
  }
}

const rawLabel = (status) => ({ RECEIVED: '待处理', SUCCESS: '成功', DUPLICATE: '重复', FAILED: '失败', REPLAYED: '已重放' }[status] || status)
const rawTone = (status) => ({ SUCCESS: 'tag-jade', REPLAYED: 'tag-jade', DUPLICATE: 'tag-amber', FAILED: 'tag-cinnabar' }[status] || 'tag-plain')

const replay = async (raw) => {
  try {
    await api.replayLeadSourceRaw(raw.id)
    notify('已重放')
    await loadRaws()
    await loadLogs()
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  await Promise.all([load(), loadMembers()])
})
</script>

<style scoped>
.intake-stats { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin-bottom: 14px; }
.stat-item { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 11px 14px; display: flex; flex-direction: column; gap: 2px; }
.stat-item b { font-family: var(--num); font-size: 20px; color: var(--pine-deep); }
.stat-item span { font-size: 11.5px; color: var(--ink-3); }
.guide-card { padding: 13px 16px; }
.guide-steps { display: flex; gap: 18px; flex-wrap: wrap; margin-top: 8px; }
.step { display: flex; align-items: center; gap: 7px; font-size: 12px; color: var(--ink-2); }
.step-no { width: 19px; height: 19px; border-radius: 50%; background: var(--jade-soft); color: var(--pine-deep); font-size: 11px; display: grid; place-items: center; flex: none; }
.intake-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 12px; margin-top: 14px; }
.intake-card { padding: 15px 16px; display: flex; flex-direction: column; gap: 9px; }
.intake-card.off { opacity: .62; }
.intake-name { font-size: 14.5px; color: var(--ink); }
.platform-badge { font-size: 11px; padding: 3px 8px; border-radius: var(--r-sm); background: var(--jade-soft); color: var(--pine-deep); flex: none; }
.platform-badge.p-douyin { background: #1B1B1F; color: #fff; }
.platform-badge.p-baidu { background: #E8F0FE; color: #1A56DB; }
.platform-badge.p-tencent { background: #EAF6FF; color: #0B6BCB; }
.platform-badge.p-feiyu { background: #FFF2E8; color: #C2410C; }
.platform-badge.p-website { background: var(--amber-soft); color: var(--amber); }
.intake-meta { display: flex; flex-wrap: wrap; gap: 6px; }
.hook-row { display: flex; gap: 6px; align-items: center; }
.hook-input { flex: 1; min-width: 0; font-size: 11.5px; font-family: var(--num); }
.hook-tip { display: flex; align-items: center; gap: 6px; }
.link-btn { border: 0; background: transparent; color: var(--cinnabar); font-size: 11.5px; padding: 0; cursor: pointer; }
.intake-foot { flex-wrap: wrap; gap: 8px; }
.switch { width: 38px; height: 21px; border-radius: 999px; border: 1px solid var(--line-2); background: #EFEADB; position: relative; cursor: pointer; flex: none; }
.switch i { position: absolute; top: 2px; left: 2px; width: 15px; height: 15px; border-radius: 50%; background: #fff; transition: .16s; }
.switch.on { background: var(--pine); border-color: var(--pine); }
.switch.on i { left: 19px; }
.mapping-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
.mapping-item { display: flex; flex-direction: column; gap: 3px; }
.mapping-item span { font-size: 11.5px; color: var(--ink-3); }
.saved-hook { margin-top: 12px; padding: 11px 12px; border-radius: var(--r-sm); background: var(--jade-soft); display: flex; flex-direction: column; gap: 7px; }
.log-list { display: flex; flex-direction: column; gap: 8px; }
.log-item { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 11px; }
@media (max-width: 860px) {
  .intake-stats { grid-template-columns: repeat(2, 1fr); }
  .intake-grid { grid-template-columns: 1fr; }
  .mapping-grid { grid-template-columns: 1fr; }
}
</style>
