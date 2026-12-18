<template>
  <div class="page wecom-page" :class="{ 'single-module': isSales }" :style="{ '--pc-top-h': topH + 'px' }">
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
      <b v-else class="phone-title">企微会话</b>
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
      <button v-if="active.studentId" type="button" @click="phoneAction(unbindStudent)">
        <Icon name="close" :size="16" /> 解绑学员
      </button>
    </div>
    <div class="page-head">
      <div>
        <div class="page-title">企微会话</div>
        <div class="page-sub">通过微信客服与家长微信直接沟通，消息落库可追溯</div>
      </div>
      <div class="page-actions">
        <span class="tag" :class="isSales ? 'tag-jade' : (config.configured ? 'tag-jade' : 'tag-amber')">
          {{ isSales ? '企微会话' : (config.configured ? '已配置企微' : '未配置企微') }}
        </span>
        <span class="tag tag-plain" v-if="kfList.length">{{ kfList.length }} 个客服</span>
        <span v-if="isSales" class="tag tag-plain">招生顾问 · 可查看与回复</span>
        <template v-else>
          <div class="auto-reply">
            <span class="small muted">AI 自动回复</span>
            <button class="switch" :class="{ on: config.autoReply !== 0 }" :disabled="!config.configured"
                    @click="toggleAutoReply">
              <i></i>
            </button>
          </div>
          <button class="btn btn-sm" @click="openSettings"><Icon name="work" :size="14" /> 对接配置</button>
          <button class="btn btn-sm" :disabled="!config.configured || syncing" @click="sync">
            <Icon name="renew" :size="14" /> {{ syncing ? '同步中…' : '同步全部客服' }}
          </button>
        </template>
        <button class="btn btn-sm" @click="openMinutes"><Icon name="feedback" :size="14" /> AI 纪要</button>
      </div>
    </div>

    <ModuleTabs v-if="!isSales" :items="moduleTabs" label="企微模块" />

    <div v-if="!config.configured && !isSales" class="card setup">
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
        <li><b>企微后台开通「微信客服」</b>，创建一个客服账号，账号详情里的「客服 ID」就是 open_kfid；也可以保存 CorpID + Secret 后点「测试连接」自动拉取</li>
        <li><b>创建自建应用</b>，拿到 CorpID 与应用 Secret；给应用开通「微信客服」权限。CorpID 在「我的企业 → 企业信息 → 企业ID」（ww 开头）</li>
        <li><b>配置回调</b>：把下方回调 URL 填到微信客服的接收消息服务器，填写 Token 与 EncodingAESKey</li>
        <li><b>家长先发一条消息</b>给客服，之后就能在这里看到会话并回复（微信客服规则限制，不能主动群发）</li>
      </ol>
      <div class="callback">
        <span class="small muted">回调 URL（需公网 HTTPS）</span>
        <code>{{ config.callbackUrl || '/' }}</code>
      </div>
    </div>

    <div v-else class="chat-shell" :class="{ 'mv-chat': mobileChat }">
      <aside class="conv-panel">
        <div class="conv-head">
          <input v-model="keyword" class="input" placeholder="搜索家长昵称" />
          <button class="btn btn-sm btn-ghost read-all" :disabled="!totalUnread" title="把可见会话的未读一次清掉"
                  @click="markAllRead">全部已读</button>
          <button class="btn btn-sm" @click="loadConversations"><Icon name="renew" :size="13" /></button>
        </div>
        <div class="kf-filter" v-if="kfList.length">
          <button class="kf-chip" :class="{ on: kfFilter === '' }" @click="kfFilter = ''">全部客服</button>
          <button v-for="kf in kfList" :key="kf.openKfId" class="kf-chip"
                  :class="{ on: kfFilter === kf.openKfId }" @click="kfFilter = kf.openKfId">
            {{ kf.name }}
          </button>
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
            <button v-for="c in filteredConversations" :key="c.externalUserId + '|' + c.openKfId" class="conv-item"
                    :class="{ on: isActive(c) }" @click="openConversation(c)">
              <div class="avatar" :style="{ background: 'var(--pine)' }">{{ initial(c) }}</div>
              <div class="conv-meta">
                <b>{{ c.nickname }}</b>
                <span>{{ c.lastMessage || '暂无消息' }}</span>
                <div class="row conv-tags">
                  <em class="kf-tag conv-kf">{{ kfLabel(c) }}</em>
                  <em v-if="c.replyStatus === 'PENDING'" class="kf-tag reply-pending">待回复</em>
                  <em v-else-if="c.replyStatus === 'AI_REPLIED'" class="kf-tag reply-ai">AI 已回</em>
                  <em v-else-if="c.replyStatus === 'REPLIED'" class="kf-tag reply-done">已回复</em>
                  <!-- 线索/学员都未关联时只留一个「未关联」，避免两个同样的状态并排误导 -->
                  <em v-if="c.leadId" class="kf-tag lead-tag">线索 · {{ c.leadName }}</em>
                  <em v-if="c.studentId" class="kf-tag student-tag">学员 · {{ c.studentName }}</em>
                  <em v-if="!c.leadId && !c.studentId" class="kf-tag off">未关联</em>
                </div>
              </div>
              <div class="conv-side">
                <span class="small muted">{{ shortTime(c.lastMessageTime) }}</span>
                <span v-if="c.unread" class="unread">{{ c.unread > 99 ? '99+' : c.unread }}</span>
              </div>
            </button>
            <div v-if="!filteredConversations.length" class="empty">
              <b>还没有家长会话</b>家长给任一个客服发消息后会自动出现，或点右上角「同步全部客服」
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
                <!-- 学员家长：已关联时展示学员名并提供推送提醒/解绑，未关联时点击打开关联弹窗 -->
                <template v-if="active.studentId">
                  <span class="student-link bound">学员：{{ active.studentName }}</span>
                  <button class="btn btn-sm btn-ghost student-btn" @click="openReminder">推送提醒</button>
                  <button class="btn btn-sm btn-ghost student-btn" @click="unbindStudent">解绑</button>
                </template>
                <button v-else class="student-link" @click="openStudentPicker(active)">未关联学员 · 点击关联</button>
              </div>
            </div>
            <span class="spacer"></span>
            <span class="tag tag-plain chat-kf">{{ kfLabel(active) }}</span>
            <button class="btn btn-sm" :disabled="analyzing" @click="analyze">
              <Icon name="spark" :size="13" /> {{ analyzing ? '分析中…' : 'AI 分析' }}
            </button>
            <button class="btn btn-sm" @click="openMinutes">
              <Icon name="feedback" :size="13" /> AI 纪要
            </button>
            <button class="btn btn-sm" @click="openTransfer" v-if="!isSales">转接</button>
            <button class="btn btn-sm btn-ghost" @click="loadMessages(active)">刷新</button>
          </div>

          <div class="memory-card" :class="{ empty: !active.aiSummary, collapsed: !memoryOpen }">
            <div class="row memory-head">
              <span class="ai-label">AI 客户记忆</span>
              <span v-if="active.aiStage" class="tag tag-jade">{{ active.aiStage }}</span>
              <span v-for="tag in tagList" :key="tag" class="tag tag-plain">{{ tag }}</span>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-ghost memory-toggle" @click="memoryOpen = !memoryOpen">
                {{ memoryOpen ? '收起' : '展开' }}
              </button>
              <button class="btn btn-sm btn-ghost" :disabled="memoryLoading" @click="refreshMemory">
                {{ memoryLoading ? '整理中…' : (active.aiSummary ? '刷新记忆' : '生成记忆') }}
              </button>
            </div>
            <template v-if="memoryOpen">
              <p v-if="active.aiSummary" class="small">{{ active.aiSummary }}</p>
              <span v-else class="small muted">把这段对话沉淀成阶段、标签与下一步动作，AI 接待时会自动参考。</span>
              <div v-if="active.aiNextAction" class="small muted">建议下一步：{{ active.aiNextAction }}</div>
            </template>
          </div>

          <div v-if="analysis" class="analysis">
            <div class="row" style="margin-bottom: 4px">
              <span class="ai-label">AI 会话分析</span>
              <span class="tag tag-amber">意向 {{ analysis.intentLevel }}</span>
              <span v-for="o in analysis.objections || []" :key="o" class="tag tag-plain">{{ o }}</span>
              <span class="spacer"></span>
              <button class="btn btn-sm btn-ghost analysis-collapse" @click="analysis = null">收起</button>
            </div>
            <p class="small">{{ analysis.summary }}</p>
            <div class="row" style="margin-top: 8px">
              <button v-for="(r, i) in analysis.suggestedReplies || []" :key="i" class="reply-chip" @click="draft = r">
                {{ r }}
              </button>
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
                  <p v-else class="msg-text" v-html="chatHtml(m.content)"></p>
                  <span class="msg-time">
                    <em v-if="m.autoReply" class="auto-mark">AI 自动</em>
                    <em v-else-if="m.openKfId && m.openKfId !== active.openKfId" class="auto-mark">{{ kfNameOf(m.openKfId) }}</em>
                    {{ shortTime(m.sendTime) }}
                  </span>
                </div>
              </div>
              <div v-if="!messages.length" class="empty"><b>还没有消息</b>对方发来消息后可在下方直接回复</div>
            </template>
          </div>

          <div class="composer">
            <button class="btn btn-sm attach-btn" title="发送图片或文件" :disabled="fileSending" @click="pickFile">
              <Icon name="paperclip" :size="16" />
            </button>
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
          </div>
        </template>
        <div v-else class="empty"><b>选择左侧会话</b>查看与家长的微信聊天记录</div>
      </section>
    </div>

    <Drawer :open="settingsOpen" title="企业微信对接配置" @close="settingsOpen = false">
      <div class="stack">
        <div class="info-line">
          使用「微信客服」通道对接家长微信。配置信息仅保存在本地数据库，Secret 不会回显。
        </div>
        <div class="field-row">
          <div class="field"><label>CorpID</label><input v-model="form.corpId" class="input" placeholder="wwxxxxxxxxxxxxxxxx" /></div>
          <div class="field"><label>应用 Secret</label><input v-model="form.secret" class="input" :placeholder="config.secret || '微信客服 Secret（AE 权限）'" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>企业应用 Secret（可选，用于读通讯录）</label><input v-model="form.appSecret" class="input" :placeholder="config.appSecret || '自建应用 Secret'" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>微信客服 ID（open_kfid）</label><input v-model="form.openKfId" class="input" placeholder="wkxxxxxxxxxxxxxxxx" /></div>
          <div class="field"><label>AgentID（可选）</label><input v-model="form.agentId" class="input" placeholder="1000002" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>回调 Token</label><input v-model="form.token" class="input" placeholder="自定义 Token" /></div>
          <div class="field"><label>EncodingAESKey</label><input v-model="form.encodingAesKey" class="input" placeholder="43 位随机串" /></div>
        </div>

        <div class="field">
          <label>回调 URL（填到微信客服后台）</label>
          <div class="row" style="flex-wrap: nowrap">
            <input class="input mono" :value="config.callbackUrl" readonly />
            <button class="btn btn-sm" @click="copyUrl">复制</button>
          </div>
          <span class="small muted">必须是公网可访问的 HTTPS 地址；本地调试可用内网穿透映射到 8080。</span>
        </div>

        <div class="divider"></div>
        <div class="row">
          <b class="small">AI 自动回复</b>
          <span class="spacer"></span>
          <button class="switch" :class="{ on: form.autoReply }" @click="form.autoReply = !form.autoReply">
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
        <div class="field">
          <label>欢迎语（家长首次进入会话时自动发送，可留空）</label>
          <textarea v-model="form.welcomeMessage" class="textarea" rows="3"
                    placeholder="例如：您好，我是豆豆藤少儿英语的老师～孩子几岁啦？我帮您安排一次免费试听。"></textarea>
        </div>
        <div class="info-line">
          开启后：家长每发一条新消息，AI 会用当前会话上下文自动生成回复并发出；遇到价格、退费、投诉会安抚并转人工。
          发送会受企微「48 小时内、每次最多 5 条」与额度限制，超出时平台会保留会话待人工处理。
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

        <div class="row">
          <button class="btn btn-sm" :disabled="testing" @click="test">{{ testing ? '测试中…' : '测试连接' }}</button>
          <span class="spacer"></span>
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

