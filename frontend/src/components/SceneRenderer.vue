<template>
  <div class="sc-page" :class="{ interactive, editing: mode === 'edit' }" :style="rootStyle">
    <div v-for="el in orderedElements" :key="el.id" class="sc-el" :class="`sc-${el.type}`" :data-el-id="el.id"
         :style="outerStyle(el)">
      <!-- 文本 -->
      <template v-if="el.type === 'text'">
        <div class="sc-text-box" :style="textBoxStyle(el)">
          <div :style="textInnerStyle(el)">{{ el.text }}</div>
        </div>
      </template>

      <!-- 形状 -->
      <template v-else-if="el.type === 'shape'">
        <svg class="sc-svg" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
          <rect v-if="isRect(el)" x="1" y="1" width="98" height="98" :rx="rectRadius(el)"
                :fill="el.fill || 'none'" :stroke="el.stroke || 'none'" :stroke-width="strokeWidth(el)" />
          <ellipse v-else-if="el.shape === 'ellipse'" cx="50" cy="50" rx="49" ry="49"
                   :fill="el.fill || 'none'" :stroke="el.stroke || 'none'" :stroke-width="strokeWidth(el)" />
          <polygon v-else :points="shapeSvgPoints(el.shape)" :fill="el.fill || 'none'"
                   :stroke="el.stroke || 'none'" :stroke-width="strokeWidth(el)" stroke-linejoin="round" />
        </svg>
      </template>

      <!-- 线条 -->
      <template v-else-if="el.type === 'line'">
        <div class="sc-line" :style="lineStyle(el)"></div>
      </template>

      <!-- 高亮 / 遮罩 -->
      <template v-else-if="el.type === 'highlight' || el.type === 'mask'">
        <div class="sc-block" :style="{ background: el.fill || (el.type === 'mask' ? '#0B1114' : '#FDE68A'), borderRadius: el.type === 'highlight' ? '0.5cqw' : 0 }"></div>
      </template>

      <!-- 图片 -->
      <template v-else-if="el.type === 'image'">
        <img v-if="elementSrc(el)" class="sc-img" :src="elementSrc(el)" :style="{ objectFit: el.fit || 'contain' }"
             alt="" draggable="false" />
        <div v-else class="sc-placeholder">
          <span>图片素材</span>
        </div>
      </template>

      <!-- 音频 / 视频 -->
      <template v-else-if="el.type === 'audio' || el.type === 'video'">
        <template v-if="interactive && elementSrc(el)">
          <video v-if="el.type === 'video'" :src="elementSrc(el)" controls playsinline preload="metadata"
                 @pointerdown.stop @click.stop></video>
          <audio v-else :src="elementSrc(el)" controls preload="metadata" @pointerdown.stop @click.stop></audio>
        </template>
        <div v-else class="sc-media-ph">
          <span class="sc-media-icon">▶</span>
          <span class="sc-media-label">{{ el.label || (el.type === 'audio' ? '音频' : '视频') }}</span>
        </div>
      </template>

      <!-- 互动测验 -->
      <template v-else-if="el.type === 'quiz'">
        <div class="sc-quiz" :style="{ fontSize: `${el.fontSize || 2.4}cqw` }">
          <div class="sc-quiz-q">{{ el.question || '课堂练习' }}</div>
          <div class="sc-quiz-opts">
            <button v-for="(opt, idx) in (el.options || [])" :key="idx" type="button"
                    class="sc-quiz-opt" :class="optionClass(el, idx)"
                    :disabled="!interactive || (quizResult(el) && !el.multiple)"
                    @pointerdown.stop @click.stop="answerQuiz(el, idx)">
              <span class="sc-quiz-letter">{{ letterOf(idx) }}</span>
              <span class="sc-quiz-text">{{ opt }}</span>
              <span v-if="showAnswerMark(el, idx)" class="sc-quiz-mark">✓</span>
            </button>
          </div>
          <div v-if="showFeedback(el)" class="sc-quiz-feedback" :class="{ ok: quizResult(el)?.correct }">
            <template v-if="interactive && quizResult(el)">
              {{ quizResult(el).correct ? '回答正确！' : `正确答案：${letterOf(el.answer)}` }}
            </template>
            <template v-else>答案：{{ letterOf(el.answer) }}</template>
            <span v-if="el.explain"> · {{ el.explain }}</span>
          </div>
        </div>
      </template>
    </div>
    <slot />
  </div>
