<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">课件库</div>
        <div class="page-sub">
          课件只在线播放、原文件永不下发；支持在线轻编辑、PPT/PPTX 内嵌音视频、AI 改版建议，改版需教研审核通过后才成为机构新基线
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load">刷新</button>
        <button v-if="isManager" class="btn btn-sm btn-primary" @click="openCreate">上传课件</button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="课件模块" />

    <div class="stat-strip">
      <div class="stat"><span>课件总数</span><b>{{ stats.total || 0 }}</b></div>
      <div class="stat"><span>平台公海</span><b>{{ stats.platform || 0 }}</b></div>
      <div class="stat"><span>机构私海</span><b>{{ stats.org || 0 }}</b></div>
      <div class="stat warn"><span>待审核改版</span><b>{{ stats.pendingReview || 0 }}</b></div>
    </div>

    <div class="card pad-sm" style="margin-bottom: 14px">
      <div class="row" style="gap: 10px; flex-wrap: wrap">
        <div class="seg">
          <button :class="{ on: filter.mine }" @click="setMine(true)">我的改版</button>
          <button :class="{ on: !filter.mine && filter.visibility === 'ALL' }" @click="setVisibility('ALL')">全部</button>
          <button :class="{ on: !filter.mine && filter.visibility === 'PLATFORM' }" @click="setVisibility('PLATFORM')">平台公海</button>
          <button :class="{ on: !filter.mine && filter.visibility === 'ORG' }" @click="setVisibility('ORG')">机构私海</button>
        </div>
        <input v-model="filter.keyword" class="input" style="width: 220px" placeholder="搜索课件名称"
               @keyup.enter="load" />
        <button class="btn btn-sm" @click="load">搜索</button>
        <span class="spacer"></span>
        <span class="small muted">点课件卡片「在线编辑」即可在线改版，无需下载原文件；支持 PDF / PPT / PPTX / 图片与内嵌音视频</span>
      </div>
    </div>

    <div class="cw-grid">
      <div v-for="item in items" :key="item.id" class="card cw-card">
        <div class="cw-cover" @click="play(item, canPreview(item))">
          <img v-if="item.baseVersion" :src="api.coursewareCoverUrl(item.id)" :alt="item.title" loading="lazy" />
          <div v-else class="cw-cover-empty">待上线</div>
          <span class="cw-badge" :class="item.visibility === 'PLATFORM' ? 'platform' : 'org'">
            {{ item.visibility === 'PLATFORM' ? '平台公海' : '机构私海' }}
          </span>
          <span v-if="item.pendingReview > 0" class="cw-badge review">待审 {{ item.pendingReview }}</span>
          <span class="cw-play">{{ canPreview(item) ? '▶ 免费预览' : '▶ 在线授课' }}</span>
        </div>
        <div class="cw-body">
          <div class="cw-name">{{ item.title }}</div>
          <div class="cw-tags">
            <span v-if="item.subject" class="tag tag-plain">{{ item.subject }}</span>
            <span v-if="item.stage" class="tag tag-plain">{{ item.stage }}</span>
            <span v-if="item.pageCount" class="tag tag-plain">{{ item.pageCount }} 页</span>
            <span v-if="item.baseVersion" class="tag tag-plain">基线 v{{ item.baseVersion.versionNo }}</span>
            <span v-if="item.sourceCoursewareId" class="tag tag-plain">公海导入</span>
          </div>
          <div class="cw-meta small muted">
            <template v-if="item.myVersion">
              我的版本 v{{ item.myVersion.versionNo }} · {{ statusText(item.myVersion.status) }}
            </template>
            <template v-else-if="item.baseVersion">
              更新于 {{ (item.baseVersion.createdAt || '').slice(0, 10) }} · {{ item.baseVersion.createdByName || '教研' }}
            </template>
            <template v-else>暂无可用版本</template>
          </div>
          <div class="cw-actions">
            <button class="btn btn-sm btn-primary" :disabled="!item.baseVersion"
                    @click="play(item, canPreview(item))">{{ canPreview(item) ? '免费预览' : '上课' }}</button>
            <button v-if="canOnlineEdit(item)" class="btn btn-sm btn-pine" :disabled="editingItemId === item.id"
                    @click="startEdit(item)">
              {{ editingItemId === item.id ? '创建改版中…' : '在线编辑' }}
            </button>
            <button v-if="!isManager && item.canDerive" class="btn btn-sm"
                    @click="openDerive(item)">改版</button>
            <button class="btn btn-sm" @click="openVersions(item)">版本</button>
            <button v-if="item.canManage" class="btn btn-sm btn-ghost" @click="openGrants(item)">授权</button>
            <button v-if="isManager && item.visibility === 'PLATFORM'" class="btn btn-sm btn-ghost"
                    @click="cloneToOrg(item)">导入私海</button>
            <button v-if="item.canManage" class="btn btn-sm btn-ghost danger" @click="removeCourseware(item)">
              删除
            </button>
          </div>
        </div>
      </div>
      <div v-if="!loading && !items.length" class="card empty" style="grid-column: 1 / -1">
        <b>{{ filter.mine ? '还没有做过改版' : '课件库还是空的' }}</b>
        {{ filter.mine ? '在课件卡片上点「改版」，基于基线复制一版，在线编辑增删页、文字贴片与备注后再提交教研审核'
          : (isManager ? '点右上角「上传课件」，支持 PDF / PPT / PPTX，老师就能在线授课且原文件无法下载'
            : '等校长上传机构基线课件后，这里就会显示可用课件') }}
      </div>
    </div>

    <!-- 上传课件 -->
    <Drawer :open="createOpen" title="上传课件" @close="createOpen = false">
      <div class="stack">
        <div class="field"><label>课件名称</label><input v-model="createForm.title" class="input" placeholder="例如：剑桥少儿英语 Unit 3 课堂课件" /></div>
        <div class="row" style="gap: 10px">
          <div class="field" style="flex: 1"><label>学科</label><input v-model="createForm.subject" class="input" placeholder="英语 / 数学 / 语文" /></div>
          <div class="field" style="flex: 1"><label>阶段</label><input v-model="createForm.stage" class="input" placeholder="启蒙 / 进阶 / 冲刺" /></div>
        </div>
        <div v-if="auth.user?.platformAdmin" class="field">
          <label>归属</label>
          <select v-model="createForm.visibility" class="select">
            <option value="ORG">本机构私海（仅本机构可用）</option>
            <option value="PLATFORM">平台公海（所有机构可选择使用）</option>
          </select>
        </div>
        <div class="field"><label>课件说明（选填）</label><textarea v-model="createForm.description" class="input" rows="2" placeholder="适用班型、上课要点"></textarea></div>
        <div class="field">
          <label>课件文件</label>
          <div class="row">
            <button class="btn btn-sm" :disabled="uploading" @click="pickCreateFile">
              {{ uploading ? '转换中…' : '选择 PDF / PPT / PPTX' }}
            </button>
            <span class="small muted">{{ createFileTip }}</span>
          </div>
          <input ref="createFileInput" type="file" accept=".pdf,.ppt,.pptx,.pptm,.ppsx,image/*" hidden @change="onCreateFile" />
        </div>
        <div v-if="createPreview.length" class="preview-strip">
          <img v-for="(url, index) in createPreview" :key="index" :src="api.coursewarePreviewUrl(url)" alt="预览页" />
          <span class="small muted">共 {{ createForm.pageCount }} 页 · 右侧为前几页预览</span>
        </div>
        <button class="btn btn-primary btn-block" :disabled="creating || !createForm.token" @click="submitCreate">
          {{ creating ? '创建中…' : '创建课件并设为基线' }}
        </button>
        <div class="small muted">
          原文件只留在服务器留档，老师端只能看到带水印的页图，无法下载。PPT/PPTX 会自动转成逐页图片；PPTX 内嵌音视频会提取到受控目录，在授课器里按页播放。特殊字体缺失时可能被替换为系统字体。
        </div>
      </div>
    </Drawer>

    <!-- 版本管理 -->
    <Drawer :open="versionsOpen" title="版本与审核" width="640px" @close="versionsOpen = false">
      <div v-if="current" class="stack">
        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <b style="font-size: 15px">{{ current.title }}</b>
          <span class="tag tag-plain">{{ current.visibility === 'PLATFORM' ? '平台公海' : '机构私海' }}</span>
          <span class="spacer"></span>
          <span class="small muted">当前基线：v{{ baseVersionNo }}</span>
        </div>
        <div v-if="current.canManage" class="row" style="gap: 8px; flex-wrap: wrap">
          <button class="btn btn-sm" :disabled="uploading" @click="pickVersionFile">
            {{ uploading ? '转换中…' : '上传新基线版本' }}
          </button>
          <span class="small muted">{{ versionFileTip }}</span>
          <input ref="versionFileInput" type="file" accept=".pdf,.ppt,.pptx,image/*" hidden @change="onVersionFile" />
        </div>
        <div class="version-list">
          <div v-for="v in current.versions" :key="v.id" class="version-row">
            <div class="version-main">
              <div class="row" style="gap: 7px; flex-wrap: wrap">
                <b>v{{ v.versionNo }}</b>
                <span class="tag" :class="statusTone(v.status)">{{ statusText(v.status) }}</span>
                <span class="tag tag-plain">{{ v.ownerType === 'BASE' ? '基线' : '个人改版' }}</span>
                <span v-if="v.id === current.latestBaseVersionId" class="tag tag-cinnabar">当前基线</span>
                <span class="small muted">{{ v.pageCount }} 页 · {{ v.createdByName || '' }}
                  {{ (v.createdAt || '').slice(0, 16).replace('T', ' ') }}</span>
              </div>
              <div v-if="v.reviewComment" class="small muted" style="margin-top: 4px">
                审核意见：{{ v.reviewComment }}
              </div>
              <div v-if="v.note" class="small muted" style="margin-top: 2px">说明：{{ v.note }}</div>
            </div>
            <div class="version-actions">
              <button class="btn btn-sm" @click="playVersion(v)">播放</button>
              <button v-if="canEditVersion(v)" class="btn btn-sm btn-primary" @click="openEditor(v.id)">在线编辑</button>
              <button v-if="canSubmit(v)" class="btn btn-sm" @click="submitVersion(v)">提交审核</button>
              <button v-if="canRollback(v)" class="btn btn-sm btn-ghost" @click="rollback(v)">设为基线</button>
            </div>
          </div>
          <div v-if="!current.versions?.length" class="small muted">还没有版本记录</div>
        </div>
        <div v-if="current.canManage" class="row">
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost danger" @click="archiveCourseware">删除该课件</button>
        </div>
      </div>
    </Drawer>

    <!-- 个人改版 -->
    <Drawer :open="deriveOpen" title="基于基线做个人改版" @close="deriveOpen = false">
      <div v-if="deriveTarget" class="stack">
        <div class="small muted">
          基线课件不会被改动：你的改版只在你自己的账号里，审核通过后才会成为机构新基线。
        </div>
        <div class="seg">
          <button :class="{ on: deriveForm.mode === 'COPY' }" @click="deriveForm.mode = 'COPY'">复制基线后加备注</button>
          <button :class="{ on: deriveForm.mode === 'REPLACE' }" @click="deriveForm.mode = 'REPLACE'">上传替换文件</button>
        </div>
        <div v-if="deriveForm.mode === 'REPLACE'" class="field">
          <label>替换用的课件文件</label>
          <div class="row">
            <button class="btn btn-sm" :disabled="uploading" @click="pickDeriveFile">
              {{ uploading ? '转换中…' : '选择 PDF / PPT' }}
            </button>
            <span class="small muted">{{ deriveFileTip }}</span>
          </div>
          <input ref="deriveFileInput" type="file" accept=".pdf,.ppt,.pptx,image/*" hidden @change="onDeriveFile" />
        </div>
        <div class="field">
          <label>本次改版说明</label>
          <textarea v-model="deriveForm.note" class="input" rows="3"
                    placeholder="例如：补充了 Unit 3 的课堂游戏环节，节奏放慢给基础班"></textarea>
        </div>
        <button class="btn btn-primary btn-block" :disabled="deriving" @click="submitDerive">
          {{ deriving ? '创建中…' : '创建我的改版版本' }}
        </button>
      </div>
    </Drawer>

    <!-- 授权 -->
    <Drawer :open="grantsOpen" title="课件授权" width="620px" @close="grantsOpen = false">
      <div v-if="current" class="stack">
        <div class="small muted">
          不配置授权时默认全机构老师可用；一旦配置，就只看授权对象、有效期限与「可改版」开关。
        </div>
        <div class="grant-form">
          <select v-model="grantForm.targetType" class="select" style="width: 130px">
            <option value="ORG">全机构</option>
            <option value="CAMPUS">指定校区</option>
            <option value="ROLE">全部老师</option>
            <option value="USER">指定老师</option>
          </select>
          <select v-if="grantForm.targetType === 'CAMPUS'" v-model.number="grantForm.targetId" class="select" style="width: 150px">
            <option :value="null">选择校区</option>
            <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
          </select>
          <select v-if="grantForm.targetType === 'USER'" v-model.number="grantForm.targetId" class="select" style="width: 150px">
            <option :value="null">选择老师</option>
            <option v-for="s in staffList" :key="s.id" :value="s.id">{{ s.name }}</option>
          </select>
          <label class="check"><input v-model="grantForm.canTeach" type="checkbox" /> 可授课</label>
          <label class="check"><input v-model="grantForm.canEdit" type="checkbox" /> 可改版</label>
          <input v-model="grantForm.expireAt" type="date" class="input" style="width: 150px" />
          <button class="btn btn-sm btn-primary" :disabled="grantSaving" @click="addGrant">添加授权</button>
        </div>
        <div class="version-list">
          <div v-for="g in current.grants" :key="g.id" class="version-row">
            <div class="version-main">
              <div class="row" style="gap: 7px; flex-wrap: wrap">
                <b>{{ grantTargetText(g) }}</b>
                <span class="tag tag-plain">{{ g.canTeach ? '可授课' : '不可授课' }}</span>
                <span class="tag tag-plain">{{ g.canEdit ? '可改版' : '仅使用' }}</span>
                <span class="small muted">{{ g.expireAt ? `有效期至 ${String(g.expireAt).slice(0, 10)}` : '长期有效' }}</span>
              </div>
            </div>
            <button class="btn btn-sm btn-ghost danger" @click="removeGrant(g)">取消</button>
          </div>
          <div v-if="!current.grants?.length" class="small muted">当前未配置授权，全机构老师默认可用。</div>
        </div>
      </div>
    </Drawer>

    <CoursewarePlayer :visible="player.visible" :courseware-id="player.coursewareId" :version-id="player.versionId"
                      :editable="player.editable" :preview="player.preview" @close="closePlayer" />

    <CoursewareEditor :visible="editor.visible" :version-id="editor.versionId"
                      @close="onEditorClose" @saved="onEditorSaved" />

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import CoursewarePlayer from '../../components/CoursewarePlayer.vue'
import CoursewareEditor from '../../components/CoursewareEditor.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

