<template>
  <Teleport to="body">
    <div v-if="visible" class="cw-editor" @contextmenu.prevent>
      <header class="ce-bar">
        <div class="ce-head">
          <b>{{ data?.title || '课件在线编辑' }}</b>
          <span v-if="data" class="ce-chip">v{{ data.versionNo }}</span>
          <span v-if="data" class="ce-chip ghost">{{ data.versionStatus === 'REJECTED' ? '已驳回待修改' : '草稿' }}</span>
          <span v-if="data" class="ce-chip ghost">第 {{ page }} / {{ total }} 页</span>
          <span v-if="dirty" class="ce-dirty">有未保存修改</span>
        </div>
        <div class="ce-actions">
          <button class="ce-btn" :disabled="!data || aiLoading" @click="openAiPanel">{{ aiLoading ? 'AI 分析中…' : 'AI 改版建议' }}</button>
          <button class="ce-btn" :disabled="!data || saving" @click="saveOnly">{{ saving ? '保存中…' : '保存' }}</button>
          <button class="ce-btn primary" :disabled="!data || saving || submitting" @click="saveAndSubmit">
            {{ submitting ? '提交中…' : '保存并提交审核' }}
          </button>
          <button class="ce-btn ghost" @click="close">退出</button>
        </div>
      </header>

      <div v-if="loading" class="ce-loading">正在加载可编辑课件…</div>
      <div v-else-if="data" class="ce-body">
        <aside class="ce-pages">
          <div class="ce-panel-head"><b>页面</b><span>{{ total }} 页</span></div>
          <div class="ce-page-list">
            <div v-for="p in data.pages" :key="p.no" class="ce-page-item" :class="{ on: page === p.no }" @click="selectPage(p.no)">
              <img :src="pageThumb(p)" alt="" draggable="false" />
              <span class="ce-page-no">{{ p.no }}</span>
              <span v-if="p.media && p.media.length" class="ce-media-tag">▶ {{ p.media.length }}</span>
              <span v-if="overlayCount(p.no)" class="ce-ov-tag">字 {{ overlayCount(p.no) }}</span>
            </div>
          </div>
          <div class="ce-add-actions">
            <button class="ce-btn small" :disabled="working" @click="openAddText">＋ 新增文字页</button>
            <button class="ce-btn small" :disabled="working" @click="pickAddImage">＋ 上传图片页</button>
            <input ref="addImageInput" type="file" accept="image/*" hidden @change="onAddImage" />
          </div>
        </aside>

        <main class="ce-center">
          <div class="ce-toolbar">
            <button class="ce-btn small" :disabled="working || page <= 1" @click="movePage('UP')">上移</button>
            <button class="ce-btn small" :disabled="working || page >= total" @click="movePage('DOWN')">下移</button>
            <button class="ce-btn small" :disabled="working" @click="pickReplaceImage">替换本页图片</button>
            <input ref="replaceImageInput" type="file" accept="image/*" hidden @change="onReplaceImage" />
            <button class="ce-btn small danger" :disabled="working || total <= 1" @click="deletePage">删除本页</button>
            <span class="ce-spacer"></span>
            <button class="ce-btn small" :disabled="working" @click="addOverlay">＋ 添加文字贴片</button>
          </div>
          <div ref="stageEl" class="ce-stage">
            <div v-if="!pageObj" class="ce-empty">暂无页面</div>
            <div v-else ref="pageFrame" class="ce-page-frame" :style="frameStyle" @pointerdown="selectedOverlayId = null">
              <img :src="pageUrl" alt="课件页面" draggable="false" @load="onPageImgLoad" />
              <div class="ce-overlays">
                <div v-for="ov in pageOverlays" :key="ov.id" class="ce-overlay"
                     :class="{ on: selectedOverlayId === ov.id }" :style="overlayStyle(ov)"
                     @pointerdown.stop="startDrag($event, ov)">
                  {{ ov.text || '文字贴片' }}
                </div>
              </div>
            </div>
          </div>
          <div class="ce-tip">拖动画布上的文字贴片调整位置；右侧可改文字、字号、颜色。所有修改只写入当前个人派生版本，基线课件与原文件不会被改动。</div>
        </main>

        <aside class="ce-right">
          <div class="ce-tabs">
            <button :class="{ on: sideTab === 'overlay' }" @click="sideTab = 'overlay'">文字贴片</button>
            <button :class="{ on: sideTab === 'note' }" @click="sideTab = 'note'">备注 / 改版说明</button>
            <button :class="{ on: sideTab === 'ai' }" @click="sideTab = 'ai'">AI 建议</button>
          </div>

          <div v-if="sideTab === 'overlay'" class="ce-panel-body">
            <template v-if="selectedOverlay">
              <label class="ce-label">文字内容</label>
              <textarea v-model="selectedOverlay.text" class="ce-input" rows="3" maxlength="500" placeholder="输入要展示在页面上的提示文字" @input="markDirty"></textarea>
              <label class="ce-label">字号（随页面等比缩放）<em>{{ (selectedOverlay.fontSize || 2.8).toFixed(1) }}</em></label>
              <input v-model.number="selectedOverlay.fontSize" type="range" min="1.4" max="6" step="0.1" @input="markDirty" />
              <label class="ce-label">宽度（%）<em>{{ selectedOverlay.w }}%</em></label>
              <input v-model.number="selectedOverlay.w" type="range" min="10" max="94" step="1" @input="markDirty" />
              <label class="ce-label">样式</label>
              <div class="ce-presets">
                <button v-for="preset in overlayPresets" :key="preset.name" type="button" class="ce-preset"
                        :class="{ on: presetMatch(preset) }" @click="applyPreset(preset)">
                  <span :style="{ background: preset.bg ? '#' + preset.bg : 'transparent', color: '#' + preset.color, border: preset.bg ? 'none' : '1px solid ' + '#' + preset.color }">文</span>
                  {{ preset.name }}
                </button>
              </div>
              <div class="row gap-sm" style="flex-wrap: wrap">
                <button type="button" class="ce-btn small" @click="selectedOverlay.bold = !selectedOverlay.bold; markDirty()">
                  {{ selectedOverlay.bold ? '取消加粗' : '加粗' }}
                </button>
                <button type="button" class="ce-btn small" @click="centerOverlay">水平居中</button>
                <button type="button" class="ce-btn small danger" @click="removeOverlay(selectedOverlay.id)">删除贴片</button>
              </div>
            </template>
            <div v-else class="ce-empty-side">
              <p>当前页还没有文字贴片。</p>
              <button type="button" class="ce-btn small" @click="addOverlay">＋ 添加文字贴片</button>
            </div>
            <div v-if="pageOverlays.length > 1" class="ce-overlay-list">
              <button v-for="ov in pageOverlays" :key="ov.id" type="button" class="ce-overlay-item"
                      :class="{ on: selectedOverlayId === ov.id }" @click="selectedOverlayId = ov.id">
                {{ ov.text || '未填写文字' }}
              </button>
            </div>
          </div>

          <div v-else-if="sideTab === 'note'" class="ce-panel-body">
            <label class="ce-label">第 {{ page }} 页 · 讲授备注（只在老师端显示）</label>
            <textarea v-model="noteDraft" class="ce-input" rows="7" placeholder="写下这一页的讲解话术、节奏提醒，提交审核后教研会看到"></textarea>
            <label class="ce-label" style="margin-top: 14px">改版说明（提交审核时展示给校长）</label>
            <textarea v-model="summaryDraft" class="ce-input" rows="3" maxlength="2000" placeholder="这次改了什么？例如：补充课堂互动页、调整第 3 页讲解节奏" @input="markDirty"></textarea>
            <div class="ce-meta-line">
              <span v-if="data.subject">学科：{{ data.subject }}</span>
              <span v-if="data.stage">阶段：{{ data.stage }}</span>
              <span>共 {{ data.pageTexts?.length || total }} 页文本已读取，用于 AI 改版建议</span>
            </div>
          </div>

          <div v-else class="ce-panel-body">
            <div class="row gap-sm" style="align-items: center">
              <button type="button" class="ce-btn primary small" :disabled="aiLoading" @click="runAiSuggest">
                {{ aiLoading ? 'AI 分析中…' : '生成 3 个改版方案' }}
              </button>
              <span v-if="aiSource" class="ce-source">{{ aiSource === 'MODEL' ? '模型生成' : '基础建议' }}</span>
            </div>
            <div class="ce-ai-tip">基于当前课件页面文本、讲授备注与教材常规教学法生成，按「课件改版」规则消耗 AI 积分；采纳后只改当前个人派生版，基线需审核通过才能升级。</div>
            <div v-if="aiLoading" class="ce-loading-inline"><span class="dot-pulse"></span>正在分析课件并生成改版方案…</div>
            <template v-else-if="aiResult">
              <p class="ce-ai-summary">{{ aiResult.summary }}</p>
              <div v-for="(sug, idx) in aiResult.suggestions" :key="sug.id || idx" class="ce-ai-card">
                <div class="ce-ai-card-head">
                  <b>{{ sug.title }}</b>
                  <span class="ce-ai-focus">{{ sug.focus }}</span>
                </div>
                <p class="ce-ai-reason">{{ sug.reason }}</p>
                <ul class="ce-ai-items">
                  <li v-for="(it, i) in (sug.items || [])" :key="i">{{ it }}</li>
                </ul>
                <div v-if="sug.basis && sug.basis.length" class="ce-ai-basis">
                  <b>引用依据</b>
                  <span v-for="(b, i) in sug.basis" :key="i">{{ b }}</span>
                </div>
                <div class="ce-ai-changes">
                  <div v-for="(ch, i) in (sug.changes || [])" :key="i" class="ce-ai-change">
                    <span class="ce-ai-type">{{ changeTypeText(ch.type) }}</span>
                    <span>{{ changeSummary(ch) }}</span>
                  </div>
                </div>
                <button type="button" class="ce-btn primary small" :disabled="applyingSug !== null" @click="applySuggestion(sug, idx)">
                  {{ applyingSug === (sug.id || idx) ? '应用中…' : '采纳此方案到当前版本' }}
                </button>
              </div>
            </template>
            <div v-else class="ce-empty-side">
              点上方按钮，让 AI 从教学节奏、课堂互动、分层练习等角度给出 3 个改版方案，可一键采纳到当前派生版本。
            </div>
          </div>
        </aside>
      </div>

      <div v-if="textPageOpen" class="ce-modal-mask" @click.self="textPageOpen = false">
        <div class="ce-modal">
          <b style="font-size: 15px">新增文字页</b>
          <div class="small muted" style="margin-top: 4px">将插入到第 {{ insertIndex }} 页位置（当前第 {{ page }} 页之后）</div>
          <label class="ce-label" style="margin-top: 12px">页面标题</label>
          <input v-model="textPageForm.title" class="ce-input" maxlength="40" placeholder="例如：课堂互动补充" />
          <label class="ce-label" style="margin-top: 10px">要点（每行一条，最多 8 条）</label>
          <textarea v-model="textPageForm.bulletsText" class="ce-input" rows="6" placeholder="每行一条讲解要点或课堂活动"></textarea>
          <div class="row gap-sm" style="justify-content: flex-end; margin-top: 12px">
            <button type="button" class="ce-btn small" @click="textPageOpen = false">取消</button>
            <button type="button" class="ce-btn primary small" :disabled="working" @click="submitTextPage">
              {{ working ? '生成中…' : '生成并插入' }}
            </button>
          </div>
        </div>
      </div>

      <Toast :text="toast" />
    </div>
  </Teleport>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { api } from '../api'
