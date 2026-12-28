<template>
  <div class="page access-page">
    <div class="page-head">
      <div>
        <div class="page-title">企业微信接入</div>
        <div class="page-sub">统一企业主体、能力凭据、回调密钥、健康巡检与配置变更；一个机构只允许一个主企微主体</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-sm" :disabled="loading" @click="load">
          <Icon name="renew" :size="14" /> {{ loading ? '加载中…' : '刷新' }}
        </button>
        <button class="btn btn-sm" :disabled="busy === 'health'" @click="healthCheck">
          <Icon name="check" :size="14" /> {{ busy === 'health' ? '巡检中…' : '立即巡检' }}
        </button>
      </div>
    </div>

    <div v-if="loading && !loaded" class="card empty">正在加载企业微信接入配置…</div>
    <template v-else>
      <div v-if="entity.disconnected" class="warn-panel danger" style="margin-bottom: 14px">
        <div class="warn-head">当前机构已解除企业微信接入</div>
        <div class="small">同步、回调和群发能力已停用，历史数据仍保留；重新完成接入后可恢复。</div>
      </div>

      <!-- 推荐：服务商一键授权（首屏显眼位置） -->
      <div class="card auth-hero" :class="{ 'auth-hero-ok': provider.providerAuthorized, 'auth-hero-warn': !provider.providerConfigured }">
        <div class="auth-hero-main">
          <div class="auth-hero-copy">
            <div class="eyebrow">推荐方式 · 最省事</div>
            <div class="auth-hero-title">
              <b>企业微信一键授权</b>
              <span v-if="provider.providerAuthorized" class="tag tag-jade">已授权</span>
              <span v-else-if="!provider.providerConfigured" class="tag tag-amber">服务商平台未配置</span>
              <span v-else-if="provider.authStatus === 'REAUTH_REQUIRED' || provider.authStatus === 'CANCELED'" class="tag tag-cinnabar">需重新授权</span>
              <span v-else class="tag tag-amber">未授权</span>
              <span v-if="provider.currentMode === 'PROVIDER'" class="tag tag-plain">当前：服务商代管</span>
              <span v-else class="tag tag-plain">当前：自营凭据</span>
            </div>
            <div class="small muted auth-hero-desc">
              由平台服务商代为接入：企业微信管理员扫码同意授权后，通讯录、客户联系、微信客服与回调自动打通，无需手工填写 Secret 和回调密钥。
            </div>
            <div v-if="provider.providerAuthorized" class="auth-hero-meta small">
              <span>授权企业：<b>{{ provider.authorizedCorpName || entity.providerCorpName || '—' }}</b></span>
              <span>CorpID：<span class="mono">{{ provider.authorizedCorpId || entity.corpId }}</span></span>
              <span>授权时间：{{ formatTime(provider.authorizedAt) || '—' }}</span>
              <span>企业 Token：<b :class="provider.tokenValid ? 'ok-text' : 'warn-text'">{{ provider.tokenValid ? '有效' : '已过期/待刷新' }}</b></span>
              <span v-if="provider.enterpriseSidePending" class="tag tag-amber">企业侧权限待确认</span>
            </div>
            <div v-else-if="!provider.providerConfigured" class="small auth-hero-hint">
              服务商平台尚未完成配置，请联系平台管理员在「平台管理」配置服务商 Suite 参数后再使用一键授权。
            </div>
            <div v-else-if="!provider.suiteTicketReady" class="small auth-hero-hint">
              服务商 Suite Ticket 尚未就绪，请稍候或联系平台管理员检查服务商回调。
            </div>
            <div v-if="provider.lastError" class="cap-error" style="margin-top: 8px">{{ provider.lastError }}</div>
            <div v-if="!provider.providerAuthorized && (providerAuthError || provider.lastAuthFailure)" class="cap-error" style="margin-top: 8px">
              {{ providerAuthError || provider.lastAuthFailure }}
              <span v-if="provider.lastAuthFailureAt && !providerAuthError" class="muted">（{{ formatTime(provider.lastAuthFailureAt) }}）</span>
            </div>
          </div>
          <div class="auth-hero-actions">
            <button v-if="provider.providerConfigured" class="btn btn-primary auth-hero-btn" :disabled="busy === 'providerLink' || providerPolling" @click="generateProviderAuthLink">
              <Icon name="scan" :size="16" />
              {{ provider.providerAuthorized ? '重新授权' : (busy === 'providerLink' ? '生成中…' : '一键授权（扫码）') }}
            </button>
            <button v-if="provider.providerAuthorized" class="btn btn-sm" :disabled="busy === 'providerRefresh'" @click="refreshProviderAuth">
              {{ busy === 'providerRefresh' ? '检测中…' : '重新检测权限' }}
            </button>
            <button v-if="provider.providerAuthorized && provider.currentMode !== 'PROVIDER'" class="btn btn-sm" :disabled="busy === 'providerSwitch'" @click="switchToProvider">
              {{ busy === 'providerSwitch' ? '切换中…' : '切换为服务商代管' }}
            </button>
            <button v-if="provider.currentMode === 'PROVIDER'" class="btn btn-sm btn-ghost" @click="switchToSelf">
              切回自营模式
            </button>
            <button v-if="provider.enterpriseSidePending" class="btn btn-sm" @click="enterpriseSideDone">
              我已完成企业侧处理
            </button>
            <div class="small muted" style="text-align: right">一键授权后自动生效并刷新各能力状态</div>
          </div>
        </div>
        <div v-if="providerAuthLink" class="auth-qr-box">
          <img :src="providerAuthQr" alt="企业微信授权二维码" class="auth-qr-img" />
          <div class="auth-qr-side">
            <b>请企业微信管理员扫码授权</b>
            <div class="small muted">链接 20 分钟内有效；授权完成后页面会自动刷新能力状态与授权范围。</div>
            <div class="small mono provider-link-text">{{ providerAuthLink }}</div>
            <div class="row" style="gap: 6px; flex-wrap: wrap">
              <button class="btn btn-sm" @click="copy(providerAuthLink)">复制链接</button>
              <a class="btn btn-sm btn-primary" :href="providerAuthLink" target="_blank" rel="noopener">打开授权页</a>
              <button class="btn btn-sm btn-ghost" @click="closeProviderAuth">关闭</button>
            </div>
            <div v-if="providerPolling" class="small auth-polling">正在等待企业完成授权…</div>
          </div>
        </div>
      </div>

      <!-- 企业主体 + 配置问题 -->
      <div class="access-top-grid">
        <div class="card entity-card">
          <div class="row" style="align-items: flex-start; flex-wrap: wrap">
            <div style="min-width: 0; flex: 1">
              <div class="eyebrow">企业主体</div>
              <div class="row" style="gap: 8px; flex-wrap: wrap; margin-top: 4px">
                <b class="entity-name">{{ entity.corpName || entity.providerCorpName || '未命名企业' }}</b>
                <span class="tag" :class="entityTagClass">{{ entityStatusLabel }}</span>
                <span v-if="entity.providerManaged" class="tag tag-plain">服务商代管</span>
                <span v-else class="tag tag-plain">{{ entity.mode === 'STANDALONE' ? '独立版' : '联合版' }}</span>
              </div>
              <div class="mono small muted" style="margin-top: 5px">
                CorpID：{{ entity.corpId || '未配置' }}
                <button v-if="entity.corpId" class="btn-link" @click="copy(entity.corpId)">复制</button>
              </div>
              <div v-if="entity.providerManaged" class="small muted" style="margin-top: 4px">
                授权企业：{{ entity.providerCorpName || '—' }} · {{ entity.providerAuthorized ? '已授权' : '未授权' }}
              </div>
              <div class="small muted" style="margin-top: 4px">
                最近巡检：{{ formatTime(entity.lastCheckAt) || '尚未巡检' }} · 配置版本 v{{ entity.version || 1 }}
              </div>
            </div>
            <div class="row entity-actions" style="gap: 6px; flex-wrap: wrap">
              <button v-if="!entity.providerManaged && entity.corpId" class="btn btn-sm" @click="openEntityName">修改名称</button>
              <button v-if="entity.providerManaged" class="btn btn-sm" :disabled="busy === 'providerLink'" @click="generateProviderAuthLink">
                {{ busy === 'providerLink' ? '生成中…' : '重新授权' }}
              </button>
              <button v-if="!entity.providerManaged" class="btn btn-sm" @click="openSubjectDialog">更换企业主体</button>
              <button v-if="permissions.canHighRisk && !entity.disconnected" class="btn btn-sm btn-ghost danger" @click="askDisconnect">解除接入</button>
              <button v-if="permissions.canHighRisk && entity.corpId && entity.disconnected" class="btn btn-sm btn-ghost" @click="askReleaseCorp">释放 CorpID</button>
            </div>
          </div>
          <div v-if="!entity.corpId" class="setup-inline">
            <div class="field">
              <label>企业ID（CorpID）</label>
              <input v-model.trim="entityForm.corpId" class="input" placeholder="ww 开头企业ID" />
            </div>
            <div class="field">
              <label>企业名称（仅展示）</label>
              <input v-model.trim="entityForm.corpName" class="input" placeholder="如 豆豆藤少儿英语" />
            </div>
            <button class="btn btn-primary btn-sm" :disabled="busy === 'entity'" @click="saveEntity">保存企业主体</button>
          </div>
        </div>

        <div class="card issues-card">
          <div class="row" style="margin-bottom: 8px">
            <b>配置问题清单</b>
            <span class="spacer"></span>
            <span class="tag" :class="issues.length ? 'tag-amber' : 'tag-jade'">{{ issues.length ? issues.length + ' 项待处理' : '全部正常' }}</span>
          </div>
          <div v-if="!issues.length" class="empty" style="padding: 18px 0">
            <b>当前配置状态良好</b>
            各能力接口、使用范围与回调均未发现异常
          </div>
          <div v-else class="issue-list">
            <div v-for="issue in issues" :key="issue.code" class="issue-row" :class="'issue-' + issue.level.toLowerCase()">
              <div class="issue-title">
                <span class="tag" :class="issueLevelTag(issue.level)">{{ issueLevelLabel(issue.level) }}</span>
                <b>{{ issue.title }}</b>
              </div>
              <div class="small muted">影响：{{ issue.impact }}</div>
              <div class="small">处理：{{ issue.fix }}</div>
            </div>
          </div>
        </div>
      </div>

      <!-- 接入向导 -->
      <div v-if="data.needsWizard" class="card wizard-card">
        <div class="row" style="margin-bottom: 8px">
          <b>接入向导</b>
          <span class="tag tag-amber">还有能力未就绪</span>
        </div>
        <div class="wizard-steps">
          <div class="wizard-step" :class="{ done: entity.configured }">
            <i>1</i>
            <div>
              <b>接入企业主体</b>
              <div class="small muted">服务商模式使用扫码授权（推荐）；自营模式在左侧填写 CorpID 并保存</div>
            </div>
          </div>
          <div class="wizard-step" :class="{ done: capabilities.some(c => c.status === 'OK') }">
            <i>2</i>
            <div>
              <b>配置能力凭据</b>
              <div class="small muted">按能力填写 Secret 并预检；通讯录与客户联系可共用同一个自建应用 Secret</div>
            </div>
          </div>
          <div class="wizard-step" :class="{ done: capabilities.some(c => c.status === 'OK') }">
            <i>3</i>
            <div>
              <b>逐项测试</b>
              <div class="small muted">通讯录、客户联系、微信客服各自测试，至少一项正常即可开始使用</div>
            </div>
          </div>
          <div class="wizard-step" :class="{ done: allOk }">
            <i>4</i>
            <div>
              <b>完成接入</b>
              <div class="small muted">点击「立即巡检」确认整体状态</div>
            </div>
          </div>
        </div>
      </div>

      <!-- 能力配置 -->
      <div class="grid grid-3 capability-grid" style="margin-top: 16px">
        <div v-for="cap in capabilities" :key="cap.capability" class="card cap-card">
          <div class="row" style="align-items: flex-start">
            <div style="min-width: 0">
              <b class="cap-title">{{ cap.label }}</b>
              <div class="small muted" style="margin-top: 3px">{{ cap.description }}</div>
            </div>
            <span class="spacer"></span>
            <span class="tag" :class="statusTagClass(cap.status)">{{ cap.statusLabel }}</span>
          </div>
          <div class="cap-meta">
            <span>最近检测：{{ formatTime(cap.lastCheckAt) || '未检测' }}</span>
            <span v-if="cap.lastSyncAt">最近同步：{{ formatTime(cap.lastSyncAt) }}</span>
          </div>
          <div v-if="cap.lastError" class="cap-error">{{ cap.lastError }}</div>
          <div v-else-if="cap.lastMessage" class="cap-ok-note">{{ cap.lastMessage }}</div>

          <div class="cap-form">
            <template v-if="cap.capability === 'ADDRESS_BOOK'">
              <div v-if="cap.providerManaged" class="small muted">服务商代管：使用授权企业凭据读取通讯录</div>
              <div v-else class="field">
                <label>企业应用 Secret（具备通讯录权限）</label>
                <input v-model.trim="forms.ADDRESS_BOOK.secret" class="input" type="password" autocomplete="new-password"
                       :placeholder="cap.appSecretMasked ? '已配置：' + cap.appSecretMasked + '（留空不修改）' : '填写应用 Secret'" />
              </div>
            </template>

            <template v-else-if="cap.capability === 'CUSTOMER_CONTACT'">
              <div v-if="cap.providerManaged" class="small muted">服务商代管：使用服务商授权与 suite 回调</div>
              <template v-else>
                <label class="checkbox-item cap-check">
                  <input type="checkbox" v-model="forms.CUSTOMER_CONTACT.useAddressBookSecret" />
                  与通讯录使用同一个自建应用 Secret（实时共用）
                </label>
                <div v-if="forms.CUSTOMER_CONTACT.useAddressBookSecret" class="small muted">
                  当前客户联系将复用通讯录应用 Secret{{ capabilities.find(c => c.capability === 'ADDRESS_BOOK')?.appSecretMasked ? '（' + capabilities.find(c => c.capability === 'ADDRESS_BOOK').appSecretMasked + '）' : '，请先配置通讯录 Secret' }}
                </div>
                <div v-else class="field">
                  <label>客户联系 Secret</label>
                  <input v-model.trim="forms.CUSTOMER_CONTACT.contactSecret" class="input" type="password" autocomplete="new-password"
                         :placeholder="cap.contactSecretMasked ? '已配置：' + cap.contactSecretMasked + '（留空不修改）' : '填写客户联系 Secret'" />
                </div>
              </template>
            </template>

            <template v-else>
              <div v-if="cap.providerManaged" class="small muted">服务商代管：使用服务商授权读取客服账号</div>
              <template v-else>
                <div class="field">
                  <label>微信客服 Secret</label>
                  <input v-model.trim="forms.WECOM_KF.secret" class="input" type="password" autocomplete="new-password"
                         :placeholder="cap.kfSecretMasked ? '已配置：' + cap.kfSecretMasked + '（留空不修改）' : '填写微信客服 Secret'" />
                </div>
                <div class="field">
                  <label>默认客服账号 open_kf_id</label>
                  <input v-model.trim="forms.WECOM_KF.openKfId" class="input" placeholder="如 wkxxxx" />
                </div>
              </template>
            </template>
          </div>

          <div v-if="preflightResults[cap.capability]" class="preflight-box" :class="preflightResults[cap.capability].ok ? 'ok' : 'fail'">
            <b>{{ preflightResults[cap.capability].ok ? '预检通过' : '预检未通过' }}</b>
            {{ preflightResults[cap.capability].message }}
          </div>

          <div class="row cap-actions" style="flex-wrap: wrap">
            <button v-if="!cap.providerManaged" class="btn btn-sm" :disabled="busy === 'pre:' + cap.capability" @click="preflight(cap)">
              {{ busy === 'pre:' + cap.capability ? '预检中…' : '预检' }}
            </button>
            <button v-if="!cap.providerManaged" class="btn btn-sm btn-primary" :disabled="busy === 'save:' + cap.capability" @click="saveCapability(cap)">
              {{ busy === 'save:' + cap.capability ? '保存中…' : '保存' }}
            </button>
            <button class="btn btn-sm" :disabled="busy === 'test:' + cap.capability" @click="testCapability(cap)">
              {{ busy === 'test:' + cap.capability ? '测试中…' : '测试连接' }}
            </button>
            <button class="btn btn-sm" :disabled="busy === 'toggle:' + cap.capability" @click="toggleCapability(cap)">
              {{ cap.enabled ? '停用' : '启用' }}
            </button>
          </div>
          <div class="row cap-sync-row" style="flex-wrap: wrap; gap: 6px">
            <button class="btn btn-sm btn-pine" :disabled="!cap.enabled || cap.status !== 'OK' || busy === 'sync:' + cap.capability" @click="runSync(cap)">
              {{ busy === 'sync:' + cap.capability ? '同步中…' : syncLabel(cap.capability) }}
            </button>
            <router-link v-if="cap.capability === 'ADDRESS_BOOK'" to="/pc/staff" class="btn-link small">成员绑定详情</router-link>
            <span v-if="!cap.enabled || cap.status !== 'OK'" class="small muted">配置正常并启用后才可同步</span>
          </div>
        </div>
      </div>

      <!-- 服务商能力授权矩阵 -->
      <div class="card matrix-card" style="margin-top: 16px">
        <div class="row" style="margin-bottom: 10px; flex-wrap: wrap">
          <b>服务商能力授权矩阵</b>
          <span class="small muted">按当前授权范围实时计算每个能力是否已被授权覆盖；授权变更后自动重算</span>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="busy === 'providerRefresh'" @click="refreshProviderAuth">
            {{ busy === 'providerRefresh' ? '检测中…' : '重新检测权限' }}
          </button>
        </div>
        <div class="matrix-grid">
          <div v-for="row in providerCapabilities" :key="row.capability" class="matrix-item" :class="{ covered: row.covered }">
            <div class="row" style="gap: 6px; flex-wrap: wrap">
              <b>{{ row.label }}</b>
              <span class="spacer"></span>
              <span class="tag" :class="matrixTagClass(row.status)">{{ row.statusLabel }}</span>
            </div>
            <div class="small muted" style="margin-top: 4px">所需授权：{{ row.requiredScope }}</div>
            <div class="small muted">用途：{{ row.purpose }}</div>
            <div v-if="row.fixHint" class="small matrix-fix">{{ row.fixHint }}</div>
            <div class="small muted" style="margin-top: 4px">最近检测：{{ formatTime(row.lastCheckAt) || '未检测' }}</div>
          </div>
        </div>
      </div>

      <!-- 组织与成员（部门 / 岗位 / 离职继承联动） -->
      <div class="card org-card" style="margin-top: 16px">
        <div class="row" style="margin-bottom: 10px; flex-wrap: wrap">
          <b>组织与成员</b>
          <span class="small muted">部门、岗位、离职继承与接入中心状态、审计和同步历史已打通</span>
          <span class="spacer"></span>
          <router-link to="/pc/departments" class="btn btn-sm">部门与组织同步</router-link>
          <router-link to="/pc/staff" class="btn btn-sm">员工与离职继承</router-link>
        </div>
        <div class="org-stats">
          <div class="org-stat">
            <span class="small muted">企微部门</span>
            <b>{{ organization.departmentCount ?? 0 }}</b>
            <span class="small muted">已映射校区 {{ organization.mappedDepartmentCount ?? 0 }}</span>
          </div>
          <div class="org-stat">
            <span class="small muted">已绑定员工</span>
            <b>{{ organization.staffBoundCount ?? 0 }}</b>
            <span class="small muted">仅统计在职员工</span>
          </div>
          <div class="org-stat">
            <span class="small muted">自动同步策略</span>
            <div class="org-flags">
              <span class="tag" :class="organization.autoCreateDepartment ? 'tag-jade' : 'tag-plain'">自动建部门</span>
              <span class="tag" :class="organization.autoCreateStaff ? 'tag-jade' : 'tag-plain'">自动建员工</span>
              <span class="tag" :class="organization.autoSyncPosition ? 'tag-jade' : 'tag-plain'">同步岗位</span>
              <span class="tag" :class="organization.autoDisableOnLeave ? 'tag-jade' : 'tag-plain'">离职停用</span>
            </div>
          </div>
          <div class="org-stat">
            <span class="small muted">最近组织同步</span>
            <b class="small">{{ formatTime(organization.lastSyncAt) || '尚未同步' }}</b>
            <span class="small muted">{{ organization.lastSyncSummary || '暂无同步记录' }}</span>
          </div>
        </div>
        <div v-if="organization.recentInherits?.length" class="org-inherits">
          <div class="small muted" style="margin-bottom: 4px">最近客户继承批次</div>
          <div v-for="b in organization.recentInherits" :key="b.id" class="inherit-row small">
            <span class="tag tag-plain">{{ b.inheritTypeLabel }}</span>
            <span>{{ b.handoverName || '—' }} → {{ b.takeoverName || '—' }}</span>
            <span class="muted">客户 {{ b.customerSuccess || 0 }}/{{ b.customerTotal || 0 }} 成功 · 待确认 {{ b.customerWaiting || 0 }} · 客户群 {{ b.groupTotal || 0 }}</span>
            <span class="spacer"></span>
            <span class="muted">{{ formatTime(b.createdAt) }}</span>
          </div>
        </div>
        <div v-else class="small muted" style="margin-top: 8px">暂无客户继承批次；离职员工可在「员工与离职继承」中发起客户继承。</div>
      </div>

      <!-- 回调配置 -->
      <div class="card" style="margin-top: 16px">
        <div class="row" style="margin-bottom: 10px">
          <b>回调配置</b>
          <span class="small muted">自营机构可生成候选密钥，填入企微后台并验证后再激活；服务商模式由 suite 统一配置只读</span>
        </div>
        <div class="grid grid-2">
          <div v-for="cb in callbacks" :key="cb.capability" class="callback-card">
            <div class="row" style="align-items: flex-start">
              <div>
                <b>{{ cb.label }}</b>
                <div class="small muted">{{ cb.scope === 'SUITE' ? '服务商 suite 级回调' : '机构级回调' }}</div>
              </div>
              <span class="spacer"></span>
              <span class="tag" :class="statusTagClass(cb.status)">{{ cb.statusLabel }}</span>
            </div>
            <div class="callback-row">
              <span class="small muted">回调 URL</span>
              <div class="row" style="gap: 6px; flex-wrap: wrap">
                <span class="mono small callback-url">{{ cb.callbackUrl }}</span>
                <button class="btn-link" @click="copy(cb.callbackUrl)">复制</button>
              </div>
            </div>
            <div v-if="cb.canEdit" class="callback-row">
              <span class="small muted">自定义回调 URL</span>
              <div class="row" style="gap: 6px; flex-wrap: wrap">
                <input v-model.trim="callbackUrls[cb.capability]" class="input" style="max-width: 360px" placeholder="留空使用默认地址" />
                <button class="btn btn-sm" :disabled="busy === 'cburl:' + cb.capability" @click="saveCallbackUrl(cb)">保存地址</button>
              </div>
            </div>
            <div class="small muted" style="margin-top: 6px">{{ cb.note }}</div>
            <div class="callback-row">
              <span class="small muted">当前密钥</span>
              <div class="small">
                Token：<span class="mono">{{ cb.token || '未配置' }}</span>
                <button v-if="cb.token" class="btn-link" @click="copy(cb.token)">复制</button>
                · EncodingAESKey：<span class="mono">{{ cb.encodingAesKeyMasked || '未配置' }}</span>
              </div>
            </div>
            <div v-if="cb.hasPending" class="pending-key-box" :class="{ verified: cb.pendingVerified }">
              <b v-if="cb.pendingVerified">候选密钥已通过企微验证，可安全激活（激活后旧密钥立即失效）</b>
              <b v-else>候选密钥等待企微验证（将新密钥填入企微后台后，需企微回调到达并验签通过才可激活，旧密钥在此之前仍有效）</b>
              <div class="small">Token：<span class="mono">{{ pendingKeys[cb.capability]?.token || cb.pendingToken }}</span>
                <button class="btn-link" @click="copy(pendingKeys[cb.capability]?.token || cb.pendingToken)">复制</button>
              </div>
              <div class="small">EncodingAESKey：<span class="mono">{{ pendingKeys[cb.capability]?.aesKey || cb.pendingAesKey }}</span>
                <button class="btn-link" @click="copy(pendingKeys[cb.capability]?.aesKey || cb.pendingAesKey)">复制</button>
              </div>
              <div class="small" :class="cb.pendingVerified ? 'ok-text' : 'warn-text'">
                验证状态：{{ cb.pendingVerified ? '已通过企微验证请求' : '尚未收到企微验证请求' }}
              </div>
              <div class="row" style="gap: 6px; margin-top: 6px; flex-wrap: wrap">
                <button v-if="cb.canEdit" class="btn btn-sm btn-primary" :disabled="!cb.canActivate || busy === 'activate:' + cb.capability" @click="activateCallback(cb)">
                  {{ busy === 'activate:' + cb.capability ? '激活中…' : (cb.canActivate ? '激活新密钥' : '等待企微验证后激活') }}
                </button>
                <button class="btn btn-sm" :disabled="loading" @click="load">刷新验证状态</button>
              </div>
            </div>
            <div class="row" style="gap: 6px; flex-wrap: wrap; margin-top: 8px">
              <span class="small muted">最近回调：{{ formatTime(cb.lastEventAt) || '暂无事件' }}</span>
              <span class="spacer"></span>
              <button class="btn btn-sm" :disabled="busy === 'cbtest:' + cb.capability" @click="testCallback(cb)">测试回调</button>
              <button v-if="cb.canEdit" class="btn btn-sm" :disabled="busy === 'gen:' + cb.capability" @click="generateCallbackKey(cb)">
                {{ cb.hasPending ? '重新生成候选密钥' : '生成候选密钥' }}
              </button>
            </div>
          </div>
        </div>
      </div>

      <!-- 巡检 / 同步历史 / 变更记录 -->
      <div class="grid grid-2" style="margin-top: 16px">
        <div class="card">
          <div class="row" style="margin-bottom: 8px">
            <b>同步历史</b>
            <span class="spacer"></span>
            <span class="small muted">覆盖手动 / 定时 / 组织同步 / 客户继承</span>
          </div>
          <div v-if="!syncLogs.length" class="empty" style="padding: 16px">暂无同步记录</div>
          <div v-else class="log-list">
            <div v-for="log in syncLogs" :key="log.id" class="log-row">
              <div class="row" style="gap: 6px; flex-wrap: wrap">
                <span class="tag tag-plain">{{ log.syncTypeLabel }}</span>
                <span class="tag" :class="log.status === 'SUCCESS' ? 'tag-jade' : log.status === 'PARTIAL' ? 'tag-amber' : 'tag-cinnabar'">
                  {{ log.status === 'SUCCESS' ? '成功' : log.status === 'PARTIAL' ? '部分成功' : '失败' }}
                </span>
                <span class="small muted">{{ formatTime(log.startedAt) }}</span>
              </div>
              <div class="small" style="margin-top: 3px">
                成功 {{ log.successCount || 0 }} · 失败 {{ log.failCount || 0 }}
                <template v-if="log.errorText"> · {{ log.errorText }}</template>
              </div>
            </div>
          </div>
        </div>

        <div class="card">
          <div class="row" style="margin-bottom: 8px">
            <b>配置审计</b>
            <span class="spacer"></span>
            <span class="small muted">最近 50 条</span>
          </div>
          <div v-if="!audits.length" class="empty" style="padding: 16px">暂无配置审计记录</div>
          <div v-else class="log-list">
            <div v-for="a in audits" :key="a.id" class="log-row">
              <div class="row" style="gap: 6px; flex-wrap: wrap">
                <span class="tag tag-plain">{{ a.actionLabel }}</span>
                <span class="small muted">{{ formatTime(a.createdAt) }} · {{ a.actorName || '系统' }}</span>
              </div>
              <div class="small" style="margin-top: 3px">{{ a.detail }}<template v-if="a.reason">（原因：{{ a.reason }}）</template></div>
            </div>
          </div>
        </div>
      </div>

      <div class="card" style="margin-top: 16px">
        <div class="row" style="margin-bottom: 8px">
          <b>配置快照与回滚</b>
          <span class="small muted">回滚只恢复配置（CorpID / Secret / 回调），不恢复企微侧已失效数据</span>
        </div>
        <div v-if="!snapshots.length" class="empty" style="padding: 16px">暂无配置快照</div>
        <div v-else class="log-list">
          <div v-for="s in snapshots" :key="s.id" class="log-row snapshot-row">
            <div>
              <div class="row" style="gap: 6px; flex-wrap: wrap">
                <span class="tag tag-plain">#{{ s.id }} {{ s.actionLabel }}</span>
                <span class="small muted">{{ formatTime(s.createdAt) }} · {{ s.actorName || '系统' }}</span>
              </div>
              <div class="small muted" style="margin-top: 3px">原因：{{ s.reason || '—' }}</div>
            </div>
            <button v-if="permissions.canHighRisk" class="btn btn-sm" @click="askRollback(s)">回滚配置</button>
          </div>
        </div>
      </div>
    </template>

    <!-- 通用高风险确认框 -->
    <div v-if="risk.open" class="access-modal-mask" @click.self="risk.open = false">
      <div class="access-modal">
        <div class="row" style="margin-bottom: 8px">
          <b>{{ risk.title }}</b>
          <span class="spacer"></span>
          <button class="btn-link" @click="risk.open = false">关闭</button>
        </div>
        <div class="small muted" style="margin-bottom: 8px">{{ risk.description }}</div>
        <div class="field">
          <label>操作原因（必填）</label>
          <textarea v-model.trim="risk.reason" class="textarea" rows="3" placeholder="请填写操作原因，用于审计记录"></textarea>
        </div>
        <div class="row" style="justify-content: flex-end; gap: 8px; margin-top: 12px">
          <button class="btn btn-sm" @click="risk.open = false">取消</button>
          <button class="btn btn-sm btn-primary" :disabled="risk.loading" @click="confirmRisk">
            {{ risk.loading ? '处理中…' : risk.confirmText }}
          </button>
        </div>
      </div>
    </div>

    <!-- 修改企业名称 -->
    <div v-if="entityNameDialog" class="access-modal-mask" @click.self="entityNameDialog = false">
      <div class="access-modal" style="max-width: 440px">
        <div class="row" style="margin-bottom: 8px">
          <b>修改企业名称</b>
          <span class="spacer"></span>
          <button class="btn-link" @click="entityNameDialog = false">关闭</button>
        </div>
        <div class="field">
          <label>企业名称（仅展示）</label>
          <input v-model.trim="entityForm.corpName" class="input" placeholder="如 豆豆藤少儿英语" />
        </div>
        <div class="row" style="justify-content: flex-end; gap: 8px; margin-top: 12px">
          <button class="btn btn-sm" @click="entityNameDialog = false">取消</button>
          <button class="btn btn-sm btn-primary" :disabled="busy === 'entity'" @click="saveEntity(true)">保存</button>
        </div>
      </div>
    </div>

    <!-- 更换企业主体 -->
    <div v-if="subject.open" class="access-modal-mask" @click.self="subject.open = false">
      <div class="access-modal" style="max-width: 760px">
        <div class="row" style="margin-bottom: 8px">
          <b>更换企业主体 / 重新接入</b>
          <span class="spacer"></span>
          <button class="btn-link" @click="subject.open = false">关闭</button>
        </div>
        <div class="warn-panel" style="margin-bottom: 10px">
          <div class="warn-head">更换主体前请先填写新主体凭据并预检</div>
          <div class="small">不使用旧 Secret 去测试新 CorpID；旧主体的员工绑定、客户关系和群发任务可能失效，旧客户关系会归档为历史主体，不再进入群发预览。</div>
        </div>
        <div class="field-row">
          <div class="field"><label>新企业ID（CorpID）</label><input v-model.trim="subject.form.corpId" class="input" placeholder="ww 开头" /></div>
          <div class="field"><label>新主体通讯录应用 Secret</label><input v-model.trim="subject.form.appSecret" class="input" type="password" autocomplete="new-password" placeholder="具备通讯录权限" /></div>
        </div>
        <label class="checkbox-item" style="margin: 6px 0">
          <input type="checkbox" v-model="subject.form.useAddressBookSecret" /> 客户联系与通讯录共用同一个自建应用 Secret
        </label>
        <div class="field-row">
          <div class="field" v-if="!subject.form.useAddressBookSecret">
            <label>新主体客户联系 Secret</label>
            <input v-model.trim="subject.form.contactSecret" class="input" type="password" autocomplete="new-password" placeholder="客户联系 Secret" />
          </div>
          <div class="field"><label>新主体微信客服 Secret</label><input v-model.trim="subject.form.kfSecret" class="input" type="password" autocomplete="new-password" placeholder="微信客服 Secret" /></div>
          <div class="field"><label>默认客服账号（可选）</label><input v-model.trim="subject.form.openKfId" class="input" placeholder="open_kf_id" /></div>
        </div>
        <div class="field">
          <label>变更原因（必填）</label>
          <input v-model.trim="subject.form.reason" class="input" placeholder="如 更换为企业正式企微主体" />
        </div>
        <div class="row" style="gap: 8px; flex-wrap: wrap; margin-top: 8px">
          <button class="btn btn-sm" :disabled="subject.loading" @click="precheckSubject">{{ subject.loading ? '预检中…' : '预检新凭据' }}</button>
          <button class="btn btn-sm btn-primary" :disabled="subject.loading || !subject.precheck" @click="applySubject">确认更换主体</button>
          <label v-if="permissions.canHighRisk && subject.precheck && !subject.precheck.anyOk" class="checkbox-item">
            <input type="checkbox" v-model="subject.force" /> 全部凭据预检失败，平台管理员强制切换
          </label>
        </div>
        <div v-if="subject.precheck" class="subject-precheck">
          <div class="small" style="margin-bottom: 6px">
            影响范围：现有员工绑定 {{ subject.precheck.impact?.staffBindingCount || 0 }} 人 · 客户关系 {{ subject.precheck.impact?.contactCount || 0 }} 条 · 群发任务 {{ subject.precheck.impact?.groupTaskCount || 0 }} 个
          </div>
          <div v-for="c in subject.precheck.capabilities" :key="c.capability" class="precheck-line">
            <span class="tag" :class="c.ok ? 'tag-jade' : 'tag-amber'">{{ c.ok ? '可用' : '需处理' }}</span>
            <b>{{ c.label }}</b>
            <span class="small muted">{{ c.message }}</span>
          </div>
          <div class="small muted" style="margin-top: 6px">{{ subject.precheck.impact?.note }}</div>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'

