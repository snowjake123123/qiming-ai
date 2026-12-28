<template>
  <div class="m-page">
    <!-- 顶部栏与孩子页 / 课表页统一：品牌 + 校区行 + 页面标题；「我的」是底部 tab 页，不放返回箭头 -->
    <header class="me-head">
      <div class="me-head-main">
        <div class="me-brand">启明AI · {{ auth.user?.orgName || '校区' }}</div>
        <h1 class="me-title">我的</h1>
      </div>
      <span class="spacer"></span>
      <span class="tag tag-plain">{{ roleName }}</span>
    </header>

    <!-- 家长账号信息 -->
    <div class="m-card">
      <div class="row">
        <div class="avatar lg" :style="{ background: 'var(--pine)' }">{{ (auth.user?.name || '?').slice(0, 1) }}</div>
        <div>
          <b class="me-name">{{ auth.user?.name || '未登录' }}</b>
          <div class="small muted">{{ roleName }} · {{ auth.user?.orgName || '—' }}</div>
        </div>
      </div>
      <div class="me-line small muted">登录账号：{{ auth.user?.username || '—' }}</div>
    </div>

    <h2 class="m-sec">孩子与学习</h2>
    <!-- 后端家长账号只绑定一个学员（sys_user.student_id），这里不做切换器，只展示当前孩子 -->
    <div v-if="child" class="m-card">
      <div class="row">
        <div class="avatar lg" :style="{ background: child.avatarColor || 'var(--pine)' }">
          {{ (child.name || '?').slice(0, 1) }}
        </div>
        <div>
          <b style="font-size: 16px">{{ child.name }}</b>
          <div class="small muted">{{ child.className || '未分班' }} · {{ child.teacherName || '待分配老师' }}</div>
        </div>
        <span class="spacer"></span>
        <span class="tag tag-jade">剩余 {{ child.remainingLessons ?? '--' }} 课时</span>
      </div>
    </div>
    <div v-else class="m-card small muted">
      {{ childLoading ? '正在加载孩子信息…' : (childError || '当前账号未绑定学员，请联系校区老师') }}
    </div>

    <!-- 同一手机号登记多个孩子时提供切换：课表、订单、打卡都跟随当前孩子 -->
    <div v-if="children.length > 1" class="m-card child-switch">
      <div class="small muted" style="margin-bottom: 8px">切换孩子</div>
      <button v-for="c in children" :key="c.id" class="child-chip" :class="{ on: c.active }"
              :aria-pressed="c.active" @click="switchChild(c)">
        <b>{{ c.name }}</b>
        <span>{{ c.className || '未分班' }} · 余 {{ c.remainingLessons }} 课时</span>
      </button>
    </div>

    <div class="acc-actions">
      <router-link to="/m/child/growth" class="acc-item">
        <Icon name="growth" :size="17" />
        <div><b>成长档案</b><span>查看孩子六维能力变化</span></div>
        <Icon name="arrow" :size="15" />
      </router-link>
      <router-link to="/m/child/messages" class="acc-item">
        <Icon name="bell" :size="17" />
        <div><b>站内信</b><span>报名、退费、合同与上课通知</span></div>
        <Icon name="arrow" :size="15" />
      </router-link>
    </div>

    <!-- 我的积分：打卡 / 作业自动加分，可兑换礼品；兑换后提示剩余积分 -->
    <h2 class="m-sec">我的积分</h2>
    <div class="m-card">
      <div class="row">
        <b style="font-size: 14px">积分余额</b>
        <span class="spacer"></span>
        <b class="mono points-balance">{{ points?.balance ?? 0 }} 分</b>
      </div>
      <div v-if="points?.logs?.length" class="points-logs">
        <div v-for="p in points.logs.slice(0, 10)" :key="p.id" class="points-row">
          <span class="tag" :class="p.points > 0 ? 'tag-jade' : 'tag-plain'">{{ p.reason || p.typeLabel }}</span>
          <span v-if="p.redemptionStatus" class="tag"
                :class="p.redemptionStatus === 'PENDING' ? 'tag-amber' : (p.redemptionStatus === 'CANCELED' ? 'tag-plain' : 'tag-jade')">
            {{ p.redemptionStatusLabel }}
          </span>
          <span class="spacer"></span>
          <span class="mono" :class="p.points > 0 ? 'plus' : 'minus'">{{ p.points > 0 ? '+' : '' }}{{ p.points }}</span>
        </div>
      </div>
      <div v-else class="small muted" style="margin-top: 8px">
        {{ pointsLoading ? '正在加载积分…' : '还没有积分记录，完成打卡或交作业就能获得积分' }}
      </div>

      <template v-if="points?.goods?.length">
        <div class="small muted" style="margin: 12px 0 6px">可兑换礼品</div>
        <div v-for="g in points.goods" :key="g.id" class="goods-row">
          <div class="goods-main">
            <b>{{ g.name }}</b>
            <span class="small muted">{{ g.typeLabel }} · 库存 {{ g.stock }}</span>
          </div>
          <span class="mono small">{{ g.points }} 分</span>
          <button class="btn btn-sm btn-pine" :disabled="redeemingId === g.id || g.stock <= 0" @click="redeem(g)">
            {{ g.stock <= 0 ? '已兑完' : (redeemingId === g.id ? '兑换中…' : '兑换') }}
          </button>
        </div>
      </template>
      <div v-else-if="points" class="small muted" style="margin-top: 8px">校区还没有上架可兑换的礼品</div>
    </div>

    <!-- 错题本：课后测评与作业批改自动沉淀，家长可标记已掌握 -->
    <h2 class="m-sec">错题本</h2>
    <div class="m-card">
      <div class="row">
        <b style="font-size: 14px">待复习 {{ wrongbook?.pending ?? 0 }} 题</b>
        <button class="btn btn-sm btn-ghost" :disabled="!(wrongbook?.items || []).length" @click="printAllWrong">
          打印全部
        </button>
        <span class="spacer"></span>
        <span class="tag tag-cinnabar">共 {{ wrongbook?.total ?? 0 }} 题</span>
      </div>
      <div v-if="(wrongbook?.byKnowledgePoint || []).length" class="wrong-points">
        <span v-for="k in wrongbook.byKnowledgePoint" :key="k.knowledgePoint" class="tag tag-plain">
          {{ k.knowledgePoint }} {{ k.pending }}/{{ k.total }}
        </span>
      </div>
      <div v-for="w in wrongItems" :key="w.id" class="wrong-row">
        <div class="wrong-main">
          <b>{{ w.question }}</b>
          <span class="small muted">
            正确答案：{{ w.correctAnswer || '—' }}{{ w.studentAnswer ? ' · 孩子作答：' + w.studentAnswer : '' }}
          </span>
          <span class="small muted">{{ w.knowledgePoint }} · 错过 {{ w.wrongCount }} 次</span>
        </div>
        <div class="wrong-actions">
          <button class="btn btn-sm btn-ghost" @click="printWrong(w)">打印</button>
          <button class="btn btn-sm" :class="w.mastered ? '' : 'btn-pine'" :disabled="wrongSavingId === w.id" @click="toggleWrong(w)">
            {{ w.mastered ? '已掌握' : '标记已掌握' }}
          </button>
        </div>
      </div>
      <div v-if="!wrongItems.length" class="small muted" style="margin-top: 8px">
        {{ wrongLoading ? '正在加载错题本…' : '还没有错题，完成课后测评或交作业后会自动记录' }}
      </div>
    </div>

    <h2 class="m-sec">消息通知</h2>
    <!-- 家长自助绑定企微：绑定后提醒触达降级链才能走到企微客服消息 -->
    <div class="m-card">
      <div class="row">
        <div>
          <b style="font-size: 14px">微信消息通知</b>
          <div class="small muted">绑定后上课提醒、课后反馈会通过企微消息发送给你</div>
        </div>
        <span class="spacer"></span>
        <span class="tag" :class="bindStatus.bound ? 'tag-jade' : 'tag-amber'">
          {{ bindLoading ? '读取中…' : (bindStatus.bound ? '已绑定' : '未绑定') }}
        </span>
      </div>

      <template v-if="bindStatus.bound">
        <div class="bind-meta small muted">
          <span v-if="bindStatus.boundAt">绑定时间：{{ bindTime(bindStatus.boundAt) }}</span>
          <span v-if="bindStatus.nickname">微信昵称：{{ bindStatus.nickname }}</span>
        </div>
      </template>
      <template v-else>
        <div v-if="bindStatus.message" class="small muted bind-tip">{{ bindStatus.message }}</div>
        <div v-if="bindOpen && bindStatus.qrAvailable" class="bind-qr">
          <img v-if="!qrBroken" :src="qrSrc" alt="校区客服二维码" @error="qrBroken = true" />
          <div v-else class="small muted">二维码加载失败，请点下方按钮打开客服链接</div>
          <a class="btn btn-sm btn-pine" :href="bindStatus.kfLink" target="_blank" rel="noopener">打开客服链接</a>
        </div>
        <div class="row bind-actions">
          <button class="btn btn-sm btn-pine" :disabled="!bindStatus.qrAvailable" @click="toggleBindQr">
            {{ bindOpen ? '收起二维码' : '扫码添加客服' }}
          </button>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="bindRefreshing" @click="refreshBind">
            {{ bindRefreshing ? '检查中…' : '我已添加，刷新状态' }}
          </button>
        </div>
      </template>
    </div>

    <h2 class="m-sec">账号与安全</h2>
    <div class="acc-actions">
      <button class="acc-item" @click="pwdOpen = !pwdOpen">
        <Icon name="user" :size="17" />
        <div><b>修改密码</b><span>修改后请用新密码重新登录</span></div>
        <Icon name="arrow" :size="15" />
      </button>
      <router-link to="/account/bind" class="acc-item">
        <Icon name="user" :size="17" />
        <div><b>账号绑定</b><span>绑定微信后可微信登录，也可解绑</span></div>
        <Icon name="arrow" :size="15" />
      </router-link>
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

    <div class="acc-tip small muted">忘记密码请联系校区老师重置。</div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../../api'
