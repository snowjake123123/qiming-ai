<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">主动触达</div>
        <div class="page-sub">
          按 A/B/C 分层和顾虑生成 AI 文案，通过企微群发 / 短信触达沉睡客户；企微群发需员工在企业微信确认发送，H5 留资会自动转人工并生成待办
        </div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="loading" @click="loadAll">{{ loading ? '加载中…' : '刷新' }}</button>
        <button v-if="isManager" class="btn btn-sm" @click="openConfig">策略配置</button>
        <button class="btn btn-sm btn-primary" @click="openCreate">新建触达</button>
      </div>
    </div>

    <div class="grid grid-4">
      <div class="metric accent">
        <div class="m-label">触达情况</div>
        <div class="m-value">{{ stats.sentCount || 0 }}<small>次已发送</small></div>
        <div class="m-hint">
          共 {{ stats.totalAttempts || 0 }} 次尝试 · 待员工确认 {{ stats.pendingCount || 0 }} · 失败 {{ stats.failedCount || 0 }}
        </div>
      </div>
      <div class="metric">
        <div class="m-label">回复与意向</div>
        <div class="m-value">{{ stats.replyCount || 0 }}<small>条回复</small></div>
        <div class="m-hint">
          回复率 {{ stats.replyRate || 0 }}% · 有意向 {{ stats.intentCount || 0 }} · 点击 {{ stats.clickCount || 0 }}
        </div>
      </div>
      <div class="metric">
        <div class="m-label">邀约与成交</div>
        <div class="m-value">{{ stats.inviteCount || 0 }}<small>个邀约</small></div>
        <div class="m-hint">
          邀约率 {{ stats.inviteRate || 0 }}% · 成交 {{ stats.dealCount || 0 }} · 成交率 {{ stats.dealRate || 0 }}%
        </div>
      </div>
      <div class="metric">
        <div class="m-label">触达成本</div>
        <div class="m-value">￥{{ money(stats.cost) }}</div>
        <div class="m-hint">
          单回复 ￥{{ money(stats.costPerReply) }} · 单邀约 ￥{{ money(stats.costPerInvite) }} · 单成交 ￥{{ money(stats.costPerDeal) }}
        </div>
      </div>
    </div>

    <div class="card pad-sm" style="margin-top: 14px">
      <div class="row" style="gap: 8px; flex-wrap: wrap">
        <span class="small muted">当前策略</span>
        <span class="tag" :class="config.enabled ? 'tag-jade' : 'tag-plain'">主动触达：{{ config.enabled ? '已启用' : '关闭' }}</span>
        <span class="tag" :class="stats.withinWindow ? 'tag-jade' : 'tag-amber'">
          时间窗：{{ config.timeWindowStart || '09:00' }} - {{ config.timeWindowEnd || '20:00' }}{{ stats.withinWindow ? '（可发送）' : '（当前不可发送）' }}
        </span>
        <span class="tag" :class="config.wecomReady ? 'tag-jade' : 'tag-plain'">企微群发：{{ config.wecomReady ? '已就绪' : '未就绪' }}</span>
        <span class="tag" :class="config.smsReady ? 'tag-jade' : 'tag-plain'">短信：{{ config.smsReady ? '已就绪' : '未就绪' }}</span>
        <span class="tag" :class="config.requireConsent ? 'tag-amber' : 'tag-plain'">营销授权：{{ config.requireConsent ? '必须已授权' : '仅排除已拒绝' }}</span>
        <span v-if="stats.optOutCount" class="tag tag-plain">退订 {{ stats.optOutCount }} 人</span>
      </div>
      <div class="small muted" style="margin-top: 8px">
        企微群发复用「客户联系群发」：客户需已加员工企微好友，任务创建后由员工在企微「群发助手」确认，受企微群发额度和最后互动员工限制；
        短信在时间窗内即时发送。回复与意向可通过 H5 留资自动记录，企微聊天回复请在活动详情里手动标记。
      </div>
    </div>

    <div class="card" style="margin-top: 14px">
      <div class="row" style="flex-wrap: wrap">
        <div class="seg">
          <button type="button" :class="{ on: tab === 'campaigns' }" @click="switchTab('campaigns')">触达活动</button>
          <button type="button" :class="{ on: tab === 'contacts' }" @click="switchTab('contacts')">沉睡客户名单</button>
        </div>
        <span class="spacer"></span>
        <span v-if="!isManager" class="small muted">策略配置仅校长 / 平台管理员可修改</span>
      </div>

      <template v-if="tab === 'campaigns'">
        <div class="table-wrap" style="margin-top: 12px">
          <table class="table">
            <thead>
            <tr>
              <th>活动</th>
              <th>状态</th>
              <th>触达尝试</th>
              <th>回复 / 邀约 / 成交</th>
              <th>成本</th>
              <th>创建时间</th>
              <th style="text-align: right">操作</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="c in campaigns" :key="c.id">
              <td>
                <b>{{ c.name }}</b>
                <div class="small muted">{{ c.tierFilter ? '仅 ' + c.tierFilter + ' 层' : '全部层级' }}</div>
              </td>
              <td>
                <span class="tag" :class="c.status === 'RUNNING' ? 'tag-amber' : 'tag-jade'">
                  {{ c.status === 'RUNNING' ? '进行中 / 待确认' : '已完成' }}
                </span>
              </td>
              <td class="small">
                发送成功 {{ c.sentCount }} · 待确认 {{ c.pendingCount }} · 失败 {{ c.failedCount }}
                <div class="small muted">共 {{ c.totalCount }} 条 · 跳过 {{ c.skippedCount }}</div>
              </td>
              <td class="small">
                回复 {{ c.replyCount }}（{{ c.replyRate }}%） · 邀约 {{ c.inviteCount }}（{{ c.inviteRate }}%）
                <div class="small muted">成交 {{ c.dealCount }}（{{ c.dealRate }}%） · 点击 {{ c.clickCount }}</div>
              </td>
              <td class="small mono">￥{{ money(c.cost) }}</td>
              <td class="small muted">{{ formatTime(c.createdAt) }}</td>
              <td style="text-align: right">
                <button class="btn btn-sm" @click="openDetail(c.id)">详情</button>
                <button class="btn btn-sm" :disabled="syncingId === c.id" @click="syncCampaign(c.id)">
                  {{ syncingId === c.id ? '同步中…' : '同步回执' }}
                </button>
              </td>
            </tr>
            <tr v-if="!campaigns.length">
              <td colspan="7">
                <div class="empty">
                  <b>还没有触达活动</b>
                  点击右上角「新建触达」，按当前策略筛选沉睡客户并生成 AI 文案
                </div>
              </td>
            </tr>
            </tbody>
          </table>
        </div>
      </template>

      <template v-else>
        <div class="row" style="gap: 8px; flex-wrap: wrap; margin-top: 12px">
          <input v-model.trim="contactFilter.keyword" class="input" style="width: 210px"
                 placeholder="孩子 / 家长 / 手机号 / 顾虑" @keyup.enter="loadContacts" />
          <select v-model="contactFilter.tier" class="select" style="width: 130px" @change="loadContacts">
            <option value="">全部层级</option>
            <option value="A">A 层</option>
            <option value="B">B 层</option>
            <option value="C">C 层</option>
          </select>
          <select v-model="contactFilter.blocked" class="select" style="width: 150px" @change="loadContacts">
            <option value="">全部状态</option>
            <option value="normal">正常可触达</option>
            <option value="blocked">已退订 / 拉黑</option>
          </select>
          <button class="btn btn-sm btn-primary" @click="loadContacts">查询</button>
          <span class="spacer"></span>
          <span class="small muted">分层与顾虑由线索阶段、意向与通话记录自动识别，可点「编辑」人工修正或加入黑名单</span>
        </div>
        <div class="table-wrap" style="margin-top: 12px">
          <table class="table">
            <thead>
            <tr>
              <th>客户</th>
              <th>分层</th>
              <th>顾虑标签</th>
              <th>授权</th>
              <th>触达状态</th>
              <th style="text-align: right">操作</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="c in contacts" :key="c.id">
              <td>
                <b>{{ c.childName || c.name }}</b>
                <div class="small muted">{{ c.parentName || '未填家长' }} · {{ c.phone || '无手机号' }}</div>
              </td>
              <td><span class="tag" :class="tierTag(c.tier)">{{ c.tier || '-' }} 层</span></td>
              <td class="small">{{ c.concerns || '未识别' }}</td>
              <td class="small">
                {{ consentLabel(c.consentStatus) }}
                <div v-if="c.wecomFriend" class="small muted">已加企微好友</div>
                <div v-else class="small muted">未绑定企微好友</div>
              </td>
              <td>
                <span v-if="c.optOut" class="tag tag-amber">已退订</span>
                <span v-else-if="c.blacklist" class="tag tag-cinnabar">黑名单</span>
                <span v-else class="tag tag-jade">可触达</span>
                <div v-if="c.lastContactAt" class="small muted" style="margin-top: 3px">最近 {{ formatTime(c.lastContactAt) }}</div>
              </td>
              <td style="text-align: right">
                <div class="row" style="gap: 4px; justify-content: flex-end; flex-wrap: wrap">
                  <button class="btn btn-sm" @click="openContactEdit(c)">编辑</button>
                  <button v-if="!c.wecomFriend" class="btn btn-sm btn-pine" @click="openWecomBind(c)">绑定企微好友</button>
                  <button v-else-if="c.wecomContactId" class="btn btn-sm btn-ghost" @click="unbindWecomFriend(c)">解绑好友</button>
                </div>
              </td>
            </tr>
            <tr v-if="!contacts.length">
              <td colspan="6">
                <div class="empty">
                  <b>暂无沉睡客户</b>
                  请先到「沉睡客户」页执行扫描，将长期未跟进或试听未转化的线索标记为沉睡
                </div>
              </td>
            </tr>
            </tbody>
          </table>
        </div>
      </template>
    </div>

    <!-- 策略配置 -->
    <Drawer :open="configOpen" title="主动触达策略配置" width="720px" @close="configOpen = false">
      <div class="stack">
        <div class="info-line">
          每层可分别配置触达渠道、最大次数、最短间隔与每日上限；发送只在时间窗内执行。短信 / 企微单次成本用于统计触达成本。
        </div>
        <div class="row" style="gap: 14px; flex-wrap: wrap">
          <label class="checkbox-item">
            <input type="checkbox" v-model="configForm.enabled" /> 启用主动触达
          </label>
          <label class="checkbox-item">
            <input type="checkbox" v-model="configForm.requireConsent" /> 必须明确授权营销才可触达
          </label>
        </div>
        <div class="field-row">
          <div class="field"><label>发送时间窗开始</label><input v-model="configForm.timeWindowStart" type="time" class="input" /></div>
          <div class="field"><label>发送时间窗结束</label><input v-model="configForm.timeWindowEnd" type="time" class="input" /></div>
          <div class="field"><label>短信单条成本（元）</label><input v-model="configForm.smsCost" type="number" min="0" step="0.01" class="input" /></div>
          <div class="field"><label>企微单次触达成本（元）</label><input v-model="configForm.wecomCost" type="number" min="0" step="0.01" class="input" /></div>
        </div>
        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <span class="tag" :class="config.wecomReady ? 'tag-jade' : 'tag-plain'">企微群发 {{ config.wecomReady ? '已就绪' : '未就绪' }}</span>
          <span class="tag" :class="config.smsReady ? 'tag-jade' : 'tag-plain'">短信 {{ config.smsReady ? '已就绪' : '未就绪' }}</span>
          <span class="small muted">企微群发需客户联系配置并启用；短信需先在「家校触达」配置阿里云短信</span>
        </div>

        <div v-for="(s, index) in configForm.strategies" :key="s.tier" class="strategy-card">
          <div class="row" style="flex-wrap: wrap">
            <span class="tag" :class="tierTag(s.tier)">{{ s.tier }} 层</span>
            <b class="small">{{ tierHint(s.tier) }}</b>
            <span class="spacer"></span>
            <label class="checkbox-item">
              <input type="checkbox" v-model="s.enabled" /> 启用
            </label>
          </div>
          <div class="field-row" style="margin-top: 10px">
            <div class="field">
              <label>触达渠道</label>
              <div class="row" style="gap: 8px; flex-wrap: wrap; min-height: 36px; align-items: center">
                <label class="checkbox-item"><input type="checkbox" value="WECOM" v-model="s.channels" /> 企微群发</label>
                <label class="checkbox-item"><input type="checkbox" value="SMS" v-model="s.channels" /> 短信</label>
              </div>
            </div>
            <div class="field">
              <label>最大触达次数</label>
              <input v-model.number="s.maxAttempts" type="number" min="1" max="20" class="input" />
            </div>
            <div class="field">
              <label>最短间隔（小时）</label>
              <input v-model.number="s.minIntervalHours" type="number" min="1" max="720" class="input" />
            </div>
            <div class="field">
              <label>每日上限</label>
              <input v-model.number="s.dailyLimit" type="number" min="1" max="10" class="input" />
            </div>
          </div>
        </div>
        <div class="row">
          <button class="btn" :disabled="configSaving" @click="configOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="configSaving" @click="saveConfig">
            {{ configSaving ? '保存中…' : '保存策略' }}
          </button>
        </div>
      </div>
    </Drawer>

    <!-- 新建触达活动 -->
    <Drawer :open="createOpen" title="新建主动触达" width="780px" @close="createOpen = false">
      <div class="stack">
        <div class="info-line">
          仅筛选当前已标记「沉睡」的线索：先按策略检查授权、黑名单、分层、频控与时间窗，再按分层 + 顾虑生成 AI 文案。
          企微群发会创建员工确认任务；短信在时间窗内即时发送，失败原因会记录在活动详情里。
        </div>
        <div class="field-row">
          <div class="field">
            <label>活动名称</label>
            <input v-model.trim="createForm.name" class="input" maxlength="100" placeholder="如 12 月沉睡家长试听邀约" />
          </div>
          <div class="field" style="max-width: 180px">
            <label>只触达分层</label>
            <select v-model="createForm.tier" class="select">
              <option value="">全部层级</option>
              <option value="A">A 层</option>
              <option value="B">B 层</option>
              <option value="C">C 层</option>
            </select>
          </div>
        </div>
        <div class="row">
          <button class="btn btn-sm btn-pine" :disabled="previewLoading" @click="runPreview">
            {{ previewLoading ? '计算中…' : '预览影响面' }}
          </button>
          <span v-if="preview" class="small muted">
            命中 {{ preview.summary.total }} 人 · 可触达 {{ preview.summary.eligible }} 人 · 跳过 {{ preview.summary.skipped }} 人
          </span>
        </div>
        <template v-if="preview">
          <div v-if="!preview.withinWindow" class="warn-line">
            当前不在发送时间窗（{{ preview.timeWindowStart }} - {{ preview.timeWindowEnd }}）内，请调整时间窗或稍后再发送。
          </div>
          <div v-if="!preview.wecomReady && !preview.smsReady" class="warn-line">
            企微群发与短信通道都未就绪，暂无可用触达渠道；请先完成客户联系配置或短信配置。
          </div>
          <div class="row" style="gap: 8px; flex-wrap: wrap">
            <span class="tag tag-jade">企微群发 {{ preview.summary.wecomCount }}</span>
            <span class="tag tag-amber">短信 {{ preview.summary.smsCount }}</span>
            <span v-for="(count, tier) in preview.summary.byTier" :key="tier" class="tag tag-plain">{{ tier }} 层 {{ count }}</span>
          </div>
          <div v-if="skipList.length" class="skip-list">
            <span class="small muted">跳过原因：</span>
            <span v-for="row in skipList" :key="row.reason" class="tag tag-plain">{{ row.reason }} {{ row.count }}</span>
          </div>
          <div class="table-wrap preview-table">
            <table class="table">
              <thead>
              <tr><th>客户</th><th>分层</th><th>顾虑</th><th>渠道</th><th>结果</th></tr>
              </thead>
              <tbody>
              <tr v-for="row in preview.items" :key="row.leadId">
                <td>
                  <b>{{ row.childName }}</b>
                  <div class="small muted">{{ row.parentName || '未填家长' }} · {{ row.phone || '无手机号' }}</div>
                </td>
                <td><span class="tag" :class="tierTag(row.tier)">{{ row.tier }}</span></td>
                <td class="small">{{ row.concerns || '未识别' }}</td>
                <td class="small">{{ row.eligible ? channelLabel(row.channel) : '—' }}</td>
                <td>
                  <span v-if="row.eligible" class="tag tag-jade">可触达</span>
                  <span v-else class="tag tag-plain">{{ row.reason }}</span>
                </td>
              </tr>
              <tr v-if="!preview.items.length">
                <td colspan="5"><div class="empty">当前没有命中沉睡客户，可先到「沉睡客户」页扫描</div></td>
              </tr>
              </tbody>
            </table>
          </div>
          <div v-if="preview.summary.total > preview.items.length" class="small muted">
            仅展示前 {{ preview.items.length }} 条，共命中 {{ preview.summary.total }} 人。
          </div>
        </template>
        <div v-else class="empty" style="padding: 18px">点击「预览影响面」查看当前策略下可触达的沉睡客户与跳过原因</div>
        <div class="row">
          <button class="btn" :disabled="creating" @click="createOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="creating || !preview || !preview.summary.eligible" @click="submitCreate">
            {{ creating ? '创建中…' : '创建并执行触达' }}
          </button>
        </div>
      </div>
    </Drawer>

    <!-- 活动详情 -->
    <Drawer :open="detailOpen" title="触达活动详情" width="880px" @close="detailOpen = false">
      <div v-if="detail" class="stack">
        <div class="row" style="flex-wrap: wrap">
          <div>
            <b style="font-size: 15px">{{ detail.name }}</b>
            <div class="small muted">
              {{ detail.tierFilter ? '仅 ' + detail.tierFilter + ' 层' : '全部层级' }} · 创建于 {{ formatTime(detail.createdAt) }}
            </div>
          </div>
          <span class="spacer"></span>
          <span class="tag" :class="detail.status === 'RUNNING' ? 'tag-amber' : 'tag-jade'">
            {{ detail.status === 'RUNNING' ? '进行中 / 待确认' : '已完成' }}
          </span>
        </div>
        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <span class="tag tag-plain">尝试 {{ detail.totalCount }}</span>
          <span class="tag tag-jade">已发送 {{ detail.sentCount }}</span>
          <span class="tag tag-amber">待员工确认 {{ detail.pendingCount }}</span>
          <span class="tag tag-cinnabar">失败 {{ detail.failedCount }}</span>
          <span class="tag tag-plain">点击 {{ detail.clickCount }}</span>
          <span class="tag tag-jade">回复 {{ detail.replyCount }}（{{ detail.replyRate }}%）</span>
          <span class="tag tag-amber">邀约 {{ detail.inviteCount }}（{{ detail.inviteRate }}%）</span>
          <span class="tag tag-plain">成交 {{ detail.dealCount }}（{{ detail.dealRate }}%）</span>
          <span class="tag tag-plain">成本 ￥{{ money(detail.cost) }}</span>
        </div>
        <div class="row">
          <button class="btn btn-sm btn-pine" :disabled="detailSyncing" @click="syncCampaign(detail.id)">
            {{ detailSyncing ? '同步中…' : '同步企微回执' }}
          </button>
          <span class="small muted">企微群发创建后需员工在企微「群发助手」确认；员工确认后再点同步更新发送结果。</span>
        </div>
        <div class="table-wrap">
          <table class="table">
            <thead>
            <tr>
              <th>客户</th>
              <th>分层 / 顾虑</th>
              <th>渠道</th>
              <th>状态</th>
              <th>文案 / 失败原因</th>
              <th style="text-align: right">操作</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="a in detail.attempts || []" :key="a.id">
              <td>
                <b>{{ a.childName || a.parentName || '客户' }}</b>
                <div class="small muted">{{ a.parentName || '未填家长' }} · {{ a.phone || '无手机号' }}</div>
              </td>
              <td class="small">
                <span class="tag" :class="tierTag(a.tier)">{{ a.tier || '-' }}</span>
                <div class="small muted" style="margin-top: 3px">{{ a.concerns || '未识别' }}</div>
              </td>
              <td class="small">{{ channelLabel(a.channel) }}</td>
              <td>
                <span class="tag" :class="attemptTag(a.status)">{{ attemptLabel(a.status) }}</span>
                <div v-if="a.failReason" class="small muted" style="margin-top: 3px">{{ a.failReason }}</div>
              </td>
              <td class="small">
                <div class="attempt-content">{{ a.content }}</div>
                <div v-if="a.linkUrl" class="small muted mono" style="margin-top: 3px">{{ a.linkUrl }}</div>
              </td>
              <td style="text-align: right">
                <div class="row" style="gap: 4px; justify-content: flex-end; flex-wrap: wrap">
                  <button v-if="a.linkUrl" class="btn btn-sm" @click="copyLink(a.linkUrl)">复制链接</button>
                  <template v-if="a.repliable">
                    <button class="btn btn-sm" :disabled="replyBusyId === a.id" @click="markAttempt(a, false)">记为回复</button>
                    <button class="btn btn-sm btn-pine" :disabled="replyBusyId === a.id" @click="markAttempt(a, true)">有意向</button>
                  </template>
                </div>
              </td>
            </tr>
            <tr v-if="!(detail.attempts || []).length">
              <td colspan="6"><div class="empty">本次没有成功创建触达记录</div></td>
            </tr>
            </tbody>
          </table>
        </div>
      </div>
      <div v-else class="empty" style="padding: 24px">加载中…</div>
    </Drawer>

    <!-- 编辑触达联系人 -->
    <Drawer :open="contactEditOpen" title="编辑触达联系人" width="460px" @close="contactEditOpen = false">
      <div class="stack">
        <div class="info-line">
          {{ contactEditForm.childName || contactEditForm.name }} · {{ contactEditForm.phone || '无手机号' }}
        </div>
        <div class="field-row">
          <div class="field">
            <label>客户分层</label>
            <select v-model="contactEditForm.tier" class="select">
              <option value="A">A 层 · 高意向</option>
              <option value="B">B 层 · 中意向</option>
              <option value="C">C 层 · 低意向</option>
            </select>
          </div>
          <div class="field">
            <label>授权状态</label>
            <select v-model="contactEditForm.consentStatus" class="select">
              <option value="UNKNOWN">未知</option>
              <option value="GRANTED">已授权营销</option>
              <option value="DENIED">已拒绝</option>
            </select>
          </div>
        </div>
        <div class="field">
          <label>顾虑标签（逗号分隔）</label>
          <input v-model.trim="contactEditForm.concerns" class="input" placeholder="如 价格贵,效果不确定" />
          <div class="field-hint">可选：价格贵、师资担心、时间不合适、效果不确定</div>
        </div>
        <div class="row" style="gap: 14px; flex-wrap: wrap">
          <label class="checkbox-item"><input type="checkbox" v-model="contactEditForm.optOut" /> 已退订，不再触达</label>
          <label class="checkbox-item"><input type="checkbox" v-model="contactEditForm.blacklist" /> 加入黑名单</label>
        </div>
        <div v-if="contactEditForm.blacklist" class="field">
          <label>拉黑原因（可选）</label>
          <input v-model.trim="contactEditForm.blacklistReason" class="input" maxlength="200" placeholder="如 家长明确拒绝联系" />
        </div>
        <div class="row">
          <button class="btn" :disabled="contactSaving" @click="contactEditOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="contactSaving" @click="saveContact">
            {{ contactSaving ? '保存中…' : '保存' }}
          </button>
        </div>
      </div>
    </Drawer>

    <!-- 绑定企微好友（客户联系关系） -->
    <Drawer :open="wecomBindOpen" title="绑定企微好友" width="680px" @close="wecomBindOpen = false">
      <div class="stack">
        <div class="info-line">
          正在为线索「{{ wecomBindTarget?.childName || wecomBindTarget?.name }}」绑定企微好友。
          主动触达的企微群发只能发给通过「客户联系」添加了员工企业微信的好友；线索沟通里绑定的「微信客服会话」不能用于群发。
        </div>
        <div class="row" style="gap: 8px">
          <input v-model.trim="wecomBindKeyword" class="input" placeholder="搜索客户昵称 / 手机号 / external_userid"
                 @keyup.enter="loadWecomFriends" />
          <button class="btn btn-sm" :disabled="wecomBindLoading" @click="loadWecomFriends">搜索</button>
        </div>
        <div v-if="wecomBindLoading" class="empty" style="padding: 18px">正在读取企微好友…</div>
        <div v-else-if="!wecomFriends.length" class="empty" style="padding: 18px">
          <b>暂无可绑定的企微好友</b>
          请先让客户通过员工企业微信名片或渠道活码添加员工为好友，并到「企业微信接入 → 客户联系」同步客户后再来绑定
        </div>
        <div v-else class="wecom-friend-list">
          <div v-for="f in wecomFriends" :key="f.id" class="wecom-friend-row">
            <div style="min-width: 0; flex: 1">
              <div class="row" style="gap: 6px; flex-wrap: wrap">
                <b>{{ f.name }}</b>
                <span v-if="f.phone" class="small muted">{{ f.phone }}</span>
              </div>
              <div class="small muted">接待员工 {{ f.staffName || '—' }} · {{ f.externalUserId }}</div>
              <div v-if="f.boundToCurrent" class="small" style="color: #1f5d45">已绑定当前线索</div>
              <div v-else-if="f.leadId" class="small muted">已绑定线索：{{ f.leadName }}</div>
            </div>
            <button v-if="!f.boundToCurrent" class="btn btn-sm" :class="{ 'btn-primary': f.available }"
                    :disabled="wecomBindSaving" @click="bindWecomFriend(f)">
              {{ f.available ? '绑定' : '转移绑定' }}
            </button>
            <span v-else class="tag tag-jade">当前线索</span>
          </div>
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
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const toast = ref('')
const loading = ref(false)
const tab = ref('campaigns')
const stats = ref({})
const config = ref({})
const campaigns = ref([])
const contacts = ref([])
const syncingId = ref(null)
const detailSyncing = ref(false)
const replyBusyId = ref(null)

