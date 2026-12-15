<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">采购单</div>
        <div class="page-sub">采购单 → 提交 → 入库，入库后库存数量与出入库流水自动登记，不会重复加库存</div>
      </div>
      <div class="page-actions">
        <button class="btn" @click="refresh">刷新</button>
        <button class="btn" @click="openSuppliers">供应商</button>
        <button class="btn btn-primary" @click="openCreate()">新建采购单</button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="物资模块" />

    <div class="card pad-sm" style="margin-bottom: 14px">
      <div class="row" style="gap: 10px">
        <div class="seg">
          <button
            v-for="s in statusTabs"
            :key="s.value"
            :class="{ on: status === s.value }"
            @click="setStatus(s.value)"
          >
            {{ s.label }}
          </button>
        </div>
        <span class="small muted">创建时间</span>
        <input v-model="from" type="date" class="input" style="width: 150px" @change="reload" />
        <span class="muted small">至</span>
        <input v-model="to" type="date" class="input" style="width: 150px" @change="reload" />
        <button class="btn btn-sm" @click="resetFilter">重置</button>
        <span class="spacer"></span>
        <template v-if="total > 0">
          <span class="small muted">共 {{ total }} 单 · 第 {{ page }} / {{ pageCount }} 页</span>
          <select v-model.number="size" class="select" style="width: 110px" @change="reload">
            <option :value="20">每页 20 条</option>
            <option :value="50">每页 50 条</option>
            <option :value="100">每页 100 条</option>
          </select>
          <button class="btn btn-sm" :disabled="page <= 1" @click="goPage(page - 1)">上一页</button>
          <button class="btn btn-sm" :disabled="page >= pageCount" @click="goPage(page + 1)">下一页</button>
        </template>
      </div>
    </div>

    <div class="table-wrap">
      <table class="table">
        <thead>
          <tr>
            <th>单号</th>
            <th>供应商</th>
            <th>校区</th>
            <th>金额</th>
            <th>状态</th>
            <th>明细</th>
            <th>创建</th>
            <th style="width: 260px">操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in rows" :key="row.id">
            <td class="name">{{ row.orderNo || '-' }}</td>
            <td>{{ row.supplierName }}</td>
            <td>{{ row.campusName }}</td>
            <td :class="{ muted: row.terminal }">
              ¥{{ money(row.totalAmount) }}<span v-if="row.terminal" class="small">（原金额）</span>
            </td>
            <td>
              <span class="tag" :class="statusTone(row.status)">{{ statusLabel(row.status) }}</span>
              <div v-if="row.status === 'RECEIVED'" class="small muted">{{ row.payStatusLabel || '未付款' }}</div>
            </td>
            <td class="small muted">{{ (row.items || []).length }} 项</td>
            <td class="small muted">{{ formatTime(row.createdAt) }}</td>
            <td>
              <button class="btn btn-sm" @click="openDetail(row)">查看</button>
              <button v-if="row.status === 'DRAFT'" class="btn btn-sm" @click="openCreate(row)">编辑</button>
              <button v-if="row.status === 'DRAFT'" class="btn btn-sm btn-primary" @click="submitOrder(row)">
                提交
              </button>
              <button v-if="row.status === 'SUBMITTED'" class="btn btn-sm btn-primary" @click="receiveOrder(row)">
                入库
              </button>
              <button
                v-if="row.status === 'DRAFT' || row.status === 'SUBMITTED'"
                class="btn btn-sm"
                @click="cancelOrder(row)"
              >
                取消
              </button>
              <button v-if="row.status === 'RECEIVED' && row.payStatus !== 'PAID'"
                      class="btn btn-sm" @click="payOrder(row)">登记付款</button>
              <button v-if="row.status === 'RECEIVED'" class="btn btn-sm btn-ghost" @click="voidOrder(row)">
                作废红冲
              </button>
              <span v-if="row.terminal" class="muted small">
                {{ statusLabel(row.status) }} · {{ row.payStatusLabel || '无需付款' }}
              </span>
            </td>
          </tr>
          <tr v-if="!rows.length">
            <td colspan="8" class="muted">还没有采购单，先新建一张，入库后库存自动增加</td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-if="formOpen" class="qm-mask" @click.self="formOpen = false">
      <div class="qm-panel wide">
        <div class="qm-panel-head">{{ form.id ? '编辑采购单 · ' + form.orderNo : '新建采购单' }}</div>
        <div class="qm-panel-body">
          <div class="grid grid-2">
            <div class="field">
              <label>供应商</label>
              <input v-model="form.supplierName" list="purchase-suppliers" placeholder="如 晨光文具" />
              <datalist id="purchase-suppliers">
                <option v-for="s in suppliers" :key="s.id" :value="s.name">{{ s.name }}</option>
              </datalist>
            </div>
            <div class="field">
              <label>入库校区</label>
              <select v-model="form.campusId">
                <option value="">默认校区</option>
                <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
              </select>
            </div>
          </div>
          <div class="field">
            <label>备注</label>
            <input v-model="form.remark" placeholder="可选，如 秋季开班补货" />
          </div>

          <div class="line-head">
            <span>采购明细</span>
            <span class="spacer"></span>
            <button class="btn btn-sm" @click="addLine">添加明细</button>
          </div>
          <div class="table-wrap">
            <table class="table">
              <thead>
                <tr>
                  <th style="width: 200px">库存品</th>
                  <th>名称</th>
                  <th style="width: 90px">数量</th>
                  <th style="width: 110px">单价</th>
                  <th style="width: 90px">小计</th>
                  <th style="width: 60px"></th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(line, index) in form.items" :key="index">
                  <td>
                    <select v-model="line.itemId" @change="syncLineName(line)">
                      <option value="">按名称匹配</option>
                      <option v-for="item in itemOptions" :key="item.id" :value="item.id">
                        {{ item.name }}（{{ item.campusName }}）
                      </option>
                    </select>
                  </td>
                  <td>
                    <input v-model="line.itemName" :disabled="!!line.itemId" placeholder="物品名称" />
                  </td>
                  <td><input v-model="line.quantity" type="number" min="1" placeholder="0" /></td>
                  <td><input v-model="line.unitPrice" type="number" min="0" step="0.01" placeholder="0.00" /></td>
                  <td class="small">¥{{ money(lineAmount(line)) }}</td>
                  <td>
                    <button class="btn btn-sm" :disabled="form.items.length <= 1" @click="removeLine(index)">
                      删除
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="row">
            <span class="muted small">按名称匹配的明细，入库时会去库存里找同名物品，找不到会提示先建档</span>
            <span class="spacer"></span>
            <b>合计 ¥{{ money(formTotal) }}</b>
          </div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="formOpen = false">取消</button>
          <button class="btn btn-pine" :disabled="saving" @click="save(false)">
            {{ saving ? '保存中' : '保存草稿' }}
          </button>
          <button v-if="!form.id" class="btn btn-primary" :disabled="saving" @click="save(true)">
            保存并提交
          </button>
        </div>
      </div>
    </div>

    <div v-if="detailOpen" class="qm-mask" @click.self="detailOpen = false">
      <div class="qm-panel wide">
        <div class="qm-panel-head">采购单 {{ detail.orderNo }}</div>
        <div class="qm-panel-body">
          <div class="grid grid-2">
            <div>供应商：<b>{{ detail.supplierName || '-' }}</b></div>
            <div>校区：<b>{{ detail.campusName || '总部' }}</b></div>
            <div>状态：<span class="tag" :class="statusTone(detail.status)">{{ statusLabel(detail.status) }}</span></div>
            <div>付款：<b>{{ detail.payStatusLabel || '未付款' }}</b><span v-if="detail.paidAt" class="small muted"> · {{ formatTime(detail.paidAt) }}</span></div>
            <div>金额：<b>¥{{ money(detail.totalAmount) }}</b></div>
            <div>创建：{{ detail.creatorName || '-' }} · {{ formatTime(detail.createdAt) }}</div>
            <div>入库时间：{{ detail.receivedAt ? formatTime(detail.receivedAt) : '未入库' }}</div>
          </div>
          <div v-if="detail.remark" class="small muted">备注：{{ detail.remark }}</div>
          <div class="table-wrap">
            <table class="table">
              <thead>
                <tr>
                  <th>物品</th>
                  <th style="width: 90px">数量</th>
                  <th style="width: 110px">单价</th>
                  <th style="width: 110px">小计</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="line in detail.items || []" :key="line.id">
                  <td>{{ line.itemName }}</td>
                  <td>{{ line.quantity }}</td>
                  <td>¥{{ money(line.unitPrice) }}</td>
                  <td>¥{{ money(line.amount) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="detailOpen = false">关闭</button>
        </div>
      </div>
    </div>

    <div v-if="supplierOpen" class="qm-mask" @click.self="supplierOpen = false">
      <div class="qm-panel">
        <div class="qm-panel-head">供应商</div>
        <div class="qm-panel-body">
          <div v-for="s in suppliers" :key="s.id" class="supplier-row">
            <div>
              <b>{{ s.name }}</b>
              <div class="small muted">{{ [s.contact, s.phone].filter(Boolean).join(' · ') || '暂无联系方式' }}</div>
            </div>
            <span class="small muted">{{ s.remark || '' }}</span>
          </div>
          <div v-if="!suppliers.length" class="small muted">还没有维护供应商，可在下方添加</div>
          <template v-if="canManage">
            <div class="field">
              <label>新增 / 更新供应商</label>
              <input v-model="supplierForm.name" placeholder="供应商名称（同名视为同一条）" />
            </div>
            <div class="grid grid-2">
              <div class="field">
                <label>联系人</label>
                <input v-model="supplierForm.contact" placeholder="可选" />
              </div>
              <div class="field">
                <label>电话</label>
                <input v-model="supplierForm.phone" placeholder="可选" />
              </div>
            </div>
            <div class="field">
              <label>备注</label>
              <input v-model="supplierForm.remark" placeholder="可选" />
            </div>
          </template>
          <div v-else class="small muted">仅校长或平台管理员可维护供应商</div>
        </div>
        <div class="qm-panel-foot">
          <button class="btn" @click="supplierOpen = false">关闭</button>
          <button v-if="canManage" class="btn btn-primary" :disabled="saving" @click="saveSupplier">保存供应商</button>
        </div>
      </div>
    </div>

    <Toast :text="toastText" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../../api'
import { purchaseApi } from '../../api/purchase'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

const moduleTabs = [
  { label: '教具库存', to: '/pc/inventory' },
  { label: '采购单', to: '/pc/purchase', roles: ['BOSS', 'PLATFORM_ADMIN'] }
]

const auth = useAuthStore()
const canManage = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role || ''))

