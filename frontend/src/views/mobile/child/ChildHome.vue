<template>
  <div class="m-page">
    <div v-if="child" class="m-card child-card">
      <div class="row">
        <div class="avatar lg" :style="{ background: child.avatarColor || 'var(--pine)' }">{{ child.name.slice(0, 1) }}</div>
        <div>
          <b style="font-size: 18px">{{ child.name }}</b>
          <div class="small muted">{{ child.className || '未分班' }} · {{ child.teacherName || '待分配老师' }}</div>
          <div class="small muted">{{ child.orgName }}</div>
        </div>
      </div>
      <div class="stats">
        <div><b class="mono">{{ child.remainingLessons }}</b><span>剩余课时</span></div>
        <div><b class="mono">{{ child.continueSignDays }}</b><span>连续打卡</span></div>
        <div><b class="mono">{{ child.enrollEndDate || '—' }}</b><span>课时到期</span></div>
      </div>
    </div>
    <div v-else class="empty">正在加载孩子信息…</div>

    <!-- 下一节课：取课表接口里最近一节未上的课，上课提醒直接并入本卡 -->
    <div class="m-card next-card">
      <template v-if="nextLesson">
        <div class="row">
          <b style="font-size: 14px">下一节课</b>
          <span class="spacer"></span>
          <span class="small muted">{{ nextLesson.dateLabel }}</span>
        </div>
        <div class="next-main">
          <b class="mono next-time">{{ nextLesson.startTime }}-{{ nextLesson.endTime }}</b>
          <span class="next-cls">{{ nextLesson.className || '待分班' }}</span>
        </div>
        <div class="small muted next-meta">{{ nextLesson.teacherName || '老师待定' }}</div>
        <div class="row" style="margin-top: 10px">
          <router-link to="/m/child/schedule" class="btn btn-sm btn-primary">请假</router-link>
          <span class="spacer"></span>
          <router-link to="/m/child/schedule" class="btn btn-sm btn-ghost">查看课表</router-link>
        </div>
      </template>
      <template v-else>
        <div class="row">
          <b style="font-size: 14px">下一节课</b>
          <span class="spacer"></span>
          <router-link to="/m/child/schedule" class="small muted">查看课表</router-link>
        </div>
        <div class="small muted" style="margin-top: 6px">
          {{ scheduleLoaded ? '近期没有排课，老师排课后会显示在这里' : '正在加载课表…' }}
        </div>
      </template>

      <!-- 上课提醒直接按「下一节课」生成，保证日期、时间、班级与课程内容一致 -->
      <div v-if="nextLesson && nextLessonReminder" class="notice-row">
        <b class="small">上课提醒 · {{ nextLesson.dateLabel }}</b>
        <span class="small muted">{{ nextLessonReminder }}</span>
      </div>
      <div v-else-if="scheduleLoaded && !nextLesson" class="notice-row">
        <span class="small muted">暂无下一节课提醒，老师排课后会自动生成</span>
      </div>
    </div>

    <!-- 待支付订单 + 合同发票入口：家长自助缴费，缴清后课时自动到账 -->
    <div class="m-card pay-card">
      <div class="row">
        <b style="font-size: 14px">待支付订单</b>
        <span class="spacer"></span>
        <span class="small muted">{{ pendingOrders.length ? pendingOrders.length + ' 笔待缴' : '暂无待缴' }}</span>
      </div>
      <div v-for="o in pendingOrders" :key="o.id" class="pay-row">
        <div class="pay-meta">
          <b class="small">{{ o.courseName || '课程费用' }}</b>
          <span class="small muted">{{ o.lessons }} 课时 · 单号 {{ o.orderNo }}</span>
        </div>
        <div class="pay-right">
          <b class="mono pay-amount">¥{{ o.unpaid }}</b>
          <button class="btn btn-sm btn-primary" @click="openPay(o)">去支付</button>
        </div>
      </div>
      <div v-if="!pendingOrders.length" class="small muted" style="margin-top: 6px">
        当前没有待支付账单，缴清后课时会自动到账
      </div>
      <div class="pay-links">
        <button class="link-btn" @click="openContractList">
          电子合同<b v-if="contracts.length">（{{ contracts.length }}）</b>
        </button>
        <button class="link-btn" @click="openInvoiceList">
          电子发票<b v-if="invoices.length">（{{ invoices.length }}）</b>
        </button>
      </div>
    </div>

    <!-- 首屏只保留 6 个主入口，其余收进「更多」 -->
    <div class="quick-grid">
      <router-link v-for="item in primaryEntries" :key="item.to" :to="item.to" class="quick-item">
        <Icon :name="item.icon" :size="20" />
        <b>{{ item.title }}</b>
        <span>{{ item.desc }}</span>
      </router-link>
      <button class="quick-item more-item" @click="moreOpen = !moreOpen">
        <Icon name="arrow" :size="20" />
        <b>{{ moreOpen ? '收起' : '更多' }}</b>
        <span>{{ moreOpen ? '收起扩展入口' : '课程 / 测评 / 成长 / 消息' }}</span>
      </button>
    </div>
    <div v-if="moreOpen" class="quick-grid more-grid">
      <router-link v-for="item in extraEntries" :key="item.to" :to="item.to" class="quick-item">
        <Icon :name="item.icon" :size="20" />
        <b>{{ item.title }}</b>
        <span>{{ item.desc }}</span>
      </router-link>
    </div>

    <h2 class="m-sec">最近打卡点评</h2>
    <div class="m-list">
      <div v-for="c in confirmedCheckins" :key="c.id" class="m-row" style="align-items: flex-start">
        <div class="score" :class="scoreTone(c.score)">{{ c.score == null ? '--' : c.score }}</div>
        <div class="meta">
          <b>{{ c.checkinDate }}</b>
          <span style="white-space: pre-wrap">{{ c.teacherComment || c.aiComment || '老师确认后可见' }}</span>
          <span class="small muted">老师已确认</span>
        </div>
      </div>
      <div v-if="pendingCheckinCount" class="pending-checkin-note">
        还有 <b>{{ pendingCheckinCount }}</b> 条打卡点评等老师确认
      </div>
      <div v-if="!confirmedCheckins.length && !pendingCheckinCount" class="empty">还没有打卡记录，去录一段吧</div>
    </div>

    <div class="row" style="margin-top: 16px">
      <h2 class="m-sec" style="margin: 0">老师课后反馈</h2>
      <span class="spacer"></span>
      <router-link to="/m/child/feedback" class="small muted">查看全部 →</router-link>
    </div>
    <div class="m-list" style="margin-top: 8px">
      <div v-for="f in child?.feedbacks || []" :key="f.id" class="m-row" style="align-items: flex-start">
        <div class="meta">
          <b>{{ f.feedbackDate }}</b>
          <p class="feedback-text" :class="{ clamped: isLongFeedback(f) && !expandedFeedbackIds.includes(f.id) }">{{ f.draftLong || f.draftShort }}</p>
          <button v-if="isLongFeedback(f)" type="button" class="link-btn"
                  @click="toggleFeedback(f.id)">
            {{ expandedFeedbackIds.includes(f.id) ? '收起' : '展开全文' }}
          </button>
        </div>
      </div>
      <div v-if="!child?.feedbacks?.length" class="empty">暂无课后反馈</div>
    </div>

    <!-- 支付方式：微信 / 支付宝按配置显示，未配置时提示线下收款；模拟支付仅演示用 -->
    <Drawer :open="payOpen" mobile title="选择支付方式" @close="closePay">
      <div v-if="payTarget" class="stack">
        <div class="info-line">
          {{ payTarget.courseName || '课程费用' }} · 单号 {{ payTarget.orderNo }}<br />
          待缴金额 <b class="mono">¥{{ payTarget.unpaid }}</b>
        </div>
        <button v-for="c in payChannels" :key="c.value" class="pay-channel"
                :disabled="c.disabled || paying" @click="chooseChannel(c.value)">
          <b>{{ c.label }}</b>
          <span class="small muted">{{ c.desc }}</span>
        </button>
        <div class="small muted">{{ channels.hint }}</div>
        <div v-if="payResult" class="pay-result">
          <template v-if="payResult.payType === 'NATIVE' && payResult.qrImage">
            <img :src="payResult.qrImage" alt="支付二维码" class="pay-qr" />
            <div class="small muted">{{ payResult.tip }}</div>
          </template>
          <template v-else-if="payResult.h5Url">
            <a class="btn btn-primary" :href="payResult.h5Url" target="_blank" rel="noopener">打开支付页面</a>
            <div class="small muted">{{ payResult.tip }}</div>
          </template>
          <div v-else class="small muted">{{ payResult.tip }}</div>
          <button v-if="payResult.status === 'PENDING' && payResult.payType !== 'OFFLINE'"
                  class="btn btn-sm" :disabled="paying" @click="refreshPayResult">我已支付，刷新状态</button>
        </div>
      </div>
    </Drawer>

    <!-- 我的电子合同 -->
    <Drawer :open="contractOpen" mobile title="我的电子合同" @close="contractOpen = false">
      <div class="stack">
        <div v-for="c in contracts" :key="c.id" class="doc-row">
          <div class="doc-meta">
            <b class="small">{{ c.title }}</b>
            <span class="small muted">
              {{ c.contractNo || '--' }} · {{ c.statusLabel }}
              <template v-if="c.signedAt"> · 签署 {{ (c.signedAt || '').replace('T', ' ').slice(0, 10) }}</template>
            </span>
          </div>
          <button class="btn btn-sm" @click="viewContract(c)">查看</button>
        </div>
        <div v-if="!contracts.length" class="small muted">
          校区在收费单里生成合同后会出现在这里，签署以后可以随时查看
        </div>
      </div>
    </Drawer>

    <Drawer :open="contractDetailOpen" mobile :title="contractDetail?.title || '电子合同'"
            @close="contractDetailOpen = false">
      <div v-if="contractDetail" class="stack">
        <div class="contract-body" v-html="contractDetail.contentHtml"></div>
        <div class="small muted">
          签署人：{{ contractDetail.signedBy || '未签署' }}
          <span v-if="contractDetail.signedAt"> · {{ contractDetail.signedAt }}</span>
        </div>
        <div class="row">
          <button class="btn btn-sm" @click="printContract(contractDetail)">打印 / 存为 PDF</button>
          <span class="spacer"></span>
          <button v-if="contractDetail.status === 'PENDING_SIGN' || contractDetail.status === 'UNSIGNED'" class="btn btn-sm btn-primary"
                  :disabled="signing" @click="signContract(contractDetail)">
            {{ signing ? '签署中…' : '我已阅读并签署' }}
          </button>
        </div>
      </div>
    </Drawer>

    <!-- 我的电子发票 -->
    <Drawer :open="invoiceOpen" mobile title="我的电子发票" @close="invoiceOpen = false">
      <div class="stack">
        <div v-for="i in invoices" :key="i.id" class="doc-row">
          <div class="doc-meta">
            <b class="small">{{ i.title }}</b>
            <span class="small muted">
              ¥{{ i.amount }} · {{ i.statusLabel }}
              <template v-if="i.invoiceNo"> · 发票号 {{ i.invoiceNo }}</template>
            </span>
            <span v-if="i.remark" class="small muted">{{ i.remark }}</span>
          </div>
          <a v-if="i.pdfUrl" class="btn btn-sm" :href="api.fileUrl(i.pdfUrl)" target="_blank" rel="noopener">查看</a>
        </div>
        <div class="small muted" v-if="!paidOrders.length">缴清账单后才能申请发票</div>
        <template v-else>
          <div class="field">
            <label>选择已缴费账单</label>
            <select v-model="invoiceForm.orderId" class="select" @change="fillInvoiceAmount">
              <option :value="null">选择账单</option>
              <option v-for="o in paidOrders" :key="o.id" :value="o.id">
                {{ o.courseName || '课程费用' }} · 已缴 ¥{{ o.paid }}
              </option>
            </select>
          </div>
          <div class="field-row">
            <div class="field"><label>发票抬头</label><input v-model="invoiceForm.title" class="input" placeholder="家长姓名或单位名称" /></div>
            <div class="field"><label>税号</label><input v-model="invoiceForm.taxNo" class="input" placeholder="单位报销时填写" /></div>
          </div>
          <div class="field">
            <label>开票金额</label>
            <input v-model.number="invoiceForm.amount" type="number" min="0" class="input" />
          </div>
          <div class="field"><label>备注</label><input v-model="invoiceForm.remark" class="input" placeholder="如 电子普通发票" /></div>
          <button class="btn btn-primary" :disabled="applying || !invoiceForm.orderId" @click="applyInvoice">
            {{ applying ? '提交中…' : '提交开票申请' }}
          </button>
        </template>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../../api'
