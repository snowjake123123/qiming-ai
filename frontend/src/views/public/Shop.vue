<template>
  <div class="shop-page">
    <div class="shop-shell">
      <div class="shop-brand">
        <div class="shop-logo" aria-hidden="true">启</div>
        <div class="shop-who">
          <h1 class="shop-org-name">{{ info.orgName || '豆豆藤少儿英语' }}</h1>
          <span>报名商城 · 名额实时同步</span>
        </div>
        <span class="spacer"></span>
        <span v-if="info.enrollEnabled === false" class="shop-badge off">报名已暂停</span>
      </div>

      <div v-if="error" class="shop-card shop-error">
        <b>报名页暂时打不开</b>
        <p class="small muted">{{ error }}</p>
        <p class="small muted">请核对链接，或直接联系校区老师报名</p>
      </div>

      <template v-else>
        <div class="shop-card shop-intro">
          <h2 class="shop-sec-title">报名流程</h2>
          <div class="steps">
            <span :class="{ active: !selected.classId && !result }"><i>1</i>选课程与班级</span>
            <span :class="{ active: selected.classId && !result }"><i>2</i>填写孩子信息</span>
            <span :class="{ active: !!result }"><i>3</i>{{ stepThreeText }}</span>
          </div>
          <p class="shop-notice">{{ info.notice }}</p>
        </div>

        <div v-if="!courses.length && !loading" class="shop-card shop-empty">
          <b>暂时没有开放报名的班级</b>
          <p class="small muted">名额已满或课程调整中，请联系校区老师预留名额</p>
        </div>

        <div v-for="course in courses" :key="course.courseId" class="shop-card">
          <div class="course-head">
            <div class="course-title">
              <h2 class="course-name">{{ course.name }}</h2>
              <span class="course-meta">共 {{ course.lessons || 0 }} 课时 · 可选 {{ course.classes.length }} 个班</span>
            </div>
            <span class="course-price">{{ course.priceText }}</span>
          </div>
          <p v-if="course.description" class="course-desc">{{ course.description }}</p>

          <div v-if="course.promotions && course.promotions.length" class="course-promo">
            <span v-for="p in course.promotions" :key="p.id" class="promo-chip">{{ promotionRuleText(p) }}</span>
          </div>

          <div class="class-list">
            <button v-for="clazz in course.classes" :key="clazz.classId" class="class-item"
                    :class="{ on: selected.classId === clazz.classId, full: clazz.full }"
                    :disabled="clazz.full || info.enrollEnabled === false"
                    :aria-pressed="selected.classId === clazz.classId"
                    @click="pick(course, clazz)">
              <b>{{ clazz.name }}<i v-if="selected.classId === clazz.classId" class="picked">已选 · 再点取消</i></b>
              <span>{{ clazz.teacherName }} · {{ clazz.scheduleText || '上课时间待定' }}</span>
              <em>{{ clazz.full ? '已满' : '余 ' + clazz.remaining + ' 位' }}</em>
            </button>
          </div>
        </div>

        <div v-if="selected.classId && !result" ref="formCard" class="shop-card">
          <div class="form-title">
            <h3 class="form-heading">报名 {{ selected.className }}</h3>
            <span class="form-sub">{{ selected.courseName }}</span>
            <span class="spacer"></span>
            <button type="button" class="form-change" @click="clearSelection">更换班级</button>
          </div>

          <div v-if="selected.sessions && selected.sessions.length" class="field">
            <label>选择班期 <i>*</i></label>
            <div class="session-list">
              <button v-for="s in selected.sessions" :key="s.id" class="session-item"
                      :class="{ on: selected.sessionId === s.id, full: s.remaining <= 0 }"
                      :disabled="s.remaining <= 0" @click="pickSession(s)">
                <b>{{ s.name }}</b>
                <span>{{ formatDate(s.startDate) }} ~ {{ formatDate(s.endDate) }}</span>
                <em>{{ s.remaining <= 0 ? '已满' : '余 ' + s.remaining + ' 位' }} · 已报 {{ s.sold }}/{{ s.capacity }}</em>
              </button>
            </div>
          </div>

          <div v-if="seatMapVisible && selected.sessionId" class="field">
            <label>选择座位 <i>*</i><small class="seat-hint">单笔最多 {{ maxPerOrder }} 个 · 锁定 {{ lockMinutes }} 分钟</small></label>
            <div class="seat-legend">
              <span><i class="dot free"></i>可选</span>
              <span><i class="dot locked"></i>锁定中</span>
              <span><i class="dot sold"></i>已售</span>
              <span><i class="dot disabled"></i>不可用</span>
            </div>
            <div class="seat-grid">
              <button v-for="seat in seats" :key="seat.seatNo" class="seat-item"
                      :class="{ on: selected.seatNos.includes(seat.seatNo), sold: seat.status === 'SOLD',
                                locked: seat.status === 'LOCKED', disabled: seat.status === 'DISABLED' }"
                      :disabled="seat.status !== 'FREE'" @click="toggleSeat(seat)">
                {{ seat.seatNo }}
              </button>
            </div>
            <p class="small muted">
              当前班期余位 {{ currentSession.remaining }} 个；提交后座位为您保留 {{ lockMinutes }} 分钟，超时自动释放
            </p>
          </div>

          <div class="field">
            <label>孩子姓名 <i>*</i></label>
            <input v-model.trim="form.childName" class="shop-input" maxlength="20" placeholder="请填写孩子姓名" />
          </div>
          <div class="field-row">
            <div class="field">
              <label>家长姓名</label>
              <input v-model.trim="form.parentName" class="shop-input" maxlength="20" placeholder="选填" />
            </div>
            <div class="field">
              <label>手机号 <i>*</i></label>
              <input v-model.trim="form.phone" class="shop-input" type="tel" maxlength="11"
                     placeholder="用于老师联系您" />
            </div>
          </div>

          <div v-if="selected.promotions && selected.promotions.length" class="field">
            <label>优惠方案</label>
            <select v-model="form.promotionId" class="shop-input">
              <option :value="null">自动使用最优优惠</option>
              <option v-for="p in selected.promotions" :key="p.id" :value="p.id">{{ promotionRuleText(p) }}</option>
            </select>
          </div>

          <div v-if="payable > 0" class="field">
            <label>支付方式</label>
            <div class="pay-list">
              <button v-for="option in payOptions" :key="option.value" class="pay-item"
                      :class="{ on: channel === option.value }" :disabled="option.disabled"
                      @click="channel = option.value">
                <b>{{ option.label }}</b>
                <span>{{ option.hint }}</span>
              </button>
            </div>
          </div>

          <div class="amount-line">
            <span>应付金额</span>
            <b>{{ payable > 0 ? '￥' + money(payable) : (selected.price == null ? '待校区确认' : '￥0.00') }}</b>
          </div>
          <p v-if="discount > 0" class="small muted">已优惠 ￥{{ money(discount) }}（原价 ￥{{ money(selected.price) }}）</p>

          <button class="shop-btn primary block" :disabled="submitting || info.enrollEnabled === false"
                  @click="submit">
            {{ submitting ? '提交中…' : '确认报名' }}
          </button>
          <p class="shop-privacy">提交即同意校区老师通过电话与您联系；信息仅用于课程报名，不对外公开</p>
        </div>

        <div v-if="result" class="shop-card shop-result">
          <div class="result-icon" :class="{ paid: paid }">{{ paid ? '✓' : '待' }}</div>
          <b>{{ result.duplicate ? '您已经提交过报名' : (paid ? '支付成功，报名完成' : '报名已提交') }}</b>
          <div class="result-order">
            <div><span>订单号</span><b>{{ result.orderNo }}</b></div>
            <div><span>课程 / 班级</span><b>{{ result.courseName }} · {{ result.className || result.sessionName }}</b></div>
            <div v-if="result.sessionName"><span>班期</span><b>{{ result.sessionName }}</b></div>
            <div v-if="result.seats && result.seats.length"><span>座位</span><b>{{ result.seats.join('、') }}</b></div>
            <div><span>应付金额</span><b>{{ '￥' + money(result.payable) }}</b></div>
            <div><span>订单状态</span><b>{{ paid ? '已支付' : result.statusText }}</b></div>
          </div>

          <p v-if="!paid && result.lockExpireAt" class="lock-countdown" :class="{ urgent: lockLeft <= 60 }">
            座位已锁定，剩余 {{ lockText }}，超时未支付将自动释放
          </p>

          <div v-if="qrImage && !paid" class="result-qr">
            <img :src="qrImage" alt="支付二维码" />
            <span>请用微信 / 支付宝扫码完成支付</span>
          </div>
          <a v-if="h5Url && !paid" :href="h5Url" class="shop-btn primary block" style="margin-top: 10px">
            去 {{ result.payment.channel === 'ALIPAY' ? '支付宝' : '微信' }} 支付
          </a>

          <p class="result-tip">{{ result.tip }}</p>
          <p v-if="!paid && result.payable > 0" class="small muted">
            支付完成后本页会自动刷新；也可稍后用订单号 + 手机号后 4 位查询订单状态
          </p>
          <button class="shop-btn block" @click="reset">再报一个班</button>
        </div>

        <div class="shop-foot">遇到问题请直接联系校区老师，名额以实际收银确认为准</div>
      </template>
    </div>

    <div v-if="tipText" class="shop-toast">{{ tipText }}</div>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { shopApi } from '../../api/publicShop'
