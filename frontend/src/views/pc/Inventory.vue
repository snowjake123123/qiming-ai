<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">物资与采购</div>
        <div class="page-sub">教具库存、低库存预警、多校区调拨与采购单统一在这里管理；出入库自动留流水，采购入库后自动增加库存</div>
      </div>
      <div class="page-actions">
        <button class="btn" @click="goPurchase">采购单</button>
        <button class="btn" @click="refresh">刷新</button>
        <button v-if="tab === 'items'" class="btn btn-primary" @click="openItem()">新增物品</button>
        <button v-else-if="tab === 'transfers' && canTransfer" class="btn btn-primary" @click="openTransfer">
          新建调拨
        </button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="物资模块" />

    <div class="grid grid-3" style="margin-bottom: 12px">
      <div class="metric">
        <div class="m-label">物品数</div>
        <div class="m-value">{{ stats.itemCount || 0 }}<small>种</small></div>
      </div>
      <div class="metric">
        <div class="m-label">低库存预警</div>
        <div class="m-value">{{ stats.lowStockCount || 0 }}<small>种</small></div>
        <div v-if="stats.lowStockCount" class="m-hint">需要尽快补货</div>
      </div>
      <div class="metric accent">
        <div class="m-label">待处理调拨</div>
        <div class="m-value">{{ stats.pendingTransferCount || 0 }}<small>单</small></div>
        <div class="m-hint">含待发货与在途</div>
      </div>
    </div>

    <div class="row" style="gap: 8px; flex-wrap: wrap; margin-bottom: 12px">
      <button
        v-for="t in tabs"
        :key="t.value"
        class="btn btn-sm"
        :class="{ 'btn-primary': tab === t.value }"
        @click="switchTab(t.value)"
      >
        {{ t.label }}
      </button>
      <span class="spacer"></span>
      <span v-if="tab === 'items'" class="muted small">
        共 {{ items.length }} 种 · 低库存 {{ stats.lowStockCount || 0 }} 种
      </span>
      <span v-else-if="tab === 'transfers'" class="muted small">待发货与在途单需要跟进</span>
      <span v-else class="muted small">最近 100 条出入库记录</span>
    </div>

    <template v-if="tab === 'items'">
      <div class="row" style="gap: 8px; flex-wrap: wrap; margin-bottom: 10px">
        <input v-model="keyword" class="input" style="width: 200px" placeholder="搜索名称 / 分类" @keyup.enter="loadItems" />
        <select v-model="campusId" class="select" style="width: 160px" @change="loadItems">
          <option value="">全部校区</option>
          <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
        <button class="btn btn-sm" @click="loadItems">查询</button>
      </div>

      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>名称</th>
              <th>分类</th>
              <th>校区</th>
              <th>库存</th>
              <th>预警</th>
              <th style="width: 240px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in items" :key="row.id">
              <td class="name">{{ row.name }}</td>
              <td>{{ row.category || '-' }}</td>
              <td>{{ row.campusName }}</td>
              <td>
                <b>{{ row.stock }}</b><span class="small muted"> {{ row.unit || '' }}</span>
              </td>
              <td>
                <span v-if="row.lowStock" class="tag tag-cinnabar">低库存 ≤{{ row.minStock }}</span>
                <span v-else class="tag tag-jade">充足</span>
              </td>
              <td>
                <button class="btn btn-sm" @click="openInOut(row, 'IN')">入库</button>
                <button class="btn btn-sm" @click="openInOut(row, 'OUT')">出库</button>
                <button class="btn btn-sm" @click="openItem(row)">编辑</button>
                <button v-if="canTransfer" class="btn btn-sm" @click="removeItem(row)">删除</button>
              </td>
            </tr>
            <tr v-if="!items.length">
              <td colspan="6" class="muted">还没有物品，先新增一件教具或物料</td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>

    <template v-else-if="tab === 'records'">
      <div class="row" style="gap: 8px; flex-wrap: wrap; margin-bottom: 10px">
        <select v-model="recordItemId" class="select" style="width: 240px" @change="loadRecords">
          <option value="">全部物品</option>
          <option v-for="item in items" :key="item.id" :value="item.id">
            {{ item.name }}（{{ item.campusName }}）
          </option>
        </select>
        <button class="btn btn-sm" @click="loadRecords">查询</button>
      </div>

      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>时间</th>
              <th>物品</th>
              <th>类型</th>
              <th>数量</th>
              <th>库存变化</th>
              <th>操作人</th>
              <th>备注</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in records" :key="row.id">
              <td class="small muted">{{ row.createdAt || '-' }}</td>
              <td>{{ row.itemName }}</td>
              <td><span class="tag" :class="recordTone(row.type)">{{ recordLabel(row.type) }}</span></td>
              <td>{{ row.qty }}<span class="small muted"> {{ row.unit || '' }}</span></td>
              <td class="small">{{ row.beforeStock }} → <b>{{ row.afterStock }}</b></td>
              <td>{{ row.operatorName || '-' }}</td>
              <td class="small muted">{{ row.remark || '-' }}</td>
            </tr>
            <tr v-if="!records.length">
              <td colspan="7" class="muted">还没有出入库流水</td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>

    <template v-else>
      <div class="row" style="gap: 8px; flex-wrap: wrap; margin-bottom: 10px">
        <button
          v-for="s in transferTabs"
          :key="s.value"
          class="btn btn-sm"
          :class="{ 'btn-primary': transferStatus === s.value }"
          @click="setTransferStatus(s.value)"
        >
          {{ s.label }}
        </button>
      </div>

      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr>
              <th>调拨方向</th>
              <th>物品</th>
              <th>数量</th>
              <th>状态</th>
              <th>备注</th>
              <th style="width: 220px">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in transfers" :key="row.id">
              <td>
                {{ row.fromCampusName }} <span class="muted">→</span> <b>{{ row.toCampusName }}</b>
              </td>
              <td>{{ row.itemName }}</td>
              <td>{{ row.qty }}<span class="small muted"> {{ row.unit || '' }}</span></td>
              <td><span class="tag" :class="transferTone(row.status)">{{ transferLabel(row.status) }}</span></td>
              <td class="small muted">{{ row.remark || '-' }}</td>
              <td>
                <template v-if="canTransfer">
                  <button v-if="row.status === 'PENDING'" class="btn btn-sm btn-primary" @click="ship(row)">发货</button>
                  <button v-if="row.status === 'SHIPPED'" class="btn btn-sm btn-primary" @click="confirm(row)">
                    确认到货
                  </button>
                  <button v-if="row.status === 'PENDING'" class="btn btn-sm" @click="cancel(row)">取消</button>
                  <span v-if="row.status === 'DONE' || row.status === 'CANCELED'" class="muted small">已结束</span>
                </template>
                <span v-else class="muted small">仅校长可操作调拨</span>
              </td>
            </tr>
            <tr v-if="!transfers.length">
              <td colspan="6" class="muted">还没有调拨单</td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>

    <div v-if="itemOpen" class="qm-mask" @click.self="itemOpen = false">
      <div class="qm-panel">
        <div class="qm-panel-head">{{ itemForm.id ? '编辑物品' : '新增物品' }}</div>
        <div class="qm-panel-body">
          <div class="field">
            <label>名称</label>
            <input v-model="itemForm.name" placeholder="如 白板笔 / 单词卡片" />
          </div>
          <div class="field">
            <label>分类</label>
            <select v-model="itemForm.category">
              <option v-for="c in categories" :key="c" :value="c">{{ c }}</option>
            </select>
          </div>
          <div class="field">
            <label>单位</label>
            <input v-model="itemForm.unit" placeholder="个 / 套 / 箱" />
          </div>
          <div class="field">
            <label>校区</label>
            <select v-model="itemForm.campusId">
              <option value="">默认校区</option>
              <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div v-if="!itemForm.id" class="field">
            <label>初始库存</label>
            <input v-model="itemForm.stock" type="number" min="0" placeholder="0" />
          </div>
          <div class="field">
            <label>低库存预警值</label>
            <input v-model="itemForm.minStock" type="number" min="0" placeholder="0" />
          </div>
          <div class="field">
            <label>备注</label>
            <input v-model="itemForm.remark" placeholder="可选" />
          </div>
          <div v-if="itemForm.id" class="small muted">库存只能在「入库 / 出库」里调整，修改数量请走出入库</div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="itemOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="saving" @click="submitItem">{{ saving ? '保存中' : '保存' }}</button>
        </div>
      </div>
    </div>

    <div v-if="inOutOpen" class="qm-mask" @click.self="inOutOpen = false">
      <div class="qm-panel">
        <div class="qm-panel-head">{{ inOutForm.type === 'IN' ? '入库' : '出库' }} · {{ inOutForm.name }}</div>
        <div class="qm-panel-body">
          <div class="small muted">
            当前库存 {{ inOutForm.stock }} {{ inOutForm.unit || '' }} · {{ inOutForm.campusName }}
          </div>
          <div class="field">
            <label>{{ inOutForm.type === 'IN' ? '入库数量' : '出库数量' }}</label>
            <input v-model="inOutForm.qty" type="number" min="1" placeholder="请输入数量" />
          </div>
          <div class="field">
            <label>备注</label>
            <input v-model="inOutForm.remark" :placeholder="inOutForm.type === 'IN' ? '如 采购到货' : '如 课堂领用'" />
          </div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="inOutOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="saving" @click="submitInOut">
            {{ saving ? '提交中' : '确定' }}
          </button>
        </div>
      </div>
    </div>

    <div v-if="transferOpen" class="qm-mask" @click.self="transferOpen = false">
      <div class="qm-panel">
        <div class="qm-panel-head">新建调拨</div>
        <div class="qm-panel-body">
          <div class="field">
            <label>调出校区</label>
            <select v-model="transferForm.fromCampusId" @change="transferForm.itemId = ''">
              <option value="">请选择调出校区</option>
              <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>调入校区</label>
            <select v-model="transferForm.toCampusId">
              <option value="">请选择调入校区</option>
              <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field">
            <label>物品</label>
            <select v-model="transferForm.itemId">
              <option value="">请选择物品</option>
              <option v-for="item in transferItems" :key="item.id" :value="item.id">
                {{ item.name }}（库存 {{ item.stock }} {{ item.unit || '' }}）
              </option>
            </select>
          </div>
          <div class="field">
            <label>调拨数量</label>
            <input v-model="transferForm.qty" type="number" min="1" placeholder="请输入数量" />
          </div>
          <div class="field">
            <label>备注</label>
            <input v-model="transferForm.remark" placeholder="可选，如 校区补货" />
          </div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="transferOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="saving" @click="submitTransfer">
            {{ saving ? '提交中' : '提交调拨' }}
          </button>
        </div>
      </div>
    </div>

    <Toast :text="toastText" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

