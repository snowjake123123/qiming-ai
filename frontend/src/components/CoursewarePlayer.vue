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
          <button class="cw-btn" @click="notesOpen = !notesOpen">{{ notesOpen ? '收起备注' : '讲授备注' }}</button>
          <button class="cw-btn" @click="toggleFullscreen">{{ fullscreen ? '退出全屏' : '全屏授课' }}</button>
          <button class="cw-btn ghost" @click="close">退出授课</button>
        </div>
      </header>

      <div class="cw-stage">
        <button class="cw-nav prev" aria-label="上一页" @click="prev">‹</button>
        <div class="cw-canvas" @click="onCanvasClick" @dblclick="toggleFullscreen">
          <img v-if="imgUrl" :key="imgUrl" :src="imgUrl" alt="课件页面"
               @error="onImgError" @load="imgLoaded = true" />
          <div v-else class="cw-loading">{{ errorText || '正在加载课件…' }}</div>
          <div class="cw-marks">
            <span v-for="i in 12" :key="i" class="cw-mark" :style="markStyle(i)">{{ watermarkText }}</span>
          </div>
          <div v-if="blurred" class="cw-cover" @click.stop="blurred = false">
            <b>课件已暂停显示</b>
            <span>切屏、失焦或打印时会自动遮罩，点击画面继续授课</span>
          </div>
        </div>
        <button class="cw-nav next" aria-label="下一页" @click="next">›</button>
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
    </div>
  </Teleport>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'

const props = defineProps({
  visible: { type: Boolean, default: false },
  coursewareId: { type: [Number, String], default: null },
  versionId: { type: [Number, String], default: null },
  editable: { type: Boolean, default: false },
  preview: { type: Boolean, default: false }
})
const emit = defineEmits(['close', 'load'])

const playerEl = ref(null)
const data = ref(null)
const page = ref(1)
const jumpTo = ref(1)
const notes = ref({})
const noteDraft = ref('')
const summary = ref('')
const notesOpen = ref(false)
const blurred = ref(false)
const imgLoaded = ref(false)
const errorText = ref('')
const retried = ref(false)
const fullscreen = ref(false)
const saving = ref(false)
const savedTip = ref('')
const tick = ref(0)
const nowLabel = ref('')
const startedAt = Date.now()
let tickTimer = null
let reportedPage = 0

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
const imgUrl = computed(() => {
  const item = data.value?.pages?.[page.value - 1]
  if (!item || !data.value?.playToken) return ''
  return api.coursewarePageUrl(item.url, data.value.playToken)
})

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

