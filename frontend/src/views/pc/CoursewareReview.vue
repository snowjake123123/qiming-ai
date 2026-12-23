<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">课件教研审核</div>
        <div class="page-sub">
          老师的改版只存在他自己的账号里，教研并排看完再决定：通过并设为新基线，或驳回让他继续改
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="loadAll">刷新</button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="课件模块" />

    <div class="stat-strip">
      <button class="stat" :class="{ on: tab === 'pending' }" @click="tab = 'pending'">
        <span>待审核改版</span>
        <b>{{ stats.pending || 0 }}</b>
        <em>点此查看待审列表</em>
      </button>
      <button class="stat" :class="{ on: tab === 'history' }" @click="tab = 'history'">
        <span>今日已审</span>
        <b>{{ stats.reviewedToday || 0 }}</b>
        <em>点此查看已审记录</em>
      </button>
    </div>

    <div class="seg" style="margin-bottom: 14px">
      <button :class="{ on: tab === 'pending' }" @click="tab = 'pending'">
        待审核<template v-if="stats.pending">（{{ stats.pending }}）</template>
      </button>
      <button :class="{ on: tab === 'history' }" @click="tab = 'history'">已审记录</button>
    </div>

    <div v-if="tab === 'pending'" class="review-list">
      <div v-for="item in queue" :key="item.versionId" class="card review-card">
        <div class="review-main">
          <div class="row" style="gap: 7px; flex-wrap: wrap">
            <b style="font-size: 15px">{{ item.coursewareTitle }}</b>
            <span class="tag tag-amber">待审核 v{{ item.versionNo }}</span>
            <span class="tag tag-plain">{{ item.visibility === 'PLATFORM' ? '平台公海' : '机构私海' }}</span>
            <span v-if="item.subject" class="tag tag-plain">{{ item.subject }}</span>
          </div>
          <div class="small muted" style="margin-top: 5px">
            提交人：{{ item.teacherName || '老师' }} · 提交时间：{{ formatTime(item.submittedAt) }}
            · 基线 v{{ item.baseVersionNo || '-' }}（{{ item.basePageCount || 0 }} 页）→ 本版 {{ item.pageCount }} 页
          </div>
          <div v-if="item.note" class="small" style="margin-top: 4px; color: var(--ink-2)">改版说明：{{ item.note }}</div>
        </div>
        <div class="review-actions">
          <button class="btn btn-sm btn-primary" @click="openCompare(item)">并排审核</button>
          <button class="btn btn-sm" @click="quickPass(item)">通过并设基线</button>
          <button class="btn btn-sm btn-ghost danger" @click="openCompare(item, true)">驳回</button>
        </div>
      </div>
      <div v-if="!loading && !queue.length" class="card empty">
        <b>没有待审核的课件改版</b>
        老师提交改版后会自动进入这里，并同步给他一条待办提醒；已处理的记录在「已审记录」里
      </div>
    </div>

    <div v-else class="card" style="padding: 0; overflow: hidden">
      <div class="history-head">
        <b>近 30 天审核记录</b>
        <span class="small muted">通过、驳回都会留痕，含审核意见</span>
        <span class="spacer"></span>
        <span class="small muted">共 {{ history.length }} 条</span>
      </div>
      <div class="table-wrap">
        <table class="table history-table">
          <thead>
            <tr>
              <th style="width: 140px">审核时间</th>
              <th>课件</th>
              <th style="width: 80px">版本</th>
              <th style="width: 90px">提交人</th>
              <th style="width: 90px">审核人</th>
              <th style="width: 80px">结果</th>
              <th>审核意见</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in history" :key="row.id">
              <td class="mono small">
                {{ formatTime(row.createdAt) }}
                <span v-if="row.today" class="tag tag-jade" style="margin-left: 4px">今天</span>
              </td>
              <td>{{ row.coursewareTitle }}</td>
              <td class="small">v{{ row.versionNo || '-' }}</td>
              <td class="small">{{ row.teacherName || '—' }}</td>
              <td class="small">{{ row.reviewerName || '—' }}</td>
              <td>
                <span class="tag" :class="row.result === 'PASS' ? 'tag-jade' : 'tag-cinnabar'">
                  {{ row.result === 'PASS' ? '通过' : '驳回' }}
                </span>
              </td>
              <td class="small muted">{{ row.comment || '—' }}</td>
            </tr>
            <tr v-if="!history.length">
              <td colspan="7" class="empty">近 30 天还没有审核记录，审核通过或驳回后这里就会出现</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <Drawer :open="compare.open" title="并排审核" width="980px" @close="compare.open = false">
      <div v-if="compare.item" class="stack">
        <div class="row" style="gap: 10px; flex-wrap: wrap">
          <b style="font-size: 15px">{{ compare.item.coursewareTitle }}</b>
          <span class="tag tag-amber">v{{ compare.item.versionNo }} 待审核</span>
          <span class="spacer"></span>
          <button class="btn btn-sm" @click="step(-1)">上一页</button>
          <span class="mono small">第 {{ compare.page }} 页</span>
          <button class="btn btn-sm" @click="step(1)">下一页</button>
        </div>

        <div class="compare-grid">
          <div class="compare-col">
            <div class="compare-head">
              <b>当前基线</b>
              <span class="small muted">v{{ compare.item.baseVersionNo || '-' }} · {{ compare.base?.pageCount || 0 }} 页</span>
            </div>
            <div class="compare-canvas">
              <div v-if="compareImage('base')" class="compare-page" :style="pageStyles.base">
                <img :src="compareImage('base')" alt="基线页" @load="onCompareImgLoad('base', $event)" />
                <div class="compare-overlays">
                  <div v-for="ov in overlaysFor('base')" :key="ov.id" class="compare-ov" :style="overlayStyle(ov)">{{ ov.text }}</div>
                </div>
              </div>
              <div v-else class="compare-empty">基线版本暂无页图</div>
            </div>
            <div class="compare-note small">
              <b>基线备注：</b>{{ compare.base?.notes?.[String(compare.page)] || '—' }}
            </div>
          </div>
          <div class="compare-col">
            <div class="compare-head">
              <b>提交的改版</b>
              <span class="small muted">v{{ compare.item.versionNo }} · {{ compare.mine?.pageCount || 0 }} 页 · {{ compare.item.teacherName }}</span>
            </div>
            <div class="compare-canvas">
              <div v-if="compareImage('mine')" class="compare-page" :style="pageStyles.mine">
                <img :src="compareImage('mine')" alt="改版页" @load="onCompareImgLoad('mine', $event)" />
                <div class="compare-overlays">
                  <div v-for="ov in overlaysFor('mine')" :key="ov.id" class="compare-ov" :style="overlayStyle(ov)">{{ ov.text }}</div>
                </div>
              </div>
              <div v-else class="compare-empty">改版页加载中…</div>
            </div>
            <div class="compare-note small">
              <b>改版备注：</b>{{ compare.mine?.notes?.[String(compare.page)] || '—' }}
            </div>
          </div>
        </div>

        <div class="field">
          <label>审核意见（驳回时必填，会同步到老师待办）</label>
          <textarea v-model="compare.comment" class="input" rows="2"
                    placeholder="例如：第 5 页游戏环节节奏偏慢，建议压缩到 3 分钟"></textarea>
        </div>
        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <label class="check"><input v-model="compare.setAsBase" type="checkbox" /> 通过后设为机构新基线</label>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost danger" :disabled="compare.saving" @click="decide('REJECT')">驳回</button>
          <button class="btn btn-sm" :disabled="compare.saving" @click="decide('PASS_PERSONAL')">通过但保留个人版</button>
          <button class="btn btn-sm btn-primary" :disabled="compare.saving" @click="decide('PASS')">
            {{ compare.saving ? '提交中…' : '通过并设为基线' }}
          </button>
        </div>
        <div class="small muted">
          设为基线后，旧基线自动归档，所有老师下次上课打开的就是这一版；随时可在课件库的版本里回滚。
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

