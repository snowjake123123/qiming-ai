<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">课程与教材</div>
        <div class="page-sub">课程体系 / 教材 / 图文课 / 测验都在这里：进入课程卡片维护教材，再生成内容与测验</div>
      </div>
      <div class="page-actions">
        <input v-model="keyword" class="input" style="width: 190px" placeholder="搜索课程名称" @keyup.enter="load" />
        <button class="btn btn-sm" @click="load"><Icon name="search" :size="14" /> 搜索</button>
        <router-link v-if="canManage" to="/pc/import?type=courses" class="btn btn-sm">
          <Icon name="work" :size="14" /> 导入课程
        </router-link>
        <button v-if="canManage" class="btn btn-primary btn-sm" @click="openCreate">
          <Icon name="plus" :size="14" /> 新增课程
        </button>
      </div>
    </div>

    <div class="course-grid">
      <div v-for="course in courses" :key="course.id" class="card course-card">
        <div class="row">
          <div class="course-badge">{{ (course.category || course.name).slice(0, 2) }}</div>
          <div style="min-width: 0">
            <b class="course-name">{{ course.name }}</b>
            <div class="small muted">{{ course.classCount }} 个班级在用</div>
          </div>
          <span class="spacer"></span>
          <span class="tag" :class="course.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
            {{ course.status === 'ACTIVE' ? '启用' : '停用' }}
          </span>
        </div>

        <div class="row" style="margin-top: 10px; flex-wrap: wrap; gap: 6px">
          <span v-if="subjectName(course.subject)" class="tag tag-jade">{{ subjectName(course.subject) }}</span>
          <span v-if="course.category" class="tag tag-plain">{{ course.category }}</span>
          <span v-if="course.level" class="tag tag-amber">{{ course.level }}</span>
          <span v-if="course.ageRange" class="tag tag-plain">{{ course.ageRange }}</span>
          <span v-if="course.totalLessons" class="tag tag-plain">{{ course.totalLessons }} 课时</span>
          <span v-if="Number(course.unitPrice) > 0" class="tag tag-plain">￥{{ course.unitPrice }}/课时</span>
        </div>

        <p class="course-desc">{{ course.description || '还没有课程说明' }}</p>

        <div v-if="canManage" class="row" style="margin-top: 4px">
          <button class="btn btn-sm" @click="edit(course)">编辑</button>
          <button class="btn btn-sm btn-ghost" @click="remove(course)">删除</button>
        </div>
        <div class="row" style="margin-top: 6px">
          <router-link :to="'/pc/materials?courseId=' + course.id" class="btn-link">教材 / 图文课 / 测验 →</router-link>
          <span class="spacer"></span>
          <router-link :to="'/pc/lessons?courseId=' + course.id" class="btn-link">用它备课 →</router-link>
        </div>
      </div>

      <div v-if="!courses.length" class="card empty" style="grid-column: 1 / -1">
        <b>还没有课程</b>点右上角「新增课程」，或导入一份课程表
      </div>
    </div>

    <Drawer :open="formOpen" :title="form.id ? '编辑课程' : '新增课程'" @close="formOpen = false">
      <div class="stack">
        <div class="field">
          <label>课程名称</label>
          <input v-model="form.name" class="input" placeholder="如 幼儿英语启蒙" />
        </div>
        <div class="field-row">
          <div class="field"><label>分类</label><input v-model="form.category" class="input" placeholder="幼儿启蒙 / 拼读 / 口语" /></div>
          <div class="field"><label>级别</label><input v-model="form.level" class="input" placeholder="L1 / L2" /></div>
        </div>
        <div class="field">
          <label>学科（决定教材解析、图文课与测验的口径）</label>
          <select v-model="form.subject" class="select">
            <option :value="''">跟随机构品类（{{ defaultSubjectName }}）</option>
            <option v-for="s in subjects" :key="s.code" :value="s.code">{{ s.name }}</option>
          </select>
        </div>
        <div class="field-row">
          <div class="field"><label>适用年龄</label><input v-model="form.ageRange" class="input" placeholder="3-6 岁" /></div>
          <div class="field"><label>总课时</label><input v-model.number="form.totalLessons" type="number" min="0" class="input" /></div>
        </div>
        <div class="field">
          <label>课时单价（元）</label>
          <input v-model.number="form.unitPrice" type="number" min="0" class="input" placeholder="如 100" />
          <div class="small muted" style="margin-top: 4px">开单时按「课时 × 单价 − 优惠」自动带出应收，可手改。</div>
        </div>
        <div class="field">
          <label>课程说明（会作为 AI 备课的依据）</label>
          <textarea v-model="form.description" class="textarea" rows="4" placeholder="教材、教学目标、上课形式、家长关注点"></textarea>
        </div>
        <div class="field">
          <label>状态</label>
          <select v-model="form.status" class="select">
            <option value="ACTIVE">启用</option>
            <option value="ARCHIVED">停用</option>
          </select>
        </div>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.name.trim()" @click="save">
            {{ saving ? '保存中…' : '保存课程' }}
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
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const canManage = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

