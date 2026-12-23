<template>
  <div class="module-tabs" role="tablist" :aria-label="label">
    <router-link v-for="item in visibleItems" :key="item.to" :to="item.to"
                 class="module-tab" :class="{ on: isOn(item) }" role="tab"
                 :aria-selected="isOn(item)">
      {{ item.label }}
    </router-link>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { useAuthStore } from '../stores/auth'

// 页面级合并后的模块页签：菜单只保留主入口，同模块的子页面用这里切换；
// 与侧栏 / 路由守卫同一口径：校长与平台管理员全量，其余角色按「角色与权限」勾选的菜单显示，
// 未刷新出 menus 的旧登录缓存才回退到 items.roles 兼容判断
const props = defineProps({
  items: { type: Array, default: () => [] },
  label: { type: String, default: '模块页签' }
})

const route = useRoute()
const auth = useAuthStore()
const fullAccess = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const visibleItems = computed(() => (props.items || []).filter((item) => {
  if (fullAccess.value) return true
  if (Array.isArray(auth.user?.menus)) {
    return item.to === '/pc/dashboard' || auth.user.menus.includes(item.to)
  }
  return !item.roles || item.roles.includes(auth.user?.role)
}))
const isOn = (item) => route.path === item.to
</script>

<style scoped>
.module-tabs {
  display: flex;
  gap: 6px;
  margin-bottom: 14px;
  padding: 4px;
  background: #fff;
  border: 1px solid var(--line);
  border-radius: var(--r-sm);
  width: fit-content;
  max-width: 100%;
  overflow-x: auto;
}
.module-tab {
  padding: 7px 14px;
  border-radius: var(--r-sm);
  font-size: 13px;
  color: var(--ink-2);
  white-space: nowrap;
}
.module-tab:hover { background: #F5F1E8; }
.module-tab.on { background: var(--pine); color: var(--on-strong) ; }
</style>