const loading = ref(false)
const loaded = ref(false)
const busy = ref('')
const toast = ref('')
const data = ref({})
const entityNameDialog = ref(false)
const providerAuthLink = ref('')
const providerAuthError = ref('')
const providerPolling = ref(false)
let providerPollTimer = null
let providerPollCount = 0
let providerPollBaseline = ''
let providerPollBaselineAuditId = 0

const forms = reactive({
  ADDRESS_BOOK: { secret: '' },
  CUSTOMER_CONTACT: { contactSecret: '', useAddressBookSecret: false },
  WECOM_KF: { secret: '', openKfId: '' }
})
const entityForm = reactive({ corpId: '', corpName: '' })
const callbackUrls = reactive({})
const callbackPending = reactive({})
const pendingKeys = reactive({})
const preflightResults = reactive({})

const risk = reactive({ open: false, title: '', description: '', confirmText: '确认', reason: '', loading: false, run: null })
const subject = reactive({
  open: false, loading: false, force: false, precheck: null,
  form: { corpId: '', appSecret: '', contactSecret: '', useAddressBookSecret: false, kfSecret: '', openKfId: '', reason: '' }
})

const entity = computed(() => data.value.entity || {})
const provider = computed(() => data.value.provider || {})
const providerCapabilities = computed(() => data.value.providerCapabilities || [])
const organization = computed(() => data.value.organization || {})
const providerAuthQr = computed(() => providerAuthLink.value ? api.wecomKfLinkQr(providerAuthLink.value) : '')
const capabilities = computed(() => data.value.capabilities || [])
const callbacks = computed(() => data.value.callbacks || [])
const issues = computed(() => data.value.issues || [])
const syncLogs = computed(() => data.value.syncLogs || [])
const audits = computed(() => data.value.audits || [])
const snapshots = computed(() => data.value.snapshots || [])
const permissions = computed(() => data.value.permissions || {})
const allOk = computed(() => capabilities.value.length > 0 && capabilities.value.every(c => c.status === 'OK' && c.enabled))

