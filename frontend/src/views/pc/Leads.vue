<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h2 class="page-title">线索池</h2>
        <div class="page-sub">{{ headerSub }}</div>
      </div>
      <div class="page-actions">
        <input v-model="keyword" class="input lead-search" placeholder="搜索孩子 / 家长 / 手机号" @keyup.enter="search" />
        <button class="btn btn-sm" @click="customerOpen = true"><Icon name="work" :size="14" /> 客户联系</button>
        <button class="btn btn-sm" :disabled="loading || refreshing" :aria-busy="loading || refreshing" @click="refresh">
          <span v-if="loading || refreshing" class="spin" aria-hidden="true"></span>
          <Icon name="refresh" :size="14" /> {{ loading || refreshing ? '刷新中…' : '刷新' }}
        </button>
        <button class="btn btn-primary btn-sm" @click="openCreate"><Icon name="plus" :size="14" /> 新增线索</button>
      </div>
    </div>

    <div class="row" style="margin-bottom: 10px">
      <div class="chip-tabs">
        <button :class="{ on: pool === 'PUBLIC' }" @click="setPool('PUBLIC')">公海可认领 ({{ stats.publicClaimable ?? stats.publicCount ?? 0 }})</button>
        <button :class="{ on: pool === 'MINE' }" @click="setPool('MINE')">我的 ({{ stats.mineCount || 0 }})</button>
        <button :class="{ on: pool === 'ALL' }" @click="setPool('ALL')">全部 ({{ stats.total || 0 }})</button>
      </div>
      <span class="spacer"></span>
      <button class="btn btn-sm" v-action="'lead.export'" @click="exportLeadsCsv">导出线索</button>
      <span v-if="stats.claimLimit" class="small muted">今日已认领 {{ stats.todayClaimed || 0 }} / {{ stats.claimLimit }}</span>
    </div>

    <div class="row" style="margin-bottom: 14px">
      <div class="chip-tabs">
        <button v-for="tab in stages" :key="tab.value" :class="{ on: stage === tab.value }" @click="setStage(tab.value)">
          {{ tab.label }}
        </button>
      </div>
    </div>

    <div class="card pad-sm">
      <div class="table-wrap only-pc lead-table-scroll table-scroll">
        <table class="table">
          <thead>
            <tr>
              <th scope="col">孩子</th>
              <th scope="col">家长 / 电话</th>
              <th scope="col">来源</th>
              <th scope="col">阶段</th>
              <th scope="col">意向</th>
              <th scope="col">意向分 / 曲线</th>
              <th scope="col">下次跟进</th>
              <th scope="col">负责人</th>
              <th scope="col"></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="lead in items" :key="lead.id" @click="openLead(lead)">
              <td>
                <span class="name">{{ lead.childName }}</span>
                <span v-if="lead.overdue" class="tag tag-cinnabar" style="margin-left: 6px">逾期 {{ lead.overdueDays }} 天</span>
                <span v-else-if="lead.dueToday" class="tag tag-amber" style="margin-left: 6px">今日跟进</span>
                <span v-else-if="lead.firstResponse" class="tag tag-plain" style="margin-left: 6px">待首响</span>
              </td>
              <td>{{ lead.parentName }}<br><span class="small muted mono">{{ lead.phone }}</span></td>
              <td><span class="tag tag-plain">{{ sourceName(lead.source) }}</span></td>
              <td><span class="tag" :class="stageClass(lead.stage)">{{ stageName(lead.stage) }}</span></td>
              <td><span class="tag" :class="lead.intentLevel === 'A' ? 'tag-cinnabar' : 'tag-plain'">{{ lead.intentLevel }} 级</span></td>
              <td>
                <div class="score-cell clickable" title="查看成交意向曲线" @click.stop="openCurve(lead)">
                  <b class="mono score-text" :class="scoreClass(lead.intentScore)">{{ lead.intentScore || 0 }}</b>
                  <svg v-if="(lead.intentTrend || []).length > 1" class="spark" viewBox="0 0 44 18" preserveAspectRatio="none">
                    <polyline :points="sparkPoints(lead.intentTrend)" fill="none"
                              :stroke="lead.intentScore >= 80 ? 'var(--cinnabar)' : lead.intentScore >= 65 ? 'var(--amber)' : 'var(--ink-3)'"
                              stroke-width="1.4" vector-effect="non-scaling-stroke" />
                  </svg>
                  <svg v-else-if="(lead.intentTrend || []).length === 1" class="spark" viewBox="0 0 8 18">
                    <circle cx="4" cy="9" r="2.4" fill="var(--cinnabar)" />
                  </svg>
                  <span v-else class="score-hint">看曲线</span>
                </div>
              </td>
              <td class="small">{{ lead.nextFollowDate || '—' }}</td>
              <td class="small">
                <span v-if="lead.inPool" class="tag tag-amber">公海</span>
                <template v-else>{{ lead.ownerName || '—' }}</template>
              </td>
              <td @click.stop>
                <button v-if="lead.inPool" class="btn btn-sm btn-pine" @click="claim(lead)">认领</button>
                <button v-else-if="lead.ownerId === myId" class="btn btn-sm btn-ghost" @click="release(lead)">释放</button>
              </td>
            </tr>
            <tr v-if="!items.length"><td colspan="9">
              <div class="empty">
                <template v-if="permissionDenied"><b>当前角色无权限查看该数据</b>线索池仅校长、招生顾问与平台管理员可查看</template>
                <template v-else><b>没有符合条件的线索</b>换个筛选条件，或到公海认领一条</template>
              </div>
            </td></tr>
          </tbody>
        </table>
      </div>

      <div class="lead-cards">
        <button v-for="lead in items" :key="lead.id" class="lead-card" @click="openLead(lead)">
          <div class="lc-top">
            <b>{{ lead.childName }}</b>
            <span v-if="lead.overdue" class="tag tag-cinnabar">逾期 {{ lead.overdueDays }} 天</span>
            <span v-else-if="lead.dueToday" class="tag tag-amber">今日跟进</span>
            <span v-else-if="lead.firstResponse" class="tag tag-plain">待首响</span>
            <span class="spacer"></span>
            <span class="tag" :class="stageClass(lead.stage)">{{ stageName(lead.stage) }}</span>
          </div>
          <div class="lc-line">{{ lead.parentName }} · <span class="mono">{{ lead.phone }}</span></div>
          <div class="lc-meta">
            <span class="tag tag-plain">{{ sourceName(lead.source) }}</span>
            <span class="tag" :class="lead.intentLevel === 'A' ? 'tag-cinnabar' : 'tag-plain'">{{ lead.intentLevel }} 级</span>
            <span class="score-cell" @click.stop="openCurve(lead)">
              <span class="score-text mono" :class="scoreClass(lead.intentScore)">{{ lead.intentScore || 0 }} 分</span>
              <svg v-if="(lead.intentTrend || []).length > 1" class="spark" viewBox="0 0 44 18" preserveAspectRatio="none">
                <polyline :points="sparkPoints(lead.intentTrend)" fill="none"
                          :stroke="lead.intentScore >= 80 ? 'var(--cinnabar)' : lead.intentScore >= 65 ? 'var(--amber)' : 'var(--ink-3)'"
                          stroke-width="1.4" vector-effect="non-scaling-stroke" />
              </svg>
              <svg v-else-if="(lead.intentTrend || []).length === 1" class="spark" viewBox="0 0 8 18">
                <circle cx="4" cy="9" r="2.4" fill="var(--cinnabar)" />
              </svg>
              <span v-else class="score-hint">看曲线</span>
            </span>
            <span class="tag tag-amber" v-if="lead.inPool">公海</span>
            <span class="spacer"></span>
            <span class="small muted">{{ lead.inPool ? '待认领' : (lead.ownerName || '') }}</span>
          </div>
          <div class="row" style="margin-top: 2px" @click.stop>
            <button v-if="lead.inPool" class="btn btn-sm btn-pine" @click="claim(lead)">认领到我的私海</button>
            <button v-else-if="lead.ownerId === myId" class="btn btn-sm btn-ghost" @click="release(lead)">释放到公海</button>
          </div>
        </button>
        <div v-if="!items.length" class="empty">
          <template v-if="permissionDenied"><b>当前角色无权限查看该数据</b>线索池仅校长、招生顾问与平台管理员可查看</template>
          <template v-else><b>没有符合条件的线索</b>换个筛选条件，或到公海认领一条</template>
        </div>
      </div>

      <!-- 服务端分页：默认 20 条/页，避免一次平铺全部线索 -->
      <div v-if="total > 0" class="lead-pager">
        <span class="small muted">共 {{ total }} 条 · 第 {{ page }} / {{ totalPages }} 页</span>
        <span class="spacer"></span>
        <select v-model.number="pageSize" class="select pager-size" aria-label="每页条数" @change="changePageSize">
          <option :value="20">20 条/页</option>
          <option :value="50">50 条/页</option>
          <option :value="100">100 条/页</option>
        </select>
        <button class="btn btn-sm" :disabled="page <= 1 || loading" @click="changePage(page - 1)">上一页</button>
        <button class="btn btn-sm" :disabled="page >= totalPages || loading" @click="changePage(page + 1)">下一页</button>
      </div>
    </div>

    <!-- 线索详情 -->
    <Drawer :open="detailOpen" title="线索详情" width="640px" @close="detailOpen = false">
      <div v-if="current" class="stack lead-detail">
        <span ref="detailTop" class="lead-detail-anchor"></span>
        <div class="lead-sticky">
          <div class="lead-summary-main">
            <div class="avatar lg lead-avatar" :style="{ background: 'var(--pine)' }">{{ current.childName?.slice(0, 1) }}</div>
            <div class="lead-identity">
              <div class="lead-name-row">
                <b class="lead-name">{{ current.childName }}</b>
                <div class="status-pill" :class="stageTone(current.stage)" title="点击修改阶段">
                  <select v-model="editStage" aria-label="阶段" @change="saveStage">
                    <option v-for="s in stages.filter(x => x.value !== 'ALL')" :key="s.value" :value="s.value">{{ s.label }}</option>
                  </select>
                </div>
                <div class="status-pill intent-pill" :class="intentTone(current.intentLevel)" title="点击修改意向等级">
                  <span class="pill-caption">意向</span>
                  <select v-model="editIntent" aria-label="意向等级" @change="saveStage">
                    <option value="A">A · 高</option><option value="B">B · 中</option>
                    <option value="C">C · 低</option><option value="D">D · 观望</option>
                  </select>
                </div>
                <span class="score-chip" :class="scoreClass(current.intentScore)">{{ current.intentScore || 0 }} 分</span>
                <span class="tag" :class="current.inPool ? 'tag-amber' : 'tag-jade'">
                  {{ current.inPool ? '公海 · 待认领' : '私海 · ' + (current.ownerName || '我') }}
                </span>
                <span v-if="current.dormantFlag === 1" class="tag tag-cinnabar">
                  沉睡中 · {{ current.dormantType === 'TRIAL' ? '试听未转化' : '长期未跟进' }}
                </span>
                <span v-else-if="current.wakeCount" class="tag tag-amber">已唤醒 {{ current.wakeCount }} 次</span>
                <span v-if="current.studentId" class="tag tag-jade">已转学员 #{{ current.studentId }}</span>
              </div>
              <div class="lead-meta-line">
                <span class="lead-parent">{{ current.parentName || '未填家长' }}</span>
                <span class="meta-sep">·</span>
                <a v-if="current.phone" :href="'tel:' + current.phone" class="lead-phone-link mono" title="点击拨号">
                  <Icon name="phone" :size="12" /> {{ current.phone }}
                </a>
                <span v-else class="muted">未填电话</span>
                <template v-if="!current.inPool && current.claimedAt">
                  <span class="meta-sep">·</span>
                  <span class="muted">认领于 {{ (current.claimedAt || '').slice(0, 10) }}</span>
                </template>
              </div>
            </div>
          </div>
          <div class="lead-toolbar">
            <div class="lead-toolbar-history">
              <div v-if="current.phoneHistory && current.phoneHistory.length" class="phone-history">
                <span class="phone-history-title">历史号码</span>
                <div class="phone-history-list">
                  <a v-for="(h, idx) in current.phoneHistory" :key="idx" class="phone-history-chip"
                     :href="'tel:' + h.phone" :title="'拨打历史号码 ' + h.phone">
                    <Icon name="phone" :size="11" />
                    <span class="phone-history-number mono">{{ h.phone }}</span>
                    <span class="phone-history-time">{{ h.changedAt || '时间未知' }} 停用</span>
                  </a>
                </div>
              </div>
            </div>
            <div class="lead-quick-actions">
              <a v-if="current.phone" :href="'tel:' + current.phone" class="btn btn-sm btn-pine">
                <Icon name="phone" :size="14" /> 拨号
              </a>
              <button type="button" class="btn btn-sm" @click="openEditInfo">编辑资料</button>
              <button type="button" class="btn btn-sm" @click="commOpen = true">沟通记录</button>
              <details class="lead-more">
                <summary class="btn btn-sm">更多</summary>
                <div class="lead-more-pop">
                  <button type="button" @click="scrollToCurve">查看意向曲线</button>
                  <button v-if="current.inPool" type="button" @click="claimCurrent">认领到我的私海</button>
                  <button v-else-if="canReleaseCurrent" type="button" @click="releaseCurrent">释放到公海</button>
                  <button v-if="!current.studentId" type="button" @click="openConvert">转为学员</button>
                </div>
              </details>
            </div>
          </div>
          <div v-if="current.remark" class="lead-remark" :title="current.remark">备注：{{ current.remark }}</div>
        </div>

        <div class="lead-focus">
          <div class="lead-focus-grid">
            <div class="lead-focus-item">
              <span>下次跟进</span>
              <b :class="{ overdue: nextFollowOverdue }">{{ current.nextFollowDate || '未设置' }}</b>
            </div>
            <div class="lead-focus-item">
              <span>最近通话</span>
              <b>{{ lastCall ? resultName(lastCall.result) + ' · ' + (lastCall.callAt || '').slice(5, 16) : '暂无记录' }}</b>
            </div>
            <div class="lead-focus-item lead-focus-ai">
              <span>下一步动作</span>
              <b>{{ focusNextAction }}</b>
            </div>
          </div>
          <button type="button" class="btn btn-primary btn-sm lead-focus-btn" @click="focusPrimaryAction">
            {{ current.inPool ? '认领到我的私海' : '记录通话' }}
          </button>
        </div>

        <div class="lead-tabs" role="tablist" aria-label="线索详情分区">
          <button type="button" role="tab" :aria-selected="activeLeadTab === 'follow'"
                  :class="{ on: activeLeadTab === 'follow' }" @click="switchLeadTab('follow')">跟进</button>
          <button type="button" role="tab" :aria-selected="activeLeadTab === 'profile'"
                  :class="{ on: activeLeadTab === 'profile' }" @click="switchLeadTab('profile')">画像</button>
          <button type="button" role="tab" :aria-selected="activeLeadTab === 'ai'"
                  :class="{ on: activeLeadTab === 'ai' }" @click="switchLeadTab('ai')">AI 助手</button>
        </div>

        <div v-if="activeLeadTab === 'profile'" ref="curveCard" class="card flat pad-sm lead-section">
          <div class="row">
            <b class="small">成交意向曲线</b>
            <span class="spacer"></span>
            <span class="tag tag-amber">{{ current.intentLevel }} 级 · {{ current.intentScore || 0 }} 分</span>
            <button class="btn btn-sm" :disabled="intentLoading" @click="refreshIntent">
              {{ intentLoading ? '计算中…' : '刷新评分' }}
            </button>
          </div>
          <svg v-if="curve.length" class="curve" viewBox="0 0 100 40" preserveAspectRatio="none">
            <line x1="0" y1="28" x2="100" y2="28" stroke="#E4DCC6" stroke-width="0.4" stroke-dasharray="2 2" />
            <polyline :points="curvePoints" fill="none" stroke="var(--cinnabar)" stroke-width="1.2" />
            <circle v-for="(p, i) in curveDots" :key="i" :cx="p.x" :cy="p.y" r="1.4" fill="#fff" stroke="var(--cinnabar)" stroke-width="0.8" />
          </svg>
          <div v-else class="small muted" style="margin-top: 6px">每次通话、阶段变化、补画像后都会记录一个点</div>
          <div class="curve-axis" v-if="curve.length">
            <span class="small muted">{{ (curve[0].createdAt || '').slice(5, 10) }}</span>
            <span class="small muted">{{ curve.length }} 个记录点 · 当前 {{ curve[curve.length - 1].score }} 分</span>
            <span class="small muted">{{ (curve[curve.length - 1].createdAt || '').slice(5, 10) }}</span>
          </div>
          <div class="curve-meta">
            <span v-for="log in curve.slice(-3).reverse()" :key="log.id" class="small muted">
              {{ (log.createdAt || '').slice(5, 16) }} · {{ log.score }} 分 · {{ log.reason }}
            </span>
          </div>
          <div v-if="canAssign" class="field-row" style="margin-top: 10px">
            <div class="field">
              <label>分配给顾问</label>
              <select v-model="assignTo" class="select">
                <option :value="null">请选择</option>
                <option v-for="m in members" :key="m.id" :value="m.id">{{ m.name }}</option>
              </select>
            </div>
            <div class="field" style="justify-content: flex-end">
              <button class="btn btn-sm btn-pine" :disabled="!assignTo" @click="assign">确认分配</button>
            </div>
          </div>
        </div>

        <div v-if="activeLeadTab === 'profile'" class="card flat pad-sm lead-section">
          <div class="row">
            <b class="small">AI 家长画像</b>
            <span class="tag tag-plain">六维雷达</span>
            <span class="spacer"></span>
            <span v-if="aiProfile" class="tag" :class="aiProfile.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">
              {{ aiProfile.source === 'MODEL' ? '模型生成' : '规则生成' }}
            </span>
            <button class="btn btn-sm btn-pine" :disabled="aiLoading" @click="generateProfile">
              <Icon name="spark" :size="13" />
              {{ aiLoading ? '生成中…' : (aiProfile ? '重新生成' : 'AI 生成画像') }}
            </button>
          </div>
          <div class="small muted" style="margin-top: 4px">
            像家长端看孩子的成长雷达一样，根据通话、阶段、来源与画像字段自动生成家长的六维画像
          </div>

          <div v-if="aiLoading" class="loading-inline"><span class="dot-pulse"></span>AI 正在分析家长的沟通风格与决策习惯…</div>
          <template v-else-if="aiProfile">
            <div class="radar-box">
              <svg class="radar" viewBox="0 0 300 260" role="img" aria-label="家长画像六维雷达">
                <polygon v-for="(ring, i) in radarRings" :key="'r' + i" :points="ring" class="radar-ring" />
                <line v-for="(axis, i) in radarAxes" :key="'a' + i" :x1="radarCenter.x" :y1="radarCenter.y"
                      :x2="axis[0]" :y2="axis[1]" class="radar-axis" />
                <polygon :points="radarData" class="radar-data" />
                <circle v-for="(p, i) in radarPoints" :key="'p' + i" :cx="p[0]" :cy="p[1]" r="3" class="radar-dot" />
                <text v-for="(label, i) in radarLabels" :key="'l' + i" :x="label.x" :y="label.y"
                      :text-anchor="label.anchor" class="radar-label">{{ label.name }}</text>
                <text v-for="(label, i) in radarLabels" :key="'s' + i" :x="label.x" :y="label.scoreY"
                      :text-anchor="label.anchor" class="radar-score">{{ label.score }}</text>
              </svg>
              <div class="radar-side">
                <b class="mono radar-avg">{{ aiProfile.average }}</b>
                <span class="small muted">综合画像分</span>
                <div class="evidence" v-if="aiProfile.tags?.length">
                  <span v-for="t in aiProfile.tags" :key="t">{{ t }}</span>
                </div>
              </div>
            </div>
            <p class="small" style="margin-top: 8px">{{ aiProfile.summary }}</p>
            <div class="ai-two">
              <div>
                <b class="small">推课建议</b>
                <ul class="mini-list">
                  <li v-for="p in aiProfile.pushCourses" :key="p">{{ p }}</li>
                </ul>
              </div>
              <div>
                <b class="small">沟通提醒</b>
                <ul class="mini-list">
                  <li v-for="t in aiProfile.talkTips" :key="t">{{ t }}</li>
                </ul>
              </div>
            </div>
          </template>
          <div v-else class="lead-inline-empty">
            还没有 AI 画像，点右上角「AI 生成画像」，六维雷达会结合跟进记录自动生成
          </div>

          <div class="divider" style="margin: 14px 0 8px"></div>
          <div class="row">
            <b class="small">人工补充信息</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="profileEditOpen = !profileEditOpen">
              {{ profileEditOpen ? '收起' : (profileSummary ? '编辑' : '补充信息') }}
            </button>
          </div>
          <div v-if="!profileEditOpen" class="lead-profile-summary small muted">
            {{ profileSummary || '补充孩子兴趣、家长类型与消费能力，AI 画像会更准，也会影响推课方向与话术。' }}
          </div>
          <template v-else>
            <div class="small muted" style="margin-top: 4px">补充后 AI 画像会更准，也会影响推课方向、礼品推荐和话术</div>
            <div class="field-row" style="margin-top: 10px">
              <div class="field"><label>孩子兴趣</label><input v-model="profile.childInterest" class="input" placeholder="如 画画、跳舞、英语儿歌" /></div>
              <div class="field"><label>孩子强项</label><input v-model="profile.childStrength" class="input" placeholder="如 色彩感好、节奏感强" /></div>
            </div>
            <div class="field-row" style="margin-top: 10px">
              <div class="field">
                <label>家长类型</label>
                <select v-model="profile.parentType" class="select">
                  <option value="">未标注</option>
                  <option value="严格规划型">严格规划型</option>
                  <option value="自由放养型">自由放养型</option>
                  <option value="价格敏感型">价格敏感型</option>
                  <option value="效果导向型">效果导向型</option>
                </select>
              </div>
              <div class="field">
                <label>消费能力</label>
                <select v-model="profile.consumption" class="select">
                  <option value="">未标注</option>
                  <option value="高">高</option>
                  <option value="中">中</option>
                  <option value="低">低</option>
                </select>
              </div>
            </div>
            <div class="field" style="margin-top: 10px">
              <label>补充说明</label>
              <textarea v-model="profile.note" class="textarea" rows="2" placeholder="接送时间、关注点、竞品对比等"></textarea>
            </div>
            <div class="row" style="margin-top: 10px">
              <span class="spacer"></span>
              <button class="btn btn-sm btn-primary" :disabled="profileSaving" @click="saveProfile">
                {{ profileSaving ? '保存中…' : '保存画像' }}
              </button>
            </div>
          </template>
        </div>

        <div v-if="activeLeadTab === 'profile'" class="card flat pad-sm lead-section">
          <div class="row">
            <b class="small">报名转化</b>
            <span class="spacer"></span>
            <span v-if="current.studentId" class="tag tag-jade">已转学员 #{{ current.studentId }}</span>
            <button v-else class="btn btn-sm btn-primary" @click="openConvert">转为学员</button>
          </div>
          <div v-if="current.studentId" class="small muted" style="margin-top: 6px">
            该线索已完成签约并建立学员档案，可在「学员档案」中继续跟进。
          </div>
          <div v-else class="small muted" style="margin-top: 6px">
            签约后一键建立学员档案，自动带入孩子、家长与电话；点击「转为学员」填写分班、课时与收款信息。
          </div>
        </div>

        <div v-if="activeLeadTab === 'ai'" class="card flat pad-sm lead-section">
          <div class="row">
            <b style="font-size: 13.5px">AI 跟进建议</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-pine" :disabled="insightLoading" @click="loadInsight">
              <Icon name="spark" :size="13" />
              {{ insightLoading ? '分析中…' : (insight ? '重新分析' : '生成建议') }}
            </button>
          </div>
          <div class="small muted" style="margin-top: 4px">结合阶段、意向与通话记录，给出当前最值得做的下一步和沟通话术</div>
          <div v-if="insightLoading" class="loading-inline"><span class="dot-pulse"></span>正在结合通话记录评估意向…</div>
          <div v-else-if="insight" class="ai-block" style="margin-top: 10px">
            <div class="row" style="margin-bottom: 6px">
              <b class="mono" style="font-size: 21px; color: var(--pine-deep)">{{ insight.score }}</b>
              <span class="small muted">意向分</span>
              <span class="tag" :class="insight.level === 'A' ? 'tag-cinnabar' : 'tag-amber'">{{ insight.level }} 级</span>
              <span class="spacer"></span>
              <span class="tag" :class="insight.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">
                {{ insight.source === 'MODEL' ? '模型生成' : '基础文案' }}
              </span>
            </div>
            <div class="score-bar"><i :style="{ width: insight.score + '%' }"></i></div>
            <p class="ai-text small" style="margin-top: 8px">{{ insight.verdict }}</p>
            <p class="small" style="margin-top: 6px; color: var(--cinnabar)">下一步：{{ insight.nextAction }}</p>
            <div class="ai-text small" style="margin-top: 8px">{{ insight.talkTrack }}</div>
            <div class="evidence" v-if="insight.risks?.length">
              <span v-for="r in insight.risks" :key="r">{{ r }}</span>
            </div>
            <div class="row" style="margin-top: 10px">
              <button class="btn btn-sm" @click="copyInsightTalk">复制话术</button>
              <button class="btn btn-sm" @click="applyInsightAction">填入通话备注</button>
            </div>
          </div>
          <div v-else class="lead-inline-empty">
            还没有跟进建议，点击右上角「生成建议」结合阶段、意向与通话记录评估下一步动作
          </div>
        </div>

        <div v-if="activeLeadTab === 'ai'" class="card flat pad-sm lead-section">
          <div class="row">
            <b style="font-size: 13.5px">AI 首响话术</b>
            <span class="spacer"></span>
            <button class="btn btn-sm" @click="opening('warm')">亲切版</button>
            <button class="btn btn-sm" :class="{ 'btn-pine': openingText }" @click="opening('pro')">专业版</button>
          </div>
          <div class="small muted" style="margin-top: 4px">30 秒生成第一句话，根据来源、意向与历史通话生成开场</div>
          <div style="margin-top: 10px">
            <AiBlock :text="openingText" :evidences="openingEvidences" :source="openingSource" :loading="openingLoading" />
            <div v-if="!openingText && !openingLoading" class="lead-inline-empty">
              点击右上角「亲切版」或「专业版」生成开场话术
            </div>
          </div>
        </div>

        <div v-if="activeLeadTab === 'follow'" ref="callCard" class="card flat pad-sm lead-section">
          <div class="row">
            <b style="font-size: 13.5px">通话小结</b>
            <span class="spacer"></span>
            <span class="small muted">三步：结果 → 下次跟进 → 备注</span>
          </div>

          <div class="field" style="margin-top: 10px">
            <label>第一步 · 通话结果</label>
            <div class="result-grid">
              <button v-for="r in callResults" :key="r.value" class="result-btn" :class="{ on: callForm.result === r.value }"
                      @click="callForm.result = r.value">{{ r.label }}</button>
            </div>
          </div>

          <div class="field" style="margin-top: 12px">
            <label>第二步 · 下次跟进</label>
            <div class="row">
              <button v-for="opt in followOptions" :key="opt.label" class="btn btn-sm"
                      :class="{ 'btn-pine': callForm.followLabel === opt.label }"
                      @click="pickFollow(opt)">{{ opt.label }}</button>
            </div>
            <div class="small muted" style="margin-top: 4px">将跟进日期设为：{{ callForm.nextFollow || '未选择' }}</div>
          </div>

          <div class="field" style="margin-top: 12px">
            <label>第三步 · 备注（选填）</label>
            <textarea v-model="callForm.remark" class="textarea" rows="3" placeholder="例如：妈妈说价格有点贵，下周再看看" @blur="structure"></textarea>
            <div v-if="structured" class="info-line" style="margin-top: 8px">
              AI 理解：顾虑「{{ structured.objection }}」 · 意向 {{ structured.intentLevel }} 级 · 建议 {{ structured.nextAction }}
              <span class="tag tag-amber" style="margin-left: 6px">可修改</span>
            </div>
            <div v-if="structureLoading" class="loading-inline" style="margin-top: 6px"><span class="dot-pulse"></span>正在理解备注…</div>
          </div>

          <button class="btn btn-primary btn-block" style="margin-top: 14px" :disabled="!callForm.result || callSaving" @click="submitCall">
            {{ callSaving ? '保存中…' : '保存通话小结' }}
          </button>
        </div>

        <div v-if="activeLeadTab === 'follow'" class="card flat pad-sm lead-section">
          <div class="row">
            <b style="font-size: 13.5px">通话记录</b>
            <span class="spacer"></span>
            <span class="small muted">共 {{ (current.calls || []).length }} 条</span>
          </div>
          <div class="timeline">
            <div v-for="call in visibleCalls" :key="call.id" class="tl-item">
              <div class="row">
                <span class="tag tag-plain">{{ resultName(call.result) }}</span>
                <span class="small muted">{{ call.callAt }}</span>
              </div>
              <p class="small" style="margin-top: 3px">{{ call.remarkRaw || '未填写备注' }}</p>
              <p v-if="call.aiNextAction" class="small" style="color: var(--cinnabar)">AI 建议：{{ call.aiNextAction }}</p>
            </div>
            <div v-if="!current.calls?.length" class="lead-inline-empty">还没有通话记录，保存第一条通话小结后会显示在这里</div>
          </div>
          <div v-if="(current.calls || []).length > 5" class="row" style="margin-top: 10px">
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="callShowAll = !callShowAll">
              {{ callShowAll ? '收起' : `展开全部 ${current.calls.length} 条` }}
            </button>
          </div>
        </div>

        <div v-if="activeLeadTab === 'follow'" class="card flat pad-sm lead-section">
          <div class="row">
            <b class="small">认领与释放记录</b>
            <span class="spacer"></span>
            <span class="small muted">释放后同顾问冷却 {{ stats.releaseCooldownDays ?? 7 }} 天</span>
          </div>
          <div class="timeline" v-if="current.claims?.length">
            <div v-for="log in visibleClaims" :key="log.id" class="tl-item">
              <div class="row">
                <span class="tag" :class="claimTone(log.action)">{{ claimLabel(log.action) }}</span>
                <span class="small muted">{{ log.userName }} · {{ (log.createdAt || '').slice(5, 16) }}</span>
              </div>
              <p class="small" style="margin-top: 2px">{{ log.remark }}</p>
            </div>
          </div>
          <div v-else class="lead-inline-empty">
            还没有流转记录；认领、分配、释放到公海都会在这里留痕
          </div>
          <div v-if="(current.claims || []).length > 3" class="row" style="margin-top: 10px">
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="claimShowAll = !claimShowAll">
              {{ claimShowAll ? '收起' : `展开全部 ${current.claims.length} 条` }}
            </button>
          </div>
        </div>
      </div>
    </Drawer>

    <!-- 编辑线索基本资料：孩子姓名、家长称呼、手机号与备注 -->
    <Drawer :open="editInfoOpen" title="编辑线索资料" width="460px" @close="editInfoOpen = false">
      <div class="stack">
        <div class="info-line">
          可修改孩子姓名、家长称呼、手机号和备注；阶段与意向等级在详情页顶部直接调整。手机号会同步到关联的企微客户关系。
        </div>
        <div class="field-row">
          <div class="field">
            <label for="edit-lead-child">孩子姓名<span class="req-mark" aria-hidden="true">*</span></label>
            <input id="edit-lead-child" v-model="editInfoForm.childName" class="input"
                   :class="{ 'input-error': editInfoErrors.childName }" maxlength="32" placeholder="如果果"
                   @input="editInfoErrors.childName = ''" />
            <div v-if="editInfoErrors.childName" class="field-error" role="alert">{{ editInfoErrors.childName }}</div>
          </div>
          <div class="field">
            <label for="edit-lead-parent">家长称呼</label>
            <input id="edit-lead-parent" v-model="editInfoForm.parentName" class="input" maxlength="32" placeholder="如果果妈妈" />
          </div>
        </div>
        <div class="field">
          <label for="edit-lead-phone">手机号</label>
          <input id="edit-lead-phone" v-model="editInfoForm.phone" class="input"
                 :class="{ 'input-error': editInfoErrors.phone }" maxlength="11" inputmode="numeric"
                 placeholder="11 位手机号，可留空" @input="editInfoErrors.phone = ''" />
          <div v-if="editInfoErrors.phone" class="field-error" role="alert">{{ editInfoErrors.phone }}</div>
          <div class="small muted">同一机构内不能与其他线索手机号重复；留空表示暂未留电话。</div>
        </div>
        <div class="field">
          <label for="edit-lead-remark">备注</label>
          <textarea id="edit-lead-remark" v-model="editInfoForm.remark" class="textarea" rows="3"
                    placeholder="跟进备注、报名意向等"></textarea>
        </div>
        <div v-if="current?.studentId" class="small muted">
          该线索已转学员，这里的修改只更新线索资料，不会改动学员档案。
        </div>
        <div class="row">
          <button class="btn" :disabled="editInfoSaving" @click="editInfoOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="editInfoSaving" @click="saveEditInfo">
            {{ editInfoSaving ? '保存中…' : '保存资料' }}
          </button>
        </div>
      </div>
    </Drawer>

    <!-- 线索转学员：独立子弹窗，避免把长表单塞进详情抽屉 -->
    <Drawer :open="convertOpen && !!current && !current.studentId" title="转为学员" width="480px" @close="convertOpen = false">
      <div v-if="current" class="stack">
        <div class="info-line">
          为「{{ current.childName }}」建立学员档案，自动带入家长与电话；签约会同时生成报名收费单，收款收清立即发放课时。
        </div>
        <div class="field-row">
          <div class="field"><label>分班</label>
            <select v-model="convertForm.classId" class="select">
              <option :value="null">未分班</option>
              <option v-for="c in classes" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field"><label>报名课时</label><input v-model.number="convertForm.totalLessons" type="number" class="input" /></div>
          <div class="field"><label>课时到期</label><input v-model.number="convertForm.enrollEndDate" type="date" class="input" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>应收金额</label><input v-model.number="convertForm.amount" type="number" min="0" class="input" /></div>
          <div class="field"><label>优惠</label><input v-model.number="convertForm.discount" type="number" min="0" class="input" placeholder="0" /></div>
          <div class="field"><label>本次实收</label><input v-model.number="convertForm.paid" type="number" min="0" class="input" /></div>
        </div>
        <div class="field">
          <label>收款方式</label>
          <select v-model="convertForm.payMethod" class="select">
            <option value="WECHAT">微信</option>
            <option value="ALIPAY">支付宝</option>
            <option value="CASH">现金</option>
            <option value="CARD">刷卡</option>
            <option value="TRANSFER">银行转账</option>
          </select>
        </div>
        <div class="small muted">
          收款收清立即发放课时；未收清则先生成待收款单，课时等收款到账后再发。
        </div>
        <div class="row">
          <span class="spacer"></span>
          <button class="btn" :disabled="converting" @click="convertOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="converting" @click="convertLead">
            {{ converting ? '转换中…' : '签约并开单' }}
          </button>
        </div>
      </div>
    </Drawer>

    <LeadCommunication :open="commOpen" :lead="current" @close="commOpen = false" @updated="refreshCurrent" />

    <!-- 新增线索 -->
    <Drawer :open="createOpen" title="新增线索" @close="createOpen = false">
      <div class="stack">
        <!-- 必填提示：红色星号只做视觉标记，读屏依靠 aria-required 判断必填 -->
        <div class="small muted req-hint">* 为必填</div>
        <div class="field-row">
          <div class="field">
            <label for="create-child-name">孩子姓名<span class="req-mark" aria-hidden="true">*</span></label>
            <input id="create-child-name" ref="nameInputRef" v-model="createForm.childName" class="input"
                   :class="{ 'input-error': createErrors.childName }" maxlength="20" placeholder="果果"
                   required aria-required="true"
                   :aria-invalid="createErrors.childName ? 'true' : undefined"
                   :aria-describedby="createErrors.childName ? 'create-name-error' : undefined"
                   @input="clearCreateError('childName')" />
            <!-- 前端校验失败时在输入框下方给出红字说明 -->
            <div v-if="createErrors.childName" id="create-name-error" class="field-error" role="alert">
              {{ createErrors.childName }}
            </div>
          </div>
          <div class="field">
            <label for="create-parent-name">家长称呼</label>
            <input id="create-parent-name" v-model="createForm.parentName" class="input" maxlength="20" placeholder="果果妈妈" />
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label for="create-phone">手机号<span class="req-mark" aria-hidden="true">*</span></label>
            <input id="create-phone" ref="phoneInputRef" v-model="createForm.phone" class="input" type="tel" maxlength="11"
                   inputmode="numeric" placeholder="13700000000" required aria-required="true"
                   :class="{ 'input-error': createErrors.phone }"
                   :aria-invalid="createErrors.phone ? 'true' : undefined"
                   :aria-describedby="createErrors.phone ? 'create-phone-error' : undefined"
                   @input="onPhoneInput" @blur="validatePhone" />
            <!-- 手机号格式不合法时在输入框下方给出红字说明 -->
            <div v-if="createErrors.phone" id="create-phone-error" class="field-error" role="alert">
              {{ createErrors.phone }}
            </div>
            <!-- 输入过程中实时提示还差几位；满 11 位后由红字错误接管 -->
            <div class="small muted" style="margin-top: 4px" aria-live="polite">
              {{ phoneHint || '手机号为 11 位，用于后续回访' }}
            </div>
          </div>
          <div class="field">
            <label for="create-source">来源</label>
            <select id="create-source" v-model="createForm.source" class="select">
              <option value="DOUYIN">抖音</option><option value="WECHAT">微信</option>
              <option value="REFERRAL">转介绍</option><option value="WALKIN">到店</option><option value="MEITUAN">美团</option>
            </select>
          </div>
        </div>
        <div class="field">
          <label for="create-remark">备注</label>
          <textarea id="create-remark" v-model="createForm.remark" class="textarea" rows="3" maxlength="200" placeholder="孩子年龄、住址、关注点"></textarea>
        </div>
        <!-- 服务端失败（如手机号重复）在保存按钮上方展示，抽屉保持打开 -->
        <div v-if="createError" class="field-error" role="alert" style="margin-bottom: 8px">{{ createError }}</div>
        <button class="btn btn-primary btn-block" :disabled="savingCreate" @click="createLead">
          {{ savingCreate ? '保存中…' : '保存线索' }}
        </button>
      </div>
    </Drawer>

    <Teleport to="body">
      <div v-if="releaseOpen" class="release-mask" @click.self="releaseOpen = false">
        <div class="release-card">
          <div class="row">
            <div class="release-icon"><Icon name="leads" :size="18" /></div>
            <div>
              <b class="release-title">释放到公海</b>
              <div class="small muted" style="margin-top: 2px">
                「{{ releaseTarget?.childName }}」会回到公海，其他顾问可以认领
              </div>
            </div>
            <span class="spacer"></span>
            <button class="release-close" @click="releaseOpen = false">×</button>
          </div>

          <div class="release-label">释放原因（选填，会记入流转记录）</div>
          <div class="release-chips">
            <button v-for="r in releaseReasons" :key="r" class="release-chip"
                    :class="{ on: releaseReason === r }" @click="releaseReason = releaseReason === r ? '' : r">
              {{ r }}
            </button>
          </div>
          <textarea v-model="releaseNote" class="textarea" rows="3" style="margin-top: 10px"
                    placeholder="补充说明，例如：家长最近忙，约好下个月再联系"></textarea>

          <div class="release-tip">
            <Icon name="bell" :size="13" />
            <span>释放后你在冷却期内不能再认领这条线索，其他顾问可以立即认领。</span>
          </div>

          <div class="row" style="margin-top: 14px">
            <span class="spacer"></span>
            <button class="btn" :disabled="releasing" @click="releaseOpen = false">取消</button>
            <button class="btn btn-primary" :disabled="releasing" @click="confirmRelease">
              {{ releasing ? '释放中…' : '确认释放到公海' }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>

    <WecomCustomerDrawer :open="customerOpen" @close="customerOpen = false" @open-lead="openCustomerLead" />

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api, downloadCsv } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import WecomCustomerDrawer from '../../components/WecomCustomerDrawer.vue'
import LeadCommunication from '../../components/LeadCommunication.vue'
import AiBlock from '../../components/AiBlock.vue'
import Toast from '../../components/Toast.vue'
import { holdMin } from '../../utils/feedback'