// 教具库存与采购单合并为一个「物资与采购」模块，菜单只保留本页入口
const moduleTabs = [
  { label: '教具库存', to: '/pc/inventory' },
  { label: '采购单', to: '/pc/purchase', roles: ['BOSS', 'PLATFORM_ADMIN'] }
]

const router = useRouter()
const auth = useAuthStore()
const canTransfer = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role || ''))

// 采购单入库后会落到这里的库存，入口放在库存页最顺手
const goPurchase = () => router.push('/pc/purchase')

const tabs = [
  { value: 'items', label: '物品种类' },
  { value: 'records', label: '出入库流水' },
  { value: 'transfers', label: '校区调拨' }
]

const transferTabs = [
  { value: '', label: '全部' },
  { value: 'PENDING', label: '待发货' },
  { value: 'SHIPPED', label: '在途' },
  { value: 'DONE', label: '已到货' },
  { value: 'CANCELED', label: '已取消' }
]

const categories = ['教具', '教材', '耗材', '礼品', '办公用品', '其他']

const tab = ref('items')
const stats = ref({ itemCount: 0, lowStockCount: 0, pendingTransferCount: 0 })
const campuses = ref([])
const items = ref([])
const records = ref([])
const transfers = ref([])
const keyword = ref('')
const campusId = ref('')
const recordItemId = ref('')
const transferStatus = ref('')
const toastText = ref('')
const saving = ref(false)

