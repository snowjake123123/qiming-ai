<template>
  <div class="login">
    <section class="hero">
      <div class="seal">启明</div>
      <!-- 页面主标题是右侧表单卡片的「登录工作台」；营销口号降为二级标题，保持视觉不变 -->
      <h2 class="hero-title">给校区请<br><em>三个 AI 员工</em></h2>
      <p>招生顾问、助教、续费专员，一个工作台全部跑通。</p>
      <ul>
        <li>线索首响与通话小结，新人 2 天上手</li>
        <li>打卡纠音与课后反馈，老师少写一半字</li>
        <li>成长档案与续费预警，校长提前 30 天知道</li>
      </ul>
      <div class="foot">启明AI · QIMING AI FOR EDUCATION</div>
    </section>

    <section class="panel">
      <div class="card form">
        <h1>登录工作台</h1>
        <p class="muted small">初始账号由平台管理员创建，初始密码 123456</p>

        <div class="org-line">
          <span>当前机构：<b>{{ loginConfig?.orgName || orgCode || '默认机构' }}</b></span>
          <button type="button" class="btn-link" @click="toggleOrgEdit">
            {{ orgEditing ? '取消' : '切换机构' }}
          </button>
        </div>
        <div v-if="orgEditing" class="org-edit">
          <input v-model.trim="orgInput" class="input" maxlength="32" placeholder="输入机构编码，如 QM001"
                 @keyup.enter="applyOrg" />
          <button type="button" class="btn btn-sm btn-primary" :disabled="configLoading" @click="applyOrg">确定</button>
        </div>
        <div v-if="configError" class="warn-line" role="alert" style="margin-top: 8px">{{ configError }}</div>

        <div v-if="inviteInfo" class="invite-panel">
          <div class="invite-head">
            <div>
              <div class="invite-title">家长微信绑定邀请</div>
              <div class="small" style="margin-top: 4px">
                <b>{{ inviteInfo.orgName }}</b> · 学员 <b>{{ inviteInfo.studentName }}</b>
              </div>
              <div class="small muted" style="margin-top: 4px">
                微信授权后自动绑定家长账号并登录，无需短信验证码。
              </div>
            </div>
            <img v-if="isDesktop && inviteInfo.qrDataUrl" :src="inviteInfo.qrDataUrl"
                 class="invite-qr" alt="微信扫码继续绑定" />
          </div>
          <div v-if="isDesktop && inviteInfo.qrDataUrl" class="small muted" style="margin-top: 6px">
            可用手机微信扫码打开本页继续，或直接点击下方按钮授权。
          </div>
          <button type="button" class="btn btn-primary btn-block" style="margin-top: 10px"
                  :disabled="oauthBusy || !inviteInfo.wechatLoginEnabled"
                  @click="bindByInviteToken">
            {{ inviteInfo.wechatLoginEnabled ? (isDesktop && loginConfig?.wechatPcQrEnabled ? '微信扫码绑定并登录' : '微信授权绑定并登录') : '该机构未开启微信登录' }}
          </button>
        </div>

        <div class="accounts" role="radiogroup" aria-label="演示角色快速填充">
          <button v-for="acc in accounts" :key="acc.username" class="acc" role="radio"
                  :aria-checked="form.username === acc.username"
                  :class="{ on: form.username === acc.username, wide: acc.wide }" @click="fill(acc)">
            <b>{{ acc.label }}</b>
            <span>{{ acc.username }}</span>
          </button>
        </div>

        <form @submit.prevent="submit">
          <div class="field">
            <label for="login-username">账号</label>
            <input id="login-username" name="username" v-model.trim="form.username" class="input" maxlength="32"
                   autocomplete="username" placeholder="boss / sales / teacher"
                   :aria-invalid="!!error" :aria-describedby="error ? 'login-error' : null" @input="clearError" />
          </div>
          <div class="field" style="margin-top: 12px">
            <label for="login-password">密码</label>
            <div class="input-wrap">
              <input id="login-password" name="password" v-model="form.password" :type="showPassword ? 'text' : 'password'"
                     class="input pwd-input" maxlength="64" autocomplete="current-password" placeholder="123456"
                     :aria-invalid="!!error" :aria-describedby="error ? 'login-error' : null" @input="clearError" />
              <button type="button" class="pwd-toggle" :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                      :aria-pressed="showPassword" @click="togglePassword">
                {{ showPassword ? '隐藏' : '显示' }}
              </button>
            </div>
          </div>
          <div v-if="notice" class="notice-line" role="status" aria-live="polite" style="margin-top: 12px">{{ notice }}</div>
          <!-- 未登录被拦截跳转过来：与「登录已失效」区分，不带 redirect 时不显示 -->
          <div v-if="redirectNotice" class="notice-line" role="status" aria-live="polite" style="margin-top: 12px">{{ redirectNotice }}</div>
          <div v-if="error" id="login-error" class="warn-line" role="alert" aria-live="assertive" style="margin-top: 12px">{{ error }}</div>
          <button class="btn btn-primary btn-block" style="margin-top: 16px" :disabled="loading">
            {{ loading ? '登录中…' : '进入工作台' }}
          </button>
        </form>

        <div v-if="loginConfig && (loginConfig.wecomLoginEnabled || loginConfig.wechatLoginEnabled)" class="oauth-block">
          <div class="oauth-divider"><span>其他登录方式</span></div>
          <button v-if="loginConfig.wecomLoginEnabled" type="button" class="btn btn-block oauth-btn"
                  :disabled="oauthBusy" @click="loginWecom">
            企业微信登录
          </button>
          <button v-if="loginConfig.wechatLoginEnabled" type="button" class="btn btn-block oauth-btn oauth-wechat"
                  :disabled="oauthBusy" @click="loginWechat">
            {{ wechatLoginLabel }}
          </button>
          <div v-if="loginConfig.wechatLoginEnabled" class="invite-code-row">
            <input v-model.trim="inviteCodeInput" class="input" maxlength="6" inputmode="numeric"
                   placeholder="家长有 6 位绑定码？输入后绑定微信" @keyup.enter="bindByInviteCode" />
            <button type="button" class="btn btn-sm btn-pine"
                    :disabled="oauthBusy || inviteCodeInput.length !== 6" @click="bindByInviteCode">
              绑定并登录
            </button>
          </div>
        </div>

        <div class="guide-toggle-row">
          <button type="button" class="btn-link" @click="guideOpen = !guideOpen">
            {{ guideOpen ? '收起首次使用引导' : '首次使用？查看登录引导' }}
          </button>
        </div>
        <div v-if="guideOpen" class="guide-panel">
          <div><b>员工</b>：先用账号密码登录 → 进入「账号绑定」绑定企业微信 / 微信 → 之后可扫码或在企业微信工作台免登。</div>
          <div style="margin-top: 6px"><b>家长</b>：打开老师发的邀请链接 / 扫描邀请二维码 / 输入 6 位绑定码 → 微信授权后自动绑定并登录；也可先用手机号登录后在「账号绑定」自助绑定微信。</div>
          <div style="margin-top: 6px" class="muted">绑定 / 解绑、修改密码后旧登录凭证会立即失效，需要重新登录。</div>
        </div>

        <div class="tip">
          <span>家长请用「手机号」登录，初始密码为手机号后 6 位；忘记密码请联系校区重置</span>
        </div>
      </div>
    </section>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useAuthStore } from '../stores/auth'