const stages = [
  { value: 'ALL', label: '全部' },
  { value: 'NEW', label: '新线索' },
  { value: 'CONTACTED', label: '已联系' },
  { value: 'BOOKED', label: '已约试听' },
  { value: 'ARRIVED', label: '已到店' },
  { value: 'TRIAL', label: '试听完成' },
  { value: 'SIGNED', label: '已报名' },
  { value: 'LOST', label: '已流失' }
]

const callResults = [
  { value: 'connected_intent', label: '已接通 · 有意向' },
  { value: 'connected_no_intent', label: '已接通 · 暂无意向' },
  { value: 'no_answer', label: '未接通' },
  { value: 'wechat_added', label: '已加微信' }
]

const followOptions = [
  { label: '明天', days: 1 },
  { label: '3 天后', days: 3 },
  { label: '下周', days: 7 },
  { label: '不跟了', days: null }
]

const stage = ref('ALL')
const pool = ref('ALL')
const stats = ref({})
const curve = ref([])
const curveCard = ref(null)
const callCard = ref(null)
const detailTop = ref(null)
const activeLeadTab = ref('follow')
const callShowAll = ref(false)
const claimShowAll = ref(false)
const profileEditOpen = ref(false)
const aiProfile = ref(null)
const aiLoading = ref(false)
const intentLoading = ref(false)
const assignTo = ref(null)
const members = ref([])
const profileSaving = ref(false)
const profile = reactive({ childInterest: '', childStrength: '', parentType: '', consumption: '', note: '' })
const auth = useAuthStore()
const route = useRoute()
const myId = computed(() => auth.user?.id)
const canAssign = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const canReleaseCurrent = computed(() => {
  if (!current.value) return false
  return canAssign.value || current.value.ownerId === myId.value
})
const keyword = ref('')
const items = ref([])
// 服务端分页状态：默认每页 20 条，切换筛选条件回到第 1 页
const page = ref(1)
const pageSize = ref(20)
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize.value)))
// 线索导出：沿用列表筛选（阶段 / 公海私海 / 关键词），动作 lead.export 控制按钮显隐
const exportLeadsCsv = async () => {
  try {
    await downloadCsv('/leads/export', `leads-${new Date().toISOString().slice(0, 10).replace(/-/g, '')}.csv`,
      { stage: stage.value, pool: pool.value, keyword: keyword.value })
    notify('线索 CSV 已导出')
  } catch (e) {
    notify(e.message)
  }
}
const total = ref(0)
// 列表加载状态：刷新按钮的禁用与「刷新中…」文案共用
const loading = ref(false)
// 手动刷新时的最短可见状态，避免接口过快导致「刷新中…」一闪而过
const refreshing = ref(false)
const toast = ref('')
const detailOpen = ref(false)
const customerOpen = ref(false)
const commOpen = ref(false)
const releaseOpen = ref(false)
const releaseTarget = ref(null)
const releaseReason = ref('')
const releaseNote = ref('')
const releasing = ref(false)
const releaseReasons = ['跟进不动', '家长暂无意向', '时间冲突', '负责顾问变更']
const current = ref(null)
const editStage = ref('')
const editIntent = ref('')
const editInfoOpen = ref(false)
const editInfoSaving = ref(false)
const editInfoForm = reactive({ childName: '', parentName: '', phone: '', remark: '' })
const editInfoErrors = reactive({ childName: '', phone: '' })

