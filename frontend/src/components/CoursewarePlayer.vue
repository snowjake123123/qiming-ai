<template>
  <Teleport to="body">
    <div v-if="visible" ref="playerEl" class="cw-player" :class="{ blurred, notes: notesOpen }"
         @contextmenu.prevent @dragstart.prevent @copy.prevent>
      <header class="cw-bar">
        <div class="cw-head">
          <b>{{ data?.title || '课件授课' }}</b>
          <span class="cw-chip">第 {{ page }} / {{ total }} 页</span>
          <span class="cw-chip ghost">
            v{{ data?.versionNo || '-' }}{{ data?.ownerType === 'PERSONAL' ? ' · 个人改版' : ' · 基线版' }}
          </span>
        </div>
        <div class="cw-actions">
          <button class="cw-btn" :class="{ on: boardMode }" @click="toggleBoard">{{ boardMode ? '收起批注' : '白板批注' }}</button>
          <button class="cw-btn" :class="{ on: statsOpen }" @click="toggleStats">{{ statsOpen ? '收起统计' : '答题统计' }}</button>
          <button class="cw-btn" @click="notesOpen = !notesOpen">{{ notesOpen ? '收起备注' : '讲授备注' }}</button>
          <button class="cw-btn" @click="toggleFullscreen">{{ fullscreen ? '退出全屏' : '全屏授课' }}</button>
          <button class="cw-btn ghost" @click="close">退出授课</button>
        </div>
      </header>

      <div class="cw-stage">
        <button class="cw-nav prev" aria-label="上一页" @click="prev">‹</button>
        <div ref="canvasBox" class="cw-canvas" @click="onCanvasClick" @dblclick="toggleFullscreen">
          <div v-if="data?.scene" class="cw-page-frame" :class="{ annotating: boardMode }" :style="frameStyle">
            <SceneRenderer :scene="data.scene" :page-index="page - 1" :version-id="data.versionId"
                           :play-token="data.playToken" mode="play" interactive
                           :quiz-state="quizState" @quiz-select="onQuizSelect" />
            <canvas ref="boardCanvas" class="cw-board" :class="{ active: boardMode, lasering: tool === 'laser' }"
                    @pointerdown="onBoardPointerDown" @pointermove="onBoardPointerMove"
                    @pointerup="onBoardPointerUp" @pointercancel="onBoardPointerUp" @pointerleave="onBoardPointerUp"
                    @pointerenter="onBoardPointerEnter"></canvas>
            <div v-if="laser.visible" class="cw-laser" :style="{ left: laser.x + '%', top: laser.y + '%' }"></div>
          </div>
          <div v-else class="cw-loading">{{ errorText || '正在加载课件…' }}</div>

          <div class="cw-marks">
            <span v-for="i in 12" :key="i" class="cw-mark" :style="markStyle(i)">{{ watermarkText }}</span>
          </div>

          <!-- 本页内嵌音视频（来自 PPTX 受控提取） -->
          <div v-if="pageMedia.length" class="cw-media-dock" @click.stop>
            <div v-if="mediaOpen" class="cw-media-panel">
              <div class="cw-media-head">
                <b>{{ currentMedia?.label || '本页音视频' }}</b>
                <span class="cw-spacer"></span>
                <button v-if="pageMedia.length > 1" class="cw-btn small" @click="switchMedia">下一个</button>
                <button class="cw-btn small" @click="closeMedia">收起</button>
              </div>
              <video v-if="currentMedia?.type === 'video'" :key="mediaUrl" :src="mediaUrl"
                     controls playsinline preload="metadata"></video>
              <audio v-else :key="mediaUrl" :src="mediaUrl" controls preload="metadata"></audio>
            </div>
            <button v-if="!mediaOpen" class="cw-media-btn" @click="openMedia(0)">
              ▶ 本页音视频（{{ pageMedia.length }}）
            </button>
          </div>

          <div v-if="blurred" class="cw-cover" @click.stop="blurred = false">
            <b>课件已暂停显示</b>
            <span>切屏、失焦或打印时会自动遮罩，点击画面继续授课</span>
          </div>
        </div>
        <button class="cw-nav next" aria-label="下一页" @click="next">›</button>

        <!-- 白板批注工具条 -->
        <div v-if="boardMode" class="cw-board-bar" @pointerdown.stop @click.stop>
          <button class="cw-tool" :class="{ on: tool === 'pen' }" @click="setTool('pen')">画笔</button>
          <button class="cw-tool" :class="{ on: tool === 'eraser' }" @click="setTool('eraser')">橡皮</button>
          <button class="cw-tool" :class="{ on: tool === 'laser' }" @click="setTool('laser')">激光笔</button>
          <span class="cw-colors">
            <button v-for="c in BOARD_COLORS" :key="c" class="cw-color" :class="{ on: penColor === c }"
                    :style="{ background: c }" :title="'画笔颜色 ' + c" @click="pickColor(c)"></button>
          </span>
          <select v-model.number="penSize" class="cw-size" title="画笔粗细">
            <option :value="2">细</option>
            <option :value="4">中</option>
            <option :value="7">粗</option>
          </select>
          <button class="cw-tool" :disabled="!pageStrokes.length" @click="undoStroke">撤销</button>
          <button class="cw-tool" :disabled="!pageStrokes.length" @click="clearPageStrokes">清空本页</button>
          <label v-if="annotationSaveEnabled" class="cw-save-check" title="默认不落盘；勾选后保存为自己的批注层，下次打开可继续查看">
            <input v-model="saveAnnotations" type="checkbox" @change="onToggleSaveAnnotations" /> 保存批注
          </label>
        </div>
      </div>

      <footer class="cw-foot">
        <div class="cw-progress"><i :style="{ width: progress + '%' }"></i></div>
        <div class="cw-tools">
          <button class="cw-btn small" @click="prev">上一页</button>
          <span class="cw-pager">
            <input v-model.number="jumpTo" type="number" min="1" :max="total" @keyup.enter="goto(jumpTo)" />
            <button class="cw-btn small" @click="goto(jumpTo)">跳转</button>
          </span>
          <button class="cw-btn small" @click="next">下一页</button>
          <span class="cw-spacer"></span>
          <span class="cw-tip">仅限在线授课使用，禁止下载、截屏外传 · 画面已带本人账号水印</span>
        </div>
      </footer>

      <aside v-if="notesOpen" class="cw-notes">
        <div class="cw-notes-head">
          <b>第 {{ page }} 页 · 讲授备注</b>
          <button class="cw-btn small ghost" @click="notesOpen = false">收起</button>
        </div>
        <template v-if="editable">
          <textarea v-model="noteDraft" rows="8" placeholder="写下这一页的讲解话术、节奏提醒，提交审核后教研会看到"></textarea>
          <div class="cw-notes-actions">
            <span class="cw-tip">{{ savedTip }}</span>
            <button class="cw-btn small" :disabled="saving" @click="saveNote">{{ saving ? '保存中…' : '保存备注' }}</button>
          </div>
          <div class="cw-notes-tip">备注不会出现在投屏画面上，只在老师这一侧显示。</div>
        </template>
        <p v-else class="cw-note-text">{{ notes[page] || '这一页暂无讲授备注。' }}</p>
        <div class="cw-note-list">
          <button v-for="(text, no) in notes" :key="no" class="cw-note-item"
                  :class="{ on: Number(no) === page }" @click="goto(Number(no))">
            <b>P{{ no }}</b><span>{{ text }}</span>
          </button>
        </div>
      </aside>

      <aside v-if="statsOpen" class="cw-notes cw-stats">
        <div class="cw-notes-head">
          <b>课堂答题统计</b>
          <button class="cw-btn small ghost" @click="statsOpen = false">收起</button>
        </div>
        <div v-if="statsLoading" class="cw-tip">正在加载答题统计…</div>
        <div v-else-if="!quizStats?.questions?.length" class="cw-note-text">当前课件还没有互动测验题。</div>
        <template v-else>
          <div class="cw-stat-total">共 {{ quizStats.totalResponses || 0 }} 人次作答 · 数据实时更新</div>
          <div v-for="q in quizStats.questions" :key="q.pageNo + '#' + q.elementId" class="cw-stat-card">
            <div class="cw-stat-head" @click="goto(q.pageNo)">
              <b>P{{ q.pageNo }} · {{ q.question }}</b>
              <span class="cw-stat-rate" :class="{ good: q.correctRate >= 60 }">正确率 {{ q.correctRate }}%（{{ q.correct }}/{{ q.total }}）</span>
            </div>
            <div v-for="(opt, oi) in q.options" :key="oi" class="cw-stat-opt">
              <span class="cw-stat-opt-text">{{ letterOf(oi) }}. {{ opt }}</span>
              <span class="cw-stat-bar"><i :style="{ width: barWidth(q, oi) }"></i></span>
              <em>{{ q.optionCounts?.[String(oi)] || 0 }}</em>
            </div>
          </div>
        </template>
      </aside>
    </div>
  </Teleport>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { api } from '../api'
