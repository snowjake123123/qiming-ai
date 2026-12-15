<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">销售话术库</div>
        <div class="page-sub">
          把价格、效果、时间、续费等高频异议沉淀成标准话术；支持 AI 生成、复制使用与使用次数统计
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="openAi">AI 生成话术</button>
        <button class="btn btn-sm btn-primary" @click="openEdit(null)">新增话术</button>
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row" style="gap: 8px; flex-wrap: wrap">
        <div class="seg">
          <button :class="{ on: category === '' }" @click="setCategory('')">全部</button>
          <button v-for="item in categories" :key="item.code" :class="{ on: category === item.code }"
                  @click="setCategory(item.code)">{{ item.name }}</button>
        </div>
        <span class="spacer"></span>
        <input v-model.trim="keyword" class="input" style="width: 220px" placeholder="搜索标题 / 内容 / 标签"
               @keyup.enter="load" />
        <button class="btn btn-sm" @click="load">查询</button>
      </div>
    </div>

    <div class="grid grid-3" style="margin-top: 14px">
      <div v-for="script in items" :key="script.id" class="card script">
        <div class="row">
          <span class="tag tag-jade">{{ script.categoryName }}</span>
          <span class="spacer"></span>
          <span class="small muted">已用 {{ script.useCount }} 次</span>
        </div>
        <b class="script-title">{{ script.title }}</b>
        <p class="script-content">{{ script.content }}</p>
        <div class="row" style="gap: 6px; flex-wrap: wrap">
          <span v-for="tag in tagList(script.tags)" :key="tag" class="tag tag-plain">{{ tag }}</span>
        </div>
        <div class="row" style="gap: 6px; margin-top: 10px">
          <button class="btn btn-sm btn-primary" @click="copy(script)">复制使用</button>
          <button class="btn btn-sm" @click="openEdit(script)">编辑</button>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost" @click="remove(script)">删除</button>
        </div>
      </div>
      <div v-if="!items.length" class="card">
        <div class="empty">
          <b>还没有话术</b>
          可以点右上角「AI 生成话术」，或先把顾问最常用的回复沉淀进来
        </div>
      </div>
    </div>

    <Drawer :open="editOpen" :title="form.id ? '编辑话术' : '新增话术'" @close="editOpen = false">
      <div class="stack">
        <div class="field">
          <label>场景分类</label>
          <select v-model="form.category" class="select">
            <option v-for="item in categories" :key="item.code" :value="item.code">{{ item.name }}</option>
          </select>
        </div>
        <div class="field">
          <label>标题</label>
          <input v-model.trim="form.title" class="input" placeholder="如 家长说太贵了" />
        </div>
        <div class="field">
          <label>话术内容</label>
          <textarea v-model.trim="form.content" class="input" rows="6" placeholder="可直接发给家长的口语化回复" />
        </div>
        <div class="field">
          <label>标签（逗号分隔）</label>
          <input v-model.trim="form.tags" class="input" placeholder="如 价格,分期,试听" />
        </div>
        <button class="btn btn-primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存话术' }}</button>
      </div>
    </Drawer>

    <Drawer :open="aiOpen" title="AI 生成话术" @close="aiOpen = false">
      <div class="stack">
        <div class="field">
          <label>场景分类</label>
          <select v-model="aiForm.category" class="select">
            <option v-for="item in categories" :key="item.code" :value="item.code">{{ item.name }}</option>
          </select>
        </div>
        <div class="field">
          <label>家长情况 / 沟通目标</label>
          <textarea v-model.trim="aiForm.topic" class="input" rows="4"
                    placeholder="如：孩子上了 3 个月，家长觉得效果不明显，想停课" />
        </div>
        <button class="btn btn-primary" :disabled="aiLoading" @click="generate">{{ aiLoading ? '生成中…' : '生成话术' }}</button>
        <div v-if="generated" class="card" style="margin-top: 4px">
          <div class="row"><span class="tag tag-jade">{{ generated.categoryName || 'AI' }}</span><span class="spacer"></span>
            <span class="small muted">{{ generated.source === 'MODEL' ? 'AI 生成' : '模板兜底' }}</span>
          </div>
          <b class="script-title">{{ generated.title }}</b>
          <p class="script-content">{{ generated.content }}</p>
          <div class="row" style="gap: 6px">
            <button class="btn btn-sm btn-primary" @click="saveGenerated">保存到话术库</button>
            <button class="btn btn-sm" @click="copy(generated)">复制</button>
          </div>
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

const loading = ref(false)
const saving = ref(false)
const aiLoading = ref(false)
const items = ref([])
const categories = ref([])
const category = ref('')
const keyword = ref('')
const editOpen = ref(false)
const aiOpen = ref(false)
const generated = ref(null)
const toast = ref('')
const form = reactive({ id: null, category: 'OBJECTION', title: '', content: '', tags: '' })
const aiForm = reactive({ category: 'PRICE', topic: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}
const tagList = (tags) => String(tags || '').split(/[,，]/).map((tag) => tag.trim()).filter(Boolean)

const load = async () => {
  loading.value = true
  try {
    items.value = await api.scripts({ category: category.value || undefined, keyword: keyword.value || undefined })
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const setCategory = (value) => {
  category.value = value
  load()
}

const openEdit = (script) => {
  Object.assign(form, {
    id: script?.id || null,
    category: script?.category || (category.value || 'OBJECTION'),
    title: script?.title || '',
    content: script?.content || '',
    tags: script?.tags || ''
  })
  editOpen.value = true
}

const save = async () => {
  if (!form.title || !form.content) {
    notify('请填写标题和话术内容')
    return
  }
  saving.value = true
  try {
    if (form.id) await api.updateScript(form.id, { ...form })
    else await api.saveScript({ ...form })
    notify('话术已保存')
    editOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const remove = async (script) => {
  try {
    await api.deleteScript(script.id)
    notify('已删除')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const copy = async (script) => {
  try {
    await navigator.clipboard.writeText(script.content)
    if (script.id) await api.useScript(script.id)
    notify('话术已复制，可直接粘贴到企微')
    await load()
  } catch (e) {
    notify('复制失败，请手动选择文本复制')
  }
}

const openAi = () => {
  generated.value = null
  aiOpen.value = true
}

const generate = async () => {
  if (!aiForm.topic) {
    notify('请填写家长情况与沟通目标')
    return
  }
  aiLoading.value = true
  try {
    generated.value = await api.aiScript({ category: aiForm.category, topic: aiForm.topic })
  } catch (e) {
    notify(e.message)
  } finally {
    aiLoading.value = false
  }
}

const saveGenerated = async () => {
  if (!generated.value) return
  try {
    await api.saveScript({
      category: generated.value.category || aiForm.category,
      title: generated.value.title,
      content: generated.value.content,
      tags: generated.value.tags
    })
    notify('已保存到话术库')
    aiOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  try {
    categories.value = await api.scriptCategories()
  } catch (e) {
    /* 分类加载失败时仍可展示全部 */
  }
  await load()
})
</script>

<style scoped>
.grid-3 { display: grid; grid-template-columns: repeat(3, 1fr); gap: 14px; }
.script { display: flex; flex-direction: column; gap: 8px; }
.script-title { font-size: 15px; color: var(--pine-deep); }
.script-content { font-size: 12.5px; color: var(--ink-2); line-height: 1.7; white-space: pre-wrap; margin: 0; }
@media (max-width: 1200px) { .grid-3 { grid-template-columns: repeat(2, 1fr); } }
@media (max-width: 900px) { .grid-3 { grid-template-columns: 1fr; } }
</style>
