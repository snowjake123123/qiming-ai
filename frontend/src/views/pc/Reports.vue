<template>
  <div class="page" :class="{ 'tv-mode': tvMode }">
    <div class="page-head">
      <div>
        <div class="page-title">教务报表</div>
        <div class="page-sub">营收、课耗、出勤率、教师课时与续费率，一屏看清教务经营</div>
      </div>
      <div class="page-actions">
        <span v-if="!canViewAll" class="tag tag-amber" title="没有「跨校区看数」，报表与导出都只含本校区数据">
          仅本校区 · 手机号脱敏
        </span>
        <input v-model="range.from" type="date" class="input" style="width: 148px" />
        <span class="small muted">至</span>
        <input v-model="range.to" type="date" class="input" style="width: 148px" />
        <button class="btn btn-sm btn-primary" :disabled="loading" @click="load">生成报表</button>
        <button class="btn btn-sm" :class="{ 'btn-primary': tvMode }" @click="toggleTv">
          {{ tvMode ? '退出投屏（Esc）' : '投屏模式' }}
        </button>
      </div>
    </div>

    <div v-if="tvMode" class="tv-bar">
      <b>投屏模式</b>
      <span class="small">每 30 秒自动刷新 · 按 Esc 或点「退出投屏」返回</span>
    </div>

    <template v-if="permissionDenied">
      <div class="card pad-sm">
        <div class="empty">
          <b>当前角色无权限查看该数据</b>教务报表面向校长、财务与平台管理员，销售与老师请在自己的业务页查看
        </div>
      </div>
    </template>

    <template v-else>
    <div class="seg" style="margin-bottom: 14px">
      <button :class="{ on: tab === 'overview' }" @click="switchTab('overview')">教务概览</button>
      <button :class="{ on: tab === 'campus' }" @click="switchTab('campus')">多校区对比</button>
      <button :class="{ on: tab === 'channel' }" @click="switchTab('channel')">渠道 ROI</button>
      <button :class="{ on: tab === 'touch' }" @click="switchTab('touch')">渠道触点</button>
      <button :class="{ on: tab === 'teacher' }" @click="switchTab('teacher')">教师绩效</button>
      <button :class="{ on: tab === 'fill' }" @click="switchTab('fill')">满班率</button>
      <button v-action="'report.export'" :class="{ on: tab === 'pdf' }" @click="switchTab('pdf')">PDF 报表</button>
    </div>

    <template v-if="tab === 'overview'">
    <div class="row report-toolbar">
      <span class="small muted">{{ range.from }} 至 {{ range.to }} · 营收 / 课耗 / 出勤 / 续费</span>
      <span class="spacer"></span>
      <button class="btn btn-sm" :disabled="exporting" v-action="'report.export'" @click="exportCsv('overview')">
        {{ exporting ? '导出中…' : '导出' }}
      </button>
    </div>
    <div class="grid grid-4" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">应收（原价 - 优惠）</div>
        <div class="m-value">￥{{ money(revenue.receivable) }}</div>
        <div class="m-hint muted">
          原价 ￥{{ money(revenue.grossAmount) }} · 优惠 ￥{{ money(revenue.discount) }} ·
          有效订单 {{ revenue.orderCount || 0 }}（全部 {{ revenue.totalOrderCount || 0 }}）
        </div>
      </div>
      <div class="metric">
        <div class="m-label">实收</div>
        <div class="m-value">￥{{ money(revenue.received) }}</div>
        <div class="m-hint" style="color: var(--jade)">已到账金额</div>
      </div>
      <div class="metric">
        <div class="m-label">欠费</div>
        <div class="m-value">￥{{ money(revenue.unpaid) }}</div>
        <div class="m-hint">待催收</div>
      </div>
      <div class="metric">
        <div class="m-label">退费</div>
        <div class="m-value">￥{{ money(revenue.refunded) }}</div>
        <div class="m-hint muted">区间内退费金额</div>
      </div>
    </div>

    <div class="split" style="margin-bottom: 14px">
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">营收归属口径</b>
          <span class="spacer"></span>
          <span class="small muted">锁定月读快照，锁定后的退费进调整期</span>
        </div>
        <div class="table-wrap" style="margin-top: 8px">
          <table class="table">
            <thead><tr><th>口径</th><th>实收（净额）</th><th>说明</th></tr></thead>
            <tbody>
              <tr>
                <td>本期业务</td>
                <td class="mono">￥{{ money(revenue.businessReceived) }}</td>
                <td class="small muted">按业务归属月入账，不回改历史月</td>
              </tr>
              <tr v-for="adj in revenue.adjustments || []" :key="adj.sourceMonth">
                <td>调整<span class="small muted">（原 {{ adj.sourceMonth || '未标记' }} 月）</span></td>
                <td class="mono" style="color: var(--cinnabar)">￥{{ money(adj.amount) }}</td>
                <td class="small muted">锁定月之后产生的退费</td>
              </tr>
              <tr v-if="!(revenue.adjustments || []).length">
                <td>调整</td>
                <td class="mono muted">—</td>
                <td class="small muted">本期没有跨月退费调整</td>
              </tr>
              <tr>
                <td><b>合计</b></td>
                <td class="mono"><b>￥{{ money(revenue.received) }}</b></td>
                <td class="small muted">本期业务 + 调整</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">赠课成本</b>
          <span class="spacer"></span>
          <span class="small muted">标准价 × 课时</span>
        </div>
        <div class="stack" style="margin-top: 8px; gap: 8px">
          <div class="row" style="justify-content: space-between">
            <span class="small">原赠成本</span>
            <b class="mono">￥{{ money(giftCost.originalCost) }}</b>
          </div>
          <div class="row" style="justify-content: space-between">
            <span class="small">已撤销</span>
            <b class="mono" style="color: var(--cinnabar)">-￥{{ money(giftCost.revokedCost) }}</b>
          </div>
          <div class="row" style="justify-content: space-between; border-top: 1px dashed var(--line); padding-top: 8px">
            <span class="small">净赠成本</span>
            <b class="mono" style="color: var(--pine-deep)">￥{{ money(giftCost.netCost) }}</b>
          </div>
          <div class="small muted">
            赠课 {{ giftCost.originalLessons || 0 }} 课时 · 已撤销 {{ giftCost.revokedLessons || 0 }} 课时 ·
            净 {{ giftCost.netLessons || 0 }} 课时
          </div>
        </div>
      </div>
    </div>

    <div class="grid grid-4 metric-row-5" style="margin-bottom: 14px">
      <div class="metric">
        <div class="m-label">排课节次</div>
        <div class="m-value">{{ teaching.lessonTotal || 0 }}<small>节</small></div>
        <div class="m-hint muted">已结束 {{ teaching.lessonFinished || 0 }} 节</div>
      </div>
      <div class="metric">
        <div class="m-label">消课节次</div>
        <div class="m-value">{{ teaching.consumed || 0 }}<small>课时</small></div>
        <div class="m-hint muted">按到课学员扣减</div>
      </div>
      <div class="metric">
        <div class="m-label">出勤率</div>
        <div class="m-value">{{ teaching.attendanceRate || 0 }}<small>%</small></div>
        <div class="m-hint" style="color: var(--jade)">
          到 {{ teaching.present || 0 }} · 缺 {{ teaching.absent || 0 }} · 假 {{ teaching.leave || 0 }}
        </div>
      </div>
      <div class="metric">
        <div class="m-label">续费率</div>
        <div class="m-value">{{ renewal.rate || 0 }}<small>%</small></div>
        <div class="m-hint muted">续费任务 {{ renewal.total || 0 }} 个，完成 {{ renewal.done || 0 }} 个</div>
      </div>
      <div class="metric">
        <div class="m-label">测评完成率</div>
        <div class="m-value">
          {{ assessment.unavailable ? '—' : (assessment.completionRate || 0) }}
          <small v-if="!assessment.unavailable">%</small>
        </div>
        <div class="m-hint muted">
          {{ assessment.unavailable
            ? '当前套餐未开通课后测评'
            : `已完成 ${assessment.done || 0} / 已下发 ${assessment.issued || 0} 份` }}
        </div>
      </div>
    </div>

    <div class="split">
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">教师课时排行</b>
          <span class="spacer"></span>
          <span class="small muted">区间内已结束课次</span>
        </div>
        <div v-if="teacherRank.length" class="table-wrap" style="margin-top: 8px">
          <table class="table">
            <thead><tr><th>老师</th><th>已结束课次</th><th>排课总数</th><th></th></tr></thead>
            <tbody>
              <tr v-for="t in teacherRank" :key="t.teacherId">
                <td class="name">{{ t.teacherName }}</td>
                <td class="mono">{{ t.finished }}</td>
                <td class="mono">{{ t.planned }}</td>
                <td><button class="btn btn-sm btn-ghost" @click="openTeacher(t)">看课表</button></td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">这个区间还没有结束的课程</div>
      </div>

      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">课时预警</b>
          <span class="spacer"></span>
          <span class="small muted">剩余 ≤5 课时</span>
        </div>
        <div v-if="warnings.length" class="warn-list">
          <div v-for="w in warnings" :key="w.studentId" class="warn-row">
            <div class="meta">
              <b class="small">{{ w.studentName }}</b>
              <span class="small muted">{{ w.className || '未分班' }} · {{ w.parentPhone || '未留电话' }}</span>
            </div>
            <span class="tag" :class="w.remaining <= 2 ? 'tag-cinnabar' : 'tag-amber'">余 {{ w.remaining }}</span>
          </div>
        </div>
        <div v-else class="empty">没有课时紧张的学员</div>
        <router-link to="/pc/orders" class="btn btn-sm btn-block" style="margin-top: 10px">去开续费单</router-link>
      </div>
    </div>

    </template>

    <template v-if="tab === 'campus'">
      <div class="grid grid-4" style="margin-bottom: 14px">
        <div class="metric">
          <div class="m-label">校区数</div>
          <div class="m-value">{{ campusSummary.campusCount || 0 }}<small>个</small></div>
        </div>
        <div class="metric">
          <div class="m-label">在读学员</div>
          <div class="m-value">{{ campusSummary.students || 0 }}<small>人</small></div>
          <div class="m-hint muted">新线索 {{ campusSummary.newLeads || 0 }} · 试听 {{ campusSummary.trials || 0 }}</div>
        </div>
        <div class="metric accent">
          <div class="m-label">实收合计</div>
          <div class="m-value">￥{{ money(campusSummary.received) }}</div>
        </div>
        <div class="metric">
          <div class="m-label">学员人均贡献</div>
          <div class="m-value">￥{{ money(campusSummary.avgRevenuePerStudent) }}</div>
        </div>
      </div>
      <div v-if="campusSummary.footerNote" class="small muted" style="margin: -4px 0 14px">
        {{ campusSummary.footerNote }}
      </div>
      <div class="split" style="margin-bottom: 14px">
        <div class="card pad-sm">
          <div class="row">
            <b class="card-title">营收归属口径</b>
            <span class="spacer"></span>
            <span class="small muted">调整已从本期合计中扣减</span>
          </div>
          <div class="table-wrap" style="margin-top: 8px">
            <table class="table">
              <thead><tr><th>口径</th><th>实收（净额）</th><th>说明</th></tr></thead>
              <tbody>
                <tr>
                  <td>本期业务</td>
                  <td class="mono">￥{{ money(campusBusinessReceived) }}</td>
                  <td class="small muted">区间内订单按业务归属月入账</td>
                </tr>
                <tr>
                  <td>调整</td>
                  <td class="mono" :style="{ color: Number(campusSummary.adjustmentTotal) < 0 ? 'var(--cinnabar)' : 'inherit' }">
                    ￥{{ money(campusSummary.adjustmentTotal) }}
                  </td>
                  <td class="small muted">锁定月之后的退费，不摊回原月</td>
                </tr>
                <tr>
                  <td><b>合计</b></td>
                  <td class="mono"><b>￥{{ money(campusSummary.received) }}</b></td>
                  <td class="small muted">本期业务 + 调整</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
        <div class="card pad-sm">
          <div class="row">
            <b class="card-title">赠课成本</b>
            <span class="spacer"></span>
            <span class="small muted">标准价 × 课时</span>
          </div>
          <div class="stack" style="margin-top: 8px; gap: 8px">
            <div class="row" style="justify-content: space-between">
              <span class="small">原赠成本</span>
              <b class="mono">￥{{ money(giftCost.originalCost) }}</b>
            </div>
            <div class="row" style="justify-content: space-between">
              <span class="small">已撤销</span>
              <b class="mono" style="color: var(--cinnabar)">-￥{{ money(giftCost.revokedCost) }}</b>
            </div>
            <div class="row" style="justify-content: space-between; border-top: 1px dashed var(--line); padding-top: 8px">
              <span class="small">净赠成本</span>
              <b class="mono" style="color: var(--pine-deep)">￥{{ money(giftCost.netCost) }}</b>
            </div>
            <div class="small muted">
              赠课 {{ giftCost.originalLessons || 0 }} 课时 · 已撤销 {{ giftCost.revokedLessons || 0 }} 课时 ·
              净 {{ giftCost.netLessons || 0 }} 课时
            </div>
          </div>
        </div>
      </div>
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">校区对比</b>
          <span class="spacer"></span>
          <span class="small muted">{{ range.from }} 至 {{ range.to }}</span>
          <button v-action="'report.export'" class="btn btn-sm" :disabled="exporting" @click="exportCsv('campus')">
            {{ exporting ? '导出中…' : '导出' }}
          </button>
        </div>
        <div v-if="campuses.length" class="table-wrap" style="margin-top: 8px">
          <table class="table">
            <thead>
              <tr><th>校区</th><th>在读学员</th><th>新线索</th><th>试听</th><th>订单</th><th>实收</th><th>续费率</th><th>出勤率</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in campuses" :key="row.campusId">
                <td class="name">{{ row.campusName }}</td>
                <td class="mono">{{ row.students }}</td>
                <td class="mono">{{ row.newLeads }}</td>
                <td class="mono">{{ row.trials }}</td>
                <td class="mono">{{ row.orderCount }}</td>
                <td class="mono">￥{{ money(row.received) }}</td>
                <td class="mono">{{ row.renewalRate }}%<span class="small muted"> · {{ row.renewalDone }}/{{ row.renewalTotal }}</span></td>
                <td class="mono">{{ row.attendanceRate }}%</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">还没有校区数据</div>
      </div>
    </template>

    <template v-if="tab === 'channel'">
      <div class="grid grid-4" style="margin-bottom: 14px">
        <div class="metric">
          <div class="m-label">投放渠道</div>
          <div class="m-value">{{ channelSummary.channelCount || 0 }}<small>个</small></div>
        </div>
        <div class="metric">
          <div class="m-label">投入成本</div>
          <div class="m-value">￥{{ money(channelSummary.totalCost) }}</div>
          <div class="m-hint muted">按渠道里登记的成本累计</div>
        </div>
        <div class="metric">
          <div class="m-label">回收营收</div>
          <div class="m-value">￥{{ money(channelSummary.totalRevenue) }}</div>
        </div>
        <div class="metric accent">
          <div class="m-label">整体 ROI</div>
          <div class="m-value">{{ channelSummary.roi == null ? '—' : channelSummary.roi }}<small>倍</small></div>
          <div class="m-hint muted">净收益 ￥{{ money(channelSummary.netGain) }}</div>
        </div>
      </div>
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">渠道投入产出</b>
          <span class="spacer"></span>
          <span class="small muted">成本为空时 ROI 显示 —，到渠道活码里补成本即可</span>
          <button v-action="'report.export'" class="btn btn-sm" :disabled="exporting" @click="exportCsv('channel')">
            {{ exporting ? '导出中…' : '导出' }}
          </button>
        </div>
        <div v-if="channelRows.length" class="table-wrap" style="margin-top: 8px">
          <table class="table">
            <thead>
              <tr><th>渠道</th><th>成本</th><th>线索</th><th>签约</th><th>签约率</th><th>学员</th><th>营收</th><th>ROI</th><th>净收益</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in channelRows" :key="row.channelId">
                <td class="name">{{ row.name }}<span class="small muted mono"> · {{ row.code }}</span></td>
                <td class="mono">￥{{ money(row.cost) }}</td>
                <td class="mono">{{ row.leads }}</td>
                <td class="mono">{{ row.signed }}</td>
                <td class="mono">{{ row.signedRate }}%</td>
                <td class="mono">{{ row.students }}</td>
                <td class="mono">￥{{ money(row.revenue) }}</td>
                <td class="mono">{{ row.roi == null ? '—' : row.roi }}</td>
                <td class="mono" :style="{ color: Number(row.netGain) < 0 ? 'var(--cinnabar)' : 'var(--jade)' }">
                  ￥{{ money(row.netGain) }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">还没有渠道数据，先到「渠道活码」建渠道</div>
      </div>
    </template>

    <template v-if="tab === 'touch'">
      <div class="grid grid-4" style="margin-bottom: 14px">
        <div class="metric">
          <div class="m-label">扫码次数</div>
          <div class="m-value">{{ touchSummary.totalScans || 0 }}<small>次</small></div>
          <div class="m-hint muted">区间内渠道活码被打开次数</div>
        </div>
        <div class="metric">
          <div class="m-label">去重触达</div>
          <div class="m-value">{{ touchSummary.totalUnique || 0 }}<small>人</small></div>
          <div class="m-hint muted">按访客 IP 去重</div>
        </div>
        <div class="metric">
          <div class="m-label">新线索</div>
          <div class="m-value">{{ touchSummary.totalLeads || 0 }}<small>条</small></div>
          <div class="m-hint muted">留资率 {{ touchSummary.leadRate || 0 }}%</div>
        </div>
        <div class="metric accent">
          <div class="m-label">成交</div>
          <div class="m-value">{{ touchSummary.totalSigned || 0 }}<small>单</small></div>
          <div class="m-hint muted">线索签约率 {{ touchSummary.signedRate || 0 }}%</div>
        </div>
      </div>
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">渠道触点漏斗</b>
          <span class="spacer"></span>
          <span class="small muted">扫码 → 去重触达 → 新线索 → 成交</span>
          <button v-action="'report.export'" class="btn btn-sm" :disabled="exporting" @click="exportCsv('channel-touch')">
            {{ exporting ? '导出中…' : '导出' }}
          </button>
        </div>
        <div v-if="touchRows.length" class="table-wrap" style="margin-top: 8px">
          <table class="table">
            <thead>
              <tr><th>渠道</th><th>状态</th><th>扫码</th><th>去重触达</th><th>新线索</th><th>留资率</th><th>成交</th><th>签约率</th><th>累计学员</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in touchRows" :key="row.channelId">
                <td class="name">{{ row.name }}<span class="small muted mono"> · {{ row.code }}</span></td>
                <td class="small">{{ row.status === 'ACTIVE' ? '投放中' : '已停用' }}</td>
                <td class="mono">{{ row.scans }}</td>
                <td class="mono">{{ row.uniqueTouches }}</td>
                <td class="mono">{{ row.leads }}</td>
                <td class="mono">{{ row.leadsRate }}%</td>
                <td class="mono">{{ row.signed }}</td>
                <td class="mono">{{ row.signedRate }}%</td>
                <td class="mono">{{ row.students }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">这个区间还没有扫码数据，先到「渠道活码」投放二维码物料</div>
      </div>
    </template>

    <template v-if="tab === 'teacher'">
      <div class="grid grid-3" style="margin-bottom: 14px">
        <div class="metric">
          <div class="m-label">有排课的老师</div>
          <div class="m-value">{{ teacherSummary.teacherCount || 0 }}<small>位</small></div>
        </div>
        <div class="metric">
          <div class="m-label">已结束课次</div>
          <div class="m-value">{{ teacherSummary.finishedLessons || 0 }}<small>节</small></div>
        </div>
        <div class="metric accent">
          <div class="m-label">人均课次</div>
          <div class="m-value">{{ teacherSummary.avgLessons || 0 }}<small>节</small></div>
        </div>
      </div>
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">教师绩效</b>
          <span class="spacer"></span>
          <span class="small muted">{{ range.from }} 至 {{ range.to }}</span>
          <button v-action="'report.export'" class="btn btn-sm" :disabled="exporting" @click="exportCsv('teacher')">
            {{ exporting ? '导出中…' : '导出' }}
          </button>
        </div>
        <div v-if="teacherRows.length" class="table-wrap" style="margin-top: 8px">
          <table class="table">
            <thead>
              <tr><th>老师</th><th>班级</th><th>学员</th><th>已结束</th><th>排课</th><th>课时</th><th>出勤率</th><th>打卡均分</th><th>反馈</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in teacherRows" :key="row.teacherId">
                <td class="name">{{ row.teacherName }}</td>
                <td class="mono">{{ row.classes }}</td>
                <td class="mono">{{ row.students }}</td>
                <td class="mono">{{ row.finishedLessons }}</td>
                <td class="mono">{{ row.plannedLessons }}</td>
                <td class="mono">{{ row.hours }}</td>
                <td class="mono">{{ row.attendanceRate }}%</td>
                <td class="mono">{{ row.checkinCount ? row.avgCheckinScore : '—' }}</td>
                <td class="mono">{{ row.feedbackCount }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">这个区间还没有老师的排课数据</div>
      </div>
    </template>

    <template v-if="tab === 'fill'">
      <div class="grid grid-4" style="margin-bottom: 14px">
        <div class="metric">
          <div class="m-label">班级数</div>
          <div class="m-value">{{ fillSummary.classCount || 0 }}<small>个</small></div>
        </div>
        <div class="metric">
          <div class="m-label">在读 / 容量</div>
          <div class="m-value">{{ fillSummary.totalStudents || 0 }}<small>/ {{ fillSummary.totalCapacity || 0 }}</small></div>
        </div>
        <div class="metric accent">
          <div class="m-label">平均满班率</div>
          <div class="m-value">{{ fillSummary.avgFillRate || 0 }}<small>%</small></div>
        </div>
        <div class="metric">
          <div class="m-label">满班 / 低满班</div>
          <div class="m-value">{{ fillSummary.fullClasses || 0 }}<small>/ {{ fillSummary.lowClasses || 0 }}</small></div>
          <div class="m-hint muted">低满班为低于 50%</div>
        </div>
      </div>
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">班级满班率</b>
          <span class="spacer"></span>
          <span class="small muted">满班人数在班级编辑里维护，默认 12 人</span>
          <button v-action="'report.export'" class="btn btn-sm" :disabled="exporting" @click="exportCsv('class-progress')">
            {{ exporting ? '导出中…' : '导出' }}
          </button>
        </div>
        <div v-if="fillRows.length" class="table-wrap" style="margin-top: 8px">
          <table class="table">
            <thead><tr><th>班级</th><th>校区</th><th>老师</th><th>满班人数</th><th>在读</th><th>满班率</th></tr></thead>
            <tbody>
              <tr v-for="row in fillRows" :key="row.classId">
                <td class="name">{{ row.name }}<span class="small muted"> · {{ row.courseName || '未绑定课程' }}</span></td>
                <td>{{ row.campusName }}</td>
                <td>{{ row.teacherName || '—' }}</td>
                <td class="mono">{{ row.capacity }}</td>
                <td class="mono">{{ row.students }}</td>
                <td>
                  <span class="tag" :class="row.status === 'FULL' ? 'tag-jade' : row.status === 'LOW' ? 'tag-amber' : 'tag-plain'">
                    {{ row.fillRate }}%
                  </span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">还没有班级数据</div>
      </div>
    </template>

    <template v-if="tab === 'pdf'">
      <div class="row report-toolbar">
        <span class="small muted">
          {{ range.from }} 至 {{ range.to }} · 统一版式：指标卡 + 表格 + 口径说明，内嵌思源黑体
          <template v-if="!canViewAll"> · 仅本校区，手机号脱敏</template>
        </span>
        <span class="spacer"></span>
        <button class="btn btn-sm" :disabled="pdfLoading" @click="loadPdfTasks">刷新下载中心</button>
      </div>
      <div class="grid grid-3" style="margin-bottom: 14px">
        <div v-for="item in pdfReports" :key="item.code" class="card pad-sm">
          <div class="row">
            <b class="card-title">{{ item.name }}</b>
            <span class="spacer"></span>
            <span class="tag tag-plain">{{ item.landscape ? 'A4 横向' : 'A4 纵向' }}</span>
          </div>
          <div class="small muted" style="margin: 6px 0 10px; min-height: 34px">{{ item.desc }}</div>
          <div class="row" style="gap: 8px">
            <button
              v-action="'report.export'"
              class="btn btn-sm btn-primary"
              :disabled="!!pdfBusy[item.code]"
              @click="exportPdf(item)"
            >
              {{ pdfBusy[item.code] ? '生成中…' : '导出 PDF' }}
            </button>
            <select v-if="item.code === 'revenue'" v-model="pdfGranularity" class="input" style="width: 96px">
              <option value="day">按日</option>
              <option value="week">按周</option>
              <option value="month">按月</option>
            </select>
          </div>
        </div>
      </div>
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">下载中心</b>
          <span class="spacer"></span>
          <span class="small muted">超过 2000 行走后台生成；文件保留 7 天，过期自动清理</span>
        </div>
        <div v-if="pdfTasks.length" class="table-wrap" style="margin-top: 8px">
          <table class="table">
            <thead>
              <tr><th>报表</th><th>区间</th><th>校区</th><th>状态</th><th>行数</th><th>大小</th><th>生成时间</th><th>过期时间</th><th></th></tr>
            </thead>
            <tbody>
              <tr v-for="task in pdfTasks" :key="task.taskId">
                <td class="name">{{ task.reportName }}</td>
                <td class="mono small">{{ task.from }} ~ {{ task.to }}</td>
                <td class="small">{{ task.campusName || '全部校区' }}</td>
                <td>
                  <span class="tag" :class="task.status === 'SUCCESS' ? 'tag-jade' : task.status === 'FAILED' ? 'tag-cinnabar' : 'tag-amber'">
                    {{ task.statusLabel }}
                  </span>
                </td>
                <td class="mono">{{ task.rowCount }}</td>
                <td class="mono">{{ sizeText(task.fileSize) }}</td>
                <td class="small muted">{{ task.createdAt }}</td>
                <td class="small muted">{{ task.expireAt || '—' }}</td>
                <td>
                  <button
                    v-if="task.status === 'SUCCESS'"
                    class="btn btn-sm btn-ghost"
                    @click="downloadPdf(task)"
                  >下载</button>
                  <span v-else-if="task.status === 'FAILED'" class="small" style="color: var(--cinnabar)">
                    {{ task.errorMessage || '生成失败' }}
                  </span>
                  <span v-else class="small muted">生成中 {{ task.progress }}%</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">还没有导出记录，选一张报表点「导出 PDF」</div>
      </div>
    </template>

    </template>

    <Drawer :open="teacherOpen" :title="(schedule?.teacherName || '') + ' · 课表'" width="560px" @close="teacherOpen = false">
      <div v-if="schedule" class="stack">
        <div class="info-line">
          共 {{ schedule.total }} 节课，已结束 {{ schedule.finished }} 节
        </div>
        <div v-if="!schedule.days.length" class="empty">这个时间段没有排课</div>
        <div v-for="day in schedule.days" :key="day.date" class="day-block">
          <div class="row">
            <span class="day-chip">{{ day.date }}</span>
            <span class="small muted">{{ day.lessons.length }} 节</span>
          </div>
          <div v-for="l in day.lessons" :key="l.id" class="lesson-line">
            <b class="mono">{{ l.startTime }}-{{ l.endTime }}</b>
            <span class="small">{{ l.className }}</span>
            <span class="small muted">{{ l.unitName || l.courseName || '' }}</span>
            <span class="spacer"></span>
            <span class="tag" :class="lessonTone(l.status)">
              {{ lessonStatusLabel(l.status) }}
            </span>
          </div>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'

const lessonStatusLabel = (s) => ({
  PLANNED: '待上课', ONGOING: '进行中', PENDING_ROLLCALL: '待点名',
  MISSED: '已结束未点名', PENDING_FINISH: '已点名待结课', FINISHED: '已结束', CANCELED: '已取消'
}[s] || '待上课')
const lessonTone = (s) => (s === 'MISSED' ? 'tag-cinnabar'
  : s === 'ONGOING' || s === 'PENDING_ROLLCALL' || s === 'PENDING_FINISH' ? 'tag-amber'
    : s === 'FINISHED' || s === 'CANCELED' ? 'tag-plain' : 'tag-jade')
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import { exportReportCsv, exportReportPdf, listReportExportTasks, downloadReportExportFile } from '../../api/reportExport'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const toast = ref('')
// 数据范围三档：没有「跨校区看数」时页面、PDF、CSV 都只含本校区，手机号脱敏
const auth = useAuthStore()
const canViewAll = computed(() => (auth.user?.actions || []).includes('report.viewAll'))
const loading = ref(false)
const range = reactive({
  from: new Date().toISOString().slice(0, 8) + '01',
  to: new Date().toISOString().slice(0, 10)
})
const revenue = ref({})
const teaching = ref({})
const renewal = ref({})
const assessment = ref({})
const teacherRank = ref([])
const warnings = ref([])

const tab = ref('overview')
const campusSummary = ref({})
const campuses = ref([])
const channelSummary = ref({})
const channelRows = ref([])
const touchSummary = ref({})
const touchRows = ref([])
const teacherSummary = ref({})
const teacherRows = ref([])
const fillSummary = ref({})
const fillRows = ref([])
// 赠课成本：原赠成本 / 已撤销 / 净赠成本，按台账标准价 × 课时统计
const giftCost = ref({})

const teacherOpen = ref(false)
const schedule = ref(null)

const money = (value) => Number(value || 0).toFixed(2)
const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

// 接口 403 时区分为「无权限」，不能显示成「没有数据」
const permissionDenied = ref(false)
const isDeniedMessage = (message) => /无权限|无权|没有「|操作权限|仅校长/.test(message || '')

const loadOverview = async () => {
  // 测评完成率单独取：机构没开通课后测评时接口会 403，不能影响教务报表其他指标
  const [data, assessmentData, giftData] = await Promise.all([
    api.academicReport({ from: range.from, to: range.to }),
    api.assessmentStats().catch(() => null),
    api.giftCost({ from: range.from, to: range.to })
  ])
  revenue.value = data.revenue || {}
  teaching.value = data.teaching || {}
  renewal.value = data.renewal || {}
  teacherRank.value = data.teacherRank || []
  warnings.value = data.warnings || []
  assessment.value = assessmentData ? assessmentData : { unavailable: true }
  giftCost.value = giftData || {}
}

const loadCampus = async () => {
  // 校区对比与教务概览同口径：调整期退费单列，赠课成本同样按区间统计
  const [data, giftData] = await Promise.all([
    api.campusCompare({ from: range.from, to: range.to }),
    api.giftCost({ from: range.from, to: range.to })
  ])
  campusSummary.value = data.summary || {}
  campuses.value = data.items || []
  giftCost.value = giftData || {}
}

// 校区汇总里的 received 已扣过调整，本期业务 = 合计 − 调整（调整是负数）
const campusBusinessReceived = computed(() => {
  const total = Number(campusSummary.value.received || 0)
  const adjustment = Number(campusSummary.value.adjustmentTotal || 0)
  return (total - adjustment).toFixed(2)
})

const loadChannel = async () => {
  const data = await api.channelRoi({ from: range.from, to: range.to })
  channelSummary.value = data.summary || {}
  channelRows.value = data.items || []
}

const loadTouch = async () => {
  const data = await api.channelTouch({ from: range.from, to: range.to })
  touchSummary.value = data.summary || {}
  touchRows.value = data.items || []
}

const loadTeacherPerf = async () => {
  const data = await api.teacherPerformance({ from: range.from, to: range.to })
  teacherSummary.value = data.summary || {}
  teacherRows.value = data.items || []
}

const loadFill = async () => {
  const data = await api.fillRate()
  fillSummary.value = data.summary || {}
  fillRows.value = data.items || []
}

const loaders = {
  overview: loadOverview,
  campus: loadCampus,
  channel: loadChannel,
  touch: loadTouch,
  teacher: loadTeacherPerf,
  fill: loadFill,
  pdf: loadPdfTasks
}

const switchTab = (next) => {
  tab.value = next
  load()
}

const load = async () => {
  loading.value = true
  try {
    const runner = loaders[tab.value] || loadOverview
    await runner()
    permissionDenied.value = false
  } catch (e) {
    permissionDenied.value = isDeniedMessage(e.message)
    notify(e.message)
  } finally {
    loading.value = false
  }
}

const openTeacher = async (teacher) => {
  try {
    schedule.value = await api.teacherSchedule({
      teacherId: teacher.teacherId, from: range.from, to: range.to
    })
    teacherOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

onMounted(load)

// ===== 报表导出：带上当前筛选的时间区间与校区，后端按同口径生成 CSV =====
const exporting = ref(false)
const exportCsv = async (type) => {
  exporting.value = true
  try {
    await exportReportCsv({
      type,
      from: range.from,
      to: range.to,
      campusId: localStorage.getItem('qm_campus_id') || ''
    })
    notify('报表已导出，请到下载目录查看 CSV 文件')
  } catch (e) {
    notify(e.message)
  } finally {
    exporting.value = false
  }
}

// ===== 报表 PDF（规格第五节）：7 张报表统一版式，下载中心保留 7 天 =====
const pdfReports = [
  { code: 'dashboard', name: '经营看板', landscape: false, desc: '毛实收 / 退费 / 净营收 / 订单数 / 课消率 / 在读人数' },
  { code: 'revenue', name: '营收报表', landscape: false, desc: '按日 / 周 / 月汇总，调整期退费单列' },
  { code: 'consumption', name: '课消报表', landscape: true, desc: '按班级 / 老师 / 学员统计课次、出勤与消课课时' },
  { code: 'funnel', name: '招生漏斗', landscape: false, desc: '线索 → 试听 → 到店 → 成交，按渠道拆分' },
  { code: 'payroll', name: '教师课酬', landscape: true, desc: '按老师 / 课型 / 月份，含 VOID 与补发冲正' },
  { code: 'refunds', name: '退费台账', landscape: true, desc: '含调整期标记、审批人；手机号默认脱敏' },
  { code: 'gifts', name: '赠课台账', landscape: true, desc: '原赠 / 已撤销 / 净成本，含历史补发口径说明' }
]
const pdfGranularity = ref('day')
const pdfBusy = reactive({})
const pdfTasks = ref([])
const pdfLoading = ref(false)
let pdfTimer = null

const sizeText = (bytes) => {
  const value = Number(bytes || 0)
  if (!value) return '—'
  if (value < 1024) return `${value} B`
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KB`
  return `${(value / 1024 / 1024).toFixed(1)} MB`
}

// 有任务在排队/生成时每 3 秒刷新一次，完成后自动停表
const schedulePdfPolling = () => {
  if (pdfTimer) return
  pdfTimer = setInterval(async () => {
    const active = pdfTasks.value.some((t) => t.status === 'PENDING' || t.status === 'RUNNING')
    if (!active) {
      clearInterval(pdfTimer)
      pdfTimer = null
      return
    }
    await loadPdfTasks().catch(() => {})
  }, 3000)
}

async function loadPdfTasks() {
  pdfLoading.value = true
  try {
    pdfTasks.value = await listReportExportTasks('1')
    if (pdfTasks.value.some((t) => t.status === 'PENDING' || t.status === 'RUNNING')) {
      schedulePdfPolling()
    }
  } finally {
    pdfLoading.value = false
  }
}

const exportPdf = async (item) => {
  if (pdfBusy[item.code]) return
  pdfBusy[item.code] = true
  try {
    const result = await exportReportPdf({
      code: item.code,
      from: range.from,
      to: range.to,
      campusId: localStorage.getItem('qm_campus_id') || '',
      filters: item.code === 'revenue' ? { granularity: pdfGranularity.value } : {}
    })
    if (result.async) {
      notify(`数据量较大（${result.rowCount} 行），已加入下载中心`)
      await loadPdfTasks()
      schedulePdfPolling()
    } else {
      notify('PDF 已生成并开始下载')
      await loadPdfTasks()
    }
  } catch (e) {
    notify(e.message)
  } finally {
    pdfBusy[item.code] = false
  }
}

const downloadPdf = async (task) => {
  try {
    await downloadReportExportFile(task.taskId, task.fileName)
  } catch (e) {
    notify(e.message)
    await loadPdfTasks()
  }
}


const tvMode = ref(false)
let tvTimer = null
let tvScrollY = 0

const enterTv = async () => {
  tvMode.value = true
  // 页面滚动位置在退出全屏后恢复，避免投屏结束找不到原来的位置
  tvScrollY = window.scrollY
  document.body.classList.add('qm-tv-mode')
  tvTimer = setInterval(() => load(), 30000)
  try {
    await document.documentElement.requestFullscreen?.()
  } catch (e) {
    // 浏览器不允许自动全屏（如非用户手势触发）时，只放大字号与自动刷新
  }
}

const exitTv = () => {
  tvMode.value = false
  document.body.classList.remove('qm-tv-mode')
  if (tvTimer) {
    clearInterval(tvTimer)
    tvTimer = null
  }
  if (document.fullscreenElement && document.exitFullscreen) {
    document.exitFullscreen().catch(() => {})
  }
  window.scrollTo({ top: tvScrollY })
}

const toggleTv = () => (tvMode.value ? exitTv() : enterTv())

// 全屏被 Esc / F11 关掉时同步退出投屏模式
const onFullscreenChange = () => {
  if (!document.fullscreenElement && tvMode.value) exitTv()
}

const onKeydown = (event) => {
  if (event.key === 'Escape' && tvMode.value) exitTv()
}

onMounted(() => {
  document.addEventListener('fullscreenchange', onFullscreenChange)
  window.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => {
  exitTv()
  if (pdfTimer) {
    clearInterval(pdfTimer)
    pdfTimer = null
  }
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  window.removeEventListener('keydown', onKeydown)
})

</script>

<style scoped>
/* 概览第二行有 5 个指标（含测评完成率）：宽屏一行 5 列，窄屏回落两列，避免最后一个指标单独占一行 */
.metric-row-5 { grid-template-columns: repeat(5, minmax(0, 1fr)); }
@media (max-width: 1180px) {
  .metric-row-5 { grid-template-columns: repeat(3, minmax(0, 1fr)); }
}
@media (max-width: 860px) {
  .metric-row-5 { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
.day-block { border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: var(--card); }
.day-chip { font-size: 12px; font-weight: 600; color: var(--pine-deep); background: var(--jade-soft); border-radius: var(--r-sm); padding: 2px 8px; }
.lesson-line { display: flex; align-items: center; gap: 8px; padding: 6px 0; border-bottom: 1px dashed var(--line); }
.lesson-line:last-child { border-bottom: none; }
.warn-list { margin-top: 8px; display: flex; flex-direction: column; gap: 6px; max-height: 320px; overflow-y: auto; }
.warn-row { display: flex; align-items: center; gap: 8px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 7px 10px; }
.warn-row .meta { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 1px; }
@media (max-width: 860px) {
  .lesson-line { flex-wrap: wrap; align-items: flex-start; }
  .warn-row { flex-wrap: wrap; }
}
.report-toolbar { margin-bottom: 10px; flex-wrap: wrap; }
/* 投屏模式：放大字号，方便远距离看数 */
.tv-bar { display: flex; align-items: center; gap: 10px; border: 1px solid var(--info-border); background: #FDF9F0; color: var(--amber); border-radius: var(--r-sm); padding: 8px 12px; margin-bottom: 12px; }
.tv-mode { font-size: 17px; }
.tv-mode .page-title { font-size: 27px; }
.tv-mode .card-title { font-size: 17px; }
.tv-mode .m-label { font-size: 13.5px; }
.tv-mode .m-value { font-size: 34px; }
.tv-mode .table { font-size: 14.5px; }
</style>

<style>
/* 投屏模式：隐藏左侧导航与顶部工具栏，把整屏留给报表；Esc 或「退出投屏」后自动恢复 */
body.qm-tv-mode .side { display: none !important; }
body.qm-tv-mode .top { display: none !important; }
body.qm-tv-mode .main { min-height: 100vh; }
</style>