import Toast from './Toast.vue'

const props = defineProps({
  visible: { type: Boolean, default: false },
  versionId: { type: [Number, String], default: null }
})
const emit = defineEmits(['close', 'saved'])

const toast = ref('')
const loading = ref(false)
const working = ref(false)
const saving = ref(false)
const submitting = ref(false)
const dirty = ref(false)
const data = ref(null)
const page = ref(1)
const sideTab = ref('overlay')
const notes = reactive({})
const overlays = reactive({})
const summaryDraft = ref('')
const selectedOverlayId = ref(null)
const pageFrame = ref(null)
const stageEl = ref(null)
const imgNatural = reactive({ w: 0, h: 0 })
const stageSize = reactive({ w: 0, h: 0 })
let stageObserver = null
const addImageInput = ref(null)
const replaceImageInput = ref(null)
const textPageOpen = ref(false)
const textPageForm = reactive({ title: '', bulletsText: '' })
const insertIndex = ref(1)

const aiLoading = ref(false)
const aiResult = ref(null)
const aiSource = ref('')
const applyingSug = ref(null)

const overlayPresets = [
  { name: '黑底白字', color: 'FFFFFF', bg: '0F172A', bold: false },
  { name: '白底黑字', color: '111827', bg: 'FFFFFF', bold: false },
  { name: '重点红字', color: 'DC2626', bg: '', bold: true },
  { name: '高亮黄底', color: '111827', bg: 'FDE68A', bold: true },
  { name: '品牌绿底', color: 'FFFFFF', bg: '2C6E5A', bold: false }
]

