<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">报名商城</div>
        <div class="page-sub">
          生成家长自助报名的分享链接与二维码；上架哪些课程与班级、展示什么文案都在这里配置，家长端实时同步余位
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="loading" @click="reload">{{ loading ? '加载中…' : '刷新' }}</button>
        <button v-if="tab === 'config'" class="btn btn-sm btn-primary" :disabled="saving" @click="save">
          {{ saving ? '保存中…' : '保存配置' }}
        </button>
      </div>
    </div>

    <div class="tabs">
      <button v-for="item in tabs" :key="item.key" class="tab" :class="{ on: tab === item.key }"
              @click="switchTab(item.key)">{{ item.label }}</button>
    </div>

    <template v-if="tab === 'config'">

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">商城编号</div>
        <div class="m-value mono" style="font-size: 20px">{{ savedCode || '—' }}</div>
        <div class="m-hint muted">家长链接里用到的机构标识</div>
      </div>
      <div class="metric">
        <div class="m-label">家长端可见课程</div>
        <div class="m-value">{{ pickedList.length ? pickedList.length : visibleCourseCount }}<small>门</small></div>
        <div class="m-hint muted">
          {{ pickedList.length ? '只展示勾选的课程与班级' : `未配置上架，默认展示 ${visibleCourseCount} 门` }}
        </div>
      </div>
      <div class="metric">
        <div class="m-label">家长端可报班级</div>
        <div class="m-value">{{ pickedList.length ? classCount : visibleClassCount }}<small>个</small></div>
        <div class="m-hint muted">测试班不计入；已满班级仍会标记「已满」</div>
      </div>
      <div class="metric accent">
        <div class="m-label">自助报名</div>
        <div class="m-value" style="font-size: 20px">{{ form.enrollEnabled ? '开放中' : '已暂停' }}</div>
        <div class="m-hint">{{ form.enrollEnabled ? '家长可在线提交并支付' : '家长只能查看课程' }}</div>
      </div>
    </div>

    <div class="card pad-sm" style="margin-bottom: 14px">
      <div class="row">
        <b class="card-title">分享给家长</b>
        <span class="spacer"></span>
        <span class="small muted">链接长期有效，可直接印在物料上</span>
      </div>
      <div class="share-box">
        <div class="share-main">
          <div class="field">
            <label>商城编号（可自定义，留空使用系统生成的随机短码）</label>
            <input v-model.trim="form.shopCode" class="input" maxlength="32"
                   :placeholder="`留空使用 ${savedCode}，也可填如 qiming-spring`" />
          </div>
          <div class="field">
            <label>家长看到的说明文案</label>
            <textarea v-model="form.notice" class="input" rows="3" maxlength="200"
                      placeholder="如 提交报名后老师会在 1 个工作日内电话确认上课时间"></textarea>
          </div>
          <div class="field">
            <label>报名开关</label>
            <div class="row" style="gap: 10px">
              <button class="btn btn-sm" :class="{ 'btn-primary': form.enrollEnabled }"
                      @click="form.enrollEnabled = true">开放自助报名</button>
              <button class="btn btn-sm" :class="{ 'btn-primary': !form.enrollEnabled }"
                      @click="form.enrollEnabled = false">暂停报名（只展示）</button>
            </div>
          </div>
          <div class="field">
            <label>分享链接</label>
            <div class="row" style="gap: 6px">
              <input class="input mono" :value="savedUrl" readonly />
              <button class="btn btn-sm" @click="copyLink">复制链接</button>
              <a class="btn btn-sm" :href="savedUrl" target="_blank" rel="noreferrer">打开预览</a>
            </div>
          </div>
          <div class="info-line">
            商城编号改动后需要保存，链接与二维码会随之变化；旧的数字链接已停用，请以当前短码链接为准。
          </div>
        </div>
        <div class="share-qr">
          <img :src="qrSrc" alt="商城二维码" />
          <a class="btn btn-sm" :href="qrSrc" :download="`shop-${savedCode}.png`">下载二维码</a>
          <span class="small muted">家长扫码即可报名</span>
        </div>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row">
        <b class="card-title">上架课程与班级</b>
        <span class="spacer"></span>
        <span class="small muted">{{ tip }}</span>
      </div>

      <div v-if="!options.length" class="empty">
        <b>还没有在售课程</b>
        先到「课程与教材」建课程、「班级与排课」建班级，再回来勾选上架
      </div>

      <div v-else class="course-list">
        <div v-for="option in options" :key="option.courseId" class="course-item"
             :class="{ on: picked[option.courseId] && picked[option.courseId].enabled }">
          <div class="course-row">
            <label class="check">
              <input type="checkbox" :checked="picked[option.courseId] && picked[option.courseId].enabled"
                     @change="toggleCourse(option, $event.target.checked)" />
              <b>{{ option.name }}</b>
            </label>
            <span class="small muted">共 {{ option.totalLessons || 0 }} 课时 · {{ option.classes.length }} 个班</span>
            <span class="spacer"></span>
            <span class="small muted">{{ option.description || '' }}</span>
          </div>

          <div v-if="picked[option.courseId] && picked[option.courseId].enabled" class="course-form">
            <div class="field">
              <label>商城展示名（可空，默认用课程名）</label>
              <input v-model.trim="picked[option.courseId].title" class="input" maxlength="64" />
            </div>
            <div class="field">
              <label>一句话卖点（可空，默认用课程简介）</label>
              <input v-model.trim="picked[option.courseId].subtitle" class="input" maxlength="200" />
            </div>
            <div class="field-row">
              <div class="field">
                <label>原价（元，留空则家长端显示「以校区确认为准」）</label>
                <input v-model="picked[option.courseId].price" type="number" min="0" class="input"
                       placeholder="如 4800" />
              </div>
              <div class="field">
                <label>展示课时数（留空用课程档案）</label>
                <input v-model="picked[option.courseId].lessons" type="number" min="0" class="input" />
              </div>
            </div>
            <div class="field">
              <label>上架班级（不勾选表示该课程全部班级）</label>
              <div class="class-picks">
                <label v-for="clazz in option.classes" :key="clazz.classId" class="class-pick"
                       :class="{ full: clazz.full }">
                  <input type="checkbox" :checked="picked[option.courseId].classIds.includes(clazz.classId)"
                         @change="toggleClass(option.courseId, clazz.classId, $event.target.checked)" />
                  <b>{{ clazz.name }}</b>
                  <span>{{ clazz.teacherName }} · {{ clazz.scheduleText || '时间待定' }}</span>
                  <em>{{ clazz.full ? '已满 ' + clazz.enrolled + '/' + clazz.capacity
                    : '余 ' + clazz.remaining + ' 位' }}</em>
                </label>
                <span v-if="!option.classes.length" class="small muted">该课程还没有班级</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div v-if="missingPriceCount" class="price-warn">
        <b>{{ missingPriceCount }} 门已上架课程没有填原价</b>
        家长端会显示「价格以校区确认为准」，优惠方案也不会展示；填好价格并保存后，家长报名时就能看到实付金额。
      </div>

      <div class="row" style="margin-top: 12px">
        <span class="small muted">未配置上架课程时，商城默认展示全部在售课程与未满班级（只读）</span>
        <span class="spacer"></span>
        <button class="btn btn-primary" :disabled="saving" @click="save">
          {{ saving ? '保存中…' : '保存配置' }}
        </button>
      </div>
    </div>
    </template>

    <!-- 选座与合同联动配置 -->
    <div v-if="tab === 'seat'" class="card pad-sm">
      <div class="row">
        <b class="card-title">选座与合同联动</b>
        <span class="spacer"></span>
        <span class="small muted">关闭选座后商城按下单顺序自动占座</span>
      </div>
      <div class="seat-config">
        <div class="field">
          <label>商城选座</label>
          <div class="row" style="gap: 8px">
            <button class="btn btn-sm" :class="{ 'btn-primary': seatCfg.seatEnabled }"
                    @click="seatCfg.seatEnabled = true">开启选座</button>
            <button class="btn btn-sm" :class="{ 'btn-primary': !seatCfg.seatEnabled }"
                    @click="seatCfg.seatEnabled = false">不选座</button>
          </div>
          <div class="small muted">关闭后家长端不显示座位图，按 capacity 校验余位</div>
        </div>
        <div class="field">
          <label>锁座时长（分钟，5–30）</label>
          <input v-model.number="seatCfg.lockMinutes" type="number" min="5" max="30" class="input" />
          <div class="small muted">超时未支付由每分钟任务释放座位并取消订单</div>
        </div>
        <div class="field">
          <label>单笔最多座位数（1–3）</label>
          <input v-model.number="seatCfg.maxPerOrder" type="number" min="1" max="3" class="input" />
        </div>
        <div class="field">
          <label>支付成功自动生成合同</label>
          <label class="check"><input type="checkbox" v-model="seatCfg.autoContract" /> 自动生成并提交家长签署</label>
        </div>
        <div class="field">
          <label>未签署拦截上课</label>
          <label class="check"><input type="checkbox" v-model="seatCfg.requireSign" /> 开启后未签署合同不能签到</label>
        </div>
        <div class="field">
          <label>允许班期超容</label>
          <label class="check"><input type="checkbox" v-model="seatCfg.overCapacity" /> 班期座位数可超过班级满班人数</label>
        </div>
        <div class="field">
          <label>整单退费释放座位</label>
          <label class="check"><input type="checkbox" v-model="seatCfg.releaseSeatOnRefund" /> 退费后座位立即可被他人购买</label>
        </div>
      </div>
      <div class="row" style="margin-top: 12px">
        <span class="small muted">共 7 项配置，保存后立即生效</span>
        <span class="spacer"></span>
        <button class="btn btn-primary" :disabled="seatSaving" @click="saveSeatConfig">
          {{ seatSaving ? '保存中…' : '保存选座配置' }}
        </button>
      </div>
    </div>

    <!-- 班期与座位管理 -->
    <div v-if="tab === 'sessions'" class="stack">
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">新建班期</b>
          <span class="spacer"></span>
          <span class="small muted">一个班级可以有多个班期；创建后按座位总数生成座位</span>
        </div>
        <div class="session-form">
          <div class="field">
            <label>班级</label>
            <select v-model="sessionForm.classId" class="input">
              <option value="">请选择班级</option>
              <option v-for="clazz in classOptions" :key="clazz.classId" :value="clazz.classId">
                {{ clazz.courseName }} · {{ clazz.name }}
              </option>
            </select>
          </div>
          <div class="field">
            <label>班期名称</label>
            <input v-model.trim="sessionForm.name" class="input" maxlength="64" placeholder="如 2026 春季 · 周三 18:30" />
          </div>
          <div class="field">
            <label>开始日期</label>
            <input v-model="sessionForm.startDate" type="date" class="input" />
          </div>
          <div class="field">
            <label>结束日期</label>
            <input v-model="sessionForm.endDate" type="date" class="input" />
          </div>
          <div class="field">
            <label>座位总数</label>
            <input v-model.number="sessionForm.capacity" type="number" min="1" max="300" class="input" />
          </div>
          <div class="field">
            <label>班期价格（元）</label>
            <input v-model.number="sessionForm.price" type="number" min="0" class="input" />
          </div>
          <div class="field">
            <label>座位模式</label>
            <select v-model="sessionForm.seatMode" class="input">
              <option value="SEAT">选座</option>
              <option value="FREE">不选座（自动占座）</option>
            </select>
          </div>
          <div class="field">
            <label>&nbsp;</label>
            <button class="btn btn-primary" :disabled="sessionSaving" @click="createSession">
              {{ sessionSaving ? '创建中…' : '创建班期' }}
            </button>
          </div>
        </div>
      </div>

      <div v-for="session in sessions" :key="session.id" class="card pad-sm">
        <div class="row">
          <b class="card-title">{{ session.name }}</b>
          <span class="small muted">{{ session.className }} · {{ session.startDate }} ~ {{ session.endDate }}</span>
          <span class="spacer"></span>
          <span class="tag">{{ session.seatMode === 'SEAT' ? '选座' : '不选座' }}</span>
          <span class="tag" :class="{ off: session.saleStatus === 'OFF' }">{{ session.saleStatus === 'ON' ? '在售' : '停售' }}</span>
          <button class="btn btn-xs" @click="toggleSale(session)">{{ session.saleStatus === 'ON' ? '停售' : '开售' }}</button>
        </div>
        <div class="session-metrics">
          <span>容量 <b>{{ session.capacity }}</b></span>
          <span>已售 <b>{{ session.sold }}</b></span>
          <span>锁定 <b>{{ session.locked }}</b></span>
          <span>余位 <b>{{ session.remaining }}</b></span>
          <span>价格 <b>￥{{ money(session.price) }}</b></span>
        </div>
        <div class="seat-legend">
          <span><i class="dot free"></i>可选</span>
          <span><i class="dot locked"></i>锁定中</span>
          <span><i class="dot sold"></i>已售</span>
          <span><i class="dot disabled"></i>不可用（停用）</span>
        </div>
        <div class="seat-grid">
          <button v-for="seat in session.seats || []" :key="seat.seatNo" class="seat"
                  :class="{ on: (selectedSeats[session.id] || []).includes(seat.seatNo),
                            sold: seat.status === 'SOLD', locked: seat.status === 'LOCKED',
                            disabled: seat.status === 'DISABLED' }"
                  :disabled="seat.status === 'SOLD' || seat.status === 'LOCKED'"
                  :title="seat.status"
                  @click="toggleSeat(session.id, seat)">{{ seat.seatNo }}</button>
        </div>
        <div class="row" style="margin-top: 8px">
          <span class="small muted">点击座位可多选：已售 / 锁定座位不可停用</span>
          <span class="spacer"></span>
          <button class="btn btn-xs" @click="setSeats(session, true)">停用选中</button>
          <button class="btn btn-xs" @click="setSeats(session, false)">恢复选中</button>
        </div>
      </div>
    </div>

    <!-- 报名列表 -->
    <div v-if="tab === 'enrollments'" class="card pad-sm">
      <div class="row">
        <b class="card-title">商城报名列表</b>
        <span class="spacer"></span>
        <select v-model="enrollFilter.sessionId" class="input" style="width: 220px" @change="loadEnrollments">
          <option value="">全部班期</option>
          <option v-for="session in sessions" :key="session.id" :value="session.id">{{ session.name }}</option>
        </select>
        <select v-model="enrollFilter.status" class="input" style="width: 140px" @change="loadEnrollments">
          <option value="">全部状态</option>
          <option value="PAID">已收款</option>
          <option value="UNPAID">待支付</option>
          <option value="CANCELLED">已取消</option>
          <option value="REFUNDED">已退费</option>
        </select>
        <button class="btn btn-sm" @click="loadEnrollments">查询</button>
      </div>

      <div v-if="!enrollments.items.length" class="empty">
        <b>暂无商城报名</b>
        家长通过商城选座下单后会出现在这里
      </div>
      <table v-else class="table">
        <thead>
          <tr>
            <th>订单号</th><th>学员</th><th>班期</th><th>座位</th>
            <th>金额</th><th>订单状态</th><th>合同</th><th>下单时间</th><th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in enrollments.items" :key="row.orderId">
            <td class="mono">{{ row.orderNo }}</td>
            <td>{{ row.studentName }}<div class="small muted">{{ row.phone }}</div></td>
            <td>{{ row.sessionName }}</td>
            <td>{{ (row.seats || []).join('、') || '—' }}</td>
            <td>￥{{ money(row.paid) }}<span class="small muted"> / {{ money(row.amount) }}</span></td>
            <td>{{ row.statusText }}</td>
            <td>
              <span :class="['tag', row.contractStatus === 'SIGNED' ? 'ok' : '']">{{ row.contractStatusText }}</span>
              <span v-if="row.contractNo" class="small muted mono">{{ row.contractNo }}</span>
            </td>
            <td class="small muted">{{ (row.createdAt || '').replace('T', ' ').slice(0, 16) }}</td>
            <td>
              <button class="btn btn-xs" :disabled="row.status !== 'PAID'" @click="openChange(row)">改期</button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <!-- 改期弹层 -->
    <div v-if="changeForm.open" class="modal-mask" @click.self="changeForm.open = false">
      <div class="modal-card">
        <div class="row">
          <b>订单改期</b>
          <span class="spacer"></span>
          <button class="btn btn-xs" @click="changeForm.open = false">关闭</button>
        </div>
        <p class="small muted">改期会先锁定新座位再释放原座位；差额自动生成补收单或差额退费申请，主合同重签。</p>
        <div class="field">
          <label>目标班期</label>
          <select v-model="changeForm.sessionId" class="input">
            <option value="">请选择班期</option>
            <option v-for="session in sessions" :key="session.id" :value="session.id">
              {{ session.className }} · {{ session.name }}（余 {{ session.remaining }}）
            </option>
          </select>
        </div>
        <div class="field">
          <label>新座位（选座班期填写，逗号分隔，如 A01）</label>
          <input v-model.trim="changeForm.seatNos" class="input" placeholder="A01" />
        </div>
        <div class="field">
          <label>改期原因</label>
          <input v-model.trim="changeForm.reason" class="input" maxlength="100" placeholder="如 家长时间冲突" />
        </div>
        <button class="btn btn-primary block" :disabled="changeSaving" @click="submitChange">
          {{ changeSaving ? '提交中…' : '确认改期' }}
        </button>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { shopApi, shopQrUrl } from '../../api/publicShop'