import { paymentApi } from '../../../api/payment'
import { contractApi, invoiceApi, printHtmlDocument } from '../../../api/contract'
import Drawer from '../../../components/Drawer.vue'
import Icon from '../../../components/Icon.vue'
import Toast from '../../../components/Toast.vue'

// 6 个高频主入口；课程、测评、成长、消息收进「更多」
const primaryEntries = [
  { to: '/m/child/checkin', icon: 'mic', title: '打卡', desc: '跟读 / 听写 / 问答' },
  { to: '/m/child/schedule', icon: 'clock', title: '课表', desc: '上课安排与请假' },
  { to: '/m/child/homework', icon: 'image', title: '作业', desc: '拍照交给 AI 批改' },
  { to: '/m/child/feedback', icon: 'feedback', title: '反馈', desc: '每节课学习反馈' },
  { to: '/m/child/album', icon: 'image', title: '相册', desc: '照片与课堂视频' },
  { to: '/m/child/orders', icon: 'wallet', title: '课时与账单', desc: '剩余课时 / 账单记录' }
]
const extraEntries = [
  { to: '/m/child/courses', icon: 'book', title: '图文课程', desc: '老师推送的教材课' },
  { to: '/m/child/assessments', icon: 'check', title: '课后测评', desc: '老师布置 · 完成看报告' },
  { to: '/m/child/growth', icon: 'growth', title: '成长档案', desc: '能力维度与趋势' },
  { to: '/m/child/notices', icon: 'bell', title: '消息中心', desc: '上课提醒与通知' }
]

