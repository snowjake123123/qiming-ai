<template>
  <div class="page calm-pc-classes">
    <div class="page-head">
      <div>
        <div class="page-title">班级与排课</div>
        <div class="page-sub">选班级 → 看课表 → 一键排课 → 点名结束自动扣课时</div>
      </div>
      <div class="page-actions">
        <span class="tag tag-plain">{{ classes.length }} 个班</span>
        <span class="tag tag-plain">{{ totalStudents }} 名学员</span>
        <button v-if="canManage" class="btn btn-sm" @click="openCreate"><Icon name="plus" :size="14" /> 新建班级</button>
        <button v-if="canManage" class="btn btn-sm" @click="roomOpen = true">教室管理</button>
        <button class="btn btn-sm btn-primary" :disabled="!selected" @click="openSchedule(selected)">
          <Icon name="clock" :size="14" /> 一键排课
        </button>
      </div>
    </div>

    <div class="cls-grid">
      <div class="card pad-sm">
        <div class="row">
          <div class="search-box" style="flex: 1">
            <Icon name="search" :size="15" />
            <input v-model="keyword" placeholder="搜索班级 / 课程 / 老师" />
          </div>
        </div>
        <div v-if="!filteredClasses.length" class="empty" style="margin-top: 12px">
          还没有班级，点右上角「新建班级」开始
        </div>
        <div class="cls-list">
          <button v-for="c in filteredClasses" :key="c.id" class="cls-card" :class="{ on: selectedId === c.id }"
                  @click="selectClass(c)">
            <div class="row">
              <b class="cls-name">{{ c.name }}</b>
              <span class="spacer"></span>
              <span class="tag tag-plain">{{ c.studentCount }}/{{ c.capacity || 12 }} 人</span>
            </div>
            <div class="small muted cls-meta">{{ c.courseName || '未绑定课程' }} · {{ c.teacherName || '未分配老师' }}</div>
            <div class="cls-next">
              <span v-if="c.nextLessonDate" class="tag tag-jade">
                下节 {{ shortDate(c.nextLessonDate) }} {{ c.nextLessonTime }}
              </span>
              <span v-else class="tag tag-amber">还没排课</span>
              <span class="small muted">{{ c.scheduleText || '' }}</span>
            </div>
          </button>
        </div>
      </div>

      <div class="stack">
        <div v-if="!selected" class="card empty">从左侧选择一个班级，查看课表、学员并排课</div>
        <template v-else>
          <div class="card pad-sm">
            <div class="row">
              <div>
                <div class="row" style="gap: 8px">
                  <b class="cls-title">{{ selected.name }}</b>
                  <span class="tag tag-plain">{{ selected.courseName || '未绑定课程' }}</span>
                  <span class="tag tag-plain">{{ selected.teacherName || '未分配老师' }}</span>
                  <span v-if="roomName(selected.roomId)" class="tag tag-amber">{{ roomName(selected.roomId) }}</span>
                </div>
                <div class="small muted" style="margin-top: 3px">
                  当前单元 {{ selected.unitName || '未设置' }} · {{ selected.scheduleText || '未设置固定上课时间' }}
                </div>
              </div>
              <span class="spacer"></span>
              <div class="row" style="gap: 6px">
                <button v-if="canManage" class="btn btn-sm" @click="openEdit(selected)">编辑</button>
                <button class="btn btn-sm btn-primary" @click="openSchedule(selected)">排课</button>
                <button v-if="canManage" class="btn btn-sm btn-ghost" @click="removeClass(selected)">删除</button>
              </div>
            </div>
            <div class="seg" style="margin-top: 12px">
              <button :class="{ on: tab === 'schedule' }" @click="tab = 'schedule'">课表 ({{ lessons.length }})</button>
              <button :class="{ on: tab === 'roster' }" @click="tab = 'roster'">学员 ({{ roster.length }})</button>
            </div>
          </div>

          <div v-if="tab === 'schedule'" class="card pad-sm">
            <div class="row">
              <b class="small">课表</b>
              <div class="seg" style="margin-left: 10px">
                <button :class="{ on: scheduleView === 'list' }" @click="switchScheduleView('list')">列表</button>
                <button :class="{ on: scheduleView === 'day' }" @click="switchScheduleView('day')">日视图</button>
                <button :class="{ on: scheduleView === 'week' }" @click="switchScheduleView('week')">周视图</button>
                <button :class="{ on: scheduleView === 'month' }" @click="switchScheduleView('month')">月视图</button>
              </div>
              <span class="spacer"></span>
              <span class="small muted">{{ viewHint }}</span>
              <button class="btn btn-sm btn-ghost" :disabled="refreshing" :aria-busy="refreshing" @click="refreshLessons">
                {{ refreshing ? '刷新中…' : '刷新' }}
              </button>
            </div>

            <div v-if="scheduleView === 'day'" class="week-wrap">
              <div class="row week-head">
                <button class="btn btn-sm btn-ghost" @click="shiftDay(-1)">前一天</button>
                <b class="week-range">{{ dayLabelText }}</b>
                <button class="btn btn-sm btn-ghost" @click="shiftDay(1)">后一天</button>
                <span class="spacer"></span>
                <button class="btn btn-sm" @click="goToday">回到今天</button>
              </div>
              <div class="day-slots">
                <div v-for="slot in daySlots" :key="slot.hour" class="day-slot"
                     :class="{ over: dragLesson }" @dragover.prevent @drop.prevent="dropOnHour(slot.hour)">
                  <span class="slot-hour">{{ slot.label }}</span>
                  <div class="slot-body">
                    <div v-for="l in slot.items" :key="l.id" class="week-card slot-card"
                         :class="{ finished: l.status === 'FINISHED', canceled: l.status === 'CANCELED' }"
                         :draggable="l.status !== 'FINISHED'"
                         @dragstart="dragLesson = l" @dragend="dragLesson = null" @click="openLesson(l)">
                      <b>{{ l.startTime }}-{{ l.endTime }}</b>
                      <span class="week-card-name">{{ l.unitName || l.courseName || selected.name }}</span>
                      <span class="week-card-meta">{{ l.teacherName || '未分配老师' }}<template v-if="l.roomName"> · {{ l.roomName }}</template></span>
                    </div>
                    <span v-if="!slot.items.length" class="slot-empty">空</span>
                  </div>
                </div>
              </div>
              <div class="small muted" style="margin-top: 8px">
                提示：把课程卡片拖到别的时间格子即可改上课时间，已结束的课不能拖动。
              </div>
            </div>

            <div v-else-if="scheduleView === 'month'" class="week-wrap">
              <div class="row week-head">
                <button class="btn btn-sm btn-ghost" @click="shiftMonth(-1)">上个月</button>
                <b class="week-range">{{ monthLabelText }}</b>
                <button class="btn btn-sm btn-ghost" @click="shiftMonth(1)">下个月</button>
                <span class="spacer"></span>
                <button class="btn btn-sm" @click="goThisMonth">回到本月</button>
              </div>
              <div class="month-grid">
                <div v-for="label in monthWeekLabels" :key="label" class="month-week-label">{{ label }}</div>
                <div v-for="d in monthDays" :key="d.date" class="month-cell"
                     :class="{ out: !d.inMonth, today: d.isToday, over: dragLesson }"
                     @dragover.prevent @drop.prevent="dropOn(d.date)">
                  <div class="month-cell-head">
                    <b>{{ d.dayNum }}</b>
                    <span>{{ d.inMonth ? d.label : '' }}</span>
                  </div>
                  <div v-for="l in lessonsOn(d.date)" :key="l.id" class="month-chip"
                       :class="{ finished: l.status === 'FINISHED', canceled: l.status === 'CANCELED' }"
                       :draggable="l.status !== 'FINISHED'"
                       @dragstart="dragLesson = l" @dragend="dragLesson = null" @click="openLesson(l)">
                    <b>{{ l.startTime }}</b> {{ l.className || selected.name }}
                  </div>
                  <button class="month-add" @click="openScheduleOn(d.date)">+ 排课</button>
                </div>
              </div>
              <div class="small muted" style="margin-top: 8px">
                提示：把课程拖到别的日期格子即可调课；点课程卡片可以点名、改时间。
              </div>
            </div>

            <div v-else-if="scheduleView === 'week'" class="week-wrap">
              <div class="row week-head">
                <button class="btn btn-sm btn-ghost" @click="shiftWeek(-1)">上一周</button>
                <b class="week-range">{{ weekRangeText }}</b>
                <button class="btn btn-sm btn-ghost" @click="shiftWeek(1)">下一周</button>
                <span class="spacer"></span>
                <button class="btn btn-sm" @click="goThisWeek">回到本周</button>
              </div>
              <div class="week-scroll">
                <div class="week-grid">
                  <div v-for="d in weekDays" :key="d.date" class="week-col"
                       :class="{ today: d.isToday, over: dragLesson && dragLesson.lessonDate !== d.date }"
                       @dragover.prevent @drop.prevent="dropOn(d.date)">
                    <div class="week-col-head">
                      <b>{{ d.label }}</b>
                      <span>{{ d.dayNum }}</span>
                    </div>
                    <div v-for="l in lessonsOn(d.date)" :key="l.id" class="week-card"
                         :class="{ finished: l.status === 'FINISHED', canceled: l.status === 'CANCELED' }"
                         :draggable="l.status !== 'FINISHED'"
                         @dragstart="dragLesson = l" @dragend="dragLesson = null" @click="openLesson(l)">
                      <b>{{ l.startTime }}</b>
                      <span class="week-card-name">{{ l.className || selected.name }}</span>
                      <span class="week-card-meta">{{ l.unitName || l.courseName || '' }}</span>
                    </div>
                    <div v-if="!lessonsOn(d.date).length" class="week-empty">拖课到这里</div>
                    <button class="week-add" @click="openScheduleOn(d.date)">+ 排课</button>
                  </div>
                </div>
              </div>
              <div class="small muted" style="margin-top: 8px">
                提示：按住课程卡片拖到别的日期即可调课，已结束的课不能拖动；点卡片可以点名或改时间。
              </div>
            </div>

            <template v-else-if="scheduleView === 'list'">
              <div v-if="!lessons.length" class="empty" style="margin-top: 10px">
                这个班还没有排课，点「排课」按周批量生成
              </div>
              <template v-for="group in lessonGroups" :key="group.date">
                <div class="day-row">
                  <span class="day-chip">{{ shortDate(group.date) }}</span>
                  <span class="small muted">{{ weekLabel(group.date) }}</span>
                  <span class="spacer"></span>
                  <span class="small muted">{{ group.items.length }} 节</span>
                </div>
                <div v-for="l in group.items" :key="l.id" class="lesson-row">
                  <div class="lesson-time">
                    <b>{{ l.startTime }}</b>
                    <span>{{ l.endTime }}</span>
                  </div>
                  <div class="lesson-main">
                    <div class="row" style="gap: 6px">
                      <b class="small">{{ l.unitName || l.courseName || '未设置单元' }}</b>
                      <span class="tag" :class="lessonTone(l.status)">{{ lessonLabel(l.status) }}</span>
                    </div>
                    <div class="small muted">
                      {{ l.teacherName || '未分配老师' }}
                      <template v-if="l.roomName"> · {{ l.roomName }}</template>
                      <template v-if="l.present + l.absent + l.leave + (l.late || 0) > 0">
                        · 到 {{ l.present }} / 迟 {{ l.late || 0 }} / 缺 {{ l.absent }} / 假 {{ l.leave }}
                      </template>
                    </div>
                  </div>
                  <div class="row" style="gap: 4px">
                    <button v-if="l.status !== 'FINISHED'" class="btn btn-sm btn-ghost" @click="openLesson(l)">点名 / 结束</button>
                    <button v-else class="btn btn-sm btn-ghost" @click="openLesson(l)">查看</button>
                    <button class="btn btn-sm btn-ghost" @click="removeLesson(l)">删除</button>
                  </div>
                </div>
              </template>
            </template>
          </div>

          <div v-else class="card pad-sm">
            <div class="row">
              <b class="small">班级学员</b>
              <span class="spacer"></span>
              <template v-if="canManage">
                <select v-model="addStudentId" class="select" style="width: 200px">
                  <option :value="null">选择学员加入本班</option>
                  <option v-for="s in addableStudents" :key="s.id" :value="s.id">{{ s.name }}</option>
                </select>
                <button class="btn btn-sm btn-primary" :disabled="!addStudentId" @click="addStudent">加入</button>
              </template>
            </div>
            <div v-if="!roster.length" class="empty" style="margin-top: 10px">还没有学员，先从右侧选择加入</div>
            <div class="roster">
              <div v-for="s in roster" :key="s.id" class="roster-item">
                <span class="avatar" :style="{ background: s.avatarColor || '#DCE9E0' }">{{ s.name?.slice(0, 1) }}</span>
                <div class="roster-meta">
                  <b class="small">{{ s.name }}</b>
                  <span class="small muted">剩余 {{ s.remainingLessons ?? Math.max(0, (s.totalLessons || 0) - (s.usedLessons || 0)) }} 课时</span>
                </div>
                <span class="tag" :class="s.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
                  {{ s.status === 'ACTIVE' ? '在读' : '停课' }}
                </span>
                <button v-if="canManage" class="btn btn-sm btn-ghost" @click="removeStudent(s)">调出</button>
              </div>
            </div>
          </div>
        </template>
      </div>
    </div>

    <Drawer :open="formOpen" :title="form.id ? '编辑班级' : '新建班级'" @close="formOpen = false">
      <div class="stack">
        <div class="field"><label>班级名称</label>
          <input v-model="form.name" class="input" placeholder="如 周三幼儿A班" />
        </div>
        <div class="field-row">
          <div class="field"><label>课程</label>
            <select v-model="form.courseId" class="select">
              <option :value="null">未绑定课程</option>
              <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}{{ c.level ? ' · ' + c.level : '' }}</option>
            </select>
          </div>
          <div class="field"><label>班主任</label>
            <select v-model="form.teacherId" class="select">
              <option :value="null">未分配</option>
              <option v-for="m in members" :key="m.id" :value="m.id">{{ m.name }}（{{ m.title || m.role }}）</option>
            </select>
          </div>
        </div>
        <div class="field-row">
          <div class="field"><label>当前单元</label><input v-model="form.unitName" class="input" placeholder="如 Unit 3" /></div>
          <div class="field"><label>固定上课时间</label><input v-model="form.scheduleText" class="input" placeholder="周三 18:00" /></div>
        </div>
        <div class="field" style="max-width: 220px">
          <label>满班人数</label>
          <input v-model="form.capacity" class="input" type="number" min="1" max="200" placeholder="默认 12 人" />
        </div>
        <div class="field">
          <label>固定教室</label>
          <select v-model="form.roomId" class="select">
            <option :value="null">不指定</option>
            <option v-for="r in rooms" :key="r.id" :value="r.id">{{ r.name }}<template v-if="r.capacity"> · 可坐 {{ r.capacity }} 人</template></option>
          </select>
        </div>
        <div class="info-line">绑定课程后，AI 备课、图文课与测验都会按这门课程生成。</div>
        <div class="row">
          <button class="btn" @click="formOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !form.name.trim()" @click="saveClass">
            {{ saving ? '保存中…' : '保存班级' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="scheduleOpen" :title="'排课 · ' + (scheduleClass?.name || '')" @close="scheduleOpen = false">
      <div class="stack">
        <div class="field"><label>开始日期</label>
          <input v-model="scheduleForm.lessonDate" type="date" class="input" />
        </div>
        <div class="field-row">
          <div class="field"><label>开始时间</label><input v-model="scheduleForm.startTime" type="time" class="input" /></div>
          <div class="field"><label>结束时间</label><input v-model="scheduleForm.endTime" type="time" class="input" /></div>
        </div>
        <div class="field">
          <label>教室</label>
          <select v-model="scheduleForm.roomId" class="select">
            <option :value="null">不指定</option>
            <option v-for="r in rooms" :key="r.id" :value="r.id">{{ r.name }}</option>
          </select>
          <div class="small muted" style="margin-top: 4px">同一间教室同一时间段已排课时会被拒绝，避免撞教室。</div>
        </div>
        <div class="field">
          <label>每周上课日</label>
          <div class="row" style="gap: 6px; flex-wrap: wrap; margin-top: 4px">
            <button v-for="d in weekdays" :key="d.value" class="tag day-toggle"
                    :class="scheduleForm.weekdays.includes(d.value) ? 'tag-jade' : 'tag-plain'"
                    @click="toggleWeekday(d.value)">
              {{ d.label }}
            </button>
          </div>
          <div class="small muted" style="margin-top: 4px">不选星期则只排 1 节；选了就按周批量生成</div>
        </div>
        <div class="field-row">
          <div class="field"><label>重复周数</label>
            <input v-model.number="scheduleForm.weeks" type="number" min="1" max="26" class="input" />
          </div>
          <div class="field"><label>单元</label>
            <input v-model="scheduleForm.unitName" class="input" :placeholder="scheduleClass?.unitName || '跟随班级单元'" />
          </div>
        </div>
        <div class="info-line">
          将生成 {{ schedulePreview }} 节课；同一时间已有课会自动跳过，不会重复排。
        </div>
        <div class="row">
          <button class="btn" @click="scheduleOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="scheduling" @click="saveSchedule">
            {{ scheduling ? '排课中…' : '确认排课' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="lessonOpen" :title="lessonDetail ? shortDate(lessonDetail.lessonDate) + ' ' + lessonDetail.startTime + ' 点名' : '课程点名'"
            width="560px" @close="lessonOpen = false">
      <div v-if="lessonDetail" class="stack">
        <div class="row">
          <span class="tag" :class="lessonTone(lessonDetail.status)">{{ lessonLabel(lessonDetail.status) }}</span>
          <span class="small muted">{{ lessonDetail.className }} · {{ lessonDetail.courseName }}</span>
          <span class="spacer"></span>
          <span v-if="lessonDetail.status === 'FINISHED'" class="small muted">已结束</span>
        </div>
        <div class="field-row">
          <div class="field"><label>日期</label><input v-model="reschedule.lessonDate" type="date" class="input" /></div>
          <div class="field"><label>开始</label><input v-model="reschedule.startTime" type="time" class="input" /></div>
          <div class="field"><label>结束</label><input v-model="reschedule.endTime" type="time" class="input" /></div>
        </div>
        <div v-if="lessonDetail.status !== 'FINISHED'" class="row">
          <button class="btn btn-sm" @click="saveReschedule">保存时间调整</button>
        </div>

        <div class="m-sec">学员点名</div>
        <div v-if="!lessonDetail.students.length" class="empty">这个班还没有学员</div>
        <div v-for="s in lessonDetail.students" :key="s.id" class="att-stu">
          <div class="att-row">
            <span class="avatar" :style="{ background: s.avatarColor || '#DCE9E0' }">{{ s.name?.slice(0, 1) }}</span>
            <b class="small" style="flex: 1">{{ s.name }}</b>
            <span v-if="abnormalTag(s.id)" class="tag" :class="abnormalTag(s.id).tone">
              {{ abnormalTag(s.id).label }}
            </span>
            <template v-if="attendance[s.id] === 'LATE'">
              <input v-model.number="lateMinutes[s.id]" type="number" min="1" class="input late-input" placeholder="迟到分钟" />
            </template>
            <button v-for="opt in attendanceOptions" :key="opt.value" class="att-btn"
                    :class="{ on: attendance[s.id] === opt.value, [opt.tone]: attendance[s.id] === opt.value }"
                    @click="pickAttendance(s.id, opt.value)">
              {{ opt.label }}
            </button>
          </div>
          <div class="att-extra">
            <img v-if="photos[s.id]" :src="api.fileUrl(photos[s.id])" class="att-photo" alt="点名照片" />
            <label class="att-btn att-upload">
              <input type="file" accept="image/*" hidden @change="uploadPhoto(s.id, $event)" />
              {{ photos[s.id] ? '更换照片' : '拍照/上传' }}
            </label>
            <button v-if="photos[s.id]" class="att-btn" @click="photos[s.id] = ''">删除照片</button>
            <span class="spacer"></span>
            <span v-if="checkIn[s.id]" class="small muted">到校 {{ hm(checkIn[s.id]) }}</span>
            <input v-model="checkInInput[s.id]" type="time" class="input att-time" />
            <button class="att-btn" @click="markCheck(s, 'CHECK_IN')">到校</button>
            <span v-if="checkOut[s.id]" class="small muted">签退 {{ hm(checkOut[s.id]) }}</span>
            <input v-model="checkOutInput[s.id]" type="time" class="input att-time" />
            <button class="att-btn" @click="markCheck(s, 'CHECK_OUT')">签退</button>
          </div>
        </div>

        <div class="row" style="margin-top: 10px">
          <button class="btn" @click="lessonOpen = false">关闭</button>
          <span class="spacer"></span>
          <button v-if="canManage" class="btn btn-sm" :disabled="scanning" @click="scanException">
            {{ scanning ? '扫描中…' : '立即扫描异常' }}
          </button>
          <button v-if="lessonDetail.status !== 'FINISHED'" class="btn" :disabled="attSaving" @click="saveAttendance">
            {{ attSaving ? '保存中…' : '保存点名' }}
          </button>
          <button v-if="lessonDetail.status !== 'FINISHED'" class="btn btn-primary" :disabled="finishing" @click="finishLesson">
            {{ finishing ? '结算中…' : '结束课程并扣课时' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="roomOpen" title="教室管理" @close="roomOpen = false">
      <div class="stack">
        <div v-if="!rooms.length" class="empty">还没有教室，先添加一间</div>
        <div v-for="r in rooms" :key="r.id" class="roster-item">
          <b class="small">{{ r.name }}</b>
          <span class="small muted">{{ r.capacity || 0 }} 人 · {{ r.classCount || 0 }} 个班</span>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost" @click="removeRoom(r)">删除</button>
        </div>
        <div class="field-row">
          <div class="field"><label>教室名称</label><input v-model="roomForm.name" class="input" placeholder="如 301 画室" /></div>
          <div class="field"><label>容纳人数</label><input v-model.number="roomForm.capacity" type="number" min="0" class="input" /></div>
        </div>
        <div class="row">
          <button class="btn" @click="roomOpen = false">关闭</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="!roomForm.name.trim()" @click="addRoom">添加教室</button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { scanAttendanceException } from '../../api/attendanceAdmin'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const canManage = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

const classes = ref([])
const courses = ref([])
const members = ref([])
const allStudents = ref([])
const roster = ref([])
const lessons = ref([])
const keyword = ref('')
const selectedId = ref(null)
const tab = ref('schedule')
const scheduleView = ref('list')
const weekStart = ref(startOfWeek(today()))
const dayCursor = ref(today())
const monthCursor = ref(today().slice(0, 8) + '01')
const dragLesson = ref(null)
const toast = ref('')
const refreshing = ref(false)

const formOpen = ref(false)
const saving = ref(false)
const form = reactive({ id: null, name: '', courseId: null, teacherId: null, unitName: '', scheduleText: '', roomId: null, capacity: 12 })

const scheduleOpen = ref(false)
const scheduling = ref(false)
const scheduleClass = ref(null)
const scheduleForm = reactive({ lessonDate: today(), startTime: '18:00', endTime: '19:00', weekdays: [], weeks: 8, unitName: '', roomId: null })

const addStudentId = ref(null)

const lessonOpen = ref(false)
const lessonDetail = ref(null)
const attendance = reactive({})
const lateMinutes = reactive({})
// 拍照点名与到校/签退：照片随点名一起保存，到校/签退点一下即时落库并通知家长
const photos = reactive({})
const checkIn = reactive({})
const checkOut = reactive({})
const checkInInput = reactive({})
const checkOutInput = reactive({})
const attSaving = ref(false)
const scanning = ref(false)
const finishing = ref(false)
const reschedule = reactive({ lessonDate: '', startTime: '', endTime: '' })

const rooms = ref([])
const roomOpen = ref(false)
const roomForm = reactive({ name: '', capacity: 20 })

const weekdays = [
  { value: 1, label: '周一' }, { value: 2, label: '周二' }, { value: 3, label: '周三' },
  { value: 4, label: '周四' }, { value: 5, label: '周五' }, { value: 6, label: '周六' },
  { value: 7, label: '周日' }
]
const attendanceOptions = [
  { value: 'PRESENT', label: '到', tone: 'att-present' },
  { value: 'LATE', label: '迟', tone: 'att-late' },
  { value: 'ABSENT', label: '缺', tone: 'att-absent' },
  { value: 'LEAVE', label: '假', tone: 'att-leave' }
]

const selected = computed(() => classes.value.find((c) => c.id === selectedId.value) || null)
const totalStudents = computed(() => classes.value.reduce((sum, c) => sum + (c.studentCount || 0), 0))
const filteredClasses = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return classes.value
  return classes.value.filter((c) => `${c.name} ${c.courseName || ''} ${c.teacherName || ''}`.toLowerCase().includes(kw))
})
const addableStudents = computed(() => {
  const ids = new Set(roster.value.map((s) => s.id))
  return allStudents.value.filter((s) => !ids.has(s.id))
})
const lessonGroups = computed(() => {
  const groups = []
  const map = new Map()
  lessons.value.forEach((l) => {
    if (!map.has(l.lessonDate)) {
      const group = { date: l.lessonDate, items: [] }
      map.set(l.lessonDate, group)
      groups.push(group)
    }
    map.get(l.lessonDate).items.push(l)
  })
  groups.forEach((g) => g.items.sort((a, b) => (a.startTime || '').localeCompare(b.startTime || '')))
  return groups.sort((a, b) => a.date.localeCompare(b.date))
})
const schedulePreview = computed(() => {
  const days = scheduleForm.weekdays.length
  const weeks = Math.max(1, Number(scheduleForm.weeks) || 1)
  return days === 0 ? 1 : days * weeks
})
const weekDays = computed(() => {
  const labels = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
  return labels.map((label, index) => {
    const date = shiftDate(weekStart.value, index)
    const d = new Date(`${date}T00:00:00`)
    return { date, label, dayNum: `${d.getMonth() + 1}/${d.getDate()}`, isToday: date === today() }
  })
})
const weekRangeText = computed(() => `${shortDate(weekStart.value)} ~ ${shortDate(shiftDate(weekStart.value, 6))}`)

const viewHint = computed(() => ({
  list: '显示过去两周与未来八周',
  day: '拖动课程卡片到时间格即可改上课时间',
  week: '拖动课程卡片即可换天调课',
  month: '拖动课程卡片即可换天调课'
}[scheduleView.value] || ''))

const dayLabelText = computed(() => `${dayCursor.value} ${weekLabel(dayCursor.value)}`)

const monthLabelText = computed(() => {
  const d = new Date(`${monthCursor.value}T00:00:00`)
  return `${d.getFullYear()} 年 ${d.getMonth() + 1} 月`
})

const monthWeekLabels = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']

// 月视图固定 6 行 7 列，周一起始，保证每格宽度与行高稳定
const monthDays = computed(() => {
  const first = new Date(`${monthCursor.value}T00:00:00`)
  const offset = (first.getDay() + 6) % 7
  const start = shiftDate(monthCursor.value, -offset)
  const monthKey = monthCursor.value.slice(0, 7)
  return Array.from({ length: 42 }, (_, index) => {
    const date = shiftDate(start, index)
    const d = new Date(`${date}T00:00:00`)
    return {
      date,
      dayNum: d.getDate(),
      label: ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][d.getDay()],
      inMonth: date.slice(0, 7) === monthKey,
      isToday: date === today()
    }
  })
})

const daySlots = computed(() => {
  const items = lessonsOn(dayCursor.value)
  const hours = new Set()
  for (let h = 8; h <= 20; h += 1) hours.add(h)
  items.forEach((l) => {
    const h = Number(String(l.startTime || '').slice(0, 2))
    if (!Number.isNaN(h)) hours.add(h)
  })
  return [...hours].sort((a, b) => a - b).map((hour) => ({
    hour,
    label: `${String(hour).padStart(2, '0')}:00`,
    items: items.filter((l) => Number(String(l.startTime || '').slice(0, 2)) === hour)
  }))
})

function fmtDate(d) {
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return `${y}-${m}-${day}`
}
function today() {
  return fmtDate(new Date())
}
function shortDate(date) {
  if (!date) return ''
  const [, m, d] = String(date).split('-')
  return `${m}-${d}`
}
function weekLabel(date) {
  const d = new Date(`${date}T00:00:00`)
  return ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][d.getDay()] || ''
}
const lessonLabel = (s) => ({
  PLANNED: '待上课', ONGOING: '进行中', PENDING_ROLLCALL: '待点名',
  MISSED: '已结束未点名', PENDING_FINISH: '已点名待结课', FINISHED: '已结束', CANCELED: '已取消'
}[s] || s)
const lessonTone = (s) => (s === 'MISSED' ? 'tag-cinnabar'
  : s === 'ONGOING' || s === 'PENDING_ROLLCALL' || s === 'PENDING_FINISH' ? 'tag-amber'
    : s === 'FINISHED' || s === 'CANCELED' ? 'tag-plain' : 'tag-jade')
const roomName = (id) => rooms.value.find((r) => r.id === id)?.name || ''

const loadRooms = async () => {
  try {
    rooms.value = await api.classrooms()
  } catch (e) { /* ignore */ }
}

const addRoom = async () => {
  try {
    await api.createClassroom({ name: roomForm.name.trim(), capacity: roomForm.capacity || 0 })
    roomForm.name = ''
    notify('教室已添加')
    await loadRooms()
    await loadClasses()
  } catch (e) {
    notify(e.message)
  }
}

const removeRoom = async (room) => {
  if (!window.confirm(`删除教室「${room.name}」？`)) return
  try {
    await api.deleteClassroom(room.id)
    notify('教室已删除')
    await loadRooms()
    await loadClasses()
  } catch (e) {
    notify(e.message)
  }
}

const pickAttendance = (studentId, status) => {
  attendance[studentId] = status
  if (status === 'LATE' && !lateMinutes[studentId]) {
    lateMinutes[studentId] = 10
  }
}

// 迟到容差与后端定时任务同口径（机构没配置时 15 分钟），点名时先给老师一个异常提示
const ATT_LATE_TOLERANCE = 15

// 当天异常标记：缺勤待核实、迟到超容差；请假不算异常
const abnormalTag = (studentId) => {
  const status = attendance[studentId]
  if (status === 'ABSENT') {
    return { label: '缺勤待核实', tone: 'tag-cinnabar' }
  }
  if (status === 'LATE' && (lateMinutes[studentId] || 0) > ATT_LATE_TOLERANCE) {
    return { label: '迟到超容差', tone: 'tag-amber' }
  }
  return null
}

// 当前时间 HH:mm，老师不选时间时点「到校/签退」直接按现在记
const nowHm = () => {
  const d = new Date()
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

// 后端返回的完整时间只展示时分
const hm = (value) => (value ? String(value).slice(11, 16) : '')

const uploadPhoto = async (studentId, event) => {
  const file = event.target.files && event.target.files[0]
  if (!file) return
  if (file.size > 20 * 1024 * 1024) {
    notify('照片不能超过 20MB')
    event.target.value = ''
    return
  }
  try {
    const uploaded = await api.uploadFile(file)
    photos[studentId] = uploaded.url
    notify('照片已上传，点「保存点名」后生效')
  } catch (e) {
    notify(e.message)
  } finally {
    event.target.value = ''
  }
}

// 到校 / 签退：逐条记录时间，保存后给家长发一条消息
const markCheck = async (student, action) => {
  const input = action === 'CHECK_IN' ? checkInInput : checkOutInput
  const time = input[student.id] || nowHm()
  try {
    const res = await api.attendanceCheck(lessonDetail.value.id, { studentId: student.id, action, time })
    if (action === 'CHECK_IN') checkIn[student.id] = res.checkInTime
    else checkOut[student.id] = res.checkOutTime
    input[student.id] = time
    if (res.status) attendance[student.id] = res.status
    notify(`${student.name} 已记录${action === 'CHECK_IN' ? '到校' : '签退'} ${time}`
      + (res.notified ? '，已通知家长' : ''))
  } catch (e) {
    notify(e.message)
  }
}

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const loadClasses = async () => {
  try {
    classes.value = await api.classes()
    if (selectedId.value && !classes.value.some((c) => c.id === selectedId.value)) {
      selectedId.value = null
    }
    if (!selectedId.value && classes.value.length) {
      selectClass(classes.value[0])
    }
  } catch (e) {
    notify(e.message)
  }
}

const selectClass = async (clazz) => {
  selectedId.value = clazz.id
  tab.value = 'schedule'
  await Promise.all([loadLessons(), loadRoster()])
}

// 返回是否加载成功，供课表刷新按钮判断是否提示「已刷新」
const loadLessons = async () => {
  if (!selectedId.value) return false
  let from
  let to
  if (scheduleView.value === 'week') {
    from = weekStart.value
    to = shiftDate(weekStart.value, 6)
  } else if (scheduleView.value === 'day') {
    from = dayCursor.value
    to = dayCursor.value
  } else if (scheduleView.value === 'month') {
    from = monthDays.value[0].date
    to = monthDays.value[41].date
  } else {
    from = shiftDate(today(), -14)
    to = shiftDate(today(), 56)
  }
  try {
    lessons.value = await api.lessons({ classId: selectedId.value, from, to })
    return true
  } catch (e) {
    notify(e.message)
    return false
  }
}

// 课表刷新按钮：刷新期间禁用并改文案，结束后给出提示
const refreshLessons = async () => {
  if (refreshing.value) return
  refreshing.value = true
  try {
    if (await loadLessons()) notify('已刷新')
  } finally {
    refreshing.value = false
  }
}

const switchScheduleView = (view) => {
  if (scheduleView.value === view) return
  scheduleView.value = view
  if (view === 'day' && !dayCursor.value) dayCursor.value = today()
  if (view === 'month' && !monthCursor.value) monthCursor.value = today().slice(0, 8) + '01'
  loadLessons()
}

const shiftDay = (delta) => {
  dayCursor.value = shiftDate(dayCursor.value, delta)
  loadLessons()
}

const goToday = () => {
  dayCursor.value = today()
  loadLessons()
}

const shiftMonth = (delta) => {
  const d = new Date(`${monthCursor.value}T00:00:00`)
  d.setMonth(d.getMonth() + delta)
  monthCursor.value = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-01`
  loadLessons()
}

const goThisMonth = () => {
  monthCursor.value = today().slice(0, 8) + '01'
  loadLessons()
}

const plusMinutes = (time, minutes) => {
  const [h, m] = String(time || '').split(':').map(Number)
  if (Number.isNaN(h) || Number.isNaN(m)) return '19:00'
  const total = (h * 60 + m + minutes) % (24 * 60)
  return `${String(Math.floor(total / 60)).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`
}

// 日视图：拖到某个整点格子上，保持时长不变，只改开始时间
const dropOnHour = async (hour) => {
  const lesson = dragLesson.value
  dragLesson.value = null
  if (!lesson) return
  if (lesson.status === 'FINISHED') {
    notify('已结束的课程不能调课')
    return
  }
  const start = `${String(hour).padStart(2, '0')}:00`
  const toMinutes = (t) => {
    const [h, m] = String(t || '').split(':').map(Number)
    return Number.isNaN(h) || Number.isNaN(m) ? 60 : h * 60 + m
  }
  const duration = Math.max(30, toMinutes(lesson.endTime) - toMinutes(lesson.startTime))
  const end = plusMinutes(start, duration)
  if (lesson.lessonDate === dayCursor.value && lesson.startTime === start) return
  try {
    await api.updateLesson(lesson.id, { lessonDate: dayCursor.value, startTime: start, endTime: end })
    notify(`已调到 ${shortDate(dayCursor.value)} ${start}-${end}`)
    await Promise.all([loadLessons(), loadClasses()])
  } catch (e) {
    notify(e.message)
  }
}

const lessonsOn = (date) => lessons.value
  .filter((l) => l.lessonDate === date)
  .sort((a, b) => (a.startTime || '').localeCompare(b.startTime || ''))

const shiftWeek = (delta) => {
  weekStart.value = shiftDate(weekStart.value, delta * 7)
  loadLessons()
}

const goThisWeek = () => {
  weekStart.value = startOfWeek(today())
  loadLessons()
}

const dropOn = async (date) => {
  const lesson = dragLesson.value
  dragLesson.value = null
  if (!lesson || lesson.lessonDate === date) return
  if (lesson.status === 'FINISHED') {
    notify('已结束的课程不能调课')
    return
  }
  try {
    await api.updateLesson(lesson.id, { lessonDate: date })
    notify(`已调到 ${shortDate(date)} ${weekLabel(date)} ${lesson.startTime}`)
    await Promise.all([loadLessons(), loadClasses()])
  } catch (e) {
    notify(e.message)
  }
}

const openScheduleOn = (date) => {
  if (!selected.value) return
  openSchedule(selected.value)
  scheduleForm.lessonDate = date
  scheduleForm.weekdays = []
  scheduleForm.weeks = 1
}

const loadRoster = async () => {
  if (!selectedId.value) return
  try {
    roster.value = await api.students({ classId: selectedId.value })
  } catch (e) {
    notify(e.message)
  }
}

const loadAllStudents = async () => {
  try {
    allStudents.value = await api.students({})
  } catch (e) { /* ignore */ }
}

const openCreate = () => {
  Object.assign(form, { id: null, name: '', courseId: null, teacherId: null, unitName: '', scheduleText: '', roomId: null, capacity: 12 })
  formOpen.value = true
}

const openEdit = (clazz) => {
  Object.assign(form, {
    id: clazz.id, name: clazz.name || '', courseId: clazz.courseId ?? null,
    teacherId: clazz.teacherId ?? null, unitName: clazz.unitName || '', scheduleText: clazz.scheduleText || '',
    roomId: clazz.roomId ?? null, capacity: clazz.capacity || 12
  })
  formOpen.value = true
}

const saveClass = async () => {
  saving.value = true
  try {
    const payload = {
      name: form.name.trim(),
      courseId: form.courseId || null,
      teacherId: form.teacherId || null,
      unitName: form.unitName || '',
      scheduleText: form.scheduleText || '',
      roomId: form.roomId || null,
      capacity: Number(form.capacity) || 12
    }
    if (form.id) {
      await api.updateClass(form.id, payload)
      notify('班级已更新')
    } else {
      const created = await api.createClass(payload)
      notify('班级已创建，接着排课吧')
      selectedId.value = created?.id ?? null
    }
    formOpen.value = false
    await loadClasses()
    if (selectedId.value) await selectClass(selected.value)
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const removeClass = async (clazz) => {
  if (!window.confirm(`确定删除班级「${clazz.name}」？学员不会被删除。`)) return
  try {
    await api.deleteClass(clazz.id)
    notify('班级已删除')
    selectedId.value = null
    await loadClasses()
  } catch (e) {
    notify(e.message)
  }
}

const openSchedule = (clazz) => {
  if (!clazz) return
  scheduleClass.value = clazz
  Object.assign(scheduleForm, {
    lessonDate: clazz.nextLessonDate || today(),
    startTime: clazz.nextLessonTime || '18:00',
    endTime: addHour(clazz.nextLessonTime || '18:00'),
    weekdays: guessWeekday(clazz.scheduleText),
    weeks: 8,
    unitName: '',
    roomId: clazz.roomId ?? null
  })
  scheduleOpen.value = true
}

const saveSchedule = async () => {
  scheduling.value = true
  try {
    const result = await api.createLesson({
      classId: scheduleClass.value.id,
      lessonDate: scheduleForm.lessonDate || today(),
      startTime: scheduleForm.startTime,
      endTime: scheduleForm.endTime,
      courseId: scheduleClass.value.courseId || null,
      unitName: scheduleForm.unitName || '',
      roomId: scheduleForm.roomId || null,
      weekdays: scheduleForm.weekdays,
      weeks: scheduleForm.weeks
    })
    notify(`已排 ${result.created || 1} 节课`)
    scheduleOpen.value = false
    await loadClasses()
    if (selectedId.value === scheduleClass.value.id) await loadLessons()
  } catch (e) {
    notify(e.message)
  } finally {
    scheduling.value = false
  }
}

const toggleWeekday = (value) => {
  const list = scheduleForm.weekdays
  const index = list.indexOf(value)
  if (index >= 0) list.splice(index, 1)
  else list.push(value)
}

const openLesson = async (lesson) => {
  try {
    const detail = await api.lesson(lesson.id)
    lessonDetail.value = detail
    Object.keys(attendance).forEach((key) => delete attendance[key])
    Object.keys(lateMinutes).forEach((key) => delete lateMinutes[key])
    Object.keys(photos).forEach((key) => delete photos[key])
    Object.keys(checkIn).forEach((key) => delete checkIn[key])
    Object.keys(checkOut).forEach((key) => delete checkOut[key])
    detail.students?.forEach((s) => {
      attendance[s.id] = s.attendance || 'PRESENT'
      if (s.lateMinutes) lateMinutes[s.id] = s.lateMinutes
      if (s.photoKey) photos[s.id] = s.photoKey
      if (s.checkInTime) checkIn[s.id] = s.checkInTime
      if (s.checkOutTime) checkOut[s.id] = s.checkOutTime
    })
    Object.assign(reschedule, {
      lessonDate: detail.lessonDate, startTime: detail.startTime, endTime: detail.endTime
    })
    lessonOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

const saveReschedule = async () => {
  try {
    await api.updateLesson(lessonDetail.value.id, { ...reschedule })
    notify('上课时间已调整')
    await loadLessons()
    lessonDetail.value = await api.lesson(lessonDetail.value.id)
  } catch (e) {
    notify(e.message)
  }
}

// 手动补跑异常扫描：按抽屉里这节课的日期扫当前机构，重复扫描不会产生重复待办
const scanException = async () => {
  scanning.value = true
  try {
    const res = await scanAttendanceException(lessonDetail.value?.lessonDate)
    notify(`已扫描 ${res.lessons || 0} 节课，异常 ${res.exceptions || 0} 条`
      + `（缺勤 ${res.absent || 0}、迟到 ${res.late || 0}），新建待办 ${res.todo || 0} 条`)
  } catch (e) {
    notify(e.message)
  } finally {
    scanning.value = false
  }
}

const saveAttendance = async () => {
  attSaving.value = true
  try {
    const items = Object.entries(attendance).map(([studentId, status]) => ({
      studentId: Number(studentId),
      status,
      lateMinutes: status === 'LATE' ? (lateMinutes[studentId] || 10) : null,
      // 不传表示保持原照片，传空串表示清空
      photoKey: photos[studentId] || ''
    }))
    await api.saveAttendance(lessonDetail.value.id, items)
    notify('点名已保存')
    await loadLessons()
    lessonDetail.value = await api.lesson(lessonDetail.value.id)
  } catch (e) {
    notify(e.message)
  } finally {
    attSaving.value = false
  }
}

const finishLesson = async () => {
  finishing.value = true
  try {
    let result
    try {
      result = await api.finishLesson(lessonDetail.value.id)
    } catch (e) {
      if (!String(e.message || '').includes('课时不足')) throw e
      if (!window.confirm(`${e.message}\n\n仍然结束课程吗？`)) return
      result = await api.finishLesson(lessonDetail.value.id, true)
    }
    const warning = (result.warnings && result.warnings[0]) || ''
    notify(result.alreadyFinished
      ? (warning || '这节课已经结束过了')
      : `已结束，${result.deducted || 0} 名学员各扣 1 课时${result.late ? '（含迟到 ' + result.late + ' 人）' : ''}`
        + `${result.assessmentCreated ? `，已下发 ${result.assessmentCreated} 份课后测评` : ''}`
        + `${warning ? '；' + warning : ''}`)
    lessonOpen.value = false
    await Promise.all([loadLessons(), loadClasses(), loadRoster()])
  } catch (e) {
    notify(e.message)
  } finally {
    finishing.value = false
  }
}

const removeLesson = async (lesson) => {
  if (!window.confirm(`确定删除 ${lesson.lessonDate} ${lesson.startTime} 这节课？`)) return
  try {
    await api.deleteLesson(lesson.id)
    notify('课程已删除')
    await Promise.all([loadLessons(), loadClasses()])
  } catch (e) {
    notify(e.message)
  }
}

const addStudent = async () => {
  if (!addStudentId.value) return
  try {
    await api.assignStudentClass(addStudentId.value, selectedId.value)
    notify('已加入本班')
    addStudentId.value = null
    await Promise.all([loadRoster(), loadClasses(), loadAllStudents()])
  } catch (e) {
    notify(e.message)
  }
}

const removeStudent = async (student) => {
  if (!window.confirm(`把「${student.name}」调出本班？`)) return
  try {
    // 走专用移出接口：PUT /students/{id} 传 classId=null 会被 MyBatis-Plus 忽略，看起来成功实际没生效
    await api.removeStudentClass(student.id)
    notify('已调出')
    await Promise.all([loadRoster(), loadClasses(), loadAllStudents()])
  } catch (e) {
    notify(e.message)
  }
}

function shiftDate(date, days) {
  const d = new Date(`${date}T00:00:00`)
  d.setDate(d.getDate() + days)
  return fmtDate(d)
}
function startOfWeek(date) {
  const d = new Date(`${date}T00:00:00`)
  const day = d.getDay() === 0 ? 7 : d.getDay()
  d.setDate(d.getDate() - (day - 1))
  return fmtDate(d)
}
function addHour(time) {
  const [h, m] = String(time || '18:00').split(':').map(Number)
  return `${String(Math.min(23, h + 1)).padStart(2, '0')}:${String(m || 0).padStart(2, '0')}`
}
function guessWeekday(text) {
  const match = String(text || '').match(/周([一二三四五六日])/)
  if (!match) return []
  const map = { 一: 1, 二: 2, 三: 3, 四: 4, 五: 5, 六: 6, 日: 7 }
  return [map[match[1]]]
}

onMounted(async () => {
  try {
    const [courseList, memberList] = await Promise.all([api.courses(), api.members()])
    courses.value = courseList
    members.value = memberList
  } catch (e) { /* ignore */ }
  await Promise.all([loadClasses(), loadAllStudents(), loadRooms()])
})
</script>

<style scoped>
.cls-grid { display: grid; grid-template-columns: 330px minmax(0, 1fr); gap: 12px; align-items: start; }
@media (max-width: 1080px) { .cls-grid { grid-template-columns: 1fr; } }
.search-box { display: flex; align-items: center; gap: 7px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 7px 10px; background: var(--card); }
.search-box input { border: none; outline: none; background: transparent; font-size: 13px; flex: 1; color: var(--ink); }
.cls-list { margin-top: 10px; display: flex; flex-direction: column; gap: 6px; max-height: 640px; overflow-y: auto; }
.cls-card { text-align: left; border: 1px solid var(--line); border-radius: 12px; padding: 10px 11px; background: var(--card); cursor: pointer; display: flex; flex-direction: column; gap: 4px; }
.cls-card:hover { border-color: var(--pine-soft, #b9d4c5); }
.cls-card.on { border-color: var(--pine); background: var(--jade-soft); }
.cls-name { font-size: 13.5px; color: var(--ink); }
.cls-meta { }
.cls-next { display: flex; align-items: center; gap: 6px; }
.cls-title { font-size: 15.5px; }
.day-row { display: flex; align-items: center; gap: 7px; margin-top: 12px; }
.day-chip { font-size: 12px; font-weight: 600; color: var(--pine-deep); background: var(--jade-soft); border-radius: var(--r-sm); padding: 2px 8px; }
.lesson-row { display: flex; align-items: center; gap: 12px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 11px; margin-top: 6px; background: var(--card); }
.lesson-time { display: flex; flex-direction: column; align-items: center; min-width: 48px; }
.lesson-time b { font-size: 13.5px; color: var(--ink); }
.lesson-time span { font-size: 10.5px; color: var(--ink-3); }
.lesson-main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.day-toggle { cursor: pointer; border: 1px solid var(--line); }
.roster { margin-top: 10px; display: flex; flex-direction: column; gap: 6px; }
.roster-item { display: flex; align-items: center; gap: 9px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 8px 10px; background: var(--card); }
.roster-meta { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 1px; }
.avatar { width: 28px; height: 28px; border-radius: 50%; display: inline-grid; place-items: center; font-size: 12px; color: #375243; flex: none; }
.att-row { display: flex; align-items: center; gap: 8px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 8px 10px; margin-top: 6px; background: var(--card); }
/* 拍照点名与到校/签退：点名下第二行，横排照片与时间按钮 */
.att-stu { margin-top: 6px; }
.att-stu .att-row { margin-top: 0; }
.att-extra { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; padding: 6px 10px 0; }
.att-photo { width: 34px; height: 34px; object-fit: cover; border-radius: 8px; border: 1px solid var(--line); }
.att-upload { cursor: pointer; }
.att-time { width: 92px; padding: 4px 6px; font-size: 12px; }
.att-btn { border: 1px solid var(--line); background: var(--card); border-radius: 8px; padding: 4px 10px; font-size: 12px; color: var(--ink-2); cursor: pointer; }
.att-btn.on.att-present { background: var(--jade-soft); border-color: var(--pine); color: var(--pine-deep); }
.att-btn.on.att-late { background: #E6EEF8; border-color: #5A7FA8; color: #2D4A6B; }
.att-btn.on.att-absent { background: #F8E3DC; border-color: #C4735C; color: #8B3A26; }
.att-btn.on.att-leave { background: #FBF0D8; border-color: #C79A3E; color: #8A6214; }
.late-input { width: 88px; padding: 4px 8px; font-size: 12px; }
.week-wrap { margin-top: 10px; overflow-x: auto; padding-bottom: 4px; }
.week-head { gap: 8px; }
.week-range { font-size: 13px; color: var(--pine-deep); }
.week-scroll { margin-top: 8px; overflow-x: auto; padding-bottom: 4px; }
.week-grid { display: grid; grid-template-columns: repeat(7, minmax(112px, 1fr)); gap: 6px; min-width: 780px; }
.week-col { border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--paper); padding: 6px; display: flex; flex-direction: column; gap: 5px; min-height: 150px; }
.week-col.today { border-color: var(--pine); background: var(--jade-soft); }
.week-col.over { border-style: dashed; border-color: var(--cinnabar); }
.week-col-head { display: flex; align-items: baseline; justify-content: space-between; padding: 0 2px; }
.week-col-head b { font-size: 12px; color: var(--ink); }
.week-col-head span { font-size: 10.5px; color: var(--ink-3); }
.week-card { border: 1px solid var(--line); border-left: 3px solid var(--pine); border-radius: 8px; background: var(--card); padding: 6px 7px; display: flex; flex-direction: column; gap: 1px; cursor: grab; text-align: left; }
.week-card:active { cursor: grabbing; }
.week-card b { font-size: 11.5px; color: var(--ink); }
.week-card-name { font-size: 11px; color: var(--ink-2); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.week-card-meta { font-size: 10px; color: var(--ink-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.week-card.finished { border-left-color: var(--ink-3); opacity: .7; cursor: default; }
.week-card.canceled { border-left-color: var(--amber); }
.week-empty { font-size: 10.5px; color: var(--ink-3); text-align: center; padding: 8px 0; border: 1px dashed var(--line); border-radius: 8px; }
.week-add { border: none; background: transparent; color: var(--pine); font-size: 11px; padding: 4px 0 0; cursor: pointer; }
.week-add:hover { text-decoration: underline; }

/* 日视图：整点时间格子，拖拽改时间 */
.day-slots { margin-top: 8px; display: flex; flex-direction: column; gap: 4px; max-height: 620px; overflow-y: auto; }
.day-slot { display: grid; grid-template-columns: 62px minmax(0, 1fr); gap: 8px; align-items: stretch; border-radius: var(--r-sm); padding: 3px 4px; }
.day-slot.over { background: var(--jade-soft); }
.slot-hour { font-size: 11px; color: var(--ink-3); font-family: var(--num); padding-top: 6px; text-align: right; }
.slot-body { border-top: 1px dashed var(--line); min-height: 34px; display: flex; flex-wrap: wrap; gap: 6px; padding: 4px 0; }
.slot-empty { font-size: 10.5px; color: var(--ink-3); padding: 4px 0; }
.slot-card { min-width: 180px; max-width: 260px; }

/* 月视图：6 行 7 列日历 */
.month-grid { margin-top: 8px; display: grid; grid-template-columns: repeat(7, minmax(96px, 1fr)); gap: 5px; min-width: 720px; }
.month-week-label { font-size: 11px; color: var(--ink-3); text-align: center; padding: 2px 0; }
.month-cell { border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--card); padding: 5px 6px; min-height: 104px; display: flex; flex-direction: column; gap: 3px; }
.month-cell.out { background: var(--paper); opacity: .55; }
.month-cell.today { border-color: var(--pine); background: var(--jade-soft); }
.month-cell.over { border-style: dashed; border-color: var(--cinnabar); }
.month-cell-head { display: flex; align-items: baseline; justify-content: space-between; }
.month-cell-head b { font-size: 12.5px; color: var(--ink); }
.month-cell-head span { font-size: 10px; color: var(--ink-3); }
.month-chip { border-left: 3px solid var(--pine); background: var(--paper); border-radius: 6px; padding: 2px 5px; font-size: 10.5px; color: var(--ink-2); cursor: grab; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.month-chip b { font-size: 10.5px; color: var(--ink); }
.month-chip.finished { border-left-color: var(--ink-3); opacity: .65; cursor: default; }
.month-chip.canceled { border-left-color: var(--amber); }
.month-add { border: none; background: transparent; color: var(--pine); font-size: 10.5px; padding: 0; cursor: pointer; text-align: left; }
.month-add:hover { text-decoration: underline; }
</style>
