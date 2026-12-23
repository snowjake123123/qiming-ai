<template>
  <div class="m-page">
    <div class="m-card" style="padding: 10px 12px">
      <div class="row" style="gap: 8px; flex-wrap: wrap">
        <div class="seg">
          <button :class="{ on: filter.mine }" @click="setMine(true)">我的改版</button>
          <button :class="{ on: !filter.mine && filter.visibility === 'ALL' }" @click="setVisibility('ALL')">全部</button>
          <button :class="{ on: filter.visibility === 'PLATFORM' }" @click="setVisibility('PLATFORM')">公海</button>
          <button :class="{ on: filter.visibility === 'ORG' }" @click="setVisibility('ORG')">私海</button>
        </div>
      </div>
      <div class="row" style="gap: 8px; margin-top: 9px">
        <input v-model="filter.keyword" class="input" style="flex: 1" placeholder="搜索课件" @keyup.enter="load" />
        <button class="btn btn-sm" @click="load">搜索</button>
      </div>
      <div class="small muted" style="margin-top: 7px">课件只在线播放，不能下载；支持白板批注与 PPT 内嵌音视频，画面带本人水印</div>
    </div>

    <div class="m-list" style="margin-top: 10px">
      <div v-for="item in items" :key="item.id" class="m-row cw-item">
        <div class="cw-thumb" @click="play(item)">
          <img v-if="item.baseVersion" :src="api.coursewareCoverUrl(item.id)" :alt="item.title" />
          <span v-else class="cw-thumb-empty">待上线</span>
        </div>
        <div class="cw-info" @click="play(item)">
          <b>{{ item.title }}</b>
          <span class="small muted">
            {{ item.visibility === 'PLATFORM' ? '平台公海' : '机构私海' }}
            · {{ item.pageCount || 0 }} 页
            · 基线 v{{ item.baseVersion?.versionNo || '-' }}
          </span>
          <span v-if="item.myVersion" class="small muted amber">
            我的版本 v{{ item.myVersion.versionNo }} · {{ statusText(item.myVersion.status) }}
          </span>
          <span v-else-if="item.pendingReview" class="small muted amber">有 {{ item.pendingReview }} 个改版在审核</span>
        </div>
        <div class="cw-actions">
          <button class="btn btn-sm btn-pine" @click="play(item)">上课</button>
          <button v-if="auth.user?.role === 'TEACHER' && item.canDerive" class="btn btn-sm" @click="openDerive(item)">改版</button>
        </div>
      </div>
      <div v-if="!loading && !items.length" class="m-card empty" style="margin-top: 4px">
        <b>{{ filter.mine ? '还没有做过改版' : '暂无可用的在线课件' }}</b>
        {{ filter.mine ? '在课件上点「改版」，基于基线复制一版，加上自己的讲授备注再提交审核' : '等校长上传机构课件后就能在这里直接上课' }}
      </div>
    </div>

    <Teleport to="body">
      <div v-if="deriveOpen" class="sheet-mask" @click.self="deriveOpen = false">
        <div class="sheet">
          <div class="sheet-grip"></div>
          <b style="font-size: 16px">基于基线做个人改版</b>
          <div class="small muted" style="margin-top: 6px">{{ deriveTarget?.title }}</div>
          <div class="seg" style="margin-top: 12px">
            <button :class="{ on: deriveForm.mode === 'COPY' }" @click="deriveForm.mode = 'COPY'">复制基线加备注</button>
            <button :class="{ on: deriveForm.mode === 'REPLACE' }" @click="deriveForm.mode = 'REPLACE'">上传替换文件</button>
          </div>
          <div v-if="deriveForm.mode === 'REPLACE'" class="row" style="gap: 8px; margin-top: 12px">
            <button class="btn btn-sm" :disabled="uploading" @click="pickFile">
              {{ uploading ? '转换中…' : '选择 PDF / PPT / PPTX' }}
            </button>
            <span class="small muted">{{ deriveFileTip }}</span>
            <input ref="fileInput" type="file" accept=".pdf,.ppt,.pptx,.pptm,.ppsx,image/*" hidden @change="onFile" />
          </div>
          <textarea v-model="deriveForm.note" class="input" rows="3" style="margin-top: 12px"
                    placeholder="这次改了什么？例如：补充热身游戏、放慢节奏"></textarea>
          <button class="btn btn-pine btn-block" style="margin-top: 12px" :disabled="deriving" @click="submitDerive">
            {{ deriving ? '创建中…' : '创建我的改版' }}
          </button>
          <div class="small muted" style="margin-top: 8px">改版只在你自己的账号里，提交后由教研审核，通过才成为机构新基线。</div>
        </div>
      </div>
    </Teleport>

    <CoursewarePlayer :visible="player.visible" :courseware-id="player.coursewareId" :version-id="player.versionId"
                      @close="player.visible = false" />

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import CoursewarePlayer from '../../components/CoursewarePlayer.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const items = ref([])
const loading = ref(false)
const uploading = ref(false)
const toast = ref('')
const filter = reactive({ keyword: '', visibility: 'ALL', mine: false })
const player = reactive({ visible: false, coursewareId: null, versionId: null })
const deriveOpen = ref(false)
const deriveTarget = ref(null)
const deriveForm = reactive({ mode: 'COPY', token: '', sourceName: '', note: '' })
const deriveFileTip = ref('可上传改版后的 PDF / PPT')
const deriving = ref(false)
const fileInput = ref(null)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const statusText = (status) => ({
  DRAFT: '草稿', REVIEW: '待审核', APPROVED: '已通过', REJECTED: '已驳回', ARCHIVED: '已归档'
}[status] || status)

