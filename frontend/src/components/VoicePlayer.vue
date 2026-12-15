<template>
  <div class="voice-player" role="group" :aria-label="ariaLabel">
    <!-- 浏览器能直接播的格式（mp3 / m4a / wav 等）：交给原生控件 -->
    <template v-if="mode === 'native'">
      <audio ref="audioEl" class="vp-native" :src="src" controls preload="metadata"
             :aria-label="ariaLabel"
             @loadedmetadata="onNativeMeta" @timeupdate="onNativeTime"
             @play="state = 'playing'" @pause="onNativePause" @ended="onNativeEnded"
             @error="onNativeError"></audio>
      <span class="vp-meta">
        {{ duration ? clock(duration) : '时长未知' }} · {{ stateText }}
      </span>
    </template>

    <!-- 微信客服语音是 AMR，浏览器解不了，用 benz-amr-recorder 解码后播放 -->
    <template v-else-if="mode === 'amr'">
      <button type="button" class="vp-btn" :disabled="state === 'loading'"
              :aria-label="`${ariaLabel}，${stateText}`" @click="toggle">
        <span class="vp-dot" aria-hidden="true">{{ state === 'playing' ? '❚❚' : '▶' }}</span>
        <b class="vp-text">{{ stateText }}</b>
        <span class="vp-meta">{{ clock(current) }} / {{ duration ? clock(duration) : '--:--' }}</span>
      </button>
      <div class="vp-track" role="progressbar" aria-label="语音播放进度"
           aria-valuemin="0" aria-valuemax="100" :aria-valuenow="Math.round(percent)">
        <i :style="{ width: percent + '%' }"></i>
      </div>
      <a v-if="downloadUrl" class="vp-download" :href="downloadUrl" :download="downloadName">
        下载语音
      </a>
    </template>

    <!-- 解码 / 播放都不行：给出可读提示与下载入口，不静默 -->
    <span v-else class="vp-fallback">
      <span class="vp-warn">{{ errorText }}</span>
      <a v-if="downloadUrl" class="vp-download" :href="downloadUrl" :download="downloadName"
         :aria-label="`下载语音 ${downloadName}`">下载语音</a>
    </span>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'

const props = defineProps({
  // 语音地址（已带登录 token 的 GET 地址）
  src: { type: String, default: '' },
  // 判断实际格式用：优先文件名（如 xxx.amr），其次落盘路径
  name: { type: String, default: '' },
  ariaLabel: { type: String, default: '播放语音消息' }
})

// 浏览器原生音频能直接播放的容器格式
const NATIVE_EXTS = ['mp3', 'm4a', 'mp4', 'wav', 'ogg', 'oga', 'webm', 'aac', 'mp2']
// 微信语音格式：AMR 用 benz-amr-recorder 解码，SILK 暂无可离线打包的解码方案
const AMR_EXTS = ['amr', 'awb']

const mode = ref('native')
const state = ref('idle')
const errorText = ref('')
const duration = ref(0)
const current = ref(0)
const audioEl = ref(null)
const triedAmr = ref(false)
let amr = null
let ticker = null

const ext = computed(() => {
  const source = `${props.name || ''} ${(props.src || '').split('?')[0]}`.toLowerCase()
  const match = source.match(/\.([a-z0-9]{1,5})(?=$|[^a-z0-9])/)
  return match ? match[1] : ''
})

const downloadUrl = computed(() => {
  if (!props.src) return ''
  return `${props.src}${props.src.includes('?') ? '&' : '?'}download=1`
})

const downloadName = computed(() => {
  const base = (props.name || '').split('?')[0].split('/').pop()
  return base || `voice.${ext.value || 'amr'}`
})

const stateText = computed(() => {
  if (state.value === 'loading') return '解码中…'
  if (state.value === 'playing') return '播放中'
  if (state.value === 'paused') return '已暂停'
  return '播放语音'
})

const percent = computed(() => {
  if (!duration.value) return 0
  return Math.min(100, Math.max(0, (current.value / duration.value) * 100))
})