import SceneRenderer from './SceneRenderer.vue'

const props = defineProps({
  visible: { type: Boolean, default: false },
  coursewareId: { type: [Number, String], default: null },
  versionId: { type: [Number, String], default: null },
  editable: { type: Boolean, default: false },
  preview: { type: Boolean, default: false }
})
const emit = defineEmits(['close', 'load'])

const BOARD_COLORS = ['#FF4D4F', '#FFD666', '#52C41A', '#40A9FF', '#FFFFFF']

const playerEl = ref(null)
const data = ref(null)
const page = ref(1)
const jumpTo = ref(1)
const notes = ref({})
const noteDraft = ref('')
const summary = ref('')
const notesOpen = ref(false)
const blurred = ref(false)
const errorText = ref('')
const fullscreen = ref(false)
const saving = ref(false)
const savedTip = ref('')
const statsOpen = ref(false)
const statsLoading = ref(false)
const quizStats = ref(null)
const quizState = reactive({})
const tick = ref(0)
const nowLabel = ref('')
const startedAt = Date.now()
let tickTimer = null
let reportedPage = 0

// 画布适配
const canvasBox = ref(null)
const canvasSize = reactive({ w: 0, h: 0 })
let canvasObserver = null

// 白板批注
const boardCanvas = ref(null)
const boardMode = ref(false)
const tool = ref('pen')
const penColor = ref(BOARD_COLORS[0])
const penSize = ref(4)
const annotations = reactive({})
const saveAnnotations = ref(false)
const annotationSaveEnabled = ref(false)
const laser = reactive({ visible: false, x: 0, y: 0 })
let currentStroke = null
let laserTimer = null
let annotationSaveTimer = null

