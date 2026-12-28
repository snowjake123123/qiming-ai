<template>
  <div class="m-page">
    <div class="m-card profile">
      <div class="row">
        <div class="avatar lg" :style="{ background: 'var(--pine)' }">{{ auth.user?.name?.slice(0, 1) }}</div>
        <div class="meta">
          <b style="font-size: 17px">{{ auth.user?.name }}</b>
          <span class="small muted">{{ roleName(auth.user?.role) }} · {{ auth.user?.orgName }}</span>
          <span class="small muted">账号：{{ auth.user?.username }}</span>
        </div>
        <span class="spacer"></span>
        <span class="tag tag-plain">{{ roleName(auth.user?.role) }}</span>
      </div>
    </div>

    <router-link v-if="auth.user?.role !== 'PARENT'" to="/m/todos" class="m-row acc todo-entry"
                 :aria-label="`待办，待处理 ${todosCount} 条，共 ${todosTotal} 条`">
      <Icon name="bell" :size="18" />
      <div class="meta">
        <b class="todo-title">待办 ·<i class="todo-count" :class="{ zero: !todosCount }" aria-hidden="true">{{ todosCount }}</i></b>
        <span>{{ todoSub }}</span>
      </div>
      <Icon name="arrow" :size="15" />
    </router-link>

    <!-- 消息并入「我的」后提到首屏：底栏「我的」只显示小圆点，具体未读数由这一行承担 -->
    <router-link to="/m/messages" class="m-row acc msg-entry"
                 :aria-label="`消息${badgeFor('/m/messages') > 0 ? '，' + badgeFor('/m/messages') + ' 条未读' : ''}`">
      <Icon name="bell" :size="18" />
      <div class="meta">
        <b>消息<i v-if="badgeFor('/m/messages') > 0" class="entry-badge" aria-hidden="true">{{ badgeFor('/m/messages') > 99 ? '99+' : badgeFor('/m/messages') }}</i></b>
        <span>{{ badgeFor('/m/messages') > 0 ? `${badgeFor('/m/messages')} 条未读通知与业务提醒` : '我收到的系统通知与业务提醒' }}</span>
      </div>
      <Icon name="arrow" :size="15" />
    </router-link>

    <template v-for="group in groups" :key="group.title">
      <h2 class="m-sec">{{ group.title }}</h2>
      <div class="tile-grid" :style="{ gridTemplateColumns: `repeat(${gridCols(group.items.length)}, 1fr)` }">
        <router-link v-for="item in group.items" :key="item.path" :to="item.path" class="tile"
                     :aria-label="item.label + (badgeFor(item.path) > 0 ? '，' + badgeFor(item.path) + ' 条待处理' : '')">
          <span class="tile-icon"><Icon :name="item.icon" :size="19" /></span>
          <b>{{ item.label }}<i v-if="badgeFor(item.path) > 0" class="entry-badge" aria-hidden="true">{{ badgeFor(item.path) }}</i></b>
          <span>{{ itemSub(item) }}</span>
        </router-link>
      </div>
    </template>

    <h2 class="m-sec">账号与设置</h2>
    <div class="m-list">
      <button class="m-row acc" @click="pwdOpen = true">
        <Icon name="user" :size="18" />
        <div class="meta"><b>修改密码</b><span>修改后请用新密码重新登录</span></div>
        <Icon name="arrow" :size="15" />
      </button>
      <router-link to="/account/bind" class="m-row acc">
        <Icon name="user" :size="18" />
        <div class="meta"><b>账号绑定</b><span>绑定企业微信 / 微信，支持扫码或微信登录</span></div>
        <Icon name="arrow" :size="15" />
      </router-link>
      <router-link v-if="auth.user?.role !== 'PARENT'" to="/pc/dashboard" class="m-row acc">
        <Icon name="work" :size="18" />
        <div class="meta"><b>切换到电脑版</b><span>完整的排课、报表与平台管理</span></div>
        <Icon name="arrow" :size="15" />
      </router-link>
      <button class="m-row acc danger" @click="logout">
        <Icon name="logout" :size="18" />
        <div class="meta"><b>退出登录</b><span>切换其他账号重新登录</span></div>
      </button>
    </div>

    <div class="version small muted">启明AI · 移动端 · 与电脑版数据实时同步</div>

    <Teleport to="body">
      <div v-if="pwdOpen" class="sheet-mask" @click.self="pwdOpen = false">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <b style="font-size: 16px">修改密码</b>
          <div class="stack" style="margin-top: 12px">
            <div class="field"><label>原密码</label><input v-model="pwdForm.oldPassword" type="password" class="input" /></div>
            <div class="field"><label>新密码（至少 6 位）</label><input v-model="pwdForm.newPassword" type="password" class="input" /></div>
            <div class="field"><label>确认新密码</label><input v-model="pwdForm.confirm" type="password" class="input" /></div>
            <div class="row">
              <button class="btn" @click="pwdOpen = false">取消</button>
              <span class="spacer"></span>
              <button class="btn btn-pine" :disabled="saving" @click="savePassword">{{ saving ? '保存中…' : '保存' }}</button>
            </div>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const router = useRouter()