import { parentBindApi } from '../../../api/parentBind'
import { pointsApi } from '../../../api/points'
import { wrongbookApi } from '../../../api/wrongbook'
import { printWrongbook, printWrongItem } from '../../../utils/wrongbookPrint'
import { useAuthStore } from '../../../stores/auth'
import Icon from '../../../components/Icon.vue'
import Toast from '../../../components/Toast.vue'

const auth = useAuthStore()
const router = useRouter()

const pwdOpen = ref(false)
const saving = ref(false)
const toast = ref('')
const pwdForm = reactive({ oldPassword: '', newPassword: '', confirm: '' })
const child = ref(null)
const children = ref([])
const childLoading = ref(false)
const childError = ref('')

// 微信消息通知：绑定状态读后端同一份企微绑定数据（edu_student.wecom_external_user_id）
const bindStatus = ref({ bound: false, boundAt: null, nickname: '', qrAvailable: false, kfLink: '', message: '' })
const bindLoading = ref(false)
const bindRefreshing = ref(false)
const bindOpen = ref(false)
const qrBroken = ref(false)
const qrSrc = computed(() => (bindStatus.value.kfLink
  ? `https://api.qrserver.com/v1/create-qr-code/?size=200x200&data=${encodeURIComponent(bindStatus.value.kfLink)}`
  : ''))
const bindTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '')

const ROLE_NAMES = { BOSS: '校长', SALES: '招生顾问', TEACHER: '老师', PARENT: '家长', PLATFORM_ADMIN: '平台管理员' }
const roleName = computed(() => ROLE_NAMES[auth.user?.role] || '家长')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

// 我的积分：余额、最近明细与可兑换礼品（后端只返回自己孩子）
const points = ref(null)
const pointsLoading = ref(false)
const redeemingId = ref(null)

const loadPoints = async () => {
  pointsLoading.value = true
  try {
    points.value = await pointsApi.parentSummary()
  } catch (e) {
    points.value = null
  } finally {
    pointsLoading.value = false
  }
}

const redeem = async (goods) => {
  if (!window.confirm(`确认用 ${goods.points} 积分兑换「${goods.name}」？`)) return
  redeemingId.value = goods.id
  try {
    const result = await pointsApi.parentRedeem(goods.id)
    notify(`兑换成功，剩余积分 ${result.balance} 分${result.lessonGranted ? '，已赠送 1 节课时' : ''}`)
    await loadPoints()
  } catch (e) {
    notify(e.message)
  } finally {
    redeemingId.value = null
  }
}

// 错题本：后端只返回自己孩子的错题，汇总 + 最近 10 条，可标记已掌握
const wrongbook = ref(null)
const wrongLoading = ref(false)
const wrongSavingId = ref(null)
const wrongItems = computed(() => (wrongbook.value?.items || []).slice(0, 10))

