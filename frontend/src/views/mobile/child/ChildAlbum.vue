<template>
  <div class="m-page">
    <div class="m-card intro">
      <b style="font-size: 15px">课堂相册</b>
      <div class="small muted">老师上传的课堂照片与视频，仅本班家长可见</div>
    </div>

    <div class="album-grid">
      <button v-for="item in items" :key="item.id" class="album-item" @click="preview = item">
        <img v-if="item.type === 'PHOTO'" :src="api.fileUrl(item.url)" alt="" loading="lazy" />
        <span v-else class="video-cover"><Icon name="play" :size="26" /></span>
        <div class="album-meta">
          <b>{{ item.title }}</b>
          <span>{{ item.teacherName ? '上传人 ' + item.teacherName : '老师上传' }} · {{ (item.createdAt || '').slice(5, 10) }}</span>
        </div>
      </button>
      <div v-if="!items.length" class="empty" style="grid-column: 1 / -1">
        <b>还没有课堂相册</b>
        老师上传后会自动出现在这里
      </div>
    </div>

    <Teleport to="body">
      <div v-if="preview" class="viewer" @click.self="preview = null">
        <img v-if="preview.type === 'PHOTO'" :src="api.fileUrl(preview.url)" alt="" />
        <video v-else :src="api.fileUrl(preview.url)" controls autoplay playsinline></video>
        <div class="viewer-bar">
          <span class="small">{{ preview.title }}</span>
          <button class="btn btn-sm" @click="preview = null">关闭</button>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { api } from '../../../api'
import Icon from '../../../components/Icon.vue'
import Toast from '../../../components/Toast.vue'

const items = ref([])
const preview = ref(null)
const toast = ref('')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

onMounted(async () => {
  try {
    items.value = await api.parentAlbums()
  } catch (e) {
    notify(e.message)
  }
})
</script>

<style scoped>
.intro { padding: 13px 15px; }
.album-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; margin-top: 12px; }
.album-item { padding: 0; border: 1px solid var(--line); border-radius: var(--r-lg); overflow: hidden; background: var(--card); text-align: left; }
.album-item img, .video-cover { width: 100%; height: 112px; object-fit: cover; display: grid; place-items: center; background: var(--c-surface-2); color: var(--pine); }
.album-meta { padding: 7px 9px 9px; display: flex; flex-direction: column; gap: 1px; }
.album-meta b { font-size: 12px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.album-meta span { font-size: 10px; color: var(--ink-3); }
.viewer { position: fixed; inset: 0; z-index: 80; background: rgba(12, 18, 15, .92); display: flex; flex-direction: column; justify-content: center; padding: 16px; }
.viewer img, .viewer video { width: 100%; max-height: 76vh; object-fit: contain; border-radius: 12px; }
.viewer-bar { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-top: 12px; color: var(--on-dark); }
</style>
