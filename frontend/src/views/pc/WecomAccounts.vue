<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">客服账号</div>
        <div class="page-sub">客服账号增删改、AI 自动回复配置、接待人员与会话转接</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="loading" @click="loadAll">
          <Icon name="renew" :size="14" /> {{ loading ? '加载中…' : '刷新' }}
        </button>
        <button class="btn btn-primary btn-sm" @click="openCreate">
          <Icon name="plus" :size="14" /> 添加客服账号
        </button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="企微模块" />

    <div v-if="!ready" class="card">
      <div class="empty">
        <b>还没有配置企业微信</b>
        请先到「企微会话 → 对接配置」填写 CorpID 与 Secret，或用 <router-link to="/pc/wecom" class="btn-link">去配置</router-link>
      </div>
    </div>

    <div v-else class="grid grid-2">
      <div v-for="kf in accounts" :key="kf.openKfId" class="card kf-card">
        <div class="row" style="flex-wrap: nowrap">
          <div class="avatar lg" style="background: var(--pine)">{{ (kf.name || '客').slice(0, 1) }}</div>
          <div style="flex: 1; min-width: 0">
            <b style="font-size: 15.5px">{{ kf.name || '未命名客服' }}</b>
            <div class="small muted mono ellipsis">{{ kf.openKfId }}</div>
          </div>
          <span class="tag" :class="kfAi(kf).aiEnabled ? 'tag-jade' : 'tag-plain'">
            {{ kfAi(kf).aiEnabled ? 'AI 自动回复 · ' + kfAi(kf).aiScope.split(',').filter(Boolean).length + ' 知识源' : '人工接待' }}
          </span>
        </div>

        <div class="kf-actions">
          <button class="btn btn-sm" @click="copyText(kf.openKfId)">复制 ID</button>
          <button class="btn btn-sm" @click="makeLink(kf)">生成客服链接</button>
          <button class="btn btn-sm" @click="openRename(kf)">改名</button>
          <button class="btn btn-sm btn-pine" @click="openAi(kf)">AI 回复配置</button>
          <button class="btn btn-sm" @click="openServicers(kf)">接待人员（{{ (servicersMap[kf.openKfId] || []).length }}）</button>
          <button class="btn btn-sm btn-ghost danger" @click="removeKf(kf)">删除</button>
        </div>

        <div class="servicer-box">
          <div class="row" style="margin-bottom: 5px">
            <b class="small">接待人员</b>
            <span class="spacer"></span>
            <button type="button" class="btn-link" @click="openServicers(kf)">管理</button>
          </div>
          <div v-if="servicerMessages[kf.openKfId]" class="small servicer-error">
            {{ servicerMessages[kf.openKfId] }}
            <button type="button" class="btn-link" @click="loadServicers(kf.openKfId)">重试</button>
          </div>
          <div v-else-if="(servicersMap[kf.openKfId] || []).length" class="row">
            <span v-for="s in servicersMap[kf.openKfId]" :key="s.userId" class="tag tag-plain">
              {{ s.name }}{{ s.status === 0 ? ' · 在线' : '' }}
            </span>
          </div>
          <div v-else-if="servicerLoading[kf.openKfId]" class="small muted">接待人员加载中…</div>
          <div v-else class="small muted">还没有添加接待人员，家长消息只能由 AI 或管理员处理</div>
        </div>
      </div>

      <div class="card" style="border-style: dashed">
        <div class="card-title">欢迎语</div>
        <p class="small muted" style="margin-top: 4px">家长首次进入客服会话时自动发送（48 小时内仅可发送一次）。</p>
        <textarea v-model="welcome" class="textarea" rows="3" style="margin-top: 10px"
                  placeholder="例如：您好，我是豆豆藤少儿英语的老师～孩子几岁啦？我帮您安排一次免费试听。"></textarea>
        <div class="row" style="margin-top: 10px">
          <span class="spacer"></span>
          <button class="btn btn-sm btn-primary" :disabled="savingWelcome" @click="saveWelcome">
            {{ savingWelcome ? '保存中…' : '保存欢迎语' }}
          </button>
        </div>
      </div>
    </div>

    <!-- 新增客服账号 -->
    <Drawer :open="createOpen" title="添加客服账号" @close="createOpen = false">
      <div class="stack">
        <div class="info-line">新增后会立即在企业微信中创建，可继续为该账号生成接待链接与配置接待人员。</div>
        <div class="field">
          <label>客服名称</label>
          <input v-model="createName" class="input" placeholder="例如：城东校区客服" />
        </div>
        <button class="btn btn-primary btn-block" :disabled="!createName.trim() || creating" @click="createKf">
          {{ creating ? '创建中…' : '创建客服账号' }}
        </button>
      </div>
    </Drawer>

    <!-- 改名 -->
    <Drawer :open="renameOpen" title="修改客服名称" @close="renameOpen = false">
      <div class="stack">
        <div class="field">
          <label>名称</label>
          <input v-model="renameName" class="input" />
        </div>
        <button class="btn btn-primary btn-block" :disabled="!renameName.trim()" @click="renameKf">保存</button>
      </div>
    </Drawer>

    <!-- 接待人员 -->
    <Drawer :open="servicerOpen" :title="'接待人员 · ' + (currentKf?.name || '')" @close="servicerOpen = false">
      <div class="stack">
        <div v-if="servicerError" class="servicer-error-box">
          <b class="small">接待人员加载失败</b>
          <div class="small" style="margin-top: 3px">{{ servicerError }}</div>
          <button type="button" class="btn btn-sm" style="margin-top: 7px" :disabled="servicerBusy" @click="reloadServicers">
            {{ servicerBusy ? '重试中…' : '重试' }}
          </button>
        </div>
        <div>
          <b class="small">已添加</b>
          <div class="stack" style="gap: 6px; margin-top: 8px">
            <div v-for="s in currentServicers" :key="s.userId" class="member-row">
              <div class="avatar sm" style="background: var(--pine)">{{ (s.name || '员').slice(0, 1) }}</div>
              <div style="flex: 1">
                <b class="small">{{ s.name }}</b>
                <div class="small muted mono">{{ s.userId }}</div>
              </div>
              <span class="tag" :class="s.status === 0 ? 'tag-jade' : 'tag-plain'">{{ s.status === 0 ? '接待中' : '空闲' }}</span>
              <button class="btn btn-sm btn-ghost danger" @click="removeServicer(s)">移除</button>
            </div>
            <div v-if="servicerBusy && !currentServicers.length" class="empty" style="padding: 14px">接待人员加载中…</div>
            <div v-else-if="!currentServicers.length" class="empty" style="padding: 14px">
              <b>{{ servicerError ? '暂时无法获取接待人员' : '还没有接待人员' }}</b>
              <span v-if="servicerError">请按上面的提示检查企微配置后重试</span>
              <span v-else>可在下方从企业成员中添加</span>
            </div>
          </div>
        </div>

        <div class="divider"></div>

        <div>
          <b class="small">从企业成员中添加</b>
          <div class="row" style="margin-top: 8px">
            <select v-model="pickedMember" class="select" style="flex: 1">
              <option value="">选择成员</option>
              <option v-for="m in availableMembers" :key="m.userId" :value="m.userId">{{ m.name }}（{{ m.userId }}）</option>
            </select>
            <button class="btn btn-sm btn-pine" :disabled="!pickedMember" @click="addServicer">添加</button>
          </div>
          <div v-if="membersMessage" class="small servicer-error" style="margin-top: 6px">
            {{ membersMessage }}
            <button type="button" class="btn-link" :disabled="membersLoading" @click="loadMembers(true)">
              {{ membersLoading ? '重试中…' : '重试' }}
            </button>
          </div>
          <div v-else class="small muted" style="margin-top: 6px">
            成员列表来自企业通讯录；若为空，请在企业微信中确认应用可见范围包含成员。
          </div>
        </div>
      </div>
    </Drawer>

    <Drawer :open="linkOpen" title="客服链接" @close="linkOpen = false">
      <div class="stack">
        <div class="info-line">把链接发给家长，或用微信扫码；家长进入后即可与客服对话，进入平台「企微会话」就能看到。</div>
        <div class="field">
          <label>链接</label>
          <input class="input mono" :value="linkUrl" readonly />
        </div>
        <div class="row">
          <button class="btn btn-sm" @click="copyText(linkUrl)">复制链接</button>
          <button class="btn btn-sm" @click="regenerateLink">重新生成</button>
        </div>
        <div v-if="linkUrl" class="qr">
          <img :src="qrSrc" alt="客服链接二维码" />
          <span class="small muted">微信扫码添加</span>
        </div>
      </div>
    </Drawer>

    <Drawer :open="aiOpen" :title="'AI 自动接待 · ' + (aiKf?.name || '')" @close="aiOpen = false">
      <div class="stack">
        <div class="ai-hero">
          <div class="row">
            <div>
              <b style="font-size: 15px">AI 自动接待</b>
              <div class="small muted">家长发来消息后，AI 依据真实资料自动回复</div>
            </div>
            <span class="spacer"></span>
            <span class="tag tag-jade">{{ aiForm.aiScope.length }} 个知识源</span>
          </div>
          <div class="ai-hero-stats">
            <span v-for="key in aiForm.aiScope.slice(0, 4)" :key="key">
              {{ sourceLabel(key) }} <b>{{ sources[key]?.count ?? 0 }}</b>
            </span>
          </div>
        </div>

        <button type="button" class="switch-row" :class="{ on: aiForm.aiEnabled }"
                role="switch" :aria-checked="aiForm.aiEnabled" @click="aiForm.aiEnabled = !aiForm.aiEnabled">
          <span class="switch-text">
            <b class="small">开启 AI 自动回复</b>
            <em class="small muted">关闭后该客服只做人工接待，不再自动回复家长</em>
          </span>
          <span class="switch" :class="{ on: aiForm.aiEnabled }" aria-hidden="true"><i></i></span>
        </button>

        <div class="ai-section">
          <div class="ai-title">人设与语气</div>
          <div class="field">
            <label>AI 角色定位</label>
            <input v-model="aiForm.aiConfig.persona" class="input" placeholder="例如：城东校区资深课程顾问" />
          </div>
          <div class="field">
            <label>说话风格</label>
            <div class="tone-row">
              <button v-for="t in tones" :key="t.value" class="tone-chip"
                      :class="{ on: aiForm.aiConfig.tone === t.value }" @click="aiForm.aiConfig.tone = t.value">
                <b>{{ t.label }}</b><span>{{ t.desc }}</span>
              </button>
            </div>
          </div>
          <div class="field">
            <label>署名（可选）</label>
            <input v-model="aiForm.aiConfig.signature" class="input" placeholder="例如：城东校区 · 小启老师" />
          </div>
        </div>

        <div class="ai-section">
          <div class="ai-title">回复风格</div>
          <div class="field-row">
            <div class="field">
              <label>连发几段</label>
              <div class="row" style="gap: 6px">
                <button v-for="n in [1, 2, 3]" :key="n" class="mini-btn"
                        :class="{ on: Number(aiForm.aiConfig.segments) === n }" @click="aiForm.aiConfig.segments = n">
                  {{ n }} 段
                </button>
              </div>
            </div>
            <div class="field" style="max-width: 130px">
              <label>每段最多字数</label>
              <input v-model.number="aiForm.aiConfig.maxChars" type="number" min="40" max="200" class="input" />
            </div>
          </div>
          <div class="switch-list">
            <button class="mini-toggle" :class="{ on: aiForm.aiConfig.useEmoji }" @click="aiForm.aiConfig.useEmoji = !aiForm.aiConfig.useEmoji">
              少量表情符号
            </button>
            <button class="mini-toggle" :class="{ on: aiForm.aiConfig.askBack }" @click="aiForm.aiConfig.askBack = !aiForm.aiConfig.askBack">
              结尾主动追问
            </button>
            <button class="mini-toggle" :class="{ on: aiForm.aiConfig.quotePrice }" @click="aiForm.aiConfig.quotePrice = !aiForm.aiConfig.quotePrice">
              允许引用价格口径
            </button>
          </div>
          <div class="small muted">默认不允许报价，只说明费用与课时、班型有关，避免说错价格。</div>
        </div>

        <div class="ai-section">
          <div class="ai-title">服务时间</div>
          <div class="field-row">
            <div class="field">
              <label>AI 接待时段</label>
              <input v-model="aiForm.aiConfig.activeHours" class="input" placeholder="例如 09:00-21:00，留空为全天" />
            </div>
          </div>
          <div class="field">
            <label>非服务时间的自动回复</label>
            <input v-model="aiForm.aiConfig.offHoursReply" class="input" placeholder="留空则自动生成留言提示" />
          </div>
        </div>

        <div class="ai-section">
          <div class="ai-title">AI 可以参考的知识源</div>
          <div class="small muted" style="margin-bottom: 8px">勾选后 AI 只能依据这些真实资料回答；资料没有的内容不会编造。</div>
          <div class="source-grid">
            <label v-for="item in scopeItems" :key="item.key" class="source-card"
                   :class="{ on: aiForm.aiScope.includes(item.key), off: !sources[item.key]?.count && item.key !== 'TRIAL' }">
              <input type="checkbox" :value="item.key" v-model="aiForm.aiScope" style="display: none" />
              <div class="source-head">
                <b>{{ item.label }}</b>
                <span class="mono">{{ item.key === 'TRIAL' ? '可配置' : (sources[item.key]?.count ?? 0) + ' 条' }}</span>
              </div>
              <span class="source-desc">{{ sources[item.key]?.desc || item.desc }}</span>
              <i class="source-check">{{ aiForm.aiScope.includes(item.key) ? '✓' : '' }}</i>
            </label>
          </div>
        </div>

        <div class="ai-section">
          <div class="ai-title">扩展知识源（可选）</div>
          <div class="small muted" style="margin-bottom: 8px">
            三个开关独立生效、默认关闭；开启后只取本机构已启用/有效的数据，保存后生效。
          </div>
          <button type="button" class="switch-row" :class="{ on: aiForm.aiConfig.includeScripts }"
                  role="switch" :aria-checked="aiForm.aiConfig.includeScripts"
                  @click="aiForm.aiConfig.includeScripts = !aiForm.aiConfig.includeScripts">
            <span class="switch-text">
              <b class="small">销售话术库</b>
              <em class="small muted">
                {{ sources.SCRIPT?.desc || '本机构启用的销售话术，按场景与使用热度引用' }}{{ sourceCountText('SCRIPT') }}
              </em>
            </span>
            <span class="switch" :class="{ on: aiForm.aiConfig.includeScripts }" aria-hidden="true"><i></i></span>
          </button>
          <button type="button" class="switch-row" :class="{ on: aiForm.aiConfig.includePromotions }"
                  role="switch" :aria-checked="aiForm.aiConfig.includePromotions"
                  @click="aiForm.aiConfig.includePromotions = !aiForm.aiConfig.includePromotions">
            <span class="switch-text">
              <b class="small">优惠方案</b>
              <em class="small muted">
                {{ sources.PROMOTION?.desc || '审批通过且在有效期内的优惠：名称、优惠内容与有效期' }}{{ sourceCountText('PROMOTION') }}
              </em>
            </span>
            <span class="switch" :class="{ on: aiForm.aiConfig.includePromotions }" aria-hidden="true"><i></i></span>
          </button>
          <button type="button" class="switch-row" :class="{ on: aiForm.aiConfig.includeShop }"
                  role="switch" :aria-checked="aiForm.aiConfig.includeShop"
                  :disabled="!(sources.SHOP?.count > 0)"
                  @click="aiForm.aiConfig.includeShop = !aiForm.aiConfig.includeShop">
            <span class="switch-text">
              <b class="small">报名商城</b>
              <em class="small muted">
                已上架课程、适龄、课时、价格与可报班级（来自『报名商城』）；价格受「允许引用价格口径」控制。{{ sourceCountText('SHOP') }}
              </em>
            </span>
            <span class="switch" :class="{ on: aiForm.aiConfig.includeShop }" aria-hidden="true"><i></i></span>
          </button>
          <div v-if="aiForm.aiConfig.includeShop" class="field" style="margin-top: 8px">
            <label>商城知识最多引用课程数</label>
            <input v-model.number="aiForm.aiConfig.shopTopCourses" type="number" min="1" max="12" class="input" />
          </div>
          <div v-if="!(sources.SHOP?.count > 0)" class="small muted" style="margin-top: 6px">
            当前没有可报课程，先到『报名商城』上架课程后再开启。
          </div>
        </div>

        <div class="ai-section">
          <div class="ai-title">自助报名链接</div>
          <div class="small muted" style="margin-bottom: 8px">
            开启后，AI 识别到家长有试听意向时，会在文字回复后自动发一条报名链接；同一家长 24 小时内只发 1 次。
          </div>
          <button type="button" class="switch-row" :class="{ on: aiForm.aiConfig.aiLinkEnabled }"
                  role="switch" :aria-checked="aiForm.aiConfig.aiLinkEnabled"
                  :disabled="!aiForm.aiConfig.includeShop && !aiForm.aiScope.includes('TRIAL')"
                  @click="aiForm.aiConfig.aiLinkEnabled = !aiForm.aiConfig.aiLinkEnabled">
            <span class="switch-text">
              <b class="small">意向识别后自动发送报名链接</b>
              <em class="small muted">链接由系统生成，绑定当前校区与归属顾问；家长提交后自动进入「试听转化」与「线索」。</em>
            </span>
            <span class="switch" :class="{ on: aiForm.aiConfig.aiLinkEnabled }" aria-hidden="true"><i></i></span>
          </button>
          <template v-if="aiForm.aiConfig.aiLinkEnabled">
            <div class="field-row">
              <div class="field">
                <label>链接类型</label>
                <select v-model="aiForm.aiConfig.aiLinkType" class="input">
                  <option value="TRIAL">试听预约</option>
                  <option value="SHOP">报名商城</option>
                  <option value="BOTH">两者</option>
                </select>
              </div>
              <div class="field">
                <label>有效期（天）</label>
                <input v-model.number="aiForm.aiConfig.aiLinkExpireDays" type="number" min="1" max="30" class="input" />
              </div>
            </div>
            <div class="field-row">
              <div class="field">
                <label>使用次数上限</label>
                <input v-model.number="aiForm.aiConfig.aiLinkMaxUses" type="number" min="1" max="5" class="input" />
              </div>
              <div class="field">
                <label>同会话冷却（小时）</label>
                <input v-model.number="aiForm.aiConfig.aiLinkCooldownHours" type="number" min="1" max="168" class="input" />
              </div>
            </div>
            <div class="field-row">
              <div class="field">
                <label>7 天上限</label>
                <input v-model.number="aiForm.aiConfig.aiLinkMaxPer7Days" type="number" min="1" max="5" class="input" />
              </div>
              <div class="field">
                <label>30 天上限</label>
                <input v-model.number="aiForm.aiConfig.aiLinkMaxPer30Days" type="number" min="1" max="10" class="input" />
              </div>
            </div>
            <div class="field-row">
              <div class="field">
                <label>机构日上限（条）</label>
                <input v-model.number="aiForm.aiConfig.aiLinkOrgDailyLimit" type="number" min="1" max="200" class="input" />
              </div>
              <div class="field">
                <label>意向阈值（分）</label>
                <input v-model.number="aiForm.aiConfig.aiLinkIntentScore" type="number" min="50" max="95" class="input" />
              </div>
            </div>
            <div class="field-row">
              <div class="field">
                <label>承接校区策略</label>
                <select v-model="aiForm.aiConfig.aiLinkOwnerStrategy" class="input">
                  <option value="LEAD_FIRST">线索负责人优先</option>
                  <option value="PHONE_FIRST">同手机号线索优先</option>
                  <option value="KF_DEFAULT">客服默认顾问优先</option>
                  <option value="CAMPUS_PRINCIPAL">校区负责人兜底</option>
                </select>
              </div>
              <div class="field">
                <label>默认归属顾问 ID</label>
                <input v-model="aiForm.aiConfig.aiLinkDefaultOwnerId" class="input"
                       placeholder="留空则由校区负责人兜底" />
              </div>
            </div>
            <div class="field">
              <label>发送链接前的引导文案</label>
              <input v-model="aiForm.aiConfig.aiLinkPrefix" class="input" maxlength="60"
                     placeholder="我把试听预约链接发您，选个方便的时间就行～" />
            </div>
            <div class="field-row">
              <button type="button" class="mini-toggle" :class="{ on: aiForm.aiConfig.aiLinkTodo }"
                      @click="aiForm.aiConfig.aiLinkTodo = !aiForm.aiConfig.aiLinkTodo">
                发送后建 2 小时待办
              </button>
              <button type="button" class="mini-toggle" :class="{ on: aiForm.aiConfig.aiLinkAfterSendHandoff }"
                      @click="aiForm.aiConfig.aiLinkAfterSendHandoff = !aiForm.aiConfig.aiLinkAfterSendHandoff">
                发送后追加转人工待办
              </button>
            </div>
            <div class="small muted">
              链接由系统生成，绑定当前校区与归属顾问；不会引用学员名单、成绩与联系方式。
            </div>
          </template>
          <div class="small muted" style="margin-top: 6px">
            P2 知识源（转介绍奖励、积分礼品、续费政策、口碑）暂未接入，后续按需开放。
          </div>
        </div>

        <div class="ai-section">
          <div class="ai-title">转人工与回答边界</div>
          <div class="field">
            <label>转人工关键词（逗号分隔）</label>
            <input v-model="handoffText" class="input" placeholder="人工,转老师,投诉,退费,退钱" />
          </div>
          <div class="field">
            <label>命中关键词时的回复</label>
            <input v-model="aiForm.aiConfig.handoffReply" class="input" placeholder="收到，我请人工老师马上为您跟进" />
          </div>
          <div class="field">
            <label>不回答的话题（逗号分隔）</label>
            <input v-model="blockedText" class="input" placeholder="承诺提分,保证效果,透露其他学员信息" />
          </div>
          <div class="field">
            <label>试听口径（勾选试听知识源时使用）</label>
            <textarea v-model="aiForm.aiConfig.trialInfo" class="textarea" rows="2"
                      placeholder="例如：本周可约周三 18:00 / 周六 10:00，先登记孩子年龄与时间"></textarea>
          </div>
        </div>

        <div class="ai-section">
          <div class="ai-title">补充话术与限额</div>
          <div class="field">
            <label>该客服的补充话术 / 业务要求</label>
            <textarea v-model="aiForm.aiPrompt" class="textarea" rows="3"
                      placeholder="例如：这个客服主要接待城东校区家长，不要承诺提分，多引导到店"></textarea>
          </div>
          <div class="field">
            <label>每日 AI 自动回复上限</label>
            <input v-model="aiForm.aiMax" type="number" min="1" max="200" class="input"
                   placeholder="留空则使用全局上限" />
          </div>
        </div>

        <div class="ai-section chat-section">
          <div class="chat-top">
            <div class="chat-avatar">家</div>
            <div class="chat-who">
              <b>家长（模拟）</b>
              <span><i class="dot-online"></i> 试聊窗口 · 不会真的发送</span>
            </div>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" @click="resetPreview">清空</button>
          </div>

          <div ref="chatBox" class="chat-body">
            <div class="chat-time">今天 {{ clock }}</div>
            <div v-if="!previewMessages.length" class="chat-guide">
              <div class="guide-title">像真人一样试聊</div>
              <div class="small muted">点下面的家长高频问题，或自己输入一句话，AI 会按当前策略和知识源回复。</div>
              <div class="guide-tips">
                <span>多轮追问</span><span>逐条落库可追溯</span><span>展示参考知识</span>
              </div>
            </div>
            <div v-for="(m, i) in previewMessages" :key="i" class="chat-line" :class="m.role">
              <div v-if="m.role === 'ai'" class="chat-avatar sm ai">启</div>
              <div v-if="m.role === 'link'" class="chat-avatar sm ai">链</div>
              <div class="chat-col">
                <div class="chat-bubble" :class="m.role === 'link' ? 'ai' : m.role"
                     :style="m.role === 'link' ? 'opacity:.75;border-style:dashed' : ''">{{ m.text }}</div>
                <div v-if="m.role === 'ai' && m.sources?.length" class="chat-src">
                  <button class="src-toggle" @click="m.open = !m.open">
                    参考 {{ m.sources.length }} 类资料 · {{ m.chars }} 字 · {{ m.ms }}ms {{ m.open ? '▴' : '▾' }}
                  </button>
                  <div v-if="m.open" class="src-panel">
                    <div v-for="s in m.sources" :key="s.key" class="src-item">
                      <div class="row"><b>{{ s.label }}</b><span class="spacer"></span><span class="mono">{{ s.items }} 条</span></div>
                      <div class="src-preview">{{ s.preview }}</div>
                    </div>
                  </div>
                </div>
              </div>
              <div v-if="m.role === 'parent'" class="chat-avatar sm">家</div>
            </div>
            <div v-if="previewTyping" class="chat-line ai">
              <div class="chat-avatar sm ai">启</div>
              <div class="chat-bubble ai typing"><i></i><i></i><i></i></div>
            </div>
          </div>

          <div class="quick-head">
            <span class="small muted">预设问题（{{ previewQuestions.length }}）</span>
            <span class="spacer"></span>
            <button class="link-btn" @click="toggleQuickEdit">{{ quickEditing ? '完成' : '编辑' }}</button>
          </div>
          <div v-if="!quickEditing" class="quick-row">
            <button v-for="q in previewQuestions" :key="q" class="quick-chip"
                    :disabled="previewTyping" @click="askQuick(q)">{{ q }}</button>
            <span v-if="!previewQuestions.length" class="small muted">还没有预设问题，点「编辑」添加</span>
          </div>
          <div v-else class="quick-edit">
            <div class="quick-edit-list">
              <span v-for="(q, i) in aiForm.aiConfig.quickQuestions" :key="q + i" class="quick-chip editable">
                {{ q }}<button class="x" @click="aiForm.aiConfig.quickQuestions.splice(i, 1)">×</button>
              </span>
              <span v-if="!aiForm.aiConfig.quickQuestions.length" class="small muted">还没有问题，先添加一个</span>
            </div>
            <div class="row" style="gap: 6px; margin-top: 6px">
              <input v-model="quickNew" class="input" style="flex: 1" maxlength="24"
                     placeholder="新增一个问题，例如：有外教吗？" @keyup.enter="addQuick" />
              <button class="btn btn-sm" @click="addQuick">添加</button>
              <button class="btn btn-sm btn-ghost" @click="resetQuick">恢复默认</button>
            </div>
            <div class="small muted" style="margin-top: 4px">最多 12 个，保存配置后生效</div>
          </div>
          <div class="chat-input-row">
            <input v-model="previewInput" class="input" :disabled="previewTyping"
                   placeholder="以家长身份问点什么，例如：你们多少钱？"
                   @keyup.enter="sendPreview" />
            <button class="btn btn-primary btn-sm" :disabled="previewTyping || !previewInput.trim()" @click="sendPreview">
              {{ previewTyping ? '回复中…' : '发送' }}
            </button>
          </div>
        </div>

        <div class="info-line">知识源实时读取「校区、课程、班级、知识库、学员档案」，资料修改后立即生效。</div>

        <button class="btn btn-primary btn-block" :disabled="aiSaving" @click="saveAi">
          {{ aiSaving ? '保存中…' : '保存 AI 接待配置' }}
        </button>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

