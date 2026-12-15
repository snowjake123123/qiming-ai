<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">课堂相册</div>
        <div class="page-sub">上课拍的照片与视频按班级 / 学员归档，一键生成家长免登录查看的分享链接</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load">刷新</button>
        <button class="btn btn-sm btn-primary" :disabled="uploading" @click="pickFiles">
          {{ uploading ? '上传中…' : '上传照片 / 视频' }}
        </button>
        <input ref="fileInput" type="file" accept="image/*,video/*" multiple hidden @change="onFiles" />
      </div>
    </div>

    <div class="card pad-sm" style="margin-bottom: 14px">
      <div class="row" style="gap: 10px; flex-wrap: wrap">
        <select v-model="filter.classId" class="select" style="width: 190px" @change="load">
          <option :value="null">全部班级</option>
          <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
        <select v-model="filter.studentId" class="select" style="width: 190px" @change="load">
          <option :value="null">全部学员</option>
          <option v-for="s in students" :key="s.id" :value="s.id">{{ s.name }}</option>
        </select>
        <div class="seg">
          <button :class="{ on: filter.type === 'ALL' }" @click="setType('ALL')">全部</button>
          <button :class="{ on: filter.type === 'PHOTO' }" @click="setType('PHOTO')">照片</button>
          <button :class="{ on: filter.type === 'VIDEO' }" @click="setType('VIDEO')">视频</button>
        </div>
        <span class="spacer"></span>
        <span class="small muted">上传时按当前筛选的班级 / 学员归档</span>
      </div>
    </div>

    <div class="album-grid">
      <div v-for="item in items" :key="item.id" class="card album-card">
        <div class="album-media">
          <video v-if="item.type === 'VIDEO'" :src="api.fileUrl(item.url)" controls preload="metadata"></video>
          <img v-else :src="api.fileUrl(item.url)" :alt="item.title" @click="preview = item" />
        </div>
        <div class="album-body">
          <b class="small">{{ item.title }}</b>
          <div class="small muted">
            {{ item.studentName }} · {{ item.className || '未分班' }} · {{ (item.createdAt || '').slice(0, 10) }}
          </div>
          <div class="row" style="margin-top: 8px">
            <button class="btn btn-sm" @click="copyShare(item)">分享给家长</button>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost danger" @click="remove(item)">删除</button>
          </div>
        </div>
      </div>
      <div v-if="!loading && !items.length" class="card empty" style="grid-column: 1 / -1">
        <b>还没有课堂照片</b>选好班级或学员后点右上角「上传照片 / 视频」，家长就能看到孩子的课堂表现
      </div>
    </div>

    <Teleport to="body">
      <div v-if="preview" class="preview-mask" @click="preview = null">
        <img :src="api.fileUrl(preview.url)" alt="预览" />
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const items = ref([])
const classes = ref([])
const students = ref([])
const filter = reactive({ classId: null, studentId: null, type: 'ALL' })
const loading = ref(false)
const uploading = ref(false)
const toast = ref('')
const preview = ref(null)
const fileInput = ref(null)

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const load = async () => {
  loading.value = true
  try {
    const data = await api.albums({
      classId: filter.classId || undefined,
      studentId: filter.studentId || undefined,
      type: filter.type
    })
    items.value = data || []
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const setType = (type) => {
  filter.type = type
  load()
}

const pickFiles = () => fileInput.value?.click()

const onFiles = async (event) => {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  if (!files.length) return
  uploading.value = true
  let done = 0
  try {
    for (const file of files) {
      if (file.size > 20 * 1024 * 1024) {
        notify(`${file.name} 超过 20MB，已跳过`)
        continue
      }
      const uploaded = await api.uploadFile(file)
      await api.createAlbum({
        classId: filter.classId,
        studentId: filter.studentId,
        type: file.type.startsWith('video') ? 'VIDEO' : 'PHOTO',
        url: uploaded.url,
        title: filter.studentId
          ? `${(students.value.find((s) => s.id === filter.studentId) || {}).name || '学员'} 的课堂记录`
          : '课堂记录'
      })
      done++
    }
    if (done) {
      notify(`已上传 ${done} 个文件`)
      await load()
    }
  } catch (e) {
    notify(e.message)
  } finally {
    uploading.value = false
  }
}

const copyShare = async (item) => {
  try {
    const result = await api.shareAlbum(item.id)
    const url = location.origin + api.albumUrl(result.token)
    await navigator.clipboard.writeText(url)
    notify('家长查看链接已复制，发给家长即可')
    item.shareToken = result.token
  } catch (e) {
    notify(e.message)
  }
}

const remove = async (item) => {
  if (!window.confirm(`删除「${item.title}」？家长已拿到的链接也会失效`)) return
  try {
    await api.deleteAlbum(item.id)
    notify('已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  try {
    classes.value = (await api.classes()) || []
    students.value = (await api.students({ status: 'ACTIVE' })) || []
  } catch (e) {
    /* 无权限时保持空列表 */
  }
  await load()
})
</script>

<style scoped>
.album-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(230px, 1fr)); gap: 14px; }
.album-card { padding: 0; overflow: hidden; display: flex; flex-direction: column; }
.album-media { height: 160px; background: #101B18; display: grid; place-items: center; overflow: hidden; }
.album-media img { width: 100%; height: 100%; object-fit: cover; cursor: zoom-in; }
.album-media video { width: 100%; height: 100%; object-fit: contain; background: #000; }
.album-body { padding: 10px 12px 12px; display: flex; flex-direction: column; gap: 3px; }
.danger { color: var(--cinnabar); }
.preview-mask { position: fixed; inset: 0; background: rgba(12, 20, 18, .82); display: grid; place-items: center; z-index: 1400; padding: 20px; }
.preview-mask img { max-width: 92vw; max-height: 88vh; border-radius: 12px; box-shadow: 0 20px 60px rgba(0, 0, 0, .4); }
</style>