const entityStatusLabel = computed(() => {
  if (entity.value.disconnected) return '已解除接入'
  if (entity.value.providerManaged) return entity.value.providerAuthorized ? '已授权' : '未授权'
  return entity.value.configured ? '已接入' : '未配置'
})
const entityTagClass = computed(() => {
  if (entity.value.disconnected) return 'tag-plain'
  if (entity.value.providerManaged) return entity.value.providerAuthorized ? 'tag-jade' : 'tag-amber'
  return entity.value.configured ? 'tag-jade' : 'tag-amber'
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => { if (toast.value === text) toast.value = '' }, 2600)
}

const applyOverview = (res) => {
  data.value = res || {}
  const e = res?.entity || {}
  entityForm.corpId = e.corpId || ''
  entityForm.corpName = e.corpName || ''
  ;(res?.capabilities || []).forEach(cap => {
    if (cap.capability === 'ADDRESS_BOOK') forms.ADDRESS_BOOK.secret = ''
    if (cap.capability === 'CUSTOMER_CONTACT') {
      forms.CUSTOMER_CONTACT.contactSecret = ''
      forms.CUSTOMER_CONTACT.useAddressBookSecret = !!cap.useAddressBookSecret
    }
    if (cap.capability === 'WECOM_KF') {
      forms.WECOM_KF.secret = ''
      forms.WECOM_KF.openKfId = cap.openKfId || ''
    }
  })
  ;(res?.callbacks || []).forEach(cb => { callbackUrls[cb.capability] = '' })
  loaded.value = true
}

