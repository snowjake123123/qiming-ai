/* 启明AI 启动兜底脚本
 * 放在 public/ 下：构建时被原样复制到 dist 根目录，路径固定为 {base}boot-guard.js，
 * 不参与打包也不带 hash，因此任何一版 index.html 都能稳定引用到它。
 *
 * 解决场景：发版后旧标签页里的 index.html 引用的入口 chunk（assets/index-xxx.js）已被删除，
 * 服务器对缺失静态资源回退返回 index.html，浏览器按 JS 解析失败 → 入口脚本从未执行，
 * 写在 main.js / router 里的兜底逻辑同样不会执行 → 整页白屏且没有任何提示。
 * 本文件由 index.html 在入口 module 脚本之前加载，不依赖任何打包产物，负责最后一道提示。
 *
 * 提示策略：
 * 1) 明确的失败证据（脚本/样式加载失败、断网）立即提示「系统已更新或网络异常」；
 * 2) 无任何失败证据时只在宽限期（默认 12 秒）后提示「页面加载较慢」，弱网下不误报；
 * 3) 遮罩出现后持续轮询 / 监听就绪事件，应用一旦挂载成功立刻自动移除提示。
 *
 * 约束：不使用任何现代语法糖之外的运行时依赖，也不依赖项目 CSS（全局样式表可能同样 404）。
 */
