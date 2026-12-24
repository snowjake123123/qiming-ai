<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">机构知识库</div>
        <div class="page-sub">家长常问的问题 + 标准答复，企微 AI 自动回复会优先引用这些内容</div>
      </div>
      <div class="page-actions">
        <input v-model="keyword" class="input" style="width: 180px" placeholder="搜索问题或答复" @keyup.enter="load" />
        <select v-model="category" class="select" style="width: 120px" @change="load">
          <option value="">全部分类</option>
          <option v-for="c in categories" :key="c" :value="c">{{ c }}</option>
        </select>
        <button class="btn btn-sm" @click="load"><Icon name="search" :size="14" /> 搜索</button>
        <button v-if="canManage" class="btn btn-primary btn-sm" @click="openCreate">
          <Icon name="plus" :size="14" /> 新增问答
        </button>
      </div>
    </div>

    <div class="stat-row">
      <div class="card stat">
        <span class="small muted">知识条目</span>
        <b class="mono">{{ items.length }}</b>
      </div>
      <div class="card stat">
        <span class="small muted">启用中</span>
        <b class="mono">{{ enabledCount }}</b>
      </div>
      <div class="card stat">
        <span class="small muted">累计命中</span>
        <b class="mono">{{ hitTotal }}</b>
      </div>
    </div>

    <div class="info-line" style="margin-bottom: 14px">
      企微 AI 自动回复会把「启用中」的问答拼进知识，家长问到就按标准答复回答；命中次数按家长实际提问自动统计。
      <router-link to="/pc/wecom" class="btn-link">去看微信客服会话 →</router-link>
    </div>

    <div class="kb-grid">
      <div v-for="item in items" :key="item.id" class="card kb-card">
        <div class="row">
          <span class="tag tag-plain">{{ item.category || '其他' }}</span>
          <span class="tag" :class="item.enabled ? 'tag-jade' : 'tag-plain'">{{ item.enabled ? '启用中' : '已停用' }}</span>
          <span class="spacer"></span>
          <span class="small muted mono">命中 {{ item.hitCount || 0 }}</span>
        </div>
        <b class="kb-q">{{ item.question }}</b>
        <p class="kb-a">{{ item.answer }}</p>
        <div v-if="canManage" class="row">
          <button class="btn btn-sm" @click="edit(item)">编辑</button>
          <button class="btn btn-sm btn-ghost" @click="toggle(item)">{{ item.enabled ? '停用' : '启用' }}</button>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost" @click="remove(item)">删除</button>
        </div>
        <div v-else class="small muted">仅校长与平台管理员可维护</div>
      </div>

      <div v-if="!items.length" class="card empty" style="grid-column: 1 / -1">
        <b>还没有知识条目</b>把家长最常问的价格、试听、师资、地址写成标准答复，AI 接待会直接引用
      </div>
    </div>

    <Drawer :open="formOpen" :title="form.id ? '编辑问答' : '新增问答'" @close="formOpen = false">
      <div class="stack">
        <div class="field">
          <label>分类</label>
          <select v-model="form.category" class="select">
            <option v-for="c in formCategories" :key="c" :value="c">{{ c }}</option>
          </select>
        </div>
        <div class="field">
          <label>家长常问的问题</label>
          <input v-model="form.question" class="input" placeholder="如：可以先试听吗？" maxlength="120" />
        </div>
        <div class="field">
          <label>标准答复（AI 会按这个口径回复）</label>
          <textarea v-model="form.answer" class="textarea" rows="6" maxlength="1000"
                    placeholder="口语化、可直接发送给家长；价格类建议引导到试听与到店，不直接报价。"></textarea>
          <span class="small muted">{{ form.answer.length }} / 1000</span>
        </div>
        <button class="switch-row" :class="{ on: form.enabled }" @click="form.enabled = !form.enabled">
          <span class="switch-text">
            <b class="small">参与 AI 自动回复</b>
            <span class="small muted">{{ form.enabled ? '开启：家长问到时 AI 会引用这条答复' : '关闭：只存档，不参与自动回复' }}</span>
          </span>
          <span class="switch" :class="{ on: form.enabled }"><i></i></span>
        </button>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.question.trim() || !form.answer.trim()" @click="save">
            {{ saving ? '保存中…' : '保存' }}
          </button>
        </div>
      </div>
    </Drawer>
    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const canManage = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const items = ref([])
const keyword = ref('')
const category = ref('')
const formOpen = ref(false)
const saving = ref(false)
const toast = ref('')
const formCategories = ['试听', '价格', '课程', '师资', '地址', '退费', '其他']
const form = reactive({ id: null, category: '试听', question: '', answer: '', enabled: true })

const categories = computed(() => {
  const set = new Set(items.value.map((item) => item.category).filter(Boolean))
  return Array.from(set)
})
const enabledCount = computed(() => items.value.filter((item) => item.enabled).length)
const hitTotal = computed(() => items.value.reduce((sum, item) => sum + (item.hitCount || 0), 0))

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const load = async () => {
  try {
    items.value = await api.knowledge({ keyword: keyword.value, category: category.value })
  } catch (e) {
    notify(e.message)
  }
}

const openCreate = () => {
  Object.assign(form, { id: null, category: '试听', question: '', answer: '', enabled: true })
  formOpen.value = true
}

const edit = (item) => {
  Object.assign(form, {
    id: item.id,
    category: item.category || '其他',
    question: item.question,
    answer: item.answer,
    enabled: item.enabled === 1
  })
  formOpen.value = true
}

const save = async () => {
  saving.value = true
  try {
    await api.saveKnowledge({
      id: form.id,
      category: form.category,
      question: form.question,
      answer: form.answer,
      enabled: form.enabled ? 1 : 0
    })
    formOpen.value = false
    notify(form.id ? '已保存' : '已新增')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const toggle = async (item) => {
  try {
    await api.toggleKnowledge(item.id)
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const remove = async (item) => {
  if (!window.confirm(`确定删除「${item.question}」吗？`)) return
  try {
    await api.deleteKnowledge(item.id)
    notify('已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(load)
</script>

<style scoped>
.stat-row { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; margin-bottom: 14px; }
.stat { padding: 14px 16px; display: flex; flex-direction: column; gap: 4px; }
.stat b { font-size: 22px; color: var(--pine-deep); }
.kb-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; }
.kb-card { display: flex; flex-direction: column; gap: 8px; }
.kb-q { font-size: 15px; color: var(--pine-deep); line-height: 1.5; }
.kb-a { font-size: 13px; color: var(--ink-2); line-height: 1.75; white-space: pre-wrap; margin: 0; }
@media (max-width: 900px) {
  .kb-grid { grid-template-columns: minmax(0, 1fr); }
  .stat-row { gap: 8px; }
  .stat { padding: 10px 12px; }
  .stat b { font-size: 18px; }
}
@media (max-width: 560px) {
  .page-actions { width: 100%; }
  .page-actions .input, .page-actions .select { flex: 1; min-width: 0; width: auto !important; }
}
</style>