const load = async () => {
  loading.value = true
  try {
    applyOverview(await api.wecomAccessOverview())
  } catch (e) {
    notify(e.message || '加载企业微信接入配置失败')
  } finally {
    loading.value = false
  }
}

const setBusy = async (key, fn) => {
  if (busy.value) return
  busy.value = key
  try {
    await fn()
  } catch (e) {
    notify(e.message || '操作失败')
  } finally {
    busy.value = ''
  }
}

const saveEntity = (closeDialog = false) => setBusy('entity', async () => {
  const payload = { corpName: entityForm.corpName, version: entity.value.version }
  if (!entity.value.corpId) payload.corpId = entityForm.corpId
  await api.saveWecomAccessEntity(payload)
  notify('企业主体已保存')
  entityNameDialog.value = false
  await load()
})

const openEntityName = () => {
  entityForm.corpName = entity.value.corpName || entity.value.providerCorpName || ''
  entityNameDialog.value = true
}

const stopProviderPolling = () => {
  if (providerPollTimer) {
    clearInterval(providerPollTimer)
    providerPollTimer = null
  }
  providerPolling.value = false
}

const providerAuthKey = (res) => {
  const p = res?.provider || {}
  return [p.providerAuthorized ? '1' : '0', p.authStatus || '', p.authorizedCorpId || '', p.authorizedAt || ''].join('|')
}

