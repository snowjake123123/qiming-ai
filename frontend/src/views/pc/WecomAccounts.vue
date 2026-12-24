<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">客服账号</div>
        <div class="page-sub">{{ isStandalone ? '客服账号增删改、AI 自动回复配置（独立版转人工由平台坐席处理）' : '客服账号增删改、AI 自动回复配置、接待人员与会话转接' }}</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" @click="openCustomer">
          <Icon name="work" :size="14" /> 客户联系
        </button>
        <button class="btn btn-sm" :disabled="loading" @click="loadAll">
          <Icon name="renew" :size="14" /> {{ loading ? '加载中…' : '刷新' }}
        </button>
        <button class="btn btn-primary btn-sm" @click="openCreate">
          <Icon name="plus" :size="14" /> 添加客服账号
        </button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="企微模块" />

    <div v-if="ready && isStandalone" class="info-line" style="margin-bottom: 12px">
      当前为微信客服独立版：企微没有「接待人员 / 通讯录」接口，页面已自动隐藏接待人员管理；
      转人工由本平台在职员工在「微信客服会话」中认领 / 分配后直接回复。
    </div>

    <div v-if="!loaded" class="grid grid-2 kf-skeleton-grid" aria-busy="true">
      <div v-for="n in 2" :key="'kf-sk' + n" class="card kf-card kf-skeleton">
        <div class="row" style="flex-wrap: nowrap; align-items: flex-start">
          <span class="kf-sk-avatar"></span>
          <div style="flex: 1; min-width: 0">
            <span class="kf-sk-line" style="width: 45%"></span>
            <span class="kf-sk-line" style="width: 80%"></span>
          </div>
        </div>
        <span class="kf-sk-line" style="width: 92%"></span>
        <span class="kf-sk-line" style="width: 65%"></span>
      </div>
    </div>

    <div v-else-if="!ready" class="card">
      <div class="empty">
        <b>还没有配置企业微信</b>
        请先到「微信客服会话 → 渠道设置 → 对接配置」填写 CorpID 与 Secret，或用 <router-link to="/pc/wecom" class="btn-link">去配置</router-link>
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
          <span class="kf-help" tabindex="0" :title="kfHelpText" :aria-label="kfHelpText">?</span>
        </div>
        <div class="kf-status-row">
          <span class="tag" :class="kfAi(kf).aiEnabled ? 'tag-jade' : 'tag-plain'">
            {{ kfAi(kf).aiEnabled ? 'AI 回复 · 开' : 'AI 回复 · 关' }}
          </span>
          <span class="tag tag-plain">{{ aiScopeCount(kf) }} 个知识源</span>
          <span class="tag tag-plain">最近同步 {{ syncLabel(kf) }}</span>
        </div>

        <div class="kf-actions">
          <button class="btn btn-sm" @click="copyText(kf.openKfId)">复制 ID</button>
          <button class="btn btn-sm" @click="makeLink(kf)">生成客服链接</button>
          <button class="btn btn-sm" @click="openRename(kf)">改名</button>
          <button class="btn btn-sm btn-pine" @click="openAi(kf)">AI 回复配置</button>
          <button v-if="!isStandalone" class="btn btn-sm" @click="openServicers(kf)">接待人员（{{ (servicersMap[kf.openKfId] || []).length }}）</button>
          <button class="btn btn-sm btn-ghost danger" @click="removeKf(kf)">删除</button>
        </div>

        <div v-if="!isStandalone" class="servicer-box">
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
              {{ s.name }}{{ s.status === 0 ? ' · 接待中' : ' · 停止接待' }}
            </span>
          </div>
          <div v-else-if="servicerLoading[kf.openKfId]" class="small muted">接待人员加载中…</div>
          <div v-else class="small muted">还没有添加接待人员，家长消息只能由 AI 或管理员处理</div>
        </div>

        <!-- 独立版：按客服账号指定默认转人工坐席，实现多客服分流 -->
        <div v-if="isStandalone" class="servicer-box">
          <div class="row" style="margin-bottom: 5px">
            <b class="small">默认接待坐席（按客服账号分流）</b>
            <span class="kf-help" tabindex="0" :title="agentHelpText" :aria-label="agentHelpText">?</span>
          </div>
          <select class="select" :value="kfAi(kf).handoffAgentId || ''"
                  @change="saveKfHandoffAgent(kf, $event.target.value)">
            <option value="">不指定（按负责人 → 招生顾问 → 校长自动分配）</option>
            <optgroup v-if="agentGroups.sales.length" label="招生顾问（优先）">
              <option v-for="a in agentGroups.sales" :key="a.id" :value="String(a.id)">{{ a.name }}（{{ a.roleLabel }}）</option>
            </optgroup>
            <optgroup v-if="agentGroups.boss.length" label="校长">
              <option v-for="a in agentGroups.boss" :key="a.id" :value="String(a.id)">{{ a.name }}（{{ a.roleLabel }}）</option>
            </optgroup>
            <optgroup v-if="agentGroups.others.length" label="其他（老师等）">
              <option v-for="a in agentGroups.others" :key="a.id" :value="String(a.id)">{{ a.name }}（{{ a.roleLabel }}）</option>
            </optgroup>
            <option v-if="orphanAgentId(kf)" :value="orphanAgentId(kf)">
              已保存坐席 #{{ orphanAgentId(kf) }}（当前不可用，可重新选择）
            </option>
          </select>
          <div class="small muted" style="margin-top: 4px">
            留空按「线索负责人 → 在职招生顾问 → 校长」自动分配，都没有则进入待认领队列。
          </div>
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
        <div class="info-line" v-if="!isStandalone">
          联合版自动转人工只会从「接待中」且已在本系统「角色与员工」填写相同企业微信成员账号（userid）的在职员工中，按对接配置里的「最少接待中 / 轮询」策略分配；状态为「停止接待」的接待人员和未填写成员账号的员工不会被自动分配。接待人员在企业微信客户端接入 / 转接 / 结束会话会实时回写平台会话状态。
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
              <span class="tag" :class="s.status === 0 ? 'tag-jade' : 'tag-plain'">{{ s.status === 0 ? '接待中' : '停止接待' }}</span>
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
        <div class="info-line">把链接发给家长，或用微信扫码；家长进入后即可与客服对话，进入平台「微信客服会话」就能看到。</div>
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

    <Drawer :open="aiOpen" :title="'AI 自动接待 · ' + (aiKf?.name || '')" @close="requestCloseAi">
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
          <div class="ai-title">欢迎语（{{ aiKf?.name || '当前客服' }}）</div>
          <div class="small muted" style="margin-bottom: 8px">
            家长首次进入该客服会话时自动发送（48 小时内仅可发送一次）；留空则使用「渠道设置 → 对接配置」里的全局欢迎语，都为空则不发送。
          </div>
          <div class="field">
            <label>该客服的欢迎语</label>
            <textarea v-model="aiForm.aiConfig.welcomeMessage" class="textarea" rows="3"
                      placeholder="例如：您好，我是豆豆藤少儿英语的老师～孩子几岁啦？我帮您安排一次免费试听。"></textarea>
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
          <div v-if="sourcesError" class="warn-panel danger" role="alert">
            <div class="warn-head">知识源加载失败</div>
            <div class="small">{{ sourcesError }}</div>
            <button type="button" class="btn btn-sm" style="margin-top: 7px" :disabled="sourcesLoading" @click="loadSources">
              {{ sourcesLoading ? '重试中…' : '重试' }}
            </button>
          </div>
          <div v-if="sourcesLoading && !sourcesLoaded" class="small muted">知识源加载中…</div>
          <div class="source-grid">
            <label v-for="item in scopeItems" :key="item.key" class="source-card"
                   :class="{ on: aiForm.aiScope.includes(item.key), off: sourcesLoaded && !sources[item.key]?.count && item.key !== 'TRIAL' }">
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
                  :aria-disabled="shopAvailable === false && !aiForm.aiConfig.includeShop"
                  @click="toggleShopSource">
            <span class="switch-text">
              <b class="small">报名商城</b>
              <em class="small muted">
                已上架课程、适龄、课时、价格与可报班级（来自『报名商城』）；价格受「允许引用价格口径」控制。{{ sourceCountText('SHOP') }}
              </em>
            </span>
            <span class="switch" :class="{ on: aiForm.aiConfig.includeShop }" aria-hidden="true"><i></i></span>
          </button>
          <div v-if="aiForm.aiConfig.includeShop" class="field">
            <label>商城知识最多引用课程数</label>
            <input v-model.number="aiForm.aiConfig.shopTopCourses" type="number" min="1" max="12" class="input"
                   :class="{ 'input-error': fieldErrors.shopTopCourses }" :aria-invalid="!!fieldErrors.shopTopCourses" />
            <div v-if="fieldErrors.shopTopCourses" class="field-error">{{ fieldErrors.shopTopCourses }}</div>
          </div>
          <div v-if="shopUnavailableText" class="field-note warn">{{ shopUnavailableText }}</div>
        </div>

        <div class="ai-section">
          <div class="ai-title">自助报名链接</div>
          <div class="small muted" style="margin-bottom: 8px">{{ linkFrequencyText }}</div>
          <button type="button" class="switch-row" :class="{ on: aiForm.aiConfig.aiLinkEnabled }"
                  role="switch" :aria-checked="aiForm.aiConfig.aiLinkEnabled"
                  :aria-disabled="!linkPrerequisitesMet && !aiForm.aiConfig.aiLinkEnabled"
                  @click="toggleAiLink">
            <span class="switch-text">
              <b class="small">意向识别后自动发送报名链接</b>
              <em class="small muted">链接由系统生成，绑定当前校区与归属顾问；家长提交后自动进入「试听转化」与「线索」。</em>
            </span>
            <span class="switch" :class="{ on: aiForm.aiConfig.aiLinkEnabled }" aria-hidden="true"><i></i></span>
          </button>
          <div v-if="linkBlockedText" class="field-note warn">{{ linkBlockedText }}</div>
          <template v-if="aiForm.aiConfig.aiLinkEnabled">
            <div class="field-row">
              <div class="field">
                <label>链接类型</label>
                <select v-model="aiForm.aiConfig.aiLinkType" class="select">
                  <option value="TRIAL">试听预约</option>
                  <option value="SHOP">报名商城</option>
                  <option value="BOTH">两者</option>
                </select>
              </div>
              <div class="field">
                <label>有效期（天）</label>
                <input v-model.number="aiForm.aiConfig.aiLinkExpireDays" type="number" min="1" max="30" class="input"
                       :class="{ 'input-error': fieldErrors.aiLinkExpireDays }" :aria-invalid="!!fieldErrors.aiLinkExpireDays" />
                <div v-if="fieldErrors.aiLinkExpireDays" class="field-error">{{ fieldErrors.aiLinkExpireDays }}</div>
              </div>
            </div>
            <div class="field-row">
              <div class="field">
                <label>使用次数上限</label>
                <input v-model.number="aiForm.aiConfig.aiLinkMaxUses" type="number" min="1" max="5" class="input"
                       :class="{ 'input-error': fieldErrors.aiLinkMaxUses }" :aria-invalid="!!fieldErrors.aiLinkMaxUses" />
                <div v-if="fieldErrors.aiLinkMaxUses" class="field-error">{{ fieldErrors.aiLinkMaxUses }}</div>
              </div>
              <div class="field">
                <label>同会话冷却（小时）</label>
                <input v-model.number="aiForm.aiConfig.aiLinkCooldownHours" type="number" min="1" max="168" class="input"
                       :class="{ 'input-error': fieldErrors.aiLinkCooldownHours }" :aria-invalid="!!fieldErrors.aiLinkCooldownHours" />
                <div v-if="fieldErrors.aiLinkCooldownHours" class="field-error">{{ fieldErrors.aiLinkCooldownHours }}</div>
              </div>
            </div>
            <div class="field-row">
              <div class="field">
                <label>7 天上限</label>
                <input v-model.number="aiForm.aiConfig.aiLinkMaxPer7Days" type="number" min="1" max="5" class="input"
                       :class="{ 'input-error': fieldErrors.aiLinkMaxPer7Days }" :aria-invalid="!!fieldErrors.aiLinkMaxPer7Days" />
                <div v-if="fieldErrors.aiLinkMaxPer7Days" class="field-error">{{ fieldErrors.aiLinkMaxPer7Days }}</div>
              </div>
              <div class="field">
                <label>30 天上限</label>
                <input v-model.number="aiForm.aiConfig.aiLinkMaxPer30Days" type="number" min="1" max="10" class="input"
                       :class="{ 'input-error': fieldErrors.aiLinkMaxPer30Days }" :aria-invalid="!!fieldErrors.aiLinkMaxPer30Days" />
                <div v-if="fieldErrors.aiLinkMaxPer30Days" class="field-error">{{ fieldErrors.aiLinkMaxPer30Days }}</div>
              </div>
            </div>
            <div class="field-row">
              <div class="field">
                <label>机构日上限（条）</label>
                <input v-model.number="aiForm.aiConfig.aiLinkOrgDailyLimit" type="number" min="1" max="200" class="input"
                       :class="{ 'input-error': fieldErrors.aiLinkOrgDailyLimit }" :aria-invalid="!!fieldErrors.aiLinkOrgDailyLimit" />
                <div v-if="fieldErrors.aiLinkOrgDailyLimit" class="field-error">{{ fieldErrors.aiLinkOrgDailyLimit }}</div>
              </div>
              <div class="field">
                <label>意向阈值（分）</label>
                <input v-model.number="aiForm.aiConfig.aiLinkIntentScore" type="number" min="50" max="95" class="input"
                       :class="{ 'input-error': fieldErrors.aiLinkIntentScore }" :aria-invalid="!!fieldErrors.aiLinkIntentScore" />
                <div v-if="fieldErrors.aiLinkIntentScore" class="field-error">{{ fieldErrors.aiLinkIntentScore }}</div>
              </div>
            </div>
            <div class="field-row">
              <div class="field">
                <label>归属顾问策略</label>
                <select v-model="aiForm.aiConfig.aiLinkOwnerStrategy" class="select">
                  <option value="LEAD_FIRST">线索负责人优先</option>
                  <option value="PHONE_FIRST">同手机号线索优先</option>
                  <option value="KF_DEFAULT">客服默认顾问优先</option>
                  <option value="CAMPUS_PRINCIPAL">校区负责人兜底</option>
                </select>
              </div>
              <div class="field">
                <label>默认归属顾问</label>
                <select v-model="aiForm.aiConfig.aiLinkDefaultOwnerId" class="select"
                        :class="{ 'input-error': fieldErrors.aiLinkDefaultOwnerId }"
                        :aria-invalid="!!fieldErrors.aiLinkDefaultOwnerId">
                  <option value="">留空（按策略兜底，无人则进公海）</option>
                  <option v-for="m in ownerOptions" :key="m.id" :value="String(m.id)">
                    {{ m.name }} · {{ roleName(m.role) }}{{ m.campusName ? ' · ' + m.campusName : '' }}
                  </option>
                  <option v-if="orphanOwner" :value="aiForm.aiConfig.aiLinkDefaultOwnerId">
                    已保存顾问 #{{ aiForm.aiConfig.aiLinkDefaultOwnerId }}（当前成员列表不可用）
                  </option>
                </select>
                <div v-if="fieldErrors.aiLinkDefaultOwnerId" class="field-error">{{ fieldErrors.aiLinkDefaultOwnerId }}</div>
                <div v-if="ownerMembersError" class="field-note warn">
                  成员列表加载失败：{{ ownerMembersError }}
                  <button type="button" class="btn-link" :disabled="ownerMembersLoading" @click="loadOwnerMembers">
                    {{ ownerMembersLoading ? '重试中…' : '重试' }}
                  </button>
                </div>
              </div>
            </div>
            <div class="field">
              <label>发送链接前的引导文案</label>
              <input v-model="aiForm.aiConfig.aiLinkPrefix" class="input" maxlength="60"
                     placeholder="我把试听预约链接发您，选个方便的时间就行～" />
            </div>
            <div class="field-row">
              <button type="button" class="mini-toggle link-todo-toggle" :class="{ on: aiForm.aiConfig.aiLinkTodo }"
                      @click="aiForm.aiConfig.aiLinkTodo = !aiForm.aiConfig.aiLinkTodo">
                发送后建 2 小时待办
              </button>
              <button type="button" class="mini-toggle link-todo-toggle" :class="{ on: aiForm.aiConfig.aiLinkAfterSendHandoff }"
                      @click="aiForm.aiConfig.aiLinkAfterSendHandoff = !aiForm.aiConfig.aiLinkAfterSendHandoff">
                发送后追加转人工待办
              </button>
            </div>
            <div class="small muted">
              链接由系统生成，绑定当前校区与归属顾问；不会引用学员名单、成绩与联系方式。
            </div>
          </template>
        </div>

        <div class="ai-section">
          <div class="ai-title">暂未接入的知识源</div>
          <div class="small muted">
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
                   :class="{ 'input-error': fieldErrors.aiMax }" :aria-invalid="!!fieldErrors.aiMax"
                   placeholder="留空则使用全局上限" />
            <div v-if="fieldErrors.aiMax" class="field-error">{{ fieldErrors.aiMax }}</div>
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
                <div v-if="m.role === 'link'" class="chat-bubble ai link-card">
                  <div class="link-card-note">报名链接（试聊预览 · 2 小时内有效，仅可使用 1 次）</div>
                  <a v-for="link in m.links" :key="link.kind + link.url" class="link-card-item"
                     :href="link.url" target="_blank" rel="noopener">
                    <b>{{ link.title }}</b>
                    <span>{{ link.url }}</span>
                    <em v-if="link.desc">{{ link.desc }}</em>
                  </a>
                </div>
                <div v-else class="chat-bubble" :class="m.role">{{ m.text }}</div>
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

        <div v-if="previewWarnings.length" class="warn-panel" role="status">
          <div class="warn-head">配置提示（{{ previewWarnings.length }}）</div>
          <ul class="warn-list">
            <li v-for="(w, i) in previewWarnings" :key="i" :class="{ danger: w.includes('公海') }">
              <b v-if="w.includes('公海')">公海风险：</b>{{ w }}
            </li>
          </ul>
        </div>

        <div class="info-line">知识源实时读取「校区、课程、班级、知识库、学员档案」，资料修改后立即生效。</div>

        <div v-if="validationMessages.length" class="warn-panel danger" role="alert">
          <div class="warn-head">还有 {{ validationMessages.length }} 项配置需要修改</div>
          <ul class="warn-list">
            <li v-for="msg in validationMessages" :key="msg">{{ msg }}</li>
          </ul>
        </div>

        <button class="btn btn-primary btn-block" :disabled="aiSaving || hasFieldErrors" @click="saveAi">
          {{ aiSaving ? '保存中…' : (hasFieldErrors ? '请先修改配置' : '保存 AI 接待配置') }}
        </button>
      </div>
    </Drawer>

    <Drawer :open="customerOpen" title="企业微信客户联系" width="860px" @close="customerOpen = false">
      <div class="stack">
        <div class="row" style="gap: 6px; flex-wrap: wrap">
          <button class="btn btn-sm" :class="customerTab === 'config' ? 'btn-primary' : ''" @click="customerTab = 'config'">对接配置</button>
          <button class="btn btn-sm" :class="customerTab === 'contacts' ? 'btn-primary' : ''" @click="customerTab = 'contacts'; loadCustomerContacts()">客户列表</button>
          <button class="btn btn-sm" :class="customerTab === 'group' ? 'btn-primary' : ''" @click="customerTab = 'group'; loadGroupTasks()">企业群发</button>
          <span class="spacer"></span>
          <span class="tag" :class="customerConfig.configured ? 'tag-jade' : 'tag-plain'">
            {{ customerConfig.configured ? (customerConfig.enabled === 1 ? '已启用' : '未启用') : '未配置' }}
          </span>
        </div>

        <template v-if="customerTab === 'config'">
          <div class="info-line">
            客户联系用于渠道活码加员工企微好友、加好友回调入线索池、自动欢迎语和企业群发。
            <template v-if="customerConfig.providerManaged">
              当前机构为「服务商代管」模式：复用服务商 suite 配置与指令回调，不需要单独填写客户联系 Secret；请确认第三方应用已申请「客户联系 / 群发」权限且企业管理员已同意授权变更。
            </template>
            <template v-else>客户联系 Secret 与微信客服 Secret 不同，回调 URL：{{ customerConfig.callbackUrl || '保存后生成' }}
              <button class="btn-link" @click="copyText(customerConfig.callbackUrl)">复制</button>
            </template>
          </div>
          <div v-if="customerConfig.providerManaged" class="info-line">
            回调入口：{{ customerConfig.callbackUrl }}
            <button class="btn-link" @click="copyText(customerConfig.callbackUrl)">复制</button>
            <div style="margin-top: 6px">服务商授权：{{ customerConfig.providerAuthorized ? '已授权' : '未授权' }}
              <template v-if="customerConfig.providerCorpName"> · {{ customerConfig.providerCorpName }}</template>
              · 接口权限：{{ customerConfig.permissionStatus || '待检测' }} · 使用范围：{{ customerConfig.scopeStatus || '待检测' }}
            </div>
            <div v-if="customerConfig.lastError" style="margin-top: 4px; color: var(--cinnabar)">{{ customerConfig.lastError }}</div>
          </div>
          <template v-else>
            <div class="field-row">
              <div class="field"><label>企业ID（CorpID）</label><input v-model.trim="customerForm.corpId" class="input" placeholder="ww 开头企业ID" /></div>
              <div class="field"><label>客户联系 Secret</label><input v-model.trim="customerForm.contactSecret" class="input" placeholder="留空不改，已保存时显示掩码" /></div>
            </div>
            <div class="field-row">
              <div class="field"><label>回调 Token</label><input v-model.trim="customerForm.token" class="input" /></div>
              <div class="field"><label>回调 EncodingAESKey</label><input v-model.trim="customerForm.encodingAesKey" class="input" placeholder="留空不改，已保存时显示掩码" /></div>
            </div>
            <div class="field">
              <label>回调 URL（留空使用默认地址）</label>
              <input v-model.trim="customerForm.callbackUrl" class="input" :placeholder="customerConfig.defaultCallbackUrl || ''" />
            </div>
          </template>
          <div class="row" style="gap: 16px; flex-wrap: wrap">
            <label class="checkbox-item"><input type="checkbox" v-model="customerForm.enabled" /> 启用客户联系</label>
            <label class="checkbox-item"><input type="checkbox" v-model="customerForm.welcomeEnabled" /> 加好友自动欢迎语</label>
          </div>
          <div class="field">
            <label>默认欢迎语（使用平台 API 发送欢迎语时请关闭企业微信管理端欢迎语，避免冲突）</label>
            <textarea v-model="customerForm.welcomeText" class="textarea" rows="2" placeholder="您好，欢迎添加企业微信，后续由我为您服务～"></textarea>
            <div class="field-hint">
              WelcomeCode 仅在收到加好友事件后 20 秒内有效且只能调用一次；若已在企业微信管理端配置成员欢迎语，事件不会返回 WelcomeCode，本平台会自动跳过并记录状态。
            </div>
          </div>
          <div class="field">
            <label>默认欢迎语链接（可选，H5/资料链接；留空时自动使用该渠道落地页便于补全手机号）</label>
            <input v-model.trim="customerForm.welcomeLink" class="input" placeholder="https://..." />
          </div>
          <div class="row">
            <button class="btn btn-sm" :disabled="customerBusy" @click="testCustomerConfig">测试接口并刷新权限状态</button>
            <span class="spacer"></span>
            <button class="btn btn-primary btn-sm" :disabled="customerBusy" @click="saveCustomerConfig">
              {{ customerBusy ? '处理中…' : '保存客户联系配置' }}
            </button>
          </div>
        </template>

        <template v-else-if="customerTab === 'contacts'">
          <div class="row" style="gap: 8px; flex-wrap: wrap">
            <input v-model.trim="contactFilter.keyword" class="input" style="flex: 1; min-width: 160px" placeholder="搜索客户 / 线索 / 手机号" @keyup.enter="loadCustomerContacts" />
            <select v-model="contactFilter.status" class="select" style="width: 140px" @change="loadCustomerContacts">
              <option value="ACTIVE">已添加</option>
              <option value="PENDING_VERIFY">待验证</option>
              <option value="DELETED">已删除</option>
              <option value="">全部</option>
            </select>
            <button class="btn btn-sm" @click="loadCustomerContacts">查询</button>
            <button class="btn btn-sm btn-pine" :disabled="customerBusy" @click="syncCustomerContacts">从企微同步客户</button>
          </div>
          <div v-if="!customerContacts.length" class="empty" style="padding: 18px">
            暂无客户。客户扫「加企微好友」渠道码后会自动进入；也可点击「从企微同步客户」补拉历史客户。
          </div>
          <div v-else class="customer-list">
            <div v-for="c in customerContacts" :key="c.id" class="customer-row">
              <div style="min-width: 0; flex: 1">
                <b>{{ c.parentName || c.name || ('客户 ' + (c.externalUserId || '').slice(-6)) }}</b>
                <span class="tag tag-plain" style="margin-left: 6px">{{ c.status === 'ACTIVE' ? '已添加' : c.status === 'PENDING_VERIFY' ? '待验证' : '已删除' }}</span>
                <div class="small muted">
                  线索：{{ c.childName || '-' }} · {{ c.phone || '未留手机' }} · 阶段 {{ c.stage || '-' }} · 意向 {{ c.intentLevel || '-' }} · 负责人 {{ c.ownerName || '未分配' }}
                </div>
                <div class="small muted">
                  接待员工 {{ c.staffName }} · 渠道 {{ c.channelName || '-' }} · 添加于 {{ (c.addTime || c.createdAt || '').replace('T', ' ').slice(0, 16) }}
                  <template v-if="c.welcomeStatus">
                    · 欢迎语 {{ c.welcomeStatus === 'SUCCESS' ? '已发送' : c.welcomeStatus === 'FAILED' ? '失败' + (c.welcomeError ? '（' + c.welcomeError + '）' : '') : '已跳过' }}
                  </template>
                </div>
              </div>
              <button v-if="c.leadId" class="btn btn-sm" @click="copyText(String(c.leadId))">线索ID {{ c.leadId }}</button>
            </div>
          </div>
        </template>

        <template v-else>
          <div class="info-line">
            企业群发会在企业微信创建群发任务，对应员工需在企业微信客户端「群发助手」确认发送，平台不能代为静默发送；
            发送对象仅限已添加的企微客户，已成交或已删除好友的客户自动跳过。同一客户被多个员工添加时只选最近互动的唯一员工发送；
            群发额度由企业微信按客户维度配置（每天 / 每周 / 每月），平台记录不一定完整，实际是否发送成功以结果回执为准；任务的到期时间仅作为平台内部员工确认提醒 SLA。
          </div>
          <div class="field-row">
            <div class="field"><label>任务标题</label><input v-model.trim="groupForm.title" class="input" placeholder="如 暑期试听邀请" /></div>
            <div class="field"><label>链接标题</label><input v-model.trim="groupForm.linkTitle" class="input" placeholder="默认同任务标题" /></div>
          </div>
          <div class="field">
            <label>群发文本</label>
            <textarea v-model="groupForm.content" class="textarea" rows="3" placeholder="给家长的群发内容，建议引导点击 H5 查看详情"></textarea>
          </div>
          <div class="field">
            <label>H5 / 落地页链接（可选，作为链接卡片附件）</label>
            <input v-model.trim="groupForm.linkUrl" class="input" placeholder="https://..." />
          </div>
          <div class="field-row">
            <div class="field">
              <label>按渠道筛选（可选）</label>
              <select v-model="groupForm.channelId" class="select">
                <option value="">全部渠道</option>
                <option v-for="ch in customerChannels" :key="ch.id" :value="ch.id">{{ ch.name }}</option>
              </select>
            </div>
            <div class="field">
              <label>按接待员工筛选（可选）</label>
              <select v-model="groupForm.staffId" class="select">
                <option value="">全部员工</option>
                <option v-for="s in customerConfig.staffOptions || []" :key="s.id" :value="s.id">{{ s.name }}（{{ s.wecomUserId }}）</option>
              </select>
            </div>
          </div>
          <div class="row" style="gap: 8px; flex-wrap: wrap">
            <button class="btn btn-sm" :disabled="customerBusy" @click="previewGroupSend">预览人数</button>
            <span v-if="groupPreview" class="small muted">符合条件客户 {{ groupPreview.contactCount }} 位，涉及 {{ groupPreview.staffCount }} 位员工</span>
            <span class="spacer"></span>
            <button class="btn btn-primary btn-sm" :disabled="customerBusy || !groupForm.content.trim()" @click="createGroupSend">
              {{ customerBusy ? '提交中…' : '创建群发任务' }}
            </button>
          </div>

          <div class="divider"></div>
          <div class="row">
            <b class="small">群发任务</b>
            <span class="spacer"></span>
            <button class="btn btn-sm" :disabled="customerBusy" @click="loadGroupTasks">刷新</button>
            <button class="btn btn-sm" :disabled="customerBusy" @click="syncAllTasks">同步全部结果</button>
          </div>
          <div v-if="!groupTasks.length" class="empty" style="padding: 16px">暂无群发任务</div>
          <div v-for="t in groupTasks" :key="t.id" class="customer-row" style="margin-top: 8px">
            <div style="min-width: 0; flex: 1">
              <b>{{ t.title }}</b>
              <span class="tag" :class="taskTagClass(t.status)" style="margin-left: 6px">{{ taskStatusLabel(t.status) }}</span>
              <div class="small muted">
                执行员工 {{ t.senderName }} · 共 {{ t.totalCount }} · 员工{{ t.confirmedCount ? '已确认' : '待确认' }} · 已发成功 {{ t.sentCount }} · 失败 {{ t.failedCount }} · 未发送 {{ t.pendingCount }}
                · 创建 {{ (t.createdAt || '').replace('T', ' ').slice(0, 16) }}
              </div>
              <div class="small muted">{{ t.content }}</div>
            </div>
            <div class="row" style="gap: 4px; flex-wrap: wrap">
              <button class="btn btn-sm" @click="openTaskDetail(t)">详情</button>
              <button class="btn btn-sm" :disabled="customerBusy" @click="syncOneTask(t.id)">同步</button>
              <button v-if="t.status === 'WAITING_STAFF_CONFIRM' || t.status === 'PARTIAL'" class="btn btn-sm" :disabled="customerBusy" @click="remindTask(t.id)">提醒员工</button>
            </div>
          </div>
        </template>
      </div>
    </Drawer>

    <Drawer :open="taskDetailOpen" title="群发任务详情" width="720px" @close="taskDetailOpen = false">
      <div v-if="taskDetail" class="stack">
        <div class="info-line">
          任务：{{ taskDetail.title }} · 员工 {{ taskDetail.senderName }} · 状态 {{ taskStatusLabel(taskDetail.status) }} · 员工{{ taskDetail.confirmedCount ? '已确认' : '待确认' }} · 已发成功 {{ taskDetail.sentCount }} / {{ taskDetail.totalCount }}
        </div>
        <div v-for="r in taskDetail.results || []" :key="r.id" class="customer-row">
          <div style="flex: 1; min-width: 0">
            <b>{{ r.parentName || r.externalUserId }}</b>
            <div class="small muted">{{ r.childName }} · {{ r.phone || '未留手机' }} {{ r.failReason ? '· ' + r.failReason : '' }}</div>
          </div>
          <span class="tag" :class="r.sendStatus === 'SENT' ? 'tag-jade' : r.sendStatus === 'FAILED' ? 'tag-red' : 'tag-plain'">
            {{ r.sendStatus === 'SENT' ? '已发送' : r.sendStatus === 'FAILED' ? '发送失败' : '未发送' }}
          </span>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

