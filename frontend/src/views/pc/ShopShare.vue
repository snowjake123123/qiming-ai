<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">报名商城</div>
        <div class="page-sub">
          生成家长自助报名的分享链接与二维码；上架哪些课程与班级、展示什么文案都在这里配置，家长端实时同步余位
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
        <button class="btn btn-sm btn-primary" :disabled="saving" @click="save">
          {{ saving ? '保存中…' : '保存配置' }}
        </button>
      </div>
    </div>

    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">商城编号</div>
        <div class="m-value mono" style="font-size: 20px">{{ savedCode || '—' }}</div>
        <div class="m-hint muted">家长链接里用到的机构标识</div>
      </div>
      <div class="metric">
        <div class="m-label">家长端可见课程</div>
        <div class="m-value">{{ pickedList.length ? pickedList.length : visibleCourseCount }}<small>门</small></div>
        <div class="m-hint muted">
          {{ pickedList.length ? '只展示勾选的课程与班级' : `未配置上架，默认展示 ${visibleCourseCount} 门` }}
        </div>
      </div>
      <div class="metric">
        <div class="m-label">家长端可报班级</div>
        <div class="m-value">{{ pickedList.length ? classCount : visibleClassCount }}<small>个</small></div>
        <div class="m-hint muted">测试班不计入；已满班级仍会标记「已满」</div>
      </div>
      <div class="metric accent">
        <div class="m-label">自助报名</div>
        <div class="m-value" style="font-size: 20px">{{ form.enrollEnabled ? '开放中' : '已暂停' }}</div>
        <div class="m-hint">{{ form.enrollEnabled ? '家长可在线提交并支付' : '家长只能查看课程' }}</div>
      </div>
    </div>

    <div class="card pad-sm" style="margin-bottom: 14px">
      <div class="row">
        <b class="card-title">分享给家长</b>
        <span class="spacer"></span>
        <span class="small muted">链接长期有效，可直接印在物料上</span>
      </div>
      <div class="share-box">
        <div class="share-main">
          <div class="field">
            <label>商城编号（可自定义，留空使用系统生成的随机短码）</label>
            <input v-model.trim="form.shopCode" class="input" maxlength="32"
                   :placeholder="`留空使用 ${savedCode}，也可填如 qiming-spring`" />
          </div>
          <div class="field">
            <label>家长看到的说明文案</label>
            <textarea v-model="form.notice" class="input" rows="3" maxlength="200"
                      placeholder="如 提交报名后老师会在 1 个工作日内电话确认上课时间"></textarea>
          </div>
          <div class="field">
            <label>报名开关</label>
            <div class="row" style="gap: 10px">
              <button class="btn btn-sm" :class="{ 'btn-primary': form.enrollEnabled }"
                      @click="form.enrollEnabled = true">开放自助报名</button>
              <button class="btn btn-sm" :class="{ 'btn-primary': !form.enrollEnabled }"
                      @click="form.enrollEnabled = false">暂停报名（只展示）</button>
            </div>
          </div>
          <div class="field">
            <label>分享链接</label>
            <div class="row" style="gap: 6px">
              <input class="input mono" :value="savedUrl" readonly />
              <button class="btn btn-sm" @click="copyLink">复制链接</button>
              <a class="btn btn-sm" :href="savedUrl" target="_blank" rel="noreferrer">打开预览</a>
            </div>
          </div>
          <div class="info-line">
            商城编号改动后需要保存，链接与二维码会随之变化；旧的数字链接已停用，请以当前短码链接为准。
          </div>
        </div>
        <div class="share-qr">
          <img :src="qrSrc" alt="商城二维码" />
          <a class="btn btn-sm" :href="qrSrc" :download="`shop-${savedCode}.png`">下载二维码</a>
          <span class="small muted">家长扫码即可报名</span>
        </div>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="row">
        <b class="card-title">上架课程与班级</b>
        <span class="spacer"></span>
        <span class="small muted">{{ tip }}</span>
      </div>

      <div v-if="!options.length" class="empty">
        <b>还没有在售课程</b>
        先到「课程与教材」建课程、「班级与排课」建班级，再回来勾选上架
      </div>

      <div v-else class="course-list">
        <div v-for="option in options" :key="option.courseId" class="course-item"
             :class="{ on: picked[option.courseId] && picked[option.courseId].enabled }">
          <div class="course-row">
            <label class="check">
              <input type="checkbox" :checked="picked[option.courseId] && picked[option.courseId].enabled"
                     @change="toggleCourse(option, $event.target.checked)" />
              <b>{{ option.name }}</b>
            </label>
            <span class="small muted">共 {{ option.totalLessons || 0 }} 课时 · {{ option.classes.length }} 个班</span>
            <span class="spacer"></span>
            <span class="small muted">{{ option.description || '' }}</span>
          </div>

          <div v-if="picked[option.courseId] && picked[option.courseId].enabled" class="course-form">
            <div class="field">
              <label>商城展示名（可空，默认用课程名）</label>
              <input v-model.trim="picked[option.courseId].title" class="input" maxlength="64" />
            </div>
            <div class="field">
              <label>一句话卖点（可空，默认用课程简介）</label>
              <input v-model.trim="picked[option.courseId].subtitle" class="input" maxlength="200" />
            </div>
            <div class="field-row">
              <div class="field">
                <label>原价（元，留空则家长端显示「以校区确认为准」）</label>
                <input v-model="picked[option.courseId].price" type="number" min="0" class="input"
                       placeholder="如 4800" />
              </div>
              <div class="field">
                <label>展示课时数（留空用课程档案）</label>
                <input v-model="picked[option.courseId].lessons" type="number" min="0" class="input" />
              </div>
            </div>
            <div class="field">
              <label>上架班级（不勾选表示该课程全部班级）</label>
              <div class="class-picks">
                <label v-for="clazz in option.classes" :key="clazz.classId" class="class-pick"
                       :class="{ full: clazz.full }">
                  <input type="checkbox" :checked="picked[option.courseId].classIds.includes(clazz.classId)"
                         @change="toggleClass(option.courseId, clazz.classId, $event.target.checked)" />
                  <b>{{ clazz.name }}</b>
                  <span>{{ clazz.teacherName }} · {{ clazz.scheduleText || '时间待定' }}</span>
                  <em>{{ clazz.full ? '已满 ' + clazz.enrolled + '/' + clazz.capacity
                    : '余 ' + clazz.remaining + ' 位' }}</em>
                </label>
                <span v-if="!option.classes.length" class="small muted">该课程还没有班级</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div v-if="missingPriceCount" class="price-warn">
        <b>{{ missingPriceCount }} 门已上架课程没有填原价</b>
        家长端会显示「价格以校区确认为准」，优惠方案也不会展示；填好价格并保存后，家长报名时就能看到实付金额。
      </div>

      <div class="row" style="margin-top: 12px">
        <span class="small muted">未配置上架课程时，商城默认展示全部在售课程与未满班级（只读）</span>
        <span class="spacer"></span>
        <button class="btn btn-primary" :disabled="saving" @click="save">
          {{ saving ? '保存中…' : '保存配置' }}
        </button>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { shopApi, shopQrUrl } from '../../api/publicShop'
