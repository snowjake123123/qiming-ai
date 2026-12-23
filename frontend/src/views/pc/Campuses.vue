<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">校区管理</div>
        <div class="page-sub">多校区、负责人与数据归属；排序最靠前的启用校区为默认校区</div>
      </div>
      <div class="page-actions">
        <button class="btn" @click="load">刷新</button>
        <button class="btn btn-primary" @click="openCampus()">新增校区</button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="card pad-sm"><div class="small muted">校区数</div><b style="font-size: 22px">{{ campuses.length }}</b></div>
      <div class="card pad-sm"><div class="small muted">学员总数</div><b style="font-size: 22px">{{ totals.students }}</b></div>
      <div class="card pad-sm"><div class="small muted">班级总数</div><b style="font-size: 22px">{{ totals.classes }}</b></div>
      <div class="card pad-sm"><div class="small muted">线索总数</div><b style="font-size: 22px">{{ totals.leads }}</b></div>
    </div>

    <div class="card pad-sm">
      <div class="small muted">
        校长可用顶栏切换校区看数据；老师和顾问只看到自己校区的学员、班级与线索。各校区人员在「角色与员工」里维护。
      </div>
      <div v-if="campuses.length" class="table-wrap" style="margin-top: 10px">
        <table class="table">
          <thead>
            <tr>
              <th>校区</th>
              <th>负责人</th>
              <th>学员 / 班级 / 线索</th>
              <th>排序</th>
              <th>状态</th>
              <th style="text-align: right">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="c in campuses" :key="c.id">
              <td>
                <div class="name">{{ c.name }}</div>
                <div class="small muted">
                  {{ c.address || '未填地址' }}<template v-if="c.phone"> · {{ c.phone }}</template>
                </div>
              </td>
              <td class="small">{{ c.principalName || '未指定' }}</td>
              <td class="small">{{ c.studentCount }} 人 / {{ c.classCount }} 个班 / {{ c.leadCount }} 条线索</td>
              <td class="small">{{ c.sortNo }}</td>
              <td>
                <span class="tag" :class="c.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
                  {{ c.status === 'ACTIVE' ? '启用' : '停用' }}
                </span>
              </td>
              <td style="text-align: right">
                <div class="row" style="gap: 5px; justify-content: flex-end">
                  <button class="btn btn-sm" @click="openCampus(c)">编辑</button>
                  <button class="btn btn-sm" @click="toggleCampus(c)">{{ c.status === 'ACTIVE' ? '停用' : '启用' }}</button>
                  <button class="btn btn-sm" @click="removeCampus(c)">删除</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty" style="margin-top: 10px">
        <b>还没有校区</b>
        新增后即可把学员、班级、线索分到不同校区
      </div>
    </div>

    <Drawer :open="campusOpen" :title="campusForm.id ? '编辑校区' : '新增校区'" @close="campusOpen = false">
      <div class="stack">
        <div class="field">
          <label>校区名称（必填）</label>
          <input v-model.trim="campusForm.name" class="input" required aria-required="true"
                 placeholder="如 城东校区" />
        </div>
        <div class="row" style="gap: 10px">
          <div class="field" style="flex: 1">
            <label>联系电话</label>
            <input v-model.trim="campusForm.phone" class="input" placeholder="前台电话" />
          </div>
          <div class="field" style="width: 110px">
            <label>排序</label>
            <input v-model.number="campusForm.sortNo" type="number" min="1" class="input" />
          </div>
        </div>
        <div class="field">
          <label>校区地址（必填）</label>
          <input v-model.trim="campusForm.address" class="input" required aria-required="true"
                 placeholder="详细地址，用于合同与上课提醒" />
        </div>
        <div class="field">
          <label>校区负责人</label>
          <select v-model="campusForm.principalId" class="select">
            <option :value="null">未指定</option>
            <option v-for="m in members" :key="m.id" :value="m.id">
              {{ m.name }}<template v-if="m.title"> · {{ m.title }}</template>
            </option>
          </select>
        </div>
        <div class="info-line">排序最靠前的启用校区是默认校区，新学员、新线索、新订单默认落到该校区。</div>
        <div class="row" style="margin-top: 8px">
          <span class="spacer"></span>
          <button class="btn" @click="campusOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="campusSaving" @click="saveCampus">
            {{ campusSaving ? '保存中…' : '保存' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const campuses = ref([])
const members = ref([])
const campusOpen = ref(false)
const campusSaving = ref(false)
const toast = ref('')
const campusForm = reactive({ id: null, name: '', address: '', phone: '', principalId: null, sortNo: 1 })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const totals = computed(() => {
  const sum = (key) => campuses.value.reduce((total, item) => total + Number(item[key] || 0), 0)
  return { students: sum('studentCount'), classes: sum('classCount'), leads: sum('leadCount') }
})

const load = async () => {
  try {
    const data = await api.campuses()
    campuses.value = data.items || []
  } catch (e) {
    notify(e.message)
  }
}

const loadMembers = async () => {
  try {
    const data = await api.members()
    members.value = Array.isArray(data) ? data : (data.items || [])
  } catch (e) { /* 无权限时忽略 */ }
}

const openCampus = (campus) => {
  Object.assign(campusForm, {
    id: campus?.id || null,
    name: campus?.name || '',
    address: campus?.address || '',
    phone: campus?.phone || '',
    principalId: campus?.principalId || null,
    sortNo: campus?.sortNo || campuses.value.length + 1
  })
  campusOpen.value = true
}

const saveCampus = async () => {
  if (!campusForm.name) {
    notify('请填写校区名称')
    return
  }
  if (!campusForm.address) {
    notify('请填写校区地址，合同与上课提醒会用到')
    return
  }
  campusSaving.value = true
  try {
    if (campusForm.id) {
      await api.updateCampus(campusForm.id, { ...campusForm })
    } else {
      await api.createCampus({ ...campusForm })
    }
    notify('校区已保存')
    campusOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    campusSaving.value = false
  }
}

const toggleCampus = async (campus) => {
  try {
    await api.updateCampus(campus.id, {
      name: campus.name,
      address: campus.address,
      phone: campus.phone,
      principalId: campus.principalId,
      sortNo: campus.sortNo,
      status: campus.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
    })
    notify(campus.status === 'ACTIVE' ? '校区已停用' : '校区已启用')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const removeCampus = async (campus) => {
  if (!window.confirm(`删除校区「${campus.name}」？有学员或班级的校区不能删除。`)) return
  try {
    await api.deleteCampus(campus.id)
    notify('校区已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  await Promise.all([load(), loadMembers()])
})
</script>