import Toast from '../../components/Toast.vue'

const loading = ref(false)
const saving = ref(false)
const toast = ref('')
const options = ref([])
const tip = ref('')
const savedCode = ref('')
const savedUrl = ref('')
const visibleCourseCount = ref(0)
const visibleClassCount = ref(0)
const form = reactive({ shopCode: '', notice: '', enrollEnabled: true })
const picked = reactive({})

// ==================== 选座 / 班期 / 报名列表 ====================
const tab = ref('config')
const tabs = [
  { key: 'config', label: '商城配置' },
  { key: 'seat', label: '选座与合同' },
  { key: 'sessions', label: '班期与座位' },
  { key: 'enrollments', label: '报名列表' }
]
const seatCfg = reactive({
  seatEnabled: true, lockMinutes: 15, maxPerOrder: 1,
  autoContract: true, requireSign: true, overCapacity: false, releaseSeatOnRefund: true
})
const seatSaving = ref(false)
const sessions = ref([])
const sessionSaving = ref(false)
const selectedSeats = reactive({})
const sessionForm = reactive({
  classId: '', name: '', startDate: '', endDate: '', capacity: '', price: '', seatMode: 'SEAT'
})
const enrollments = reactive({ items: [], total: 0 })
const enrollFilter = reactive({ sessionId: '', status: '' })
const changeForm = reactive({ open: false, orderId: null, sessionId: '', seatNos: '', reason: '' })
const changeSaving = ref(false)