const configOpen = ref(false)
const configSaving = ref(false)
const configForm = reactive({
  enabled: true, timeWindowStart: '09:00', timeWindowEnd: '20:00', requireConsent: false,
  smsCost: 0, wecomCost: 0, strategies: []
})

const createOpen = ref(false)
const previewLoading = ref(false)
const creating = ref(false)
const preview = ref(null)
const createForm = reactive({ name: '', tier: '' })

const detailOpen = ref(false)
const detail = ref(null)

const contactFilter = reactive({ keyword: '', tier: '', blocked: '' })
const contactEditOpen = ref(false)
const contactSaving = ref(false)
const contactEditForm = reactive({
  id: null, childName: '', name: '', phone: '', tier: 'C', concerns: '',
  consentStatus: 'UNKNOWN', optOut: false, blacklist: false, blacklistReason: ''
})
const wecomBindOpen = ref(false)
const wecomBindTarget = ref(null)
const wecomBindKeyword = ref('')
const wecomFriends = ref([])
const wecomBindLoading = ref(false)
const wecomBindSaving = ref(false)

const isManager = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const skipList = computed(() => {
  const reasons = preview.value?.summary?.skipReasons || {}
  return Object.entries(reasons).map(([reason, count]) => ({ reason, count }))
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}
const money = (value) => Number(value || 0).toFixed(2)
const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '—')
const tierTag = (tier) => (tier === 'A' ? 'tag-cinnabar' : tier === 'B' ? 'tag-amber' : 'tag-plain')
const tierHint = (tier) => ({
  A: '高意向客户，可提高触达频次，优先企微群发 + 短信',
  B: '中意向客户，按顾虑持续跟进，控制间隔',
  C: '低意向客户，低频轻触达，避免打扰'
}[tier] || '')
const channelLabel = (channel) => ({ WECOM: '企微群发', SMS: '短信', H5: 'H5' }[channel] || channel || '—')
const attemptLabel = (status) => ({
  PENDING_CONFIRM: '待员工确认发送',
  SENT: '已发送',
  FAILED: '发送失败',
  SKIPPED: '已跳过',
  REPLIED: '客户已回复',
  OPT_OUT: '已退订'
}[status] || status || '-')
const attemptTag = (status) => ({
  PENDING_CONFIRM: 'tag-amber',
  SENT: 'tag-jade',
  FAILED: 'tag-cinnabar',
  SKIPPED: 'tag-plain',
  REPLIED: 'tag-jade',
  OPT_OUT: 'tag-plain'
}[status] || 'tag-plain')
const consentLabel = (value) => ({ GRANTED: '已授权', UNKNOWN: '未记录', DENIED: '已拒绝' }[value] || '未记录')