import Toast from '../../components/Toast.vue'

const loading = ref(false)
const saving = ref(false)
const toast = ref('')
const options = ref([])
const tip = ref('')
const savedCode = ref('')
const savedUrl = ref('')
const visibleCourseCount = ref(0)
const visibleClassCount = ref(0)
const form = reactive({ shopCode: '', notice: '', enrollEnabled: true })
const picked = reactive({})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const qrSrc = computed(() => (savedCode.value ? shopQrUrl(savedCode.value) : ''))
const pickedList = computed(() => Object.values(picked).filter((item) => item.enabled))
// 已上架但没填价格的课程：家长端只能看到「价格以校区确认为准」，优惠也不会展示，保存前提示一次
const missingPriceCount = computed(() =>
  pickedList.value.filter((item) => item.price === '' || item.price == null || Number(item.price) <= 0).length
)
// 班级未勾选表示该课程全部班级都上架，计数也要按全部班级算，别显示成 0
const classCount = computed(() =>
  pickedList.value.reduce((sum, item) => {
    const option = options.value.find((opt) => opt.courseId === item.courseId)
    const total = item.classIds.length || (option ? option.classes.length : 0)
    return sum + total
  }, 0)
)

const resetPicked = () => {
  Object.keys(picked).forEach((key) => delete picked[key])
}