</template>

<script setup>
import { computed, reactive } from 'vue'
import {
  elementOuterStyle, resolveElementSrc, textBoxStyle, textInnerStyle, shapeSvgPoints, shapeStrokeWidth, pageBackgroundStyle
} from '../courseware/scene'

const props = defineProps({
  scene: { type: Object, required: true },
  pageIndex: { type: Number, default: 0 },
  versionId: { type: [Number, String], default: null },
  playToken: { type: String, default: '' },
  mode: { type: String, default: 'edit' },
  interactive: { type: Boolean, default: false },
  selfAnswer: { type: Boolean, default: false },
  quizState: { type: Object, default: null }
})
const emit = defineEmits(['quiz-select'])

const localQuiz = reactive({})
const page = computed(() => props.scene?.pages?.[props.pageIndex] || null)
const orderedElements = computed(() => {
  const list = (page.value?.elements || []).filter((el) => el && el.visible !== false)
  return [...list].sort((a, b) => (a.z || 0) - (b.z || 0))
})
const ctx = computed(() => ({ versionId: props.versionId, playToken: props.playToken }))
const rootStyle = computed(() => {
  const bg = pageBackgroundStyle(page.value, props.pageIndex, ctx.value)
  return {
    aspectRatio: `${props.scene?.width || 1280} / ${props.scene?.height || 720}`,
    ...bg
  }
})

const outerStyle = (el) => {
  const style = elementOuterStyle(el)
  if (el.type === 'highlight' && (el.opacity ?? 1) >= 0.99) style.opacity = 0.38
  if (el.type === 'mask' && (el.opacity ?? 1) >= 0.99) style.opacity = 0.55
  return style
}

const elementSrc = (el) => resolveElementSrc(el, ctx.value)
const strokeWidth = (el) => shapeStrokeWidth(el)
const isRect = (el) => ['rect', 'roundRect', 'bubble'].includes(el.shape || 'rect')
const rectRadius = (el) => (el.shape === 'bubble' ? 14 : (el.shape === 'roundRect' ? Math.min(12, (el.radius || 8)) : 0))
const lineStyle = (el) => ({
  position: 'absolute', left: 0, top: '50%', width: '100%',
  height: `${Math.max(0.28, (el.strokeWidth || 2) * 0.085)}cqw`,
  marginTop: `${-Math.max(0.28, (el.strokeWidth || 2) * 0.085) / 2}cqw`,
  background: el.stroke || el.fill || '#1F2D27',
  borderRadius: '999px'
})

const letterOf = (idx) => String.fromCharCode(65 + Number(idx || 0))

const quizResult = (el) => {
  // 直接读取属性以触发 Vue 响应式追踪（hasOwnProperty 对新增 key 不触发依赖收集）
  const external = props.quizState ? props.quizState[el.id] : null
  return external || localQuiz[el.id] || null
}

const showAnswerMark = (el, idx) => {
  const qr = quizResult(el)
  if (qr) {
    if (qr.answered === false) return false
    return qr.selected?.includes(idx)
  }
  return props.mode !== 'play' && idx === el.answer
}

const optionClass = (el, idx) => {
  const qr = quizResult(el)
  if (qr) {
    const selected = qr.selected?.includes(idx)
    if (selected && qr.correct) return 'correct'
    if (selected && !qr.correct) return 'wrong'
    if (qr.revealAnswer && idx === el.answer) return 'correct ghost'
    return ''
  }
  if (props.mode !== 'play' && idx === el.answer) return 'correct static'
  return ''
}

const showFeedback = (el) => {
  const qr = quizResult(el)
  if (props.interactive) return !!qr
  return !!el.explain || el.answer !== undefined
}

const answerQuiz = (el, idx) => {
  if (!props.interactive) return
  const existing = quizResult(el)
  if (existing && !el.multiple) return
  let selected = [idx]
  if (el.multiple && existing) {
    selected = existing.selected.includes(idx)
      ? existing.selected.filter((i) => i !== idx)
      : [...existing.selected, idx].sort()
  }
  const correct = selected.length === 1 && selected[0] === el.answer
  if (props.selfAnswer) {
    localQuiz[el.id] = { selected, correct, answered: true, revealAnswer: true }
  }
  emit('quiz-select', el.id, idx, selected)
}
</script>

