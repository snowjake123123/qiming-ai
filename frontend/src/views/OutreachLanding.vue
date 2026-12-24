<template>
  <div class="ol-page">
    <div class="ol-shell">
      <div class="ol-brand">
        <div class="ol-logo">启</div>
        <div>
          <b>{{ info.orgName || '启明教育' }}</b>
          <span>专属课程顾问 · 学习建议</span>
        </div>
        <span class="spacer"></span>
        <span class="ol-tag">体验课 / 学习测评</span>
      </div>

      <div v-if="error" class="ol-card ol-error">
        <b>链接暂时不可用</b>
        <p class="small muted">{{ error }}</p>
      </div>

      <template v-else>
        <div class="ol-card">
          <div class="ol-hello">{{ info.parentName || '家长' }}您好</div>
          <p class="ol-desc">
            我们为孩子准备了一份学习情况测评和试听建议，想了解一下孩子目前的学习安排，方便时请留下联系方式，顾问会尽快与您沟通。
          </p>
          <div v-if="info.campaignName" class="ol-campaign">活动：{{ info.campaignName }}</div>
        </div>

        <div v-if="info.optedOut" class="ol-card ol-success">
          <div class="ol-success-icon">✓</div>
          <b>您已退订</b>
          <p class="small muted">后续不会再收到这类活动消息。</p>
        </div>

        <div v-else-if="submitted" class="ol-card ol-success">
          <div class="ol-success-icon">✓</div>
          <b>{{ successText }}</b>
          <p class="small muted">顾问会尽快与您联系，请留意来电或微信消息。</p>
        </div>

        <div v-else class="ol-card">
          <div class="ol-form-title">留下联系方式，顾问 1 对 1 沟通</div>
          <div class="ol-field">
            <label>您的称呼 <i>*</i></label>
            <input v-model="form.name" class="ol-input" maxlength="20" placeholder="如 乐乐妈妈" />
          </div>
          <div class="ol-field">
            <label>手机号 <i>*</i></label>
            <input v-model="form.phone" class="ol-input" type="tel" maxlength="11" inputmode="numeric" placeholder="用于顾问联系您" />
          </div>
          <div class="ol-field">
            <label>想了解什么（选填）</label>
            <input v-model="form.note" class="ol-input" maxlength="120" placeholder="如 想了解适合孩子年龄的课程" />
          </div>
          <label class="ol-check">
            <input v-model="form.wantTrial" type="checkbox" />
            <span>想预约一次免费试听 / 学习测评</span>
          </label>
          <button class="ol-btn primary" :disabled="submitting" @click="submit">
            {{ submitting ? '提交中…' : '提交，等顾问联系我' }}
          </button>
          <div class="ol-actions">
            <button class="ol-link" :disabled="optingOut" @click="optOut">不再接收此类消息</button>
          </div>
          <div class="ol-privacy">仅用于课程咨询与学习规划，不会对外公开。</div>
        </div>
      </template>
    </div>
    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'
import Toast from '../components/Toast.vue'

const route = useRoute()
const code = String(route.params.code || '').toUpperCase()
const info = ref({})
const error = ref('')
const toast = ref('')
const submitting = ref(false)
const optingOut = ref(false)
const submitted = ref(false)
const successText = ref('信息已提交')
const form = reactive({ name: '', phone: '', note: '', wantTrial: true })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const load = async () => {
  try {
    info.value = (await api.publicOutreach(code)) || {}
    if (info.value.orgName) {
      document.title = `${info.value.orgName} · 学习建议`
    }
  } catch (e) {
    error.value = e.message || '链接不存在或已过期'
  }
}

