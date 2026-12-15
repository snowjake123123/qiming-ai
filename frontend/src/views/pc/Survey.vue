<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">满意度调查</div>
        <div class="page-sub">一键生成家长问卷链接，家长免登录打星留言，均分与留言自动汇总</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load">刷新</button>
        <button class="btn btn-sm btn-primary" @click="openCreate">发起调查</button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">已发起</div>
        <div class="m-value">{{ summary.total || 0 }}<small>份</small></div>
        <div class="m-hint muted">家长问卷链接</div>
      </div>
      <div class="metric">
        <div class="m-label">已回收</div>
        <div class="m-value">{{ summary.submitted || 0 }}<small>份</small></div>
        <div class="m-hint muted">待填写 {{ summary.pending || 0 }} 份</div>
      </div>
      <div class="metric accent">
        <div class="m-label">平均满意度</div>
        <div class="m-value">{{ summary.avgScore || 0 }}<small>分</small></div>
        <div class="m-hint muted">满分 5 分</div>
      </div>
      <div class="metric">
        <div class="m-label">回收率</div>
        <div class="m-value">{{ rate }}<small>%</small></div>
        <div class="m-hint muted">已回收 / 已发起</div>
      </div>
    </div>

    <div class="split" style="margin-bottom: 14px">
      <div class="card pad-sm">
        <b class="card-title">评分分布</b>
        <div class="stars-dist">
          <div v-for="star in [5, 4, 3, 2, 1]" :key="star" class="star-row">
            <span class="small muted">{{ star }} 星</span>
            <div class="star-bar"><i :style="{ width: starWidth(star) + '%' }"></i></div>
            <span class="mono small">{{ distribution[star] || 0 }}</span>
          </div>
        </div>
      </div>
      <div class="card pad-sm">
        <b class="card-title">最新家长留言</b>
        <div v-if="latestComments.length" class="comment-list">
          <div v-for="item in latestComments" :key="item.id" class="comment-row">
            <div class="row">
              <b class="small">{{ item.studentName }}</b>
              <span class="spacer"></span>
              <span class="stars">{{ '★'.repeat(item.score || 0) }}</span>
            </div>
            <div class="small muted">{{ item.comment || '家长只打了分，没有留言' }}</div>
          </div>
        </div>
        <div v-else class="empty">还没有家长提交</div>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row">
        <b class="card-title">调查记录</b>
        <span class="spacer"></span>
        <span class="small muted">{{ items.length }} 条</span>
      </div>
      <div v-if="items.length" class="table-wrap" style="margin-top: 8px">
        <table class="table">
          <thead>
            <tr><th>学员</th><th>老师</th><th>评分</th><th>家长留言</th><th>状态</th><th>回访</th><th>时间</th><th></th></tr>
          </thead>
          <tbody>
            <tr v-for="item in items" :key="item.id">
              <td class="name">{{ item.studentName }}</td>
              <td>{{ item.teacherName || '—' }}</td>
              <td>
                <span v-if="item.score" class="stars">{{ '★'.repeat(item.score) }}</span>
                <span v-else class="small muted">未评分</span>
              </td>
              <td class="comment-cell small">{{ item.comment || '—' }}</td>
              <td>
                <span class="tag" :class="item.status === 'SUBMITTED' ? 'tag-jade' : 'tag-amber'">
                  {{ item.status === 'SUBMITTED' ? '已提交' : '待填写' }}
                </span>
              </td>
              <td>
                <span v-if="item.followUpAt" class="tag tag-jade">已回访</span>
                <span v-else-if="item.score && item.score <= 3" class="tag tag-amber">待回访</span>
                <span v-else class="small muted">—</span>
              </td>
              <td class="small muted">{{ (item.submittedAt || item.createdAt || '').slice(0, 16).replace('T', ' ') }}</td>
              <td>
                <div class="row" style="gap: 6px; justify-content: flex-end">
                  <button class="btn btn-sm" @click="copyLink(item)">复制链接</button>
                  <button class="btn btn-sm btn-ghost danger" @click="remove(item)">删除</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">还没有发起满意度调查</div>
    </div>

    <Drawer :open="formOpen" title="发起满意度调查" @close="formOpen = false">
      <div class="stack">
        <div class="field">
          <label>学员</label>
          <select v-model="form.studentId" class="select">
            <option :value="null">请选择学员</option>
            <option v-for="s in students" :key="s.id" :value="s.id">{{ s.name }}（{{ s.parentPhone || '未留电话' }}）</option>
          </select>
        </div>
        <div class="field">
          <label>回访主题</label>
          <input v-model="form.title" class="input" placeholder="如 期中课程满意度回访" />
        </div>
        <div class="info-line">
          生成链接后复制发给家长，家长不需要登录，填完自动回到列表并计入均分。
        </div>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.studentId" @click="submit">
            {{ saving ? '生成中…' : '生成问卷链接' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const items = ref([])
const summary = ref({})
const distribution = ref({})
const students = ref([])
const formOpen = ref(false)
const saving = ref(false)
const toast = ref('')
const form = reactive({ studentId: null, title: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const rate = computed(() => {
  const total = Number(summary.value.total || 0)
  if (!total) return 0
  return Math.round((Number(summary.value.submitted || 0) * 100) / total)
})

const latestComments = computed(() => items.value
  .filter((item) => item.status === 'SUBMITTED' && item.comment)
  .slice(0, 4))

const starWidth = (star) => {
  const total = Number(summary.value.submitted || 0)
  if (!total) return 0
  return Math.round((Number(distribution.value[star] || 0) * 100) / total)
}

const load = async () => {
  try {
    const data = await api.surveys({})
    summary.value = data.summary || {}
    distribution.value = data.summary?.distribution || {}
    items.value = data.items || []
  } catch (e) {
    notify(e.message)
  }
}

const openCreate = () => {
  Object.assign(form, { studentId: null, title: '' })
  formOpen.value = true
}

const submit = async () => {
  saving.value = true
  try {
    const result = await api.createSurvey({ ...form })
    formOpen.value = false
    await load()
    const url = location.origin + api.surveyUrl(result.token)
    try {
      await navigator.clipboard.writeText(url)
      notify('问卷已生成，链接已复制，直接发给家长即可')
    } catch (e) {
      notify('问卷已生成，点列表里的「复制链接」发给家长')
    }
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const copyLink = async (item) => {
  try {
    await navigator.clipboard.writeText(location.origin + api.surveyUrl(item.token))
    notify('问卷链接已复制')
  } catch (e) {
    notify(e.message)
  }
}

const remove = async (item) => {
  if (!window.confirm(`删除 ${item.studentName} 的这份调查？家长已拿到的链接也会失效`)) return
  try {
    await api.deleteSurvey(item.id)
    notify('已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  try {
    students.value = (await api.students({ status: 'ACTIVE' })) || []
  } catch (e) {
    /* 无权限时忽略 */
  }
  await load()
})
</script>

<style scoped>
.stars { color: #E0A400; letter-spacing: 2px; }
.stars-dist { margin-top: 10px; display: flex; flex-direction: column; gap: 7px; }
.star-row { display: flex; align-items: center; gap: 8px; }
.star-row .small.muted { width: 30px; flex: none; }
.star-bar { flex: 1; height: 8px; border-radius: 6px; background: var(--line-2); overflow: hidden; }
.star-bar i { display: block; height: 100%; background: linear-gradient(90deg, #E9BC52, #E0A400); border-radius: 6px; }
.comment-list { margin-top: 8px; display: flex; flex-direction: column; gap: 8px; max-height: 220px; overflow-y: auto; }
.comment-row { border-bottom: 1px dashed var(--line); padding-bottom: 7px; }
.comment-row:last-child { border-bottom: none; }
.comment-cell { max-width: 260px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.danger { color: var(--cinnabar); }
</style>