import { api } from '../api'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()

const form = reactive({ username: 'boss', password: '123456' })
const loading = ref(false)
const error = ref('')
// 密码明文显示开关：默认隐藏
const showPassword = ref(false)
// 登录失效提示：由 http 拦截器暂存，展示一次后清除
const notice = ref('')

// 登录方式开关与机构识别
const loginConfig = ref(null)
const configLoading = ref(false)
const configError = ref('')
const orgCode = ref(String(route.query.org || localStorage.getItem('qm_login_org') || '').trim())
const orgEditing = ref(false)
const orgInput = ref(orgCode.value)
const oauthBusy = ref(false)
const inviteCodeInput = ref('')
const inviteToken = ref(String(route.query.invite || '').trim())
const signedBindToken = ref(String(route.query.bind || '').trim())
const inviteInfo = ref(null)
const isDesktop = ref(typeof window !== 'undefined' && window.innerWidth >= 860)
const guideOpen = ref(false)
const wechatLoginLabel = computed(() => (isDesktop.value && loginConfig.value?.wechatPcQrEnabled
  ? '微信扫码登录' : '微信登录'))

// 输入变化即清空校验/登录错误，避免旧提示一直停留
const clearError = () => {
  if (error.value) error.value = ''
}

const togglePassword = () => {
  showPassword.value = !showPassword.value
}