const moduleTabs = [
  { label: '微信客服会话', to: '/pc/wecom' },
  { label: '客服账号', to: '/pc/wecom-accounts', roles: ['BOSS', 'PLATFORM_ADMIN'] }
]

const ready = ref(false)
const loaded = ref(false)
const loading = ref(false)
// 微信客服版本：STANDALONE 独立版下隐藏企微接待人员 / 通讯录管理等联合版能力
const mode = ref('WECOM')
const isStandalone = computed(() => mode.value === 'STANDALONE')
const accounts = ref([])
const servicersMap = reactive({})
const servicerLoading = reactive({})
const servicerMessages = reactive({})
const members = ref([])
const membersLoading = ref(false)
const membersRequested = ref(false)
const membersMessage = ref('')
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
// 最近一次拉取客服账号 / 消息的时间（账号记录没有单独时间时兜底展示）
const configLastSync = ref('')
// 独立版默认接待坐席候选
const agents = ref([])
const kfHelpText = 'AI 回复开关决定该客服是否自动回复家长；知识源数量为当前 AI 可参考的资料类别数；最近同步为最近一次从企业微信拉取该客服账号/消息的时间。详细的人设、知识源与转人工关键词请点「AI 回复配置」查看。'
const agentHelpText = '独立版转人工时优先分配给该坐席；留空按线索负责人 → 在职招生顾问（按对接配置里的「最少接待中 / 轮询」策略）→ 校长自动分配，都没有则进入待认领队列。'
// 下拉按策略排序并分组：招生顾问 → 校长 → 其他（老师等），避免误选老师
const agentGroups = computed(() => {
  const rank = { SALES: 0, BOSS: 1 }
  const sorted = [...agents.value].sort((a, b) =>
    (rank[a.role] ?? 2) - (rank[b.role] ?? 2) || Number(a.id) - Number(b.id))
  return {
    sales: sorted.filter((a) => a.role === 'SALES'),
    boss: sorted.filter((a) => a.role === 'BOSS'),
    others: sorted.filter((a) => a.role !== 'SALES' && a.role !== 'BOSS')
  }
})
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
const sourcesLoading = ref(false)
const sourcesLoaded = ref(false)
const sourcesError = ref('')
const previewWarnings = ref([])
const ownerMembers = ref([])
const ownerMembersLoading = ref(false)
const ownerMembersError = ref('')
const aiBaseline = ref('')
const autoOffShop = ref(false)
const autoOffLink = ref(false)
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
  welcomeMessage: '',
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
  if (sourcesError.value) return '，加载失败，暂时无法判断'
  const count = sources.value[key]?.count ?? 0
  return count > 0 ? `，当前可用 ${count} 条` : '，当前暂无可用内容'
}

