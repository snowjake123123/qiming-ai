<template>
  <div class="m-page">
    <div class="row" style="margin-bottom: 12px">
      <div class="chip-tabs" style="flex: 1; overflow-x: auto">
        <button v-for="t in tabs" :key="t.value" :class="{ on: status === t.value }" @click="status = t.value">
          {{ t.label }}
        </button>
      </div>
      <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
    </div>

    <div class="trial-summary">
      <span><b>{{ stats.today }}</b>今日待试听</span>
      <span><b class="danger">{{ stats.overdue }}</b>已逾期</span>
      <span><b>{{ stats.pendingFeedback }}</b>待反馈</span>
    </div>

    <div class="m-list">
      <button v-for="item in items" :key="item.id" class="m-row trial"
              :class="{ today: isToday(item), overdue: isOverdue(item) }" @click="openDetail(item)">
        <div class="date">
          <b class="mono">{{ (item.trialDate || '').slice(5) }}</b>
          <span>{{ item.startTime || '--:--' }}</span>
        </div>
        <div class="meta">
          <b>
            {{ item.childName }}
            <span v-if="isToday(item)" class="tag tag-cinnabar">今日</span>
            <span v-else-if="isOverdue(item)" class="tag tag-amber">逾期</span>
          </b>
          <span>{{ item.courseName || '未选课程' }} · {{ item.teacherName || '待定老师' }}</span>
          <span class="small muted">{{ item.phone || '未留电话' }}</span>
        </div>
        <span class="tag" :class="tone(item.status)">{{ label(item.status) }}</span>
      </button>
      <div v-if="!items.length" class="empty">
        <b>还没有试听预约</b>
        可在电脑版新建试听，或把邀约链接发给家长自助预约
      </div>
    </div>

    <button class="btn btn-primary btn-block" style="margin-top: 12px" @click="openCreate">
      <Icon name="plus" :size="15" /> 新建试听预约
    </button>
    <button class="btn btn-block" style="margin-top: 8px" @click="openInvite">
      <Icon name="send" :size="15" /> 生成对外试听邀约链接
    </button>

    <!-- 新建试听：与电脑版共用 POST /trials 接口，手机上直接约 -->
    <Teleport to="body">
      <div v-if="createOpen" class="sheet-mask" @click.self="createOpen = false">
        <div class="sheet" role="dialog" aria-modal="true" aria-labelledby="trial-create-title">
          <div class="sheet-grip"></div>
          <div class="row">
            <b id="trial-create-title" style="font-size: 16px">新建试听预约</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" aria-label="关闭新建试听" @click="createOpen = false"><Icon name="close" :size="15" /></button>
          </div>
          <div class="field" style="margin-top: 12px">
            <label>学员 / 孩子</label>
            <input v-model="createForm.childName" class="input" maxlength="20" placeholder="孩子姓名" />
          </div>
          <div class="field" style="margin-top: 10px">
            <label>家长电话</label>
            <input v-model="createForm.phone" class="input" type="tel" maxlength="11" inputmode="numeric" placeholder="手机号" />
          </div>
          <div class="field" style="margin-top: 10px">
            <label>试听课程（可不选）</label>
            <select v-model="createForm.courseId" class="select">
              <option :value="null">不指定课程</option>
              <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>试听日期</label>
            <input v-model="createForm.trialDate" class="input" type="date" />
          </div>
          <div class="row" style="margin-top: 10px">
            <div class="field" style="flex: 1">
              <label>开始时间</label>
              <input v-model="createForm.startTime" class="input" type="time" />
            </div>
            <div class="field" style="flex: 1">
              <label>结束时间</label>
              <input v-model="createForm.endTime" class="input" type="time" />
            </div>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>备注（选填）</label>
            <textarea v-model="createForm.remark" class="textarea" placeholder="例如：家长希望周末上午，孩子 5 岁"></textarea>
          </div>
          <button class="btn btn-primary btn-block" style="margin-top: 12px"
                  :disabled="saving || !createForm.childName.trim() || !createForm.trialDate" @click="submitCreate">
            {{ saving ? '保存中…' : '保存预约' }}
          </button>
          <div v-if="!createForm.childName.trim()" class="disabled-reason">请先填写孩子姓名</div>
          <div v-else-if="!createForm.trialDate" class="disabled-reason">请选择试听日期</div>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="inviteOpen" class="sheet-mask" @click.self="inviteOpen = false">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <b style="font-size: 16px">生成试听邀约链接</b>
          <div class="small muted" style="margin-top: 4px">选择渠道后，家长通过链接预约会自动记到该渠道，渠道报表能看清来源</div>
          <div class="field" style="margin-top: 12px">
            <label>归属渠道（可不选）</label>
            <select v-model="inviteForm.channelCode" class="select">
              <option value="">不指定渠道</option>
              <option v-for="c in inviteForm.channels" :key="c.code" :value="c.code">{{ c.name }}（{{ c.code }}）</option>
            </select>
          </div>
          <div class="row" style="margin-top: 14px">
            <button class="btn" @click="inviteOpen = false">取消</button>
            <span class="spacer"></span>
            <button class="btn btn-pine" @click="createInvite">生成链接</button>
          </div>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="current" class="sheet-mask" @click.self="current = null">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <div>
              <b style="font-size: 17px">{{ current.childName }}</b>
              <div class="small muted">{{ current.trialDate }} {{ current.startTime }}-{{ current.endTime }}</div>
            </div>
            <span class="spacer"></span>
            <span class="tag" :class="tone(current.status)">{{ label(current.status) }}</span>
          </div>
          <div class="kv">
            <div><span>联系电话</span><b>{{ current.phone || '未填写' }}</b></div>
            <div><span>试听课程</span><b>{{ current.courseName || '未选择' }}</b></div>
            <div><span>试听老师</span><b>{{ current.teacherName || '待定' }}</b></div>
          </div>

          <div class="m-sec">试听反馈</div>
          <textarea v-model="feedback" class="textarea" placeholder="记录家长关注点、孩子表现与下一步跟进"></textarea>

          <div class="row" style="margin-top: 12px">
            <button v-if="current.status === 'BOOKED'" class="btn btn-sm" @click="setStatus('DONE')">
              {{ isToday(current) ? '今日到店' : '标记已试听' }}
            </button>
            <button v-if="current.status === 'BOOKED'" class="btn btn-sm" @click="setStatus('NO_SHOW')">标记爽约</button>
            <button v-if="current.status === 'BOOKED'" class="btn btn-sm" @click="setStatus('CANCELED')">取消预约</button>
            <button class="btn btn-sm" @click="copyInvite">复制邀约链接</button>
          </div>

          <button class="btn btn-pine btn-block" style="margin-top: 12px" :disabled="saving" @click="saveFeedback">
            {{ saving ? '保存中…' : '保存反馈' }}
          </button>
          <!-- 转化两步走：先点按钮，再填转化课时并确认，避免没打算转化的家长也看到课时输入框 -->
          <template v-if="current.status !== 'CONVERTED'">
            <button v-if="!convertOpen" class="btn btn-primary btn-block" style="margin-top: 8px"
                    :disabled="saving" @click="startConvert">
              一键转报名学员
            </button>
            <div v-else class="convert-box">
              <div class="field">
                <label>分到班级（选班或勾选暂不分班）</label>
                <select v-model="convertClassId" class="select" :disabled="convertSkipClass"
                        @change="convertSkipClass = false">
                  <option :value="null">请选择班级</option>
                  <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
                </select>
              </div>
              <label class="check-line">
                <input v-model="convertSkipClass" type="checkbox"
                       @change="convertSkipClass && (convertClassId = null)" />
                暂不分班（生成「待分班」待办，分班后老师才能看到学员）
              </label>
              <div class="field">
                <label>转化课时</label>
                <input v-model.number="convertLessons" class="input" type="number" min="1" inputmode="numeric"
                       placeholder="默认 40" />
              </div>
              <div class="small muted">确认后会建档并生成报名单，课时按这里记；不转化可点取消</div>
              <div v-if="!convertSkipClass && !convertClassId" class="small" style="color: var(--cinnabar)">
                请选择要分入的班级，或勾选「暂不分班」
              </div>
              <div class="row" style="margin-top: 10px">
                <button class="btn" :disabled="saving" @click="convertOpen = false">取消</button>
                <span class="spacer"></span>
                <button class="btn btn-primary" :disabled="saving" @click="convert">
                  {{ saving ? '转化中…' : '确认转化' }}
                </button>
              </div>
            </div>
          </template>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="invitePreview" class="sheet-mask" @click.self="invitePreview = null">
        <div class="sheet invite-sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <b style="font-size: 16px">试听邀约链接</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="invitePreview = null">关闭</button>
          </div>
          <div class="invite-tip small muted">家长打开后看到的就是下面这个页面，可以直接预约试听</div>

          <div class="invite-preview">
            <div class="ip-brand">{{ auth.user?.orgName || '启明AI' }}</div>
            <div class="ip-title">{{ invitePreview.title || '免费试听课邀约' }}</div>
            <div class="ip-sub">填写信息，老师会为孩子安排合适的试听时间</div>
            <div class="ip-field"><span>孩子姓名</span><i>家长填写</i></div>
            <div class="ip-field"><span>联系电话</span><i>家长填写</i></div>
            <div class="ip-field"><span>试听日期</span><i>选择日期与时间</i></div>
            <div class="ip-btn">提交预约</div>
            <div class="ip-note">提交后老师会电话确认 · 链接 {{ invitePreview.days }} 天内有效</div>
          </div>

          <div class="invite-url">{{ invitePreview.url }}</div>
          <div class="row" style="margin-top: 10px">
            <button class="btn" style="flex: 1" @click="copyInviteUrl">复制链接</button>
            <a :href="invitePreview.url" target="_blank" class="btn btn-pine" style="flex: 1">打开预览</a>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref, watch } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()

