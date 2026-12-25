<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">部门管理</div>
        <div class="page-sub">校区下的部门树：支持本地维护，也可从企业微信通讯录自动同步部门与员工</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="memberSyncOpen = true"><Icon name="renew" :size="14" /> 同步企微组织</button>
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
        <button class="btn btn-sm btn-primary" @click="openCreate"><Icon name="plus" :size="14" /> 新增部门</button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric accent">
        <div class="m-label">部门总数</div>
        <div class="m-value">{{ allRows.length }}<small>个</small></div>
        <div class="m-hint">含本地新建与企微同步部门</div>
      </div>
      <div class="metric">
        <div class="m-label">已关联企微</div>
        <div class="m-value">{{ mappedCount }}<small>个</small></div>
        <div class="m-hint">与企微部门自动对应，可随通讯录同步</div>
      </div>
      <div class="metric">
        <div class="m-label">本地维护</div>
        <div class="m-value">{{ allRows.length - mappedCount }}<small>个</small></div>
        <div class="m-hint">平台内自行创建的部门</div>
      </div>
      <div class="metric">
        <div class="m-label">覆盖校区</div>
        <div class="m-value">{{ coveredCampusCount }}<small>个</small></div>
        <div class="m-hint">已归属到校区的部门</div>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row" style="flex-wrap: wrap">
        <div class="field" style="width: 200px">
          <label>所属校区</label>
          <select v-model="filter.campusId" class="select">
            <option value="">全部校区</option>
            <option v-for="c in campuses" :key="c.id" :value="String(c.id)">{{ c.name }}</option>
          </select>
        </div>
        <div class="field" style="flex: 1; min-width: 180px">
          <label>搜索</label>
          <input v-model.trim="filter.keyword" class="input" placeholder="部门名称 / 校区名称" @keyup.enter="load" />
        </div>
        <div class="row" style="align-items: flex-end; gap: 8px">
          <button class="btn btn-sm btn-primary" @click="load">查询</button>
          <button class="btn btn-sm" @click="resetFilter">重置</button>
        </div>
      </div>

      <div class="small muted" style="margin-top: 10px">
        部门归属到校区后，员工可同时记录所属部门；企微同步时会优先按部门映射的校区自动归属员工校区。
        没有对应企微部门的团队可以直接在这里新建。
      </div>

      <div v-if="items.length" class="table-wrap" style="margin-top: 10px">
        <table class="table">
          <thead>
          <tr>
            <th>部门</th>
            <th>所属校区</th>
            <th>负责人</th>
            <th>员工数</th>
            <th>来源</th>
            <th>状态</th>
            <th style="text-align: right">操作</th>
          </tr>
          </thead>
          <tbody>
          <tr v-for="d in items" :key="d.id">
            <td>
              <div class="dept-name" :style="{ paddingLeft: (d.depth * 18) + 'px' }">
                <span v-if="d.depth > 0" class="dept-branch">└</span>
                <span class="name">{{ d.name }}</span>
                <span v-if="d.wecomDeptId" class="small muted mono">企微 ID {{ d.wecomDeptId }}</span>
              </div>
              <div v-if="d.path && d.depth > 0" class="small muted" style="margin-top: 2px">{{ d.path }}</div>
            </td>
            <td class="small">{{ d.campusName || '未指定校区' }}</td>
            <td class="small">{{ d.leaderName || '—' }}</td>
            <td class="small"><b>{{ d.memberCount || 0 }}</b> 人</td>
            <td>
              <span class="tag" :class="d.source === 'WECOM' ? 'tag-jade' : 'tag-plain'">
                {{ d.source === 'WECOM' ? '企微同步' : '本地新建' }}
              </span>
            </td>
            <td>
              <span class="tag" :class="d.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
                {{ d.status === 'ACTIVE' ? '启用' : '停用' }}
              </span>
            </td>
            <td style="text-align: right">
              <div class="row" style="gap: 5px; justify-content: flex-end">
                <button class="btn btn-sm" @click="openEdit(d)">编辑</button>
                <button class="btn btn-sm btn-ghost danger" @click="remove(d)">删除</button>
              </div>
            </td>
          </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty" style="margin-top: 10px">
        <b>还没有部门</b>
        点右上角「新增部门」本地创建，或点「同步企微组织」从企业微信通讯录自动同步
      </div>
    </div>

    <Drawer :open="formOpen" :title="form.id ? '编辑部门' : '新增部门'" @close="formOpen = false">
      <div class="stack">
        <div class="field">
          <label>部门名称（必填）</label>
          <input v-model.trim="form.name" class="input" required aria-required="true" placeholder="如 招生部 / 教学部" />
        </div>
        <div class="field-row">
          <div class="field">
            <label>所属校区</label>
            <select v-model="form.campusId" class="select">
              <option :value="null">未指定校区</option>
              <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>上级部门</label>
            <select v-model="form.parentId" class="select">
              <option :value="0">无（顶级部门）</option>
              <option v-for="d in parentOptions" :key="d.id" :value="d.id">
                {{ d.depth > 0 ? '　'.repeat(d.depth) + '└ ' : '' }}{{ d.name }}
              </option>
            </select>
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>部门负责人</label>
            <select v-model="form.leaderId" class="select">
              <option :value="null">未指定</option>
              <option v-for="m in members" :key="m.id" :value="m.id">
                {{ m.name }}<template v-if="m.title"> · {{ m.title }}</template>
              </option>
            </select>
          </div>
          <div class="field" style="max-width: 110px">
            <label>排序</label>
            <input v-model.number="form.sortNo" type="number" min="0" class="input" />
          </div>
        </div>
        <div class="field">
          <label>状态</label>
          <select v-model="form.status" class="select">
            <option value="ACTIVE">启用</option>
            <option value="DISABLED">停用</option>
          </select>
        </div>
        <div v-if="form.wecomDeptId" class="info-line">
          该部门由企微通讯录同步而来（企微部门 ID {{ form.wecomDeptId }}），修改名称或校区后，下次企微同步会按企微侧信息更新。
        </div>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.name" @click="submit">
            {{ saving ? '保存中…' : '保存' }}
          </button>
        </div>
      </div>
    </Drawer>

    <WecomMemberSyncDrawer :open="memberSyncOpen" initial-tab="auto" @close="memberSyncOpen = false" @synced="load" />

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import WecomMemberSyncDrawer from '../../components/WecomMemberSyncDrawer.vue'