// 详情抽屉：最近一次通话、下一步重点、画像补充摘要与分页展示
const lastCall = computed(() => {
  const calls = current.value?.calls || []
  if (!calls.length) return null
  return [...calls].sort((a, b) => String(b.callAt || '').localeCompare(String(a.callAt || '')))[0]
})
const focusNextAction = computed(() => {
  if (current.value?.inPool) return '先认领到我的私海，再安排跟进'
  return insight.value?.nextAction || lastCall.value?.aiNextAction || '暂无建议，可到「AI 助手」生成'
})
const nextFollowOverdue = computed(() => {
  const date = current.value?.nextFollowDate
  if (!date || ['SIGNED', 'LOST'].includes(current.value?.stage)) return false
  const now = new Date()
  const today = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
  return String(date).slice(0, 10) < today
})
const profileSummary = computed(() => {
  const parts = [
    profile.childInterest && `兴趣：${profile.childInterest}`,
    profile.childStrength && `强项：${profile.childStrength}`,
    profile.parentType && `家长：${profile.parentType}`,
    profile.consumption && `消费：${profile.consumption}`,
    profile.note && `说明：${profile.note}`
  ].filter(Boolean)
  return parts.join(' · ')
})
const visibleCalls = computed(() => {
  const calls = current.value?.calls || []
  return callShowAll.value ? calls : calls.slice(0, 5)
})
const visibleClaims = computed(() => {
  const claims = current.value?.claims || []
  return claimShowAll.value ? claims : claims.slice(0, 3)
})