const load = async () => {
  data.value = null
  errorText.value = ''
  retried.value = false
  imgLoaded.value = false
  page.value = 1
  jumpTo.value = 1
  try {
    const payload = await api.playCourseware(props.coursewareId, props.versionId || undefined, props.preview)
    data.value = payload
    notes.value = payload.notes || {}
    summary.value = payload.summary || ''
    noteDraft.value = notes.value['1'] || ''
    reportedPage = 0
    emit('load', payload)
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

const onImgError = async () => {
  if (retried.value) {
    errorText.value = '页面加载失败，请退出后重新打开课件'
    data.value = null
    return
  }
  retried.value = true
  // 播放凭证过期时自动续一次
  try {
    const payload = await api.playCourseware(props.coursewareId, props.versionId || undefined, props.preview)
    const current = page.value
    data.value = payload
    notes.value = payload.notes || {}
    page.value = current
  } catch (e) {
    errorText.value = e.message
    data.value = null
  }
}

const goto = (target) => {
  const value = Number(target || 1)
  if (!total.value) return
  page.value = Math.min(total.value, Math.max(1, value))
  jumpTo.value = page.value
  imgLoaded.value = false
  syncNoteDraft()
  report()
  if (notesOpen.value) nextTick()
}

const prev = () => goto(page.value - 1)
const next = () => goto(page.value + 1)
const onCanvasClick = (event) => {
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
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {})
  emit('close')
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
    if (notesOpen.value) notesOpen.value = false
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

// 预加载下一页，翻页时不闪白
watch(imgUrl, () => {
  const nextPage = data.value?.pages?.[page.value]
  if (nextPage && data.value?.playToken) {
    const image = new Image()
    image.src = api.coursewarePageUrl(nextPage.url, data.value.playToken)
  }
})

watch(page, () => { syncNoteDraft() })

const teardown = () => {
  if (tickTimer) {
    clearInterval(tickTimer)
    tickTimer = null
  }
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
.cw-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 12px 18px; background: rgba(20, 28, 32, .92); border-bottom: 1px solid rgba(255,255,255,.08); }
.cw-head { display: flex; align-items: center; gap: 10px; min-width: 0; }
.cw-head b { font-family: var(--kai); font-size: 17px; color: var(--on-dark); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 44vw; }
.cw-chip { font-size: 11.5px; padding: 3px 9px; border-radius: 999px; background: rgba(255,255,255,.12); color: #D8E4DF; white-space: nowrap; }
.cw-chip.ghost { background: transparent; border: 1px solid rgba(255,255,255,.2); }
.cw-actions { display: flex; align-items: center; gap: 8px; flex: none; }
.cw-btn { height: 32px; padding: 0 12px; border-radius: 8px; border: 1px solid rgba(255,255,255,.18); background: rgba(255,255,255,.08); color: #E8EFEC; font-size: 12.5px; cursor: pointer; white-space: nowrap; }
.cw-btn:hover { background: rgba(255,255,255,.16); }
.cw-btn.ghost { background: transparent; }
.cw-btn.small { height: 28px; padding: 0 10px; font-size: 12px; }
.cw-stage { flex: 1; min-height: 0; display: flex; align-items: center; gap: 6px; padding: 10px 6px 6px; }
.cw-nav { width: 46px; height: 96px; flex: none; border: none; border-radius: var(--r-sm); background: rgba(255,255,255,.08); color: #E8EFEC; font-size: 34px; line-height: 1; cursor: pointer; }
.cw-nav:hover { background: rgba(255,255,255,.18); }
.cw-canvas { flex: 1; height: 100%; position: relative; display: grid; place-items: center; overflow: hidden; background: #0B1114; border-radius: var(--r-sm); }
.cw-canvas img { max-width: 100%; max-height: 100%; object-fit: contain; user-select: none; -webkit-user-drag: none; pointer-events: none; }
.cw-loading { color: var(--sidebar-muted); font-size: 13px; }
.cw-marks { position: absolute; inset: 0; pointer-events: none; overflow: hidden; }
.cw-mark { position: absolute; font-size: 12px; color: rgba(226, 240, 234, .34); white-space: nowrap; letter-spacing: .6px; text-shadow: 0 0 3px rgba(0,0,0,.35); }
.cw-cover { position: absolute; inset: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px; background: rgba(12, 18, 22, .94); color: #E8EFEC; cursor: pointer; text-align: center; padding: 20px; }
.cw-cover b { font-size: 18px; }
.cw-cover span { font-size: 12.5px; color: var(--sidebar-muted); }
.cw-foot { padding: 0 14px 12px; }
.cw-progress { height: 3px; border-radius: 999px; background: rgba(255,255,255,.12); overflow: hidden; }
.cw-progress i { display: block; height: 100%; background: var(--jade, var(--jade)); transition: width .2s; }
.cw-tools { display: flex; align-items: center; gap: 9px; margin-top: 9px; flex-wrap: wrap; }
.cw-pager { display: flex; align-items: center; gap: 5px; }
.cw-pager input { width: 62px; height: 28px; border-radius: var(--r-sm); border: 1px solid rgba(255,255,255,.18); background: rgba(255,255,255,.08); color: #E8EFEC; text-align: center; font-size: 12px; }
.cw-spacer { flex: 1; }
.cw-tip { font-size: 11px; color: #7E968B; }
.cw-notes { position: absolute; right: 0; top: 56px; bottom: 0; width: min(360px, 88vw); background: #16211F; border-left: 1px solid rgba(255,255,255,.08); padding: 14px; overflow-y: auto; }
.cw-notes-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10px; }
.cw-notes-head b { font-size: 13.5px; color: var(--on-dark); }
.cw-notes textarea { width: 100%; border-radius: var(--r-sm); border: 1px solid rgba(255,255,255,.16); background: rgba(255,255,255,.06); color: #E8EFEC; padding: 10px; font-size: 13px; line-height: 1.6; resize: vertical; }
.cw-notes-actions { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-top: 8px; }
.cw-notes-tip { margin-top: 8px; font-size: 11px; color: #7E968B; }
.cw-note-text { font-size: 13px; line-height: 1.7; color: #D8E4DF; white-space: pre-wrap; margin: 4px 0 12px; }
.cw-note-list { display: flex; flex-direction: column; gap: 6px; margin-top: 12px; }
.cw-note-item { display: flex; gap: 8px; text-align: left; padding: 8px 10px; border-radius: 8px; border: 1px solid rgba(255,255,255,.1); background: rgba(255,255,255,.04); color: var(--sidebar-item); cursor: pointer; }
.cw-note-item.on { border-color: rgba(46,125,91,.7); background: rgba(46,125,91,.22); color: var(--on-dark); }
.cw-note-item b { flex: none; font-size: 11px; color: var(--sidebar-muted); }
.cw-note-item span { font-size: 12px; line-height: 1.5; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
@media (max-width: 760px) {
  .cw-bar { padding: 10px 10px; }
  .cw-head b { max-width: 40vw; font-size: 14px; }
  .cw-actions .cw-btn { padding: 0 8px; font-size: 11.5px; }
  .cw-nav { width: 30px; height: 74px; font-size: 26px; }
  .cw-tip { display: none; }
  .cw-notes { top: 48px; }
}
</style>