const toggleOrgEdit = () => {
  orgEditing.value = !orgEditing.value
  orgInput.value = orgCode.value
}

const applyOrg = async () => {
  const code = orgInput.value.trim()
  orgCode.value = code
  if (code) localStorage.setItem('qm_login_org', code)
  else localStorage.removeItem('qm_login_org')
  orgEditing.value = false
  await loadConfig()
}

const loadConfig = async () => {
  configLoading.value = true
  configError.value = ''
  try {
    const data = await api.loginConfig(orgCode.value)
    loginConfig.value = data
    if (data?.orgCode) {
      orgCode.value = data.orgCode
      localStorage.setItem('qm_login_org', data.orgCode)
      orgInput.value = data.orgCode
    }
  } catch (e) {
    loginConfig.value = null
    configError.value = e.message || '读取机构登录配置失败'
  } finally {
    configLoading.value = false
  }
}

const clearQueryKeys = async (keys) => {
  const query = { ...route.query }
  keys.forEach((key) => delete query[key])
  await router.replace({ path: '/login', query })
}

onMounted(async () => {
  const saved = localStorage.getItem('qm_login_notice')
  if (saved) {
    notice.value = saved
    localStorage.removeItem('qm_login_notice')
  }
  if (route.query.oauthError) {
    error.value = String(route.query.oauthError)
    await clearQueryKeys(['oauthError'])
  }
  await loadConfig()
  if (inviteToken.value || signedBindToken.value) {
    try {
      inviteInfo.value = inviteToken.value
        ? await api.oauthWechatInviteInfo(inviteToken.value)
        : await api.oauthWechatSignedBindInfo(signedBindToken.value)
      if (inviteInfo.value?.orgCode && !route.query.org) {
        orgCode.value = inviteInfo.value.orgCode
        orgInput.value = inviteInfo.value.orgCode
        localStorage.setItem('qm_login_org', inviteInfo.value.orgCode)
        await loadConfig()
      }
    } catch (e) {
      error.value = e.message || '邀请链接无效或已失效'
      inviteToken.value = ''
      signedBindToken.value = ''
    }
  }
  if (route.query.ticket) {
    await handleTicket(String(route.query.ticket))
  }
})

const accounts = [
  { label: '校长', username: 'boss' },
  { label: '招生顾问', username: 'sales' },
  { label: '老师', username: 'teacher' },
  { label: '平台管理员', username: 'admin' },
  { label: '家长端', username: '13900000001', password: '000001', wide: true }
]

const fill = (acc) => {
  form.username = acc.username
  form.password = acc.password || '123456'
  error.value = ''
  // 不清理登录失效提示：选择演示账号也会清掉提示，用户会误以为没有任何提示
}

// 站点部署在子路径（如 /qiming/）时，location 里带 base，router 路径需要去掉 base
const basePath = (import.meta.env.BASE_URL || '/').replace(/\/$/, '')
const normalizePath = (path) => {
  if (basePath && (path === basePath || path.startsWith(basePath + '/'))) {
    return path.slice(basePath.length) || '/'
  }
  return path
}

// 只接受站内路径，避免 redirect 被利用做开放重定向
const safeRedirect = (raw) => {
  const target = String(Array.isArray(raw) ? raw[0] : raw || '').trim()
  if (!target.startsWith('/') || target.startsWith('//') || target.includes('\\')) return ''
  try {
    const url = new URL(target, window.location.origin)
    if (url.origin !== window.location.origin) return ''
    const path = normalizePath(url.pathname)
    if (path === '/login') return ''
    return `${path}${url.search}${url.hash}`
  } catch (e) {
    return ''
  }
}

// 带 redirect 进来说明是未登录被拦截跳转到登录页；此时优先展示「登录已失效」等既有提示
const redirectNotice = computed(() => {
  if (notice.value) return ''
  return safeRedirect(route.query.redirect) ? '请先登录后继续访问' : ''
})

const goAfterLogin = (user, redirect) => {
  if (redirect) {
    router.replace(redirect)
  } else if (user.role === 'PARENT') {
    router.replace('/m/child')
  } else {
    router.replace(window.innerWidth < 860 ? '/m/home' : '/pc/dashboard')
  }
}

const handleTicket = async (ticket) => {
  loading.value = true
  error.value = ''
  try {
    const user = await auth.exchangeTicket(ticket)
    goAfterLogin(user, safeRedirect(route.query.redirect))
  } catch (e) {
    error.value = e.message || '登录票据已失效，请重新登录'
    await clearQueryKeys(['ticket'])
  } finally {
    loading.value = false
  }
}