const pollProviderAuth = async () => {
  providerPollCount += 1
  if (providerPollCount > 100) {
    stopProviderPolling()
    providerAuthError.value = '等待授权超时：请确认已用企业微信管理员扫码并同意授权；如已授权仍未生效，请查看下方配置审计或联系平台管理员'
    notify('等待授权超时，请重新生成授权链接或联系平台管理员')
    return
  }
  try {
    const res = await api.wecomAccessOverview()
    const failure = (res?.audits || []).find(a => a.action === 'PROVIDER_AUTH_FAILED'
      && Number(a.id || 0) > providerPollBaselineAuditId)
    if (failure) {
      stopProviderPolling()
      applyOverview(res)
      providerAuthError.value = failure.detail || '服务商授权未完成，请重新发起授权'
      notify(providerAuthError.value)
      return
    }
    const key = providerAuthKey(res)
    if (key !== providerPollBaseline && res?.provider?.providerAuthorized) {
      stopProviderPolling()
      applyOverview(res)
      providerAuthLink.value = ''
      providerAuthError.value = ''
      notify('企业微信授权成功，已自动刷新能力状态与授权范围')
    }
  } catch (e) {
    // 轮询失败静默忽略，等待下次轮询
  }
}

const startProviderPolling = (baselineKey) => {
  stopProviderPolling()
  providerPollBaseline = baselineKey
  providerPollBaselineAuditId = Number(data.value?.audits?.[0]?.id || 0)
  providerPollCount = 0
  providerAuthError.value = ''
  providerPolling.value = true
  providerPollTimer = setInterval(pollProviderAuth, 3000)
}