const ROLE_NAMES = { BOSS: '校长', SALES: '招生顾问', TEACHER: '老师', PLATFORM_ADMIN: '平台管理员', FINANCE: '财务' }
const roleName = (role) => ROLE_NAMES[role] || role || '成员'
const toInt = (value) => {
  if (value === '' || value === null || value === undefined) return null
  const number = Number(value)
  return Number.isInteger(number) ? number : null
}
const clampNumber = (value, fallback, min, max) => {
  const number = toInt(value)
  return number === null ? fallback : Math.min(max, Math.max(min, number))
}

const shopCount = computed(() => Number(sources.value.SHOP?.count || 0))
// null 表示知识源还没加载成功：此时不做「空数据」判断，避免接口失败被当成没有课程
const shopAvailable = computed(() => (sourcesLoaded.value ? shopCount.value > 0 : null))
const shopUnavailableText = computed(() => {
  if (sourcesError.value) return ''
  if (sourcesLoading.value && !sourcesLoaded.value) return '正在加载商城课程，暂时无法判断是否可开启。'
  if (autoOffShop.value && !aiForm.aiConfig.includeShop) {
    return '已自动关闭：当前没有可报课程，请先到『报名商城』上架课程。'
  }
  if (shopAvailable.value === false) return '当前没有可报课程，开启前请先到『报名商城』上架课程。'
  return ''
})