const statusTabs = [
  { value: '', label: '全部' },
  { value: 'DRAFT', label: '草稿' },
  { value: 'SUBMITTED', label: '待入库' },
  { value: 'RECEIVED', label: '已入库' },
  { value: 'VOIDED', label: '已作废' },
  { value: 'CANCELED', label: '已取消' }
]

const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const status = ref('')
const from = ref('')
const to = ref('')
const campuses = ref([])
const inventoryItems = ref([])
const suppliers = ref([])
const toastText = ref('')
const saving = ref(false)

const formOpen = ref(false)
const detailOpen = ref(false)
const supplierOpen = ref(false)
const form = ref(emptyForm())
const detail = ref({})
const supplierForm = ref({ name: '', contact: '', phone: '', remark: '' })

const pageCount = computed(() => Math.max(Math.ceil(total.value / size.value), 1))
const itemOptions = computed(() => inventoryItems.value)
const formTotal = computed(() =>
  form.value.items.reduce((sum, line) => sum + (Number(line.quantity) || 0) * (Number(line.unitPrice) || 0), 0)
)

function emptyForm() {
  return { id: '', orderNo: '', supplierName: '', campusId: '', remark: '', items: [emptyLine()] }
}

function emptyLine() {
  return { itemId: '', itemName: '', quantity: '', unitPrice: '' }
}

