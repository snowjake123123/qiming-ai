<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">角色与员工</div>
        <div class="page-sub">按校区维护员工账号并分配角色；角色决定账号可见菜单与数据范围，人员必须归属到具体校区</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="memberSyncOpen = true"><Icon name="renew" :size="14" /> 同步企微组织与成员</button>
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
        <button class="btn btn-sm btn-primary" v-action="'staff.create'" @click="openCreate"><Icon name="plus" :size="14" /> 新增员工</button>
      </div>
    </div>

    <div class="grid grid-4">
      <div class="metric accent">
        <div class="m-label">员工总数</div>
        <div class="m-value">{{ summary.total || 0 }}<small>人</small></div>
        <div class="m-hint">校长 {{ summary.BOSS || 0 }} · 老师 {{ summary.TEACHER || 0 }} · 财务 {{ summary.FINANCE || 0 }}</div>
      </div>
      <div class="metric">
        <div class="m-label">校长</div>
        <div class="m-value">{{ summary.BOSS || 0 }}<small>人</small></div>
        <div class="m-hint">可看全机构数据并分配线索</div>
      </div>
      <div class="metric">
        <div class="m-label">招生顾问</div>
        <div class="m-value">{{ summary.SALES || 0 }}<small>人</small></div>
        <div class="m-hint">负责线索池跟进与渠道转化</div>
      </div>
      <div class="metric">
        <div class="m-label">老师</div>
        <div class="m-value">{{ summary.TEACHER || 0 }}<small>人</small></div>
        <div class="m-hint">只看到自己带的班级与学员</div>
      </div>
    </div>

    <div class="card" style="margin-top: 16px">
      <div class="row" style="flex-wrap: wrap">
        <div class="field" style="width: 190px">
          <label>校区</label>
          <select v-model="filter.campusId" class="select">
            <option value="">跟随顶栏校区</option>
            <option v-for="c in campuses" :key="c.id" :value="String(c.id)">{{ c.name }}</option>
          </select>
        </div>
        <div class="field" style="width: 170px">
          <label>角色</label>
          <select v-model="filter.role" class="select">
            <option value="ALL">全部角色</option>
            <option v-for="r in roles" :key="r.code" :value="r.code">{{ r.name }}</option>
          </select>
        </div>
        <div class="field" style="width: 170px">
          <label>部门</label>
          <select v-model="filter.departmentId" class="select">
            <option value="">全部部门</option>
            <option v-for="d in departments" :key="d.id" :value="String(d.id)">
              {{ d.depth > 0 ? '　'.repeat(d.depth) + '└ ' : '' }}{{ d.name }}
            </option>
          </select>
        </div>
        <div class="field" style="flex: 1; min-width: 180px">
          <label>搜索</label>
          <input v-model.trim="filter.keyword" class="input" placeholder="姓名 / 账号 / 手机号" @keyup.enter="load" />
        </div>
        <div class="row" style="align-items: flex-end; gap: 8px">
          <button class="btn btn-sm btn-primary" @click="load">查询</button>
          <button class="btn btn-sm" @click="resetFilter">重置</button>
        </div>
      </div>

      <div class="table-wrap" style="margin-top: 12px">
        <table class="table">
          <thead>
          <tr>
            <th>姓名</th>
            <th>登录账号</th>
            <th>角色</th>
            <th>职位</th>
            <th>所属校区</th>
            <th>所属部门</th>
            <th>手机号</th>
            <th>状态</th>
            <th>最近登录</th>
            <th style="text-align: right">操作</th>
          </tr>
          </thead>
          <tbody>
          <tr v-for="item in items" :key="item.id">
            <td><span class="name">{{ item.name }}</span></td>
            <td class="small mono">{{ item.username }}</td>
            <td><span class="tag tag-plain">{{ item.roleName }}</span></td>
            <td class="small">{{ item.title || '—' }}</td>
            <td class="small">{{ item.campusName || '总部' }}</td>
            <td class="small">{{ item.departmentName || '—' }}</td>
            <td class="small mono">{{ item.phone || '—' }}</td>
            <td>
              <span class="tag" :class="item.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
                {{ item.status === 'ACTIVE' ? '启用' : '停用' }}
              </span>
              <span v-if="item.handoverToId" class="tag tag-amber" style="margin-left: 4px">
                已交接
              </span>
            </td>
            <td class="small muted">
              {{ (item.lastLoginAt || '').replace('T', ' ').slice(0, 16) || '—' }}
              <div v-if="item.handoverAt" class="small muted">
                交接 {{ (item.handoverAt || '').replace('T', ' ').slice(0, 10) }} → {{ userName(item.handoverToId) }}
              </div>
            </td>
            <td style="text-align: right">
              <div class="row" style="gap: 5px; justify-content: flex-end; flex-wrap: wrap">
                <button class="btn btn-sm" v-action="'staff.role'" @click="openEdit(item)">编辑</button>
                <button class="btn btn-sm" @click="openHandover(item)">
                  {{ item.handoverToId ? '剩余交接' : '离职交接' }}
                </button>
                <button v-if="!item.handoverToId" class="btn btn-sm" v-action="'staff.role'" @click="toggleStatus(item)">
                  {{ item.status === 'ACTIVE' ? '停用' : '启用' }}
                </button>
                <button class="btn btn-sm btn-ghost danger" v-action="'staff.role'" @click="remove(item)">删除</button>
              </div>
            </td>
          </tr>
          <tr v-if="!items.length">
            <td colspan="10">
              <div class="empty">
                <b>还没有员工</b>
                点右上角「新增员工」，给员工开通账号并选择角色与所属校区
              </div>
            </td>
          </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div class="split" style="margin-top: 16px">
      <div class="card">
        <div class="card-title">角色说明</div>
        <div class="card-hint">
          角色决定账号可见菜单与数据范围，改角色后下次登录生效；新增自定义角色请到「系统设置 · 角色与权限」创建，再回这里给员工选择
        </div>
        <div class="role-list">
          <div v-for="r in roles" :key="r.code" class="role-item">
            <b>{{ r.name }}</b>
            <span>{{ r.desc }}</span>
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-title">各校区人数</div>
        <div class="card-hint">企业原有人员统一在总部，新校区人员到对应校区新增</div>
        <div class="campus-list">
          <div v-for="row in campusCounts" :key="row.campusId" class="campus-row">
            <span class="small">{{ row.campusName }}</span>
            <span class="spacer"></span>
            <b class="mono">{{ row.count }}</b><span class="small muted">人</span>
          </div>
          <div v-if="!campusCounts.length" class="empty" style="padding: 12px">还没有校区</div>
        </div>
      </div>
    </div>

    <div class="card" style="margin-top: 16px">
      <div class="row">
        <div class="card-title" style="margin: 0">最近交接记录</div>
        <span class="spacer"></span>
        <span class="small muted">交接后原账号停用，已登录的会话也不能再访问数据</span>
      </div>
      <div v-if="handovers.length" class="table-wrap" style="margin-top: 10px">
        <table class="table">
          <thead>
          <tr>
            <th>时间</th>
            <th>离职人员</th>
            <th>接收人</th>
            <th>交接内容</th>
            <th>说明</th>
          </tr>
          </thead>
          <tbody>
          <tr v-for="row in handovers" :key="row.id">
            <td class="small mono">{{ (row.createdAt || '').replace('T', ' ').slice(0, 16) }}</td>
            <td class="small">{{ row.fromUserName }}</td>
            <td class="small">{{ row.toUserName }}</td>
            <td class="small">{{ handoverSummary(row.counts) }}</td>
            <td class="small muted">{{ row.reason || '—' }}</td>
          </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty" style="margin-top: 10px">
        <b>还没有交接记录</b>
        员工离职时点「离职交接」，选择接收人与范围后在这里留痕
      </div>
    </div>

    <Drawer :open="formOpen" :title="form.id ? '编辑员工' : '新增员工'" @close="formOpen = false">
      <div class="stack">
        <div class="field-row">
          <div class="field"><label>姓名</label><input v-model="form.name" class="input" placeholder="真实姓名" /></div>
          <div class="field">
            <label>登录账号</label>
            <input v-model="form.username" class="input" :disabled="Boolean(form.id)" placeholder="全局唯一，用于登录" />
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>角色</label>
            <select v-model="form.role" class="select">
              <option v-for="r in roles" :key="r.code" :value="r.code">{{ r.name }}</option>
            </select>
          </div>
          <div class="field"><label>职位（可选）</label><input v-model="form.title" class="input" placeholder="如 教学主管" /></div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>所属校区</label>
            <select v-model="form.campusId" class="select">
              <option :value="null">请选择校区</option>
              <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field"><label>手机号</label><input v-model="form.phone" class="input" placeholder="用于联系与找回" /></div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>所属部门（可选）</label>
            <select v-model="form.departmentId" class="select">
              <option :value="null">不指定部门</option>
              <option v-for="d in formDepartmentOptions" :key="d.id" :value="d.id">
                {{ d.depth > 0 ? '　'.repeat(d.depth) + '└ ' : '' }}{{ d.name }}
              </option>
            </select>
            <div class="field-hint">先选校区再选部门；部门可在「部门管理」维护，或从企微通讯录自动同步。</div>
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>企业微信成员账号（可选）</label>
            <input v-model.trim="form.wecomUserId" class="input" placeholder="企业微信成员账号 userid，如 zhangsan" />
            <div class="field-hint">用于给家长发送企业微信名片（business_card）、客户联系接待与群发，需员工在「客户联系」使用范围内；也可点击页面右上角「同步企微组织与成员」自动匹配并配置部门-校区映射。</div>
          </div>
          <div class="field">
            <label>企业微信名片二维码（可选）</label>
            <input v-model.trim="form.wecomQrUrl" class="input" placeholder="上传二维码图片或填写图片地址" />
            <div class="row" style="margin-top: 6px; gap: 6px; align-items: center">
              <button type="button" class="btn btn-sm" :disabled="qrUploading" @click="qrInput?.click()">
                {{ qrUploading ? '上传中…' : '上传二维码图片' }}
              </button>
              <input ref="qrInput" type="file" accept="image/png,image/jpeg,image/webp" hidden @change="uploadQr" />
              <button v-if="form.wecomQrUrl" type="button" class="btn btn-sm btn-ghost"
                      @click="form.wecomQrUrl = ''">清除</button>
            </div>
            <div v-if="form.wecomQrUrl" style="margin-top: 6px">
              <img :src="api.fileUrl(form.wecomQrUrl)" alt="名片二维码预览"
                   style="width: 96px; height: 96px; object-fit: contain; border: 1px solid var(--line); border-radius: 8px; background: #fff" />
            </div>
            <div class="field-hint">名片 48 小时内已发过或发送失败时，会兜底发送该二维码图片。</div>
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>{{ form.id ? '重置密码（留空不改）' : '初始密码' }}</label>
            <input v-model="form.password" class="input" placeholder="默认 123456" />
          </div>
          <div v-if="form.id && !statusLocked" class="field">
            <label>状态</label>
            <select v-model="form.status" class="select">
              <option value="ACTIVE">启用</option>
              <option value="DISABLED">停用</option>
            </select>
          </div>
        </div>
        <div class="info-line">
          员工归属校区后，招生顾问、老师与自定义角色只能看到本校区范围内的数据；校长可切换校区查看。
        </div>
        <div v-if="statusLocked" class="info-line">
          该员工已完成离职交接，账号已停用且不能重新启用；如需恢复使用请新建账号。
        </div>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !canSave" @click="submit">
            {{ saving ? '保存中…' : form.id ? '保存修改' : '创建员工' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="handoverOpen" title="离职交接" @close="handoverOpen = false">
      <div v-if="handoverTarget" class="stack">
        <div class="info-line">
          <template v-if="handoverTarget.handoverToId">
            「{{ handoverTarget.name }}」已离职，但名下还有未交接的数据。选择接收人后把剩余部分转过去，
            账号仍保持停用。
          </template>
          <template v-else>
            将「{{ handoverTarget.name }} · {{ handoverTarget.username }}」名下的数据转给接收人。
            确认后该账号立即停用，不能再登录，也看不到这些数据。
          </template>
        </div>

        <div class="field">
          <label>接收人</label>
          <select v-model="handoverForm.toUserId" class="select">
            <option :value="null">请选择在职员工</option>
            <option v-for="m in receivers" :key="m.id" :value="m.id">
              {{ m.name }} · {{ m.roleName }} · {{ m.campusName || '总部' }}
            </option>
          </select>
          <div class="small muted" style="margin-top: 4px">线索与学员的分管人、班级授课老师、待办都会切给这个人</div>
        </div>

        <div class="field">
          <label>交接范围</label>
          <div v-if="handoverLoading" class="small muted">正在统计名下数据…</div>
          <div v-else class="stack" style="gap: 8px">
            <label v-for="item in handoverItems" :key="item.key" class="switch-row"
                   :class="{ on: handoverForm.scopes.includes(item.key) }">
              <input type="checkbox" :checked="handoverForm.scopes.includes(item.key)"
                     style="width: 16px; height: 16px; flex: none; accent-color: var(--jade)"
                     @change="toggleScope(item.key)" />
              <span class="switch-text">
                <b>{{ item.label }} · {{ item.count }}</b>
                <em class="small muted">{{ item.hint }}</em>
              </span>
            </label>
          </div>
        </div>

        <div class="field">
          <label>交接说明（可选）</label>
          <textarea v-model="handoverForm.reason" class="textarea" rows="3"
                    placeholder="如：8 月底离职，客户已电话沟通"></textarea>
        </div>

        <div class="row">
          <button class="btn" @click="handoverOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="handoverSaving || !handoverForm.toUserId"
                  @click="submitHandover">
            {{ handoverSaving ? '交接中…' : '确认交接并停用账号' }}
          </button>
        </div>
      </div>
    </Drawer>

    <WecomMemberSyncDrawer :open="memberSyncOpen" @close="memberSyncOpen = false" @synced="loadAllAfterSync" />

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
const campuses = ref([])
const departments = ref([])
const roles = ref([])
const summary = ref({})
const toast = ref('')
const formOpen = ref(false)
const memberSyncOpen = ref(false)
const statusLocked = ref(false)
const filter = reactive({ campusId: '', role: 'ALL', departmentId: '', keyword: '' })
const form = reactive({
  id: null, name: '', username: '', role: 'SALES', title: '', phone: '',
  wecomUserId: '', wecomQrUrl: '',
  campusId: null, departmentId: null, password: '', status: 'ACTIVE'
})
const qrInput = ref(null)
const qrUploading = ref(false)
const handovers = ref([])
const allStaff = ref([])
const handoverOpen = ref(false)
const handoverLoading = ref(false)
const handoverSaving = ref(false)
const handoverTarget = ref(null)
const handoverPreview = ref(null)
const handoverForm = reactive({ toUserId: null, scopes: [], reason: '' })

const campusCounts = computed(() => summary.value.campusCounts || [])
// 部门下拉按当前表单所选校区过滤：未指定校区的部门通用，保留当前已选部门避免编辑时丢失
const formDepartmentOptions = computed(() => departments.value.filter((d) => {
  if (form.id && d.id === form.departmentId) return true
  return !d.campusId || !form.campusId || d.campusId === form.campusId
}))
const handoverItems = computed(() => handoverPreview.value?.items || [])
const receivers = computed(() => allStaff.value.filter(
  (item) => item.status === 'ACTIVE' && item.id !== handoverTarget.value?.id
))
const userMap = computed(() => Object.fromEntries(items.value.map((item) => [item.id, item.name])))
const canSave = computed(() => Boolean(form.name.trim())
  && (form.id || form.username.trim())
  && Boolean(form.campusId))

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const load = async () => {
  loading.value = true
  try {
    const data = await api.staff({
      campusId: filter.campusId || undefined,
      role: filter.role === 'ALL' ? undefined : filter.role,
      departmentId: filter.departmentId || undefined,
      keyword: filter.keyword || undefined
    })
    items.value = data.items || []
    campuses.value = data.campuses || []
    roles.value = data.roles || []
    summary.value = data.summary || {}
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const resetFilter = () => {
  filter.campusId = ''
  filter.role = 'ALL'
  filter.departmentId = ''
  filter.keyword = ''
  load()
}

const loadDepartments = async () => {
  try {
    const data = await api.departments()
    departments.value = data?.items || []
  } catch (e) {
    departments.value = []
  }
}

const openCreate = () => {
  const fallback = filter.campusId
    ? Number(filter.campusId)
    : (summary.value.campusCounts?.[0]?.campusId || null)
  Object.assign(form, {
    id: null, name: '', username: '', role: 'SALES', title: '', phone: '',
    wecomUserId: '', wecomQrUrl: '',
    campusId: fallback, departmentId: null, password: '', status: 'ACTIVE'
  })
  statusLocked.value = false
  formOpen.value = true
}

const openEdit = (item) => {
  Object.assign(form, {
    id: item.id,
    name: item.name || '',
    username: item.username || '',
    role: item.role || 'SALES',
    title: item.title || '',
    phone: item.phone || '',
    wecomUserId: item.wecomUserId || '',
    wecomQrUrl: item.wecomQrUrl || '',
    campusId: item.campusId ?? null,
    departmentId: item.departmentId ?? null,
    password: '',
    status: item.status || 'ACTIVE'
  })
  statusLocked.value = Boolean(item.handoverToId)
  formOpen.value = true
}

const uploadQr = async (event) => {
  const file = event.target.files?.[0]
  if (!file) return
  if (file.size > 5 * 1024 * 1024) {
    notify('二维码图片不能超过 5MB')
    event.target.value = ''
    return
  }
  qrUploading.value = true
  try {
    const res = await api.uploadFile(file)
    form.wecomQrUrl = res?.url || ''
    notify('二维码已上传')
  } catch (e) {
    notify(e.message)
  } finally {
    qrUploading.value = false
    event.target.value = ''
  }
}

const submit = async () => {
  saving.value = true
  try {
    if (form.id) {
      await api.updateStaff(form.id, {
        name: form.name, role: form.role, title: form.title, phone: form.phone,
        wecomUserId: form.wecomUserId, wecomQrUrl: form.wecomQrUrl,
        campusId: form.campusId, departmentId: form.departmentId || 0,
        password: form.password || null,
        status: statusLocked.value ? undefined : form.status
      })
      notify('员工信息已更新')
    } else {
      await api.createStaff({
        name: form.name, username: form.username, role: form.role, title: form.title,
        phone: form.phone, wecomUserId: form.wecomUserId, wecomQrUrl: form.wecomQrUrl,
        campusId: form.campusId, departmentId: form.departmentId || 0,
        password: form.password
      })
      notify('员工已创建')
    }
    formOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const toggleStatus = async (item) => {
  try {
    await api.updateStaff(item.id, { status: item.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE' })
    notify(item.status === 'ACTIVE' ? '已停用该账号' : '已启用该账号')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const remove = async (item) => {
  if (!window.confirm(`删除员工「${item.name}（${item.username}）」？删除后该账号无法登录。`)) return
  try {
    await api.deleteStaff(item.id)
    notify('员工已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const userName = (id) => userMap.value[id] || '—'

const handoverSummary = (counts) => {
  const labels = [['LEAD', '线索'], ['STUDENT', '学员'], ['CLASS', '班级'], ['TRIAL', '试听'], ['TODO', '待办']]
  const parts = labels
    .filter(([key]) => Number(counts?.[key] || 0) > 0)
    .map(([key, label]) => `${label} ${counts[key]}`)
  return parts.length ? parts.join('、') : '无数据'
}

const openHandover = async (item) => {
  handoverTarget.value = item
  handoverForm.toUserId = null
  handoverForm.scopes = []
  handoverForm.reason = ''
  handoverPreview.value = null
  handoverOpen.value = true
  handoverLoading.value = true
  try {
    const data = await api.staffHandoverPreview(item.id)
    handoverPreview.value = data
    handoverForm.scopes = (data.items || []).filter((row) => Number(row.count) > 0).map((row) => row.key)
  } catch (e) {
    notify(e.message)
    handoverOpen.value = false
  } finally {
    handoverLoading.value = false
  }
}

const toggleScope = (key) => {
  const index = handoverForm.scopes.indexOf(key)
  if (index >= 0) {
    handoverForm.scopes.splice(index, 1)
  } else {
    handoverForm.scopes.push(key)
  }
}

const submitHandover = async () => {
  if (!handoverTarget.value || !handoverForm.toUserId) return
  const target = receivers.value.find((item) => item.id === handoverForm.toUserId)
  if (!window.confirm(`确认把「${handoverTarget.value.name}」名下数据交接给「${target?.name || ''}」？交接后原账号会立即停用。`)) return
  handoverSaving.value = true
  try {
    const data = await api.staffHandover(handoverTarget.value.id, {
      toUserId: handoverForm.toUserId,
      scopes: handoverForm.scopes,
      reason: handoverForm.reason
    })
    notify(`交接完成：${handoverSummary(data.counts)}`)
    handoverOpen.value = false
    await Promise.all([load(), loadHandovers(), loadAllStaff()])
  } catch (e) {
    notify(e.message)
  } finally {
    handoverSaving.value = false
  }
}

const loadHandovers = async () => {
  try {
    handovers.value = await api.staffHandovers()
  } catch (e) { /* 无权限时忽略 */ }
}

const loadAllStaff = async () => {
  try {
    const data = await api.staff()
    allStaff.value = data.items || []
  } catch (e) { /* 无权限时忽略 */ }
}

const loadAllAfterSync = async () => {
  await Promise.all([load(), loadAllStaff(), loadDepartments()])
}

onMounted(async () => {
  await Promise.all([load(), loadHandovers(), loadAllStaff(), loadDepartments()])
})
</script>

<style scoped>
.role-list { display: flex; flex-direction: column; gap: 10px; margin-top: 12px; }
.role-item { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 11px 13px; background: #FBF8EF; display: flex; flex-direction: column; gap: 3px; }
.role-item b { font-size: 13px; color: var(--pine-deep); }
.role-item span { font-size: 11.5px; color: var(--ink-3); line-height: 1.6; }
.campus-list { display: flex; flex-direction: column; gap: 8px; margin-top: 12px; }
.campus-row { display: flex; align-items: center; gap: 6px; border-bottom: 1px dashed var(--line-2); padding-bottom: 7px; }
.campus-row b { color: var(--pine-deep); }
.danger { color: var(--cinnabar); }
.danger:hover { border-color: var(--cinnabar); color: var(--cinnabar); background: var(--cinnabar-soft); }
</style>
