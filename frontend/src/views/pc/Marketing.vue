<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">内容工厂</div>
        <div class="page-sub">口播脚本一次生成，进队列即可拍摄</div>
      </div>
      <div class="page-actions">
        <span class="tag tag-plain">已发布 {{ published }} 条</span>
        <span class="tag tag-amber">队列 {{ queue.length }} 条</span>
      </div>
    </div>

    <div class="split">
      <div class="stack">
        <div class="card">
          <div class="card-title">生成一条内容</div>
          <div class="chip-tabs" style="margin-top: 10px">
            <button :class="{ on: mode === 'CONTENT' }" @click="mode = 'CONTENT'">营销内容</button>
            <button :class="{ on: mode === 'NOTICE' }" @click="mode = 'NOTICE'">通知公告</button>
          </div>
          <template v-if="mode === 'CONTENT'">
          <div class="field-row" style="margin-top: 12px">
            <div class="field" style="flex: 2">
              <label>选题</label>
              <input v-model="topic" class="input" placeholder="例如：孩子背单词总记不住怎么办" />
            </div>
            <div class="field">
              <label>平台</label>
              <select v-model="platform" class="select">
                <option>抖音</option><option>视频号</option><option>小红书</option><option>朋友圈</option>
              </select>
            </div>
            <div class="field">
              <label>形式</label>
              <select v-model="contentType" class="select">
                <option value="VIDEO">口播视频</option><option value="ARTICLE">图文</option><option value="SCRIPT">朋友圈文案</option>
              </select>
            </div>
          </div>
          <button class="btn btn-primary" style="margin-top: 12px" :disabled="!topic.trim() || loading" @click="generate">
            <Icon name="spark" :size="14" /> {{ loading ? '生成中…' : '生成脚本' }}
          </button>

          <div v-if="draftTitle || loading" style="margin-top: 16px">
            <div class="field" v-if="draftTitle">
              <label>标题</label>
              <input v-model="draftTitle" class="input" />
            </div>
            <div class="field" style="margin-top: 10px" v-if="draftScript">
              <label>脚本（可修改）</label>
              <textarea v-model="draftScript" class="textarea" rows="10"></textarea>
            </div>
            <div class="row" style="margin-top: 10px" v-if="draftScript">
              <span class="tag" :class="source === 'MODEL' ? 'tag-jade' : 'tag-plain'">{{ source === 'MODEL' ? '模型生成' : '基础文案' }}</span>
              <span class="spacer"></span>
              <button class="btn btn-sm" @click="reset">清空</button>
              <button class="btn btn-sm btn-pine" @click="save">加入队列</button>
            </div>
          </div>
          </template>

          <div v-if="mode === 'NOTICE'">
            <div class="field" style="margin-top: 12px">
              <label>公告要点</label>
              <textarea v-model="noticeTopic" class="textarea" rows="3"
                        placeholder="例如：下周一因校区消防演练，18:30 后的课程调整到 19:00，请家长提前 10 分钟接送。"></textarea>
            </div>
            <div class="field-row" style="margin-top: 10px">
              <div class="field">
                <label>推送对象</label>
                <select v-model="noticeAudience" class="select">
                  <option>全体家长</option><option>在读学员家长</option>
                  <option>试听家长</option><option>某个班级家长</option>
                </select>
              </div>
              <div class="field">
                <label>语气</label>
                <select v-model="noticeTone" class="select">
                  <option value="formal">正式通知</option><option value="warm">亲切口语</option>
                </select>
              </div>
            </div>
            <button class="btn btn-primary" style="margin-top: 12px"
                    :disabled="!noticeTopic.trim() || noticeLoading" @click="generateNotice">
              <Icon name="spark" :size="14" /> {{ noticeLoading ? '生成中…' : '生成三版公告' }}
            </button>

            <div v-if="notice.title || noticeLoading" class="stack" style="margin-top: 14px">
              <div v-if="noticeLoading" class="loading-inline"><span class="dot-pulse"></span>正在生成正式版、群版与朋友圈版…</div>
              <template v-else>
                <div class="field"><label>标题（可改）</label><input v-model="notice.title" class="input" /></div>
                <div class="field"><label>正式版公告</label><textarea v-model="notice.body" class="textarea" rows="7"></textarea></div>
                <div class="field"><label>家长群短版</label><textarea v-model="notice.shortBody" class="textarea" rows="3"></textarea></div>
                <div class="field"><label>朋友圈文案</label><textarea v-model="notice.momentText" class="textarea" rows="3"></textarea></div>
                <div class="row">
                  <span class="tag" :class="notice.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">
                    {{ notice.source === 'MODEL' ? '模型生成' : '基础文案' }}
                  </span>
                  <span class="spacer"></span>
                  <button class="btn btn-sm" @click="copyNotice('body')">复制正式版</button>
                  <button class="btn btn-sm" @click="copyNotice('shortBody')">复制群版</button>
                  <button class="btn btn-sm" @click="copyNotice('momentText')">复制朋友圈</button>
                </div>
              </template>
            </div>
          </div>
        </div>

        <div class="card">
          <div class="card-title">内容队列 <span class="spacer"></span>
            <div class="chip-tabs">
              <button v-for="f in filters" :key="f.value" :class="{ on: filter === f.value }" @click="filter = f.value">{{ f.label }}</button>
            </div>
          </div>
          <div class="content-list">
            <div v-for="c in filtered" :key="c.id" class="content-item">
              <div class="row">
                <span class="tag" :class="c.contentType === 'VIDEO' ? 'tag-cinnabar' : 'tag-plain'">{{ typeName(c.contentType) }}</span>
                <b class="small">{{ c.title }}</b>
                <span class="spacer"></span>
                <span class="tag" :class="statusClass(c.status)">{{ statusName(c.status) }}</span>
              </div>
              <p class="small muted script-preview">{{ plainText(c.script) }}</p>
              <div class="row" style="margin-top: 6px">
                <span class="small muted">{{ c.platform }} · {{ c.publishDate || '未发布' }}</span>
                <a v-if="c.publishUrl" :href="c.publishUrl" target="_blank" class="btn-link small">查看发布</a>
                <span class="spacer"></span>
                <span class="small muted" v-if="c.status === 'PUBLISHED'">播放 {{ c.views || 0 }} · 点赞 {{ c.likes || 0 }}</span>
                <button class="btn btn-sm" v-if="c.status === 'QUEUE'" @click="setStatus(c, 'PRODUCING')">开始制作</button>
                <button class="btn btn-sm btn-pine" v-if="c.status === 'PRODUCING'" @click="openPublish(c)">发布</button>
                <button class="btn btn-sm" v-if="c.status === 'PUBLISHED'" @click="openMetrics(c)">回填数据</button>
              </div>

              <div v-if="publishId === c.id" class="stack" style="margin-top: 8px">
                <input v-model="publishUrlDraft" class="input" placeholder="粘贴发布后的链接（可选）" />
                <div class="row">
                  <span class="spacer"></span>
                  <button class="btn btn-sm" @click="publishId = null">取消</button>
                  <button class="btn btn-sm btn-primary" @click="confirmPublish(c)">确认已发布</button>
                </div>
              </div>

              <div v-if="metricsId === c.id" class="field-row" style="margin-top: 8px">
                <div class="field"><label>播放量</label><input v-model.number="metricsForm.views" type="number" class="input" /></div>
                <div class="field"><label>点赞数</label><input v-model.number="metricsForm.likes" type="number" class="input" /></div>
                <div class="field" style="justify-content: flex-end">
                  <div class="row">
                    <button class="btn btn-sm" @click="metricsId = null">取消</button>
                    <button class="btn btn-sm btn-primary" @click="saveMetrics(c)">保存</button>
                  </div>
                </div>
              </div>
            </div>
            <div v-if="!filtered.length" class="empty">这个状态下还没有内容</div>
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-title">本周内容节奏</div>
        <div class="week">
          <div v-for="d in week" :key="d.day" class="week-day">
            <span class="small muted">{{ d.day }}</span>
            <div class="week-dot" :class="{ on: d.count > 0 }"></div>
            <span class="small mono">{{ d.count }}</span>
          </div>
        </div>
        <div class="info-line" style="margin-top: 14px">
          建议节奏：每周 3 条短视频 + 2 条朋友圈。短视频负责拉新，朋友圈负责承接咨询。
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const contents = ref([])
const topic = ref('')
const platform = ref('抖音')
const contentType = ref('VIDEO')
const draftTitle = ref('')
const draftScript = ref('')
const source = ref('')
const loading = ref(false)
const filter = ref('ALL')
const toast = ref('')
const publishId = ref(null)
const publishUrlDraft = ref('')
const metricsId = ref(null)
const metricsForm = reactive({ views: 0, likes: 0 })

