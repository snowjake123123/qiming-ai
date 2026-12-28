<template>
  <div class="m-shell" :class="{ 'm-fill': route.meta.fill }">
    <!-- 家长「我的」是独立路由页，自带统一头部与 h1 标题，这里不再重复渲染布局标题 -->
    <header v-if="!hideTopBar" class="m-top">
      <div class="m-top-title">
        <div class="m-brand">启明AI · {{ auth.user?.orgName || '校区' }}</div>
        <!-- 顶栏标题是每个移动页的主标题，用 h1 让读屏能定位页面层级 -->
        <h1 class="m-title">{{ route.meta.title }}</h1>
      </div>
      <div class="row" style="flex-wrap: nowrap">
        <router-link v-if="!isParent" to="/pc/dashboard" class="btn btn-sm btn-ghost">PC 版</router-link>
        <button class="avatar sm account-btn" :style="{ background: 'var(--pine)' }"
                :aria-label="isParent ? '我的账号' : '打开账号'" @click="onAvatarClick">
          {{ auth.user?.name?.slice(0, 1) }}
        </button>
      </div>
    </header>

    <!-- 常规页面由文档流滚动；fill 页面（企微）由外层 flex 分配高度，
         顶栏、内容区、底栏都在同一列里，不再用「视口减固定像素」算高 -->
    <div class="m-body">
      <router-view />
    </div>

    <nav class="m-tabs" :style="{ gridTemplateColumns: 'repeat(' + tabs.length + ', 1fr)' }">
      <router-link v-for="tab in tabs" :key="tab.path" :to="tab.path" class="m-tab" :class="{ on: isActive(tab) }"
                   :aria-label="tab.label + badgeAria(tab)">
        <Icon :name="tab.icon" :size="19" />
        <span>{{ tab.label }}</span>
        <i v-if="badgeCount(tab) > 0" class="tab-badge" :class="{ amber: badgeTone(tab), dot: tab.dot }" aria-hidden="true">
          {{ tab.dot ? '' : (badgeCount(tab) > 99 ? '99+' : badgeCount(tab)) }}
        </i>
      </router-link>
    </nav>

    <!-- 员工端头像点开的个人中心浮层；家长改走 /m/child/me 独立页，不再使用这层 -->
    <Teleport to="body">
      <div v-if="accountOpen" class="acc-page">
        <header class="acc-head">
          <button class="acc-back" aria-label="关闭个人中心" @click="closeAccount">
            <Icon name="close" :size="18" />
          </button>
          <b class="acc-head-title">我的</b>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost" @click="closeAccount">关闭</button>
        </header>

        <div class="acc-body">
          <div class="m-card">
            <div class="row">
              <div class="avatar lg" :style="{ background: 'var(--pine)' }">{{ auth.user?.name?.slice(0, 1) }}</div>
              <div>
                <b style="font-size: 18px">{{ auth.user?.name || '未登录' }}</b>
                <div class="small muted">{{ roleName(auth.user?.role) }} · {{ auth.user?.orgName || '—' }}</div>
              </div>
            </div>
            <div class="acc-line small muted">登录账号：{{ auth.user?.username || '—' }}</div>
          </div>

          <div class="m-sec">账号与安全</div>
          <div class="acc-actions">
            <router-link to="/pc/dashboard" class="acc-item" @click="closeAccount">
              <Icon name="work" :size="17" />
              <div><b>电脑版工作台</b><span>手机也能打开 PC 全部功能</span></div>
              <Icon name="arrow" :size="15" />
            </router-link>
            <router-link to="/m/messages" class="acc-item" @click="closeAccount">
              <Icon name="bell" :size="17" />
              <div><b>消息</b><span>我收到的系统通知与业务提醒</span></div>
              <Icon name="arrow" :size="15" />
            </router-link>
            <button class="acc-item" @click="pwdOpen = !pwdOpen">
              <Icon name="user" :size="17" />
              <div><b>修改密码</b><span>修改后请用新密码重新登录</span></div>
              <Icon name="arrow" :size="15" />
            </button>
            <button class="acc-item danger" @click="logout">
              <Icon name="logout" :size="17" />
              <div><b>退出登录</b><span>退出后需重新输入账号密码</span></div>
            </button>
          </div>

          <div v-if="pwdOpen" class="stack acc-pwd">
            <div class="field"><label>原密码</label><input v-model="pwdForm.oldPassword" type="password" class="input" /></div>
            <div class="field"><label>新密码（至少 6 位）</label><input v-model="pwdForm.newPassword" type="password" class="input" /></div>
            <div class="field"><label>确认新密码</label><input v-model="pwdForm.confirm" type="password" class="input" /></div>
            <button class="btn btn-pine btn-block" :disabled="saving" @click="savePassword">
              {{ saving ? '保存中…' : '保存新密码' }}
            </button>
          </div>

          <div class="acc-tip small muted">忘记密码请联系校长或平台管理员重置。</div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />

    <!-- 全局操作反馈的读屏通道：监听 qm-notify 事件，2 秒后自动清空避免重复朗读 -->
    <div class="sr-only" role="status" aria-live="polite">{{ liveText }}</div>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { useAuthStore } from '../stores/auth'