const notify = (text) => {
  toastText.value = text
  setTimeout(() => (toastText.value = ''), 2400)
}

const money = (value) => Number(value || 0).toFixed(2)

// 后端时间统一返回 ISO（2026-12-15T10:19:14.016），列表与详情展示到分钟
const formatTime = (value) => {
  if (!value) return '-'
  const text = String(value).replace('T', ' ')
  return text.length >= 16 ? text.slice(0, 16) : text
}

const lineAmount = (line) => (Number(line.quantity) || 0) * (Number(line.unitPrice) || 0)

const statusLabel = (value) =>
  ({ DRAFT: '草稿', SUBMITTED: '待入库', RECEIVED: '已入库', CANCELED: '已取消', VOIDED: '已作废' })[value] || value

const statusTone = (value) => {
  if (value === 'RECEIVED') return 'tag-jade'
  if (value === 'SUBMITTED') return 'tag-amber'
  if (value === 'CANCELED' || value === 'VOIDED') return 'tag-plain'
  return ''
}

const loadList = async () => {
  try {
    const data = await purchaseApi.list({
      status: status.value || undefined,
      from: from.value || undefined,
      to: to.value || undefined,
      page: page.value,
      size: size.value
    })
    rows.value = data.items || []
    total.value = data.total || 0
  } catch (e) {
    notify(e.message)
  }
}

