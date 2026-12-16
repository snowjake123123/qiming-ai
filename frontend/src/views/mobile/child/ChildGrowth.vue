<template>
  <div class="m-page">
    <button class="btn btn-sm btn-ghost" style="margin-top: 4px" @click="router.back()">返回</button>

    <div class="hero">
      <div class="hero-glow"></div>
      <div class="hero-top">
        <div>
          <div class="hero-label">成长雷达</div>
          <b class="hero-name">{{ child?.name || '孩子' }}</b>
        </div>
        <div class="hero-score">
          <b class="mono">{{ avg }}</b>
          <span>综合</span>
        </div>
      </div>

      <svg class="radar" viewBox="0 0 300 300" role="img" aria-label="六维成长雷达">
        <defs>
          <radialGradient id="radarBg" cx="50%" cy="50%" r="50%">
            <stop offset="0%" stop-color="var(--jade)" stop-opacity=".28" />
            <stop offset="70%" stop-color="var(--pine)" stop-opacity=".08" />
            <stop offset="100%" stop-color="var(--pine)" stop-opacity="0" />
          </radialGradient>
          <linearGradient id="radarFill" x1="0" y1="0" x2="1" y2="1">
            <stop offset="0%" stop-color="#F0B45A" stop-opacity=".75" />
            <stop offset="55%" stop-color="#7FC8A9" stop-opacity=".6" />
            <stop offset="100%" stop-color="var(--jade)" stop-opacity=".55" />
          </linearGradient>
          <filter id="radarGlow" x="-40%" y="-40%" width="180%" height="180%">
            <feGaussianBlur stdDeviation="3" result="blur" />
            <feMerge>
              <feMergeNode in="blur" />
              <feMergeNode in="SourceGraphic" />
            </feMerge>
          </filter>
        </defs>

        <circle cx="150" cy="150" r="112" fill="url(#radarBg)" />
        <polygon v-for="(ring, i) in rings" :key="'ring' + i" :points="ring" class="ring" />
        <line v-for="(p, i) in axisEnds" :key="'axis' + i" x1="150" y1="150" :x2="p[0]" :y2="p[1]" class="axis" />

        <polygon :points="dataPolygon" class="data-area" filter="url(#radarGlow)" />
        <polygon :points="dataPolygon" class="data-line" />
        <circle v-for="(p, i) in dataPoints" :key="'dot' + i" :cx="p[0]" :cy="p[1]" r="4" class="dot" />

        <g v-for="(label, i) in labels" :key="'label' + i">
          <text :x="label.x" :y="label.y" :text-anchor="label.anchor" class="axis-label">{{ label.name }}</text>
          <text :x="label.x" :y="label.y + 14" :text-anchor="label.anchor" class="axis-score">{{ label.score }}</text>
        </g>
      </svg>

      <div class="hero-foot">
        <span class="tag hero-tag">{{ growth.term || '本学期' }}</span>
        <span class="hero-tip">每次打卡点评与测评都会更新雷达</span>
      </div>
    </div>

    <div class="m-card spark-card">
      <div class="row">
        <b style="font-size: 14px">能力趋势</b>
        <span class="spacer"></span>
        <span class="small muted">{{ trend.length }} 次记录</span>
      </div>
      <svg v-if="trend.length >= 2" class="spark" viewBox="0 0 300 86" preserveAspectRatio="none">
        <defs>
          <linearGradient id="sparkFill" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stop-color="var(--jade)" stop-opacity=".32" />
            <stop offset="100%" stop-color="var(--jade)" stop-opacity="0" />
          </linearGradient>
        </defs>
        <path :d="sparkArea" fill="url(#sparkFill)" />
        <path :d="sparkLine" fill="none" stroke="var(--pine)" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" />
        <circle v-for="(p, i) in sparkPoints" :key="'sp' + i" :cx="p[0]" :cy="p[1]" r="3" fill="var(--cinnabar)" />
      </svg>
      <div v-else class="small muted" style="margin-top: 8px">再完成一次打卡或测评，就能看到趋势变化</div>
      <div v-if="trend.length" class="trend-list">
        <div v-for="point in trend" :key="point.date" class="trend-item">
          <span class="small muted">{{ point.date.slice(5) }}</span>
          <div class="trend-bar"><i :style="{ width: point.score + '%' }"></i></div>
          <b class="mono small">{{ point.score }}</b>
        </div>
      </div>
    </div>

    <div class="m-sec">六维明细</div>
    <div class="m-list" style="gap: 9px">
      <div v-for="item in dims" :key="item.dimension" class="dim-row">
        <div class="dim-head">
          <span>{{ item.label }}</span>
          <b class="mono">{{ item.score }}</b>
        </div>
        <div class="bar"><i :style="{ width: Math.min(100, item.score) + '%' }"></i></div>
      </div>
      <div v-if="!dims.some((i) => i.score > 0)" class="empty">
        <b>还没有成长数据</b>完成测评或打卡点评后会自动更新
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../../api'
import Toast from '../../../components/Toast.vue'

const router = useRouter()
const growth = ref({})
const child = ref(null)
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const dims = computed(() => growth.value.radar || [])
const trend = computed(() => (growth.value.trend || []).slice(-8))
const avg = computed(() => {
  const scored = dims.value.filter((d) => d.score > 0)
  if (!scored.length) return '--'
  return Math.round(scored.reduce((sum, d) => sum + d.score, 0) / scored.length)
})

const center = 150
const radius = 100
const angleOf = (index) => -Math.PI / 2 + (index * 2 * Math.PI) / Math.max(1, dims.value.length)

const pointAt = (index, scale) => {
  const angle = angleOf(index)
  return [center + radius * scale * Math.cos(angle), center + radius * scale * Math.sin(angle)]
}