const loadWrongbook = async () => {
  wrongLoading.value = true
  try {
    wrongbook.value = await wrongbookApi.parentList()
  } catch (e) {
    wrongbook.value = null
  } finally {
    wrongLoading.value = false
  }
}

const printWrong = (row) => {
  const opened = printWrongItem(row, child.value?.name || auth.user?.name)
  if (!opened) notify('打印窗口被浏览器拦截，请允许弹出窗口后重试')
}

const printAllWrong = () => {
  // 家长接口最多返回最近 50 条；打印全部即该接口当前返回的全部错题，而不是只打印页面展示的 10 条
  const items = wrongbook.value?.items || []
  if (!items.length) return
  const opened = printWrongbook({
    title: '孩子错题本',
    studentName: child.value?.name || wrongbook.value?.studentName || auth.user?.name,
    items
  })
  if (!opened) notify('打印窗口被浏览器拦截，请允许弹出窗口后重试')
}

const toggleWrong = async (row) => {
  if (!row?.id || wrongSavingId.value) return
  wrongSavingId.value = row.id
  try {
    await wrongbookApi.parentSetMastered(row.id, !row.mastered)
    notify(row.mastered ? '已标记为未掌握' : '已标记为已掌握')
    await loadWrongbook()
  } catch (e) {
    notify(e.message)
  } finally {
    wrongSavingId.value = null
  }
}

// 与 MobileLayout 原来的实现一致，仍走 /api/parent/child，不新增接口
const loadChild = async () => {
  childLoading.value = true
  childError.value = ''
  try {
    const [info, list] = await Promise.all([api.parentChild(), api.parentChildren()])
    child.value = info
    children.value = list || []
  } catch (e) {
    childError.value = e.message
  } finally {
    childLoading.value = false
  }
}

// 切换孩子后重新拉当前孩子信息与积分 / 错题，页面不要停留在上一个孩子
const switchChild = async (item) => {
  if (item.active) return
  try {
    await api.switchParentChild(item.id)
    child.value = await api.parentChild()
    children.value = children.value.map((c) => ({ ...c, active: c.id === item.id }))
    notify(`已切换到 ${item.name}`)
    loadPoints()
    loadWrongbook()
  } catch (e) {
    notify(e.message)
  }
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
  router.replace('/login')
}

const loadBindStatus = async () => {
  bindLoading.value = true
  try {
    bindStatus.value = (await parentBindApi.status()) || bindStatus.value
  } catch (e) {
    bindStatus.value = { ...bindStatus.value, message: e.message }
  } finally {
    bindLoading.value = false
  }
}

const toggleBindQr = () => {
  qrBroken.value = false
  bindOpen.value = !bindOpen.value
}

// 家长确认已添加客服后，由后端检查是否已有对应企微会话，命中则写绑定
const refreshBind = async () => {
  bindRefreshing.value = true
  try {
    const result = await parentBindApi.refresh()
    bindStatus.value = result || bindStatus.value
    if (result?.bound) {
      bindOpen.value = false
      notify('绑定成功，微信消息通知已开启')
    } else {
      notify('还没检测到已添加的客服，请先扫码添加后再刷新')
    }
  } catch (e) {
    notify(e.message)
  } finally {
    bindRefreshing.value = false
  }
}