const notify = (text) => {
  toast.value = text
  setTimeout(() => {
    if (toast.value === text) toast.value = ''
  }, 2400)
}

const total = computed(() => data.value?.pageCount || 0)
const pageObj = computed(() => data.value?.pages?.find((p) => p.no === page.value) || null)
const pageUrl = computed(() => {
  const p = pageObj.value
  if (!p || !data.value?.playToken) return ''
  return api.coursewarePageUrl(p.url, data.value.playToken)
})
const pageThumb = (p) => api.coursewarePageUrl(p.url, data.value.playToken)
const pageOverlays = computed(() => overlays[String(page.value)] || [])
const frameStyle = computed(() => {
  if (!imgNatural.w || !imgNatural.h || !stageSize.w || !stageSize.h) return { width: '0px', height: '0px' }
  const scale = Math.min(stageSize.w / imgNatural.w, stageSize.h / imgNatural.h)
  return {
    width: `${Math.max(80, Math.round(imgNatural.w * scale))}px`,
    height: `${Math.max(45, Math.round(imgNatural.h * scale))}px`
  }
})

const measureStage = () => {
  if (!stageEl.value) return
  stageSize.w = Math.max(100, stageEl.value.clientWidth - 24)
  stageSize.h = Math.max(100, stageEl.value.clientHeight - 24)
}

