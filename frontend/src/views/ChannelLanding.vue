<template>
  <div class="cl-page">
    <div class="cl-shell">
      <div class="cl-brand">
        <div class="cl-logo">启</div>
        <div>
          <b>{{ info.orgName || '启明AI' }}</b>
          <span>{{ info.orgCategory || '专属课程顾问' }}</span>
        </div>
        <span class="spacer"></span>
        <span v-if="info.preview" class="cl-preview">预览模式</span>
      </div>

      <div v-if="error" class="cl-card cl-error">
        <b>二维码暂时不可用</b>
        <p class="small muted">{{ error }}</p>
      </div>

      <template v-else>
        <div class="cl-card cl-consultant">
          <div class="cl-avatar">{{ (info.consultantName || '顾').slice(0, 1) }}</div>
          <div class="cl-who">
            <b>{{ info.consultantName || '课程顾问' }}</b>
            <span>{{ info.consultantTitle || '课程顾问' }}<template v-if="info.campusName"> · {{ info.campusName }}</template></span>
            <em v-if="info.consultantPhone">电话 {{ info.consultantPhone }}</em>
          </div>
          <span class="cl-online"><i></i>在线</span>
        </div>

        <div class="cl-card cl-qr-card">
          <div class="cl-qr-title">扫码添加专属顾问</div>
          <div class="cl-qr-sub">添加后发送「试听」，领取 1 对 1 测评与试听课</div>
          <div v-if="hasQr && !qrBroken" class="cl-qr">
            <img :src="wecomQrSrc" alt="顾问企业微信二维码" @error="qrBroken = true" />
          </div>
          <div v-else class="cl-qr-fallback">
            <b>二维码准备中</b>
            <span>直接留下电话，顾问会主动联系你</span>
          </div>
          <div class="cl-tips">
            <span><i>1</i>长按识别或保存图片</span>
            <span><i>2</i>添加顾问企业微信</span>
            <span><i>3</i>领取试听与测评</span>
          </div>
          <div class="cl-actions">
            <a v-if="hasQr && !qrBroken" :href="wecomQrSrc" download class="cl-btn ghost">保存二维码</a>
            <button class="cl-btn primary" @click="formOpen = true">留电话，顾问联系我</button>
          </div>
          <div class="cl-note">
            已为 {{ info.leadCount || 0 }} 位家长匹配顾问
            <template v-if="info.campusAddress"> · {{ info.campusAddress }}</template>
          </div>
        </div>

        <div v-if="formOpen || submitted" class="cl-card cl-form">
          <template v-if="!submitted">
            <div class="cl-form-title">留下联系方式，顾问 10 分钟内联系你</div>
            <div class="cl-field">
              <label>您的称呼</label>
              <input v-model="form.name" class="cl-input" maxlength="20" placeholder="如 乐乐妈妈" />
            </div>
            <div class="cl-field">
              <label>手机号</label>
              <input v-model="form.phone" class="cl-input" type="tel" maxlength="11" placeholder="用于顾问联系您" />
            </div>
            <div class="cl-field-row">
              <div class="cl-field">
                <label>孩子称呼</label>
                <input v-model="form.childName" class="cl-input" maxlength="20" placeholder="选填" />
              </div>
              <div class="cl-field">
                <label>孩子年龄</label>
                <input v-model="form.age" class="cl-input" maxlength="12" placeholder="如 5 岁" />
              </div>
            </div>
            <div class="cl-field">
              <label>想了解什么</label>
              <input v-model="form.note" class="cl-input" maxlength="120" placeholder="选填，如 想约周末试听" />
            </div>
            <button class="cl-btn primary block" :disabled="submitting" @click="submit">
              {{ submitting ? '提交中…' : '提交，等顾问联系我' }}
            </button>
            <div class="cl-privacy">仅用于课程咨询，不会对外公开</div>
          </template>
          <div v-else class="cl-success">
            <div class="cl-success-icon">✓</div>
            <b>{{ successText }}</b>
            <p class="small muted">顾问 {{ info.consultantName || '' }} 会尽快与您联系，请留意来电。</p>
            <div v-if="info.consultantPhone" class="small muted">也可直接致电 {{ info.consultantPhone }}</div>
          </div>
        </div>

        <div v-if="!formOpen && !submitted" class="cl-foot">
          扫码或留资后，我们会根据孩子年龄安排合适的试听时间
        </div>
      </template>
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
const info = ref({})
const error = ref('')
const qrBroken = ref(false)
const formOpen = ref(false)
const submitted = ref(false)
const submitting = ref(false)
const successText = ref('信息已提交')
const toast = ref('')
const form = reactive({ name: '', phone: '', childName: '', age: '', note: '' })