onMounted(() => {
  loadChild()
  loadBindStatus()
  loadPoints()
  loadWrongbook()
})
</script>

<style scoped>
.me-head { display: flex; align-items: center; gap: 10px; margin: 0 0 12px; padding: 0 2px; }
.child-switch { display: flex; flex-direction: column; gap: 8px; }
.child-chip { display: flex; flex-direction: column; align-items: flex-start; gap: 2px; min-height: 52px; padding: 9px 12px; border-radius: var(--r-sm); border: 1px solid var(--line); background: var(--card); text-align: left; }
.child-chip b { font-size: 13.5px; color: var(--ink); }
.child-chip span { font-size: 11px; color: var(--ink-3); }
.child-chip.on { border-color: var(--pine); background: var(--jade-soft); }
.child-chip.on b { color: var(--pine-deep); }
.me-head-main { min-width: 0; }
.me-brand { font-size: 10.5px; color: var(--ink-3); letter-spacing: .5px; }
.me-title { font-family: var(--kai); font-size: 21px; font-weight: 400; color: var(--pine-deep); letter-spacing: 1px; margin: 2px 0 0; }
.me-name { font-size: 18px; }
.me-line { margin-top: 10px; }
.acc-actions { display: flex; flex-direction: column; gap: 8px; margin-top: 10px; }
.acc-item { display: flex; align-items: center; gap: 11px; width: 100%; text-align: left; background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 11px 13px; color: var(--pine-deep); text-decoration: none; font-family: inherit; font-size: inherit; cursor: pointer; }
.acc-item div { flex: 1; min-width: 0; }
.acc-item b { display: block; font-size: 13.5px; color: var(--ink); }
.acc-item span { display: block; font-size: 11px; color: var(--ink-3); margin-top: 1px; }
.acc-item.danger { color: var(--cinnabar); border-color: var(--warn-border); background: #FFF8F5; }
.acc-item.danger b { color: var(--cinnabar); }
.acc-tip { margin-top: 14px; text-align: center; }
.acc-pwd { margin-top: 14px; padding: 14px; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); }
.bind-meta { display: flex; flex-direction: column; gap: 2px; margin-top: 8px; }
.bind-tip { margin-top: 8px; }
.bind-qr { display: flex; flex-direction: column; align-items: center; gap: 8px; margin-top: 10px; padding: 12px; background: #fff; border: 1px dashed var(--line); border-radius: 12px; }
.bind-qr img { width: 168px; height: 168px; }
.bind-actions { margin-top: 10px; }
.points-balance { font-size: 18px; color: var(--pine-deep); }
.points-logs { margin-top: 8px; }
.points-row { display: flex; align-items: center; gap: 8px; padding: 6px 0; border-bottom: 1px dashed var(--line); }
.points-row:last-child { border-bottom: none; }
.points-row .tag { max-width: 62%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.points-row .plus { color: var(--jade); }
.points-row .minus { color: var(--cinnabar); }
.goods-row { display: flex; align-items: center; gap: 8px; padding: 8px 0; border-top: 1px dashed var(--line); }
.goods-main { min-width: 0; }
.goods-main b { display: block; font-size: 13.5px; color: var(--ink); }
.goods-main span { display: block; font-size: 11px; }
.wrong-points { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 8px; }
.wrong-row { display: flex; align-items: center; gap: 8px; padding: 8px 0; border-top: 1px dashed var(--line); }
.wrong-main { flex: 1; min-width: 0; }
.wrong-main b { display: block; font-size: 13px; color: var(--ink); word-break: break-word; }
.wrong-main span { display: block; font-size: 11px; }
.wrong-actions { display: flex; flex: none; flex-direction: column; gap: 5px; }
.wrong-actions .btn { min-height: 32px; padding: 0 9px; white-space: nowrap; }
@media (max-width: 380px) {
  .wrong-row { align-items: flex-start; flex-wrap: wrap; }
  .wrong-actions { flex-direction: row; width: 100%; justify-content: flex-end; }
}
</style>