const ownerOptions = computed(() => ownerMembers.value.filter((m) =>
  ['SALES', 'BOSS'].includes(m.role) && (!m.status || m.status === 'ACTIVE')))
const ownerIds = computed(() => new Set(ownerOptions.value.map((m) => String(m.id))))
const orphanOwner = computed(() => {
  const id = String(aiForm.aiConfig.aiLinkDefaultOwnerId || '')
  return !!id && ownerMembers.value.length > 0 && !ownerIds.value.has(id)
})

const linkPrerequisitesMet = computed(() =>
  !!aiForm.aiConfig.includeShop || aiForm.aiScope.includes('TRIAL'))
const linkBlockedText = computed(() => {
  if (linkPrerequisitesMet.value) return ''
  if (autoOffLink.value && !aiForm.aiConfig.aiLinkEnabled) {
    return '已自动关闭：需要先开启「报名商城」或勾选「试听政策」。'
  }
  return '需先开启「报名商城」或勾选「试听政策」知识源；条件不满足时不能开启，已开启的仍可直接关闭。'
})
// 文案跟着配置走：冷却不再写死 24 小时，7 天/30 天与机构日上限一起说明
const linkFrequencyText = computed(() => {
  const cooldown = clampNumber(aiForm.aiConfig.aiLinkCooldownHours, 24, 1, 168)
  const per7 = clampNumber(aiForm.aiConfig.aiLinkMaxPer7Days, 2, 1, 5)
  const per30 = clampNumber(aiForm.aiConfig.aiLinkMaxPer30Days, 3, 1, 10)
  const daily = clampNumber(aiForm.aiConfig.aiLinkOrgDailyLimit, 50, 1, 200)
  return `开启后，AI 识别到家长有试听意向时，会在文字回复后自动发一条报名链接；同一家长 ${cooldown} 小时内最多 1 次，7 天内最多 ${per7} 次、30 天内最多 ${per30} 次，全机构每天最多 ${daily} 条。`
})

