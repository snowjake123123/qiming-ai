<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">学员档案</div>
        <div class="page-sub">
          共 {{ visibleItems.length }} 名学员<template v-if="statusSummary">（{{ statusSummary }}）</template>
        </div>
      </div>
      <div class="page-actions">
        <select v-model="classId" class="select" style="width: 150px" @change="load">
          <option value="">全部班级</option>
          <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
        <select v-model="statusFilter" class="select" style="width: 150px">
          <option value="">全部状态（含流失）</option>
          <option value="ACTIVE">只看在读</option>
          <option value="RISK">只看续费风险</option>
          <option value="LEAVE_SCHOOL">只看休学</option>
          <option value="GRADUATED">只看结业</option>
          <option value="LOST">只看已流失</option>
        </select>
        <button class="btn btn-sm" :class="{ 'btn-pine': unassignedOnly }"
                @click="unassignedOnly = !unassignedOnly; load()">
          {{ unassignedOnly ? '显示全部学员' : '只看未分班' }}
        </button>
        <select v-model="bindFilter" class="select" style="width: 140px">
          <option value="">微信绑定：全部</option>
          <option value="BOUND">已绑定微信</option>
          <option value="UNBOUND">未绑定微信</option>
        </select>
        <input v-model="keyword" class="input" style="width: 180px" placeholder="搜索学员 / 家长" @keyup.enter="load" />
        <button class="btn btn-sm" :disabled="refreshing" :aria-busy="refreshing" @click="refresh">
          <Icon name="search" :size="14" /> {{ refreshing ? '查询中…' : '查询' }}
        </button>
        <router-link v-if="canManage" to="/pc/classes" class="btn btn-sm"><Icon name="clock" :size="14" /> 班级与排课</router-link>
        <button v-if="canManage" class="btn btn-sm" :disabled="backfilling" @click="backfillParents">
          <Icon name="user" :size="14" /> {{ backfilling ? '开通中…' : '家长账号' }}
        </button>
        <router-link v-if="canManage" to="/pc/import" class="btn btn-sm"><Icon name="work" :size="14" /> 导入数据</router-link>
        <button v-if="canManage" class="btn btn-primary btn-sm" @click="openCreate"><Icon name="plus" :size="14" /> 新增学员</button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="学员模块" />

    <div class="card pad-sm">
      <div class="table-wrap only-pc">
        <table class="table">
          <thead>
            <tr><th>学员</th><th>班级</th><th>剩余课时</th><th>连续打卡</th><th>最近学习</th><th>微信绑定</th><th>状态</th><th>标签</th></tr>
          </thead>
          <tbody>
            <tr v-for="s in pagedItems" :key="s.id" @click="open(s)">
              <td>
                <div class="row" style="flex-wrap: nowrap">
                  <div class="avatar sm" :style="{ background: s.avatarColor || 'var(--pine)' }">{{ s.name.slice(0, 1) }}</div>
                  <div><span class="name">{{ s.name }}</span><br><span class="small muted">{{ s.parentName }} · {{ s.parentPhone }}</span></div>
                </div>
              </td>
              <td>
                <template v-if="s.className">{{ s.className }}</template>
                <span v-else class="tag tag-cinnabar">未分班</span>
              </td>
              <td><span class="mono" :style="{ color: s.remainingLessons < 10 ? 'var(--cinnabar)' : 'inherit' }">{{ s.remainingLessons }}</span></td>
              <td>{{ s.continueSignDays }} 天</td>
              <td class="small">{{ s.lastStudyDate || '—' }}</td>
              <td><span class="tag" :class="s.bound ? 'tag-jade' : 'tag-amber'">{{ s.bound ? '已绑定' : '未绑定' }}</span></td>
              <td><span class="tag" :class="statusTone(s.status)">{{ statusLabel(s.status) }}</span></td>
              <td><span class="tag tag-plain">{{ s.rankLevel }}</span></td>
            </tr>
            <tr v-if="!visibleItems.length"><td colspan="8"><div class="empty"><b>没有学员</b>换个筛选条件试试</div></td></tr>
          </tbody>
        </table>
      </div>

      <div class="stu-cards">
        <button v-for="s in pagedItems" :key="s.id" class="stu-card" @click="open(s)">
          <div class="avatar" :style="{ background: s.avatarColor || 'var(--pine)' }">{{ s.name.slice(0, 1) }}</div>
          <div class="stu-main">
            <div class="row" style="gap: 6px; flex-wrap: nowrap">
              <b>{{ s.name }}</b>
              <span class="tag" :class="statusTone(s.status)">{{ statusLabel(s.status) }}</span>
              <span v-if="s.rankLevel" class="tag tag-plain">{{ s.rankLevel }}</span>
              <span class="tag" :class="s.bound ? 'tag-jade' : 'tag-amber'">{{ s.bound ? '微信已绑定' : '微信未绑定' }}</span>
            </div>
            <div class="small muted">
              <span v-if="!s.classId" class="tag tag-cinnabar">未分班</span>
              {{ s.className }} · 剩 <span class="mono" :style="{ color: s.remainingLessons < 10 ? 'var(--cinnabar)' : 'inherit' }">{{ s.remainingLessons }}</span> 课时 · 打卡 {{ s.continueSignDays }} 天
            </div>
            <div class="small muted">{{ s.parentName }} · {{ s.parentPhone }}</div>
          </div>
          <span class="stu-go">›</span>
        </button>
        <div v-if="!visibleItems.length" class="empty"><b>没有学员</b>换个筛选条件试试</div>
      </div>
      <div v-if="visibleItems.length" class="pager">
        <span class="pager-info">共 {{ visibleItems.length }} 人 · 第 {{ stuPage }} / {{ stuTotalPages }} 页</span>
        <span class="spacer"></span>
        <select v-model.number="stuPageSize" class="select" style="width: 96px" aria-label="每页条数" @change="stuPage = 1">
          <option :value="20">20 条/页</option>
          <option :value="50">50 条/页</option>
        </select>
        <button class="btn btn-sm" :disabled="stuPage <= 1" @click="stuPage--">上一页</button>
        <button class="btn btn-sm" :disabled="stuPage >= stuTotalPages" @click="stuPage++">下一页</button>
      </div>
    </div>

    <Drawer :open="openFlag" :title="detail?.name ? detail.name + ' · 学员档案' : '学员档案'" @close="openFlag = false">
      <div v-if="detail" class="stack">
        <div class="card flat pad-sm">
          <div class="row">
            <div class="avatar lg" :style="{ background: detail.avatarColor || 'var(--pine)' }">{{ detail.name.slice(0, 1) }}</div>
            <div>
              <b style="font-size: 16px">{{ detail.name }}</b>
              <div class="small muted">{{ detail.className || '未分班' }} · {{ detail.courseName }}</div>
            </div>
            <span class="spacer"></span>
            <button class="btn btn-sm" @click="openEdit(detail)">编辑资料</button>
            <a :href="'tel:' + detail.parentPhone" class="btn btn-sm"><Icon name="phone" :size="14" /> 家长</a>
          </div>
          <div class="mini-stats">
            <div><b class="mono">{{ detail.remainingLessons ?? (detail.totalLessons - detail.usedLessons) }}</b><small>剩余课时</small></div>
            <div v-if="detail.owedLessons"><b class="mono" style="color: var(--cinnabar)">{{ detail.owedLessons }}</b><small>欠课时</small></div>
            <div><b class="mono">{{ detail.continueSignDays }}</b><small>连续打卡</small></div>
            <div><b class="mono">{{ detail.growth?.currentAvg ? Math.round(detail.growth.currentAvg) : '—' }}</b><small>能力均分</small></div>
            <div><b class="mono">{{ detail.enrollEndDate }}</b><small>课时到期</small></div>
          </div>
        </div>

        <!-- 分班：未分班学员一眼可见，下拉选班保存即完成，后台自动收掉「待分班」待办 -->
        <div v-if="canManage" class="card flat pad-sm">
          <div class="row" style="margin-bottom: 6px">
            <b style="font-size: 13.5px">分班</b>
            <span class="spacer"></span>
            <span v-if="!detail.classId" class="tag tag-cinnabar">未分班</span>
          </div>
          <div v-if="!detail.classId && !classes.length" class="small muted">
            还没有班级，请先到「班级与排课」新建班级后再分班。
          </div>
          <div class="row" style="gap: 8px; flex-wrap: nowrap">
            <select v-model="assignClassId" class="select" style="flex: 1">
              <option :value="null">请选择班级</option>
              <option v-for="c in classes" :key="c.id" :value="c.id">
                {{ c.name }}{{ c.capacity ? '（' + (c.studentCount || 0) + '/' + c.capacity + '）' : '' }}
              </option>
            </select>
            <button class="btn btn-sm btn-primary" :disabled="!assignClassId || assigning" @click="saveAssignClass">
              {{ assigning ? '保存中…' : (detail.classId ? '调整班级' : '分班') }}
            </button>
            <button v-if="detail.classId" class="btn btn-sm btn-ghost" :disabled="assigning"
                    @click="removeFromClass">移出班级</button>
          </div>
          <div class="small muted" style="margin-top: 6px">分班后老师才能在「我的班级」里看到这名学员并排课。</div>
        </div>

        <div v-if="detail.renewal" class="warn-line">
          续费风险：{{ detail.renewal.reason }}（剩 {{ detail.renewal.remainingLessons }} 课时 / {{ detail.renewal.daysLeft }} 天）
        </div>

        <div class="info-line">
          <template v-if="detail.parentAccount">
            家长账号：<b class="mono">{{ detail.parentAccount.username }}</b>（手机号登录，初始密码为手机号后 6 位）
            <button class="btn-link" style="margin-left: 6px" @click="resetParent(detail)">重置密码</button>
          </template>
          <template v-else>
            尚未开通家长账号（填写家长手机号后保存即可自动开通）
            <button class="btn-link" style="margin-left: 6px" @click="resetParent(detail)">立即开通</button>
          </template>
        </div>

        <!-- 企微微信：家长微信客户关联与提醒推送 -->
        <div class="card flat pad-sm">
          <div class="row" style="margin-bottom: 6px">
            <b style="font-size: 13.5px">企微微信</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" :disabled="wecomLoading" :aria-busy="wecomLoading" @click="loadWecomBinding(detail.id)">
              {{ wecomLoading ? '加载中…' : '刷新' }}
            </button>
          </div>
          <div v-if="wecomLoading" class="small muted">正在读取家长微信关联…</div>
          <template v-else-if="wecomBinding?.bound">
            <div class="row" style="gap: 8px; flex-wrap: wrap">
              <span class="tag tag-jade">已关联</span>
              <b class="wecom-name">{{ wecomBinding.nickname || '微信客户' }}</b>
              <span v-if="wecomBinding.unread" class="tag tag-cinnabar">未读 {{ wecomBinding.unread }}</span>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-pine" :disabled="wecomSaving" @click="openWecomPush">推送提醒</button>
              <button class="btn btn-sm btn-ghost" :disabled="wecomSaving" @click="unbindWecom">解绑</button>
            </div>
            <div class="small muted wecom-last" :title="wecomBinding.lastMessage || ''">
              {{ wecomBinding.lastMessage || '暂无消息' }}
            </div>
            <div class="small muted">{{ wecomTime(wecomBinding.lastMessageTime) || '—' }}</div>
          </template>
          <div v-else class="row" style="gap: 8px; flex-wrap: wrap">
            <span class="tag tag-amber">未关联企微微信</span>
            <span class="small muted">关联后可看家长微信消息，并直接推送上课提醒</span>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-pine" @click="openWecomBind">关联企微客户</button>
          </div>
        </div>

        <!-- 家长微信登录绑定：老师生成一次性邀请链接 / 6 位绑定码，家长微信授权后自动绑定并登录 -->
        <div class="card flat pad-sm">
          <div class="row" style="margin-bottom: 6px">
            <b style="font-size: 13.5px">家长微信登录绑定</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" :disabled="wxBindLoading" @click="loadWechatBind(detail.id)">
              {{ wxBindLoading ? '加载中…' : '刷新' }}
            </button>
          </div>
          <div v-if="wxBindLoading" class="small muted">正在读取家长微信绑定状态…</div>
          <template v-else-if="wxBind">
            <div class="row" style="gap: 8px; flex-wrap: wrap">
              <span class="tag" :class="wxBind.bound ? 'tag-jade' : 'tag-amber'">
                {{ wxBind.bound ? '微信已绑定' : '微信未绑定' }}
              </span>
              <span v-if="wxBind.bound" class="small muted">
                账号 {{ wxBind.parentAccount || '—' }} · {{ wxBind.openIdMasked }} · {{ formatBindTime(wxBind.boundAt) }}
              </span>
              <span v-else class="small muted">生成绑定码发给家长，微信授权后自动绑定并登录，无需短信</span>
              <span class="spacer"></span>
              <button v-if="wxBind.bound" class="btn btn-sm btn-ghost" :disabled="wxBindSaving" @click="unbindParentWechat">
                解绑微信
              </button>
            </div>
            <div v-if="wxBind.invite" class="invite-box">
              <div class="invite-qr-wrap">
                <img v-if="wxBind.invite.qrDataUrl" :src="wxBind.invite.qrDataUrl" class="invite-qr" alt="家长微信绑定二维码" />
                <div class="small muted" style="text-align: center; margin-top: 4px">家长微信扫码</div>
              </div>
              <div class="invite-main">
                <div class="row" style="gap: 8px; flex-wrap: wrap">
                  <span class="small muted">6 位绑定码</span>
                  <b class="mono invite-code">{{ wxBind.invite.code }}</b>
                  <span class="small muted">有效期至 {{ formatBindTime(wxBind.invite.expiresAt) }}</span>
                </div>
                <div class="invite-url mono">{{ wxBind.invite.url }}</div>
                <div class="row" style="gap: 8px; margin-top: 8px; flex-wrap: wrap">
                  <button class="btn btn-sm btn-primary" @click="copyWxText(wxBind.invite.url)">复制邀请链接</button>
                  <button class="btn btn-sm btn-ghost" @click="copyWxText(wxBind.invite.code)">复制绑定码</button>
                  <button class="btn btn-sm btn-ghost" :disabled="wxBindSaving" @click="revokeParentInvite">撤销邀请</button>
                </div>
              </div>
            </div>
            <div v-else class="row" style="gap: 8px; margin-top: 8px; flex-wrap: wrap">
              <button class="btn btn-sm btn-pine" :disabled="wxBindSaving || !wxBind.wechatLoginEnabled" @click="createParentInvite">
                生成微信绑定邀请
              </button>
              <span v-if="!wxBind.wechatLoginEnabled" class="small muted">
                机构未开启微信登录，需先在「系统设置 · 登录方式」中开启
              </span>
            </div>
          </template>
          <div v-else class="small muted">暂无家长微信绑定信息</div>
        </div>

        <!-- 沟通记录：进入学员详情自动同步家长企微聊天，支持手动补录 -->
        <div class="card flat pad-sm">
          <StudentCommunication ref="stuCommRef" :student-id="detail.id" />
        </div>

        <div>
          <div class="row" style="margin-bottom: 6px">
            <b style="font-size: 13.5px">课时流水</b>
            <span class="spacer"></span>
            <router-link v-if="canSeeOrders" to="/pc/orders" class="btn-link">去收费与课时 →</router-link>
          </div>
          <div v-for="p in pendingPackages" :key="'pkg-' + p.id" class="mini-row">
            <span class="tag tag-amber">待激活</span>
            <span class="small mono">+{{ p.totalHours }}</span>
            <span class="small muted">课时 · 收款到账后自动发放</span>
            <span class="spacer"></span>
            <span class="small muted">{{ p.expireDate || '' }}</span>
          </div>
          <div v-for="log in (hours?.logs || []).slice(0, 5)" :key="log.id" class="mini-row">
            <span class="tag" :class="log.hours > 0 ? 'tag-jade' : 'tag-plain'">{{ log.typeLabel }}</span>
            <span class="small mono" :style="{ color: log.hours > 0 ? 'var(--jade)' : 'var(--cinnabar)' }">
              {{ log.hours > 0 ? '+' : '' }}{{ log.hours }}
            </span>
            <span class="small muted">余 {{ log.balanceAfter }}</span>
            <span class="spacer"></span>
            <span class="small muted">{{ (log.createdAt || '').slice(0, 10) }}</span>
          </div>
          <div v-if="!hours?.logs?.length && !pendingPackages.length" class="empty" style="padding: 14px">还没有课时流水</div>
        </div>

        <!-- 积分：打卡 / 作业自动加分，活动积分由老师手动发放 -->
        <div>
          <div class="row" style="margin-bottom: 6px">
            <b style="font-size: 13.5px">积分</b>
            <span class="spacer"></span>
            <span class="tag tag-jade">余额 {{ points?.balance ?? 0 }} 分</span>
          </div>
          <div v-for="p in (points?.logs || []).slice(0, 10)" :key="p.id" class="mini-row">
            <span class="tag" :class="p.points > 0 ? 'tag-jade' : 'tag-plain'">{{ p.typeLabel }}</span>
            <span class="small mono" :style="{ color: p.points > 0 ? 'var(--jade)' : 'var(--cinnabar)' }">
              {{ p.points > 0 ? '+' : '' }}{{ p.points }}
            </span>
            <span class="small muted point-reason">{{ p.reason }}</span>
            <span class="spacer"></span>
            <span class="small muted">{{ (p.createdAt || '').slice(0, 10) }}</span>
          </div>
          <div v-if="!(points?.logs || []).length" class="empty" style="padding: 14px">还没有积分记录</div>
          <div v-if="canAdjustPoints" class="row" style="gap: 8px; margin-top: 8px; flex-wrap: nowrap">
            <input v-model.number="pointForm.points" type="number" class="input" style="width: 104px" placeholder="+ / - 积分" />
            <input v-model.trim="pointForm.reason" class="input" style="flex: 1" placeholder="调整原因，如：参加活动奖励" />
            <button class="btn btn-sm btn-pine" :disabled="pointSaving" @click="saveAdjust">
              {{ pointSaving ? '提交中…' : '发放积分' }}
            </button>
          </div>
          <div v-if="canAdjustPoints" class="small muted" style="margin-top: 6px">
            正数加分、负数扣分，必填原因；打卡、作业按「积分规则」自动加分，活动积分在此手动发放。
          </div>
        </div>

        <!-- 错题本：课后测评 / 作业批改自动沉淀的错题，按知识点分组，可标记已掌握 -->
        <div v-if="canSeeWrongbook">
          <div class="row" style="margin-bottom: 6px">
            <b style="font-size: 13.5px">错题本</b>
            <button class="btn btn-sm btn-ghost" :disabled="wrongPrinting || !wrongTotal" @click="printWrongbookAll">
              {{ wrongPrinting ? '准备打印…' : '打印错题' }}
            </button>
            <span class="spacer"></span>
            <span class="tag tag-cinnabar">共 {{ wrongSummary?.total ?? 0 }} 题</span>
            <span class="tag tag-amber">待复习 {{ wrongSummary?.pending ?? 0 }}</span>
          </div>
          <div v-if="(wrongSummary?.byKnowledgePoint || []).length" class="row wrong-points">
            <span v-for="k in wrongSummary.byKnowledgePoint" :key="k.knowledgePoint" class="tag tag-plain">
              {{ k.knowledgePoint }} {{ k.pending }}/{{ k.total }}
            </span>
          </div>
          <div v-for="w in wrongItems" :key="w.id" class="mini-row">
            <span class="tag" :class="w.mastered ? 'tag-jade' : 'tag-amber'">{{ w.mastered ? '已掌握' : '待复习' }}</span>
            <span class="small wrong-q" :title="w.question">{{ w.question }}</span>
            <span class="spacer"></span>
            <span class="small muted" :title="'正确答案：' + (w.correctAnswer || '—')">
              {{ w.studentAnswer ? '作答：' + w.studentAnswer : '未作答' }}
            </span>
            <span class="small muted mono">错 {{ w.wrongCount }} 次</span>
            <button class="btn btn-sm btn-ghost" :disabled="wrongSavingId === w.id" @click="toggleMastered(w)">
              {{ w.mastered ? '标记未掌握' : '标记已掌握' }}
            </button>
          </div>
          <div v-if="!wrongItems.length" class="empty" style="padding: 14px">
            {{ wrongLoading ? '正在加载错题…' : '还没有错题，完成课后测评或提交作业后会自动沉淀' }}
          </div>
          <div v-if="wrongPages > 1" class="row" style="gap: 8px; margin-top: 8px">
            <button class="btn btn-sm" :disabled="wrongPage <= 1" @click="changeWrongPage(-1)">上一页</button>
            <span class="small muted">{{ wrongPage }} / {{ wrongPages }}</span>
            <span class="spacer"></span>
            <button class="btn btn-sm" :disabled="wrongPage >= wrongPages" @click="changeWrongPage(1)">下一页</button>
          </div>
        </div>

        <div>
          <div class="row" style="margin-bottom: 6px">
            <b style="font-size: 13.5px">AI 学情报告</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-pine" :disabled="reportLoading" @click="generateReport">
              <Icon name="spark" :size="13" />
              {{ reportLoading ? '生成中…' : (report ? '重新生成' : '生成本阶段报告') }}
            </button>
          </div>
          <div v-if="reportLoading" class="loading-inline">
            <span class="dot-pulse"></span>正在汇总出勤、打卡趋势与课后反馈…
          </div>
          <div v-else-if="report" class="ai-block">
            <div class="row" style="margin-bottom: 6px">
              <b class="small" style="font-weight: 600">{{ report.headline }}</b>
              <span class="spacer"></span>
              <span class="tag" :class="report.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">
                {{ report.source === 'MODEL' ? '模型生成' : '基础文案' }}
              </span>
            </div>
            <ul class="report-list">
              <li v-for="p in report.progress || []" :key="p">{{ p }}</li>
            </ul>
            <div class="row" style="margin-top: 6px">
              <span class="small muted">薄弱</span>
              <span v-for="w in report.weak || []" :key="w" class="tag tag-amber">{{ w }}</span>
            </div>
            <div class="report-actions">
              <div v-for="a in report.actions || []" :key="a" class="small">· {{ a }}</div>
            </div>
            <div class="report-msg">
              <div class="small muted" style="margin-bottom: 4px">可直接发给家长</div>
              <p class="small">{{ report.parentMessage }}</p>
              <button class="btn btn-sm" style="margin-top: 8px" @click="copyReport">复制发给家长</button>
            </div>
          </div>
          <div v-else class="empty" style="padding: 14px">
            <b>一键生成阶段学情</b>汇总出勤、打卡趋势与薄弱词，可直接发给家长
          </div>
        </div>

        <div>
          <div class="row" style="margin-bottom: 6px"><b style="font-size: 13.5px">最近打卡</b><span class="spacer"></span>
            <router-link to="/pc/checkin" class="btn-link">去纠音 →</router-link>
          </div>
          <div v-for="c in (detail.checkins || []).slice(0, 4)" :key="c.id" class="mini-row">
            <span class="tag" :class="c.score >= 85 ? 'tag-jade' : 'tag-amber'">{{ c.score }} 分</span>
            <span class="small">{{ c.checkinDate }}</span>
            <span class="spacer"></span>
            <span class="small muted">{{ c.speakCount }} 次开口 · 错词 {{ c.errorWords || '无' }}</span>
          </div>
          <div v-if="!detail.checkins?.length" class="empty" style="padding: 14px">暂无打卡记录</div>
        </div>

        <div>
          <b style="font-size: 13.5px">近期反馈</b>
          <div v-for="f in (detail.feedbacks || []).slice(0, 3)" :key="f.id" class="feedback-item">
            <div class="row"><span class="tag tag-plain">{{ f.feedbackDate }}</span><span class="tag" :class="f.status === 'SENT' ? 'tag-jade' : 'tag-amber'">{{ f.status === 'SENT' ? '已发送' : '待发送' }}</span></div>
            <p class="small" style="margin-top: 4px">{{ f.draftShort || f.rawNote }}</p>
          </div>
          <div v-if="!detail.feedbacks?.length" class="empty" style="padding: 14px">暂无课后反馈</div>
        </div>

        <div>
          <div class="row" style="margin-bottom: 6px"><b style="font-size: 13.5px">AI 家长回复</b><span class="spacer"></span>
            <span class="small muted">粘贴家长原话，生成可发送的回复</span>
          </div>
          <textarea v-model="parentText" class="textarea" placeholder="例如：老师，孩子在家怎么练效果好啊？"></textarea>
          <button class="btn btn-sm btn-pine" style="margin-top: 8px" :disabled="!parentText.trim() || replyLoading" @click="generateReply">
            {{ replyLoading ? '生成中…' : '生成回复' }}
          </button>
          <AiBlock :text="replyText" :source="replySource" :loading="replyLoading" />
        </div>
      </div>
    </Drawer>

    <!-- 新增 / 编辑学员 -->
    <Drawer :open="formOpen" :title="form.id ? '编辑学员' : '新增学员'" width="560px" @close="formOpen = false">
      <div class="stack">
        <div class="field-row">
          <div class="field"><label>姓名</label><input v-model="form.name" class="input" /></div>
          <div class="field"><label>性别</label>
            <select v-model="form.gender" class="select"><option value="男">男</option><option value="女">女</option></select>
          </div>
          <div class="field"><label>生日</label><input v-model="form.birthday" type="date" class="input" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>班级</label>
            <select v-model="form.classId" class="select">
              <option :value="null">未分班</option>
              <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field"><label>状态</label>
            <select v-model="form.status" class="select">
              <option value="ACTIVE">在读</option><option value="RISK">续费风险</option>
              <option value="LEAVE_SCHOOL">休学</option><option value="GRADUATED">结业</option>
              <option value="LOST">已流失</option>
            </select>
          </div>
          <div class="field"><label>等级</label><input v-model="form.rankLevel" class="input" placeholder="如 C1" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>家长姓名</label><input v-model="form.parentName" class="input" /></div>
          <div class="field"><label>家长电话</label><input v-model="form.parentPhone" class="input" /></div>
        </div>
        <div class="field">
          <label>家长服务号 openid（用于微信模板消息）</label>
          <input v-model="form.wechatOpenid" class="input" placeholder="选填，家长关注服务号后可绑定" />
        </div>
        <div class="small muted">保存后会自动用家长手机号开通家长端账号，初始密码为手机号后 6 位。</div>
        <div class="field-row">
          <div class="field"><label>总课时</label><input v-model.number="form.totalLessons" type="number" class="input" /></div>
          <div class="field"><label>已用课时</label><input v-model.number="form.usedLessons" type="number" class="input" /></div>
          <div class="field"><label>报名到期</label><input v-model="form.enrollEndDate" type="date" class="input" /></div>
        </div>
        <button class="btn btn-primary btn-block" :disabled="!form.name.trim() || saving" @click="saveStudent">
          {{ saving ? '保存中…' : '保存' }}
        </button>
      </div>
    </Drawer>

    <!-- 关联企微客户 -->
    <Teleport to="body">
      <div v-if="wecomBindOpen" class="wecom-mask" @click.self="wecomBindOpen = false">
        <div class="wecom-dialog">
          <div class="row">
            <h3 style="font-size: 16px; color: var(--pine-deep)">关联企微客户</h3>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="wecomBindOpen = false"><Icon name="close" :size="14" /></button>
          </div>
          <div class="small muted" style="margin-top: 4px">选择该学员家长对应的微信客户，关联后可查看消息并推送上课提醒</div>
          <div class="row" style="margin-top: 10px">
            <input v-model="wecomKeyword" class="input" placeholder="搜索微信昵称或最近消息" @keyup.enter="loadWecomCandidates" />
            <button class="btn btn-sm" :disabled="wecomCandidateLoading" @click="loadWecomCandidates">搜索</button>
          </div>
          <div class="wecom-candidates">
            <button v-for="c in wecomCandidates" :key="c.externalUserId" class="wecom-candidate" :disabled="wecomSaving" @click="bindWecom(c)">
              <div class="row">
                <b>{{ c.nickname || '微信客户' }}</b>
                <span v-if="c.unread" class="tag tag-cinnabar">未读 {{ c.unread }}</span>
                <span class="spacer"></span>
                <span class="small muted">{{ wecomTime(c.lastMessageTime) }}</span>
              </div>
              <div class="small muted wecom-last">{{ c.lastMessage || '暂无消息' }}</div>
            </button>
            <div v-if="wecomCandidateLoading" class="empty" style="padding: 18px">加载中…</div>
            <div v-else-if="!wecomCandidates.length" class="empty" style="padding: 18px">没有匹配的微信客户，请先在企微里给家长发一条消息</div>
          </div>
        </div>
      </div>
    </Teleport>

    <!-- 推送提醒 -->
    <Teleport to="body">
      <div v-if="wecomPushOpen" class="wecom-mask" @click.self="wecomPushOpen = false">
        <div class="wecom-dialog wecom-dialog-sm">
          <div class="row">
            <h3 style="font-size: 16px; color: var(--pine-deep)">推送提醒给家长</h3>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="wecomPushOpen = false"><Icon name="close" :size="14" /></button>
          </div>
          <div class="small muted" style="margin-top: 4px">
            通过企微客服消息发送给 {{ detail?.parentName || '家长' }}{{ wecomBinding?.nickname ? '（' + wecomBinding.nickname + '）' : '' }}
          </div>
          <textarea v-model="wecomPushText" class="textarea" style="margin-top: 10px" placeholder="选填：留空则自动发送该学员下次上课提醒"></textarea>
          <button class="btn btn-primary btn-block" style="margin-top: 10px" :disabled="wecomPushing" @click="sendWecomReminder">
            {{ wecomPushing ? '发送中…' : '发送提醒' }}
          </button>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import StudentCommunication from '../../components/StudentCommunication.vue'
