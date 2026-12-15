import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import router, { isChunkLoadError, showChunkLoadErrorOverlay } from './router'
import './styles/global.css'

// 全局兜底：并非所有懒加载失败都会经过 router.onError（例如非路由触发的动态 import、
// 组件内部手动 import()）。这类 Promise 无人 catch 时会静默白屏，
// 这里捕获后复用路由层同一个提示组件，判定关键词与防重复逻辑完全一致。
window.addEventListener('unhandledrejection', (event) => {
  if (isChunkLoadError(event?.reason)) {
    showChunkLoadErrorOverlay()
  }
})

// script / link 资源加载失败也走同一个刷新提示，不再只覆盖路由级懒加载
window.addEventListener('error', (event) => {
  const target = event?.target
  if (target && ['SCRIPT', 'LINK'].includes(target.tagName)) {
    showChunkLoadErrorOverlay()
  }
}, true)

const app = createApp(App).use(createPinia()).use(router)

try {
  app.mount('#app')
  // 首屏挂载成功：告知 public/boot-guard.js 不必再兜底提示。
  // 置位供其轮询读取；同时派发事件，让已经弹出的提示能立刻消失，不必等下一轮 500ms 轮询
  window.__QM_APP_READY__ = true
  window.dispatchEvent(new Event('qm-app-ready'))
} catch (error) {
  console.error(error)
  if (isChunkLoadError(error)) {
    showChunkLoadErrorOverlay()
  } else if (typeof window.__qmShowBootError === 'function') {
    // 入口脚本能执行但应用挂载失败（非 chunk 错误），复用早于应用加载的 boot-guard 提示
    window.__qmShowBootError()
  }
}