import { promotionRuleText } from '../../utils/promotion'

const route = useRoute()
const orgCode = computed(() => String(route.params.orgCode || '').trim())
const info = ref({})
const courses = ref([])
const error = ref('')
const loading = ref(false)
const submitting = ref(false)
const channel = ref('OFFLINE')
const result = ref(null)
const paid = ref(false)
const qrImage = ref('')
const h5Url = ref('')
const formCard = ref(null)
const selected = reactive({
  classId: null, className: '', courseName: '', courseId: null,
  price: null, priceText: '', bestPromotionId: null, promotions: [],
  sessions: [], sessionId: null, seatNos: []
})
const form = reactive({ childName: '', parentName: '', phone: '', promotionId: null })
const seatInfo = ref({})
const seats = ref([])
const nowTs = ref(Date.now())
let timer = null
let ticker = null

const money = (value) => Number(value || 0).toFixed(2)
const formatDate = (value) => (value ? String(value).slice(0, 10) : '')

const maxPerOrder = computed(() => Number(info.value.maxPerOrder || 1))
const lockMinutes = computed(() => Number(info.value.lockMinutes || 15))
const seatMapVisible = computed(() => info.value.seatEnabled !== false
  && seatInfo.value.seatMode === 'SEAT' && seats.value.length > 0)