const itemOpen = ref(false)
const inOutOpen = ref(false)
const transferOpen = ref(false)
const itemForm = ref(emptyItem())
const inOutForm = ref({ id: '', name: '', type: 'IN', qty: '', remark: '', stock: 0, unit: '', campusName: '' })
const transferForm = ref(emptyTransfer())

function emptyItem() {
  return { id: '', name: '', category: '教具', unit: '个', campusId: '', stock: '', minStock: '', remark: '' }
}

function emptyTransfer() {
  return { fromCampusId: '', toCampusId: '', itemId: '', qty: '', remark: '' }
}

const notify = (text) => {
  toastText.value = text
  setTimeout(() => (toastText.value = ''), 2200)
}

const recordLabel = (type) =>
  ({ IN: '入库', OUT: '出库', ADJUST: '盘点', TRANSFER_OUT: '调出', TRANSFER_IN: '调入' })[type] || type

const recordTone = (type) => {
  if (type === 'IN' || type === 'TRANSFER_IN') return 'tag-jade'
  if (type === 'OUT' || type === 'TRANSFER_OUT') return 'tag-cinnabar'
  return 'tag-amber'
}

const transferLabel = (status) =>
  ({ PENDING: '待发货', SHIPPED: '在途', DONE: '已到货', CANCELED: '已取消' })[status] || status

