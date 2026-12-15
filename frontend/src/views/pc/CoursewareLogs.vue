<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">课件访问日志</div>
        <div class="page-sub">
          谁在什么时候打开过哪一版课件、看到第几页、停留多久，都能追溯；页图带本人账号水印，外流可定位来源
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load">刷新</button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="课件模块" />

    <div class="stat-strip">
      <div class="stat"><span>近 {{ days }} 天播放次数</span><b>{{ stats.total || 0 }}</b></div>
      <div class="stat"><span>使用老师数</span><b>{{ stats.teachers || 0 }}</b></div>
      <div class="stat"><span>今日播放</span><b>{{ stats.today || 0 }}</b></div>
    </div>

    <div class="card pad-sm" style="margin-bottom: 14px">
      <div class="row" style="gap: 10px; flex-wrap: wrap">
        <div class="seg">
          <button :class="{ on: days === 7 }" @click="setDays(7)">近 7 天</button>
          <button :class="{ on: days === 30 }" @click="setDays(30)">近 30 天</button>
          <button :class="{ on: days === 90 }" @click="setDays(90)">近 90 天</button>
        </div>
        <select v-model="coursewareId" class="select" style="width: 240px" @change="changeCourseware">
          <option :value="null">全部课件</option>
          <option v-for="c in coursewares" :key="c.id" :value="c.id">{{ c.title }}</option>
        </select>
        <span class="spacer"></span>
        <span class="small muted">共 {{ total }} 条 · 第 {{ page }} / {{ pageCount }} 页</span>
        <select v-model.number="size" class="select" style="width: 110px" @change="changeSize">
          <option :value="20">每页 20 条</option>
          <option :value="50">每页 50 条</option>
          <option :value="100">每页 100 条</option>
        </select>
        <button class="btn btn-sm" :disabled="page <= 1" @click="goPage(page - 1)">上一页</button>
        <button class="btn btn-sm" :disabled="page >= pageCount" @click="goPage(page + 1)">下一页</button>
      </div>
    </div>

    <div class="card" style="overflow: hidden">
      <table class="log-table">
        <thead>
          <tr>
            <th style="width: 150px">时间</th>
            <th>课件</th>
            <th style="width: 90px">版本</th>
            <th style="width: 110px">老师</th>
            <th style="width: 110px">看到</th>
            <th style="width: 90px">时长</th>
            <th style="width: 190px">设备</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in items" :key="row.id">
            <td class="mono small">{{ formatTime(row.createdAt) }}</td>
            <td>{{ row.coursewareTitle || '—' }}</td>
            <td class="small">v{{ row.versionNo || '-' }}</td>
            <td class="small">{{ row.teacherName || '—' }}</td>
            <td class="small">第 {{ row.pageNo || 1 }} 页</td>
            <td class="small">{{ durationText(row.duration) }}</td>
            <td class="small muted ellipsis">{{ deviceText(row.device) }}</td>
          </tr>
          <tr v-if="!items.length">
            <td colspan="7" class="empty">还没有课件播放记录，老师开始用在线课件上课后这里就会有数据</td>
          </tr>
        </tbody>
      </table>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

const moduleTabs = [
  { label: '课件库', to: '/pc/coursewares' },
  { label: '教研审核', to: '/pc/courseware-review', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { label: '访问日志', to: '/pc/courseware-logs', roles: ['BOSS', 'PLATFORM_ADMIN'] }
]

const items = ref([])
const stats = ref({})
const coursewares = ref([])
const days = ref(7)
const coursewareId = ref(null)
// 分页：page 从 1 开始，size 与后端一致取 20/50/100（后端上限 100），total 为筛选后的真实总数
const page = ref(1)
const size = ref(20)
const total = ref(0)
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / size.value)))
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const formatTime = (value) => String(value || '').slice(0, 16).replace('T', ' ')

const durationText = (seconds) => {
  const value = Number(seconds || 0)
  if (!value) return '—'
  if (value < 60) return `${value} 秒`
  const minutes = Math.floor(value / 60)
  if (minutes < 60) return `${minutes} 分钟`
  return `${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分`
}

const deviceText = (ua) => {
  const value = String(ua || '')
  if (!value) return '—'
  if (/iPhone|iPad|Mobile|Android/i.test(value)) return '手机 / 平板'
  return '电脑端'
}

const setDays = (value) => {
  days.value = value
  // 筛选条件变化后旧页码没有意义，统一回到第一页
  page.value = 1
  load()
}

const changeCourseware = () => {
  page.value = 1
  load()
}

const changeSize = () => {
  page.value = 1
  load()
}

const goPage = (value) => {
  page.value = value
  load()
}

const load = async () => {
  try {
    const data = await api.coursewareLogs({
      days: days.value,
      coursewareId: coursewareId.value || undefined,
      page: page.value,
      size: size.value
    })
    items.value = data.items || []
    stats.value = data.stats || {}
    total.value = data.total || 0
    // 数据变少时当前页可能已越界（如换了筛选条件），退回最后一页重新取数
    const last = Math.max(1, Math.ceil(total.value / size.value))
    if (page.value > last) {
      page.value = last
      load()
    }
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  load()
  try {
    const data = await api.coursewares({ visibility: 'ALL' })
    coursewares.value = data.items || []
  } catch (e) {
    /* 下拉列表加载失败不影响日志查看 */
  }
})
</script>

<style scoped>
.stat-strip { display: grid; grid-template-columns: repeat(3, minmax(0, 200px)); gap: 10px; margin-bottom: 14px; }
.stat { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 11px 14px; }
.stat span { font-size: 11.5px; color: var(--ink-3); }
.stat b { display: block; font-family: var(--kai); font-size: 24px; color: var(--pine-deep); margin-top: 2px; }
.log-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.log-table th { text-align: left; font-size: 11.5px; font-weight: 500; color: var(--ink-3); padding: 10px 12px; background: var(--paper-2, #F7F4EC); border-bottom: 1px solid var(--line); }
.log-table td { padding: 10px 12px; border-bottom: 1px solid var(--line); color: var(--ink-2); }
.log-table tbody tr:hover td { background: rgba(30, 99, 89, .04); }
.ellipsis { max-width: 190px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
@media (max-width: 760px) {
  .stat-strip { grid-template-columns: 1fr; }
  .log-table th:nth-child(7), .log-table td:nth-child(7) { display: none; }
}
</style>