const loadConfig = async () => {
  try {
    config.value = (await api.outreachConfig()) || {}
  } catch (e) {
    notify(e.message)
  }
}

const loadStats = async () => {
  try {
    stats.value = (await api.outreachStats()) || {}
  } catch (e) {
    notify(e.message)
  }
}

const loadCampaigns = async () => {
  try {
    campaigns.value = (await api.outreachCampaigns()) || []
  } catch (e) {
    notify(e.message)
  }
}

const loadContacts = async () => {
  const params = {}
  if (contactFilter.keyword) params.keyword = contactFilter.keyword
  if (contactFilter.tier) params.tier = contactFilter.tier
  if (contactFilter.blocked === 'blocked') params.blocked = true
  if (contactFilter.blocked === 'normal') params.blocked = false
  try {
    contacts.value = (await api.outreachContacts(params)) || []
  } catch (e) {
    notify(e.message)
  }
}

const loadAll = async () => {
  loading.value = true
  try {
    await Promise.all([loadConfig(), loadStats(), loadCampaigns()])
    if (tab.value === 'contacts') {
      await loadContacts()
    }
  } finally {
    loading.value = false
  }
}

const switchTab = (name) => {
  tab.value = name
  if (name === 'contacts') {
    loadContacts()
  }
}

const openConfig = () => {
  const data = config.value || {}
  Object.assign(configForm, {
    enabled: data.enabled !== false,
    timeWindowStart: data.timeWindowStart || '09:00',
    timeWindowEnd: data.timeWindowEnd || '20:00',
    requireConsent: Boolean(data.requireConsent),
    smsCost: Number(data.smsCost || 0),
    wecomCost: Number(data.wecomCost || 0),
    strategies: (data.strategies || []).map((s) => ({
      tier: s.tier,
      enabled: s.enabled !== false,
      channels: [...(s.channels || [])],
      maxAttempts: Number(s.maxAttempts || 3),
      minIntervalHours: Number(s.minIntervalHours || 48),
      dailyLimit: Number(s.dailyLimit || 1)
    }))
  })
  configOpen.value = true
}

