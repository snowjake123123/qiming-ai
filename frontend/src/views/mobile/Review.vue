<template>
  <div class="m-page">
    <div class="summary">
      <div><b class="mono">{{ today.length }}</b><span>今日打卡</span></div>
      <div><b class="mono">{{ items.length }}</b><span>待点评</span></div>
      <div><b class="mono">{{ avg }}</b><span>今日均分</span></div>
    </div>

    <div class="sec-row">
      <h2 class="m-sec">待点评打卡</h2>
      <button class="btn btn-sm" :disabled="loading" :aria-busy="loading" @click="refresh">
        {{ loading ? '刷新中…' : '刷新' }}
      </button>
    </div>
    <div class="m-list">
      <button v-for="c in items" :key="c.id" class="m-row checkin-card" @click="open(c)">
        <div class="card-main">
          <div class="avatar" :style="{ background: c.avatarColor || 'var(--pine)' }">{{ c.studentName.slice(0, 1) }}</div>
          <div class="meta">
            <b>{{ c.studentName }}</b>
            <span>{{ c.className || '未分班' }} · {{ dateText(c) }} · {{ c.mode === 'QUIZ' ? (c.quizTitle || '互动测验') : durationText(c.durationSec) }}</span>
          </div>
          <span class="tag" :class="scoreTone(c)">{{ scoreText(c) }}</span>
        </div>
        <div class="card-foot">
          <span class="go-review">去点评<Icon name="arrow" :size="13" /></span>
        </div>
      </button>
      <div v-if="!items.length" class="empty">暂无待点评打卡，稍后再来看看</div>
    </div>

    <Teleport to="body">
      <div v-if="current" class="sheet-mask" @click.self="current = null">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <div class="avatar lg" :style="{ background: current.avatarColor || 'var(--pine)' }">{{ current.studentName.slice(0, 1) }}</div>
            <div>
              <b style="font-size: 17px">{{ current.studentName }}</b>
              <div class="small muted">{{ current.className || '未分班' }} · {{ current.mode === 'QUIZ' ? (current.quizTitle || '互动测验') : durationText(current.durationSec) }}</div>
            </div>
            <span class="spacer"></span>
            <span class="tag tag-amber">待点评</span>
          </div>

          <div v-if="current.audioKey" style="margin-top: 12px">
            <audio :src="api.fileUrl(current.audioKey)" controls style="width: 100%; height: 36px"></audio>
          </div>
          <!-- 听写训练、句子测验、语音问答这类没有录音的打卡，直接展示孩子每道题的作答 -->
          <div v-else-if="current.answerDetails?.length" class="answer-box">
            <div class="small muted">这次打卡没有录音，下面是孩子的逐题作答</div>
            <div v-for="a in current.answerDetails" :key="a.index" class="answer-row">
              <span class="q-no">{{ a.index }}</span>
              <div class="q-main">
                <b>{{ a.question }}</b>
                <span class="q-ans">作答：{{ a.answer }}</span>
              </div>
            </div>
          </div>
          <div v-else class="info-line" style="margin-top: 12px">该打卡没有录音，可直接写点评</div>

          <div class="field" style="margin-top: 12px">
            <label>评分（0-100，可留空）</label>
            <input v-model.number="score" type="number" min="0" max="100" class="input" placeholder="例如 88" />
          </div>

          <div class="field" style="margin-top: 10px">
            <label>点评（会推送给家长）</label>
            <textarea v-model="comment" class="textarea" rows="5" placeholder="AI 已生成草稿，可直接修改后发送"></textarea>
          </div>

          <div class="row" style="margin-top: 12px">
            <button class="btn btn-sm" :disabled="loadingAi" @click="regenerate">
              {{ loadingAi ? '生成中…' : 'AI 重新生成' }}
            </button>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-primary" :disabled="saving || !comment.trim()" @click="confirm">
              {{ saving ? '发送中…' : '确认发送' }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const items = ref([])
const today = ref([])
const current = ref(null)
const score = ref(null)
const comment = ref('')
const saving = ref(false)
const loadingAi = ref(false)
const loading = ref(false)
const toast = ref('')

const avg = computed(() => {
  const scored = today.value.filter((c) => c.score != null)
  if (!scored.length) return '--'
  return Math.round(scored.reduce((sum, c) => sum + c.score, 0) / scored.length)
})

const durationText = (sec) => {
  const total = Number(sec || 0)
  if (total < 60) return `${total} 秒`
  return `${Math.floor(total / 60)} 分 ${total % 60} 秒`
}

// 待点评列表跨日期：按 createdAt / checkinDate 显示真实日期，
// 只有记录确实落在今天时才显示「今天」，不再把历史打卡一律写成今天
const dateText = (c) => {
  const raw = c.createdAt || c.checkinDate
  if (!raw) return '日期未知'
  const text = String(raw).replace('T', ' ')
  const day = text.slice(0, 10)
  if (!/^\d{4}-\d{2}-\d{2}$/.test(day)) return text.slice(0, 16)
  const now = new Date()
  const today = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
  return day === today ? '今天' : `${Number(day.slice(5, 7))}-${day.slice(8, 10)}`
}

// 低于 60 分用警示色（cinnabar），及格才用绿色，未评分保持琥珀色
const scoreTone = (c) => {
  if (c.score == null) return 'tag-amber'
  return Number(c.score) < 60 ? 'tag-cinnabar' : 'tag-jade'
}

const scoreText = (c) => (c.score == null ? '待评分' : `${c.score} 分`)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const load = async () => {
  loading.value = true
  let ok = true
  try {
    const [pending, daily] = await Promise.all([api.checkins({ pendingOnly: true }), api.checkins({})])
    items.value = pending
    today.value = daily
  } catch (e) {
    ok = false
    notify(e.message)
  } finally {
    loading.value = false
  }
  return ok
}

// 手动刷新给出「刷新中…」与结果提示，确认点评后的自动重载不弹提示
const refresh = async () => {
  if (loading.value) return
  if (await load()) notify('已刷新待点评列表')
}

const open = (item) => {
  current.value = item
  score.value = item.score
  comment.value = item.aiComment || item.teacherComment || ''
  loadingAi.value = false
}

const regenerate = async () => {
  loadingAi.value = true
  try {
    const data = await api.aiCheckinComment(current.value.id)
    comment.value = data.draft
  } catch (e) {
    notify(e.message)
  } finally {
    loadingAi.value = false
  }
}

const confirm = async () => {
  saving.value = true
  try {
    if (score.value != null && score.value !== '') {
      const value = Number(score.value)
      if (Number.isNaN(value) || value < 0 || value > 100) {
        notify('评分需在 0-100 之间')
        return
      }
      await api.scoreCheckin(current.value.id, value)
    }
    const result = await api.confirmCheckin(current.value.id, {
      comment: comment.value.trim(),
      edited: true
    })
    if (result?.shareToken) {
      try {
        await navigator.clipboard.writeText(api.shareUrl('checkin', result.shareToken))
        notify('点评已发送，家长链接已复制')
      } catch (e) {
        notify('点评已发送')
      }
    } else {
      notify('点评已发送')
    }
    current.value = null
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.summary { display: grid; grid-template-columns: repeat(3, 1fr); text-align: center; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 13px 0; }
.summary b { display: block; font-size: 23px; color: var(--pine-deep); }
.summary div:nth-child(2) b { color: var(--cinnabar); }
.summary span { font-size: 10.5px; color: var(--ink-3); }
.sec-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin: 16px 2px 9px; }
.sec-row .m-sec { margin: 0; }
/* 点评卡改成上下两段：上段学生信息，下段明确可点的「去点评」入口 */
.checkin-card { flex-direction: column; align-items: stretch; gap: 9px; width: 100%; text-align: left; cursor: pointer; }
.card-main { display: flex; align-items: center; gap: 11px; }
.card-main .meta { flex: 1; min-width: 0; }
.card-foot { border-top: 1px dashed var(--line); padding-top: 8px; display: flex; justify-content: flex-end; }
.go-review { display: inline-flex; align-items: center; gap: 4px; font-size: 12px; font-weight: 600; color: #fff; background: var(--pine); border-radius: 999px; padding: 4px 11px; }
/* 无录音的测验打卡：逐题展示题目与作答 */
.answer-box { margin-top: 12px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; background: var(--card); }
.answer-row { display: flex; gap: 8px; padding: 7px 0; border-top: 1px dashed var(--line); }
.answer-row:first-of-type { border-top: none; }
.q-no { flex: none; width: 18px; height: 18px; margin-top: 1px; border-radius: 50%; background: var(--pine-soft); color: var(--pine-deep); font-size: 11px; display: grid; place-items: center; }
.q-main { min-width: 0; display: flex; flex-direction: column; gap: 2px; font-size: 13px; }
.q-main b { font-weight: 500; word-break: break-word; }
.q-ans { font-size: 12px; color: var(--ink-2); word-break: break-word; }
</style>