const fieldErrors = computed(() => {
  const errors = {}
  const check = (key, label, min, max, active = true) => {
    if (!active) return
    const raw = aiForm.aiConfig[key]
    if (raw === '' || raw === null || raw === undefined) {
      errors[key] = `${label}需在 ${min}–${max} 之间，不能为空`
      return
    }
    const number = toInt(raw)
    if (number === null) {
      errors[key] = `${label}只能填整数`
      return
    }
    if (number < min || number > max) {
      errors[key] = `${label}需在 ${min}–${max} 之间（当前 ${number}）`
    }
  }
  check('shopTopCourses', '商城课程数', 1, 12, aiForm.aiConfig.includeShop)
  if (aiForm.aiConfig.aiLinkEnabled) {
    check('aiLinkExpireDays', '链接有效期', 1, 30)
    check('aiLinkMaxUses', '使用次数上限', 1, 5)
    check('aiLinkCooldownHours', '同会话冷却', 1, 168)
    check('aiLinkMaxPer7Days', '7 天上限', 1, 5)
    check('aiLinkMaxPer30Days', '30 天上限', 1, 10)
    check('aiLinkOrgDailyLimit', '机构日上限', 1, 200)
    check('aiLinkIntentScore', '意向阈值', 50, 95)
    if (!errors.aiLinkMaxPer7Days && !errors.aiLinkMaxPer30Days
        && toInt(aiForm.aiConfig.aiLinkMaxPer7Days) > toInt(aiForm.aiConfig.aiLinkMaxPer30Days)) {
      errors.aiLinkMaxPer7Days = `7 天上限不能大于 30 天上限（${aiForm.aiConfig.aiLinkMaxPer30Days}）`
    }
    const owner = String(aiForm.aiConfig.aiLinkDefaultOwnerId || '').trim()
    if (owner) {
      if (!/^\d+$/.test(owner)) {
        errors.aiLinkDefaultOwnerId = '请从成员列表选择归属顾问，不能填非数字内容'
      } else if (ownerMembers.value.length && !ownerIds.value.has(owner)) {
        errors.aiLinkDefaultOwnerId = '所选顾问不在当前机构成员列表中，请重新选择'
      }
    }
  }
  const max = aiForm.aiMax
  if (max !== '' && max !== null && max !== undefined) {
    const number = toInt(max)
    if (number === null) errors.aiMax = '每日回复上限只能填整数'
    else if (number < 1 || number > 200) errors.aiMax = '每日回复上限需在 1–200 之间'
  }
  return errors
})
const validationMessages = computed(() => Object.values(fieldErrors.value))
const hasFieldErrors = computed(() => Object.keys(fieldErrors.value).length > 0)