const loadSuppliers = async () => {
  try {
    suppliers.value = (await purchaseApi.suppliers()) || []
  } catch (e) {
    notify(e.message)
  }
}

const loadCampuses = async () => {
  try {
    const data = await api.campuses()
    campuses.value = data.items || []
  } catch (e) {
    notify(e.message)
  }
}

// 明细要落库存品，先取现有库存列表给下拉用；没有建档的物品可以按名称手填
const loadInventory = async () => {
  try {
    inventoryItems.value = (await api.inventoryItems({})) || []
  } catch (e) {
    notify(e.message)
  }
}

const refresh = async () => {
  await loadList()
}

const reload = async () => {
  page.value = 1
  await loadList()
}

const setStatus = async (value) => {
  status.value = value
  await reload()
}

const resetFilter = async () => {
  status.value = ''
  from.value = ''
  to.value = ''
  await reload()
}

const goPage = async (target) => {
  page.value = Math.min(Math.max(target, 1), pageCount.value)
  await loadList()
}

const syncLineName = (line) => {
  if (!line.itemId) {
    line.itemName = ''
    return
  }
  const matched = itemOptions.value.find((item) => String(item.id) === String(line.itemId))
  line.itemName = matched ? matched.name : ''
}

const addLine = () => {
  form.value.items.push(emptyLine())
}

const removeLine = (index) => {
  form.value.items.splice(index, 1)
}

const openCreate = (row) => {
  if (row) {
    form.value = {
      id: row.id,
      orderNo: row.orderNo,
      supplierName: row.supplierName || '',
      campusId: row.campusId || '',
      remark: row.remark || '',
      items: (row.items || []).map((line) => ({
        itemId: line.itemId || '',
        itemName: line.itemName || '',
        quantity: line.quantity,
        unitPrice: line.unitPrice
      }))
    }
    if (!form.value.items.length) form.value.items = [emptyLine()]
  } else {
    form.value = emptyForm()
  }
  formOpen.value = true
}

// 完全空白的行直接忽略；填了一半的行不能静默丢掉，交给保存前校验提示
const buildLines = () => {
  const valid = []
  let invalid = 0
  form.value.items.forEach((line) => {
    const name = line.itemId ? 'linked' : String(line.itemName || '').trim()
    const qty = Number(line.quantity) || 0
    const price = Number(line.unitPrice) || 0
    if (!name && !qty && !price) return
    if (!name || qty <= 0) {
      invalid += 1
      return
    }
    valid.push({
      itemId: line.itemId ? Number(line.itemId) : null,
      itemName: line.itemId ? '' : name,
      quantity: qty,
      unitPrice: price
    })
  })
  return { valid, invalid }
}