import Icon from '../components/Icon.vue'
import Toast from '../components/Toast.vue'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const accountOpen = ref(false)
const pwdOpen = ref(false)
const saving = ref(false)
const toast = ref('')
const pwdForm = reactive({ oldPassword: '', newPassword: '', confirm: '' })
const badges = ref({})

const isParent = computed(() => auth.user?.role === 'PARENT')

// 家长「我的」页自带与其它移动页一致的头部（品牌 + 校区 + h1），布局层再出一遍会重复，这里隐藏
const hideTopBar = computed(() => isParent.value && route.path === '/m/child/me')

const badgeCount = (tab) => {
  if (!tab.badgeKey) return 0
  // 课表角标只统计课表自身的待处理项（待点名 / 待点评课次）；
  // 待审请假、待批改作业属于审批与作业流程，统一归「待办」，避免同一件事在两处重复计数
  if (tab.badgeKey === 'bossTodo') {
    return Number(badges.value.checkinPending || 0)
  }
  return Number(badges.value[tab.badgeKey] || 0)
}

const badgeTone = (tab) => ['checkinPending', 'bossTodo', 'noticesToday', 'todos'].includes(tab.badgeKey)

// 角标读屏文案按口径区分：企微未读、站内信未读、普通待办不能都读成「待处理」
const badgeAria = (tab) => {
  const count = badgeCount(tab)
  if (!count) return ''
  if (tab.dot) return '，有未读消息'
  if (tab.badgeKey === 'wecomUnread') return `，${count} 条未读企微消息`
  if (tab.badgeKey === 'messagesUnread') return `，${count} 条未读消息`
  return `，${count} 条待处理`
}