const saveConfig = async () => {
  configSaving.value = true
  try {
    config.value = (await api.saveOutreachConfig({ ...configForm })) || {}
    configOpen.value = false
    notify('触达策略已保存')
    await loadStats()
  } catch (e) {
    notify(e.message)
  } finally {
    configSaving.value = false
  }
}

const openCreate = () => {
  Object.assign(createForm, { name: '', tier: '' })
  preview.value = null
  createOpen.value = true
}

const runPreview = async () => {
  previewLoading.value = true
  try {
    preview.value = (await api.outreachPreview({ ...createForm })) || {}
  } catch (e) {
    preview.value = null
    notify(e.message)
  } finally {
    previewLoading.value = false
  }
}

const submitCreate = async () => {
  creating.value = true
  try {
    const result = await api.outreachCreate({ ...createForm })
    notify(result?.message || '触达活动已创建')
    createOpen.value = false
    await loadAll()
    if (result?.id) {
      detail.value = result
      detailOpen.value = true
    }
  } catch (e) {
    notify(e.message)
  } finally {
    creating.value = false
  }
}

const openDetail = async (id) => {
  detailOpen.value = true
  detail.value = null
  try {
    detail.value = await api.outreachCampaignDetail(id)
  } catch (e) {
    notify(e.message)
    detailOpen.value = false
  }
}

