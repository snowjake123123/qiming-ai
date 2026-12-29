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
              <div v-if="compare.base?.scene && compare.page <= compare.base.pageCount" class="compare-page">
                <SceneRenderer :scene="compare.base.scene" :page-index="compare.page - 1"
                               :version-id="compare.base.versionId" :play-token="compare.base.playToken" mode="review" />
              </div>
              <div v-else class="compare-empty">基线版本暂无此页</div>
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
              <div v-if="compare.mine?.scene && compare.page <= compare.mine.pageCount" class="compare-page">
                <SceneRenderer :scene="compare.mine.scene" :page-index="compare.page - 1"
                               :version-id="compare.mine.versionId" :play-token="compare.mine.playToken" mode="review" />
              </div>
              <div v-else class="compare-empty">{{ compare.page > (compare.mine?.pageCount || 0) ? '本版已删除该页' : '改版页加载中…' }}</div>
            </div>
            <div class="compare-note small">
              <b>改版备注：</b>{{ compare.mine?.notes?.[String(compare.page)] || '—' }}
            </div>
          </div>
        </div>

        <div v-if="compare.diff" class="review-diff">
          <div class="review-diff-head">
            <b>改动明细</b>
            <span class="small muted">
              共 {{ compare.diff.summary.totalChanges }} 处变化：修改 {{ compare.diff.summary.changedPages }} 页 · 新增 {{ compare.diff.summary.addedPages }} 页 · 删除 {{ compare.diff.summary.removedPages }} 页
            </span>
          </div>
          <div v-if="compare.diff.mineSummary" class="small" style="color: var(--ink-2)">改版说明：{{ compare.diff.mineSummary }}</div>
          <div class="review-diff-list">
            <button v-for="p in compare.diff.pages.filter(x => x.status !== 'same')" :key="p.pageNo"
                    class="review-diff-row" :class="{ on: compare.page === p.pageNo }" @click="compare.page = p.pageNo">
              <b>第 {{ p.pageNo }} 页</b>
              <span class="tag" :class="p.status === 'added' ? 'tag-jade' : (p.status === 'removed' ? 'tag-cinnabar' : 'tag-amber')">
                {{ { added: '新增', removed: '删除', changed: '修改' }[p.status] }}
              </span>
              <span class="review-diff-changes">{{ p.changes.join('；') }}</span>
            </button>
            <div v-if="!compare.diff.pages.some(x => x.status !== 'same')" class="small muted">与基线相比没有页面改动</div>
          </div>
          <div v-if="compare.diff.notes?.length" class="review-note-diffs">
            <div v-for="n in compare.diff.notes" :key="n.pageNo" class="small">
              <b>第 {{ n.pageNo }} 页备注：</b>{{ n.base || '—' }} → {{ n.mine || '—' }}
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
import SceneRenderer from '../../components/SceneRenderer.vue'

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
  comment: '', setAsBase: true, saving: false, diff: null
})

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


const openCompare = async (item, rejectMode) => {
  compare.open = true
  compare.item = item
  compare.page = 1
  compare.comment = ''
  compare.setAsBase = true
  compare.base = null
  compare.mine = null
  compare.diff = null
  try {
    const requests = [api.playCourseware(item.coursewareId, item.versionId), api.coursewareVersionDiff(item.versionId)]
    if (item.baseVersionId) requests.push(api.playCourseware(item.coursewareId, item.baseVersionId))
    const results = await Promise.all(requests)
    compare.mine = results[0]
    compare.diff = results[1]
    compare.base = results[2] || null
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
.compare-canvas { aspect-ratio: 16 / 9; display: flex; align-items: center; justify-content: center; background: #10161A; overflow: hidden; }
.compare-page { position: relative; width: 100%; height: 100%; flex: none; line-height: 0; }
.review-diff { border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--paper-2, #F7F4EC); padding: 9px 11px; display: flex; flex-direction: column; gap: 6px; }
.review-diff-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }
.review-diff-head b { font-size: 13px; color: var(--pine-deep); }
.review-diff-list { display: flex; flex-direction: column; gap: 4px; max-height: 150px; overflow-y: auto; }
.review-diff-row { display: flex; align-items: flex-start; gap: 6px; text-align: left; border: 1px solid transparent; background: transparent; border-radius: 6px; padding: 4px 5px; cursor: pointer; font-size: 11.5px; color: var(--ink-2); font-family: inherit; }
.review-diff-row:hover, .review-diff-row.on { background: #fff; border-color: var(--line); }
.review-diff-row b { flex: none; color: var(--ink); }
.review-diff-changes { flex: 1; line-height: 1.5; }
.review-note-diffs { display: flex; flex-direction: column; gap: 3px; border-top: 1px dashed var(--line); padding-top: 5px; }
.compare-empty { color: var(--sidebar-muted); font-size: 12px; }
.compare-note { padding: 8px 11px; min-height: 46px; max-height: 92px; overflow-y: auto; color: var(--ink-2); line-height: 1.55; }
.check { display: inline-flex; align-items: center; gap: 5px; font-size: 12.5px; color: var(--ink-2); }
@media (max-width: 760px) {
  .review-card { flex-direction: column; align-items: flex-start; }
  .compare-grid { grid-template-columns: 1fr; }
  .stat-strip { grid-template-columns: 1fr 1fr; }
}
</style>
