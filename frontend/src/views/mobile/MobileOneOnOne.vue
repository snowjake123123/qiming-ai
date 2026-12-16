<template>
  <div class="m-page">
    <div class="row" style="gap: 8px; margin-bottom: 12px">
      <input v-model="date" type="date" class="input" style="flex: 1" @change="load" />
      <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="load">
        {{ loading ? '加载中…' : '刷新' }}
      </button>
    </div>

    <div class="m-card">
      <div class="row">
        <b class="small">当天 1对1 课次</b>
        <span class="spacer"></span>
        <span class="mono small muted">{{ lessons.length }} 节</span>
      </div>
      <div class="small muted" style="margin-top: 6px">
        手机端只读查看当天排课；排课、改期与完课请在电脑端「1 对 1 排课」操作。
      </div>
    </div>

    <div v-if="error" class="m-card" style="margin-top: 10px"><div class="empty">{{ error }}</div></div>

    <div class="m-sec">课次明细</div>
    <div class="m-list">
      <div v-for="row in lessons" :key="row.id" class="m-card">
        <div class="row">
          <b class="mono small">{{ row.startTime }}-{{ row.endTime }}</b>
          <span class="spacer"></span>
          <span class="tag" :class="lessonTone(row.status)">
            {{ lessonStatusLabel(row.status) }}
          </span>
        </div>
        <div class="small" style="margin-top: 6px">
          {{ row.studentName || ('学员 #' + row.studentId) }}
          <span class="muted"> · {{ row.teacherName || '老师待定' }}</span>
        </div>
        <div class="small muted" style="margin-top: 4px">
          {{ row.courseName || '1对1 定制课' }} · {{ row.roomName || '教室待定' }}
          <span v-if="row.campusName"> · {{ row.campusName }}</span>
        </div>
      </div>
      <div v-if="!lessons.length && !loading && !error" class="empty">当天没有 1对1 课次</div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { oneOnOneApi } from '../../api/oneOnOne'

const lessonStatusLabel = (s) => ({
  PLANNED: '待上课', ONGOING: '进行中', PENDING_ROLLCALL: '待点名',
  MISSED: '已结束未点名', PENDING_FINISH: '已点名待结课', FINISHED: '已结课', CANCELED: '已取消'
}[s] || '待上课')
const lessonTone = (s) => (s === 'MISSED' ? 'tag-cinnabar'
  : s === 'ONGOING' || s === 'PENDING_ROLLCALL' || s === 'PENDING_FINISH' ? 'tag-amber'
    : s === 'FINISHED' || s === 'CANCELED' ? 'tag-plain' : 'tag-jade')

const date = ref(todayText())
const loading = ref(false)
const error = ref('')
const lessons = ref([])

function todayText() {
  const now = new Date()
  const offset = now.getTimezoneOffset() * 60000
  return new Date(now.getTime() - offset).toISOString().slice(0, 10)
}

const load = async () => {
  loading.value = true
  error.value = ''
  try {
    const res = await oneOnOneApi.lessons({ date: date.value })
    lessons.value = Array.isArray(res) ? res : (res?.items || [])
  } catch (e) {
    lessons.value = []
    error.value = e?.message || '1对1 课次读取失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>