const currentSession = computed(() => seatInfo.value || {})
const lockLeft = computed(() => {
  const expire = result.value?.lockExpireAt ? new Date(String(result.value.lockExpireAt).replace(' ', 'T')).getTime() : 0
  return expire ? Math.max(0, Math.floor((expire - nowTs.value) / 1000)) : 0
})
const lockText = computed(() => {
  const left = lockLeft.value
  const minutes = String(Math.floor(left / 60)).padStart(2, '0')
  const seconds = String(left % 60).padStart(2, '0')
  return `${minutes}:${seconds}`
})

const channels = computed(() => info.value.payChannels || {})

// 支付方式：只展示已配置好的渠道，都没有时只留线下收款
const payOptions = computed(() => {
  const list = []
  if (channels.value.wechat) {
    list.push({ value: 'WECHAT', label: '微信支付', hint: '扫码或跳转微信付款', disabled: false })
  }
  if (channels.value.alipay) {
    list.push({ value: 'ALIPAY', label: '支付宝', hint: '扫码或跳转支付宝付款', disabled: false })
  }
  list.push({ value: 'OFFLINE', label: '线下收款', hint: '到校区前台缴费，老师登记后自动发放课时', disabled: false })
  if (!channels.value.wechat && !channels.value.alipay) {
    list[0].hint = '在线支付暂未开通，可到校缴费或联系老师'
  }
  return list
})

const discount = computed(() => {
  const price = Number(selected.price || 0)
  const chosen = selected.promotions.find((p) => p.id === form.promotionId)
  const auto = selected.promotions.find((p) => p.id === selected.bestPromotionId)
  return Number((chosen || auto)?.discount || 0)
})