const submit = async () => {
  if (!form.username || !form.password) {
    error.value = '请输入账号和密码'
    return
  }
  if (form.username.length > 32) {
    error.value = '账号长度不能超过 32 位'
    return
  }
  loading.value = true
  error.value = ''
  notice.value = ''
  try {
    const user = await auth.login(form.username, form.password)
    goAfterLogin(user, safeRedirect(route.query.redirect))
  } catch (e) {
    error.value = e.message || '登录失败'
  } finally {
    loading.value = false
  }
}

const baseUrl = () => (import.meta.env.BASE_URL || '/').replace(/\/$/, '')

const oauthUrl = (provider, params) => {
  const query = new URLSearchParams()
  Object.entries(params || {}).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') query.set(key, value)
  })
  const suffix = query.toString()
  return `${baseUrl()}/api/auth/oauth/${provider}?${suffix}`
}

const currentOrgCode = () => loginConfig.value?.orgCode || orgCode.value

const loginWecom = () => {
  oauthBusy.value = true
  error.value = ''
  window.location.href = oauthUrl('wecom/authorize', {
    orgCode: currentOrgCode(),
    redirect: safeRedirect(route.query.redirect)
  })
}

const loginWechat = () => {
  oauthBusy.value = true
  error.value = ''
  window.location.href = oauthUrl('wechat/authorize', {
    orgCode: currentOrgCode(),
    redirect: safeRedirect(route.query.redirect)
  })
}

const bindByInviteCode = () => {
  const code = inviteCodeInput.value.trim()
  if (!/^\d{6}$/.test(code)) {
    error.value = '请输入 6 位数字绑定码'
    return
  }
  oauthBusy.value = true
  error.value = ''
  window.location.href = oauthUrl('wechat/authorize', {
    orgCode: currentOrgCode(),
    scene: 'invite',
    inviteCode: code
  })
}

const bindByInviteToken = () => {
  if (!inviteInfo.value?.wechatLoginEnabled) {
    error.value = '该机构未开启微信登录，请联系校区管理员'
    return
  }
  oauthBusy.value = true
  error.value = ''
  window.location.href = oauthUrl('wechat/authorize', {
    orgCode: inviteInfo.value.orgCode || currentOrgCode(),
    scene: 'invite',
    inviteToken: inviteToken.value || undefined,
    bindToken: signedBindToken.value || undefined,
    redirect: safeRedirect(route.query.redirect) || undefined
  })
}
</script>