const submit = async () => {
  if (!form.name.trim()) return notify('请填写您的称呼')
  if (!/^1\d{10}$/.test(form.phone.trim())) return notify('请填写正确的手机号')
  submitting.value = true
  try {
    const result = await api.publicOutreachSubmit(code, {
      name: form.name.trim(),
      phone: form.phone.trim(),
      note: form.note.trim(),
      wantTrial: form.wantTrial
    })
    submitted.value = true
    successText.value = result?.message || '提交成功'
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

const optOut = async () => {
  optingOut.value = true
  try {
    const result = await api.publicOutreachOptOut(code)
    info.value.optedOut = true
    notify(result?.message || '已退订')
  } catch (e) {
    notify(e.message)
  } finally {
    optingOut.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.ol-page { min-height: 100vh; background: radial-gradient(120% 80% at 50% 0%, #EAF2EA 0%, #F7F3E8 46%, #F5F1E6 100%); padding: 18px 14px 34px; }
.ol-shell { max-width: 460px; margin: 0 auto; display: flex; flex-direction: column; gap: 12px; }
.ol-brand { display: flex; align-items: center; gap: 10px; padding: 4px 4px 6px; }
.ol-logo { width: 36px; height: 36px; border-radius: var(--r-sm); background: var(--pine); color: #F7EBD9; display: grid; place-items: center; font-family: var(--kai); font-size: 18px; }
.ol-brand b { display: block; font-size: 15px; color: var(--pine-deep); }
.ol-brand span { display: block; font-size: 10.5px; color: var(--ink-3); margin-top: 1px; }
.ol-tag { font-size: 10px; color: var(--pine); background: var(--pine-soft); border-radius: 999px; padding: 3px 8px; }
.ol-card { background: rgba(255, 253, 247, .97); border: 1px solid rgba(214, 203, 181, .7); border-radius: 18px; padding: 18px; box-shadow: 0 14px 34px rgba(52, 66, 55, .07); }
.ol-hello { font-size: 17px; font-weight: 600; color: var(--pine-deep); }
.ol-desc { font-size: 13px; line-height: 1.85; color: var(--ink-2); margin-top: 8px; }
.ol-campaign { margin-top: 10px; font-size: 11px; color: var(--ink-3); background: var(--c-surface-2); border-radius: 8px; padding: 6px 9px; }
.ol-form-title { font-size: 14px; font-weight: 600; color: var(--pine-deep); margin-bottom: 12px; }
.ol-field { display: flex; flex-direction: column; gap: 4px; margin-bottom: 10px; }
.ol-field label { font-size: 11.5px; color: var(--ink-2); }
.ol-field label i { color: var(--cinnabar); font-style: normal; }
.ol-input { height: 42px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 0 11px; font-size: 16px; background: #fff; color: var(--ink); outline: none; }
.ol-input:focus { border-color: var(--pine); box-shadow: 0 0 0 3px var(--pine-soft); }
.ol-check { display: flex; align-items: center; gap: 7px; font-size: 12.5px; color: var(--ink-2); margin: 4px 0 12px; }
.ol-check input { width: 16px; height: 16px; accent-color: var(--pine); }
.ol-btn { width: 100%; height: 44px; border-radius: var(--r-sm); border: none; font-size: 14px; font-weight: 600; cursor: pointer; }
.ol-btn.primary { background: var(--pine); color: #F7EDDD; }
.ol-btn:disabled { opacity: .6; }
.ol-actions { text-align: center; margin-top: 10px; }
.ol-link { border: none; background: none; font-size: 11.5px; color: var(--ink-3); text-decoration: underline; cursor: pointer; min-height: 32px; }
.ol-privacy { margin-top: 8px; text-align: center; font-size: 10px; color: var(--ink-3); }
.ol-success { text-align: center; padding: 26px 18px; }
.ol-success-icon { width: 46px; height: 46px; border-radius: 50%; background: var(--jade-soft); color: var(--pine); display: grid; place-items: center; margin: 0 auto 10px; font-size: 22px; }
.ol-success b { font-size: 15px; color: var(--pine-deep); }
.ol-success p { margin-top: 6px; }
.ol-error { text-align: center; padding: 26px 18px; }
.ol-error b { font-size: 15px; color: var(--cinnabar); }
.ol-error p { margin-top: 6px; }
.spacer { flex: 1; }
@media (min-width: 860px) {
  .ol-page { padding-top: 40px; }
  .ol-card { padding: 22px; }
}
</style>
