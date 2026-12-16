/**
 * 主题切换：calm（品牌蓝，默认）/ legacy（历史松绿·米色·朱砂）
 *
 * - 写在 <html data-theme> 上，global.css 与 calm.css 按属性生效
 * - localStorage 必做，跨页面与刷新保持；同浏览器多标签通过 storage 事件同步
 * - 当前仓库没有用户偏好接口，因此不落库；后续如增加用户设置接口，只需在 setTheme 里补一次保存
 */
export const THEME_KEY = 'qm_theme'
export const CALM = 'calm'
export const LEGACY = 'legacy'

export const THEMES = [
  {
    id: CALM,
    name: 'Calm 蓝',
    desc: '中性底 + 品牌蓝，主操作唯一，适合日常高频使用'
  },
  {
    id: LEGACY,
    name: '经典松绿',
    desc: '保留松绿侧栏、米色纸底与朱砂强调的历史视觉'
  }
]

export function normalizeTheme(theme) {
  return theme === LEGACY ? LEGACY : CALM
}

export function getStoredTheme() {
  try {
    return normalizeTheme(localStorage.getItem(THEME_KEY))
  } catch (e) {
    return CALM
  }
}

export function applyTheme(theme) {
  const next = normalizeTheme(theme)
  document.documentElement.setAttribute('data-theme', next)
  try {
    localStorage.setItem(THEME_KEY, next)
  } catch (e) {
    // 隐私模式下 localStorage 可能不可写，主题仍在当前页面生效
  }
  window.dispatchEvent(new CustomEvent('qm-theme-change', { detail: next }))
  return next
}

/** Canvas / ECharts 无法解析 CSS 变量，绘图前取一次计算值 */
export function cssColor(name, fallback = '#000000') {
  const value = getComputedStyle(document.documentElement).getPropertyValue(name).trim()
  return value || fallback
}

/** 应用启动前调用：先读本地偏好，避免首屏闪一下旧主题 */
export function initTheme() {
  return applyTheme(getStoredTheme())
}

/** 同浏览器多标签同步：一个标签切换后其他标签跟随 */
export function syncThemeAcrossTabs() {
  window.addEventListener('storage', (event) => {
    if (event.key === THEME_KEY) {
      const next = normalizeTheme(event.newValue)
      document.documentElement.setAttribute('data-theme', next)
      window.dispatchEvent(new CustomEvent('qm-theme-change', { detail: next }))
    }
  })
}