const observeStage = () => {
  measureStage()
  if (!stageEl.value) return
  if (stageObserver) stageObserver.disconnect()
  stageObserver = new ResizeObserver(measureStage)
  stageObserver.observe(stageEl.value)
}

const onPageImgLoad = (event) => {
  const img = event.target
  if (img?.naturalWidth) {
    imgNatural.w = img.naturalWidth
    imgNatural.h = img.naturalHeight
  }
  measureStage()
}
const selectedOverlay = computed(() => pageOverlays.value.find((o) => o.id === selectedOverlayId.value) || null)
const noteDraft = computed({
  get: () => notes[String(page.value)] || '',
  set: (value) => {
    notes[String(page.value)] = value
    markDirty()
  }
})

const markDirty = () => { dirty.value = true }

const clearReactive = (obj) => {
  Object.keys(obj).forEach((key) => { delete obj[key] })
}

const syncDrafts = (res) => {
  clearReactive(notes)
  clearReactive(overlays)
  Object.assign(notes, res.notes || {})
  const sourceOverlays = res.overlays || {}
  Object.keys(sourceOverlays).forEach((key) => {
    overlays[key] = (sourceOverlays[key] || []).map((ov) => ({ ...ov }))
  })
  summaryDraft.value = res.summary || ''
  selectedOverlayId.value = null
}

const load = async () => {
  if (!props.versionId) return
  loading.value = true
  data.value = null
  aiResult.value = null
  aiSource.value = ''
  try {
    const res = await api.editCoursewareVersion(props.versionId)
    data.value = res
    page.value = 1
    imgNatural.w = 0
    imgNatural.h = 0
    syncDrafts(res)
    dirty.value = false
    sideTab.value = 'overlay'
    await nextTick()
    observeStage()
  } catch (e) {
    notify(e.message)
    emit('close')
  } finally {
    loading.value = false
  }
}

watch(() => props.visible, (open) => {
  if (open) load()
})
watch(() => props.versionId, (id) => {
  if (props.visible && id) load()
})

const selectPage = (no) => {
  page.value = no
  selectedOverlayId.value = null
}

const overlayCount = (no) => (overlays[String(no)] || []).length

const buildPayload = () => {
  const notesPayload = {}
  Object.keys(notes).forEach((key) => {
    const text = String(notes[key] || '').trim()
    if (text) notesPayload[key] = text
  })
  const overlaysPayload = {}
  Object.keys(overlays).forEach((key) => {
    const list = (overlays[key] || [])
      .filter((ov) => String(ov.text || '').trim() !== '')
      .map((ov) => ({ ...ov, text: String(ov.text).trim() }))
    if (list.length) overlaysPayload[key] = list
  })
  return {
    summary: summaryDraft.value,
    notes: notesPayload,
    overlays: overlaysPayload
  }
}

const persistContent = async () => {
  if (!data.value) return
  await api.saveCoursewareContent(data.value.versionId, buildPayload())
  data.value.summary = summaryDraft.value
  data.value.notes = buildPayload().notes
  data.value.overlays = buildPayload().overlays
  dirty.value = false
}

const persistIfDirty = async () => {
  if (dirty.value) await persistContent()
}

const applyEditResult = (res, keepPage) => {
  data.value = res
  page.value = Math.max(1, Math.min(keepPage || page.value, res.pageCount || 1))
  syncDrafts(res)
  dirty.value = false
}

