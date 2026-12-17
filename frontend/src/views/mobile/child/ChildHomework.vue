<template>
  <div class="m-page">
    <div class="m-card submit-card">
      <div class="row">
        <div>
          <b style="font-size: 16px">提交作业</b>
          <div class="small muted">拍照上传，AI 先批改，老师再复核</div>
        </div>
        <span class="spacer"></span>
        <span class="tag tag-jade">AI 批改</span>
      </div>

      <div class="field" style="margin-top: 12px">
        <label>作业标题（选填）</label>
        <input v-model="form.title" class="input" placeholder="如 第 3 单元单词默写" />
      </div>
      <div class="field" style="margin-top: 10px">
        <label>给老师的说明（选填）</label>
        <input v-model="form.note" class="input" placeholder="如 第 5 题孩子不太确定" />
      </div>

      <div class="photo-grid">
        <div v-for="(item, index) in picked" :key="index" class="photo">
          <img :src="item.preview" alt="" />
          <button class="remove" @click="removeAt(index)">×</button>
        </div>
        <label v-if="picked.length < 9" class="photo add">
          <Icon name="plus" :size="20" />
          <span>拍照 / 选图</span>
          <input type="file" accept="image/*" multiple hidden @change="pick" />
        </label>
      </div>
      <div class="small muted" style="margin-top: 8px">最多 9 张，建议正对作业、光线充足、字迹清晰</div>

      <button class="btn btn-primary btn-block" style="margin-top: 12px" :disabled="submitting || !picked.length"
              :aria-describedby="!picked.length ? 'homework-submit-hint' : undefined" @click="submit">
        {{ submitting ? (uploading ? '上传照片中…' : 'AI 批改中…') : '提交并批改' }}
      </button>
      <!-- 按钮禁用时要说明原因，否则家长只会看到点不动的按钮；id 供按钮的 aria-describedby 关联 -->
      <div v-if="!picked.length" id="homework-submit-hint" class="submit-hint">
        <Icon name="warn" :size="14" />
        <span>请先拍照或选择图片，再提交批改</span>
      </div>
    </div>

    <div class="m-sec">我的作业</div>
    <div class="m-list">
      <button v-for="item in items" :key="item.id" class="m-row homework" @click="openDetail(item)">
        <div class="score" :class="scoreTone(item)">
          {{ scoreText(item) }}
        </div>
        <div class="meta">
          <b>{{ item.title }}</b>
          <span>{{ item.subject }} · {{ formatTime(item.createdAt) }} · {{ item.images?.length || 0 }} 张</span>
          <span class="small muted">{{ item.teacherComment || item.aiComment || '等待批改' }}</span>
        </div>
        <span class="tag" :class="statusTone(item.status)">{{ statusLabel(item.status) }}</span>
      </button>
      <div v-if="!items.length" class="empty">
        <b>还没有提交过作业</b>
        拍一张作业照片，AI 和老师都会给出批改建议
      </div>
    </div>

    <Teleport to="body">
      <div v-if="detail" class="sheet-mask" @click.self="detail = null">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <div class="row">
            <div>
              <b style="font-size: 16px">{{ detail.title }}</b>
              <div class="small muted">{{ detail.subject }} · {{ formatTime(detail.createdAt) }}</div>
            </div>
            <span class="spacer"></span>
            <span class="tag" :class="statusTone(detail.status)">{{ statusLabel(detail.status) }}</span>
          </div>

          <div class="photo-grid" style="margin-top: 12px">
            <a v-for="(url, i) in detail.images || []" :key="i" :href="api.fileUrl(url)" target="_blank" class="photo">
              <img :src="api.fileUrl(url)" alt="" />
            </a>
          </div>

          <div v-if="detail.note" class="small muted" style="margin-top: 10px">家长说明：{{ detail.note }}</div>

          <div class="ai-block" style="margin-top: 12px">
            <div class="ai-head">
              <span class="ai-label">AI 批改</span>
              <span class="spacer"></span>
              <b class="mono">{{ detail.commentStatus === 'NEED_REVIEW' ? '待老师复核' : (detail.aiScore ?? '--') }}<small v-if="detail.commentStatus !== 'NEED_REVIEW'" style="font-size: 11px"> 分</small></b>
              <span class="tag tag-amber">{{ detail.aiLevel || '待批改' }}</span>
            </div>
            <div class="ai-text">{{ detail.aiComment || 'AI 批改暂不可用，老师会尽快人工批改。' }}</div>
            <div v-if="detail.aiDetail?.strengths?.length" class="ai-part good">
              <b>做得好的地方</b>
              <div v-for="(s, i) in detail.aiDetail.strengths" :key="i">· {{ s }}</div>
            </div>
            <div v-if="detail.aiDetail?.issues?.length" class="ai-part warn">
              <b>需要订正</b>
              <div v-for="(s, i) in detail.aiDetail.issues" :key="i">· {{ s }}</div>
            </div>
            <div v-if="detail.aiDetail?.suggestions?.length" class="ai-part">
              <b>下一步建议</b>
              <div v-for="(s, i) in detail.aiDetail.suggestions" :key="i">· {{ s }}</div>
            </div>
          </div>

          <div v-if="detail.teacherComment || detail.score != null" class="m-card" style="margin-top: 12px">
            <div class="row">
              <b class="small">老师批改</b>
              <span class="spacer"></span>
              <b class="mono" v-if="detail.score != null">{{ detail.score }} 分</b>
            </div>
            <p class="small" style="margin-top: 6px; white-space: pre-wrap">{{ detail.teacherComment || '老师已查看作业' }}</p>
          </div>

          <button class="btn btn-block" style="margin-top: 12px" @click="detail = null">知道了</button>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { api } from '../../../api'