import AiBlock from '../../components/AiBlock.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

// 学员异动是学员的审批流，收进学员档案模块，菜单只保留一个入口
const moduleTabs = [
  { label: '学员档案', to: '/pc/students' },
  { label: '学员异动', to: '/pc/student-changes' }
]
import Toast from '../../components/Toast.vue'
import { holdMin } from '../../utils/feedback'
import { pointsApi } from '../../api/points'
import { wrongbookApi } from '../../api/wrongbook'
import { openPrintWindow, renderWrongbookPrint } from '../../utils/wrongbookPrint'

const items = ref([])
const classes = ref([])
const route = useRoute()
const stuCommRef = ref(null)
const courses = ref([])
const auth = useAuthStore()
const canManage = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
// 老师没有收费与课时权限（后端 403 + 路由已拦），入口一并隐藏
const canSeeOrders = computed(() => ['BOSS', 'SALES', 'PLATFORM_ADMIN'].includes(auth.user?.role))
// 错题本只对老师 / 校长开放，招生顾问看后端会 403，入口一并隐藏
const canSeeWrongbook = computed(() => !['SALES'].includes(auth.user?.role))
const keyword = ref('')
const classId = ref('')
const unassignedOnly = ref(false)
// 微信绑定筛选：BOUND 已绑定 / UNBOUND 未绑定，前端按列表返回的 bound 字段过滤
const bindFilter = ref('')
// 流失筛选：默认仍展示全部（页头标注含流失人数），可一键只看在读或只看已流失
const statusFilter = ref('')
const visibleItems = computed(() => {
  let list = items.value
  if (statusFilter.value) list = list.filter((s) => s.status === statusFilter.value)
  if (bindFilter.value === 'BOUND') return list.filter((s) => s.bound)
  if (bindFilter.value === 'UNBOUND') return list.filter((s) => !s.bound)
  return list
})
// 分页：默认 20 条/页，避免 40+ 行一次性渲染成长表；筛选变化回到第 1 页
const stuPage = ref(1)
const stuPageSize = ref(20)
const stuTotalPages = computed(() => Math.max(1, Math.ceil(visibleItems.value.length / stuPageSize.value)))
const pagedItems = computed(() => {
  const start = (stuPage.value - 1) * stuPageSize.value
  return visibleItems.value.slice(start, start + stuPageSize.value)
})
watch([keyword, classId, unassignedOnly, bindFilter, statusFilter], () => { stuPage.value = 1 })
watch(stuTotalPages, (n) => { if (stuPage.value > n) stuPage.value = n })
// 页头按状态分项计数，各项相加等于「共 N 名」：在读不再被误读为全部，
// 续费风险 / 休学 / 结业 也不再用单一「在读」概括，避免与列表条数对不上
const STATUS_ORDER = ['ACTIVE', 'RISK', 'LEAVE_SCHOOL', 'GRADUATED', 'LOST']
const statusSummary = computed(() => STATUS_ORDER
  .map((code) => ({ code, count: visibleItems.value.filter((s) => (s.status || 'ACTIVE') === code).length }))
  .filter((item) => item.count > 0)
  .map((item) => `${statusLabel(item.code)} ${item.count}`)
  .join(' · '))