const save = async (submitAfter) => {
  if (!form.value.supplierName.trim()) {
    notify('请填写供应商')
    return
  }
  const { valid, invalid } = buildLines()
  if (invalid) {
    notify('明细行需要填写物品与大于 0 的数量')
    return
  }
  if (!valid.length) {
    notify('请至少填写一条采购明细')
    return
  }
  const payload = {
    supplierName: form.value.supplierName.trim(),
    campusId: form.value.campusId ? Number(form.value.campusId) : null,
    remark: form.value.remark,
    items: valid
  }
  saving.value = true
  try {
    let saved
    if (form.value.id) {
      saved = await purchaseApi.update(form.value.id, payload)
    } else {
      saved = await purchaseApi.create(payload)
    }
    if (submitAfter && saved?.id) {
      await purchaseApi.submit(saved.id)
      notify('采购单已保存并提交，待入库')
    } else {
      notify(form.value.id ? '采购单已更新' : '采购单已保存为草稿')
    }
    formOpen.value = false
    await loadList()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openDetail = async (row) => {
  try {
    detail.value = await purchaseApi.detail(row.id)
    detailOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

const submitOrder = async (row) => {
  try {
    await purchaseApi.submit(row.id)
    notify('采购单已提交，待入库')
    await loadList()
  } catch (e) {
    notify(e.message)
  }
}

const receiveOrder = async (row) => {
  if (!window.confirm(`确认采购单 ${row.orderNo} 已到货并入库？入库后库存数量会增加`)) return
  try {
    const data = await purchaseApi.receive(row.id)
    if (data?.received) {
      const count = (data.receivedItems || []).length
      notify(`入库成功：${count} 项，库存增量 ${data.totalQty || 0}`)
    } else {
      notify('该采购单已入库过，本次未重复增加库存')
    }
    await loadList()
  } catch (e) {
    notify(e.message)
  }
}

const payOrder = async (row) => {
  if (!window.confirm(`确认采购单 ${row.orderNo} 已付款？登记后应付状态变为「已付款」`)) return
  try {
    await purchaseApi.pay(row.id)
    notify('已登记采购付款')
    await loadList()
  } catch (e) {
    notify(e.message)
  }
}

const voidOrder = async (row) => {
  if (!window.confirm(`确认作废红冲采购单 ${row.orderNo}？库存会按明细减回，操作不可撤销`)) return
  try {
    await purchaseApi.voidOrder(row.id)
    notify('采购单已作废，库存已按明细红冲')
    await loadList()
  } catch (e) {
    notify(e.message)
  }
}

const cancelOrder = async (row) => {
  if (!window.confirm(`确定取消采购单 ${row.orderNo}？`)) return
  try {
    await purchaseApi.cancel(row.id)
    notify('采购单已取消')
    await loadList()
  } catch (e) {
    notify(e.message)
  }
}

const openSuppliers = async () => {
  supplierForm.value = { name: '', contact: '', phone: '', remark: '' }
  await loadSuppliers()
  supplierOpen.value = true
}

const saveSupplier = async () => {
  if (!supplierForm.value.name.trim()) {
    notify('请填写供应商名称')
    return
  }
  saving.value = true
  try {
    await purchaseApi.saveSupplier({
      name: supplierForm.value.name.trim(),
      contact: supplierForm.value.contact,
      phone: supplierForm.value.phone,
      remark: supplierForm.value.remark
    })
    notify('供应商已保存')
    supplierForm.value = { name: '', contact: '', phone: '', remark: '' }
    await loadSuppliers()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  await Promise.all([loadCampuses(), loadInventory(), loadSuppliers()])
  await loadList()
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
  width: 460px;
  max-width: 92vw;
  background: #fff;
  border-radius: 12px;
  overflow: hidden;
  box-shadow: 0 18px 48px rgba(0, 0, 0, 0.18);
}
.qm-panel.wide {
  width: 820px;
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
  max-height: 70dvh;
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
.field select,
.table input,
.table select {
  height: 32px;
  padding: 0 8px;
  border-radius: 8px;
  border: 1px solid rgba(0, 0, 0, 0.14);
  width: 100%;
}
.line-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  font-weight: 600;
}
.supplier-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 0;
  border-bottom: 1px solid rgba(0, 0, 0, 0.06);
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
  .qm-panel,
  .qm-panel.wide {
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
}
</style>