const mode = ref('CONTENT')
const noticeTopic = ref('')
const noticeAudience = ref('全体家长')
const noticeTone = ref('formal')
const noticeLoading = ref(false)
const notice = reactive({ title: '', body: '', shortBody: '', momentText: '', source: '' })

const filters = [
  { value: 'ALL', label: '全部' },
  { value: 'QUEUE', label: '队列' },
  { value: 'PRODUCING', label: '制作中' },
  { value: 'PUBLISHED', label: '已发布' }
]

const published = computed(() => contents.value.filter((c) => c.status === 'PUBLISHED').length)
const queue = computed(() => contents.value.filter((c) => c.status !== 'PUBLISHED'))
const filtered = computed(() => (filter.value === 'ALL' ? contents.value : contents.value.filter((c) => c.status === filter.value)))

const week = computed(() => {
  const names = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
  return names.map((day) => ({
    day,
    count: contents.value.filter((c) => c.publishDate && dayName(c.publishDate) === day).length
  }))
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const plainText = (text) => String(text || '').replace(/\\n/g, '\n')

const typeName = (t) => ({ VIDEO: '口播', ARTICLE: '图文', SCRIPT: '朋友圈' }[t] || t)
const statusName = (s) => ({ QUEUE: '队列', PRODUCING: '制作中', PUBLISHED: '已发布' }[s] || s)
const statusClass = (s) => ({ PUBLISHED: 'tag-jade', PRODUCING: 'tag-amber', QUEUE: 'tag-plain' }[s] || 'tag-plain')

const dayName = (date) => {
  const d = new Date(date)
  return ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][d.getDay()]
}

const load = async () => {
  try {
    contents.value = await api.contents({})
  } catch (e) {
    notify(e.message)
  }
}

const generate = async () => {
  loading.value = true
  draftTitle.value = ''
  draftScript.value = ''
  try {
    const data = await api.aiMarketingScript({ topic: topic.value, platform: platform.value, contentType: contentType.value })
    draftTitle.value = data.title
    draftScript.value = data.script
    source.value = data.source
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const save = async () => {
  try {
    await api.saveContent({
      title: draftTitle.value,
      contentType: contentType.value,
      platform: platform.value,
      script: draftScript.value
    })
    notify('已加入内容队列')
    reset()
    load()
  } catch (e) {
    notify(e.message)
  }
}

const reset = () => {
  draftTitle.value = ''
  draftScript.value = ''
  topic.value = ''
}

const generateNotice = async () => {
  if (!noticeTopic.value.trim()) return
  noticeLoading.value = true
  try {
    const data = await api.aiAnnouncement({
      topic: noticeTopic.value.trim(),
      audience: noticeAudience.value,
      tone: noticeTone.value
    })
    notice.title = data.title || ''
    notice.body = data.body || ''
    notice.shortBody = data.shortBody || ''
    notice.momentText = data.momentText || ''
    notice.source = data.source || ''
  } catch (e) {
    notify(e.message)
  } finally {
    noticeLoading.value = false
  }
}

const copyNotice = async (field) => {
  const text = notice[field] || ''
  try {
    await navigator.clipboard.writeText(text)
    notify('已复制，可直接发送')
  } catch (e) {
    notify(text)
  }
}

const setStatus = async (content, status) => {
  try {
    await api.updateContentStatus(content.id, status)
    notify('状态已更新')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const openPublish = (content) => {
  publishId.value = content.id
  publishUrlDraft.value = content.publishUrl || ''
}

const confirmPublish = async (content) => {
  try {
    await api.updateContentStatus(content.id, 'PUBLISHED', publishUrlDraft.value)
    publishId.value = null
    publishUrlDraft.value = ''
    notify('已标记发布，记得回填播放与点赞数据')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const openMetrics = (content) => {
  metricsId.value = content.id
  metricsForm.views = content.views || 0
  metricsForm.likes = content.likes || 0
}

const saveMetrics = async (content) => {
  try {
    await api.contentMetrics(content.id, { views: metricsForm.views, likes: metricsForm.likes })
    metricsId.value = null
    notify('数据已回填')
    load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(load)
</script>

<style scoped>
.content-list { display: flex; flex-direction: column; gap: 10px; margin-top: 12px; }
.content-item { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 11px 13px; background: #fff; }
.script-preview { margin-top: 4px; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; white-space: pre-line; }
.week { display: flex; flex-direction: column; gap: 9px; margin-top: 14px; }
.week-day { display: grid; grid-template-columns: 40px 1fr 24px; align-items: center; gap: 10px; }
.week-dot { height: 8px; border-radius: 4px; background: var(--c-surface-3); }
.week-dot.on { background: linear-gradient(90deg, var(--cinnabar), var(--seal-border)); }
</style>