const openFlag = ref(false)
const detail = ref(null)
const parentText = ref('')
const replyText = ref('')
const replySource = ref('')
const replyLoading = ref(false)
const report = ref(null)
const reportLoading = ref(false)
const hours = ref(null)
const pendingPackages = computed(() => (hours.value?.packages || []).filter(p => p.status === 'PENDING'))
// 积分：余额与最近明细按学员加载，老师与校长可手动发放活动积分
const points = ref(null)
const pointSaving = ref(false)
const pointForm = reactive({ points: 5, reason: '' })
const canAdjustPoints = computed(() => ['BOSS', 'PLATFORM_ADMIN', 'TEACHER'].includes(auth.user?.role))
// 错题本：汇总 + 分页列表，标记已掌握后本地刷新
const wrongSummary = ref(null)
const wrongItems = ref([])
const wrongLoading = ref(false)
const wrongPage = ref(1)
const wrongTotal = ref(0)
const wrongSavingId = ref(null)
const wrongPrinting = ref(false)
const wrongPageSize = 5
const wrongPages = computed(() => Math.max(1, Math.ceil(wrongTotal.value / wrongPageSize)))
const toast = ref('')
const refreshing = ref(false)
// 分班：详情里下拉选班保存，保存成功后列表与班级人数一起刷新
const assignClassId = ref(null)
const assigning = ref(false)

