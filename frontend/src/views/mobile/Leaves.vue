<template>
  <div class="m-page">
    <div class="chip-tabs" style="width: 100%; margin-bottom: 12px">
      <button v-for="t in tabs" :key="t.value" :class="{ on: status === t.value }" style="flex: 1" @click="status = t.value">
        {{ t.label }}<template v-if="counts[t.key]"> {{ counts[t.key] }}</template>
      </button>
    </div>

    <div class="m-list">
      <div v-for="l in items" :key="l.id" class="m-card leave">
        <div class="row">
          <div class="avatar sm" :style="{ background: l.avatarColor || 'var(--pine)' }">{{ l.studentName.slice(0, 1) }}</div>
          <b class="small" style="flex: 1; min-width: 0">{{ l.studentName }}</b>
          <span v-if="!l.lessonId && l.status !== 'REJECTED'" class="tag tag-amber">未绑定课次</span>
          <span class="tag" :class="tone(l.status)">{{ statusLabel(l.status) }}</span>
        </div>
        <div class="small muted" style="margin-top: 5px">
          {{ l.leaveDate }}<template v-if="l.lessonTime"> {{ l.lessonTime }}</template>
          <template v-if="l.className"> · {{ l.className }}</template>
          · {{ l.applyBy === 'PARENT' ? '家长申请' : '老师代请' }}
        </div>
        <p class="small" style="margin-top: 5px">{{ l.reason || '未填写原因' }}</p>
        <div class="row" style="margin-top: 8px; flex-wrap: wrap; gap: 6px">
          <template v-if="l.status === 'PENDING'">
            <button class="btn btn-sm btn-pine" :disabled="busy" @click="review(l, 'APPROVED')">通过</button>
            <button class="btn btn-sm" :disabled="busy" @click="openReject(l)">驳回</button>
          </template>
          <!-- 未绑定课次的请假：审批前可补选，已通过的可在这里补选后补建补课单 -->
          <button v-if="!l.lessonId && l.status !== 'REJECTED'" class="btn btn-sm" :disabled="busy" @click="openBind(l)">
            补选课次
          </button>
        </div>
      </div>
      <div v-if="!items.length" class="empty">
        <b>没有请假申请</b>
        家长在小程序 / 手机端提交后会出现在这里
      </div>
    </div>

    <Teleport to="body">
      <div v-if="bindTarget" class="sheet-mask" @click.self="bindTarget = null">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <b style="font-size: 16px">补选课次</b>
          <div class="small muted" style="margin-top: 4px">{{ bindTarget.studentName }} · {{ bindTarget.leaveDate }}</div>
          <div class="info-line" style="margin-top: 10px">
            不补选也能审批通过：系统会按「学员 + 日期」唯一匹配课次；匹配不到或当天有多节课时，需要在这里指定后再生成补课。
          </div>
          <div class="bind-list" style="margin-top: 10px">
            <button
              v-for="opt in bindOptions"
              :key="opt.id"
              class="bind-item"
              :class="{ on: bindLessonId === opt.id }"
              @click="bindLessonId = opt.id"
            >
              <b class="small">{{ opt.label }}</b>
              <span class="small muted">
                {{ opt.sameDay ? '请假当天' : '近期课次' }}<template v-if="opt.unitName"> · {{ opt.unitName }}</template>
              </span>
            </button>
            <div v-if="!bindOptions.length" class="small muted">
              该学员当天及近期没有课次，可先通过审批，再到补课管理手工建单。
            </div>
          </div>
          <div class="row" style="margin-top: 12px">
            <button class="btn" @click="bindTarget = null">取消</button>
            <span class="spacer"></span>
            <button class="btn btn-primary" :disabled="busy || !bindLessonId" @click="confirmBind">确认补选</button>
          </div>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="rejectTarget" class="sheet-mask" @click.self="rejectTarget = null">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <b style="font-size: 16px">驳回请假</b>
          <div class="small muted" style="margin-top: 4px">{{ rejectTarget.studentName }} · {{ rejectTarget.leaveDate }}</div>
          <div class="field" style="margin-top: 12px">
            <label>驳回原因（家长可见）</label>
            <input v-model="rejectReason" class="input" placeholder="如 当天有阶段测评，建议改期" />
          </div>
          <div class="row" style="margin-top: 12px">
            <button class="btn" @click="rejectTarget = null">取消</button>
            <span class="spacer"></span>
            <button class="btn btn-primary" :disabled="busy" @click="confirmReject">确认驳回</button>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, ref, watch } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const tabs = [
  { value: 'PENDING', label: '待审批', key: 'pending' },
  { value: 'APPROVED', label: '已通过', key: 'approved' },
  { value: 'REJECTED', label: '已驳回', key: 'rejected' },
  { value: 'ALL', label: '全部', key: 'all' }
]

const status = ref('PENDING')
const items = ref([])
const counts = ref({})
const busy = ref(false)
const toast = ref('')
const rejectTarget = ref(null)
const rejectReason = ref('')
const bindTarget = ref(null)
const bindOptions = ref([])
const bindLessonId = ref(null)

const statusLabel = (s) => ({ PENDING: '待审批', APPROVED: '已通过', REJECTED: '已驳回' }[s] || s)
const tone = (s) => ({ PENDING: 'tag-amber', APPROVED: 'tag-jade', REJECTED: 'tag-plain' }[s] || 'tag-plain')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const load = async () => {
  try {
    const data = await api.leaves({ status: status.value })
    items.value = data?.items || []
    counts.value = data?.counts || {}
  } catch (e) {
    notify(e.message)
  }
}

const review = async (leave, result, reason) => {
  busy.value = true
  try {
    const res = await api.reviewLeave(leave.id, { status: result, reason })
    // 未绑定课次时后端会回传提示（已自动匹配 / 需补选），直接展示，避免静默通过
    notify(result === 'APPROVED'
      ? ((res && res.notice) || '已通过，这节课不扣课时')
      : '已驳回')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    busy.value = false
  }
}

const openBind = async (leave) => {
  bindTarget.value = leave
  bindLessonId.value = leave.lessonId || null
  bindOptions.value = []
  try {
    const data = await api.leaveLessonOptions(leave.id)
    bindOptions.value = (data && data.options) || []
  } catch (e) {
    notify(e.message)
  }
}

const confirmBind = async () => {
  if (!bindTarget.value || !bindLessonId.value) return
  busy.value = true
  try {
    const res = await api.bindLeaveLesson(bindTarget.value.id, bindLessonId.value)
    notify((res && res.notice) || '已补选课次')
    bindTarget.value = null
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    busy.value = false
  }
}

const openReject = (leave) => {
  rejectTarget.value = leave
  rejectReason.value = ''
}

const confirmReject = async () => {
  const target = rejectTarget.value
  rejectTarget.value = null
  await review(target, 'REJECTED', rejectReason.value)
}

watch(status, load)
onMounted(load)
</script>

<style scoped>
.leave { padding: 12px 14px; }
.bind-list { display: grid; gap: 6px; max-height: 46vh; overflow-y: auto; }
.bind-item {
  display: grid;
  gap: 2px;
  text-align: left;
  padding: 8px 10px;
  border: 1px solid var(--line);
  border-radius: var(--r-sm);
  background: #fff;
}
.bind-item.on { border-color: var(--pine); background: #F1F7F4; }
</style>