const syncCampaign = async (id) => {
  syncingId.value = id
  detailSyncing.value = true
  try {
    const result = await api.outreachSyncCampaign(id)
    notify('企微群发回执已同步')
    if (detailOpen.value && detail.value?.id === id) {
      detail.value = result
    }
    await Promise.all([loadCampaigns(), loadStats()])
  } catch (e) {
    notify(e.message)
  } finally {
    syncingId.value = null
    detailSyncing.value = false
  }
}

const markAttempt = async (attempt, intent) => {
  replyBusyId.value = attempt.id
  try {
    const result = await api.outreachMarkReply(attempt.id, { intent })
    notify(result?.message || '已记录')
    if (detail.value?.id) {
      detail.value = await api.outreachCampaignDetail(detail.value.id)
    }
    await Promise.all([loadCampaigns(), loadStats()])
  } catch (e) {
    notify(e.message)
  } finally {
    replyBusyId.value = null
  }
}

const copyLink = async (url) => {
  try {
    await navigator.clipboard.writeText(url)
    notify('链接已复制')
  } catch (e) {
    notify(url)
  }
}

const openContactEdit = (contact) => {
  Object.assign(contactEditForm, {
    id: contact.id,
    childName: contact.childName || '',
    name: contact.name || '',
    phone: contact.phone || '',
    tier: contact.tier || 'C',
    concerns: contact.concerns || '',
    consentStatus: contact.consentStatus || 'UNKNOWN',
    optOut: Boolean(contact.optOut),
    blacklist: Boolean(contact.blacklist),
    blacklistReason: contact.blacklistReason || ''
  })
  contactEditOpen.value = true
}