const numericConfigKeys = new Set(['maxChars', 'segments', 'shopTopCourses', 'aiLinkExpireDays',
  'aiLinkMaxUses', 'aiLinkCooldownHours', 'aiLinkMaxPer7Days', 'aiLinkMaxPer30Days',
  'aiLinkOrgDailyLimit', 'aiLinkIntentScore'])
// 脏状态快照：打开时与保存后各记一次，关闭/遮罩/返回/Esc 前统一拦截
const snapshotAi = () => {
  const config = {}
  Object.keys(aiForm.aiConfig).sort().forEach((key) => {
    const value = aiForm.aiConfig[key]
    config[key] = numericConfigKeys.has(key) ? String(value ?? '') : value
  })
  return JSON.stringify({
    enabled: aiForm.aiEnabled,
    scope: [...aiForm.aiScope].sort(),
    prompt: aiForm.aiPrompt,
    max: String(aiForm.aiMax ?? ''),
    config,
    handoff: handoffText.value,
    blocked: blockedText.value
  })
}
const aiDirty = computed(() => !!aiBaseline.value && snapshotAi() !== aiBaseline.value)

const requestCloseAi = () => {
  if (aiSaving.value) return
  if (aiDirty.value && !window.confirm('AI 接待配置还有未保存的修改，确定关闭并放弃吗？')) return
  aiOpen.value = false
}

const kfAi = (kf) => {
  const conf = kfConfigs.value[kf.openKfId] || {}
  return {
    aiEnabled: conf.aiEnabled !== 0,
    aiPrompt: conf.aiPrompt || '',
    aiMax: conf.aiMax == null ? '' : conf.aiMax,
    // 空串表示用户明确取消全部知识源，不能回落到默认勾选；只有 undefined/null 才用默认值
    aiScope: conf.aiScope == null ? defaultScopeKeys.join(',') : conf.aiScope,
    aiConfig: conf.aiConfig || {},
    handoffAgentId: conf.handoffAgentId || ''
  }
}

const aiScopeCount = (kf) => kfAi(kf).aiScope.split(',').filter(Boolean).length

const syncLabel = (kf) => {
  const value = (kfConfigs.value[kf.openKfId] || {}).lastSyncAt || configLastSync.value
  if (!value) return '尚未同步'
  const text = String(value).replace('T', ' ')
  return text.length >= 16 ? text.slice(5, 16) : text
}

const orphanAgentId = (kf) => {
  const id = String(kfAi(kf).handoffAgentId || '')
  if (!id) return ''
  return agents.value.some((a) => String(a.id) === id) ? '' : id
}

const applyAvailability = () => {
  // 数据为空时不能把开关卡在开启态：自动关闭并保留原因，用户仍可再次点开
  if (sourcesLoaded.value && shopCount.value === 0 && aiForm.aiConfig.includeShop) {
    aiForm.aiConfig.includeShop = false
    autoOffShop.value = true
  }
  if (!aiForm.aiConfig.includeShop && !aiForm.aiScope.includes('TRIAL') && aiForm.aiConfig.aiLinkEnabled) {
    aiForm.aiConfig.aiLinkEnabled = false
    autoOffLink.value = true
  }
}

const loadSources = async () => {
  if (sourcesLoading.value) return
  sourcesLoading.value = true
  sourcesError.value = ''
  try {
    sources.value = await api.wecomAiSources()
    sourcesLoaded.value = true
    const wasDirty = aiDirty.value
    applyAvailability()
    // 自动纠正不算用户修改：页面刚打开时同步基线，避免一进来就提示未保存
    if (!wasDirty) aiBaseline.value = snapshotAi()
  } catch (e) {
    // 失败 ≠ 空数据：保留未知态，给出错误与重试，不要把开关禁掉
    sources.value = {}
    sourcesLoaded.value = false
    sourcesError.value = e.message || '知识源加载失败'
    notify(sourcesError.value)
  } finally {
    sourcesLoading.value = false
  }
}

const loadOwnerMembers = async () => {
  if (ownerMembersLoading.value) return
  ownerMembersLoading.value = true
  ownerMembersError.value = ''
  try {
    ownerMembers.value = (await api.members()) || []
  } catch (e) {
    ownerMembersError.value = e.message || '成员列表加载失败'
  } finally {
    ownerMembersLoading.value = false
  }
}

const toggleShopSource = () => {
  if (!aiForm.aiConfig.includeShop && sourcesLoaded.value && shopCount.value === 0) {
    autoOffShop.value = true
    return notify('当前没有可报课程，请先到「报名商城」上架课程')
  }
  if (!aiForm.aiConfig.includeShop) autoOffShop.value = false
  aiForm.aiConfig.includeShop = !aiForm.aiConfig.includeShop
}

const toggleAiLink = () => {
  if (!aiForm.aiConfig.aiLinkEnabled && !linkPrerequisitesMet.value) {
    return notify('请先开启「报名商城」或勾选「试听政策」')
  }
  if (!aiForm.aiConfig.aiLinkEnabled) autoOffLink.value = false
  aiForm.aiConfig.aiLinkEnabled = !aiForm.aiConfig.aiLinkEnabled
}