const child = ref(null)
const schedule = ref({ days: [] })
const scheduleLoaded = ref(false)
const moreOpen = ref(false)
const toast = ref('')
const expandedFeedbackIds = ref([])

// 最近打卡点评只展示老师已确认的记录；待确认的合并为一行提示，避免把 AI 草稿分当成最终成绩
const confirmedCheckins = computed(() => (child.value?.checkins || [])
  .filter((c) => c.commentStatus === 'CONFIRMED'))
const pendingCheckinCount = computed(() => (child.value?.checkins || [])
  .filter((c) => c.commentStatus !== 'CONFIRMED').length)

// 长反馈折叠 4 行，避免列表被撑得很长，同时保留展开全文与查看全部入口
const isLongFeedback = (f) => String(f?.draftLong || f?.draftShort || '').length > 80
const toggleFeedback = (id) => {
  expandedFeedbackIds.value = expandedFeedbackIds.value.includes(id)
    ? expandedFeedbackIds.value.filter((item) => item !== id)
    : [...expandedFeedbackIds.value, id]
}

// 待支付订单、支付渠道与合同 / 发票：家长自助缴费与查看凭证
const orderData = ref({ items: [] })
const channels = ref({ wechat: false, alipay: false, offline: true, mockEnabled: false, hint: '' })
const contracts = ref([])
const invoices = ref([])
const payOpen = ref(false)
const payTarget = ref(null)
const payResult = ref(null)
const paying = ref(false)
const contractOpen = ref(false)
const contractDetailOpen = ref(false)
const contractDetail = ref(null)
const signing = ref(false)
const invoiceOpen = ref(false)
const applying = ref(false)
const invoiceForm = reactive({ orderId: null, title: '', taxNo: '', amount: 0, remark: '' })