const saveContact = async () => {
  contactSaving.value = true
  try {
    await api.updateOutreachContact(contactEditForm.id, {
      tier: contactEditForm.tier,
      concerns: contactEditForm.concerns,
      consentStatus: contactEditForm.consentStatus,
      optOut: contactEditForm.optOut,
      blacklist: contactEditForm.blacklist,
      blacklistReason: contactEditForm.blacklistReason
    })
    contactEditOpen.value = false
    notify('触达联系人已更新')
    await Promise.all([loadContacts(), loadStats()])
  } catch (e) {
    notify(e.message)
  } finally {
    contactSaving.value = false
  }
}

const loadWecomFriends = async () => {
  if (!wecomBindTarget.value?.leadId) return
  wecomBindLoading.value = true
  try {
    const params = { leadId: wecomBindTarget.value.leadId }
    if (wecomBindKeyword.value) params.keyword = wecomBindKeyword.value
    wecomFriends.value = (await api.outreachWecomFriends(params)) || []
  } catch (e) {
    notify(e.message)
  } finally {
    wecomBindLoading.value = false
  }
}

const openWecomBind = (contact) => {
  wecomBindTarget.value = contact
  wecomBindKeyword.value = ''
  wecomFriends.value = []
  wecomBindOpen.value = true
  loadWecomFriends()
}