const moduleTabs = [
  { label: '课件库', to: '/pc/coursewares' },
  { label: '教研审核', to: '/pc/courseware-review', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { label: '访问日志', to: '/pc/courseware-logs', roles: ['BOSS', 'PLATFORM_ADMIN'] }
]

const queue = ref([])
const history = ref([])
const loading = ref(false)
const toast = ref('')
const stats = ref({})
const tab = ref('pending')
const compare = reactive({
  open: false, item: null, base: null, mine: null, page: 1,
  comment: '', setAsBase: true, saving: false
})
const pageStyles = reactive({ base: {}, mine: {} })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2600)
}

const formatTime = (value) => String(value || '').slice(0, 16).replace('T', ' ')

const loadAll = async () => {
  loading.value = true
  try {
    const [items, stat] = await Promise.all([api.coursewareReviews(), api.coursewareReviewStats()])
    queue.value = items
    stats.value = stat
    if (tab.value === 'history') await loadHistory()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const loadHistory = async () => {
  try {
    history.value = await api.coursewareReviewHistory(30)
  } catch (e) {
    notify(e.message)
  }
}

const compareImage = (side) => {
  const payload = side === 'base' ? compare.base : compare.mine
  if (!payload) return ''
  const item = payload.pages?.[compare.page - 1]
  if (!item) return ''
  return api.coursewarePageUrl(item.url, payload.playToken)
}

const onCompareImgLoad = (side, event) => {
  const img = event.target
  const box = img.closest('.compare-canvas')
  if (!img?.naturalWidth || !box || !box.clientWidth || !box.clientHeight) return
  const scale = Math.min(box.clientWidth / img.naturalWidth, box.clientHeight / img.naturalHeight)
  pageStyles[side] = {
    width: `${Math.max(60, Math.round(img.naturalWidth * scale))}px`,
    height: `${Math.max(40, Math.round(img.naturalHeight * scale))}px`
  }
}

const overlaysFor = (side) => {
  const payload = side === 'base' ? compare.base : compare.mine
  if (!payload) return []
  return payload.overlays?.[String(compare.page)] || []
}

const overlayStyle = (ov) => ({
  left: `${ov.x || 0}%`,
  top: `${ov.y || 0}%`,
  width: `${ov.w || 40}%`,
  fontSize: `${ov.fontSize || 2.8}cqw`,
  color: `#${ov.color || 'FFFFFF'}`,
  background: ov.bg ? `#${ov.bg}D9` : 'transparent',
  fontWeight: ov.bold ? 700 : 500,
  padding: ov.bg ? '0.45em 0.65em' : '0.12em 0.28em',
  borderRadius: '0.35em',
  lineHeight: 1.35,
  whiteSpace: 'pre-wrap',
  boxSizing: 'border-box'
})

const openCompare = async (item, rejectMode) => {
  compare.open = true
  compare.item = item
  compare.page = 1
  compare.comment = ''
  compare.setAsBase = true
  compare.base = null
  compare.mine = null
  try {
    const requests = [api.playCourseware(item.coursewareId, item.versionId)]
    if (item.baseVersionId) requests.push(api.playCourseware(item.coursewareId, item.baseVersionId))
    const results = await Promise.all(requests)
    compare.mine = results[0]
    compare.base = results[1] || null
    if (rejectMode) compare.setAsBase = false
  } catch (e) {
    notify(e.message)
  }
}

const step = (delta) => {
  const total = Math.max(compare.base?.pageCount || 0, compare.mine?.pageCount || 0)
  compare.page = Math.min(Math.max(1, compare.page + delta), Math.max(1, total))
}

const submit = async (payload) => {
  compare.saving = true
  try {
    await api.reviewCourseware(compare.item.versionId, payload)
    compare.open = false
    notify(payload.result === 'PASS'
      ? (payload.setAsBase ? '已通过并设为新基线' : '已通过，保留为个人版本')
      : '已驳回，老师会收到待办提醒')
    await loadAll()
    if (payload.result === 'PASS') {
      tab.value = 'history'
      await loadHistory()
    }
  } catch (e) {
    notify(e.message)
  } finally {
    compare.saving = false
  }
}

const decide = async (mode) => {
  if (mode === 'REJECT') {
    if (!compare.comment.trim()) {
      notify('驳回请填写审核意见，方便老师修改')
      return
    }
    await submit({ result: 'REJECT', comment: compare.comment.trim(), setAsBase: false })
    return
  }
  if (mode === 'PASS_PERSONAL') {
    await submit({ result: 'PASS', comment: compare.comment.trim(), setAsBase: false })
    return
  }
  await submit({ result: 'PASS', comment: compare.comment.trim(), setAsBase: compare.setAsBase })
}

const quickPass = async (item) => {
  try {
    await api.reviewCourseware(item.versionId, { result: 'PASS', comment: '审核通过，设为新基线', setAsBase: true })
    notify('已通过并设为新基线')
    await loadAll()
    tab.value = 'history'
    await loadHistory()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  await loadAll()
  await loadHistory()
})
</script>

<style scoped>
.stat-strip { display: grid; grid-template-columns: repeat(2, minmax(0, 240px)); gap: 10px; margin-bottom: 16px; }
.stat { position: relative; text-align: left; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); padding: 12px 15px; cursor: pointer; transition: .16s; box-shadow: var(--shadow); }
.stat:hover { border-color: var(--pine); transform: translateY(-1px); }
.stat.on { border-color: var(--pine); background: linear-gradient(180deg, var(--card), #F1F6F3); }
.stat span { font-size: 11.5px; color: var(--ink-3); }
.stat b { display: block; font-family: var(--kai); font-size: 25px; color: var(--pine-deep); line-height: 1.2; margin-top: 2px; }
.stat em { font-style: normal; font-size: 11px; color: var(--ink-3); }
.stat.on em { color: var(--pine); }
.review-list { display: flex; flex-direction: column; gap: 10px; }
.review-card { display: flex; align-items: center; gap: 14px; padding: 14px 16px; }
.review-main { flex: 1; min-width: 0; }
.review-actions { display: flex; gap: 7px; flex-wrap: wrap; justify-content: flex-end; }
.history-head { display: flex; align-items: center; gap: 10px; padding: 14px 16px; border-bottom: 1px solid var(--line); flex-wrap: wrap; }
.history-head b { font-size: 14px; color: var(--pine-deep); }
.history-table td { vertical-align: top; }
.history-table tbody tr { cursor: default; }
.compare-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.compare-col { border: 1px solid var(--line); border-radius: var(--r-sm); overflow: hidden; background: var(--paper-2, #F7F4EC); }
.compare-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 8px 11px; background: var(--card); border-bottom: 1px solid var(--line); }
.compare-head b { font-size: 13px; color: var(--pine-deep); }
.compare-canvas { aspect-ratio: 4 / 3; display: flex; align-items: center; justify-content: center; background: #10161A; overflow: hidden; }
.compare-page { position: relative; flex: none; container-type: inline-size; line-height: 0; }
.compare-page img { width: 100%; height: 100%; object-fit: fill; display: block; }
.compare-overlays { position: absolute; inset: 0; overflow: hidden; pointer-events: none; }
.compare-ov { position: absolute; }
.compare-empty { color: var(--sidebar-muted); font-size: 12px; }
.compare-note { padding: 8px 11px; min-height: 46px; max-height: 92px; overflow-y: auto; color: var(--ink-2); line-height: 1.55; }
.check { display: inline-flex; align-items: center; gap: 5px; font-size: 12.5px; color: var(--ink-2); }
@media (max-width: 760px) {
  .review-card { flex-direction: column; align-items: flex-start; }
  .compare-grid { grid-template-columns: 1fr; }
  .stat-strip { grid-template-columns: 1fr 1fr; }
}
</style>