const saveOnly = async () => {
  if (!data.value || saving.value) return
  saving.value = true
  try {
    await persistContent()
    notify('已保存到当前改版版本')
    emit('saved')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const saveAndSubmit = async () => {
  if (!data.value || saving.value || submitting.value) return
  if (!summaryDraft.value.trim()) {
    sideTab.value = 'note'
    notify('请先在「备注 / 改版说明」里写明本次改版内容')
    return
  }
  saving.value = true
  try {
    await persistContent()
    submitting.value = true
    await api.submitCourseware(data.value.versionId)
    notify('已保存并提交教研审核')
    emit('saved')
    emit('close')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
    submitting.value = false
  }
}

let closing = false
const close = async () => {
  if (closing) return
  closing = true
  try {
    if (dirty.value && data.value) {
      try {
        await persistContent()
        emit('saved')
      } catch (e) {
        notify(e.message)
      }
    }
    emit('close')
  } finally {
    closing = false
  }
}

const overlayStyle = (ov) => ({
  left: `${ov.x || 0}%`,
  top: `${ov.y || 0}%`,
  width: `${ov.w || 40}%`,
  fontSize: `${ov.fontSize || 2.8}cqw`,
  color: `#${ov.color || 'FFFFFF'}`,
  background: ov.bg ? `#${ov.bg}D9` : 'transparent',
  fontWeight: ov.bold ? 700 : 500,
  padding: ov.bg ? '0.45em 0.65em' : '0.15em 0.3em',
  borderRadius: '0.35em',
  lineHeight: 1.35,
  whiteSpace: 'pre-wrap',
  boxSizing: 'border-box'
})

const clamp = (value, min, max) => Math.max(min, Math.min(max, value))

const addOverlay = () => {
  const key = String(page.value)
  if (!overlays[key]) overlays[key] = []
  if (overlays[key].length >= 20) {
    notify('单页最多添加 20 个文字贴片')
    return
  }
  const ov = {
    id: 'ov-' + Math.random().toString(36).slice(2, 10),
    text: '点击输入文字',
    x: 12,
    y: 62,
    w: 52,
    fontSize: 2.8,
    color: 'FFFFFF',
    bg: '0F172A',
    bold: false
  }
  overlays[key].push(ov)
  selectedOverlayId.value = ov.id
  sideTab.value = 'overlay'
  markDirty()
}

const removeOverlay = (id) => {
  const key = String(page.value)
  overlays[key] = (overlays[key] || []).filter((ov) => ov.id !== id)
  if (selectedOverlayId.value === id) selectedOverlayId.value = null
  markDirty()
}

const presetMatch = (preset) => selectedOverlay.value
  && (selectedOverlay.value.bg || '') === preset.bg
  && (selectedOverlay.value.color || '') === preset.color

const applyPreset = (preset) => {
  if (!selectedOverlay.value) return
  selectedOverlay.value.color = preset.color
  selectedOverlay.value.bg = preset.bg
  selectedOverlay.value.bold = !!preset.bold
  markDirty()
}

const centerOverlay = () => {
  if (!selectedOverlay.value) return
  selectedOverlay.value.x = clamp((100 - (selectedOverlay.value.w || 40)) / 2, 0, 98)
  markDirty()
}

const startDrag = (event, ov) => {
  event.preventDefault()
  selectedOverlayId.value = ov.id
  if (!pageFrame.value) return
  const rect = pageFrame.value.getBoundingClientRect()
  const startX = event.clientX
  const startY = event.clientY
  const origX = ov.x || 0
  const origY = ov.y || 0
  const onMove = (ev) => {
    const dx = ((ev.clientX - startX) / Math.max(1, rect.width)) * 100
    const dy = ((ev.clientY - startY) / Math.max(1, rect.height)) * 100
    ov.x = clamp(origX + dx, 0, Math.max(0, 100 - (ov.w || 40)))
    ov.y = clamp(origY + dy, 0, 96)
    markDirty()
  }
  const onUp = () => {
    window.removeEventListener('pointermove', onMove)
    window.removeEventListener('pointerup', onUp)
    window.removeEventListener('pointercancel', onUp)
  }
  window.addEventListener('pointermove', onMove)
  window.addEventListener('pointerup', onUp)
  window.addEventListener('pointercancel', onUp)
}

// ---- 页面操作 ----
const movePage = async (direction) => {
  if (!data.value || working.value) return
  working.value = true
  try {
    await persistIfDirty()
    const nextPage = direction === 'UP' ? page.value - 1 : page.value + 1
    const res = await api.moveCoursewarePage(data.value.versionId, page.value, direction)
    applyEditResult(res, nextPage)
    notify(direction === 'UP' ? '已上移' : '已下移')
  } catch (e) {
    notify(e.message)
  } finally {
    working.value = false
  }
}

const deletePage = async () => {
  if (!data.value || working.value) return
  if (!window.confirm(`删除第 ${page.value} 页？删除后该页的备注、文字贴片与内嵌音视频会一起移除。`)) return
  working.value = true
  try {
    await persistIfDirty()
    const res = await api.deleteCoursewarePage(data.value.versionId, page.value)
    applyEditResult(res, Math.min(page.value, res.pageCount))
    notify('已删除本页')
  } catch (e) {
    notify(e.message)
  } finally {
    working.value = false
  }
}

const pickReplaceImage = () => replaceImageInput.value?.click()
const onReplaceImage = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file || !data.value) return
  working.value = true
  try {
    await persistIfDirty()
    const target = page.value
    const res = await api.replaceCoursewarePage(data.value.versionId, target, file)
    applyEditResult(res, target)
    notify('已替换本页图片，页面文字贴片已清空')
  } catch (e) {
    notify(e.message)
  } finally {
    working.value = false
  }
}