const generateProviderAuthLink = () => setBusy('providerLink', async () => {
  providerAuthError.value = ''
  const res = await api.wecomProviderAuthLink({})
  providerAuthLink.value = res?.url || ''
  if (!providerAuthLink.value) throw new Error('未生成授权链接，请检查服务商配置')
  startProviderPolling(providerAuthKey(data.value))
  notify('授权链接与二维码已生成，请企业微信管理员扫码授权')
})

const closeProviderAuth = () => {
  stopProviderPolling()
  providerAuthLink.value = ''
  providerAuthError.value = ''
}

const refreshProviderAuth = () => setBusy('providerRefresh', async () => {
  const caps = ['ADDRESS_BOOK', 'CUSTOMER_CONTACT', 'WECOM_KF']
  const results = await Promise.allSettled(caps.map(cap => api.testWecomAccessCapability(cap)))
  const failed = results.filter(item => item.status === 'rejected').length
  notify(failed ? `已重新检测权限，其中 ${failed} 项检测异常` : '已重新检测授权能力范围并刷新矩阵')
  await load()
})

const switchToProvider = () => setBusy('providerSwitch', async () => {
  await api.wecomProviderSwitch({ accessMode: 'PROVIDER', reason: '接入页切换为服务商代管' })
  notify('已切换为服务商代管模式，能力状态已自动重算')
  await load()
})

const switchToSelf = () => openRisk({
  title: '切回自营模式',
  description: '确认切回自营模式？本地将停用服务商授权（不删除授权记录）、清空同步游标并保留历史会话/客户数据，随后按已保存的自营凭据重新检测能力。'
    + '企业微信侧的第三方授权不会自动取消，需要企业管理员到微信客服后台取消第三方授权、重新开启「内部接入」，并核对自营回调 URL / Token / EncodingAESKey。',
  confirmText: '确认切回自营',
  run: async (reason) => {
    await api.wecomProviderSwitch({ accessMode: 'SELF', reason })
    notify('已切回自营模式，能力状态已按自营凭据重算；请完成企业侧处理')
  }
})

const enterpriseSideDone = () => openRisk({
  title: '确认企业侧处理完成',
  description: '确认企业管理员已在微信客服后台取消第三方授权、重新开启「内部接入」，并核对自营回调 URL / Token / EncodingAESKey 与对接配置一致？',
  confirmText: '确认已完成',
  run: async (reason) => {
    await api.wecomProviderEnterpriseSideDone({ reason })
    notify('已标记企业侧处理完成')
  }
})

const capPayload = (cap) => {
  if (cap.capability === 'ADDRESS_BOOK') {
    return { appSecret: forms.ADDRESS_BOOK.secret, enabled: cap.enabled }
  }
  if (cap.capability === 'CUSTOMER_CONTACT') {
    return {
      contactSecret: forms.CUSTOMER_CONTACT.contactSecret,
      useAddressBookSecret: forms.CUSTOMER_CONTACT.useAddressBookSecret,
      enabled: cap.enabled
    }
  }
  return { secret: forms.WECOM_KF.secret, openKfId: forms.WECOM_KF.openKfId, enabled: cap.enabled }
}

const preflight = (cap) => setBusy('pre:' + cap.capability, async () => {
  const res = await api.preflightWecomAccessCapability(cap.capability, capPayload(cap))
  preflightResults[cap.capability] = res
  notify(res?.ok ? '预检通过：' + res.message : '预检未通过：' + (res?.message || '请检查配置'))
})

const saveCapability = (cap) => setBusy('save:' + cap.capability, async () => {
  const res = await api.preflightWecomAccessCapability(cap.capability, capPayload(cap))
  if (!res?.ok) {
    preflightResults[cap.capability] = res
    throw new Error('预检未通过：' + (res?.message || '请修正配置后再保存'))
  }
  preflightResults[cap.capability] = res
  await api.saveWecomAccessCapability(cap.capability, { ...capPayload(cap), version: entity.value.version })
  notify(cap.label + ' 已保存并通过预检')
  await load()
})

const testCapability = (cap) => setBusy('test:' + cap.capability, async () => {
  const res = await api.testWecomAccessCapability(cap.capability)
  notify((res?.ok ? '测试通过：' : '测试异常：') + (res?.message || ''))
  await load()
})

const toggleCapability = (cap) => setBusy('toggle:' + cap.capability, async () => {
  await api.toggleWecomAccessCapability(cap.capability, !cap.enabled)
  notify(cap.label + (cap.enabled ? ' 已停用' : ' 已启用，请测试连接'))
  await load()
})

