<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">礼品与体验课</div>
        <div class="page-sub">先把能送的东西录进来，AI 再按客户意向推荐送什么、怎么开口</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="load">刷新</button>
        <button v-if="canManage" class="btn btn-sm btn-primary" @click="openCreate">
          <Icon name="plus" :size="14" /> 新增物料
        </button>
      </div>
    </div>

    <div class="chip-tabs" style="margin-bottom: 14px">
      <button :class="{ on: tab === 'GIFTS' }" @click="tab = 'GIFTS'">物料库</button>
      <button :class="{ on: tab === 'RECOMMEND' }" @click="tab = 'RECOMMEND'">按意向推荐</button>
    </div>

    <template v-if="tab === 'GIFTS'">
      <div class="grid grid-3">
        <div v-for="gift in gifts" :key="gift.id" class="card gift-card">
          <div class="row">
            <div class="gift-icon"><Icon name="gift" :size="18" /></div>
            <div style="min-width: 0">
              <b style="font-size: 15px">{{ gift.name }}</b>
              <div class="small muted">{{ gift.typeLabel }}</div>
            </div>
            <span class="spacer"></span>
            <span class="tag" :class="gift.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
              {{ gift.status === 'ACTIVE' ? '可送' : '已下架' }}
            </span>
          </div>
          <div v-if="gift.valueText" class="small" style="margin-top: 8px">价值：{{ gift.valueText }}</div>
          <div class="small muted" style="margin-top: 4px">库存：{{ gift.stock || 0 }}</div>
          <p class="small muted gift-desc">{{ gift.description || '暂无说明' }}</p>
          <div v-if="canManage" class="row" style="margin-top: 8px">
            <span class="spacer"></span>
            <button class="btn btn-sm" @click="openEdit(gift)">编辑</button>
            <button class="btn btn-sm btn-ghost" @click="remove(gift)">下架</button>
          </div>
        </div>
        <div v-if="!gifts.length" class="card empty" style="grid-column: 1 / -1">
          <b>还没有可送的东西</b>先把体验课、小礼品、学员成果视频、图文资料录进来
        </div>
      </div>
    </template>

    <template v-else>
      <div class="card">
        <div class="card-title">选择线索，生成赠送建议</div>
        <div class="field-row" style="margin-top: 12px">
          <div class="field">
            <label>线索</label>
            <select v-model="leadId" class="select">
              <option :value="null">请选择线索</option>
              <option v-for="lead in leads" :key="lead.id" :value="lead.id">
                {{ lead.childName }} · {{ lead.intentLevel }} 级 · {{ lead.intentScore }} 分
              </option>
            </select>
          </div>
          <div class="field" style="justify-content: flex-end">
            <button class="btn btn-primary" :disabled="!leadId || loading" @click="recommend">
              <Icon name="spark" :size="14" /> {{ loading ? '生成中…' : '生成推荐' }}
            </button>
          </div>
        </div>
        <div v-if="!recommendation" class="empty">
          <b>还不知道送什么？</b>选一条线索，系统会按意向等级推荐体验课或礼品，并给出可以直接发家长的话术
        </div>
        <div v-else class="stack" style="margin-top: 14px">
          <div class="row">
            <span class="tag tag-amber">意向 {{ recommendation.level }} 级 · {{ recommendation.intentScore }} 分</span>
            <span class="tag tag-plain">规则推荐</span>
          </div>
          <div class="grid grid-2">
            <div v-for="item in recommendation.items" :key="item.id" class="recommend-item">
              <div class="row">
                <b class="small">{{ item.name }}</b>
                <span class="tag tag-plain">{{ item.typeLabel }}</span>
                <span class="spacer"></span>
                <span class="small muted">库存 {{ item.stock || 0 }}</span>
              </div>
              <p class="small muted" style="margin-top: 4px">{{ item.reason }}</p>
            </div>
          </div>
          <div class="ai-block">
            <div class="ai-head"><span class="ai-label">发给家长的话术</span></div>
            <p class="ai-text small">{{ recommendation.script }}</p>
            <div class="row" style="margin-top: 8px">
              <button class="btn btn-sm" @click="copyScript">复制话术</button>
            </div>
          </div>
        </div>
      </div>
    </template>

    <Drawer :open="formOpen" :title="form.id ? '编辑物料' : '新增物料'" @close="formOpen = false">
      <div class="stack">
        <div class="field"><label>名称</label><input v-model="form.name" class="input" placeholder="如 免费体验课 / 绘本礼盒" /></div>
        <div class="field-row">
          <div class="field">
            <label>类型</label>
            <select v-model="form.type" class="select">
              <option value="TRIAL_COURSE">体验课</option>
              <option value="GIFT">实物礼品</option>
              <option value="VIDEO">学员成果视频</option>
              <option value="DOC">图文资料</option>
              <option value="DISCOUNT">优惠权益</option>
            </select>
          </div>
          <div class="field"><label>库存</label><input v-model.number="form.stock" type="number" min="0" class="input" /></div>
        </div>
        <div class="field"><label>价值说明</label><input v-model="form.valueText" class="input" placeholder="如 价值 199 元 / 2 课时" /></div>
        <div class="field"><label>说明</label><textarea v-model="form.description" class="textarea" rows="3" placeholder="适用年龄、使用条件、话术提示"></textarea></div>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.name.trim()" @click="save">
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
const tab = ref('GIFTS')
const gifts = ref([])
const leads = ref([])
const leadId = ref(null)
const recommendation = ref(null)
const loading = ref(false)
const formOpen = ref(false)
const saving = ref(false)
const toast = ref('')
const form = reactive({ id: null, name: '', type: 'TRIAL_COURSE', stock: 10, valueText: '', description: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const load = async () => {
  try {
    gifts.value = await api.marketingGifts()
  } catch (e) {
    notify(e.message)
  }
}

const loadLeads = async () => {
  try {
    const page = await api.leads({ pool: 'ALL', page: 1, size: 100 })
    leads.value = page.items || []
  } catch (e) { /* 顾问无权限时忽略 */ }
}

const openCreate = () => {
  Object.assign(form, { id: null, name: '', type: 'TRIAL_COURSE', stock: 10, valueText: '', description: '' })
  formOpen.value = true
}

const openEdit = (gift) => {
  Object.assign(form, {
    id: gift.id, name: gift.name || '', type: gift.type || 'TRIAL_COURSE',
    stock: gift.stock || 0, valueText: gift.valueText || '', description: gift.description || ''
  })
  formOpen.value = true
}

const save = async () => {
  saving.value = true
  try {
    if (form.id) {
      await api.updateMarketingGift(form.id, { ...form })
    } else {
      await api.createMarketingGift({ ...form })
    }
    notify('已保存')
    formOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const remove = async (gift) => {
  if (!window.confirm(`下架「${gift.name}」？`)) return
  try {
    await api.deleteMarketingGift(gift.id)
    notify('已下架')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const recommend = async () => {
  loading.value = true
  try {
    recommendation.value = await api.recommendGift(leadId.value)
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const copyScript = async () => {
  const text = recommendation.value?.script || ''
  try {
    await navigator.clipboard.writeText(text)
    notify('话术已复制')
  } catch (e) {
    notify(text)
  }
}

onMounted(async () => {
  await load()
  await loadLeads()
})
</script>

<style scoped>
.gift-icon { width: 36px; height: 36px; border-radius: var(--r-sm); background: var(--amber-soft); color: var(--amber); display: grid; place-items: center; flex: none; }
.gift-desc { margin-top: 6px; line-height: 1.7; display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }
.recommend-item { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; background: #fff; }
</style>