const toPolygon = (points) => points.map((p) => p.map((n) => n.toFixed(1)).join(',')).join(' ')

const rings = computed(() => [0.25, 0.5, 0.75, 1].map((scale) =>
  toPolygon(dims.value.map((_, index) => pointAt(index, scale)))))

const axisEnds = computed(() => dims.value.map((_, index) => pointAt(index, 1)))

const dataPoints = computed(() => dims.value.map((item, index) => pointAt(index, Math.min(100, item.score || 0) / 100)))
const dataPolygon = computed(() => toPolygon(dataPoints.value.length ? dataPoints.value : [pointAt(0, 0)]))

const labels = computed(() => dims.value.map((item, index) => {
  const [x, y] = pointAt(index, 1.28)
  let anchor = 'middle'
  if (x > center + 8) anchor = 'start'
  else if (x < center - 8) anchor = 'end'
  return { name: item.label, score: item.score, x, y, anchor }
}))

const sparkPoints = computed(() => {
  const data = trend.value
  if (data.length < 2) return []
  const scores = data.map((p) => p.score)
  const max = Math.max(...scores, 100)
  const min = Math.min(...scores, 0)
  const span = max - min || 1
  return data.map((point, index) => {
    const x = 12 + (index * 276) / (data.length - 1)
    const y = 74 - ((point.score - min) / span) * 58
    return [x, y]
  })
})

const sparkLine = computed(() => sparkPoints.value.map((p, i) =>
  `${i === 0 ? 'M' : 'L'}${p[0].toFixed(1)},${p[1].toFixed(1)}`).join(' '))

const sparkArea = computed(() => {
  if (sparkPoints.value.length < 2) return ''
  const points = sparkPoints.value
  return `${sparkLine.value} L${points[points.length - 1][0].toFixed(1)},86 L${points[0][0].toFixed(1)},86 Z`
})

onMounted(async () => {
  try {
    const [growthData, childData] = await Promise.all([api.parentGrowth(), api.parentChild()])
    growth.value = growthData
    child.value = childData
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
.hero { position: relative; overflow: hidden; margin-top: 10px; border-radius: 18px; padding: 18px 16px 14px; background: linear-gradient(150deg, #143F38, var(--pine) 55%, #1F6355); color: var(--on-dark); box-shadow: 0 14px 30px rgba(20, 63, 56, .22); }
.hero-glow { position: absolute; width: 220px; height: 220px; right: -70px; top: -70px; border-radius: 50%; background: radial-gradient(circle, rgba(240,180,90,.35), rgba(240,180,90,0) 70%); pointer-events: none; }
.hero-top { display: flex; align-items: flex-start; justify-content: space-between; position: relative; z-index: 1; }
.hero-label { font-size: 10.5px; letter-spacing: 2px; opacity: .62; }
.hero-name { display: block; font-family: var(--kai); font-size: 21px; letter-spacing: 1px; margin-top: 2px; }
.hero-score { text-align: right; }
.hero-score b { display: block; font-size: 40px; line-height: 1; color: #F0B45A; text-shadow: 0 0 18px rgba(240,180,90,.4); }
.hero-score span { font-size: 10px; opacity: .6; letter-spacing: 1px; }
.radar { width: 100%; height: auto; margin-top: 2px; position: relative; z-index: 1; }
.ring { fill: none; stroke: rgba(244, 241, 230, .16); stroke-width: 1; }
.axis { stroke: rgba(244, 241, 230, .12); stroke-width: 1; }
.data-area { fill: url(#radarFill); animation: radarGrow .75s cubic-bezier(.2, .8, .3, 1); transform-origin: 150px 150px; }
.data-line { fill: none; stroke: #F6D9A0; stroke-width: 1.6; opacity: .9; animation: radarGrow .75s cubic-bezier(.2, .8, .3, 1); transform-origin: 150px 150px; }
.dot { fill: #F6D9A0; stroke: var(--pine); stroke-width: 1.4; animation: dotPulse 2.4s infinite ease-in-out; }
@keyframes radarGrow { from { transform: scale(.18); opacity: .1; } to { transform: scale(1); opacity: 1; } }
@keyframes dotPulse { 0%, 100% { opacity: .85; } 50% { opacity: 1; } }
.axis-label { fill: rgba(244, 241, 230, .82); font-size: 11px; font-family: var(--sans); }
.axis-score { fill: #F0B45A; font-size: 12px; font-family: var(--num); }
.hero-foot { display: flex; align-items: center; gap: 8px; margin-top: 2px; position: relative; z-index: 1; }
.hero-tag { background: rgba(244,241,230,.14); color: #F6D9A0; border: 1px solid rgba(240,180,90,.35); }
.hero-tip { font-size: 10px; opacity: .55; }
.spark-card { margin-top: 12px; }
.spark { width: 100%; height: 86px; margin-top: 8px; }
.trend-list { display: flex; flex-direction: column; gap: 6px; margin-top: 8px; }
.trend-item { display: flex; align-items: center; gap: 8px; }
.trend-item > span { width: 42px; flex: none; }
.trend-bar { flex: 1; height: 6px; border-radius: 999px; background: var(--line); overflow: hidden; }
.trend-bar i { display: block; height: 100%; border-radius: 999px; background: linear-gradient(90deg, #7FC8A9, var(--pine)); }
.dim-row { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 10px 13px; }
.dim-head { display: flex; align-items: center; justify-content: space-between; font-size: 12.5px; color: var(--ink-2); }
.dim-head b { color: var(--pine-deep); font-size: 14px; }
.bar { height: 7px; border-radius: 999px; background: var(--line); margin-top: 7px; overflow: hidden; }
.bar i { display: block; height: 100%; border-radius: 999px; background: linear-gradient(90deg, var(--jade), var(--pine)); }
</style>
