<template>
  <div class="page wecom-page" :class="{ 'single-module': agentOnly }" :style="{ '--pc-top-h': topH + 'px' }">
    <!-- 手机浏览器直接打开 /pc/wecom 时的独立顶栏：全局只保留一个返回入口，
         列表态返回工作台，会话态返回列表；会话操作收进「更多」 -->
    <div class="phone-bar">
      <button class="phone-back" type="button"
              :aria-label="mobileChat && active ? '返回会话列表' : '返回工作台'"
              :title="mobileChat && active ? '返回会话列表' : '返回工作台'" @click="onPhoneBack">
        <Icon name="arrow" :size="19" />
      </button>
      <template v-if="mobileChat && active">
        <div class="avatar sm" :style="{ background: 'var(--pine)' }">{{ initial(active) }}</div>
        <div class="phone-user">
          <b>{{ active.nickname }}</b>
          <span>{{ kfLabel(active) }} · {{ linkSummary(active) }}</span>
        </div>
      </template>
      <b v-else class="phone-title">微信客服会话</b>
      <span class="spacer"></span>
      <button v-if="mobileChat && active" class="phone-icon" type="button"
              :aria-expanded="String(phoneMoreOpen)" aria-label="更多会话操作" title="更多会话操作"
              @click="phoneMoreOpen = !phoneMoreOpen">⋯</button>
      <button v-else class="phone-icon" type="button" aria-label="刷新会话" title="刷新会话" @click="refreshForPhone">
        <Icon name="renew" :size="18" />
      </button>
    </div>
    <div v-if="mobileChat && active && phoneMoreOpen" class="phone-more">
      <button type="button" :disabled="analyzing" @click="phoneAction(analyze)">
        <Icon name="spark" :size="16" /> {{ analyzing ? '分析中…' : 'AI 分析' }}
      </button>
      <button type="button" @click="phoneAction(openMinutes)">
        <Icon name="feedback" :size="16" /> AI 纪要
      </button>
      <button type="button" @click="phoneAction(() => loadMessages(active))">
        <Icon name="renew" :size="16" /> 刷新消息
      </button>
      <button type="button" @click="phoneAction(() => active.leadId ? goLead(active.leadId) : openLeadPicker(active))">
        <Icon name="leads" :size="16" /> {{ active.leadId ? '查看线索' : '关联线索' }}
      </button>
      <button type="button" @click="phoneAction(() => active.studentId ? openReminder() : openStudentPicker(active))">
        <Icon name="students" :size="16" /> {{ active.studentId ? '推送提醒' : '关联学员' }}
      </button>
      <button v-if="active.leadId" type="button" @click="phoneAction(unbindLead)">
        <Icon name="close" :size="16" /> 解绑线索
      </button>
      <button v-if="active.studentId" type="button" @click="phoneAction(unbindStudent)">
        <Icon name="close" :size="16" /> 解绑学员
      </button>
      <button v-if="active.leadId && active.studentId" type="button" @click="phoneAction(unbindBoth)">
        <Icon name="close" :size="16" /> 两个都解绑
      </button>
      <button type="button" @click="phoneAction(openCard)">
        <Icon name="work" :size="16" /> 发名片
      </button>
    </div>
    <div class="page-head">
      <div>
        <div class="row" style="gap: 8px; flex-wrap: wrap; align-items: center">
          <div class="page-title">微信客服会话</div>
          <span class="tag" :class="agentOnly ? 'tag-jade' : (config.configured ? 'tag-jade' : 'tag-amber')">
            {{ !pageReady ? '加载中…' : (agentOnly ? '微信客服会话' : (config.configured ? '已配置企微' : '未配置企微')) }}
          </span>
          <span class="tag tag-plain" v-if="pageReady && kfList.length">{{ kfList.length }} 个客服账号</span>
          <span v-if="!agentOnly && config.accessMode === 'PROVIDER'" class="tag tag-plain">服务商代管</span>
          <span v-if="agentOnly" class="tag tag-plain">{{ agentRoleLabel }} · 可查看与回复</span>
        </div>
        <div class="page-sub" style="margin-top: 4px">通过微信客服与家长微信直接沟通，消息落库可追溯</div>
      </div>
      <div class="page-actions" v-if="!agentOnly">
        <!-- 状态徽标统一放在标题左侧；自动回复开关与渠道设置并排放在右侧，避免单独换行 -->
        <div v-if="pageReady" class="auto-reply" :title="config.autoReply !== 0 ? '家长新消息会自动生成回复，转人工会话暂停' : '已关闭，仅人工在会话里回复'">
          <span class="auto-label">AI 自动回复</span>
          <button class="switch" :class="{ on: config.autoReply !== 0 }" :disabled="!config.configured"
                  :aria-label="config.autoReply !== 0 ? '关闭 AI 自动回复' : '开启 AI 自动回复'"
                  @click="toggleAutoReply">
            <i></i>
          </button>
          <span class="auto-desc">{{ config.autoReply !== 0 ? '家长新消息会自动生成回复，转人工会话暂停' : '已关闭，仅人工在会话里回复' }}</span>
        </div>
        <button class="btn btn-primary btn-sm" @click="openChannel('config')" title="对接配置、接入方式与授权管理">
          <Icon name="work" :size="14" /> 渠道设置
        </button>
      </div>
    </div>

    <ModuleTabs v-if="!agentOnly" :items="moduleTabs" label="企微模块" />

    <div v-if="!pageReady" class="card setup page-skeleton" aria-busy="true">
      <div class="sk-line w40" style="height: 16px"></div>
      <div class="sk-line w70"></div>
      <div class="sk-line w60"></div>
      <div class="sk-line w90"></div>
    </div>
    <div v-else-if="!config.configured && !agentOnly" class="card setup">
      <div class="setup-head">
        <div class="avatar lg" style="background: var(--pine)"><Icon name="chat" :size="20" /></div>
        <div>
          <b style="font-size: 16px">先完成企业微信对接</b>
          <div class="small muted">配置后即可在平台上收家长微信消息、直接回复</div>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-primary" @click="openSettings">开始配置</button>
      </div>
      <ol class="steps">
        <li><b>登录企业微信管理后台</b>（<a href="https://work.weixin.qq.com/" target="_blank" rel="noopener">work.weixin.qq.com</a>，需企业管理员微信扫码）</li>
        <li><b>拿 CorpID（企业 ID）</b>：我的企业 → 企业信息 → 页面底部「企业ID」，ww 开头</li>
        <li><b>开通「微信客服」并拿 Secret / 客服 ID</b>：应用管理 → 微信客服 → 开发配置，复制「微信客服 Secret」；在客服账号里点开账号即可看到客服 ID（open_kfid，wk 开头）。点「开始配置」后每个字段都有详细位置说明；保存 CorpID + Secret 后也可以点「测试连接」自动拉取客服 ID</li>
        <li><b>配置回调</b>：应用管理 → 微信客服 → 开发配置 → 回调配置，点「随机获取」生成 Token 与 EncodingAESKey；把本页回调 URL 填到企微的回调 URL，先保存本页再点企微保存</li>
        <li><b>可选：企业应用 Secret</b> 在「应用管理 → 自建 → 应用详情」获取，用于读取通讯录/选择接待人员；只使用微信客服聊天可先不填</li>
        <li><b>家长先发一条消息</b>给客服，之后就能在这里看到会话并回复（微信客服规则限制，不能主动群发）</li>
      </ol>
      <div class="callback">
        <span class="small muted">当前回调 URL（公网可访问，可在「开始配置」里修改）</span>
        <code>{{ config.callbackUrl || '/' }}</code>
      </div>
    </div>

    <div v-else class="chat-shell" :class="{ 'mv-chat': mobileChat }">
      <aside class="conv-panel">
        <div class="conv-head">
          <input v-model="keyword" class="input" placeholder="搜索昵称 / 备注 / 线索" />
          <button class="btn btn-sm btn-ghost read-all" :disabled="!totalUnread" title="把可见会话的未读一次清掉"
                  @click="markAllRead">全部已读</button>
          <button class="btn btn-sm" title="发起新会话：生成客服二维码/链接" @click="openInviteQr()">新会话</button>
          <button class="btn btn-sm btn-ghost" title="搜索聊天内容" @click="openMsgSearch">搜消息</button>
          <button class="btn btn-sm" @click="loadConversations"><Icon name="renew" :size="13" /></button>
        </div>
        <div class="conv-scope-tabs">
          <button type="button" :class="{ on: convScope === 'current' }" @click="switchScope('current')">当前会话</button>
          <button type="button" :class="{ on: convScope === 'deleted' }" @click="switchScope('deleted')">回收站</button>
          <button type="button" :class="{ on: convScope === 'history' }" @click="switchScope('history')">历史主体</button>
          <button type="button" class="conv-export-btn" title="导出当前列表 CSV" @click="exportConversations">导出</button>
        </div>
        <div v-if="agentOnly" class="scope-hint">{{ scopeHintText }}</div>
        <div class="conv-filter-row">
          <select v-model="convStatusFilter" class="select kf-select" aria-label="按状态筛选会话">
            <option value="">全部状态</option>
            <option value="unread">未读</option>
            <option value="pending">待回复</option>
            <option value="human">人工接待</option>
            <option value="important">重要</option>
            <option value="muted">免打扰</option>
          </select>
          <select v-if="kfList.length && convScope !== 'history'" v-model="kfFilter" class="select kf-select" aria-label="按客服筛选会话（括号内为会话数）">
            <option value="">全部客服（{{ conversations.length }}）</option>
            <option v-for="kf in kfOptions" :key="kf.openKfId" :value="kf.openKfId">
              {{ kf.name }}（{{ kf.count }} 个会话）
            </option>
          </select>
        </div>
        <div v-if="listError && conversations.length" class="list-error-bar" role="alert">
          <span>会话刷新失败：{{ listError }}</span>
          <button class="btn btn-sm btn-ghost" @click="loadConversations()">重试</button>
        </div>
        <div class="conv-list">
          <template v-if="listLoading && !conversations.length">
            <div v-for="n in 4" :key="'sk' + n" class="conv-item conv-sk">
              <span class="sk-avatar"></span>
              <div class="conv-meta">
                <span class="sk-line w60"></span>
                <span class="sk-line w90"></span>
                <span class="sk-line w40"></span>
              </div>
            </div>
          </template>
          <div v-else-if="listError && !conversations.length" class="conv-state" role="alert">
            <b>会话加载失败</b>
            <span>{{ listError }}</span>
            <button class="btn btn-sm" @click="loadConversations()">重试</button>
          </div>
          <template v-else>
            <div v-for="c in filteredConversations" :key="c.externalUserId + '|' + c.openKfId" class="conv-item"
                 :class="{ on: isActive(c), pinned: c.pinned, muted: c.muted, history: c.history }"
                 role="button" tabindex="0" @click="openConversation(c)" @keyup.enter="openConversation(c)">
              <div class="avatar" :style="{ background: 'var(--pine)' }">{{ initial(c) }}</div>
              <div class="conv-meta">
                <b>
                  <span v-if="c.pinned" class="conv-pin" title="已置顶">📌</span>
                  {{ c.nickname }}
                  <span v-if="c.muted" class="conv-muted" title="免打扰">🔕</span>
                </b>
                <span>{{ c.remark ? '[' + c.remark + '] ' : '' }}{{ c.lastMessage || '暂无消息' }}</span>
                <div class="row conv-tags">
                  <em v-if="c.history" class="kf-tag history-tag">历史主体</em>
                  <em v-else class="kf-tag conv-kf">{{ kfLabel(c) }}</em>
                  <em v-if="c.important" class="kf-tag important-tag">重要</em>
                  <em v-if="c.replyStatus === 'PENDING'" class="kf-tag reply-pending">待回复</em>
                  <em v-else-if="c.replyStatus === 'AI_REPLIED'" class="kf-tag reply-ai">AI 已回</em>
                  <em v-else-if="c.replyStatus === 'REPLIED'" class="kf-tag reply-done">已回复</em>
                  <em v-if="c.platformHandoff && c.handoffStatus === 'QUEUED'" class="kf-tag handoff-queued">待认领</em>
                  <em v-else-if="c.handoffStatus === 'HUMAN'" class="kf-tag handoff-human">
                    人工接待{{ c.assignedAgentName ? ' · ' + c.assignedAgentName : '' }}
                  </em>
                  <em v-else-if="c.platformHandoff && c.handoffStatus === 'CLOSED'" class="kf-tag handoff-closed">人工已结束</em>
                  <!-- 线索/学员都未关联时只留一个「未关联」，避免两个同样的状态并排误导 -->
                  <em v-if="c.leadId" class="kf-tag lead-tag">线索 · {{ c.leadName }}</em>
                  <em v-if="c.studentId" class="kf-tag student-tag">学员 · {{ c.studentName }}</em>
                  <em v-if="!c.leadId && !c.studentId && !c.history" class="kf-tag off">未关联</em>
                </div>
                <div v-if="convScope === 'current'" class="conv-item-actions" @click.stop>
                  <button type="button" @click="toggleConvState(c, 'pinned', !c.pinned)">{{ c.pinned ? '取消置顶' : '置顶' }}</button>
                  <button type="button" @click="toggleConvState(c, 'muted', !c.muted)">{{ c.muted ? '取消免打扰' : '免打扰' }}</button>
                  <button type="button" @click="markConversationUnread(c)">标未读</button>
                  <button type="button" @click="deleteConversation(c)">删除</button>
                </div>
                <div v-else-if="convScope === 'deleted'" class="conv-item-actions" @click.stop>
                  <button type="button" @click="restoreConversation(c)">恢复会话</button>
                </div>
              </div>
              <div class="conv-side">
                <span class="small muted">{{ shortTime(c.lastMessageTime) }}</span>
                <span v-if="c.unread" class="unread">{{ c.unread > 99 ? '99+' : c.unread }}</span>
              </div>
            </div>
            <div v-if="!filteredConversations.length" class="empty">
              <template v-if="convScope === 'deleted'"><b>回收站为空</b>删除的会话会出现在这里，可随时恢复</template>
              <template v-else-if="convScope === 'history'"><b>暂无历史主体会话</b>更换企业主体后，旧主体会话会保留在这里只读查看</template>
              <template v-else><b>还没有家长会话</b>家长给任一个客服发消息后会自动出现，或点右上角「新会话」生成客服二维码邀请客户发起</template>
            </div>
          </template>
        </div>
      </aside>

      <section class="chat-panel">
        <template v-if="active">
          <div class="chat-head">
            <button class="btn btn-sm btn-ghost chat-back" aria-label="返回会话列表" @click="backToList">← 列表</button>
            <div class="avatar sm" :style="{ background: 'var(--pine)' }">{{ initial(active) }}</div>
            <div class="chat-user">
              <b class="small">{{ active.nickname }}</b>
              <div class="row" style="gap: 6px; flex-wrap: wrap">
                <button class="lead-link" :class="{ bound: active.leadId }"
                        @click="active.leadId ? goLead(active.leadId) : openLeadPicker(active)">
                  {{ active.leadId ? '线索：' + active.leadName + ' →' : '未关联线索 · 点击关联' }}
                </button>
                <!-- 学员家长：已关联时可跳转学员档案，并提供推送提醒 / 线索与学员解绑 -->
                <template v-if="active.studentId">
                  <button class="student-link bound" @click="goStudent(active.studentId)">
                    学员：{{ active.studentName }} →
                  </button>
                  <button class="btn btn-sm btn-ghost student-btn" @click="openReminder">推送提醒</button>
                </template>
                <button v-else class="student-link" @click="openStudentPicker(active)">未关联学员 · 点击关联</button>
                <div v-if="active.leadId || active.studentId" class="unbind-wrap">
                  <button class="btn btn-sm btn-ghost student-btn" type="button"
                          :aria-expanded="String(unbindOpen)" @click="unbindOpen = !unbindOpen">解绑 ▾</button>
                  <div v-if="unbindOpen" class="unbind-menu">
                    <button type="button" :disabled="!active.leadId" @click="unbindLead">解绑线索</button>
                    <button type="button" :disabled="!active.studentId" @click="unbindStudent">解绑学员</button>
                    <button type="button" :disabled="!active.leadId && !active.studentId" @click="unbindBoth">两个都解绑</button>
                  </div>
                </div>
              </div>
            </div>
            <span class="spacer"></span>
            <span class="tag tag-plain chat-kf">{{ kfLabel(active) }}</span>
            <span v-if="active.history" class="tag tag-amber">历史主体 · 只读</span>
            <span v-else class="tag" :class="active.canReply ? 'tag-jade' : 'tag-amber'">{{ replyWindowLabel(active) }}</span>
            <button class="btn btn-sm" :disabled="analyzing" @click="analyze">
              <Icon name="spark" :size="13" /> {{ analyzing ? '分析中…' : 'AI 分析' }}
            </button>
            <button class="btn btn-sm" @click="openMinutes">
              <Icon name="feedback" :size="13" /> AI 纪要
            </button>
            <button v-if="platformHandoffUi" class="btn btn-sm" :class="{ 'btn-pine': activeHandoff === 'AI' }"
                    :disabled="handoffBusy" @click="onHeaderHandoff">
              {{ headerHandoffLabel }}
            </button>
            <div class="more-wrap">
              <button class="btn btn-sm" type="button" :aria-expanded="String(moreOpen)" @click="moreOpen = !moreOpen">
                更多 ▾
              </button>
              <div v-if="moreOpen" class="more-menu">
                <template v-if="!active.history">
                  <button type="button" @click="toggleActiveState('pinned', !active.pinned)">{{ active.pinned ? '取消置顶' : '置顶会话' }}</button>
                  <button type="button" @click="toggleActiveState('muted', !active.muted)">{{ active.muted ? '取消免打扰' : '免打扰' }}</button>
                  <button type="button" @click="toggleActiveState('important', !active.important)">{{ active.important ? '取消重要' : '标记重要' }}</button>
                  <button type="button" @click="editConversationRemark">会话备注</button>
                  <button type="button" @click="markConversationUnread(active); moreOpen = false">标记未读</button>
                  <button type="button" @click="deleteActiveConversation">删除会话</button>
                  <button type="button" @click="openInviteQr(active.openKfId)">邀请客户重新发消息</button>
                </template>
                <button type="button" @click="openCardFromMore"><Icon name="work" :size="13" /> 发名片</button>
                <button type="button" @click="refreshFromMore"><Icon name="renew" :size="13" /> 刷新消息</button>
                <button v-if="!agentOnly && !standaloneMode && !active.platformHandoff" type="button"
                        @click="transferFromMore">转接接待人员</button>
              </div>
            </div>
          </div>

          <div v-if="active.history" class="history-banner">
            <span>该会话属于历史企业主体（{{ active.corpId || 'LEGACY' }}），仅可查看，不能发送消息。</span>
            <button class="btn btn-sm btn-pine" type="button" @click="openInviteQr(active.openKfId)">邀请客户重新发起会话</button>
          </div>

          <!-- 平台内转人工状态条：AI 暂停，由平台坐席认领 / 接待 / 交回 AI -->
          <div v-if="platformHandoffUi && activeHandoff !== 'AI'" class="handoff-bar"
               :class="'hs-' + activeHandoff.toLowerCase()">
            <span class="handoff-dot"></span>
            <span class="small">
              <b>{{ handoffLabel(activeHandoff) }}</b>
              <template v-if="active.assignedAgentName"> · 坐席：{{ active.assignedAgentName }}</template>
              <template v-if="active.handoffNote && activeHandoff === 'QUEUED'"> · {{ active.handoffNote }}</template>
              · AI 自动回复已暂停
            </span>
            <span class="spacer"></span>
            <button v-if="canClaimActive" class="btn btn-sm btn-primary" :disabled="handoffBusy" @click="claimHandoff">
              {{ activeHandoff === 'AI' ? '我来接管' : '我来认领' }}
            </button>
            <button v-if="activeHandoff === 'HUMAN'" class="btn btn-sm" :disabled="handoffBusy" @click="closeHandoff">结束人工</button>
            <button class="btn btn-sm" :disabled="handoffBusy" @click="resumeHandoff">交回 AI</button>
          </div>

          <div class="ai-panel memory-card" :class="{ 'is-empty': !active.aiSummary, 'is-collapsed': !memoryOpen }">
            <div class="ai-panel-head">
              <div class="ai-panel-title">
                <span class="ai-label">AI 客户记忆</span>
                <span v-if="active.aiStage" class="tag tag-jade">{{ active.aiStage }}</span>
                <span v-for="tag in tagList" :key="tag" class="tag tag-plain">{{ tag }}</span>
                <span v-if="!memoryOpen && active.aiSummary" class="ai-preview">{{ active.aiSummary }}</span>
              </div>
              <div class="ai-panel-actions">
                <button class="btn btn-sm btn-ghost" @click="memoryOpen = !memoryOpen">
                  {{ memoryOpen ? '收起' : '展开' }}
                </button>
                <button class="btn btn-sm btn-ghost" :disabled="memoryLoading" @click="refreshMemory">
                  {{ memoryLoading ? '整理中…' : (active.aiSummary ? '刷新记忆' : '生成记忆') }}
                </button>
              </div>
            </div>
            <div v-if="memoryOpen" class="ai-panel-body">
              <p v-if="active.aiSummary" class="ai-panel-text">{{ active.aiSummary }}</p>
              <p v-else class="ai-panel-placeholder">暂无客户记忆，点击「生成记忆」从最近对话沉淀阶段、标签与下一步动作，AI 接待时会自动参考。</p>
              <div v-if="active.aiNextAction" class="ai-next-action">
                <span class="ai-sublabel">建议下一步</span>
                <span>{{ active.aiNextAction }}</span>
              </div>
            </div>
          </div>

          <div v-if="analysis" class="ai-panel analysis">
            <div class="ai-panel-head">
              <div class="ai-panel-title">
                <span class="ai-label">AI 会话分析</span>
                <span class="tag tag-amber">意向 {{ analysis.intentLevel }}</span>
                <span v-for="o in analysis.objections || []" :key="o" class="tag tag-plain">{{ o }}</span>
              </div>
              <div class="ai-panel-actions">
                <button class="btn btn-sm btn-ghost analysis-collapse" @click="analysis = null">收起</button>
              </div>
            </div>
            <div class="ai-panel-body">
              <p class="ai-panel-text">{{ analysis.summary }}</p>
              <div v-if="(analysis.suggestedReplies || []).length" class="ai-suggest-replies">
                <span class="ai-sublabel">建议回复（点击填入输入框）</span>
                <div class="reply-chip-list">
                  <button v-for="(r, i) in analysis.suggestedReplies || []" :key="i" class="reply-chip" @click="draft = r">
                    {{ r }}
                  </button>
                </div>
              </div>
            </div>
          </div>

          <div v-if="messagesError && messages.length" class="list-error-bar msg-error-bar" role="alert">
            <span>消息刷新失败：{{ messagesError }}</span>
            <button class="btn btn-sm" @click="loadMessages(active)">重试</button>
          </div>
          <div ref="scrollBox" class="messages" aria-live="polite" @scroll="onMessagesScroll">
            <template v-if="messagesLoading">
              <div v-for="n in 3" :key="'msk' + n" class="sk-bubble" :class="{ out: n === 2 }">
                <span class="sk-line w70"></span>
                <span class="sk-line w40"></span>
              </div>
            </template>
            <div v-else-if="messagesError && !messages.length" class="msg-state" role="alert">
              <b>消息加载失败</b>
              <span>{{ messagesError }}</span>
              <button class="btn btn-sm" @click="loadMessages(active, { loading: true })">重试</button>
            </div>
            <template v-else>
              <div v-for="m in messages" :key="m.id" class="msg-row" :class="m.direction === 'OUT' ? 'out' : 'in'">
                <div class="bubble" :class="[m.direction === 'OUT' ? 'bubble-out' : 'bubble-in',
                                              m.mediaPath && m.msgType !== 'voice' ? 'bubble-media' : '']">
                  <img v-if="m.msgType === 'image' && m.mediaPath" class="msg-image"
                       :src="api.fileUrl(m.mediaPath)" alt="图片消息" @click="previewImage(m.mediaPath)" />
                  <video v-else-if="m.msgType === 'video' && m.mediaPath" class="msg-video"
                         :src="api.fileUrl(m.mediaPath)" controls></video>
                  <VoicePlayer v-else-if="m.msgType === 'voice'"
                               :src="voiceSrc(m)" :name="voiceName(m)" />
                  <a v-else-if="m.msgType === 'file' && m.mediaPath" class="msg-file"
                     :href="api.fileUrl(m.mediaPath)" :download="m.fileName || ''">
                    <Icon name="file" :size="16" />
                    <span>{{ m.fileName || '文件' }}</span>
                  </a>
                  <div v-else-if="m.msgType === 'business_card'" class="msg-card">
                    <b><Icon name="work" :size="14" /> 企业微信名片</b>
                    <span>{{ (m.content || '').replace(/^企业微信名片\s*·\s*/, '') }}</span>
                    <em>点击名片可添加员工企业微信</em>
                  </div>
                  <p v-else class="msg-text" v-html="chatHtml(m.content)"></p>
                  <span class="msg-time">
                    <em v-if="m.sendStatus === 'FAILED'" class="auto-mark fail-mark">发送失败</em>
                    <em v-else-if="m.sendStatus === 'RECALLED'" class="auto-mark">已撤回</em>
                    <em v-if="m.senderName" class="auto-mark">{{ m.senderName }}</em>
                    <em v-if="m.autoReply" class="auto-mark">AI 自动</em>
                    <em v-else-if="m.openKfId && m.openKfId !== active.openKfId" class="auto-mark">{{ kfNameOf(m.openKfId) }}</em>
                    {{ shortTime(m.sendTime) }}
                  </span>
                </div>
              </div>
              <div v-if="!messages.length" class="empty"><b>还没有消息</b>对方发来消息后可在下方直接回复</div>
            </template>
          </div>

          <div v-if="active && suggestEnabled" class="ai-suggest">
            <div class="ai-suggest-head">
              <span class="ai-label"><Icon name="spark" :size="12" /> AI 建议回复</span>
              <span class="small muted suggest-tip">点击填入可修改后发送</span>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-ghost" :disabled="suggestLoading" @click="loadSuggestions(true)">
                {{ suggestLoading ? '生成中…' : (suggestions.length ? '换一换' : '生成建议') }}
              </button>
              <button v-if="suggestions.length > 1" class="btn btn-sm btn-ghost" @click="suggestExpanded = !suggestExpanded">
                {{ suggestExpanded ? '只留最佳' : '展开更多（' + suggestions.length + '）' }}
              </button>
              <button v-if="suggestions.length" class="btn btn-sm btn-ghost"
                      @click="suggestions = []; suggestExpanded = false">收起</button>
            </div>
            <div v-if="suggestError" class="small muted suggest-err">{{ suggestError }}</div>
            <div v-else-if="suggestions.length" class="ai-suggest-list" :class="{ expanded: suggestExpanded }">
              <button v-for="(s, i) in visibleSuggestions" :key="i" class="suggest-chip" @click="useSuggestion(s)">{{ s }}</button>
            </div>
          </div>

          <div v-if="active.history" class="composer-disabled">
            <span>历史企业主体会话仅可查看，不能发送消息。</span>
            <button class="btn btn-sm btn-pine" type="button" @click="openInviteQr(active.openKfId)">邀请客户重新发起会话</button>
          </div>
          <div v-else-if="!active.canReply" class="composer-disabled">
            <span>客户超过 48 小时未发送消息，无法继续回复（微信客服规则限制）。</span>
            <button class="btn btn-sm btn-pine" type="button" @click="openInviteQr(active.openKfId)">邀请客户重新发消息</button>
          </div>
          <div v-else class="composer">
            <button class="btn btn-sm attach-btn" title="发送图片或文件" :disabled="fileSending" @click="pickFile">
              <Icon name="paperclip" :size="16" />
            </button>
            <button class="btn btn-sm attach-btn" title="快捷话术" @click="toggleQuickReplies">话术</button>
            <button class="btn btn-sm attach-btn" title="插入表情" @click="emojiOpen = !emojiOpen">😊</button>
            <input ref="fileInput" type="file" hidden
                   accept="image/*,video/*,audio/*,.pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.zip,.txt"
                   @change="sendFile" />
            <textarea ref="composerInput" v-model="draft" class="textarea chat-input" rows="2"
                      :placeholder="isPhone ? '回复…' : '输入回复，Enter 发送，Shift + Enter 换行'"
                      @input="autoGrow" @keydown.enter.exact.prevent="send"></textarea>
            <button class="btn btn-primary" :disabled="!draft.trim() || sending" @click="send">
              <Icon name="send" :size="14" /> {{ sending ? '发送中…' : '发送' }}
            </button>
            <div v-if="emojiOpen" class="emoji-panel">
              <button v-for="emoji in quickEmojis" :key="emoji" class="emoji-item"
                      @click="insertEmoji(emoji)">{{ emoji }}</button>
            </div>
            <div v-if="quickReplyOpen" class="quick-reply-panel">
              <div class="quick-reply-head">
                <b>快捷话术</b>
                <button type="button" class="btn-link" @click="quickReplyOpen = false">关闭</button>
              </div>
              <div v-if="quickReplyLoading" class="small muted">加载中…</div>
              <div v-else-if="!quickReplies.length" class="small muted">暂无话术，可到「销售话术库」添加</div>
              <button v-for="s in quickReplies" :key="s.id" type="button" class="quick-reply-item" @click="applyQuickReply(s)">
                <b>{{ s.title || '话术' }}</b>
                <span>{{ s.content }}</span>
              </button>
            </div>
          </div>
        </template>
        <div v-else class="empty"><b>选择左侧会话</b>查看与家长的微信聊天记录</div>
      </section>
    </div>

    <Drawer :open="settingsOpen" title="渠道设置" width="640px" @close="settingsOpen = false">
      <div class="stack">
        <div class="channel-tabs chip-tabs" role="tablist" aria-label="渠道设置分区">
          <button type="button" role="tab" :aria-selected="channelTab === 'config'"
                  :class="{ on: channelTab === 'config' }" @click="switchChannelTab('config')">对接配置</button>
          <button type="button" role="tab" :aria-selected="channelTab === 'auth'"
                  :class="{ on: channelTab === 'auth' }" @click="switchChannelTab('auth')">接入与授权</button>
          <span class="spacer"></span>
          <button v-if="channelTab === 'config' && config.configured" type="button" class="btn btn-sm"
                  :disabled="syncing" @click="sync" title="刷新客服账号列表，并同步全部有效客服账号的最新消息">
            <Icon name="renew" :size="13" /> {{ syncing ? '同步中…' : '同步全部消息' }}
          </button>
        </div>

        <template v-if="channelTab === 'config'">
        <div class="info-line">
          使用「微信客服」通道对接家长微信。配置信息仅保存在本地数据库，Secret 不会回显。下面每个字段都标注了「是什么 / 去哪找」。
        </div>
        <div class="info-line legacy-banner">
          企业主体、Secret 与回调密钥已统一到
          <router-link to="/pc/wecom-access" class="btn-link">渠道设置 → 企业微信接入</router-link>
          配置；此处保留 AI 自动回复、转人工策略等运营开关，凭据区域仅只读展示。
        </div>
        <div v-if="isProviderManaged" class="info-line" style="border-color:#f5d79b;background:#fffaf0">
          <b>当前为服务商代管，以下自营凭据不生效：</b>微信客服版本固定为独立版，自营 CorpID / Secret / 回调配置与默认客服账号由服务商授权统一管理（不可在此修改）。
          这里仍可正常调整 AI 自动回复、转人工策略、名片/二维码等业务开关。
          <div style="margin-top:8px">
            <button type="button" class="btn btn-sm" @click="goAuthFromSettings">查看接入与授权</button>
          </div>
        </div>
        <details class="cfg-group legacy-readonly" open>
          <summary>基础连接与回调（只读摘要）<span class="cfg-hint">请前往「企业微信接入」修改凭据、版本与回调</span></summary>
          <div class="cfg-body">
        <div class="field">
          <label>微信客服版本</label>
          <div class="mode-switch">
            <button type="button" class="mode-option" :class="{ on: form.mode !== 'STANDALONE', locked: isProviderManaged }"
                    :aria-disabled="isProviderManaged ? 'true' : undefined" @click="selectProviderMode('WECOM')">
              <b>联合版 <span v-if="isProviderManaged" class="locked-hint">代管模式下不可切换</span></b>
              <span>在企业微信中使用微信客服（原有模式）</span>
            </button>
            <button type="button" class="mode-option" :class="{ on: form.mode === 'STANDALONE', locked: isProviderManaged }"
                    :aria-disabled="isProviderManaged ? 'true' : undefined" @click="selectProviderMode('STANDALONE')">
              <b>独立版 <span v-if="isProviderManaged" class="locked-hint">当前版本</span></b>
              <span>微信客服独立版 kf.weixin.qq.com（API 接入）</span>
            </button>
          </div>
          <div class="field-hint">
            <template v-if="form.mode === 'STANDALONE'">
              <b>独立版：</b>填写独立版企业ID、Secret、客服 ID 与回调配置；家长需要人工时由本平台暂停 AI 并分配坐席，坐席在「微信客服会话」直接回复。
            </template>
            <template v-else>
              <b>联合版：</b>需要企业微信后台「微信客服 Secret」，转接使用企微接待人员与会话状态接口；同一机构只启用一种版本。
            </template>
          </div>
        </div>

        <details class="wecom-guide" v-if="form.mode !== 'STANDALONE'">
          <summary>配置说明：联合版这些 ID / Secret / Token 分别在哪里找？</summary>
          <ol>
            <li>打开 <a href="https://work.weixin.qq.com/" target="_blank" rel="noopener">企业微信管理后台</a>（用企业管理员微信扫码登录）。</li>
            <li><b>CorpID（企业 ID）</b>：左侧「我的企业」→「企业信息」→ 页面底部「企业ID」，复制 <code>ww</code> 开头的字符串。</li>
            <li><b>微信客服 Secret（应用 Secret）</b>：左侧「应用管理」→「微信客服」→「开发配置」→ 复制「微信客服 Secret」。若还没有微信客服，先在应用管理里开通；如果提示无权限，点「开启 API」按页面指引先配回调。<b>注意：本系统按企业微信「联合版」微信客服对接，不要填自建应用 Secret，也不要用 kf.weixin.qq.com 独立版的 Secret；否则测试连接会报 95011 already use in wecom（两个 Secret 填反也会报这个错）。</b></li>
            <li><b>微信客服 ID（open_kfid）</b>：同一页面进入「客服账号」，点开一个客服账号，查看「客服 ID / 账号 ID」（<code>wk</code> 开头）；手机端：企业微信 → 微信客服 → 客服账号 → 详情 →「接入链接」中 <code>kfid/</code> 后面的字符串（只有独立版才去 <a href="https://kf.weixin.qq.com/" target="_blank" rel="noopener">kf.weixin.qq.com</a> 查看，不要混用独立版 Secret）。保存 CorpID + Secret 后，也可以在本页点「测试连接」，在返回结果里直接点客服 ID 自动填入。</li>
            <li><b>企业应用 Secret / AgentID（可选）</b>：左侧「应用管理」→「自建」→ 点开你的自建应用，详情页可看到 <code>AgentId</code> 与 <code>Secret</code>（Secret 需管理员在手机企业微信确认后查看）。它只用于读取通讯录成员（客服账号里选择接待人员）；只做微信客服聊天可以先留空，不填时会尝试用微信客服 Secret。需要时请给自建应用开通通讯录权限，并把服务器出口 IP 加入「企业可信 IP」。</li>
            <li><b>回调 Token / EncodingAESKey</b>：左侧「应用管理」→「微信客服」→「开发配置」→「回调配置」/「接收消息」，分别点「随机获取」生成 Token（英文数字 ≤32 位）与 EncodingAESKey（43 位字母数字）。两边保持完全一致，EncodingAESKey 要完整复制 43 位、不要带空格。</li>
            <li><b>回调 URL</b>：把本页「回调 URL」填到企微同一回调配置页的「URL」。<b>先在企微后台读到 Token / EncodingAESKey 并填到本页，保存本页配置后，再去企微后台点保存</b>（企微保存时会立刻访问这个 URL 验证签名，本页没保存就会验证失败）。自定义 URL 必须公网可访问、建议 HTTPS，并确保网关/反向代理最终转发到后端 <code>/api/wecom/callback</code>（或 <code>/api/wecom/callback/企业ID</code>）。</li>
            <li><b>IP 白名单</b>：测试连接如果提示 60020 / 95012 或被拒绝服务器 IP，请把提示里的服务器出口 IP 同时加入「企业可信 IP」和「微信客服 → 开发配置」的可信 IP 名单。</li>
          </ol>
          <div class="faq">
            常见报错：40001 / 40014 = Secret 错误或已重置；40013 = CorpID 错误；48002 / 60011 / 48007 = Secret 不是微信客服 Secret 或未开通微信客服 API 权限；<b>95011 already use in wecom</b> = 当前账号在企业微信联合版中使用，但「应用 Secret」填成了独立版 / 自建应用 Secret（或两个 Secret 填反了），请换成「企业微信管理后台 → 应用管理 → 微信客服 → 开发配置」里的「微信客服 Secret」；<b>95012 not use in wecom</b> = 该机构当前未在企业微信中使用微信客服（联合版被关闭，或已切换到微信客服独立版），请到企业微信管理后台「应用管理 → 微信客服」重新开启「在企业微信中使用微信客服」，独立版与联合版不要同时启用；回调验证失败 = 回调 URL / Token / EncodingAESKey 有一项与企微后台不一致，或本页配置还没保存。
          </div>
        </details>
        <details class="wecom-guide" v-if="form.mode === 'STANDALONE'">
          <summary>配置说明：独立版的这些 ID / Secret / Token 在后台哪里找？</summary>
          <ol>
            <li>登录 <a href="https://kf.weixin.qq.com/" target="_blank" rel="noopener">微信客服独立版后台</a>（kf.weixin.qq.com）。</li>
            <li><b>企业ID</b>：独立版后台 → 开发配置 / 企业信息，复制 <code>ww</code> 开头的企业 ID（独立版也是 ww 开头，但和联合版不是同一套凭据）。</li>
            <li><b>Secret</b>：独立版后台 → 开发配置 → API Secret / 密钥，复制独立版 Secret；不要填企业微信联合版的「微信客服 Secret」。</li>
            <li><b>open_kfid</b>：独立版后台 → 客服账号 → 点开账号查看客服 ID（<code>wk</code> 开头），或保存企业ID + Secret 后点「测试连接」自动拉取。</li>
            <li><b>回调 Token / EncodingAESKey / URL</b>：独立版后台 → 开发配置 → 回调配置；Token 与 EncodingAESKey 点「随机获取」生成，URL 填本页回调地址（需公网可访问并转发到后端 <code>/api/wecom/callback</code>）。<b>先保存本页配置，再回独立版后台点保存。</b></li>
            <li><b>IP 白名单</b>：测试连接如提示 60020 / 拒绝服务器 IP，请把提示里的服务器出口 IP 加入独立版后台的可信 IP 白名单。</li>
          </ol>
          <div class="faq">
            独立版没有企微「接待人员 / 会话状态 / 转接」接口，本系统会自动使用平台内转人工：AI 识别到「转人工」等意图后暂停，按客服账号默认坐席 → 线索负责人 → 在职顾问（按上方选择的「最少接待中」或「轮询」策略分配）→ 在职校长自动分配（都没有则进入待认领队列），坐席在「微信客服会话」里认领并通过微信客服 API 直接回复；支持转交、结束人工、交回 AI。开启 API 后消息都会回调到本平台，请勿再在 kf.weixin.qq.com 官网后台人工回复，避免和平台坐席同时回复。同一机构不要同时启用联合版和独立版。
          </div>
        </details>

        <div class="field-row">
          <div class="field">
            <label>{{ form.mode === 'STANDALONE' ? '企业ID（独立版，ww 开头）' : 'CorpID（企业 ID）' }}</label>
            <input v-model.trim="form.corpId" class="input" :disabled="isProviderManaged" placeholder="wwxxxxxxxxxxxxxxxx" />
            <div class="field-hint" v-if="form.mode === 'STANDALONE'">
              独立版企业唯一 ID（ww 开头），在 kf.weixin.qq.com → 开发配置 / 企业信息。
            </div>
            <div class="field-hint" v-else>企业唯一 ID（ww 开头），在企微后台 → 我的企业 → 企业信息底部。</div>
          </div>
          <div class="field">
            <label>{{ form.mode === 'STANDALONE' ? '独立版 Secret' : '应用 Secret（微信客服 Secret）' }}</label>
            <input v-model.trim="form.secret" class="input" :disabled="isProviderManaged"
                   :placeholder="(form.mode === 'STANDALONE' ? config.standaloneSecret : config.secret) || (form.mode === 'STANDALONE' ? '独立版 Secret（kf.weixin.qq.com）' : '微信客服 Secret（AE 权限）')" />
            <div class="field-hint" v-if="form.mode === 'STANDALONE'">
              独立版 API Secret，在 kf.weixin.qq.com → 开发配置；与联合版 Secret 分开保存。
            </div>
            <div class="field-hint" v-else>企业微信后台「应用管理 → 微信客服 → 开发配置」的「微信客服 Secret」；若报 95011 多为填成自建应用或独立版 Secret。与独立版 Secret 分开保存。</div>
          </div>
        </div>
        <div class="field-row" v-if="form.mode !== 'STANDALONE'">
          <div class="field">
            <label>企业应用 Secret（可选，用于读通讯录）</label>
            <input v-model.trim="form.appSecret" class="input" :disabled="isProviderManaged" :placeholder="config.appSecret || '自建应用 Secret'" />
            <div class="field-hint">自建应用 Secret，用于读取通讯录（选择接待人员），在「应用管理 → 自建 → 应用详情」获取；只聊天可留空。</div>
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>微信客服 ID（open_kfid）</label>
            <input v-model.trim="form.openKfId" class="input" :disabled="isProviderManaged" placeholder="wkxxxxxxxxxxxxxxxx" />
            <div class="field-hint" v-if="isProviderManaged">
              服务商代管下默认客服账号以「接入与授权 → 同步客服账号」结果为准，此处不可手工修改。
            </div>
            <div class="field-hint" v-if="form.mode === 'STANDALONE'">
              客服账号 ID（wk 开头），在独立版后台「客服账号」查看；保存企业ID + Secret 后点「测试连接」可自动拉取。
            </div>
            <div class="field-hint" v-else>客服账号 ID（wk 开头），在「应用管理 → 微信客服 → 客服账号」查看；保存 CorpID + Secret 后点「测试连接」可自动拉取。</div>
          </div>
          <div class="field" v-if="form.mode !== 'STANDALONE'">
            <label>AgentID（可选）</label>
            <input v-model.trim="form.agentId" class="input" :disabled="isProviderManaged" placeholder="1000002" />
            <div class="field-hint">自建应用 AgentId（纯数字），在「应用管理 → 自建 → 应用详情」顶部；只使用微信客服可不填。</div>
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>回调 Token</label>
            <input v-model.trim="form.token" class="input" :disabled="isProviderManaged" placeholder="自定义 Token（英文/数字，≤32 位）" />
            <div class="field-hint" v-if="form.mode === 'STANDALONE'">独立版后台「开发配置 → 回调配置」点「随机获取」生成，两边保持一致。</div>
            <div class="field-hint" v-else>「应用管理 → 微信客服 → 开发配置 → 回调配置」点「随机获取」生成，两边保持一致。</div>
          </div>
          <div class="field">
            <label>EncodingAESKey</label>
            <input v-model.trim="form.encodingAesKey" class="input" :disabled="isProviderManaged" :placeholder="config.encodingAesKey || '43 位随机串'" />
            <div class="field-hint" v-if="form.mode === 'STANDALONE'">与 Token 同一独立版回调页点「随机获取」生成，完整复制 43 位，两边必须一致。</div>
            <div class="field-hint" v-else>与 Token 同一回调页点「随机获取」生成，完整复制 43 位，两边必须一致。</div>
          </div>
        </div>

        <div class="field">
          <label>回调 URL（填到企业微信后台的回调配置）</label>
          <div class="row callback-edit-row">
            <input v-model.trim="form.callbackUrl" class="input mono" style="flex: 1; min-width: 220px"
                   :disabled="isProviderManaged"
                   :placeholder="config.defaultCallbackUrl || 'https://你的域名/api/wecom/callback'" />
            <button class="btn btn-sm" type="button" @click="copyUrl">复制</button>
            <button class="btn btn-sm" type="button" @click="useDefaultCallback">使用默认地址</button>
          </div>
          <div class="field-hint">
            企微推送家长消息到本系统的公网地址，最终转发到后端 <code>/api/wecom/callback</code>；可改为自有域名 / 反代，留空恢复默认。
            <span v-if="config.defaultCallbackUrl">默认地址：<code>{{ config.defaultCallbackUrl }}</code></span>
          </div>
        </div>
          </div>
        </details>

        <details class="cfg-group" open>
          <summary>AI 与转人工<span class="cfg-hint">自动回复开关、拟人化延迟、接待要求与转人工分配策略</span></summary>
          <div class="cfg-body">
        <div class="field">
          <label>转人工自动分配策略（线索负责人优先）</label>
          <div class="mode-switch">
            <button type="button" class="mode-option" :class="{ on: form.handoffStrategy !== 'ROUND_ROBIN' }"
                    @click="form.handoffStrategy = 'LEAST_ACTIVE'">
              <b>最少接待中（推荐）</b>
              <span v-if="form.mode === 'STANDALONE'">优先分配给当前「人工接待中」会话数最少的在职招生顾问</span>
              <span v-else>优先分配给当前「人工接待中」会话数最少的企微接待人员（对应本机构在职员工）</span>
            </button>
            <button type="button" class="mode-option" :class="{ on: form.handoffStrategy === 'ROUND_ROBIN' }"
                    @click="form.handoffStrategy = 'ROUND_ROBIN'">
              <b>轮询分配</b>
              <span v-if="form.mode === 'STANDALONE'">按在职招生顾问顺序轮流分配，每人依次接待新转人工会话</span>
              <span v-else>按候选企微接待人员顺序轮流分配，每人依次接待新转人工会话</span>
            </button>
          </div>
          <div class="field-hint" v-if="form.mode === 'STANDALONE'">
            在线索负责人、客服账号默认坐席之后生效；同会话数按轮询打破平局，无可用顾问时回落到在职校长，仍没有则进入待认领队列。
          </div>
          <div class="field-hint" v-else>
            仅从该客服账号「接待中」且已填写企业微信成员账号的在职员工中分配；线索负责人优先，无人可派时转企微待接入池或平台内转人工。
          </div>
        </div>
        <div class="field" v-if="form.mode !== 'STANDALONE'">
          <label>转接后发送提示语（联合版）</label>
          <div class="row" style="gap: 8px; flex-wrap: wrap">
            <button type="button" class="switch" :class="{ on: form.handoffPrompt }"
                    @click="form.handoffPrompt = !form.handoffPrompt"><i></i></button>
            <span class="small muted">转接成功后给家长发一条「已为您转接老师，请稍候」提示；发送失败不影响转接。</span>
          </div>
        </div>

        <div class="divider" style="margin-top: 0"></div>
        <div class="row">
          <b class="small">AI 自动回复</b>
          <span class="spacer"></span>
          <button class="switch" :class="{ on: form.autoReply }" @click="form.autoReply = !form.autoReply">
            <i></i>
          </button>
        </div>
        <div class="row">
          <b class="small">拟人化延迟</b>
          <span class="small muted">按家长消息长度随机等待后再回复，关闭则回滚为固定节奏</span>
          <span class="spacer"></span>
          <button class="switch" :class="{ on: form.humanDelay }" @click="form.humanDelay = !form.humanDelay">
            <i></i>
          </button>
        </div>
        <div class="row">
          <b class="small">AI 建议回复</b>
          <span class="small muted">仅在本平台 PC / 移动 H5 聊天界面底部推荐，企业微信 / 个人微信客户端无此入口</span>
          <span class="spacer"></span>
          <button class="switch" :class="{ on: form.aiSuggest }" @click="form.aiSuggest = !form.aiSuggest">
            <i></i>
          </button>
        </div>
        <div class="field">
          <label>接待要求（会拼进提示词，可留空）</label>
          <textarea v-model="form.autoReplyPrompt" class="textarea" rows="4"
                    placeholder="例如：报价格前先邀约试听；不要承诺提分；周末班只剩 3 个试听位。"></textarea>
        </div>
        <div class="field">
          <label>每个家长每天最多自动回复条数</label>
          <input v-model.number="form.autoReplyMax" type="number" min="1" max="50" class="input" style="width: 120px" />
        </div>
          </div>
        </details>

        <details class="cfg-group">
          <summary>欢迎语与名片<span class="cfg-hint">家长首次进入会话的欢迎语、转人工后的名片与二维码兜底</span></summary>
          <div class="cfg-body">
        <div class="field">
          <label>企业微信名片（员工加粉，联合版 / 独立版通用）</label>
          <div class="row" style="flex-wrap: wrap; gap: 14px">
            <div class="row" style="gap: 6px">
              <span class="small">转人工后自动发名片</span>
              <button type="button" class="switch" :class="{ on: form.cardOnHandoff }"
                      @click="form.cardOnHandoff = !form.cardOnHandoff"><i></i></button>
            </div>
            <div class="row" style="gap: 6px">
              <span class="small">名片不可用 / 失败时自动用二维码兜底</span>
              <button type="button" class="switch" :class="{ on: form.cardQrFallback }"
                      @click="form.cardQrFallback = !form.cardQrFallback"><i></i></button>
            </div>
          </div>
          <div class="field-hint">
            独立版优先发送企业微信名片（48 小时内只能发 1 条），名片不可用或失败时按兜底发员工二维码；
            联合版微信客服不支持企业名片消息，会直接发送员工二维码，并在企微 trans 转人工之前发送（避免转人工后 send_msg 被限制）。
            员工需要在「角色与员工」填写「企业微信成员账号」并上传名片二维码；也可以在聊天窗口随时手动「发名片」。
          </div>
          <textarea v-model="form.cardGuideText" class="textarea" rows="2" style="margin-top: 8px"
                    placeholder="引导语模板，可留空使用默认：这边安排 {staffName} 老师的企业微信跟您对接，点下面名片或扫码添加就行～"></textarea>
        </div>
        <div class="field">
          <label>全局默认欢迎语（家长首次进入会话时自动发送，可留空）</label>
          <textarea v-model="form.welcomeMessage" class="textarea" rows="3"
                    placeholder="例如：您好，我是豆豆藤少儿英语的老师～孩子几岁啦？我帮您安排一次免费试听。"></textarea>
          <div class="field-hint">
            适用于所有客服账号的默认欢迎语；单个客服账号可在「客服账号 → AI 回复配置」里设置专属欢迎语覆盖这里。都留空则不发送欢迎语。
          </div>
        </div>
          </div>
        </details>
        <div class="info-line">
          开启后：家长每发一条新消息，AI 会用当前会话上下文自动生成回复并发出；遇到价格、退费、投诉会安抚并转人工。
          发送会受企微「48 小时内、每次最多 5 条」与额度限制，超出时平台会保留会话待人工处理。
          <template v-if="form.mode === 'STANDALONE'">独立版转人工由本平台分配坐席处理（企微侧无接待人员/Session 状态接口）。</template>
        </div>

        <div v-if="testError" class="ai-block test-error-block" role="alert">
          <div class="ai-head"><span class="ai-label">连接测试失败</span></div>
          <p class="ai-text small">{{ testError }}</p>
        </div>

        <div v-if="testResult" class="ai-block">
          <div class="ai-head"><span class="ai-label">连接测试</span></div>
          <p class="ai-text small">
            access_token：{{ testResult.tokenOk ? '获取成功' : '失败' }}<br>
            客服账号：{{ (testResult.kfAccounts || []).length }} 个
            <span v-if="testResult.kfIdOk" class="tag tag-jade" style="margin-left: 6px">open_kfid 匹配</span>
            <span v-else class="tag tag-amber" style="margin-left: 6px">open_kfid 未匹配</span>
          </p>
          <div v-if="testResult.kfAccounts?.length" style="margin-top: 8px">
            <div class="small muted">点击客服 ID 自动填入：</div>
            <div class="row" style="margin-top: 5px">
              <button v-for="id in testResult.kfAccounts" :key="id" class="btn btn-sm"
                      :class="{ 'btn-pine': form.openKfId === id }" @click="form.openKfId = id">{{ id }}</button>
            </div>
          </div>
          <div v-else class="small muted" style="margin-top: 6px">
            没有拉到客服账号：请先在企微后台创建微信客服账号，并给应用开通「微信客服」接口权限。
          </div>
        </div>

        </template>

        <WecomChannelAuth v-else :active="settingsOpen && channelTab === 'auth'"
                          @notify="notify" @config-changed="onChannelAuthChanged" />

        <div v-if="channelTab === 'config'" class="drawer-footer">
          <span class="footer-hint">修改后请点「保存配置」生效；Secret / EncodingAESKey 留空表示不修改</span>
          <button class="btn btn-sm" :disabled="testing" @click="test">{{ testing ? '测试中…' : '测试连接' }}</button>
          <button class="btn btn-primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存配置' }}</button>
        </div>
      </div>
    </Drawer>

    <Drawer :open="transferOpen" title="转接给接待人员" @close="transferOpen = false">
      <div class="stack">
        <div v-if="state" class="info-line">
          当前状态：{{ state.stateText }}
          <span v-if="state.servicerName"> · {{ state.servicerName }}</span>
        </div>
        <div class="field">
          <label>选择接待人员</label>
          <select v-model="transferTo" class="select">
            <option value="">请选择</option>
            <option v-for="s in servicers" :key="s.userId" :value="s.userId">{{ s.name }}（{{ s.userId }}）</option>
          </select>
        </div>
        <div class="small muted" v-if="!servicers.length">
          该客服还没有接待人员，请先到「客服账号 → 接待人员」里添加。
        </div>
        <button class="btn btn-primary btn-block" :disabled="!transferTo || transferring" @click="doTransfer">
          {{ transferring ? '转接中…' : '确认转接' }}
        </button>
        <div class="info-line">转接后由企业微信侧人工接待，AI 自动回复会暂停对该会话生效。</div>
      </div>
    </Drawer>

    <Drawer :open="handoffOpen" title="平台内转人工（独立版）" @close="handoffOpen = false">
      <div class="stack">
        <div class="info-line">
          当前状态：<b>{{ handoffLabel(activeHandoff) }}</b>
          <span v-if="active?.assignedAgentName"> · 坐席：{{ active.assignedAgentName }}</span>
          <div class="small muted" style="margin-top: 4px">
            独立版没有企微「接待人员 / 会话状态 / 转接」接口：转人工后 AI 暂停，由本平台坐席在聊天窗口通过微信客服 API 直接回复。
          </div>
        </div>
        <div v-if="active?.handoffNote" class="info-line">触发摘要：{{ active.handoffNote }}</div>
        <div class="field">
          <label>分配到平台坐席（选择后点「分配 / 转交」）</label>
          <select v-model="handoffAgentId" class="select">
            <option value="">请选择坐席</option>
            <option v-for="a in agents" :key="a.id" :value="a.id">{{ a.name }}（{{ a.roleLabel }}）</option>
          </select>
          <div class="small muted" v-if="!agents.length" style="margin-top: 4px">
            当前机构暂无可接待的内部员工（需在职的招生顾问 / 校长 / 老师）。
          </div>
        </div>
        <div class="row" style="flex-wrap: wrap; gap: 8px">
          <button class="btn btn-primary" :disabled="!handoffAgentId || handoffBusy"
                  @click="assignHandoffAgent(handoffAgentId)">
            {{ handoffBusy ? '处理中…' : (activeHandoff === 'HUMAN' ? '转交坐席' : '分配坐席并转人工') }}
          </button>
          <button class="btn" :disabled="handoffBusy" @click="assignHandoffAgent('')">转入待认领队列</button>
        </div>
        <div class="divider"></div>
        <div class="row" style="flex-wrap: wrap; gap: 8px">
          <button v-if="canClaimActive" class="btn btn-sm" :disabled="handoffBusy" @click="claimHandoff">
            {{ activeHandoff === 'AI' ? '我来接管（转人工）' : '我来认领' }}
          </button>
          <button v-if="activeHandoff === 'HUMAN'" class="btn btn-sm" :disabled="handoffBusy" @click="closeHandoff">结束人工</button>
          <button v-if="activeHandoff !== 'AI'" class="btn btn-sm" :disabled="handoffBusy" @click="resumeHandoff">交回 AI</button>
        </div>
        <div class="info-line">
          待人工认领 / 人工接待 / 人工已结束期间，AI 自动回复都会暂停；点击「交回 AI」后恢复自动接待。
          结束人工后 24 小时内家长再发消息会自动回到原坐席，超过 24 小时或原坐席不可用则自动交回 AI。
          独立版开启 API 后消息都会回调到本平台，请勿再登录 kf.weixin.qq.com 官网后台人工回复，避免与平台坐席重复回复。
        </div>
      </div>
    </Drawer>

    <Drawer :open="cardOpen" title="发送企业微信名片" @close="cardOpen = false">
      <div class="stack">
        <div v-if="cardLoading" class="small muted">加载发送条件中…</div>
        <template v-else-if="cardOptions">
          <div class="info-line">
            本轮可发消息额度：剩余 <b>{{ cardOptions.remainingQuota }}</b> / {{ cardOptions.quotaLimit }} 条
            <template v-if="!cardOptions.withinWindow"> · 家长 48 小时内未主动发消息</template>
            <template v-else-if="!cardOptions.cardAvailable"> · 48 小时内已发过名片</template>
            <div class="small muted" style="margin-top: 4px">
              企业微信名片 48 小时内只能发 1 条，且和引导语一起占用「家长发消息后 48 小时内最多 5 条」额度；发送后会记录在聊天记录里。
            </div>
          </div>
          <div class="field">
            <label>选择发名片的员工</label>
            <select v-model="cardStaffId" class="select" :disabled="!cardOptions.staffOptions?.length"
                    @change="onCardStaffChange">
              <option v-if="!cardOptions.staffOptions?.length" value="">暂无可发名片的员工</option>
              <option v-for="s in cardOptions.staffOptions" :key="s.id" :value="s.id">
                {{ s.name }}（{{ s.roleLabel }}）{{ s.wecomUserIdConfigured ? ' · 企微名片' : '' }}{{ s.qrConfigured ? ' · 二维码' : '' }}
              </option>
            </select>
            <div v-if="cardOptions.staff" class="field-hint">
              当前员工：{{ cardOptions.staff.name }}
              <span v-if="!cardOptions.staff.wecomUserIdConfigured"> · 未配置企业微信成员账号</span>
              <span v-if="!cardOptions.staff.qrConfigured"> · 未上传名片二维码</span>
            </div>
          </div>
          <div class="field">
            <label>引导语预览（额度不足 2 条时自动省略）</label>
            <textarea class="textarea" rows="3" readonly :value="cardOptions.guideText"></textarea>
          </div>
          <div v-if="cardOptions.blockReason" class="info-line">{{ cardOptions.blockReason }}</div>
          <div class="row" style="flex-wrap: wrap; gap: 8px">
            <button class="btn btn-primary" :disabled="cardSending || !cardOptions.canSendAuto"
                    @click="sendCard('AUTO')">
              {{ cardSending ? '发送中…' : (cardOptions.recommendedMode === 'QR' ? '发送员工二维码' : '发送企业微信名片') }}
            </button>
            <button class="btn" :disabled="cardSending || !cardOptions.canSendQr" @click="sendCard('QR')">
              仅发员工二维码
            </button>
          </div>
          <div class="small muted">
            企微名片发送失败或 48 小时内已发过时，会根据配置自动改发员工二维码；员工未配置成员账号时也可以直接发二维码。
          </div>
        </template>
      </div>
    </Drawer>

    <Drawer :open="minutesOpen" title="AI 沟通纪要" @close="minutesOpen = false">
      <div class="stack">
        <div class="field">
          <label>沟通主题（可留空）</label>
          <input v-model="minutesForm.title" class="input"
                 :placeholder="active ? '与' + active.nickname + '的沟通' : '如：电话沟通课程安排'" />
        </div>
        <div class="field">
          <label>沟通内容 / 录音转写文本</label>
          <textarea v-model="minutesForm.text" class="textarea" rows="9"
                    placeholder="把电话录音转写、面谈记录或微信长对话粘贴到这里，AI 会整理成纪要、待办和下一步"></textarea>
        </div>
        <div class="row">
          <button class="btn btn-sm btn-ghost" @click="fillFromConversation">用当前会话填充</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="minutesLoading || !minutesForm.text.trim()" @click="generateMinutes">
            {{ minutesLoading ? '生成中…' : '生成纪要' }}
          </button>
        </div>
        <template v-if="minutes">
          <div class="divider"></div>
          <div class="row">
            <b class="small">{{ minutes.title }}</b>
            <span class="spacer"></span>
            <span v-if="minutes.source !== 'MODEL'" class="tag tag-plain">基础模板</span>
            <button class="btn btn-sm btn-ghost" @click="copyMinutes">复制全文</button>
          </div>
          <p class="small minutes-summary">{{ minutes.summary }}</p>
          <div v-if="(minutes.keyPoints || []).length">
            <b class="small muted">关键信息</b>
            <ul class="minute-list"><li v-for="(p, i) in minutes.keyPoints" :key="'kp' + i">{{ p }}</li></ul>
          </div>
          <div v-if="(minutes.decisions || []).length">
            <b class="small muted">已达成共识</b>
            <ul class="minute-list"><li v-for="(d, i) in minutes.decisions" :key="'dc' + i">{{ d }}</li></ul>
          </div>
          <div v-if="(minutes.todos || []).length">
            <b class="small muted">待办</b>
            <ul class="minute-list">
              <li v-for="(t, i) in minutes.todos" :key="'td' + i">
                <template v-if="typeof t === 'string'">{{ t }}</template>
                <template v-else>{{ t.item }}<span class="small muted"> · {{ t.owner || '—' }} · {{ t.due || '—' }}</span></template>
              </li>
            </ul>
          </div>
          <div v-if="(minutes.risks || []).length">
            <b class="small muted">待解决顾虑</b>
            <ul class="minute-list"><li v-for="(r, i) in minutes.risks" :key="'rk' + i">{{ r }}</li></ul>
          </div>
          <div class="info-line"><b>下一步：</b>{{ minutes.nextStep }}</div>
        </template>
      </div>
    </Drawer>

    <Teleport to="body">
      <div v-if="leadPickerOpen" class="lead-picker-mask" @click.self="leadPickerOpen = false">
        <div class="lead-picker-card">
          <div class="row">
            <div>
              <h3 style="font-size: 16px; color: var(--pine-deep)">关联线索客户</h3>
              <p class="small muted" style="margin-top: 2px">当前微信客户：{{ leadPickerConv?.nickname }}</p>
            </div>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="leadPickerOpen = false"><Icon name="close" :size="14" /></button>
          </div>
          <div class="row" style="margin-top: 12px">
            <input v-model="leadKeyword" class="input" placeholder="搜索孩子姓名、家长或手机号" @keyup.enter="loadLeadCandidates" />
            <button class="btn btn-sm" :disabled="leadLoading" @click="loadLeadCandidates">搜索</button>
          </div>
          <div class="lead-picker-list">
            <button v-for="lead in leadCandidates" :key="lead.id" class="lead-picker-option" @click="bindLead(lead)">
              <div class="row">
                <b>{{ lead.childName }}</b>
                <span class="tag tag-plain">{{ lead.intentLevel }} 级</span>
                <span class="spacer"></span>
                <span class="small muted">{{ lead.stageLabel }}</span>
              </div>
              <div class="small muted" style="margin-top: 3px">
                {{ lead.parentName || '未填家长' }} · {{ lead.phone || '未填手机' }} · 意向 {{ lead.intentScore || 0 }} 分
              </div>
            </button>
            <div v-if="!leadLoading && !leadCandidates.length" class="empty">
              <b>没有可关联的线索</b>已经关联过微信客户的线索不会出现在这里
            </div>
          </div>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="studentPickerOpen" class="lead-picker-mask" @click.self="studentPickerOpen = false">
        <div class="lead-picker-card">
          <div class="row">
            <div>
              <h3 style="font-size: 16px; color: var(--pine-deep)">关联学员家长</h3>
              <p class="small muted" style="margin-top: 2px">当前微信客户：{{ studentPickerConv?.nickname }}</p>
            </div>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="studentPickerOpen = false"><Icon name="close" :size="14" /></button>
          </div>
          <div class="row" style="margin-top: 12px">
            <input v-model="studentKeyword" class="input" placeholder="搜索学员姓名、家长或手机号"
                   @keyup.enter="loadStudentCandidates" />
            <button class="btn btn-sm" :disabled="studentLoading" @click="loadStudentCandidates">搜索</button>
          </div>
          <div class="lead-picker-list">
            <button v-for="student in studentCandidates" :key="student.id" class="lead-picker-option"
                    :disabled="bindingStudent" @click="bindStudent(student)">
              <div class="row">
                <b>{{ student.name }}</b>
                <span class="tag tag-plain">{{ student.className || '未分班' }}</span>
                <span class="spacer"></span>
                <span class="small muted">剩余 {{ student.remaining || 0 }} 课时</span>
              </div>
              <div class="small muted" style="margin-top: 3px">
                {{ student.parentName || '未填家长' }} · {{ student.parentPhone || '未填手机' }}
              </div>
            </button>
            <div v-if="!studentLoading && !studentCandidates.length" class="empty">
              <b>没有可关联的学员</b>已绑定其他微信客户的学员不会出现在这里
            </div>
          </div>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="reminderOpen" class="lead-picker-mask" @click.self="closeReminder">
        <div class="lead-picker-card" style="max-width: 460px">
          <div class="row">
            <div>
              <h3 style="font-size: 16px; color: var(--pine-deep)">推送上课提醒</h3>
              <p class="small muted" style="margin-top: 2px">学员：{{ active?.studentName }} · 通过企微发送给家长</p>
            </div>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="closeReminder"><Icon name="close" :size="14" /></button>
          </div>
          <div class="info-line" style="margin-top: 10px">不填内容时，系统会按该学员下一节课自动生成上课提醒文案。</div>
          <div class="field" style="margin-top: 10px">
            <textarea v-model="reminderContent" class="textarea" rows="4"
                      placeholder="选填：自定义提醒内容，留空则发送下次上课提醒"></textarea>
          </div>
          <div class="row">
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" :disabled="reminderSending" @click="closeReminder">取消</button>
            <button class="btn btn-sm btn-primary" :disabled="reminderSending" @click="sendReminder">
              {{ reminderSending ? '发送中…' : '发送提醒' }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="previewUrl" class="image-mask" @click="previewUrl = ''">
        <img :src="api.fileUrl(previewUrl)" class="image-preview" alt="查看大图" />
      </div>
    </Teleport>

    <!-- 聊天内容搜索 -->
    <Drawer :open="msgSearchOpen" title="搜索聊天内容" width="560px" @close="msgSearchOpen = false">
      <div class="stack">
        <div class="row" style="gap: 8px">
          <input v-model.trim="msgSearchKeyword" class="input" placeholder="输入关键词搜索当前主体聊天记录"
                 @keyup.enter="searchMessages" />
          <button class="btn btn-sm btn-primary" :disabled="msgSearchLoading" @click="searchMessages">
            {{ msgSearchLoading ? '搜索中…' : '搜索' }}
          </button>
        </div>
        <div v-if="msgSearchSearched && !msgSearchResults.length && !msgSearchLoading" class="empty">没有匹配的聊天内容</div>
        <div v-for="m in msgSearchResults" :key="m.id" class="msg-search-row" @click="openSearchResult(m)">
          <div class="row" style="gap: 6px; flex-wrap: wrap">
            <b>{{ m.nickname }}</b>
            <span class="small muted">{{ m.direction === 'IN' ? '家长' : '我方' }} · {{ shortTime(m.sendTime) }}</span>
          </div>
          <div class="small" style="margin-top: 3px">{{ m.content }}</div>
        </div>
      </div>
    </Drawer>

    <!-- 发起新会话 / 邀请客户重新发消息 -->
    <Drawer :open="inviteOpen" title="发起新会话 / 邀请客户" width="460px" @close="inviteOpen = false">
      <div class="stack">
        <div class="info-line">
          微信客服不支持直接新建空白会话。请选择客服账号生成二维码或链接，客户扫码并发送一条消息后会自动生成新会话。
        </div>
        <div class="field">
          <label>客服账号</label>
          <select v-model="inviteKfId" class="select">
            <option v-for="kf in kfList.filter(k => !k.disabled)" :key="kf.openKfId" :value="kf.openKfId">{{ kf.name }}</option>
          </select>
        </div>
        <div class="row" style="gap: 8px">
          <button class="btn btn-sm btn-primary" :disabled="inviteLoading || !inviteKfId" @click="loadInviteQr">
            {{ inviteLoading ? '生成中…' : '生成客服二维码' }}
          </button>
          <button v-if="inviteUrl" class="btn btn-sm" @click="copyInviteLink">复制链接</button>
        </div>
        <div v-if="inviteUrl" class="invite-qr-box">
          <img :src="api.wecomKfLinkQr(inviteUrl)" alt="客服二维码" class="invite-qr-img" />
          <div class="small muted mono" style="word-break: break-all">{{ inviteUrl }}</div>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import { chatHtml, QUICK_EMOJIS } from '../../utils/chat'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import VoicePlayer from '../../components/VoicePlayer.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'
import WecomChannelAuth from '../../components/WecomChannelAuth.vue'

// 客服账号是企微会话的账号与接待配置，合并成一个模块，顾问只看到会话页签
const moduleTabs = [
  { label: '微信客服会话', to: '/pc/wecom' },
  { label: '客服账号', to: '/pc/wecom-accounts', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { label: 'AI 助理', to: '/pc/wecom-ai-bot' }
]

const config = ref({})
const pageReady = ref(false)
const auth = useAuthStore()
const router = useRouter()
// 招生顾问与老师都可以作为客服坐席：只看会话、可直接回复，不加载对接待配置；
// 校长 / 平台管理员才有配置、客服账号与自动回复开关
const agentOnly = computed(() => ['SALES', 'TEACHER'].includes(auth.user?.role))
const agentRoleLabel = computed(() => (auth.user?.role === 'TEACHER' ? '老师' : '招生顾问'))
const isProviderManaged = computed(() => config.value.accessMode === 'PROVIDER')
const kfList = ref([])
const kfFilter = ref('')
const conversations = ref([])
const scopeHintText = computed(() => (auth.user?.role === 'TEACHER'
  ? `我的会话（${conversations.value.length}）· 仅显示分配给我、我带班学员家长及未分配、待认领会话`
  : `我的会话（${conversations.value.length}）· 仅显示我负责的线索/学员及未分配、待认领会话`))
const messages = ref([])
const active = ref(null)
const mobileChat = ref(false)
const listLoading = ref(false)
const listError = ref('')
const messagesLoading = ref(false)
const messagesError = ref('')
const phoneMoreOpen = ref(false)
const isPhone = ref(false)
const composerInput = ref(null)
const topH = ref(70)
let phoneQuery = null
let lastConversation = null

// 桌面布局的高度交给 flex：先量出 PC 顶栏真实高度，页面只占「视口 - 顶栏」剩余空间
const syncTopH = () => {
  const top = document.querySelector('.main > .top')
  if (top) topH.value = Math.ceil(top.getBoundingClientRect().height)
}

const kfLabel = (conversation) => {
  const name = String(conversation?.kfName || '').trim()
  const internal = !name || /^(kf|wm)[_-]/i.test(name) || /(^|[_-])demo([_-]|$)/i.test(name)
  return internal ? '客服会话' : name
}

// 群名常以「【…】」开头，头像取第一个有效字符，避免显示成「【」
const initial = (conversation) => {
  const name = String(conversation?.nickname || '').replace(/^[^\u4e00-\u9fa5A-Za-z0-9]+/, '').trim()
  return (name || '微').slice(0, 1)
}

const linkSummary = (conversation) => {
  if (conversation?.leadId && conversation?.studentId) return `线索 ${conversation.leadName} · 学员 ${conversation.studentName}`
  if (conversation?.leadId) return `线索 ${conversation.leadName}`
  if (conversation?.studentId) return `学员 ${conversation.studentName}`
  return '未关联'
}

const phoneAction = (fn) => {
  phoneMoreOpen.value = false
  if (typeof fn === 'function') fn()
}

// 手机端只有一条返回：会话态回列表，列表态回工作台
const onPhoneBack = () => {
  if (mobileChat.value && active.value) {
    backToList()
    return
  }
  router.push('/pc/dashboard')
}

const closeChatLayer = () => {
  mobileChat.value = false
  phoneMoreOpen.value = false
}

const backToList = () => {
  // 手机端会话层压了历史，返回键与页面返回保持一致；兜底再直接关层
  if (isPhone.value && window.history.state?.wecomChat) {
    window.history.back()
    setTimeout(() => {
      if (mobileChat.value) closeChatLayer()
    }, 250)
    return
  }
  closeChatLayer()
}

const onPopState = () => {
  if (!isPhone.value) return
  // 前进回到会话历史时恢复会话层；后退回列表时关闭会话层
  if (window.history.state?.wecomChat) {
    if (!mobileChat.value && lastConversation) {
      active.value = lastConversation
      mobileChat.value = true
      loadMessages(lastConversation, { loading: true })
    }
    return
  }
  if (mobileChat.value) closeChatLayer()
}

// 手机端顶栏的刷新按钮：会话中刷新消息，列表页刷新会话，和当前所处层级保持一致
const refreshForPhone = () => (mobileChat.value && active.value ? loadMessages(active.value) : loadConversations())
const analysis = ref(null)
const analyzing = ref(false)
const memoryLoading = ref(false)
const memoryOpen = ref(false)
const tagList = computed(() => String(active.value?.aiTags || '').split(/[,，]/).map((t) => t.trim()).filter(Boolean))
const minutesOpen = ref(false)
const minutesLoading = ref(false)
const minutes = ref(null)
const minutesForm = reactive({ title: '', text: '' })
const keyword = ref('')
const convScope = ref('current')
const convStatusFilter = ref('')
const inviteOpen = ref(false)
const inviteKfId = ref('')
const inviteUrl = ref('')
const inviteLoading = ref(false)
const quickReplyOpen = ref(false)
const quickReplies = ref([])
const quickReplyLoading = ref(false)
const msgSearchOpen = ref(false)
const msgSearchKeyword = ref('')
const msgSearchResults = ref([])
const msgSearchLoading = ref(false)
const msgSearchSearched = ref(false)
const draft = ref('')
const settingsOpen = ref(false)
// 渠道设置抽屉内页签：config=对接配置，auth=接入与授权
const channelTab = ref('config')
const form = reactive({ mode: 'WECOM', handoffStrategy: 'LEAST_ACTIVE', handoffPrompt: true, cardOnHandoff: false, cardQrFallback: true, cardGuideText: '', corpId: '', secret: '', appSecret: '', openKfId: '', token: '', encodingAesKey: '', agentId: '', callbackUrl: '', autoReply: true, humanDelay: true, aiSuggest: true, autoReplyPrompt: '', autoReplyMax: 15, welcomeMessage: '' })
const suggestions = ref([])
const suggestLoading = ref(false)
const suggestError = ref('')
const suggestEnabled = ref(true)
// AI 建议默认只展示最佳 1 条，保留消息区高度；需要时再展开全部
const suggestExpanded = ref(false)
// 会话头部「更多」菜单（发名片 / 刷新消息 / 转接）
const moreOpen = ref(false)
let suggestKey = ''
const linkUrl = ref('')
const transferOpen = ref(false)
const transferTo = ref('')
const transferring = ref(false)
const servicers = ref([])
const state = ref(null)
// 独立版：平台内转人工（认领 / 分配 / 结束人工 / 交回 AI）
const handoffOpen = ref(false)
const handoffAgentId = ref('')
const handoffBusy = ref(false)
const agents = ref([])
// 独立版：企业微信名片 / 员工二维码
const cardOpen = ref(false)
const cardOptions = ref(null)
const cardLoading = ref(false)
const cardSending = ref(false)
const cardStaffId = ref('')
const toast = ref('')
const saving = ref(false)
const testing = ref(false)
const syncing = ref(false)
const sending = ref(false)
const testResult = ref(null)
const testError = ref('')
const scrollBox = ref(null)
const fileInput = ref(null)
const fileSending = ref(false)
const previewUrl = ref('')
const emojiOpen = ref(false)
const quickEmojis = QUICK_EMOJIS
let timer = null
let readChannel = null
// 本轮已推进过的个人水位，避免轮询重复请求；服务端水位才是唯一事实来源，刷新后从接口重建
const readMarks = new Map()

const totalUnread = computed(() =>
  conversations.value.reduce((sum, c) => sum + Number(c.unread || 0), 0))

// 微信客服版本：配置 / 会话里带 mode，招生顾问不加载配置时也能从会话字段判断；独立版才展示发名片等独立版能力
const configMode = computed(() => config.value.mode || active.value?.mode
  || (conversations.value.length > 0 ? conversations.value[0].mode : '') || 'WECOM')
const standaloneMode = computed(() => configMode.value === 'STANDALONE')
// 平台内转人工 UI：独立版全量可用；联合版仅在无接待人员兜底 / 已进入平台人工状态时由会话 platformHandoff 标记
const platformHandoffUi = computed(() => standaloneMode.value
  || (active.value && active.value.platformHandoff === true))

const activeHandoff = computed(() => active.value?.handoffStatus || 'AI')

// 顶部转人工按钮按当前状态给出明确动作，避免「转人工 / 接待」含糊
const headerHandoffLabel = computed(() => {
  if (activeHandoff.value === 'HUMAN') return '结束接待'
  if (activeHandoff.value === 'QUEUED') return '认领会话'
  if (activeHandoff.value === 'CLOSED') return '重新转人工'
  return '转人工'
})

const visibleSuggestions = computed(() => (suggestExpanded.value
  ? suggestions.value
  : suggestions.value.slice(0, 1)))

// 待认领 / 已结束 / AI 会话都可以认领接管；已分配给其他坐席时不能直接认领，只能转交
const canClaimActive = computed(() => {
  if (!active.value || !platformHandoffUi.value) return false
  if (activeHandoff.value === 'HUMAN') {
    return !active.value.assignedAgentId || active.value.assignedAgentId === auth.user?.id
  }
  return true
})

const handoffLabel = (status) => {
  if (status === 'QUEUED') return '待人工认领'
  if (status === 'HUMAN') return '人工接待中'
  if (status === 'CLOSED') return '人工已结束'
  return 'AI 自动接待'
}

const filteredConversations = computed(() => {
  let list = conversations.value
  if (convScope.value !== 'history' && kfFilter.value) {
    list = list.filter((c) => c.openKfId === kfFilter.value)
  }
  const status = convStatusFilter.value
  if (status === 'unread') list = list.filter((c) => Number(c.unread || 0) > 0)
  else if (status === 'pending') list = list.filter((c) => c.replyStatus === 'PENDING')
  else if (status === 'human') list = list.filter((c) => c.handoffStatus === 'HUMAN' || c.handoffStatus === 'QUEUED')
  else if (status === 'important') list = list.filter((c) => c.important)
  else if (status === 'muted') list = list.filter((c) => c.muted)
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return list
  return list.filter((c) => (c.nickname || '').toLowerCase().includes(kw)
    || (c.remark || '').toLowerCase().includes(kw)
    || (c.leadName || '').toLowerCase().includes(kw)
    || (c.lastMessage || '').toLowerCase().includes(kw))
})

const replyWindowLabel = (c) => {
  if (!c) return ''
  if (!c.replyDeadline) return '已超 48 小时可回复窗口'
  const deadline = new Date(String(c.replyDeadline).replace(' ', 'T')).getTime()
  if (!Number.isFinite(deadline)) return c.canReply ? '可回复' : '已超 48 小时可回复窗口'
  const diff = deadline - Date.now()
  if (diff <= 0) return '已超 48 小时可回复窗口'
  const hours = Math.floor(diff / 3600000)
  const minutes = Math.max(1, Math.floor((diff % 3600000) / 60000))
  return hours > 0 ? `可回复 · 剩余 ${hours} 小时` : `可回复 · 剩余 ${minutes} 分钟`
}

const kfOptions = computed(() => {
  const counts = {}
  conversations.value.forEach((c) => {
    if (c.openKfId) counts[c.openKfId] = (counts[c.openKfId] || 0) + 1
  })
  // 只保留当前有效客服账号，停用/已清理账号不再出现在筛选里
  return kfList.value.filter((kf) => !kf.disabled)
    .map((kf) => ({ ...kf, count: counts[kf.openKfId] || 0 }))
})

const isActive = (conversation) => {
  if (!active.value) return false
  return active.value.externalUserId === conversation.externalUserId
    && active.value.openKfId === conversation.openKfId
}

const kfNameOf = (openKfId) => {
  const found = kfList.value.find((k) => k.openKfId === openKfId)
  return found ? found.name : '其他客服'
}

// 语音走按消息鉴权的媒体接口：format=wav 让后端把 AMR 转成浏览器可直接播放的 WAV
const voiceSrc = (message) => {
  if (message.id) return api.fileUrl(`/api/wecom/messages/${message.id}/media?format=wav`)
  return message.mediaPath ? api.fileUrl(message.mediaPath) : ''
}

// 转码后是 WAV：文件名给 .wav，播放器走原生 audio；转码失败时原生报错会再退回 AMR 降级
const voiceName = (message) => {
  const name = message.fileName || message.mediaPath || ''
  return /\.(amr|awb)$/i.test(name) ? 'voice.wav' : name
}

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const loadConfig = async () => {
  try {
    config.value = await api.wecomConfig()
    kfList.value = (config.value.kfList || []).filter((k) => !k.disabled)
    suggestEnabled.value = config.value.aiSuggest !== 0
    syncActiveFromList()
  } catch (e) {
    notify(e.message)
  }
}

const toggleAutoReply = async () => {
  const next = config.value.autoReply === 0
  try {
    config.value = await api.saveWecomConfig({ autoReply: next })
    kfList.value = (config.value.kfList || []).filter((k) => !k.disabled)
    notify(next ? 'AI 自动回复已开启' : 'AI 自动回复已关闭')
  } catch (e) {
    notify(e.message)
  }
}

const syncActiveFromList = () => {
  if (!active.value) return
  const matched = conversations.value.find((c) => c.externalUserId === active.value.externalUserId
    && (c.openKfId || '') === (active.value.openKfId || ''))
  if (!matched) return
  ;['platformHandoff', 'handoffStatus', 'handoffServicerUserId', 'assignedAgentId', 'assignedAgentName',
    'handoffAt', 'claimedAt', 'handoffNote', 'replyStatus', 'mode'].forEach((key) => {
    if (matched[key] !== undefined) active.value[key] = matched[key]
  })
}

const loadConversations = async (silent = false) => {
  if (!silent) {
    listLoading.value = true
    listError.value = ''
  }
  try {
    conversations.value = await api.wecomConversations(convScope.value)
    syncActiveFromList()
  } catch (e) {
    if (!silent) {
      listError.value = e.message || '网络异常，请稍后重试'
      if (conversations.value.length) notify(listError.value)
    }
  } finally {
    if (!silent) listLoading.value = false
  }
}

const switchScope = (scope) => {
  if (convScope.value === scope) return
  convScope.value = scope
  convStatusFilter.value = ''
  active.value = null
  messages.value = []
  loadConversations()
}

const toggleConvState = async (conversation, field, value) => {
  if (!conversation) return
  try {
    const res = await api.wecomUpdateConversationState({
      externalUserId: conversation.externalUserId,
      openKfId: conversation.openKfId || '',
      [field]: value
    })
    const apply = (target) => {
      if (!target) return
      target.pinned = !!res?.pinned
      target.muted = !!res?.muted
      target.important = !!res?.important
      target.markedUnread = !!res?.markedUnread
      target.remark = res?.remark || ''
    }
    apply(conversation)
    if (active.value && active.value.externalUserId === conversation.externalUserId
        && (active.value.openKfId || '') === (conversation.openKfId || '')) {
      apply(active.value)
    }
    if (field === 'pinned') await loadConversations(true)
    notify(field === 'pinned' ? (value ? '已置顶会话' : '已取消置顶')
      : field === 'muted' ? (value ? '已开启免打扰' : '已取消免打扰')
        : field === 'important' ? (value ? '已标记为重要' : '已取消重要标记') : '会话状态已更新')
  } catch (e) {
    notify(e.message)
  }
}

const toggleActiveState = async (field, value) => {
  moreOpen.value = false
  if (!active.value) return
  await toggleConvState(active.value, field, value)
}

const markConversationUnread = async (conversation) => {
  if (!conversation) return
  try {
    await api.wecomUpdateConversationState({
      externalUserId: conversation.externalUserId,
      openKfId: conversation.openKfId || '',
      markedUnread: true
    })
    conversation.unread = Math.max(1, Number(conversation.unread || 0))
    conversation.markedUnread = true
    if (active.value && active.value.externalUserId === conversation.externalUserId
        && (active.value.openKfId || '') === (conversation.openKfId || '')) {
      active.value.unread = Math.max(1, Number(active.value.unread || 0))
    }
    notify('已标记为未读')
  } catch (e) {
    notify(e.message)
  }
}

const deleteConversation = async (conversation) => {
  if (!conversation) return
  if (!window.confirm('确认删除该会话？删除后可在「回收站」中恢复，不会删除企微侧消息。')) return
  try {
    await api.wecomUpdateConversationState({
      externalUserId: conversation.externalUserId,
      openKfId: conversation.openKfId || '',
      hidden: true
    })
    conversations.value = conversations.value.filter((c) => !(c.externalUserId === conversation.externalUserId
      && (c.openKfId || '') === (conversation.openKfId || '')))
    if (active.value && active.value.externalUserId === conversation.externalUserId
        && (active.value.openKfId || '') === (conversation.openKfId || '')) {
      active.value = null
      messages.value = []
    }
    notify('已删除会话，可在回收站恢复')
  } catch (e) {
    notify(e.message)
  }
}

const restoreConversation = async (conversation) => {
  if (!conversation) return
  try {
    await api.wecomUpdateConversationState({
      externalUserId: conversation.externalUserId,
      openKfId: conversation.openKfId || '',
      hidden: false
    })
    notify('会话已恢复')
    await loadConversations()
  } catch (e) {
    notify(e.message)
  }
}

const editConversationRemark = async () => {
  moreOpen.value = false
  if (!active.value) return
  const remark = window.prompt('输入会话备注（最多 200 字，留空清除）', active.value.remark || '')
  if (remark === null) return
  await toggleConvState(active.value, 'remark', remark.trim())
}

const deleteActiveConversation = async () => {
  moreOpen.value = false
  if (!active.value) return
  await deleteConversation(active.value)
}

const openInviteQr = (openKfId = '') => {
  const candidates = kfList.value.filter((k) => !k.disabled)
  inviteKfId.value = openKfId || config.value.openKfId || (candidates[0]?.openKfId || '')
  inviteUrl.value = ''
  inviteOpen.value = true
  if (inviteKfId.value) loadInviteQr()
}

const loadInviteQr = async () => {
  if (!inviteKfId.value) return
  inviteLoading.value = true
  try {
    const res = await api.wecomKfLink({ openKfId: inviteKfId.value, scene: 'qiming_new_session' })
    inviteUrl.value = res?.url || ''
    if (!inviteUrl.value) throw new Error('未生成客服链接')
  } catch (e) {
    notify(e.message)
  } finally {
    inviteLoading.value = false
  }
}

const copyInviteLink = async () => {
  if (!inviteUrl.value) return
  try {
    await navigator.clipboard.writeText(inviteUrl.value)
    notify('已复制客服链接')
  } catch (e) {
    notify('复制失败，请手动复制')
  }
}

const toggleQuickReplies = async () => {
  quickReplyOpen.value = !quickReplyOpen.value
  emojiOpen.value = false
  if (!quickReplyOpen.value || quickReplies.value.length) return
  quickReplyLoading.value = true
  try {
    const list = await api.scripts({})
    quickReplies.value = (Array.isArray(list) ? list : []).slice(0, 30)
  } catch (e) {
    quickReplies.value = []
  } finally {
    quickReplyLoading.value = false
  }
}

const applyQuickReply = (script) => {
  if (!script) return
  draft.value = script.content || script.title || ''
  quickReplyOpen.value = false
  if (script.id) api.useScript(script.id).catch(() => {})
  nextTick(() => {
    const el = composerInput.value
    if (el) {
      el.focus()
      el.setSelectionRange?.(el.value.length, el.value.length)
    }
  })
}

const openMsgSearch = () => {
  msgSearchOpen.value = true
  msgSearchKeyword.value = ''
  msgSearchResults.value = []
  msgSearchSearched.value = false
}

const searchMessages = async () => {
  const kw = msgSearchKeyword.value.trim()
  if (!kw) {
    notify('请输入搜索关键词')
    return
  }
  msgSearchLoading.value = true
  msgSearchSearched.value = false
  try {
    msgSearchResults.value = (await api.wecomSearchMessages(kw, 30)) || []
    msgSearchSearched.value = true
  } catch (e) {
    notify(e.message)
  } finally {
    msgSearchLoading.value = false
  }
}

const openSearchResult = (m) => {
  if (!m) return
  msgSearchOpen.value = false
  const existing = conversations.value.find((c) => c.externalUserId === m.externalUserId
    && (c.openKfId || '') === (m.openKfId || ''))
  if (existing) {
    openConversation(existing)
    return
  }
  openConversation({
    externalUserId: m.externalUserId,
    openKfId: m.openKfId || '',
    nickname: m.nickname || '微信客户',
    corpId: m.corpId || '',
    canReply: false,
    history: false
  })
}

const exportConversations = () => {
  const list = filteredConversations.value || []
  if (!list.length) {
    notify('当前列表没有可导出的会话')
    return
  }
  const escape = (v) => '"' + String(v == null ? '' : v).replace(/"/g, '""') + '"'
  const header = ['客户昵称', '备注', '客服账号', '最后消息', '最后消息时间', '未读数', '置顶', '免打扰', '重要', '线索', '学员', '主体']
  const lines = [header.map(escape).join(',')]
  list.forEach((c) => {
    lines.push([
      c.nickname || '', c.remark || '', c.kfName || '', c.lastMessage || '',
      c.lastMessageTime || '', c.unread || 0, c.pinned ? '是' : '否',
      c.muted ? '是' : '否', c.important ? '是' : '否', c.leadName || '',
      c.studentName || '', c.history ? '历史主体' : '当前主体'
    ].map(escape).join(','))
  })
  const blob = new Blob(['\ufeff' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `企微会话列表-${convScope.value}-${new Date().toISOString().slice(0, 10)}.csv`
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
  notify(`已导出 ${list.length} 条会话`)
}

const leadPickerOpen = ref(false)
const leadPickerConv = ref(null)
const leadKeyword = ref('')
const leadCandidates = ref([])
const leadLoading = ref(false)

const goLead = (id) => {
  // 老师没有线索池菜单，避免点线索跳转后被越权拦截
  if (!['BOSS', 'SALES', 'PLATFORM_ADMIN'].includes(auth.user?.role)) {
    notify('线索池由招生顾问查看，可直接在会话里回复家长')
    return
  }
  router.push({ path: '/pc/leads', query: { open: id } })
}

const goStudent = (id) => {
  if (!['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'].includes(auth.user?.role)) {
    notify('当前角色不能查看学员档案')
    return
  }
  router.push({ path: '/pc/students', query: { open: id } })
}

const openLeadPicker = (conversation) => {
  leadPickerConv.value = conversation
  leadKeyword.value = ''
  leadPickerOpen.value = true
  loadLeadCandidates()
}

const loadLeadCandidates = async () => {
  if (!leadPickerConv.value) return
  leadLoading.value = true
  try {
    leadCandidates.value = await api.wecomLeadCandidates(leadPickerConv.value.externalUserId, leadKeyword.value)
  } catch (e) {
    notify(e.message)
  } finally {
    leadLoading.value = false
  }
}

const bindLead = async (lead) => {
  const conversation = leadPickerConv.value
  try {
    const result = await api.bindWecomLead(conversation.externalUserId, lead.id)
    notify(result.added ? `已关联「${lead.childName}」，同步 ${result.added} 条聊天` : `已关联「${lead.childName}」`)
    leadPickerOpen.value = false
    await loadConversations()
    const matched = conversations.value.find((c) => c.externalUserId === conversation.externalUserId)
    if (matched && active.value) {
      active.value = { ...active.value, leadId: matched.leadId, leadName: matched.leadName }
    }
  } catch (e) {
    notify(e.message)
  }
}

// 学员家长关联：弹窗状态与推送提醒状态
const studentPickerOpen = ref(false)
const studentPickerConv = ref(null)
const studentKeyword = ref('')
const studentCandidates = ref([])
const studentLoading = ref(false)
const bindingStudent = ref(false)
const reminderOpen = ref(false)
const reminderContent = ref('')
const reminderSending = ref(false)

const openStudentPicker = (conversation) => {
  studentPickerConv.value = conversation
  studentKeyword.value = ''
  studentPickerOpen.value = true
  loadStudentCandidates()
}

const loadStudentCandidates = async () => {
  if (!studentPickerConv.value) return
  studentLoading.value = true
  try {
    studentCandidates.value = await api.wecomStudentCandidates(
      studentPickerConv.value.externalUserId,
      studentKeyword.value
    )
  } catch (e) {
    notify(e.message)
  } finally {
    studentLoading.value = false
  }
}

// 绑定成功后同步左侧会话卡片与当前会话的学员信息
const applyStudentBinding = (conversation, studentId, studentName) => {
  const matched = conversations.value.find((c) => c.externalUserId === conversation.externalUserId)
  if (matched) {
    matched.studentId = studentId
    matched.studentName = studentName
  }
  if (active.value) {
    active.value = { ...active.value, studentId, studentName }
  }
}

const bindStudent = async (student) => {
  const conversation = studentPickerConv.value
  if (!conversation) return
  bindingStudent.value = true
  try {
    const result = await api.bindWecomStudent(student.id, conversation.externalUserId)
    notify(`已关联学员家长：${result.studentName || student.name}`)
    studentPickerOpen.value = false
    await loadConversations()
    applyStudentBinding(
      conversation,
      result.studentId || student.id,
      result.studentName || student.name
    )
  } catch (e) {
    notify(e.message)
  } finally {
    bindingStudent.value = false
  }
}

const openReminder = () => {
  if (!active.value?.studentId) return
  reminderContent.value = ''
  reminderOpen.value = true
}

const closeReminder = () => {
  if (reminderSending.value) return
  reminderOpen.value = false
}

const sendReminder = async () => {
  if (!active.value?.studentId) return
  reminderSending.value = true
  try {
    // 内容留空时由后端按该学员下一节课自动生成上课提醒文案
    await api.pushStudentReminder(active.value.studentId, { content: reminderContent.value.trim() })
    notify('提醒已通过企微发送给家长')
    reminderOpen.value = false
    reminderContent.value = ''
  } catch (e) {
    notify(e.message)
  } finally {
    reminderSending.value = false
  }
}

const unbindOpen = ref(false)

// 解绑线索后同步更新左侧会话卡片与当前会话的线索信息
const applyLeadBinding = (conversation, leadId, leadName) => {
  const matched = conversations.value.find((c) => c.externalUserId === conversation.externalUserId)
  if (matched) {
    matched.leadId = leadId
    matched.leadName = leadName
  }
  if (active.value) {
    active.value = { ...active.value, leadId, leadName }
  }
}

const unbindLead = async () => {
  const conversation = active.value
  if (!conversation?.leadId) return
  unbindOpen.value = false
  if (!window.confirm(`确认解除与线索「${conversation.leadName || ''}」的关联？`)) return
  try {
    await api.unbindLeadWecom(conversation.leadId)
    applyLeadBinding(conversation, null, '')
    notify('已解除线索关联')
  } catch (e) {
    notify(e.message)
  }
}

const unbindStudent = async () => {
  const conversation = active.value
  if (!conversation?.studentId) return
  unbindOpen.value = false
  if (!window.confirm(`确认解除与学员「${conversation.studentName || ''}」家长的关联？`)) return
  try {
    await api.unbindWecomStudent(conversation.studentId)
    applyStudentBinding(conversation, null, '')
    notify('已解除学员家长关联')
  } catch (e) {
    notify(e.message)
  }
}

const unbindBoth = async () => {
  const conversation = active.value
  if (!conversation) return
  const leadId = conversation.leadId
  const studentId = conversation.studentId
  if (!leadId && !studentId) return
  unbindOpen.value = false
  const names = []
  if (leadId) names.push(`线索「${conversation.leadName || ''}」`)
  if (studentId) names.push(`学员「${conversation.studentName || ''}」`)
  if (!window.confirm(`确认同时解除与${names.join('、')}的关联？`)) return
  try {
    if (leadId) {
      await api.unbindLeadWecom(leadId)
      applyLeadBinding(conversation, null, '')
    }
    if (studentId) {
      await api.unbindWecomStudent(studentId)
      applyStudentBinding(conversation, null, '')
    }
    notify('已解除全部关联')
  } catch (e) {
    notify(e.message)
  }
}

const openConversation = async (conversation) => {
  lastConversation = conversation
  active.value = conversation
  mobileChat.value = true
  analysis.value = null
  phoneMoreOpen.value = false
  moreOpen.value = false
  unbindOpen.value = false
  memoryOpen.value = false
  messages.value = []
  messagesError.value = ''
  suggestions.value = []
  suggestExpanded.value = false
  suggestError.value = ''
  suggestKey = ''
  // 手机端把会话层压入历史：安卓返回 / 浏览器返回先回列表
  if (isPhone.value && !window.history.state?.wecomChat) {
    window.history.pushState({ ...(window.history.state || {}), wecomChat: true }, '')
  }
  await loadMessages(conversation, { loading: true, scroll: true })
  // 进入会话尝试推进个人已读水位：页面不可见 / 没有焦点 / 不在底部时不会写入
  await maybeMarkRead()
  loadSuggestions()
}

const suggestionKey = () => {
  if (!active.value) return ''
  const last = messages.value[messages.value.length - 1]
  return `${active.value.externalUserId}|${active.value.openKfId || ''}|${last?.id || 0}`
}

const loadSuggestions = async (force = false) => {
  if (!active.value || !suggestEnabled.value) return
  const key = suggestionKey()
  if (!force && key === suggestKey && suggestions.value.length) return
  suggestLoading.value = true
  suggestError.value = ''
  try {
    const res = await api.wecomAiSuggestions(active.value.externalUserId, { openKfId: active.value.openKfId })
    if (res?.enabled === false) {
      suggestEnabled.value = false
      suggestions.value = []
      return
    }
    suggestions.value = res?.suggestions || []
    suggestExpanded.value = false
    suggestKey = key
  } catch (e) {
    suggestions.value = []
    suggestExpanded.value = false
    suggestError.value = e.message || 'AI 建议生成失败'
  } finally {
    suggestLoading.value = false
  }
}

const useSuggestion = (text) => {
  draft.value = text
  nextTick(() => {
    const el = composerInput.value
    if (el) {
      el.focus()
      el.setSelectionRange?.(el.value.length, el.value.length)
    }
  })
}

// 同一客户可能对应多个客服会话：传了 openKfId 就只更新对应客服会话，没传则全部更新（全部已读）
const applyUnread = (externalUserId, unread, total, openKfId) => {
  conversations.value.forEach((c) => {
    if (c.externalUserId === externalUserId && (!openKfId || c.openKfId === openKfId)) c.unread = unread
  })
  if (active.value && active.value.externalUserId === externalUserId
      && (!openKfId || active.value.openKfId === openKfId)) {
    active.value.unread = unread
  }
  if (typeof total === 'number') {
    window.dispatchEvent(new CustomEvent('qm-wecom-unread', { detail: total }))
  }
}

const latestMessageId = () => messages.value.reduce((max, m) => Math.max(max, Number(m.id) || 0), 0)

// 只有消息容器滚到底部才算「看到最新消息」，上翻历史时不推进水位
const isAtBottom = () => {
  const el = scrollBox.value
  // 容器还没渲染 / 会话面板不可见时不能当作在底部，否则会在没看到最新消息时就清未读
  if (!el) return false
  return el.scrollHeight - el.scrollTop - el.clientHeight <= 12
}

const canAutoRead = () => document.visibilityState === 'visible' && document.hasFocus()

const maybeMarkRead = async () => {
  if (!active.value || active.value.history) return
  if (!canAutoRead() || !isAtBottom()) return
  const externalUserId = active.value.externalUserId
  const openKfId = active.value.openKfId || ''
  const newest = latestMessageId()
  if (!newest) return
  if ((readMarks.get(externalUserId) || 0) >= newest) return
  try {
    const result = await api.readWecom(externalUserId, newest, openKfId)
    readMarks.set(externalUserId, newest)
    conversations.value.forEach((c) => {
      if (c.externalUserId === externalUserId && c.openKfId === openKfId) c.markedUnread = false
    })
    if (active.value) active.value.markedUnread = false
    applyUnread(externalUserId, result?.unread ?? 0, result?.total, openKfId)
    readChannel?.postMessage({
      type: 'read',
      externalUserId,
      openKfId,
      unread: result?.unread ?? 0,
      total: result?.total
    })
  } catch (e) { /* 已读失败不打断聊天，下次滚动/轮询会重试 */ }
}

const markAllRead = async () => {
  try {
    const result = await api.wecomReadAll()
    conversations.value.forEach((c) => { c.unread = 0; c.markedUnread = false })
    if (active.value) active.value.unread = 0
    window.dispatchEvent(new CustomEvent('qm-wecom-unread', { detail: result?.total ?? 0 }))
    readChannel?.postMessage({ type: 'read-all', total: result?.total ?? 0 })
    notify('已全部标记为已读')
  } catch (e) {
    notify(e.message)
  }
}

const onMessagesScroll = () => {
  const el = scrollBox.value
  // 用户手动上翻（离底部超过 40px）就停止自动贴底，之后不再推进已读
  if (el && el.scrollHeight - el.scrollTop - el.clientHeight > 40) stopPin()
  if (isAtBottom()) maybeMarkRead()
}

const loadMessages = async (conversation, { loading = false, scroll = false } = {}) => {
  if (!conversation) return
  const initial = loading || !messages.value.length
  if (initial) messagesLoading.value = true
  // 已有消息时刷新失败保留旧消息，只在顶部显示错误条
  messagesError.value = ''
  const stick = scroll || isAtBottom()
  try {
    messages.value = await api.wecomMessages(conversation.externalUserId, conversation.openKfId,
      undefined, conversation.corpId || undefined)
    if (suggestKey && suggestionKey() !== suggestKey) {
      suggestions.value = []
      suggestExpanded.value = false
      suggestKey = ''
    }
    await nextTick()
    if (stick) await scrollBottom()
  } catch (e) {
    messagesError.value = e.message || '网络异常，请稍后重试'
  } finally {
    if (initial) messagesLoading.value = false
  }
}

// 手机端输入框默认一行 44，最多 96；用 CSS 变量避开全局 textarea 的 88px !important
const autoGrow = (event) => {
  const el = event.target
  el.style.setProperty('--chat-input-h', '44px')
  const next = Math.min(Math.max(el.scrollHeight, 44), 96)
  el.style.setProperty('--chat-input-h', `${next}px`)
}

const resetComposer = () => {
  if (composerInput.value) composerInput.value.style.setProperty('--chat-input-h', '44px')
}

const sync = async () => {
  syncing.value = true
  try {
    const result = await api.syncWecom()
    const extra = result.autoReplied ? `，AI 自动回复 ${result.autoReplied} 条` : ''
    const fail = result.autoFailed ? `，${result.autoFailed} 条发送失败` : ''
    notify(`同步完成：${result.kfCount} 个客服账号，新增 ${result.saved} 条消息${extra}${fail}`)
    await loadConfig()
    await loadConversations()
    if (active.value) {
      await loadMessages(active.value)
      await maybeMarkRead()
    }
  } catch (e) {
    notify(e.message)
  } finally {
    syncing.value = false
  }
}

const refreshMemory = async () => {
  if (!active.value) return
  memoryLoading.value = true
  try {
    const memory = await api.wecomRefreshMemory(active.value.externalUserId, { openKfId: active.value.openKfId })
    const patch = {
      aiSummary: memory.summary || '',
      aiTags: memory.tags || '',
      aiStage: memory.stage || '',
      aiNextAction: memory.nextAction || '',
      aiMemoryAt: memory.memoryAt || null
    }
    Object.assign(active.value, patch)
    const matched = conversations.value.find((c) => c.externalUserId === active.value.externalUserId
      && c.openKfId === active.value.openKfId)
    if (matched) Object.assign(matched, patch)
    notify('客户记忆已更新')
  } catch (e) {
    notify(e.message)
  } finally {
    memoryLoading.value = false
  }
}

const analyze = async () => {
  if (!active.value) return
  analyzing.value = true
  try {
    analysis.value = await api.analyzeWecom(active.value.externalUserId, active.value.openKfId)
  } catch (e) {
    notify(e.message)
  } finally {
    analyzing.value = false
  }
}

const fillFromConversation = () => {
  if (!messages.value.length) {
    notify('当前会话还没有消息')
    return
  }
  minutesForm.text = messages.value
    .map((m) => (m.direction === 'OUT' ? '机构：' : '家长：') + (m.content || ''))
    .join('\n')
}

const openMinutes = () => {
  minutesOpen.value = true
  minutes.value = null
  minutesForm.title = active.value ? `与${active.value.nickname}的沟通` : ''
  if (!minutesForm.text.trim()) {
    fillFromConversation()
  }
}

const generateMinutes = async () => {
  minutesLoading.value = true
  try {
    minutes.value = await api.aiMinutes({ title: minutesForm.title, text: minutesForm.text })
  } catch (e) {
    notify(e.message)
  } finally {
    minutesLoading.value = false
  }
}

const minutesText = () => {
  const data = minutes.value
  if (!data) return ''
  const lines = [data.title, '', '结论：' + (data.summary || '')]
  if ((data.keyPoints || []).length) lines.push('', '关键信息：', ...data.keyPoints.map((p) => '- ' + p))
  if ((data.decisions || []).length) lines.push('', '已达成的共识：', ...data.decisions.map((d) => '- ' + d))
  if ((data.todos || []).length) {
    lines.push('', '待办：')
    data.todos.forEach((t) => lines.push(typeof t === 'string'
      ? '- ' + t
      : `- ${t.item}（${t.owner || '—'}，${t.due || '—'}）`))
  }
  if ((data.risks || []).length) lines.push('', '待解决顾虑：', ...data.risks.map((r) => '- ' + r))
  if (data.nextStep) lines.push('', '下一步：' + data.nextStep)
  return lines.join('\n')
}

const copyMinutes = async () => {
  const text = minutesText()
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    notify('纪要已复制')
  } catch (e) {
    notify('复制失败，请手动选择文本')
  }
}

// ---------------- 独立版：平台内转人工 ----------------

const applyHandoff = (result) => {
  if (!active.value || !result) return
  const patch = {}
  ;['handoffStatus', 'assignedAgentId', 'assignedAgentName', 'handoffAt',
    'claimedAt', 'handoffNote', 'replyStatus'].forEach((key) => {
    if (result[key] !== undefined) patch[key] = result[key]
  })
  Object.assign(active.value, patch)
  const matched = conversations.value.find((c) => c.externalUserId === active.value.externalUserId
    && (c.openKfId || '') === (active.value.openKfId || ''))
  if (matched) Object.assign(matched, patch)
}

const handoffPayload = () => ({ openKfId: active.value?.openKfId || '' })

const loadCardOptions = async (staffId) => {
  if (!active.value) return
  const params = { openKfId: active.value.openKfId || '' }
  if (staffId) params.staffId = staffId
  const data = await api.wecomCardOptions(active.value.externalUserId, params)
  cardOptions.value = data
  cardStaffId.value = data?.staff?.id || staffId || ''
}

const openCard = async () => {
  if (!active.value) return
  cardOpen.value = true
  cardOptions.value = null
  cardStaffId.value = ''
  cardLoading.value = true
  try {
    await loadCardOptions()
  } catch (e) {
    notify(e.message)
    cardOpen.value = false
  } finally {
    cardLoading.value = false
  }
}

const onCardStaffChange = async () => {
  try {
    await loadCardOptions(cardStaffId.value)
  } catch (e) {
    notify(e.message)
  }
}

const sendCard = async (mode) => {
  if (!active.value || cardSending.value) return
  cardSending.value = true
  try {
    const result = await api.sendWecomBusinessCard(active.value.externalUserId, {
      openKfId: active.value.openKfId || '',
      staffId: cardStaffId.value || null,
      mode
    })
    notify(result?.message || (result?.mode === 'QR' ? '已发送员工二维码' : '已发送企业微信名片'))
    cardOpen.value = false
    await loadMessages(active.value)
    await scrollBottom()
    await loadConversations(true)
  } catch (e) {
    notify(e.message)
  } finally {
    cardSending.value = false
  }
}

const openHandoff = async () => {
  if (!active.value) return
  handoffAgentId.value = ''
  handoffOpen.value = true
  try {
    agents.value = await api.wecomAgents()
  } catch (e) {
    agents.value = []
    notify(e.message)
  }
}

// 顶部主按钮：按状态直接触发对应动作（转人工 / 认领 / 结束接待）
const onHeaderHandoff = () => {
  if (handoffBusy.value) return
  if (activeHandoff.value === 'HUMAN') {
    closeHandoff()
    return
  }
  if (activeHandoff.value === 'QUEUED') {
    claimHandoff()
    return
  }
  openHandoff()
}

const openCardFromMore = () => {
  moreOpen.value = false
  openCard()
}

const refreshFromMore = () => {
  moreOpen.value = false
  if (active.value) loadMessages(active.value)
}

const transferFromMore = () => {
  moreOpen.value = false
  openTransfer()
}

const claimHandoff = async () => {
  if (!active.value || handoffBusy.value) return
  handoffBusy.value = true
  try {
    applyHandoff(await api.wecomHandoffClaim(active.value.externalUserId, handoffPayload()))
    handoffOpen.value = false
    notify(activeHandoff.value === 'HUMAN' ? '已接管会话，AI 自动回复已暂停' : '已认领会话，AI 自动回复已暂停')
  } catch (e) {
    notify(e.message)
  } finally {
    handoffBusy.value = false
  }
}

const assignHandoffAgent = async (agentId) => {
  if (!active.value || handoffBusy.value) return
  handoffBusy.value = true
  try {
    applyHandoff(await api.wecomHandoffAssign(active.value.externalUserId, {
      ...handoffPayload(),
      agentId: agentId || null
    }))
    handoffOpen.value = false
    notify(agentId ? '已分配坐席，AI 自动回复已暂停' : '已转入待认领队列，AI 自动回复已暂停')
  } catch (e) {
    notify(e.message)
  } finally {
    handoffBusy.value = false
  }
}

const closeHandoff = async () => {
  if (!active.value || handoffBusy.value) return
  handoffBusy.value = true
  try {
    applyHandoff(await api.wecomHandoffClose(active.value.externalUserId, handoffPayload()))
    notify('已结束人工接待')
  } catch (e) {
    notify(e.message)
  } finally {
    handoffBusy.value = false
  }
}

const resumeHandoff = async () => {
  if (!active.value || handoffBusy.value) return
  handoffBusy.value = true
  try {
    applyHandoff(await api.wecomHandoffResume(active.value.externalUserId, handoffPayload()))
    handoffOpen.value = false
    notify('已交回 AI，家长后续消息将由 AI 自动接待')
  } catch (e) {
    notify(e.message)
  } finally {
    handoffBusy.value = false
  }
}

const openTransfer = async () => {
  if (!active.value) return
  transferOpen.value = true
  transferTo.value = ''
  state.value = null
  try {
    const data = await api.wecomServicers(active.value.openKfId)
    servicers.value = data?.items || []
  } catch (e) {
    servicers.value = []
  }
  try {
    state.value = await api.wecomServiceState({
      openKfId: active.value.openKfId,
      externalUserId: active.value.externalUserId
    })
  } catch (e) {
    state.value = null
  }
}

const doTransfer = async () => {
  transferring.value = true
  try {
    await api.wecomTransfer({
      openKfId: active.value.openKfId,
      externalUserId: active.value.externalUserId,
      servicerUserId: transferTo.value
    })
    notify('已转接给接待人员')
    transferOpen.value = false
  } catch (e) {
    notify(e.message)
  } finally {
    transferring.value = false
  }
}

const send = async () => {
  if (!active.value || !draft.value.trim()) return
  if (active.value.history) {
    notify('历史企业主体会话仅可查看，不能发送消息')
    return
  }
  if (!active.value.canReply) {
    notify('客户超过 48 小时未发送消息，请先邀请客户重新发消息')
    return
  }
  const content = draft.value.trim()
  sending.value = true
  try {
    // 发送前先过风险词，命中拦截词直接不发
    try {
      const check = await api.qualityPrecheck(content)
      if (check?.blocked) {
        notify(check.message || '消息包含风险词，请调整表述后再发送')
        return
      }
      if (check?.warnWords?.length) {
        notify(check.message)
      }
    } catch (e) {
      // 预检异常不阻断正常发送，后端发送时还会再校验一次
    }
    const message = await api.sendWecom({
      externalUserId: active.value.externalUserId,
      openKfId: active.value.openKfId,
      content
    })
    messages.value.push(message)
    draft.value = ''
    suggestions.value = []
    suggestExpanded.value = false
    suggestKey = ''
    resetComposer()
    await scrollBottom()
    await maybeMarkRead()
  } catch (e) {
    notify(e.message)
  } finally {
    sending.value = false
  }
}

const pickFile = () => fileInput.value?.click()

const sendFile = async (event) => {
  const file = event.target.files?.[0]
  if (!file || !active.value) return
  if (active.value.history) {
    notify('历史企业主体会话仅可查看，不能发送消息')
    event.target.value = ''
    return
  }
  if (!active.value.canReply) {
    notify('客户超过 48 小时未发送消息，请先邀请客户重新发消息')
    event.target.value = ''
    return
  }
  if (file.size > 20 * 1024 * 1024) {
    notify('文件不能超过 20MB')
    event.target.value = ''
    return
  }
  fileSending.value = true
  try {
    const message = await api.sendWecomMedia(file, active.value.externalUserId, active.value.openKfId)
    messages.value.push(message)
    await scrollBottom()
    await maybeMarkRead()
    notify('已发送')
  } catch (e) {
    notify(e.message)
  } finally {
    fileSending.value = false
    event.target.value = ''
  }
}

// 滚到消息容器（不是 window）的真正底部：图片 / 字体 / 骨架屏替换会在异步渲染后继续撑高内容，
// 短时间内持续贴底，用户手动上翻立即停止，保证 1440 与 390 打开会话都停在最新一条
let pinTimer = null
let pinGuardTimer = null

const stopPin = () => {
  if (pinTimer) { clearInterval(pinTimer); pinTimer = null }
  if (pinGuardTimer) { clearTimeout(pinGuardTimer); pinGuardTimer = null }
}

const scrollBottom = async () => {
  await nextTick()
  const el = scrollBox.value
  if (!el) return
  const pin = () => {
    if (scrollBox.value === el) el.scrollTop = el.scrollHeight
  }
  pin()
  await new Promise((resolve) => requestAnimationFrame(() => resolve()))
  pin()
  stopPin()
  pinTimer = setInterval(pin, 80)
  pinGuardTimer = setTimeout(stopPin, 900)
}

const previewImage = (path) => {
  previewUrl.value = path
}

const insertEmoji = (emoji) => {
  draft.value += emoji
  emojiOpen.value = false
}

const selectProviderMode = (target) => {
  if (isProviderManaged.value) {
    if (target === 'WECOM') {
      notify('当前为服务商代管模式，微信客服版本固定为独立版；如需使用联合版，请先到「接入与授权」切回自营模式')
    }
    return
  }
  form.mode = target
}

const goAuthFromSettings = () => {
  channelTab.value = 'auth'
}

const initChannelForm = () => {
  form.mode = config.value.mode || 'WECOM'
  form.handoffStrategy = config.value.handoffStrategy || 'LEAST_ACTIVE'
  form.handoffPrompt = config.value.handoffPrompt !== 0
  form.cardOnHandoff = config.value.cardOnHandoff === 1
  form.cardQrFallback = config.value.cardQrFallback !== 0
  form.cardGuideText = config.value.cardGuideText || ''
  form.corpId = config.value.corpId || ''
  form.secret = ''
  form.appSecret = ''
  form.openKfId = config.value.openKfId || ''
  form.token = config.value.token || ''
  form.encodingAesKey = ''
  form.agentId = config.value.agentId || ''
  form.callbackUrl = config.value.callbackUrl || config.value.defaultCallbackUrl || ''
  form.autoReply = config.value.autoReply !== 0
  form.humanDelay = config.value.humanDelay !== 0
  form.aiSuggest = config.value.aiSuggest !== 0
  form.autoReplyPrompt = config.value.autoReplyPrompt || ''
  form.autoReplyMax = config.value.autoReplyMax || 15
  form.welcomeMessage = config.value.welcomeMessage || ''
  testResult.value = null
  testError.value = ''
}

const openSettings = () => {
  initChannelForm()
  channelTab.value = 'config'
  settingsOpen.value = true
}

const openChannel = (tab = 'config') => {
  channelTab.value = tab === 'auth' ? 'auth' : 'config'
  if (channelTab.value === 'config') initChannelForm()
  settingsOpen.value = true
}

const switchChannelTab = (tab) => {
  if (tab === 'config') initChannelForm()
  channelTab.value = tab
}

const onChannelAuthChanged = async () => {
  try {
    await loadConfig()
    if (config.value.configured) await loadConversations(true)
  } catch (e) { /* 刷新状态失败不阻断授权面板 */ }
}

const validateCallbackForm = () => {
  const cb = (form.callbackUrl || '').trim()
  if (cb.length > 300) {
    notify('回调 URL 最多 300 个字符')
    return false
  }
  if (cb && !/^https?:\/\/[^\s]+$/i.test(cb)) {
    notify('回调 URL 必须以 http:// 或 https:// 开头')
    return false
  }
  return true
}

const useDefaultCallback = () => {
  const fallback = config.value.defaultCallbackUrl || ''
  form.callbackUrl = fallback
  notify(fallback ? '已填入默认回调地址，保存后生效' : '暂无默认地址，请手动填写')
}

const LEGACY_CREDENTIAL_FIELDS = ['corpId', 'secret', 'appSecret', 'openKfId', 'token', 'encodingAesKey', 'agentId', 'callbackUrl', 'mode']
const operationalPayload = () => Object.fromEntries(
  Object.entries(form).filter(([key]) => !LEGACY_CREDENTIAL_FIELDS.includes(key))
)

const save = async () => {
  saving.value = true
  try {
    await api.saveWecomConfig(operationalPayload())
    config.value = await api.wecomConfig()
    settingsOpen.value = false
    notify('企微配置已保存')
    loadConversations()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const test = async () => {
  testing.value = true
  testResult.value = null
  testError.value = ''
  try {
    await api.saveWecomConfig(operationalPayload())
    config.value = await api.wecomConfig()
    testResult.value = await api.testWecom()
    notify('连接测试通过')
  } catch (e) {
    // 连接测试失败时保留可读的错误明细，避免只在 Toast 里一闪而过
    testError.value = e.message || '连接测试失败，请检查配置'
    notify('连接测试失败')
  } finally {
    testing.value = false
  }
}

const copyUrl = async () => {
  const text = (form.callbackUrl || config.value.callbackUrl || '').trim()
  if (!text) {
    notify('请先填写回调 URL')
    return
  }
  try {
    await navigator.clipboard.writeText(text)
    notify('回调 URL 已复制')
  } catch (e) {
    notify('复制失败，请手动选择')
  }
}

const shortTime = (value) => {
  if (!value) return ''
  // 后端返回 ISO 时间，先换成「日期 时间」再截断，页面不再出现 12-14T18:14
  const text = String(value).replace('T', ' ')
  return text.length >= 16 ? text.slice(5, 16) : text
}

onMounted(async () => {
  // 手机断点用 matchMedia 跟踪：旋转/分屏时会跟随变化，返回键只在手机布局接管历史
  phoneQuery = window.matchMedia('(max-width: 560px)')
  isPhone.value = phoneQuery.matches
  phoneQuery.addEventListener('change', onPhoneQueryChange)
  window.addEventListener('popstate', onPopState)
  window.addEventListener('resize', syncTopH)
  syncTopH()

  try {
    if (agentOnly.value) {
      try {
        kfList.value = (await api.wecomKfAccounts() || []).filter((k) => !k.disabled)
      } catch (e) { /* 忽略客服列表失败 */ }
      await loadConversations()
    } else {
      await loadConfig()
      if (config.value.configured) {
        await loadConversations()
      }
    }
  } finally {
    pageReady.value = true
  }
  timer = setInterval(async () => {
    if (!config.value.configured && !agentOnly.value) return
    try {
      await loadConversations(true)
      if (active.value) {
        await loadMessages(active.value)
        await maybeMarkRead()
      }
    } catch (e) { /* 静默 */ }
  }, 20000)
  // 跨标签页同步已读，避免 A 标签读过、B 标签角标还挂着
  if (typeof BroadcastChannel !== 'undefined') {
    readChannel = new BroadcastChannel('qm-wecom-read')
    readChannel.onmessage = (event) => {
      const data = event.data || {}
      if (data.type === 'read') {
        applyUnread(data.externalUserId, data.unread, data.total, data.openKfId)
      } else if (data.type === 'read-all') {
        conversations.value.forEach((c) => { c.unread = 0 })
        if (active.value) active.value.unread = 0
        window.dispatchEvent(new CustomEvent('qm-wecom-unread', { detail: data.total ?? 0 }))
      }
    }
  }
  document.addEventListener('visibilitychange', onVisibilityRefresh)
  window.addEventListener('focus', onVisibilityRefresh)
})

// 聚焦 / 切回前台：拉一次列表和当前会话，并补一次自动已读
const onVisibilityRefresh = async () => {
  if (document.visibilityState !== 'visible') return
  if (!config.value.configured && !agentOnly.value) return
  try {
    await loadConversations(true)
    if (active.value) {
      await loadMessages(active.value)
      await maybeMarkRead()
    }
  } catch (e) { /* 静默 */ }
}

const onPhoneQueryChange = (event) => {
  isPhone.value = event.matches
  if (!event.matches) closeChatLayer()
}

onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
  stopPin()
  if (readChannel) readChannel.close()
  document.removeEventListener('visibilitychange', onVisibilityRefresh)
  window.removeEventListener('focus', onVisibilityRefresh)
  window.removeEventListener('popstate', onPopState)
  window.removeEventListener('resize', syncTopH)
  if (phoneQuery) phoneQuery.removeEventListener('change', onPhoneQueryChange)
})
</script>

<style scoped>
.legacy-banner { border-color: #f5d79b; background: #fffaf0; }
.legacy-readonly .cfg-body { opacity: .72; pointer-events: none; }
.setup { padding: 22px 24px; }
.setup-head { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.steps { margin: 18px 0 0 4px; display: flex; flex-direction: column; gap: 10px; counter-reset: step; }
.steps li { font-size: 13px; color: var(--ink-2); padding-left: 28px; position: relative; line-height: 1.7; }
.steps li::before { counter-increment: step; content: counter(step); position: absolute; left: 0; top: 3px; width: 18px; height: 18px; border-radius: 6px; background: var(--pine-soft); color: var(--pine); font-size: 11px; display: grid; place-items: center; }
.steps b { color: var(--ink); }
.callback { margin-top: 16px; background: #F1EEE3; border: 1px dashed var(--line-2); border-radius: var(--r-sm); padding: 10px 12px; display: flex; flex-direction: column; gap: 3px; }
.callback code { font-size: 12px; color: var(--pine-deep); word-break: break-all; }
.steps a { color: var(--pine); text-decoration: underline; }
.cfg-group { border: 1px solid var(--line); border-radius: 10px; background: #FCFBF7; padding: 0 12px; }
.cfg-group > summary { cursor: pointer; padding: 10px 0; font-size: 13px; font-weight: 600; color: var(--pine-deep); display: flex; align-items: center; gap: 8px; flex-wrap: wrap; list-style-position: inside; }
.cfg-group[open] > summary { border-bottom: 1px dashed var(--line-2); margin-bottom: 10px; }
.cfg-hint { font-size: 12.5px; font-weight: 400; color: var(--ink-2); }
.cfg-body { padding-bottom: 10px; display: flex; flex-direction: column; gap: 10px; }
.wecom-guide { margin: 2px 0 4px; padding: 9px 12px; border: 1px solid var(--line); border-radius: 10px; background: #FBF8EF; }
.wecom-guide summary { cursor: pointer; font-size: 13px; font-weight: 600; color: var(--pine-deep); line-height: 1.6; }
.wecom-guide ol { margin: 8px 0 0 18px; padding: 0; display: flex; flex-direction: column; gap: 6px; }
.wecom-guide li { font-size: 12.5px; line-height: 1.75; color: var(--ink-2); }
.wecom-guide code, .field-hint code { font-size: 12px; padding: 1px 4px; border-radius: 4px; background: rgba(0, 0, 0, .05); word-break: break-all; }
.wecom-guide a { color: var(--pine); text-decoration: underline; }
.wecom-guide .faq { margin-top: 8px; padding-top: 7px; border-top: 1px dashed var(--line); font-size: 12px; color: var(--ink-2); line-height: 1.7; }
.field-hint { margin-top: 4px; font-size: 12.5px; line-height: 1.7; color: var(--ink-2); }
.field-hint b { color: var(--ink); font-weight: 600; }
.callback-edit-row { flex-wrap: wrap; gap: 6px; align-items: center; }
.test-error-block { border-color: var(--cinnabar); background: #FDF5F3; }
.test-error-block .ai-label { color: var(--cinnabar); }
.test-error-block .ai-text { word-break: break-word; line-height: 1.7; }
.chat-shell { display: grid; grid-template-columns: 320px minmax(0, 1fr); gap: 14px; height: calc(100vh - 190px); min-height: 520px; }
.conv-panel { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); display: flex; flex-direction: column; overflow: hidden; }
.conv-head { display: flex; gap: 6px; padding: 10px; border-bottom: 1px solid var(--line); }
.scope-hint { margin: 6px 8px 0; padding: 6px 9px; border: 1px dashed var(--line-2); border-radius: 8px; background: #FAF9F4; font-size: 11.5px; line-height: 1.5; color: var(--ink-2); }
.conv-list { flex: 1; overflow-y: auto; padding: 6px; }
.conv-item { width: 100%; display: flex; align-items: center; gap: 9px; padding: 9px; border-radius: var(--r-sm); border: none; background: transparent; text-align: left; }
.conv-item:hover { background: var(--table-hover); }
.conv-item.on { background: var(--pine-soft); }
.conv-meta { flex: 1; min-width: 0; }
.conv-meta b { display: block; font-size: 13px; }
.conv-meta span { display: block; font-size: 11px; color: var(--ink-3); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.conv-tags { gap: 4px; margin-top: 3px; flex-wrap: wrap; }
.conv-side { display: flex; flex-direction: column; align-items: flex-end; gap: 3px; }
.kf-filter { padding: 8px; border-bottom: 1px solid var(--line); }
.kf-select { width: 100%; height: 34px; font-size: 12.5px; }
.kf-tag { display: inline-block; font-style: normal; font-size: 10px; color: var(--pine); background: var(--pine-soft); border-radius: 4px; padding: 0 5px; margin-top: 3px; }
.lead-tag { color: #1F6B4F; background: #E4F1E9; }
.lead-tag.off { color: var(--ink-3); background: #F1EFE7; }
.lead-link { border: 1px solid var(--line); background: #fff; border-radius: var(--r-sm); padding: 1px 7px; font-size: 11px; color: var(--ink-2); cursor: pointer; }
.lead-link:hover { border-color: var(--pine); color: var(--pine); }
.lead-link.bound { border-color: #CFE0DA; color: var(--pine); background: var(--pine-soft); }
/* 学员家长标签与入口，用蓝色系与线索的绿色区分 */
.student-tag { color: #1D6FA8; background: #E5F0FA; }
.student-tag.off { color: var(--ink-3); background: #F1EFE7; }
.kf-tag.off { color: var(--ink-3); background: #F1EFE7; }
/* 会话状态：待回复用告警色，AI 已回用中性色，已回复用成功色（NULL 老会话不显示） */
.reply-pending { color: #B7791F; background: #FDF3E1; }
.reply-ai { color: var(--ink-3); background: #F1EFE7; }
.reply-done { color: #1F6B4F; background: #E4F1E9; }
.read-all { flex: none; font-size: 11px; padding: 0 8px; }
.list-error-bar { display: flex; align-items: center; gap: 8px; padding: 4px 4px 4px 10px; border-bottom: 1px solid var(--c-danger); background: var(--c-danger-soft); color: var(--c-danger); font-size: 11.5px; }
.list-error-bar span { flex: 1; min-width: 0; }
.list-error-bar .btn { min-height: 44px; }
.msg-error-bar { margin: 8px 12px 0; border: 1px solid var(--c-danger); border-radius: var(--r-sm); flex: none; }
.analysis-collapse { height: 32px; padding: 0 10px; }
.conv-state, .msg-state { margin: 18px 12px; padding: 22px 14px; display: flex; flex-direction: column; align-items: center; gap: 8px; text-align: center; border: 1px solid var(--line); border-radius: var(--r-lg); color: var(--ink-3); background: var(--card); }
.conv-state b, .msg-state b { font-size: 13px; color: var(--ink); }
.conv-state span, .msg-state span { font-size: 11.5px; line-height: 1.6; }
.conv-state .btn, .msg-state .btn { min-height: 40px; margin-top: 2px; }
.conv-sk { pointer-events: none; align-items: flex-start; }
.sk-avatar { width: 34px; height: 34px; flex: none; border-radius: var(--r-sm); background: var(--c-surface-3); animation: skPulse 1.2s ease-in-out infinite; }
.sk-line { display: block; height: 10px; border-radius: 6px; background: var(--c-surface-3); animation: skPulse 1.2s ease-in-out infinite; margin-bottom: 6px; }
.sk-line.w40 { width: 40%; }
.sk-line.w60 { width: 60%; }
.sk-line.w70 { width: 70%; }
.sk-line.w90 { width: 90%; }
.page-skeleton { display: flex; flex-direction: column; gap: 6px; padding: 20px 22px; margin-top: 12px; }
.page-skeleton .sk-line { margin-bottom: 4px; }
.sk-bubble { align-self: flex-start; width: 62%; padding: 10px 12px; display: flex; flex-direction: column; gap: 7px; background: var(--card); border: 1px solid var(--line); border-radius: 12px; border-top-left-radius: 4px; }
.sk-bubble.out { align-self: flex-end; border-top-left-radius: 12px; border-top-right-radius: 4px; }
@keyframes skPulse { 0%, 100% { opacity: .45; } 50% { opacity: .9; } }
@media (prefers-reduced-motion: reduce) {
  .sk-avatar, .sk-line { animation: none; }
}
.student-link { border: 1px solid var(--line); background: #fff; border-radius: var(--r-sm); padding: 1px 7px; font-size: 11px; color: var(--ink-2); cursor: pointer; }
.student-link:hover { border-color: #1D6FA8; color: #1D6FA8; }
.student-link.bound { border-color: #CFE0EA; color: #1D6FA8; background: #E5F0FA; }
.student-btn { padding: 0 7px; }
.unbind-wrap { position: relative; display: inline-flex; }
.unbind-menu { position: absolute; left: 0; top: calc(100% + 4px); z-index: 30; min-width: 128px; padding: 4px; background: #fff; border: 1px solid var(--line); border-radius: 10px; box-shadow: 0 10px 26px -12px rgba(0, 0, 0, .3); display: flex; flex-direction: column; gap: 2px; }
.unbind-menu button { display: flex; align-items: center; gap: 6px; border: none; background: transparent; padding: 7px 9px; border-radius: 6px; font-size: 12px; color: var(--ink-2); text-align: left; white-space: nowrap; cursor: pointer; }
.unbind-menu button:hover:not(:disabled) { background: var(--table-hover); color: var(--pine); }
.unbind-menu button:disabled { opacity: .4; cursor: not-allowed; }
.lead-picker-mask { position: fixed; inset: 0; background: rgba(30, 41, 38, .34); display: grid; place-items: center; z-index: 1400; padding: 18px; }
.lead-picker-card { width: 100%; max-width: 520px; max-height: 78vh; display: flex; flex-direction: column; background: #fff; border-radius: 16px; padding: 18px; box-shadow: 0 22px 48px rgba(20, 40, 34, .2); }
.lead-picker-list { margin-top: 12px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
.lead-picker-option { text-align: left; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 12px; background: #fff; cursor: pointer; }
.lead-picker-option:hover { border-color: var(--pine); }
.auto-reply { display: inline-flex; align-items: center; gap: 7px; min-height: 32px; padding: 0 11px; border: 1px solid var(--line); border-radius: 999px; background: #fff; }
.auto-reply .auto-label { font-size: 12.5px; font-weight: 600; color: var(--ink); white-space: nowrap; }
.auto-reply .auto-desc { font-size: 12px; color: var(--ink-2); white-space: nowrap; }
.auto-reply .switch { flex: none; }
.auto-mark { font-style: normal; font-size: 9.5px; background: rgba(255,255,255,.22); border-radius: 4px; padding: 0 4px; margin-right: 4px; }
.divider { height: 1px; background: var(--line); margin: 4px 0; }
.unread { background: var(--cinnabar); color: #fff; font-size: 10px; border-radius: 999px; padding: 0 6px; line-height: 16px; }
.chat-panel { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); display: flex; flex-direction: column; overflow: hidden; }
.chat-head { display: flex; align-items: center; gap: 9px; padding: 10px 14px; border-bottom: 1px solid var(--line); flex: none; }
.more-wrap { position: relative; flex: none; }
.more-menu { position: absolute; right: 0; top: calc(100% + 4px); z-index: 20; min-width: 132px; padding: 4px; background: #fff; border: 1px solid var(--line); border-radius: 10px; box-shadow: 0 10px 26px -12px rgba(0, 0, 0, .3); display: flex; flex-direction: column; gap: 2px; }
.more-menu button { display: flex; align-items: center; gap: 6px; border: none; background: transparent; padding: 7px 9px; border-radius: 6px; font-size: 12px; color: var(--ink-2); text-align: left; white-space: nowrap; cursor: pointer; }
.more-menu button:hover { background: var(--table-hover); color: var(--pine); }
.messages { flex: 1; min-height: 0; overflow-y: auto; padding: 16px; display: flex; flex-direction: column; gap: 10px; background: #FBF8EF; }
/* AI 辅助面板（客户记忆 / 会话分析共用一套头部与正文结构，避免与全局 .empty 样式冲突） */
.ai-panel { border-bottom: 1px solid var(--line); background: var(--card); padding: 9px 14px; display: flex; flex-direction: column; gap: 7px; }
.ai-panel.memory-card { background: linear-gradient(135deg, #F1F7F3, #FBF8ED); }
.ai-panel.analysis { background: linear-gradient(180deg, var(--card), var(--table-hover)); padding: 11px 14px; }
.ai-panel.is-collapsed { padding-top: 5px; padding-bottom: 5px; gap: 0; }
.ai-panel-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; min-width: 0; }
.ai-panel-title { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; min-width: 0; flex: 1; }
.ai-panel-title .ai-label { flex: none; }
.ai-panel-actions { display: flex; align-items: center; gap: 2px; flex: none; }
.ai-panel-actions .btn { white-space: nowrap; }
.ai-panel.is-collapsed .tag-plain { display: none; }
.ai-preview { flex: 1; min-width: 0; font-size: 12px; color: var(--ink-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ai-panel-body { display: flex; flex-direction: column; gap: 7px; padding-left: 1px; }
.ai-panel-text { margin: 0; font-size: 12.5px; line-height: 1.68; color: var(--ink-2); white-space: pre-wrap; word-break: break-word; }
.ai-panel-placeholder { margin: 0; font-size: 12px; line-height: 1.6; color: var(--ink-3); }
.ai-sublabel { font-size: 11px; color: var(--ink-3); line-height: 1.5; }
.ai-next-action { display: flex; align-items: baseline; gap: 8px; padding: 6px 9px; border: 1px solid var(--line); border-radius: 8px; background: rgba(255, 255, 255, .68); font-size: 12px; line-height: 1.55; color: var(--ink-2); }
.ai-next-action .ai-sublabel { flex: none; }
.ai-suggest-replies { display: flex; flex-direction: column; gap: 5px; }
.reply-chip-list { display: flex; flex-wrap: wrap; gap: 6px; }
.reply-chip { text-align: left; border: 1px dashed var(--line-2); background: #fff; border-radius: 8px; padding: 6px 10px; font-size: 11.5px; line-height: 1.5; color: var(--ink-2); max-width: 100%; }
.reply-chip:hover { border-color: var(--pine); color: var(--pine); background: var(--pine-soft); }
.ai-suggest { flex: none; padding: 7px 12px 2px; border-top: 1px dashed var(--line-2); background: #FAFCF8; }
.ai-suggest-head { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.ai-suggest-head .ai-label { display: inline-flex; align-items: center; gap: 4px; }
.suggest-tip { flex: 1; min-width: 120px; }
.suggest-err { padding: 5px 0 3px; color: var(--cinnabar); }
.ai-suggest-list { display: flex; flex-wrap: wrap; gap: 6px; padding: 6px 0 5px; }
.ai-suggest-list:not(.expanded) .suggest-chip { width: 100%; }
.ai-panel, .handoff-bar { flex: none; }
.suggest-chip { text-align: left; border: 1px solid #CFE0D3; background: #fff; border-radius: 10px; padding: 6px 10px; font-size: 12px; color: var(--ink-2); max-width: 100%; line-height: 1.45; }
.suggest-chip:hover { border-color: var(--pine); color: var(--pine); background: var(--pine-soft); }
.msg-row { display: flex; }
.msg-row.out { justify-content: flex-end; }
.bubble { max-width: 72%; padding: 9px 12px; border-radius: 12px; font-size: 13px; line-height: 1.7; word-break: break-word; }
.bubble-media { padding: 4px; }
.msg-text { white-space: pre-wrap; }
.msg-image { max-width: 240px; width: 100%; border-radius: 8px; display: block; cursor: zoom-in; }
.msg-video { max-width: 280px; width: 100%; border-radius: 8px; display: block; }
.msg-file { display: flex; align-items: center; gap: 7px; padding: 5px 3px; word-break: break-all; }
.attach-btn { height: 40px; width: 42px; padding: 0; flex: none; }
.image-mask { position: fixed; inset: 0; background: rgba(10, 16, 12, .78); z-index: 100; display: grid; place-items: center; padding: 24px; }
.image-preview { max-width: 92vw; max-height: 90vh; border-radius: 8px; box-shadow: 0 10px 40px rgba(0, 0, 0, .4); }
.emoji-panel { position: absolute; bottom: calc(100% + 6px); left: 8px; width: min(268px, calc(100vw - 32px)); max-height: 40vh; overflow-y: auto; display: grid; grid-template-columns: repeat(8, 1fr); gap: 2px; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 8px; box-shadow: 0 12px 30px -14px rgba(0, 0, 0, .35); z-index: 10; }
.emoji-item { border: none; background: transparent; font-size: 19px; line-height: 30px; border-radius: 6px; }
.emoji-item:hover { background: var(--paper); }
.bubble-in { background: #fff; border: 1px solid var(--line); border-top-left-radius: 4px; }
.bubble-out { background: var(--pine); color: var(--on-dark); border-top-right-radius: 4px; }
.msg-time { display: block; font-size: 10px; opacity: .6; margin-top: 3px; }
.composer { display: flex; gap: 8px; padding: 10px 12px; border-top: 1px solid var(--line); align-items: flex-end; position: relative; flex: none; }
/* 三处消息输入框统一：默认 44，多行最高 96；用更高权重覆盖全局 textarea 的 88px !important */
.composer .chat-input {
  height: var(--chat-input-h, 44px) !important;
  min-height: 44px !important;
  max-height: 96px !important;
  padding: 10px 12px !important;
  line-height: 22px !important;
  resize: none !important;
  overflow-y: auto;
}
.composer .btn { height: 44px; min-height: 44px; }
.chat-back { display: none; }
/* 手机端独立顶栏默认不占位，只在窄屏断点显形 */
.phone-bar { display: none; }
.minutes-summary { margin: 0; line-height: 1.75; }
.minute-list { margin: 6px 0 10px; padding-left: 18px; display: flex; flex-direction: column; gap: 5px; font-size: 13px; color: var(--ink-2); line-height: 1.65; }
@media (max-width: 960px) {
  /* 平板：右侧仍保持「自动回复开关 + 渠道设置」同排，只隐藏长说明避免挤压换行 */
  .page-actions { width: auto; gap: 6px; flex-wrap: nowrap; }
  .page-actions > .btn { flex: none; }
  .auto-reply { width: auto; min-height: 32px; padding: 0 10px; border-radius: 999px; }
  .auto-reply .auto-desc { display: none; }
  .chat-shell { grid-template-columns: 1fr; height: auto; min-height: 0; }
  .chat-shell:not(.mv-chat) .chat-panel { display: none; }
  .chat-shell.mv-chat .conv-panel { display: none; }
  .conv-panel, .chat-panel { height: calc(100vh - 215px); height: calc(100dvh - 215px); min-height: 420px; }
  .chat-back { display: inline-flex; }
  .chat-kf { display: none; }
  .chat-user { min-width: 0; }
  .chat-user b { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .chat-head { flex-wrap: wrap; gap: 6px; padding: 8px 10px; }
  .chat-head .spacer { display: none; }
  .conv-item { padding: 12px 10px; }
  .kf-chip { padding: 6px 12px; font-size: 12.5px; }
  .messages { padding: 12px; }
  .ai-panel.analysis { padding: 10px 12px; }
  .ai-panel-head { flex-wrap: wrap; }
  .reply-chip { padding: 8px 11px; font-size: 12.5px; }
  .bubble { max-width: 82%; }
  .composer { padding: 8px 10px calc(8px + env(safe-area-inset-bottom)); }
  .composer .textarea { min-height: 46px; }
  .composer .btn { height: 46px; padding: 0 18px; }
  .attach-btn { width: 46px; height: 46px; padding: 0; }
  .msg-image { max-width: 200px; }
  .msg-video { max-width: 220px; }
}
/* 手机浏览器（390 / 430）直接访问 PC 企微：整屏两层布局，
   列表与会话都在自己的容器里滚动，不出现横向滚动，也不依赖 /m 路由 */
@media (max-width: 560px) {
  .wecom-page {
    position: fixed;
    inset: 0;
    z-index: 60;
    width: auto;
    max-width: none;
    margin: 0;
    padding: 0 !important;
    display: flex;
    flex-direction: column;
    overflow: hidden;
    background: var(--paper);
    animation: none;
  }
  .phone-bar {
    display: flex;
    align-items: center;
    gap: 8px;
    flex: none;
    min-height: 56px;
    padding: 8px 12px;
    border-bottom: 1px solid var(--line);
    background: var(--paper);
  }
  .phone-back, .phone-icon {
    width: 44px;
    height: 44px;
    flex: none;
    display: grid;
    place-items: center;
    padding: 0;
    border: 1px solid var(--line);
    border-radius: 50%;
    background: var(--card);
    color: var(--ink-2);
    font-size: 18px;
    cursor: pointer;
  }
  .phone-back :deep(svg) { transform: rotate(180deg); }
  .phone-title { font-family: var(--kai); font-size: 18px; color: var(--pine-deep); letter-spacing: 1px; }
  .phone-user { flex: 1; min-width: 0; }
  .phone-user b { display: block; font-size: 13.5px; color: var(--ink); overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
  .phone-user span { display: block; font-size: 10.5px; color: var(--ink-3); margin-top: 1px; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
  .phone-more { flex: none; display: grid; grid-template-columns: 1fr 1fr; gap: 7px; padding: 8px 12px; background: var(--card); border-bottom: 1px solid var(--line); }
  .phone-more button { min-height: 44px; display: flex; align-items: center; justify-content: center; gap: 5px; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--card); color: var(--ink-2); font-size: 12px; }
  .page-head, .module-tabs { display: none !important; }
  .chat-shell { flex: 1; min-height: 0; height: auto; display: flex; gap: 0; }
  .chat-shell:not(.mv-chat) .chat-panel { display: none; }
  .chat-shell.mv-chat .conv-panel { display: none; }
  .conv-panel, .chat-panel { flex: 1; min-height: 0; height: auto; border: 0; border-radius: 0; }
  .conv-head { padding: 10px 12px; }
  .conv-list { padding: 4px 8px 12px; }
  .conv-item { padding: 11px 8px; min-height: 68px; }
  /* 「全部已读」在手机宽度补到 44px 触控高度（全局 .btn-sm 有 30px !important） */
  .read-all { height: 44px !important; min-height: 44px; padding: 0 12px; }
  /* 手机列表不展示 kf_demo_1 这类内部客服标识，状态由「线索 / 学员 / 未关联」表达 */
  .conv-kf { display: none; }
  /* 会话头在手机上整体收起：返回与操作已移到唯一的手机顶栏 / 更多菜单 */
  .chat-head { display: none; }
  .memory-card { display: none; }
  .ai-panel.analysis { max-height: 30vh; overflow-y: auto; }
  .messages { padding: 12px 10px; }
  .composer { padding: 6px 10px calc(6px + env(safe-area-inset-bottom)); }
}
/* 桌面 / 平板：页面高度锁在「视口 - PC 顶栏」内，滚动交给消息容器。
   之前是 height:auto + min-height:711px，消息区被内容撑高后自身不可滚动，
   scrollHeight 恒等于 clientHeight，isAtBottom() 永远为 true，会在没看最新消息时清未读 */
@media (min-width: 561px) {
  .wecom-page {
    height: calc(100vh - var(--pc-top-h, 70px));
    height: calc(100dvh - var(--pc-top-h, 70px));
    min-height: 0;
    display: flex;
    flex-direction: column;
    overflow: hidden;
    /* 全局 .page 的 48px 底部留白带 !important，这里显式收回，把高度让给消息区 */
    padding-top: 8px !important;
    padding-bottom: 2px !important;
  }
  .wecom-page .page-head { margin-bottom: 4px; }
  /* 销售只有「企微会话」一个页签：桌面直接收起页头，把高度让给会话区 */
  .wecom-page.single-module .page-head { display: none; }
  /* 桌面端把副标题让给消息区：标题与状态标签已足够说明模块 */
  .wecom-page .page-sub { display: none; }
  .wecom-page .page-head, .wecom-page .module-tabs { flex: none; }
  /* 会话区吃掉剩余高度，消息容器弹性收缩，输入框始终留在视口内 */
  .wecom-page .chat-shell { flex: 1 1 auto; min-height: 0; height: auto; }
  .wecom-page .conv-panel, .wecom-page .chat-panel { height: auto; min-height: 0; }
  .wecom-page .messages { flex: 1 1 auto; min-height: 0; }
  .wecom-page .chat-head { padding: 6px 14px; }
  .wecom-page .composer { padding: 4px 12px; }
  .wecom-page .setup { flex: 1; min-height: 0; overflow-y: auto; }
}
/* 矮屏（含最常见的 1440×900）：所有角色统一收口固定开销，
   页头只留操作条、模块页签压成一行小标签，把高度让给消息区 */
@media (min-width: 561px) and (max-height: 920px) {
  .wecom-page .page-head { margin-bottom: 2px; }
  .wecom-page .page-head > div:first-child { display: none; }
  .wecom-page :deep(.module-tabs) { margin-bottom: 4px !important; padding: 2px !important; }
  .wecom-page :deep(.module-tab) { padding: 2px 10px !important; font-size: 12px !important; }
}
/* 微信客服版本选择 + 独立版平台内转人工状态条 */
.mode-switch { display: flex; gap: 8px; flex-wrap: wrap; }
.mode-option { flex: 1; min-width: 172px; text-align: left; border: 1px solid var(--line); background: var(--card); border-radius: 10px; padding: 8px 11px; cursor: pointer; display: flex; flex-direction: column; gap: 2px; }
.mode-option b { font-size: 13px; color: var(--ink); display: inline-flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.mode-option span { font-size: 11.5px; color: var(--ink-3); line-height: 1.5; }
.mode-option.on { border-color: var(--pine); background: var(--pine-soft); }
.mode-option.locked { cursor: not-allowed; }
.mode-option.locked:not(.on) { opacity: .62; }
.mode-option.locked:hover { border-color: var(--line); }
.locked-hint { font-size: 10.5px; font-weight: 400; color: var(--ink-3); }
.handoff-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; padding: 7px 12px; border-radius: 10px; background: #FFF7E8; border: 1px solid #F3D9A4; color: #7A4B00; margin-bottom: 8px; }
.handoff-bar.hs-human { background: #EEF7F1; border-color: #BFE3CC; color: #1E5E3A; }
.handoff-bar.hs-closed { background: #F4F4F2; border-color: var(--line); color: var(--ink-2); }
.handoff-dot { width: 7px; height: 7px; border-radius: 50%; background: currentColor; flex: none; }
.kf-tag.handoff-queued { background: #FFF1D6; color: #A15C00; }
.kf-tag.handoff-human { background: #E3F4E9; color: #1E6B41; }
.kf-tag.handoff-closed { background: #EEEEEC; color: #6B6B66; }
.auto-mark.fail-mark { color: var(--cinnabar); }
.msg-card { display: flex; flex-direction: column; gap: 2px; padding: 8px 10px; border-radius: 8px; background: rgba(255,255,255,.16); }
.msg-card b { display: inline-flex; align-items: center; gap: 5px; font-size: 13px; }
.msg-card span { font-size: 12.5px; }
.msg-card em { font-style: normal; font-size: 11px; opacity: .72; }
/* 会话主体隔离、置顶/免打扰/回收站、可回复窗口 */
.conv-item { cursor: pointer; }
.conv-item.pinned { background: #FFFBF0; }
.conv-item.history { opacity: .82; }
.conv-scope-tabs { display: flex; gap: 4px; padding: 6px 8px 0; }
.conv-scope-tabs button { flex: 1; border: 1px solid var(--line); background: #fff; color: var(--ink-2); border-radius: 8px; padding: 5px 6px; font-size: 12px; cursor: pointer; }
.conv-scope-tabs button.on { background: var(--pine-soft); border-color: var(--pine); color: var(--pine); font-weight: 600; }
.conv-filter-row { display: flex; gap: 6px; padding: 8px; border-bottom: 1px solid var(--line); }
.conv-filter-row .kf-select { flex: 1; min-width: 0; }
.conv-pin { font-size: 11px; }
.conv-muted { font-size: 11px; opacity: .7; }
.kf-tag.history-tag { background: #F1EFE8; color: #7A6A48; }
.kf-tag.important-tag { background: #FDECEC; color: #B53B3B; }
.conv-item-actions { display: none; gap: 4px; flex-wrap: wrap; margin-top: 4px; }
.conv-item:hover .conv-item-actions, .conv-item.on .conv-item-actions { display: flex; }
.conv-item-actions button { border: 1px solid var(--line); background: #fff; color: var(--ink-2); border-radius: 6px; padding: 2px 6px; font-size: 11px; cursor: pointer; }
.conv-item-actions button:hover { border-color: var(--pine); color: var(--pine); }
.history-banner { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; padding: 7px 12px; margin-bottom: 8px; border-radius: 10px; background: #F4F1E8; border: 1px solid #E2D8BC; color: #6F5A2C; font-size: 12px; }
.composer-disabled { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; padding: 10px 12px; border-top: 1px solid var(--line); background: #FAF9F4; color: var(--ink-2); font-size: 12px; flex: none; }
.invite-qr-box { display: flex; flex-direction: column; align-items: center; gap: 8px; padding: 12px; border: 1px solid var(--line); border-radius: 12px; background: #FBFCFA; }
.invite-qr-img { width: 200px; height: 200px; border: 1px solid var(--line); border-radius: 10px; background: #fff; padding: 6px; }
.conv-export-btn { flex: none !important; padding: 5px 8px !important; }
.quick-reply-panel { position: absolute; bottom: calc(100% + 6px); left: 8px; width: min(360px, calc(100vw - 32px)); max-height: 46vh; overflow-y: auto; display: flex; flex-direction: column; gap: 4px; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 8px; box-shadow: 0 12px 30px -14px rgba(0, 0, 0, .35); z-index: 10; }
.quick-reply-head { display: flex; align-items: center; justify-content: space-between; padding: 2px 4px 4px; }
.quick-reply-item { display: flex; flex-direction: column; gap: 2px; text-align: left; border: 1px solid var(--line); background: #FBFCFA; border-radius: 8px; padding: 6px 8px; cursor: pointer; }
.quick-reply-item:hover { border-color: var(--pine); background: var(--pine-soft); }
.quick-reply-item b { font-size: 12px; color: var(--ink); }
.quick-reply-item span { font-size: 11.5px; color: var(--ink-3); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.msg-search-row { padding: 9px 10px; border: 1px solid var(--line); border-radius: 10px; background: #FBFCFA; cursor: pointer; }
.msg-search-row:hover { border-color: var(--pine); background: var(--pine-soft); }
</style>