const apply = (data) => {
  const info = data || {}
  savedCode.value = info.shopCode || ''
  savedUrl.value = info.shopUrl || ''
  visibleCourseCount.value = Number(info.visibleCourseCount || 0)
  visibleClassCount.value = Number(info.visibleClassCount || 0)
  tip.value = info.tip || ''
  form.shopCode = info.customShopCode || ''
  form.notice = info.notice || ''
  form.enrollEnabled = info.enrollEnabled !== false
  options.value = info.options || []
  resetPicked()
  ;(info.options || []).forEach((option) => {
    picked[option.courseId] = {
      courseId: option.courseId,
      enabled: false,
      title: '',
      subtitle: '',
      price: '',
      lessons: '',
      classIds: []
    }
  })
  ;(info.courses || []).forEach((course) => {
    const current = picked[course.courseId]
    if (!current) return
    current.enabled = true
    current.title = course.title || ''
    current.subtitle = course.subtitle || ''
    current.price = course.price == null ? '' : course.price
    current.lessons = course.lessons == null ? '' : course.lessons
    current.classIds = Array.isArray(course.classIds) ? [...course.classIds] : []
  })
}

const load = async () => {
  loading.value = true
  try {
    apply(await shopApi.config())
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const toggleCourse = (option, checked) => {
  const current = picked[option.courseId]
  if (!current) return
  current.enabled = checked
}

const toggleClass = (courseId, classId, checked) => {
  const current = picked[courseId]
  if (!current) return
  const index = current.classIds.indexOf(classId)
  if (checked && index < 0) current.classIds.push(classId)
  if (!checked && index >= 0) current.classIds.splice(index, 1)
}

const copyLink = async () => {
  if (!savedUrl.value) return notify('请先保存配置再复制链接')
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(savedUrl.value)
    } else {
      const input = document.createElement('input')
      input.value = savedUrl.value
      document.body.appendChild(input)
      input.select()
      document.execCommand('copy')
      document.body.removeChild(input)
    }
    notify('分享链接已复制，可直接发给家长')
  } catch (e) {
    notify('复制失败，请手动选中链接复制')
  }
}

const save = async () => {
  if (saving.value) return
  saving.value = true
  try {
    const courses = pickedList.value.map((item) => ({
      courseId: item.courseId,
      title: item.title,
      subtitle: item.subtitle,
      price: item.price === '' ? null : item.price,
      lessons: item.lessons === '' ? null : item.lessons,
      classIds: item.classIds
    }))
    const data = await shopApi.saveConfig({
      shopCode: form.shopCode,
      notice: form.notice,
      enrollEnabled: form.enrollEnabled,
      courses
    })
    apply(data)
    notify('配置已保存，家长端立即生效')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.card-title { font-size: 14px; }
.share-box { display: flex; gap: 18px; margin-top: 12px; align-items: flex-start; }
.share-main { flex: 1; min-width: 0; }
.share-qr { width: 168px; flex: none; display: flex; flex-direction: column; align-items: center; gap: 8px; }
.share-qr img { width: 150px; height: 150px; object-fit: contain; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 6px; }
.course-list { display: flex; flex-direction: column; gap: 10px; margin-top: 12px; }
.course-item { border: 1px solid var(--line); border-radius: 12px; padding: 11px 13px; background: #FFFDF8; }
.course-item.on { border-color: var(--pine); background: #F7FAF7; }
.course-row { display: flex; align-items: center; gap: 10px; }
.check { display: inline-flex; align-items: center; gap: 7px; cursor: pointer; }
.check b { font-size: 13.5px; color: var(--pine-deep); }
.course-form { margin-top: 11px; padding-top: 11px; border-top: 1px dashed var(--line); }
.class-picks { display: grid; grid-template-columns: repeat(auto-fill, minmax(210px, 1fr)); gap: 8px; }
.class-pick { border: 1px solid var(--line); background: #fff; border-radius: 10px; padding: 8px 10px; display: grid; grid-template-columns: auto 1fr; gap: 2px 7px; align-items: center; cursor: pointer; }
.class-pick input { grid-row: 1; grid-column: 1; }
.class-pick b { grid-row: 1; grid-column: 2; font-size: 12.5px; color: var(--pine-deep); }
.class-pick span { grid-column: 2; font-size: 10.5px; color: var(--ink-3); }
.class-pick em { grid-column: 2; font-style: normal; font-size: 10.5px; color: var(--jade); }
.class-pick.full em { color: var(--cinnabar); }
.field label { font-size: 11px; }
.price-warn { margin-top: 12px; padding: 10px 12px; border-radius: 10px; background: #FCF1DF; border: 1px solid #EEDCBB; font-size: 11.5px; line-height: 1.7; color: #8A5A1F; }
.price-warn b { display: block; font-size: 12.5px; color: #A05A22; }
@media (max-width: 900px) {
  .share-box { flex-direction: column; }
  .share-qr { width: 100%; }
}
</style>
