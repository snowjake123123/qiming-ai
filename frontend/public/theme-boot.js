/* 启明AI 首屏主题脚本
 * 放在 public/ 下：构建时原样复制到 dist 根目录，路径固定为 {base}theme-boot.js，
 * 不参与打包也不带 hash，任何一版 index.html 都能稳定引用。
 *
 * 背景：站点 CSP 为 script-src 'self'，写在 index.html 里的内联脚本会被拦截，
 * 导致首帧先按 :root 默认主题渲染、应用挂载后才切换（弱网下能看到闪屏）。
 * 改为外部同源脚本后，主题在 CSS 生效前就写入 data-theme，既符合 CSP 也消除闪屏。
 */
(function () {
  'use strict'
  var theme = 'calm'
  try {
    theme = localStorage.getItem('qm_theme') === 'legacy' ? 'legacy' : 'calm'
  } catch (e) {
    theme = 'calm'
  }
  document.documentElement.setAttribute('data-theme', theme)
})()