const pwdOpen = ref(false)
const saving = ref(false)
const toast = ref('')
const pwdForm = reactive({ oldPassword: '', newPassword: '', confirm: '' })
const badges = ref({})
const todayCheckins = ref(0)

// 每个入口对应自己的未处理数量，避免只看到「我的」一个总数却不知道点哪里
const badgeKeys = {
  '/m/todos': 'todos',
  '/m/messages': 'messagesUnread',
  '/m/leads': 'leadsPending',
  '/m/trials': 'trialsTodo',
  '/m/wecom': 'wecomUnread',
  '/m/homework': 'homeworkTodo',
  '/m/leaves': 'leavesTodo',
  '/m/child/notices': 'messagesUnread',
  '/m/review': 'checkinPending'
}

// 待点评与底部「点评」气泡同源（badges.checkinPending = 全部待点评），不再走 dashboard 的当天口径
const checkinPending = computed(() => Number(badges.value.checkinPending || 0))

const badgeFor = (path) => {
  const key = badgeKeys[path]
  if (!key) return 0
  return Number(badges.value[key] || 0)
}

const todosCount = computed(() => Number(badges.value.todos || 0))
const todosTotal = computed(() => Number(badges.value.todosTotal || 0))

const todoSub = computed(() => {
  if (['BOSS', 'TEACHER'].includes(auth.user?.role)) {
    const checkin = checkinPending.value
    const homework = Number(badges.value.homeworkTodo || 0)
    const leave = Number(badges.value.leavesTodo || 0)
    // 点评 / 作业 / 请假是独立业务待办，不在待办中心总数里：
    // 用「另有」并列展示，不再用「其中」制造归属关系，避免 9+1+1 与总数对不上
    return `待办 待处理 ${todosCount.value} / 共 ${todosTotal.value}；另有待点评 ${checkin} 条、待批改作业 ${homework} 条、待审请假 ${leave} 条`
  }
  return todosCount.value > 0
    ? `待处理 ${todosCount.value} 条 / 共 ${todosTotal.value} 条，点进来看具体待办`
    : 'AI 转人工、低分回访、家长会跟进'
})

// 打卡点评入口直接写清「今天有多少人打卡 / 还有多少条没点评」，点进去前就知道工作量
const itemSub = (item) => (item.path === '/m/review'
  ? `今日打卡 ${todayCheckins.value} / 待点评 ${checkinPending.value}`
  : item.sub)

// 宫格统一 4 列：同一页不再 3/4 列混排，说明文字统一 12px，纵向节奏一致
const gridCols = () => 4

