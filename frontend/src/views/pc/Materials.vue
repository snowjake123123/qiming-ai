<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">教材 · 图文课 · 测验</div>
        <div class="page-sub">
          {{ course?.name || '课程' }} · 拖入教材 → AI 识别 → 勾选单元一键生成图文课与测验，可直接发布到家长端
        </div>
      </div>
      <div class="page-actions">
        <select v-if="courseId && courses.length" class="select" style="width: 170px" :value="courseId" @change="switchCourse">
          <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
        <router-link to="/pc/courses" class="btn btn-sm">返回课程管理</router-link>
      </div>
    </div>

    <div v-if="!courseId" class="card pad-sm">
      <div class="row">
        <b class="small">选择课程</b>
        <span class="spacer"></span>
        <span class="small muted">先选课程，再上传教材、生成图文课与测验</span>
      </div>
      <div v-if="!courses.length" class="empty" style="margin-top: 10px">
        还没有启用的课程，去「课程与教材」新增或启用课程后回来
      </div>
      <div class="course-pick">
        <router-link v-for="c in courses" :key="c.id" :to="'/pc/materials?courseId=' + c.id" class="course-pick-item">
          <b>{{ c.name }}</b>
          <span>{{ c.category || '课程' }} · {{ c.ageRange || '不限年龄' }} · {{ c.totalLessons || 0 }} 课时</span>
        </router-link>
      </div>
    </div>

    <div v-else class="mat-grid">
      <div class="stack">
        <div class="card pad-sm">
          <div class="row">
            <b class="small">上传教材</b>
            <span class="spacer"></span>
            <span class="tag tag-plain">已上传 {{ materials.length }} 份</span>
          </div>
          <div class="drop-zone" :class="{ over: dragOver }"
               @click="pickFiles"
               @dragover.prevent="dragOver = true"
               @dragleave.prevent="dragOver = false"
               @drop.prevent="onDrop">
            <Icon name="plus" :size="18" />
            <b>{{ uploading ? '正在上传并识别…' : '拖入教材照片 / PDF / TXT，或点击选择' }}</b>
            <span class="small muted">可一次选多份，选完自动上传识别；识别成功会自动勾选第一个单元</span>
          </div>
          <input ref="fileInput" type="file" multiple accept=".jpg,.jpeg,.png,.webp,.pdf,.txt"
                 style="display: none" @change="onFiles" />

          <div v-if="uploads.length" class="upload-list">
            <div class="row">
              <span class="small muted">上传记录</span>
              <span class="spacer"></span>
              <button class="btn-link" @click="uploads = []">清空</button>
            </div>
            <div v-for="u in uploads" :key="u.id" class="upload-row">
              <span class="tag" :class="uploadTone(u.state)">{{ uploadLabel(u.state) }}</span>
              <span class="upload-name ellipsis">{{ u.name }}</span>
              <span v-if="u.message" class="upload-msg small muted ellipsis" :title="u.message">{{ u.message }}</span>
            </div>
          </div>

          <div style="margin-top: 8px">
            <button class="btn-link" @click="pasteOpen = !pasteOpen">
              {{ pasteOpen ? '收起手工录入' : '识别失败？手工粘贴教材文字' }}
            </button>
          </div>
          <div v-if="pasteOpen" class="field" style="margin-top: 8px">
            <textarea v-model="pasteText" class="textarea" rows="3"
                      placeholder="把教材里的知识点、术语或要点粘贴到这里，AI 会按学科提取核心内容"></textarea>
            <div class="row">
              <span class="spacer"></span>
              <button class="btn btn-sm btn-primary" :disabled="pasting || !pasteText.trim()" @click="savePaste">
                {{ pasting ? 'AI 分析中…' : '保存并分析' }}
              </button>
            </div>
          </div>
        </div>

        <div class="card pad-sm">
          <div class="row">
            <b class="small">教材与单元</b>
            <span class="spacer"></span>
            <span v-if="picked.length" class="tag tag-jade">已选 {{ picked.length }} 个单元</span>
            <button class="btn btn-sm btn-ghost" :disabled="loading" @click="loadMaterials">刷新</button>
          </div>
          <div class="small muted" style="margin-top: 4px">点单元名即可勾选（可多选），右边会按勾选结果一键生成</div>
          <div v-if="!materials.length" class="empty" style="margin-top: 10px">还没有教材，先上传一份吧</div>
          <div v-for="m in materials" :key="m.id" class="mat-item">
            <div class="row">
              <span class="tag" :class="typeTone(m.type)">{{ typeLabel(m.type) }}</span>
              <b class="mat-name">{{ m.name }}</b>
              <span class="spacer"></span>
              <span class="tag" :class="statusTone(m.status)">{{ statusLabel(m.status) }}</span>
            </div>
            <div v-if="m.analysis?.summary" class="mat-summary">{{ m.analysis.summary }}</div>
            <div v-if="unitsOf(m).length || m.status === 'READY'" class="unit-line">
              <button v-for="unit in unitsOf(m)" :key="unit" class="tag unit-chip"
                      :class="{ picked: isPicked(m.id, unit) }" @click="toggleTarget(m, unit)">
                <Icon v-if="isPicked(m.id, unit)" name="check" :size="11" />
                {{ unit }}
              </button>
              <button v-if="!unitsOf(m).length" class="tag unit-chip"
                      :class="{ picked: isPicked(m.id, '') }" @click="toggleTarget(m, '')">
                <Icon v-if="isPicked(m.id, '')" name="check" :size="11" />
                整份教材
              </button>
              <button v-if="unitsOf(m).length > 1" class="btn-link" @click="pickAllUnits(m)">全选本教材单元</button>
            </div>
            <div class="row" style="margin-top: 8px; flex-wrap: wrap">
              <button class="btn btn-sm btn-ghost" @click="toggleText(m)">
                {{ expandedId === m.id ? '收起文字' : '查看识别文字' }}
              </button>
              <button class="btn btn-sm btn-ghost" @click="openEdit(m)">修正文字</button>
              <a v-if="m.fileUrl" class="btn btn-sm btn-ghost" :href="api.fileUrl(m.fileUrl)" target="_blank">查看原文件</a>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-ghost" @click="removeMaterial(m)">删除</button>
            </div>
            <pre v-if="expandedId === m.id" class="mat-text">{{ m.ocrText || '暂无识别文字' }}</pre>
          </div>
        </div>
      </div>

      <div class="stack">
        <div class="card pad-sm">
          <div class="row">
            <b class="small">一键生成</b>
            <span class="spacer"></span>
            <span v-if="picked.length" class="tag tag-jade">已选 {{ picked.length }} 个单元</span>
            <span v-else class="tag tag-amber">先在上方勾选单元</span>
          </div>

          <div v-if="picked.length" class="picked-line">
            <button v-for="t in picked" :key="t.key" class="tag picked-tag" @click="toggleTargetById(t.key)">
              {{ t.materialName }} · {{ t.unitName || '整份教材' }} <span class="picked-x">×</span>
            </button>
          </div>

          <div class="m-sec" style="margin: 12px 0 6px">要生成的内容</div>
          <div class="row" style="gap: 6px; flex-wrap: wrap">
            <button v-for="t in contentTypes" :key="t.key" class="tag quiz-type"
                    :class="typePicked(t.key) ? 'tag-jade' : 'tag-plain'" @click="toggleType(t.key)">
              <Icon v-if="typePicked(t.key)" name="check" :size="11" /> {{ t.label }}
            </button>
          </div>

          <label class="publish-check" :class="{ disabled: !canPublish }">
            <input type="checkbox" v-model="autoPublish" :disabled="!canPublish" />
            <span>{{ canPublish ? '生成后直接发布到家长端' : '当前账号只能保存草稿，由校长发布' }}</span>
          </label>

          <button class="btn btn-primary btn-block" style="margin-top: 10px" :disabled="!canRun" @click="runBatch">
            <span v-if="!batchRunning">一键生成 {{ jobCount }} 项内容</span>
            <span v-else>正在生成 {{ batchProgress.current }}/{{ batchProgress.total }} · {{ batchProgress.label }}</span>
          </button>
          <div v-if="batchRunning" class="progress" style="margin-top: 10px">
            <i :style="{ width: batchPercent + '%' }"></i>
          </div>

          <div v-if="batchResults.length" class="batch-box">
            <div class="row">
              <b class="small">本次生成</b>
              <span class="spacer"></span>
              <button class="btn-link" @click="batchResults = []">清空</button>
            </div>
            <div v-for="(r, i) in batchResults" :key="i" class="batch-row">
              <span class="tag" :class="r.ok ? 'tag-jade' : 'tag-cinnabar'">
                {{ r.ok ? (r.status === 'PUBLISHED' ? '已发布' : '草稿') : '失败' }}
              </span>
              <span class="batch-label ellipsis">{{ r.label }}</span>
              <span v-if="!r.ok" class="batch-msg small muted ellipsis" :title="r.message">{{ r.message }}</span>
            </div>
          </div>
          <div v-else-if="!batchRunning" class="small muted" style="margin-top: 10px">
            勾选单元与内容后一键生成；关闭「直接发布」会先存草稿，到下方列表再发布。
          </div>
        </div>

        <div class="card pad-sm">
          <div class="row">
            <b class="small">课程内容</b>
            <span class="spacer"></span>
            <span class="tag tag-plain">共 {{ contents.length }} 项</span>
          </div>
          <div class="row" style="gap: 5px; margin-top: 8px; flex-wrap: wrap">
            <button v-for="f in filters" :key="f.key" class="tag quiz-type"
                    :class="contentFilter === f.key ? 'tag-jade' : 'tag-plain'" @click="contentFilter = f.key">
              {{ f.label }}
            </button>
          </div>
          <div v-if="!contents.length" class="empty" style="margin-top: 10px">还没有内容，先在上面勾选单元生成一份吧</div>
          <div v-for="item in contents" :key="item.kind + '-' + item.id" class="pack-item">
            <div class="row">
              <span class="tag" :class="item.kind === 'PACK' ? 'tag-amber' : 'tag-plain'">{{ item.typeLabel }}</span>
              <b class="pack-title">{{ item.title }}</b>
              <span class="spacer"></span>
              <span class="tag" :class="statusToneOf(item.status)">{{ statusText(item.status) }}</span>
            </div>
            <div class="small muted" style="margin-top: 3px">
              {{ item.unitName || '未标注单元' }} · {{ item.meta }}
            </div>
            <div class="row" style="margin-top: 8px; flex-wrap: wrap">
              <button class="btn btn-sm btn-ghost" @click="openPreview(item)">预览</button>
              <button v-if="canPublish && item.status !== 'PUBLISHED'" class="btn btn-sm btn-ghost"
                      @click="setItemStatus(item, 'PUBLISHED')">发布</button>
              <button v-if="canPublish && item.status === 'PUBLISHED'" class="btn btn-sm btn-ghost"
                      @click="setItemStatus(item, 'OFFLINE')">下线</button>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-ghost" @click="removeItem(item)">删除</button>
            </div>
          </div>
        </div>
      </div>
    </div>

    <Drawer :open="editOpen" title="修正教材文字" @close="editOpen = false">
      <div class="stack">
        <div class="small muted">AI 识别可能有误，修正后重新分析会更新核心知识点与要点。</div>
        <div class="field">
          <label>教材文字</label>
          <textarea v-model="editText" class="textarea" rows="14"></textarea>
        </div>
        <div class="row">
          <button class="btn" @click="editOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="editSaving || !editText.trim()" @click="saveEdit">
            {{ editSaving ? '重新分析中…' : '保存并重新分析' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="previewOpen" :title="previewData?.title || '内容预览'" width="640px" @close="previewOpen = false">
      <template v-if="previewKind === 'PACK'">
        <div class="small muted" style="margin-bottom: 10px">{{ previewData?.intro }}</div>
        <ContentBlocks :blocks="previewData?.blocks || []" />
      </template>
      <div v-else class="quiz-preview">
        <div class="small muted" style="margin-bottom: 2px">题目预览（含答案，家长端不显示答案）</div>
        <div v-for="(q, i) in (previewData?.questions || [])" :key="i" class="quiz-line">
          <span class="quiz-no">{{ i + 1 }}</span>
          <span v-if="previewData?.type === 'DICTATION'">
            <b>{{ q.word }}</b><span class="small muted"> · {{ q.hint || '写出单词' }}</span>
            <div v-if="(q.options || []).length" class="small muted">选项：{{ (q.options || []).join(' / ') }}</div>
          </span>
          <span v-else-if="previewData?.type === 'SENTENCE'">
            {{ q.sentence }} <b class="answer">→ {{ q.answer }}</b>
            <div v-if="(q.options || []).length" class="small muted">选项：{{ (q.options || []).join(' / ') }}</div>
          </span>
          <span v-else-if="previewData?.type === 'CHOICE'">
            {{ q.question }}
            <div v-if="(q.options || []).length" class="small muted">选项：{{ (q.options || []).join(' / ') }}</div>
            <div class="small muted">正确答案：<b class="answer">{{ q.answer }}</b></div>
          </span>
          <span v-else-if="previewData?.type === 'JUDGE'">
            {{ q.question }}
            <div class="small muted">正确答案：<b class="answer">{{ q.answer ? '对' : '错' }}</b></div>
          </span>
          <span v-else-if="previewData?.type === 'PRACTICE'">
            {{ q.task }}
            <div v-if="q.tip" class="small muted">要点：{{ q.tip }}</div>
          </span>
          <span v-else>
            {{ q.question }}
            <span class="small muted"> · 关键词：{{ (q.keywords || []).join(' / ') || '—' }}</span>
            <div v-if="q.sample" class="small muted">参考答案：{{ q.sample }}</div>
          </span>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import ContentBlocks from '../../components/ContentBlocks.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const canPublish = computed(() => ['BOSS', 'PLATFORM_ADMIN', 'TEACHER'].includes(auth.user?.role))

const courseId = computed(() => Number(route.query.courseId) || null)
const course = ref(null)
const courses = ref([])
const materials = ref([])
const packs = ref([])
const quizzes = ref([])
const loading = ref(false)
const toast = ref('')

/* 上传 */
const fileInput = ref(null)
const dragOver = ref(false)
const uploading = ref(false)
const uploads = ref([])
let uploadSeq = 0
const pasteOpen = ref(false)
const pasteText = ref('')
const pasting = ref(false)
const expandedId = ref(null)

/* 修正文字 */
const editOpen = ref(false)
const editSaving = ref(false)
const editText = ref('')
const editing = ref(null)

/* 选择与生成 */
const picked = ref([])
const contentTypes = ref([{ key: 'PACK', label: '图文课' }])
const selectedTypes = ref(['PACK'])
const autoPublish = ref(true)
const batchRunning = ref(false)
const batchProgress = ref({ current: 0, total: 0, label: '' })
const batchResults = ref([])

/* 内容列表与预览 */
const filters = ref([
  { key: 'ALL', label: '全部' },
  { key: 'PACK', label: '图文课' }
])
const contentFilter = ref('ALL')
const previewOpen = ref(false)
const previewKind = ref('PACK')
const previewData = ref(null)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const typeLabel = (type) => ({ IMAGE: '拍照', PDF: 'PDF', TXT: '文字' }[type] || type)
const typeTone = (type) => (type === 'IMAGE' ? 'tag-amber' : 'tag-plain')
const statusLabel = (status) => ({ READY: '已识别', NEED_TEXT: '需补充文字', ANALYZING: '识别中' }[status] || status)
const statusTone = (status) => (status === 'READY' ? 'tag-jade' : 'tag-amber')
const statusText = (status) => ({ PUBLISHED: '已发布', OFFLINE: '已下线', DRAFT: '草稿', ADHOC: '家长自练' }[status] || status)
const statusToneOf = (status) => (status === 'PUBLISHED' ? 'tag-jade' : status === 'OFFLINE' ? 'tag-plain' : 'tag-amber')
const typeLabelOf = (type) => contentTypes.value.find((t) => t.key === type)?.label || type

const unitsOf = (material) => {
  const units = material?.analysis?.units
  return Array.isArray(units) ? units.map((u) => u.name).filter(Boolean) : []
}

/* ---------- 选择上下文 ---------- */
const isPicked = (materialId, unit) => picked.value.some((t) => t.materialId === materialId && t.unitName === (unit || ''))

const toggleTarget = (material, unit) => {
  const unitName = unit || ''
  const key = `${material.id}::${unitName}`
  if (picked.value.some((t) => t.key === key)) {
    picked.value = picked.value.filter((t) => t.key !== key)
  } else {
    picked.value = [...picked.value, { key, materialId: material.id, materialName: material.name, unitName }]
  }
}

const toggleTargetById = (key) => {
  picked.value = picked.value.filter((t) => t.key !== key)
}

const pickAllUnits = (material) => {
  const existing = new Set(picked.value.map((t) => t.key))
  const adds = unitsOf(material)
    .filter((unit) => !existing.has(`${material.id}::${unit}`))
    .map((unit) => ({ key: `${material.id}::${unit}`, materialId: material.id, materialName: material.name, unitName: unit }))
  picked.value = [...picked.value, ...adds]
}

const typePicked = (key) => selectedTypes.value.includes(key)
const toggleType = (key) => {
  selectedTypes.value = typePicked(key)
    ? selectedTypes.value.filter((t) => t !== key)
    : [...selectedTypes.value, key]
}

const jobs = computed(() => {
  const list = []
  picked.value.forEach((target) => selectedTypes.value.forEach((type) => list.push({ target, type })))
  return list
})
const jobCount = computed(() => jobs.value.length)
const canRun = computed(() => !batchRunning.value && jobCount.value > 0)
const batchPercent = computed(() => (batchProgress.value.total
  ? Math.round((batchProgress.value.current / batchProgress.value.total) * 100) : 0))
const jobLabel = (job) => `${job.target.materialName} · ${job.target.unitName || '整份教材'} · ${typeLabelOf(job.type)}`

/* ---------- 上传 ---------- */
const uploadLabel = (state) => ({ queued: '排队中', uploading: '上传中', analyzing: 'AI 识别中', done: '已识别', warn: '需补充文字', error: '失败' }[state] || state)
const uploadTone = (state) => (state === 'done' ? 'tag-jade' : state === 'error' ? 'tag-cinnabar' : state === 'warn' ? 'tag-amber' : 'tag-plain')

const addUpload = (name) => {
  const id = ++uploadSeq
  uploads.value.unshift({ id, name, state: 'queued', message: '' })
  return id
}
const setUpload = (id, patch) => {
  const item = uploads.value.find((u) => u.id === id)
  if (item) Object.assign(item, patch)
}

const typeOfName = (name) => {
  const lower = (name || '').toLowerCase()
  if (lower.endsWith('.pdf')) return 'PDF'
  if (lower.endsWith('.txt')) return 'TXT'
  return 'IMAGE'
}

const autoPickFirstUnit = (material) => {
  if (!material) return
  const unitName = unitsOf(material)[0] || ''
  const key = `${material.id}::${unitName}`
  if (picked.value.some((t) => t.key === key)) return
  picked.value = [...picked.value, { key, materialId: material.id, materialName: material.name, unitName }]
}

const pickFiles = () => {
  if (!uploading.value) fileInput.value?.click()
}

const onFiles = (event) => {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  if (files.length) enqueue(files)
}

const onDrop = (event) => {
  dragOver.value = false
  const files = Array.from(event.dataTransfer?.files || []).filter((f) => /\.(jpe?g|png|webp|pdf|txt)$/i.test(f.name))
  if (!files.length) {
    notify('请拖入 jpg / png / webp / pdf / txt 文件')
    return
  }
  enqueue(files)
}

const enqueue = async (files) => {
  uploading.value = true
  let last = null
  for (const f of files) {
    const id = addUpload(f.name)
    try {
      setUpload(id, { state: 'uploading' })
      const uploaded = await api.uploadFile(f)
      setUpload(id, { state: 'analyzing' })
      const material = await api.createMaterial(courseId.value, {
        name: f.name, type: typeOfName(f.name), fileUrl: uploaded.url, text: ''
      })
      last = material
      if (material.notice) setUpload(id, { state: 'warn', message: material.notice })
      else setUpload(id, { state: 'done' })
    } catch (e) {
      setUpload(id, { state: 'error', message: e.message })
    }
  }
  uploading.value = false
  await loadMaterials()
  if (last && last.status === 'READY') {
    autoPickFirstUnit(last)
    notify('教材已识别，已为你勾选第一个单元')
  } else if (files.length) {
    notify('已上传，请检查识别结果')
  }
}

const savePaste = async () => {
  pasting.value = true
  try {
    const material = await api.createMaterial(courseId.value, {
      name: `手工录入教材 ${new Date().toLocaleDateString('zh-CN')}`,
      type: 'TXT',
      fileUrl: '',
      text: pasteText.value.trim()
    })
    if (material.notice) {
      notify(material.notice)
    } else {
      notify('教材已分析')
      pasteText.value = ''
      pasteOpen.value = false
    }
    await loadMaterials()
    if (material.status === 'READY') autoPickFirstUnit(material)
  } catch (e) {
    notify(e.message)
  } finally {
    pasting.value = false
  }
}

/* ---------- 数据加载 ---------- */
/** 与课程管理一致的启用课程列表：下拉与卡片都只给 ACTIVE 课程 */
const loadCourses = async () => {
  try {
    const list = (await api.courses({ status: 'ACTIVE' })) || []
    courses.value = list
    course.value = list.find((item) => item.id === courseId.value) || null
    return true
  } catch (e) {
    courses.value = []
    course.value = null
    notify(e.message)
    return false
  }
}

/**
 * 测验题型随学科变化：英语是听写/句子/问答，美术等是单选/判断/练习任务
 */
const loadContentTypes = async () => {
  try {
    const profile = await api.subjectProfile()
    const subjectCode = course.value?.subject || profile.code
    const subject = await api.subjects().then((list) => list.find((s) => s.code === subjectCode))
    const target = subject || profile
    const quizTypes = (target.quizTypes || []).map((item) => ({ key: item.code, label: item.label }))
    contentTypes.value = [{ key: 'PACK', label: '图文课' }, ...quizTypes]
    filters.value = [{ key: 'ALL', label: '全部' }, { key: 'PACK', label: '图文课' }, ...quizTypes]
    if (quizTypes.length) {
      selectedTypes.value = ['PACK', quizTypes[0].key]
    }
  } catch (e) {
    contentTypes.value = [{ key: 'PACK', label: '图文课' }]
  }
}

const loadMaterials = async () => {  if (!courseId.value) return
  loading.value = true
  try {
    materials.value = await api.materials(courseId.value)
    const valid = new Set()
    materials.value.forEach((m) => {
      const units = unitsOf(m)
      if (units.length) units.forEach((unit) => valid.add(`${m.id}::${unit}`))
      else valid.add(`${m.id}::`)
    })
    picked.value = picked.value.filter((t) => valid.has(t.key))
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const loadPacks = async () => {
  if (!courseId.value) return
  try {
    packs.value = await api.contentPacks({ courseId: courseId.value })
  } catch (e) {
    notify(e.message)
  }
}

const loadQuizzes = async () => {
  if (!courseId.value) return
  try {
    quizzes.value = await api.quizzes({ courseId: courseId.value })
  } catch (e) {
    notify(e.message)
  }
}

/* ---------- 批量生成 ---------- */
const runBatch = async () => {
  if (!canRun.value) return
  const list = jobs.value
  const status = autoPublish.value && canPublish.value ? 'PUBLISHED' : 'DRAFT'
  batchRunning.value = true
  batchResults.value = []
  batchProgress.value = { current: 0, total: list.length, label: '' }
  for (let i = 0; i < list.length; i++) {
    const job = list[i]
    batchProgress.value = { current: i + 1, total: list.length, label: typeLabelOf(job.type) }
    try {
      if (job.type === 'PACK') {
        const result = await api.aiContentPack({
          courseId: courseId.value,
          materialId: job.target.materialId,
          unitName: job.target.unitName || undefined
        })
        await api.saveContentPack({
          courseId: courseId.value,
          materialId: job.target.materialId,
          unitName: result.unitName || job.target.unitName || '',
          title: result.title || `${job.target.materialName} · ${job.target.unitName || '整份教材'} · 图文课`,
          intro: result.intro,
          blocks: result.blocks,
          status
        })
      } else {
        const result = await api.aiQuiz({
          courseId: courseId.value,
          materialId: job.target.materialId,
          unitName: job.target.unitName || undefined,
          type: job.type
        })
        await api.saveQuiz({
          courseId: courseId.value,
          materialId: job.target.materialId,
          unitName: result.unitName || job.target.unitName || '',
          type: result.type || job.type,
          title: result.title || `${job.target.materialName} · ${job.target.unitName || '整份教材'} · ${typeLabelOf(job.type)}`,
          questions: result.questions,
          status
        })
      }
      batchResults.value.unshift({ ok: true, label: jobLabel(job), status })
    } catch (e) {
      batchResults.value.unshift({ ok: false, label: jobLabel(job), message: e.message || '生成失败' })
    }
  }
  batchRunning.value = false
  batchProgress.value = { current: 0, total: 0, label: '' }
  await Promise.all([loadPacks(), loadQuizzes()])
  const failed = batchResults.value.filter((r) => !r.ok).length
  notify(failed ? `已完成，${failed} 项失败，可重新生成` : `已生成 ${list.length} 项内容`)
}

/* ---------- 教材维护 ---------- */
const toggleText = (material) => {
  expandedId.value = expandedId.value === material.id ? null : material.id
}

const openEdit = (material) => {
  editing.value = material
  editText.value = material.ocrText || ''
  editOpen.value = true
}

const saveEdit = async () => {
  if (!editing.value) return
  editSaving.value = true
  try {
    await api.updateMaterial(courseId.value, editing.value.id, { text: editText.value })
    editOpen.value = false
    notify('已重新分析')
    await loadMaterials()
  } catch (e) {
    notify(e.message)
  } finally {
    editSaving.value = false
  }
}

const removeMaterial = async (material) => {
  if (!window.confirm(`确定删除教材「${material.name}」？`)) return
  try {
    await api.deleteMaterial(courseId.value, material.id)
    picked.value = picked.value.filter((t) => t.materialId !== material.id)
    if (editing.value?.id === material.id) editOpen.value = false
    notify('教材已删除')
    await loadMaterials()
  } catch (e) {
    notify(e.message)
  }
}

/* ---------- 内容列表 ---------- */
const contents = computed(() => {
  const list = []
  if (contentFilter.value === 'ALL' || contentFilter.value === 'PACK') {
    packs.value.forEach((p) => list.push({
      kind: 'PACK', id: p.id, title: p.title, typeLabel: '图文课', status: p.status,
      unitName: p.unitName, meta: `${p.blockCount} 个内容块`, createdAt: p.createdAt
    }))
  }
  if (contentFilter.value !== 'PACK') {
    quizzes.value
      .filter((q) => contentFilter.value === 'ALL' || q.type === contentFilter.value)
      .forEach((q) => list.push({
        kind: 'QUIZ', id: q.id, title: q.title, typeLabel: q.typeLabel, status: q.status,
        unitName: q.unitName, meta: `${q.questionCount} 道题`, createdAt: q.createdAt
      }))
  }
  return list.sort((a, b) => {
    const ta = String(a.createdAt || '')
    const tb = String(b.createdAt || '')
    if (ta !== tb) return tb.localeCompare(ta)
    return b.id - a.id
  })
})

const openPreview = async (item) => {
  try {
    if (item.kind === 'PACK') {
      previewData.value = await api.contentPack(item.id)
      previewKind.value = 'PACK'
    } else {
      previewData.value = await api.quiz(item.id)
      previewKind.value = 'QUIZ'
    }
    previewOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

const setItemStatus = async (item, status) => {
  try {
    if (item.kind === 'PACK') {
      await api.updateContentPack(item.id, { status })
      await loadPacks()
    } else {
      await api.updateQuiz(item.id, { status })
      await loadQuizzes()
    }
    notify(status === 'PUBLISHED' ? '已发布到家长端' : '已下线')
  } catch (e) {
    notify(e.message)
  }
}

const removeItem = async (item) => {
  const label = item.kind === 'PACK' ? '图文课' : '测验'
  if (!window.confirm(`确定删除${label}「${item.title}」？`)) return
  try {
    if (item.kind === 'PACK') {
      await api.deleteContentPack(item.id)
      await loadPacks()
    } else {
      await api.deleteQuiz(item.id)
      await loadQuizzes()
    }
    notify('已删除')
  } catch (e) {
    notify(e.message)
  }
}

const switchCourse = (event) => {
  const id = Number(event.target.value)
  if (id && id !== courseId.value) {
    router.push({ path: '/pc/materials', query: { courseId: id } })
  }
}

watch(courseId, async (id) => {
  picked.value = []
  uploads.value = []
  batchResults.value = []
  selectedTypes.value = ['PACK']
  contentFilter.value = 'ALL'
  previewOpen.value = false
  expandedId.value = null
  pasteOpen.value = false
  pasteText.value = ''
  // 课程下拉与选择卡片不依赖 route.query，进入页面（含直接访问 /pc/materials）就先加载
  const ready = await loadCourses()
  if (!id) {
    course.value = null
    materials.value = []
    packs.value = []
    quizzes.value = []
    return
  }
  // 路由带来的课程已停用 / 已删除：提示后回到选择课程，避免对着空数据操作
  if (ready && !course.value) {
    materials.value = []
    packs.value = []
    quizzes.value = []
    notify('该课程已停用或已删除，请重新选择课程')
    router.replace({ path: '/pc/materials' })
    return
  }
  await loadContentTypes()
  await Promise.all([loadMaterials(), loadPacks(), loadQuizzes()])
}, { immediate: true })
</script>

<style scoped>
.mat-grid { display: grid; grid-template-columns: minmax(0, 1.1fr) minmax(0, 1fr); gap: 12px; align-items: start; }
@media (max-width: 1080px) { .mat-grid { grid-template-columns: 1fr; } }
.drop-zone { margin-top: 10px; border: 1px dashed var(--line-2); border-radius: 12px; background: #FBF8EF; padding: 18px 14px; display: flex; flex-direction: column; align-items: center; gap: 4px; text-align: center; cursor: pointer; transition: .16s; }
.drop-zone:hover, .drop-zone.over { border-color: var(--pine); background: var(--pine-soft); }
.drop-zone b { font-size: 13px; color: var(--pine-deep); }
.upload-list { margin-top: 9px; display: flex; flex-direction: column; gap: 5px; }
.upload-row { display: flex; align-items: center; gap: 7px; font-size: 12px; min-width: 0; }
.upload-name { color: var(--ink-2); max-width: 40%; }
.upload-msg { flex: 1; min-width: 0; }
.mat-item { border: 1px solid var(--line); border-radius: 12px; padding: 11px 12px; margin-top: 10px; background: var(--card); }
.mat-name { font-size: 13.5px; color: var(--ink); min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mat-summary { font-size: 12px; color: var(--ink-2); line-height: 1.7; margin-top: 6px; }
.mat-text { margin-top: 8px; max-height: 220px; overflow: auto; background: var(--paper); border-radius: var(--r-sm); padding: 9px 10px; font-size: 11.5px; line-height: 1.7; white-space: pre-wrap; color: var(--ink-2); }
.unit-line { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; margin-top: 7px; }
.unit-chip { cursor: pointer; border: 1px solid var(--line); background: #F1EEE3; color: var(--ink-2); }
.unit-chip.picked { background: var(--pine); color: var(--on-dark); border-color: var(--pine); }
.picked-line { display: flex; flex-wrap: wrap; gap: 5px; margin-top: 8px; }
.picked-tag { cursor: pointer; background: var(--pine-soft); color: var(--pine); }
.picked-x { color: var(--cinnabar); font-weight: 600; }
.publish-check { display: flex; align-items: center; gap: 7px; margin-top: 12px; font-size: 12.5px; color: var(--ink-2); cursor: pointer; }
.publish-check.disabled { opacity: .6; cursor: not-allowed; }
.batch-box { margin-top: 12px; border-top: 1px dashed var(--line); padding-top: 10px; display: flex; flex-direction: column; gap: 6px; }
.batch-row { display: flex; align-items: center; gap: 7px; font-size: 12px; min-width: 0; }
.batch-label { flex: 1; min-width: 0; color: var(--ink-2); }
.batch-msg { max-width: 45%; }
.pack-item { border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; margin-top: 10px; }
.pack-title { font-size: 13.5px; color: var(--ink); min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.course-pick { display: grid; grid-template-columns: repeat(auto-fill, minmax(190px, 1fr)); gap: 8px; margin-top: 10px; }
.course-pick-item { border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: var(--card); display: flex; flex-direction: column; gap: 3px; }
.course-pick-item b { font-size: 13.5px; color: var(--ink); }
.course-pick-item span { font-size: 11px; color: var(--ink-3); }
.quiz-type { cursor: pointer; }
.quiz-preview { background: var(--paper); border-radius: var(--r-sm); padding: 9px 10px; display: flex; flex-direction: column; gap: 8px; }
.quiz-line { font-size: 12.5px; color: var(--ink); line-height: 1.7; display: flex; gap: 7px; align-items: flex-start; }
.quiz-no { width: 18px; height: 18px; border-radius: 50%; background: var(--jade-soft); color: var(--pine-deep); display: inline-grid; place-items: center; font-size: 10.5px; flex: none; margin-top: 2px; }
.quiz-line .answer { color: var(--jade); }
</style>