const transferTone = (status) => {
  if (status === 'DONE') return 'tag-jade'
  if (status === 'CANCELED') return 'tag-plain'
  if (status === 'SHIPPED') return 'tag-amber'
  return 'tag-cinnabar'
}

// 调拨只能选调出校区里的物品，避免出现跨校区扣减
const transferItems = computed(() => {
  const campus = Number(transferForm.value.fromCampusId) || null
  return campus ? items.value.filter((item) => item.campusId === campus) : items.value
})

const loadCampuses = async () => {
  try {
    const data = await api.campuses()
    campuses.value = data.items || []
  } catch (e) {
    notify(e.message)
  }
}

const loadStats = async () => {
  try {
    stats.value = (await api.inventoryStats()) || {}
  } catch (e) {
    notify(e.message)
  }
}

const loadItems = async () => {
  try {
    items.value = await api.inventoryItems({
      keyword: keyword.value || undefined,
      campusId: campusId.value ? Number(campusId.value) : undefined
    })
  } catch (e) {
    notify(e.message)
  }
}

const loadRecords = async () => {
  try {
    records.value = await api.inventoryRecords({
      itemId: recordItemId.value ? Number(recordItemId.value) : undefined,
      limit: 100
    })
  } catch (e) {
    notify(e.message)
  }
}

const loadTransfers = async () => {
  try {
    transfers.value = await api.inventoryTransfers({ status: transferStatus.value || undefined })
  } catch (e) {
    notify(e.message)
  }
}

const refresh = async () => {
  await Promise.all([loadStats(), loadItems()])
  if (tab.value === 'records') await loadRecords()
  if (tab.value === 'transfers') await loadTransfers()
}

const switchTab = async (value) => {
  tab.value = value
  if (value === 'records') await loadRecords()
  if (value === 'transfers') await loadTransfers()
}

const setTransferStatus = async (value) => {
  transferStatus.value = value
  await loadTransfers()
}

const openItem = (row) => {
  itemForm.value = row
    ? {
        id: row.id,
        name: row.name || '',
        category: row.category || '教具',
        unit: row.unit || '',
        campusId: row.campusId || '',
        stock: row.stock,
        minStock: row.minStock,
        remark: row.remark || ''
      }
    : emptyItem()
  itemOpen.value = true
}