// 客服账号是企微会话的账号与接待配置，合并成一个模块，顾问只看到会话页签
const moduleTabs = [
  { label: '企微会话', to: '/pc/wecom' },
  { label: '客服账号', to: '/pc/wecom-accounts', roles: ['BOSS', 'PLATFORM_ADMIN'] }
]

const config = ref({})
const auth = useAuthStore()
const router = useRouter()
const isSales = computed(() => auth.user?.role === 'SALES')
const kfList = ref([])
const kfFilter = ref('')
const conversations = ref([])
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
const draft = ref('')
const settingsOpen = ref(false)
const form = reactive({ corpId: '', secret: '', appSecret: '', openKfId: '', token: '', encodingAesKey: '', agentId: '', autoReply: true, autoReplyPrompt: '', autoReplyMax: 15, welcomeMessage: '' })
const linkUrl = ref('')
const transferOpen = ref(false)
const transferTo = ref('')
const transferring = ref(false)
const servicers = ref([])
const state = ref(null)
const toast = ref('')
const saving = ref(false)
const testing = ref(false)
const syncing = ref(false)
const sending = ref(false)
const testResult = ref(null)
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

const filteredConversations = computed(() => {
  let list = conversations.value
  if (kfFilter.value) {
    list = list.filter((c) => c.openKfId === kfFilter.value)
  }
  const kw = keyword.value.trim()
  return kw ? list.filter((c) => (c.nickname || '').includes(kw)) : list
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
    kfList.value = config.value.kfList || []
  } catch (e) {
    notify(e.message)
  }
}

