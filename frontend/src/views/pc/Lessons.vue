<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">AI 助教备课</div>
        <div class="page-sub">选班级 → 选课程 → 填单元，一次生成教学目标、流程、练习与家长话术</div>
      </div>
      <div class="page-actions">
        <router-link to="/pc/courses" class="btn btn-sm"><Icon name="work" :size="14" /> 课程管理</router-link>
      </div>
    </div>

    <div class="card prepare">
      <div class="prepare-grid">
        <div class="step">
          <div class="step-label"><span class="step-no">1</span>选择班级</div>
          <select v-model="classId" class="select" @change="syncClass">
            <option :value="null" disabled>请选择班级</option>
            <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
          </select>
        </div>

        <div class="step">
          <div class="step-label"><span class="step-no">2</span>课程</div>
          <select v-model="courseId" class="select" @change="syncCourse">
            <option :value="null">跟随班级课程</option>
            <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}{{ c.level ? ' · ' + c.level : '' }}</option>
          </select>
        </div>

        <div class="step">
          <div class="step-label"><span class="step-no">3</span>单元 / 主题</div>
          <input v-model="unit" class="input" placeholder="如 Unit 3 或 动物主题" />
          <div class="chip-row">
            <button v-for="preset in unitPresets" :key="preset" class="chip" @click="unit = preset">{{ preset }}</button>
          </div>
        </div>

        <div class="step">
          <div class="step-label"><span class="step-no">4</span>课堂时长</div>
          <div class="segment">
            <button v-for="item in [60, 90, 120]" :key="item" :class="{ on: duration === item }" @click="duration = item">
              {{ item }} 分钟
            </button>
          </div>
        </div>
      </div>

      <div class="context-row">
        <span v-if="currentClass" class="tag tag-plain">{{ currentClass.studentCount || 0 }} 名学员</span>
        <span v-if="currentClass?.teacherName" class="tag tag-plain">班主任 {{ currentClass.teacherName }}</span>
        <span v-if="currentCourse?.category" class="tag tag-amber">{{ currentCourse.category }}</span>
        <span v-if="currentCourse?.level" class="tag tag-plain">{{ currentCourse.level }}</span>
        <span v-if="currentCourse?.ageRange" class="tag tag-plain">{{ currentCourse.ageRange }}</span>
        <span v-if="currentCourse?.totalLessons" class="tag tag-plain">共 {{ currentCourse.totalLessons }} 课时</span>
        <span class="spacer"></span>
        <button class="btn btn-primary" :disabled="loading || !classId" @click="generate">
          <Icon name="spark" :size="15" /> {{ loading ? 'AI 正在备课…' : '一键生成教案' }}
        </button>
      </div>
      <div v-if="currentCourse?.description" class="course-desc">课程目标：{{ currentCourse.description }}</div>
      <div v-if="!classes.length" class="info-line" style="margin-top: 8px">
        你还没有带班，请联系校长在「学员档案 → 班级与排课」里把班级分配给你。
      </div>
    </div>

    <div class="split">
      <div class="card">
        <div v-if="loading" class="empty">
          <b>AI 正在备课</b>会结合课程级别、本班高频错词和单元目标生成
        </div>

        <div v-else-if="plan" class="stack">
          <div class="plan-head">
            <div>
              <b class="plan-title">{{ plan.unitName }}</b>
              <div class="small muted">
                {{ plan.className }} · {{ plan.courseName || '未绑定课程' }} · {{ plan.durationMin }} 分钟
              </div>
            </div>
            <span class="spacer"></span>
            <span class="tag" :class="plan.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">
              {{ plan.source === 'MODEL' ? '模型生成' : '基础文案' }}
            </span>
          </div>

          <div v-for="(block, bi) in blocks" :key="block.key" class="plan-block">
            <div class="row" style="margin-bottom: 8px">
              <span class="block-no">{{ String(bi + 1).padStart(2, '0') }}</span>
              <b class="small" style="color: var(--pine)">{{ block.label }}</b>
              <span class="spacer"></span>
              <button v-if="block.key !== 'parentScript'" class="btn-link" @click="addItem(block.key)">+ 新增</button>
            </div>
            <div v-if="block.key !== 'parentScript'" class="stack" style="gap: 6px">
              <div v-for="(item, idx) in plan[block.key]" :key="idx" class="row" style="flex-wrap: nowrap">
                <span class="index mono">{{ idx + 1 }}</span>
                <input v-model="plan[block.key][idx]" class="input" />
                <button class="btn btn-sm btn-ghost" @click="plan[block.key].splice(idx, 1)">×</button>
              </div>
            </div>
            <textarea v-else v-model="plan.parentScript" class="textarea" rows="3"></textarea>
          </div>

          <div class="row" style="flex-wrap: wrap">
            <button class="btn btn-primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存教案' }}</button>
            <button class="btn" @click="generate">重新生成</button>
            <button class="btn" @click="copyPlan"><Icon name="copy" :size="14" /> 复制教案</button>
            <button v-if="plan.id && plan.status !== 'CONFIRMED'" class="btn" @click="confirmPlan">确认教案</button>
            <span class="spacer"></span>
            <span class="small muted">生成内容需老师确认后使用，可直接修改</span>
          </div>
        </div>

        <div v-else-if="!plans.length" class="empty">
          <b>还没有生成教案</b>先在上方选好班级和课程，再点「一键生成教案」
        </div>

        <div v-else class="empty">
          <b>还没有选中教案</b>右侧「已保存教案」已有 {{ plans.length }} 份，点任意一份即可查看或继续修改；也可以在上方点「一键生成教案」生成新教案
        </div>
      </div>

      <div class="stack">
        <div class="card">
          <div class="card-title">已保存教案 <span class="spacer"></span><span class="small muted">{{ plans.length }} 份</span></div>
          <div class="stack" style="margin-top: 10px">
            <button v-for="p in plans" :key="p.id" class="plan-item" @click="loadPlan(p)">
              <div class="row">
                <b class="small">{{ p.unitName || '未命名单元' }}</b>
                <span class="spacer"></span>
                <span class="tag" :class="p.status === 'CONFIRMED' ? 'tag-jade' : 'tag-plain'">
                  {{ p.status === 'CONFIRMED' ? '已确认' : '草稿' }}
                </span>
              </div>
              <div class="small muted">
                <span v-if="!p.courseName" class="tag tag-amber">未绑定课程</span>
                <template v-else>{{ p.courseName }} · </template>
                {{ p.durationMin }} 分钟 · {{ (p.createdAt || '').slice(0, 10) }}
              </div>
            </button>
            <div v-if="!plans.length" class="empty" style="padding: 18px">暂无教案</div>
          </div>
        </div>

        <div class="card">
          <div class="card-title">备课小贴士</div>
          <ul class="tips">
            <li>先在「课程管理」维护课程级别、年龄与目标，AI 会按课程体系生成。</li>
            <li>班级绑定课程后，选班级会自动带出课程和当前单元。</li>
            <li>本班高频错词会来自最近的打卡记录，生成后可直接改。</li>
          </ul>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const route = useRoute()