// 企微微信：家长微信客户关联 / 提醒推送（仅打开学员详情时按需加载）
const wecomBinding = ref(null)
const wecomLoading = ref(false)
const wecomSaving = ref(false)
const wecomBindOpen = ref(false)
const wecomKeyword = ref('')
const wecomCandidates = ref([])
const wecomCandidateLoading = ref(false)
const wecomPushOpen = ref(false)
const wecomPushText = ref('')
const wecomPushing = ref(false)

// 家长微信登录绑定（邀请链接 / 6 位绑定码）
const wxBind = ref(null)
const wxBindLoading = ref(false)
const wxBindSaving = ref(false)

const formOpen = ref(false)
const saving = ref(false)
const form = reactive({ id: null, name: '', gender: '女', birthday: '', classId: null, parentName: '', parentPhone: '', wechatOpenid: '', status: 'ACTIVE', rankLevel: '', totalLessons: 0, usedLessons: 0, enrollEndDate: '' })
const backfilling = ref(false)

const statusLabel = (s) => ({
  ACTIVE: '在读', RISK: '续费风险', LEAVE_SCHOOL: '休学', GRADUATED: '结业', LOST: '已流失'
}[s] || s || '在读')
const statusTone = (s) => ({
  ACTIVE: 'tag-jade', RISK: 'tag-cinnabar', LEAVE_SCHOOL: 'tag-amber', GRADUATED: 'tag-plain', LOST: 'tag-plain'
}[s] || 'tag-jade')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const load = async () => {
  try {
    items.value = await api.students({
      keyword: keyword.value,
      classId: classId.value || undefined,
      unassigned: unassignedOnly.value || undefined
    })
    return true
  } catch (e) {
    notify(e.message)
    return false
  }
}

