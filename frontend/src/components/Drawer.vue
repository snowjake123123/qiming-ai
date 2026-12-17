<template>
  <Teleport to="body">
    <div v-if="open" :class="mobile ? 'sheet-mask' : 'drawer-mask'" :style="{ zIndex }" @click.self="close">
      <div
        ref="panelRef"
        :class="mobile ? 'sheet' : 'drawer'"
        :style="mobile ? {} : { width: width }"
        role="dialog"
        aria-modal="true"
        :aria-labelledby="titleId"
        tabindex="-1"
      >
        <div class="sheet-grip" v-if="mobile"></div>
        <div class="row" style="margin-bottom: 14px">
          <h3 :id="titleId" style="font-size: 17px; color: var(--pine-deep)">{{ title }}</h3>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost drawer-close" aria-label="关闭弹窗" title="关闭弹窗" @click="close"><Icon name="close" :size="16" /></button>
        </div>
        <slot />
      </div>
    </div>
  </Teleport>
</template>

<script>
// 模块级：记录已打开的抽屉顺序。抽屉可以嵌套（如线索详情里再开沟通记录），
// 只有最上层的那个响应键盘，避免多层同时抢焦点或一起被 Esc 关掉
const openStack = []
</script>

<script setup>
import { nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from 'vue'
import Icon from './Icon.vue'

const props = defineProps({
  open: { type: Boolean, default: false },
  title: { type: String, default: '' },
  width: { type: String, default: '560px' },
  mobile: { type: Boolean, default: false }
})
const emit = defineEmits(['close'])

const panelRef = ref(null)
// 弹层层级按打开顺序递增：后打开的子弹层（重签 / 作废 / 代签登记）必须盖住外层详情抽屉，
// 否则 Teleport 到 body 的顺序固定，同 z-index 时外层抽屉会画在上层
const zIndex = ref(1000)
// 弹层标题的唯一 id：同一页面可能同时存在多个抽屉，用 useId 保证不冲突
const titleId = `drawer-title-${useId()}`
// 打开前的触发元素，关闭后把焦点还回去
let lastActive = null
// 本实例在打开栈里的标识
const token = Symbol('drawer')

// 弹层内可聚焦控件：跳过禁用与不可见的元素
const FOCUSABLE = 'input:not([disabled]), select:not([disabled]), textarea:not([disabled]), button:not([disabled]), a[href], [tabindex]:not([tabindex="-1"])'
// 表单类控件：打开抽屉时优先把焦点放在它们上面，而不是右上角关闭按钮
const FORM_CONTROL = 'input:not([disabled]), select:not([disabled]), textarea:not([disabled])'
const isVisible = (el) => el.getClientRects().length > 0
const focusables = () => {
  if (!panelRef.value) return []
  return Array.from(panelRef.value.querySelectorAll(FOCUSABLE)).filter(isVisible)
}
// 初始焦点：第一个可见的 input/select/textarea 优先，没有表单控件才退回第一个可聚焦按钮
const initialFocus = () => {
  if (!panelRef.value) return null
  const control = Array.from(panelRef.value.querySelectorAll(FORM_CONTROL)).find(isVisible)
  if (control) return control
  return focusables()[0] || null
}

const close = () => emit('close')

// 打开时记录触发元素并把焦点移入弹层；关闭时（Esc / 遮罩 / 关闭按钮）还原焦点
watch(() => props.open, async (open) => {
  if (open) {
    lastActive = document.activeElement
    openStack.push(token)
    zIndex.value = 1000 + openStack.length * 10
    await nextTick()
    const first = initialFocus()
    // 没有可聚焦控件时聚焦弹层容器（容器带 tabindex="-1"），保证键盘能进入弹层
    if (first) first.focus()
    else panelRef.value?.focus()
    return
  }
  const index = openStack.indexOf(token)
  if (index > -1) openStack.splice(index, 1)
  if (lastActive) {
    const target = lastActive
    lastActive = null
    if (typeof target.focus === 'function') target.focus()
  }
}, { immediate: true })

const onKey = (e) => {
  if (!props.open) return
  // 只有最上层抽屉处理键盘
  if (openStack[openStack.length - 1] !== token) return
  if (e.key === 'Escape') {
    close()
    return
  }
  if (e.key !== 'Tab') return
  // 焦点锁在弹层内：Tab / Shift+Tab 在首尾之间循环，不跑到遮罩后的页面
  const list = focusables()
  if (!list.length) {
    e.preventDefault()
    panelRef.value?.focus()
    return
  }
  const first = list[0]
  const last = list[list.length - 1]
  const active = document.activeElement
  const inside = panelRef.value?.contains(active)
  // 关闭按钮是本弹层 DOM 首个可聚焦元素，所以从首字段按 Shift+Tab 会自然退到它；
  // 首尾之外的中间位置不拦截，保留浏览器默认方向
  if (e.shiftKey && (active === first || !inside)) {
    e.preventDefault()
    last.focus()
  } else if (!e.shiftKey && (active === last || !inside)) {
    e.preventDefault()
    first.focus()
  }
}

onMounted(() => window.addEventListener('keydown', onKey))
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKey)
  // 未关闭就被卸载时，避免残留标识挡住其它抽屉的键盘处理
  const index = openStack.indexOf(token)
  if (index > -1) openStack.splice(index, 1)
})
</script>

<style scoped>
/* 移动端底部 sheet：宽屏下不再铺满整屏，限制到与移动布局一致的 560px 并居中 */
.sheet { max-width: 560px; margin: 0 auto; }
/* 关闭按钮做大到 40×40（移动端 44×44），避免右上角难点中 */
.drawer-close { width: 40px; height: 40px; padding: 0; flex: none; }
@media (max-width: 860px) {
  .drawer-close { width: 44px; height: 44px; }
}
</style>