const courses = ref([])
const subjects = ref([])
const subjectCode = ref('')
const keyword = ref('')
const formOpen = ref(false)
const saving = ref(false)
const toast = ref('')
const form = reactive({
  id: null, name: '', category: '', subject: '', level: '', ageRange: '', totalLessons: 48,
  unitPrice: 0, description: '', status: 'ACTIVE'
})

const subjectName = (code) => {
  const target = code || subjectCode.value
  return subjects.value.find((s) => s.code === target)?.name || ''
}
const defaultSubjectName = computed(() => subjectName(subjectCode.value) || '少儿英语')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const load = async () => {
  try {
    courses.value = await api.courses({ keyword: keyword.value || undefined })
  } catch (e) {
    notify(e.message)
  }
}

const openCreate = () => {
  Object.assign(form, {
    id: null, name: '', category: '', subject: '', level: '', ageRange: '', totalLessons: 48,
    unitPrice: 0, description: '', status: 'ACTIVE'
  })
  formOpen.value = true
}

const edit = (course) => {
  Object.assign(form, {
    id: course.id, name: course.name || '', category: course.category || '',
    subject: course.subject || '',
    level: course.level || '', ageRange: course.ageRange || '',
    totalLessons: course.totalLessons ?? 0, unitPrice: course.unitPrice ?? 0,
    description: course.description || '',
    status: course.status || 'ACTIVE'
  })
  formOpen.value = true
}

const save = async () => {
  saving.value = true
  try {
    const payload = {
      name: form.name,
      category: form.category,
      subject: form.subject,
      level: form.level,
      ageRange: form.ageRange,
      totalLessons: form.totalLessons ?? 0,
      unitPrice: form.unitPrice ?? 0,
      description: form.description,
      status: form.status
    }
    if (form.id) {
      await api.updateCourse(form.id, payload)
      notify('课程已更新')
    } else {
      await api.createCourse(payload)
      notify('课程已新增')
    }
    formOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const remove = async (course) => {
  if (!window.confirm(`确定删除课程「${course.name}」？`)) return
  try {
    await api.deleteCourse(course.id)
    notify('课程已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  try {
    const [subjectList, profile] = await Promise.all([api.subjects(), api.subjectProfile()])
    subjects.value = subjectList
    subjectCode.value = profile.orgCategory || profile.code || ''
  } catch (e) { /* ignore */ }
  await load()
})
</script>

<style scoped>
.course-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(270px, 1fr)); gap: 12px; }
.course-card { display: flex; flex-direction: column; }
.course-badge { width: 40px; height: 40px; border-radius: var(--r-sm); display: grid; place-items: center; background: linear-gradient(135deg, var(--pine), var(--jade)); color: var(--on-dark); font-family: var(--kai); font-size: 14px; flex: none; }
.course-name { display: block; font-size: 14.5px; color: var(--ink); }
.course-desc { margin: 10px 0; font-size: 12px; line-height: 1.7; color: var(--ink-3); display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
</style>