const payable = computed(() => {
  if (selected.price == null) return 0
  return Math.max(0, Number(selected.price || 0) - discount.value)
})

// 有价格且至少配置了一个在线渠道才承诺在线支付；否则明确告诉家长「提交后老师联系确认费用」
const stepThreeText = computed(() => {
  const online = channels.value.wechat || channels.value.alipay
  return Number(selected.price || 0) > 0 && online ? '在线支付或到校缴费' : '提交后老师联系确认费用'
})

const pick = (course, clazz) => {
  if (clazz.full) return
  // 再点一次已选班级即取消选择：家长选错班又没有其它合适班级时，需要能回到未选状态
  if (selected.classId === clazz.classId) {
    clearSelection()
    return
  }
  selected.classId = clazz.classId
  selected.className = clazz.name
  selected.courseName = course.name
  selected.courseId = course.courseId
  selected.price = course.price
  selected.priceText = course.priceText
  selected.bestPromotionId = course.bestPromotionId
  selected.promotions = course.promotions || []
  selected.sessions = clazz.sessions || []
  selected.sessionId = null
  selected.seatNos = []
  seatInfo.value = {}
  seats.value = []
  form.promotionId = null
  result.value = null
  paid.value = false
  qrImage.value = ''
  h5Url.value = ''
  // 有班期的班级默认选第一个还有余位的班期，家长不用多点一步
  if (selected.sessions.length) {
    const first = selected.sessions.find((item) => Number(item.remaining) > 0)
    if (first) pickSession(first)
  }
  // 选班后表单在首屏外：自动滚到报名表单，避免家长以为点击没反应
  nextTick(() => {
    formCard.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  })
}

// 选班期：价格以班期为准，座位重新拉取（座位状态随时可能被别人抢走）
const pickSession = async (session) => {
  if (!session || Number(session.remaining) <= 0) return
  selected.sessionId = session.id
  selected.seatNos = []
  if (session.price != null) selected.price = session.price
  await loadSessionSeats()
}

const loadSessionSeats = async () => {
  if (!selected.classId) return
  try {
    const data = await shopApi.sessions(orgCode.value, selected.classId)
    const found = (data?.sessions || []).find((item) => item.id === selected.sessionId)
    seatInfo.value = found || {}
    seats.value = found?.seats || []
  } catch (e) {
    seatInfo.value = {}
    seats.value = []
  }
}

// 选座：最多 maxPerOrder 个，点已选座位取消
const toggleSeat = (seat) => {
  if (seat.status !== 'FREE') return
  const index = selected.seatNos.indexOf(seat.seatNo)
  if (index >= 0) {
    selected.seatNos.splice(index, 1)
    return
  }
  if (selected.seatNos.length >= maxPerOrder.value) {
    selected.seatNos.splice(0, selected.seatNos.length - maxPerOrder.value + 1)
  }
  selected.seatNos.push(seat.seatNo)
}

// 取消已选班级，回到「选课程与班级」这一步；已填的孩子信息保留，换班后不用重填
const clearSelection = () => {
  selected.classId = null
  selected.className = ''
  selected.courseName = ''
  selected.courseId = null
  selected.price = null
  selected.priceText = ''
  selected.bestPromotionId = null
  selected.promotions = []
  selected.sessions = []
  selected.sessionId = null
  selected.seatNos = []
  seatInfo.value = {}
  seats.value = []
  form.promotionId = null
}

const load = async () => {
  loading.value = true
  try {
    const data = await shopApi.courses(orgCode.value)
    info.value = data || {}
    courses.value = data?.courses || []
    if (data?.orgName) document.title = `${data.orgName} · 在线报名`
    if (channels.value.wechat) {
      channel.value = 'WECHAT'
    } else if (channels.value.alipay) {
      channel.value = 'ALIPAY'
    } else {
      channel.value = 'OFFLINE'
    }
  } catch (e) {
    error.value = e.message
    // 家长看到的是机构报名页，链接失效时也不要露出平台品牌名
    document.title = '报名商城'
  } finally {
    loading.value = false
  }
}

