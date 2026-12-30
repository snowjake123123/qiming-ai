<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">收费与课时</div>
        <div class="page-sub">开单收款 → 欠费跟进 → 退费退课，课时余额与消课流水全程可查</div>
      </div>
      <div class="page-actions">
        <input v-model="range.from" type="date" class="input" style="width: 148px" />
        <span class="small muted">至</span>
        <input v-model="range.to" type="date" class="input" style="width: 148px" />
        <button class="btn btn-sm" :disabled="refreshing" :aria-busy="refreshing" @click="refresh">
          {{ refreshing ? '查询中…' : '查询' }}
        </button>
        <button v-if="canCreateOrder" class="btn btn-sm btn-primary" @click="openCreateOrder"><Icon name="plus" :size="14" /> 开收费单</button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="收费模块" />

    <div v-if="canCreateOrder" class="grid grid-4" style="margin-bottom: 14px">
      <!-- 加载中先给骨架，避免 0 元 + 空表被误读为真实数据 -->
      <template v-if="loading && !orders.length">
        <div v-for="n in 4" :key="'sk-' + n" class="metric">
          <div class="skeleton" style="width: 56%; height: 12px"></div>
          <div class="skeleton" style="width: 46%; height: 26px; margin-top: 10px"></div>
          <div class="skeleton" style="width: 72%; height: 11px; margin-top: 10px"></div>
        </div>
      </template>
      <template v-else>
        <div class="metric">
          <div class="m-label">应收合计</div>
          <div class="m-value">￥{{ money(summary.receivable) }}</div>
          <div class="m-hint muted">
            原价 ￥{{ money(summary.grossAmount) }} · 优惠 ￥{{ money(summary.discount) }} · {{ summary.count || 0 }} 张单
          </div>
        </div>
        <div class="metric">
          <div class="m-label">实收合计</div>
          <div class="m-value">￥{{ money(summary.received) }}</div>
          <div class="m-hint" style="color: var(--jade)">已到账</div>
        </div>
        <div class="metric">
          <div class="m-label">欠费</div>
          <div class="m-value">￥{{ money(summary.unpaid) }}</div>
          <div class="m-hint">待跟进催收</div>
        </div>
        <div class="metric">
          <div class="m-label">退费</div>
          <div class="m-value">￥{{ money(summary.refunded) }}<small>元</small></div>
          <div class="m-hint muted">已办理退费，需关注时用标签提示</div>
        </div>
      </template>
    </div>

    <div class="seg" style="margin-bottom: 12px">
      <button :class="{ on: tab === 'orders' }" @click="tab = 'orders'">收费订单 ({{ orders.length }})</button>
      <button :class="{ on: tab === 'hours' }" @click="switchHours">课时账户</button>
      <button v-if="canViewRefunds" :class="{ on: tab === 'refunds' }" @click="switchRefunds">退费台账 ({{ refunds.length }})</button>
    </div>

    <div v-if="tab === 'orders'" class="card pad-sm">
      <div class="row">
        <b class="card-title">收费订单</b>
        <div class="chip-tabs" style="margin-left: 6px">
          <button v-for="s in statusOptions" :key="s.value" :class="{ on: status === s.value }"
                  @click="status = s.value; resetPage(); loadOrders()">
            {{ s.label }}
          </button>
          <button v-if="canCreateOrder" :class="{ on: enrollOnly }" @click="enrollOnly = !enrollOnly; resetPage()">
            报名单待补录 ({{ enrollPending.length }})
          </button>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-sm" v-action="'order.export'" @click="exportOrdersCsv">导出 CSV</button>
        <span class="small muted">共 {{ displayOrders.length }} 单</span>
      </div>

      <div v-if="loadError" class="error-panel" role="alert" style="margin-top: 10px">
        <b>订单加载失败</b>
        <span>{{ loadError }}</span>
        <span class="spacer"></span>
        <button class="btn btn-sm" @click="refresh">重试</button>
      </div>

      <div v-if="loading && !orders.length" class="card pad-sm" style="margin-top: 10px" aria-busy="true" aria-label="订单加载中">
        <div v-for="n in 6" :key="'sk-row-' + n" class="skeleton skeleton-row"></div>
      </div>

      <div v-if="displayOrders.length" class="table-wrap table-scroll" style="margin-top: 10px">
        <table class="table">
          <thead>
            <tr>
              <th>单号</th><th>学员</th><th>类型</th><th>课时</th>
              <th v-if="canCreateOrder">应收</th><th v-if="canCreateOrder">优惠</th>
              <th v-if="canCreateOrder">实收</th><th v-if="canCreateOrder">欠费</th>
              <th>状态</th><th>备注</th><th>开单时间</th><th class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="o in pagedOrders" :key="o.id">
              <td class="mono small">{{ o.orderNo }}</td>
              <td>
                <div class="row" style="gap: 6px">
                  <span class="avatar sm" :style="{ background: o.avatarColor || 'var(--pine)' }">{{ o.studentName?.slice(0, 1) }}</span>
                  <span class="name">{{ o.studentName }}</span>
                </div>
              </td>
              <td><span class="tag tag-plain">{{ typeLabel(o.type) }}</span></td>
              <td class="mono">{{ o.lessons || '-' }}</td>
              <td v-if="canCreateOrder" class="mono">￥{{ money(o.netAmount) }}</td>
              <td v-if="canCreateOrder" class="mono">
                <span v-if="Number(o.discount) > 0" style="color: var(--cinnabar)">-￥{{ money(o.discount) }}</span>
                <span v-else class="muted">—</span>
                <div v-if="o.promotionName" class="small muted" style="max-width: 150px">{{ o.promotionName }}</div>
                <div v-if="o.giftDesc" class="small muted">赠：{{ o.giftDesc }}</div>
              </td>
              <td v-if="canCreateOrder" class="mono">￥{{ money(o.received != null ? o.received : o.paid) }}
                <div v-if="Number(o.refunded) > 0" class="small" style="color: var(--cinnabar)">
                  已退 ￥{{ money(o.refunded) }}
                </div>
              </td>
              <td v-if="canCreateOrder" class="mono" :style="{ color: Number(o.unpaid) > 0 ? 'var(--cinnabar)' : 'inherit' }">￥{{ money(o.unpaid) }}</td>
              <td>
                <span class="tag" :class="statusTone(o.status)">{{ statusLabel(o.status) }}</span>
                <span v-if="revokeMap[o.id]" class="tag"
                      :class="revokeMap[o.id].status === 'PENDING' ? 'tag-amber' : (revokeMap[o.id].status === 'APPROVED' ? 'tag-cinnabar' : 'tag-plain')">
                  {{ revokeBadge(revokeMap[o.id]) }}
                </span>
              </td>
              <td class="small muted" style="max-width: 190px">{{ o.remark || '-' }}</td>
              <td class="small muted">{{ (o.createdAt || '').slice(0, 10) }}</td>
              <td class="col-actions">
                <div class="row" style="gap: 4px">
                  <button class="btn btn-sm btn-ghost" @click="openDetail(o)">详情</button>
                  <button v-if="canCreateOrder && !['CANCELLED', 'REFUNDED'].includes(o.status) && (o.status === 'UNPAID' || o.status === 'PENDING_PRICING')"
                          class="btn btn-sm btn-ghost" @click="openEdit(o)">补录</button>
                  <button v-if="canCreateOrder && o.status === 'PENDING_PRICING'"
                          class="btn btn-sm btn-ghost" @click="applyGift(o)">转赠课</button>
                  <button v-if="canCreateOrder && o.status === 'PENDING_PRICING'"
                          class="btn btn-sm btn-ghost" @click="waiveOrder(o)">减免</button>
                  <button v-if="canCreateOrder && o.status === 'PENDING_GIFT'" class="btn btn-sm" @click="reviewGift(o, true)">通过赠课</button>
                  <button v-if="canCreateOrder && o.status === 'PENDING_GIFT'" class="btn btn-sm btn-ghost" @click="reviewGift(o, false)">驳回</button>
                  <button v-if="canCreateOrder && ['UNPAID', 'PARTIAL'].includes(o.status)" class="btn btn-sm" @click="openPay(o)">收款</button>
                  <button v-if="canCreateOrder && o.status === 'UNPAID' && Number(o.paid) === 0"
                          class="btn btn-sm btn-ghost" @click="cancelEnroll(o)">取消报名</button>
                  <button v-if="canRefundApply && !['REFUNDED', 'CANCELLED'].includes(o.status)" class="btn btn-sm btn-ghost" @click="openRefund(o)">退费</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-if="displayOrders.length" class="pager">
        <span class="pager-info">共 {{ displayOrders.length }} 单 · 第 {{ page }} / {{ totalPages }} 页</span>
        <span class="spacer"></span>
        <select v-model.number="pageSize" class="select" style="width: 96px" aria-label="每页条数" @change="resetPage">
          <option :value="20">20 条/页</option>
          <option :value="50">50 条/页</option>
        </select>
        <button class="btn btn-sm" :disabled="page <= 1" @click="page--">上一页</button>
        <button class="btn btn-sm" :disabled="page >= totalPages" @click="page++">下一页</button>
      </div>
      <div v-else-if="!loading && !loadError" class="empty">
        <b>还没有收费订单</b>
        当前筛选条件下没有订单，点下方按钮开第一张收费单
        <div class="empty-actions">
          <button v-if="canCreateOrder" class="btn btn-sm btn-primary" @click="openCreateOrder">
            <Icon name="plus" :size="14" /> 开收费单
          </button>
          <button class="btn btn-sm" @click="restoreRange">恢复本月筛选</button>
        </div>
      </div>
    </div>

    <div v-else-if="tab === 'refunds'" class="stack">
      <div class="grid grid-4">
        <div class="metric">
          <div class="m-label">已退金额</div>
          <div class="m-value">￥{{ money(refundSummary.doneAmount) }}</div>
          <div class="m-hint muted">{{ refundSummary.doneCount || 0 }} 笔已退款</div>
          <div v-if="refundSummary.pendingBackfillCount" class="m-hint" style="color: var(--cinnabar)">
            待回填 ￥{{ money(refundSummary.pendingBackfillAmount) }}（{{ refundSummary.pendingBackfillCount }} 笔），回填前不可日结
          </div>
        </div>
        <div class="metric">
          <div class="m-label">待审批</div>
          <div class="m-value">￥{{ money(refundSummary.pendingAmount) }}</div>
          <div class="m-hint">提交后需校长审批</div>
        </div>
        <div class="metric">
          <div class="m-label">申请单数</div>
          <div class="m-value">{{ refundSummary.count || 0 }}<small>笔</small></div>
          <div class="m-hint">{{ range.from }} 至 {{ range.to }}</div>
        </div>
        <div class="metric accent">
          <div class="m-label">退款方式</div>
          <div class="m-hint" style="margin-top: 6px">
            <div v-for="(v, k) in refundSummary.byMethod || {}" :key="k" class="row" style="justify-content: space-between">
              <span class="small">{{ methodLabel(k) }}</span>
              <b class="mono small">￥{{ money(v) }}</b>
            </div>
            <span v-if="!Object.keys(refundSummary.byMethod || {}).length" class="small muted">暂无</span>
          </div>
        </div>
      </div>

      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">退费台账</b>
          <div class="chip-tabs" style="margin-left: 6px">
            <button v-for="s in refundStatusOptions" :key="s.value" :class="{ on: refundStatus === s.value }"
                    @click="refundStatus = s.value; loadRefunds()">
              {{ s.label }}
            </button>
          </div>
          <span class="spacer"></span>
          <span class="small muted">审批通过后自动扣课时并作废订单</span>
        </div>
        <div v-if="refunds.length" class="table-wrap table-scroll" style="margin-top: 10px">
          <table class="table">
            <thead>
              <tr>
                <th>申请时间</th><th>学员</th><th>单号</th><th>申请金额</th><th>审批金额</th><th>扣回课时</th>
                <th>状态</th><th>退款方式</th><th>流水号</th><th>申请人 / 审批人</th><th class="col-actions">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in refunds" :key="r.id">
                <td class="small muted">{{ (r.createdAt || '').replace('T', ' ').slice(0, 16) }}</td>
                <td class="small">{{ r.studentName }}</td>
                <td class="mono small">{{ r.orderNo }}</td>
                <td class="mono">￥{{ money(r.appliedAmount != null ? r.appliedAmount : r.amount) }}</td>
                <td class="mono">{{ r.status === 'DONE' ? '￥' + money(r.approvedAmount) : '-' }}</td>
                <td class="mono">{{ r.lessons || '-' }}</td>
                <td><span class="tag" :class="refundTone(r.status)">{{ refundLabel(r.status) }}</span></td>
                <td class="small">
                  {{ r.refundMethod ? methodLabel(r.refundMethod) : '-' }}
                  <span v-if="r.backfillPending" class="tag tag-cinnabar" style="margin-left: 4px">待回填</span>
                </td>
                <td class="small muted">
                  {{ r.refundNo || '-' }}
                  <a v-if="r.voucherUrl" :href="api.fileUrl(r.voucherUrl)" target="_blank" rel="noopener"
                     style="margin-left: 4px">凭证</a>
                </td>
                <td class="small muted">{{ r.applicantName || '-' }} / {{ r.reviewerName || '-' }}</td>
                <td class="col-actions">
                  <button class="btn btn-sm btn-ghost" @click="openRefundDetail(r)">详情</button>
                  <button v-if="canRefundBackfill && r.backfillPending" class="btn btn-sm" @click="backfillRefundRow(r)">回填</button>
                  <button v-if="canRefundApprove && r.status === 'PENDING'" class="btn btn-sm" @click="openReview(r)">审批</button>
                  <button v-if="canRefundApprove && ['FAILED', 'ABNORMAL', 'PROCESSING'].includes(r.status)"
                          class="btn btn-sm" :disabled="saving" @click="retryRefund(r)">
                    {{ r.status === 'PROCESSING' ? '刷新状态' : '重试退款' }}
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">
          <b>还没有退费申请</b>
          在「收费订单」里点退费会生成申请单，审批通过后进入台账
        </div>
      </div>
    </div>

    <div v-else class="hours-grid">
      <div class="card pad-sm">
        <div class="row">
          <b class="card-title">学员</b>
          <span class="spacer"></span>
          <span class="small muted">{{ students.length }} 人</span>
        </div>
        <div class="field" style="margin-top: 8px">
          <input v-model="keyword" class="input" placeholder="搜索学员 / 家长" />
        </div>
        <div class="stu-list">
          <button v-for="s in filteredStudents" :key="s.id" class="stu-item"
                  :class="{ on: activeStudentId === s.id }" @click="selectStudent(s)">
            <span class="avatar sm" :style="{ background: s.avatarColor || 'var(--pine)' }">{{ s.name?.slice(0, 1) }}</span>
            <div class="stu-meta">
              <b class="small">{{ s.name }}</b>
              <span class="small muted">{{ s.className || '未分班' }}</span>
            </div>
            <span class="tag" :class="s.remainingLessons <= 2 ? 'tag-cinnabar' : 'tag-plain'">
              余 {{ s.remainingLessons }} 课时
            </span>
          </button>
        </div>
      </div>

      <div class="stack">
        <div v-if="!hours" class="card empty">从左侧选择学员，查看课时余额与消课流水</div>
        <template v-else>
          <div class="card pad-sm">
            <div class="row">
              <b class="cls-title">{{ hours.studentName }}</b>
              <span class="tag tag-plain">{{ hours.className || '未分班' }}</span>
              <span class="spacer"></span>
              <button v-if="canCreateOrder" class="btn btn-sm" @click="openAdjust('GRANT')">赠送课时</button>
              <button v-if="canCreateOrder" class="btn btn-sm" @click="openAdjust('ADJUST')">调整课时</button>
            </div>
            <div class="grid grid-3" style="margin-top: 12px">
              <div class="mini">
                <span class="small muted">总课时</span>
                <b class="mono">{{ hours.totalLessons }}</b>
              </div>
              <div class="mini">
                <span class="small muted">已消课</span>
                <b class="mono">{{ hours.usedLessons }}</b>
              </div>
              <div class="mini">
                <span class="small muted">剩余</span>
                <b class="mono" :style="{ color: hours.remaining <= 2 ? 'var(--cinnabar)' : 'var(--pine-deep)' }">
                  {{ hours.remaining }}
                </b>
              </div>
            </div>
            <div class="small muted" style="margin-top: 8px">
              报名到期：{{ hours.enrollEndDate || '未设置' }} · 结课/请假不计消课
            </div>
          </div>

          <div class="card pad-sm">
            <div class="row">
              <b class="card-title">课包</b>
              <span class="spacer"></span>
              <button v-if="canCreateOrder" class="btn btn-sm" @click="openPackage">新建课包</button>
            </div>
            <div v-if="hours.packages?.length" class="table-wrap" style="margin-top: 8px">
              <table class="table">
                <thead>
                  <tr><th>课包</th><th>总课时</th><th>已用</th><th>剩余</th><th>有效期</th><th>状态</th></tr>
                </thead>
                <tbody>
                  <tr v-for="p in hours.packages" :key="p.id">
                    <td class="small">{{ p.name }}</td>
                    <td class="mono">{{ p.totalHours }}</td>
                    <td class="mono">{{ p.usedHours }}</td>
                    <td class="mono">{{ p.remaining }}</td>
                    <td class="small muted">{{ p.expireDate || '不限' }}</td>
                    <td>
                      <span class="tag" :class="packageTone(p.status)">
                        {{ packageLabel(p.status) }}
                      </span>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div v-else class="empty">还没有课包，开收费单或点「新建课包」后会生成</div>
          </div>

          <div class="card pad-sm">
            <div class="row">
              <b class="card-title">课时流水</b>
              <span class="spacer"></span>
              <span class="small muted">最近 200 条</span>
            </div>
            <div v-if="hours.logs.length" class="table-wrap" style="margin-top: 8px">
              <table class="table">
                <thead>
                  <tr><th>时间</th><th>类型</th><th>变动</th><th>余额</th><th>说明</th></tr>
                </thead>
                <tbody>
                  <tr v-for="l in hours.logs" :key="l.id">
                    <td class="small muted">{{ (l.createdAt || '').replace('T', ' ').slice(0, 16) }}</td>
                    <td><span class="tag" :class="l.hours > 0 ? 'tag-jade' : 'tag-plain'">{{ l.typeLabel }}</span></td>
                    <td class="mono" :style="{ color: l.hours > 0 ? 'var(--jade)' : 'var(--cinnabar)' }">
                      {{ l.hours > 0 ? '+' : '' }}{{ l.hours }}
                    </td>
                    <td class="mono">{{ l.balanceAfter }}</td>
                    <td class="small muted">{{ l.remark || '-' }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
            <div v-else class="empty">还没有课时流水，结束课程或开收费单后会自动生成</div>
          </div>
        </template>
      </div>
    </div>

    <Drawer :open="orderOpen" title="开收费单" @close="orderOpen = false">
      <div class="stack">
        <div class="field">
          <label for="order-student">学员</label>
          <!-- 30+ 学员改用可搜索 combobox：按姓名 / 家长 / 手机号过滤，必须点选后才允许提交 -->
          <input id="order-student" v-model="studentQuery" class="input" autocomplete="off"
                 placeholder="搜索姓名 / 家长 / 手机号" role="combobox" aria-controls="order-student-list"
                 :aria-expanded="studentListOpen" @focus="studentListOpen = true" @input="onStudentInput" />
          <div v-if="studentListOpen" id="order-student-list" class="combo-list" role="listbox" aria-label="学员候选">
            <button v-for="s in studentMatches" :key="s.id" class="combo-item"
                    :class="{ on: orderForm.studentId === s.id }" role="option"
                    :aria-selected="orderForm.studentId === s.id" @click="pickOrderStudent(s)">
              <b>{{ s.name }}</b>
              <span>{{ s.className || '未分班' }} · 余 {{ s.remainingLessons }} 课时<template v-if="s.parentPhone"> · {{ String(s.parentPhone).slice(-4) }}</template></span>
            </button>
            <div v-if="!studentMatches.length" class="combo-empty">没有匹配的学员</div>
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>订单类型</label>
            <select v-model="orderForm.type" class="select">
              <option value="ENROLL">报名</option>
              <option value="RENEW">续费</option>
              <option value="RETAIL">零售（教材等）</option>
            </select>
          </div>
          <div class="field">
            <label>课程</label>
            <select v-model="orderForm.courseId" class="select" @change="onCourseChange">
              <option :value="null">跟随学员当前班级</option>
              <option v-for="c in courses" :key="c.id" :value="c.id">
                {{ c.name }}{{ Number(c.unitPrice) > 0 ? ' · ￥' + money(c.unitPrice) + '/课时' : '' }}
              </option>
            </select>
          </div>
        </div>
        <div class="field-row">
          <div v-if="orderForm.type !== 'RETAIL'" class="field"><label>课时数</label><input v-model.number="orderForm.lessons" type="number" min="0" class="input" @input="onLessonsChange" /></div>
          <div class="field">
            <label>应收金额{{ orderPriceSource === 'MANUAL' ? '（手改）' : '' }}</label>
            <input v-model.number="orderForm.amount" type="number" min="0" class="input"
                   @input="onAmountInput" @change="loadOrderPreview" />
            <div v-if="orderSuggested > 0" class="small muted" style="margin-top: 4px">
              建议价 ￥{{ money(orderSuggested) }}（课时 × 单价）
              <button v-if="orderPriceSource === 'MANUAL'" class="btn-link" @click="restoreSuggested">恢复建议价</button>
            </div>
          </div>
          <div class="field">
            <label>优惠{{ orderForm.promotionId ? '（按方案自动计算）' : '' }}</label>
            <input v-model.number="orderForm.discount" type="number" min="0" class="input"
                   :disabled="!!orderForm.promotionId" />
          </div>
        </div>
        <div v-if="!orderForm.promotionId && Number(orderForm.discount) > 0" class="field">
          <label>手工优惠原因（不少于 5 个字）</label>
          <input v-model.trim="orderForm.reason" class="input" placeholder="如 老生续报，校长特批减免 200 元" />
        </div>
        <div class="field">
          <label>可选优惠（一张订单只用一条，不与手工优惠叠加）</label>
          <select v-model="orderForm.promotionId" class="select">
            <option :value="null">不使用优惠方案</option>
            <option v-for="p in orderPreview" :key="p.id" :value="p.id">
              {{ p.name }} · {{ promotionRuleText(p) }} · 优惠 ￥{{ money(p.discount) }}
            </option>
          </select>
          <div class="small muted" style="margin-top: 6px">{{ orderPreviewHint }}</div>
        </div>
        <div v-if="orderForm.type === 'RETAIL'" class="info-line">零售为教材等商品销售，不计入学员课时。</div>
        <div v-if="orderForm.type !== 'RETAIL' && orderForm.lessons > 0 && orderNet === 0" class="field">
          <label>0 元单定价方式（必选）</label>
          <select v-model="orderForm.pricingMode" class="select">
            <option value="">请选择赠课 / 全额减免 / 待定价</option>
            <option value="GIFT">赠课（免费赠送课时）</option>
            <option value="DISCOUNT">全额减免（原价已定，优惠减到 0）</option>
            <option value="PENDING_PRICING">待定价（价格未定，课时先冻结）</option>
          </select>
          <div class="small muted" style="margin-top: 4px">
            待定价单不会把课时加到学员账户，确认价格或家长取消时再处理。
          </div>
        </div>
        <div v-if="orderForm.type !== 'RETAIL' && orderForm.lessons > 0 && orderNet === 0 && orderForm.pricingMode === 'GIFT'" class="field">
          <label>赠课标准课时单价（元/课时）</label>
          <input v-model.number="orderForm.standardUnitPrice" type="number" min="0" class="input"
                 placeholder="留空取课程标准价；课程未配置标准价时必填，否则成本为 0 无法开单" />
          <div class="small muted" style="margin-top: 4px">赠课成本 = 标准单价 × 课时，审批通过后写入赠送台账。</div>
        </div>
        <div class="field-row">
          <div class="field"><label>本次实收</label><input v-model.number="orderForm.paid" type="number" min="0" class="input" /></div>
          <div class="field">
            <label>收款方式</label>
            <select v-model="orderForm.payMethod" class="select">
              <option v-for="m in payMethods" :key="m.value" :value="m.value">{{ m.label }}</option>
            </select>
          </div>
        </div>
        <div v-if="orderForm.type !== 'RETAIL'" class="switch-row" :class="{ on: orderForm.addLessons }" @click="orderForm.addLessons = !orderForm.addLessons">
          <span class="switch" :class="{ on: orderForm.addLessons }"><i></i></span>
          <div class="switch-text">
            <b class="small">收款后自动把课时加到学员账户</b>
            <span class="small muted">开单时未收清只生成待激活课包，收清后自动发放并顺延到期日</span>
          </div>
        </div>
        <div class="field"><label>备注</label><input v-model="orderForm.remark" class="input" placeholder="如 春季班 96 课时，赠送 4 节" /></div>
        <div class="info-line">
          原价 ￥{{ money(orderForm.amount) }}，优惠 ￥{{ money(orderDiscount) }}，
          应收 ￥{{ money(orderNet) }}，本次实收 ￥{{ money(orderForm.paid) }}，
          欠费 ￥{{ money(Math.max(0, orderNet - orderForm.paid)) }}
        </div>
        <div class="row">
          <button class="btn" @click="orderOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !orderForm.studentId" @click="submitOrder">
            {{ saving ? '保存中…' : '确认开单' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="editOpen" :title="'补录订单 · ' + (editTarget?.orderNo || '')" @close="editOpen = false">
      <div class="stack" v-if="editTarget">
        <div class="info-line">
          未收款订单可以补录课时与金额（试听转化生成的 0 元单在这里补全）；课时会在收清后自动发放。
        </div>
        <div v-if="editTarget.promotionName" class="info-line">
          本单优惠：{{ editTarget.promotionName }} · 减免 ￥{{ money(editTarget.discount) }}
          <span v-if="editTarget.giftDesc"> · 赠：{{ editTarget.giftDesc }}</span>，优惠金额由方案计算，不能手工修改
        </div>
        <div class="field-row">
          <div class="field">
            <label>课程</label>
            <select v-model="editForm.courseId" class="select">
              <option :value="null">跟随学员当前班级</option>
              <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field"><label>课时数</label><input v-model.number="editForm.lessons" type="number" min="0" class="input" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>应收金额</label><input v-model.number="editForm.amount" type="number" min="0" class="input" /></div>
          <div class="field"><label>优惠</label><input v-model.number="editForm.discount" type="number" min="0" class="input" /></div>
        </div>
        <div class="field">
          <label>修改原因（不少于 5 个字）</label>
          <textarea v-model.trim="editForm.reason" class="input" rows="2"
                    placeholder="如 试听转报名，补录课程与金额"></textarea>
        </div>
        <div class="row">
          <button class="btn" @click="editOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving" @click="submitEdit">{{ saving ? '保存中…' : '保存并待收款' }}</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="payOpen" :title="'收款 · ' + (payTarget?.studentName || '')" @close="payOpen = false">
      <div class="stack" v-if="payTarget">
        <div class="info-line">
          单号 {{ payTarget.orderNo }} · 应收 ￥{{ money(payTarget.netAmount) }} · 已收 ￥{{ money(payTarget.paid) }} ·
          欠 ￥{{ money(payTarget.unpaid) }}
        </div>

        <!-- 线下 / 线上分开操作：线上只出收款二维码，线下只登记已收到的款项 -->
        <div class="pay-tabs" role="tablist" aria-label="收款方式">
          <button type="button" role="tab" class="pay-tab" :class="{ on: payTab === 'online' }"
                  :aria-selected="payTab === 'online'" @click="payTab = 'online'">
            <b>线上收款</b>
            <span class="pay-tab-sub">微信 / 支付宝二维码</span>
          </button>
          <button type="button" role="tab" class="pay-tab" :class="{ on: payTab === 'offline' }"
                  :aria-selected="payTab === 'offline'" @click="payTab = 'offline'">
            <b>线下收款</b>
            <span class="pay-tab-sub">现金 / 刷卡 / 转账登记</span>
          </button>
        </div>

        <template v-if="payTab === 'online'">
          <template v-if="onlineAvailable">
            <div class="info-line">
              按订单当前欠费 <b class="mono">￥{{ money(payTarget.unpaid) }}</b> 生成收款码，家长扫码支付成功后自动入账、发课时并生成合同。
            </div>
            <div class="pay-channel-row">
              <button v-if="payChannels.wechatNative" type="button" class="btn pay-channel-btn"
                      :class="{ 'btn-primary': payProvider === 'WECHAT' }" :disabled="onlinePaying"
                      @click="startNativePay('WECHAT')">
                {{ onlinePaying && payProvider === 'WECHAT' ? '生成中…' : '微信收款码' }}
              </button>
              <button v-if="payChannels.alipay" type="button" class="btn pay-channel-btn"
                      :class="{ 'btn-primary': payProvider === 'ALIPAY' }" :disabled="onlinePaying"
                      @click="startNativePay('ALIPAY')">
                {{ onlinePaying && payProvider === 'ALIPAY' ? '生成中…' : '支付宝收款码' }}
              </button>
              <button v-if="payChannels.mock && onlinePay" type="button" class="btn btn-sm btn-ghost"
                      :disabled="onlinePaying" @click="mockOnlinePay">模拟支付成功</button>
            </div>
            <div v-if="onlinePay" class="online-pay-box">
              <img v-if="onlinePay.qrImage" :src="onlinePay.qrImage"
                   :alt="onlinePay.provider === 'ALIPAY' ? '支付宝收款二维码' : '微信收款二维码'"
                   class="online-qr" />
              <div class="small" style="margin-top: 8px">
                {{ onlinePay.provider === 'ALIPAY' ? '支付宝' : '微信' }} · ￥{{ money(onlinePay.amount) }} ·
                {{ onlinePayStatusText(onlinePay.status) }}
              </div>
              <div class="small muted">支付单号 {{ onlinePay.outTradeNo }}</div>
            </div>
            <div v-else class="small muted">
              选择渠道生成收款二维码，家长扫码后本页会自动刷新；如需收款时补选优惠或改价，请先补录订单或改用「线下收款」。
            </div>
          </template>
          <div v-else class="info-line">
            该校区在线支付未开通（或未配置商户号 / 支付宝应用），请切换到「线下收款」登记，不影响收款。
          </div>
        </template>

        <template v-else>
          <div v-if="!Number(payTarget.discount)" class="field">
            <label>可选优惠（收款时补选，会重新折算应收）</label>
            <select v-model="payForm.promotionId" class="select" @change="loadPayPreview">
              <option :value="null">不使用优惠方案</option>
              <option v-for="p in payPreview" :key="p.id" :value="p.id">
                {{ p.name }} · {{ promotionRuleText(p) }} · 优惠 ￥{{ money(p.discount) }}
              </option>
            </select>
            <div class="small muted" style="margin-top: 6px">{{ payPreviewHint }}</div>
          </div>
          <div v-else class="info-line">
            本单优惠 ￥{{ money(payTarget.discount) }}{{ payTarget.promotionName ? '（' + payTarget.promotionName + '）' : '' }}
            <span v-if="payTarget.giftDesc"> · 赠：{{ payTarget.giftDesc }}</span>
          </div>
          <div class="field-row">
            <div class="field"><label>本次收款</label><input v-model.number="payForm.amount" type="number" min="0" class="input" /></div>
            <div class="field">
              <label>收款方式</label>
              <select v-model="payForm.payMethod" class="select">
                <option v-for="m in payMethods" :key="m.value" :value="m.value">{{ m.label }}</option>
              </select>
            </div>
          </div>
          <div class="small muted">线下收款只登记已收到的款项（现金、刷卡、转账等），不会生成二维码；家长现场扫码请切到「线上收款」。</div>
          <div class="row">
            <button class="btn" @click="payOpen = false">取消</button>
            <span class="spacer"></span>
            <button class="btn btn-primary" :disabled="saving" @click="submitPay">{{ saving ? '提交中…' : '确认收款' }}</button>
          </div>
        </template>
      </div>
    </Drawer>

    <Drawer :open="refundOpen" :title="'退费申请 · ' + (refundTarget?.studentName || '')" @close="refundOpen = false">
      <div class="stack" v-if="refundTarget">
        <div class="info-line">
          单号 {{ refundTarget.orderNo }} · 实收 ￥{{ money(refundTarget.paid) }}。提交后进入审批，
          审批通过才会扣回课时并把订单置为「已退费」
        </div>
        <div v-if="quoteLoading" class="small muted">正在按课时均价试算…</div>
        <div v-else-if="refundQuoteData" class="quote-box">
          <div class="row">
            <span class="small muted">课时均价</span>
            <b class="mono">￥{{ money(refundQuoteData.unitPrice) }}</b>
            <span class="spacer"></span>
            <span class="small muted">可退课时</span>
            <b class="mono">{{ refundQuoteData.remainingLessons }}</b>
            <span class="spacer"></span>
            <span class="small muted">建议退款</span>
            <b class="mono">￥{{ money(refundQuoteData.suggestedAmount) }}</b>
          </div>
          <div class="small muted" style="margin-top: 6px">{{ refundQuoteData.hint }}</div>
        </div>
        <div class="field-row">
          <div class="field"><label>退费金额</label><input v-model.number="refundForm.amount" type="number" min="0" class="input" /></div>
          <div class="field"><label>扣回课时</label><input v-model.number="refundForm.refundLessons" type="number" min="0" class="input" /></div>
        </div>
        <div class="field"><label>退费原因</label><input v-model="refundForm.reason" class="input" placeholder="如 搬家转校，按剩余课时退费" /></div>
        <div class="row">
          <button class="btn" @click="refundOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving" @click="submitRefund">{{ saving ? '提交中…' : '提交退费申请' }}</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="reviewOpen" :title="'退费审批 · ' + (reviewTarget?.studentName || '')" @close="reviewOpen = false">
      <div class="stack" v-if="reviewTarget">
        <div class="info-line">
          单号 {{ reviewTarget.orderNo }} · 申请退款 ￥{{ money(reviewTarget.amount) }} ·
          扣回 {{ reviewTarget.lessons }} 课时<br />
          申请人 {{ reviewTarget.applicantName || '-' }} · 原因 {{ reviewTarget.reason || '未填写' }}
        </div>
        <div class="field-row">
          <div class="field"><label>实退金额</label><input v-model.number="reviewForm.amount" type="number" min="0" class="input" /></div>
          <div class="field"><label>扣回课时</label><input v-model.number="reviewForm.refundLessons" type="number" min="0" class="input" /></div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>退款方式</label>
            <select v-model="reviewForm.refundMethod" class="select">
              <option v-for="m in refundMethods" :key="m.value" :value="m.value">{{ m.label }}</option>
            </select>
          </div>
          <div class="field">
            <label>退款流水号</label>
            <input v-model="reviewForm.refundNo" class="input"
                   :disabled="reviewForm.refundMethod === 'WECHAT_ONLINE'"
                   :placeholder="reviewForm.refundMethod === 'WECHAT_ONLINE' ? '原路退回由支付通道生成，无需填写' : '财务凭证号'" />
          </div>
        </div>
        <div class="small muted" v-if="reviewForm.refundMethod === 'WECHAT_ONLINE'">
          原路退回会按原支付单自动识别微信 / 支付宝：审批通过后立即发起渠道退款，退款成功后自动回收课时并处理合同；失败可在台账重试。
        </div>
        <div class="field">
          <label>退款凭证附件（线下退款建议上传，图片 / PDF）</label>
          <div class="row">
            <input type="file" accept="image/*,application/pdf" class="input" style="flex: 1" @change="uploadRefundVoucher" />
            <a v-if="reviewForm.voucherUrl" :href="api.fileUrl(reviewForm.voucherUrl)" target="_blank"
               rel="noopener" class="btn btn-sm btn-ghost">查看凭证</a>
          </div>
        </div>
        <div class="field"><label>审批备注</label><input v-model="reviewForm.reviewRemark" class="input" placeholder="选填" /></div>
        <div class="field">
          <label>审批原因（不少于 5 个字）</label>
          <textarea v-model.trim="reviewForm.reason" class="input" rows="2"
                    placeholder="如 已核对课时与收款记录，同意整单退费"></textarea>
        </div>
        <div class="row">
          <button class="btn" @click="reviewOpen = false">关闭</button>
          <span class="spacer"></span>
          <button class="btn" :disabled="saving" @click="submitReview('REJECTED')">驳回</button>
          <button class="btn btn-primary" :disabled="saving" @click="submitReview('DONE')">
            {{ saving ? '处理中…' : (reviewForm.refundMethod === 'WECHAT_ONLINE' ? '通过并发起退款' : '通过并扣课时') }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="resignOpen" :title="'重签合同 · ' + (resignTarget?.title || '')" @close="resignOpen = false">
      <div class="stack" v-if="resignTarget">
        <div class="info-line">
          当前版本 v{{ resignTarget.version || 1 }} · {{ resignTarget.statusLabel || resignTarget.status }}<br />
          重签会作废当前版本并生成新版本草稿，原因会写入合同作废留痕。
        </div>
        <div class="field">
          <label>重签原因（必填）</label>
          <textarea v-model.trim="resignForm.reason" class="input" rows="3" maxlength="200"
                    required aria-required="true" placeholder="如 课时 / 金额调整、家长要求变更"></textarea>
        </div>
        <div class="row">
          <button class="btn" @click="resignOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving" @click="submitResign">
            {{ saving ? '提交中…' : '确认重签' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="voidOpen" :title="'作废合同 · ' + (voidTarget?.title || '')" @close="voidOpen = false">
      <div class="stack" v-if="voidTarget">
        <div class="info-line">
          作废后合同与审计字段保留，可重新生成合同给家长签署；原因会写入操作日志并参与动作权限校验。
        </div>
        <div class="field">
          <label>作废原因（必填，不少于 5 个字）</label>
          <textarea v-model.trim="voidReason" class="input" rows="3" maxlength="200"
                    required aria-required="true" placeholder="如 家长退费、合同信息录入错误"></textarea>
        </div>
        <div class="row">
          <button class="btn" @click="voidOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || (voidReason || '').trim().length < 5"
                  @click="submitVoid">
            {{ saving ? '提交中…' : '确认作废' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="formOpen" :title="formTitle" @close="cancelForm">
      <div class="stack">
        <div v-for="f in formFields" :key="f.key" class="field">
          <label>{{ f.label }}<span v-if="f.required" style="color: var(--cinnabar)"> *</span></label>
          <select v-if="f.type === 'select'" v-model="formValues[f.key]" class="select">
            <option v-for="opt in f.options" :key="opt.value" :value="opt.value">{{ opt.label }}</option>
          </select>
          <textarea v-else-if="f.type === 'textarea'" v-model="formValues[f.key]" class="input" rows="3"
                    :maxlength="f.maxlength || 200" :placeholder="f.placeholder || ''"></textarea>
          <input v-else v-model="formValues[f.key]" :type="f.type === 'number' ? 'number' : 'text'"
                 class="input" :placeholder="f.placeholder || ''" />
          <div v-if="f.hint" class="small muted" style="margin-top: 4px">{{ f.hint }}</div>
        </div>
        <div class="row">
          <button class="btn" @click="cancelForm">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="formInvalid" @click="submitForm">确认</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="refundDetailOpen" :title="'退费详情 · ' + (refundDetail?.studentName || '')" @close="refundDetailOpen = false">
      <div class="stack" v-if="refundDetail">
        <div class="info-line">
          单号 {{ refundDetail.orderNo }} · 状态 {{ refundLabel(refundDetail.status) }}<br />
          申请金额 ￥{{ money(refundDetail.appliedAmount != null ? refundDetail.appliedAmount : refundDetail.amount) }}
          · 审批金额 {{ refundDetail.approvedAmount != null ? '￥' + money(refundDetail.approvedAmount) : '-' }}
          · 扣回 {{ refundDetail.lessons || 0 }} 课时
        </div>
        <div class="info-line">
          申请人 {{ refundDetail.applicantName || '-' }} · 审批人 {{ refundDetail.reviewerName || '-' }}<br />
          退款方式 {{ refundDetail.refundMethod ? methodLabel(refundDetail.refundMethod) : '-' }}
          · 流水号 {{ refundDetail.refundNo || '-' }}<br />
          申请时间 {{ (refundDetail.createdAt || '').replace('T', ' ').slice(0, 16) || '-' }}
          · 审批时间 {{ (refundDetail.reviewedAt || '').replace('T', ' ').slice(0, 16) || '-' }}
        </div>
        <div class="field"><label>申请原因</label><div class="small">{{ refundDetail.reason || '未填写' }}</div></div>
        <div class="field"><label>审批备注</label><div class="small">{{ refundDetail.reviewRemark || '无' }}</div></div>
        <div v-if="refundDetail.voucherUrl" class="field">
          <label>退款凭证附件</label>
          <a :href="api.fileUrl(refundDetail.voucherUrl)" target="_blank" rel="noopener">查看凭证</a>
        </div>
        <div v-if="(refundDetail.payRefunds || []).length" class="field">
          <label>渠道退款单</label>
          <div v-for="p in refundDetail.payRefunds" :key="p.id" class="small" style="padding: 2px 0">
            {{ p.outRefundNo }} · ￥{{ money(p.amount) }} · {{ payRefundStatusLabel(p.status) }}
            <span v-if="p.failReason" style="color: var(--cinnabar)">（{{ p.failReason }}）</span>
          </div>
        </div>
        <div class="row">
          <button class="btn" @click="refundDetailOpen = false">关闭</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="packageOpen" title="新建课包" @close="packageOpen = false">
      <div class="stack">
        <div class="field"><label>课包名称</label><input v-model="packageForm.name" class="input" placeholder="如 秋季 48 课时包" /></div>
        <div class="field-row">
          <div class="field"><label>课时数</label><input v-model.number="packageForm.totalHours" type="number" min="1" class="input" /></div>
          <div class="field"><label>有效期至</label><input v-model="packageForm.expireDate" type="date" class="input" /></div>
        </div>
        <div class="field">
          <label>绑定课程（可选）</label>
          <select v-model="packageForm.courseId" class="select">
            <option :value="null">不限课程</option>
            <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
          </select>
        </div>
        <div class="info-line">新建课包会同时增加学员总课时并写入一条赠课流水；消课时优先扣课包。</div>
        <div class="row">
          <button class="btn" @click="packageOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !packageForm.totalHours" @click="submitPackage">
            {{ saving ? '保存中…' : '创建课包' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="adjustOpen" :title="(adjustForm.type === 'GRANT' ? '赠送课时' : '调整课时') + ' · ' + (hours?.studentName || '')"
            @close="adjustOpen = false">
      <div class="stack">
        <div class="field">
          <label>课时变动（正数增加，负数扣减）</label>
          <input v-model.number="adjustForm.hours" type="number" class="input" />
        </div>
        <div class="field"><label>说明</label><input v-model="adjustForm.remark" class="input" placeholder="如 活动赠送 4 课时" /></div>
        <div class="info-line">变更后会写入课时流水，可在下方流水表核对。</div>
        <div class="row">
          <button class="btn" @click="adjustOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="saving || !adjustForm.hours" @click="submitAdjust">
            {{ saving ? '保存中…' : '确认' }}
          </button>
        </div>
      </div>
    </Drawer>

    <!-- 订单详情：支付记录 + 电子合同 + 电子发票，校方在这里生成合同与开具发票 -->
    <Drawer :open="detailOpen" :title="'订单详情 · ' + (detailOrder?.orderNo || '')" width="620px"
            @close="detailOpen = false">
      <div v-if="detailOrder" class="stack">
        <div class="info-line">
          {{ detailOrder.studentName }} · {{ typeLabel(detailOrder.type) }} · {{ detailOrder.lessons || 0 }} 课时
          <template v-if="canCreateOrder"><br />
            应收 ￥{{ money(detailOrder.netAmount) }} ·
            实收 {{ detailOrder.status === 'REFUNDED' ? '￥0.00（已退费）' : '￥' + money(detailOrder.received != null ? detailOrder.received : detailOrder.paid) }} ·
            欠费 ￥{{ money(detailOrder.unpaid) }}</template>
        </div>

        <div v-if="canCreateOrder" class="card pad-sm">
          <div class="row">
            <b class="card-title">支付记录</b>
            <span class="spacer"></span>
            <span class="small muted">{{ payments.length }} 笔</span>
          </div>
          <div v-if="payments.length" class="table-wrap" style="margin-top: 8px">
            <table class="table">
              <thead>
                <tr><th>发起时间</th><th>渠道</th><th>金额</th><th>状态</th><th>支付单号</th></tr>
              </thead>
              <tbody>
                <tr v-for="p in payments" :key="p.id">
                  <td class="small muted">{{ (p.createdAt || '').replace('T', ' ').slice(0, 16) }}</td>
                  <td class="small">
                    {{ p.channelLabel }}
                    <div class="small muted">{{ payTypeLabel(p.payType) }}</div>
                  </td>
                  <td class="mono">￥{{ money(p.amount) }}</td>
                  <td><span class="tag" :class="p.statusTone || (p.status === 'PAID' ? 'tag-jade' : 'tag-amber')">{{ p.statusLabel }}</span></td>
                  <td class="small muted">{{ p.outTradeNo }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div v-else class="empty">还没有线上支付记录，线下收款在「收款」里登记</div>
        </div>

        <div class="card pad-sm">
          <div class="row">
            <b class="card-title">电子合同</b>
            <span class="spacer"></span>
            <button class="btn btn-sm" :disabled="saving" @click="generateContract">生成合同</button>
          </div>
          <div v-if="orderContracts.length" style="margin-top: 8px">
            <div v-for="c in orderContracts" :key="c.id" class="row" style="padding: 4px 0">
              <div class="small" style="flex: 1">
                <b>{{ c.title }}</b>
                <div class="small muted">
                  <span class="mono">{{ c.contractNo || '--' }}</span>
                  <template v-if="c.familyNo && c.familyNo !== c.contractNo"> · 族号 {{ c.familyNo }}</template>
                  · {{ c.statusLabel }}<template v-if="c.signedBy"> · 签署人 {{ c.signedBy }}</template>
                </div>
              </div>
              <button class="btn btn-sm btn-ghost" @click="viewContract(c)">查看 / 打印</button>
              <button class="btn btn-sm btn-ghost" @click="openTimeline(c)">时间线</button>
              <button v-if="canCreateOrder && c.status === 'DRAFT'" class="btn btn-sm btn-primary"
                      :disabled="saving" @click="submitContract(c)">提交签署</button>
              <button v-if="canCreateOrder && c.status === 'PENDING_SIGN'" class="btn btn-sm"
                      :disabled="saving" v-action="'contract.sign'" @click="counterSign(c)">代签登记</button>
              <button v-if="canCreateOrder && c.status !== 'VOID' && c.status !== 'DRAFT'" class="btn btn-sm"
                      :disabled="saving" v-action="'contract.resign'" @click="openResign(c)">重签</button>
              <button v-if="canCreateOrder && c.status !== 'VOID'" class="btn btn-sm"
                      :disabled="saving" v-action="'contract.void'" @click="voidContract(c)">作废</button>
            </div>
          </div>
          <div v-else class="empty">合同由校方生成后家长在线签署</div>
        </div>

        <div v-if="detailOrder.pricingMode === 'GIFT'" class="card pad-sm">
          <div class="row">
            <b class="card-title">赠课撤销</b>
            <span class="spacer"></span>
            <span v-if="pendingRevoke" class="tag tag-amber">审批中</span>
            <button v-if="canRevokeGift && detailOrder.status === 'PAID' && !pendingRevoke"
                    class="btn btn-sm" v-action="'gift.revoke'" :disabled="saving" @click="openGiftRevoke">撤销赠课</button>
            <button v-if="canCreateOrder && detailOrder.status === 'PAID' && !pendingRevoke"
                    class="btn btn-sm" :disabled="saving" @click="backfillGift">补发课时</button>
            <span v-if="pendingRevoke" class="small muted">已有待审批撤销单，暂不能重复发起</span>
          </div>
          <div v-if="orderRevokes.length" style="margin-top: 8px">
            <div v-for="r in orderRevokes" :key="r.id" class="row" style="padding: 4px 0">
              <div class="small" style="flex: 1">
                <b>{{ revokeStatusLabel(r.status) }}</b> · {{ r.lessons }} 课时 · 成本 ￥{{ money(r.costAmount) }}
                <div class="small muted">
                  {{ (r.appliedAt || '').replace('T', ' ').slice(0, 16) }} 发起 · {{ r.reason }}
                  <template v-if="r.reviewedAt">
                    · 审批 {{ (r.reviewedAt || '').replace('T', ' ').slice(0, 16) }}（{{ r.reviewedByName || r.reviewedBy }}）
                  </template>
                </div>
              </div>
              <template v-if="canApproveRevoke && r.status === 'PENDING'">
                <button class="btn btn-sm btn-primary" v-action="'gift.revokeApprove'" :disabled="saving" @click="reviewRevoke(r, true)">通过</button>
                <button class="btn btn-sm btn-ghost" v-action="'gift.revokeApprove'" :disabled="saving" @click="reviewRevoke(r, false)">驳回</button>
              </template>
            </div>
          </div>
          <div v-else class="empty"><b>还没有赠课撤销记录</b>撤销后回收课时并冲减台账成本，不影响订单实收与退款额</div>
        </div>

        <div class="card pad-sm">
          <div class="row">
            <b class="card-title">电子发票</b>
            <span class="spacer"></span>
            <button class="btn btn-sm" :disabled="saving" @click="applyInvoice">代家长申请</button>
          </div>
          <div v-if="orderInvoices.length" style="margin-top: 8px">
            <div v-for="i in orderInvoices" :key="i.id" class="row" style="padding: 4px 0">
              <div class="small" style="flex: 1">
                <b>{{ i.title }}</b>
                <div class="small muted">
                  ￥{{ money(i.amount) }} · {{ i.statusLabel }}
                  <template v-if="i.invoiceNo"> · 发票号 {{ i.invoiceNo }}</template>
                </div>
              </div>
              <div class="row" style="gap: 6px">
                <a v-if="i.pdfUrl" class="btn btn-sm btn-ghost" :href="api.fileUrl(i.pdfUrl)" target="_blank" rel="noopener">PDF</a>
                <button v-if="i.status === 'APPLIED'" class="btn btn-sm btn-primary" @click="openIssue(i)">开具</button>
                <button v-if="i.status === 'APPLIED'" class="btn btn-sm btn-ghost" @click="rejectInvoice(i)">驳回</button>
              </div>
            </div>
          </div>
          <div v-else class="empty"><b>还没有开票任务</b>家长申请后这里会出现开票任务</div>
          <div v-if="issueTarget" class="stack" style="margin-top: 12px">
            <div class="field-row">
              <div class="field">
                <label>发票号</label>
                <input v-model="issueForm.invoiceNo" class="input" placeholder="税控系统发票号" />
              </div>
              <div class="field">
                <label>发票 PDF 地址</label>
                <input v-model="issueForm.pdfUrl" class="input" placeholder="上传 PDF 后自动填入" />
              </div>
            </div>
            <div class="row" style="gap: 6px">
              <input type="file" accept="application/pdf" class="input" style="flex: 1" @change="uploadInvoicePdf" />
              <button class="btn btn-sm" @click="cancelIssue">取消</button>
              <button class="btn btn-sm btn-primary" :disabled="saving" @click="submitIssue">确认开具</button>
            </div>
          </div>
        </div>
      </div>
      <div v-if="detailOrder" class="drawer-footer">
        <span class="footer-hint">
          {{ Number(detailOrder.unpaid) > 0 ? '未收清，优先引导线上收款' : '已收清，可发起退费或开票' }}
        </span>
        <button class="btn btn-sm" @click="detailOpen = false">关闭</button>
        <button v-if="Number(detailOrder.unpaid) > 0" class="btn btn-sm btn-primary"
                @click="openPay(detailOrder)">去收款</button>
        <button v-else-if="canRefundApply && !['REFUNDED', 'CANCELLED'].includes(detailOrder.status)"
                class="btn btn-sm btn-danger" @click="confirmRefund(detailOrder)">发起退费</button>
      </div>
    </Drawer>

    <Drawer :open="giftRevokeOpen" :title="'撤销赠课 · ' + (detailOrder?.studentName || '')" width="520px"
            @close="giftRevokeOpen = false">
      <div class="stack">
        <div class="info-line">
          剩余可撤销 {{ detailOrder?.lessons || 0 }} 课时 ·
          标准价 ￥{{ money(detailOrder?.standardUnitPrice) }}
          <template v-if="detailOrder?.lessons">
            · 预计冲减成本 ￥{{ money(Number(detailOrder.standardUnitPrice || 0) * Number(giftRevokeForm.lessons || 0)) }}
          </template>
        </div>
        <div class="field">
          <label>撤销课时</label>
          <input v-model.number="giftRevokeForm.lessons" type="number" min="1" :max="detailOrder?.lessons || 0"
                 class="input" />
        </div>
        <div class="field">
          <label>撤销原因（必填）</label>
          <textarea v-model.trim="giftRevokeForm.reason" class="input" rows="3"
                    placeholder="如：家长放弃赠课 / 重复赠送 / 录入错误"></textarea>
        </div>
        <div class="row">
          <span class="small muted">提交后进入审批，通过才回收课时并冲减成本</span>
          <span class="spacer"></span>
          <button class="btn" @click="giftRevokeOpen = false">取消</button>
          <button class="btn btn-primary"
                  :disabled="saving || !giftRevokeForm.reason || !giftRevokeForm.lessons"
                  @click="submitGiftRevoke">提交审批</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="timelineOpen" :title="'合同操作时间线 · ' + (timelineContract?.contractNo || '')"
            width="520px" @close="timelineOpen = false">
      <div v-if="timelineEvents.length" class="stack">
        <div v-for="e in timelineEvents" :key="e.id" class="small"
             style="padding: 8px 0; border-bottom: 1px dashed var(--line)">
          <div class="row">
            <b>{{ e.eventLabel }}</b>
            <span v-if="e.fromStatus || e.toStatus" class="small muted">
              · {{ e.fromStatus || '—' }} → {{ e.toStatus || '—' }}
            </span>
          </div>
          <div class="small muted">
            {{ (e.createdAt || '').replace('T', ' ').slice(0, 16) }} ·
            {{ e.operatorName || '系统' }}<template v-if="e.operatorRole">（{{ e.operatorRole }}）</template>
          </div>
          <div v-if="e.reason" style="margin-top: 2px">原因：{{ e.reason }}</div>
        </div>
      </div>
      <div v-else class="empty">暂无操作记录</div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>
<script setup>
import { computed, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { api, downloadCsv } from '../../api'
import { promotionApi } from '../../api/promotion'
import { paymentApi } from '../../api/payment'
import { contractApi, invoiceApi, printHtmlDocument } from '../../api/contract'
import { giftBackfillApi } from '../../api/giftBackfill'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

// 续费任务关联订单、金额与风险，数据同源，收进「收费与课时」模块用页签切换
const moduleTabs = [
  { label: '收费与课时', to: '/pc/orders' },
  { label: '续费管理', to: '/pc/renewals' }
]
import { holdMin } from '../../utils/feedback'
import { promotionRuleText } from '../../utils/promotion'

const auth = useAuthStore()
// 开单、收款只有校长与平台管理员可用，老师 / 招生顾问只读自己范围内的数据
const canCreateOrder = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const hasAction = (code) => (auth.user?.actions || []).includes(code)
// 退费按动作权限开放：财务可发起/审批/回填，销售可发起；审批人与申请人不能是同一人（后端校验）
const canRefundApply = computed(() => {
  const role = auth.user?.role
  if (['BOSS', 'PLATFORM_ADMIN'].includes(role)) return true
  return ['FINANCE', 'SALES'].includes(role) && hasAction('refund.apply')
})
const canRefundApprove = computed(() => {
  const role = auth.user?.role
  if (['BOSS', 'PLATFORM_ADMIN'].includes(role)) return true
  return role === 'FINANCE' && hasAction('refund.approve')
})
const canRefundBackfill = computed(() => {
  const role = auth.user?.role
  if (['BOSS', 'PLATFORM_ADMIN'].includes(role)) return true
  return role === 'FINANCE' && hasAction('refund.backfill')
})
const canViewRefunds = computed(() => canRefundApply.value || canRefundApprove.value || canRefundBackfill.value)
// 赠课撤销与后端白名单一致：发起与审批都开放给财务，不跟随开单权限
const canRevokeGift = computed(() => ['BOSS', 'PLATFORM_ADMIN', 'FINANCE'].includes(auth.user?.role))

const today = () => {
  const d = new Date()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return d.getFullYear() + '-' + m + '-' + day
}
const monthStart = () => today().slice(0, 8) + '01'

const tab = ref('orders')
const route = useRoute()
const loading = ref(false)
const refreshing = ref(false)
const saving = ref(false)
const toast = ref('')
const status = ref('ALL')
const enrollOnly = ref(false)
// 三态与分页：error 只在请求失败时出现，空态只在成功且无数据时出现
const loadError = ref('')
const page = ref(1)
const pageSize = ref(20)
const studentQuery = ref('')
const studentListOpen = ref(false)
const range = reactive({ from: monthStart(), to: today() })
const summary = ref({})
const orders = ref([])
const students = ref([])
const courses = ref([])
const keyword = ref('')
const activeStudentId = ref(null)
const hours = ref(null)

const orderOpen = ref(false)
const orderForm = reactive({
  studentId: null, courseId: null, type: 'ENROLL', lessons: 96,
  amount: 0, discount: 0, paid: 0, payMethod: 'WECHAT', remark: '', addLessons: true, promotionId: null,
  pricingMode: '', standardUnitPrice: null, reason: ''
})
// 建议价 = 课时 × 课程单价；手改金额后标记 MANUAL，不再被自动重算覆盖，可一键恢复
const orderPriceSource = ref('AUTO')
const orderSuggested = computed(() => {
  const course = courses.value.find((c) => c.id === orderForm.courseId)
  const unit = Number(course?.unitPrice || 0)
  const lessons = Number(orderForm.lessons || 0)
  return unit > 0 && lessons > 0 ? Math.round(unit * lessons * 100) / 100 : 0
})
let priceTimer = null
const applySuggested = () => {
  if (orderPriceSource.value === 'MANUAL' || orderSuggested.value <= 0) return
  orderForm.amount = orderSuggested.value
  loadOrderPreview()
}
const onCourseChange = () => {
  orderPriceSource.value = 'AUTO'
  applySuggested()
}
// 课时变化防抖 300ms，避免连续输入时反复请求优惠试算
const onLessonsChange = () => {
  clearTimeout(priceTimer)
  priceTimer = setTimeout(applySuggested, 300)
}
const onAmountInput = () => {
  orderPriceSource.value = 'MANUAL'
}
const restoreSuggested = () => {
  orderPriceSource.value = 'AUTO'
  applySuggested()
}
// 可选优惠：按学员 + 原价试算出来的可用方案，选中后由后端按方案算优惠
const orderPreview = ref([])
const orderPreviewHint = ref('')
const orderPromo = computed(() => orderPreview.value.find((p) => p.id === orderForm.promotionId) || null)
const orderDiscount = computed(() => (orderForm.promotionId
  ? Number(orderPromo.value?.discount || 0)
  : (Number(orderForm.discount) || 0)))
const orderNet = computed(() => Math.max(0, (Number(orderForm.amount) || 0) - orderDiscount.value))

const payOpen = ref(false)
const payTarget = ref(null)
const payForm = reactive({ amount: 0, payMethod: 'WECHAT', promotionId: null })
const payPreview = ref([])
const payPreviewHint = ref('')

// ===== 扫码在线收款（微信 APIv3 / 支付宝，校区级）：未配置时不显示入口 =====
const payChannels = ref({})
const payTab = ref('online')
const onlineAvailable = computed(() => Boolean(payChannels.value?.wechatNative || payChannels.value?.alipay))
const onlinePayStatusText = (status) => ({
  PREPAID: '等待家长扫码', SUCCESS: '已支付', CLOSED: '已关闭', FAILED: '支付失败', CREATED: '生成中'
}[status] || status || '')
const payProvider = ref('WECHAT')
const onlinePay = ref(null)
const onlinePaying = ref(false)
let onlinePayTimer = null
const stopOnlinePoll = () => {
  if (onlinePayTimer) {
    clearInterval(onlinePayTimer)
    onlinePayTimer = null
  }
}
const pollOnlinePay = async () => {
  stopOnlinePoll()
  const outTradeNo = onlinePay.value?.outTradeNo
  if (!outTradeNo) return
  let times = 0
  const checkOnce = async () => {
    try {
      const data = await api.payStatus(outTradeNo)
      if (data) onlinePay.value = data
      if (data?.status === 'SUCCESS') {
        stopOnlinePoll()
        notify('支付成功，课时已发放')
        payOpen.value = false
        onlinePay.value = null
        const paidOrderId = payTarget.value?.id || null
        await Promise.all([loadOrders(), loadRefunds(), loadStudents()])
        // 详情抽屉还开着时同步刷新订单快照与收款/合同/发票记录，避免仍显示「去收款」
        if (paidOrderId) await syncDetailOrder(paidOrderId, data)
      } else if (['CLOSED', 'FAILED'].includes(data?.status)) {
        stopOnlinePoll()
      }
    } catch (e) { /* 轮询失败不打断，下一轮继续 */ }
  }
  onlinePayTimer = setInterval(async () => {
    times += 1
    if (times > 80) {
      stopOnlinePoll()
      return
    }
    await checkOnce()
  }, 3000)
}
const startNativePay = async (provider = 'WECHAT') => {
  if (!payTarget.value) return
  payProvider.value = provider
  onlinePaying.value = true
  try {
    onlinePay.value = await api.prepay({
      orderId: payTarget.value.id, channel: 'NATIVE', scene: 'PC', provider
    })
    pollOnlinePay()
  } catch (e) {
    notify(e.message)
  } finally {
    onlinePaying.value = false
  }
}
// 本地 mock：标记微信侧已付款并立即回调，走与真实回调一致的发课时链路
const mockOnlinePay = async () => {
  if (!onlinePay.value) return
  onlinePaying.value = true
  try {
    await api.mockPay({ outTradeNo: onlinePay.value.outTradeNo })
    await api.mockPayNotify({ outTradeNo: onlinePay.value.outTradeNo })
    await pollOnlinePay()
  } catch (e) {
    notify(e.message)
  } finally {
    onlinePaying.value = false
  }
}

const refundOpen = ref(false)
const refundTarget = ref(null)
const refundForm = reactive({ amount: 0, refundLessons: 0, reason: '' })
const quoteLoading = ref(false)
const refundQuoteData = ref(null)

const refunds = ref([])
const refundSummary = ref({})
const refundStatus = ref('ALL')
const refundStatusOptions = [
  { value: 'ALL', label: '全部' },
  { value: 'PENDING', label: '待审批' },
  { value: 'APPROVED', label: '已审批待退款' },
  { value: 'PROCESSING', label: '退款处理中' },
  { value: 'FAILED', label: '退款失败' },
  { value: 'ABNORMAL', label: '异常待核对' },
  { value: 'DONE', label: '已退款' },
  { value: 'REJECTED', label: '已驳回' }
]

const reviewOpen = ref(false)
const reviewTarget = ref(null)
const reviewForm = reactive({
  refundMethod: 'CASH', refundNo: '', amount: 0, refundLessons: 0, reviewRemark: '', reason: '', voucherUrl: ''
})

// 退费详情只读：申请金额与审批金额分开看，审批后金额被改过也能追溯原始申请
const refundDetailOpen = ref(false)
const refundDetail = ref(null)

const editOpen = ref(false)
const editTarget = ref(null)
const editForm = reactive({ courseId: null, lessons: 0, amount: 0, discount: 0, reason: '' })

const adjustOpen = ref(false)
const adjustForm = reactive({ type: 'GRANT', hours: 4, remark: '' })

const packageOpen = ref(false)
const packageForm = reactive({ name: '', courseId: null, totalHours: 48, expireDate: '', remark: '' })

// 订单详情：支付记录与合同 / 发票都在这里处理
const detailOpen = ref(false)
const detailOrder = ref(null)
const payments = ref([])
const orderContracts = ref([])
const orderInvoices = ref([])
const issueTarget = ref(null)
const issueForm = reactive({ invoiceNo: '', pdfUrl: '' })

// 赠课撤销：列表角标只看最新一条；详情里展示全部记录并支持校长审批
const revokeMap = ref({})
const orderRevokes = ref([])
const giftRevokeOpen = ref(false)
const giftRevokeForm = reactive({ lessons: 0, reason: '' })
const pendingRevoke = computed(() => orderRevokes.value.find((r) => r.status === 'PENDING'))
const canApproveRevoke = computed(() => ['BOSS', 'PLATFORM_ADMIN', 'FINANCE'].includes(auth.user?.role))
const revokeStatusLabel = (status) => ({ PENDING: '审批中', APPROVED: '已撤销', REJECTED: '已驳回' }[status] || status)
const revokeBadge = (revoke) => (revoke.status === 'PENDING' ? '撤销审批中'
  : (revoke.status === 'APPROVED' ? '已撤销赠课' : '撤销已驳回'))

const loadRevokeMap = async () => {
  if (!canRevokeGift.value) {
    revokeMap.value = {}
    return
  }
  try {
    const list = await api.giftRevokeList({})
    const map = {}
    // 后端按 id 倒序返回，同一订单保留最新一条
    for (const row of list || []) {
      if (!map[row.orderId]) map[row.orderId] = row
    }
    revokeMap.value = map
  } catch (e) {
    revokeMap.value = {}
  }
}

const loadOrderRevokes = async (orderId) => {
  try {
    orderRevokes.value = await api.giftRevokesOfOrder(orderId)
  } catch (e) {
    orderRevokes.value = []
  }
}

const openGiftRevoke = () => {
  giftRevokeForm.lessons = detailOrder.value?.lessons || 0
  giftRevokeForm.reason = ''
  giftRevokeOpen.value = true
}

const submitGiftRevoke = async () => {
  if (!detailOrder.value || !giftRevokeForm.reason) {
    notify('请填写撤销原因')
    return
  }
  saving.value = true
  try {
    await api.applyGiftRevoke(detailOrder.value.id, {
      lessons: Number(giftRevokeForm.lessons) || null,
      reason: giftRevokeForm.reason
    })
    giftRevokeOpen.value = false
    notify('撤销申请已提交，等待审批')
    await loadOrderRevokes(detailOrder.value.id)
    await Promise.all([loadOrders(), loadRevokeMap()])
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const reviewRevoke = async (revoke, approved) => {
  if (!window.confirm(approved
    ? `确认通过撤销 ${revoke.lessons} 课时？通过后会回收课时并冲减台账成本。`
    : '确认驳回该赠课撤销申请？')) return
  saving.value = true
  try {
    await api.reviewGiftRevoke(revoke.id, { approved, remark: approved ? '订单页审批通过' : '订单页驳回' })
    notify(approved ? '已通过撤销，课时与成本已冲减' : '已驳回撤销申请')
    if (detailOrder.value) {
      await loadOrderRevokes(detailOrder.value.id)
      await loadContracts(detailOrder.value.id)
      const refreshed = await loadOrders()
      if (refreshed) {
        const current = orders.value.find((o) => o.id === detailOrder.value.id)
        if (current) detailOrder.value = current
      }
      await loadRevokeMap()
    }
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openDetail = async (order) => {
  detailOrder.value = order
  detailOpen.value = true
  payments.value = []
  orderContracts.value = []
  orderInvoices.value = []
  orderRevokes.value = []
  issueTarget.value = null
  await Promise.all([loadPayments(order.id), loadContracts(order.id), loadInvoices(order.id),
    loadOrderRevokes(order.id)])
}

// 新版支付单（微信 APIv3 / 支付宝，pay_order）与旧版支付记录合并成同一张支付记录表
const normalizePayOrderRow = (p) => {
  const provider = p.provider || 'WECHAT'
  const toneMap = {
    SUCCESS: { status: 'PAID', statusLabel: '已支付', statusTone: 'tag-jade' },
    PREPAID: { status: 'PENDING', statusLabel: '待支付', statusTone: 'tag-amber' },
    CREATED: { status: 'PENDING', statusLabel: '待支付', statusTone: 'tag-amber' },
    CLOSED: { status: 'CLOSED', statusLabel: '已关闭', statusTone: 'tag-plain' },
    FAILED: { status: 'FAILED', statusLabel: '支付失败', statusTone: 'tag-amber' }
  }
  let st = toneMap[p.status] || { status: p.status || '', statusLabel: p.status || '未知', statusTone: 'tag-amber' }
  if (p.status === 'SUCCESS' && (p.refundStatus === 'REFUNDED' || Number(p.refunded || 0) >= Number(p.amount || 0))) {
    st = { status: 'REFUNDED', statusLabel: '已退款', statusTone: 'tag-plain' }
  } else if (p.status === 'SUCCESS' && (p.refundStatus === 'PARTIAL_REFUNDED' || Number(p.refunded || 0) > 0)) {
    st = { status: 'PARTIAL_REFUNDED', statusLabel: '部分退款', statusTone: 'tag-amber' }
  }
  return {
    id: `pay-${p.payOrderId}`,
    outTradeNo: p.outTradeNo,
    channel: provider,
    channelLabel: provider === 'ALIPAY' ? '支付宝' : '微信支付',
    payType: p.channel || '',
    amount: p.amount,
    status: st.status,
    statusLabel: st.statusLabel,
    statusTone: st.statusTone,
    createdAt: p.createdAt || p.paidAt || '',
    paidAt: p.paidAt || '',
    remark: p.tip || ''
  }
}

const loadPayments = async (orderId) => {
  const [legacy, unified] = await Promise.all([
    paymentApi.byOrder(orderId).catch(() => []),
    api.payOrdersOfOrder(orderId).catch(() => ({ payOrders: [] }))
  ])
  const legacyRows = (legacy || []).map((p) => ({
    ...p,
    statusTone: p.status === 'PAID' ? 'tag-jade'
      : (p.status === 'EXCEPTION' ? 'tag-cinnabar' : (p.status === 'REFUNDED' ? 'tag-plain' : 'tag-amber'))
  }))
  const unifiedRows = ((unified && unified.payOrders) || []).map(normalizePayOrderRow)
  // 新版在前、按单号去重，避免同一笔支付在新旧两套表里重复展示
  const seen = new Set()
  const merged = []
  for (const row of [...unifiedRows, ...legacyRows]) {
    const key = row.outTradeNo || String(row.id)
    if (seen.has(key)) continue
    seen.add(key)
    merged.push(row)
  }
  merged.sort((a, b) => String(b.createdAt || '').localeCompare(String(a.createdAt || '')))
  payments.value = merged
}
// 支付/收款成功后，若详情抽屉还开着，同步刷新订单快照与关联数据，避免仍显示「去收款」
const syncDetailOrder = async (orderId, hint = null) => {
  if (!detailOpen.value || !detailOrder.value || detailOrder.value.id !== orderId) return
  const current = orders.value.find((o) => o.id === orderId)
  if (current) {
    detailOrder.value = current
  } else if (hint) {
    // 当前筛选（如只看未收款）把已收清订单过滤掉时，用支付单回传的订单状态兜底更新详情
    const paid = Number(hint.orderPaid ?? detailOrder.value.paid) || 0
    const net = Number(detailOrder.value.netAmount || 0)
    detailOrder.value = {
      ...detailOrder.value,
      status: hint.orderStatus || detailOrder.value.status,
      paid,
      received: paid,
      unpaid: Math.max(0, net - paid),
      payMethod: hint.provider || detailOrder.value.payMethod,
      paidAt: hint.paidAt || detailOrder.value.paidAt
    }
  }
  await Promise.all([
    loadPayments(orderId),
    loadContracts(orderId),
    loadInvoices(orderId),
    loadOrderRevokes(orderId)
  ])
}
const loadContracts = async (orderId) => {
  try { orderContracts.value = await contractApi.byOrder(orderId) } catch (e) { orderContracts.value = [] }
}
const loadInvoices = async (orderId) => {
  try { orderInvoices.value = await invoiceApi.list({ orderId }) } catch (e) { orderInvoices.value = [] }
}

const payTypeLabel = (t) => ({ NATIVE: '扫码支付', H5: '手机网站支付', JSAPI: '公众号支付', OFFLINE: '线下收款', MOCK: '模拟支付' }[t] || t || '-')

// 生成合同：已签署的订单后端会拒绝，提示直接回显给校方
const generateContract = async () => {
  saving.value = true
  try {
    await contractApi.generate(detailOrder.value.id)
    await loadContracts(detailOrder.value.id)
    notify('合同已生成，家长可在家长端签署')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const viewContract = async (contract) => {
  try {
    // 先记 EXPORT 事件再打印；动作权限没开放时降级为普通查看，不阻断打印
    let detail
    try {
      detail = await contractApi.exportRecord(contract.id)
    } catch (e) {
      detail = await contractApi.detail(contract.id)
    }
    printHtmlDocument(detail.contentHtml, detail.title)
  } catch (e) {
    notify(e.message)
  }
}

// 合同时间线：生成 / 提交 / 签署 / 作废 / 重签 / 补充协议 / 删除 / 导出
const timelineOpen = ref(false)
const timelineContract = ref(null)
const timelineEvents = ref([])
const openTimeline = async (contract) => {
  try {
    timelineContract.value = contract
    timelineEvents.value = await contractApi.events(contract.id)
    timelineOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

// 历史赠课补发（单笔）：仅校长 / 平台管理员，原因必填
const backfillGift = async () => {
  const values = await askForm('历史赠课补发', [
    { key: 'reason', label: '补发原因', type: 'textarea', required: true,
      hint: '不少于 5 个字；补发只加课时，不新增台账、不改赠课成本' }
  ])
  if (!values) return
  saving.value = true
  try {
    const result = await giftBackfillApi.single(detailOrder.value.id, values.reason)
    notify(`已补发 ${result.lessons} 课时`)
    await loadOrders()
    const fresh = orders.value.find((o) => o.id === detailOrder.value.id)
    if (fresh) await openDetail(fresh)
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 草稿提交后家长才能签：DRAFT → PENDING_SIGN
const submitContract = async (contract) => {
  saving.value = true
  try {
    await contractApi.submit(contract.id)
    await loadContracts(detailOrder.value.id)
    notify('已提交签署，家长端可以签了')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 家长签署只给家长账号；校方线下签署 / 代签登记走 contract.sign 动作并必填原因
const counterSign = async (contract) => {
  const values = await askForm('校方代签登记', [
    { key: 'signerName', label: '签署人姓名', type: 'text', required: true, value: '' },
    { key: 'reason', label: '代签原因（不少于 5 个字）', type: 'textarea', required: true,
      value: '家长线下已签署纸质合同，校方代为登记' }
  ])
  if (!values) return
  saving.value = true
  try {
    await contractApi.counterSign(contract.id, { signerName: values.signerName }, values.reason)
    await loadContracts(detailOrder.value.id)
    notify('代签已登记，合同状态已更新')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 重签：旧版自动 VOID，生成新版 v+1，版本链保留；原因走页面内表单，便于留痕与自动化
const resignOpen = ref(false)
const voidOpen = ref(false)
const voidTarget = ref(null)
const voidReason = ref('')
const resignTarget = ref(null)
const resignForm = reactive({ reason: '合同内容变更' })

// 通用页面内表单：替换 window.prompt，字段声明式配置，必填项未填时禁用提交
const formOpen = ref(false)
const formTitle = ref('')
const formFields = ref([])
const formValues = reactive({})
let formResolver = null
const formInvalid = computed(() => formFields.value.some((f) => f.required
  && (formValues[f.key] === '' || formValues[f.key] === null || formValues[f.key] === undefined)))
const askForm = (title, fields) => new Promise((resolve) => {
  formTitle.value = title
  formFields.value = fields
  Object.keys(formValues).forEach((key) => delete formValues[key])
  fields.forEach((f) => { formValues[f.key] = f.value == null ? '' : f.value })
  formResolver = resolve
  formOpen.value = true
})
const submitForm = () => {
  formOpen.value = false
  const resolver = formResolver
  formResolver = null
  if (resolver) resolver({ ...formValues })
}
const cancelForm = () => {
  formOpen.value = false
  const resolver = formResolver
  formResolver = null
  if (resolver) resolver(null)
}

const openResign = (contract) => {
  resignTarget.value = contract
  resignForm.reason = '合同内容变更'
  resignOpen.value = true
}

const submitResign = async () => {
  if (!resignTarget.value || (resignForm.reason || '').trim().length < 5) {
    notify('请填写重签原因（不少于 5 个字）')
    return
  }
  saving.value = true
  try {
    await contractApi.resign(resignTarget.value.id, resignForm.reason)
    await loadContracts(detailOrder.value.id)
    resignOpen.value = false
    notify('已生成新版本合同，旧版已作废留痕')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 作废合同：退费或重签时使用；作废后可重新生成一份新的待签合同
// 作废：先用抽屉收集原因（必填 ≥5 字），再走动作权限的 reason 校验
const voidContract = (contract) => {
  voidTarget.value = contract
  voidReason.value = ''
  voidOpen.value = true
}

const submitVoid = async () => {
  if (!voidTarget.value) return
  const reason = (voidReason.value || '').trim()
  if (reason.length < 5) {
    notify('请填写作废原因（不少于 5 个字）')
    return
  }
  saving.value = true
  try {
    await contractApi.voidContract(voidTarget.value.id, reason)
    voidOpen.value = false
    await loadContracts(detailOrder.value.id)
    notify('合同已作废，可重新生成')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 前台代家长申请开票：金额默认取实收
const applyInvoice = async () => {
  saving.value = true
  try {
    await invoiceApi.apply({ orderId: detailOrder.value.id, amount: Number(detailOrder.value.paid) || 0 })
    await loadInvoices(detailOrder.value.id)
    notify('开票申请已提交')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openIssue = (invoice) => {
  issueTarget.value = invoice
  issueForm.invoiceNo = invoice.invoiceNo || ''
  issueForm.pdfUrl = invoice.pdfUrl || ''
}

const cancelIssue = () => {
  issueTarget.value = null
  issueForm.invoiceNo = ''
  issueForm.pdfUrl = ''
}

// 发票 PDF 先上传到文件服务，再把地址填进开具表单
const uploadInvoicePdf = async (event) => {
  const file = event.target.files?.[0]
  if (!file) return
  try {
    const result = await api.uploadFile(file)
    issueForm.pdfUrl = result?.url || ''
    notify('PDF 已上传')
  } catch (e) {
    notify(e.message)
  } finally {
    event.target.value = ''
  }
}

const submitIssue = async () => {
  if (!issueForm.invoiceNo.trim()) {
    notify('请填写发票号')
    return
  }
  saving.value = true
  try {
    await invoiceApi.issue(issueTarget.value.id, { ...issueForm })
    cancelIssue()
    await loadInvoices(detailOrder.value.id)
    notify('发票已开具')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const rejectInvoice = async (invoice) => {
  const values = await askForm('驳回开票申请', [
    { key: 'remark', label: '驳回原因（家长端可见）', type: 'textarea', required: true,
      value: '开票信息有误，请联系校区核对后再申请' }
  ])
  if (!values) return
  saving.value = true
  try {
    await invoiceApi.reject(invoice.id, values.remark)
    await loadInvoices(detailOrder.value.id)
    notify('已驳回该开票申请')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openPackage = () => {
  Object.assign(packageForm, { name: '', courseId: null, totalHours: 48, expireDate: '', remark: '' })
  packageOpen.value = true
}

const submitPackage = async () => {
  saving.value = true
  try {
    await api.createHourPackage({
      studentId: activeStudentId.value,
      courseId: packageForm.courseId || null,
      name: packageForm.name,
      totalHours: Number(packageForm.totalHours),
      expireDate: packageForm.expireDate || null,
      remark: packageForm.remark
    })
    notify('课包已创建')
    packageOpen.value = false
    hours.value = await api.lessonHours(activeStudentId.value)
    await loadOrders()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const statusOptions = [
  { value: 'ALL', label: '全部' },
  { value: 'UNPAID', label: '未收款' },
  { value: 'PARTIAL', label: '部分收款' },
  { value: 'PAID', label: '已收清' },
  { value: 'REFUNDED', label: '已退费' }
]
const payMethods = [
  { value: 'WECHAT', label: '微信' },
  { value: 'ALIPAY', label: '支付宝' },
  { value: 'CASH', label: '现金' },
  { value: 'CARD', label: '刷卡' },
  { value: 'TRANSFER', label: '银行转账' }
]
// 原路退回按原支付单自动识别微信 / 支付宝：审批通过后发起渠道退款，成功后才回收课时 / 处理合同
const refundMethods = [...payMethods, { value: 'WECHAT_ONLINE', label: '原路退回（微信/支付宝）' }]

const filteredStudents = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return students.value
  return students.value.filter((s) => `${s.name} ${s.parentName || ''}`.toLowerCase().includes(kw))
})

// 报名单待补录：只含「未定价且状态待补录」的 0 元报名单。
// 已收清 / 已退费 / 已取消 / 已正常定价但欠费的订单都不属于待补录，避免把
// 3600 元转化单和已收清 0 元单混进来
const enrollPending = computed(() => orders.value.filter((o) => (
  o.type === 'ENROLL'
  && o.pricingMode === 'PENDING_PRICING'
  && o.status === 'PENDING_PRICING'
)))
const displayOrders = computed(() => (enrollOnly.value ? enrollPending.value : orders.value))
const totalPages = computed(() => Math.max(1, Math.ceil(displayOrders.value.length / pageSize.value)))
const pagedOrders = computed(() => {
  const start = (page.value - 1) * pageSize.value
  return displayOrders.value.slice(start, start + pageSize.value)
})
const studentMatches = computed(() => {
  const kw = studentQuery.value.trim().toLowerCase()
  const list = kw
    ? students.value.filter((s) => `${s.name || ''} ${s.parentName || ''} ${s.parentPhone || ''}`.toLowerCase().includes(kw))
    : students.value.slice(0, 8)
  return list.slice(0, 20)
})
const resetPage = () => { page.value = 1 }
// 筛选或数据变化后页码越界时收回有效范围
watch(totalPages, (n) => { if (page.value > n) page.value = n })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}

const money = (value) => Number(value || 0).toFixed(2)
const typeLabel = (t) => ({ ENROLL: '报名', RENEW: '续费', RETAIL: '零售' }[t] || t)
const statusLabel = (s) => ({
  UNPAID: '未收款', PARTIAL: '部分收款', PAID: '已收清', REFUNDED: '已退费', CANCELLED: '已取消',
  PENDING_PRICING: '待补录', PENDING_GIFT: '赠课待审批'
}[s] || s)
const statusTone = (s) => ({
  UNPAID: 'tag-cinnabar', PARTIAL: 'tag-amber', PAID: 'tag-jade', REFUNDED: 'tag-plain', CANCELLED: 'tag-plain',
  PENDING_PRICING: 'tag-amber', PENDING_GIFT: 'tag-amber'
}[s] || 'tag-plain')

// 返回是否加载成功，供查询按钮判断是否提示「已刷新」
const loadOrders = async () => {
  loading.value = true
  loadError.value = ''
  try {
    const data = await api.orders({ status: status.value, from: range.from, to: range.to })
    orders.value = data.items || []
    summary.value = data.summary || {}
    await loadRevokeMap()
    return true
  } catch (e) {
    loadError.value = e.message || '网络异常，请检查网络后重试'
    // 失败时同步清空关联计数，避免「收费订单 0 / 退费台账 27」并存
    orders.value = []
    summary.value = {}
    refunds.value = []
    refundSummary.value = {}
    notify(loadError.value)
    return false
  } finally {
    loading.value = false
  }
}

const cancelEnroll = async (order) => {
  const values = await askForm('取消报名单', [
    { key: 'reason', label: '取消原因（不少于 5 个字）', type: 'textarea', required: true,
      value: '家长申请取消，未收款订单作废' }
  ])
  if (!values) return
  try {
    await api.cancelOrder(order.id, values.reason)
    notify('报名单已取消')
    await loadOrders()
  } catch (e) {
    notify(e.message)
  }
}

// 订单导出：与列表同筛选条件，CSV 由后端生成（order.export 动作控制显隐）
const exportOrdersCsv = async () => {
  try {
    await downloadCsv('/orders/export', `orders-${today().replace(/-/g, '')}.csv`,
      { status: status.value, from: range.from, to: range.to })
    notify('订单 CSV 已导出')
  } catch (e) {
    notify(e.message)
  }
}

// 查询按钮：带刷新中状态与被禁用效果，成功后统一提示
const refresh = async () => {
  if (refreshing.value) return
  const started = Date.now()
  refreshing.value = true
  page.value = 1
  try {
    const ok = await loadOrders()
    // 订单失败时不再单独拉退费台账，避免出现「收费订单 0 / 退费台账 27」的错位计数
    if (ok && canViewRefunds.value) await loadRefunds()
    if (ok) notify('已刷新')
  } finally {
    await holdMin(started)
    refreshing.value = false
  }
}

// 空态里的「恢复本月筛选」：把日期拨回本月并重新查询
const restoreRange = () => {
  range.from = monthStart()
  range.to = today()
  page.value = 1
  loadOrders()
}

const loadStudents = async () => {
  try {
    students.value = await api.students({})
  } catch (e) { /* ignore */ }
}

const switchHours = async () => {
  tab.value = 'hours'
  if (!students.value.length) await loadStudents()
  if (!activeStudentId.value && students.value.length) await selectStudent(students.value[0])
}

const selectStudent = async (student) => {
  activeStudentId.value = student.id
  try {
    hours.value = await api.lessonHours(student.id)
  } catch (e) {
    notify(e.message)
  }
}

const openCreateOrder = async () => {
  if (!students.value.length) await loadStudents()
  const preset = students.value.find((s) => s.id === activeStudentId.value)
  studentQuery.value = preset ? preset.name : ''
  studentListOpen.value = false
  Object.assign(orderForm, {
    studentId: activeStudentId.value, courseId: null, type: 'ENROLL', lessons: 96,
    amount: 0, discount: 0, paid: 0, payMethod: 'WECHAT', remark: '', addLessons: true, promotionId: null,
    pricingMode: '', standardUnitPrice: null
  })
  orderPriceSource.value = 'AUTO'
  orderPreview.value = []
  orderPreviewHint.value = ''
  orderOpen.value = true
  await loadOrderPreview()
}

// 学员 combobox：输入即过滤，未点选候选项时清空 studentId，避免提交到上一个学员
const onStudentInput = () => {
  studentListOpen.value = true
  orderForm.studentId = null
  orderForm.promotionId = null
  orderPreview.value = []
}
const pickOrderStudent = (student) => {
  orderForm.studentId = student.id
  studentQuery.value = student.name
  studentListOpen.value = false
  loadOrderPreview()
}

// 退费是破坏性操作：先二次确认，再打开退费申请
const confirmRefund = (order) => {
  if (!window.confirm(`确认为「${order.studentName}」发起退费？审批通过后会扣回课时并作废订单。`)) return
  openRefund(order)
}

// 下单页试算：按当前学员与应收金额拉出可用优惠，供开单人选择
const loadOrderPreview = async () => {
  const amount = Number(orderForm.amount) || 0
  orderPreview.value = []
  if (!orderForm.studentId || amount <= 0) {
    orderPreviewHint.value = '填写学员与应收金额后自动列出可用优惠'
    orderForm.promotionId = null
    return
  }
  try {
    const data = await promotionApi.preview({
      studentId: orderForm.studentId, amount, date: today()
    })
    orderPreview.value = data?.items || []
    orderPreviewHint.value = orderPreview.value.length
      ? `共 ${orderPreview.value.length} 个可用优惠，最优可优惠 ￥${money(data.bestDiscount)}，应付 ￥${money(data.payable)}`
      : '当前金额没有可用的优惠方案（方案需审批通过且在有效期内）'
    if (orderForm.promotionId && !orderPreview.value.some((p) => p.id === orderForm.promotionId)) {
      orderForm.promotionId = null
    }
  } catch (e) {
    orderPreviewHint.value = e.message
    orderForm.promotionId = null
  }
}

const submitOrder = async () => {
  // 0 元单必须先定性，否则后端会拒绝，页面提前给出明确提示
  const lessons = orderForm.type === 'RETAIL' ? 0 : (Number(orderForm.lessons) || 0)
  if (orderNet.value === 0 && lessons > 0 && !orderForm.pricingMode) {
    notify('0 元订单请先选择赠课、全额减免或待定价')
    return
  }
  const manualDiscount = orderForm.promotionId ? 0 : (Number(orderForm.discount) || 0)
  if (manualDiscount > 0 && (orderForm.reason || '').trim().length < 5) {
    notify('手工优惠需填写操作原因（不少于 5 个字）')
    return
  }
  saving.value = true
  try {
    const payload = {
      studentId: orderForm.studentId,
      courseId: orderForm.courseId || null,
      type: orderForm.type,
      lessons,
      amount: Number(orderForm.amount) || 0,
      // 选了优惠方案就由后端按方案算优惠，手工优惠不再传，避免口径重复
      discount: orderForm.promotionId ? 0 : (Number(orderForm.discount) || 0),
      paid: Number(orderForm.paid) || 0,
      payMethod: orderForm.payMethod,
      remark: orderForm.remark,
      addLessons: orderForm.type !== 'RETAIL' && orderForm.addLessons,
      promotionId: orderForm.promotionId || null,
      pricingMode: orderNet.value === 0 && lessons > 0 ? orderForm.pricingMode : 'NORMAL',
      standardUnitPrice: orderNet.value === 0 && orderForm.pricingMode === 'GIFT'
        ? (Number(orderForm.standardUnitPrice) || null) : null,
      reason: orderForm.reason || ''
    }
    const result = await api.createOrder(payload)
    notify(`已开单 ${result.orderNo}`)
    orderOpen.value = false
    await Promise.all([loadOrders(), loadStudents()])
    if (activeStudentId.value === orderForm.studentId) await selectStudent({ id: activeStudentId.value })
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openEdit = (order) => {
  editTarget.value = order
  Object.assign(editForm, {
    courseId: order.courseId || null,
    lessons: order.lessons || 0,
    amount: Number(order.amount) || 0,
    discount: Number(order.discount) || 0,
    reason: ''
  })
  editOpen.value = true
}

// 0 元单三分类：补录 / 转赠课审批 / 全额减免，禁止直接改金额为 0
const applyGift = async (order) => {
  const values = await askForm('转赠课审批', [
    { key: 'price', label: '标准课时单价（元/课时）', type: 'number', value: order.standardUnitPrice || '',
      hint: '留空取课程标准价；课程未配置标准价时必填，赠课成本 = 标准价 × 课时' },
    { key: 'remark', label: '申请说明', type: 'text', value: '转为赠课' }
  ])
  if (!values) return
  try {
    await api.applyGift(order.id, {
      standardUnitPrice: values.price === '' ? null : Number(values.price),
      remark: values.remark || '转为赠课'
    })
    notify('已提交赠课审批')
    await loadOrders()
  } catch (e) {
    notify(e.message)
  }
}

const reviewGift = async (order, approved) => {
  const values = await askForm(approved ? '通过赠课审批' : '驳回赠课申请', [
    { key: 'reason', label: '审批原因（不少于 5 个字）', type: 'textarea', required: true,
      value: approved ? '符合赠课条件，审批通过' : '不符合赠课条件，予以驳回' },
    { key: 'remark', label: approved ? '审批备注' : '驳回原因', type: 'textarea', required: !approved,
      value: approved ? '' : '不符合赠课条件' }
  ])
  if (!values) return
  try {
    await api.reviewGift(order.id, { approved, remark: values.remark, reason: values.reason })
    notify(approved ? '赠课已通过，课时已发放' : '已驳回赠课申请')
    await loadOrders()
  } catch (e) {
    notify(e.message)
  }
}

const waiveOrder = async (order) => {
  const values = await askForm('转为全额减免', [
    { key: 'amount', label: '减免前原价（元）', type: 'number', required: true, value: order.amount || '',
      hint: '减免额 = 原价，家长实付 0 元，课时正常发放' }
  ])
  if (!values) return
  if (!Number(values.amount)) {
    notify('请填写大于 0 的原价')
    return
  }
  try {
    await api.waiveOrder(order.id, { amount: Number(values.amount), remark: '转为全额减免' })
    notify('已转为全额减免，课时已发放')
    await loadOrders()
  } catch (e) {
    notify(e.message)
  }
}

const submitEdit = async () => {
  if ((editForm.reason || '').trim().length < 5) {
    notify('请填写修改原因（不少于 5 个字）')
    return
  }
  saving.value = true
  try {
    await api.updateOrder(editTarget.value.id, { ...editForm })
    const net = Number(editForm.amount || 0) - Number(editForm.discount || 0)
    notify(net <= 0 ? '订单已补录，0 元单已直接发放课时' : '订单已补录，收款到账后自动发课时')
    editOpen.value = false
    await loadOrders()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const packageLabel = (s) => ({ ACTIVE: '进行中', EXHAUSTED: '已用完', PENDING: '待激活', REFUNDED: '已退单' }[s] || '已过期')
const packageTone = (s) => ({ ACTIVE: 'tag-jade', PENDING: 'tag-amber', REFUNDED: 'tag-plain' }[s] || 'tag-plain')

const openPay = async (order) => {
  payTarget.value = order
  payForm.amount = Number(order.unpaid) || 0
  payForm.payMethod = order.payMethod || 'WECHAT'
  payForm.promotionId = null
  payPreview.value = []
  payPreviewHint.value = ''
  payOpen.value = true
  // 每次打开收款抽屉重置上一笔扫码单，避免拿旧二维码继续收款
  stopOnlinePoll()
  onlinePay.value = null
  payProvider.value = payChannels.value?.wechatNative ? 'WECHAT' : 'ALIPAY'
  payTab.value = onlineAvailable.value ? 'online' : 'offline'
  // 收银台按订单所属校区显示可用通道：该校区未配置时只保留线下收款
  loadPayPreview()
  await loadPayChannels(order)
  // 通道按当前订单校区读取完成后，在线可用默认落在「线上收款」，否则落在「线下收款」
  if (payTarget.value?.id === order?.id) payTab.value = onlineAvailable.value ? 'online' : 'offline'
}

let payChannelsSeq = 0
const loadPayChannels = async (order) => {
  const seq = ++payChannelsSeq
  let data = {}
  try {
    data = (await api.payChannels({ orderId: order?.id })) || {}
  } catch (e) {
    data = {}
  }
  if (seq !== payChannelsSeq) return
  payChannels.value = data
  payProvider.value = data?.wechatNative ? 'WECHAT' : (data?.alipay ? 'ALIPAY' : 'WECHAT')
}

// 收款时补选优惠：重新折算应收并把本次收款改成新的欠费金额
const loadPayPreview = async () => {
  const order = payTarget.value
  payPreview.value = []
  if (!order || Number(order.discount) > 0) return
  if (!(Number(order.amount) > 0)) {
    payPreviewHint.value = '本单原价为 0，没有可用的优惠方案'
    return
  }
  try {
    const data = await promotionApi.preview({
      studentId: order.studentId, amount: Number(order.amount), date: today()
    })
    payPreview.value = data?.items || []
    payPreviewHint.value = payPreview.value.length
      ? `共 ${payPreview.value.length} 个可用优惠，最优可优惠 ￥${money(data.bestDiscount)}`
      : '当前金额没有可用的优惠方案'
    if (payForm.promotionId) {
      const picked = payPreview.value.find((p) => p.id === payForm.promotionId)
      if (!picked) {
        payForm.promotionId = null
      } else {
        const net = Math.max(0, Number(order.amount) - Number(picked.discount))
        payForm.amount = Math.max(0, net - Number(order.paid))
      }
    }
  } catch (e) {
    payPreviewHint.value = e.message
    payForm.promotionId = null
  }
}

const submitPay = async () => {
  saving.value = true
  try {
    const orderId = payTarget.value?.id
    await api.payOrder(payTarget.value.id, {
      amount: Number(payForm.amount) || 0,
      payMethod: payForm.payMethod,
      promotionId: payForm.promotionId || null
    })
    notify('收款已记录')
    payOpen.value = false
    await loadOrders()
    if (orderId) await syncDetailOrder(orderId)
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openRefund = async (order) => {
  refundTarget.value = order
  refundForm.amount = 0
  refundForm.refundLessons = 0
  refundForm.reason = ''
  refundQuoteData.value = null
  refundOpen.value = true
  quoteLoading.value = true
  try {
    const quote = await api.refundQuote(order.id)
    refundQuoteData.value = quote
    refundForm.amount = Number(quote.suggestedAmount) || 0
    refundForm.refundLessons = Number(quote.remainingLessons) || 0
  } catch (e) {
    notify(e.message)
  } finally {
    quoteLoading.value = false
  }
}

const submitRefund = async () => {
  saving.value = true
  try {
    await api.refundOrder(refundTarget.value.id, {
      amount: Number(refundForm.amount) || 0,
      refundLessons: Number(refundForm.refundLessons) || 0,
      reason: refundForm.reason
    })
    notify('退费申请已提交，待校长审批')
    refundOpen.value = false
    await loadRefunds()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const methodLabel = (m) => ((refundMethods.find((x) => x.value === m) || {}).label || m)

// 历史退费单缺退款方式 / 凭证号：财务在这里回填后才允许日结
const REFUND_METHODS = [
  { value: 'WECHAT', label: '微信' }, { value: 'ALIPAY', label: '支付宝' },
  { value: 'CASH', label: '现金' }, { value: 'CARD', label: '刷卡' }, { value: 'TRANSFER', label: '转账' }
]
const backfillRefundRow = async (row) => {
  const values = await askForm('回填退款信息', [
    { key: 'refundMethod', label: '退款方式', type: 'select', required: true,
      value: row.refundMethod || 'WECHAT', options: REFUND_METHODS },
    { key: 'refundNo', label: '退款凭证号 / 流水号', type: 'text', value: row.refundNo || '',
      hint: '现金可不填，电子渠道必须填写' }
  ])
  if (!values) return
  const normalized = String(values.refundMethod || '').trim().toUpperCase()
  if (!['WECHAT', 'ALIPAY', 'CASH', 'CARD', 'TRANSFER'].includes(normalized)) {
    notify('退款方式不合法')
    return
  }
  const refundNo = normalized === 'CASH' ? '' : String(values.refundNo || '').trim()
  if (normalized !== 'CASH' && !refundNo) {
    notify('电子渠道必须填写退款凭证号')
    return
  }
  try {
    await api.backfillRefund(row.id, { refundMethod: normalized, refundNo })
    notify('退款信息已回填')
    await loadRefunds()
  } catch (e) {
    notify(e.message)
  }
}
const refundLabel = (s) => ({
  PENDING: '待审批', APPROVED: '已审批待退款', PROCESSING: '退款处理中',
  FAILED: '退款失败', ABNORMAL: '异常待核对', DONE: '已退款', REJECTED: '已驳回'
}[s] || s)
const refundTone = (s) => ({
  PENDING: 'tag-amber', APPROVED: 'tag-amber', PROCESSING: 'tag-amber',
  FAILED: 'tag-cinnabar', ABNORMAL: 'tag-cinnabar', DONE: 'tag-jade', REJECTED: 'tag-plain'
}[s] || 'tag-plain')
const payRefundStatusLabel = (s) => ({
  CREATED: '处理中', PROCESSING: '退款处理中', SUCCESS: '退款成功', FAILED: '退款失败', ABNORMAL: '退款异常'
}[s] || s)

const loadRefunds = async () => {
  try {
    // 台账展示全部退费历史，不跟订单列表的日期筛选走，避免当月无退费时显示 0
    const data = await api.refunds({ status: refundStatus.value, page: 1, size: 100 })
    refunds.value = data.items || []
    refundSummary.value = data.summary || {}
    return true
  } catch (e) {
    // 与订单列表保持同一口径：失败时两边都归零并展示错误态
    refunds.value = []
    refundSummary.value = {}
    loadError.value = e.message || '退费台账加载失败'
    notify(loadError.value)
    return false
  }
}

const switchRefunds = () => {
  tab.value = 'refunds'
  loadRefunds()
}

// 退费详情：拉到单条的申请 / 审批 / 退款流水，审批改过金额时两列都能看到
const openRefundDetail = async (record) => {
  try {
    refundDetail.value = await api.refundDetail(record.id)
    refundDetailOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

const openReview = (record) => {
  reviewTarget.value = record
  reviewForm.amount = Number(record.amount) || 0
  reviewForm.refundLessons = Number(record.lessons) || 0
  reviewForm.refundMethod = record.refundMethod || 'CASH'
  reviewForm.refundNo = record.refundNo || ''
  reviewForm.reviewRemark = ''
  reviewForm.reason = ''
  reviewForm.voucherUrl = record.voucherUrl || ''
  reviewOpen.value = true
}

const uploadRefundVoucher = async (event) => {
  const file = event.target.files?.[0]
  if (!file) return
  try {
    const result = await api.uploadFile(file)
    reviewForm.voucherUrl = result?.url || ''
    notify('退款凭证已上传')
  } catch (e) {
    notify(e.message)
  } finally {
    event.target.value = ''
  }
}

const submitReview = async (status) => {
  if ((reviewForm.reason || '').trim().length < 5) {
    notify('请填写审批原因（不少于 5 个字）')
    return
  }
  saving.value = true
  try {
    const res = await api.reviewRefund(reviewTarget.value.id, {
      status,
      amount: Number(reviewForm.amount) || 0,
      refundLessons: Number(reviewForm.refundLessons) || 0,
      refundMethod: reviewForm.refundMethod,
      refundNo: reviewForm.refundNo,
      reviewRemark: reviewForm.reviewRemark,
      reason: reviewForm.reason,
      voucherUrl: reviewForm.voucherUrl
    })
    if (status === 'REJECTED') {
      notify('已驳回该退费申请')
    } else if (res?.refundPending) {
      if (res.refundError) {
        notify(`退费已通过，但发起退款失败：${res.refundError}。可在退费台账点「重试退款」`)
      } else if (res.refundStatus === 'SUCCESS') {
        notify('退费已通过，退款成功，课时与合同已处理')
      } else if (res.refundStatus === 'PROCESSING') {
        notify('退费已通过，退款处理中；渠道退款成功后自动回收课时')
      } else {
        notify(`退费已通过，退款状态：${refundLabel(res.refundStatus || '')}`)
      }
    } else {
      notify('退费已通过，课时已扣回')
    }
    reviewOpen.value = false
    await Promise.all([loadRefunds(), loadOrders(), loadStudents()])
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

// 重试 / 刷新退款状态：失败重试复用同一退款单号；处理中会主动查询微信退款状态
const retryRefund = async (record) => {
  if (!window.confirm(`确认对「${record.studentName || ''}」的退费单重新发起 / 刷新退款状态？`)) return
  saving.value = true
  try {
    const res = await api.executeRefund(record.id)
    const st = res?.status || ''
    if (res?.recycleError) {
      notify(`退款已成功，但权益回收失败：${res.recycleError}（系统会自动补偿）`)
    } else if (st === 'SUCCESS') {
      notify('退款成功，课时与合同已处理')
    } else if (st === 'PROCESSING') {
      notify('退款处理中，渠道成功后自动回收课时')
    } else if (st === 'ABNORMAL') {
      notify(`退款异常：${res?.failReason || '请到微信商户平台核对处理'}`)
    } else {
      notify(`退款未成功：${res?.failReason || '可在退费台账重试或改为线下退款'}`)
    }
    await Promise.all([loadRefunds(), loadOrders(), loadStudents()])
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const openAdjust = (type) => {
  adjustForm.type = type
  adjustForm.hours = type === 'GRANT' ? 4 : -1
  adjustForm.remark = ''
  adjustOpen.value = true
}

const submitAdjust = async () => {
  saving.value = true
  try {
    hours.value = await api.adjustLessonHours({
      studentId: activeStudentId.value,
      hours: Number(adjustForm.hours),
      type: adjustForm.type,
      remark: adjustForm.remark
    })
    notify('课时已更新')
    adjustOpen.value = false
    await loadStudents()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  // 试听转化后跳转过来：直接展示报名单待补录，并把时间范围放宽到近 3 个月
  if (route.query.filter === 'ENROLL_UNPAID') {
    enrollOnly.value = true
    const from = new Date()
    from.setDate(from.getDate() - 90)
    range.from = from.toISOString().slice(0, 10)
  }
  // 待办「去处理」跳转：?tab=refund&refundId=123 直接打开退费台账的审批抽屉（字段完整，一次通过）
  const wantRefund = String(route.query.tab || '') === 'refund'
  // 先订单后退费：订单失败时两处计数一起归零，不出现 0 与 27 并存
  const ok = await loadOrders()
  if (ok && canViewRefunds.value) {
    await loadRefunds()
    if (wantRefund) {
      tab.value = 'refunds'
      const refundId = Number(route.query.refundId || 0)
      const record = refundId ? refunds.value.find((item) => Number(item.id) === refundId) : null
      if (record) openReview(record)
    }
  }
  await loadStudents()
  api.payChannels().then((data) => { payChannels.value = data || {} }).catch(() => {})
  try {
    courses.value = await api.courses()
  } catch (e) { /* ignore */ }
})

onUnmounted(stopOnlinePoll)
</script>

<style scoped>
.hours-grid { display: grid; grid-template-columns: 320px minmax(0, 1fr); gap: 12px; align-items: start; }
@media (max-width: 1080px) { .hours-grid { grid-template-columns: 1fr; } }
.stu-list { margin-top: 8px; display: flex; flex-direction: column; gap: 6px; max-height: 620px; overflow-y: auto; }
.stu-item { display: flex; align-items: center; gap: 8px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 8px 10px; background: var(--card); text-align: left; cursor: pointer; }
.stu-item.on { border-color: var(--pine); background: var(--jade-soft); }
.stu-meta { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 1px; }
.mini { background: var(--paper); border-radius: var(--r-sm); padding: 10px 12px; display: flex; flex-direction: column; gap: 2px; }
.mini b { font-size: 22px; color: var(--pine-deep); }
.cls-title { font-size: 15.5px; }
.quote-box { background: var(--paper); border: 1px dashed var(--line-2); border-radius: var(--r-sm); padding: 10px 12px; }
/* 学员搜索候选：浮层限制高度，避免撑高抽屉 */
.combo-list { margin-top: 4px; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--card); max-height: 220px; overflow-y: auto; box-shadow: var(--shadow-1); }
.combo-item { display: flex; flex-direction: column; gap: 2px; width: 100%; text-align: left; padding: 8px 11px; border: 0; background: transparent; color: var(--ink); }
.combo-item:hover, .combo-item.on { background: var(--c-surface-2); }
.combo-item b { font-size: 13px; }
.combo-item span { font-size: 11.5px; color: var(--ink-3); }
.combo-empty { padding: 10px 11px; font-size: 12px; color: var(--ink-3); }
/* 收款抽屉：线上（二维码）/ 线下（登记）两个 tab */
.pay-tabs { display: flex; gap: 6px; padding: 4px; background: var(--paper); border: 1px solid var(--line); border-radius: 10px; }
.pay-tab { flex: 1; border: 0; background: transparent; border-radius: var(--r-sm); padding: 8px 10px; cursor: pointer; color: var(--ink-3); display: flex; flex-direction: column; align-items: center; gap: 2px; }
.pay-tab b { font-size: 13.5px; font-weight: 600; }
.pay-tab-sub { font-size: 11px; }
.pay-tab.on { background: var(--card); color: var(--pine-deep); box-shadow: var(--shadow-1); }
.pay-tab.on .pay-tab-sub { color: var(--pine-deep); opacity: 0.8; }
.pay-channel-row { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.pay-channel-btn { min-width: 132px; }
.online-pay-box { display: flex; flex-direction: column; align-items: center; padding: 14px 12px; border: 1px dashed var(--line-2); border-radius: 10px; background: var(--paper); text-align: center; }
.online-qr { width: 200px; height: 200px; border: 1px solid var(--line); border-radius: 8px; background: #fff; }
</style>