const openAi = (kf) => {
  aiKf.value = kf
  const conf = kfAi(kf)
  aiForm.aiEnabled = conf.aiEnabled
  aiForm.aiScope = String(conf.aiScope).split(',').filter(Boolean)
  aiForm.aiPrompt = conf.aiPrompt
  aiForm.aiMax = conf.aiMax
  aiForm.aiConfig = { ...defaultAiConfig(), ...(conf.aiConfig || {}) }
  // 顾问主键统一成字符串：select 的 option value 是字符串，避免数字/字符串不匹配显示为空
  aiForm.aiConfig.aiLinkDefaultOwnerId = aiForm.aiConfig.aiLinkDefaultOwnerId == null
    ? '' : String(aiForm.aiConfig.aiLinkDefaultOwnerId)
  if (!Array.isArray(aiForm.aiConfig.quickQuestions) || !aiForm.aiConfig.quickQuestions.length) {
    aiForm.aiConfig.quickQuestions = [...defaultQuickQuestions]
  }
  handoffText.value = (aiForm.aiConfig.handoffKeywords || []).join(',')
  blockedText.value = (aiForm.aiConfig.blockedTopics || []).join(',')
  quickEditing.value = false
  quickNew.value = ''
  previewWarnings.value = []
  autoOffShop.value = false
  autoOffLink.value = false
  // 打开时先纠正历史遗留的「条件不满足但链接仍开启」，避免开关卡在 disabled+on
  if (!aiForm.aiConfig.includeShop && !aiForm.aiScope.includes('TRIAL') && aiForm.aiConfig.aiLinkEnabled) {
    aiForm.aiConfig.aiLinkEnabled = false
    autoOffLink.value = true
  }
  sourcesError.value = ''
  resetPreview()
  aiBaseline.value = snapshotAi()
  aiOpen.value = true
  loadSources()
  if (!ownerMembers.value.length && !ownerMembersError.value) loadOwnerMembers()
}

const splitList = (text) => String(text || '').split(/[,，、\s]+/).map((v) => v.trim()).filter(Boolean)

const saveAi = async () => {
  if (hasFieldErrors.value) {
    notify(`还有 ${validationMessages.value.length} 项配置需要修改`)
    document.querySelector('.drawer .field-error, .sheet .field-error')?.scrollIntoView({ block: 'center', behavior: 'smooth' })
    return
  }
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
    aiBaseline.value = snapshotAi()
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
  previewWarnings.value = []
}