const moduleTabs = [
  { label: '企微会话', to: '/pc/wecom' },
  { label: '客服账号', to: '/pc/wecom-accounts', roles: ['BOSS', 'PLATFORM_ADMIN'] }
]

const ready = ref(false)
const loading = ref(false)
const accounts = ref([])
const servicersMap = reactive({})
const servicerLoading = reactive({})
const servicerMessages = reactive({})
const members = ref([])
const membersLoading = ref(false)
const membersRequested = ref(false)
const membersMessage = ref('')
const welcome = ref('')
const savingWelcome = ref(false)
const toast = ref('')

const createOpen = ref(false)
const createName = ref('')
const creating = ref(false)

const renameOpen = ref(false)
const renameName = ref('')
const currentKf = ref(null)

const servicerOpen = ref(false)
const currentServicers = ref([])
const servicerBusy = ref(false)
const servicerError = ref('')
const pickedMember = ref('')

const linkOpen = ref(false)
const linkUrl = ref('')

const kfConfigs = ref({})
const aiOpen = ref(false)
const aiKf = ref(null)
const aiSaving = ref(false)
const scopeItems = [
  { key: 'ORG', label: '机构与校区', desc: '名称、电话、各校区地址' },
  { key: 'COURSE', label: '课程体系', desc: '课程、级别、适龄、课时' },
  { key: 'CLASS', label: '班级与课表', desc: '在开班级、时间、剩余名额' },
  { key: 'TRIAL', label: '试听政策', desc: '试听流程与邀约口径' },
  { key: 'GIFT', label: '礼品与体验课', desc: '可送礼品、体验课' },
  { key: 'FAQ', label: '知识库问答', desc: '机构标准问答' },
  { key: 'STUDENT', label: '学员档案', desc: '已绑定学员的课时与班级' },
  { key: 'MEMORY', label: '对话记忆', desc: 'AI 沉淀的阶段与要点' },
  { key: 'TEACHER', label: '师资介绍', desc: '在职教师姓名、职称与师资说明' },
  { key: 'POLICY', label: '报名与退费政策', desc: '报名须知、退费、请假补课与转班规则' },
  { key: 'OUTLINE', label: '教材与大纲', desc: '课程教材名称与单元摘要' }
]
// 默认勾选的基础知识源：新增的 P1 源（师资/政策/教材）默认关闭，避免升级即扩大回答范围
const defaultScopeKeys = ['ORG', 'COURSE', 'CLASS', 'TRIAL', 'GIFT', 'FAQ', 'STUDENT', 'MEMORY']
const tones = [
  { value: 'WARM', label: '亲切老师', desc: '口语化、有温度' },
  { value: 'PROFESSIONAL', label: '专业顾问', desc: '简洁、有依据' },
  { value: 'LIVELY', label: '活泼亲和', desc: '轻松、少量语气词' },
  { value: 'CONCISE', label: '简短直接', desc: '一句话说重点' }
]
const sources = ref({})
const previewMessages = ref([])
const previewInput = ref('')
const previewTyping = ref(false)
const chatBox = ref(null)
const clock = ref('')
const defaultQuickQuestions = [
  '你们多少钱？',
  '孩子 5 岁能上吗？',
  '可以先试听吗？',
  '上课时间怎么安排？',
  '不满意能退费吗？',
  '都有哪些课程？',
  '一个班几个孩子？',
  '老师是中教还是外教？',
  '校区在哪里？',
  '现在报名有什么优惠？'
]
const quickEditing = ref(false)
const quickNew = ref('')
const handoffText = ref('')
const blockedText = ref('')
const defaultAiConfig = () => ({
  tone: 'WARM',
  persona: '课程顾问老师',
  signature: '',
  maxChars: 90,
  segments: 1,
  useEmoji: true,
  askBack: true,
  quotePrice: false,
  activeHours: '',
  offHoursReply: '',
  handoffReply: '收到，我请人工老师马上为您跟进，请稍等～',
  handoffKeywords: ['人工', '转老师', '投诉', '退费', '退钱'],
  blockedTopics: ['承诺提分', '保证效果'],
  trialInfo: '',
  includeScripts: false,
  includePromotions: false,
  includeShop: false,
  shopTopCourses: 6,
  aiLinkEnabled: false,
  aiLinkType: 'TRIAL',
  aiLinkExpireDays: 7,
  aiLinkMaxUses: 3,
  aiLinkCooldownHours: 24,
  aiLinkMaxPer7Days: 2,
  aiLinkMaxPer30Days: 3,
  aiLinkOrgDailyLimit: 50,
  aiLinkIntentScore: 70,
  aiLinkOwnerStrategy: 'LEAD_FIRST',
  aiLinkDefaultOwnerId: '',
  aiLinkTodo: true,
  aiLinkPrefix: '我把试听预约链接发您，选个方便的时间就行～',
  aiLinkAfterSendHandoff: false,
  quickQuestions: [...defaultQuickQuestions]
})
const aiForm = reactive({
  aiEnabled: true,
  aiScope: [...defaultScopeKeys],
  aiPrompt: '',
  aiMax: '',
  aiConfig: defaultAiConfig()
})
const previewQuestions = computed(() => {
  const list = aiForm.aiConfig.quickQuestions
  return Array.isArray(list) && list.length ? list : defaultQuickQuestions
})
const sourceLabel = (key) => scopeItems.find((item) => item.key === key)?.label || key
const sourceCountText = (key) => {
  const count = sources.value[key]?.count ?? 0
  return count > 0 ? `，当前可用 ${count} 条` : '，当前暂无可用内容'
}