const pendingOrders = computed(() => (orderData.value.items || [])
  .filter((o) => Number(o.unpaid) > 0 && !['CANCELLED', 'REFUNDED'].includes(o.status)))
const paidOrders = computed(() => (orderData.value.items || [])
  .filter((o) => Number(o.paid) > 0 && !['CANCELLED', 'REFUNDED'].includes(o.status)))
// 没配置的渠道直接禁用并说明原因，避免家长点了才报错
const payChannels = computed(() => [
  { value: 'WECHAT', label: '微信支付', desc: channels.value.wechat ? '扫码或跳转微信完成支付' : '校区还未开通微信支付',
    disabled: !channels.value.wechat },
  { value: 'ALIPAY', label: '支付宝', desc: channels.value.alipay ? '扫码或跳转支付宝完成支付' : '校区还未开通支付宝',
    disabled: !channels.value.alipay },
  { value: 'OFFLINE', label: '线下收款', desc: '到校区前台缴费，老师收款后课时到账', disabled: false }
])

const scoreTone = (score) => (score == null ? 'none' : score >= 85 ? 'good' : score >= 70 ? 'mid' : 'low')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

// 支付与凭证数据：独立加载，任一接口失败不影响首页其它内容
const loadPayData = async () => {
  try {
    orderData.value = (await api.parentOrders()) || { items: [] }
  } catch (e) { /* 账单加载失败不打断首页 */ }
  try {
    channels.value = await paymentApi.channels()
  } catch (e) { /* 渠道未配置时后端会给出提示 */ }
  try {
    contracts.value = await contractApi.parentContracts()
  } catch (e) { /* ignore */ }
  try {
    invoices.value = await invoiceApi.parentInvoices()
  } catch (e) { /* ignore */ }
}

