<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">数据导入</div>
        <div class="page-sub">CSV 批量建档：学员、班级、班级排课、老师与员工账号；家长账号随学员自动开通</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="fillSample">填入示例</button>
        <button class="btn btn-sm" @click="downloadTemplate"><Icon name="work" :size="14" /> 下载模板</button>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="chip-tabs" style="margin-bottom: 12px">
        <button v-for="tab in tabs" :key="tab.key" :class="{ on: type === tab.key }" @click="switchType(tab.key)">
          {{ tab.label }}
        </button>
      </div>

      <div class="info-line">
        {{ current.note }}
      </div>

      <div class="row" style="margin-top: 10px; flex-wrap: wrap">
        <label class="btn btn-sm" style="cursor: pointer">
          <Icon name="plus" :size="14" /> 选择 CSV 文件
          <input type="file" accept=".csv,.txt" style="display: none" @change="onFile" />
        </label>
        <span class="small muted">也可以用 Excel 直接复制整块（含表头）粘贴到下方</span>
      </div>

      <textarea v-model="raw" class="textarea mono" rows="9" style="margin-top: 10px"
                :placeholder="current.placeholder"></textarea>

      <div class="row" style="margin-top: 10px">
        <span class="small muted">识别到 {{ rows.length }} 行数据</span>
        <span class="spacer"></span>
        <button class="btn btn-sm" :disabled="!raw.trim()" @click="raw = ''">清空</button>
        <button class="btn btn-primary btn-sm" :disabled="!rows.length || loading" @click="submit">
          {{ loading ? '导入中…' : '开始导入' }}
        </button>
      </div>
    </div>

    <div v-if="rows.length" class="card pad-sm" style="margin-top: 12px">
      <div class="row" style="margin-bottom: 8px">
        <b class="small">数据预览</b>
        <span class="spacer"></span>
        <span class="small muted">仅显示前 8 行</span>
      </div>
      <div class="table-wrap">
        <table class="table">
          <thead>
            <tr><th v-for="h in current.columns" :key="h.key">{{ h.label }}</th></tr>
          </thead>
          <tbody>
            <tr v-for="(row, i) in rows.slice(0, 8)" :key="i">
              <td v-for="h in current.columns" :key="h.key">{{ row[h.key] ?? '' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div v-if="result" class="card pad-sm" style="margin-top: 12px">
      <div class="row">
        <b class="small">导入结果</b>
        <span class="spacer"></span>
        <span class="tag tag-jade">新增 {{ result.created }}</span>
        <span class="tag tag-plain">更新 {{ result.updated }}</span>
        <span class="tag" :class="result.failed ? 'tag-cinnabar' : 'tag-plain'">失败 {{ result.failed }}</span>
        <span v-if="result.parentAccounts != null" class="tag tag-amber">家长账号 +{{ result.parentAccounts }}</span>
        <span v-if="result.lessonsCreated != null" class="tag tag-amber">新排课次 +{{ result.lessonsCreated }}</span>
      </div>
      <div v-if="result.errors?.length" style="margin-top: 10px">
        <div v-for="e in result.errors" :key="e.row" class="warn-line" style="margin-bottom: 6px">
          第 {{ e.row }} 行：{{ e.message }}
        </div>
      </div>
      <div v-else class="info-line" style="margin-top: 10px">
        全部导入成功。学员导入时如班级不存在会自动创建班级；「班级与排课」会按星期自动生成课次，同一时间已排过的课会跳过。
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const route = useRoute()
const type = ref('students')
const raw = ref('')
const loading = ref(false)
const result = ref(null)
const toast = ref('')

const tabs = [
  { key: 'students', label: '学员导入' },
  { key: 'classes', label: '班级导入' },
  { key: 'schedules', label: '班级与排课' },
  { key: 'courses', label: '课程导入' },
  { key: 'users', label: '老师 / 员工账号' }
]

const configs = {
  students: {
    note: '表头：姓名,性别,生日,班级,家长姓名,家长电话,状态,总课时,已用课时,到期日。状态填 在读 / 续费风险 / 已流失；班级不存在会自动创建。',
    placeholder: '姓名,性别,生日,班级,家长姓名,家长电话,状态,总课时,已用课时,到期日\n小雨,女,2019-05-12,周三幼儿A班,王女士,13800001234,在读,60,8,2027-06-30',
    columns: [
      { key: 'name', label: '姓名' },
      { key: 'gender', label: '性别' },
      { key: 'birthday', label: '生日' },
      { key: 'className', label: '班级' },
      { key: 'parentName', label: '家长姓名' },
      { key: 'parentPhone', label: '家长电话' },
      { key: 'status', label: '状态' },
      { key: 'totalLessons', label: '总课时' },
      { key: 'usedLessons', label: '已用课时' },
      { key: 'enrollEndDate', label: '到期日' }
    ],
    headers: { 姓名: 'name', 性别: 'gender', 生日: 'birthday', 班级: 'className', 家长姓名: 'parentName', 家长电话: 'parentPhone', 状态: 'status', 总课时: 'totalLessons', 已用课时: 'usedLessons', 到期日: 'enrollEndDate', 等级: 'rankLevel' },
    headersText: '姓名,性别,生日,班级,家长姓名,家长电话,状态,总课时,已用课时,到期日',
    sample: '小雨,女,2019-05-12,周三幼儿A班,王女士,13800001234,在读,60,8,2027-06-30'
  },
  classes: {
    note: '表头：班级名称,班主任,课程,当前单元,上课时间。班主任填老师姓名（需先在系统里存在），同名班级会更新而不是重复创建。',
    placeholder: '班级名称,班主任,课程,当前单元,上课时间\n周三幼儿A班,张老师,幼儿英语启蒙,Unit 3,周三 18:00',
    columns: [
      { key: 'name', label: '班级名称' },
      { key: 'teacherName', label: '班主任' },
      { key: 'courseName', label: '课程' },
      { key: 'unitName', label: '当前单元' },
      { key: 'scheduleText', label: '上课时间' }
    ],
    headers: { 班级名称: 'name', 班主任: 'teacherName', 课程: 'courseName', 当前单元: 'unitName', 上课时间: 'scheduleText' },
    headersText: '班级名称,班主任,课程,当前单元,上课时间',
    sample: '周三幼儿A班,张老师,幼儿英语启蒙,Unit 3,周三 18:00'
  },
  schedules: {
    note: '表头：班级名称,班主任,课程,当前单元,上课时间,开始日期,星期,开始时间,结束时间,周数。班级不存在会自动创建；班主任可留空（填老师姓名需先存在）；星期可填「周三」或「1,3,5」，不填则只在开始日期排 1 节；同一班级同一时间已有课会自动跳过。',
    placeholder: '班级名称,班主任,课程,当前单元,上课时间,开始日期,星期,开始时间,结束时间,周数\n周三幼儿A班,,幼儿英语启蒙,Unit 3,周三 18:00,2026-12-16,周三,18:00,19:00,8',
    columns: [
      { key: 'name', label: '班级名称' },
      { key: 'teacherName', label: '班主任' },
      { key: 'courseName', label: '课程' },
      { key: 'unitName', label: '当前单元' },
      { key: 'scheduleText', label: '上课时间' },
      { key: 'startDate', label: '开始日期' },
      { key: 'weekdays', label: '星期' },
      { key: 'startTime', label: '开始时间' },
      { key: 'endTime', label: '结束时间' },
      { key: 'weeks', label: '周数' }
    ],
    headers: { 班级名称: 'name', 班主任: 'teacherName', 课程: 'courseName', 当前单元: 'unitName', 上课时间: 'scheduleText', 开始日期: 'startDate', 上课日: 'weekdays', 星期: 'weekdays', 开始时间: 'startTime', 结束时间: 'endTime', 周数: 'weeks' },
    headersText: '班级名称,班主任,课程,当前单元,上课时间,开始日期,星期,开始时间,结束时间,周数',
    sample: '周三幼儿A班,,幼儿英语启蒙,Unit 3,周三 18:00,2026-12-16,周三,18:00,19:00,8'
  },
  courses: {
    note: '表头：课程名称,分类,级别,适用年龄,总课时,课程说明。同名课程会更新，不会重复创建；导入后可用于班级绑定和 AI 备课。',
    placeholder: '课程名称,分类,级别,适用年龄,总课时,课程说明\n幼儿英语启蒙,幼儿启蒙,L1,3-6岁,48,儿歌绘本与TPR，建立兴趣和基础听说',
    columns: [
      { key: 'name', label: '课程名称' },
      { key: 'category', label: '分类' },
      { key: 'level', label: '级别' },
      { key: 'ageRange', label: '适用年龄' },
      { key: 'totalLessons', label: '总课时' },
      { key: 'description', label: '课程说明' }
    ],
    headers: { 课程名称: 'name', 分类: 'category', 级别: 'level', 适用年龄: 'ageRange', 总课时: 'totalLessons', 课程说明: 'description', 说明: 'description' },
    headersText: '课程名称,分类,级别,适用年龄,总课时,课程说明',
    sample: '幼儿英语启蒙,幼儿启蒙,L1,3-6岁,48,儿歌绘本与TPR，建立兴趣和基础听说'
  },
  users: {
    note: '表头：姓名,账号,手机号,角色,职位,密码。角色填 校长 / 招生顾问 / 老师；账号或手机号必填，初始密码默认 123456；同账号会更新资料。',
    placeholder: '姓名,账号,手机号,角色,职位,密码\n张老师,teacher2,13800002222,老师,英语老师,123456',
    columns: [
      { key: 'name', label: '姓名' },
      { key: 'username', label: '账号' },
      { key: 'phone', label: '手机号' },
      { key: 'role', label: '角色' },
      { key: 'title', label: '职位' },
      { key: 'password', label: '密码' }
    ],
    headers: { 姓名: 'name', 账号: 'username', 手机号: 'phone', 角色: 'role', 职位: 'title', 密码: 'password' },
    headersText: '姓名,账号,手机号,角色,职位,密码',
    sample: '张老师,teacher2,13800002222,老师,英语老师,123456'
  }
}

const current = computed(() => configs[type.value])

const rows = computed(() => {
  const lines = parseCsv(raw.value)
  if (lines.length < 2) return []
  const keys = lines[0].map((h) => current.value.headers[h.trim()] || h.trim())
  return lines.slice(1)
    .filter((line) => line.some((cell) => String(cell || '').trim()))
    .map((line) => {
      const item = {}
      keys.forEach((key, i) => {
        if (key && line[i] != null) item[key] = String(line[i]).trim()
      })
      return item
    })
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const switchType = (key) => {
  type.value = key
  raw.value = ''
  result.value = null
}

const fillSample = () => {
  raw.value = current.value.headersText + '\n' + current.value.sample
  result.value = null
}

const downloadTemplate = () => {
  const content = '\uFEFF' + current.value.headersText + '\n' + current.value.sample + '\n'
  const blob = new Blob([content], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = `${type.value}-template.csv`
  link.click()
  URL.revokeObjectURL(url)
}

const onFile = async (event) => {
  const file = event.target.files?.[0]
  if (!file) return
  raw.value = await file.text()
  result.value = null
  event.target.value = ''
}

const submit = async () => {
  loading.value = true
  result.value = null
  try {
    const payload = rows.value
    if (type.value === 'students') result.value = await api.importStudents(payload)
    else if (type.value === 'classes') result.value = await api.importClasses(payload)
    else if (type.value === 'schedules') result.value = await api.importClassSchedules(payload)
    else if (type.value === 'courses') result.value = await api.importCourses(payload)
    else result.value = await api.importUsers(payload)
    notify('导入完成')
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

/**
 * 简易 CSV 解析：支持逗号、引号包裹、换行
 */
const parseCsv = (text) => {  const source = String(text || '').replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  const lines = []
  let row = []
  let cell = ''
  let quoted = false
  for (let i = 0; i < source.length; i++) {
    const ch = source[i]
    if (quoted) {
      if (ch === '"' && source[i + 1] === '"') {
        cell += '"'
        i++
      } else if (ch === '"') {
        quoted = false
      } else {
        cell += ch
      }
    } else if (ch === '"') {
      quoted = true
    } else if (ch === ',' || ch === '\t') {
      row.push(cell)
      cell = ''
    } else if (ch === '\n') {
      row.push(cell)
      lines.push(row)
      row = []
      cell = ''
    } else {
      cell += ch
    }
  }
  if (cell.length || row.length) {
    row.push(cell)
    lines.push(row)
  }
  return lines
}

onMounted(() => {
  const tab = String(route.query.type || '')
  if (configs[tab]) {
    type.value = tab
  }
})
</script>

<style scoped>
.mono { font-family: var(--num); font-size: 12.5px; }
</style>