// 查询按钮：带刷新中状态，成功提示，失败由 load 内部提示
const refresh = async () => {
  if (refreshing.value) return
  const started = Date.now()
  refreshing.value = true
  try {
    if (await load()) notify('已刷新')
  } finally {
    await holdMin(started)
    refreshing.value = false
  }
}

const open = async (student) => {
  openFlag.value = true
  detail.value = student
  assignClassId.value = student.classId ?? null
  parentText.value = ''
  replyText.value = ''
  report.value = null
  hours.value = null
  points.value = null
  pointForm.reason = ''
  // 错题本同样重置，避免加载期间显示上一个学员的错题
  wrongSummary.value = null
  wrongItems.value = []
  wrongTotal.value = 0
  wrongPage.value = 1
  // 重置企微微信状态，避免串到上一个学员
  wecomBinding.value = null
  wecomBindOpen.value = false
  wecomPushOpen.value = false
  wecomPushText.value = ''
  wxBind.value = null
  try {
    detail.value = await api.student(student.id)
    assignClassId.value = detail.value.classId ?? null
    hours.value = await api.lessonHours(student.id)
  } catch (e) {
    notify(e.message)
  }
  loadWecomBinding(student.id)
  loadWechatBind(student.id)
  loadPoints(student.id)
  loadWrongbook(student.id, 1)
}