// 支付成功后刷新账单与课时：课时由后端在收清时自动发放
const reloadAfterPay = async () => {
  await loadPayData()
  try {
    child.value = await api.parentChild()
  } catch (e) { /* ignore */ }
}

const openPay = (order) => {
  payTarget.value = order
  payResult.value = null
  payOpen.value = true
}

const closePay = () => {
  payOpen.value = false
  payTarget.value = null
  payResult.value = null
}

const chooseChannel = async (channel) => {
  if (!payTarget.value) return
  paying.value = true
  try {
    payResult.value = await paymentApi.create({
      orderId: payTarget.value.id, channel, clientType: 'H5'
    })
    if (channel === 'OFFLINE') {
      notify('已登记线下缴费，请到校区前台缴费')
    }
  } catch (e) {
    notify(e.message)
  } finally {
    paying.value = false
  }
}

// 扫码 / 跳转支付后手动刷新：查到已支付就关掉弹层并刷新账单
const refreshPayResult = async () => {
  if (!payResult.value?.outTradeNo) return
  paying.value = true
  try {
    const result = await paymentApi.query(payResult.value.outTradeNo)
    payResult.value = { ...payResult.value, status: result.status }
    if (result.status === 'PAID') {
      notify('支付成功，课时已发放')
      closePay()
      await reloadAfterPay()
    } else {
      notify('还没有收到支付结果，请稍后再刷新')
    }
  } catch (e) {
    notify(e.message)
  } finally {
    paying.value = false
  }
}

const openContractList = () => {
  contractOpen.value = true
}