// 课件库 / 教研审核 / 访问日志原本是三个菜单，合并成一个模块用页签切换
const moduleTabs = [
  { label: '课件库', to: '/pc/coursewares' },
  { label: '教研审核', to: '/pc/courseware-review', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { label: '访问日志', to: '/pc/courseware-logs', roles: ['BOSS', 'PLATFORM_ADMIN'] }
]

const auth = useAuthStore()
const items = ref([])
const stats = ref({})
const loading = ref(false)
const uploading = ref(false)
const toast = ref('')
const filter = reactive({ keyword: '', visibility: 'ALL', mine: false })

const createOpen = ref(false)
const createFileInput = ref(null)
const createForm = reactive({ title: '', subject: '', stage: '', description: '', visibility: 'ORG', token: '', pageCount: 0, sourceName: '' })
const createPreview = ref([])
const createFileTip = ref('支持 PDF / PPT / PPTX / 图片；PPTX 内嵌音视频自动提取')
const creating = ref(false)

const versionsOpen = ref(false)
const versionFileInput = ref(null)
const versionFileTip = ref('上传后立即成为新基线版本，旧基线自动归档')
const current = ref(null)

const deriveOpen = ref(false)
const deriveTarget = ref(null)
const deriveFileInput = ref(null)
const deriveFileTip = ref('可上传改版后的 PDF / PPT / PPTX')
const deriveForm = reactive({ mode: 'COPY', token: '', pageCount: 0, sourceName: '', note: '' })
const deriving = ref(false)

const grantsOpen = ref(false)
const campuses = ref([])
const staffList = ref([])
const grantForm = reactive({ targetType: 'ORG', targetId: null, canTeach: true, canEdit: true, expireAt: '' })
const grantSaving = ref(false)

const player = reactive({ visible: false, coursewareId: null, versionId: null, editable: false, preview: false })
const editor = reactive({ visible: false, versionId: null })
const editingItemId = ref(null)

// 课件库菜单负责查看 / 授课 / 在线改版；勾选了「教研审核」菜单才显示上传、审核、授权等管理能力
const isManager = computed(() => {
  if (['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role)) return true
  return Array.isArray(auth.user?.menus) && auth.user.menus.includes('/pc/courseware-review')
})
const baseVersionNo = computed(() => {
  if (!current.value) return '-'
  const base = current.value.versions?.find((v) => v.id === current.value.latestBaseVersionId)
  return base ? base.versionNo : '-'
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2600)
}

const load = async () => {
  loading.value = true
  try {
    const data = await api.coursewares({
      keyword: filter.keyword || undefined,
      visibility: filter.visibility,
      mine: filter.mine ? 'true' : undefined
    })
    items.value = data.items || []
    stats.value = data.stats || {}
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
  // 与「全部 / 平台公海 / 机构私海」互斥，避免两个筛选同时高亮
  if (value) filter.visibility = 'ALL'
  load()
}

const statusText = (status) => ({
  DRAFT: '草稿', REVIEW: '待审核', APPROVED: '已通过', REJECTED: '已驳回', ARCHIVED: '已归档'
}[status] || status)

const statusTone = (status) => ({
  DRAFT: 'tag-plain', REVIEW: 'tag-amber', APPROVED: 'tag-jade', REJECTED: 'tag-cinnabar', ARCHIVED: 'tag-plain'
}[status] || 'tag-plain')

// 平台公海未授权时可免费预览，上课仍需授权
const canPreview = (item) => item.visibility === 'PLATFORM' && !item.canTeach

const play = (item, preview) => {
  player.coursewareId = item.id
  player.versionId = item.myVersion && item.myVersion.id ? item.myVersion.id : null
  player.editable = false
  player.preview = preview === true
  player.visible = true
}

const playVersion = (version) => {
  if (!current.value) return
  player.coursewareId = current.value.id
  player.versionId = version.id
  player.editable = false
  player.visible = true
}

const openEditor = (versionId) => {
  if (!versionId) return
  editor.versionId = versionId
  editor.visible = true
}

const hasEditableDraft = (item) => item.myVersion
  && ['DRAFT', 'REJECTED'].includes(item.myVersion.status)
  && item.myVersion.createdBy === auth.user?.id

const canOnlineEdit = (item) => hasEditableDraft(item) || !!item.canDerive

// 点「在线编辑」：有草稿/驳回版本直接进编辑器；没有则先基于基线复制一份个人改版再进入
const startEdit = async (item) => {
  if (editingItemId.value) return
  if (hasEditableDraft(item)) {
    openEditor(item.myVersion.id)
    return
  }
  editingItemId.value = item.id
  try {
    const version = await api.deriveCourseware(item.id, { mode: 'COPY', note: '' })
    notify(`已基于基线创建个人改版 v${version.versionNo}，可直接在线编辑`)
    await load()
    openEditor(version.id)
  } catch (e) {
    notify(e.message)
  } finally {
    editingItemId.value = null
  }
}

const onEditorSaved = () => {
  load()
}

const onEditorClose = async () => {
  editor.visible = false
  load()
  if (versionsOpen.value && current.value?.id) {
    await openVersions({ id: current.value.id }, true)
  }
}

const closePlayer = () => {
  player.visible = false
  if (versionsOpen.value && current.value?.id) openVersions({ id: current.value.id }, true)
  load()
}

const openCreate = () => {
  Object.assign(createForm, { title: '', subject: '', stage: '', description: '', visibility: 'ORG', token: '', pageCount: 0, sourceName: '' })
  createPreview.value = []
  createFileTip.value = '支持 PDF / PPT / PPTX / 图片；PPTX 内嵌音视频自动提取'
  createOpen.value = true
}

const pickCreateFile = () => createFileInput.value?.click()

const onCreateFile = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  uploading.value = true
  createFileTip.value = `${file.name} · 正在转换…`
  try {
    const data = await api.uploadCourseware(file)
    createForm.token = data.token
    createForm.pageCount = data.pageCount
    createForm.sourceName = data.sourceName || file.name
    createPreview.value = (data.pages || []).slice(0, 6)
    if (!createForm.title) createForm.title = (file.name || '').replace(/\.[^.]+$/, '')
    createFileTip.value = `已转换 ${data.pageCount} 页` + (data.mediaCount ? ` · 提取 ${data.mediaCount} 个内嵌音视频` : '')
  } catch (e) {
    createFileTip.value = e.message
    createForm.token = ''
    createPreview.value = []
  } finally {
    uploading.value = false
  }
}

const submitCreate = async () => {
  if (!createForm.title.trim()) {
    notify('请填写课件名称')
    return
  }
  if (!createForm.token) {
    notify('请先上传并完成转换')
    return
  }
  creating.value = true
  try {
    await api.createCourseware({
      title: createForm.title.trim(),
      subject: createForm.subject.trim(),
      stage: createForm.stage.trim(),
      description: createForm.description.trim(),
      visibility: createForm.visibility,
      token: createForm.token,
      sourceName: createForm.sourceName
    })
    createOpen.value = false
    notify('课件已上线，老师端可直接在线授课')
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    creating.value = false
  }
}

const openVersions = async (item, keepOpen) => {
  if (!keepOpen) versionsOpen.value = true
  try {
    current.value = await api.courseware(item.id)
  } catch (e) {
    notify(e.message)
  }
}

const pickVersionFile = () => versionFileInput.value?.click()

const onVersionFile = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file || !current.value) return
  uploading.value = true
  versionFileTip.value = `${file.name} · 正在转换…`
  try {
    const data = await api.uploadCourseware(file)
    await api.addCoursewareVersion(current.value.id, {
      token: data.token,
      note: `上传新基线（${data.pageCount} 页）`,
      sourceName: data.sourceName || file.name
    })
    versionFileTip.value = '已更新基线版本'
    await openVersions({ id: current.value.id }, true)
    notify('已生成新的基线版本')
    load()
  } catch (e) {
    versionFileTip.value = e.message
  } finally {
    uploading.value = false
  }
}

const canEditVersion = (v) => ['DRAFT', 'REJECTED'].includes(v.status)
  && (v.createdBy === auth.user?.id || current.value?.canManage)
const canSubmit = (v) => ['DRAFT', 'REJECTED'].includes(v.status) && v.createdBy === auth.user?.id
const canRollback = (v) => current.value?.canManage && v.ownerType === 'BASE'
  && v.id !== current.value?.latestBaseVersionId

const submitVersion = async (version) => {
  try {
    await api.submitCourseware(version.id)
    notify('已提交教研审核')
    await openVersions({ id: current.value.id }, true)
    load()
  } catch (e) {
    notify(e.message)
  }
}

const rollback = async (version) => {
  try {
    await api.rollbackCourseware(current.value.id, version.id)
    notify(`已回滚到 v${version.versionNo}`)
    await openVersions({ id: current.value.id }, true)
    load()
  } catch (e) {
    notify(e.message)
  }
}

const removeCourseware = async (item) => {
  if (!window.confirm(`删除「${item.title}」？删除后老师和教研审核都看不到它，本机构可以重新从公海导入。`)) return
  try {
    await api.deleteCourseware(item.id)
    notify('课件已删除')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const archiveCourseware = async () => {
  if (!current.value) return
  if (!window.confirm(`删除「${current.value.title}」后老师将无法再打开，确定吗？`)) return
  try {
    await api.deleteCourseware(current.value.id)
    versionsOpen.value = false
    notify('课件已删除')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const cloneToOrg = async (item) => {
  try {
    await api.cloneCourseware(item.id)
    notify('已导入到本机构私海，可继续改成自己的基线')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const openDerive = (item) => {
  deriveTarget.value = item
  Object.assign(deriveForm, { mode: 'COPY', token: '', pageCount: 0, sourceName: '', note: '' })
  deriveFileTip.value = '可上传改版后的 PDF / PPT / PPTX'
  deriveOpen.value = true
}

const pickDeriveFile = () => deriveFileInput.value?.click()

const onDeriveFile = async (event) => {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file) return
  uploading.value = true
  deriveFileTip.value = `${file.name} · 正在转换…`
  try {
    const data = await api.uploadCourseware(file)
    deriveForm.token = data.token
    deriveForm.pageCount = data.pageCount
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
    notify(`已生成我的改版 v${version.versionNo}，可直接在线编辑`)
    await openVersions({ id: deriveTarget.value.id })
    load()
    openEditor(version.id)
  } catch (e) {
    notify(e.message)
  } finally {
    deriving.value = false
  }
}

const openGrants = async (item) => {
  grantsOpen.value = true
  try {
    current.value = await api.courseware(item.id)
    Object.assign(grantForm, { targetType: 'ORG', targetId: null, canTeach: true, canEdit: true, expireAt: '' })
    if (!campuses.value.length) {
      const data = await api.campuses()
      campuses.value = data.items || []
    }
    if (!staffList.value.length) {
      const data = await api.staff()
      staffList.value = (data.items || []).filter((s) => s.role === 'TEACHER')
    }
  } catch (e) {
    notify(e.message)
  }
}

const grantTargetText = (grant) => {
  if (grant.targetType === 'ORG') return '全机构'
  if (grant.targetType === 'ROLE') return '全部老师'
  if (grant.targetType === 'CAMPUS') {
    const campus = campuses.value.find((c) => c.id === grant.targetId)
    return `校区：${campus ? campus.name : grant.targetId}`
  }
  return `老师：${grant.targetName || grant.targetId}`
}

const addGrant = async () => {
  if (!current.value) return
  grantSaving.value = true
  try {
    await api.addCoursewareGrant(current.value.id, {
      targetType: grantForm.targetType,
      targetId: grantForm.targetId,
      canTeach: grantForm.canTeach ? 1 : 0,
      canEdit: grantForm.canEdit ? 1 : 0,
      expireAt: grantForm.expireAt ? `${grantForm.expireAt}T23:59:59` : null
    })
    await openVersions({ id: current.value.id }, true)
    current.value = await api.courseware(current.value.id)
    notify('授权已生效')
  } catch (e) {
    notify(e.message)
  } finally {
    grantSaving.value = false
  }
}

const removeGrant = async (grant) => {
  try {
    await api.deleteCoursewareGrant(grant.id)
    current.value = await api.courseware(current.value.id)
    notify('已取消授权')
  } catch (e) {
    notify(e.message)
  }
}

onMounted(load)
</script>

<style scoped>
.stat-strip { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin-bottom: 14px; }
.stat { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 11px 14px; }
.stat span { font-size: 11.5px; color: var(--ink-3); }
.stat b { display: block; font-family: var(--kai); font-size: 24px; color: var(--pine-deep); margin-top: 2px; }
.stat.warn b { color: var(--cinnabar); }
.cw-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(280px, 1fr)); gap: 14px; }
.cw-card { overflow: hidden; display: flex; flex-direction: column; }
.cw-cover { position: relative; aspect-ratio: 16 / 10; background: linear-gradient(135deg, var(--pine-hover), var(--jade)); overflow: hidden; display: grid; place-items: center; cursor: pointer; }
.cw-cover img { width: 100%; height: 100%; object-fit: cover; object-position: top center; }
.cw-cover-empty { color: rgba(255,255,255,.7); font-size: 13px; }
.cw-badge { position: absolute; top: 8px; left: 8px; font-size: 10.5px; padding: 2px 8px; border-radius: 999px; background: rgba(16, 30, 26, .62); color: #fff; }
.cw-badge.platform { background: rgba(217, 117, 92, .9); }
.cw-badge.review { left: auto; right: 8px; background: rgba(183, 121, 31, .92); }
.cw-play { position: absolute; bottom: 8px; right: 8px; font-size: 11px; padding: 3px 10px; border-radius: 999px; background: rgba(255,255,255,.9); color: var(--pine-deep); opacity: 0; transition: .16s; }
.cw-cover:hover .cw-play { opacity: 1; }
.cw-body { padding: 11px 13px 13px; display: flex; flex-direction: column; gap: 7px; flex: 1; }
.cw-name { font-size: 14px; font-weight: 600; color: var(--ink); line-height: 1.35; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.cw-tags { display: flex; gap: 5px; flex-wrap: wrap; }
.cw-meta { min-height: 16px; }
.cw-actions { display: flex; gap: 6px; flex-wrap: wrap; margin-top: auto; }
.preview-strip { display: flex; gap: 8px; overflow-x: auto; padding-bottom: 4px; align-items: center; }
.preview-strip img { width: 92px; height: 60px; object-fit: cover; object-position: top; border-radius: var(--r-sm); border: 1px solid var(--line); }
.version-list { display: flex; flex-direction: column; gap: 8px; }
.version-row { display: flex; align-items: center; gap: 10px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; background: var(--card); }
.version-main { flex: 1; min-width: 0; }
.version-actions { display: flex; gap: 6px; flex-wrap: wrap; justify-content: flex-end; }
.grant-form { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; padding: 10px; border: 1px dashed var(--line-2); border-radius: var(--r-sm); }
.check { display: inline-flex; align-items: center; gap: 5px; font-size: 12.5px; color: var(--ink-2); }
@media (max-width: 700px) {
  .stat-strip { grid-template-columns: repeat(2, 1fr); }
  .cw-grid { grid-template-columns: 1fr; }
  .version-row { flex-direction: column; align-items: flex-start; }
}
</style>