const switchLeadTab = (tab) => {
  activeLeadTab.value = tab
  nextTick(() => detailTop.value?.scrollIntoView({ behavior: 'smooth', block: 'start' }))
}
const focusPrimaryAction = async () => {
  if (!current.value) return
  if (current.value.inPool) {
    await claimCurrent()
    return
  }
  activeLeadTab.value = 'follow'
  await nextTick()
  callCard.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}
const openConvert = () => {
  if (!current.value || current.value.studentId) return
  convertOpen.value = true
}

const openingText = ref('')
const openingEvidences = ref([])
const openingSource = ref('')
const openingLoading = ref(false)
const insight = ref(null)
const insightLoading = ref(false)

const callForm = reactive({ result: '', followLabel: '', nextFollow: '', remark: '' })
const structured = ref(null)
const structureLoading = ref(false)
const callSaving = ref(false)

const createOpen = ref(false)
const savingCreate = ref(false)
const createForm = reactive({ childName: '', parentName: '', phone: '', source: 'DOUYIN', remark: '' })
// 新增线索的前端校验错误（孩子姓名 / 手机号），空字符串表示该项通过
const createErrors = reactive({ childName: '', phone: '' })
// 服务端返回的失败文案（如手机号已存在），展示在保存按钮上方
const createError = ref('')
// 校验失败时用于聚焦对应输入框
const nameInputRef = ref(null)
const phoneInputRef = ref(null)

