<template>
  <Drawer :open="open" title="从企业微信同步成员" width="880px" @close="emit('close')">
    <div class="stack">
      <div class="info-line">
        读取企业微信通讯录成员，按「手机号优先、姓名唯一兜底」匹配平台在职员工。
        仅自动填充未填写账号的员工；冲突、重名、已填写不一致的情况不会自动覆盖，请人工确认。
        <div v-if="summary" class="summary-row">
          <span class="tag tag-plain">通讯录 {{ summary.memberCount || 0 }} 人</span>
          <span class="tag tag-jade">自动匹配 {{ summary.autoCount || 0 }}</span>
          <span class="tag tag-plain">已一致 {{ summary.sameCount || 0 }}</span>
          <span class="tag tag-amber">冲突 {{ summary.conflictCount || 0 }}</span>
          <span class="tag tag-plain">未匹配 {{ summary.unmatchedCount || 0 }}</span>
          <span v-if="summary.keepCount" class="tag tag-plain">保留原值 {{ summary.keepCount }}</span>
        </div>
        <div v-if="preview && preview.mobileAvailable === false" class="small muted" style="margin-top: 6px">
          企业微信通讯录未返回成员手机号，本次主要按姓名唯一匹配；重名或姓名不一致时请在右侧手动选择成员。
        </div>
      </div>

      <div v-if="error" class="warn-panel danger" role="alert">
        <div class="warn-head">无法读取企业微信通讯录</div>
        <div class="small">{{ error }}</div>
        <button class="btn btn-sm" style="margin-top: 7px" :disabled="loading" @click="loadPreview">重试</button>
      </div>

      <template v-else>
        <div v-if="loading" class="empty" style="padding: 18px">正在读取企业微信通讯录并匹配员工…</div>
        <template v-else-if="preview">
          <div v-if="!items.length" class="empty" style="padding: 18px">当前没有在职员工需要同步</div>
          <div v-else class="sync-table-wrap">
            <table class="table sync-table">
              <thead>
              <tr>
                <th>员工</th>
                <th>手机号</th>
                <th>当前企微账号</th>
                <th>匹配结果</th>
                <th style="width: 240px">处理方式</th>
              </tr>
              </thead>
              <tbody>
              <tr v-for="item in items" :key="item.staffId">
                <td>
                  <b>{{ item.staffName }}</b>
                  <div class="small muted">{{ roleLabel(item.role) }}</div>
                </td>
                <td class="small mono">{{ item.phone || '—' }}</td>
                <td class="small mono">{{ item.currentWecomUserId || '未填写' }}</td>
                <td>
                  <span class="tag" :class="statusTag(item.status)">{{ statusLabel(item.status) }}</span>
                  <div class="small muted" style="margin-top: 4px">{{ item.reason }}</div>
                  <div v-if="item.status === 'AUTO' && item.suggestedWecomUserId" class="small match-tip">
                    将填充：{{ item.suggestedName || item.suggestedWecomUserId }}（{{ item.suggestedWecomUserId }}）
                  </div>
                </td>
                <td>
                  <select v-model="picks[item.staffId]" class="select">
                    <option value="">{{ pickDefaultLabel(item) }}</option>
                    <option v-for="m in members" :key="m.userId" :value="m.userId">
                      {{ m.name || m.userId }}（{{ m.userId }}）{{ m.mobile ? ' · ' + m.mobile : '' }}{{ m.boundStaffName && m.boundStaffId !== item.staffId ? ' · 已绑定 ' + m.boundStaffName : '' }}
                    </option>
                  </select>
                </td>
              </tr>
              </tbody>
            </table>
          </div>
          <div class="row">
            <button class="btn btn-sm" :disabled="loading || syncing" @click="loadPreview">重新拉取通讯录</button>
            <span class="spacer"></span>
            <button class="btn btn-sm" :disabled="syncing" @click="emit('close')">关闭</button>
            <button class="btn btn-primary btn-sm" :disabled="loading || syncing || !canApply" @click="apply">
              {{ syncing ? '同步中…' : '应用并保存' }}
            </button>
          </div>
          <div class="small muted">
            点击「应用并保存」后，自动匹配项会写入员工档案；下拉框手动选择的成员也会一并保存。
          </div>
        </template>
      </template>

      <Toast :text="toast" />
    </div>
  </Drawer>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { api } from '../api'
import Drawer from './Drawer.vue'
import Toast from './Toast.vue'

const props = defineProps({
  open: { type: Boolean, default: false }
})
const emit = defineEmits(['close', 'synced'])

const loading = ref(false)
const syncing = ref(false)
const preview = ref(null)
const error = ref('')
const toast = ref('')
const picks = reactive({})

const items = computed(() => preview.value?.items || [])
const members = computed(() => preview.value?.members || [])
const summary = computed(() => preview.value?.summary || null)
const canApply = computed(() => items.value.some((item) => {
  if (picks[item.staffId]) return true
  return item.status === 'AUTO'
}))

const roleLabel = (role) => ({
  BOSS: '校长',
  SALES: '招生顾问',
  TEACHER: '老师',
  FINANCE: '财务'
}[role] || role || '员工')

const statusLabel = (status) => ({
  AUTO: '自动匹配',
  SAME: '已一致',
  CONFLICT: '冲突待确认',
  UNMATCHED: '未匹配',
  KEEP: '保留原值'
}[status] || status || '-')

const statusTag = (status) => ({
  AUTO: 'tag-jade',
  SAME: 'tag-jade',
  CONFLICT: 'tag-amber',
  UNMATCHED: 'tag-plain',
  KEEP: 'tag-plain'
}[status] || 'tag-plain')

const pickDefaultLabel = (item) => {
  if (item.status === 'AUTO') {
    return `自动填充 ${item.suggestedName || item.suggestedWecomUserId}（${item.suggestedWecomUserId}）`
  }
  if (item.status === 'SAME') return '保持不变（已一致）'
  if (item.status === 'KEEP') return '保留当前账号'
  if (item.status === 'CONFLICT') return item.currentWecomUserId ? '保留当前账号，不修改' : '暂不处理'
  return '暂不处理'
}

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const loadPreview = async () => {
  loading.value = true
  error.value = ''
  try {
    preview.value = (await api.wecomMembersPreview()) || {}
    Object.keys(picks).forEach((key) => delete picks[key])
  } catch (e) {
    preview.value = null
    error.value = e.message || '读取企业微信通讯录失败'
  } finally {
    loading.value = false
  }
}

const apply = async () => {
  syncing.value = true
  try {
    const overrides = []
    items.value.forEach((item) => {
      const chosen = picks[item.staffId]
      if (chosen) {
        overrides.push({ staffId: item.staffId, wecomUserId: chosen })
      }
    })
    const result = await api.syncWecomMembers({ overrides })
    notify(result?.message || '同步完成')
    emit('synced')
    await loadPreview()
  } catch (e) {
    notify(e.message)
  } finally {
    syncing.value = false
  }
}

watch(() => props.open, (open) => {
  if (open) loadPreview()
})
</script>

<style scoped>
.summary-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}
.match-tip {
  color: var(--jade);
  margin-top: 2px;
}
.sync-table-wrap {
  max-height: 52vh;
  overflow: auto;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--card);
}
.sync-table {
  min-width: 720px;
}
.sync-table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  background: var(--card);
}
.sync-table tbody tr {
  cursor: default;
}
.sync-table td {
  vertical-align: top;
}
.sync-table .select {
  min-width: 200px;
  padding: 7px 9px;
  font-size: 12.5px;
}
</style>