// 四个「中心」收成两个一级入口：待办（含审批）与消息。其余功能收进「我的」，不丢入口。
// 销售每天要回家长企微，保留一级入口「企微」；底栏仍控制在 5 个，消息并入「我的」，
// 未读数挂在「我的」tab 与页内「消息」行上。
const roleTabs = {
  BOSS: [
    { path: '/m/home', label: '首页', icon: 'home' },
    { path: '/m/schedule', label: '课表', icon: 'clock', badgeKey: 'bossTodo' },
    { path: '/m/todos', label: '待办', icon: 'check', badgeKey: 'todos' },
    { path: '/m/messages', label: '消息', icon: 'bell', badgeKey: 'messagesUnread' },
    { path: '/m/more', label: '我的', icon: 'user' }
  ],
  PLATFORM_ADMIN: [
    { path: '/m/home', label: '首页', icon: 'home' },
    { path: '/m/schedule', label: '课表', icon: 'clock', badgeKey: 'bossTodo' },
    { path: '/m/todos', label: '待办', icon: 'check', badgeKey: 'todos' },
    { path: '/m/messages', label: '消息', icon: 'bell', badgeKey: 'messagesUnread' },
    { path: '/m/more', label: '我的', icon: 'user' }
  ],
  TEACHER: [
    { path: '/m/home', label: '首页', icon: 'home' },
    { path: '/m/schedule', label: '课表', icon: 'clock' },
    { path: '/m/todos', label: '待办', icon: 'check', badgeKey: 'todos' },
    { path: '/m/messages', label: '消息', icon: 'bell', badgeKey: 'messagesUnread' },
    { path: '/m/more', label: '我的', icon: 'user' }
  ],
  FINANCE: [
    { path: '/m/home', label: '首页', icon: 'home' },
    { path: '/m/reports', label: '报表', icon: 'chart' },
    { path: '/m/todos', label: '待办', icon: 'check', badgeKey: 'todos' },
    { path: '/m/messages', label: '消息', icon: 'bell', badgeKey: 'messagesUnread' },
    { path: '/m/more', label: '我的', icon: 'user' }
  ],
  SALES: [
    { path: '/m/home', label: '首页', icon: 'home' },
    { path: '/m/leads', label: '线索', icon: 'leads', badgeKey: 'leadsPending' },
    { path: '/m/wecom', label: '企微', icon: 'chat', badgeKey: 'wecomUnread' },
    { path: '/m/todos', label: '待办', icon: 'check', badgeKey: 'todos' },
    // 消息不再单列一级 tab：未读数挂到「我的」，页内仍有「消息」入口与同一份红点。
    // 底栏只显示小圆点，避免与页内「线索 / 企微 / 消息」多个数字并排时被误读成同一口径
    { path: '/m/more', label: '我的', icon: 'user', badgeKey: 'messagesUnread', dot: true }
  ],
  PARENT: [
    { path: '/m/child', label: '孩子', icon: 'home' },
    { path: '/m/child/schedule', label: '课表', icon: 'clock' },
    { path: '/m/child/checkin', label: '打卡', icon: 'mic' },
    { path: '/m/child/notices', label: '消息', icon: 'bell', badgeKey: 'noticesToday' },
    // 家长账号只能访问 /m/child 下的页面，这里指向独立的「我的」路由页
    { path: '/m/child/me', label: '我的', icon: 'user' }
  ]
}

const tabs = computed(() => roleTabs[auth.user?.role] || roleTabs.TEACHER)

// 底部 tab 一律精确匹配当前路径：/m/child/me 下只有「我的」高亮，「孩子」不再跟着亮
// 二级页（上课提醒 / 站内信等）归属父级 tab，进入后父级仍高亮，避免出现「没有任何 tab 选中」的死胡同。
// 销售没有「消息」一级 tab，/m/messages 归「我的」；其他角色的消息仍是 tab，由精确匹配高亮。
const SUB_PAGE_PARENT = {
  '/m/notices': '/m/more',
  '/m/leaves': '/m/todos',
  '/m/renewal': '/m/todos',
  '/m/messages': '/m/more'
}
const isActive = (tab) => {
  if (!tab.path) return false
  if (route.path === tab.path) return true
  if (SUB_PAGE_PARENT[route.path] !== tab.path) return false
  // 当前角色本身有同路径一级 tab 时，不能再让「我的」跟着亮
  return !tabs.value.some((item) => item.path === route.path)
}

const roleName = (role) => ({
  BOSS: '校长', FINANCE: '财务', SALES: '招生顾问', TEACHER: '老师', PARENT: '家长', PLATFORM_ADMIN: '平台管理员'
}[role] || role)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

// 全局提示朗读：只负责 sr-only 状态区文案，页面内可见 toast 体系不受影响
const liveText = ref('')
let liveTimer = null
const onGlobalNotify = (event) => {
  const text = String(event.detail || '')
  if (!text) return
  liveText.value = text
  clearTimeout(liveTimer)
  liveTimer = setTimeout(() => { liveText.value = '' }, 2000)
}

// 页面内 Toast 触发的纯播报通道：只更新读屏状态区，不再弹可见 toast，避免视觉重复
const onAnnounce = (event) => {
  const text = String(event.detail || '').trim()
  if (text) liveText.value = text
}

const openAccount = () => {
  pwdOpen.value = false
  accountOpen.value = true
}

// 家长点头像直接进「我的」路由页，员工仍打开原有账号浮层
const onAvatarClick = () => {
  if (isParent.value) {
    router.push('/m/child/me')
    return
  }
  openAccount()
}