<style scoped>
.login { min-height: 100vh; display: grid; grid-template-columns: 1.05fr .95fr; background: var(--paper); }
.hero { background: linear-gradient(160deg, var(--pine-hover), var(--pine-deep) 68%); color: var(--on-dark); padding: 64px 56px; display: flex; flex-direction: column; justify-content: center; position: relative; overflow: hidden; }
.hero::after { content: ""; position: absolute; right: -120px; bottom: -120px; width: 340px; height: 340px; border: 1px solid rgba(255,255,255,.12); border-radius: 50%; }
.seal { width: 54px; height: 54px; border: 1.5px solid var(--seal-border); color: var(--seal-accent); border-radius: var(--r-sm); display: grid; place-items: center; font-family: var(--kai); font-size: 20px; letter-spacing: 3px; transform: rotate(-4deg); margin-bottom: 26px; }
.hero-title { font-family: var(--kai); font-size: clamp(30px, 3.6vw, 46px); font-weight: 400; line-height: 1.4; letter-spacing: 3px; }
.hero-title em { font-style: normal; color: var(--seal-accent); }
.hero > p { color: #B9C7BE; margin-top: 14px; font-size: 14px; max-width: 380px; }
.hero ul { margin-top: 30px; display: flex; flex-direction: column; gap: 12px; max-width: 420px; }
.hero li { font-size: 13px; color: #D5DFD8; padding-left: 18px; position: relative; }
.hero li::before { content: ""; position: absolute; left: 2px; top: 9px; width: 6px; height: 6px; border-radius: 2px; background: var(--cinnabar); transform: rotate(45deg); }
.foot { margin-top: 46px; font-size: 10.5px; letter-spacing: 1.5px; color: #7E958A; }
.panel { display: grid; place-items: center; padding: 40px 24px; }
.form { width: min(400px, 100%); padding: 30px 28px; }
.form h1 { font-family: var(--kai); font-size: 25px; color: var(--pine-deep); letter-spacing: 2px; margin-bottom: 4px; }
.org-line { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-top: 10px; font-size: 12px; color: var(--ink-3); }
.org-line b { color: var(--pine-deep); }
.org-edit { display: flex; gap: 8px; margin-top: 8px; }
.org-edit .input { flex: 1; min-width: 0; }
.invite-panel { margin-top: 14px; padding: 12px 14px; border-radius: var(--r-sm); border: 1px solid #B9D4C5; background: var(--jade-soft); }
.invite-head { display: flex; gap: 12px; align-items: flex-start; }
.invite-head > div { flex: 1; min-width: 0; }
.invite-qr { width: 92px; height: 92px; flex: none; border-radius: 8px; border: 1px solid var(--line); background: #fff; }
.invite-title { font-size: 13px; font-weight: 700; color: var(--pine-deep); }
.accounts { display: grid; grid-template-columns: repeat(2, 1fr); gap: 8px; margin: 18px 0 18px; }
.acc { position: relative; border: 1px solid var(--line); background: var(--card); border-radius: var(--r-sm); padding: 9px 6px; text-align: center; transition: .16s; }
.acc b { display: block; font-size: 12.5px; color: var(--ink); }
.acc span { font-size: 10.5px; color: var(--ink-3); font-family: var(--num); }
.acc:hover { border-color: var(--pine); }
.acc.on { border-color: var(--cinnabar); background: var(--cinnabar-soft); }
.acc.on b, .acc.on span { color: var(--cinnabar); }
/* 选中态不只靠颜色：右上角补一个勾选标记，读屏由 aria-checked 表达 */
.acc.on::after { content: "✓"; position: absolute; top: 2px; right: 6px; font-size: 11px; font-weight: 700; color: var(--cinnabar); }
.acc.wide { grid-column: span 2; display: flex; align-items: center; justify-content: center; gap: 8px; background: var(--jade-soft); border-color: var(--pine-soft, #b9d4c5); }
.acc.wide b, .acc.wide span { display: inline; color: var(--pine-deep); }
.acc.wide:hover { border-color: var(--pine); }
.tip { margin-top: 18px; font-size: 11.5px; color: var(--ink-3); text-align: center; }
.guide-toggle-row { margin-top: 14px; text-align: center; }
.guide-panel { margin-top: 8px; padding: 10px 12px; border: 1px dashed var(--line-2); border-radius: var(--r-sm); background: var(--paper); font-size: 12px; color: var(--ink-2); line-height: 1.6; }
.notice-line { background: var(--jade-soft); border: 1px solid #B9D4C5; color: var(--pine-deep); border-radius: var(--r-sm); padding: 10px 13px; font-size: 12.5px; }
.oauth-block { margin-top: 16px; }
.oauth-divider { display: flex; align-items: center; gap: 10px; color: var(--ink-3); font-size: 11.5px; margin-bottom: 10px; }
.oauth-divider::before, .oauth-divider::after { content: ""; flex: 1; height: 1px; background: var(--line); }
.oauth-btn { margin-bottom: 8px; }
.oauth-wechat { border-color: #B9D4C5; color: var(--pine-deep); }
.invite-code-row { display: flex; gap: 8px; margin-top: 6px; }
.invite-code-row .input { flex: 1; min-width: 0; }
/* 密码框：容器只做定位锚点，输入框仍为 100% 宽，避免撑宽卡片 */
.input-wrap { position: relative; display: flex; }
.pwd-input { padding-right: 56px; }
.pwd-toggle { position: absolute; right: 6px; top: 50%; transform: translateY(-50%); border: 0; background: transparent; color: var(--ink-3); font-size: 12px; line-height: 1; padding: 5px 6px; border-radius: 6px; cursor: pointer; }
.pwd-toggle:hover { color: var(--pine); background: rgba(30, 99, 89, .08); }
.pwd-toggle:focus-visible { outline: 2px solid var(--pine); outline-offset: 1px; }
@media (max-width: 860px) {
  .login { grid-template-columns: 1fr; }
  .hero { padding: 38px 24px 30px; }
  .hero-title { font-size: 28px; }
  .hero ul, .hero > p { display: none; }
  .foot { display: none; }
  .panel { padding: 20px 16px 40px; }
}
</style>