// 内嵌音视频
const mediaOpen = ref(false)
const mediaIndex = ref(0)

const pad = (value) => String(value).padStart(2, '0')
const refreshNow = () => {
  const d = new Date()
  nowLabel.value = `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} `
    + `${pad(d.getHours())}:${pad(d.getMinutes())}`
}

const total = computed(() => data.value?.pageCount || 0)
const progress = computed(() => (total.value ? Math.round((page.value / total.value) * 100) : 0))
const watermarkText = computed(() => {
  const mark = data.value?.watermark || {}
  return [mark.name, mark.phoneTail ? `****${mark.phoneTail}` : '', nowLabel.value || mark.time, mark.code]
    .filter(Boolean).join('  ')
})
const frameStyle = computed(() => {
  if (!data.value?.scene || !canvasSize.w || !canvasSize.h) return { width: '0px', height: '0px' }
  const ratio = (data.value.scene.width || 1280) / (data.value.scene.height || 720)
  let w = canvasSize.w
  let h = w / ratio
  if (h > canvasSize.h) { h = canvasSize.h; w = h * ratio }
  return {
    width: `${Math.max(80, Math.round(w))}px`,
    height: `${Math.max(45, Math.round(h))}px`
  }
})
const currentPage = computed(() => data.value?.scene?.pages?.[page.value - 1] || null)
const letterOf = (idx) => String.fromCharCode(65 + Number(idx || 0))
const barWidth = (q, oi) => {
  const count = q.optionCounts?.[String(oi)] || 0
  return `${q.total ? Math.round((count / q.total) * 100) : 0}%`
}
const onQuizSelect = async (elementId, idx, selected) => {
  if (!data.value || !currentPage.value) return
  if (quizState[elementId]?.answered) return
  const el = currentPage.value.elements?.find((e) => e.id === elementId)
  if (!el) return
  const answers = Array.isArray(selected) ? selected : [idx]
  const correct = answers.length === 1 && answers[0] === el.answer
  quizState[elementId] = { selected: answers, correct, answered: true, revealAnswer: true }
  try {
    await api.submitCoursewareQuizResponse(data.value.versionId, {
      pageNo: page.value, elementId, answers
    })
  } catch (e) {
    /* 答题统计失败不影响授课 */
  }
}
const toggleStats = async () => {
  statsOpen.value = !statsOpen.value
  if (!statsOpen.value || !data.value?.versionId) return
  statsLoading.value = true
  try {
    quizStats.value = await api.coursewareQuizStats(data.value.versionId)
  } catch (e) {
    errorText.value = e.message
  } finally {
    statsLoading.value = false
  }
}
const syncBoardCanvas = () => {
  const canvas = boardCanvas.value
  if (!canvas) return
  const w = Math.round(data.value?.scene?.width || 1280)
  const h = Math.round(data.value?.scene?.height || 720)
  if (canvas.width !== w || canvas.height !== h) {
    canvas.width = w
    canvas.height = h
  }
  redrawBoard()
}

const measureCanvasBox = () => {
  if (!canvasBox.value) return
  canvasSize.w = Math.max(100, canvasBox.value.clientWidth)
  canvasSize.h = Math.max(100, canvasBox.value.clientHeight)
}

const observeCanvasBox = () => {
  measureCanvasBox()
  if (!canvasBox.value) return
  if (canvasObserver) canvasObserver.disconnect()
  canvasObserver = new ResizeObserver(measureCanvasBox)
  canvasObserver.observe(canvasBox.value)
}
const pageMedia = computed(() => data.value?.pages?.[page.value - 1]?.media || [])
const currentMedia = computed(() => pageMedia.value[mediaIndex.value] || null)
const mediaUrl = computed(() => {
  const item = currentMedia.value
  if (!item || !data.value?.playToken) return ''
  return api.coursewarePageUrl(item.url, data.value.playToken)
})
const pageStrokes = computed(() => annotations[String(page.value)] || [])