const pickAddImage = () => addImageInput.value?.click()
const onAddImage = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file || !data.value) return
  working.value = true
  try {
    await persistIfDirty()
    const index = Math.min(total.value + 1, page.value + 1)
    const res = await api.uploadCoursewarePage(data.value.versionId, file, index)
    applyEditResult(res, Math.min(index, res.pageCount))
    notify('已新增图片页')
  } catch (e) {
    notify(e.message)
  } finally {
    working.value = false
  }
}

const openAddText = () => {
  textPageForm.title = ''
  textPageForm.bulletsText = ''
  insertIndex.value = Math.min(total.value + 1, page.value + 1)
  textPageOpen.value = true
}

const submitTextPage = async () => {
  if (!data.value || working.value) return
  if (!textPageForm.title.trim()) {
    notify('请填写新页面标题')
    return
  }
  const bullets = textPageForm.bulletsText.split(/\r?\n/).map((s) => s.trim()).filter(Boolean).slice(0, 8)
  working.value = true
  try {
    await persistIfDirty()
    const index = insertIndex.value
    const res = await api.addCoursewareTextPage(data.value.versionId, {
      title: textPageForm.title.trim(),
      bullets,
      index
    })
    applyEditResult(res, Math.min(index, res.pageCount))
    textPageOpen.value = false
    notify('已生成文字页并插入')
  } catch (e) {
    notify(e.message)
  } finally {
    working.value = false
  }
}

// ---- AI 改版建议 ----
const openAiPanel = () => {
  sideTab.value = 'ai'
  if (!aiResult.value && !aiLoading.value) runAiSuggest()
}

const runAiSuggest = async () => {
  if (!data.value || aiLoading.value) return
  await persistIfDirty().catch(() => {})
  aiLoading.value = true
  try {
    const res = await api.aiSuggestCourseware(data.value.versionId)
    aiResult.value = res
    aiSource.value = res.source || ''
    sideTab.value = 'ai'
  } catch (e) {
    notify(e.message)
  } finally {
    aiLoading.value = false
  }
}

const changeTypeText = (type) => ({
  NOTE: '讲授备注',
  OVERLAY: '页面文字',
  NEW_PAGE: '新增页'
}[String(type || '').toUpperCase()] || '改动')

const changeSummary = (ch) => {
  const type = String(ch.type || '').toUpperCase()
  if (type === 'NOTE') return `第 ${ch.pageNo || 1} 页：${ch.content || ''}`
  if (type === 'OVERLAY') return `第 ${ch.pageNo || 1} 页：${ch.content || ''}`
  if (type === 'NEW_PAGE') {
    const bullets = (ch.bullets || []).join(' / ')
    return `第 ${ch.afterPage || total.value} 页后新增「${ch.title || '课堂补充'}」${bullets ? '：' + bullets : ''}`
  }
  return ''
}

const applySuggestion = async (sug, idx) => {
  if (!data.value || applyingSug.value !== null) return
  if (!window.confirm(`采纳「${sug.title}」并写入当前改版版本？\n采纳后仍可继续手动调整，提交审核前不会影响基线。`)) return
  const key = sug.id || idx
  applyingSug.value = key
  try {
    await persistIfDirty()
    await api.aiApplyCourseware(data.value.versionId, {
      title: sug.title,
      changes: sug.changes || []
    })
    const fresh = await api.editCoursewareVersion(data.value.versionId)
    applyEditResult(fresh, page.value)
    aiResult.value = null
    aiSource.value = ''
    sideTab.value = 'note'
    notify('已采纳并写入当前改版版本，可继续调整后提交审核')
  } catch (e) {
    notify(e.message)
  } finally {
    applyingSug.value = null
  }
}

onBeforeUnmount(() => {
  if (stageObserver) {
    stageObserver.disconnect()
    stageObserver = null
  }
  clearReactive(notes)
  clearReactive(overlays)
})
</script>