const kfAi = (kf) => {
  const conf = kfConfigs.value[kf.openKfId] || {}
  return {
    aiEnabled: conf.aiEnabled !== 0,
    aiPrompt: conf.aiPrompt || '',
    aiMax: conf.aiMax == null ? '' : conf.aiMax,
    aiScope: conf.aiScope || defaultScopeKeys.join(','),
    aiConfig: conf.aiConfig || {}
  }
}

const loadSources = async () => {
  try {
    sources.value = await api.wecomAiSources()
  } catch (e) {
    sources.value = {}
  }
}

const openAi = (kf) => {
  aiKf.value = kf
  const conf = kfAi(kf)
  aiForm.aiEnabled = conf.aiEnabled
  aiForm.aiScope = String(conf.aiScope).split(',').filter(Boolean)
  aiForm.aiPrompt = conf.aiPrompt
  aiForm.aiMax = conf.aiMax
  aiForm.aiConfig = { ...defaultAiConfig(), ...(conf.aiConfig || {}) }
  if (!Array.isArray(aiForm.aiConfig.quickQuestions) || !aiForm.aiConfig.quickQuestions.length) {
    aiForm.aiConfig.quickQuestions = [...defaultQuickQuestions]
  }
  handoffText.value = (aiForm.aiConfig.handoffKeywords || []).join(',')
  blockedText.value = (aiForm.aiConfig.blockedTopics || []).join(',')
  quickEditing.value = false
  quickNew.value = ''
  resetPreview()
  aiOpen.value = true
  loadSources()
}

