<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">试听转化</div>
        <div class="page-sub">预约试听 → 到店试听 → 记录反馈 → 一键转学员并生成报名单</div>
      </div>
      <div class="page-actions">
        <span class="tag tag-plain">{{ items.length }} 条试听</span>
        <button class="btn btn-sm" :disabled="refreshing" :aria-busy="refreshing" @click="refresh">
          {{ refreshing ? '刷新中…' : '刷新' }}
        </button>
        <button class="btn btn-sm" @click="openInvite"><Icon name="send" :size="14" /> 邀约链接</button>
        <button class="btn btn-sm btn-primary" @click="openCreate"><Icon name="plus" :size="14" /> 预约试听</button>
      </div>
    </div>

    <div class="seg" style="margin-bottom: 14px">
      <button :class="{ on: status === 'ALL' }" @click="switchStatus('ALL')">全部</button>
      <button :class="{ on: status === 'BOOKED' }" @click="switchStatus('BOOKED')">待试听</button>
      <button :class="{ on: status === 'DONE' }" @click="switchStatus('DONE')">已试听</button>
      <button :class="{ on: status === 'CONVERTED' }" @click="switchStatus('CONVERTED')">已转化</button>
      <button :class="{ on: status === 'CANCELED' }" @click="switchStatus('CANCELED')">已取消</button>
      <button :class="{ on: status === 'NO_SHOW' }" @click="switchStatus('NO_SHOW')">已爽约</button>
    </div>

    <div class="card pad-sm">
      <div v-if="!items.length" class="empty">
        <b>还没有试听记录</b>
        点右上角「预约试听」登记，或生成邀约链接让家长自己预约
      </div>
      <div v-else class="list">
        <div v-for="item in items" :key="item.id" class="item">
          <span class="avatar">{{ item.childName?.slice(0, 1) }}</span>
          <div class="main" style="cursor: pointer" @click="openDetail(item)">
            <div class="row" style="gap: 6px">
              <b class="small">{{ item.childName }}</b>
              <span class="tag" :class="tone(item.status)">{{ label(item.status) }}</span>
              <span class="tag tag-plain">{{ item.courseName || '未选课程' }}</span>
              <span v-if="item.teacherName" class="tag tag-plain">{{ item.teacherName }}</span>
            </div>
            <div class="small muted" style="margin-top: 3px">
              试听时间 {{ item.trialDate }} {{ item.startTime }}-{{ item.endTime }}
              <template v-if="item.phone"> · 家长电话 {{ item.phone }}</template>
              <template v-if="item.feedback"> · {{ item.feedback }}</template>
            </div>
          </div>
          <div class="row" style="gap: 5px">
            <button class="btn btn-sm btn-ghost" @click="openDetail(item)">详情</button>
            <button class="btn btn-sm btn-ghost" @click="openEdit(item)">编辑</button>
            <template v-if="item.status === 'BOOKED' || item.status === 'DONE'">
              <button class="btn btn-sm" @click="openDone(item)">记录反馈</button>
              <button v-if="item.status === 'BOOKED'" class="btn btn-sm btn-ghost" @click="markNoShow(item)">标记爽约</button>
              <button class="btn btn-sm btn-primary" :disabled="converting === item.id" @click="openConvert(item)">
                {{ converting === item.id ? '转化中…' : '转学员' }}
              </button>
            </template>
            <span v-else-if="item.status === 'CONVERTED'" class="small muted">已转学员 #{{ item.studentId }}</span>
          </div>
        </div>
      </div>
    </div>

    <Drawer :open="createOpen" title="预约试听" @close="createOpen = false">
      <div class="stack">
        <div class="field-row">
          <div class="field"><label>孩子姓名</label><input v-model="form.childName" class="input" placeholder="如 乐乐" /></div>
          <div class="field"><label>家长电话</label><input v-model="form.phone" class="input" placeholder="手机号" /></div>
        </div>
        <div class="field">
          <label>试听课程</label>
          <select v-model="form.courseId" class="select">
            <option :value="null">未选择</option>
            <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
          </select>
        </div>
        <div class="field-row">
          <div class="field"><label>试听老师</label>
            <select v-model="form.teacherId" class="select">
              <option :value="null">未指定</option>
              <option v-for="m in members" :key="m.id" :value="m.id">{{ m.name }}</option>
            </select>
          </div>
          <div class="field"><label>教室</label>
            <select v-model="form.roomId" class="select">
              <option :value="null">未指定</option>
              <option v-for="r in rooms" :key="r.id" :value="r.id">{{ r.name }}</option>
            </select>
          </div>
        </div>
        <div class="field-row">
          <div class="field"><label>试听日期</label><input v-model="form.trialDate" type="date" class="input" /></div>
          <div class="field"><label>开始时间</label><input v-model="form.startTime" type="time" class="input" /></div>
          <div class="field"><label>结束时间</label><input v-model="form.endTime" type="time" class="input" /></div>
        </div>
        <div class="info-line">试听结束后点「转学员」会自动建档并生成一张待补金额的报名单。</div>
        <div class="row">
          <button class="btn" @click="createOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.childName.trim()" @click="submitCreate">
            {{ saving ? '保存中…' : '保存预约' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="detailOpen" title="试听详情" @close="detailOpen = false">
      <div class="stack" v-if="detail">
        <div class="detail-head">
          <span class="avatar" style="width: 40px; height: 40px; font-size: 15px">{{ detail.childName?.slice(0, 1) }}</span>
          <div>
            <b style="font-size: 16px">{{ detail.childName }}</b>
            <div class="small muted">
              {{ detail.trialDate }} {{ detail.startTime }}-{{ detail.endTime }} · {{ label(detail.status) }}
            </div>
          </div>
        </div>
        <div class="kv">
          <div><span>家长电话</span><b>{{ detail.phone || '未填写' }}</b></div>
          <div><span>试听课程</span><b>{{ detail.courseName || '未选择' }}</b></div>
          <div><span>试听老师</span><b>{{ detail.teacherName || '未指定' }}</b></div>
          <div><span>教室</span><b>{{ roomName(detail.roomId) }}</b></div>
          <div><span>来源线索</span><b>{{ detail.leadName || (detail.leadId ? '线索 #' + detail.leadId : '直接预约') }}</b></div>
          <div><span>关联学员</span><b>{{ detail.studentName || (detail.studentId ? '学员 #' + detail.studentId : '未转化') }}</b></div>
          <div><span>创建人</span><b>{{ detail.createdByName || '-' }}</b></div>
          <div><span>创建时间</span><b>{{ (detail.createdAt || '').replace('T', ' ').slice(0, 16) }}</b></div>
        </div>
        <div class="field">
          <label>试听反馈</label>
          <div class="info-line" style="margin: 0">{{ detail.feedback || '还没有填写反馈' }}</div>
        </div>
        <div class="row">
          <button class="btn" @click="detailOpen = false">关闭</button>
          <span class="spacer"></span>
          <button class="btn" @click="openEdit(detail)">编辑试听信息</button>
          <button v-if="detail.status === 'BOOKED'" class="btn" :disabled="saving" @click="markArrived(detail)">
            今日到店
          </button>
          <button v-if="detail.status !== 'CONVERTED'" class="btn btn-primary" @click="openConvert(detail)">转学员</button>
        </div>
      </div>
      <div v-else class="empty">正在加载…</div>
    </Drawer>

    <Drawer :open="editOpen" title="编辑试听信息" @close="editOpen = false">
      <div class="stack">
        <div class="field-row">
          <div class="field"><label>孩子姓名</label><input v-model="editForm.childName" class="input" /></div>
          <div class="field"><label>家长电话</label><input v-model="editForm.phone" class="input" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>试听课程</label>
            <select v-model="editForm.courseId" class="select">
              <option :value="null">未选择</option>
              <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field"><label>试听状态</label>
            <select v-model="editForm.status" class="select">
              <option value="BOOKED">待试听</option>
              <option value="DONE">已试听</option>
              <option value="CANCELED">已取消</option>
            </select>
          </div>
        </div>
        <div class="field-row">
          <div class="field"><label>试听老师</label>
            <select v-model="editForm.teacherId" class="select">
              <option :value="null">未指定</option>
              <option v-for="m in members" :key="m.id" :value="m.id">{{ m.name }}</option>
            </select>
          </div>
          <div class="field"><label>教室</label>
            <select v-model="editForm.roomId" class="select">
              <option :value="null">未指定</option>
              <option v-for="r in rooms" :key="r.id" :value="r.id">{{ r.name }}</option>
            </select>
          </div>
        </div>
        <div class="field-row">
          <div class="field"><label>试听日期</label><input v-model="editForm.trialDate" type="date" class="input" /></div>
          <div class="field"><label>开始时间</label><input v-model="editForm.startTime" type="time" class="input" /></div>
          <div class="field"><label>结束时间</label><input v-model="editForm.endTime" type="time" class="input" /></div>
        </div>
        <div class="field"><label>试听反馈</label>
          <textarea v-model="editForm.feedback" class="input" rows="3" placeholder="如 课堂参与度高，家长关注时间安排"></textarea>
        </div>
        <div class="row">
          <button class="btn" @click="editOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !editForm.childName.trim()" @click="submitEdit">
            {{ saving ? '保存中…' : '保存修改' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="doneOpen" title="试听反馈" @close="doneOpen = false">
      <div class="stack" v-if="current">
        <div class="info-line">{{ current.childName }} · {{ current.trialDate }} {{ current.startTime }}</div>
        <div class="field"><label>试听反馈</label>
          <textarea v-model="feedback" class="input" rows="3" placeholder="如 课堂参与度高，家长关注时间安排"></textarea>
        </div>
        <div class="row">
          <button class="btn" @click="doneOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving" @click="submitDone">
            {{ saving ? '保存中…' : '标记已试听' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="convertOpen" title="转为正式学员" @close="convertOpen = false">
      <div class="stack" v-if="current">
        <div class="info-line">{{ current.childName }} · {{ current.trialDate }} {{ current.startTime }}</div>
        <div class="field">
          <label>分到班级（必选其一）</label>
          <select v-model="convertForm.classId" class="select" :disabled="convertForm.skipClass"
                  @change="convertForm.skipClass = false">
            <option :value="null">请选择班级</option>
            <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
          </select>
        </div>
        <label class="check">
          <input v-model="convertForm.skipClass" type="checkbox" @change="convertForm.skipClass && (convertForm.classId = null)" />
          暂不分班（生成「待分班」待办，分班后老师才能看到学员）
        </label>
        <div class="field-row">
          <div class="field"><label>应收金额（元）</label>
            <input v-model.number="convertForm.amount" type="number" min="0" class="input" placeholder="0" />
          </div>
          <div class="field"><label>本次已收（元）</label>
            <input v-model.number="convertForm.paid" type="number" min="0" class="input" placeholder="0" />
          </div>
          <div class="field"><label>收款方式</label>
            <select v-model="convertForm.payMethod" class="select">
              <option v-for="m in payMethods" :key="m.value" :value="m.value">{{ m.label }}</option>
            </select>
          </div>
        </div>
        <div v-if="unpaidHint" class="info-line">{{ unpaidHint }}</div>
        <div class="info-line">转化后自动生成报名单（未收款为待收款单），可到「收费与课时」补录金额、收款与课时。</div>
        <div class="row">
          <button class="btn" @click="convertOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="converting" @click="submitConvert">
            {{ converting ? '转化中…' : '确认转化' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="inviteOpen" title="对外试听邀约链接" @close="inviteOpen = false">
      <div class="stack">
        <div class="info-line">把链接发给家长（微信、短信都行），家长不用登录就能选时间预约，提交后直接出现在试听列表。</div>
        <div class="field"><label>链接标题</label><input v-model="inviteForm.title" class="input" placeholder="如 少儿英语免费试听课" /></div>
        <div class="field-row">
          <div class="field"><label>试听课程</label>
            <select v-model="inviteForm.courseId" class="select">
              <option :value="null">不限定</option>
              <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field"><label>试听老师</label>
            <select v-model="inviteForm.teacherId" class="select">
              <option :value="null">不限定</option>
              <option v-for="m in members" :key="m.id" :value="m.id">{{ m.name }}</option>
            </select>
          </div>
        </div>
        <div class="field"><label>有效期（天）</label><input v-model.number="inviteForm.expireDays" type="number" min="1" max="365" class="input" /></div>
        <div class="row">
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="inviteSaving" @click="submitInvite">
            {{ inviteSaving ? '生成中…' : '生成邀约链接' }}
          </button>
        </div>

        <div class="card pad-sm" style="background: var(--paper)">
          <div class="row">
            <b class="card-title">已生成的链接</b>
            <span class="spacer"></span>
            <span class="small muted">{{ invites.length }} 个</span>
          </div>
          <div v-if="!invites.length" class="empty" style="padding: 16px 0">还没有邀约链接</div>
          <div v-else class="invite-list">
            <div v-for="inv in invites" :key="inv.id" class="invite-item">
              <div class="main">
                <div class="row" style="gap: 6px">
                  <b class="small">{{ inv.title }}</b>
                  <span class="tag" :class="inv.enabled === 1 && !inv.expired ? 'tag-jade' : 'tag-plain'">
                    {{ inv.enabled !== 1 ? '已停用' : inv.expired ? '已过期' : '生效中' }}
                  </span>
                  <span class="tag tag-plain">已预约 {{ inv.usedCount }}</span>
                </div>
                <div class="small muted" style="margin-top: 2px">
                  {{ inv.courseName || '不限定课程' }} · {{ inv.teacherName || '不指定老师' }}
                  · 有效期至 {{ (inv.expireAt || '').replace('T', ' ').slice(0, 10) }}
                </div>
                <div class="small" style="color: var(--pine); word-break: break-all">{{ inviteUrl(inv.token) }}</div>
              </div>
              <div class="row" style="gap: 4px">
                <button class="btn btn-sm" @click="copyInvite(inv)">复制</button>
                <button class="btn btn-sm btn-ghost" @click="toggleInvite(inv)">{{ inv.enabled === 1 ? '停用' : '启用' }}</button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const router = useRouter()
const auth = useAuthStore()
// 老师没有收费与课时权限，转化成功后不跳订单页，避免被守卫弹无权限
const canSeeOrders = ['BOSS', 'SALES', 'PLATFORM_ADMIN'].includes(auth.user?.role)
const toast = ref('')
const refreshing = ref(false)
const status = ref('ALL')
const items = ref([])
const courses = ref([])
const classes = ref([])
const members = ref([])
const rooms = ref([])
const createOpen = ref(false)
const doneOpen = ref(false)
const convertOpen = ref(false)
const detailOpen = ref(false)
const editOpen = ref(false)
const inviteOpen = ref(false)
const convertForm = reactive({ classId: null, skipClass: false, amount: 0, paid: 0, payMethod: 'WECHAT' })
const payMethods = [
  { value: 'WECHAT', label: '微信' },
  { value: 'ALIPAY', label: '支付宝' },
  { value: 'CASH', label: '现金' },
  { value: 'CARD', label: '刷卡' },
  { value: 'TRANSFER', label: '银行转账' }
]
const saving = ref(false)
const inviteSaving = ref(false)
const converting = ref(null)
const current = ref(null)
const detail = ref(null)
const feedback = ref('')
const invites = ref([])
const inviteForm = reactive({ title: '免费试听课预约', courseId: null, teacherId: null, expireDays: 30 })

const today = () => {
  const d = new Date()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return d.getFullYear() + '-' + m + '-' + day
}
const form = reactive({
  childName: '', phone: '', courseId: null, teacherId: null, roomId: null,
  trialDate: today(), startTime: '18:00', endTime: '19:00'
})
const editForm = reactive({
  id: null, childName: '', phone: '', courseId: null, teacherId: null, roomId: null,
  trialDate: '', startTime: '', endTime: '', status: 'BOOKED', feedback: ''
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}
const label = (s) => ({
  BOOKED: '待试听', DONE: '已试听', CONVERTED: '已转化', CANCELED: '已取消', NO_SHOW: '已爽约'
}[s] || s)
const tone = (s) => ({
  BOOKED: 'tag-jade', DONE: 'tag-amber', CONVERTED: 'tag-plain', CANCELED: 'tag-plain', NO_SHOW: 'tag-cinnabar'
}[s] || 'tag-plain')
const roomName = (id) => (rooms.value.find((r) => r.id === id) || {}).name || '未指定'

// 返回是否加载成功，供刷新按钮判断是否提示「已刷新」
const load = async () => {
  try {
    items.value = await api.trials({ status: status.value })
    return true
  } catch (e) {
    notify(e.message)
    return false
  }
}

// 刷新按钮：刷新期间禁用并改文案，结束后给出提示
const refresh = async () => {
  if (refreshing.value) return
  refreshing.value = true
  try {
    if (await load()) notify('已刷新')
  } finally {
    refreshing.value = false
  }
}
const switchStatus = (value) => {
  status.value = value
  load()
}

const openCreate = () => {
  Object.assign(form, {
    childName: '', phone: '', courseId: null, teacherId: null, roomId: null,
    trialDate: today(), startTime: '18:00', endTime: '19:00'
  })
  createOpen.value = true
}

// 提交前预检：老师 / 教室 / 家长电话任一维度缺失会返回提示，冲突直接给 409 文案，避免等后端打回
const precheckConflict = async (payload, id) => {
  try {
    const res = await api.trialConflictCheck({ ...payload, id })
    if ((res.conflicts || []).length) {
      notify(res.conflicts[0])
      return false
    }
    if ((res.warnings || []).length) notify(res.warnings[0])
    return true
  } catch (e) {
    // 预检失败不阻断提交：创建 / 改期接口本身仍会再校验一次
    return true
  }
}

const submitCreate = async () => {
  saving.value = true
  try {
    const ok = await precheckConflict({
      teacherId: form.teacherId,
      roomId: form.roomId,
      date: form.trialDate,
      startTime: form.startTime,
      endTime: form.endTime,
      phone: form.phone
    }, null)
    if (!ok) return
    await api.createTrial({ ...form, trialDate: form.trialDate })
    notify('试听已预约')
    createOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openDetail = async (item) => {
  detail.value = null
  detailOpen.value = true
  try {
    detail.value = await api.trial(item.id)
  } catch (e) {
    notify(e.message)
    detailOpen.value = false
  }
}

const openEdit = (item) => {
  const data = item || {}
  Object.assign(editForm, {
    id: data.id,
    childName: data.childName || '',
    phone: data.phone || '',
    courseId: data.courseId || null,
    teacherId: data.teacherId || null,
    roomId: data.roomId || null,
    trialDate: data.trialDate || today(),
    startTime: data.startTime || '18:00',
    endTime: data.endTime || '19:00',
    status: data.status === 'CONVERTED' ? 'DONE' : data.status || 'BOOKED',
    feedback: data.feedback || ''
  })
  detailOpen.value = false
  editOpen.value = true
}

const submitEdit = async () => {
  saving.value = true
  try {
    if (editForm.status !== 'CANCELED') {
      const ok = await precheckConflict({
        teacherId: editForm.teacherId,
        roomId: editForm.roomId,
        date: editForm.trialDate,
        startTime: editForm.startTime,
        endTime: editForm.endTime,
        phone: editForm.phone
      }, editForm.id)
      if (!ok) return
    }
    await api.updateTrial(editForm.id, {
      childName: editForm.childName,
      phone: editForm.phone,
      courseId: editForm.courseId,
      teacherId: editForm.teacherId,
      roomId: editForm.roomId,
      trialDate: editForm.trialDate,
      startTime: editForm.startTime,
      endTime: editForm.endTime,
      status: editForm.status,
      feedback: editForm.feedback
    })
    notify('试听信息已更新')
    editOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 爽约：家长 / 孩子未到店，标记后线索跟进任务回到当天重新邀约
const markNoShow = async (item) => {
  if (!window.confirm(`确认将 ${item.childName} 的试听标记为爽约？标记后仍可改期重新邀约。`)) return
  saving.value = true
  try {
    await api.updateTrial(item.id, { status: 'NO_SHOW' })
    notify('已标记爽约，请当天重新邀约')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openDone = (item) => {
  current.value = item
  feedback.value = item.feedback || ''
  doneOpen.value = true
}

const submitDone = async () => {
  saving.value = true
  try {
    await api.updateTrial(current.value.id, { status: 'DONE', feedback: feedback.value })
    notify('已记录试听反馈')
    doneOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 今日到店：只把试听标记完成，线索阶段由后端自动推进到「已到店」；
// 不新建排课、不扣课时，到店后直接点「转学员」一键建档
const markArrived = async (item) => {
  saving.value = true
  try {
    await api.updateTrial(item.id, { status: 'DONE' })
    notify('已标记到店，可继续「转学员」一键建档')
    detailOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openConvert = (item) => {
  current.value = item
  Object.assign(convertForm, { classId: null, skipClass: false, amount: 0, paid: 0, payMethod: 'WECHAT' })
  detailOpen.value = false
  convertOpen.value = true
}

// 没收到钱也能转化，只是订单会挂成待收款单，提示顾问稍后补录
const unpaidHint = computed(() => {
  if ((Number(convertForm.paid) || 0) > 0) return ''
  return (Number(convertForm.amount) || 0) > 0
    ? '未收款：订单会记为待收款，可稍后补录收款'
    : '未收款，可稍后补录（0 元不影响转化）'
})

const submitConvert = async () => {
  if (!convertForm.skipClass && !convertForm.classId) {
    notify('请选择要分入的班级，或勾选「暂不分班」')
    return
  }
  converting.value = current.value.id
  try {
    const result = await api.convertTrial(current.value.id, {
      classId: convertForm.skipClass ? null : convertForm.classId,
      skipClass: convertForm.skipClass,
      amount: Number(convertForm.amount) || 0,
      paid: Number(convertForm.paid) || 0,
      payMethod: convertForm.payMethod
    })
    convertOpen.value = false
    await load()
    notify(result.needsClass
      ? '已建档，并生成「待分班」待办'
      : `已转学员并入班，报名单 ${result.orderNo}`)
    if (canSeeOrders) {
      router.push({ path: '/pc/orders', query: { filter: 'ENROLL_UNPAID' } })
    }
  } catch (e) {
    notify(e.message)
  } finally {
    converting.value = null
  }
}

const inviteUrl = (token) => `${location.origin}${import.meta.env.BASE_URL}trial/${token}`

const openInvite = async () => {
  inviteOpen.value = true
  await loadInvites()
}

const loadInvites = async () => {
  try {
    invites.value = await api.trialInvites()
  } catch (e) {
    notify(e.message)
  }
}

const submitInvite = async () => {
  inviteSaving.value = true
  try {
    const created = await api.createTrialInvite({ ...inviteForm })
    await loadInvites()
    await copyText(inviteUrl(created.token))
    notify('邀约链接已生成，已复制到剪贴板')
  } catch (e) {
    notify(e.message)
  } finally {
    inviteSaving.value = false
  }
}

const copyText = async (text) => {
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch (e) { /* 降级到 execCommand */ }
  try {
    const input = document.createElement('textarea')
    input.value = text
    input.style.position = 'fixed'
    input.style.opacity = '0'
    document.body.appendChild(input)
    input.select()
    document.execCommand('copy')
    document.body.removeChild(input)
    return true
  } catch (e) {
    return false
  }
}

const copyInvite = async (inv) => {
  const ok = await copyText(inviteUrl(inv.token))
  notify(ok ? '邀约链接已复制，可直接发给家长' : '复制失败，请手动选择链接复制')
}

const toggleInvite = async (inv) => {
  try {
    await api.toggleTrialInvite(inv.id, inv.enabled === 1 ? 0 : 1)
    await loadInvites()
    notify(inv.enabled === 1 ? '链接已停用' : '链接已启用')
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  try {
    const [courseList, memberList, roomList, classList] = await Promise.all([
      api.courses(), api.members(), api.classrooms(), api.classes()
    ])
    courses.value = courseList
    members.value = memberList
    rooms.value = roomList
    classes.value = classList
  } catch (e) { /* ignore */ }
  await load()
})
</script>

<style scoped>
.list { display: flex; flex-direction: column; gap: 8px; }
.item { display: flex; align-items: center; gap: 10px; border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: var(--card); }
.main { flex: 1; min-width: 0; }
.avatar { width: 30px; height: 30px; border-radius: 50%; background: var(--jade-soft); color: var(--pine-deep); display: grid; place-items: center; font-size: 12px; flex: none; }
.detail-head { display: flex; align-items: center; gap: 10px; }
.kv { display: grid; grid-template-columns: 1fr 1fr; gap: 8px 12px; background: var(--paper); border-radius: var(--r-sm); padding: 12px; }
.kv > div { display: flex; flex-direction: column; gap: 2px; }
.kv span { font-size: 11px; color: var(--ink-3); }
.kv b { font-size: 13px; font-weight: 600; }
.invite-list { display: flex; flex-direction: column; gap: 8px; margin-top: 8px; max-height: 340px; overflow-y: auto; }
.invite-item { display: flex; gap: 8px; align-items: flex-start; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 10px; }
.invite-item .main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
@media (max-width: 860px) {
  .item { flex-wrap: wrap; align-items: flex-start; }
  .item > .row { width: 100%; justify-content: flex-end; margin-top: 2px; }
  .seg button { flex: 1 0 auto; }
  .kv { grid-template-columns: 1fr; }
}
</style>
