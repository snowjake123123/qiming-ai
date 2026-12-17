<template>
  <div class="m-page">
    <div class="m-card">
      <div class="row" style="gap: 8px">
        <div class="field" style="flex: 1; margin: 0">
          <label>课程</label>
          <select v-model="courseId" class="select" @change="onCourseChange">
            <option :value="null">选择课程</option>
            <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
          </select>
        </div>
        <button class="btn btn-sm" :disabled="loading" @click="refresh">刷新</button>
      </div>
      <div class="seg" style="margin-top: 10px">
        <button :class="{ on: tab === 'content' }" @click="tab = 'content'">图文课</button>
        <button :class="{ on: tab === 'quiz' }" @click="tab = 'quiz'">课后测验</button>
      </div>
    </div>

    <div v-if="!courseId" class="empty">先选择课程，再上传教材并 AI 生成内容</div>

    <template v-else>
      <div class="m-card" style="margin-top: 10px">
        <div class="row">
          <b class="small">教材</b>
          <span class="spacer"></span>
          <span class="tag tag-plain">已识别 {{ readyMaterials.length }} 份</span>
        </div>
        <div class="row" style="margin-top: 8px; gap: 6px; flex-wrap: wrap">
          <label class="btn btn-sm btn-pine" style="cursor: pointer">
            <Icon name="plus" :size="14" /> 拍照 / 上传
            <input type="file" accept="image/*,.pdf,.txt" style="display: none" @change="onFile" />
          </label>
          <span class="small muted ellipsis" style="max-width: 40%">{{ file ? file.name : '未选择文件' }}</span>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-primary" :disabled="uploading || !file" @click="upload">
            {{ uploading ? 'AI 识别中…' : '上传识别' }}
          </button>
        </div>
        <textarea v-model="pasteText" class="textarea" rows="2" style="margin-top: 8px"
                  placeholder="识别失败时，把教材文字粘贴到这里再识别"></textarea>
        <button v-if="pasteText.trim()" class="btn btn-sm btn-block" style="margin-top: 6px"
                :disabled="uploading" @click="uploadText">
          {{ uploading ? 'AI 识别中…' : '用文字识别' }}
        </button>
        <div v-if="notice" class="warn-line small" style="margin-top: 6px">{{ notice }}</div>

        <div v-for="m in materials" :key="m.id" class="t-item">
          <div class="row">
            <b class="small ellipsis" style="flex: 1">{{ m.name }}</b>
            <span class="tag" :class="m.status === 'READY' ? 'tag-jade' : 'tag-amber'">
              {{ m.status === 'READY' ? '已识别' : '需补充文字' }}
            </span>
          </div>
          <div v-if="unitsOf(m).length" class="row" style="gap: 6px; flex-wrap: wrap; margin-top: 6px">
            <button v-for="u in unitsOf(m)" :key="u" class="tag unit-chip"
                    :class="{ picked: materialId === m.id && unit === u }" @click="pick(m, u)">
              {{ u }}
            </button>
          </div>
          <div class="row" style="margin-top: 6px">
            <button class="btn btn-sm btn-ghost" @click="openEdit(m)">修正文字</button>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="removeMaterial(m)">删除</button>
          </div>
        </div>
        <div v-if="!materials.length" class="small muted" style="margin-top: 8px">还没有教材，先拍一张教材照片上传吧</div>
      </div>

      <div v-if="tab === 'content'" class="m-card" style="margin-top: 10px">
        <div class="row">
          <b class="small">AI 生成图文课</b>
          <span class="spacer"></span>
          <span class="small muted">{{ selectedUnit || '自动选单元' }}</span>
        </div>
        <button class="btn btn-primary btn-block" style="margin-top: 8px"
                :disabled="generating || !materialId" @click="generateContent">
          {{ generating ? 'AI 生成中…' : '生成图文课' }}
        </button>
        <div v-if="generated" style="margin-top: 10px">
          <div class="field"><label>标题</label><input v-model="genTitle" class="input" /></div>
          <div class="field" style="margin-top: 6px"><label>给家长的导读</label>
            <textarea v-model="genIntro" class="textarea" rows="2"></textarea>
          </div>
          <div class="m-sec" style="margin: 10px 0 6px">内容预览</div>
          <ContentBlocks :blocks="generated.blocks" />
          <div class="row" style="margin-top: 10px">
            <button class="btn btn-sm" :disabled="saving" @click="saveContent('DRAFT')">保存草稿</button>
            <span class="spacer"></span>
            <button class="btn btn-primary btn-sm" :disabled="saving" @click="saveContent('PUBLISHED')">
              {{ saving ? '保存中…' : '发布到家长端' }}
            </button>
          </div>
        </div>
        <div v-else class="small muted" style="margin-top: 8px">在上方点选教材里的单元，再生成图文课。</div>
      </div>

      <div v-else class="m-card" style="margin-top: 10px">
        <div class="row">
          <b class="small">AI 生成课后测验</b>
          <span class="spacer"></span>
          <span class="small muted">{{ selectedUnit || '自动选单元' }}</span>
        </div>
        <div class="row" style="gap: 6px; margin-top: 8px; flex-wrap: wrap">
          <button v-for="t in quizTypes" :key="t.key" class="tag quiz-type"
                  :class="quizType === t.key ? 'tag-jade' : 'tag-plain'" @click="quizType = t.key">
            {{ t.label }}
          </button>
        </div>
        <button class="btn btn-primary btn-block" style="margin-top: 8px"
                :disabled="quizGenerating || !materialId" @click="generateQuiz">
          {{ quizGenerating ? 'AI 出题中…' : '生成测验' }}
        </button>
        <div v-if="quizGenerated" style="margin-top: 10px">
          <div class="field"><label>测验标题</label><input v-model="quizTitle" class="input" /></div>
          <div class="quiz-box">
            <div v-for="(q, i) in quizGenerated.questions" :key="i" class="quiz-line">
              <span class="quiz-no">{{ i + 1 }}</span>
              <span v-if="quizGenerated.type === 'DICTATION'"><b>{{ q.word }}</b>
                <span class="small muted"> · {{ q.hint }}</span></span>
              <span v-else-if="quizGenerated.type === 'SENTENCE'">{{ q.sentence }}
                <b class="answer">→ {{ q.answer }}</b></span>
              <span v-else>{{ q.question }}
                <span class="small muted"> · 关键词：{{ (q.keywords || []).join(' / ') || '—' }}</span></span>
            </div>
          </div>
          <div class="row" style="margin-top: 10px">
            <button class="btn btn-sm" :disabled="saving" @click="saveQuiz('DRAFT')">保存草稿</button>
            <span class="spacer"></span>
            <button class="btn btn-primary btn-sm" :disabled="saving" @click="saveQuiz('PUBLISHED')">
              {{ saving ? '保存中…' : '发布给家长' }}
            </button>
          </div>
        </div>
        <div v-else class="small muted" style="margin-top: 8px">选好题型后点生成，确认题目再发布。</div>
      </div>

      <div class="m-card" style="margin-top: 10px">
        <div class="row">
          <b class="small">{{ tab === 'content' ? '已生成的图文课' : '已生成的测验' }}</b>
          <span class="spacer"></span>
          <span class="tag tag-plain">{{ tab === 'content' ? packs.length : quizzes.length }}</span>
        </div>
        <template v-if="tab === 'content'">
          <div v-for="p in packs" :key="p.id" class="t-item">
            <div class="row">
              <b class="small ellipsis" style="flex: 1">{{ p.title }}</b>
              <span class="tag" :class="statusTone(p.status)">{{ statusLabel(p.status) }}</span>
            </div>
            <div class="small muted" style="margin-top: 3px">{{ p.unitName || '未标注单元' }} · {{ p.blockCount }} 个内容块</div>
            <div class="row" style="margin-top: 6px">
              <button v-if="p.status !== 'PUBLISHED'" class="btn btn-sm btn-ghost" @click="setPackStatus(p, 'PUBLISHED')">发布</button>
              <button v-if="p.status === 'PUBLISHED'" class="btn btn-sm btn-ghost" @click="setPackStatus(p, 'OFFLINE')">下线</button>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-ghost" @click="removePack(p)">删除</button>
            </div>
          </div>
          <div v-if="!packs.length" class="small muted" style="margin-top: 8px">还没有图文课</div>
        </template>
        <template v-else>
          <div v-for="q in quizzes" :key="q.id" class="t-item">
            <div class="row">
              <span class="tag tag-plain">{{ q.typeLabel }}</span>
              <b class="small ellipsis" style="flex: 1">{{ q.title }}</b>
              <span class="tag" :class="statusTone(q.status)">{{ statusLabel(q.status) }}</span>
            </div>
            <div class="small muted" style="margin-top: 3px">{{ q.unitName || '未标注单元' }} · {{ q.questionCount }} 道题</div>
            <div class="row" style="margin-top: 6px">
              <button v-if="q.status !== 'PUBLISHED'" class="btn btn-sm btn-ghost" @click="setQuizStatus(q, 'PUBLISHED')">发布</button>
              <button v-if="q.status === 'PUBLISHED'" class="btn btn-sm btn-ghost" @click="setQuizStatus(q, 'OFFLINE')">下线</button>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-ghost" @click="removeQuiz(q)">删除</button>
            </div>
          </div>
          <div v-if="!quizzes.length" class="small muted" style="margin-top: 8px">还没有测验</div>
        </template>
      </div>
    </template>

    <Drawer :open="editOpen" title="修正教材文字" @close="editOpen = false">
      <div class="stack">
        <div class="small muted">AI 识别可能有误，修正后会重新提取核心词汇与句型。</div>
        <div class="field">
          <label>教材文字</label>
          <textarea v-model="editText" class="textarea" rows="12"></textarea>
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

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../../api'
import Icon from '../../../components/Icon.vue'
import Drawer from '../../../components/Drawer.vue'
import Toast from '../../../components/Toast.vue'
import ContentBlocks from '../../../components/ContentBlocks.vue'