(function () {
  'use strict'

  // 启动时刻：计算剩余宽限期时用，保证宽限期从脚本执行开始算，而不是从定时器注册开始算
  var bootAt = Date.now()
  // 默认宽限期放宽到 12 秒：弱网/低端机首屏加载 6 秒内挂不出来是常态，过早提示反而误导
  var DEFAULT_BOOT_TIMEOUT_MS = 12000
  var READY_FLAG = '__QM_APP_READY__'
  var READY_EVENT = 'qm-app-ready'
  var OVERLAY_ID = 'qm-boot-error-overlay'
  // 遮罩出现后的就绪检查间隔
  var POLL_INTERVAL_MS = 500
  var TEXT_ERROR = '系统已更新或网络异常，请刷新页面'
  var TEXT_SLOW = '页面加载较慢，可稍候或刷新'

  var dismissed = false // 用户点了「继续等待」，本次页面生命周期内不再自动弹出
  var overlayNode = null
  var graceTimer = null
  var pollTimer = null

  // 应用已正常挂载则不再提示（main.js 在 mount 成功后置位）
  var isReady = function () {
    return window[READY_FLAG] === true
  }

  // 宽限期：支持 window.__QM_BOOT_TIMEOUT__（毫秒）覆盖，便于弱网调试或自动化用例缩短等待
  var resolveTimeoutMs = function () {
    var custom = Number(window.__QM_BOOT_TIMEOUT__)
    return custom > 0 && isFinite(custom) ? custom : DEFAULT_BOOT_TIMEOUT_MS
  }

  // 统一创建节点：样式全部内联，避免依赖外部样式表
  var el = function (tag, css, text) {
    var node = document.createElement(tag)
    if (css) node.style.cssText = css
    if (text) node.textContent = text
    return node
  }

  // 遮罩被移除或用户主动关闭后，定时器必须一起清掉，否则会持续空转
  var stopTimers = function () {
    if (graceTimer) {
      clearTimeout(graceTimer)
      graceTimer = null
    }
    if (pollTimer) {
      clearInterval(pollTimer)
      pollTimer = null
    }
  }

  // 移除遮罩：应用稍后挂载成功时调用，避免提示继续挡住已经可用的页面
  var hideOverlay = function () {
    if (overlayNode && overlayNode.parentNode) overlayNode.parentNode.removeChild(overlayNode)
    overlayNode = null
    stopTimers()
  }

  // 遮罩出现后每 500ms 检查一次就绪标记：入口脚本只是慢（而非失败）时，恢复后能自动消失
  var startPolling = function () {
    if (pollTimer) return
    pollTimer = setInterval(function () {
      if (isReady()) hideOverlay()
    }, POLL_INTERVAL_MS)
  }

  // 渲染全屏提示；幂等，重复调用只渲染一次
  // reason 为 'timeout' 表示无失败证据、仅超时；其余（'error'）视为明确的加载失败
  var showBootError = function (reason) {
    if (dismissed || isReady()) return
    // 脚本在 body 内加载，理论上 body 一定存在；兜底等 DOM 就绪后再试
    if (!document.body) {
      document.addEventListener('DOMContentLoaded', function () {
        showBootError(reason)
      })
      return
    }
    if (document.getElementById(OVERLAY_ID)) {
      startPolling()
      return
    }

    var overlay = el(
      'div',
      'position:fixed;top:0;right:0;bottom:0;left:0;z-index:2147483000;display:flex;align-items:center;' +
        'justify-content:center;padding:24px;background:#F5F2E9;color:#232A23;' +
        'font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;'
    )
    overlay.id = OVERLAY_ID
    overlay.setAttribute('role', 'alert')
    overlay.setAttribute('aria-live', 'assertive')

    var card = el(
      'div',
      'width:100%;max-width:380px;padding:32px 24px;text-align:center;background:#FFFDF7;' +
        'border:1px solid #E2DCCB;border-radius:12px;box-shadow:0 12px 28px -22px rgba(23,82,74,.6);'
    )

    // 两种文案区分开：只有真正怀疑版本失效/断网才说「系统已更新」，单纯慢不说版本问题
    var text = el(
      'p',
      'margin:0 0 20px;font-size:16px;line-height:1.6;font-weight:600;color:#232A23;',
      reason === 'timeout' ? TEXT_SLOW : TEXT_ERROR
    )

    var actions = el('div', 'display:flex;gap:12px;justify-content:center;')

    // 继续等待：只关提示不刷新，弱网用户可留在原页面等首屏自己加载完（挂载成功即视为正常）
    var waitButton = el(
      'button',
      'cursor:pointer;height:38px;padding:0 20px;border:1px solid #C9C2AE;border-radius:8px;' +
        'background:transparent;color:#17524A;font-size:14px;font-family:inherit;line-height:36px;',
      '继续等待'
    )
    waitButton.type = 'button'
    waitButton.addEventListener('click', function () {
      dismissed = true
      hideOverlay()
    })

    var button = el(
      'button',
      'cursor:pointer;height:38px;padding:0 24px;border:none;border-radius:8px;background:#17524A;' +
        'color:#fff;font-size:14px;font-family:inherit;line-height:38px;',
      '刷新页面'
    )
    button.type = 'button'
    button.addEventListener('click', function () {
      // 先移除提示，避免刷新被浏览器拦截（如未保存的表单）时残留在页面上
      if (overlay.parentNode) overlay.parentNode.removeChild(overlay)
      window.location.reload()
    })

    actions.appendChild(waitButton)
    actions.appendChild(button)
    card.appendChild(text)
    card.appendChild(actions)
    overlay.appendChild(card)
    document.body.appendChild(overlay)
    overlayNode = overlay

    // 遮罩期间保持轮询：应用随后挂载成功时自动隐藏
    startPolling()
  }

  // 应用挂载成功后 main.js 会派发该事件，收到即立刻隐藏，不必等下一轮轮询
  window.addEventListener(READY_EVENT, function () {
    hideOverlay()
  })

  // 脚本/样式等子资源加载失败：资源错误不冒泡，但可以在捕获阶段于 window 上拿到，
  // 此时入口脚本已经不可能是完整的，属于明确的失败证据，不必等宽限期结束，直接提示
  window.addEventListener(
    'error',
    function (event) {
      var target = event && event.target
      // 运行时报错的 error 事件没有 target（或 target 为 window），交给下面的 rejection 与超时处理
      if (!target || target === window) return
      var tag = target.tagName
      // 只关心脚本、样式表与 modulepreload：favicon 等可选资源失败不应触发整屏提示。
      // Vite 5 的 <link rel="modulepreload"> 失败不会走 dynamic import，必须在这里一起判断
      var isStyle = tag === 'LINK' && target.rel === 'stylesheet'
      var isPreload = tag === 'LINK' && target.rel === 'modulepreload'
      if (tag === 'SCRIPT' || isStyle || isPreload) showBootError('error')
    },
    true
  )

  // Vite 在 modulepreload 资源加载失败时派发 vite:preloadError，默认只会 console.error，
  // 旧版本标签页遇到新版资源被删时会静默白屏，这里与上面的资源错误同口径提示
  window.addEventListener('vite:preloadError', function () {
    showBootError('error')
  })

  // 动态 import / 模块脚本加载失败会以 unhandledrejection 形式出现，
  // 关键词与应用内 router 的判定保持一致，避免把普通业务异常误判为白屏
  var CHUNK_ERROR_PATTERN =
    /Failed to fetch dynamically imported module|Importing a module script failed|Loading chunk|dynamically imported module|Failed to load module script/i

  window.addEventListener('unhandledrejection', function (event) {
    var reason = event && event.reason
    var detail = typeof reason === 'string' ? reason : String((reason && (reason.message || reason.name)) || '')
    if (CHUNK_ERROR_PATTERN.test(detail)) showBootError('error')
  })

  // 明确断网：同样属于失败证据，提前给出可操作提示，而不是让用户对着白屏等宽限期结束
  window.addEventListener('offline', function () {
    if (isReady()) return
    showBootError('error')
  })

  // 最终判定：宽限期结束后仍未置位 READY，说明首屏没有挂载出来（含入口脚本 404 的静默情况）。
  // 有线时区分两种文案：断网走「网络异常」，否则只说「加载较慢」，不误报系统已更新
  graceTimer = setTimeout(function () {
    graceTimer = null
    if (isReady()) return
    showBootError(navigator.onLine === false ? 'error' : 'timeout')
  }, Math.max(0, resolveTimeoutMs() - (Date.now() - bootAt)))

  // 供 main.js 在挂载失败时主动调用（此时入口脚本能执行，但应用不可用）
  window.__qmShowBootError = function () {
    showBootError('error')
  }
})()