const classes = ref([])
const courses = ref([])
const classId = ref(null)
const courseId = ref(null)
const unit = ref('')
const duration = ref(90)
const plan = ref(null)
const plans = ref([])
const loading = ref(false)
const saving = ref(false)
const toast = ref('')

const unitPresets = ['Unit 1', 'Unit 2', 'Unit 3', 'Unit 4', '阶段复习', '试听课']

const blocks = [
  { key: 'objectives', label: '教学目标' },
  { key: 'steps', label: '课堂流程' },
  { key: 'exercises', label: '练习与任务' },
  { key: 'weakPoints', label: '本班薄弱点' },
  { key: 'parentScript', label: '家长话术' }
]

const currentClass = computed(() => classes.value.find((c) => c.id === classId.value) || null)
const currentCourse = computed(() => courses.value.find((c) => c.id === courseId.value) || null)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const loadPlans = async () => {
  try {
    plans.value = await api.lessonPlans({ classId: classId.value || undefined })
  } catch (e) {
    notify(e.message)
  }
}

const syncClass = () => {
  const clazz = currentClass.value
  const matched = courses.value.find((c) => c.id === clazz?.courseId)
    || courses.value.find((c) => c.name === clazz?.courseName)
  courseId.value = matched ? matched.id : null
  unit.value = clazz?.unitName || ''
  loadPlans()
}