<style scoped>
.cw-editor { position: fixed; inset: 0; z-index: 320; background: #10161A; color: #E8EFEC; display: flex; flex-direction: column; }
.ce-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 10px 16px; background: rgba(20, 28, 32, .96); border-bottom: 1px solid rgba(255,255,255,.08); flex: none; }
.ce-head { display: flex; align-items: center; gap: 8px; min-width: 0; }
.ce-head b { font-size: 15px; color: var(--on-dark, #F2F7F4); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 34vw; }
.ce-chip { font-size: 11px; padding: 3px 8px; border-radius: 999px; background: rgba(255,255,255,.12); color: #D8E4DF; white-space: nowrap; }
.ce-chip.ghost { background: transparent; border: 1px solid rgba(255,255,255,.18); }
.ce-dirty { font-size: 11px; color: #FCD34D; white-space: nowrap; }
.ce-actions { display: flex; gap: 7px; flex: none; }
.ce-btn { height: 31px; padding: 0 12px; border-radius: 8px; border: 1px solid rgba(255,255,255,.18); background: rgba(255,255,255,.08); color: #E8EFEC; font-size: 12px; cursor: pointer; white-space: nowrap; }
.ce-btn:hover:not(:disabled) { background: rgba(255,255,255,.16); }
.ce-btn:disabled { opacity: .45; cursor: not-allowed; }
.ce-btn.primary { background: #2C6E5A; border-color: #2C6E5A; color: #fff; }
.ce-btn.primary:hover:not(:disabled) { background: #35846C; }
.ce-btn.ghost { background: transparent; }
.ce-btn.danger { color: #FCA5A5; border-color: rgba(248,113,113,.35); }
.ce-btn.small { height: 27px; padding: 0 9px; font-size: 11.5px; }
.ce-loading { flex: 1; display: grid; place-items: center; color: #9DB0A8; font-size: 13px; }
.ce-body { flex: 1; min-height: 0; display: grid; grid-template-columns: 176px minmax(0, 1fr) 310px; }
.ce-pages { border-right: 1px solid rgba(255,255,255,.08); background: #131D21; display: flex; flex-direction: column; min-height: 0; }
.ce-panel-head { display: flex; align-items: center; justify-content: space-between; padding: 10px 12px; font-size: 11.5px; color: #9DB0A8; }
.ce-panel-head b { color: #E8EFEC; font-size: 12.5px; }
.ce-page-list { flex: 1; overflow-y: auto; padding: 0 10px 8px; display: flex; flex-direction: column; gap: 8px; }
.ce-page-item { position: relative; border-radius: 8px; overflow: hidden; border: 2px solid transparent; background: #1B272C; cursor: pointer; line-height: 0; }
.ce-page-item.on { border-color: #5EEAD4; }
.ce-page-item img { width: 100%; aspect-ratio: 16 / 10; object-fit: cover; object-position: top; display: block; }
.ce-page-no { position: absolute; left: 5px; top: 5px; background: rgba(8, 12, 14, .72); color: #fff; font-size: 10px; padding: 1px 5px; border-radius: 5px; line-height: 1.4; }
.ce-media-tag { position: absolute; right: 4px; top: 4px; background: rgba(44,110,90,.92); color: #fff; font-size: 9px; padding: 1px 4px; border-radius: 4px; line-height: 1.4; }
.ce-ov-tag { position: absolute; left: 4px; bottom: 4px; background: rgba(217,119,6,.92); color: #fff; font-size: 9px; padding: 1px 4px; border-radius: 4px; line-height: 1.4; }
.ce-add-actions { padding: 10px; border-top: 1px solid rgba(255,255,255,.08); display: flex; flex-direction: column; gap: 6px; }
.ce-center { min-width: 0; min-height: 0; display: flex; flex-direction: column; padding: 10px 14px 8px; }
.ce-toolbar { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; margin-bottom: 8px; }
.ce-spacer { flex: 1; }
.ce-stage { flex: 1; min-height: 0; display: flex; align-items: center; justify-content: center; background: #0B1114; border-radius: 10px; padding: 12px; overflow: hidden; }
.ce-empty { color: #9DB0A8; font-size: 13px; }
.ce-page-frame { position: relative; flex: none; container-type: inline-size; user-select: none; line-height: 0; }
.ce-page-frame img { width: 100%; height: 100%; display: block; object-fit: fill; pointer-events: none; border-radius: 4px; }
.ce-overlays { position: absolute; inset: 0; overflow: hidden; }
.ce-overlay { position: absolute; cursor: move; user-select: none; touch-action: none; outline: 1px dashed transparent; }
.ce-overlay:hover { outline-color: rgba(94,234,212,.65); }
.ce-overlay.on { outline: 2px solid #5EEAD4; box-shadow: 0 0 0 2px rgba(94,234,212,.25); }
.ce-tip { margin-top: 8px; font-size: 11px; color: #7E968B; line-height: 1.5; }
.ce-right { border-left: 1px solid rgba(255,255,255,.08); background: #16211F; display: flex; flex-direction: column; min-height: 0; }
.ce-tabs { display: flex; border-bottom: 1px solid rgba(255,255,255,.08); flex: none; }
.ce-tabs button { flex: 1; height: 38px; border: none; background: transparent; color: #9DB0A8; font-size: 12px; cursor: pointer; border-bottom: 2px solid transparent; }
.ce-tabs button.on { color: #5EEAD4; border-bottom-color: #5EEAD4; }
.ce-panel-body { flex: 1; overflow-y: auto; padding: 12px; display: flex; flex-direction: column; gap: 7px; }
.ce-label { font-size: 11.5px; color: #B6C7DC; display: flex; justify-content: space-between; align-items: center; margin-top: 4px; }
.ce-label em { font-style: normal; color: #5EEAD4; }
.ce-input { width: 100%; border-radius: 8px; border: 1px solid rgba(255,255,255,.16); background: rgba(255,255,255,.06); color: #E8EFEC; padding: 8px 10px; font-size: 12.5px; line-height: 1.55; resize: vertical; box-sizing: border-box; outline: none; }
.ce-input:focus { border-color: #5EEAD4; }
input[type="range"] { width: 100%; accent-color: #2C6E5A; }
.row.gap-sm { display: flex; align-items: center; gap: 6px; }
.row.gap-sm .ce-btn { flex: none; }
.ce-presets { display: flex; flex-wrap: wrap; gap: 6px; }
.ce-preset { display: inline-flex; align-items: center; gap: 5px; border: 1px solid rgba(255,255,255,.14); background: rgba(255,255,255,.05); color: #D8E4DF; border-radius: 7px; padding: 3px 7px; font-size: 10.5px; cursor: pointer; }
.ce-preset span { display: inline-grid; place-items: center; width: 18px; height: 18px; border-radius: 4px; font-size: 9px; font-weight: 700; }
.ce-preset.on { border-color: #5EEAD4; background: rgba(44,110,90,.28); }
.ce-empty-side { color: #8FA5BF; font-size: 12px; line-height: 1.7; padding: 14px 4px; }
.ce-empty-side p { margin: 0 0 8px; }
.ce-overlay-list { margin-top: 10px; display: flex; flex-direction: column; gap: 5px; border-top: 1px solid rgba(255,255,255,.08); padding-top: 10px; }
.ce-overlay-item { text-align: left; border: 1px solid rgba(255,255,255,.12); background: rgba(255,255,255,.04); color: #D8E4DF; border-radius: 7px; padding: 6px 8px; font-size: 11.5px; cursor: pointer; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ce-overlay-item.on { border-color: #5EEAD4; color: #fff; }
.ce-meta-line { margin-top: 10px; font-size: 11px; color: #7E968B; line-height: 1.7; display: flex; flex-direction: column; gap: 2px; }
.ce-ai-tip { font-size: 11px; color: #8FA5BF; line-height: 1.6; }
.ce-loading-inline { display: flex; align-items: center; gap: 8px; font-size: 12px; color: #B6C7DC; padding: 10px 0; }
.ce-source { font-size: 10px; padding: 2px 6px; border-radius: 999px; background: rgba(44,110,90,.35); color: #5EEAD4; }
.ce-ai-summary { font-size: 12px; color: #DCE9F8; line-height: 1.65; margin: 4px 0; background: rgba(255,255,255,.05); padding: 8px 10px; border-radius: 8px; }
.ce-ai-card { border: 1px solid rgba(255,255,255,.1); border-radius: 10px; padding: 10px; display: flex; flex-direction: column; gap: 6px; background: rgba(255,255,255,.03); }
.ce-ai-card-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.ce-ai-card-head b { font-size: 12.5px; color: #fff; }
.ce-ai-focus { font-size: 10px; color: #5EEAD4; border: 1px solid rgba(94,234,212,.4); padding: 1px 6px; border-radius: 999px; white-space: nowrap; }
.ce-ai-reason { margin: 0; font-size: 11.5px; color: #B6C7DC; line-height: 1.6; }
.ce-ai-items { margin: 0; padding-left: 16px; font-size: 11.5px; color: #D8E4DF; line-height: 1.65; }
.ce-ai-basis { display: flex; flex-direction: column; gap: 3px; padding: 6px 8px; border-radius: 7px; background: rgba(94, 234, 212, .07); border: 1px dashed rgba(94, 234, 212, .28); }
.ce-ai-basis b { font-size: 10px; color: #5EEAD4; font-weight: 600; }
.ce-ai-basis span { font-size: 10.5px; color: #A8C0D8; line-height: 1.5; }
.ce-ai-changes { display: flex; flex-direction: column; gap: 4px; }
.ce-ai-change { display: flex; gap: 6px; align-items: flex-start; font-size: 11px; color: #B6C7DC; line-height: 1.5; }
.ce-ai-type { flex: none; font-size: 10px; padding: 1px 5px; border-radius: 4px; background: rgba(44,110,90,.4); color: #9FF3DF; }
.ce-modal-mask { position: fixed; inset: 0; z-index: 340; background: rgba(8, 12, 14, .72); display: grid; place-items: center; padding: 20px; }
.ce-modal { width: min(520px, 94vw); background: #16211F; border: 1px solid rgba(255,255,255,.12); border-radius: 14px; padding: 16px; display: flex; flex-direction: column; box-shadow: 0 22px 60px rgba(0,0,0,.45); }
@media (max-width: 980px) {
  .ce-body { grid-template-columns: 136px minmax(0, 1fr) 270px; }
  .ce-actions .ce-btn { padding: 0 8px; font-size: 11px; }
}
</style>