// 读取该学员积分余额与最近明细（进入详情时调用，失败不影响其他卡片）
const loadPoints = async (studentId) => {
  if (!studentId) return
  try {
    points.value = await pointsApi.student(studentId)
  } catch (e) {
    points.value = null
  }
}

// 错题本：总错题 / 待复习 + 按知识点分组 + 分页错题列表（进入详情时调用）
const loadWrongbook = async (studentId, page) => {
  if (!studentId || !canSeeWrongbook.value) return
  wrongPage.value = page || 1
  wrongLoading.value = true
  try {
    const [summary, list] = await Promise.all([
      wrongbookApi.summary(studentId),
      wrongbookApi.list({ studentId, page: wrongPage.value, size: wrongPageSize })
    ])
    wrongSummary.value = summary
    wrongItems.value = list?.items || []
    wrongTotal.value = list?.total || 0
  } catch (e) {
    wrongSummary.value = null
    wrongItems.value = []
    wrongTotal.value = 0
  } finally {
    wrongLoading.value = false
  }
}

const changeWrongPage = (delta) => {
  if (!detail.value?.id) return
  const next = Math.min(wrongPages.value, Math.max(1, wrongPage.value + delta))
  if (next !== wrongPage.value) loadWrongbook(detail.value.id, next)
}

const toggleMastered = async (row) => {
  if (!row?.id || wrongSavingId.value) return
  wrongSavingId.value = row.id
  try {
    await wrongbookApi.setMastered(row.id, !row.mastered)
    notify(row.mastered ? '已标记为未掌握' : '已标记为已掌握')
    await loadWrongbook(detail.value?.id, wrongPage.value)
  } catch (e) {
    notify(e.message)
  } finally {
    wrongSavingId.value = null
  }
}

const printWrongbookAll = async () => {
  if (!detail.value?.id || wrongPrinting.value) return
  // 必须在点击同步调用栈里开窗；await 之后再 window.open 会被浏览器当成弹窗拦截
  const printWindow = openPrintWindow()
  if (!printWindow) {
    notify('打印窗口被浏览器拦截，请允许本站弹出窗口后重试')
    return
  }
  wrongPrinting.value = true
  try {
    const first = await wrongbookApi.list({ studentId: detail.value.id, page: 1, size: 100 })
    let items = first?.items || []
    const total = Number(first?.total) || items.length
    // 后端单页上限 100；超过 100 题继续取完，避免打印结果静默缺题
    if (total > items.length) {
      const pageSize = 100
      const pages = Math.ceil(total / pageSize)
      const requests = []
      for (let page = 2; page <= pages; page++) {
        requests.push(wrongbookApi.list({ studentId: detail.value.id, page, size: pageSize }))
      }
      const rest = await Promise.all(requests)
      items = items.concat(rest.flatMap((list) => list?.items || []))
    }
    if (!items.length) {
      printWindow.close()
      notify('该学员暂无可打印的错题')
      return
    }
    renderWrongbookPrint(printWindow, {
      title: '学员错题本',
      studentName: detail.value.name,
      items
    })
  } catch (e) {
    printWindow.close()
    notify(e.message || '错题读取失败，暂时无法打印')
  } finally {
    wrongPrinting.value = false
  }
}

const saveAdjust = async () => {
  if (!detail.value?.id) return
  const value = Number(pointForm.points)
  if (!value) {
    notify('请填写非 0 的积分数')
    return
  }
  if (!pointForm.reason) {
    notify('请填写调整原因')
    return
  }
  pointSaving.value = true
  try {
    points.value = await pointsApi.adjust({ studentId: detail.value.id, points: value, reason: pointForm.reason })
    pointForm.reason = ''
    notify(`已调整 ${value > 0 ? '+' : ''}${value} 积分，当前余额 ${points.value.balance} 分`)
  } catch (e) {
    notify(e.message)
  } finally {
    pointSaving.value = false
  }
}

