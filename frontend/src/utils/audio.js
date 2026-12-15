/**
 * 录音与格式转换：浏览器默认录 webm/mp4，语音识别要求 wav，
 * 统一在本地解码后重采样成 16k 单声道 16bit WAV，再上传。
 */
export const canRecord = () => Boolean(navigator.mediaDevices?.getUserMedia && window.MediaRecorder)

export async function startRecorder() {
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true }
  })
  const mimeType = ['audio/webm;codecs=opus', 'audio/webm', 'audio/mp4']
    .find((type) => window.MediaRecorder.isTypeSupported(type)) || ''
  const recorder = mimeType ? new MediaRecorder(stream, { mimeType }) : new MediaRecorder(stream)
  const chunks = []
  recorder.ondataavailable = (event) => {
    if (event.data && event.data.size) chunks.push(event.data)
  }
  recorder.start(200)
  const release = () => stream.getTracks().forEach((track) => track.stop())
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