<style scoped>
.sc-page { position: relative; width: 100%; height: 100%; overflow: hidden; container-type: inline-size; user-select: none; line-height: 1.2; font-family: "Microsoft YaHei", "PingFang SC", "Noto Sans CJK SC", sans-serif; }
.sc-el { position: absolute; pointer-events: none; }
.sc-page.interactive .sc-quiz, .sc-page.interactive .sc-audio, .sc-page.interactive .sc-video { pointer-events: auto; }
.sc-svg { width: 100%; height: 100%; display: block; overflow: visible; }
.sc-text-box { width: 100%; height: 100%; }
.sc-line { pointer-events: none; }
.sc-block { width: 100%; height: 100%; }
.sc-img { width: 100%; height: 100%; display: block; pointer-events: none; }
.sc-placeholder { width: 100%; height: 100%; display: grid; place-items: center; background: rgba(226, 232, 240, .7); border: 1px dashed rgba(100, 116, 139, .55); border-radius: 0.6cqw; color: #64748B; font-size: 2cqw; }
.sc-media-ph { width: 100%; height: 100%; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 0.4cqw; background: rgba(16, 27, 34, .88); color: #E8EFEC; border-radius: 0.8cqw; font-size: 2cqw; overflow: hidden; }
.sc-media-icon { width: 3.6cqw; height: 3.6cqw; border-radius: 50%; display: grid; place-items: center; background: #5EEAD4; color: #0B1114; font-size: 1.8cqw; padding-left: 0.25cqw; }
.sc-media-label { max-width: 90%; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.sc-audio video, .sc-video video { width: 100%; height: 100%; object-fit: contain; background: #000; border-radius: 0.6cqw; display: block; }
.sc-audio audio { width: 100%; height: 100%; display: block; }
.sc-quiz { width: 100%; height: 100%; box-sizing: border-box; background: rgba(255, 255, 255, .96); border: 0.12cqw solid #CBD5E1; border-radius: 1.2cqw; padding: 1.6cqw 2cqw; display: flex; flex-direction: column; gap: 0.7cqw; overflow: hidden; color: #1F2D27; }
.sc-quiz-q { font-weight: 700; font-size: 1.06em; line-height: 1.35; }
.sc-quiz-opts { display: flex; flex-direction: column; gap: 0.5cqw; flex: 1; min-height: 0; }
.sc-quiz-opt { display: flex; align-items: center; gap: 0.7cqw; width: 100%; text-align: left; border: 0.1cqw solid #E2E8F0; background: #F8FAFC; color: #334155; border-radius: 0.65cqw; padding: 0.5cqw 0.8cqw; font-size: 0.8em; line-height: 1.3; cursor: default; font-family: inherit; pointer-events: none; }
.sc-page.interactive .sc-quiz-opt { cursor: pointer; pointer-events: auto; }
.sc-page.interactive .sc-quiz-opt:hover:not(:disabled) { border-color: #2C6E5A; background: #F0F7F4; }
.sc-quiz-opt:disabled { cursor: default; }
.sc-quiz-letter { flex: none; width: 1.7em; height: 1.7em; border-radius: 50%; display: grid; place-items: center; background: #E2E8F0; color: #475569; font-weight: 700; font-size: 0.86em; }
.sc-quiz-text { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.sc-quiz-mark { flex: none; color: #16A34A; font-weight: 700; }
.sc-quiz-opt.correct { background: #DCFCE7; border-color: #16A34A; color: #166534; }
.sc-quiz-opt.correct .sc-quiz-letter { background: #16A34A; color: #fff; }
.sc-quiz-opt.correct.ghost { background: #F0FDF4; }
.sc-quiz-opt.correct.static { background: #DCFCE7; }
.sc-quiz-opt.wrong { background: #FEE2E2; border-color: #DC2626; color: #991B1B; }
.sc-quiz-opt.wrong .sc-quiz-letter { background: #DC2626; color: #fff; }
.sc-quiz-feedback { font-size: 0.74em; line-height: 1.4; color: #64748B; padding-top: 0.2cqw; border-top: 0.08cqw dashed #E2E8F0; }
.sc-quiz-feedback.ok { color: #15803D; }
</style>