const sendPreview = async () => {
  const text = previewInput.value.trim()
  if (!text || previewTyping.value) return
  previewInput.value = ''
  // 链接卡片按机构消息进入上下文，避免被后端当成家长发言再次参与意向判定
  const history = previewMessages.value.map((m) => ({
    role: m.role === 'link' ? 'ai' : m.role,
    text: m.text
  }))
  previewMessages.value.push({ role: 'parent', text })
  await scrollChat()
  previewTyping.value = true
  try {
    const result = await api.wecomAiPreview({
      openKfId: aiKf.value.openKfId,
      question: text,
      history,
      // 带上当前表单：未保存的知识源勾选、话术与链接开关也要实时生效
      aiScope: aiForm.aiScope.join(','),
      aiPrompt: aiForm.aiPrompt,
      aiConfig: {
        ...aiForm.aiConfig,
        handoffKeywords: splitList(handoffText.value),
        blockedTopics: splitList(blockedText.value)
      }
    })
    previewWarnings.value = Array.isArray(result.warnings) ? result.warnings : []
    if (previewWarnings.value.some((w) => w.includes('公海'))) {
      notify('配置提示：未设置默认归属顾问，新家长可能进入公海')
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
    // 意向命中时后端返回真实可打开的链接（试聊专用短期 token），这里按链接卡片展示
    if (Array.isArray(result.links) && result.links.length) {
      previewMessages.value.push({
        role: 'link',
        text: '报名链接',
        links: result.links
      })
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

const saveKfHandoffAgent = async (kf, value) => {
  try {
    await api.saveWecomKfAi({ openKfId: kf.openKfId, handoffAgentId: value || null })
    const conf = kfConfigs.value[kf.openKfId] || {}
    kfConfigs.value = {
      ...kfConfigs.value,
      [kf.openKfId]: { ...conf, handoffAgentId: value ? Number(value) : null }
    }
    notify(value ? '默认接待坐席已保存' : '已改为自动分配')
  } catch (e) {
    notify(e.message)
    loadAll()
  }
}

const availableMembers = computed(() => {
  const used = new Set(currentServicers.value.map((s) => s.userId))
  return members.value.filter((m) => !used.has(m.userId))
})

const qrSrc = computed(() => (linkUrl.value ? api.wecomKfLinkQr(linkUrl.value) : ''))

// ==================== 企业微信客户联系 / 群发 ====================
const customerOpen = ref(false)
const customerTab = ref('config')
const customerBusy = ref(false)
const customerConfig = ref({})
const customerForm = reactive({
  corpId: '', contactSecret: '', token: '', encodingAesKey: '', callbackUrl: '',
  enabled: false, welcomeEnabled: true, welcomeText: '', welcomeLink: ''
})
const customerContacts = ref([])
const contactFilter = reactive({ keyword: '', status: 'ACTIVE' })
const customerChannels = ref([])
const groupForm = reactive({ title: '', content: '', linkUrl: '', linkTitle: '', channelId: '', staffId: '' })
const groupPreview = ref(null)
const groupTasks = ref([])
const taskDetailOpen = ref(false)
const taskDetail = ref(null)

const loadCustomerConfig = async () => {
  const data = await api.wecomCustomerConfig()
  customerConfig.value = data || {}
  const useCustom = data.callbackUrl && data.defaultCallbackUrl && data.callbackUrl !== data.defaultCallbackUrl
    ? data.callbackUrl : ''
  Object.assign(customerForm, {
    corpId: data.corpId || '',
    contactSecret: data.contactSecret || '',
    token: data.token || '',
    encodingAesKey: data.encodingAesKey || '',
    callbackUrl: useCustom,
    enabled: data.enabled === 1,
    welcomeEnabled: data.welcomeEnabled !== 0,
    welcomeText: data.welcomeText || '',
    welcomeLink: data.welcomeLink || ''
  })
}

const loadCustomerChannels = async () => {
  try {
    customerChannels.value = (await api.marketingChannels()) || []
  } catch (e) {
    customerChannels.value = []
  }
}

const openCustomer = async () => {
  customerOpen.value = true
  customerTab.value = 'config'
  customerBusy.value = true
  try {
    await loadCustomerConfig()
    await loadCustomerChannels()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const saveCustomerConfig = async () => {
  customerBusy.value = true
  try {
    await api.saveWecomCustomerConfig({ ...customerForm })
    await loadCustomerConfig()
    notify('客户联系配置已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const testCustomerConfig = async () => {
  customerBusy.value = true
  try {
    const result = await api.testWecomCustomerConfig()
    notify(result?.message || (result?.tokenOk ? '客户联系接口连通正常' : '测试失败'))
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const loadCustomerContacts = async () => {
  customerBusy.value = true
  try {
    const params = {}
    if (contactFilter.keyword) params.keyword = contactFilter.keyword
    if (contactFilter.status) params.status = contactFilter.status
    customerContacts.value = (await api.wecomCustomerContacts(params)) || []
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const syncCustomerContacts = async () => {
  customerBusy.value = true
  try {
    const result = await api.syncWecomCustomerContacts()
    notify(`同步完成：客户 ${result.synced || 0} 位，新建线索 ${result.leadsCreated || 0} 条`)
    await loadCustomerContacts()
    await loadCustomerConfig()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const previewGroupSend = async () => {
  customerBusy.value = true
  try {
    groupPreview.value = await api.wecomCustomerGroupPreview({ ...groupForm })
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const createGroupSend = async () => {
  customerBusy.value = true
  try {
    const result = await api.createWecomCustomerGroupSend({ ...groupForm })
    notify(result?.message || '群发任务已创建')
    groupPreview.value = null
    await loadGroupTasks()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const loadGroupTasks = async () => {
  customerBusy.value = true
  try {
    groupTasks.value = (await api.wecomGroupSendTasks()) || []
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const syncOneTask = async (id) => {
  customerBusy.value = true
  try {
    taskDetail.value = await api.syncWecomGroupSendTask(id)
    notify('群发结果已同步')
    await loadGroupTasks()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const syncAllTasks = async () => {
  customerBusy.value = true
  try {
    const result = await api.syncWecomGroupSendTasks()
    notify(`已同步 ${result.synced || 0} 个任务${result.errors ? '，失败 ' + result.errors + ' 个' : ''}`)
    await loadGroupTasks()
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const remindTask = async (id) => {
  customerBusy.value = true
  try {
    const result = await api.remindWecomGroupSendTask(id)
    notify(result?.message || '已提醒执行员工')
  } catch (e) {
    notify(e.message)
  } finally {
    customerBusy.value = false
  }
}

const openTaskDetail = async (task) => {
  try {
    taskDetail.value = await api.wecomGroupSendTaskDetail(task.id)
    taskDetailOpen.value = true
  } catch (e) {
    notify(e.message)
  }
}

const taskStatusLabel = (status) => ({
  WAITING_STAFF_CONFIRM: '待员工确认发送',
  SENDING: '员工已确认，等待回执',
  PARTIAL: '部分已发送',
  SENT: '已发送',
  FAILED: '发送失败',
  EXPIRED: '已过期'
}[status] || status || '-')

const taskTagClass = (status) => ({
  WAITING_STAFF_CONFIRM: 'tag-amber',
  SENDING: 'tag-amber',
  PARTIAL: 'tag-amber',
  SENT: 'tag-jade',
  FAILED: 'tag-red',
  EXPIRED: 'tag-plain'
}[status] || 'tag-plain')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const loadAll = async () => {
  loading.value = true
  try {
    const config = await api.wecomConfig()
    ready.value = config.configured
    mode.value = config.mode || 'WECOM'
    configLastSync.value = config.lastSyncAt || ''
    const map = {}
    ;(config.kfList || []).forEach((item) => {
      map[item.openKfId] = item
    })
    kfConfigs.value = map
    if (!config.configured) return
    accounts.value = await api.wecomRemoteKf()
    if (isStandalone.value) {
      try {
        agents.value = await api.wecomAgents()
      } catch (e) {
        agents.value = []
      }
      return
    }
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
    loaded.value = true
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

const copyText = async (text) => {
  try {
    await navigator.clipboard.writeText(text)
    notify('已复制')
  } catch (e) {
    notify('复制失败，请手动选择')
  }
}

// 取消试听政策且商城关闭时，链接条件不成立：自动关闭并说明原因，不能停在 disabled+on
watch(() => [aiForm.aiConfig.includeShop, aiForm.aiScope.includes('TRIAL')], () => {
  if (!aiOpen.value) return
  if (aiForm.aiConfig.includeShop || aiForm.aiScope.includes('TRIAL')) {
    autoOffLink.value = false
    return
  }
  if (aiForm.aiConfig.aiLinkEnabled) {
    aiForm.aiConfig.aiLinkEnabled = false
    autoOffLink.value = true
    notify('已关闭报名链接：需先开启报名商城或勾选试听政策')
  }
})

const beforeUnload = (event) => {
  if (!aiOpen.value || !aiDirty.value) return
  event.preventDefault()
  event.returnValue = ''
}

onBeforeRouteLeave(() => {
  if (!aiOpen.value || !aiDirty.value) return true
  return window.confirm('AI 接待配置还有未保存的修改，确定离开吗？')
})

onMounted(() => {
  window.addEventListener('beforeunload', beforeUnload)
  clock.value = new Date().toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
  loadAll()
})

onBeforeUnmount(() => window.removeEventListener('beforeunload', beforeUnload))
</script>

<style scoped>
.customer-list { display: flex; flex-direction: column; gap: 8px; max-height: 460px; overflow-y: auto; padding-right: 2px; }
.customer-row { display: flex; align-items: flex-start; gap: 10px; padding: 10px 12px; border: 1px solid var(--line); border-radius: var(--r-sm); background: #FCFBF7; }
.customer-row b { font-size: 13.5px; color: var(--ink); }
.checkbox-item { display: flex; align-items: center; gap: 6px; font-size: 13px; }
.kf-card { display: flex; flex-direction: column; gap: 12px; }
.kf-skeleton { pointer-events: none; }
.kf-sk-avatar { width: 44px; height: 44px; flex: none; border-radius: var(--r-md, 10px); background: var(--c-surface-3); animation: kfSkPulse 1.2s ease-in-out infinite; }
.kf-sk-line { display: block; height: 11px; border-radius: 6px; background: var(--c-surface-3); margin: 7px 0; animation: kfSkPulse 1.2s ease-in-out infinite; }
@keyframes kfSkPulse { 0%, 100% { opacity: .45; } 50% { opacity: .9; } }
@media (prefers-reduced-motion: reduce) { .kf-sk-avatar, .kf-sk-line { animation: none; } }
.ellipsis { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.kf-status-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.kf-help { width: 17px; height: 17px; flex: none; display: inline-flex; align-items: center; justify-content: center; border: 1px solid var(--line-2); border-radius: 50%; background: #fff; color: var(--ink-3); font-size: 10.5px; cursor: help; user-select: none; }
.kf-help:hover, .kf-help:focus { border-color: var(--pine); color: var(--pine); outline: none; }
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
.link-card { display: flex; flex-direction: column; gap: 6px; padding: 9px 11px; border-style: dashed; }
.link-card-note { font-size: 10px; color: var(--ink-3); }
.link-card-item { display: flex; flex-direction: column; gap: 2px; padding: 7px 9px; border: 1px solid var(--line-2); border-radius: 8px; background: var(--pine-soft); text-decoration: none; }
.link-card-item b { font-size: 12px; color: var(--pine-deep); }
.link-card-item span { font-size: 10px; color: var(--pine); word-break: break-all; }
.link-card-item em { font-size: 10px; color: var(--ink-3); font-style: normal; }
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
.input-error,
.input-error:focus { border-color: var(--cinnabar) !important; }
.field-error { margin-top: 4px; color: var(--cinnabar); font-size: 11.5px; line-height: 1.45; }
.field-note { font-size: 11.5px; line-height: 1.5; }
.field-note.warn { color: #8A6410; background: #FBF5E6; border: 1px solid #EFE1BE; border-radius: 8px; padding: 7px 9px; }
.warn-panel { border: 1px solid #EFE1BE; background: #FBF7EC; border-radius: var(--r-sm); padding: 9px 11px; }
.warn-panel.danger { border-color: #E7C9BF; background: var(--cinnabar-soft); }
.warn-head { font-size: 12px; font-weight: 600; color: #8A6410; }
.warn-panel.danger .warn-head { color: var(--cinnabar); }
.warn-list { margin: 6px 0 0; padding-left: 18px; display: flex; flex-direction: column; gap: 4px; font-size: 11.5px; color: var(--ink-2); line-height: 1.5; }
.warn-list li.danger { color: var(--cinnabar); font-weight: 600; }
/* 两个链接待办开关在 390 下不能只有 28px 高 */
.link-todo-toggle { min-height: 44px; height: auto; padding: 0 14px; display: inline-flex; align-items: center; justify-content: center; }
@media (max-width: 860px) {
  .link-todo-toggle { flex: 1 1 100%; min-height: 44px; }
  .ai-section { padding: 12px; }
}
@keyframes chatBlink {
  0%, 60%, 100% { opacity: .25; transform: translateY(0); }
  30% { opacity: 1; transform: translateY(-2px); }
}
</style>