const loading = ref(false)
const saving = ref(false)
const items = ref([])
const allRows = ref([])
const campuses = ref([])
const members = ref([])
const toast = ref('')
const formOpen = ref(false)
const memberSyncOpen = ref(false)
const filter = reactive({ campusId: '', keyword: '' })
const form = reactive({
  id: null, name: '', campusId: null, parentId: 0, leaderId: null,
  sortNo: 0, status: 'ACTIVE', wecomDeptId: null
})

const mappedCount = computed(() => allRows.value.filter((d) => d.wecomDeptId).length)
const coveredCampusCount = computed(() => new Set(allRows.value.map((d) => d.campusId).filter(Boolean)).size)
const parentOptions = computed(() => allRows.value.filter((d) => d.id !== form.id))

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const loadAll = async () => {
  try {
    const data = await api.departments()
    allRows.value = data?.items || []
  } catch (e) {
    allRows.value = []
  }
}

const load = async () => {
  loading.value = true
  try {
    const data = await api.departments({
      campusId: filter.campusId || undefined,
      keyword: filter.keyword || undefined
    })
    items.value = data?.items || []
    if (!filter.campusId && !filter.keyword) {
      allRows.value = items.value
    } else {
      await loadAll()
    }
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const loadCampuses = async () => {
  try {
    const data = await api.campuses()
    campuses.value = data?.items || []
  } catch (e) {
    campuses.value = []
  }
}

const loadMembers = async () => {
  try {
    const data = await api.members()
    members.value = Array.isArray(data) ? data : (data?.items || [])
  } catch (e) {
    members.value = []
  }
}

const resetFilter = () => {
  filter.campusId = ''
  filter.keyword = ''
  load()
}

const openCreate = () => {
  Object.assign(form, {
    id: null, name: '', campusId: filter.campusId ? Number(filter.campusId) : null,
    parentId: 0, leaderId: null, sortNo: 0, status: 'ACTIVE', wecomDeptId: null
  })
  formOpen.value = true
}

const openEdit = (row) => {
  Object.assign(form, {
    id: row.id,
    name: row.name || '',
    campusId: row.campusId ?? null,
    parentId: row.parentId || 0,
    leaderId: row.leaderId ?? null,
    sortNo: row.sortNo ?? 0,
    status: row.status || 'ACTIVE',
    wecomDeptId: row.wecomDeptId ?? null
  })
  formOpen.value = true
}

const submit = async () => {
  if (!form.name.trim()) {
    notify('请填写部门名称')
    return
  }
  saving.value = true
  try {
    const payload = {
      name: form.name.trim(),
      campusId: form.campusId,
      parentId: form.parentId || 0,
      leaderId: form.leaderId,
      sortNo: form.sortNo || 0,
      status: form.status
    }
    if (form.id) {
      await api.updateDepartment(form.id, payload)
      notify('部门已更新')
    } else {
      await api.createDepartment(payload)
      notify('部门已创建')
    }
    formOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const remove = async (row) => {
  if (!window.confirm(`删除部门「${row.name}」？有子部门或员工的部门不能删除。`)) return
  try {
    await api.deleteDepartment(row.id)
    notify('部门已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  await Promise.all([load(), loadCampuses(), loadMembers()])
})
</script>

<style scoped>
.dept-name { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.dept-branch { color: var(--ink-3); font-size: 11px; }
.danger { color: var(--cinnabar); }
.danger:hover { border-color: var(--cinnabar); color: var(--cinnabar); background: var(--cinnabar-soft); }
</style>