const splitList = (text) => String(text || '').split(/[,，、\s]+/).map((v) => v.trim()).filter(Boolean)

const saveAi = async () => {
  aiSaving.value = true
  try {
    const payloadConfig = {
      ...aiForm.aiConfig,
      maxChars: Number(aiForm.aiConfig.maxChars) || 90,
      segments: Number(aiForm.aiConfig.segments) || 1,
      handoffKeywords: splitList(handoffText.value),
      blockedTopics: splitList(blockedText.value)
    }
    const saved = await api.saveWecomKfAi({
      openKfId: aiKf.value.openKfId,
      name: aiKf.value.name,
      aiEnabled: aiForm.aiEnabled,
      aiScope: aiForm.aiScope.join(','),
      aiPrompt: aiForm.aiPrompt,
      aiMax: aiForm.aiMax === '' ? null : Number(aiForm.aiMax),
      aiConfig: payloadConfig
    })
    kfConfigs.value = { ...kfConfigs.value, [saved.openKfId]: saved }
    notify('AI 接待配置已保存')
    aiOpen.value = false
  } catch (e) {
    notify(e.message)
  } finally {
    aiSaving.value = false
  }
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const scrollChat = async () => {
  await nextTick()
  if (chatBox.value) {
    chatBox.value.scrollTop = chatBox.value.scrollHeight
  }
}

const resetPreview = () => {
  previewMessages.value = []
  previewInput.value = ''
  previewTyping.value = false
}

const sendPreview = async () => {
  const text = previewInput.value.trim()
  if (!text || previewTyping.value) return
  previewInput.value = ''
  const history = previewMessages.value.map((m) => ({ role: m.role, text: m.text }))
  previewMessages.value.push({ role: 'parent', text })
  await scrollChat()
  previewTyping.value = true
  try {
    const result = await api.wecomAiPreview({
      openKfId: aiKf.value.openKfId,
      question: text,
      history
    })
    if (result.warnings?.length) {
      notify(result.warnings[0])
    }
    await sleep(600)
    const messages = result.messages || []
    previewTyping.value = false
    for (let i = 0; i < messages.length; i++) {
      previewMessages.value.push({
        role: 'ai',
        text: messages[i],
        sources: i === 0 ? (result.sources || []) : [],
        chars: result.chars,
        ms: result.ms,
        open: false
      })
      await scrollChat()
      if (i < messages.length - 1) {
        previewTyping.value = true
        await sleep(520)
        previewTyping.value = false
      }
    }
    // 触发链接时展示不可点击的预览条：试聊不真实发送，也不写发送台账
    if (result.linkPreview) {
      previewMessages.value.push({ role: 'link', text: result.linkPreview })
      await scrollChat()
    }
  } catch (e) {
    notify(e.message)
  } finally {
    previewTyping.value = false
    await scrollChat()
  }
}

const askQuick = (question) => {
  if (previewTyping.value) return
  previewInput.value = question
  sendPreview()
}

const toggleQuickEdit = () => {
  if (!Array.isArray(aiForm.aiConfig.quickQuestions) || !aiForm.aiConfig.quickQuestions.length) {
    aiForm.aiConfig.quickQuestions = [...defaultQuickQuestions]
  }
  quickEditing.value = !quickEditing.value
  quickNew.value = ''
}

const addQuick = () => {
  const question = quickNew.value.trim()
  if (!question) return
  const list = aiForm.aiConfig.quickQuestions
  if (list.length >= 12) return notify('最多 12 个预设问题')
  if (list.includes(question)) return notify('这个问题已经在列表里了')
  list.push(question)
  quickNew.value = ''
}

const resetQuick = () => {
  aiForm.aiConfig.quickQuestions = [...defaultQuickQuestions]
}

const availableMembers = computed(() => {
  const used = new Set(currentServicers.value.map((s) => s.userId))
  return members.value.filter((m) => !used.has(m.userId))
})

const qrSrc = computed(() => linkUrl.value
  ? `https://api.qrserver.com/v1/create-qr-code/?size=180x180&data=${encodeURIComponent(linkUrl.value)}`
  : '')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const loadAll = async () => {
  loading.value = true
  try {
    const config = await api.wecomConfig()
    ready.value = config.configured
    welcome.value = config.welcomeMessage || ''
    const map = {}
    ;(config.kfList || []).forEach((item) => {
      map[item.openKfId] = item
    })
    kfConfigs.value = map
    if (!config.configured) return
    accounts.value = await api.wecomRemoteKf()
    for (const kf of accounts.value) {
      loadServicers(kf.openKfId)
    }
    if (!members.value.length) {
      loadMembers()
    }
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
  }
}

// 接待人员与成员都走企微接口，失败时后端已降级为空列表 + 提示，这里记录提示并提供重试
const loadServicers = async (openKfId) => {
  servicerLoading[openKfId] = true
  try {
    const data = await api.wecomServicers(openKfId)
    servicersMap[openKfId] = data?.items || []
    servicerMessages[openKfId] = data?.message || ''
  } catch (e) {
    servicersMap[openKfId] = []
    servicerMessages[openKfId] = e.message || '接待人员加载失败'
  } finally {
    servicerLoading[openKfId] = false
  }
  return servicersMap[openKfId] || []
}

const loadMembers = async (force) => {
  if (membersLoading.value) return
  if (!force && (membersRequested.value || members.value.length)) return
  membersRequested.value = true
  membersLoading.value = true
  try {
    const data = await api.wecomMembers()
    members.value = data?.items || []
    membersMessage.value = data?.message || ''
  } catch (e) {
    members.value = []
    membersMessage.value = e.message || '企业成员加载失败'
  } finally {
    membersLoading.value = false
  }
}

const reloadServicers = async () => {
  if (!currentKf.value) return
  servicerBusy.value = true
  try {
    currentServicers.value = await loadServicers(currentKf.value.openKfId)
    servicerError.value = servicerMessages[currentKf.value.openKfId] || ''
  } finally {
    servicerBusy.value = false
  }
}

const openCreate = () => {
  createName.value = ''
  createOpen.value = true
}

const createKf = async () => {
  creating.value = true
  try {
    await api.addWecomKf({ name: createName.value.trim() })
    notify('客服账号已创建')
    createOpen.value = false
    await loadAll()
  } catch (e) {
    notify(e.message)
  } finally {
    creating.value = false
  }
}

const openRename = (kf) => {
  currentKf.value = kf
  renameName.value = kf.name || ''
  renameOpen.value = true
}

const renameKf = async () => {
  try {
    await api.updateWecomKf({ openKfId: currentKf.value.openKfId, name: renameName.value.trim() })
    notify('名称已更新')
    renameOpen.value = false
    await loadAll()
  } catch (e) {
    notify(e.message)
  }
}

const removeKf = async (kf) => {
  if (!confirm(`确认删除客服账号「${kf.name}」？删除后该客服链接会失效。`)) return
  try {
    await api.deleteWecomKf(kf.openKfId)
    notify('已删除')
    await loadAll()
  } catch (e) {
    notify(e.message)
  }
}

const makeLink = async (kf) => {
  currentKf.value = kf
  try {
    const data = await api.wecomKfLink({ openKfId: kf.openKfId, scene: 'qiming-' + Date.now() })
    linkUrl.value = data.url
    linkOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

const regenerateLink = async () => {
  if (currentKf.value) await makeLink(currentKf.value)
}

const openServicers = async (kf) => {
  // 先打开弹窗再拉数据：接口失败也要能看到空态与重试，不能点了没反应
  currentKf.value = kf
  servicerOpen.value = true
  pickedMember.value = ''
  currentServicers.value = servicersMap[kf.openKfId] || []
  servicerError.value = ''
  servicerBusy.value = true
  try {
    currentServicers.value = await loadServicers(kf.openKfId)
    servicerError.value = servicerMessages[kf.openKfId] || ''
  } finally {
    servicerBusy.value = false
  }
  loadMembers()
}

const addServicer = async () => {
  try {
    await api.addWecomServicer(currentKf.value.openKfId, [pickedMember.value])
    notify('已添加接待人员')
    pickedMember.value = ''
    await openServicers(currentKf.value)
  } catch (e) {
    notify(e.message)
  }
}

const removeServicer = async (servicer) => {
  try {
    await api.deleteWecomServicer(currentKf.value.openKfId, [servicer.userId])
    notify('已移除')
    await openServicers(currentKf.value)
  } catch (e) {
    notify(e.message)
  }
}

const saveWelcome = async () => {
  savingWelcome.value = true
  try {
    await api.saveWecomConfig({ welcomeMessage: welcome.value })
    notify('欢迎语已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    savingWelcome.value = false
  }
}

const copyText = async (text) => {
  try {
    await navigator.clipboard.writeText(text)
    notify('已复制')
  } catch (e) {
    notify('复制失败，请手动选择')
  }
}

onMounted(() => {
  clock.value = new Date().toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
  loadAll()
})
</script>

<style scoped>
.kf-card { display: flex; flex-direction: column; gap: 12px; }
.ellipsis { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.kf-actions { display: flex; flex-wrap: wrap; gap: 6px; }
.kf-actions .btn { font-size: 11.5px; height: 26px; padding: 0 9px; }
.danger { color: var(--cinnabar); }
.danger:hover { border-color: var(--cinnabar); color: var(--cinnabar); background: var(--cinnabar-soft); }
.servicer-box { border-top: 1px dashed var(--line-2); padding-top: 10px; }
.servicer-error { color: var(--cinnabar); }
.servicer-error-box { border: 1px solid #E7C9BF; background: var(--cinnabar-soft); border-radius: var(--r-sm); padding: 9px 11px; }
.member-row { display: flex; align-items: center; gap: 8px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 8px 10px; background: #fff; }
.divider { height: 1px; background: var(--line); }
.qr { display: flex; flex-direction: column; align-items: center; gap: 6px; padding: 12px; }
.qr img { width: 180px; height: 180px; border: 1px solid var(--line); border-radius: var(--r-sm); background: #fff; }
.scope-chip { display: inline-flex; align-items: center; gap: 5px; border: 1px solid var(--line); border-radius: 999px; padding: 5px 11px; font-size: 12px; color: var(--ink-2); cursor: pointer; background: var(--card); }
.scope-chip.on { border-color: var(--pine); background: var(--jade-soft); color: var(--pine-deep); }

.ai-hero { background: linear-gradient(135deg, #EAF3EE, #F7F3E7); border: 1px solid #DCE7DD; border-radius: var(--r-lg); padding: 12px 14px; }
.ai-hero-stats { display: flex; flex-wrap: wrap; gap: 12px; margin-top: 8px; font-size: 11px; color: var(--ink-3); }
.ai-hero-stats b { color: var(--pine-deep); margin-left: 3px; }
.ai-section { border: 1px solid var(--line); border-radius: var(--r-lg); padding: 12px 13px; background: var(--card); display: flex; flex-direction: column; gap: 10px; }
.ai-title { font-size: 13px; font-weight: 600; color: var(--pine-deep); display: flex; align-items: center; gap: 6px; }
.tone-row { display: grid; grid-template-columns: 1fr 1fr; gap: 7px; }
.tone-chip { text-align: left; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 7px 9px; background: var(--card); display: flex; flex-direction: column; gap: 1px; }
.tone-chip b { font-size: 12px; color: var(--ink); }
.tone-chip span { font-size: 10.5px; color: var(--ink-3); }
.tone-chip.on { border-color: var(--pine); background: var(--jade-soft); }
.tone-chip.on b { color: var(--pine-deep); }
.mini-btn { height: 30px; padding: 0 10px; border-radius: 8px; border: 1px solid var(--line); background: #fff; font-size: 12px; color: var(--ink-2); }
.mini-btn.on { border-color: var(--pine); background: var(--jade-soft); color: var(--pine-deep); font-weight: 600; }
.switch-list { display: flex; flex-wrap: wrap; gap: 6px; }
.mini-toggle { height: 28px; padding: 0 10px; border-radius: 999px; border: 1px solid var(--line); background: #fff; font-size: 11.5px; color: var(--ink-2); }
.mini-toggle.on { border-color: var(--pine); background: var(--jade-soft); color: var(--pine-deep); }
.source-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 7px; }
.source-card { position: relative; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--card); padding: 8px 9px; display: flex; flex-direction: column; gap: 2px; cursor: pointer; }
.source-card.on { border-color: var(--pine); background: var(--jade-soft); }
.source-card.off { opacity: .72; }
.source-head { display: flex; align-items: center; justify-content: space-between; gap: 6px; }
.source-head b { font-size: 11.8px; color: var(--ink); }
.source-head span { font-size: 10px; color: var(--ink-3); }
.source-desc { font-size: 10px; color: var(--ink-3); line-height: 1.45; }
.source-check { position: absolute; top: 6px; right: 7px; font-style: normal; font-size: 11px; color: var(--pine); }
.chat-section { background: #F3F7F4; padding: 10px 12px; gap: 8px; }
.chat-top { display: flex; align-items: center; gap: 8px; }
.chat-avatar { width: 30px; height: 30px; border-radius: 50%; display: grid; place-items: center; background: var(--cinnabar); color: #fff; font-size: 12px; flex: none; }
.chat-avatar.sm { width: 25px; height: 25px; font-size: 10.5px; }
.chat-avatar.ai { background: var(--pine); }
.chat-who b { display: block; font-size: 12px; color: var(--ink); }
.chat-who span { font-size: 10.5px; color: var(--ink-3); }
.dot-online { display: inline-block; width: 6px; height: 6px; border-radius: 50%; background: #3FA46A; margin-right: 3px; }
.chat-body { height: 268px; overflow-y: auto; background: #fff; border: 1px solid var(--line); border-radius: 12px; padding: 10px; display: flex; flex-direction: column; gap: 9px; }
.chat-time { text-align: center; font-size: 10px; color: var(--ink-3); }
.chat-guide { background: #F7FAF7; border: 1px dashed var(--line-2); border-radius: var(--r-sm); padding: 10px; display: flex; flex-direction: column; gap: 4px; }
.guide-title { font-size: 12px; font-weight: 600; color: var(--pine-deep); }
.guide-tips { display: flex; gap: 6px; flex-wrap: wrap; margin-top: 2px; }
.guide-tips span { font-size: 9.5px; color: var(--pine); background: var(--jade-soft); border-radius: 999px; padding: 2px 7px; }
.chat-line { display: flex; gap: 7px; align-items: flex-end; }
.chat-line.parent { justify-content: flex-end; }
.chat-line.ai { justify-content: flex-start; }
.chat-col { max-width: 78%; display: flex; flex-direction: column; gap: 3px; }
.chat-bubble { background: #DCF1D3; border: 1px solid #CBE5C1; border-radius: 12px 3px 12px 12px; padding: 8px 11px; font-size: 12.5px; line-height: 1.65; color: var(--ink); word-break: break-word; }
.chat-bubble.ai { background: #fff; border-color: var(--line); border-radius: 3px 12px 12px 12px; }
.chat-bubble.typing { display: flex; align-items: center; gap: 4px; padding: 11px 13px; }
.chat-bubble.typing i { width: 6px; height: 6px; border-radius: 50%; background: #5C7A6D; animation: chatBlink 1.1s infinite; }
.chat-bubble.typing i:nth-child(2) { animation-delay: .18s; }
.chat-bubble.typing i:nth-child(3) { animation-delay: .36s; }
.chat-src { margin-top: 1px; }
.src-toggle { border: none; background: none; padding: 0; font-size: 10px; color: var(--ink-3); text-decoration: underline dotted; }
.src-panel { margin-top: 4px; border: 1px dashed var(--line-2); border-radius: 8px; padding: 6px 8px; background: var(--card); display: flex; flex-direction: column; gap: 5px; max-height: 160px; overflow-y: auto; }
.src-item .row { font-size: 10.5px; color: var(--ink-3); }
.src-item b { font-size: 10.5px; color: var(--pine-deep); }
.src-preview { font-size: 10px; color: var(--ink-3); line-height: 1.5; margin-top: 1px; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.quick-head { display: flex; align-items: center; gap: 6px; }
.link-btn { border: none; background: none; font-size: 11px; color: var(--pine); padding: 0; text-decoration: underline dotted; }
.quick-row { display: flex; flex-wrap: wrap; gap: 5px; max-height: 96px; overflow-y: auto; padding-bottom: 2px; }
.quick-chip { flex: none; height: 25px; padding: 0 9px; border-radius: 999px; border: 1px solid var(--line-2); background: #fff; font-size: 10.5px; color: var(--ink-2); }
.quick-chip:hover:not(:disabled) { border-color: var(--pine); color: var(--pine); background: var(--pine-soft); }
.quick-edit { display: flex; flex-direction: column; }
.quick-edit-list { display: flex; flex-wrap: wrap; gap: 5px; }
.quick-chip.editable { display: inline-flex; align-items: center; gap: 4px; background: var(--jade-soft); border-color: #CFE3D6; color: var(--pine-deep); }
.quick-chip.editable .x { border: none; background: none; padding: 0; width: 14px; height: 14px; line-height: 12px; border-radius: 50%; color: var(--cinnabar); font-size: 12px; }
.quick-chip.editable .x:hover { background: #F3D7CF; }
.chat-input-row { display: flex; gap: 6px; }
@keyframes chatBlink {
  0%, 60%, 100% { opacity: .25; transform: translateY(0); }
  30% { opacity: 1; transform: translateY(-2px); }
}
</style>