const closeAccount = () => {
  accountOpen.value = false
  pwdOpen.value = false
}

const savePassword = async () => {
  if (pwdForm.newPassword.length < 6) {
    notify('新密码至少 6 位')
    return
  }
  if (pwdForm.newPassword !== pwdForm.confirm) {
    notify('两次输入的新密码不一致')
    return
  }
  saving.value = true
  try {
    const data = await api.changePassword({ oldPassword: pwdForm.oldPassword, newPassword: pwdForm.newPassword })
    auth.updateToken(data?.token)
    notify('密码已修改，请用新密码重新登录')
    pwdOpen.value = false
    pwdForm.oldPassword = ''
    pwdForm.newPassword = ''
    pwdForm.confirm = ''
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const logout = () => {
  // 同时清掉 qm_token / qm_user，避免退出后仍带着旧身份
  auth.logout()
  closeAccount()
  router.replace('/login')
}

const refreshBadges = async () => {
  if (!auth.user?.role) return
  try {
    // 待点评、作业、请假、待办都在 /mobile/badges 里，一次请求拿全，气泡之间口径一致
    badges.value = await api.mobileBadges()
  } catch (e) {
    /* 红点获取失败不影响页面使用 */
  }
}

// 子页（企微已读、消息已读等）改完未读后派发事件，底栏立即刷新，不必等切 tab
const onBadgesRefresh = () => refreshBadges()

// 切回前台 / 其他设备已读：补一次角标刷新，最长与 20 秒轮询同一节奏
const onBadgesFocus = () => {
  if (document.visibilityState === 'visible') refreshBadges()
}
let badgesTimer = null

onMounted(() => {
  // 移动布局标记挂在 body 上：Toast 走 Teleport 到 body，只有这样才能在桌面宽度打开 /m 页面时
  // 也把提示放到顶部，不压住底部 tabbar 与吸底操作条（媒体查询只按宽度判断会漏掉这种情况）
  document.body.classList.add('m-layout')
  window.addEventListener('qm-notify', onGlobalNotify)
  window.addEventListener('qm-announce', onAnnounce)
  window.addEventListener('qm-badges-refresh', onBadgesRefresh)
  window.addEventListener('focus', onBadgesFocus)
  document.addEventListener('visibilitychange', onBadgesFocus)
  badgesTimer = setInterval(refreshBadges, 20000)
  refreshBadges()
})
onBeforeUnmount(() => {
  document.body.classList.remove('m-layout')
  window.removeEventListener('qm-notify', onGlobalNotify)
  window.removeEventListener('qm-announce', onAnnounce)
  window.removeEventListener('qm-badges-refresh', onBadgesRefresh)
  window.removeEventListener('focus', onBadgesFocus)
  document.removeEventListener('visibilitychange', onBadgesFocus)
  if (badgesTimer) clearInterval(badgesTimer)
  clearTimeout(liveTimer)
})
watch(() => route.path, () => {
  if (accountOpen.value) closeAccount()
  refreshBadges()
})
</script>

<style scoped>
.m-shell { min-height: 100vh; max-width: 560px; margin: 0 auto; background: var(--paper); position: relative; }
/* 企微这类整屏应用页：顶栏、内容、底栏都参与同一列 flex，
   高度只用 dvh，机构名变长时顶栏自然变高，内容区自动让位，不再减固定像素 */
.m-fill { height: 100vh; height: 100dvh; display: flex; flex-direction: column; overflow: hidden; }
.m-fill .m-top { flex: none; }
.m-fill .m-body { flex: 1; min-height: 0; display: flex; flex-direction: column; }
.m-fill .m-tabs { position: static; left: auto; bottom: auto; transform: none; width: 100%; flex: none; }
.m-body { min-width: 0; }
.m-top { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 14px 16px 4px; position: sticky; top: 0; z-index: 20; background: linear-gradient(180deg, var(--paper) 72%, rgba(245,242,233,0)); }
/* 左侧标题区可收缩：长机构名只做单行省略，不把顶栏撑高，也不挤出头像 */
.m-top-title { min-width: 0; flex: 1 1 auto; }
.m-top > .row { flex: 0 0 auto; }
.m-brand { font-size: 10.5px; color: var(--ink-3); letter-spacing: .5px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
/* 顶栏标题改成 h1 后保持原有版面：字重、外边距与原来的 div 一致 */
.m-title { font-family: var(--kai); font-size: 21px; font-weight: 400; color: var(--pine-deep); letter-spacing: 1px; margin: 2px 0 0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
/* 头像同时是切换账号入口，触控目标按 44×44 兜底；视觉仍是圆角方块，不改变顶栏高度 */
.avatar.account-btn { border: none; font-size: 13px; font-weight: 600; cursor: pointer; width: 44px; height: 44px; border-radius: 12px; }
.account-btn { border: none; font-size: 12px; font-weight: 600; cursor: pointer; }
.m-tabs { position: fixed; bottom: 0; left: 50%; transform: translateX(-50%); width: min(560px, 100%); display: grid; grid-template-columns: repeat(5, 1fr); background: rgba(255,253,247,.96); border-top: 1px solid var(--line); padding: 7px 4px calc(7px + env(safe-area-inset-bottom)); backdrop-filter: blur(10px); z-index: 40; }
.m-tab { display: flex; flex-direction: column; align-items: center; gap: 3px; font-size: 12px; color: var(--ink-3); padding: 4px 0; border-radius: var(--r-sm); position: relative; background: none; border: 0; font-family: inherit; cursor: pointer; }
.m-tab.on { color: var(--cinnabar); }
.tab-badge { position: absolute; top: 0; right: 50%; transform: translateX(16px); background: var(--cinnabar); color: #fff; font-size: 9px; font-style: normal; line-height: 14px; min-width: 14px; text-align: center; border-radius: 999px; padding: 0 3px; box-shadow: 0 0 0 2px rgba(255,253,247,.96); }
.tab-badge.amber { background: var(--amber, #B7791F); }
/* 消息类角标只用小圆点：数字留给页内「消息」行，避免和企微/线索数字并排误读 */
.tab-badge.dot { top: 3px; width: 8px; height: 8px; min-width: 8px; line-height: 0; padding: 0; transform: translateX(13px); }
.acc-line { margin-top: 10px; }
.acc-actions { display: flex; flex-direction: column; gap: 8px; margin-top: 10px; }
.acc-item { display: flex; align-items: center; gap: 11px; width: 100%; text-align: left; background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 11px 13px; color: var(--pine-deep); }
.acc-item div { flex: 1; min-width: 0; }
.acc-item b { display: block; font-size: 13.5px; color: var(--ink); }
.acc-item span { display: block; font-size: 11px; color: var(--ink-3); margin-top: 1px; }
.acc-item.danger { color: var(--cinnabar); border-color: var(--warn-border); background: #FFF8F5; }
.acc-item.danger b { color: var(--cinnabar); }
.acc-tip { margin-top: 14px; text-align: center; }
.acc-pwd { margin-top: 14px; padding: 14px; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); }
/* 整屏个人中心：覆盖顶部标题与底部导航，家长点「我的」后看到的是独立页面而不是孩子页 */
.acc-page { position: fixed; inset: 0; z-index: 70; background: var(--paper); display: flex; flex-direction: column; animation: accIn .18s ease; }
@keyframes accIn { from { opacity: 0; transform: translateY(10px); } to { opacity: 1; transform: none; } }
.acc-head { display: flex; align-items: center; gap: 8px; padding: 14px 16px 10px; border-bottom: 1px solid var(--line); background: var(--paper); }
.acc-head-title { font-family: var(--kai); font-size: 20px; color: var(--pine-deep); letter-spacing: 1px; }
.acc-back { width: 30px; height: 30px; border-radius: 50%; border: 1px solid var(--line); background: var(--card); color: var(--ink-2); display: grid; place-items: center; cursor: pointer; }
.acc-body { flex: 1; overflow-y: auto; max-width: 560px; width: 100%; margin: 0 auto; padding: 14px 16px calc(28px + env(safe-area-inset-bottom)); }
</style>
