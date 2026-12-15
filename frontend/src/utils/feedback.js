/**
 * 全局操作反馈：通过自定义事件把提示文字交给布局层统一展示。
 * 布局（PcLayout）监听 qm-notify，负责屏幕阅读器播报与可见 toast，
 * 页面里只要调用 notify / notifyError 即可，不依赖 alert。
 */
export function notify(text) {
  window.dispatchEvent(new CustomEvent('qm-notify', { detail: String(text || '') }))
}

/** 错误提示与普通提示走同一条通道，文字由调用方写好，避免重复前缀 */
export function notifyError(text) {
  notify(text)
}

/** 保证加载态至少可见 ms 毫秒，避免接口返回过快时「刷新中…」一闪而过 */
export function holdMin(startedAt, ms = 420) {
  const left = ms - (Date.now() - startedAt)
  return left > 0 ? new Promise((resolve) => setTimeout(resolve, left)) : Promise.resolve()
}