const load = async () => {
  loading.value = true
  try {
    const data = await api.coursewares({
      keyword: filter.keyword || undefined,
      visibility: filter.visibility,
      mine: filter.mine ? 'true' : undefined
    })
    items.value = data.items || []
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const setVisibility = (value) => {
  filter.mine = false
  filter.visibility = value
  load()
}

const setMine = (value) => {
  filter.mine = value
  load()
}

const play = (item) => {
  if (!item.baseVersion && !item.myVersion) {
    notify('该课件还没有可用版本')
    return
  }
  player.coursewareId = item.id
  player.versionId = item.myVersion?.id || null
  player.visible = true
}

const openDerive = (item) => {
  deriveTarget.value = item
  Object.assign(deriveForm, { mode: 'COPY', token: '', sourceName: '', note: '' })
  deriveFileTip.value = '可上传改版后的 PDF / PPT'
  deriveOpen.value = true
}

const pickFile = () => fileInput.value?.click()

const onFile = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  uploading.value = true
  deriveFileTip.value = `${file.name} · 转换中…`
  try {
    const data = await api.uploadCourseware(file)
    deriveForm.token = data.token
    deriveForm.sourceName = data.sourceName || file.name
    deriveFileTip.value = `已转换 ${data.pageCount} 页`
  } catch (e) {
    deriveFileTip.value = e.message
    deriveForm.token = ''
  } finally {
    uploading.value = false
  }
}

const submitDerive = async () => {
  if (!deriveTarget.value) return
  if (deriveForm.mode === 'REPLACE' && !deriveForm.token) {
    notify('请先上传替换文件')
    return
  }
  deriving.value = true
  try {
    const version = await api.deriveCourseware(deriveTarget.value.id, {
      mode: deriveForm.mode,
      token: deriveForm.token || undefined,
      note: deriveForm.note.trim(),
      sourceName: deriveForm.sourceName || undefined
    })
    deriveOpen.value = false
    notify(`已生成改版 v${version.versionNo}，可在电脑端提交审核`)
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    deriving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.cw-item { align-items: flex-start; gap: 10px; flex-wrap: wrap; }
.cw-thumb { width: 72px; height: 52px; flex: none; border-radius: 8px; overflow: hidden; background: linear-gradient(135deg, var(--pine-hover), var(--jade)); display: grid; place-items: center; }
.cw-thumb img { width: 100%; height: 100%; object-fit: cover; object-position: top center; }
.cw-thumb-empty { font-size: 10px; color: rgba(255,255,255,.75); }
.cw-info { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.cw-info b { font-size: 14px; color: var(--ink); line-height: 1.35; }
.cw-info .amber { color: var(--amber, #B7791F); }
.cw-actions { display: flex; gap: 6px; }
</style>