const syncCourse = () => {
  if (!unit.value && currentCourse.value) {
    unit.value = 'Unit 1'
  }
}

const normalize = (data) => {
  const toArray = (v) => (Array.isArray(v) ? v : [])
  return {
    ...data,
    objectives: toArray(data.objectives),
    steps: toArray(data.steps),
    exercises: toArray(data.exercises),
    weakPoints: toArray(data.weakPoints),
    parentScript: data.parentScript || ''
  }
}

const generate = async () => {
  loading.value = true
  try {
    const data = await api.aiLessonPlan({
      classId: classId.value,
      courseId: courseId.value || undefined,
      unit: unit.value,
      durationMin: duration.value
    })
    plan.value = normalize(data)
    if (!unit.value) unit.value = data.unitName || ''
    if (!courseId.value && data.courseId) courseId.value = data.courseId
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const addItem = (key) => {
  if (!Array.isArray(plan.value[key])) plan.value[key] = []
  plan.value[key].push('')
}

const save = async () => {
  if (!plan.value) return
  saving.value = true
  try {
    const saved = await api.saveLessonPlan({
      classId: classId.value,
      courseId: courseId.value || undefined,
      courseName: plan.value.courseName || currentCourse.value?.name || '',
      unitName: plan.value.unitName,
      durationMin: plan.value.durationMin,
      objectives: plan.value.objectives,
      steps: plan.value.steps,
      exercises: plan.value.exercises,
      weakPoints: plan.value.weakPoints,
      parentScript: plan.value.parentScript
    })
    plan.value.id = saved.id
    plan.value.status = saved.status
    notify('教案已保存')
    loadPlans()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const confirmPlan = async () => {
  try {
    await api.updateLessonPlan(plan.value.id, { status: 'CONFIRMED' })
    plan.value.status = 'CONFIRMED'
    notify('教案已确认')
    loadPlans()
  } catch (e) {
    notify(e.message)
  }
}

const copyPlan = async () => {
  const p = plan.value
  const lines = [
    `${p.className || ''} · ${p.courseName || ''} · ${p.unitName || ''}（${p.durationMin} 分钟）`,
    '',
    '【教学目标】',
    ...(p.objectives || []).map((t, i) => `${i + 1}. ${t}`),
    '',
    '【课堂流程】',
    ...(p.steps || []).map((t, i) => `${i + 1}. ${t}`),
    '',
    '【练习与任务】',
    ...(p.exercises || []).map((t, i) => `${i + 1}. ${t}`),
    '',
    '【本班薄弱点】',
    ...(p.weakPoints || []).map((t) => `- ${t}`),
    '',
    '【家长话术】',
    p.parentScript || ''
  ]
  try {
    await navigator.clipboard.writeText(lines.join('\n'))
    notify('教案已复制')
  } catch (e) {
    notify('浏览器未授权复制，请手动选择')
  }
}

const parse = (text, fallback = []) => {
  if (Array.isArray(text)) return text
  try {
    return JSON.parse(text || '[]')
  } catch (e) {
    return fallback
  }
}

const loadPlan = (p) => {
  classId.value = p.classId
  courseId.value = p.courseId || null
  unit.value = p.unitName || ''
  duration.value = p.durationMin || 90
  plan.value = normalize({
    ...p,
    className: classes.value.find((c) => c.id === p.classId)?.name || '',
    courseName: p.courseName || courses.value.find((c) => c.id === p.courseId)?.name || '',
    objectives: parse(p.objectives),
    steps: parse(p.steps),
    exercises: parse(p.exercises),
    weakPoints: parse(p.weakPoints),
    source: 'MODEL'
  })
  loadPlans()
}

onMounted(async () => {
  try {
    const [classList, courseList] = await Promise.all([api.classes(), api.courses()])
    classes.value = classList
    courses.value = courseList
    const presetCourseId = Number(route.query.courseId || 0)
    const presetClass = presetCourseId
      ? classes.value.find((c) => c.courseId === presetCourseId)
      : null
    const first = presetClass || classes.value[0]
    if (first) {
      classId.value = first.id
      syncClass()
      if (presetCourseId) courseId.value = presetCourseId
    }
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
.prepare { padding: 16px 18px; }
.prepare-grid { display: grid; grid-template-columns: 1.1fr 1.1fr 1.4fr 1fr; gap: 14px; }
.step { min-width: 0; }
.step-label { display: flex; align-items: center; gap: 6px; font-size: 12px; color: var(--ink-3); margin-bottom: 6px; }
.step-no { width: 17px; height: 17px; border-radius: 50%; display: grid; place-items: center; background: var(--pine); color: var(--on-dark); font-size: 10px; font-family: var(--num); }
.chip-row { display: flex; flex-wrap: wrap; gap: 5px; margin-top: 6px; }
.chip { font-size: 10.5px; padding: 2px 8px; border-radius: 999px; border: 1px solid var(--line-2); background: #fff; color: var(--ink-2); }
.chip:hover { border-color: var(--pine); color: var(--pine); }
.segment { display: flex; gap: 3px; padding: 3px; border: 1px solid var(--line); background: var(--c-surface-2); border-radius: 12px; height: 40px; }
.segment button { flex: 1; background: transparent; font-size: 12.5px; color: var(--ink-2); border: none; border-radius: var(--r-sm); transition: color .16s, background .16s, box-shadow .16s; }
.segment button:hover { color: var(--pine); background: rgba(255, 253, 247, .82); }
.segment button.on { background: linear-gradient(180deg, var(--pine-strong), var(--pine)); color: var(--seg-active-text); font-weight: 600; box-shadow: 0 8px 16px -12px rgba(15, 59, 53, .95), inset 0 1px 0 rgba(255, 255, 255, .14); }
.context-row { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; margin-top: 14px; padding-top: 12px; border-top: 1px dashed var(--line); }
.course-desc { margin-top: 8px; font-size: 11.5px; color: var(--ink-3); }
.plan-head { display: flex; align-items: flex-start; gap: 10px; padding-bottom: 10px; border-bottom: 1px dashed var(--line); }
.plan-title { font-family: var(--kai); font-size: 18px; color: var(--pine-deep); letter-spacing: .5px; }
.plan-block { border-top: 1px dashed var(--line-2); padding-top: 12px; }
.plan-block:first-of-type { border-top: none; padding-top: 0; }
.block-no { font-family: var(--num); font-size: 10.5px; color: #fff; background: var(--cinnabar); border-radius: 4px; padding: 1px 4px; }
.index { width: 18px; color: var(--ink-3); font-size: 11px; text-align: right; flex: none; }
.plan-item { text-align: left; border: 1px solid var(--line); background: #fff; border-radius: var(--r-sm); padding: 10px 12px; transition: .15s; }
.plan-item:hover { border-color: var(--pine); background: var(--table-hover); }
.tips { margin-top: 10px; display: flex; flex-direction: column; gap: 8px; }
.tips li { font-size: 12px; color: var(--ink-2); padding-left: 14px; position: relative; line-height: 1.7; }
.tips li::before { content: ""; position: absolute; left: 2px; top: 8px; width: 5px; height: 5px; border-radius: 50%; background: var(--cinnabar); }
@media (max-width: 1080px) {
  .prepare-grid { grid-template-columns: 1fr 1fr; }
}
@media (max-width: 640px) {
  .prepare-grid { grid-template-columns: 1fr; }
}
</style>
