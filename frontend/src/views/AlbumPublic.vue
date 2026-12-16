<template>
  <div class="album-page">
    <div v-if="loading" class="album-card"><div class="empty">正在打开相册…</div></div>
    <div v-else-if="error" class="album-card">
      <div class="empty"><b>链接已失效</b>{{ error }}</div>
    </div>
    <div v-else-if="info" class="album-card">
      <div class="album-head">
        <div class="seal">启明</div>
        <div>
          <b>{{ info.orgName }}</b>
          <span>{{ info.campusName || '课堂相册' }}</span>
        </div>
        <span class="spacer"></span>
        <span class="small muted">{{ (info.createdAt || '').slice(0, 10) }}</span>
      </div>

      <div class="album-student">
        <div class="avatar">{{ (info.studentName || '学').slice(0, 1) }}</div>
        <div>
          <b>{{ info.studentName }}</b>
          <div class="small muted">{{ info.title }}</div>
        </div>
      </div>

      <div class="main-media">
        <video v-if="info.type === 'VIDEO'" :src="fileUrl(info.url)" controls autoplay playsinline></video>
        <img v-else :src="fileUrl(info.url)" alt="课堂照片" />
      </div>

      <template v-if="info.more && info.more.length">
        <div class="album-label">更多课堂记录</div>
        <div class="more-grid">
          <div v-for="item in info.more" :key="item.id" class="more-item" @click="open(item)">
            <video v-if="item.type === 'VIDEO'" :src="fileUrl(item.url)" muted preload="metadata"></video>
            <img v-else :src="fileUrl(item.url)" :alt="item.title" loading="lazy" />
          </div>
        </div>
      </template>

      <div class="album-foot">本页面由启明AI 生成，仅用于家长查看孩子的课堂记录</div>
    </div>

    <Teleport to="body">
      <div v-if="preview" class="preview-mask" @click="preview = null">
        <video v-if="preview.type === 'VIDEO'" :src="fileUrl(preview.url)" controls autoplay playsinline></video>
        <img v-else :src="fileUrl(preview.url)" alt="查看大图" />
      </div>
    </Teleport>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'

const route = useRoute()
const loading = ref(true)
const error = ref('')
const info = ref(null)
const preview = ref(null)

const fileUrl = (url) => {
  if (!url) return ''
  if (/^https?:/i.test(url)) return url
  const base = import.meta.env.BASE_URL
  return `${base}${url.replace(/^\//, '')}`
}

const open = (item) => {
  preview.value = item
}

onMounted(async () => {
  try {
    info.value = await api.publicAlbum(route.params.token)
  } catch (e) {
    error.value = e.message
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.album-page { min-height: 100vh; background: var(--paper); padding: 24px 14px 40px; display: flex; justify-content: center; }
.album-card { width: 100%; max-width: 580px; background: var(--card); border: 1px solid var(--line); border-radius: 16px; padding: 20px; height: fit-content; }
.album-head { display: flex; align-items: center; gap: 10px; padding-bottom: 14px; border-bottom: 1px dashed var(--line-2); }
.album-head .seal { width: 36px; height: 36px; border: 1.4px solid var(--seal-border); color: var(--cinnabar); border-radius: var(--r-sm); display: grid; place-items: center; font-family: var(--kai); font-size: 14px; transform: rotate(-4deg); }
.album-head b { display: block; font-size: 15px; color: var(--pine-deep); }
.album-head span { font-size: 11px; color: var(--ink-3); }
.album-student { display: flex; align-items: center; gap: 10px; margin-top: 16px; }
.album-student .avatar { width: 40px; height: 40px; border-radius: 12px; background: var(--pine); color: #fff; display: grid; place-items: center; font-size: 16px; }
.album-student b { font-size: 15px; }
.main-media { margin-top: 14px; border-radius: var(--r-lg); overflow: hidden; background: #101B18; }
.main-media img, .main-media video { width: 100%; max-height: 420px; object-fit: contain; display: block; }
.album-label { margin-top: 18px; font-size: 12px; color: var(--ink-3); }
.more-grid { margin-top: 8px; display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; }
.more-item { height: 92px; border-radius: var(--r-sm); overflow: hidden; background: #101B18; cursor: pointer; }
.more-item img, .more-item video { width: 100%; height: 100%; object-fit: cover; }
.preview-mask { position: fixed; inset: 0; background: rgba(10, 18, 16, .88); display: grid; place-items: center; z-index: 1400; padding: 16px; }
.preview-mask img, .preview-mask video { max-width: 94vw; max-height: 88vh; border-radius: 12px; }
.album-foot { margin-top: 18px; font-size: 10.5px; color: var(--ink-3); text-align: center; }
</style>
