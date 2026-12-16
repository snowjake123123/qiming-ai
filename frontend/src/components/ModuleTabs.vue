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
// roles 用来按角色隐藏页签（例如顾问看不到教研审核 / 客服账号）
const props = defineProps({
  items: { type: Array, default: () => [] },
  label: { type: String, default: '模块页签' }
})

const route = useRoute()
const auth = useAuthStore()
const visibleItems = computed(() => (props.items || [])
  .filter((item) => !item.roles || item.roles.includes(auth.user?.role)))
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
