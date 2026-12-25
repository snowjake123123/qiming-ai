<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">渠道活码</div>
        <div class="page-sub">每个顾问 / 每个投放入口一个专属码，扫码进来的家长自动归到对应渠道</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load">刷新</button>
        <button class="btn btn-sm btn-primary" @click="openCreate"><Icon name="plus" :size="14" /> 新建渠道</button>
      </div>
    </div>

    <div class="info-line" style="margin-bottom: 14px">
      每个渠道生成一张「扫码落地页」：家长扫码先看到专属顾问信息和顾问二维码，可加企微或直接留电话。
      渠道支持两种类型：「微信客服」进入客服会话；「加企微好友」生成企业微信客户联系活码，扫码直接添加员工企业微信并自动进入线索池，后续可用企业群发跟进。
    </div>

    <div class="grid grid-2">
      <div v-for="channel in channels" :key="channel.id" class="card channel-card">
        <div class="row">
          <div class="channel-icon"><Icon name="channel" :size="18" /></div>
          <div style="min-width: 0">
            <b style="font-size: 15px">{{ channel.name }}</b>
            <div class="small muted mono">渠道码 {{ channel.code }}</div>
          </div>
          <span class="spacer"></span>
          <span class="tag" :class="channel.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
            {{ channel.status === 'ACTIVE' ? '使用中' : '已停用' }}
          </span>
        </div>

        <div class="channel-stats">
          <div><span class="small muted">扫码</span><b class="mono">{{ channel.scanCount || 0 }}</b></div>
          <div><span class="small muted">线索</span><b class="mono">{{ channel.leadCount }}</b></div>
          <div><span class="small muted">成交</span><b class="mono">{{ channel.signedCount }}</b></div>
          <div><span class="small muted">转化率</span><b class="mono">{{ channel.conversion }}%</b></div>
        </div>

        <div class="small muted" style="margin-top: 8px">
          投放成本 ￥{{ Number(channel.cost || 0).toFixed(2) }} · 今日扫码 {{ channel.scanToday || 0 }} 人 · 校区：{{ channel.campusName || '总部' }} · {{
            channel.contactType === 'CUSTOMER_CONTACT' ? '加企微好友' : '客服：' + (channel.kfName || '默认客服')
          }} · 负责人：{{ channel.ownerName || '未指定' }}<template v-if="channel.contactType === 'CUSTOMER_CONTACT' && channel.servicerName"> · 接待员工：{{ channel.servicerName }}</template> · 创建于 {{ (channel.createdAt || '').slice(0, 10) }}
        </div>

        <div class="row" style="margin-top: 12px; flex-wrap: wrap">
          <button class="btn btn-sm btn-pine" @click="openMaterial(channel)">渠道物料</button>
          <button class="btn btn-sm" @click="copy(channel.publicUrl)">复制链接</button>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="busy === channel.id" @click="refreshQr(channel)">
            {{ busy === channel.id ? '生成中…' : (channel.contactType === 'CUSTOMER_CONTACT' ? '生成加企微码' : '生成顾问码') }}
          </button>
          <button class="btn btn-sm" @click="openEdit(channel)">编辑</button>
          <button v-if="channel.status === 'ACTIVE'" class="btn btn-sm btn-ghost" @click="askStop(channel)">停用</button>
          <button v-else class="btn btn-sm btn-ghost" @click="setStatus(channel, 'ACTIVE')">启用</button>
          <button class="btn btn-sm btn-ghost danger" @click="askDelete(channel)">删除</button>
        </div>
      </div>
      <div v-if="!channels.length" class="card empty" style="grid-column: 1 / -1">
        <b>还没有渠道</b>点右上角「新建渠道」，给每位顾问或每个投放平台建一个专属码
      </div>
    </div>

    <Drawer :open="formOpen" :title="editing ? '编辑渠道' : '新建渠道'" @close="formOpen = false">
      <div class="stack">
        <div class="field-row">
          <div class="field"><label>渠道名称</label><input v-model="form.name" class="input" placeholder="如 抖音-陈老师" /></div>
          <div class="field"><label>渠道码（可留空自动生成）</label><input v-model="form.code" class="input" placeholder="如 DY-CHEN" /></div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>负责人</label>
            <select v-model="form.ownerId" class="select">
              <option :value="null">我自己</option>
              <option v-for="m in members" :key="m.id" :value="m.id">{{ m.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>投放成本（元）</label>
            <input v-model="form.cost" class="input" type="number" min="0" step="0.01" placeholder="用于渠道 ROI 报表" />
          </div>
        </div>
        <div class="field">
          <label>渠道类型</label>
          <div class="channel-type-grid" role="radiogroup" aria-label="渠道类型">
            <button type="button" role="radio" aria-checked="form.contactType !== 'CUSTOMER_CONTACT'"
                    class="channel-type-card" :class="{ on: form.contactType !== 'CUSTOMER_CONTACT' }"
                    @click="form.contactType = 'KF'">
              <span class="ct-icon"><Icon name="chat" :size="18" /></span>
              <span class="ct-text">
                <b>微信客服</b>
                <span>扫码进入微信客服会话，由 AI / 接待人员接待</span>
              </span>
              <span class="ct-check"><Icon name="check" :size="12" /></span>
            </button>
            <button type="button" role="radio" aria-checked="form.contactType === 'CUSTOMER_CONTACT'"
                    class="channel-type-card" :class="{ on: form.contactType === 'CUSTOMER_CONTACT' }"
                    @click="form.contactType = 'CUSTOMER_CONTACT'">
              <span class="ct-icon"><Icon name="user" :size="18" /></span>
              <span class="ct-text">
                <b>加企微好友</b>
                <span>扫码直接添加员工企业微信，入线索池并可群发</span>
              </span>
              <span class="ct-check"><Icon name="check" :size="12" /></span>
            </button>
          </div>
        </div>
        <template v-if="form.contactType === 'CUSTOMER_CONTACT'">
          <div class="field">
            <label>接待员工 <span class="label-optional">可多选，已选 {{ form.staffIds.length }} 人</span></label>
            <div v-if="eligibleStaffOptions.length" class="staff-picker">
              <label v-for="s in eligibleStaffOptions" :key="s.id" class="staff-option" :class="{ on: form.staffIds.includes(s.id) }">
                <input type="checkbox" :value="s.id" v-model="form.staffIds" />
                <span class="staff-avatar">{{ (s.name || '员').slice(0, 1) }}</span>
                <span class="staff-info">
                  <b>{{ s.name }}</b>
                  <em>{{ s.wecomUserId }}</em>
                </span>
                <Icon v-if="form.staffIds.includes(s.id)" name="check" :size="13" class="staff-check" />
              </label>
            </div>
            <div v-else-if="wecomStaffOptions.length" class="staff-empty">
              当前员工均未加入企业微信客户联系使用范围，或成员账号与企业微信不一致，请先在企业微信管理后台「客户与上下游 → 客户联系 → 使用范围」中添加成员，再重新打开本页面。
            </div>
            <div v-else class="staff-empty">
              还没有填写企业微信成员账号的在职员工，请先到「角色与员工」补充，或点击「同步企微组织与成员」自动获取
            </div>
            <div v-if="outOfScopeStaff.length" class="field-note" style="color: var(--cinnabar)">
              已按企业微信客户联系使用范围（get_follow_user_list）过滤，未展示：{{ outOfScopeStaff.map(s => s.name + '（' + s.wecomUserId + '）').join('、') }}
            </div>
            <div class="field-note">
              客户扫码添加后由实际添加的员工负责该线索；多人活码由企业微信「均分曝光机会」，不是按顾问负载动态分配，需要按校区/负载路由时请拆成每位顾问单独活码。请确保员工已在企业微信客户联系使用范围并填写成员账号。
            </div>
          </div>
          <div class="field">
            <label>欢迎语 <span class="label-optional">可选，覆盖客户联系全局欢迎语</span></label>
            <input v-model="form.welcomeText" class="input" placeholder="您好，欢迎添加企业微信，后续由我为您服务～" />
          </div>
          <div class="field">
            <label>欢迎语链接 <span class="label-optional">可选，留空自动使用该渠道落地页</span></label>
            <input v-model="form.welcomeLink" class="input" placeholder="https://..." />
            <div class="field-note">使用渠道落地页时，家长提交手机号会自动合并到当前企微客户对应的线索，不会重复建线索。</div>
          </div>
          <div class="info-line">
            加企微好友渠道需要先在「企微模块 → 客服账号 → 客户联系」完成对接配置并启用（服务商代管模式复用服务商授权配置）。
          </div>
        </template>
        <div v-else class="field">
          <label>绑定微信客服账号</label>
          <select v-model="form.openKfId" class="select">
            <option value="">跟随默认客服（企微对接配置里的默认客服号）</option>
            <option v-for="k in kfOptions" :key="k.openKfId" :value="k.openKfId">{{ k.name }}</option>
          </select>
          <div class="small muted" style="margin-top: 6px">
            渠道的「顾问企微码」会绑定到该客服账号，家长扫码添加后进入对应客服的会话；不选则使用企微对接配置里的默认客服。修改绑定后会自动重新生成顾问码。
          </div>
        </div>
        <div v-if="editing" class="info-line">
          修改渠道码后旧二维码会失效，需要重新生成并更换投放物料；只改名称不影响已有二维码。
        </div>
        <div v-else class="info-line">渠道建好后，把它生成的链接或二维码投放到对应平台，扫码家长会自动进入线索池。</div>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.name.trim()" @click="submit">
            {{ saving ? '保存中…' : editing ? '保存修改' : '创建渠道' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="materialOpen" title="渠道物料" @close="materialOpen = false">
      <div v-if="material" class="stack">
        <div class="row">
          <div>
            <b style="font-size: 15px">{{ material.name }}</b>
            <div class="small muted mono">渠道码 {{ material.code }} · {{ material.campusName || '总部' }} · {{
              material.contactType === 'CUSTOMER_CONTACT' ? '加企微好友' : '客服 ' + (material.kfName || '默认客服')
            }}</div>
          </div>
          <span class="spacer"></span>
          <span class="tag tag-jade">扫码自动统计</span>
        </div>

        <div class="material-qr-wrap">
          <img :src="material.qrImageUrl" alt="渠道二维码" class="material-qr" />
          <div class="small muted">{{ material.contactType === 'CUSTOMER_CONTACT'
            ? '家长扫码添加员工企业微信，自动进入线索池，后续可用企业群发主动触达'
            : '家长扫码进入渠道落地页，看到专属顾问和顾问二维码' }}</div>
        </div>

        <div class="material-consultant">
          <div class="material-avatar">{{ ((material.contactType === 'CUSTOMER_CONTACT' ? (material.servicerName || material.ownerName) : material.ownerName) || '顾').slice(0, 1) }}</div>
          <div style="min-width: 0">
            <b>{{ material.contactType === 'CUSTOMER_CONTACT'
              ? (material.servicerName || material.ownerName || '未指定接待员工')
              : (material.ownerName || '未指定顾问') }}</b>
            <div class="small muted" v-if="material.contactType === 'CUSTOMER_CONTACT'">
              实际接待员工<template v-if="material.servicerPhone"> · {{ material.servicerPhone }}</template>
              <template v-if="material.servicerName && material.ownerName && material.servicerName !== material.ownerName"> · 负责人 {{ material.ownerName }}</template>
            </div>
            <div class="small muted" v-else>{{ material.ownerTitle || '课程顾问' }}<template v-if="material.ownerPhone"> · {{ material.ownerPhone }}</template></div>
          </div>
          <span class="spacer"></span>
          <span class="tag tag-plain">{{ material.campusName || '总部' }}</span>
        </div>

        <div class="field">
          <label>落地页链接（也可以直接发给家长）</label>
          <div class="material-link">{{ material.publicUrl }}</div>
        </div>

        <div class="row" style="flex-wrap: wrap">
          <button class="btn btn-sm" @click="copy(material.publicUrl)">复制链接</button>
          <a :href="material.publicUrl + '?preview=1'" target="_blank" class="btn btn-sm">预览落地页</a>
          <a :href="material.qrImageUrl" target="_blank" class="btn btn-sm">打开二维码</a>
          <span class="spacer"></span>
          <a :href="material.qrImageUrl" :download="'渠道-' + material.code + '.png'" class="btn btn-sm btn-pine">下载二维码</a>
        </div>

        <div class="info-line">
          投放闭环：扫码 → 落地页记录扫码并展示顾问 → 家长加企微或留电话 → 线索自动归属本渠道，可在「线索池」继续跟进。
        </div>

        <div class="material-stats">
          <span>累计扫码 <b>{{ material.scanCount || 0 }}</b></span>
          <span>今日扫码 <b>{{ material.scanToday || 0 }}</b></span>
          <span>线索 <b>{{ material.leadCount }}</b></span>
          <span>成交 <b>{{ material.signedCount }}</b></span>
        </div>
      </div>
    </Drawer>

    <Teleport to="body">
      <div v-if="confirmState" class="confirm-mask" @click.self="confirmState = null">
        <div class="confirm-card">
          <h3>{{ confirmState.title }}</h3>
          <p class="small muted confirm-text">{{ confirmState.text }}</p>
          <div class="row" style="margin-top: 16px">
            <button class="btn btn-sm" @click="confirmState = null">取消</button>
            <span class="spacer"></span>
            <button class="btn btn-sm" :class="confirmState.okClass" :disabled="confirmBusy" @click="runConfirm">
              {{ confirmBusy ? '处理中…' : confirmState.okText }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const channels = ref([])
const members = ref([])
const kfAccounts = ref([])
const wecomStaffOptions = ref([])
const formOpen = ref(false)
const editing = ref(null)
const saving = ref(false)
const busy = ref(null)
const toast = ref('')
const confirmState = ref(null)
const confirmBusy = ref(false)
const materialOpen = ref(false)
const material = ref(null)
const form = reactive({
  name: '', code: '', ownerId: null, cost: '', openKfId: '',
  contactType: 'KF', staffIds: [], welcomeText: '', welcomeLink: ''
})

const kfOptions = computed(() => {
  const list = [...kfAccounts.value]
  if (form.openKfId && !list.some((k) => k.openKfId === form.openKfId)) {
    list.push({ openKfId: form.openKfId, name: '当前绑定客服' })
  }
  return list
})

// 接待员工按企业微信「客户联系使用范围」过滤：inScope=false 的员工直接不展示，避免选到王婷这类 60111
const eligibleStaffOptions = computed(() => wecomStaffOptions.value.filter((s) => s.inScope !== false))
const outOfScopeStaff = computed(() => wecomStaffOptions.value.filter((s) => s.inScope === false))

const loadWecomStaff = async () => {
  try {
    wecomStaffOptions.value = (await api.marketingWecomStaffOptions()) || []
  } catch (e) {
    wecomStaffOptions.value = []
  }
}

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const load = async () => {
  try {
    channels.value = await api.marketingChannels()
  } catch (e) {
    notify(e.message)
  }
}

const openCreate = async () => {
  editing.value = null
  Object.assign(form, {
    name: '', code: '', ownerId: null, cost: '', openKfId: '',
    contactType: 'KF', staffIds: [], welcomeText: '', welcomeLink: ''
  })
  await loadWecomStaff()
  formOpen.value = true
}

const openMaterial = (channel) => {
  material.value = channel
  materialOpen.value = true
}

const openEdit = async (channel) => {
  editing.value = channel
  await loadWecomStaff()
  const savedStaffIds = String(channel.staffUserIds || '').split(',').map((s) => s.trim()).filter(Boolean)
  Object.assign(form, {
    name: channel.name,
    code: channel.code,
    ownerId: channel.ownerId ?? null,
    cost: channel.cost ?? '',
    openKfId: channel.openKfId ?? '',
    contactType: channel.contactType || 'KF',
    staffIds: eligibleStaffOptions.value.filter((s) => savedStaffIds.includes(s.wecomUserId)).map((s) => s.id),
    welcomeText: channel.welcomeText || '',
    welcomeLink: channel.welcomeLink || ''
  })
  formOpen.value = true
}

const submit = async () => {
  saving.value = true
  try {
    if (editing.value) {
      await api.updateMarketingChannel(editing.value.id, { ...form })
      notify('渠道已更新')
    } else {
      const result = await api.createMarketingChannel({ ...form })
      notify(result.qrUrl ? '渠道已创建并生成二维码' : '渠道已创建，配置企微后可在列表生成二维码')
    }
    formOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const refreshQr = async (channel) => {
  busy.value = channel.id
  try {
    const result = await api.marketingChannelQr(channel.id)
    notify(result.qrUrl ? '二维码已生成' : '生成失败，请先完成企微配置')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    busy.value = null
  }
}

const setStatus = async (channel, status) => {
  busy.value = channel.id
  try {
    await api.updateMarketingChannel(channel.id, { status })
    notify(status === 'ACTIVE' ? '渠道已启用' : '渠道已停用')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    busy.value = null
  }
}

const askStop = (channel) => {
  confirmState.value = {
    title: '停用渠道',
    text: `停用后「${channel.name}」不再统计新线索，二维码可以继续保留，需要时可随时重新启用。`,
    okText: '确认停用',
    okClass: '',
    action: () => setStatus(channel, 'OFF')
  }
}

const askDelete = (channel) => {
  confirmState.value = {
    title: '删除渠道',
    text: `删除后「${channel.name}」会从列表中移除，渠道码不可再使用；已产生的线索和统计数据会保留。`,
    okText: '确认删除',
    okClass: 'btn-danger',
    action: () => removeChannel(channel)
  }
}

const removeChannel = async (channel) => {
  try {
    await api.deleteMarketingChannel(channel.id)
    notify('渠道已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const runConfirm = async () => {
  const state = confirmState.value
  if (!state) return
  confirmBusy.value = true
  try {
    await state.action()
    confirmState.value = null
  } finally {
    confirmBusy.value = false
  }
}

const copy = async (url) => {
  if (!url) {
    notify('链接还没有生成')
    return
  }
  try {
    await navigator.clipboard.writeText(url)
    notify('链接已复制')
  } catch (e) {
    notify(url)
  }
}

onMounted(async () => {
  await load()
  try {
    members.value = await api.members()
  } catch (e) { /* 无权限时忽略 */ }
  try {
    kfAccounts.value = (await api.wecomKfAccounts()) || []
  } catch (e) { /* 未配置企微或读取失败时仍可选择默认客服 */ }
  try {
    wecomStaffOptions.value = (await api.marketingWecomStaffOptions()) || []
  } catch (e) { /* 无权限时忽略 */ }
})

</script>

<style scoped>
.channel-card { display: flex; flex-direction: column; }
.channel-icon { width: 38px; height: 38px; border-radius: var(--r-sm); background: var(--pine-soft); color: var(--pine); display: grid; place-items: center; flex: none; }
.channel-stats { display: grid; grid-template-columns: repeat(4, 1fr); gap: 8px; margin-top: 12px; padding: 10px 0; border-top: 1px dashed var(--line-2); border-bottom: 1px dashed var(--line-2); text-align: center; }
.channel-stats b { display: block; font-size: 20px; color: var(--pine-deep); margin-top: 2px; }
.danger { color: var(--cinnabar); }
.danger:hover { border-color: var(--cinnabar); color: var(--cinnabar); background: var(--cinnabar-soft); }
.btn-danger { border-color: var(--cinnabar); color: #fff; background: var(--cinnabar); }
.material-qr-wrap { text-align: center; padding: 12px; background: #F7FAF6; border: 1px dashed #D7E4D8; border-radius: var(--r-lg); }
.material-qr { width: 210px; height: 210px; object-fit: contain; background: #fff; border-radius: var(--r-sm); padding: 6px; border: 1px solid var(--line); }
.material-qr-wrap .small { margin-top: 7px; }
.material-consultant { display: flex; align-items: center; gap: 10px; border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: var(--card); }
.material-avatar { width: 38px; height: 38px; border-radius: var(--r-sm); background: var(--pine); color: #F7EBD9; display: grid; place-items: center; font-family: var(--kai); font-size: 16px; flex: none; }
.material-consultant b { font-size: 13.5px; color: var(--ink); }
.material-link { background: #F7F5EE; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 8px 10px; font-size: 11.5px; color: var(--pine-deep); word-break: break-all; font-family: var(--mono); }
.material-stats { display: grid; grid-template-columns: repeat(4, 1fr); gap: 8px; text-align: center; padding: 10px 0; border-top: 1px dashed var(--line-2); }
.material-stats span { font-size: 10.5px; color: var(--ink-3); }
.material-stats b { display: block; font-size: 17px; color: var(--pine-deep); margin-top: 2px; }
.channel-type-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.channel-type-card { position: relative; display: flex; align-items: flex-start; gap: 10px; padding: 12px 12px 12px 11px; border: 1px solid var(--line-2); border-radius: 12px; background: var(--card); text-align: left; cursor: pointer; transition: border-color .16s, background .16s, box-shadow .16s; }
.channel-type-card:hover { border-color: #B9CFC4; background: #FCFDFB; }
.channel-type-card:focus-visible { outline: 2px solid var(--pine); outline-offset: 2px; }
.channel-type-card.on { border-color: var(--pine); background: linear-gradient(180deg, #F3F8F4 0%, var(--pine-soft) 100%); box-shadow: 0 6px 16px -12px rgba(23, 82, 74, .55); }
.ct-icon { width: 34px; height: 34px; border-radius: 10px; display: grid; place-items: center; flex: none; background: var(--c-surface-2); color: var(--ink-2); transition: .16s; }
.channel-type-card.on .ct-icon { background: var(--pine); color: #F7EBD9; }
.ct-text { display: flex; flex-direction: column; gap: 3px; min-width: 0; padding-right: 14px; }
.ct-text b { font-size: 13.5px; color: var(--ink); font-weight: 600; }
.ct-text span { font-size: 11.5px; line-height: 1.55; color: var(--ink-3); }
.channel-type-card.on .ct-text b { color: var(--pine-deep); }
.ct-check { position: absolute; top: 9px; right: 9px; width: 18px; height: 18px; border-radius: 50%; border: 1px solid var(--line-2); background: #fff; color: transparent; display: grid; place-items: center; transition: .16s; }
.channel-type-card.on .ct-check { background: var(--pine); border-color: var(--pine); color: #fff; }
.staff-picker { display: grid; grid-template-columns: repeat(auto-fill, minmax(190px, 1fr)); gap: 8px; max-height: 216px; overflow-y: auto; padding: 2px; }
.staff-option { display: flex; align-items: center; gap: 8px; min-width: 0; padding: 8px 9px; border: 1px solid var(--line); border-radius: 10px; background: var(--card); cursor: pointer; transition: .15s; }
.staff-option:hover { border-color: #B9CFC4; }
.staff-option.on { border-color: var(--pine); background: var(--pine-soft); }
.staff-option input { width: 15px; height: 15px; flex: none; accent-color: var(--pine); cursor: pointer; }
.staff-avatar { width: 26px; height: 26px; border-radius: 50%; background: #EEF4EF; color: var(--pine-deep); display: grid; place-items: center; font-size: 12px; flex: none; font-family: var(--kai); }
.staff-option.on .staff-avatar { background: #DCEAE1; }
.staff-info { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 1px; }
.staff-info b { font-size: 12.5px; font-weight: 600; color: var(--ink); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.staff-info em { font-style: normal; font-size: 11px; color: var(--ink-3); font-family: var(--mono); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.staff-check { color: var(--pine); flex: none; }
.staff-empty { padding: 14px; border: 1px dashed var(--line-2); border-radius: 10px; background: var(--c-surface-2); text-align: center; color: var(--ink-3); font-size: 12.5px; line-height: 1.7; }
.field-note { margin-top: 2px; font-size: 11.5px; line-height: 1.65; color: var(--ink-3); }
.label-optional { margin-left: 4px; font-size: 11px; font-weight: 400; color: var(--ink-3); }
.confirm-mask { position: fixed; inset: 0; background: rgba(30, 41, 38, .34); display: grid; place-items: center; z-index: 1300; padding: 18px; }
.confirm-card { width: 100%; max-width: 400px; background: #fff; border-radius: 16px; padding: 20px; box-shadow: 0 22px 48px rgba(20, 40, 34, .2); }
.confirm-card h3 { font-size: 16px; color: var(--pine-deep); }
.confirm-text { margin-top: 8px; line-height: 1.7; }
@media (max-width: 860px) {
  .channel-stats b { font-size: 18px; }
  .channel-card .row { flex-wrap: wrap; }
  .channel-type-grid { grid-template-columns: 1fr; }
}
</style>