const submitItem = async () => {
  if (!itemForm.value.name.trim()) {
    notify('请填写物品名称')
    return
  }
  saving.value = true
  try {
    const payload = {
      name: itemForm.value.name.trim(),
      category: itemForm.value.category,
      unit: itemForm.value.unit,
      campusId: itemForm.value.campusId ? Number(itemForm.value.campusId) : null,
      minStock: itemForm.value.minStock === '' ? 0 : Number(itemForm.value.minStock),
      remark: itemForm.value.remark
    }
    if (itemForm.value.id) {
      await api.updateInventoryItem(itemForm.value.id, payload)
      notify('物品已更新')
    } else {
      payload.stock = itemForm.value.stock === '' ? 0 : Number(itemForm.value.stock)
      await api.createInventoryItem(payload)
      notify('物品已创建')
    }
    itemOpen.value = false
    await refresh()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const removeItem = async (row) => {
  if (!window.confirm(`确定删除物品「${row.name}」？删除后流水仍保留`)) return
  try {
    await api.deleteInventoryItem(row.id)
    notify('物品已删除')
    await refresh()
  } catch (e) {
    notify(e.message)
  }
}

const openInOut = (row, type) => {
  inOutForm.value = {
    id: row.id,
    name: row.name,
    type,
    qty: '',
    remark: '',
    stock: row.stock,
    unit: row.unit || '',
    campusName: row.campusName || ''
  }
  inOutOpen.value = true
}

const submitInOut = async () => {
  const qty = Number(inOutForm.value.qty)
  if (!qty || qty <= 0) {
    notify('请输入大于 0 的数量')
    return
  }
  saving.value = true
  try {
    await api.inventoryInOut(inOutForm.value.id, {
      type: inOutForm.value.type,
      qty,
      remark: inOutForm.value.remark
    })
    notify(inOutForm.value.type === 'IN' ? '入库成功' : '出库成功')
    inOutOpen.value = false
    await refresh()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openTransfer = () => {
  transferForm.value = emptyTransfer()
  transferOpen.value = true
}

const submitTransfer = async () => {
  if (!transferForm.value.fromCampusId || !transferForm.value.toCampusId) {
    notify('请选择调出与调入校区')
    return
  }
  if (Number(transferForm.value.fromCampusId) === Number(transferForm.value.toCampusId)) {
    notify('调出与调入校区不能相同')
    return
  }
  if (!transferForm.value.itemId) {
    notify('请选择调拨物品')
    return
  }
  const qty = Number(transferForm.value.qty)
  if (!qty || qty <= 0) {
    notify('请输入大于 0 的调拨数量')
    return
  }
  saving.value = true
  try {
    await api.createInventoryTransfer({
      fromCampusId: Number(transferForm.value.fromCampusId),
      toCampusId: Number(transferForm.value.toCampusId),
      itemId: Number(transferForm.value.itemId),
      qty,
      remark: transferForm.value.remark
    })
    notify('调拨单已创建，待发货')
    transferOpen.value = false
    await refresh()
    await loadTransfers()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const ship = async (row) => {
  try {
    await api.shipInventoryTransfer(row.id)
    notify('已发货，调出校区库存已扣减')
    await refresh()
    await loadTransfers()
  } catch (e) {
    notify(e.message)
  }
}

const confirm = async (row) => {
  try {
    await api.confirmInventoryTransfer(row.id)
    notify('已确认到货，调入校区库存已增加')
    await refresh()
    await loadTransfers()
  } catch (e) {
    notify(e.message)
  }
}

const cancel = async (row) => {
  try {
    await api.cancelInventoryTransfer(row.id)
    notify('调拨单已取消')
    await refresh()
    await loadTransfers()
  } catch (e) {
    notify(e.message)
  }
}

onMounted(async () => {
  await loadCampuses()
  await refresh()
})
</script>

<style scoped>
.qm-mask {
  position: fixed;
  inset: 0;
  background: rgba(17, 24, 39, 0.45);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 2000;
}
.qm-panel {
  width: 440px;
  max-width: 92vw;
  background: #fff;
  border-radius: 12px;
  overflow: hidden;
  box-shadow: 0 18px 48px rgba(0, 0, 0, 0.18);
}
.qm-panel-head {
  padding: 14px 18px;
  font-weight: 600;
  border-bottom: 1px solid rgba(0, 0, 0, 0.06);
}
.qm-panel-body {
  padding: 16px 18px;
  display: grid;
  gap: 12px;
  max-height: 68dvh;
  overflow-y: auto;
}
.qm-panel-foot {
  padding: 12px 18px;
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  border-top: 1px solid rgba(0, 0, 0, 0.06);
}
.field {
  display: grid;
  gap: 6px;
}
.field label {
  font-size: 12px;
  color: var(--muted, #6b7280);
}
.field input,
.field select {
  height: 34px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid rgba(0, 0, 0, 0.14);
}

@media (max-width: 860px) {
  .table-wrap {
    width: 100%;
    overflow-x: auto;
    -webkit-overflow-scrolling: touch;
  }
  .table {
    min-width: 720px;
  }
  .qm-mask {
    align-items: flex-end;
  }
  .qm-panel {
    width: 100% !important;
    max-width: 100%;
    max-height: 92dvh;
    overflow-y: auto;
    border-radius: 20px 20px 0 0;
  }
  .qm-panel-foot {
    position: sticky;
    bottom: 0;
    background: #fff;
    padding-bottom: calc(12px + env(safe-area-inset-bottom));
  }
  .qm-panel-foot .btn {
    flex: 1;
  }
  .row {
    width: 100%;
  }
}
</style>