const clock = (value) => {
  const seconds = Math.max(0, Math.round(Number(value) || 0))
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`
}

const fail = (text) => {
  stopTicker()
  errorText.value = text
  mode.value = 'fallback'
}

const reset = () => {
  stopTicker()
  if (amr) {
    try {
      amr.stop()
      amr.destroy()
    } catch (e) { /* 已经释放过就忽略 */ }
    amr = null
  }
  state.value = 'idle'
  duration.value = 0
  current.value = 0
  errorText.value = ''
  triedAmr.value = false
  if (!props.src) {
    fail('这条语音没有可用的文件地址，请让对方重新发送')
    return
  }
  mode.value = AMR_EXTS.includes(ext.value) ? 'amr' : 'native'
}

const stopTicker = () => {
  if (ticker) {
    clearInterval(ticker)
    ticker = null
  }
}

const startTicker = () => {
  stopTicker()
  ticker = setInterval(() => {
    if (amr) current.value = amr.getCurrentPosition() || 0
  }, 200)
}

const onNativeMeta = () => {
  duration.value = audioEl.value?.duration || 0
}

const onNativeTime = () => {
  current.value = audioEl.value?.currentTime || 0
}

const onNativePause = () => {
  if (state.value !== 'idle') state.value = 'paused'
}

const onNativeEnded = () => {
  state.value = 'idle'
  current.value = 0
}

const onNativeError = () => {
  // 格式未知（比如没扩展名的 AMR）：先试一次解码再降级
  if (!triedAmr.value && !NATIVE_EXTS.includes(ext.value)) {
    triedAmr.value = true
    mode.value = 'amr'
    return
  }
  fail(`当前浏览器无法播放这条语音${ext.value ? '（' + ext.value.toUpperCase() + ' 格式）' : ''}，可下载后播放`)
}

const ensureAmr = async () => {
  if (amr) return amr
  // 按需加载解码器，避免打进首屏包
  const mod = await import('benz-amr-recorder')
  const BenzAMRRecorder = mod.default || mod
  if (BenzAMRRecorder.isPlaySupported && !BenzAMRRecorder.isPlaySupported()) {
    throw new Error('当前浏览器不支持 Web Audio 播放')
  }
  const instance = new BenzAMRRecorder()
  // 解码依赖 AudioContext 与音频数据下载：个别浏览器（无音频设备、被自动播放策略阻塞）会一直挂起，
  // 这里加超时，超时后降级为「下载语音」，避免按钮永久停在「解码中…」无法重试
  await Promise.race([
    instance.initWithUrl(props.src),
    new Promise((_, reject) => setTimeout(() => reject(new Error('decode-timeout')), 6000))
  ])
  instance.onPlay(() => { state.value = 'playing'; startTicker() })
  instance.onResume(() => { state.value = 'playing'; startTicker() })
  instance.onPause(() => { state.value = 'paused'; stopTicker() })
  instance.onEnded(() => {
    state.value = 'idle'
    current.value = duration.value
    stopTicker()
  })
  instance.onStop(() => {
    state.value = 'idle'
    stopTicker()
  })
  duration.value = instance.getDuration() || 0
  amr = instance
  return instance
}

const toggle = async () => {
  if (state.value === 'loading') return
  if (state.value === 'playing') {
    amr?.pause()
    state.value = 'paused'
    stopTicker()
    return
  }
  if (state.value === 'paused' && amr) {
    amr.resume()
    state.value = 'playing'
    startTicker()
    return
  }
  state.value = 'loading'
  try {
    const instance = await ensureAmr()
    instance.playOrResume()
    state.value = 'playing'
    startTicker()
  } catch (e) {
    state.value = 'idle'
    fail(`这条语音无法播放${ext.value ? '（' + ext.value.toUpperCase() + ' 格式）' : ''}，可尝试下载，或请家长重新发送`)
  }
}

watch([() => props.src, () => props.name], reset, { immediate: true })

onBeforeUnmount(() => {
  stopTicker()
  if (amr) {
    try {
      amr.stop()
      amr.destroy()
    } catch (e) { /* 忽略释放异常 */ }
    amr = null
  }
})
</script>

<style scoped>
.voice-player {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 172px;
  max-width: 240px;
  color: var(--ink);
}
.vp-native { width: 100%; height: 34px; }
.vp-btn {
  display: flex;
  align-items: center;
  gap: 7px;
  width: 100%;
  padding: 5px 9px;
  border: 1px solid var(--line);
  border-radius: 8px;
  background: var(--card);
  color: var(--pine);
  font: inherit;
  cursor: pointer;
  text-align: left;
}
.vp-btn:disabled { cursor: progress; opacity: .65; }
.vp-dot {
  width: 20px;
  height: 20px;
  flex: none;
  display: grid;
  place-items: center;
  border-radius: 50%;
  background: var(--pine-soft);
  font-size: 9.5px;
  letter-spacing: 0;
}
.vp-text { font-size: 12.5px; font-weight: 600; }
.vp-meta {
  font-size: 11.5px;
  color: var(--ink-3);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  margin-left: auto;
}
.vp-track { height: 3px; border-radius: 2px; background: var(--line); overflow: hidden; }
.vp-track i { display: block; height: 100%; background: var(--pine); transition: width .2s linear; }
.vp-fallback {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  line-height: 1.5;
}
.vp-warn { color: var(--cinnabar); }
.vp-download {
  flex: none;
  padding: 2px 8px;
  border: 1px solid var(--line-2);
  border-radius: 6px;
  background: var(--card);
  color: var(--pine);
  font-size: 11.5px;
  text-decoration: none;
}
.vp-download:hover { border-color: var(--pine); }
</style>