const courses = ref([])
const courseId = ref(null)
const materials = ref([])
const packs = ref([])
const quizzes = ref([])
const loading = ref(false)
const toast = ref('')
const notice = ref('')
const tab = ref('content')

const file = ref(null)
const pasteText = ref('')
const uploading = ref(false)

const materialId = ref(null)
const unit = ref('')
const generated = ref(null)
const genTitle = ref('')
const genIntro = ref('')
const generating = ref(false)
const saving = ref(false)

const quizTypes = [
  { key: 'DICTATION', label: '听写训练' },
  { key: 'SENTENCE', label: '句子测验' },
  { key: 'QA', label: '语音问答' }
]
const quizType = ref('DICTATION')
const quizGenerated = ref(null)
const quizTitle = ref('')
const quizGenerating = ref(false)

const editOpen = ref(false)
const editSaving = ref(false)
const editText = ref('')
const editing = ref(null)

const readyMaterials = computed(() => materials.value.filter((m) => m.status === 'READY'))
const selectedUnit = computed(() => unit.value)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const unitsOf = (material) => {
  const units = material?.analysis?.units
  return Array.isArray(units) ? units.map((u) => u.name).filter(Boolean) : []
}

const statusLabel = (status) => ({
  PUBLISHED: '已发布', OFFLINE: '已下线', DRAFT: '草稿', ADHOC: '家长自练'
}[status] || status || '草稿')
const statusTone = (status) => (status === 'PUBLISHED' ? 'tag-jade' : status === 'OFFLINE' ? 'tag-plain' : 'tag-amber')