const toggleAutoReply = async () => {
  const next = config.value.autoReply === 0
  try {
    config.value = await api.saveWecomConfig({ autoReply: next })
    kfList.value = config.value.kfList || []
    notify(next ? 'AI 自动回复已开启' : 'AI 自动回复已关闭')
  } catch (e) {
    notify(e.message)
  }
}

const loadConversations = async (silent = false) => {
  if (!silent) {
    listLoading.value = true
    listError.value = ''
  }
  try {
    conversations.value = await api.wecomConversations()
  } catch (e) {
    if (!silent) {
      listError.value = e.message || '网络异常，请稍后重试'
      if (conversations.value.length) notify(listError.value)
    }
  } finally {
    if (!silent) listLoading.value = false
  }
}

const leadPickerOpen = ref(false)
const leadPickerConv = ref(null)
const leadKeyword = ref('')
const leadCandidates = ref([])
const leadLoading = ref(false)

const goLead = (id) => router.push({ path: '/pc/leads', query: { open: id } })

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

const unbindStudent = async () => {
  const conversation = active.value
  if (!conversation?.studentId) return
  if (!window.confirm(`确认解除与学员「${conversation.studentName || ''}」家长的关联？`)) return
  try {
    await api.unbindWecomStudent(conversation.studentId)
    applyStudentBinding(conversation, null, '')
    notify('已解除学员家长关联')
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
  memoryOpen.value = false
  messages.value = []
  messagesError.value = ''
  // 手机端把会话层压入历史：安卓返回 / 浏览器返回先回列表
  if (isPhone.value && !window.history.state?.wecomChat) {
    window.history.pushState({ ...(window.history.state || {}), wecomChat: true }, '')
  }
  await loadMessages(conversation, { loading: true, scroll: true })
  // 进入会话尝试推进个人已读水位：页面不可见 / 没有焦点 / 不在底部时不会写入
  await maybeMarkRead()
}

// 同一客户多条客服会话已在后端合并成一条，这里按 externalUserId 更新未读即可
const applyUnread = (externalUserId, unread, total) => {
  conversations.value.forEach((c) => {
    if (c.externalUserId === externalUserId) c.unread = unread
  })
  if (active.value && active.value.externalUserId === externalUserId) active.value.unread = unread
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
  if (!active.value) return
  if (!canAutoRead() || !isAtBottom()) return
  const externalUserId = active.value.externalUserId
  const newest = latestMessageId()
  if (!newest) return
  if ((readMarks.get(externalUserId) || 0) >= newest) return
  try {
    const result = await api.readWecom(externalUserId, newest)
    readMarks.set(externalUserId, newest)
    applyUnread(externalUserId, result?.unread ?? 0, result?.total)
    readChannel?.postMessage({
      type: 'read',
      externalUserId,
      unread: result?.unread ?? 0,
      total: result?.total
    })
  } catch (e) { /* 已读失败不打断聊天，下次滚动/轮询会重试 */ }
}

const markAllRead = async () => {
  try {
    const result = await api.wecomReadAll()
    conversations.value.forEach((c) => { c.unread = 0 })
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
    messages.value = await api.wecomMessages(conversation.externalUserId, conversation.openKfId)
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
    notify(`同步完成：${result.kfCount} 个客服，新增 ${result.saved} 条消息${extra}${fail}`)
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

const openSettings = () => {
  form.corpId = config.value.corpId || ''
  form.secret = ''
  form.appSecret = ''
  form.openKfId = config.value.openKfId || ''
  form.token = config.value.token || ''
  form.encodingAesKey = ''
  form.agentId = config.value.agentId || ''
  form.autoReply = config.value.autoReply !== 0
  form.autoReplyPrompt = config.value.autoReplyPrompt || ''
  form.autoReplyMax = config.value.autoReplyMax || 15
  form.welcomeMessage = config.value.welcomeMessage || ''
  testResult.value = null
  settingsOpen.value = true
}

const save = async () => {
  saving.value = true
  try {
    await api.saveWecomConfig({ ...form })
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
  try {
    await api.saveWecomConfig({ ...form })
    config.value = await api.wecomConfig()
    testResult.value = await api.testWecom()
    notify('连接测试通过')
  } catch (e) {
    notify(e.message)
  } finally {
    testing.value = false
  }
}

const copyUrl = async () => {
  try {
    await navigator.clipboard.writeText(config.value.callbackUrl || '')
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

  if (isSales.value) {
    try {
      kfList.value = await api.wecomKfAccounts()
    } catch (e) { /* 忽略客服列表失败 */ }
    await loadConversations()
  } else {
    await loadConfig()
    if (config.value.configured) {
      await loadConversations()
    }
  }
  timer = setInterval(async () => {
    if (!config.value.configured && !isSales.value) return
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
        applyUnread(data.externalUserId, data.unread, data.total)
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
  if (!config.value.configured && !isSales.value) return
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
.setup { padding: 22px 24px; }
.setup-head { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.steps { margin: 18px 0 0 4px; display: flex; flex-direction: column; gap: 10px; counter-reset: step; }
.steps li { font-size: 13px; color: var(--ink-2); padding-left: 28px; position: relative; line-height: 1.7; }
.steps li::before { counter-increment: step; content: counter(step); position: absolute; left: 0; top: 3px; width: 18px; height: 18px; border-radius: 6px; background: var(--pine-soft); color: var(--pine); font-size: 11px; display: grid; place-items: center; }
.steps b { color: var(--ink); }
.callback { margin-top: 16px; background: #F1EEE3; border: 1px dashed var(--line-2); border-radius: var(--r-sm); padding: 10px 12px; display: flex; flex-direction: column; gap: 3px; }
.callback code { font-size: 12px; color: var(--pine-deep); word-break: break-all; }
.chat-shell { display: grid; grid-template-columns: 320px minmax(0, 1fr); gap: 14px; height: calc(100vh - 190px); min-height: 520px; }
.conv-panel { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); display: flex; flex-direction: column; overflow: hidden; }
.conv-head { display: flex; gap: 6px; padding: 10px; border-bottom: 1px solid var(--line); }
.conv-list { flex: 1; overflow-y: auto; padding: 6px; }
.conv-item { width: 100%; display: flex; align-items: center; gap: 9px; padding: 9px; border-radius: var(--r-sm); border: none; background: transparent; text-align: left; }
.conv-item:hover { background: var(--table-hover); }
.conv-item.on { background: var(--pine-soft); }
.conv-meta { flex: 1; min-width: 0; }
.conv-meta b { display: block; font-size: 13px; }
.conv-meta span { display: block; font-size: 11px; color: var(--ink-3); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.conv-tags { gap: 4px; margin-top: 3px; flex-wrap: wrap; }
.conv-side { display: flex; flex-direction: column; align-items: flex-end; gap: 3px; }
.kf-filter { display: flex; gap: 5px; padding: 6px 8px 8px; overflow-x: auto; border-bottom: 1px solid var(--line); }
.kf-chip { border: 1px solid var(--line-2); background: #fff; border-radius: 999px; padding: 3px 10px; font-size: 11.5px; color: var(--ink-2); white-space: nowrap; }
.kf-chip.on { background: var(--pine); border-color: var(--pine); color: #fff; }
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
.analysis-collapse { min-height: 44px; min-width: 44px; }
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
.lead-picker-mask { position: fixed; inset: 0; background: rgba(30, 41, 38, .34); display: grid; place-items: center; z-index: 1400; padding: 18px; }
.lead-picker-card { width: 100%; max-width: 520px; max-height: 78vh; display: flex; flex-direction: column; background: #fff; border-radius: 16px; padding: 18px; box-shadow: 0 22px 48px rgba(20, 40, 34, .2); }
.lead-picker-list { margin-top: 12px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; }
.lead-picker-option { text-align: left; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 12px; background: #fff; cursor: pointer; }
.lead-picker-option:hover { border-color: var(--pine); }
.auto-reply { display: inline-flex; align-items: center; gap: 6px; }
.auto-mark { font-style: normal; font-size: 9.5px; background: rgba(255,255,255,.22); border-radius: 4px; padding: 0 4px; margin-right: 4px; }
.divider { height: 1px; background: var(--line); margin: 4px 0; }
.unread { background: var(--cinnabar); color: #fff; font-size: 10px; border-radius: 999px; padding: 0 6px; line-height: 16px; }
.chat-panel { background: var(--card); border: 1px solid var(--line); border-radius: var(--r-lg); display: flex; flex-direction: column; overflow: hidden; }
.chat-head { display: flex; align-items: center; gap: 9px; padding: 10px 14px; border-bottom: 1px solid var(--line); }
.messages { flex: 1; overflow-y: auto; padding: 16px; display: flex; flex-direction: column; gap: 10px; background: #FBF8EF; }
.analysis { border-bottom: 1px solid var(--line); background: linear-gradient(180deg, var(--card), var(--table-hover)); padding: 11px 14px; }
.memory-card { border-bottom: 1px solid var(--line); background: linear-gradient(135deg, #EDF5F0, #FBF8ED); padding: 9px 14px; display: flex; flex-direction: column; gap: 4px; }
.memory-head { flex-wrap: nowrap; }
/* 折叠态固定 45px（一行按钮高度）：全局 .empty 的 48px 上下留白带 !important，这里覆盖掉，
   否则无记忆的会话折叠后仍会被撑到 97px */
.memory-card.collapsed { height: 45px; max-height: 45px; min-height: 0; padding: 0 14px !important; overflow: hidden; align-items: center; }
.memory-card.collapsed .tag-plain { display: none; }
.memory-card.empty { opacity: .9; }
.memory-card p { margin: 0; color: var(--ink-2); line-height: 1.65; }
.reply-chip { text-align: left; border: 1px dashed var(--line-2); background: #fff; border-radius: 8px; padding: 5px 9px; font-size: 11.5px; color: var(--ink-2); max-width: 100%; }
.reply-chip:hover { border-color: var(--pine); color: var(--pine); background: var(--pine-soft); }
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
.composer { display: flex; gap: 8px; padding: 10px 12px; border-top: 1px solid var(--line); align-items: flex-end; position: relative; }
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
  /* 移动端：会话列表与对话单栏切换 */
  .page-actions { width: 100%; gap: 8px; }
  .page-actions > .btn { flex: 1; }
  .auto-reply { width: 100%; justify-content: space-between; min-height: 48px; padding: 0 14px; border: 1px solid var(--line); border-radius: 12px; background: #fff; }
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
  .analysis { padding: 10px 12px; }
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
  .analysis { max-height: 30vh; overflow-y: auto; }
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
  .wecom-page .memory-card { max-height: 96px; overflow-y: auto; }
  .wecom-page .memory-card.collapsed { max-height: 45px; }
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
</style>