const bindWecomFriend = async (friend) => {
  if (!wecomBindTarget.value?.leadId || !friend?.id) return
  const occupied = !!friend.leadId && !friend.boundToCurrent
  if (occupied && !window.confirm(`该企微好友已绑定线索「${friend.leadName || friend.leadId}」，确认转移到当前线索？转移后原线索将不再关联该好友。`)) return
  wecomBindSaving.value = true
  try {
    const res = await api.bindOutreachWecomFriend(wecomBindTarget.value.leadId, friend.id, occupied)
    notify(res?.message || '已绑定企微好友')
    wecomBindOpen.value = false
    await Promise.all([loadContacts(), loadStats()])
  } catch (e) {
    notify(e.message)
  } finally {
    wecomBindSaving.value = false
  }
}

const unbindWecomFriend = async (contact) => {
  if (!contact?.leadId || !contact?.wecomContactId) return
  if (!window.confirm('确认解绑当前线索与企微好友的关联？解绑后该客户将不再计入企微群发对象。')) return
  try {
    const res = await api.unbindOutreachWecomFriend(contact.leadId, contact.wecomContactId)
    notify(res?.message || '已解绑企微好友')
    await Promise.all([loadContacts(), loadStats()])
  } catch (e) {
    notify(e.message)
  }
}

onMounted(loadAll)
</script>

<style scoped>
.checkbox-item { display: inline-flex; align-items: center; gap: 6px; font-size: 12.5px; cursor: pointer; }
.checkbox-item input { accent-color: var(--pine); }
.field-hint { font-size: 11.5px; color: var(--ink-3); line-height: 1.6; }
.strategy-card { border: 1px solid var(--line); border-radius: 12px; padding: 12px; background: #FBFCFA; }
.strategy-card .field-row { gap: 10px; }
.strategy-card .field { min-width: 120px; }
.skip-list { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
.preview-table { max-height: 300px; overflow: auto; border: 1px solid var(--line); border-radius: 10px; }
.preview-table thead th { position: sticky; top: 0; z-index: 2; background: var(--card); }
.attempt-content { white-space: pre-wrap; word-break: break-word; line-height: 1.55; max-width: 360px; }
.wecom-friend-list { display: flex; flex-direction: column; gap: 8px; max-height: 420px; overflow: auto; }
.wecom-friend-row { display: flex; align-items: center; gap: 10px; padding: 10px; border: 1px solid var(--line); border-radius: 10px; background: #FBFCFA; }
</style>