const markStyle = (index) => {
  const col = (index - 1) % 3
  const row = Math.floor((index - 1) / 3)
  const shift = tick.value % 2 === 0 ? 0 : 18
  return {
    left: `${8 + col * 31 + (row % 2 ? 8 : 0)}%`,
    top: `${10 + row * 21 + shift / 2}%`,
    transform: `rotate(${shift ? -18 : -24}deg)`
  }
}

const report = async (force) => {
  if (!data.value?.versionId) return
  if (!force && reportedPage === page.value) return
  reportedPage = page.value
  try {
    await api.coursewareAccess(data.value.versionId, page.value, null)
  } catch (e) {
    /* 访问统计失败不影响授课 */
  }
}

const loadAnnotations = async () => {
  const versionId = props.versionId || data.value?.versionId
  if (!versionId || props.preview) return
  try {
    const res = await api.coursewareAnnotations(versionId)
    annotationSaveEnabled.value = !!(data.value?.annotationSaveEnabled && res?.enabled !== false)
    if (res?.pages && typeof res.pages === 'object') {
      Object.keys(res.pages).forEach((key) => {
        if (Array.isArray(res.pages[key])) annotations[key] = res.pages[key]
      })
      if (annotationSaveEnabled.value && Object.keys(res.pages).length) {
        saveAnnotations.value = true
      }
    }
    redrawBoard()
  } catch (e) {
    annotationSaveEnabled.value = !!data.value?.annotationSaveEnabled
  }
}

const load = async () => {
  data.value = null
  errorText.value = ''
  page.value = 1
  jumpTo.value = 1
  boardMode.value = false
  tool.value = 'pen'
  mediaOpen.value = false
  mediaIndex.value = 0
  statsOpen.value = false
  quizStats.value = null
  Object.keys(quizState).forEach((key) => { delete quizState[key] })
  laser.visible = false
  Object.keys(annotations).forEach((key) => { delete annotations[key] })
  saveAnnotations.value = false
  try {
    const payload = await api.playCourseware(props.coursewareId, props.versionId || undefined, props.preview)
    data.value = payload
    notes.value = payload.notes || {}
    summary.value = payload.summary || ''
    noteDraft.value = notes.value['1'] || ''
    reportedPage = 0
    emit('load', payload)
    await nextTick()
    observeCanvasBox()
    syncBoardCanvas()
    loadAnnotations()
  } catch (e) {
    errorText.value = e.message
  }
}

const syncNoteDraft = () => {
  noteDraft.value = notes.value[String(page.value)] || ''
  savedTip.value = ''
}

const saveNote = async () => {
  if (!data.value?.versionId) return
  saving.value = true
  try {
    const next = { ...notes.value }
    if (noteDraft.value.trim()) next[String(page.value)] = noteDraft.value.trim()
    else delete next[String(page.value)]
    await api.saveCoursewareContent(data.value.versionId, { summary: summary.value, notes: next })
    notes.value = next
    savedTip.value = '已保存'
  } catch (e) {
    savedTip.value = e.message
  } finally {
    saving.value = false
  }
}

const goto = (target) => {
  const value = Number(target || 1)
  if (!total.value) return
  page.value = Math.min(total.value, Math.max(1, value))
  jumpTo.value = page.value
  currentStroke = null
  laser.visible = false
  mediaOpen.value = false
  mediaIndex.value = 0
  syncNoteDraft()
  report()
  nextTick(() => { syncBoardCanvas(); redrawBoard() })
}

const prev = () => goto(page.value - 1)
const next = () => goto(page.value + 1)
const onCanvasClick = (event) => {
  if (boardMode.value) return
  if (blurred.value) {
    blurred.value = false
    return
  }
  const rect = event.currentTarget.getBoundingClientRect()
  if (event.clientX - rect.left < rect.width / 3) prev()
  else next()
}

const toggleFullscreen = async () => {
  try {
    if (!document.fullscreenElement) {
      await (playerEl.value?.requestFullscreen?.() || Promise.resolve())
      fullscreen.value = true
    } else {
      await document.exitFullscreen()
      fullscreen.value = false
    }
  } catch (e) {
    fullscreen.value = false
  }
}

const close = () => {
  report(true)
  saveAnnotationsNow()
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {})
  emit('close')
}

// ---------------- 白板批注 ----------------
const toggleBoard = () => {
  boardMode.value = !boardMode.value
  if (boardMode.value) {
    tool.value = 'pen'
    nextTick(() => { syncBoardCanvas(); redrawBoard() })
  } else {
    currentStroke = null
    laser.visible = false
  }
}