// 读取该学员的企微微信绑定状态（进入详情时调用，列表不请求）
const loadWecomBinding = async (studentId) => {
  if (!studentId) return
  wecomLoading.value = true
  try {
    wecomBinding.value = await api.wecomStudentBinding(studentId)
  } catch (e) {
    wecomBinding.value = null
    notify(e.message)
  } finally {
    wecomLoading.value = false
  }
}

// ===== 家长微信登录绑定：生成一次性邀请、撤销、解绑 =====
const formatBindTime = (value) => String(value || '').replace('T', ' ').slice(0, 16)

const loadWechatBind = async (studentId) => {
  if (!studentId) return
  wxBindLoading.value = true
  try {
    wxBind.value = await api.studentWechatBind(studentId)
  } catch (e) {
    wxBind.value = null
  } finally {
    wxBindLoading.value = false
  }
}

const createParentInvite = async () => {
  if (!detail.value?.id || wxBindSaving.value) return
  wxBindSaving.value = true
  try {
    await api.studentWechatInvite(detail.value.id)
    notify('已生成微信绑定邀请')
    await loadWechatBind(detail.value.id)
  } catch (e) {
    notify(e.message)
  } finally {
    wxBindSaving.value = false
  }
}

const revokeParentInvite = async () => {
  if (!detail.value?.id || wxBindSaving.value) return
  if (!window.confirm('确定撤销当前微信绑定邀请吗？家长将无法使用旧链接或旧绑定码。')) return
  wxBindSaving.value = true
  try {
    await api.studentWechatRevoke(detail.value.id)
    notify('已撤销微信绑定邀请')
    await loadWechatBind(detail.value.id)
  } catch (e) {
    notify(e.message)
  } finally {
    wxBindSaving.value = false
  }
}

const unbindParentWechat = async () => {
  if (!detail.value?.id || wxBindSaving.value) return
  if (!window.confirm('确定解绑该学员家长的微信登录吗？解绑后家长需重新绑定才能微信登录。')) return
  wxBindSaving.value = true
  try {
    await api.studentWechatUnbind(detail.value.id)
    notify('已解绑家长微信登录')
    await loadWechatBind(detail.value.id)
  } catch (e) {
    notify(e.message)
  } finally {
    wxBindSaving.value = false
  }
}

const copyWxText = async (text) => {
  try {
    await navigator.clipboard.writeText(String(text || ''))
    notify('已复制')
  } catch (e) {
    notify('复制失败，请手动选择复制')
  }
}

const openWecomBind = () => {
  wecomBindOpen.value = true
  wecomKeyword.value = ''
  wecomCandidates.value = []
  loadWecomCandidates()
}

const loadWecomCandidates = async () => {
  if (!detail.value?.id) return
  wecomCandidateLoading.value = true
  try {
    wecomCandidates.value = await api.wecomBindCandidates(detail.value.id, wecomKeyword.value)
  } catch (e) {
    wecomCandidates.value = []
    notify(e.message)
  } finally {
    wecomCandidateLoading.value = false
  }
}

const bindWecom = async (candidate) => {
  if (!detail.value?.id || wecomSaving.value) return
  wecomSaving.value = true
  try {
    wecomBinding.value = await api.bindWecomStudent(detail.value.id, candidate.externalUserId)
    wecomBindOpen.value = false
    notify('已关联家长微信')
    stuCommRef.value?.refresh?.()
  } catch (e) {
    notify(e.message)
  } finally {
    wecomSaving.value = false
  }
}

const unbindWecom = async () => {
  if (!detail.value?.id || wecomSaving.value) return
  if (!window.confirm(`确定解除「${wecomBinding.value?.nickname || '微信客户'}」与该学员家长的关系吗？`)) return
  wecomSaving.value = true
  try {
    await api.unbindWecomStudent(detail.value.id)
    notify('已解绑家长微信')
    await loadWecomBinding(detail.value.id)
    stuCommRef.value?.refresh?.()
  } catch (e) {
    notify(e.message)
  } finally {
    wecomSaving.value = false
  }
}

const openWecomPush = () => {
  wecomPushText.value = ''
  wecomPushOpen.value = true
}

const sendWecomReminder = async () => {
  if (!detail.value?.id) return
  wecomPushing.value = true
  try {
    await api.pushStudentReminder(detail.value.id, { content: wecomPushText.value.trim() })
    wecomPushOpen.value = false
    wecomPushText.value = ''
    notify('提醒已通过企微发送给家长')
    stuCommRef.value?.refresh?.()
  } catch (e) {
    notify(e.message)
  } finally {
    wecomPushing.value = false
  }
}

const wecomTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '')

const generateReply = async () => {
  replyLoading.value = true
  replyText.value = ''
  try {
    const data = await api.parentReply({ studentId: detail.value.id, parentText: parentText.value, scene: '练习方法' })
    replyText.value = data.draft
    replySource.value = data.source
  } catch (e) {
    notify(e.message)
  } finally {
    replyLoading.value = false
  }
}

const generateReport = async () => {
  if (!detail.value?.id) return
  reportLoading.value = true
  try {
    report.value = await api.aiStudentReport(detail.value.id)
  } catch (e) {
    notify(e.message)
  } finally {
    reportLoading.value = false
  }
}

const copyReport = async () => {
  const text = report.value?.parentMessage || ''
  try {
    await navigator.clipboard.writeText(text)
    notify('学情话术已复制，可直接发给家长')
  } catch (e) {
    notify(text)
  }
}

const loadClasses = async () => {
  try {
    classes.value = await api.classes()
  } catch (e) {
    /* 班级加载失败不影响学员列表 */
  }
}

const loadCourses = async () => {
  try {
    courses.value = await api.courses()
  } catch (e) {
    /* 课程加载失败不影响班级维护 */
  }
}

const openCreate = () => {
  Object.assign(form, {
    id: null, name: '', gender: '女', birthday: '', classId: classId.value || null,
    parentName: '', parentPhone: '', wechatOpenid: '', status: 'ACTIVE', rankLevel: '',
    totalLessons: 0, usedLessons: 0, enrollEndDate: ''
  })
  formOpen.value = true
}

const openEdit = (student) => {
  Object.assign(form, {
    id: student.id, name: student.name || '', gender: student.gender || '女',
    birthday: student.birthday || '', classId: student.classId ?? null,
    parentName: student.parentName || '', parentPhone: student.parentPhone || '',
    wechatOpenid: student.wechatOpenid || '',
    status: student.status || 'ACTIVE', rankLevel: student.rankLevel || '',
    totalLessons: student.totalLessons ?? 0, usedLessons: student.usedLessons ?? 0,
    enrollEndDate: student.enrollEndDate || ''
  })
  formOpen.value = true
}

