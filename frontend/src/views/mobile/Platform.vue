<template>
  <div class="m-page">
    <div class="chip-tabs" style="width: 100%; margin-bottom: 12px">
      <button v-for="t in tabs" :key="t.value" :class="{ on: tab === t.value }" style="flex: 1" @click="tab = t.value">{{ t.label }}</button>
    </div>

    <template v-if="tab === 'overview'">
      <div class="m-card hero">
        <div class="small" style="color: #B9C7BE">平台总览</div>
        <div class="row" style="align-items: baseline; gap: 8px; margin-top: 4px">
          <b class="mono" style="font-size: 30px">{{ orgs.length }}</b>
          <span class="small" style="color: #B9C7BE">家合作企业</span>
        </div>
        <div class="hero-sub">
          <span>学员 <b>{{ totals.students }}</b></span>
          <span>账号 <b>{{ totals.users }}</b></span>
          <span>线索 <b>{{ totals.leads }}</b></span>
          <span>AI 已用 <b>{{ totals.aiUsed }}</b></span>
        </div>
      </div>

      <div class="m-sec">企业排行（按学员数）</div>
      <div class="m-list">
        <div v-for="org in topOrgs" :key="org.id" class="m-row">
          <div class="meta">
            <b>{{ org.name }}</b>
            <span>{{ org.categoryName }} · {{ org.contactName || '未填联系人' }}</span>
          </div>
          <div class="right">
            <b class="mono small">{{ org.studentCount }} 人</b>
            <span class="small muted">AI {{ org.aiUsed }}/{{ org.aiTotal }}</span>
          </div>
        </div>
      </div>
    </template>

    <template v-else-if="tab === 'orgs'">
      <div class="m-list">
        <div v-for="org in orgs" :key="org.id" class="m-card org">
          <div class="row">
            <b class="small" style="flex: 1">{{ org.name }}</b>
            <span class="tag" :class="org.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
              {{ org.status === 'ACTIVE' ? '合作中' : '已停用' }}
            </span>
          </div>
          <div class="small muted" style="margin-top: 4px">
            {{ org.categoryName }} · {{ org.contactName || '未填联系人' }} {{ org.contactPhone || '' }}
          </div>
          <div class="org-stats">
            <span>学员 <b>{{ org.studentCount }}</b></span>
            <span>账号 <b>{{ org.userCount }}</b></span>
            <span>线索 <b>{{ org.leadCount }}</b></span>
            <span>AI <b>{{ org.aiUsed }}/{{ org.aiTotal }}</b></span>
          </div>
          <div class="row" style="margin-top: 8px">
            <button class="btn btn-sm" :disabled="org.status !== 'ACTIVE'" @click="enterOrg(org)">进入该企业</button>
            <button v-if="isCurrent(org)" class="btn btn-sm btn-ghost" @click="exitOrg">退出当前企业</button>
          </div>
        </div>
      </div>
    </template>

    <template v-else>
      <div class="m-card" style="margin-bottom: 12px">
        <div class="row">
          <div>
            <b style="font-size: 15px">操作审计</b>
            <div class="small muted">最近 50 条关键操作，失败 {{ audit.summary?.failed ?? 0 }} 条</div>
          </div>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="loading" @click="loadAudit">{{ loading ? '…' : '刷新' }}</button>
        </div>
      </div>
      <div class="m-list">
        <div v-for="log in audit.items || []" :key="log.id" class="m-card log">
          <div class="row">
            <b class="small" style="flex: 1; min-width: 0">{{ log.action || log.path }}</b>
            <span class="tag" :class="log.status === 0 ? 'tag-jade' : 'tag-cinnabar'">{{ log.status === 0 ? '成功' : '失败' }}</span>
          </div>
          <div class="small muted" style="margin-top: 3px">
            {{ log.orgName || '平台' }} · {{ log.userName || '系统' }} · {{ (log.createdAt || '').replace('T', ' ').slice(5, 16) }}
          </div>
          <div class="small mono" style="margin-top: 3px; color: var(--ink-3)">{{ log.method }} {{ log.path }}</div>
        </div>
        <div v-if="!(audit.items || []).length" class="empty">暂无审计记录</div>
      </div>
    </template>

    <Drawer :open="!!enterTarget" :title="'进入企业视角 · ' + (enterTarget?.name || '')" mobile @close="enterTarget = null">
      <div class="stack">
        <p class="small muted">本次进入会写入代登录审计记录，并通知该企业校长。</p>
        <label class="field">
          <span>进入事由（不少于 5 个字）</span>
          <textarea v-model.trim="enterReason" class="input" rows="3" placeholder="如：协助排查 12 月退费对账差异"></textarea>
        </label>
        <div class="row">
          <span class="spacer"></span>
          <button class="btn" @click="enterTarget = null">取消</button>
          <button class="btn btn-primary" :disabled="enterReason.length < 5" @click="confirmEnterOrg">确认进入</button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'
