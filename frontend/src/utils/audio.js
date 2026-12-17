/**
 * 录音与格式转换：浏览器默认录 webm/mp4，语音识别要求 wav，
 * 统一在本地解码后重采样成 16k 单声道 16bit WAV，再上传。
 */
export const canRecord = () => Boolean(navigator.mediaDevices?.getUserMedia && window.MediaRecorder)
export const isWechatBrowser = () => /MicroMessenger/i.test(navigator.userAgent || '')

// 部分内置浏览器（微信 / QQ / 被禁权限的 WebView）既不弹授权也不 reject，getUserMedia 会一直挂起；
// 用超时兜底并把常见错误翻成可操作的中文提示，避免用户点录音按钮毫无反应。
const MIC_TIMEOUT_MS = 8000

const micErrorText = (error) => {
  const name = error?.name || ''
  if (isWechatBrowser()) {
    return '微信内置浏览器无法使用网页录音，请点右上角「…」选择「在浏览器打开」后再试'
  }
  if (name === 'TimeoutError') {
    return error?.message || '麦克风授权超时，请允许麦克风权限后重试，或用系统浏览器打开'
  }
  if (name === 'NotAllowedError' || name === 'SecurityError' || /permission|denied/i.test(error?.message || '')) {
    return '麦克风权限被拒绝：请在浏览器地址栏把麦克风设为允许后重试，或用系统浏览器打开'
  }
  if (name === 'NotFoundError' || name === 'DevicesNotFoundError') {
    return '没有检测到麦克风，请检查设备后重试'
  }
  if (name === 'NotReadableError' || name === 'TrackStartError') {
    return '麦克风被其他应用占用，请关闭后重试'
  }
  if (name === 'NotSupportedError') {
    return '当前浏览器不支持录音，请用系统浏览器打开'
  }
  return error?.message ? error.message : '无法访问麦克风，请允许麦克风权限后重试'
}

async function openMicrophone() {
  if (!canRecord()) {
    if (isWechatBrowser()) {
      throw new Error('微信内置浏览器不支持网页录音，请点右上角「…」选择「在浏览器打开」后再试')
    }
    if (!window.isSecureContext) {
      throw new Error('当前页面未使用 HTTPS，浏览器禁止访问麦克风，请用系统浏览器打开')
    }
    throw new Error('当前浏览器不支持录音，请用系统浏览器打开')
  }
  let timer = null
  let settled = false
  const request = async (constraints) => {
    const stream = await navigator.mediaDevices.getUserMedia(constraints)
    if (settled) {
      stream.getTracks().forEach((track) => track.stop())
      const error = new Error('麦克风授权超时')
      error.name = 'TimeoutError'
      throw error
    }
    return stream
  }
  const attempt = (async () => {
    try {
      return await request({ audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true } })
    } catch (error) {
      if (settled) throw error
      // 部分安卓浏览器不支持高级音频约束，退回最简约束再试一次
      if (['OverconstrainedError', 'NotSupportedError', 'TypeError'].includes(error?.name)) {
        return await request({ audio: true })
      }
      throw error
    }
  })()
  // 超时后 attempt 仍可能迟到 resolve / reject，这里兜底避免未捕获异常
  attempt.catch(() => {})
  const timeout = new Promise((_, reject) => {
    timer = setTimeout(() => {
      settled = true
      const error = new Error('麦克风授权超时，请允许麦克风权限后重试，或用系统浏览器打开')
      error.name = 'TimeoutError'
      reject(error)
    }, MIC_TIMEOUT_MS)
  })
  try {
    return await Promise.race([attempt, timeout])
  } catch (error) {
    settled = true
    throw new Error(micErrorText(error))
  } finally {
    if (timer) clearTimeout(timer)
  }
}

export async function startRecorder() {
  const stream = await openMicrophone()
  const release = () => stream.getTracks().forEach((track) => track.stop())
  try {
    const mimeType = ['audio/webm;codecs=opus', 'audio/webm', 'audio/mp4']
      .find((type) => window.MediaRecorder.isTypeSupported(type)) || ''
    const recorder = mimeType ? new window.MediaRecorder(stream, { mimeType }) : new window.MediaRecorder(stream)
    const chunks = []
    recorder.ondataavailable = (event) => {
      if (event.data && event.data.size) chunks.push(event.data)
    }
    recorder.start(200)
    return {
      stop() {
        return new Promise((resolve) => {
          const done = () => {
            release()
            resolve(new Blob(chunks, { type: recorder.mimeType || 'audio/webm' }))
          }
          if (recorder.state === 'inactive') {
            done()
            return
          }
          recorder.onstop = done
          recorder.stop()
        })
      },
      cancel() {
        try {
          if (recorder.state !== 'inactive') recorder.stop()
        } catch (e) { /* ignore */ }
        release()
      }
    }
  } catch (error) {
    release()
    const text = micErrorText(error)
    throw new Error(isWechatBrowser() || error?.name === 'NotSupportedError'
      ? text : '录音启动失败，请重试或用系统浏览器打开')
  }
}

export async function toWav(blob, targetRate = 16000) {
  const AudioCtx = window.AudioContext || window.webkitAudioContext
  const OfflineCtx = window.OfflineAudioContext || window.webkitOfflineAudioContext
  if (!AudioCtx || !OfflineCtx) {
    throw new Error('当前浏览器不支持音频处理，请用系统浏览器打开')
  }
  const ctx = new AudioCtx()
  try {
    const decoded = await ctx.decodeAudioData(await blob.arrayBuffer())
    const frames = Math.max(1, Math.ceil(decoded.duration * targetRate))
    const offline = new OfflineCtx(1, frames, targetRate)
    const source = offline.createBufferSource()
    source.buffer = decoded
    source.connect(offline.destination)
    source.start()
    const rendered = await offline.startRendering()
    const samples = rendered.getChannelData(0)
    const buffer = new ArrayBuffer(44 + samples.length * 2)
    const view = new DataView(buffer)
    const write = (offset, text) => {
      for (let i = 0; i < text.length; i += 1) view.setUint8(offset + i, text.charCodeAt(i))
    }
    write(0, 'RIFF')
    view.setUint32(4, 36 + samples.length * 2, true)
    write(8, 'WAVE')
    write(12, 'fmt ')
    view.setUint32(16, 16, true)
    view.setUint16(20, 1, true)
    view.setUint16(22, 1, true)
    view.setUint32(24, targetRate, true)
    view.setUint32(28, targetRate * 2, true)
    view.setUint16(32, 2, true)
    view.setUint16(34, 16, true)
    write(36, 'data')
    view.setUint32(40, samples.length * 2, true)
    let offset = 44
    for (let i = 0; i < samples.length; i += 1, offset += 2) {
      const sample = Math.max(-1, Math.min(1, samples[i]))
      view.setInt16(offset, sample < 0 ? sample * 0x8000 : sample * 0x7fff, true)
    }
    return new Blob([buffer], { type: 'audio/wav' })
  } finally {
    ctx.close().catch(() => {})
  }
}
