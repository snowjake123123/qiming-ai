<template>
  <div class="bind-page">
    <div class="bind-card card">
      <div class="row" style="margin-bottom: 6px">
        <div>
          <h1>账号绑定</h1>
          <div class="small muted">{{ info.orgName || auth.user?.orgName || '' }} · {{ auth.user?.name || '' }}</div>
        </div>
        <span class="spacer"></span>
        <button type="button" class="btn btn-sm btn-ghost" @click="goBack">返回</button>
      </div>

      <div v-if="notice" class="notice-line" role="status" style="margin-top: 10px">{{ notice }}</div>
      <div v-if="error" class="warn-line" role="alert" style="margin-top: 10px">{{ error }}</div>

      <div v-if="loading" class="small muted" style="margin-top: 16px">正在读取绑定状态…</div>
      <template v-else>
        <div class="bind-item">
          <div class="bind-head">
            <b>企业微信</b>
            <span class="tag" :class="info.wecom?.bound ? 'tag-jade' : 'tag-amber'">
              {{ info.wecom?.bound ? '已绑定' : '未绑定' }}
            </span>
          </div>
          <div v-if="info.wecom?.bound" class="small muted" style="margin-top: 6px">
            企微成员：{{ info.wecom.account }}<span v-if="info.wecom.boundAt"> · {{ formatTime(info.wecom.boundAt) }}</span>
          </div>
          <div v-else class="small muted" style="margin-top: 6px">
            绑定后可在电脑端扫码或企业微信工作台内免登进入工作台。
          </div>
          <div class="small muted" style="margin-top: 6px" v-if="!info.wecomLoginEnabled">
            机构未开启企业微信登录，请联系校长在「系统设置 · 登录方式」中开启。
          </div>
          <div class="small muted" style="margin-top: 6px" v-else-if="!info.wecomConfigured">
            机构企业微信自建应用尚未配置 AgentId，请先完成接入配置。
          </div>
          <div class="bind-actions">
            <button v-if="!info.wecom?.bound" type="button" class="btn btn-primary btn-sm"
                    :disabled="busy || !info.wecomLoginEnabled || !info.wecomConfigured" @click="startBind('wecom')">
              绑定企业微信
            </button>
            <button v-else type="button" class="btn btn-sm btn-ghost" :disabled="busy" @click="unbind('wecom')">
              解绑企业微信
            </button>
          </div>
        </div>

        <div class="bind-item">
          <div class="bind-head">
            <b>微信</b>
            <span class="tag" :class="info.wechat?.bound ? 'tag-jade' : 'tag-amber'">
              {{ info.wechat?.bound ? '已绑定' : '未绑定' }}
            </span>
          </div>
          <div v-if="info.wechat?.bound" class="small muted" style="margin-top: 6px">
            微信账号：{{ info.wechat.account }}<span v-if="info.wechat.boundAt"> · {{ formatTime(info.wechat.boundAt) }}</span>
          </div>
          <div v-else class="small muted" style="margin-top: 6px">
            绑定后可在登录页使用「微信登录」；家长也可由老师生成绑定邀请完成绑定。
          </div>
          <div class="small muted" style="margin-top: 6px" v-if="!info.wechatLoginEnabled">
            机构未开启微信登录，请联系校长在「系统设置 · 登录方式」中开启。
          </div>
          <div class="small muted" style="margin-top: 6px" v-else-if="!info.wechatConfigured">
            机构微信公众号尚未配置，请先到「家校触达」填写 appId 与 appSecret。
          </div>
          <div class="bind-actions">
            <button v-if="!info.wechat?.bound" type="button" class="btn btn-primary btn-sm"
                    :disabled="busy || !info.wechatLoginEnabled || !info.wechatConfigured" @click="startBind('wechat')">
              绑定微信
            </button>
            <button v-else type="button" class="btn btn-sm btn-ghost" :disabled="busy" @click="unbind('wechat')">
              解绑微信
            </button>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { useAuthStore } from '../stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const info = reactive({})
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')

const formatTime = (value) => String(value || '').replace('T', ' ').slice(0, 16)

const applyInfo = (data) => {
  Object.keys(info).forEach((key) => delete info[key])
  Object.assign(info, data || {})
}

const load = async () => {
  loading.value = true
  error.value = ''
  try {
    applyInfo(await api.oauthBindings())
  } catch (e) {
    error.value = e.message || '读取绑定状态失败'
  } finally {
    loading.value = false
  }
}

const goBack = () => {
  if (auth.user?.role === 'PARENT') {
    router.replace('/m/child/me')
  } else {
    router.replace(window.innerWidth < 860 ? '/m/more' : '/pc/dashboard')
  }
}

const startBind = async (provider) => {
  busy.value = true
  error.value = ''
  try {
    const payload = { redirect: '/account/bind' }
    const data = provider === 'wecom'
      ? await api.oauthBindWecomStart(payload)
      : await api.oauthBindWechatStart(payload)
    if (!data?.url) throw new Error('未获取到授权地址')
    window.location.href = data.url
  } catch (e) {
    error.value = e.message || '发起绑定失败'
  } finally {
    busy.value = false
  }
}

const unbind = async (provider) => {
  const label = provider === 'wecom' ? '企业微信' : '微信'
  if (!window.confirm(`确定解绑当前账号的${label}吗？解绑后旧登录凭证会失效。`)) return
  busy.value = true
  error.value = ''
  try {
    const data = await api.oauthUnbind(provider)
    if (data?.token) {
      auth.token = data.token
      localStorage.setItem('qm_token', data.token)
    }
    applyInfo(data?.bindings)
    notice.value = `${label}已解绑`
  } catch (e) {
    error.value = e.message || '解绑失败'
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  if (route.query.bound === 'wecom') notice.value = '企业微信绑定成功'
  else if (route.query.bound === 'wechat') notice.value = '微信绑定成功'
  await load()
})
</script>

<style scoped>
.bind-page { min-height: 100vh; display: grid; place-items: center; padding: 24px 16px; background: var(--paper); }
.bind-card { width: min(560px, 100%); padding: 24px 22px; }
.bind-card h1 { font-family: var(--kai); font-size: 22px; color: var(--pine-deep); letter-spacing: 2px; }
.bind-item { margin-top: 14px; padding: 14px; border: 1px solid var(--line); border-radius: 12px; background: var(--card); }
.bind-head { display: flex; align-items: center; gap: 10px; }
.bind-actions { margin-top: 12px; display: flex; gap: 8px; }
.notice-line { background: var(--jade-soft); border: 1px solid #B9D4C5; color: var(--pine-deep); border-radius: var(--r-sm); padding: 10px 13px; font-size: 12.5px; }
</style>