const saveStudent = async () => {
  saving.value = true
  try {
    const payload = {
      name: form.name,
      gender: form.gender,
      birthday: form.birthday || null,
      classId: form.classId || null,
      parentName: form.parentName,
      parentPhone: form.parentPhone,
      wechatOpenid: form.wechatOpenid,
      status: form.status,
      rankLevel: form.rankLevel,
      totalLessons: form.totalLessons,
      usedLessons: form.usedLessons,
      enrollEndDate: form.enrollEndDate || null
    }
    if (form.id) {
      await api.updateStudent(form.id, payload)
      notify('学员资料已更新')
      if (detail.value?.id === form.id) {
        detail.value = await api.student(form.id)
      }
    } else {
      await api.createStudent(payload)
      notify('学员已建档')
    }
    formOpen.value = false
    await load()
    await loadClasses()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 分班 / 调整班级：走只写班级的接口，成功后详情、列表与待办数都会跟着变
const saveAssignClass = async () => {
  if (!detail.value?.id || !assignClassId.value || assigning.value) return
  assigning.value = true
  try {
    const data = await api.assignStudentClass(detail.value.id, assignClassId.value)
    notify(`已分到「${data.className || '班级'}」`)
    detail.value = await api.student(detail.value.id)
    assignClassId.value = detail.value.classId ?? null
    await load()
    await loadClasses()
  } catch (e) {
    notify(e.message)
  } finally {
    assigning.value = false
  }
}

const removeFromClass = async () => {
  if (!detail.value?.id || assigning.value) return
  if (!window.confirm(`确认把 ${detail.value.name} 移出当前班级？移出后会重新生成「待分班」待办。`)) return
  assigning.value = true
  try {
    await api.removeStudentClass(detail.value.id)
    notify('已移出班级，待重新分班')
    detail.value = await api.student(detail.value.id)
    assignClassId.value = null
    await load()
    await loadClasses()
  } catch (e) {
    notify(e.message)
  } finally {
    assigning.value = false
  }
}

const resetParent = async (student) => {
  try {
    const data = await api.ensureParentAccount(student.id)
    notify(`家长账号 ${data.username}，初始密码 ${data.initialPassword || '不变'}`)
    if (detail.value?.id === student.id) {
      detail.value = await api.student(student.id)
    }
  } catch (e) {
    notify(e.message)
  }
}

const backfillParents = async () => {
  backfilling.value = true
  try {
    const data = await api.backfillParentAccounts()
    notify(`已开通 ${data.created} 个，共 ${data.total} 个家长账号（${data.skipped} 名学员缺家长手机号）`)
    await load()
    if (detail.value?.id) detail.value = await api.student(detail.value.id)
  } catch (e) {
    notify(e.message)
  } finally {
    backfilling.value = false
  }
}

onMounted(async () => {
  await loadClasses()
  loadCourses()
  await load()
  // 从企微会话的学员标签跳转过来时直接打开对应学员档案
  const openId = Number(route.query.open)
  if (openId) {
    const target = items.value.find((s) => s.id === openId)
    if (target) {
      await open(target)
    } else {
      try {
        const student = await api.student(openId)
        await open(student)
      } catch (e) {
        notify(e.message)
      }
    }
  }
})
</script>

<style scoped>
.mini-stats { display: grid; grid-template-columns: repeat(4, 1fr); gap: 8px; margin-top: 12px; text-align: center; }
.mini-stats b { display: block; font-size: 17px; color: var(--pine-deep); }
.mini-stats small { font-size: 10.5px; color: var(--ink-3); }
.mini-row { display: flex; align-items: center; gap: 8px; padding: 7px 0; border-bottom: 1px dashed var(--line); }
/* 积分明细原因较长，最多占一行，避免把抽屉撑宽 */
.point-reason { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
/* 错题题干同样限一行，知识点按标签横向排列 */
.wrong-q { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.wrong-points { gap: 6px; flex-wrap: wrap; margin-bottom: 6px; }
.feedback-item { padding: 8px 0; border-bottom: 1px dashed var(--line); }
.report-list { margin: 2px 0 0 16px; list-style: disc; }
.report-list li { font-size: 12.5px; color: var(--ink-2); line-height: 1.8; }
.report-actions { margin-top: 8px; display: flex; flex-direction: column; gap: 3px; }
.report-msg { margin-top: 10px; padding-top: 8px; border-top: 1px dashed var(--line-2); }

/* 企微微信关联 */
.wecom-name { font-size: 14.5px; color: var(--pine-deep); }
.wecom-last { margin-top: 6px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.wecom-mask { position: fixed; inset: 0; background: rgba(28, 36, 30, .42); display: grid; place-items: center; z-index: 80; padding: 18px; }
.wecom-dialog { width: 100%; max-width: 520px; max-height: 76vh; display: flex; flex-direction: column; background: var(--paper); border-radius: 16px; padding: 18px; box-shadow: 0 22px 48px rgba(20, 40, 34, .2); }
.wecom-dialog-sm { max-width: 420px; }
.wecom-candidates { margin-top: 12px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
.wecom-candidate { text-align: left; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 10px 12px; background: #fff; cursor: pointer; }
.wecom-candidate:disabled { opacity: .55; cursor: not-allowed; }
.wecom-candidate:hover:not(:disabled) { border-color: var(--pine); }

/* 家长微信登录绑定邀请 */
.invite-box { margin-top: 10px; padding: 10px 12px; border: 1px dashed var(--line-2); border-radius: var(--r-sm); background: var(--paper); display: flex; gap: 12px; align-items: flex-start; }
.invite-qr-wrap { flex: none; }
.invite-qr { width: 112px; height: 112px; border-radius: 8px; border: 1px solid var(--line); background: #fff; display: block; }
.invite-main { flex: 1; min-width: 0; }
.invite-code { font-size: 20px; letter-spacing: 4px; color: var(--cinnabar); }
.invite-url { margin-top: 6px; font-size: 11px; color: var(--ink-3); word-break: break-all; }

/* 移动端：学员表格换成卡片列表 */
.stu-cards { display: none; flex-direction: column; gap: 8px; }
.stu-card { display: flex; align-items: center; gap: 11px; width: 100%; padding: 12px 13px; border: 1px solid var(--line); border-radius: 12px; background: #fff; text-align: left; }
.stu-card:active { background: var(--table-hover); }
.stu-main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.stu-main b { font-size: 15px; color: var(--pine-deep); }
.stu-main .small { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.stu-go { flex: none; color: var(--ink-3); font-size: 18px; }

@media (max-width: 860px) {
  .stu-cards { display: flex; }
  .page-actions { display: grid; grid-template-columns: 1fr 1fr; width: 100%; gap: 8px; }
  .page-actions > * { width: 100% !important; }
  .page-actions > *:last-child:nth-child(odd) { grid-column: 1 / -1; }
  .mini-stats { grid-template-columns: repeat(2, 1fr); gap: 10px; }
}
</style>