import Drawer from '../../components/Drawer.vue'

const router = useRouter()
const tabs = [
  { value: 'overview', label: '总览' },
  { value: 'orgs', label: '企业' },
  { value: 'audit', label: '审计' }
]

const tab = ref('overview')
const orgs = ref([])
const audit = ref({})
const loading = ref(false)
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const totals = computed(() => orgs.value.reduce((acc, org) => ({
  students: acc.students + (org.studentCount || 0),
  users: acc.users + (org.userCount || 0),
  leads: acc.leads + (org.leadCount || 0),
  aiUsed: acc.aiUsed + (org.aiUsed || 0)
}), { students: 0, users: 0, leads: 0, aiUsed: 0 }))

const topOrgs = computed(() => [...orgs.value]
  .sort((a, b) => (b.studentCount || 0) - (a.studentCount || 0))
  .slice(0, 6))

const isCurrent = (org) => String(localStorage.getItem('qm_active_org') || '') === String(org.id)

const loadOrgs = async () => {
  try {
    orgs.value = await api.orgs()
  } catch (e) {
    notify(e.message)
  }
}

const loadAudit = async () => {
  loading.value = true
  try {
    audit.value = await api.auditLogs({ limit: 50 })
  } catch (e) {
    audit.value = {}
    notify(e.message)
  } finally {
    loading.value = false
  }
}

// 代企业登录：先确认，再填事由（不少于 5 个字），后端写审计并通知该企业校长。
// 事由改成页面内表单（移动端底部弹层），避免浏览器 prompt 在手机上不可用、也无法留痕
const enterTarget = ref(null)
const enterReason = ref('')

const enterOrg = (org) => {
  enterTarget.value = org
  enterReason.value = ''
}

const confirmEnterOrg = async () => {
  const org = enterTarget.value
  if (!org || enterReason.value.length < 5) {
    notify('事由不少于 5 个字')
    return
  }
  try {
    await api.switchOrgAccess(org.id, { reason: enterReason.value })
  } catch (e) {
    notify(e.message)
    return
  }
  enterTarget.value = null
  localStorage.setItem('qm_active_org', String(org.id))
  localStorage.setItem('qm_active_org_name', org.name || '')
  notify(`已切换到 ${org.name}`)
  setTimeout(() => {
    router.push('/m/home')
    location.reload()
  }, 500)
}

const exitOrg = () => {
  localStorage.removeItem('qm_active_org')
  localStorage.removeItem('qm_active_org_name')
  notify('已退出企业视角')
  setTimeout(() => location.reload(), 400)
}

watch(tab, (value) => {
  if (value === 'audit' && !audit.value.items) loadAudit()
})

onMounted(async () => {
  await loadOrgs()
  await loadAudit()
})
</script>

<style scoped>
.hero { background: linear-gradient(150deg, var(--pine-hover), var(--pine-deep)); color: var(--on-dark); border: none; }
.hero-sub { display: flex; gap: 16px; margin-top: 10px; flex-wrap: wrap; font-size: 11.5px; color: #B9C7BE; }
.hero-sub b { color: var(--on-dark); margin-left: 3px; }
.right { display: flex; flex-direction: column; align-items: flex-end; }
.org { padding: 12px 14px; }
.org-stats { display: flex; gap: 14px; flex-wrap: wrap; margin-top: 7px; font-size: 11.5px; color: var(--ink-3); }
.org-stats b { color: var(--pine-deep); }
.log { padding: 11px 13px; }
</style>