const money = (value) => Number(value || 0).toFixed(2)
const classOptions = computed(() => (options.value || []).flatMap((option) =>
  (option.classes || []).map((clazz) => ({ ...clazz, courseName: option.name }))))

const switchTab = (key) => {
  tab.value = key
  if (key === 'config') load()
  if (key === 'seat') loadSeatConfig()
  if (key === 'sessions') { loadSessions(); load() }
  if (key === 'enrollments') { loadSessions(); loadEnrollments() }
}

const reload = () => {
  if (tab.value === 'seat') return loadSeatConfig()
  if (tab.value === 'sessions') return Promise.all([load(), loadSessions()])
  if (tab.value === 'enrollments') return Promise.all([loadSessions(), loadEnrollments()])
  return load()
}

const loadSeatConfig = async () => {
  try {
    const data = await shopApi.seatConfig()
    Object.assign(seatCfg, {
      seatEnabled: data.seatEnabled !== false,
      lockMinutes: Number(data.lockMinutes || 15),
      maxPerOrder: Number(data.maxPerOrder || 1),
      autoContract: data.autoContract !== false,
      requireSign: data.requireSign !== false,
      overCapacity: data.overCapacity === true,
      releaseSeatOnRefund: data.releaseSeatOnRefund !== false
    })
  } catch (e) {
    notify(e.message)
  }
}