const code = computed(() => String(route.params.code || '').toUpperCase())
const apiBase = `${import.meta.env.BASE_URL}api`.replace('//', '/')
const wecomQrSrc = computed(() => `${apiBase}/public/channels/${code.value}/wecom-qr.png`)
const hasQr = computed(() => !!info.value.hasWecomQr)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const scanId = () => {
  const key = `qm_channel_scan_${code.value}`
  const today = new Date().toISOString().slice(0, 10)
  try {
    const saved = JSON.parse(localStorage.getItem(key) || '{}')
    if (saved.date === today && saved.id) return saved.id
    const id = `s_${Date.now()}_${Math.random().toString(36).slice(2, 10)}`
    localStorage.setItem(key, JSON.stringify({ date: today, id }))
    return id
  } catch (e) {
    return `s_${Date.now()}_${Math.random().toString(36).slice(2, 10)}`
  }
}

const load = async () => {
  try {
    const preview = route.query.preview === '1' ? '1' : ''
    info.value = await api.publicChannel(code.value, { scanId: preview ? '' : scanId(), preview })
    if (info.value.orgName) {
      document.title = `${info.value.orgName} · 专属课程顾问`
    }
  } catch (e) {
    error.value = e.message
  }
}

// 仅认当前 URL 明确携带的 cc 参数：不读 localStorage、不缓存、不在会话内复用旧 token，
// 固定群发链接（不带 cc）留资时后端只按手机号匹配或新建线索，不会挂到历史客户
const currentContactToken = () => {
  try {
    return (new URLSearchParams(window.location.search).get('cc') || '').trim()
  } catch (e) {
    return ''
  }
}