const setTool = (value) => {
  tool.value = value
  currentStroke = null
  if (value !== 'laser') laser.visible = false
}

const pickColor = (value) => {
  penColor.value = value
  tool.value = 'pen'
}

const drawStroke = (ctx, stroke, width, height) => {
  const points = stroke.points || []
  if (!points.length) return
  ctx.save()
  ctx.lineCap = 'round'
  ctx.lineJoin = 'round'
  ctx.globalCompositeOperation = stroke.erase ? 'destination-out' : 'source-over'
  ctx.strokeStyle = stroke.color || '#FF4D4F'
  ctx.fillStyle = stroke.color || '#FF4D4F'
  ctx.lineWidth = Math.max(1, (stroke.size || 4) * width / 1000)
  if (points.length === 1) {
    ctx.beginPath()
    ctx.arc(points[0][0] * width, points[0][1] * height, ctx.lineWidth / 2, 0, Math.PI * 2)
    ctx.fill()
  } else {
    ctx.beginPath()
    points.forEach(([nx, ny], index) => {
      const x = nx * width
      const y = ny * height
      if (index === 0) ctx.moveTo(x, y)
      else ctx.lineTo(x, y)
    })
    ctx.stroke()
  }
  ctx.restore()
}

const redrawBoard = () => {
  const canvas = boardCanvas.value
  if (!canvas || !canvas.width) return
  const ctx = canvas.getContext('2d')
  ctx.clearRect(0, 0, canvas.width, canvas.height)
  const list = annotations[String(page.value)] || []
  list.forEach((stroke) => drawStroke(ctx, stroke, canvas.width, canvas.height))
}

const strokesForPage = () => {
  const key = String(page.value)
  if (!annotations[key]) annotations[key] = []
  return annotations[key]
}

const pointerPos = (event) => {
  const canvas = boardCanvas.value
  const rect = canvas.getBoundingClientRect()
  return [
    Math.max(0, Math.min(1, (event.clientX - rect.left) / Math.max(1, rect.width))),
    Math.max(0, Math.min(1, (event.clientY - rect.top) / Math.max(1, rect.height)))
  ]
}

const updateLaser = (event) => {
  const [x, y] = pointerPos(event)
  laser.x = x * 100
  laser.y = y * 100
  laser.visible = true
  if (laserTimer) clearTimeout(laserTimer)
  laserTimer = setTimeout(() => { laser.visible = false }, 900)
}

const onBoardPointerEnter = (event) => {
  if (boardMode.value && tool.value === 'laser') updateLaser(event)
}

const onBoardPointerDown = (event) => {
  if (!boardMode.value || blurred.value) return
  event.preventDefault()
  const canvas = boardCanvas.value
  if (!canvas) return
  try { canvas.setPointerCapture(event.pointerId) } catch (e) { /* 忽略 */ }
  if (tool.value === 'laser') {
    updateLaser(event)
    return
  }
  const [x, y] = pointerPos(event)
  const stroke = {
    color: penColor.value,
    size: penSize.value,
    erase: tool.value === 'eraser',
    points: [[x, y]]
  }
  strokesForPage().push(stroke)
  currentStroke = stroke
  redrawBoard()
}

const onBoardPointerMove = (event) => {
  if (!boardMode.value) return
  if (tool.value === 'laser') {
    updateLaser(event)
    return
  }
  if (!currentStroke) return
  event.preventDefault()
  const [x, y] = pointerPos(event)
  const points = currentStroke.points
  const last = points[points.length - 1]
  if (Math.hypot(x - last[0], y - last[1]) < 0.0015) return
  points.push([x, y])
  if (points.length > 1500) points.shift()
  redrawBoard()
}

const onBoardPointerUp = () => {
  if (!boardMode.value) return
  if (tool.value === 'laser') {
    if (laserTimer) clearTimeout(laserTimer)
    laserTimer = setTimeout(() => { laser.visible = false }, 500)
    return
  }
  if (!currentStroke) return
  currentStroke = null
  if (saveAnnotations.value) scheduleSaveAnnotations()
}

const undoStroke = () => {
  const key = String(page.value)
  const list = annotations[key]
  if (!list || !list.length) return
  list.pop()
  redrawBoard()
  if (saveAnnotations.value) scheduleSaveAnnotations()
}

const clearPageStrokes = () => {
  const key = String(page.value)
  if (!annotations[key]?.length) return
  annotations[key] = []
  redrawBoard()
  if (saveAnnotations.value) scheduleSaveAnnotations()
}

const onToggleSaveAnnotations = () => {
  if (saveAnnotations.value) scheduleSaveAnnotations()
}

const scheduleSaveAnnotations = () => {
  if (!annotationSaveEnabled.value || !saveAnnotations.value) return
  if (annotationSaveTimer) clearTimeout(annotationSaveTimer)
  annotationSaveTimer = setTimeout(saveAnnotationsNow, 900)
}

