<template>
  <div class="m-page">
    <div class="m-card">
      <div class="row">
        <div>
          <b style="font-size: 16px">课堂相册</b>
          <div class="small muted">上传照片 / 视频，一键生成家长查看链接</div>
        </div>
        <span class="spacer"></span>
        <label class="btn btn-sm btn-pine upload">
          上传
          <input type="file" accept="image/*,video/*" multiple hidden @change="pick" />
        </label>
      </div>
      <div class="row" style="margin-top: 12px">
        <select v-model="classId" class="select" style="flex: 1">
          <option :value="null">不关联班级</option>
          <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
        <input v-model="title" class="input" style="flex: 1.4" placeholder="标题（可选）" />
      </div>
      <div class="small muted" style="margin-top: 8px">{{ uploading ? '上传中，请稍候…' : '支持多选，单次建议不超过 9 张' }}</div>
    </div>

    <div class="m-sec">最近上传</div>
    <div class="album-grid">
      <div v-for="item in items" :key="item.id" class="album-item">
        <img v-if="item.type === 'PHOTO'" :src="api.fileUrl(item.url)" alt="" loading="lazy" />
        <video v-else :src="api.fileUrl(item.url)" muted playsinline></video>
        <div class="album-meta">
          <b>{{ item.title }}</b>
          <span>{{ item.className || item.studentName }} · {{ (item.createdAt || '').slice(5, 10) }}</span>
        </div>
        <div class="album-actions">
          <button @click="share(item)">分享</button>
          <button class="danger" @click="remove(item)">删除</button>
        </div>
      </div>
      <div v-if="!items.length" class="empty" style="grid-column: 1 / -1">
        <b>还没有相册内容</b>
        上传第一张课堂照片，家长就能看到孩子的上课瞬间
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { api } from '../../api'
import Toast from '../../components/Toast.vue'

const classes = ref([])
const items = ref([])
const classId = ref(null)
const title = ref('')
const uploading = ref(false)
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const load = async () => {
  try {
    items.value = await api.albums()
  } catch (e) {
    notify(e.message)
  }
}

const pick = async (event) => {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  if (!files.length) return
  uploading.value = true
  try {
    for (const file of files.slice(0, 9)) {
      const uploaded = await api.uploadFile(file)
      await api.createAlbum({
        classId: classId.value,
        type: file.type.startsWith('video') ? 'VIDEO' : 'PHOTO',
        url: uploaded?.url,
        title: title.value || undefined
      })
    }
    notify(`已上传 ${Math.min(files.length, 9)} 个文件`)
    title.value = ''
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    uploading.value = false
  }
}

const share = async (item) => {
  try {
    const result = await api.shareAlbum(item.id)
    const url = `${location.origin}${api.albumUrl(result.token)}`
    try {
      await navigator.clipboard.writeText(url)
      notify('家长查看链接已复制')
    } catch (e) {
      notify(url)
    }
  } catch (e) {
    notify(e.message)
  }
}

const remove = async (item) => {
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
    classes.value = await api.classes()
  } catch (e) { /* 班级加载失败不影响上传 */ }
  await load()
})
</script>

<style scoped>
.upload { position: relative; overflow: hidden; }
.album-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
.album-item { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); overflow: hidden; display: flex; flex-direction: column; }
.album-item img, .album-item video { width: 100%; height: 108px; object-fit: cover; background: var(--c-surface-2); }
.album-meta { padding: 7px 9px 2px; display: flex; flex-direction: column; gap: 1px; }
.album-meta b { font-size: 12px; font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.album-meta span { font-size: 10px; color: var(--ink-3); }
.album-actions { display: flex; gap: 6px; padding: 7px 9px 9px; }
.album-actions button { flex: 1; height: 27px; border-radius: var(--r-sm); border: 1px solid var(--line-2); background: #fff; font-size: 11.5px; color: var(--pine); }
.album-actions button.danger { color: var(--cinnabar); border-color: var(--warn-border); }
</style>