const tabs = [
  { value: 'ALL', label: '全部' },
  { value: 'BOOKED', label: '待试听' },
  { value: 'DONE', label: '已试听' },
  { value: 'CONVERTED', label: '已转化' }
]

const status = ref('BOOKED')
const items = ref([])
const stats = ref({ today: 0, overdue: 0, pendingFeedback: 0 })
const invitePreview = ref(null)
const inviteOpen = ref(false)
const inviteForm = reactive({ channelCode: '', channels: [] })
const current = ref(null)
const feedback = ref('')
// 转化课时：默认 40，用户可在试听详情里改
const convertLessons = ref(40)
// 转化必须二选一：选班 或 勾选「暂不分班」，避免又堆出没人处理的待分班待办
const classes = ref([])
const convertClassId = ref(null)
const convertSkipClass = ref(false)
// 点了「一键转报名学员」才展开课时输入
const convertOpen = ref(false)
const loading = ref(false)
const saving = ref(false)
const toast = ref('')
// 新建试听表单：课程列表按需加载，避免每次进页面都多打一次接口
const createOpen = ref(false)
const courses = ref([])
const createForm = reactive({
  childName: '', phone: '', courseId: null, trialDate: '', startTime: '18:00', endTime: '19:00', remark: ''
})

const label = (s) => ({ BOOKED: '待试听', DONE: '已试听', CONVERTED: '已转化', CANCELED: '已取消', NO_SHOW: '已爽约' }[s] || s)
const tone = (s) => ({ BOOKED: 'tag-jade', DONE: 'tag-amber', CONVERTED: 'tag-plain', CANCELED: 'tag-plain', NO_SHOW: 'tag-cinnabar' }[s] || 'tag-plain')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const todayStr = () => {
  const d = new Date()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return d.getFullYear() + '-' + m + '-' + day
}
const isToday = (item) => item.status === 'BOOKED' && item.trialDate === todayStr()
const isOverdue = (item) => item.status === 'BOOKED' && item.trialDate < todayStr()

