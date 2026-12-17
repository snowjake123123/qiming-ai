<template>
  <div class="m-page">
    <div class="m-card">
      <div class="row">
        <span class="small muted">家长扫码或打开链接即可自助选班报名，名额与优惠实时同步。</span>
        <span class="spacer"></span>
        <span class="tag" :class="cfg.enrollEnabled === false ? 'tag-plain' : 'tag-jade'">
          {{ cfg.enrollEnabled === false ? '报名已暂停' : '报名中' }}
        </span>
      </div>

      <h2 class="m-sec" style="margin-top: 12px">分享与推广</h2>
      <div class="qr-box" v-if="cfg.shopCode">
        <img :src="qrUrl" alt="报名商城二维码" class="qr" />
        <div class="small muted" style="text-align: center; margin-top: 6px">家长扫码直接打开商城</div>
      </div>

      <input v-model="link" class="input mono" readonly style="margin-top: 12px" />

      <div class="row" style="gap: 8px; margin-top: 10px; flex-wrap: wrap">
        <button class="btn btn-sm btn-primary" @click="copy">复制链接</button>
        <button class="btn btn-sm" @click="openShop">打开商城</button>
      </div>
    </div>

    <div class="m-card" style="margin-top: 10px">
      <div class="row small muted" style="gap: 16px; flex-wrap: wrap">
        <span>可报名课程 <b>{{ courseRows.length }}</b></span>
        <span>可报班级 <b>{{ cfg.visibleClassCount || 0 }}</b></span>
        <span>商城编号 <b class="mono">{{ cfg.shopCode || '—' }}</b></span>
      </div>
      <div v-if="hiddenCount" class="small muted" style="margin-top: 6px">
        另有 {{ hiddenCount }} 门课程还没有开通班级，家长端暂不展示
      </div>
    </div>

    <div v-if="error" class="m-card" style="margin-top: 10px"><div class="empty">{{ error }}</div></div>

    <h2 class="m-sec">课程与课包</h2>
    <div class="m-list">
      <div v-for="course in courseRows" :key="course.courseId" class="m-card">
        <div class="row">
          <h3 class="course-name">{{ course.title || course.courseName || course.name }}</h3>
          <span class="spacer"></span>
          <span class="mono small">{{ course.price ? '￥' + Number(course.price).toFixed(2) : '价格待定' }}</span>
        </div>
        <div class="small muted" style="margin-top: 4px">
          {{ course.courseName || course.name }} · {{ course.lessons || course.totalLessons || 0 }} 课时
          <span v-if="classCountOf(course)"> · {{ classCountOf(course) }} 个可报班级</span>
        </div>
      </div>
      <div v-if="!courseRows.length && !loading && !error" class="empty">还没有可报名的课程，电脑端配置班级后这里同步</div>
    </div>

    <h2 class="m-sec">报名须知</h2>
    <div class="small muted" style="line-height: 1.7">
      手机端用于分享链接与查看上架内容；上架课程、班级与商城编号请在电脑端「报名商城」配置。
      家长端价格与优惠以保存后的配置为准，未填价格的课程会显示「以校区确认为准」。
    </div>

    <div v-if="tip" class="m-toast">{{ tip }}</div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { shopApi, shopQrUrl } from '../../api/publicShop'

const cfg = ref({})
const loading = ref(false)
const error = ref('')
const tip = ref('')
const link = ref('')

const qrUrl = computed(() => (cfg.value.shopCode ? shopQrUrl(cfg.value.shopCode) : ''))
// 配置过的上架课程用 courses；未配置时商城默认展示全部在售课程，用 options 兜底
const allCourses = computed(() => {
  const list = cfg.value.courses || []
  return list.length ? list : (cfg.value.options || [])
})
// 与公开页同一口径：没有班级的课程家长端看不到，列表和统计都按「有班课程」算
const isVisible = (course) => {
  if (course.visible === false) return false
  if (typeof course.classCount === 'number') return course.classCount > 0
  if (Array.isArray(course.classes)) return course.classes.length > 0
  return true
}
const courseRows = computed(() => allCourses.value.filter(isVisible))
const hiddenCount = computed(() => allCourses.value.filter((course) => !isVisible(course)).length)
const classCountOf = (course) => {
  if (typeof course.classCount === 'number') return course.classCount
  if (Array.isArray(course.classIds) && course.classIds.length) return course.classIds.length
  if (Array.isArray(course.classes)) return course.classes.length
  return 0
}

const flash = (text) => {
  tip.value = text
  setTimeout(() => (tip.value = ''), 2000)
}

const copy = async () => {
  if (!link.value) return
  try {
    await navigator.clipboard.writeText(link.value)
    flash('链接已复制，可直接发给家长')
  } catch (e) {
    // 部分浏览器/非 https 环境没有 clipboard 权限，退回选中文本让用户手动复制
    flash('请长按输入框复制链接')
  }
}

const openShop = () => {
  if (link.value) window.open(link.value, '_blank')
}

const load = async () => {
  loading.value = true
  error.value = ''
  try {
    const res = await shopApi.config()
    cfg.value = res || {}
    link.value = res?.shopUrl || ''
  } catch (e) {
    error.value = e?.message || '商城配置读取失败，仅校长与平台管理员可查看'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.qr-box { margin-top: 14px; display: flex; flex-direction: column; align-items: center; }
.course-name { margin: 0; min-width: 0; font-size: 13px; font-weight: 600; color: var(--ink); }
.qr { width: 160px; height: 160px; border: 1px solid var(--line); border-radius: 12px; background: #fff; }
.m-toast { position: fixed; left: 50%; bottom: 132px; transform: translateX(-50%); max-width: 78%; background: rgba(29, 40, 35, .92); color: var(--on-strong) ; font-size: 12.5px; line-height: 1.6; padding: 9px 15px; border-radius: var(--r-sm); z-index: 30; }
</style>