const saveAnnotationsNow = async () => {
  if (!annotationSaveEnabled.value || !saveAnnotations.value) return
  const versionId = props.versionId || data.value?.versionId
  if (!versionId) return
  try {
    const pages = JSON.parse(JSON.stringify(annotations))
    await api.saveCoursewareAnnotations(versionId, pages)
  } catch (e) {
    /* 批注保存失败不打断授课 */
  }
}

// ---------------- 内嵌音视频 ----------------
const openMedia = (index) => {
  mediaIndex.value = index || 0
  mediaOpen.value = true
}

const closeMedia = () => {
  mediaOpen.value = false
}

const switchMedia = () => {
  if (!pageMedia.value.length) return
  mediaIndex.value = (mediaIndex.value + 1) % pageMedia.value.length
}

const onKey = (event) => {
  if (!props.visible) return
  if (event.key === 'ArrowRight' || event.key === 'PageDown' || event.key === ' ') {
    event.preventDefault()
    next()
  } else if (event.key === 'ArrowLeft' || event.key === 'PageUp') {
    event.preventDefault()
    prev()
  } else if (event.key === 'Escape') {
    if (statsOpen.value) statsOpen.value = false
    else if (notesOpen.value) notesOpen.value = false
    else if (boardMode.value) boardMode.value = false
    else close()
  } else if ((event.ctrlKey || event.metaKey) && ['p', 's'].includes(event.key.toLowerCase())) {
    event.preventDefault()
    blurred.value = true
  }
}

const onBlur = () => { if (props.visible) blurred.value = true }
const onVisibility = () => { if (props.visible && document.hidden) blurred.value = true }
const onBeforePrint = () => { blurred.value = true }

watch(() => props.visible, (open) => {
  if (open) {
    load()
    refreshNow()
    tickTimer = setInterval(() => { tick.value += 1; refreshNow() }, 15000)
    window.addEventListener('keydown', onKey)
    window.addEventListener('blur', onBlur)
    window.addEventListener('beforeprint', onBeforePrint)
    document.addEventListener('visibilitychange', onVisibility)
  } else {
    teardown()
  }
})

// 预加载下一页的原页图背景，翻页时不闪白
watch(page, () => {
  syncNoteDraft()
  laser.visible = false
  currentStroke = null
  nextTick(() => { syncBoardCanvas(); redrawBoard() })
  const nextPage = data.value?.scene?.pages?.[page.value]
  if (nextPage?.background?.type === 'image' && data.value?.playToken) {
    const image = new Image()
    image.src = api.coursewarePageUrl(`/api/coursewares/pages/${data.value.versionId}/${page.value + 1}`, data.value.playToken)
  }
})

const teardown = () => {
  if (tickTimer) {
    clearInterval(tickTimer)
    tickTimer = null
  }
  if (laserTimer) {
    clearTimeout(laserTimer)
    laserTimer = null
  }
  if (annotationSaveTimer) {
    clearTimeout(annotationSaveTimer)
    annotationSaveTimer = null
  }
  if (canvasObserver) {
    canvasObserver.disconnect()
    canvasObserver = null
  }
  saveAnnotationsNow()
  window.removeEventListener('keydown', onKey)
  window.removeEventListener('blur', onBlur)
  window.removeEventListener('beforeprint', onBeforePrint)
  document.removeEventListener('visibilitychange', onVisibility)
}

onBeforeUnmount(() => {
  if (props.visible) {
    const seconds = Math.round((Date.now() - startedAt) / 1000)
    api.coursewareAccess(props.versionId || data.value?.versionId, page.value, seconds).catch(() => {})
  }
  teardown()
})

defineExpose({ load })
</script>