const syncType = (capability) => capability === 'ADDRESS_BOOK' ? 'STAFF_BIND' : capability === 'CUSTOMER_CONTACT' ? 'CUSTOMER' : 'KF_ACCOUNT'
const syncLabel = (capability) => capability === 'ADDRESS_BOOK' ? '同步员工' : capability === 'CUSTOMER_CONTACT' ? '同步客户' : '同步客服账号'

const runSync = (cap) => setBusy('sync:' + cap.capability, async () => {
  const res = await api.syncWecomAccess(syncType(cap.capability))
  notify(res?.message || (cap.label + ' 同步完成'))
  await load()
})

const healthCheck = () => setBusy('health', async () => {
  const res = await api.wecomAccessHealthCheck()
  notify(res?.ok ? '巡检完成，所有能力正常' : '巡检完成，发现 ' + (res?.errors?.length || 0) + ' 项异常')
  await load()
})

const saveCallbackUrl = (cb) => setBusy('cburl:' + cb.capability, async () => {
  await api.saveWecomAccessCallbackUrl(cb.capability, { callbackUrl: callbackUrls[cb.capability] || '' })
  notify('回调地址已保存')
  await load()
})

const generateCallbackKey = (cb) => setBusy('gen:' + cb.capability, async () => {
  const res = await api.generateWecomAccessCallbackKey(cb.capability)
  pendingKeys[cb.capability] = { token: res?.pendingToken || '', aesKey: res?.pendingAesKey || '' }
  notify('候选密钥已生成，请填入企微后台后点击验证并激活')
  await load()
})

const activateCallback = (cb) => setBusy('activate:' + cb.capability, async () => {
  if (!cb.canActivate) {
    notify('尚未收到企微验证请求，请先将候选密钥填入企微后台并等待回调验证')
    return
  }
  if (!window.confirm('确认已将候选 Token / EncodingAESKey 填入企业微信后台，且已通过企微验证？激活后旧密钥将立即失效。')) return
  await api.activateWecomAccessCallbackKey(cb.capability)
  delete pendingKeys[cb.capability]
  notify('回调密钥已激活')
  await load()
})

const testCallback = (cb) => setBusy('cbtest:' + cb.capability, async () => {
  const res = await api.testWecomAccessCallback(cb.capability)
  notify(res?.message || (res?.ok ? '回调配置正常' : '回调异常'))
  await load()
})

const openRisk = (options) => {
  risk.open = true
  risk.title = options.title
  risk.description = options.description
  risk.confirmText = options.confirmText || '确认'
  risk.reason = ''
  risk.loading = false
  risk.run = options.run
}
const confirmRisk = async () => {
  if (!risk.reason.trim()) {
    notify('请填写操作原因')
    return
  }
  risk.loading = true
  try {
    await risk.run(risk.reason.trim())
    risk.open = false
    await load()
  } catch (e) {
    notify(e.message || '操作失败')
  } finally {
    risk.loading = false
  }
}

const askDisconnect = () => openRisk({
  title: '解除企业微信接入',
  description: '解除后将停止同步、巡检和回调业务处理，保留历史客户/员工/群发数据；历史回调事件仍返回成功但不处理，避免企微重试风暴。CorpID 默认保留归属，需平台管理员显式释放。',
  confirmText: '确认解除接入',
  run: async (reason) => {
    await api.disconnectWecomAccess({ reason })
    notify('已解除企业微信接入')
  }
})

const askReleaseCorp = () => openRisk({
  title: '释放 CorpID 归属',
  description: '释放后其他机构可以绑定该 CorpID。请确认当前机构已解除接入并完成数据归档，避免后续无法重新绑定。',
  confirmText: '确认释放',
  run: async (reason) => {
    await api.releaseWecomAccessCorp({ reason })
    notify('CorpID 归属已释放')
  }
})

const askRollback = (snapshot) => openRisk({
  title: `回滚配置到快照 #${snapshot.id}`,
  description: '回滚只恢复 CorpID、Secret、回调配置和状态；已失效的企微侧 external_userid、员工绑定等需重新同步，不能由配置回滚恢复。',
  confirmText: '确认回滚',
  run: async (reason) => {
    const res = await api.rollbackWecomAccessSnapshot(snapshot.id, { reason })
    notify(res?.rollbackSummary?.message || '配置已回滚')
  }
})

const openSubjectDialog = () => {
  subject.open = true
  subject.loading = false
  subject.force = false
  subject.precheck = null
  subject.form = { corpId: '', appSecret: '', contactSecret: '', useAddressBookSecret: false, kfSecret: '', openKfId: '', reason: '' }
}

const subjectPayload = () => ({
  corpId: subject.form.corpId,
  appSecret: subject.form.appSecret,
  contactSecret: subject.form.contactSecret,
  useAddressBookSecret: subject.form.useAddressBookSecret,
  kfSecret: subject.form.kfSecret,
  openKfId: subject.form.openKfId,
  reason: subject.form.reason,
  force: subject.force
})

const precheckSubject = async () => {
  subject.loading = true
  try {
    subject.precheck = await api.precheckWecomAccessSubject(subjectPayload())
    subject.force = false
    notify(subject.precheck.anyOk ? '新凭据预检完成' : '所有已填凭据均未通过预检')
  } catch (e) {
    notify(e.message || '预检失败')
  } finally {
    subject.loading = false
  }
}

const applySubject = async () => {
  if (!subject.form.reason.trim()) {
    notify('请填写更换主体原因')
    return
  }
  if (!window.confirm('更换企业主体后将归档旧主体客户关系，旧员工绑定和群发任务可能失效，需重新同步。确认继续？')) return
  subject.loading = true
  try {
    await api.applyWecomAccessSubject(subjectPayload())
    subject.open = false
    notify('企业主体已更换，请检查各能力状态并重新同步')
    await load()
  } catch (e) {
    notify(e.message || '更换主体失败')
  } finally {
    subject.loading = false
  }
}

const copy = async (text) => {
  if (!text) return
  try {
    await navigator.clipboard.writeText(String(text))
    notify('已复制')
  } catch (e) {
    notify('复制失败，请手动选择文本')
  }
}

const formatTime = (value) => {
  if (!value) return ''
  return String(value).replace('T', ' ').slice(0, 16)
}
const statusTagClass = (status) => {
  if (status === 'OK') return 'tag-jade'
  if (['NOT_CONFIGURED', 'DISABLED', 'PENDING', 'PENDING_ACTIVATION'].includes(status)) return 'tag-plain'
  if (['SCOPE_ERROR', 'CALLBACK_ERROR'].includes(status)) return 'tag-amber'
  return 'tag-cinnabar'
}
const issueLevelTag = (level) => level === 'ERROR' ? 'tag-cinnabar' : level === 'WARN' ? 'tag-amber' : 'tag-plain'
const issueLevelLabel = (level) => level === 'ERROR' ? '阻断' : level === 'WARN' ? '待处理' : '提示'
const matrixTagClass = (status) => {
  if (status === 'COVERED') return 'tag-jade'
  if (['PENDING_AUTH', 'PENDING_TEST'].includes(status)) return 'tag-amber'
  if (['SCOPE_MISSING', 'REAUTH_REQUIRED'].includes(status)) return 'tag-cinnabar'
  return 'tag-plain'
}

onMounted(load)
onBeforeUnmount(stopProviderPolling)
</script>

