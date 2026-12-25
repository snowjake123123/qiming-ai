<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">待办</div>
        <div class="page-sub">审批 / 教务 / 财务 / 合同，凡是需要我处理的事都在这里；点「去处理」直达对应页面或抽屉</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="refreshing" :aria-busy="refreshing" @click="refresh">
          {{ refreshing ? '刷新中…' : '刷新' }}
        </button>
        <button class="btn btn-sm btn-primary" @click="openCreate"><Icon name="plus" :size="14" /> 新建待办</button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">待处理</div>
        <div class="m-value">{{ summary.todo.total }}<small>条</small></div>
        <div class="m-hint muted">与侧栏 badge、工作台卡同源</div>
      </div>
      <div class="metric accent">
        <div class="m-label">已逾期</div>
        <div class="m-value">{{ summary.todo.overdue }}<small>条</small></div>
        <div class="m-hint muted">超 24 小时自动升级给校长</div>
      </div>
      <div class="metric">
        <div class="m-label">审批待处理</div>
        <div class="m-value">{{ summary.todo.byCategory.APPROVAL || 0 }}<small>条</small></div>
        <div class="m-hint muted">请假 / 退费 / 异动 / 赠课</div>
      </div>
      <div class="metric">
        <div class="m-label">今日到期</div>
        <div class="m-value">{{ counts.today }}<small>条</small></div>
        <div class="m-hint muted">今天需要跟完</div>
      </div>
    </div>

    <div class="seg" style="margin-bottom: 10px">
      <button :class="{ on: category === 'ALL' }" @click="setCategory('ALL')">全部 ({{ summary.todo.total }})</button>
      <button v-for="c in categories" :key="c.value" :class="{ on: category === c.value }" @click="setCategory(c.value)">
        {{ c.label }} ({{ summary.todo.byCategory[c.value] || 0 }})
      </button>
    </div>

    <div class="seg" style="margin-bottom: 14px">
      <button :class="{ on: tab === 'PENDING' }" @click="tab = 'PENDING'">待处理</button>
      <button :class="{ on: tab === 'OVERDUE' }" @click="tab = 'OVERDUE'">已逾期 ({{ summary.todo.overdue }})</button>
      <button :class="{ on: tab === 'DONE' }" @click="tab = 'DONE'">已完成 ({{ counts.done }})</button>
      <button :class="{ on: tab === 'ALL' }" @click="tab = 'ALL'">全部</button>
    </div>

    <div class="card pad-sm">
      <div v-if="!visible.length" class="empty">
        <b>没有待办</b>
        {{ category === 'APPROVAL' ? '请假、退费、学员异动提交后会出现在这里' : 'AI 转人工、低分回访、家长会跟进与课时不足会自动生成待办' }}
      </div>
      <div v-else class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>类型</th>
              <th>待办</th>
              <th>负责人</th>
              <th>校区</th>
              <th>截止</th>
              <th>状态</th>
              <th style="width: 190px">操作</th>
            </tr>
          </thead>
          <tbody>
            <template v-for="todo in visible" :key="todo.id">
              <tr>
                <td><span class="tag" :class="typeTone(todo)">{{ typeLabel(todo) }}</span></td>
                <td>
                  <b class="small">{{ todo.title }}</b>
                  <div class="small muted" style="margin-top: 2px">{{ todo.content }}</div>
                </td>
                <td class="small">{{ todo.assigneeName || '未分配' }}</td>
                <td class="small">{{ todo.campusName || '—' }}</td>
                <td class="mono small">
                  {{ (todo.dueAt || '').replace('T', ' ').slice(0, 16) || '—' }}
                  <span v-if="todo.overdue" class="tag tag-cinnabar" style="margin-left: 4px">逾期 {{ todo.overdueHours }}h</span>
                  <div v-if="todo.createdAt" class="small muted" style="font-family: var(--font-body); margin-top: 2px">
                    创建 {{ (todo.createdAt || '').replace('T', ' ').slice(5, 16) }}
                  </div>
                </td>
                <td>
                  <span class="tag" :class="todo.status === 'DONE' ? 'tag-jade' : 'tag-amber'">
                    {{ todo.status === 'DONE' ? '已完成' : '待处理' }}
                  </span>
                </td>
                <td>
                  <!-- 去处理：后端给 target.path，前端只按它跳，不再各处硬编码路由 -->
                  <button v-if="todo.status !== 'DONE' && todo.target?.path && !isPendingClass(todo)"
                          class="btn btn-sm btn-pine" @click="goHandle(todo)">去处理</button>
                  <!-- 待分班：就地选班，分班成功后后端自动收掉这条待办 -->
                  <button v-if="todo.status !== 'DONE' && canAssign && isPendingClass(todo)"
                          class="btn btn-sm btn-pine" @click="startAssign(todo)">
                    {{ assignTodo && assignTodo.id === todo.id ? '收起' : '选班' }}
                  </button>
                  <button v-if="todo.status !== 'DONE'" class="btn btn-sm" :disabled="working"
                          @click="complete(todo)">标记完成</button>
                  <span v-if="todo.status === 'DONE'" class="small muted">
                    {{ (todo.doneAt || '').replace('T', ' ').slice(5, 16) }}
                  </span>
                </td>
              </tr>
              <tr v-if="assignTodo && assignTodo.id === todo.id">
                <td colspan="7" style="text-align: left; background: var(--table-hover); padding: 10px 12px">
                  <div class="assign-box">
                    <span class="small muted">选择要分入的班级：</span>
                    <select v-model="assignClassId" class="select" style="max-width: 300px">
                      <option :value="null">请选择要分入的班级</option>
                      <option v-for="c in classes" :key="c.id" :value="c.id">
                        {{ c.name }}{{ c.capacity ? '（' + (c.studentCount || 0) + '/' + c.capacity + '）' : '' }}
                      </option>
                    </select>
                    <span v-if="!classes.length" class="small muted">还没有班级，请先到「班级与排课」建班后再分班</span>
                    <button class="btn btn-sm" :disabled="assigning" @click="cancelAssign">取消</button>
                    <button class="btn btn-sm btn-primary" :disabled="!assignClassId || assigning" @click="confirmAssign">
                      {{ assigning ? '分班中…' : '分班并完成' }}
                    </button>
                  </div>
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
    </div>

    <Drawer :open="createOpen" title="新建待办" @close="createOpen = false">
      <div class="stack">
        <div class="field"><label>标题</label><input v-model="form.title" class="input" placeholder="如 回访本周试听未报名家长" /></div>
        <div class="field"><label>内容</label><textarea v-model="form.content" class="input" rows="3" placeholder="补充背景，方便负责人直接跟进"></textarea></div>
        <div class="field">
          <label>负责人</label>
          <select v-model="form.assigneeId" class="select">
            <option :value="null">不指定</option>
            <option v-for="u in assigneeOptions" :key="u.id" :value="u.id">{{ u.name }}</option>
          </select>
          <div v-if="!canPickAssignee" class="small muted" style="margin-top: 4px">
            当前角色没有员工列表权限，负责人只能在本人与已有待办负责人中选择
          </div>
        </div>
        <div class="field"><label>截止时间</label><input v-model="form.dueAt" type="datetime-local" class="input" /></div>
        <div class="info-line">未填写截止时间默认明天；逾期超过 24 小时未完成会自动升级给校长。</div>
        <div class="row">
          <button class="btn" @click="createOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.title" @click="submitCreate">
            {{ saving ? '提交中…' : '创建待办' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
// 员工列表接口只有校长 / 平台管理员有权限，其他角色请求会 403，这里直接不请求
const canPickAssignee = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
// 待分班选班与员工列表同权限：只放给校长 / 平台管理员，其他角色不显示也不请求班级
const canAssign = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

const items = ref([])
const staff = ref([])
// 待分班选班面板：一次只展开一条，选班确认即分班并完成待办
const classes = ref([])
const assignTodo = ref(null)
const assignClassId = ref(null)
const assigning = ref(false)
const tab = ref('PENDING')
const category = ref('ALL')
const working = ref(false)
const saving = ref(false)
const createOpen = ref(false)
const toast = ref('')
const refreshing = ref(false)
const form = reactive({ title: '', content: '', assigneeId: null, dueAt: '' })
// 待办与消息计数的唯一来源：/api/workbench/summary
const summary = reactive({ todo: { total: 0, overdue: 0, byCategory: {} }, message: { unread: 0 } })

const categories = [
  { value: 'APPROVAL', label: '审批' },
  { value: 'TEACHING', label: '教务' },
  { value: 'FINANCE', label: '财务' },
  { value: 'CONTRACT', label: '合同' }
]

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const today = () => {
  const d = new Date()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return d.getFullYear() + '-' + m + '-' + day
}

const counts = computed(() => {
  const pending = items.value.filter((t) => t.status !== 'DONE')
  const todayDue = pending.filter((t) => !t.overdue && String(t.dueAt || '').startsWith(today()))
  return {
    today: todayDue.length,
    done: items.value.filter((t) => t.status === 'DONE').length
  }
})

// 分类在前、状态在后：先选「审批 / 教务 / 财务 / 合同」，再看待处理 / 已逾期 / 已完成
const visible = computed(() => {
  let rows = items.value
  if (category.value !== 'ALL') rows = rows.filter((t) => t.category === category.value)
  if (tab.value === 'ALL') return rows
  if (tab.value === 'DONE') return rows.filter((t) => t.status === 'DONE')
  if (tab.value === 'OVERDUE') return rows.filter((t) => t.status !== 'DONE' && t.overdue)
  return rows.filter((t) => t.status !== 'DONE')
})

const typeName = (type) => ({
  // 审批
  LEAVE_APPROVAL: '请假审批',
  REFUND_APPROVAL: '退费审批',
  STUDENT_CHANGE_APPROVAL: '学员异动',
  ORDER_GIFT_APPROVAL: '赠课审批',
  GIFT_REVOKE_APPROVAL: '赠课撤销',
  // 合同
  CONTRACT_SIGN_PENDING: '合同待签',
  CONTRACT_REGENERATE: '合同待重签',
  CONTRACT_RENEW: '合同待续签',
  // 财务
  PAY_RECONCILE_DIFF: '对账差异',
  PAY_UNCLAIMED: '待认领支付',
  PAY_REFUND_FAILED: '退款失败',
  PAYMENT_LOCKED_MONTH: '锁定月收款',
  PAYROLL_CONFIRM: '课酬确认',
  ORDER_AMOUNT_PENDING: '待收款',
  MSG_SEND_ALERT: '消息异常',
  AI_CREDIT_ALERT: '积分预警',
  // 教务
  LESSON_ROLLCALL_MISSED: '未点名',
  LESSON_FINISH_PENDING: '待结课',
  MAKEUP_PENDING: '待补课',
  ATTENDANCE_EXCEPTION: '考勤异常',
  ASSESSMENT_FAILED: '测验失败',
  NOTICE_SEND_FAILED: '提醒发送失败',
  PAYMENT_RECEIVED: '待分班',
  RENEWAL_SUPPORT: '续费跟进',
  DORMANT_WAKE: '沉睡唤醒',
  WECOM_INHERIT_READD: '企微客户重新添加',
  STAFF_LEAVE_HANDOVER: '企微离职交接',
  TRIAL_NO_SHOW: '试听未到',
  AI_HANDOFF: '转人工',
  QUALITY_RISK_ALERT: '质检风险',
  QUALITY_FOLLOW: '质检跟进',
  HANDOVER: '交接待跟进',
  AI_HANDOFF_PARENT: '转人工',
  SURVEY_FOLLOWUP: '低分回访',
  PARENT_MEETING: '家长会跟进',
  LESSON_OVERDRAFT: '课时不足',
  TODO_ESCALATED: '超时升级',
  MANUAL: '手动待办'
}[type] || '待办')

const typeClass = (type) => ({
  LEAVE_APPROVAL: 'tag-jade',
  REFUND_APPROVAL: 'tag-amber',
  STUDENT_CHANGE_APPROVAL: 'tag-cinnabar',
  ORDER_GIFT_APPROVAL: 'tag-amber',
  GIFT_REVOKE_APPROVAL: 'tag-cinnabar',
  CONTRACT_SIGN_PENDING: 'tag-amber',
  CONTRACT_REGENERATE: 'tag-amber',
  CONTRACT_RENEW: 'tag-amber',
  AI_HANDOFF: 'tag-cinnabar',
  SURVEY_FOLLOWUP: 'tag-amber',
  LESSON_OVERDRAFT: 'tag-cinnabar',
  PARENT_MEETING: 'tag-jade',
  TODO_ESCALATED: 'tag-cinnabar'
}[type] || 'tag-plain')

// 待分班待办沿用通用待办类型，靠「STUDENT + 待分班标题」识别，行内可直接选班
const isPendingClass = (todo) => todo.type === 'MANUAL' && todo.refType === 'STUDENT'
  && !!todo.refId && String(todo.title || '').startsWith('待分班')

const typeLabel = (todo) => (isPendingClass(todo) ? '待分班' : typeName(todo.type))
const typeTone = (todo) => (isPendingClass(todo) ? 'tag-amber' : typeClass(todo.type))

// 去处理：只按后端 target.path 跳转（退费落到退费台账的审批抽屉，字段完整可一次通过）
const goHandle = (todo) => {
  const path = todo.target?.path
  if (!path) return
  router.push(path)
}

const setCategory = (value) => {
  category.value = value
}

// 班级列表按需加载：只有校长 / 平台管理员会请求
const loadClasses = async () => {
  try {
    classes.value = (await api.classes()) || []
  } catch (e) {
    classes.value = []
  }
}

const startAssign = (todo) => {
  if (assignTodo.value && assignTodo.value.id === todo.id) {
    cancelAssign()
    return
  }
  assignTodo.value = todo
  assignClassId.value = null
  if (!classes.value.length) loadClasses()
}

const cancelAssign = () => {
  assignTodo.value = null
  assignClassId.value = null
}

const confirmAssign = async () => {
  if (!assignTodo.value || !assignClassId.value || assigning.value) return
  assigning.value = true
  try {
    const data = await api.assignStudentClass(assignTodo.value.refId, assignClassId.value)
    notify(`已分到「${data.className || '班级'}」`)
    cancelAssign()
    // 分班成功后后端会自动收掉这条待分班待办，重拉列表后计数一起更新
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    assigning.value = false
  }
}

// 无员工列表权限时，负责人下拉改用待办数据里已有的 assigneeName，避免额外请求 403 接口
const assigneeOptions = computed(() => {
  if (canPickAssignee.value) return staff.value
  const map = new Map()
  if (auth.user?.id) {
    map.set(auth.user.id, { id: auth.user.id, name: (auth.user.name || '我') + '（我）' })
  }
  items.value.forEach((todo) => {
    if (todo.assigneeId && todo.assigneeName && !map.has(todo.assigneeId)) {
      map.set(todo.assigneeId, { id: todo.assigneeId, name: todo.assigneeName })
    }
  })
  return [...map.values()]
})

const loadSummary = async () => {
  try {
    const data = await api.workbenchSummary()
    summary.todo = data?.todo || { total: 0, overdue: 0, byCategory: {} }
    summary.message = data?.message || { unread: 0 }
  } catch (e) {
    /* 汇总失败时保留上一次数字，不影响列表 */
  }
}

// 返回是否加载成功，供刷新按钮判断是否提示「已刷新」
const load = async () => {
  try {
    items.value = await api.todos({ status: 'ALL' })
    await loadSummary()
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

const complete = async (todo) => {
  working.value = true
  try {
    await api.todoDone(todo.id)
    notify('已完成')
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    working.value = false
  }
}

const openCreate = async () => {
  createOpen.value = true
  if (!canPickAssignee.value) {
    // 招生顾问 / 老师新建待办默认指派给自己，否则创建后自己列表里看不到
    form.assigneeId = auth.user?.id ?? null
    return
  }
  if (staff.value.length) return
  try {
    const data = await api.staff()
    staff.value = data?.items || []
  } catch (e) {
    staff.value = []
  }
}

const submitCreate = async () => {
  saving.value = true
  try {
    const payload = { title: form.title, content: form.content, assigneeId: form.assigneeId }
    if (form.dueAt) payload.dueAt = form.dueAt.replace('T', ' ').slice(0, 16)
    await api.createTodo(payload)
    notify('待办已创建')
    createOpen.value = false
    form.title = ''
    form.content = ''
    form.assigneeId = null
    form.dueAt = ''
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 旧审批中心 302 到 /pc/todos?tab=approval：直接落在审批 Tab
const applyQueryTab = () => {
  const queryTab = String(route.query.tab || '').toLowerCase()
  if (queryTab === 'approval') category.value = 'APPROVAL'
  else if (['teaching', 'finance', 'contract'].includes(queryTab)) category.value = queryTab.toUpperCase()
  else category.value = 'ALL'
}

onMounted(() => {
  applyQueryTab()
  load()
  if (canAssign.value) loadClasses()
})

watch(() => route.query.tab, applyQueryTab)
</script>

<style scoped>
/* 展开的分班行：下拉与按钮排成一行，窄屏自动换行 */
.assign-box { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
</style>