const viewContract = async (contract) => {
  try {
    contractDetail.value = await contractApi.detail(contract.id)
    contractDetailOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

const signContract = async (contract) => {
  signing.value = true
  try {
    contractDetail.value = await contractApi.sign(contract.id, { signerName: child.value?.parentName })
    contracts.value = await contractApi.parentContracts()
    notify('合同已签署')
  } catch (e) {
    notify(e.message)
  } finally {
    signing.value = false
  }
}

const printContract = (contract) => {
  try {
    printHtmlDocument(contract.contentHtml, contract.title)
  } catch (e) {
    notify(e.message)
  }
}

const openInvoiceList = () => {
  invoiceForm.orderId = null
  invoiceForm.title = child.value?.parentName || ''
  invoiceForm.taxNo = ''
  invoiceForm.amount = 0
  invoiceForm.remark = ''
  invoiceOpen.value = true
}

// 选账单后默认按实收金额开票，家长可以改小（不能超过实收）
const fillInvoiceAmount = () => {
  const order = paidOrders.value.find((o) => o.id === invoiceForm.orderId)
  invoiceForm.amount = order ? Number(order.paid) : 0
}

const applyInvoice = async () => {
  applying.value = true
  try {
    await invoiceApi.apply({ ...invoiceForm, amount: Number(invoiceForm.amount) || 0 })
    invoices.value = await invoiceApi.parentInvoices()
    notify('开票申请已提交，等待校区开具')
  } catch (e) {
    notify(e.message)
  } finally {
    applying.value = false
  }
}

const formatDate = (d) => {
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return d.getFullYear() + '-' + m + '-' + day
}
const weekLabel = (date) => {
  const d = new Date(`${date}T00:00:00`)
  return ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][d.getDay()] || ''
}
const dayLabel = (date) => {
  const today = formatDate(new Date())
  const prefix = date === today ? '今天' : ''
  return `${prefix || String(date).slice(5)} ${weekLabel(date)}`.trim()
}

// 课表按日期升序返回，取第一条日期不早于今天且未上/未取消的课次
const nextLesson = computed(() => {
  const today = formatDate(new Date())
  for (const day of schedule.value.days || []) {
    if (!day.date || day.date < today) continue
    for (const lesson of day.lessons || []) {
      if (lesson.status === 'FINISHED' || lesson.status === 'CANCELED') continue
      return {
        ...lesson,
        date: day.date,
        dateLabel: dayLabel(day.date),
        teacherName: child.value?.teacherName || ''
      }
    }
  }
  return null
})

// 上课提醒按「下一节课」实时生成，保证与卡片上的日期、时间、班级、课程内容完全一致
const nextLessonReminder = computed(() => {
  const lesson = nextLesson.value
  if (!lesson || !child.value) return ''
  const content = [lesson.courseName, lesson.unitName].filter(Boolean).join(' · ') || '课程学习'
  return `【上课提醒】${child.value.name}家长您好，${lesson.dateLabel} ${lesson.startTime}-${lesson.endTime} 在${lesson.className || '本班'}上《${content}》，任课老师：${lesson.teacherName || '待定'}。请提前到校，如需请假请在课表中申请。`
})

onMounted(async () => {
  // 课表独立加载，失败不影响孩子信息和提醒展示
  api.parentSchedule()
    .then((data) => { schedule.value = data || { days: [] } })
    .catch(() => { schedule.value = { days: [] } })
    .finally(() => { scheduleLoaded.value = true })
  loadPayData()
  try {
    child.value = await api.parentChild()
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
.child-card { margin-top: 4px; }
.stats { display: grid; grid-template-columns: repeat(3, 1fr); text-align: center; margin-top: 14px; border-top: 1px dashed var(--line); padding-top: 12px; }
.stats b { display: block; font-size: 19px; color: var(--pine-deep); }
.stats span { font-size: 10.5px; color: var(--ink-3); }
/* 下一节课卡：首屏信息，放在孩子卡正下方 */
.next-card { margin-top: 10px; }
.next-main { display: flex; align-items: baseline; gap: 8px; margin-top: 8px; }
.next-time { font-size: 17px; color: var(--pine-deep); }
.next-cls { font-size: 13px; color: var(--ink); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.next-meta { margin-top: 3px; }
.quick-grid { display: grid; grid-template-columns: repeat(2, 1fr); gap: 8px; margin-top: 12px; }
.more-grid { margin-top: 8px; }
.quick-item { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 12px 10px; display: flex; flex-direction: column; gap: 3px; color: var(--pine); }
.quick-item b { font-size: 14px; color: var(--ink); }
.quick-item span { font-size: 11px; color: var(--ink-3); }
.more-item { font-family: inherit; text-align: left; cursor: pointer; }
.score { width: 42px; height: 42px; border-radius: 50%; display: grid; place-items: center; font-family: var(--num); font-size: 15px; flex: none; }
.score.good { background: var(--jade-soft); color: var(--jade); }
.score.mid { background: var(--amber-soft); color: var(--amber); }
.score.low { background: var(--cinnabar-soft); color: var(--cinnabar); }
.score.none { background: var(--line); color: var(--ink-3); font-size: 13px; }
.notice-row { display: flex; flex-direction: column; gap: 3px; border-top: 1px dashed var(--line); margin-top: 8px; padding-top: 8px; line-height: 1.6; }
/* 提醒正文最多 3 行，避免一条长通知把「下一节课」卡撑得过高 */
.notice-row span { display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; line-clamp: 3; overflow: hidden; }
.pending-checkin-note { padding: 10px 14px; border: 1px dashed var(--line-2); border-radius: var(--r-lg); background: var(--card); font-size: 12px; color: var(--ink-3); }
.pending-checkin-note b { color: var(--ink); }
.feedback-text { margin: 6px 0 0; font-size: 12.5px; line-height: 1.75; white-space: pre-wrap; color: var(--ink-2); }
.feedback-text.clamped { display: -webkit-box; -webkit-line-clamp: 4; -webkit-box-orient: vertical; overflow: hidden; }
.link-btn { background: none; border: none; padding: 0; font: inherit; font-size: 12px; color: var(--pine); cursor: pointer; margin-top: 4px; }
/* 待支付订单卡：一行一笔，右侧金额与去支付按钮 */
.pay-card { margin-top: 10px; }
.pay-row { display: flex; align-items: center; gap: 10px; border-top: 1px dashed var(--line); margin-top: 8px; padding-top: 8px; }
.pay-meta { display: flex; flex-direction: column; gap: 2px; min-width: 0; flex: 1; }
.pay-meta span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.pay-right { display: flex; align-items: center; gap: 8px; flex: none; }
.pay-amount { color: var(--cinnabar); }
.pay-links { display: flex; gap: 10px; border-top: 1px dashed var(--line); margin-top: 10px; padding-top: 10px; }
.link-btn { background: none; border: none; padding: 0; font: inherit; font-size: 12px; color: var(--pine); cursor: pointer; }
/* 支付方式与凭证弹层 */
.pay-channel { display: flex; flex-direction: column; gap: 2px; text-align: left; width: 100%; background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; font: inherit; cursor: pointer; }
.pay-channel:disabled { opacity: .5; cursor: not-allowed; }
.pay-result { display: flex; flex-direction: column; align-items: center; gap: 8px; border-top: 1px dashed var(--line); padding-top: 10px; }
.pay-qr { width: 200px; height: 200px; border: 1px solid var(--line); border-radius: var(--r-sm); background: #fff; }
.doc-row { display: flex; align-items: center; gap: 10px; border-top: 1px dashed var(--line); padding-top: 8px; }
.doc-row:first-child { border-top: none; padding-top: 0; }
.doc-meta { display: flex; flex-direction: column; gap: 2px; flex: 1; min-width: 0; }
/* 合同正文按 HTML 渲染，限制图片与长表格溢出 */
.contract-body { font-size: 12.5px; line-height: 1.9; max-height: 46vh; overflow-y: auto; background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 12px; }
.contract-body :deep(img) { max-width: 100%; }
.contract-body :deep(table) { width: 100%; border-collapse: collapse; }
</style>