// 报名成功后余位已被占用：重新拉课程与班期，课程卡余位立即从 12 变 11，家长不用手动刷新
const refreshAvailability = async () => {
  await load()
  if (!selected.classId) return
  const course = courses.value.find((c) => c.courseId === selected.courseId)
  const clazz = course?.classes?.find((c) => c.classId === selected.classId)
  if (clazz?.sessions) selected.sessions = clazz.sessions
  if (selected.sessionId) await loadSessionSeats()
}

const stopPoll = () => {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

// 支付后轮询：扫码付完不等回调页面也能自己刷出「已支付」
const startPoll = () => {
  stopPoll()
  const tradeNo = result.value?.payment?.outTradeNo || result.value?.orderNo
  if (!tradeNo || !form.phone) return
  let times = 0
  timer = setInterval(async () => {
    times += 1
    if (times > 40) {
      stopPoll()
      return
    }
    try {
      const data = await shopApi.order(orgCode.value, tradeNo, form.phone)
      if (data && data.status === 'PAID') {
        paid.value = true
        result.value.statusText = data.statusText
        stopPoll()
        refreshAvailability()
      }
    } catch (e) {
      // 查单失败不打断家长操作，下一轮继续
    }
  }, 5000)
}

const submit = async () => {
  if (submitting.value) return
  if (!selected.classId) return
  if (selected.sessions.length && !selected.sessionId) {
    alertTip('请选择班期')
    return
  }
  if (seatMapVisible.value && !selected.seatNos.length) {
    alertTip('请选择座位')
    return
  }
  if (!form.childName) {
    alertTip('请填写孩子姓名')
    return
  }
  if (!/^1\d{10}$/.test(form.phone)) {
    alertTip('请填写正确的手机号')
    return
  }
  submitting.value = true
  try {
    const payload = {
      childName: form.childName,
      parentName: form.parentName,
      phone: form.phone,
      promotionId: form.promotionId,
      channel: payable.value > 0 ? channel.value : 'OFFLINE',
      clientType: window.innerWidth < 860 ? 'H5' : 'PC'
    }
    // 有班期走选座报名（锁座 + 开单），没有班期的老班级继续走按余位报名的旧入口
    const data = selected.sessionId
      ? await shopApi.seatEnroll(orgCode.value, {
        ...payload, sessionId: selected.sessionId, seatNos: seatMapVisible.value ? selected.seatNos : []
      })
      : await shopApi.enroll(orgCode.value, { ...payload, classId: selected.classId })
    result.value = data || {}
    paid.value = data?.status === 'PAID'
    qrImage.value = data?.payment?.qrImage || ''
    h5Url.value = data?.payment?.h5Url || ''
    if (!result.value.tip) result.value.tip = '报名已提交，校区老师会尽快与您确认'
    // 提交成功即占位（线下待收款锁座 / 在线支付待付），课程卡余位要立刻刷新
    refreshAvailability()
    if (!paid.value && Number(result.value.payable) > 0) startPoll()
  } catch (e) {
    alertTip(e.message)
    // 座位被抢：刷新座位图，家长可以立刻改选
    if (selected.sessionId) loadSessionSeats()
  } finally {
    submitting.value = false
  }
}

// 公开页不引第三方弹层：用极简提示条，避免因为提示组件缺失导致页面报错
const tipText = ref('')
const alertTip = (text) => {
  tipText.value = text
  setTimeout(() => (tipText.value = ''), 2600)
}

const reset = () => {
  stopPoll()
  result.value = null
  paid.value = false
  qrImage.value = ''
  h5Url.value = ''
  selected.classId = null
  selected.sessions = []
  selected.sessionId = null
  selected.seatNos = []
  seatInfo.value = {}
  seats.value = []
  form.childName = ''
  form.parentName = ''
  form.promotionId = null
  load()
}

onMounted(() => {
  load()
  // 锁座倒计时：每秒刷新剩余时间，到 0 后提示座位可能已被释放
  ticker = setInterval(() => (nowTs.value = Date.now()), 1000)
})
onBeforeUnmount(() => {
  stopPoll()
  if (ticker) clearInterval(ticker)
})
</script>

<style scoped>
.shop-page { min-height: 100vh; background: radial-gradient(120% 80% at 50% 0%, #EAF2EA 0%, #F7F3E8 46%, #F5F1E6 100%); padding: 18px 14px 40px; }
.shop-shell { max-width: 520px; margin: 0 auto; display: flex; flex-direction: column; gap: 12px; }
.shop-brand { display: flex; align-items: center; gap: 10px; padding: 4px 4px 2px; }
.shop-logo { width: 36px; height: 36px; border-radius: var(--r-sm); background: var(--pine, var(--pine)); color: #F7EBD9; display: grid; place-items: center; font-family: var(--kai, serif); font-size: 18px; }
.shop-who b { display: block; font-size: 15px; color: var(--pine-deep, #123D37); }
.shop-org-name { margin: 0; font-size: 15px; font-weight: 700; line-height: 1.3; color: var(--pine-deep, #123D37); }
.shop-who span { display: block; font-size: 10.5px; color: var(--ink-3, #8A8579); margin-top: 1px; }
.spacer { flex: 1; }
.shop-badge { font-size: 10px; border-radius: 999px; padding: 3px 8px; }
.shop-badge.off { color: var(--cinnabar, var(--cinnabar)); background: var(--cinnabar-soft, #FBEAE4); border: 1px solid #EAC9BE; }
.shop-card { background: rgba(255, 253, 247, .97); border: 1px solid rgba(214, 203, 181, .7); border-radius: 18px; padding: 16px; box-shadow: 0 14px 34px rgba(52, 66, 55, .07); }
.shop-intro b { font-size: 14px; color: var(--pine-deep, #123D37); }
.shop-sec-title { margin: 0; font-size: 14px; font-weight: 600; color: var(--pine-deep, #123D37); }
.steps { display: flex; flex-direction: column; gap: 5px; margin: 10px 0 8px; }
.steps span { font-size: 11.5px; color: var(--ink-2, #5A564C); display: flex; align-items: center; gap: 7px; }
.steps span.active { color: var(--pine-deep, #123D37); font-weight: 600; }
.steps span.active i { background: var(--pine, var(--pine)); color: var(--on-strong) ; }
.steps i { width: 17px; height: 17px; border-radius: 50%; background: var(--jade-soft, var(--jade-soft)); color: var(--pine, var(--pine)); font-style: normal; font-size: 10px; display: grid; place-items: center; flex: none; }
.shop-notice { font-size: 11px; color: var(--ink-3, #8A8579); line-height: 1.7; margin: 0; }
.course-head { display: flex; align-items: flex-start; gap: 10px; }
.course-title { flex: 1; min-width: 0; }
.course-title b { font-size: 16px; color: var(--pine-deep, #123D37); }
.course-name { margin: 0; font-size: 16px; font-weight: 700; line-height: 1.35; color: var(--pine-deep, #123D37); }
.course-meta { display: block; font-size: 11px; color: var(--ink-3, #8A8579); margin-top: 3px; }
.course-price { font-size: 15px; font-weight: 600; color: var(--cinnabar, var(--cinnabar)); white-space: nowrap; }
.course-desc { font-size: 12px; color: var(--ink-2, #5A564C); line-height: 1.7; margin: 8px 0 0; }
.course-promo { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 9px; }
.promo-chip { font-size: 10.5px; color: #A05A22; background: #FCF1DF; border: 1px solid #EEDCBB; border-radius: 999px; padding: 3px 9px; }
.class-list { display: flex; flex-direction: column; gap: 8px; margin-top: 12px; }
.class-item { text-align: left; border: 1px solid var(--line, #E2DACA); background: #fff; border-radius: 12px; padding: 10px 12px; display: grid; grid-template-columns: 1fr auto; gap: 2px 8px; cursor: pointer; }
.class-item b { font-size: 13.5px; color: var(--pine-deep, #123D37); }
.class-item b .picked { font-style: normal; font-size: 10px; font-weight: 600; color: #fff; background: var(--pine, var(--pine)); border-radius: 999px; padding: 1px 7px; margin-left: 6px; vertical-align: 1px; }
.class-item span { grid-column: 1; font-size: 11px; color: var(--ink-3, #8A8579); }
.class-item em { grid-row: 1; grid-column: 2; align-self: center; font-style: normal; font-size: 11.5px; color: var(--jade, var(--jade)); font-weight: 600; }
.class-item.on { border-color: var(--pine, var(--pine)); background: #F4F8F4; }
.class-item.on em { color: var(--pine, var(--pine)); }
.class-item.full { background: #F6F4EE; cursor: not-allowed; }
.class-item.full b, .class-item.full span, .class-item.full em { color: #A9A29A; }
.form-title { display: flex; align-items: center; gap: 6px; margin-bottom: 10px; }
.form-heading { margin: 0; font-size: 14.5px; font-weight: 600; color: var(--pine-deep, #123D37); }
.form-sub { font-size: 11px; font-weight: 400; color: var(--ink-3, #8A8579); }
.form-change { flex: none; height: 30px; padding: 0 10px; border: 1px solid var(--line, #E2DACA); background: #fff; border-radius: 999px; font-size: 11.5px; color: var(--pine, var(--pine)); cursor: pointer; }
.field { display: flex; flex-direction: column; gap: 4px; margin-bottom: 9px; }
.field label { font-size: 11px; color: var(--ink-2, #5A564C); }
.field label i { color: var(--cinnabar, var(--cinnabar)); font-style: normal; }
.field-row { display: flex; gap: 8px; }
.field-row .field { flex: 1; }
.shop-input { height: 42px; border: 1px solid var(--line, #E2DACA); border-radius: var(--r-sm); padding: 0 11px; font-size: 15px; background: #fff; color: var(--ink, #2E2B25); outline: none; }
.shop-input:focus { border-color: var(--pine, var(--pine)); }
.pay-list { display: flex; flex-direction: column; gap: 8px; }
.pay-item { text-align: left; border: 1px solid var(--line, #E2DACA); background: #fff; border-radius: var(--r-sm); padding: 9px 12px; cursor: pointer; }
.pay-item b { font-size: 13px; color: var(--pine-deep, #123D37); }
.pay-item span { display: block; font-size: 10.5px; color: var(--ink-3, #8A8579); margin-top: 2px; }
.pay-item.on { border-color: var(--pine, var(--pine)); background: #F4F8F4; }
.amount-line { display: flex; align-items: center; justify-content: space-between; margin: 12px 0 4px; padding-top: 10px; border-top: 1px dashed var(--line, #E2DACA); }
.amount-line span { font-size: 12px; color: var(--ink-2, #5A564C); }
.amount-line b { font-size: 19px; color: var(--cinnabar, var(--cinnabar)); }
.shop-btn { height: 44px; border-radius: var(--r-sm); border: 1px solid var(--line-2, #D3C9B4); background: #fff; font-size: 14px; color: var(--ink, #2E2B25); display: inline-flex; align-items: center; justify-content: center; text-decoration: none; }
.shop-btn.primary { background: var(--pine, var(--pine)); border-color: var(--pine, var(--pine)); color: var(--on-strong) ; font-weight: 600; }
.shop-btn.block { width: 100%; margin-top: 12px; }
.shop-btn:disabled { opacity: .6; }
.shop-privacy { margin: 8px 0 0; text-align: center; font-size: 10px; color: var(--ink-3, #8A8579); line-height: 1.6; }
.shop-result { text-align: center; }
.result-icon { width: 48px; height: 48px; border-radius: 50%; margin: 0 auto 10px; display: grid; place-items: center; background: #FCF1DF; color: #A05A22; font-size: 20px; font-weight: 600; }
.result-icon.paid { background: var(--jade-soft, var(--jade-soft)); color: var(--jade, var(--jade)); }
.shop-result > b { font-size: 15.5px; color: var(--pine-deep, #123D37); }
.result-order { margin: 12px 0 0; text-align: left; display: flex; flex-direction: column; gap: 7px; }
.result-order > div { display: flex; justify-content: space-between; gap: 10px; font-size: 12px; }
.result-order span { color: var(--ink-3, #8A8579); }
.result-order b { color: var(--ink, #2E2B25); font-weight: 600; text-align: right; }
.result-qr { margin-top: 14px; display: flex; flex-direction: column; align-items: center; gap: 6px; }
.result-qr img { width: 190px; height: 190px; object-fit: contain; background: #fff; border: 1px solid var(--line, #E2DACA); border-radius: 12px; padding: 8px; }
.result-qr span { font-size: 10.5px; color: var(--ink-3, #8A8579); }
.result-tip { margin: 12px 0 0; font-size: 12px; color: var(--ink-2, #5A564C); line-height: 1.7; }
.shop-empty, .shop-error { text-align: center; padding: 26px 18px; }
.shop-empty b, .shop-error b { font-size: 15px; color: var(--pine-deep, #123D37); }
.shop-error b { color: var(--cinnabar, var(--cinnabar)); }
.shop-foot { text-align: center; font-size: 10.5px; color: var(--ink-3, #8A8579); line-height: 1.6; padding: 0 10px; }

/* 班期与座位图 */
.session-list { display: flex; flex-direction: column; gap: 8px; }
.session-item { text-align: left; border: 1px solid rgba(214, 203, 181, .8); background: var(--card); border-radius: 12px; padding: 9px 11px; display: flex; flex-direction: column; gap: 2px; }
.session-item.on { border-color: var(--pine, var(--pine)); box-shadow: 0 0 0 2px rgba(23, 82, 74, .12); }
.session-item.full { opacity: .55; }
.session-item b { font-size: 13px; color: var(--pine-deep, #123D37); }
.session-item span { font-size: 10.5px; color: var(--ink-3, #8A8579); }
.session-item em { font-size: 11px; font-style: normal; color: var(--cinnabar, var(--cinnabar)); }
.seat-hint { margin-left: 6px; font-size: 10px; color: var(--ink-3, #8A8579); font-weight: 400; }
.seat-legend { display: flex; gap: 10px; flex-wrap: wrap; font-size: 10px; color: var(--ink-3, #8A8579); margin-bottom: 8px; }
.seat-legend span { display: inline-flex; align-items: center; gap: 4px; }
.seat-legend .dot { width: 9px; height: 9px; border-radius: 3px; display: inline-block; border: 1px solid #D6CBB5; }
.seat-legend .dot.free { background: #EAF4EC; border-color: #9CC3A6; }
.seat-legend .dot.locked { background: #F6E7C8; border-color: #D9B271; }
.seat-legend .dot.sold { background: #E7E3DA; border-color: #C6BFB1; }
.seat-legend .dot.disabled { background: #F3DCD7; border-color: #D9A79B; }
.seat-grid { display: grid; grid-template-columns: repeat(6, 1fr); gap: 6px; }
.seat-item { font-size: 11px; padding: 7px 0; border-radius: 8px; border: 1px solid #9CC3A6; background: #EAF4EC; color: var(--pine-deep, #123D37); }
.seat-item.on { background: var(--pine, var(--pine)); border-color: var(--pine, var(--pine)); color: var(--on-strong) ; font-weight: 600; }
.seat-item.sold { border-color: #C6BFB1; background: #E7E3DA; color: #8C8474; }
.seat-item.locked { border-color: #D9B271; background: #F6E7C8; color: #9A7326; }
.seat-item.disabled { border-color: #D9A79B; background: #F3DCD7; color: #A85A4A; text-decoration: line-through; }
.lock-countdown { margin: 8px 0 0; font-size: 11.5px; color: var(--cinnabar, var(--cinnabar)); background: #FBEAE4; border: 1px solid #EAC9BE; border-radius: var(--r-sm); padding: 7px 10px; text-align: center; }
.lock-countdown.urgent { animation: pulse 1.2s infinite; }
@keyframes pulse { 0%, 100% { opacity: 1; } 50% { opacity: .6; } }
.small { font-size: 11px; }
.muted { color: var(--ink-3, #8A8579); }
.shop-toast { position: fixed; left: 50%; bottom: 15%; transform: translateX(-50%); max-width: 78%; background: rgba(29, 40, 35, .92); color: var(--on-strong) ; font-size: 12.5px; line-height: 1.6; padding: 9px 15px; border-radius: var(--r-sm); z-index: 30; }
@media (min-width: 860px) {
  .shop-page { padding-top: 36px; }
  .shop-shell { max-width: 720px; }
  .shop-card { padding: 20px; }
  .pay-list { flex-direction: row; }
  .pay-item { flex: 1; }
}
</style>