const classes = ref([])
const convertOpen = ref(false)
const converting = ref(false)
const convertForm = reactive({
  classId: null, totalLessons: 40, enrollEndDate: '',
  amount: 0, discount: 0, paid: 0, payMethod: 'WECHAT'
})

// 页头数字与列表、移动端首页共用后端同一组统计字段：
// 个人待办不含公海；全部页签展示 union，但明确写出「含公海多少条」，不再让三个入口各说各话
const headerSub = computed(() => {
  const mine = `我的待跟进 ${stats.value.minePending || 0}（逾期 ${stats.value.mineOverdue || 0} · 今日 ${stats.value.mineTodayDue || 0} · 待首响 ${stats.value.mineFirstResponsePending || 0}）`
  if (pool.value === 'PUBLIC') {
    return `共 ${total.value} 条 · 可认领 ${stats.value.publicClaimable || 0} 条（滞留 ${stats.value.publicStaleDays || 3} 天以上 ${stats.value.publicStale || 0} 条）`
  }
  if (pool.value === 'MINE') return `共 ${total.value} 条 · ${mine}`
  if (canAssign.value) {
    return `共 ${total.value} 条 · 校区待跟进 ${stats.value.teamPending || 0}（逾期 ${stats.value.teamOverdue || 0} · 今日 ${stats.value.teamTodayDue || 0} · 待首响 ${stats.value.teamFirstResponsePending || 0}，含公海 ${stats.value.publicClaimable || 0}）`
  }
  return `共 ${total.value} 条 · ${mine}；公海未分配 ${stats.value.publicClaimable || 0} 条`
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

// 接口 403 时区分为「无权限」而不是「没有数据」，避免误导成筛选没结果
const permissionDenied = ref(false)
const isDeniedMessage = (message) => /无权限|无权|仅校长|没有权限/.test(message || '')

const load = async (retry = true) => {
  loading.value = true
  try {
    const res = await api.leads({
      pool: pool.value,
      stage: stage.value,
      keyword: keyword.value,
      page: page.value,
      size: pageSize.value
    })
    total.value = res.total || 0
    const pages = Math.max(1, Math.ceil(total.value / pageSize.value))
    if (!(res.items || []).length && page.value > pages && retry) {
      page.value = pages
      return await load(false)
    }
    items.value = res.items || []
    permissionDenied.value = false
    return true
  } catch (e) {
    permissionDenied.value = isDeniedMessage(e.message)
    items.value = []
    total.value = 0
    notify(e.message)
    return false
  } finally {
    loading.value = false
  }
}

// 搜索 / 切换页签时回到第 1 页，避免停留在空白页
const search = () => {
  page.value = 1
  load()
}

const changePage = (next) => {
  const target = Math.min(Math.max(1, next), totalPages.value)
  if (target === page.value) return
  page.value = target
  load()
}

const changePageSize = () => {
  page.value = 1
  load()
}

// 手动刷新：成功提示「线索已刷新」，失败提示已在 load 内给出
const refresh = async () => {
  if (refreshing.value) return
  const started = Date.now()
  refreshing.value = true
  try {
    const ok = await load()
    await holdMin(started)
    if (ok) notify('线索已刷新')
    await loadStats()
  } finally {
    refreshing.value = false
  }
}

const loadStats = async () => {
  try {
    stats.value = await api.leadStats()
  } catch (e) { /* 老师角色无权限时忽略 */ }
}

const setPool = (value) => {
  pool.value = value
  page.value = 1
  load()
  loadStats()
}

const setStage = (value) => {
  stage.value = value
  page.value = 1
  load()
}

const claim = async (lead) => {
  try {
    await api.claimLead(lead.id)
    notify(`已认领「${lead.childName}」，可在我的私海跟进`)
    await load()
    await loadStats()
    if (current.value?.id === lead.id) {
      current.value = await api.lead(lead.id)
    }
  } catch (e) {
    notify(e.message)
  }
}

const release = (lead) => openRelease(lead)

const openRelease = (lead) => {
  releaseTarget.value = lead
  releaseReason.value = ''
  releaseNote.value = ''
  releaseOpen.value = true
}

const confirmRelease = async () => {
  if (!releaseTarget.value) return
  releasing.value = true
  try {
    const reason = [releaseReason.value, releaseNote.value.trim()].filter(Boolean).join('：')
    await api.releaseLead(releaseTarget.value.id, reason)
    notify(`「${releaseTarget.value.childName}」已释放到公海`)
    releaseOpen.value = false
    if (current.value?.id === releaseTarget.value.id) {
      current.value = await api.lead(releaseTarget.value.id)
    }
    await load()
    await loadStats()
  } catch (e) {
    notify(e.message)
  } finally {
    releasing.value = false
  }
}

const claimCurrent = async () => {
  if (!current.value) return
  try {
    await api.claimLead(current.value.id)
    notify('已认领到我的私海')
    current.value = await api.lead(current.value.id)
    aiProfile.value = current.value.profile?.ai || null
    await load()
    await loadStats()
  } catch (e) {
    notify(e.message)
  }
}

const releaseCurrent = () => {
  if (!current.value) return
  openRelease(current.value)
}

const scrollToCurve = () => {
  activeLeadTab.value = 'profile'
  nextTick(() => curveCard.value?.scrollIntoView({ behavior: 'smooth', block: 'start' }))
}

const openCurve = async (lead) => {
  await openLead(lead)
  await nextTick()
  scrollToCurve()
}

const claimLabel = (action) => ({ CLAIM: '认领', RELEASE: '释放', ASSIGN: '分配' }[action] || action)
const claimTone = (action) => ({ CLAIM: 'tag-jade', RELEASE: 'tag-amber', ASSIGN: 'tag-plain' }[action] || 'tag-plain')

const assign = async () => {
  if (!assignTo.value || !current.value) return
  try {
    const result = await api.assignLead(current.value.id, assignTo.value)
    notify(`已分配给 ${result.ownerName || '顾问'}`)
    current.value = await api.lead(current.value.id)
    assignTo.value = null
    await load()
    await loadStats()
  } catch (e) {
    notify(e.message)
  }
}

const refreshIntent = async () => {
  if (!current.value) return
  intentLoading.value = true
  try {
    const result = await api.refreshLeadIntent(current.value.id)
    current.value.intentScore = result.score
    current.value.intentLevel = result.level
    notify(`意向分 ${result.score}（${result.level} 级）`)
    await loadCurve()
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    intentLoading.value = false
  }
}

const saveProfile = async () => {
  if (!current.value) return
  profileSaving.value = true
  try {
    const result = await api.saveLeadProfile(current.value.id, { ...profile })
    current.value.intentScore = result.score
    current.value.intentLevel = result.level
    if (result.profile?.ai) aiProfile.value = result.profile.ai
    profileEditOpen.value = false
    notify('画像已保存，意向分已更新')
    await loadCurve()
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    profileSaving.value = false
  }
}

const generateProfile = async () => {
  if (!current.value) return
  aiLoading.value = true
  try {
    const result = await api.generateLeadProfile(current.value.id)
    aiProfile.value = result.aiProfile
    current.value.intentScore = result.score
    current.value.intentLevel = result.level
    notify('AI 家长画像已生成')
    await loadCurve()
    await load()
    await loadStats()
  } catch (e) {
    notify(e.message)
  } finally {
    aiLoading.value = false
  }
}

const loadCurve = async () => {
  if (!current.value) return
  try {
    curve.value = await api.leadIntentCurve(current.value.id)
  } catch (e) {
    curve.value = []
  }
}

const curveDots = computed(() => curve.value.map((log, index) => {
  const x = curve.value.length === 1 ? 50 : (index * 100) / (curve.value.length - 1)
  const y = 38 - (Math.min(100, log.score || 0) / 100) * 34
  return { x: x.toFixed(1), y: y.toFixed(1) }
}))

const curvePoints = computed(() => curveDots.value.map((p) => `${p.x},${p.y}`).join(' '))

const sparkPoints = (values) => {
  const list = (values || []).slice(-8)
  if (list.length < 2) return ''
  return list.map((score, index) => {
    const x = (index * 44) / (list.length - 1)
    const y = 17 - (Math.max(0, Math.min(100, score || 0)) / 100) * 16
    return `${x.toFixed(1)},${y.toFixed(1)}`
  }).join(' ')
}

// 家长画像六维雷达（同家长端成长雷达的画法）
const radarCenter = { x: 150, y: 126 }
const radarRadius = 66
const radarDims = computed(() => aiProfile.value?.dims || [])
const radarAngle = (index) => -Math.PI / 2 + (index * 2 * Math.PI) / Math.max(1, radarDims.value.length)
const radarPoint = (index, scale) => {
  const angle = radarAngle(index)
  return [radarCenter.x + radarRadius * scale * Math.cos(angle), radarCenter.y + radarRadius * scale * Math.sin(angle)]
}
const radarPolygon = (points) => points.map((p) => p.map((n) => n.toFixed(1)).join(',')).join(' ')
const radarRings = computed(() => [0.25, 0.5, 0.75, 1]
  .map((scale) => radarPolygon(radarDims.value.map((_, index) => radarPoint(index, scale)))))
const radarAxes = computed(() => radarDims.value.map((_, index) => radarPoint(index, 1)))
const radarPoints = computed(() => radarDims.value.map((dim, index) => radarPoint(index, Math.min(100, dim.score || 0) / 100)))
const radarData = computed(() => radarPolygon(radarPoints.value.length ? radarPoints.value : [radarPoint(0, 0)]))
const radarLabels = computed(() => radarDims.value.map((dim, index) => {
  const [x, y] = radarPoint(index, 1.42)
  let anchor = 'middle'
  if (x > radarCenter.x + 10) anchor = 'start'
  else if (x < radarCenter.x - 10) anchor = 'end'
  // y 必须是数字再计算，避免字符串拼接导致分数画到维度名称同一行
  const labelY = y + 4
  return {
    name: dim.label,
    score: dim.score,
    x: x.toFixed(1),
    y: labelY.toFixed(1),
    scoreY: (labelY + 16).toFixed(1),
    anchor
  }
}))

const scoreClass = (score) => (score >= 80 ? 'score-a' : score >= 65 ? 'score-b' : 'score-c')

const openCustomerLead = (leadId) => {
  customerOpen.value = false
  if (leadId) openLead({ id: leadId })
}

const openLead = async (lead) => {
  detailOpen.value = true
  commOpen.value = false
  editInfoOpen.value = false
  current.value = lead
  convertOpen.value = false
  activeLeadTab.value = 'follow'
  callShowAll.value = false
  claimShowAll.value = false
  profileEditOpen.value = false
  editStage.value = lead.stage
  editIntent.value = lead.intentLevel
  openingText.value = ''
  openingEvidences.value = []
  insight.value = null
  structured.value = null
  curve.value = []
  aiProfile.value = null
  assignTo.value = null
  Object.assign(profile, { childInterest: '', childStrength: '', parentType: '', consumption: '', note: '' })
  Object.assign(callForm, { result: '', followLabel: '', nextFollow: '', remark: '' })
  try {
    const detail = await api.lead(lead.id)
    current.value = detail
    editStage.value = detail.stage
    editIntent.value = detail.intentLevel
    aiProfile.value = detail.profile?.ai || null
    Object.assign(profile, {
      childInterest: detail.profile?.childInterest || '',
      childStrength: detail.profile?.childStrength || '',
      parentType: detail.profile?.parentType || '',
      consumption: detail.profile?.consumption || '',
      note: detail.profile?.note || ''
    })
    await loadCurve()
  } catch (e) {
    notify(e.message)
  }
}

const refreshCurrent = async () => {
  if (!current.value) return
  try {
    current.value = await api.lead(current.value.id)
  } catch (e) { /* 刷新失败不打断沟通抽屉 */ }
}

const saveStage = async () => {
  try {
    await api.updateLead(current.value.id, { stage: editStage.value, intentLevel: editIntent.value })
    notify('阶段已更新')
    load()
  } catch (e) {
    notify(e.message)
  }
}

const openEditInfo = () => {
  if (!current.value) return
  Object.assign(editInfoForm, {
    childName: current.value.childName || '',
    parentName: current.value.parentName || '',
    phone: current.value.phone || '',
    remark: current.value.remark || ''
  })
  Object.assign(editInfoErrors, { childName: '', phone: '' })
  editInfoOpen.value = true
}

const saveEditInfo = async () => {
  if (!current.value || editInfoSaving.value) return
  const childName = editInfoForm.childName.trim()
  const parentName = editInfoForm.parentName.trim()
  const phone = editInfoForm.phone.trim()
  editInfoErrors.childName = childName ? '' : '请填写孩子姓名'
  editInfoErrors.phone = phone && !PHONE_PATTERN.test(phone) ? '请输入 1 开头的 11 位手机号' : ''
  if (editInfoErrors.childName || editInfoErrors.phone) return
  editInfoSaving.value = true
  try {
    await api.updateLead(current.value.id, { childName, parentName, phone, remark: editInfoForm.remark })
    current.value = await api.lead(current.value.id)
    editInfoOpen.value = false
    notify('线索资料已更新')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    editInfoSaving.value = false
  }
}

const opening = async (tone) => {
  openingLoading.value = true
  openingText.value = ''
  try {
    const data = await api.salesOpening({ leadId: current.value.id, tone })
    openingText.value = data.script
    openingEvidences.value = data.evidences || []
    openingSource.value = data.source
  } catch (e) {
    notify(e.message)
  } finally {
    openingLoading.value = false
  }
}

const loadInsight = async () => {
  if (!current.value?.id) return
  insightLoading.value = true
  try {
    insight.value = await api.aiLeadInsight(current.value.id)
  } catch (e) {
    notify(e.message)
  } finally {
    insightLoading.value = false
  }
}

const copyInsightTalk = async () => {
  const text = insight.value?.talkTrack || ''
  try {
    await navigator.clipboard.writeText(text)
    notify('话术已复制，可直接发给家长')
  } catch (e) {
    notify(text)
  }
}

const applyInsightAction = () => {
  if (!insight.value) return
  callForm.remark = insight.value.nextAction || ''
  notify('已填入通话备注，保存后会写入跟进记录')
}

const pickFollow = (opt) => {
  callForm.followLabel = opt.label
  if (opt.days === null) {
    callForm.nextFollow = ''
    return
  }
  const date = new Date()
  date.setDate(date.getDate() + opt.days)
  callForm.nextFollow = date.toISOString().slice(0, 10)
}

const structure = async () => {
  if (!callForm.remark.trim()) {
    structured.value = null
    return
  }
  structureLoading.value = true
  try {
    structured.value = await api.noteStructure(callForm.remark)
  } catch (e) {
    /* 结构化失败不阻断保存 */
  } finally {
    structureLoading.value = false
  }
}

const submitCall = async () => {
  callSaving.value = true
  try {
    await api.addCall(current.value.id, {
      result: callForm.result,
      nextFollow: callForm.nextFollow || null,
      remark: callForm.remark
    })
    notify('通话小结已保存')
    const detail = await api.lead(current.value.id)
    current.value = detail
    // 通话小结会重新计算意向分：列表、详情曲线、Tab 统计一起刷新
    await Promise.all([load(), loadCurve(), loadStats()])
  } catch (e) {
    notify(e.message)
  } finally {
    callSaving.value = false
  }
}

const openCreate = () => {
  Object.assign(createForm, { childName: '', parentName: '', phone: '', source: 'DOUYIN', remark: '' })
  Object.assign(createErrors, { childName: '', phone: '' })
  createError.value = ''
  createOpen.value = true
}

// 输入变化时清掉对应错误，避免红字残留
const clearCreateError = (field) => {
  createErrors[field] = ''
  createError.value = ''
}

// 手机号格式：1 开头的 11 位数字
const PHONE_PATTERN = /^1\d{10}$/

// 手机号失焦即校验格式，非法时给出与提交时一致的字段错误
const validatePhone = () => {
  const phone = (createForm.phone || '').trim()
  createErrors.phone = PHONE_PATTERN.test(phone) ? '' : '手机号格式不正确，请输入 1 开头的 11 位数字'
}

// 输入过程中的实时提示：1-10 位时显示还差几位，满 11 位交给即时格式校验
const phoneHint = computed(() => {
  const phone = (createForm.phone || '').trim()
  if (!phone || phone.length >= 11) return ''
  return `还需输入 ${11 - phone.length} 位数字`
})

// 输入过程中即时校验：合法即清空错误，满 11 位仍不合法立刻报红（不必等失焦）
const onPhoneInput = () => {
  createError.value = ''
  const phone = (createForm.phone || '').trim()
  if (PHONE_PATTERN.test(phone)) {
    createErrors.phone = ''
    return
  }
  createErrors.phone = phone.length >= 11 ? '手机号格式不正确，请输入 1 开头的 11 位数字' : ''
}

// 前端校验：写入每个字段的错误文案并返回是否通过；失败时聚焦第一个出错的输入框
const validateCreate = () => {
  const childName = (createForm.childName || '').trim()
  const phone = (createForm.phone || '').trim()
  createErrors.childName = childName ? '' : '请填写孩子姓名'
  createErrors.phone = PHONE_PATTERN.test(phone) ? '' : '手机号格式不正确，请输入 1 开头的 11 位数字'
  if (createErrors.childName) {
    nameInputRef.value?.focus()
    notify(createErrors.childName)
    return false
  }
  if (createErrors.phone) {
    phoneInputRef.value?.focus()
    notify(createErrors.phone)
    return false
  }
  return true
}

const createLead = async () => {
  if (savingCreate.value) return
  // 重新提交时先清掉上一次的服务端错误
  createError.value = ''
  if (!validateCreate()) return
  const childName = (createForm.childName || '').trim()
  const phone = (createForm.phone || '').trim()
  savingCreate.value = true
  try {
    await api.createLead({
      ...createForm,
      childName,
      parentName: (createForm.parentName || '').trim(),
      phone,
      remark: (createForm.remark || '').trim()
    })
    createOpen.value = false
    notify('线索已创建')
    // 列表与 Tab 统计一起刷新，否则顶部总数变了、公海/我的/全部角标还是旧值
    await Promise.all([load(), loadStats()])
  } catch (e) {
    // 服务端失败：抽屉保持打开，按钮上方红字 + toast 同时提示
    createError.value = e.message || '保存失败，请稍后重试'
    notify(createError.value)
  } finally {
    savingCreate.value = false
  }
}

const sourceName = (s) => ({ DOUYIN: '抖音', WECHAT: '微信', REFERRAL: '转介绍', WALKIN: '到店', MEITUAN: '美团' }[s] || s || '—')
const stageName = (s) => stages.find((x) => x.value === s)?.label || s
const stageClass = (s) => ({ SIGNED: 'tag-jade', LOST: 'tag-plain', NEW: 'tag-cinnabar' }[s] || 'tag-amber')
const stageTone = (s) => ({ SIGNED: 'stage-won', LOST: 'stage-lost', NEW: 'stage-new' }[s] || 'stage-following')
const intentTone = (level) => ({ A: 'intent-a', B: 'intent-b', C: 'intent-c', D: 'intent-d' }[level] || 'intent-c')
const resultName = (r) => callResults.find((x) => x.value === r)?.label || r

const convertLead = async () => {
  converting.value = true
  try {
    const data = await api.convertLead(current.value.id, {
      classId: convertForm.classId || null,
      totalLessons: convertForm.totalLessons || 0,
      enrollEndDate: convertForm.enrollEndDate || null,
      amount: Number(convertForm.amount) || 0,
      discount: Number(convertForm.discount) || 0,
      paid: Number(convertForm.paid) || 0,
      payMethod: convertForm.payMethod
    })
    current.value.studentId = data.studentId
    current.value.stage = 'SIGNED'
    editStage.value = 'SIGNED'
    convertOpen.value = false
    notify(data.granted
      ? `签约完成，课时已发放（单号 ${data.orderNo}）`
      : `已签约并开单 ${data.orderNo}，收款后自动发课时`)
    load()
  } catch (e) {
    notify(e.message)
  } finally {
    converting.value = false
  }
}

onMounted(async () => {
  load()
  loadStats()
  try {
    classes.value = await api.classes()
  } catch (e) { /* 无班级权限时忽略 */ }
  try {
    members.value = await api.members()
  } catch (e) { /* 无成员权限时忽略 */ }
  // 从企微聊天窗口跳转过来时直接打开对应线索
  const openId = route.query.open
  if (openId) {
    try {
      await openLead({ id: Number(openId) })
    } catch (e) { /* 线索不存在时忽略 */ }
  }
})
</script>

<style scoped>
.lead-search { width: 200px; }
/* 固定表头：表体在卡片内滚动，长列表不带着表头一起滚走 */
.lead-table-scroll { max-height: calc(100vh - 340px); overflow-y: auto; min-height: 220px; }
.lead-pager { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; padding: 12px 4px 2px; border-top: 1px dashed var(--line-2); margin-top: 10px; }
.pager-size { width: auto; min-width: 104px; height: 32px; font-size: 12.5px; padding: 0 8px; }
/* 线索详情：吸顶摘要 + 重点条 + 分区页签 */
.lead-detail { gap: 12px; }
.lead-detail-anchor { display: block; height: 0; }
.lead-sticky {
  position: sticky; top: 0; z-index: 5;
  margin: calc(-1 * var(--space-5, 22px)) calc(-1 * var(--space-6, 24px)) 0;
  padding: 14px var(--space-6, 24px) 10px;
  background: var(--drawer-bg, var(--c-surface, #fff));
  border-bottom: 1px solid var(--line);
  display: flex; flex-direction: column; gap: 9px;
}
.lead-summary-main { display: flex; align-items: flex-start; gap: 12px; flex-wrap: nowrap; }
.lead-avatar { flex: none; border-radius: 14px; }
.lead-identity { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 6px; }
.lead-name-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.lead-name { font-size: 18px; color: var(--pine-deep); line-height: 1.25; margin-right: 2px; }
.status-pill { position: relative; display: inline-flex; align-items: center; height: 25px; padding: 0 21px 0 10px; border-radius: 999px; border: 1px solid transparent; background: var(--pine-soft); color: var(--pine); font-size: 11.5px; font-weight: 600; line-height: 1; transition: box-shadow .15s; }
.status-pill::after { content: ''; position: absolute; right: 8px; top: 50%; width: 0; height: 0; border-left: 3px solid transparent; border-right: 3px solid transparent; border-top: 4px solid currentColor; transform: translateY(-40%); opacity: .65; pointer-events: none; }
.status-pill select { appearance: none; -webkit-appearance: none; border: 0; background: transparent; color: inherit; font: inherit; font-weight: 600; padding: 0; height: 23px; cursor: pointer; outline: none; box-shadow: none; max-width: 120px; }
.status-pill select:focus-visible { outline: none; }
.status-pill:focus-within { box-shadow: 0 0 0 3px var(--pine-soft); }
.status-pill.stage-new { background: var(--c-danger-soft); color: var(--c-danger); }
.status-pill.stage-following { background: var(--amber-soft); color: var(--amber); }
.status-pill.stage-won { background: var(--jade-soft); color: var(--c-success); }
.status-pill.stage-lost { background: var(--c-surface-2); color: var(--ink-2); }
.intent-pill { background: #fff; border-color: var(--line-2); color: var(--ink-2); font-weight: 500; }
.intent-pill .pill-caption { font-size: 10.5px; color: var(--ink-3); margin-right: 2px; white-space: nowrap; }
.intent-pill select { color: var(--ink); font-weight: 600; max-width: 78px; }
.intent-pill.intent-a { border-color: #E7C9BF; background: var(--cinnabar-soft); }
.intent-pill.intent-a select, .intent-pill.intent-a .pill-caption { color: var(--cinnabar); }
.intent-pill.intent-b { border-color: #EADFC4; background: var(--amber-soft); }
.intent-pill.intent-b select, .intent-pill.intent-b .pill-caption { color: var(--amber); }
.intent-pill.intent-c, .intent-pill.intent-d { background: #F7F8F6; }
.score-chip { display: inline-flex; align-items: center; height: 25px; padding: 0 8px; border-radius: 999px; background: #F1F4F0; color: var(--ink-2); font-size: 11px; font-weight: 600; white-space: nowrap; }
.score-chip.score-a { background: var(--cinnabar-soft); color: var(--cinnabar); }
.score-chip.score-b { background: var(--amber-soft); color: var(--amber); }
.lead-meta-line { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; font-size: 12px; color: var(--ink-2); line-height: 1.5; }
.meta-sep { color: var(--line-2); }
.lead-phone-link { display: inline-flex; align-items: center; gap: 3px; color: var(--pine); text-decoration: none; font-size: 12px; }
.lead-phone-link:hover { text-decoration: underline; }
.lead-toolbar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.lead-toolbar-history { flex: 1; min-width: 0; }
.lead-toolbar-history .phone-history { margin-top: 0; }
.phone-history { display: flex; align-items: center; gap: 8px; }
.phone-history-title { flex: none; font-size: 11px; color: var(--ink-3); }
.phone-history-list { display: flex; flex-wrap: wrap; gap: 6px; min-width: 0; }
.phone-history-chip { display: inline-flex; align-items: center; gap: 5px; padding: 3px 9px; border: 1px solid #D8E2D8; border-radius: 999px; background: #F7FAF7; color: var(--pine); text-decoration: none; line-height: 1.4; transition: border-color .15s, background .15s; }
.phone-history-chip:hover { border-color: var(--pine); background: var(--jade-soft); }
.phone-history-number { font-size: 11.5px; color: var(--pine-deep); }
.phone-history-time { font-size: 10.5px; color: var(--ink-3); }
.lead-remark { font-size: 12px; line-height: 1.65; color: var(--ink-3); background: #FAF8F2; border: 1px solid var(--line); border-radius: 8px; padding: 6px 10px; word-break: break-word; }
.lead-quick-actions { display: flex; align-items: center; gap: 6px; flex: none; margin-left: auto; }
.lead-more { position: relative; }
.lead-more summary { list-style: none; cursor: pointer; }
.lead-more summary::-webkit-details-marker { display: none; }
.lead-more summary::after { content: '▾'; margin-left: 4px; font-size: 10px; color: var(--ink-3); }
.lead-more[open] summary::after { content: '▴'; }
.lead-more-pop {
  position: absolute; right: 0; top: calc(100% + 4px); min-width: 136px; z-index: 20;
  background: #fff; border: 1px solid var(--line); border-radius: 8px;
  box-shadow: 0 12px 28px -12px rgba(0, 0, 0, .28); padding: 4px;
  display: flex; flex-direction: column;
}
.lead-more-pop button {
  text-align: left; border: 0; background: transparent; padding: 7px 9px;
  border-radius: 6px; font-size: 12.5px; color: var(--ink-2); cursor: pointer; white-space: nowrap;
}
.lead-more-pop button:hover { background: var(--table-hover); color: var(--pine); }
.lead-focus {
  display: flex; align-items: center; gap: 12px; padding: 10px 12px;
  border: 1px solid #DCEAE2; border-left: 3px solid var(--pine); border-radius: 10px;
  background: #F7FBF8;
}
.lead-focus-grid { flex: 1; min-width: 0; display: grid; grid-template-columns: 1fr 1fr 1.5fr; gap: 10px; }
.lead-focus-item { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.lead-focus-item span { font-size: 10.5px; color: var(--ink-3); }
.lead-focus-item b {
  font-size: 12.5px; color: var(--ink); font-weight: 600;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.lead-focus-item b.overdue { color: var(--cinnabar); }
.lead-focus-ai b { color: var(--cinnabar); }
.lead-focus-btn { flex: none; }
.lead-tabs { display: flex; gap: 4px; padding: 3px; background: var(--c-surface-2); border-radius: 10px; }
.lead-tabs button {
  flex: 1; border: 0; background: transparent; padding: 7px 10px; border-radius: 8px;
  font-size: 12.5px; font-weight: 500; color: var(--ink-2); cursor: pointer;
}
.lead-tabs button.on { background: #fff; color: var(--pine-deep); font-weight: 600; box-shadow: 0 1px 4px rgba(0, 0, 0, .08); }
.lead-section { border: 1px solid var(--line); border-radius: 10px; }
.lead-inline-empty {
  margin-top: 10px; padding: 8px 10px; border: 1px dashed var(--line-2); border-radius: 8px;
  font-size: 12px; color: var(--ink-3); line-height: 1.55; background: rgba(0, 0, 0, .015);
}
.lead-profile-summary { margin-top: 6px; line-height: 1.6; }
/* 表单校验：出错输入框红边 + 下方红字说明 */
.input-error,
.input-error:focus { border-color: var(--cinnabar); }
.field-error { font-size: 12px; color: var(--cinnabar); margin-top: 4px; }
/* 必填标识：红色星号只做视觉提示，读屏由 aria-required 负责 */
.req-mark { color: var(--cinnabar); margin-left: 2px; }
.req-hint { margin-bottom: -4px; }
.result-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
.result-btn { border: 1px solid var(--line-2); background: #fff; border-radius: var(--r-sm); padding: 11px 8px; font-size: 12.5px; transition: .15s; }
.result-btn:hover { border-color: var(--pine); }
.result-btn.on { border-color: var(--cinnabar); background: var(--cinnabar-soft); color: var(--cinnabar); font-weight: 600; }
.timeline { margin-top: 10px; display: flex; flex-direction: column; gap: 10px; }
.tl-item { border-left: 2px solid var(--line-2); padding-left: 12px; }
.score-bar { height: 7px; border-radius: 4px; background: var(--c-surface-3); overflow: hidden; }
.score-bar > i { display: block; height: 100%; border-radius: 4px; background: linear-gradient(90deg, var(--cinnabar), var(--seal-border)); }
.score-text { font-size: 14px; color: var(--ink-2); }
.score-a { color: var(--cinnabar); }
.score-b { color: var(--amber); }
.score-c { color: var(--ink-2); }
.curve { width: 100%; height: 64px; margin-top: 10px; background: #FBF8EF; border-radius: 8px; }
.curve-meta { display: flex; flex-direction: column; gap: 3px; margin-top: 6px; }
.curve-axis { display: flex; align-items: center; justify-content: space-between; margin-top: 4px; }
.score-cell { display: inline-flex; align-items: center; gap: 6px; }
.score-cell.clickable { cursor: pointer; }
.score-hint { font-size: 11px; color: var(--cinnabar); border-bottom: 1px dashed var(--cinnabar); }
.spark { width: 44px; height: 18px; flex: 0 0 auto; }

/* AI 家长画像雷达 */
.radar-box { display: flex; align-items: center; gap: 10px; margin-top: 8px; }
.radar { width: min(260px, 68%); height: auto; }
.radar-ring { fill: none; stroke: #E4DCC6; stroke-width: 0.8; }
.radar-axis { stroke: #E4DCC6; stroke-width: 0.8; }
.radar-data { fill: rgba(30, 99, 89, .18); stroke: var(--pine); stroke-width: 1.6; }
.radar-dot { fill: #fff; stroke: var(--pine); stroke-width: 1.4; }
.radar-label { font-size: 9px; fill: var(--ink-2); }
.radar-score { font-size: 8px; fill: var(--ink-3); font-family: var(--num); }
.radar-side { display: flex; flex-direction: column; gap: 4px; }
.radar-avg { font-family: var(--num); font-size: 26px; color: var(--pine-deep); line-height: 1; }
.ai-two { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin-top: 10px; }
.mini-list { margin: 4px 0 0; padding-left: 16px; display: flex; flex-direction: column; gap: 3px; }
.mini-list li { font-size: 11.5px; color: var(--ink-2); line-height: 1.5; }

/* 释放到公海弹窗 */
.release-mask { position: fixed; inset: 0; z-index: 70; background: rgba(28, 36, 30, .45); display: grid; place-items: center; padding: 20px; }
.release-card { width: min(420px, 100%); background: var(--paper); border-radius: 16px; padding: 20px 20px 18px; box-shadow: 0 24px 60px -24px rgba(0, 0, 0, .5); }
.release-icon { width: 34px; height: 34px; border-radius: var(--r-sm); background: var(--cinnabar-soft); color: var(--cinnabar); display: grid; place-items: center; margin-right: 9px; }
.release-title { font-size: 15.5px; color: var(--pine-deep); }
.release-close { border: 0; background: transparent; font-size: 20px; line-height: 1; color: var(--ink-3); padding: 0 2px; }
.release-label { font-size: 12px; color: var(--ink-3); margin-top: 16px; }
.release-chips { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 8px; }
.release-chip { border: 1px solid var(--line-2); background: #fff; border-radius: 999px; min-height: 32px; padding: 5px 11px; font-size: 12px; color: var(--ink-2); transition: .15s; }
.release-chip:hover { border-color: var(--pine); }
.release-chip.on { border-color: var(--cinnabar); background: var(--cinnabar-soft); color: var(--cinnabar); font-weight: 600; }
.release-tip { display: flex; gap: 6px; align-items: flex-start; margin-top: 10px; font-size: 11.5px; color: var(--ink-3); line-height: 1.5; }

/* 移动端：线索表格换成卡片列表 */
.lead-cards { display: none; flex-direction: column; gap: 8px; }
.lead-card { display: flex; flex-direction: column; gap: 5px; width: 100%; padding: 12px 13px; border: 1px solid var(--line); border-radius: 12px; background: #fff; text-align: left; }
.lead-card:active { background: var(--table-hover); }
.lc-top { display: flex; align-items: center; gap: 6px; }
.lc-top b { font-size: 15px; color: var(--pine-deep); }
.lc-line { font-size: 12.5px; color: var(--ink-2); }
.lc-meta { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }

@media (max-width: 860px) {
  .lead-sticky { position: static; margin: 0; padding: 0 0 2px; border-bottom: 0; background: transparent; gap: 10px; }
  .lead-summary-main { align-items: flex-start; flex-wrap: nowrap; gap: 10px; }
  .lead-avatar { width: 42px !important; height: 42px !important; border-radius: 12px !important; font-size: 15px !important; }
  .lead-identity { gap: 5px; }
  .lead-name-row { gap: 5px; row-gap: 5px; }
  .lead-name { font-size: 17px; }
  .status-pill { height: 27px; padding: 0 20px 0 9px; font-size: 11px; }
  .status-pill select { height: 25px; font-size: 12px !important; max-width: 96px; }
  .intent-pill .pill-caption { display: none; }
  .intent-pill select { max-width: 64px; }
  .score-chip { height: 27px; padding: 0 8px; font-size: 11px !important; }
  .lead-name-row .tag { font-size: 10.5px !important; line-height: 1.8; }
  .lead-meta-line { font-size: 12.5px; gap: 5px; }
  .lead-phone-link { font-size: 13px; }
  .lead-toolbar { flex-direction: column; align-items: stretch; gap: 8px; }
  .phone-history { flex-direction: column; align-items: flex-start; gap: 4px; }
  .phone-history-list { width: 100%; }
  .phone-history-chip { max-width: 100%; padding: 5px 10px; }
  .phone-history-number { font-size: 12px; }
  .phone-history-time { font-size: 10.5px; }
  .lead-quick-actions { width: 100%; justify-content: flex-start; flex-wrap: wrap; margin-left: 0; gap: 6px; }
  .lead-quick-actions > .btn,
  .lead-quick-actions > .lead-more { flex: 1 1 auto; }
  .lead-quick-actions > .lead-more > summary { width: 100%; justify-content: center; }
  .lead-quick-actions .btn { height: 40px !important; padding: 0 8px !important; font-size: 13px !important; }
  .lead-remark { font-size: 12px; line-height: 1.7; padding: 8px 10px; }
  .lead-more summary::-webkit-details-marker { display: none; }
  .lead-more summary::marker { content: ''; }
  .lead-focus { flex-direction: column; align-items: stretch; }
  .lead-focus-grid { grid-template-columns: 1fr 1fr; }
  .lead-focus-ai { grid-column: 1 / -1; }
  .lead-focus-btn { width: 100%; }
  .lead-cards { display: flex; }
  .lead-search { width: 100%; }
  .page-actions { width: 100%; }
  .page-actions > .btn { flex: 1; }
  .result-btn { min-height: 46px; }
  .timeline { gap: 12px; }
  .ai-two { grid-template-columns: 1fr; }
  .radar-box { flex-direction: column; align-items: center; }
  .radar { width: min(300px, 100%); }
  .radar-side { flex-direction: row; align-items: center; gap: 8px; }
  .release-mask { padding: 16px; align-items: end; }
  .release-card { width: 100%; border-radius: 18px; padding: 18px 16px calc(16px + env(safe-area-inset-bottom)); }
}
</style>