import Icon from '../../../components/Icon.vue'
import Toast from '../../../components/Toast.vue'

const items = ref([])
const picked = ref([])
const detail = ref(null)
const submitting = ref(false)
const uploading = ref(false)
const toast = ref('')
const form = reactive({ title: '', note: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(5, 16) : '')
const statusLabel = (s) => ({ SUBMITTED: '待批改', AI_DONE: 'AI 已批改', REVIEWED: '老师已批改' }[s] || s)
const statusTone = (s) => ({ SUBMITTED: 'tag-amber', AI_DONE: 'tag-jade', REVIEWED: 'tag-plain' }[s] || 'tag-plain')
const scoreTone = (item) => {
  const score = item.score ?? item.aiScore
  if (score == null) return 'none'
  return score >= 85 ? 'good' : score >= 70 ? 'mid' : 'low'
}
const scoreText = (item) => {
  if (item.commentStatus === 'NEED_REVIEW') return '待核'
  return item.score ?? item.aiScore ?? '--'
}

const load = async () => {
  try {
    items.value = await api.parentHomeworks()
  } catch (e) {
    notify(e.message)
  }
}

const pick = (event) => {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  for (const file of files) {
    if (picked.value.length >= 9) break
    picked.value.push({ file, preview: URL.createObjectURL(file) })
  }
}

const removeAt = (index) => {
  const item = picked.value[index]
  if (item?.preview) URL.revokeObjectURL(item.preview)
  picked.value.splice(index, 1)
}

const submit = async () => {
  if (!picked.value.length) return
  submitting.value = true
  uploading.value = true
  try {
    const images = []
    for (const item of picked.value) {
      const uploaded = await api.uploadFile(item.file)
      if (uploaded?.url) images.push(uploaded.url)
    }
    uploading.value = false
    if (!images.length) {
      notify('照片上传失败，请重试')
      return
    }
    const result = await api.submitParentHomework({
      title: form.title || undefined,
      note: form.note || undefined,
      images
    })
    picked.value.forEach((item) => item.preview && URL.revokeObjectURL(item.preview))
    picked.value = []
    form.title = ''
    form.note = ''
    detail.value = result
    notify('已提交，AI 批改完成')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    submitting.value = false
    uploading.value = false
  }
}

const openDetail = async (item) => {
  try {
    detail.value = await api.parentHomework(item.id)
  } catch (e) {
    notify(e.message)
  }
}

onMounted(load)
</script>

<style scoped>
.submit-card { padding: 15px 16px; }
.submit-hint { display: flex; align-items: center; justify-content: center; gap: 5px; margin-top: 8px; font-size: 12px; color: var(--amber); background: var(--amber-soft); border-radius: var(--r-sm); padding: 7px 10px; }
.photo-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; margin-top: 12px; }
.photo { position: relative; aspect-ratio: 1; border-radius: var(--r-sm); overflow: hidden; border: 1px solid var(--line); background: var(--c-surface-2); display: block; }
.photo img { width: 100%; height: 100%; object-fit: cover; }
.photo.add { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 3px; color: var(--ink-3); font-size: 10.5px; border-style: dashed; }
.photo .remove { position: absolute; top: 3px; right: 3px; width: 20px; height: 20px; border-radius: 50%; border: none; background: rgba(0, 0, 0, .5); color: #fff; font-size: 14px; line-height: 18px; padding: 0; }
.homework { width: 100%; text-align: left; align-items: flex-start; }
.score { width: 42px; height: 42px; border-radius: 50%; display: grid; place-items: center; font-family: var(--num); font-size: 15px; flex: none; }
.score.good { background: var(--jade-soft); color: var(--jade); }
.score.mid { background: var(--amber-soft); color: var(--amber); }
.score.low { background: var(--cinnabar-soft); color: var(--cinnabar); }
.score.none { background: var(--line); color: var(--ink-3); font-size: 13px; }
.ai-part { margin-top: 10px; font-size: 12.5px; line-height: 1.7; color: var(--ink-2); }
.ai-part b { display: block; color: var(--ink); margin-bottom: 2px; font-size: 12.5px; }
.ai-part.good b { color: var(--jade); }
.ai-part.warn b { color: var(--cinnabar); }
</style>
