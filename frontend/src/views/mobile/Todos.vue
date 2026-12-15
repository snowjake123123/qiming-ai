<template>
  <div class="m-page">
    <div class="chip-tabs" style="margin-bottom: 12px">
      <button v-for="t in tabs" :key="t.value" :class="{ on: status === t.value }" @click="setStatus(t.value)">
        {{ t.label }}
      </button>
    </div>

    <div class="m-list">
      <div v-for="todo in items" :key="todo.id" class="m-card todo" :class="{ done: todo.status === 'DONE' }">
        <div class="row">
          <span class="tag" :class="typeTone(todo)">{{ typeLabel(todo) }}</span>
          <span v-if="todo.overdue" class="tag tag-cinnabar">逾期 {{ todo.overdueHours }}h</span>
          <span class="spacer"></span>
          <span class="small muted">{{ dueText(todo) }}</span>
        </div>
        <b class="todo-title">{{ todo.title }}</b>
        <p class="small todo-content">{{ todo.content }}</p>
        <div class="row" style="margin-top: 8px">
          <span class="small muted">{{ todo.status === 'DONE' ? '已完成' : '待处理' }}</span>
          <span class="spacer"></span>
          <!-- 待分班：点一下就能选班，保存即完成待办，不用再回学员档案里找这个孩子 -->
          <button v-if="canAssign && todo.status !== 'DONE' && isPendingClass(todo)"
                  class="btn btn-sm btn-pine" @click="startAssign(todo)">
            选班完成
          </button>
          <button v-if="todo.status !== 'DONE'" class="btn btn-sm" @click="complete(todo)">标记完成</button>
        </div>

        <div v-if="assignTodo && assignTodo.id === todo.id" class="assign-box">
          <select v-model="assignClassId" class="select">
            <option :value="null">请选择要分入的班级</option>
            <option v-for="c in classes" :key="c.id" :value="c.id">
              {{ c.name }}{{ c.capacity ? '（' + (c.studentCount || 0) + '/' + c.capacity + '）' : '' }}
            </option>
          </select>
          <div v-if="!classes.length" class="small muted" style="margin-top: 6px">
            还没有班级，请先在电脑端「班级与排课」建班后再分班
          </div>
          <div class="row" style="margin-top: 8px">
            <button class="btn btn-sm" :disabled="assigning" @click="cancelAssign">取消</button>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-primary" :disabled="!assignClassId || assigning" @click="confirmAssign">
              {{ assigning ? '分班中…' : '分班并完成' }}
            </button>
          </div>
        </div>
      </div>
      <div v-if="!items.length" class="empty">
        <b>没有待办</b>
        AI 转人工、低分回访、家长会跟进会自动出现在这里
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
// 分班只放给校长 / 平台管理员，老师与家长不显示选班入口
const canAssign = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

const tabs = [
  { value: 'PENDING', label: '待处理' },
  { value: 'DONE', label: '已完成' },
  { value: 'ALL', label: '全部' }
]
const status = ref('PENDING')
const items = ref([])
const toast = ref('')
// 待分班选班面板：一次只展开一条，选班保存即分班并完成待办
const classes = ref([])
const assignTodo = ref(null)
const assignClassId = ref(null)
const assigning = ref(false)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const load = async () => {
  try {
    items.value = await api.todos({ status: status.value })
  } catch (e) {
    notify(e.message)
  }
}

const setStatus = (value) => {
  status.value = value
  load()
}

const complete = async (todo) => {
  try {
    await api.todoDone(todo.id)
    notify('已完成')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const typeName = (type) => ({
  AI_HANDOFF: '转人工',
  SURVEY_FOLLOWUP: '低分回访',
  PARENT_MEETING: '家长会跟进',
  LESSON_OVERDRAFT: '课时不足',
  TODO_ESCALATED: '超时升级',
  MANUAL: '手动待办'
}[type] || '待办')

// 班级列表按需加载：校长进页面即可选班，老师不请求
const loadClasses = async () => {
  try {
    classes.value = (await api.classes()) || []
  } catch (e) {
    classes.value = []
  }
}

const startAssign = (todo) => {
  assignTodo.value = todo
  assignClassId.value = null
  if (!classes.value.length) loadClasses()
}

const cancelAssign = () => {
  assignTodo.value = null
  assignClassId.value = null
}

const confirmAssign = async () => {
  if (!assignTodo.value || !assignClassId.value || assigning.value) return
  assigning.value = true
  try {
    const data = await api.assignStudentClass(assignTodo.value.refId, assignClassId.value)
    notify(`已分到「${data.className || '班级'}」`)
    cancelAssign()
    // 分班成功后后端会自动收掉这条待分班待办，刷新列表即可看到它消失
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    assigning.value = false
  }
}

const typeClass = (type) => ({
  AI_HANDOFF: 'tag-cinnabar',
  SURVEY_FOLLOWUP: 'tag-amber',
  LESSON_OVERDRAFT: 'tag-cinnabar',
  PARENT_MEETING: 'tag-jade',
  TODO_ESCALATED: 'tag-cinnabar'
}[type] || 'tag-plain')

// 待分班待办沿用通用待办类型，靠「STUDENT + 待分班标题」识别，点击后能直接选班
const isPendingClass = (todo) => todo.type === 'MANUAL' && todo.refType === 'STUDENT'
  && !!todo.refId && String(todo.title || '').startsWith('待分班')

const typeLabel = (todo) => (isPendingClass(todo) ? '待分班' : typeName(todo.type))
const typeTone = (todo) => (isPendingClass(todo) ? 'tag-amber' : typeClass(todo.type))

const dueText = (todo) => {
  if (!todo.dueAt) return ''
  const due = String(todo.dueAt).replace('T', ' ').slice(5, 16)
  if (todo.status === 'DONE') return '完成于 ' + (todo.doneAt ? String(todo.doneAt).replace('T', ' ').slice(5, 16) : '')
  return (todo.overdue ? '已逾期 · ' : '截止 ') + due
}

onMounted(() => {
  load()
  if (canAssign.value) loadClasses()
})
</script>

<style scoped>
.todo { padding: 12px 14px; }
.todo.done { opacity: .62; }
.todo-title { display: block; font-size: 14px; margin-top: 6px; color: var(--ink); }
.todo-content { margin-top: 4px; color: var(--ink-2); line-height: 1.65; white-space: pre-wrap; }
.assign-box { margin-top: 10px; padding-top: 10px; border-top: 1px dashed var(--line-2); }
</style>