onMounted(async () => {
  try {
    badges.value = await api.mobileBadges()
  } catch (e) {
    /* 红点获取失败不影响页面使用 */
  }
  if (['BOSS', 'TEACHER', 'PLATFORM_ADMIN'].includes(auth.user?.role)) {
    try {
      const data = await api.dashboard()
      todayCheckins.value = data?.checkin?.total || 0
    } catch (e) {
      /* 今日打卡数量获取失败不影响使用 */
    }
  }
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const roleName = (role) => ({
  BOSS: '校长', FINANCE: '财务', SALES: '招生顾问', TEACHER: '老师', PARENT: '家长', PLATFORM_ADMIN: '平台管理员'
}[role] || role)

const menus = {
  BOSS: [
    {
      title: '招生获客',
      items: [
        { path: '/m/leads', label: '线索跟进', sub: '公海与我的线索', icon: 'leads' },
        { path: '/m/trials', label: '试听跟进', sub: '到店与转化', icon: 'target' },
        { path: '/m/wecom', label: '微信客服会话', sub: '直接回复家长', icon: 'chat' },
        { path: '/m/renewal', label: '续费方案', sub: '风险与话术', icon: 'renew' }
      ]
    },
    {
      title: '教务教学',
      items: [
        { path: '/m/schedule', label: '我的课表', sub: '排课与点名', icon: 'clock' },
        { path: '/m/homework', label: '作业批改', sub: '拍照作业复核', icon: 'check' },
        { path: '/m/leaves', label: '请假审批', sub: '家长请假处理', icon: 'check' },
        { path: '/m/coursewares', label: '在线课件', sub: '上课直接打开', icon: 'book' },
        { path: '/m/album', label: '课堂相册', sub: '照片视频分享', icon: 'image' },
        { path: '/m/notices', label: '上课提醒', sub: '上课提醒触达', icon: 'bell' },
        { path: '/m/feedback', label: '课后反馈', sub: '一键生成反馈', icon: 'feedback' },
        { path: '/m/checkin', label: '打卡纠音', sub: '录音与评分', icon: 'mic' },
        { path: '/m/review', label: '打卡点评', sub: '确认老师点评', icon: 'checkin' }
      ]
    },
    {
      title: '经营数据',
      items: [
        { path: '/m/reports', label: '经营报表', sub: '校区 / 渠道 / 教师', icon: 'chart' },
        { path: '/m/month-close', label: '月结快照', sub: '只读：锁定状态与净营收', icon: 'wallet' },
        { path: '/m/purchase', label: '采购单', sub: '到货与付款进度', icon: 'grid' },
        { path: '/m/promotions', label: '优惠方案', sub: '规则与使用情况', icon: 'target' },
        { path: '/m/one-on-one', label: '1 对 1', sub: '当天课次一屏看完', icon: 'clock' },
        { path: '/m/shop', label: '报名商城', sub: '分享链接与二维码', icon: 'grid' },
        { path: '/m/tv', label: '数据大屏', sub: '投屏只读', icon: 'chart' }
      ]
    }
  ],
  TEACHER: [
    {
      title: '教学',
      items: [
        { path: '/m/schedule', label: '我的课表', sub: '上课与点名', icon: 'clock' },
        { path: '/m/homework', label: '作业批改', sub: '拍照作业复核', icon: 'check' },
        { path: '/m/review', label: '打卡点评', sub: '听录音确认点评', icon: 'checkin' },
        { path: '/m/feedback', label: '课后反馈', sub: '说一句就够', icon: 'feedback' },
        { path: '/m/payroll', label: '我的工资条', sub: '已确认 / 已发放课酬', icon: 'wallet' },
        { path: '/m/album', label: '课堂相册', sub: '上传照片视频', icon: 'image' },
        { path: '/m/notices', label: '上课提醒', sub: '上课提醒', icon: 'bell' },
        { path: '/m/leaves', label: '请假审批', sub: '本班请假处理', icon: 'check' }
      ]
    },
    {
      title: '家校沟通',
      items: [
        { path: '/m/wecom', label: '微信客服会话', sub: '直接回复家长', icon: 'chat' }
      ]
    },
    {
      title: '课程',
      items: [
        { path: '/m/coursewares', label: '在线课件', sub: '上课打开课件', icon: 'book' },
        { path: '/m/teacher/courses', label: '课程与测验', sub: '教材、图文课与测验', icon: 'book' }
      ]
    }
  ],
  SALES: [
    {
      title: '招生',
      items: [
        { path: '/m/leads', label: '线索跟进', sub: '我的线索与公海', icon: 'leads' },
        { path: '/m/trials', label: '试听跟进', sub: '邀约与到店', icon: 'target' },
        { path: '/m/wecom', label: '微信客服会话', sub: '直接回复家长', icon: 'chat' },
        { path: '/m/renewal', label: '续费方案', sub: '课时不足与到期跟进', icon: 'renew' }
      ]
    }
  ],
  FINANCE: [
    {
      title: '经营数据',
      items: [
        { path: '/m/reports', label: '经营报表', sub: '校区 / 渠道 / 教师', icon: 'chart' },
        { path: '/m/month-close', label: '月结快照', sub: '只读：锁定状态与净营收', icon: 'wallet' }
      ]
    }
  ],
  PLATFORM_ADMIN: [
    {
      title: '平台',
      items: [
        { path: '/m/platform', label: '平台管理', sub: '企业、账号与审计', icon: 'dashboard' },
        { path: '/m/reports', label: '经营报表', sub: '校区 / 渠道 / 教师', icon: 'chart' },
        { path: '/m/month-close', label: '月结快照', sub: '只读：锁定状态与净营收', icon: 'wallet' }
      ]
    },
    {
      title: '当前企业',
      items: [
        { path: '/m/leads', label: '线索跟进', sub: '公海与我的线索', icon: 'leads' },
        { path: '/m/schedule', label: '我的课表', sub: '排课与点名', icon: 'clock' },
        { path: '/m/coursewares', label: '在线课件', sub: '课件与改版审核', icon: 'book' },
        { path: '/m/album', label: '课堂相册', sub: '照片视频分享', icon: 'image' }
      ]
    }
  ],
  PARENT: [
    {
      title: '孩子学习',
      items: [
        { path: '/m/child/schedule', label: '课表与请假', sub: '上课安排 / 请假', icon: 'clock' },
        { path: '/m/child/checkin', label: '课后打卡', sub: '跟读 / 听写 / 问答', icon: 'mic' },
        { path: '/m/child/homework', label: '作业提交', sub: '拍照交给 AI 批改', icon: 'image' },
        { path: '/m/child/feedback', label: '老师反馈', sub: '每节课反馈', icon: 'feedback' },
        { path: '/m/child/courses', label: '图文课程', sub: '老师推送教材课', icon: 'book' },
        { path: '/m/child/growth', label: '成长档案', sub: '能力维度趋势', icon: 'growth' },
        { path: '/m/child/album', label: '课堂相册', sub: '照片与视频', icon: 'image' }
      ]
    },
    {
      title: '账户与费用',
      items: [
        { path: '/m/child/orders', label: '课时与账单', sub: '剩余课时 / 账单记录', icon: 'wallet' },
        { path: '/m/child/notices', label: '消息中心', sub: '上课提醒与通知', icon: 'bell' }
      ]
    }
  ]
}

const groups = computed(() => menus[auth.user?.role] || menus.TEACHER)

const savePassword = async () => {
  if (pwdForm.newPassword.length < 6) return notify('新密码至少 6 位')
  if (pwdForm.newPassword !== pwdForm.confirm) return notify('两次输入的新密码不一致')
  saving.value = true
  try {
    const data = await api.changePassword({ oldPassword: pwdForm.oldPassword, newPassword: pwdForm.newPassword })
    auth.updateToken(data?.token)
    notify('密码已修改，请用新密码重新登录')
    pwdOpen.value = false
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const logout = () => {
  auth.logout()
  router.replace('/login')
}
</script>

<style scoped>
.profile { margin-top: 2px; }
.profile .meta { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
/* 消息行紧跟待办，作为「我的」红点对应的具体入口，放在首屏而不是账号设置末尾 */
.msg-entry { margin: 0 0 12px; }
/* 个人卡与待办中心之间留 12px，避免两块卡片粘在一起 */
.todo-entry { position: relative; margin: 12px 0; padding-left: 16px; }
/* 左侧色条把「待办中心」与下面的「修改密码」等设置项在视觉上区分开 */
.todo-entry::before { content: ''; position: absolute; left: 0; top: 10px; bottom: 10px; width: 3px; border-radius: 0 3px 3px 0; background: var(--cinnabar); }
.todo-title { display: block; }
/* 待办数徽标独立成型，与「待办中心 ·」文字留 6px 间距 */
.todo-count { display: inline-block; vertical-align: 1px; font-style: normal; font-size: 10.5px; line-height: 16px; min-width: 16px; padding: 0 5px; margin-left: 6px; border-radius: 999px; background: var(--cinnabar); color: #fff; text-align: center; font-weight: 600; }
.todo-count.zero { background: #F1EEE3; color: var(--ink-3); }
.tile-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 8px; }
.tile { display: flex; flex-direction: column; align-items: center; gap: 4px; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 12px 4px 10px; text-align: center; }
.tile b { font-size: 12px; color: var(--ink); font-weight: 600; position: relative; display: inline-flex; align-items: center; gap: 3px; }
.entry-badge { font-style: normal; font-size: 9px; line-height: 14px; min-width: 14px; padding: 0 4px; border-radius: 999px; background: var(--cinnabar); color: #fff; text-align: center; }
.tile span { font-size: 12px; color: var(--ink-3); line-height: 1.35; }
.tile-icon { width: 34px; height: 34px; border-radius: var(--r-sm); display: grid; place-items: center; background: var(--pine-soft); color: var(--pine); }
.acc { cursor: pointer; text-align: left; }
.acc b { font-size: 14px; }
.acc.danger b, .acc.danger :deep(svg) { color: var(--cinnabar); }
.version { text-align: center; margin: 22px 0 6px; }
</style>
