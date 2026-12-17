<template>
  <div class="invite">
    <div v-if="loading" class="invite-card"><div class="empty">正在打开预约页…</div></div>
    <div v-else-if="error" class="invite-card">
      <div class="empty"><b>链接不可用</b>{{ error }}</div>
    </div>
    <div v-else-if="done" class="invite-card">
      <div class="invite-head">
        <div class="seal">启明</div>
        <div>
          <b>{{ info.orgName || '免费试听课' }}</b>
          <span>预约成功</span>
        </div>
      </div>
      <div class="ok-box">
        <div class="ok-title">已收到你的预约</div>
        <div class="ok-line">孩子姓名：{{ done.childName }}</div>
        <div class="ok-line">试听时间：{{ done.trialDate }} {{ done.startTime }}-{{ done.endTime }}</div>
        <div class="ok-line" v-if="info.courseName">试听课程：{{ info.courseName }}</div>
        <div class="ok-line" v-if="info.teacherName">试听老师：{{ info.teacherName }}</div>
        <div class="ok-tip">老师会尽快电话联系你确认到店时间，请留意手机来电。</div>
        <button class="btn btn-primary btn-block" style="margin-top: 14px" @click="reset">再约一个孩子</button>
      </div>
      <div class="invite-foot" v-if="info.campusAddress">校区地址：{{ info.campusAddress }}</div>
      <div class="invite-foot">
        {{ info.campusPhone ? '咨询电话：' + info.campusPhone : '本页面由启明AI 生成' }}
      </div>
    </div>
    <div v-else class="invite-card">
      <div class="invite-head">
        <div class="seal">启明</div>
        <div>
          <b>{{ info.orgName || '免费试听课' }}</b>
          <span>{{ info.campusName || '在线预约' }}</span>
        </div>
      </div>

      <div class="invite-title">{{ info.title || '免费试听课预约' }}</div>
      <div class="invite-tags">
        <span v-if="info.courseName" class="tag tag-plain">{{ info.courseName }}</span>
        <span v-if="info.teacherName" class="tag tag-plain">{{ info.teacherName }} 老师</span>
        <span class="tag tag-jade">免登录预约</span>
      </div>

      <div class="form">
        <div class="field">
          <label>孩子姓名</label>
          <input v-model="form.childName" class="input" placeholder="如 乐乐" maxlength="20" />
        </div>
        <div class="field">
          <label>家长手机号</label>
          <input v-model="form.phone" class="input" type="tel" placeholder="11 位手机号，方便老师联系" maxlength="11" />
        </div>
        <div class="field">
          <label>想来的日期</label>
          <div class="quick-days">
            <button v-for="d in dayOptions" :key="d.value" :class="{ on: form.trialDate === d.value }"
                    @click="form.trialDate = d.value">
              {{ d.label }}
            </button>
          </div>
          <input v-model="form.trialDate" type="date" class="input" style="margin-top: 8px" :min="today" />
        </div>
        <div class="field">
          <label>方便的时间段</label>
          <div class="quick-days">
            <button v-for="t in timeOptions" :key="t" :class="{ on: form.startTime === t }"
                    @click="form.startTime = t">
              {{ t }}
            </button>
          </div>
        </div>
        <div class="field">
          <label>备注（选填）</label>
          <textarea v-model="form.remark" class="input" rows="2" placeholder="孩子年龄、想提升的方向等"></textarea>
        </div>
        <button class="btn btn-primary btn-block" :disabled="submitting" @click="submit">
          {{ submitting ? '提交中…' : '提交预约' }}
        </button>
        <div class="invite-tip">提交后老师会电话与你确认，试听当天请提前 10 分钟到店。</div>
      </div>

      <div class="invite-foot" v-if="info.campusAddress">校区地址：{{ info.campusAddress }}</div>
      <div class="invite-foot">
        {{ info.campusPhone ? '咨询电话：' + info.campusPhone : '本页面由启明AI 生成' }}
      </div>
    </div>
    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'
import Toast from '../components/Toast.vue'