const loadCourses = async () => {
  try {
    courses.value = await api.courses()
    if (!courseId.value && courses.value.length) {
      courseId.value = courses.value[0].id
      await loadAll()
    }
  } catch (e) {
    notify(e.message)
  }
}

const loadAll = async () => {
  if (!courseId.value) return
  loading.value = true
  try {
    const [materialList, packList, quizList] = await Promise.all([
      api.materials(courseId.value),
      api.contentPacks({ courseId: courseId.value }),
      api.quizzes({ courseId: courseId.value })
    ])
    materials.value = materialList
    packs.value = packList
    quizzes.value = quizList
    if (!materialId.value && readyMaterials.value.length) {
      materialId.value = readyMaterials.value[0].id
    }
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const onCourseChange = async () => {
  materialId.value = null
  unit.value = ''
  generated.value = null
  quizGenerated.value = null
  await loadAll()
}

const refresh = async () => {
  await loadAll()
  notify('已刷新')
}

const pick = (material, name) => {
  materialId.value = material.id
  unit.value = name
  generated.value = null
  quizGenerated.value = null
}

const onFile = (event) => {
  file.value = event.target.files?.[0] || null
  event.target.value = ''
}

const uploadFile = async () => {
  if (!file.value) return
  uploading.value = true
  notice.value = ''
  try {
    const uploaded = await api.uploadFile(file.value)
    const lower = file.value.name.toLowerCase()
    const type = lower.endsWith('.pdf') ? 'PDF' : lower.endsWith('.txt') ? 'TXT' : 'IMAGE'
    const material = await api.createMaterial(courseId.value, {
      name: file.value.name, type, fileUrl: uploaded.url
    })
    if (material.notice) notice.value = material.notice
    else notify('教材已识别')
    file.value = null
    await loadAll()
    if (material.id && material.status === 'READY') materialId.value = material.id
  } catch (e) {
    notify(e.message)
  } finally {
    uploading.value = false
  }
}

const upload = uploadFile

const uploadText = async () => {
  if (!pasteText.value.trim()) return
  uploading.value = true
  notice.value = ''
  try {
    const material = await api.createMaterial(courseId.value, {
      name: '手工录入教材 ' + new Date().toLocaleDateString('zh-CN'),
      type: 'TXT',
      text: pasteText.value.trim()
    })
    if (material.notice) notice.value = material.notice
    else notify('教材已识别')
    pasteText.value = ''
    await loadAll()
    if (material.id && material.status === 'READY') materialId.value = material.id
  } catch (e) {
    notify(e.message)
  } finally {
    uploading.value = false
  }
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
    await loadAll()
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
    if (materialId.value === material.id) materialId.value = null
    await loadAll()
  } catch (e) {
    notify(e.message)
  }
}

const generateContent = async () => {
  generating.value = true
  generated.value = null
  try {
    const result = await api.aiContentPack({
      courseId: courseId.value,
      materialId: materialId.value,
      unitName: unit.value || undefined
    })
    generated.value = result
    genTitle.value = result.title || ''
    genIntro.value = result.intro || ''
  } catch (e) {
    notify(e.message)
  } finally {
    generating.value = false
  }
}

const saveContent = async (status) => {
  if (!generated.value) return
  saving.value = true
  try {
    await api.saveContentPack({
      courseId: courseId.value,
      materialId: materialId.value,
      unitName: unit.value || generated.value.unitName,
      title: genTitle.value,
      intro: genIntro.value,
      blocks: generated.value.blocks,
      status
    })
    notify(status === 'PUBLISHED' ? '已发布到家长端' : '已保存草稿')
    generated.value = null
    await loadAll()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const setPackStatus = async (pack, status) => {
  try {
    await api.updateContentPack(pack.id, { status })
    notify(status === 'PUBLISHED' ? '已发布' : '已下线')
    await loadAll()
  } catch (e) {
    notify(e.message)
  }
}

const removePack = async (pack) => {
  if (!window.confirm(`确定删除图文课「${pack.title}」？`)) return
  try {
    await api.deleteContentPack(pack.id)
    await loadAll()
  } catch (e) {
    notify(e.message)
  }
}

const generateQuiz = async () => {
  quizGenerating.value = true
  quizGenerated.value = null
  try {
    const result = await api.aiQuiz({
      courseId: courseId.value,
      materialId: materialId.value,
      unitName: unit.value || undefined,
      type: quizType.value
    })
    quizGenerated.value = result
    quizTitle.value = result.title || ''
  } catch (e) {
    notify(e.message)
  } finally {
    quizGenerating.value = false
  }
}

const saveQuiz = async (status) => {
  if (!quizGenerated.value) return
  saving.value = true
  try {
    await api.saveQuiz({
      courseId: courseId.value,
      materialId: materialId.value,
      unitName: unit.value || quizGenerated.value.unitName,
      type: quizGenerated.value.type,
      title: quizTitle.value,
      questions: quizGenerated.value.questions,
      status
    })
    notify(status === 'PUBLISHED' ? '测验已发布给家长' : '已保存草稿')
    quizGenerated.value = null
    await loadAll()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const setQuizStatus = async (quiz, status) => {
  try {
    await api.updateQuiz(quiz.id, { status })
    notify(status === 'PUBLISHED' ? '测验已发布' : '测验已下线')
    await loadAll()
  } catch (e) {
    notify(e.message)
  }
}

const removeQuiz = async (quiz) => {
  if (!window.confirm(`确定删除测验「${quiz.title}」？`)) return
  try {
    await api.deleteQuiz(quiz.id)
    await loadAll()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(loadCourses)
</script>

<style scoped>
.seg { display: grid; grid-template-columns: 1fr 1fr; gap: 3px; background: var(--c-surface-2); border: 1px solid var(--line); border-radius: 12px; padding: 3px; }
.seg button { border: none; background: transparent; border-radius: var(--r-sm); padding: 8px 0; font-size: 13px; color: var(--ink-2); transition: color .16s, background .16s; }
.seg button.on { background: linear-gradient(180deg, var(--pine-strong), var(--pine)); color: var(--seg-active-text); font-weight: 600; box-shadow: 0 8px 16px -12px rgba(15, 59, 53, .95); }
.t-item { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 10px; margin-top: 8px; background: var(--card); }
.ellipsis { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; min-width: 0; }
.unit-chip { cursor: pointer; border: 1px solid var(--line); }
.unit-chip.picked { background: var(--pine); color: var(--on-dark); border-color: var(--pine); }
.quiz-type { cursor: pointer; }
.quiz-box { background: var(--paper); border-radius: var(--r-sm); padding: 9px 10px; margin-top: 8px; display: flex; flex-direction: column; gap: 6px; }
.quiz-line { font-size: 12.5px; color: var(--ink); line-height: 1.7; display: flex; gap: 7px; align-items: flex-start; }
.quiz-no { width: 18px; height: 18px; border-radius: 50%; background: var(--jade-soft); color: var(--pine-deep); display: inline-grid; place-items: center; font-size: 10.5px; flex: none; margin-top: 2px; }
.quiz-line .answer { color: var(--jade); }
</style>