<style scoped>
.cw-player { position: fixed; inset: 0; z-index: 300; background: #10161A; display: flex; flex-direction: column; color: #E8EFEC; }
.cw-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 12px 18px; background: rgba(20, 28, 32, .92); border-bottom: 1px solid rgba(255,255,255,.08); flex: none; }
.cw-head { display: flex; align-items: center; gap: 10px; min-width: 0; }
.cw-head b { font-family: var(--kai); font-size: 17px; color: var(--on-dark); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 40vw; }
.cw-chip { font-size: 11.5px; padding: 3px 9px; border-radius: 999px; background: rgba(255,255,255,.12); color: #D8E4DF; white-space: nowrap; }
.cw-chip.ghost { background: transparent; border: 1px solid rgba(255,255,255,.2); }
.cw-actions { display: flex; align-items: center; gap: 8px; flex: none; }
.cw-btn { height: 32px; padding: 0 12px; border-radius: 8px; border: 1px solid rgba(255,255,255,.18); background: rgba(255,255,255,.08); color: #E8EFEC; font-size: 12.5px; cursor: pointer; white-space: nowrap; }
.cw-btn:hover { background: rgba(255,255,255,.16); }
.cw-btn.on { background: #2C6E5A; border-color: #2C6E5A; color: #fff; }
.cw-btn.ghost { background: transparent; }
.cw-btn.small { height: 28px; padding: 0 10px; font-size: 12px; }
.cw-stage { flex: 1; min-height: 0; display: flex; align-items: center; gap: 6px; padding: 10px 6px 6px; position: relative; }
.cw-nav { width: 46px; height: 96px; flex: none; border: none; border-radius: var(--r-sm); background: rgba(255,255,255,.08); color: #E8EFEC; font-size: 34px; line-height: 1; cursor: pointer; z-index: 2; }
.cw-nav:hover { background: rgba(255,255,255,.18); }
.cw-canvas { flex: 1; height: 100%; position: relative; display: flex; align-items: center; justify-content: center; overflow: hidden; background: #0B1114; border-radius: var(--r-sm); min-width: 0; }
.cw-page-frame { position: relative; flex: none; container-type: inline-size; line-height: 0; }
.cw-page-frame img { width: 100%; height: 100%; object-fit: fill; user-select: none; -webkit-user-drag: none; pointer-events: none; display: block; }
.cw-overlays { position: absolute; inset: 0; overflow: hidden; pointer-events: none; }
.cw-text-overlay { position: absolute; }
.cw-board { position: absolute; inset: 0; width: 100%; height: 100%; pointer-events: none; touch-action: none; }
.cw-board.active { pointer-events: auto; cursor: crosshair; }
.cw-board.active.lasering { cursor: none; }
.cw-laser { position: absolute; width: 14px; height: 14px; margin: -7px 0 0 -7px; border-radius: 50%; background: radial-gradient(circle, #fff 0%, #ff3b30 45%, rgba(255,59,48,.25) 75%, transparent 100%); box-shadow: 0 0 18px 8px rgba(255, 59, 48, .55); pointer-events: none; z-index: 12; }
.cw-loading { color: var(--sidebar-muted); font-size: 13px; }
.cw-marks { position: absolute; inset: 0; pointer-events: none; overflow: hidden; z-index: 14; }
.cw-mark { position: absolute; font-size: 12px; color: rgba(226, 240, 234, .34); white-space: nowrap; letter-spacing: .6px; text-shadow: 0 0 3px rgba(0,0,0,.35); }
.cw-cover { position: absolute; inset: 0; z-index: 40; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px; background: rgba(12, 18, 22, .94); color: #E8EFEC; cursor: pointer; text-align: center; padding: 20px; }
.cw-cover b { font-size: 18px; }
.cw-cover span { font-size: 12.5px; color: var(--sidebar-muted); }
.cw-board-bar { position: absolute; left: 50%; top: 14px; transform: translateX(-50%); z-index: 30; display: flex; align-items: center; gap: 6px; flex-wrap: wrap; justify-content: center; padding: 6px 10px; border-radius: 12px; background: rgba(16, 23, 27, .94); border: 1px solid rgba(255,255,255,.14); box-shadow: 0 8px 24px rgba(0,0,0,.35); max-width: calc(100% - 120px); }
.cw-tool { height: 27px; padding: 0 9px; border-radius: 7px; border: 1px solid rgba(255,255,255,.16); background: rgba(255,255,255,.06); color: #DCE9F8; font-size: 11.5px; cursor: pointer; white-space: nowrap; }
.cw-tool.on { background: #2C6E5A; border-color: #2C6E5A; color: #fff; }
.cw-tool:disabled { opacity: .4; cursor: not-allowed; }
.cw-colors { display: inline-flex; align-items: center; gap: 4px; padding: 0 2px; }
.cw-color { width: 17px; height: 17px; border-radius: 50%; border: 2px solid rgba(255,255,255,.35); cursor: pointer; padding: 0; }
.cw-color.on { border-color: #5EEAD4; box-shadow: 0 0 0 2px rgba(94,234,212,.25); }
.cw-size { height: 27px; border-radius: 7px; border: 1px solid rgba(255,255,255,.16); background: #1B272C; color: #DCE9F8; font-size: 11.5px; padding: 0 4px; }
.cw-save-check { display: inline-flex; align-items: center; gap: 4px; font-size: 11px; color: #B6C7DC; white-space: nowrap; cursor: pointer; }
.cw-media-dock { position: absolute; right: 12px; bottom: 12px; z-index: 26; }
.cw-media-btn { height: 32px; padding: 0 12px; border-radius: 999px; border: 1px solid rgba(94,234,212,.45); background: rgba(16, 23, 27, .9); color: #9FF3DF; font-size: 12px; cursor: pointer; box-shadow: 0 6px 18px rgba(0,0,0,.35); }
.cw-media-panel { width: min(420px, 70vw); background: rgba(16, 23, 27, .96); border: 1px solid rgba(255,255,255,.14); border-radius: 12px; padding: 8px; box-shadow: 0 12px 34px rgba(0,0,0,.45); }
.cw-media-head { display: flex; align-items: center; gap: 6px; padding: 0 2px 6px; font-size: 11.5px; color: #DCE9F8; }
.cw-media-head b { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 210px; }
.cw-media-panel video { width: 100%; max-height: 42vh; border-radius: 8px; background: #000; display: block; }
.cw-media-panel audio { width: 100%; display: block; }
.cw-foot { padding: 0 14px 12px; flex: none; }
.cw-progress { height: 3px; border-radius: 999px; background: rgba(255,255,255,.12); overflow: hidden; }
.cw-progress i { display: block; height: 100%; background: var(--jade, #4DB08A); transition: width .2s; }
.cw-tools { display: flex; align-items: center; gap: 9px; margin-top: 9px; flex-wrap: wrap; }
.cw-pager { display: flex; align-items: center; gap: 5px; }
.cw-pager input { width: 62px; height: 28px; border-radius: var(--r-sm); border: 1px solid rgba(255,255,255,.18); background: rgba(255,255,255,.08); color: #E8EFEC; text-align: center; font-size: 12px; }
.cw-spacer { flex: 1; }
.cw-tip { font-size: 11px; color: #7E968B; }
.cw-notes { position: absolute; right: 0; top: 56px; bottom: 0; width: min(360px, 88vw); background: #16211F; border-left: 1px solid rgba(255,255,255,.08); padding: 14px; overflow-y: auto; z-index: 35; }
.cw-notes-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10px; }
.cw-notes-head b { font-size: 13.5px; color: var(--on-dark); }
.cw-notes textarea { width: 100%; border-radius: var(--r-sm); border: 1px solid rgba(255,255,255,.16); background: rgba(255,255,255,.06); color: #E8EFEC; padding: 10px; font-size: 13px; line-height: 1.6; resize: vertical; box-sizing: border-box; }
.cw-notes-actions { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-top: 8px; }
.cw-notes-tip { margin-top: 8px; font-size: 11px; color: #7E968B; }
.cw-note-text { font-size: 13px; line-height: 1.7; color: #D8E4DF; white-space: pre-wrap; margin: 4px 0 12px; }
.cw-note-list { display: flex; flex-direction: column; gap: 6px; margin-top: 12px; }
.cw-note-item { display: flex; gap: 8px; text-align: left; padding: 8px 10px; border-radius: 8px; border: 1px solid rgba(255,255,255,.1); background: rgba(255,255,255,.04); color: var(--sidebar-item); cursor: pointer; }
.cw-note-item.on { border-color: rgba(46,125,91,.7); background: rgba(46,125,91,.22); color: var(--on-dark); }
.cw-note-item b { flex: none; font-size: 11px; color: var(--sidebar-muted); }
.cw-note-item span { font-size: 12px; line-height: 1.5; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.cw-stat-total { font-size: 11.5px; color: #9DB0A8; margin-bottom: 10px; }
.cw-stat-card { border: 1px solid rgba(255,255,255,.1); background: rgba(255,255,255,.04); border-radius: 9px; padding: 9px 10px; margin-bottom: 9px; display: flex; flex-direction: column; gap: 5px; }
.cw-stat-head { display: flex; flex-direction: column; gap: 3px; cursor: pointer; }
.cw-stat-head b { font-size: 12px; color: #F2F7F4; line-height: 1.45; }
.cw-stat-rate { font-size: 11px; color: #FCA5A5; }
.cw-stat-rate.good { color: #86EFAC; }
.cw-stat-opt { display: flex; align-items: center; gap: 6px; font-size: 11px; color: #CBD9D3; }
.cw-stat-opt-text { flex: 1; min-width: 0; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.cw-stat-bar { width: 74px; height: 6px; border-radius: 999px; background: rgba(255,255,255,.12); overflow: hidden; flex: none; }
.cw-stat-bar i { display: block; height: 100%; background: #5EEAD4; border-radius: 999px; }
.cw-stat-opt em { flex: none; width: 20px; text-align: right; font-style: normal; color: #9DB0A8; }
@media (max-width: 760px) {
  .cw-bar { padding: 10px 10px; }
  .cw-head b { max-width: 34vw; font-size: 14px; }
  .cw-actions .cw-btn { padding: 0 8px; font-size: 11.5px; }
  .cw-nav { width: 30px; height: 74px; font-size: 26px; }
  .cw-tip { display: none; }
  .cw-notes { top: 48px; }
  .cw-board-bar { left: 8px; right: 8px; transform: none; top: 6px; max-width: none; }
}
</style>