const saveSeatConfig = async () => {
  if (seatSaving.value) return
  seatSaving.value = true
  try {
    const data = await shopApi.saveSeatConfig({ ...seatCfg })
    Object.assign(seatCfg, data)
    notify('选座配置已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    seatSaving.value = false
  }
}

const loadSessions = async () => {
  try {
    sessions.value = await shopApi.adminSessions()
  } catch (e) {
    notify(e.message)
  }
}

const createSession = async () => {
  if (sessionSaving.value) return
  if (!sessionForm.classId || !sessionForm.name || !sessionForm.startDate || !sessionForm.endDate) {
    return notify('请填写班级、班期名称与起止日期')
  }
  sessionSaving.value = true
  try {
    await shopApi.createSession({
      classId: Number(sessionForm.classId),
      name: sessionForm.name,
      startDate: sessionForm.startDate,
      endDate: sessionForm.endDate,
      capacity: Number(sessionForm.capacity || 0),
      price: Number(sessionForm.price || 0),
      seatMode: sessionForm.seatMode
    })
    notify('班期已创建，座位已按容量生成')
    sessionForm.name = ''
    sessionForm.capacity = ''
    sessionForm.price = ''
    await loadSessions()
  } catch (e) {
    notify(e.message)
  } finally {
    sessionSaving.value = false
  }
}

const toggleSale = async (session) => {
  try {
    const next = session.saleStatus === 'ON' ? 'OFF' : 'ON'
    await shopApi.updateSession(session.id, { saleStatus: next })
    session.saleStatus = next
    notify(next === 'ON' ? '班期已开售' : '班期已停售')
  } catch (e) {
    notify(e.message)
  }
}

const toggleSeat = (sessionId, seat) => {
  if (seat.status === 'SOLD' || seat.status === 'LOCKED') return
  const list = selectedSeats[sessionId] || (selectedSeats[sessionId] = [])
  const index = list.indexOf(seat.seatNo)
  if (index >= 0) list.splice(index, 1)
  else list.push(seat.seatNo)
}

const setSeats = async (session, disabled) => {
  const seatNos = selectedSeats[session.id] || []
  if (!seatNos.length) return notify('请先点击选择座位')
  try {
    await shopApi.seatStatus(session.id, { seatNos, disabled })
    selectedSeats[session.id] = []
    notify(disabled ? '座位已停用' : '座位已恢复可售')
    await loadSessions()
  } catch (e) {
    notify(e.message)
  }
}

const loadEnrollments = async () => {
  try {
    const data = await shopApi.enrollments({
      sessionId: enrollFilter.sessionId || undefined,
      status: enrollFilter.status || undefined,
      page: 1,
      size: 50
    })
    enrollments.items = data?.items || []
    enrollments.total = Number(data?.total || 0)
  } catch (e) {
    notify(e.message)
  }
}

const openChange = (row) => {
  changeForm.open = true
  changeForm.orderId = row.orderId
  changeForm.sessionId = ''
  changeForm.seatNos = ''
  changeForm.reason = ''
}

const submitChange = async () => {
  if (changeSaving.value) return
  if (!changeForm.sessionId) return notify('请选择目标班期')
  changeSaving.value = true
  try {
    const data = await shopApi.changeSession(changeForm.orderId, {
      sessionId: Number(changeForm.sessionId),
      seatNos: changeForm.seatNos ? changeForm.seatNos.split(/[,，\s]+/).filter(Boolean) : [],
      reason: changeForm.reason
    })
    const diff = Number(data?.amountDiff || 0)
    const diffText = diff > 0 ? `，需补收 ￥${money(diff)}（补收单 ${data.chargeOrderNo}）`
      : diff < 0 ? `，差额 ￥${money(-diff)} 已生成退费申请` : ''
    notify(`改期成功：${data.fromSessionName} → ${data.toSessionName}${diffText}`)
    changeForm.open = false
    await Promise.all([loadSessions(), loadEnrollments()])
  } catch (e) {
    notify(e.message)
  } finally {
    changeSaving.value = false
  }
}

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const qrSrc = computed(() => (savedCode.value ? shopQrUrl(savedCode.value) : ''))
const pickedList = computed(() => Object.values(picked).filter((item) => item.enabled))
// 已上架但没填价格的课程：家长端只能看到「价格以校区确认为准」，优惠也不会展示，保存前提示一次
const missingPriceCount = computed(() =>
  pickedList.value.filter((item) => item.price === '' || item.price == null || Number(item.price) <= 0).length
)
// 班级未勾选表示该课程全部班级都上架，计数也要按全部班级算，别显示成 0
const classCount = computed(() =>
  pickedList.value.reduce((sum, item) => {
    const option = options.value.find((opt) => opt.courseId === item.courseId)
    const total = item.classIds.length || (option ? option.classes.length : 0)
    return sum + total
  }, 0)
)

const resetPicked = () => {
  Object.keys(picked).forEach((key) => delete picked[key])
}

const apply = (data) => {
  const info = data || {}
  savedCode.value = info.shopCode || ''
  savedUrl.value = info.shopUrl || ''
  visibleCourseCount.value = Number(info.visibleCourseCount || 0)
  visibleClassCount.value = Number(info.visibleClassCount || 0)
  tip.value = info.tip || ''
  form.shopCode = info.customShopCode || ''
  form.notice = info.notice || ''
  form.enrollEnabled = info.enrollEnabled !== false
  options.value = info.options || []
  resetPicked()
  ;(info.options || []).forEach((option) => {
    picked[option.courseId] = {
      courseId: option.courseId,
      enabled: false,
      title: '',
      subtitle: '',
      price: '',
      lessons: '',
      classIds: []
    }
  })
  ;(info.courses || []).forEach((course) => {
    const current = picked[course.courseId]
    if (!current) return
    current.enabled = true
    current.title = course.title || ''
    current.subtitle = course.subtitle || ''
    current.price = course.price == null ? '' : course.price
    current.lessons = course.lessons == null ? '' : course.lessons
    current.classIds = Array.isArray(course.classIds) ? [...course.classIds] : []
  })
}

const load = async () => {
  loading.value = true
  try {
    apply(await shopApi.config())
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const toggleCourse = (option, checked) => {
  const current = picked[option.courseId]
  if (!current) return
  current.enabled = checked
}

const toggleClass = (courseId, classId, checked) => {
  const current = picked[courseId]
  if (!current) return
  const index = current.classIds.indexOf(classId)
  if (checked && index < 0) current.classIds.push(classId)
  if (!checked && index >= 0) current.classIds.splice(index, 1)
}

const copyLink = async () => {
  if (!savedUrl.value) return notify('请先保存配置再复制链接')
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(savedUrl.value)
    } else {
      const input = document.createElement('input')
      input.value = savedUrl.value
      document.body.appendChild(input)
      input.select()
      document.execCommand('copy')
      document.body.removeChild(input)
    }
    notify('分享链接已复制，可直接发给家长')
  } catch (e) {
    notify('复制失败，请手动选中链接复制')
  }
}

const save = async () => {
  if (saving.value) return
  saving.value = true
  try {
    const courses = pickedList.value.map((item) => ({
      courseId: item.courseId,
      title: item.title,
      subtitle: item.subtitle,
      price: item.price === '' ? null : item.price,
      lessons: item.lessons === '' ? null : item.lessons,
      classIds: item.classIds
    }))
    const data = await shopApi.saveConfig({
      shopCode: form.shopCode,
      notice: form.notice,
      enrollEnabled: form.enrollEnabled,
      courses
    })
    apply(data)
    notify('配置已保存，家长端立即生效')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.card-title { font-size: 14px; }
.share-box { display: flex; gap: 18px; margin-top: 12px; align-items: flex-start; }
.share-main { flex: 1; min-width: 0; }
.share-qr { width: 168px; flex: none; display: flex; flex-direction: column; align-items: center; gap: 8px; }
.share-qr img { width: 150px; height: 150px; object-fit: contain; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 6px; }
.course-list { display: flex; flex-direction: column; gap: 10px; margin-top: 12px; }
.course-item { border: 1px solid var(--line); border-radius: 12px; padding: 11px 13px; background: var(--card); }
.course-item.on { border-color: var(--pine); background: #F7FAF7; }
.course-row { display: flex; align-items: center; gap: 10px; }
.check { display: inline-flex; align-items: center; gap: 7px; cursor: pointer; }
.check b { font-size: 13.5px; color: var(--pine-deep); }
.course-form { margin-top: 11px; padding-top: 11px; border-top: 1px dashed var(--line); }
.class-picks { display: grid; grid-template-columns: repeat(auto-fill, minmax(210px, 1fr)); gap: 8px; }
.class-pick { border: 1px solid var(--line); background: #fff; border-radius: var(--r-sm); padding: 8px 10px; display: grid; grid-template-columns: auto 1fr; gap: 2px 7px; align-items: center; cursor: pointer; }
.class-pick input { grid-row: 1; grid-column: 1; }
.class-pick b { grid-row: 1; grid-column: 2; font-size: 12.5px; color: var(--pine-deep); }
.class-pick span { grid-column: 2; font-size: 10.5px; color: var(--ink-3); }
.class-pick em { grid-column: 2; font-style: normal; font-size: 10.5px; color: var(--jade); }
.class-pick.full em { color: var(--cinnabar); }
.field label { font-size: 11px; }
.price-warn { margin-top: 12px; padding: 10px 12px; border-radius: var(--r-sm); background: #FCF1DF; border: 1px solid #EEDCBB; font-size: 11.5px; line-height: 1.7; color: #8A5A1F; }
.price-warn b { display: block; font-size: 12.5px; color: #A05A22; }
.tabs { display: flex; gap: 6px; margin-bottom: 12px; }
.tab { border: 1px solid var(--line); background: #fff; border-radius: 999px; padding: 6px 14px; font-size: 12.5px; color: var(--ink-2); cursor: pointer; }
.tab.on { background: var(--pine); border-color: var(--pine); color: var(--on-strong) ; font-weight: 600; }
.seat-config { display: grid; grid-template-columns: repeat(auto-fill, minmax(240px, 1fr)); gap: 12px; margin-top: 12px; }
.session-form { display: grid; grid-template-columns: repeat(auto-fill, minmax(180px, 1fr)); gap: 10px; margin-top: 12px; }
.session-metrics { display: flex; gap: 16px; flex-wrap: wrap; font-size: 12px; color: var(--ink-2); margin: 8px 0; }
.session-metrics b { color: var(--pine-deep); }
.seat-grid { display: grid; grid-template-columns: repeat(12, 1fr); gap: 5px; }
.seat { font-size: 10.5px; padding: 5px 0; border-radius: 6px; border: 1px solid #9CC3A6; background: #EAF4EC; color: var(--pine-deep); cursor: pointer; }
.seat.on { background: var(--pine); border-color: var(--pine); color: var(--on-strong) ; }
.seat.sold { background: #E7E3DA; border-color: #C6BFB1; color: #8C8474; cursor: not-allowed; }
.seat.locked { background: #F6E7C8; border-color: #D9B271; color: #9A7326; cursor: not-allowed; }
.seat.disabled { background: #F3DCD7; border-color: #D9A79B; color: #A85A4A; text-decoration: line-through; cursor: not-allowed; }
.seat-legend { display: flex; gap: 10px; flex-wrap: wrap; font-size: 10px; color: var(--ink-3); margin: 8px 0 6px; }
.seat-legend span { display: inline-flex; align-items: center; gap: 4px; }
.seat-legend .dot { width: 9px; height: 9px; border-radius: 3px; display: inline-block; border: 1px solid #D6CBB5; }
.seat-legend .dot.free { background: #EAF4EC; border-color: #9CC3A6; }
.seat-legend .dot.locked { background: #F6E7C8; border-color: #D9B271; }
.seat-legend .dot.sold { background: #E7E3DA; border-color: #C6BFB1; }
.seat-legend .dot.disabled { background: #F3DCD7; border-color: #D9A79B; }
.tag { font-size: 10.5px; border-radius: 999px; padding: 2px 8px; background: var(--jade-soft); color: var(--pine); }
.tag.off { background: #F3DCD7; color: #A0442F; }
.tag.ok { background: #DCEFE2; color: #1F6B45; }
.btn-xs { font-size: 11px; padding: 3px 9px; }
.modal-mask { position: fixed; inset: 0; background: rgba(30, 36, 32, .45); display: grid; place-items: center; z-index: 60; }
.modal-card { width: min(460px, 92vw); background: var(--card); border-radius: 16px; padding: 18px; display: flex; flex-direction: column; gap: 10px; }
.modal-card .field { margin: 0; }
@media (max-width: 900px) {
  .share-box { flex-direction: column; }
  .share-qr { width: 100%; }
}
</style>
