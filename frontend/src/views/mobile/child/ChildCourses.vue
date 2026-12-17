<template>
  <div class="m-page">
    <div v-if="detail">
      <button class="btn btn-sm btn-ghost" style="margin-bottom: 10px" @click="detail = null">
        <Icon name="arrow" :size="14" /> 返回课程列表
      </button>
      <div class="m-card">
        <div class="small muted">{{ detail.courseName }} · {{ detail.unitName || '本单元' }}</div>
        <b class="detail-title">{{ detail.title }}</b>
        <p v-if="detail.intro" class="small muted" style="margin-top: 4px">{{ detail.intro }}</p>
      </div>
      <div class="m-card" style="margin-top: 10px">
        <ContentBlocks :blocks="detail.blocks || []" />
      </div>
    </div>

    <div v-else>
      <div class="m-card hero">
        <div class="small muted">老师推送的图文课</div>
        <b class="hero-title">跟着教材一起学</b>
        <p class="small muted">基于真实教材 AI 生成的图文互动课，点开就能和孩子一起读、一起练。</p>
      </div>

      <div class="m-sec">课程内容</div>
      <div class="m-list">
        <button v-for="item in items" :key="item.id" class="course-row" @click="detail = item">
          <div class="course-cover"><Icon name="book" :size="20" /></div>
          <div class="course-meta">
            <b>{{ item.title }}</b>
            <span class="small muted">{{ item.unitName || item.courseName || '本单元' }} · {{ dateText(item.publishedAt) }}</span>
            <span class="course-intro">{{ item.intro || '点开查看图文内容' }}</span>
          </div>
          <Icon name="arrow" :size="16" />
        </button>
        <div v-if="!items.length" class="empty">老师还没有推送图文课，先去打卡吧</div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { api } from '../../../api'
import Icon from '../../../components/Icon.vue'
import Toast from '../../../components/Toast.vue'
import ContentBlocks from '../../../components/ContentBlocks.vue'

const items = ref([])
const detail = ref(null)
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const dateText = (value) => (value ? String(value).slice(0, 10) : '')

onMounted(async () => {
  try {
    items.value = await api.parentContents()
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
.hero { margin-top: 4px; }
.hero-title { display: block; font-family: var(--kai); font-size: 20px; color: var(--pine-deep); letter-spacing: 1px; margin: 3px 0 6px; }
.detail-title { display: block; font-family: var(--kai); font-size: 19px; color: var(--pine-deep); margin-top: 3px; }
.course-row { display: flex; align-items: center; gap: 11px; width: 100%; text-align: left; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 12px; color: var(--ink); }
.course-row + .course-row { margin-top: 8px; }
.course-cover { width: 42px; height: 42px; border-radius: var(--r-sm); display: grid; place-items: center; background: linear-gradient(135deg, var(--pine), var(--jade)); color: var(--on-dark); flex: none; }
.course-meta { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.course-meta b { font-size: 14px; }
.course-intro { font-size: 11.5px; color: var(--ink-3); line-height: 1.5; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
</style>
