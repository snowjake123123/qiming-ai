/**
 * 朗读播放：手机浏览器与微信内置浏览器大多没有 speechSynthesis，
 * 改用后端合成的 mp3（女生发音），通过 HTML5 audio 播放，任何手机浏览器都能出声。
 */
import { api } from '../api'

let player = null
let sequence = 0

const ensurePlayer = () => {
  if (!player) {
    player = new Audio()
    player.preload = 'auto'
  }
  return player
}

const isChinese = (text) => /[\u4e00-\u9fa5]/.test(text || '')

export const stopTts = () => {
  if (!player) return
  try {
    player.pause()
    player.currentTime = 0
  } catch (e) { /* ignore */ }
}

/** 兜底：个别浏览器自带朗读可用时直接读 */
const systemSpeak = (text) => {
  if (!('speechSynthesis' in window)) return false
  try {
    window.speechSynthesis.cancel()
    const utterance = new SpeechSynthesisUtterance(text)
    utterance.lang = isChinese(text) ? 'zh-CN' : 'en-US'
    utterance.rate = 0.9
    window.speechSynthesis.speak(utterance)
    return true
  } catch (e) {
    return false
  }
}

/**
 * 播放一段文字
 * @param {string} text 要朗读的内容
 * @param {{lang?: string, onError?: Function}} options lang 可传 zh / en，不传按内容自动判断
 */
export const playTts = (text, options = {}) => {
  const url = api.ttsUrl(text, options.lang)
  if (!url) return false
  const current = ++sequence
  const audio = ensurePlayer()
  const fail = () => {
    if (current !== sequence) return
    if (systemSpeak(String(text))) return
    if (options.onError) options.onError()
  }
  audio.pause()
  audio.onerror = fail
  audio.src = url
  try {
    const played = audio.play()
    if (played && typeof played.catch === 'function') played.catch(fail)
  } catch (e) {
    fail()
  }
  return true
}