const route = useRoute()
const loading = ref(true)
const error = ref('')
const info = ref({})
const submitting = ref(false)
const done = ref(null)
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const pad = (n) => String(n).padStart(2, '0')
const dateText = (offset) => {
  const d = new Date()
  d.setDate(d.getDate() + offset)
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}
const today = dateText(0)
const dayOptions = computed(() => [
  { label: '今天', value: dateText(0) },
  { label: '明天', value: dateText(1) },
  { label: '后天', value: dateText(2) },
  { label: '本周末', value: nextWeekend() }
].filter((d) => d.value && d.value >= today))

const nextWeekend = () => {
  const d = new Date()
  const day = d.getDay()
  const offset = day === 6 ? 7 : day === 0 ? 6 : 6 - day
  return dateText(offset)
}

const timeOptions = ['09:30', '10:30', '14:00', '15:30', '16:30', '18:00']

const form = reactive({ childName: '', phone: '', trialDate: dateText(1), startTime: '10:30', remark: '' })

const submit = async () => {
  if (!form.childName.trim()) {
    notify('请填写孩子姓名')
    return
  }
  if (!/^1\d{10}$/.test(form.phone.trim())) {
    notify('请填写正确的 11 位手机号')
    return
  }
  if (!form.trialDate) {
    notify('请选择想来的日期')
    return
  }
  submitting.value = true
  try {
    const result = await api.bookTrialInvite(route.params.token, {
      childName: form.childName.trim(),
      phone: form.phone.trim(),
      trialDate: form.trialDate,
      startTime: form.startTime,
      remark: form.remark
    })
    done.value = { ...result, childName: form.childName.trim() }
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

const reset = () => {
  done.value = null
  form.childName = ''
  form.phone = ''
  form.remark = ''
}

onMounted(async () => {
  try {
    const data = await api.publicTrialInvite(route.params.token)
    info.value = data
    if (data.enabled !== 1) {
      error.value = '该预约链接已停用，请联系老师重新获取'
    } else if (data.expired) {
      error.value = '该预约链接已过期，请联系老师重新获取'
    }
  } catch (e) {
    error.value = e.message
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.invite { min-height: 100vh; background: var(--paper); padding: 20px 14px 40px; display: flex; justify-content: center; }
.invite-card { width: 100%; max-width: 480px; background: var(--card); border: 1px solid var(--line); border-radius: 16px; padding: 18px; height: fit-content; }
.invite-head { display: flex; align-items: center; gap: 10px; padding-bottom: 12px; border-bottom: 1px dashed var(--line-2); }
.invite-head .seal { width: 36px; height: 36px; border: 1.4px solid var(--seal-border); color: var(--cinnabar); border-radius: var(--r-sm); display: grid; place-items: center; font-family: var(--kai); font-size: 14px; transform: rotate(-4deg); }
.invite-head b { display: block; font-size: 15px; color: var(--pine-deep); }
.invite-head span { font-size: 11px; color: var(--ink-3); }
.invite-title { margin-top: 14px; font-size: 19px; font-weight: 700; color: var(--pine-deep); }
.invite-tags { display: flex; gap: 6px; flex-wrap: wrap; margin-top: 8px; }
.form { margin-top: 14px; display: flex; flex-direction: column; gap: 12px; }
.quick-days { display: flex; gap: 6px; flex-wrap: wrap; }
.quick-days button { border: 1px solid var(--line); background: var(--card); border-radius: 999px; padding: 6px 12px; font-size: 12.5px; color: var(--ink-2); cursor: pointer; }
.quick-days button.on { border-color: var(--pine); background: var(--jade-soft); color: var(--pine-deep); font-weight: 600; }
.invite-tip { font-size: 11px; color: var(--ink-3); text-align: center; }
.invite-foot { margin-top: 12px; font-size: 10.5px; color: var(--ink-3); text-align: center; }
.ok-box { margin-top: 16px; background: #FBF8EF; border-radius: 12px; padding: 16px; }
.ok-title { font-size: 17px; font-weight: 700; color: var(--pine-deep); margin-bottom: 8px; }
.ok-line { font-size: 13.5px; color: var(--ink); line-height: 1.9; }
.ok-tip { margin-top: 8px; font-size: 12px; color: var(--ink-2); }
</style>