const load = async () => {
  loading.value = true
  try {
    const list = await api.trials(status.value === 'ALL' ? {} : { status: status.value })
    items.value = [...(list || [])].sort((a, b) => {
      const rank = (x) => (x.status === 'BOOKED' ? 0 : 1)
      if (rank(a) !== rank(b)) return rank(a) - rank(b)
      return rank(a) === 0
        ? String(a.trialDate).localeCompare(String(b.trialDate))
        : String(b.trialDate).localeCompare(String(a.trialDate))
    })
    const all = await api.trials({})
    stats.value = {
      today: all.filter(isToday).length,
      overdue: all.filter(isOverdue).length,
      pendingFeedback: all.filter((t) => t.status === 'DONE' && !t.feedback).length
    }
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

watch(status, load)

const openDetail = (item) => {
  current.value = item
  feedback.value = item.feedback || ''
  convertLessons.value = 40
  convertClassId.value = null
  convertSkipClass.value = false
  // 每次打开都回到「只显示转化按钮」，课时输入框等点了按钮再出现
  convertOpen.value = false
}

const loadClasses = async () => {
  try {
    classes.value = (await api.classes()) || []
  } catch (e) {
    classes.value = []
  }
}

// 展开转化表单时顺手把班级拉回来，选班与转化在同一次操作里完成
const startConvert = () => {
  convertOpen.value = true
  if (!classes.value.length) loadClasses()
}

const setStatus = async (value) => {
  saving.value = true
  try {
    await api.updateTrial(current.value.id, { status: value, feedback: feedback.value })
    notify('状态已更新')
    current.value = null
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const saveFeedback = async () => {
  saving.value = true
  try {
    await api.updateTrial(current.value.id, { feedback: feedback.value, status: current.value.status })
    notify('反馈已保存')
    current.value = null
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const convert = async () => {
  if (!convertSkipClass.value && !convertClassId.value) {
    notify('请选择要分入的班级，或勾选「暂不分班」')
    return
  }
  saving.value = true
  try {
    // 课时随转化一起提交，不填按默认 40 算；分班二选一与电脑版同一口径
    const lessons = Number(convertLessons.value) || 40
    const result = await api.convertTrial(current.value.id, {
      lessons,
      classId: convertSkipClass.value ? null : convertClassId.value,
      skipClass: convertSkipClass.value
    })
    notify(result?.needsClass
      ? '已建档，并生成「待分班」待办'
      : (result?.orderNo ? `已转学员并入班，报名单 ${result.orderNo}` : '已转报名学员'))
    current.value = null
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openCreate = async () => {
  Object.assign(createForm, {
    childName: '', phone: '', courseId: null, trialDate: todayStr(),
    startTime: '18:00', endTime: '19:00', remark: ''
  })
  createOpen.value = true
  if (courses.value.length) return
  try {
    courses.value = (await api.courses()) || []
  } catch (e) {
    courses.value = []
  }
}

const submitCreate = async () => {
  saving.value = true
  try {
    await api.createTrial({
      childName: createForm.childName.trim(),
      phone: createForm.phone.trim(),
      courseId: createForm.courseId || null,
      teacherId: null,
      roomId: null,
      trialDate: createForm.trialDate,
      startTime: createForm.startTime,
      endTime: createForm.endTime,
      // 后端试听只有一个文本字段，备注先落到 feedback，试听后还能继续补充
      feedback: createForm.remark.trim()
    })
    createOpen.value = false
    notify('试听已预约')
    // 新建的都是待试听，切到「待试听」让用户立刻看到刚建的那条
    const alreadyBooked = status.value === 'BOOKED'
    status.value = 'BOOKED'
    if (alreadyBooked) await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const copyText = async (text) => {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch (e) {
    const input = document.createElement('textarea')
    input.value = text
    document.body.appendChild(input)
    input.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(input)
    return ok
  }
}

const openInvite = async () => {
  inviteOpen.value = true
  if (inviteForm.channels.length) return
  try {
    inviteForm.channels = (await api.marketingChannels()) || []
  } catch (e) {
    inviteForm.channels = []
  }
}

const createInvite = async () => {
  try {
    const payload = { title: '免费试听课邀约', expireDays: 7 }
    if (inviteForm.channelCode) payload.channelCode = inviteForm.channelCode
    const invite = await api.createTrialInvite(payload)
    inviteOpen.value = false
    invitePreview.value = {
      token: invite.token,
      title: invite.title || '免费试听课邀约',
      days: 7,
      url: `${location.origin}${import.meta.env.BASE_URL}trial/${invite.token}`
    }
  } catch (e) {
    notify(e.message)
  }
}

const copyInviteUrl = async () => {
  if (!invitePreview.value) return
  const ok = await copyText(invitePreview.value.url)
  notify(ok ? '邀约链接已复制，可直接发给家长' : '复制失败，请长按链接手动复制')
}

const copyInvite = async () => {
  await createInvite()
}

onMounted(load)
</script>

<style scoped>
.trial { width: 100%; text-align: left; }
.date { width: 52px; flex: none; display: flex; flex-direction: column; }
.date b { font-size: 14px; color: var(--pine-deep); }
.date span { font-size: 10.5px; color: var(--ink-3); }
.kv { display: flex; flex-direction: column; gap: 6px; margin-top: 12px; }
.kv div { display: flex; justify-content: space-between; gap: 10px; font-size: 13px; }
.kv span { color: var(--ink-3); }
.trial-summary { display: flex; gap: 8px; margin-bottom: 10px; }
.trial-summary span { flex: 1; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-sm); padding: 7px 8px; font-size: 10px; color: var(--ink-3); text-align: center; }
.trial-summary b { display: block; font-size: 17px; color: var(--pine-deep); margin-bottom: 1px; }
.trial-summary b.danger { color: var(--cinnabar); }
.trial.today { border-left: 3px solid var(--cinnabar); background: #FFFBF8; }
.trial.overdue { border-left: 3px solid #C08A2E; }
.trial .meta b { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; }
.invite-tip { margin-top: 4px; }
.invite-preview { margin-top: 12px; background: linear-gradient(160deg, #1E5A4F, #2F7A67); border-radius: 16px; padding: 16px 14px; color: #F6EBD9; }
.ip-brand { font-size: 10.5px; opacity: .78; letter-spacing: .5px; }
.ip-title { font-family: var(--kai); font-size: 21px; margin-top: 6px; }
.ip-sub { font-size: 10.5px; opacity: .8; margin-top: 4px; line-height: 1.5; }
.ip-field { display: flex; align-items: center; justify-content: space-between; background: rgba(255,255,255,.12); border-radius: var(--r-sm); padding: 9px 10px; margin-top: 8px; font-size: 11.5px; }
.ip-field i { font-style: normal; opacity: .6; font-size: 10.5px; }
.ip-btn { margin-top: 11px; background: #E8C483; color: #4A3513; text-align: center; border-radius: var(--r-sm); padding: 10px; font-size: 13px; font-weight: 600; }
.ip-note { text-align: center; font-size: 9.5px; opacity: .65; margin-top: 7px; }
.invite-sheet { max-height: 92vh; overflow-y: auto; }
.invite-url { margin-top: 11px; background: #F7F5EE; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 8px 10px; font-size: 10.5px; color: var(--pine-deep); word-break: break-all; font-family: var(--mono); }
.disabled-reason { margin-top: 6px; font-size: 12px; color: var(--cinnabar); text-align: center; }
/* 转化课时区：点开「一键转报名学员」后才出现的第二步 */
.convert-box { margin-top: 8px; border: 1px dashed var(--line-2); border-radius: var(--r-sm); padding: 10px 11px; display: flex; flex-direction: column; gap: 6px; }
.check-line { display: flex; align-items: center; gap: 6px; font-size: 12px; color: var(--ink-2); }
</style>