const submit = async () => {
  if (!form.name.trim()) return notify('请填写您的称呼')
  if (!/^1\d{10}$/.test(form.phone.trim())) return notify('请填写正确的手机号')
  submitting.value = true
  try {
    const result = await api.publicChannelLead(code.value, {
      name: form.name.trim(),
      phone: form.phone.trim(),
      childName: form.childName.trim(),
      age: form.age.trim(),
      note: form.note.trim(),
      scanId: scanId(),
      contactToken: currentContactToken()
    })
    submitted.value = true
    successText.value = result.duplicate ? '您的信息已经收到' : '留资成功，顾问马上联系您'
    info.value.leadCount = (info.value.leadCount || 0) + (result.duplicate ? 0 : 1)
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.cl-page { min-height: 100vh; background: radial-gradient(120% 80% at 50% 0%, #EAF2EA 0%, #F7F3E8 46%, #F5F1E6 100%); padding: 18px 14px 34px; }
.cl-shell { max-width: 460px; margin: 0 auto; display: flex; flex-direction: column; gap: 12px; }
.cl-brand { display: flex; align-items: center; gap: 10px; padding: 4px 4px 6px; }
.cl-logo { width: 36px; height: 36px; border-radius: var(--r-sm); background: var(--pine); color: #F7EBD9; display: grid; place-items: center; font-family: var(--kai); font-size: 18px; }
.cl-brand b { display: block; font-size: 15px; color: var(--pine-deep); }
.cl-brand span { display: block; font-size: 10.5px; color: var(--ink-3); margin-top: 1px; }
.cl-preview { font-size: 10px; color: var(--cinnabar); background: var(--cinnabar-soft); border: 1px solid #EAC9BE; border-radius: 999px; padding: 3px 8px; }
.cl-card { background: rgba(255, 253, 247, .96); border: 1px solid rgba(214, 203, 181, .7); border-radius: 18px; padding: 16px; box-shadow: 0 14px 34px rgba(52, 66, 55, .07); }
.cl-consultant { display: flex; align-items: center; gap: 12px; }
.cl-avatar { width: 52px; height: 52px; border-radius: 16px; background: linear-gradient(145deg, #1E5A4F, #2F7A67); color: #F6E8D3; display: grid; place-items: center; font-size: 21px; font-family: var(--kai); flex: none; }
.cl-who { flex: 1; min-width: 0; }
.cl-who b { display: block; font-size: 17px; color: var(--pine-deep); }
.cl-who span { display: block; font-size: 11.5px; color: var(--ink-3); margin-top: 2px; }
.cl-who em { display: block; font-style: normal; font-size: 11px; color: var(--ink-2); margin-top: 3px; }
.cl-online { font-size: 10px; color: #2F7A67; background: #EAF4EE; border-radius: 999px; padding: 3px 8px; align-self: flex-start; }
.cl-online i { display: inline-block; width: 5px; height: 5px; border-radius: 50%; background: #3FA46A; margin-right: 3px; }
.cl-qr-card { text-align: center; }
.cl-qr-title { font-size: 16px; font-weight: 600; color: var(--pine-deep); }
.cl-qr-sub { font-size: 11.5px; color: var(--ink-3); margin-top: 3px; }
.cl-qr { width: 218px; height: 218px; margin: 14px auto 4px; border-radius: var(--r-lg); background: #fff; border: 1px solid var(--line); padding: 8px; }
.cl-qr img { width: 100%; height: 100%; object-fit: contain; border-radius: 8px; }
.cl-qr-fallback { width: 218px; height: 130px; margin: 14px auto 4px; border: 1px dashed var(--line-2); border-radius: 12px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4px; color: var(--ink-3); font-size: 11px; }
.cl-qr-fallback b { font-size: 13px; color: var(--pine-deep); }
.cl-tips { display: flex; flex-direction: column; gap: 5px; margin: 12px auto 0; max-width: 250px; text-align: left; }
.cl-tips span { font-size: 11.5px; color: var(--ink-2); display: flex; align-items: center; gap: 7px; }
.cl-tips i { width: 17px; height: 17px; border-radius: 50%; background: var(--jade-soft); color: var(--pine); font-style: normal; font-size: 10px; display: grid; place-items: center; flex: none; }
.cl-actions { display: flex; gap: 8px; margin-top: 15px; }
.cl-btn { flex: 1; height: 42px; border-radius: var(--r-sm); border: 1px solid var(--line-2); background: #fff; font-size: 13px; color: var(--ink); display: inline-flex; align-items: center; justify-content: center; text-decoration: none; }
.cl-btn.primary { background: var(--pine); border-color: var(--pine); color: var(--on-strong) ; font-weight: 600; }
.cl-btn.ghost { color: var(--pine-deep); border-color: #CFE0D4; background: #F4F8F4; }
.cl-btn.block { width: 100%; margin-top: 4px; }
.cl-btn:disabled { opacity: .6; }
.cl-note { margin-top: 11px; font-size: 10.5px; color: var(--ink-3); line-height: 1.6; }
.cl-form-title { font-size: 14px; font-weight: 600; color: var(--pine-deep); margin-bottom: 10px; }
.cl-field { display: flex; flex-direction: column; gap: 4px; margin-bottom: 9px; }
.cl-field label { font-size: 11px; color: var(--ink-2); }
.cl-field-row { display: flex; gap: 8px; }
.cl-field-row .cl-field { flex: 1; }
.cl-input { height: 40px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 0 11px; font-size: 16px; background: #fff; color: var(--ink); outline: none; }
.cl-input:focus { border-color: var(--pine); }
.cl-privacy { margin-top: 7px; text-align: center; font-size: 10px; color: var(--ink-3); }
.cl-success { text-align: center; padding: 8px 0; }
.cl-success-icon { width: 46px; height: 46px; border-radius: 50%; background: var(--jade-soft); color: var(--pine); display: grid; place-items: center; margin: 0 auto 10px; font-size: 22px; }
.cl-success b { font-size: 15px; color: var(--pine-deep); }
.cl-success p { margin-top: 6px; }
.cl-error { text-align: center; padding: 26px 18px; }
.cl-error b { font-size: 15px; color: var(--cinnabar); }
.cl-error p { margin-top: 6px; }
.cl-foot { text-align: center; font-size: 10.5px; color: var(--ink-3); line-height: 1.6; padding: 0 10px; }
.spacer { flex: 1; }
@media (min-width: 860px) {
  .cl-page { padding-top: 40px; }
  .cl-card { padding: 20px; }
}
</style>