<style scoped>
.access-page { padding-bottom: 40px; }
.access-top-grid { display: grid; grid-template-columns: minmax(0, 1.15fr) minmax(0, 0.85fr); gap: 14px; }
.entity-card, .issues-card { min-width: 0; }
.eyebrow { font-size: 12px; letter-spacing: .08em; color: var(--muted); }
.entity-name { font-size: 20px; line-height: 1.3; }
.entity-actions { align-items: flex-start; }
.provider-link-box { margin-top: 12px; padding: 10px 12px; border: 1px dashed var(--line); border-radius: 10px; background: #fbfaf5; }
.provider-link-text { margin-top: 4px; font-size: 12px; word-break: break-all; color: var(--pine); }
.setup-inline { display: flex; gap: 10px; align-items: flex-end; flex-wrap: wrap; margin-top: 12px; padding-top: 12px; border-top: 1px solid var(--line); }
.setup-inline .field { flex: 1; min-width: 180px; margin: 0; }
.issue-list { display: flex; flex-direction: column; gap: 8px; max-height: 260px; overflow: auto; }
.issue-row { padding: 9px 10px; border: 1px solid var(--line); border-left: 3px solid var(--line); border-radius: 8px; background: #fff; }
.issue-row.issue-error { border-left-color: var(--cinnabar); background: #fff8f7; }
.issue-row.issue-warn { border-left-color: var(--amber); background: #fffbf3; }
.issue-title { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; margin-bottom: 3px; }
.wizard-card { margin-top: 14px; }
.wizard-steps { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; }
.wizard-step { display: flex; gap: 10px; padding: 10px; border: 1px solid var(--line); border-radius: 10px; background: #fbfbf8; }
.wizard-step > i { flex: none; width: 24px; height: 24px; border-radius: 50%; background: var(--line); color: var(--muted); display: grid; place-items: center; font-style: normal; font-weight: 700; font-size: 12px; }
.wizard-step.done > i { background: var(--pine); color: #fff; }
.wizard-step.done { border-color: #cfe3d8; background: #f5fbf7; }
.wizard-step b { display: block; font-size: 13px; }
.capability-grid { align-items: stretch; }
.cap-card { display: flex; flex-direction: column; min-width: 0; }
.cap-title { font-size: 15px; }
.cap-meta { display: flex; flex-wrap: wrap; gap: 4px 12px; font-size: 12px; color: var(--muted); margin-top: 8px; }
.cap-error { margin-top: 6px; font-size: 12px; color: var(--cinnabar); background: #fff5f3; border-radius: 8px; padding: 6px 8px; line-height: 1.5; word-break: break-word; }
.cap-ok-note { margin-top: 6px; font-size: 12px; color: #1f5d45; background: #f2f8f4; border: 1px solid #cfe3d8; border-radius: 8px; padding: 6px 8px; line-height: 1.5; word-break: break-word; }
.cap-form { margin-top: 10px; display: flex; flex-direction: column; gap: 8px; }
.cap-form .field { margin: 0; }
.cap-check { margin: 0; }
.preflight-box { margin-top: 8px; padding: 8px 10px; border-radius: 8px; font-size: 12px; line-height: 1.5; }
.preflight-box.ok { background: #f2f8f4; color: #1f5d45; border: 1px solid #cfe3d8; }
.preflight-box.fail { background: #fff5f3; color: var(--cinnabar); border: 1px solid #f2d4cf; }
.cap-actions { margin-top: 10px; gap: 6px; }
.cap-sync-row { margin-top: 8px; padding-top: 8px; border-top: 1px dashed var(--line); }
.callback-card { border: 1px solid var(--line); border-radius: 12px; padding: 12px; min-width: 0; background: #fff; }
.callback-row { display: flex; gap: 8px; flex-wrap: wrap; align-items: baseline; margin-top: 7px; }
.callback-url { word-break: break-all; }
.pending-key-box { margin-top: 8px; padding: 9px 10px; border: 1px dashed var(--amber); border-radius: 8px; background: #fffbf3; display: flex; flex-direction: column; gap: 4px; }
.log-list { display: flex; flex-direction: column; gap: 7px; max-height: 310px; overflow: auto; }
.log-row { padding: 8px 9px; border: 1px solid var(--line); border-radius: 8px; background: #fdfdfb; }
.snapshot-row { display: flex; justify-content: space-between; align-items: center; gap: 10px; }
.access-modal-mask { position: fixed; inset: 0; z-index: 1200; background: rgba(20, 28, 24, .38); display: grid; place-items: center; padding: 20px; }
.access-modal { width: min(620px, 100%); max-height: 88vh; overflow: auto; background: #fff; border-radius: 14px; padding: 16px 18px; box-shadow: 0 18px 50px rgba(0,0,0,.2); }
.subject-precheck { margin-top: 10px; padding: 10px; border: 1px solid var(--line); border-radius: 10px; background: #fbfaf5; }
.precheck-line { display: flex; gap: 6px; align-items: baseline; flex-wrap: wrap; padding: 5px 0; border-bottom: 1px dashed var(--line); font-size: 13px; }
.precheck-line:last-child { border-bottom: 0; }
.auth-hero { margin-bottom: 14px; border: 1px solid #cfe3d8; background: linear-gradient(135deg, #f4fbf6 0%, #fbfdf9 55%, #f7f5ec 100%); }
.auth-hero-warn { border-color: #f0dfb5; background: #fffbf3; }
.auth-hero-main { display: flex; gap: 16px; align-items: flex-start; flex-wrap: wrap; }
.auth-hero-copy { flex: 1; min-width: 260px; }
.auth-hero-title { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; margin-top: 4px; font-size: 18px; }
.auth-hero-desc { margin-top: 6px; line-height: 1.6; max-width: 760px; }
.auth-hero-meta { display: flex; flex-wrap: wrap; gap: 4px 16px; margin-top: 8px; }
.auth-hero-hint { margin-top: 8px; color: #7a5b16; line-height: 1.6; }
.auth-hero-actions { display: flex; flex-direction: column; gap: 8px; align-items: flex-end; }
.auth-hero-btn { min-width: 190px; padding: 10px 18px; font-size: 14px; }
.auth-qr-box { display: flex; gap: 16px; align-items: center; flex-wrap: wrap; margin-top: 14px; padding-top: 14px; border-top: 1px dashed var(--line); }
.auth-qr-img { width: 150px; height: 150px; border: 1px solid var(--line); border-radius: 10px; background: #fff; padding: 6px; }
.auth-qr-side { flex: 1; min-width: 240px; display: flex; flex-direction: column; gap: 8px; }
.auth-polling { color: var(--pine); }
.ok-text { color: #1f5d45; }
.warn-text { color: #a06410; }
.matrix-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.matrix-item { border: 1px solid var(--line); border-radius: 10px; padding: 10px; background: #fdfdfb; min-width: 0; }
.matrix-item.covered { border-color: #cfe3d8; background: #f5fbf7; }
.matrix-fix { margin-top: 5px; color: #a06410; line-height: 1.5; }
.org-stats { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 10px; }
.org-stat { display: flex; flex-direction: column; gap: 4px; padding: 10px; border: 1px solid var(--line); border-radius: 10px; background: #fdfdfb; min-width: 0; }
.org-stat > b { font-size: 20px; line-height: 1.2; }
.org-stat > b.small { font-size: 14px; }
.org-flags { display: flex; flex-wrap: wrap; gap: 5px; }
.org-inherits { margin-top: 12px; padding-top: 10px; border-top: 1px dashed var(--line); display: flex; flex-direction: column; gap: 6px; }
.inherit-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; padding: 6px 8px; border: 1px solid var(--line); border-radius: 8px; background: #fdfdfb; }
.pending-key-box.verified { border-color: #9ec9b0; background: #f2f8f4; }
@media (max-width: 1180px) {
  .access-top-grid { grid-template-columns: 1fr; }
  .wizard-steps { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .capability-grid { grid-template-columns: 1fr; }
  .matrix-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .org-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .auth-hero-actions { align-items: flex-start; }
}
</style>
