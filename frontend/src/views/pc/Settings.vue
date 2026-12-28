<template>
  <div class="page" :style="pageStyle">
    <div class="page-head">
      <div>
        <div class="page-title">系统设置</div>
        <div class="page-sub">{{ tabDesc }}</div>
      </div>
    </div>

    <div v-if="loadFailedUnits.length" class="page-summary is-error" role="alert">
      <b>读取失败，已禁用对应保存：</b>
      <button v-for="unit in loadFailedUnits" :key="unit.id" type="button" class="summary-link" @click="reloadUnit(unit.id)">
        {{ unit.label }} · {{ unit.message }} · 重试
      </button>
    </div>

    <div v-if="pageErrors.length" class="page-summary" role="alert">
      <b>{{ pageErrors.length }} 项需要处理</b>
      <button v-for="item in pageErrors" :key="item.key" type="button" class="summary-link" @click="focusField(item)">
        {{ item.unitLabel }} · {{ item.message }}
      </button>
    </div>

    <div class="settings-tabs" role="tablist" aria-label="设置分区">
      <button v-for="tab in TABS" :key="tab.id" type="button" role="tab" :data-tab="tab.id"
              :aria-selected="activeTab === tab.id" :class="{ on: activeTab === tab.id }"
              @click="selectTab(tab.id)">
        <span>{{ tab.label }}</span>
        <span v-if="tabDirtyCount(tab.id)" class="tab-dirty"
              :title="`${tabDirtyCount(tab.id)} 项未保存`">{{ tabDirtyCount(tab.id) }}</span>
      </button>
    </div>
    <div class="settings-sections" aria-label="当前页签分区">
      <button v-for="sec in currentSections" :key="sec.id" type="button" :data-section="sec.id"
              :class="{ on: activeSection === sec.id }" @click="jumpTo(sec.id)">{{ sec.label }}</button>
    </div>

    <div class="settings-layout has-tabs">
      <div class="settings-main">
        <div v-show="activeTab === 'display'" class="tab-panel" role="tabpanel" aria-label="外观与集成" data-tab-panel="display">
        <div id="set-appearance" class="card">
          <div class="card-title">外观</div>
          <div class="small muted" style="margin-top: 4px">
            主题切换已统一到电脑版顶栏右上角的快捷按钮，避免两个入口；选择会即时生效并保存在本机（localStorage），刷新和跨页面保持。
          </div>
          <div class="theme-readonly">
            <span class="theme-readonly-label">当前主题</span>
            <b>{{ themeName }}</b>
            <span class="small muted">如需切换，请使用顶栏右上角「Calm / 经典松绿」按钮。</span>
          </div>
        </div>

    <div class="card" style="margin-top: 16px" id="set-tv">
      <div class="row">
        <div>
          <div class="card-title">数据大屏投屏 <span class="scope-tag">已移至「数据大屏」页管理</span></div>
          <div class="small muted" style="margin-top: 4px">
            投屏链接包含机构只读凭证，属于对外展示入口，已移到「数据大屏」页统一管理，避免设置页与数据大屏两处入口不一致。
          </div>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-sm btn-primary" @click="go('/pc/tv')">去数据大屏管理投屏链接</button>
      </div>
      <div class="info-line" style="margin-top: 10px">
        在数据大屏右上角点「投屏链接」，可刷新、复制或重置投屏码；重置后旧链接立即失效，不影响账号登录与校区锁定。
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-login">
      <div class="card-title">
        登录方式
        <span class="scope-tag">默认关闭</span>
      </div>
      <div class="small muted" style="margin-top: 4px">
        开启后登录页才显示对应入口；关闭时登录页隐藏「企业微信登录」「微信登录」。保存后立即生效。
      </div>
      <div v-if="loginConfigError" class="unit-error" style="margin-top: 10px">
        读取失败：{{ loginConfigError }}
        <button class="btn btn-sm" type="button" @click="loadLoginConfig">重试读取</button>
      </div>
      <div class="grid grid-2" style="margin-top: 14px; gap: 10px">
        <button type="button" class="switch-row" :class="{ on: loginConfigForm.wecomLoginEnabled }"
                :disabled="loginConfigLoading || loginConfigSaving"
                @click="loginConfigForm.wecomLoginEnabled = !loginConfigForm.wecomLoginEnabled">
          <span class="switch" :class="{ on: loginConfigForm.wecomLoginEnabled }"><i></i></span>
          <span class="switch-text">
            <b>企业微信登录</b>
            <em class="small muted">员工扫码或工作台免登；需先在「企业微信接入」配置自建应用 AgentId</em>
          </span>
        </button>
        <button type="button" class="switch-row" :class="{ on: loginConfigForm.wechatLoginEnabled }"
                :disabled="loginConfigLoading || loginConfigSaving"
                @click="loginConfigForm.wechatLoginEnabled = !loginConfigForm.wechatLoginEnabled">
          <span class="switch" :class="{ on: loginConfigForm.wechatLoginEnabled }"><i></i></span>
          <span class="switch-text">
            <b>微信登录</b>
            <em class="small muted">家长公众号网页授权登录；需先在「家校触达」配置公众号 appId / appSecret</em>
          </span>
        </button>
      </div>
      <div class="card" style="margin-top: 14px; padding: 14px; background: var(--paper)">
        <div class="card-title" style="font-size: 13.5px">
          PC 微信扫码登录（可选）
          <span class="scope-tag">{{ loginConfigMeta.wechatPcQrConfigured ? '已配置' : '未配置' }}</span>
        </div>
        <div class="small muted" style="margin-top: 4px">
          填写微信开放平台「网站应用」的 AppID / AppSecret 后，电脑端点击「微信登录」会使用网站应用扫码；不填写时电脑端仍走公众号授权页扫码。
        </div>
        <div class="field-row" style="margin-top: 10px">
          <div class="field">
            <label>网站应用 AppID</label>
            <input v-model.trim="loginConfigForm.wechatOpenAppId" class="input" maxlength="64"
                   placeholder="wx..." autocomplete="off" />
          </div>
          <div class="field">
            <label>网站应用 AppSecret</label>
            <input v-model="loginConfigForm.wechatOpenAppSecret" type="password" class="input" maxlength="128"
                   autocomplete="new-password"
                   :placeholder="loginConfigMeta.wechatOpenAppSecretMasked || '填写开放平台网站应用 Secret'" />
          </div>
        </div>
        <div class="small muted" style="margin-top: 6px">
          注意：公众号与网站应用需绑定在同一个微信开放平台账号下，系统通过 unionid 识别同一微信；只填 AppID 不改 Secret 时 Secret 保持不变。
        </div>
      </div>
      <div class="info-line" style="margin-top: 10px">
        配置状态：企业微信{{ loginConfigMeta.wecomConfigured ? '已就绪' : '未就绪' }} · 微信公众号{{ loginConfigMeta.wechatConfigured ? '已就绪' : '未就绪' }} · PC 微信扫码{{ loginConfigMeta.wechatPcQrConfigured ? '已就绪' : '未配置（可选）' }}
        <span v-if="loginConfigDirty" class="dirty-badge" style="margin-left: 8px">已修改未保存</span>
      </div>
      <div v-if="loginConfigMeta.wecomLoginMode === 'PROVIDER'" class="info-line" style="margin-top: 8px">
        企业微信登录方式：服务商模式 · 企业授权{{ loginConfigMeta.wecomProviderAuthorized ? '已授权' : '未授权' }} ·
        suite_ticket {{ loginConfigMeta.wecomSuiteReady ? '已收到' : '未收到（每 10 分钟推送一次，未收到前无法登录）' }}
        · suite_access_token {{ loginConfigMeta.wecomSuiteTokenReady ? '有效' : '待刷新' }}
      </div>
      <div v-else class="info-line" style="margin-top: 8px">
        企业微信登录方式：自营模式 · 自建应用扫码 / 工作台免登
      </div>
      <div class="row" style="margin-top: 12px">
        <button type="button" class="btn btn-primary"
                :disabled="loginConfigSaving || loginConfigLoading || !loginConfigDirty" @click="saveLoginConfig">
          {{ loginConfigSaving ? '保存中…' : '保存登录方式' }}
        </button>
        <button type="button" class="btn btn-ghost" :disabled="loginConfigSaving || !loginConfigDirty"
                @click="resetLoginConfigForm">恢复</button>
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-login-logs">
      <div class="row">
        <div>
          <div class="card-title">登录日志</div>
          <div class="small muted" style="margin-top: 4px">
            记录账号密码、企业微信、微信登录结果与失败原因；连续失败自动生成「系统告警」。
          </div>
        </div>
        <span class="spacer"></span>
        <button type="button" class="btn btn-sm btn-ghost" :disabled="loginLogsLoading" @click="loadLoginLogs">
          {{ loginLogsLoading ? '刷新中…' : '刷新' }}
        </button>
        <button type="button" class="btn btn-sm btn-primary" @click="exportLoginLogs">导出 CSV</button>
      </div>
      <div v-if="loginLogsError" class="unit-error" style="margin-top: 10px">{{ loginLogsError }}</div>
      <div class="login-log-summary" style="margin-top: 10px">
        今日登录 <b>{{ loginLogsSummary.todayTotal || 0 }}</b> 次 ·
        失败 <b :class="{ 'text-danger': loginLogsSummary.todayFailed > 0 }">{{ loginLogsSummary.todayFailed || 0 }}</b> 次 ·
        告警 <b :class="{ 'text-danger': loginLogsSummary.alertCount > 0 }">{{ loginLogsSummary.alertCount || 0 }}</b> 条
      </div>
      <div class="login-log-table-wrap">
        <table class="login-log-table">
          <thead><tr><th>时间</th><th>账号</th><th>方式</th><th>结果</th><th>IP</th><th>说明</th></tr></thead>
          <tbody>
            <tr v-for="log in loginLogs" :key="log.id" :class="{ 'is-alert': log.provider === 'ALERT', 'is-failed': !log.success }">
              <td class="mono">{{ formatLogTime(log.createdAt) }}</td>
              <td>{{ log.username || '—' }}</td>
              <td>{{ log.providerLabel }}</td>
              <td>
                <span class="tag" :class="log.provider === 'ALERT' ? 'tag-cinnabar' : (log.success ? 'tag-jade' : 'tag-amber')">
                  {{ log.provider === 'ALERT' ? '告警' : (log.success ? '成功' : '失败') }}
                </span>
              </td>
              <td class="mono">{{ log.ip || '—' }}</td>
              <td class="login-log-msg" :title="log.message || ''">{{ log.message || '—' }}</td>
            </tr>
            <tr v-if="!loginLogs.length && !loginLogsLoading">
              <td colspan="6" class="small muted" style="text-align: center; padding: 14px">暂无登录日志</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-staff-bind">
      <div class="row">
        <div>
          <div class="card-title">员工绑定管理</div>
          <div class="small muted" style="margin-top: 4px">
            查看员工企业微信 / 微信绑定状态；解绑后该员工旧登录凭证立即失效，需重新绑定。
          </div>
        </div>
        <span class="spacer"></span>
        <input v-model.trim="staffBindKeyword" class="input" style="width: 180px" placeholder="搜索姓名 / 账号 / 手机"
               @keyup.enter="loadStaffBindings" />
        <button type="button" class="btn btn-sm btn-primary" :disabled="staffBindLoading" @click="loadStaffBindings">
          {{ staffBindLoading ? '查询中…' : '查询' }}
        </button>
      </div>
      <div v-if="staffBindError" class="unit-error" style="margin-top: 10px">{{ staffBindError }}</div>
      <div class="login-log-table-wrap">
        <table class="login-log-table">
          <thead><tr><th>员工</th><th>账号</th><th>角色</th><th>企业微信</th><th>微信</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="item in staffBindings" :key="item.userId">
              <td>{{ item.name || '—' }}</td>
              <td class="mono">{{ item.username }}</td>
              <td>{{ item.role }}</td>
              <td>
                <span v-if="item.wecom?.bound" class="tag tag-jade">已绑定</span>
                <span v-else class="small muted">未绑定</span>
                <span v-if="item.wecom?.bound" class="small muted"> {{ item.wecom.account }} · {{ formatLogTime(item.wecom.boundAt) }}</span>
              </td>
              <td>
                <span v-if="item.wechat?.bound" class="tag tag-jade">已绑定</span>
                <span v-else class="small muted">未绑定</span>
                <span v-if="item.wechat?.bound" class="small muted"> {{ item.wechat.account }} · {{ formatLogTime(item.wechat.boundAt) }}</span>
              </td>
              <td>
                <button v-if="item.wecom?.bound" type="button" class="btn-link" :disabled="staffBindSaving"
                        @click="adminUnbind(item, 'wecom')">解绑企微</button>
                <button v-if="item.wechat?.bound" type="button" class="btn-link" :disabled="staffBindSaving"
                        style="margin-left: 8px" @click="adminUnbind(item, 'wechat')">解绑微信</button>
                <span v-if="!item.wecom?.bound && !item.wechat?.bound" class="small muted">—</span>
              </td>
            </tr>
            <tr v-if="!staffBindings.length && !staffBindLoading">
              <td colspan="6" class="small muted" style="text-align: center; padding: 14px">暂无员工绑定数据</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

        </div>
        <div v-show="activeTab === 'rules'" class="tab-panel" role="tabpanel" aria-label="业务规则" data-tab-panel="rules">
    <div class="card" id="set-lead">
      <div class="card-title">
        线索公海规则
        <span v-if="unitDirtyCount('org-rules')" class="dirty-badge">已修改 {{ unitDirtyCount('org-rules') }} 项</span>
        <span class="scope-tag">保存单元：线索 / 转介绍 / 沉睡 / 考勤</span>
      </div>
      <div v-if="unitStatus['org-rules'] === 'error'" class="unit-error">
        读取失败：{{ unitLoadError['org-rules'] }}。为避免把默认值写回线上，本组保存已禁用。
        <button class="btn btn-sm" type="button" @click="reloadUnit('org-rules')">重试读取</button>
      </div>
      <div class="small muted" style="margin-top: 4px">
        认领后线索进入我的私海；释放到公海后其他顾问可以认领；校长随时可以分配或接管。
      </div>

      <div class="field-row" style="margin-top: 16px">
        <div class="field">
          <label>每日认领上限（条 / 人 / 天）</label>
          <input id="f-claimDailyLimit" v-model.number="form.claimDailyLimit" type="number" min="1" max="200" class="input"
                 :class="{ 'input-invalid': settingsErrors.claimDailyLimit }"
                 @blur="validateSettingsField('claimDailyLimit')" />
          <div v-if="settingsErrors.claimDailyLimit" class="field-error">{{ settingsErrors.claimDailyLimit }}</div>
          <div v-if="serverWarningText('claimDailyLimit')" class="field-warning">{{ serverWarningText('claimDailyLimit') }}</div>
          <div class="small muted" style="margin-top: 4px">销售每天从公海认领的线索数量上限（1–200），超出后需校长分配</div>
        </div>
        <div class="field">
          <label>释放后再次认领限制</label>
          <div class="seg" style="margin-bottom: 8px">
            <button type="button" :class="{ on: cooldownMode === 'days' }" @click="setCooldownMode('days')">
              冷却 N 天后可再认领
            </button>
            <button type="button" :class="{ on: cooldownMode === 'never' }" @click="setCooldownMode('never')">
              永久不可再认领
            </button>
          </div>
          <input v-if="cooldownMode === 'days'" id="f-releaseCooldownDays" v-model.number="form.releaseCooldownDays"
                 type="number" min="1" max="3650" class="input"
                 :class="{ 'input-invalid': settingsErrors.releaseCooldownDays }"
                 @blur="validateSettingsField('releaseCooldownDays')" />
          <div v-else id="f-releaseCooldownDays" class="choice-static" tabindex="-1">永久不可再认领（保存为 0）</div>
          <div v-if="settingsErrors.releaseCooldownDays" class="field-error">{{ settingsErrors.releaseCooldownDays }}</div>
          <div v-if="serverWarningText('releaseCooldownDays')" class="field-warning">{{ serverWarningText('releaseCooldownDays') }}</div>
          <div class="small muted" style="margin-top: 4px">
            同一顾问释放过的客户，冷却期内不能再次认领（1–3650 天）；选「永久不可再认领」时保存为 0
          </div>
        </div>
      </div>

      <div class="rule-preview">
        <div class="rule-item">
          <b>{{ form.claimDailyLimit || 0 }}</b>
          <span>条 / 天认领上限</span>
        </div>
        <div class="rule-item">
          <b>{{ cooldownText }}</b>
          <span>释放后再次认领限制</span>
        </div>
        <div class="rule-item">
          <b>{{ stats.publicCount || 0 }}</b>
          <span>当前公海线索</span>
        </div>
      </div>

      <div class="small muted" style="margin-top: 14px">
        说明：认领、分配、释放都会写入线索流转记录，可在线索详情里查看谁在什么时候认领或释放，方便追责与交接。
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-referral">
      <div class="card-title">转介绍奖励规则</div>
      <div class="small muted" style="margin-top: 4px">
        老带新发起推荐时带出默认奖励，校长在「转介绍奖励」页发放时可临时调整。
      </div>
      <div class="field-row" style="margin-top: 14px">
        <div class="field">
          <label>默认奖励课时（课时）</label>
          <input id="f-referralRewardHours" v-model.number="form.referralRewardHours" type="number" min="1" max="120" class="input"
                 :class="{ 'input-invalid': settingsErrors.referralRewardHours }"
                 @blur="validateSettingsField('referralRewardHours')" />
          <div v-if="settingsErrors.referralRewardHours" class="field-error">{{ settingsErrors.referralRewardHours }}</div>
          <div v-if="serverWarningText('referralRewardHours')" class="field-warning">{{ serverWarningText('referralRewardHours') }}</div>
          <div class="small muted" style="margin-top: 4px">朋友报名后给推荐学员账户加多少课时（1–120）</div>
        </div>
        <div class="field">
          <label>默认礼金金额（元）</label>
          <input id="f-referralRewardAmount" v-model.number="form.referralRewardAmount" type="number" min="0" class="input"
                 :class="{ 'input-invalid': settingsErrors.referralRewardAmount }"
                 @blur="validateSettingsField('referralRewardAmount')" />
          <div v-if="settingsErrors.referralRewardAmount" class="field-error">{{ settingsErrors.referralRewardAmount }}</div>
          <div v-if="serverWarningText('referralRewardAmount')" class="field-warning">{{ serverWarningText('referralRewardAmount') }}</div>
          <div class="small muted" style="margin-top: 4px">选择现金红包时默认发放的金额，不能小于 0</div>
        </div>
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-points">
      <div class="card-title">
        学员积分规则与兑换礼品
        <span v-if="unitDirtyCount('points-rules')" class="dirty-badge">已修改 {{ unitDirtyCount('points-rules') }} 项</span>
        <span class="scope-tag">学员积分 · 与「AI 积分与套餐」不是同一套</span>
      </div>
      <div v-if="unitStatus['points-rules'] === 'error'" class="unit-error">
        积分规则读取失败：{{ unitLoadError['points-rules'] }}。为避免用默认分值覆盖线上，积分规则保存已禁用。
        <button class="btn btn-sm" type="button" @click="reloadUnit('points-rules')">重试读取</button>
      </div>
      <div class="small muted" style="margin-top: 4px">
        这里的「积分」是学员打卡、交作业获得的学员积分，用于兑换实物或课程礼品；「AI 积分与套餐」是调用 AI 的计费额度，两者互不相通。
        打卡、作业提交成功时按下面分值自动加分（同一条记录只加一次）；活动积分由老师在学员档案里手动发放。
      </div>
      <div class="info-line" style="margin-top: 10px">
        礼品与兑换待办在这里维护；单个学员的积分余额与明细，请到
        <button type="button" class="inline-link" @click="go('/pc/students')">学员档案 → 学员详情 → 积分</button>
        查看。
      </div>
      <div class="field-row" style="margin-top: 16px">
        <div class="field">
          <label>打卡完成（分 / 次）</label>
          <input id="f-points-checkin" v-model.number="pointsRules.checkin" type="number" min="0" max="1000" class="input"
                 :class="{ 'input-invalid': pointsErrors.checkin }" @blur="validatePointsField('checkin')" />
          <div v-if="pointsErrors.checkin" class="field-error">{{ pointsErrors.checkin }}</div>
        </div>
        <div class="field">
          <label>作业提交（分 / 次）</label>
          <input id="f-points-homework" v-model.number="pointsRules.homework" type="number" min="0" max="1000" class="input"
                 :class="{ 'input-invalid': pointsErrors.homework }" @blur="validatePointsField('homework')" />
          <div v-if="pointsErrors.homework" class="field-error">{{ pointsErrors.homework }}</div>
        </div>
        <div class="field">
          <label>活动奖励（分 / 次）</label>
          <input id="f-points-activity" v-model.number="pointsRules.activity" type="number" min="0" max="1000" class="input"
                 :class="{ 'input-invalid': pointsErrors.activity }" @blur="validatePointsField('activity')" />
          <div v-if="pointsErrors.activity" class="field-error">{{ pointsErrors.activity }}</div>
          <div class="small muted" style="margin-top: 4px">手动发放时的建议分值，老师可在档案里改；填 0 表示默认不加分</div>
        </div>
      </div>
      <div class="row" style="margin-top: 12px">
        <span class="small muted">积分规则保存后立即生效，已经产生的积分不受影响；保存请使用页面底部保存条</span>
      </div>

      <div class="row" style="margin-top: 18px">
        <b style="font-size: 13.5px">学员积分兑换礼品</b>
        <span class="spacer"></span>
        <button class="btn btn-sm" @click="openGoods()"><Icon name="plus" :size="14" /> 新增礼品</button>
      </div>
      <div class="small muted" style="margin-top: 4px">
        「赠送课时」类礼品兑换成功后给学员加 1 节赠送课时并写入课时流水；实物礼品兑换只减库存，由校区线下发放。
      </div>
      <div class="table-wrap" style="margin-top: 10px">
        <table class="table">
          <thead>
            <tr><th>礼品</th><th>所需积分</th><th>类型</th><th>库存</th><th>状态</th><th></th></tr>
          </thead>
          <tbody>
            <tr v-for="g in goodsList" :key="g.id">
              <td>{{ g.name }}</td>
              <td><span class="mono">{{ g.points }}</span></td>
              <td><span class="tag tag-plain">{{ g.typeLabel }}</span></td>
              <td>
                <span class="mono" :style="{ color: g.stock > 0 ? 'inherit' : 'var(--cinnabar)' }">{{ g.stock }}</span>
                <span class="small muted"> 份</span>
                <div v-if="g.type === 'GIFT'" class="small muted">实物 · 线下发放</div>
                <div v-else class="small muted">兑换后自动 +1 课时</div>
                <div v-if="Number(g.stock) <= 0" class="stock-warn">已兑完，待补货</div>
                <div v-else-if="g.type === 'GIFT' && Number(g.stock) <= 3" class="small stock-warn">库存偏低</div>
              </td>
              <td><span class="tag" :class="g.status === 'ON' ? 'tag-jade' : 'tag-plain'">{{ g.statusLabel }}</span></td>
              <td>
                <div class="row" style="gap: 6px; justify-content: flex-end; flex-wrap: nowrap">
                  <button class="btn btn-sm btn-ghost" @click="openGoods(g)">编辑</button>
                  <button class="btn btn-sm" @click="toggleGoods(g)">{{ g.status === 'ON' ? '下架' : '上架' }}</button>
                  <button class="btn btn-sm btn-ghost" @click="removeGoods(g)">删除</button>
                </div>
              </td>
            </tr>
            <tr v-if="!goodsList.length"><td colspan="6"><div class="empty">还没有积分礼品，点「新增礼品」添加</div></td></tr>
          </tbody>
        </table>
      </div>

      <div v-if="goodsOpen" class="goods-form">
        <div class="field-row">
          <div class="field"><label>礼品名称</label><input v-model.trim="goodsForm.name" class="input" placeholder="如：精美文具套装" /></div>
          <div class="field"><label>所需积分</label><input v-model.number="goodsForm.points" type="number" min="1" class="input" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>库存</label><input v-model.number="goodsForm.stock" type="number" min="0" class="input" /></div>
          <div class="field"><label>类型</label>
            <select v-model="goodsForm.type" class="select">
              <option value="GIFT">实物礼品</option>
              <option value="LESSON">赠送课时（兑换 +1 节）</option>
            </select>
          </div>
          <div class="field"><label>状态</label>
            <select v-model="goodsForm.status" class="select">
              <option value="ON">在售</option>
              <option value="OFF">下架</option>
            </select>
          </div>
        </div>
        <div class="row" style="margin-top: 10px">
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost" @click="goodsOpen = false">取消</button>
          <button class="btn btn-sm btn-primary" :disabled="goodsSaving" @click="saveGoods">
            {{ goodsSaving ? '保存中…' : '保存礼品' }}
          </button>
        </div>
      </div>

      <div class="redemption-box">
        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <b style="font-size: 13.5px">兑换待办</b>
          <span class="tag tag-amber">待领取 {{ pendingRedemptionCount }} 笔</span>
          <span class="small muted">实物礼品由校区线下发放；取消后自动原路退回积分</span>
          <span class="spacer"></span>
          <select v-model="redemptionStatus" class="select" style="width: 128px" @change="loadRedemptions">
            <option value="PENDING">待领取</option>
            <option value="FULFILLED">已领取 / 已发放</option>
            <option value="CANCELED">已取消</option>
            <option value="ALL">全部记录</option>
          </select>
          <button class="btn btn-sm" :disabled="redemptionLoading" @click="loadRedemptions">
            {{ redemptionLoading ? '读取中…' : '刷新' }}
          </button>
        </div>
        <div class="table-wrap" style="margin-top: 10px">
          <table class="table">
            <thead>
              <tr><th>学员</th><th>礼品</th><th>积分</th><th>兑换时间</th><th>状态</th><th>操作</th></tr>
            </thead>
            <tbody>
              <tr v-for="r in redemptions" :key="r.id">
                <td>{{ r.studentName }}</td>
                <td>{{ r.goodsName }}</td>
                <td class="mono">{{ r.points }}</td>
                <td class="small muted">{{ redemptionTime(r.createdAt) }}</td>
                <td>
                  <span class="tag" :class="r.status === 'PENDING' ? 'tag-amber' : (r.status === 'CANCELED' ? 'tag-plain' : 'tag-jade')">
                    {{ r.statusLabel }}
                  </span>
                  <div v-if="r.fulfilledAt" class="small muted">{{ redemptionTime(r.fulfilledAt) }}</div>
                </td>
                <td>
                  <div v-if="r.status === 'PENDING'" class="row" style="gap: 6px; flex-wrap: nowrap">
                    <button class="btn btn-sm btn-pine" :disabled="redemptionBusyId === r.id" @click="fulfillRedemption(r)">
                      已领取
                    </button>
                    <button class="btn btn-sm btn-ghost" :disabled="redemptionBusyId === r.id" @click="cancelRedemption(r)">
                      取消并退分
                    </button>
                  </div>
                  <span v-else class="small muted">
                    {{ r.status === 'CANCELED' ? '积分已退回' : (r.fulfilledByName ? '经办人：' + r.fulfilledByName : '—') }}
                  </span>
                </td>
              </tr>
              <tr v-if="!redemptions.length">
                <td colspan="6"><div class="empty">{{ redemptionLoading ? '正在读取兑换记录…' : '当前筛选下没有兑换记录' }}</div></td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-attendance">
      <div class="card-title">沉睡客户与自动唤醒</div>
      <div class="small muted" style="margin-top: 4px">
        长期未跟进且未成交、试听后长期未转化的客户会自动判定为沉睡，系统生成站内待办并推荐跟进话术；
        企微、短信触达按下面的开关自动执行，也可以到「沉睡客户」页手动唤醒。
      </div>
      <div class="field-row" style="margin-top: 16px">
        <div class="field">
          <label>未跟进且未成交（天）</label>
          <input id="f-dormantInactiveDays" v-model.number="form.dormantInactiveDays" type="number" min="1" max="365" class="input"
                 :class="{ 'input-invalid': settingsErrors.dormantInactiveDays }"
                 @blur="validateSettingsField('dormantInactiveDays')" />
          <div v-if="settingsErrors.dormantInactiveDays" class="field-error">{{ settingsErrors.dormantInactiveDays }}</div>
          <div v-if="serverWarningText('dormantInactiveDays')" class="field-warning">{{ serverWarningText('dormantInactiveDays') }}</div>
          <div class="small muted" style="margin-top: 4px">超过这个天数没有跟进记录且尚未成交，判定为沉睡客户（1–365）</div>
        </div>
        <div class="field">
          <label>试听未转化（天）</label>
          <input id="f-dormantTrialDays" v-model.number="form.dormantTrialDays" type="number" min="1" max="365" class="input"
                 :class="{ 'input-invalid': settingsErrors.dormantTrialDays }"
                 @blur="validateSettingsField('dormantTrialDays')" />
          <div v-if="settingsErrors.dormantTrialDays" class="field-error">{{ settingsErrors.dormantTrialDays }}</div>
          <div v-if="serverWarningText('dormantTrialDays')" class="field-warning">{{ serverWarningText('dormantTrialDays') }}</div>
          <div class="small muted" style="margin-top: 4px">试听结束后超过这个天数还没报名，判定为沉睡客户（1–365）</div>
        </div>
      </div>
      <div class="field" style="margin-top: 12px">
        <label>沉睡超期自动回收公海</label>
        <div class="seg" style="margin-bottom: 8px">
          <button type="button" :class="{ on: recycleMode === 'remind' }" @click="setRecycleMode('remind')">
            只提醒，不回收
          </button>
          <button type="button" :class="{ on: recycleMode === 'days' }" @click="setRecycleMode('days')">
            沉睡 N 天后回收公海
          </button>
        </div>
        <input v-if="recycleMode === 'days'" id="f-dormantRecycleDays" v-model.number="form.dormantRecycleDays"
               type="number" min="1" max="3650" class="input"
               :class="{ 'input-invalid': settingsErrors.dormantRecycleDays }"
               @blur="validateSettingsField('dormantRecycleDays')" />
        <div v-else id="f-dormantRecycleDays" class="choice-static" tabindex="-1">只提醒，不自动回收（保存为 0）</div>
        <div v-if="settingsErrors.dormantRecycleDays" class="field-error">{{ settingsErrors.dormantRecycleDays }}</div>
        <div v-if="serverWarningText('dormantRecycleDays')" class="field-warning">{{ serverWarningText('dormantRecycleDays') }}</div>
        <div class="small muted" style="margin-top: 4px">
          选「N 天后回收」时填 1–3650 天；选「只提醒」时保存为 0，不会把客户放回公海
        </div>
      </div>
      <div class="grid grid-2" style="margin-top: 14px; gap: 10px">
        <button type="button" class="switch-row" :class="{ on: form.wakeWecomEnabled }"
                @click="form.wakeWecomEnabled = !form.wakeWecomEnabled">
          <span class="switch" :class="{ on: form.wakeWecomEnabled }"><i></i></span>
          <span class="switch-text">
            <b>企微自动触达</b>
            <em class="small muted">识别到沉睡时，自动给已绑定企微的家长发一条唤醒消息</em>
          </span>
        </button>
        <button type="button" class="switch-row" :class="{ on: form.wakeSmsEnabled }"
                @click="form.wakeSmsEnabled = !form.wakeSmsEnabled">
          <span class="switch" :class="{ on: form.wakeSmsEnabled }"><i></i></span>
          <span class="switch-text">
            <b>短信自动触达</b>
            <em class="small muted">识别到沉睡时，自动给家长手机号发一条唤醒短信（需先配置短信）</em>
          </span>
        </button>
      </div>
      <div class="info-line" style="margin-top: 12px">
        站内待办与话术推荐默认开启，可在「沉睡客户」页一键唤醒或忽略；自动触达只在第一次识别到沉睡时发送一次，避免重复打扰家长。
      </div>
      <div class="info-line" style="margin-top: 8px">
        当前策略：企微自动触达{{ form.wakeWecomEnabled ? '已开启' : '关闭' }} · 短信自动触达{{ form.wakeSmsEnabled ? '已开启' : '关闭' }} ·
        {{ recycleMode === 'days' ? '沉睡满 ' + form.dormantRecycleDays + ' 天回收公海' : '只提醒，不回收公海' }}
      </div>
      <div v-if="dormantOnlyRemind" class="info-line" style="margin-top: 8px">
        当前仅提醒，不会自动触达/回收
      </div>
    </div>


    <div class="card" style="margin-top: 16px" id="set-attendance-rules">
      <div class="card-title">考勤规则</div>
      <div class="small muted" style="margin-top: 4px">
        点名时按下面的容差提示迟到异常；系统每天在设定时间扫一遍当天考勤，
        把「缺勤未请假」与「迟到超过容差」的记录生成老师待办。
      </div>
      <div class="field-row" style="margin-top: 16px">
        <div class="field">
          <label>迟到容差（分钟）</label>
          <input id="f-attendanceLateToleranceMinutes" v-model.number="form.attendanceLateToleranceMinutes" type="number" min="0" max="240" class="input"
                 :class="{ 'input-invalid': settingsErrors.attendanceLateToleranceMinutes }"
                 @blur="validateSettingsField('attendanceLateToleranceMinutes')" />
          <div v-if="settingsErrors.attendanceLateToleranceMinutes" class="field-error">{{ settingsErrors.attendanceLateToleranceMinutes }}</div>
          <div v-if="serverWarningText('attendanceLateToleranceMinutes')" class="field-warning">{{ serverWarningText('attendanceLateToleranceMinutes') }}</div>
          <div class="small muted" style="margin-top: 4px">迟到超过这个分钟数才算异常（0–240）；填 0 表示只要有迟到就提醒</div>
        </div>
        <div class="field">
          <label>每日扫描时间</label>
          <input id="f-attendanceScanTime" v-model="form.attendanceScanTime" type="time" class="input"
                 :class="{ 'input-invalid': settingsErrors.attendanceScanTime }"
                 @blur="validateSettingsField('attendanceScanTime')" />
          <div v-if="settingsErrors.attendanceScanTime" class="field-error">{{ settingsErrors.attendanceScanTime }}</div>
          <div v-if="serverWarningText('attendanceScanTime')" class="field-warning">{{ serverWarningText('attendanceScanTime') }}</div>
          <div class="small muted" style="margin-top: 4px">
            默认 20:30；当天漏扫可在「班级与排课」的点名抽屉里手动补跑
          </div>
        </div>
      </div>
      <div class="grid grid-2" style="margin-top: 14px; gap: 10px">
        <button type="button" class="switch-row" :class="{ on: form.attendanceAbsentNoticeEnabled }"
                @click="form.attendanceAbsentNoticeEnabled = !form.attendanceAbsentNoticeEnabled">
          <span class="switch" :class="{ on: form.attendanceAbsentNoticeEnabled }"><i></i></span>
          <span class="switch-text">
            <b>缺勤未请假提醒</b>
            <em class="small muted">学员缺勤且当天没有请假记录时，给老师生成一条核实待办</em>
          </span>
        </button>
      </div>
      <div class="info-line" style="margin-top: 12px">
        当前策略：迟到超过 {{ form.attendanceLateToleranceMinutes ?? 15 }} 分钟算异常 ·
        缺勤未请假提醒{{ form.attendanceAbsentNoticeEnabled ? '已开启' : '关闭' }} ·
        每天 {{ form.attendanceScanTime || '20:30' }} 自动扫描
      </div>
    </div>

        </div>
        <div v-show="activeTab === 'pay'" class="tab-panel" role="tabpanel" aria-label="收款与支付" data-tab-panel="pay">
    <div class="card" style="margin-top: 16px" id="set-pay-overview">
      <div class="card-title">两套收款配置，别改错地方</div>
      <div class="pay-compare">
        <div class="info-tile">
          <b>家长端在线支付</b>
          <p>家长在 H5、报名商城自助付款；机构级一套，微信 v2 与支付宝各自启停。</p>
          <p class="small muted">常见缺口：启用后未填 AppID、商户号、API 密钥，或支付宝公钥缺失导致无法验签。</p>
        </div>
        <div class="info-tile">
          <b>前台扫码收款</b>
          <p>前台老师在 PC 收款、线下扫码与日结对账；按校区各一套，支持微信支付 APIv3 与支付宝（校区支付宝配置）。</p>
          <p class="small muted">常见缺口：微信 AppID / 商户号 / 商户证书序列号 / 商户私钥 / APIv3 密钥 / 微信支付公钥（+公钥 ID）；支付宝 AppID / 应用私钥 / 支付宝公钥。</p>
        </div>
      </div>
      <div class="small muted" style="margin-top: 10px">
        两套配置互不覆盖：家长端改的是机构级商户凭证，前台扫码改的是当前选中校区；保存与自检也分别进行。
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-pay">
      <div class="row">
        <div>
          <div class="card-title">
            家长端在线支付
            <span v-if="unitDirtyCount('payment-v2')" class="dirty-badge">已修改 {{ unitDirtyCount('payment-v2') }} 项</span>
            <span class="scope-tag">家长端 H5 / 报名商城 · 机构级</span>
          </div>
          <div class="small muted" style="margin-top: 4px">
            谁在用：家长在 H5 与报名商城自助下单付款（微信 v2 / 支付宝）；机构所有校区共用这一套凭证。
            AppID / 商户号 / 回调地址留空保存即清除（启用渠道时必填）；密钥留空表示不修改，勾选「清除」才会删除。
          </div>
        </div>
        <span class="spacer"></span>
        <span v-if="paymentLoaded" class="tag" :class="paymentStatusTone">{{ paymentStatusText }}</span>
        <button class="btn btn-sm" :disabled="paymentLoading" @click="reloadUnit('payment-v2')">
          {{ paymentLoading ? '读取中…' : '重新读取' }}
        </button>
      </div>
      <div class="info-line" style="margin-top: 10px">
        {{ paymentMissingText }}
      </div>

      <div v-if="unitStatus['payment-v2'] === 'error'" class="unit-error">
        读取失败：{{ unitLoadError['payment-v2'] }}。保存已禁用，避免用空表单覆盖线上凭证。
        <button class="btn btn-sm" type="button" @click="reloadUnit('payment-v2')">重试读取</button>
      </div>
      <div v-if="paymentError" class="pay-error">{{ paymentError }}</div>

      <div class="pay-grid" style="margin-top: 14px">
        <section class="pay-channel">
          <button type="button" class="switch-row" :class="{ on: paymentForm.wechat.enabled }"
                  @click="paymentForm.wechat.enabled = !paymentForm.wechat.enabled">
            <span class="switch" :class="{ on: paymentForm.wechat.enabled }"><i></i></span>
            <span class="switch-text">
              <b>微信支付</b>
              <em class="small muted">{{ wechatStatusText }}</em>
            </span>
          </button>
          <div class="field-row" style="margin-top: 12px">
            <div class="field">
              <label>微信 AppID</label>
              <input id="f-wechatAppId" v-model.trim="paymentForm.wechat.appId" class="input"
                     :class="{ 'input-invalid': paymentErrors.wechatAppId }"
                     @blur="validatePaymentField('wechatAppId')"
                     placeholder="公众号 / 开放平台 AppID" />
              <div v-if="paymentErrors.wechatAppId" class="field-error">{{ paymentErrors.wechatAppId }}</div>
              <div v-else class="small muted">可留空（保存即清除）；启用微信支付时必须填写</div>
            </div>
            <div class="field">
              <label>微信商户号（mchId）</label>
              <input id="f-wechatMchId" v-model.trim="paymentForm.wechat.mchId" class="input"
                     :class="{ 'input-invalid': paymentErrors.wechatMchId }"
                     @blur="validatePaymentField('wechatMchId')"
                     placeholder="如 1600000000" />
              <div v-if="paymentErrors.wechatMchId" class="field-error">{{ paymentErrors.wechatMchId }}</div>
              <div v-else class="small muted">可留空（保存即清除）；启用时必须填写，6–32 位数字</div>
            </div>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>API 密钥（v2）</label>
            <input id="f-wechatApiKey" v-model="paymentForm.wechat.apiKey" type="password" class="input secret-input"
                   :class="{ 'input-invalid': paymentErrors.wechatApiKey }"
                   autocomplete="new-password" spellcheck="false"
                   :placeholder="paymentForm.wechat.apiKeyFilled ? '已配置，留空不修改' : '请输入微信支付 API 密钥'" />
            <div v-if="paymentErrors.wechatApiKey" class="field-error">{{ paymentErrors.wechatApiKey }}</div>
            <div class="small muted">
              {{ paymentForm.wechat.apiKeyFilled ? '服务端已保存 API 密钥；留空不修改，输入新值则覆盖。' : '尚未保存 API 密钥。' }}
            </div>
            <label v-if="paymentForm.wechat.apiKeyFilled" class="clear-flag">
              <input v-model="paymentForm.wechat.clearApiKey" type="checkbox" />
              清除已保存的 API 密钥（保存后需重新填写才能收款）
            </label>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>自定义回调地址（可选）</label>
            <input id="f-wechatNotifyUrl" v-model.trim="paymentForm.wechat.notifyUrl" class="input mono"
                   :class="{ 'input-invalid': paymentErrors.wechatNotifyUrl }"
                   @blur="validatePaymentField('wechatNotifyUrl')"
                   placeholder="留空使用内置默认地址" />
            <div v-if="paymentErrors.wechatNotifyUrl" class="field-error">{{ paymentErrors.wechatNotifyUrl }}</div>
            <div class="small muted">
              留空保存即清除自定义回调，改用内置地址；需为 http(s) 开头的公网地址，生产环境请使用 HTTPS。
            </div>
          </div>
          <div class="callback-box">
            <div class="small"><b>回调路径：</b><span class="mono">/api/payments/notify/WECHAT</span></div>
            <div class="callback-url">{{ callbackUrl('wechat') }}</div>
          </div>
        </section>

        <section class="pay-channel">
          <button type="button" class="switch-row" :class="{ on: paymentForm.alipay.enabled }"
                  @click="paymentForm.alipay.enabled = !paymentForm.alipay.enabled">
            <span class="switch" :class="{ on: paymentForm.alipay.enabled }"><i></i></span>
            <span class="switch-text">
              <b>支付宝</b>
              <em class="small muted">{{ alipayStatusText }}</em>
            </span>
          </button>
          <div class="field" style="margin-top: 12px">
            <label>支付宝应用 AppID</label>
            <input id="f-alipayAppId" v-model.trim="paymentForm.alipay.appId" class="input"
                   :class="{ 'input-invalid': paymentErrors.alipayAppId }"
                   @blur="validatePaymentField('alipayAppId')"
                   placeholder="如 2021000000000000" />
            <div v-if="paymentErrors.alipayAppId" class="field-error">{{ paymentErrors.alipayAppId }}</div>
            <div v-else class="small muted">可留空（保存即清除）；启用支付宝时必须填写</div>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>应用私钥</label>
            <textarea id="f-alipayPrivateKey" v-model="paymentForm.alipay.privateKey" rows="2" class="textarea secret-input"
                      :class="{ 'input-invalid': paymentErrors.alipayPrivateKey }"
                      autocomplete="new-password" spellcheck="false"
                      :placeholder="paymentForm.alipay.privateKeyFilled ? '已配置，留空不修改' : '请输入应用私钥（RSA2）'"></textarea>
            <div v-if="paymentErrors.alipayPrivateKey" class="field-error">{{ paymentErrors.alipayPrivateKey }}</div>
            <div class="small muted">
              {{ paymentForm.alipay.privateKeyFilled ? '服务端已保存应用私钥；留空不修改。' : '尚未保存应用私钥。' }}
            </div>
            <label v-if="paymentForm.alipay.privateKeyFilled" class="clear-flag">
              <input v-model="paymentForm.alipay.clearPrivateKey" type="checkbox" />
              清除已保存的应用私钥（保存后需重新填写才能收款）
            </label>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>支付宝公钥</label>
            <textarea v-model="paymentForm.alipay.publicKey" rows="2" class="textarea secret-input"
                      autocomplete="new-password" spellcheck="false"
                      :placeholder="paymentForm.alipay.publicKeyFilled ? '已配置，留空不修改' : '请输入支付宝公钥（用于回调验签）'"></textarea>
            <div class="small muted">
              {{ paymentForm.alipay.publicKeyFilled ? '服务端已保存支付宝公钥；留空不修改。' : '未配置支付宝公钥时，支付回调无法验签入账。' }}
            </div>
            <label v-if="paymentForm.alipay.publicKeyFilled" class="clear-flag">
              <input v-model="paymentForm.alipay.clearPublicKey" type="checkbox" />
              清除已保存的支付宝公钥
            </label>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>自定义回调地址（可选）</label>
            <input id="f-alipayNotifyUrl" v-model.trim="paymentForm.alipay.notifyUrl" class="input mono"
                   :class="{ 'input-invalid': paymentErrors.alipayNotifyUrl }"
                   @blur="validatePaymentField('alipayNotifyUrl')"
                   placeholder="留空使用内置默认地址" />
            <div v-if="paymentErrors.alipayNotifyUrl" class="field-error">{{ paymentErrors.alipayNotifyUrl }}</div>
            <div class="small muted">
              留空保存即清除自定义回调，改用内置地址；需为 http(s) 开头的公网地址，生产环境请使用 HTTPS。
            </div>
          </div>
          <div class="callback-box">
            <div class="small"><b>回调路径：</b><span class="mono">/api/payments/notify/ALIPAY</span></div>
            <div class="callback-url">{{ callbackUrl('alipay') }}</div>
          </div>
        </section>
      </div>

      <div class="info-line" style="margin-top: 10px">
        状态仅表示开关与凭证是否完整，不等于已完成真实渠道联网交易；保存后可用一笔小额订单验证下单与回调。
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-v3">
      <div class="row">
        <div>
          <div class="card-title">
            前台扫码收款（微信支付）
            <span v-if="unitDirtyCount('pay-v3')" class="dirty-badge">已修改 {{ unitDirtyCount('pay-v3') }} 项</span>
            <span class="scope-tag">前台收款 / 线下扫码 · 按校区</span>
          </div>
          <div class="small muted" style="margin-top: 4px">
            谁在用：前台老师在 PC 收款、线下扫码与 T+1 对账；按校区独立一套商户号，共 14 项配置，总部与各校区互不影响。
            接口使用微信支付 APIv3；私钥与 APIv3 密钥只写不读，页面仅回显掩码。
          </div>
        </div>
        <span class="spacer"></span>
        <select :value="v3CampusId" class="select" style="width: 150px" @change="onV3CampusChange">
          <option :value="0">总部</option>
          <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
        <span v-if="v3Loaded" class="tag" :class="v3Form.ready ? 'tag-jade' : 'tag-plain'">
          {{ v3Form.configured ? (v3Form.ready ? '可下单' : '未就绪') : '未配置' }}
        </span>
        <button class="btn btn-sm" :disabled="v3Loading" @click="reloadUnit('pay-v3')">
          {{ v3Loading ? '读取中…' : '重新读取' }}
        </button>
        <button class="btn btn-sm" :disabled="v3Checking" @click="checkV3Config">
          {{ v3Checking ? '自检中…' : '逐校区自检' }}
        </button>
        <button v-if="v3CampusId !== 0" class="btn btn-sm" :disabled="v3Copying" @click="copyV3FromHq">
          {{ v3Copying ? '复制中…' : '从总部复制' }}
        </button>
        <button class="btn btn-sm btn-ghost" type="button" :aria-expanded="!v3Collapsed"
                @click="v3Collapsed = !v3Collapsed">
          {{ v3Collapsed ? '展开配置（14 项）' : '收起配置' }}
        </button>
      </div>

      <div class="info-line" style="margin-top: 10px">
        {{ v3MissingText }}
      </div>

      <div v-if="v3Collapsed" class="small muted" style="margin-top: 8px">
        已折叠 · {{ v3CampusId === 0 ? '总部' : (v3Form.campusName || '当前校区') }} · 14 项商户配置{{ v3Form.enabled ? ' · 已启用' : ' · 未启用' }}
      </div>
      <div v-show="!v3Collapsed">

      <div v-if="unitStatus['pay-v3'] === 'error'" class="unit-error">
        读取失败：{{ unitLoadError['pay-v3'] }}。保存已禁用，避免把默认值写回该校区商户配置。
        <button class="btn btn-sm" type="button" @click="reloadUnit('pay-v3')">重试读取</button>
      </div>
      <div v-if="v3Info" class="info-line" style="margin-top: 10px">{{ v3Info }}</div>
      <div v-if="unitSaveError['pay-v3']" class="pay-error">{{ unitSaveError['pay-v3'] }}</div>
      <div v-if="v3Error" class="pay-error">{{ v3Error }}</div>
      <div v-else-if="v3Form.selfCheck && !v3Form.selfCheck.ok" class="pay-error">
        自检未通过：{{ v3Form.selfCheck.message }}
      </div>
      <div v-else-if="v3CheckResult" class="info-line" style="margin-top: 8px">
        {{ v3CheckResult.campusName }}自检：{{ v3CheckResult.message }}
      </div>

      <div class="field-row" style="margin-top: 14px">
        <div class="field">
          <label>启用微信支付</label>
          <select v-model="v3Form.enabled" class="select">
            <option :value="true">启用</option>
            <option :value="false">关闭</option>
          </select>
        </div>
        <div class="field">
          <label>公众号 / 小程序 AppID</label>
          <input v-model.trim="v3Form.appId" class="input" placeholder="JSAPI 必填" />
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>商户号 mchId</label>
          <input v-model.trim="v3Form.mchId" class="input" placeholder="如 1600000000" />
        </div>
        <div class="field">
          <label>商户证书序列号</label>
          <input v-model.trim="v3Form.serialNo" class="input" placeholder="API 证书中的 serial_no" />
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>商户 API 私钥</label>
          <textarea v-model="v3Form.privateKey" rows="3" class="textarea secret-input"
                    autocomplete="new-password" spellcheck="false"
                    :placeholder="v3Form.privateKeyFromEnv ? '由环境变量提供，不可在此修改'
                      : (v3Form.hasPrivateKey ? '已配置（' + v3Form.privateKeyMasked + '），留空保持不变' : '粘贴 apiclient_key.pem 内容')"></textarea>
          <div class="small muted">只写不读：保存后不再回显原文，接口仅返回是否已配置。</div>
        </div>
        <div class="field">
          <label>APIv3 密钥（32 字节）</label>
          <textarea v-model="v3Form.apiV3Key" rows="3" class="textarea secret-input"
                    autocomplete="new-password" spellcheck="false"
                    :placeholder="v3Form.apiV3KeyFromEnv ? '由环境变量提供，不可在此修改'
                      : (v3Form.hasApiV3Key ? '已配置（' + v3Form.apiV3KeyMasked + '），留空保持不变' : '请输入 32 字节 APIv3 密钥')"></textarea>
          <div class="small muted">不是 APIv2 密钥，也不是 32 位十六进制。</div>
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>微信支付公钥（验签用，推荐）</label>
          <textarea v-model="v3Form.platformCert" rows="3" class="textarea secret-input"
                    :placeholder="v3Form.platformCertFromEnv ? '由环境变量提供'
                      : '粘贴微信支付公钥 pub_key.pem 内容（BEGIN PUBLIC KEY）'"></textarea>
          <div class="small muted">
            新商户号默认「微信支付公钥」模式：商户平台 → API 安全 → 微信支付公钥，申请并下载 pub_key.pem 与公钥 ID 后粘贴到这里。
            平台证书仅老系统兼容（5 年过期，需 CertificateDownloader.jar 或 /v3/certificates 下载轮换），新接入无需准备。
          </div>
        </div>
        <div class="field">
          <label>微信支付公钥 ID（PUB_KEY_ID_...）</label>
          <input v-model.trim="v3Form.publicKeyId" class="input mono" placeholder="如 PUB_KEY_ID_0112345678901234" />
          <div class="small muted">与微信支付公钥成对填写；回调签名头 Wechatpay-Serial 会带此公钥 ID。老平台证书模式留空。</div>
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>支付回调地址</label>
          <input id="f-v3-notifyUrl" v-model.trim="v3Form.notifyUrl" class="input"
                 :class="{ 'input-invalid': v3Errors.notifyUrl }" @blur="validateV3Field('notifyUrl')"
                 placeholder="https://域名/api/pay/notify/wechat" />
          <div v-if="v3Errors.notifyUrl" class="field-error">{{ v3Errors.notifyUrl }}</div>
        </div>
        <div class="field">
          <label>退款回调地址</label>
          <input id="f-v3-refundNotifyUrl" v-model.trim="v3Form.refundNotifyUrl" class="input"
                 :class="{ 'input-invalid': v3Errors.refundNotifyUrl }" @blur="validateV3Field('refundNotifyUrl')"
                 placeholder="https://域名/api/pay/notify/wechat/refund" />
          <div v-if="v3Errors.refundNotifyUrl" class="field-error">{{ v3Errors.refundNotifyUrl }}</div>
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>H5 支付授权域名</label>
          <input id="f-v3-h5Domain" v-model.trim="v3Form.h5Domain" class="input"
                 :class="{ 'input-invalid': v3Errors.h5Domain }" @blur="validateV3Field('h5Domain')"
                 placeholder="如 pay.example.com" />
          <div v-if="v3Errors.h5Domain" class="field-error">{{ v3Errors.h5Domain }}</div>
        </div>
        <div class="field">
          <label>收银台商户简称</label>
          <input v-model.trim="v3Form.brandName" class="input" placeholder="展示给家长的商户简称" />
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>自动日结</label>
          <select v-model="v3Form.reconcileEnabled" class="select">
            <option :value="true">开启</option>
            <option :value="false">关闭</option>
          </select>
        </div>
        <div class="field">
          <label>日结执行时间（cron 或 HH:mm）</label>
          <input v-model.trim="v3Form.reconcileCron" class="input" placeholder="0 0 10 * * ? 或 10:00" />
        </div>
        <div class="field">
          <label>线下收款登记</label>
          <select v-model="v3Form.offlineEnabled" class="select">
            <option :value="true">允许</option>
            <option :value="false">关闭</option>
          </select>
        </div>
      </div>

      <div v-if="v3Form.mockAvailable" class="field" style="margin-top: 10px">
        <label>模拟支付（仅本地 profile 生效）</label>
        <select v-model="v3Form.mockEnabled" class="select">
          <option :value="false">关闭</option>
          <option :value="true">开启（不产生真实资金流水）</option>
        </select>
      </div>

      <div class="small muted" style="margin-top: 12px">
        保存时做连通性自检：用该配置查询一笔不存在的订单，返回 ORDER_NOT_EXIST 视为可用；自检失败会强制关闭支付入口并提示原因。
      </div>
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-alipay">
      <div class="row">
        <div>
          <div class="card-title">
            前台扫码收款（支付宝）
            <span v-if="unitDirtyCount('pay-alipay')" class="dirty-badge">已修改 {{ unitDirtyCount('pay-alipay') }} 项</span>
            <span class="scope-tag">前台收款 / 手机网站 · 按校区</span>
          </div>
          <div class="small muted" style="margin-top: 4px">
            谁在用：前台老师在 PC 用支付宝收款码收款，家长手机浏览器走支付宝手机网站支付，T+1 支付宝账单对账与退款；按校区独立一套支付宝应用，总部与各校区互不影响。
            应用私钥只写不读，页面仅回显掩码；支付宝公钥用于回调验签。
          </div>
        </div>
        <span class="spacer"></span>
        <select :value="alipayCampusId" class="select" style="width: 150px" @change="onAlipayCampusChange">
          <option :value="0">总部</option>
          <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
        <span v-if="alipayLoaded" class="tag" :class="alipayForm.ready ? 'tag-jade' : 'tag-plain'">
          {{ alipayForm.configured ? (alipayForm.ready ? '可下单' : '未就绪') : '未配置' }}
        </span>
        <button class="btn btn-sm" :disabled="alipayLoading" @click="reloadUnit('pay-alipay')">
          {{ alipayLoading ? '读取中…' : '重新读取' }}
        </button>
        <button class="btn btn-sm" :disabled="alipayChecking" @click="checkAlipayConfig">
          {{ alipayChecking ? '自检中…' : '逐校区自检' }}
        </button>
        <button v-if="alipayCampusId !== 0" class="btn btn-sm" :disabled="alipayCopying" @click="copyAlipayFromHq">
          {{ alipayCopying ? '复制中…' : '从总部复制' }}
        </button>
        <button class="btn btn-sm btn-ghost" type="button" :aria-expanded="!alipayCollapsed"
                @click="alipayCollapsed = !alipayCollapsed">
          {{ alipayCollapsed ? '展开配置' : '收起配置' }}
        </button>
      </div>

      <div class="info-line" style="margin-top: 10px">
        {{ alipayMissingText }}
      </div>

      <div v-if="alipayCollapsed" class="small muted" style="margin-top: 8px">
        已折叠 · {{ alipayCampusId === 0 ? '总部' : (alipayForm.campusName || '当前校区') }} · 支付宝应用配置{{ alipayForm.enabled ? ' · 已启用' : ' · 未启用' }}
      </div>
      <div v-show="!alipayCollapsed">

      <div v-if="unitStatus['pay-alipay'] === 'error'" class="unit-error">
        读取失败：{{ unitLoadError['pay-alipay'] }}。保存已禁用，避免把默认值写回该校区支付宝配置。
        <button class="btn btn-sm" type="button" @click="reloadUnit('pay-alipay')">重试读取</button>
      </div>
      <div v-if="alipayInfo" class="info-line" style="margin-top: 10px">{{ alipayInfo }}</div>
      <div v-if="unitSaveError['pay-alipay']" class="pay-error">{{ unitSaveError['pay-alipay'] }}</div>
      <div v-if="alipayError" class="pay-error">{{ alipayError }}</div>
      <div v-else-if="alipayForm.selfCheck && !alipayForm.selfCheck.ok" class="pay-error">
        自检未通过：{{ alipayForm.selfCheck.message }}
      </div>
      <div v-else-if="alipayCheckResult" class="info-line" style="margin-top: 8px">
        {{ alipayCheckResult.campusName }}自检：{{ alipayCheckResult.message }}
      </div>

      <div class="field-row" style="margin-top: 14px">
        <div class="field">
          <label>启用支付宝</label>
          <select v-model="alipayForm.enabled" class="select">
            <option :value="true">启用</option>
            <option :value="false">关闭</option>
          </select>
        </div>
        <div class="field">
          <label>支付宝应用 AppID</label>
          <input v-model.trim="alipayForm.appId" class="input" placeholder="如 2021000000000000" />
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>应用私钥（RSA2）</label>
          <textarea v-model="alipayForm.privateKey" rows="3" class="textarea secret-input"
                    autocomplete="new-password" spellcheck="false"
                    :placeholder="alipayForm.hasPrivateKey ? '已配置（' + alipayForm.privateKeyMasked + '），留空保持不变' : '粘贴支付宝应用私钥（RSA2，PKCS#8）'"></textarea>
          <div class="small muted">只写不读：保存后不再回显原文，接口仅返回是否已配置。</div>
        </div>
        <div class="field">
          <label>支付宝公钥（验签用）</label>
          <textarea v-model="alipayForm.publicKey" rows="3" class="textarea secret-input"
                    autocomplete="new-password" spellcheck="false"
                    placeholder="粘贴支付宝公钥（RSA2，开放平台下载）"></textarea>
          <div class="small muted">用于支付回调验签；未配置时无法接收支付宝回调。</div>
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>支付回调地址</label>
          <input id="f-alipay-notifyUrl" v-model.trim="alipayForm.notifyUrl" class="input"
                 :class="{ 'input-invalid': alipayErrors.notifyUrl }" @blur="validateAlipayField('notifyUrl')"
                 placeholder="https://域名/api/pay/notify/alipay" />
          <div v-if="alipayErrors.notifyUrl" class="field-error">{{ alipayErrors.notifyUrl }}</div>
          <div v-else class="small muted">留空使用默认回调：{{ alipayForm.effectiveNotifyUrl || 'https://域名/api/pay/notify/alipay' }}</div>
        </div>
        <div class="field">
          <label>收银台商户简称（可选）</label>
          <input v-model.trim="alipayForm.brandName" class="input" placeholder="展示给家长的商户简称" />
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>自动日结</label>
          <select v-model="alipayForm.reconcileEnabled" class="select">
            <option :value="true">开启</option>
            <option :value="false">关闭</option>
          </select>
        </div>
        <div class="field">
          <label>日结执行时间（cron 或 HH:mm）</label>
          <input v-model.trim="alipayForm.reconcileCron" class="input" placeholder="0 0 10 * * ? 或 10:00" />
        </div>
      </div>

      <div v-if="alipayForm.mockAvailable" class="field" style="margin-top: 10px">
        <label>模拟支付（仅本地 profile 生效）</label>
        <select v-model="alipayForm.mockEnabled" class="select">
          <option :value="false">关闭</option>
          <option :value="true">开启（不产生真实资金流水）</option>
        </select>
      </div>

      <div class="small muted" style="margin-top: 12px">
        保存时做连通性自检：用该配置查询一笔不存在的支付宝订单，返回交易不存在（ACQ.TRADE_NOT_EXIST）视为可用；自检失败会强制关闭该校区支付宝入口并提示原因。
      </div>
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-contract">
      <div class="row">
        <div>
          <div class="card-title">
            合同模板
            <span v-if="unitDirtyCount('contract')" class="dirty-badge">已修改 {{ unitDirtyCount('contract') }} 项</span>
            <span class="scope-tag">保存单元：未签合同模板</span>
          </div>
          <div class="small muted" style="margin-top: 4px">
            对应机构设置 org_setting.contract_template；支持 HTML 与下列占位符，保存后新生成 / 刷新的未签合同使用最新模板。
          </div>
        </div>
        <span class="spacer"></span>
        <span class="tag" :class="contractForm.configured ? 'tag-jade' : 'tag-plain'">
          {{ contractLoading ? '读取中…' : (contractForm.configured ? '已自定义' : '使用内置默认模板') }}
        </span>
        <button class="btn btn-sm" :disabled="contractLoading" @click="reloadUnit('contract')">
          {{ contractLoading ? '读取中…' : '重新读取' }}
        </button>
        <button class="btn btn-sm btn-ghost" type="button" :aria-expanded="!contractCollapsed"
                @click="contractCollapsed = !contractCollapsed">
          {{ contractCollapsed ? '展开编辑' : '收起编辑' }}
        </button>
      </div>
      <div v-if="contractCollapsed" class="small muted" style="margin-top: 8px">
        已折叠 · {{ contractForm.configured ? '当前使用自定义模板' : '当前使用内置默认模板' }} · 修改会影响新生成或刷新的未签合同
      </div>
      <div v-show="!contractCollapsed">

      <div v-if="unitStatus['contract'] === 'error'" class="unit-error">
        读取失败：{{ unitLoadError['contract'] }}。保存已禁用，避免空内容覆盖自定义模板。
        <button class="btn btn-sm" type="button" @click="reloadUnit('contract')">重试读取</button>
      </div>
      <div v-if="contractError" class="pay-error">{{ contractError }}</div>
      <div class="placeholder-list" style="margin-top: 12px">
        <span class="small muted">可用占位符：</span>
        <code v-for="token in contractTokens" :key="token">{{ token }}</code>
      </div>
      <div v-if="contractUnknown.length" class="pay-error" style="margin-top: 8px">
        未识别占位符：{{ contractUnknownText }}；请改用上方清单中的变量后再保存（保存按钮已禁用）。
      </div>
      <div class="field" style="margin-top: 10px">
        <label>模板内容（HTML）</label>
        <textarea id="f-contract-content" v-model="contractForm.content" rows="14" class="textarea contract-editor"
                  :class="{ 'input-invalid': contractErrors.content }"
                  spellcheck="false" placeholder="留空并保存可恢复系统内置合同模板"></textarea>
        <div v-if="contractErrors.content" class="field-error">{{ contractErrors.content }}</div>
        <div class="small muted">
          留空保存即恢复内置默认模板；已签署合同不受模板修改影响。未识别的占位符生成合同时会显示为“—”。
          当前 {{ (contractForm.content || '').length }} / {{ CONTRACT_MAX_LENGTH }} 字符（受机构设置字段长度限制）。
        </div>
      </div>
      </div>
    </div>


        </div>
        <div v-show="activeTab === 'access'" class="tab-panel" role="tabpanel" aria-label="权限与角色" data-tab-panel="access">
    <div class="card" style="margin-top: 16px" id="set-perm">
      <div class="row">
        <div class="card-title" style="margin: 0">
          角色中心
          <span v-if="unitDirtyCount('role-perm')" class="dirty-badge">菜单/字段已改 {{ unitDirtyCount('role-perm') }} 项</span>
          <span v-if="unitDirtyCount('action-perms')" class="dirty-badge">动作已改 {{ unitDirtyCount('action-perms') }} 项</span>
        </div>
        <span class="spacer"></span>
        <span class="small muted">同一角色的菜单、字段与动作同页维护、一起保存；新增角色后到「角色与员工」给员工分配角色</span>
      </div>
      <div v-if="unitStatus['role-perm'] === 'error' || unitStatus['action-perms'] === 'error'" class="unit-error">
        {{ unitStatus['role-perm'] === 'error' ? '权限配置' : '动作权限' }}读取失败：
        {{ unitStatus['role-perm'] === 'error' ? unitLoadError['role-perm'] : unitLoadError['action-perms'] }}。对应保存已禁用，避免把权限覆盖为空。
        <button class="btn btn-sm" type="button"
                @click="reloadUnit(unitStatus['role-perm'] === 'error' ? 'role-perm' : 'action-perms')">重试读取</button>
      </div>
      <div class="small muted" style="margin-top: 4px">
        校长与平台管理员始终拥有全部菜单与字段，不可编辑；菜单与字段在下次登录或刷新后生效。
        菜单只按本页勾选结果展示，不再做第二层角色过滤；动作权限对校长也可调整，但「改权限配置」「改角色」不能关闭，避免把机构锁死。
      </div>

      <div class="role-grid" style="margin-top: 14px">
        <div class="field">
          <label>选择角色</label>
          <select :value="permRole" class="input" @change="onPermRoleChange">
            <option v-for="(cfg, role) in permRoles" :key="role" :value="role">
              {{ cfg.label }}（{{ role }}）{{ cfg.builtin ? ' · 全量' : '' }}
            </option>
          </select>
        </div>
        <div class="field">
          <label>新建自定义角色</label>
          <div class="row" style="gap: 8px">
            <input v-model.trim="newRole" class="input" placeholder="如 CAMPUS_MANAGER" />
            <button class="btn btn-sm" :disabled="permSaving" @click="addRole">新增角色</button>
          </div>
          <div class="small muted" style="margin-top: 4px">字母开头，可含数字与下划线，最多 20 位</div>
        </div>
      </div>

      <div v-if="permForm.builtin" class="info-line" style="margin-top: 12px">
        校长与平台管理员默认拥有全部菜单、导出与敏感字段权限，无需配置；动作权限仍可按下表调整。
      </div>

      <template v-else>
        <div class="perm-block">
          <div class="perm-block-title">菜单可见</div>
          <div class="row" style="gap: 8px; flex-wrap: wrap; margin-top: 8px">
            <span class="small muted">
              已选 {{ permForm.menus.length }} / {{ permMenus.length }} 个菜单；勾选哪些，该角色登录后就只看到并进入哪些菜单
            </span>
            <span class="spacer"></span>
            <button type="button" class="btn btn-sm" @click="toggleAllMenusChecked(true)">全选</button>
            <button type="button" class="btn btn-sm" @click="toggleAllMenusChecked(false)">清空</button>
          </div>
          <div class="small muted" style="margin-top: 4px">
            工作台为登录默认页始终可见；保存后该角色的账号下次登录或刷新后生效，不勾选任何菜单时保存后仅可见工作台。
          </div>
          <div v-if="permErrors.menus" class="field-error">{{ permErrors.menus }}</div>
          <div class="perm-menu-groups">
            <label class="perm-menu-item perm-menu-all">
              <input type="checkbox" :checked="permMenuAllSelected" :indeterminate.prop="permMenuPartSelected"
                     @change="toggleAllMenusChecked($event.target.checked)" />
              <b>全选（{{ permForm.menus.length }} / {{ permMenus.length }}）</b>
            </label>
            <div v-for="group in permMenuGroups" :key="group.title" class="perm-menu-group">
              <label class="perm-menu-group-head">
                <input type="checkbox" :checked="menuGroupAll(group.items)" :indeterminate.prop="menuGroupPart(group.items)"
                       @change="toggleMenuGroup(group.items, $event.target.checked)" />
                <b>{{ group.title }}</b>
                <span class="small muted">{{ menuGroupCount(group.items) }} / {{ group.items.length }}</span>
              </label>
              <div class="perm-menus">
                <label v-for="menu in group.items" :key="menu.path" class="perm-menu-item"
                       :class="{ 'is-locked': menu.path === '/pc/dashboard' }">
                  <input v-model="permForm.menus" type="checkbox" :value="menu.path"
                         :disabled="menu.path === '/pc/dashboard'" />
                  <span>{{ menu.label }}</span>
                </label>
              </div>
            </div>
          </div>
        </div>

        <div class="perm-block">
          <div class="perm-block-title">字段与导出</div>
          <div class="perm-switches" style="margin-top: 8px">
            <button type="button" class="switch-row" :class="{ on: permForm.export }"
                    @click="permForm.export = !permForm.export">
              <span class="switch" :class="{ on: permForm.export }"><i></i></span>
              <span class="switch-text">
                <b>允许导出报表</b>
                <em class="small muted">关闭后该角色调用报表 / 课酬导出接口会收到 403 提示</em>
              </span>
            </button>
            <button type="button" class="switch-row" :class="{ on: permForm.studentPhone }"
                    @click="permForm.studentPhone = !permForm.studentPhone">
              <span class="switch" :class="{ on: permForm.studentPhone }"><i></i></span>
              <span class="switch-text">
                <b>可看家长手机号</b>
                <em class="small muted">关闭后学员列表与详情里的手机号脱敏为 138****0001</em>
              </span>
            </button>
          </div>
        </div>
      </template>

      <div id="set-action-perm" class="perm-block">
        <div class="row" style="margin: 0">
          <div class="perm-block-title" style="margin: 0">动作权限</div>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-ghost" :disabled="actionSaving" @click="loadActionLogs">最近动作日志</button>
        </div>
        <div class="small muted" style="margin-top: 4px">
          按动作控制到角色：不勾选时按钮隐藏、接口返回 4031；校长与平台管理员默认豁免，可按动作关闭。
        </div>
        <div v-if="!actionRoleConfigurable" class="info-line" style="margin-top: 10px">
          自定义角色暂不支持动作级权限：动作配置只覆盖校长、招生顾问、老师与财务四个角色；菜单与字段仍可正常保存。
        </div>
        <template v-else>
          <div class="row" style="margin-top: 8px; gap: 8px; flex-wrap: wrap">
            <span class="small muted">当前角色：{{ actionRoleLabel }} · 共 {{ (actionMatrix.actions || []).length }} 个动作</span>
            <span class="spacer"></span>
            <span class="small muted">勾选 = 允许，不勾选 = 隐藏 / 拒绝</span>
          </div>
          <div v-for="group in actionGroups" :key="group.module" style="margin-top: 12px">
            <div class="small" style="font-weight: 600">{{ group.module }}</div>
            <div class="perm-menus">
              <label v-for="action in group.items" :key="action.code" class="perm-menu-item"
                     :class="{ 'is-locked': isActionLocked(action) }"
                     :title="isActionLocked(action) ? '校长必须保留「改权限配置」与「改角色」，否则会把机构锁死' : ''">
                <input type="checkbox" :checked="actionDraft[action.code] === true"
                       :disabled="isActionLocked(action)"
                       @change="actionDraft[action.code] = $event.target.checked" />
                <span>{{ action.name }}</span>
                <span class="tag" :class="riskTone(action.riskLevel)">{{ riskLabel(action.riskLevel) }}</span>
                <span v-if="action.needReason" class="tag tag-plain">需原因</span>
              </label>
            </div>
          </div>
        </template>
      </div>

      <div class="field" style="margin-top: 16px">
        <label>本次修改原因（必填，不少于 5 个字；菜单/字段与动作共用，将记录到操作日志）</label>
        <input id="f-perm-reason" v-model="permReason" class="input"
               :class="{ 'input-invalid': permErrors.reason }"
               placeholder="如：调整招生顾问可见菜单、导出权限与删除动作" />
        <div v-if="permErrors.reason" class="field-error">{{ permErrors.reason }}</div>
      </div>

      <div class="row" style="margin-top: 12px; flex-wrap: wrap; gap: 8px">
        <span class="small muted">{{ permHint }}</span>
        <span class="spacer"></span>
        <button v-if="permForm.custom" class="btn btn-sm btn-ghost" :disabled="permSaving" @click="removeRole">
          删除该角色
        </button>
      </div>

      <div v-if="actionLogs.length" class="table-wrap" style="margin-top: 14px">
        <table class="table">
          <thead>
            <tr><th>时间</th><th>动作</th><th>角色</th><th>结果</th><th>拒绝原因</th><th>IP</th></tr>
          </thead>
          <tbody>
            <tr v-for="log in actionLogs" :key="log.id">
              <td class="small muted">{{ (log.createdAt || '').replace('T', ' ').slice(0, 16) }}</td>
              <td class="small">{{ log.actionName }}</td>
              <td class="small">{{ log.role }}</td>
              <td><span class="tag" :class="log.allowed ? 'tag-jade' : 'tag-cinnabar'">{{ log.allowed ? '允许' : '拒绝' }}</span></td>
              <td class="small muted">{{ log.deniedReason || '—' }}</td>
              <td class="small muted">{{ log.ip || '—' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-action-enforce">
      <div class="row">
        <div class="card-title" style="margin: 0">
          机构级灰度模式
          <span v-if="unitDirtyCount('action-enforce')" class="dirty-badge">已修改</span>
        </div>
        <span class="spacer"></span>
        <span class="tag" :class="actionMatrix.enforce === 'DENY' ? 'tag-cinnabar' : 'tag-amber'">
          {{ actionMatrix.enforce === 'DENY' ? 'DENY 拦截中' : 'LOG 只记录' }}
        </span>
      </div>
      <div class="small muted" style="margin-top: 4px">
        灰度模式对全机构所有角色生效，与单个角色权限分开保存；切换 DENY 会立即拦截未授权动作，保存前会再次确认。
      </div>
      <div v-if="unitStatus['action-enforce'] === 'error'" class="unit-error">
        灰度模式读取失败：{{ unitLoadError['action-enforce'] }}。保存已禁用，避免误切拦截模式。
        <button class="btn btn-sm" type="button" @click="reloadUnit('action-perms')">重试读取</button>
      </div>
      <div class="row" style="margin-top: 12px; gap: 8px; flex-wrap: wrap">
        <div class="seg">
          <button :class="{ on: actionMatrix.enforce === 'LOG' }" @click="actionMatrix.enforce = 'LOG'">LOG 只记录</button>
          <button :class="{ on: actionMatrix.enforce === 'DENY' }" @click="actionMatrix.enforce = 'DENY'">DENY 拦截</button>
        </div>
        <span class="small muted">LOG 下只写日志不拦截；DENY 下未授权动作直接失败。</span>
      </div>
      <div class="field" style="margin-top: 12px">
        <label>切换原因（必填，不少于 5 个字）</label>
        <input id="f-enforce-reason" v-model="enforceReason" class="input"
               :class="{ 'input-invalid': enforceErrors.reason }"
               placeholder="如：灰度验证完成后切换为 DENY 拦截" />
        <div v-if="enforceErrors.reason" class="field-error">{{ enforceErrors.reason }}</div>
      </div>
      <div class="small muted" style="margin-top: 8px">
        改完用页面底部保存条单独提交「机构级灰度」，不会顺带提交角色权限。
      </div>
    </div>

        </div>
        <div v-show="activeTab === 'advanced'" class="tab-panel" role="tabpanel" aria-label="高级与维护" data-tab-panel="advanced">
    <div class="card" style="margin-top: 16px" id="set-other">
      <div class="row">
        <div class="card-title" style="margin: 0">语音识别（豆包）</div>
        <span class="spacer"></span>
        <span v-if="asr" class="tag" :class="asr.ok ? 'tag-jade' : 'tag-cinnabar'">{{ asr.ok ? '可用' : '未连通' }}</span>
        <button class="btn btn-sm" :disabled="asrLoading" @click="testAsr">
          {{ asrLoading ? '测试中…' : '测试连通' }}
        </button>
      </div>
      <div class="small muted" style="margin-top: 4px">
        打卡跟读、语音问答的转写由豆包录音识别大模型完成；测试只查询一个随机任务号，不提交音频、不产生转写费用。
      </div>
      <div v-if="asr" class="asr-result" :class="{ bad: !asr.ok }">
        <b class="small">{{ asr.message }}</b>
        <span class="small muted">资源 {{ asr.resourceId }} · {{ asr.endpoint }}</span>
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-links">
      <div class="card-title">其他设置入口</div>
      <div class="small muted" style="margin-top: 4px">
        角色与员工、客服账号、机构知识库、营销数据、礼品与体验课在左侧导航均有同名入口，本页不再重复列出。
        设置页只保留规则、收款、权限与维护类配置。
      </div>
    </div>


    <div class="card" style="margin-top: 16px" id="set-repair">
      <div class="row">
        <div>
          <div class="card-title">数据修复 · 历史赠课补发</div>
          <div class="small muted" style="margin-top: 4px">
            台账有课时但学员课包没发的历史 GIFT 单，补发只加课时与流水，不新增台账行，赠课成本不变。
          </div>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-sm" :disabled="backfillLoading" @click="loadGiftDiff">差异清单</button>
        <button class="btn btn-sm" :disabled="backfillLoading" @click="runGiftDryRun">预演</button>
      </div>
      <div class="field-row" style="margin-top: 12px">
        <div class="field">
          <label>执行原因（必填，不少于 5 个字）</label>
          <input v-model.trim="giftBackfill.reason" class="input"
                 :class="{ 'input-invalid': giftBackfillErrors.reason }"
                 placeholder="如：历史赠课台账与课包对账修复" />
          <div v-if="giftBackfillErrors.reason" class="field-error">{{ giftBackfillErrors.reason }}</div>
        </div>
        <div class="field">
          <label>批次号（可不填）</label>
          <input v-model.trim="giftBackfill.batchNo" class="input" placeholder="留空按时间自动生成" />
        </div>
      </div>
      <div v-if="giftBackfill.items.length" class="table-wrap" style="margin-top: 12px">
        <table class="table">
          <thead>
            <tr><th>订单</th><th>学员</th><th>台账</th><th>已发</th><th>缺口</th><th>状态</th><th>说明</th></tr>
          </thead>
          <tbody>
            <tr v-for="row in giftBackfill.items" :key="row.ledgerId">
              <td class="small mono">{{ row.orderNo || row.orderId }}</td>
              <td class="small">{{ row.studentName || '--' }}</td>
              <td class="mono">{{ row.ledgerLessons }}</td>
              <td class="mono">{{ row.grantedLessons == null ? '--' : row.grantedLessons }}</td>
              <td class="mono">{{ row.gap || 0 }}</td>
              <td>
                <span class="tag" :class="row.status === 'READY' ? 'tag-jade' : 'tag-plain'">
                  {{ row.status === 'READY' ? '待补发' : '跳过' }}
                </span>
              </td>
              <td class="small muted">{{ row.message }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">先点「差异清单」或「预演」查看待补发订单</div>
      <div class="row" style="margin-top: 12px">
        <span class="small muted">{{ giftBackfill.summaryText }}</span>
        <span class="spacer"></span>
        <button class="btn btn-primary btn-sm" :disabled="backfillLoading || !giftBackfill.mode"
                @click="executeGiftBackfill">{{ backfillLoading ? '执行中…' : '执行补发' }}</button>
      </div>
      <div v-if="giftBackfill.lastResult" class="small" style="margin-top: 8px">
        {{ giftBackfill.lastResult }}
      </div>
      </div>
        </div>
      </div>
    </div>

    <div v-if="showSaveBar" class="save-bar" :class="{ 'is-dirty': dirtyUnitIds.length, 'is-blocked': isBlocked }" aria-live="polite">
      <div class="save-bar-info">
        <div class="save-bar-status">
          <b v-if="savingAny">保存中…</b>
          <b v-else-if="dirtyUnitIds.length">{{ dirtyTotal }} 项未保存 · {{ dirtyUnitIds.length }} 个单元</b>
          <b v-else-if="loadFailedUnits.length">读取失败：{{ loadFailedUnits.length }} 个单元</b>
          <b v-else-if="lastSavedInfo">全部已保存 · {{ lastSavedInfo }}</b>
          <b v-else-if="allUnitsReady">全部已保存 · 与服务器一致</b>
          <b v-else>正在读取配置…</b>
          <span v-if="dirtyUnitIds.length" class="small muted">保存范围见下方单元，未改动的单元不会提交</span>
        </div>
        <div v-if="dirtyUnitIds.length" class="save-bar-chips">
          <button v-for="id in dirtyUnitIds" :key="id" type="button" class="save-chip"
                  :class="{ 'is-blocked': unitStatus[id] !== 'ready' || unitErrorCount(id) }"
                  :title="`${unitMeta[id].scope}；点击定位到对应设置，不会直接保存`" @click="focusUnit(id)">
            {{ unitMeta[id].label }} · {{ unitDirty[id].length }} 项
            <span v-if="unitStatus[id] === 'error'" class="chip-warn">读取失败</span>
            <span v-else-if="unitErrorCount(id)" class="chip-warn">{{ unitErrorCount(id) }} 项待修正</span>
            <span class="chip-hint">定位</span>
          </button>
        </div>
        <div v-if="saveResult.text" class="save-bar-result" :class="'is-' + saveResult.tone" role="status">
          <span>{{ saveResult.text }}</span>
          <button type="button" class="save-notice-close" aria-label="关闭保存结果" @click="saveResult.text = ''">×</button>
        </div>
      </div>
      <div class="save-bar-actions">
        <button class="btn btn-sm btn-ghost" :disabled="!dirtyUnitIds.length || savingAny" @click="discardAll">
          放弃更改
        </button>
        <button class="btn btn-primary btn-sm" :disabled="mainSaveDisabled" :title="mainSaveTitle" @click="saveAllDirty">
          {{ mainSaveText }}
        </button>
      </div>
    </div>

    <div v-if="dialog.open" class="dialog-mask" @click.self="closeDialog(false)">
      <div class="dialog" role="dialog" aria-modal="true" :aria-label="dialog.title">
        <div class="dialog-title">{{ dialog.title }}</div>
        <div class="dialog-message">{{ dialog.message }}</div>
        <div v-if="dialog.requireText" class="field" style="margin-top: 10px">
          <label>请输入「{{ dialog.requireText }}」确认</label>
          <input v-model="dialog.input" class="input" :placeholder="dialog.requireText" />
        </div>
        <div class="dialog-actions">
          <button type="button" class="btn btn-sm btn-ghost" @click="closeDialog(false)">{{ dialog.cancelText }}</button>
          <button type="button" class="btn btn-sm" :class="dialog.danger ? 'btn-danger' : 'btn-primary'"
                  :disabled="dialogConfirmDisabled" @click="closeDialog(true)">{{ dialog.confirmText }}</button>
        </div>
      </div>
    </div>

    <div v-if="leavePrompt.open" class="dialog-mask">
      <div class="dialog" role="dialog" aria-modal="true" aria-label="未保存的修改">
        <div class="dialog-title">有 {{ dirtyTotal }} 项未保存的修改</div>
        <div class="dialog-message">离开当前页面后，这些修改会丢失。</div>
        <div class="dialog-actions">
          <button type="button" class="btn btn-sm btn-ghost" @click="resolveLeave('cancel')">继续编辑</button>
          <button type="button" class="btn btn-sm" @click="resolveLeave('discard')">放弃更改</button>
          <button type="button" class="btn btn-sm btn-primary" :disabled="savingAny" @click="resolveLeave('save')">
            {{ savingAny ? '保存中…' : '保存并离开' }}
          </button>
        </div>
      </div>
    </div>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { api, downloadCsv } from '../../api'
import { permissionApi } from '../../api/permission'
import { actionPermApi } from '../../api/actionPermission'
import { useAuthStore } from '../../stores/auth'
import { pointsApi } from '../../api/points'
import { paymentAdminApi } from '../../api/paymentAdmin'
import { contractApi } from '../../api/contract'
import { giftBackfillApi } from '../../api/giftBackfill'
import { THEMES } from '../../theme'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'

const router = useRouter()
const auth = useAuthStore()
const form = reactive({
  claimDailyLimit: 10,
  releaseCooldownDays: 7,
  referralRewardHours: 4,
  referralRewardAmount: 200,
  dormantInactiveDays: 30,
  dormantTrialDays: 14,
  dormantRecycleDays: 0,
  wakeWecomEnabled: false,
  wakeSmsEnabled: false,
  attendanceLateToleranceMinutes: 15,
  attendanceAbsentNoticeEnabled: true,
  attendanceScanTime: '20:30'
})
const stats = ref({})
const toast = ref('')
const settingsErrors = reactive({})
const SETTINGS_RULES = {
  claimDailyLimit: { label: '每日认领上限', min: 1, max: 200 },
  releaseCooldownDays: { label: '释放后冷却天数', min: 0, max: 3650 },
  referralRewardHours: { label: '默认奖励课时', min: 1, max: 120 },
  referralRewardAmount: { label: '默认礼金金额', min: 0, max: null, decimal: true },
  dormantInactiveDays: { label: '沉睡判定未跟进天数', min: 1, max: 365 },
  dormantTrialDays: { label: '沉睡判定试听未转化天数', min: 1, max: 365 },
  dormantRecycleDays: { label: '沉睡超期回收天数', min: 0, max: 3650 },
  attendanceLateToleranceMinutes: { label: '迟到容差', min: 0, max: 240 }
}
const validateSettingsField = (key) => {
  if (key === 'attendanceScanTime') {
    const value = String(form.attendanceScanTime || '').trim()
    if (/^([01]\d|2[0-3]):[0-5]\d$/.test(value)) delete settingsErrors.attendanceScanTime
    else settingsErrors.attendanceScanTime = '请填写 HH:mm 格式的时间，例如 20:30'
    return !settingsErrors.attendanceScanTime
  }
  const rule = SETTINGS_RULES[key]
  if (!rule) return true
  const raw = form[key]
  const value = Number(raw)
  let message = ''
  if (key === 'releaseCooldownDays' && cooldownMode.value === 'days' && Number.isFinite(value) && value < 1) {
    // 显式二选一后，0 只能通过「永久不可再认领」表达，避免填 0 被误读
    message = '冷却天数至少为 1；如需永久不可认领，请选择「永久不可再认领」'
  } else if (key === 'dormantRecycleDays' && recycleMode.value === 'days' && Number.isFinite(value) && value < 1) {
    message = '回收天数至少为 1；如需只提醒不回收，请选择「只提醒，不回收」'
  } else if (raw === '' || raw == null || !Number.isFinite(value) || (!rule.decimal && !Number.isInteger(value))) {
    message = `${rule.label}需填写${rule.decimal ? '数字' : '整数'}`
  } else if (value < rule.min) {
    message = `${rule.label}不能小于 ${rule.min}`
  } else if (rule.max != null && value > rule.max) {
    message = `${rule.label}需在 ${rule.min}–${rule.max} 之间，当前填了 ${value}`
  }
  if (message) settingsErrors[key] = message
  else delete settingsErrors[key]
  return !message
}
const validateSettings = () => {
  let ok = true
  Object.keys(SETTINGS_RULES).forEach((key) => {
    if (!validateSettingsField(key)) ok = false
  })
  if (!validateSettingsField('attendanceScanTime')) ok = false
  return ok
}
const serverWarningText = (field) => ((unitWarnings['org-rules'] || [])
  .find((item) => item.field === field) || {}).message || ''

// 历史赠课补发：差异清单 / 预演 / 执行共用一份结果列表
const backfillLoading = ref(false)
const giftBackfill = reactive({ reason: '', batchNo: '', items: [], summaryText: '', mode: '', lastResult: '' })
const giftBackfillErrors = reactive({})
const applyBackfillReport = (data, mode) => {
  giftBackfill.items = data.items || []
  giftBackfill.mode = mode
  const summary = data.summary || {}
  giftBackfill.summaryText = `共 ${summary.count || 0} 条 · 待补发 ${summary.ready || 0} 条 · 跳过 `
    + `${summary.skipped || 0} 条 · 缺口合计 ${summary.gapTotal || 0} 课时`
}
const loadGiftDiff = async () => {
  backfillLoading.value = true
  try {
    applyBackfillReport(await giftBackfillApi.diff({ limit: 200 }), 'DIFF')
  } catch (e) {
    notify(e.message)
  } finally {
    backfillLoading.value = false
  }
}
const runGiftDryRun = async () => {
  backfillLoading.value = true
  try {
    applyBackfillReport(await giftBackfillApi.dryRun({ limit: 200 }), 'DRY')
    notify('预演完成，未写库')
  } catch (e) {
    notify(e.message)
  } finally {
    backfillLoading.value = false
  }
}
const executeGiftBackfill = async () => {
  if ((giftBackfill.reason || '').trim().length < 5) {
    giftBackfillErrors.reason = '请填写执行原因（不少于 5 个字）'
    return
  }
  delete giftBackfillErrors.reason
  const readyRows = giftBackfill.items.filter((item) => item.status === 'READY')
  const gapTotal = readyRows.reduce((sum, item) => sum + (Number(item.gap) || 0), 0)
  // 写课时不可撤销：执行前二次确认并输入“补发”
  const confirmed = await openDialog({
    title: '执行历史赠课补发',
    message: `将向 ${readyRows.length} 条待补发订单写入合计 ${gapTotal} 课时并生成课时流水，`
      + `跳过 ${giftBackfill.items.length - readyRows.length} 条。此操作不可撤销。`,
    confirmText: '确认补发',
    danger: true,
    requireText: '补发'
  })
  if (!confirmed) return
  backfillLoading.value = true
  try {
    const result = await giftBackfillApi.execute(
      { batchNo: giftBackfill.batchNo || null, reason: giftBackfill.reason }, giftBackfill.reason)
    giftBackfill.lastResult = `批次 ${result.batchNo}：成功 ${result.success}、跳过 ${result.skip}、失败 ${result.fail}`
    notify('赠课补发执行完成')
    await loadGiftDiff()
  } catch (e) {
    notify(e.message)
  } finally {
    backfillLoading.value = false
  }
}
const asr = ref(null)
const asrLoading = ref(false)
const campuses = ref([])
const members = ref([])
const campusOpen = ref(false)
const campusSaving = ref(false)
const campusForm = reactive({ id: null, name: '', address: '', phone: '', principalId: null, sortNo: 1 })

const cooldownText = computed(() => (Number(form.releaseCooldownDays) === 0 ? '永久' : `${form.releaseCooldownDays || 0} 天`))
// 0 的语义在前端显式二选一，避免“0 = 永久”和“0 = 不回收”两种相反含义被配反
const cooldownMode = computed(() => (Number(form.releaseCooldownDays) === 0 ? 'never' : 'days'))
const setCooldownMode = (mode) => {
  if (mode === 'never') {
    form.releaseCooldownDays = 0
  } else if (!(Number(form.releaseCooldownDays) > 0)) {
    form.releaseCooldownDays = 7
  }
  validateSettingsField('releaseCooldownDays')
}
const recycleMode = computed(() => (Number(form.dormantRecycleDays) > 0 ? 'days' : 'remind'))
const setRecycleMode = (mode) => {
  if (mode === 'remind') {
    form.dormantRecycleDays = 0
  } else if (!(Number(form.dormantRecycleDays) > 0)) {
    form.dormantRecycleDays = 30
  }
  validateSettingsField('dormantRecycleDays')
}
// 自动触达关闭或回收天数为 0 时，系统只会提醒，不会自动触达/回收
const dormantOnlyRemind = computed(() => !(form.wakeWecomEnabled || form.wakeSmsEnabled)
  || !(Number(form.dormantRecycleDays) > 0))

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

// ===== 在线支付：字段与 PaymentService.configView / saveConfig 严格对应 =====
// AppID / 商户号 / 回调地址：留空保存 = 真正清除；密钥：留空 = 不修改，勾选 clearXxx 才清除
const emptyWechat = () => ({
  enabled: false, ready: false, appId: '', mchId: '', apiKey: '', apiKeyFilled: false,
  clearApiKey: false, notifyUrl: ''
})
const emptyAlipay = () => ({
  enabled: false, ready: false, appId: '', privateKey: '', privateKeyFilled: false,
  clearPrivateKey: false, publicKey: '', publicKeyFilled: false, clearPublicKey: false, notifyUrl: ''
})
const paymentForm = reactive({ wechat: emptyWechat(), alipay: emptyAlipay() })
const paymentLoading = ref(false)
const paymentSaving = ref(false)
const paymentLoaded = ref(false)
const paymentError = ref('')
const paymentErrors = reactive({})
const isHttpUrl = (value) => /^https?:\/\/[^\s]+$/i.test(value)
const validatePaymentField = (key) => {
  const w = paymentForm.wechat
  const a = paymentForm.alipay
  let message = ''
  if (key === 'wechatAppId') {
    message = w.enabled && !w.appId ? '启用微信支付时必须填写 AppID，不能留空' : ''
  } else if (key === 'wechatMchId') {
    if (!w.mchId) message = w.enabled ? '启用微信支付时必须填写商户号，不能留空' : ''
    else if (!/^\d{6,32}$/.test(w.mchId)) message = '商户号只能是 6–32 位数字'
  } else if (key === 'wechatApiKey') {
    const available = Boolean(w.apiKey) || Boolean(w.apiKeyFilled && !w.clearApiKey)
    message = w.enabled && !available ? '启用微信支付时必须填写 API 密钥（或保留已保存的密钥）' : ''
  } else if (key === 'wechatNotifyUrl') {
    message = w.notifyUrl && !isHttpUrl(w.notifyUrl) ? '回调地址必须是 http(s) 开头的完整地址' : ''
  } else if (key === 'alipayAppId') {
    message = a.enabled && !a.appId ? '启用支付宝时必须填写 AppID，不能留空' : ''
  } else if (key === 'alipayPrivateKey') {
    const available = Boolean(a.privateKey) || Boolean(a.privateKeyFilled && !a.clearPrivateKey)
    message = a.enabled && !available ? '启用支付宝时必须填写应用私钥（或保留已保存的私钥）' : ''
  } else if (key === 'alipayNotifyUrl') {
    message = a.notifyUrl && !isHttpUrl(a.notifyUrl) ? '回调地址必须是 http(s) 开头的完整地址' : ''
  }
  if (message) paymentErrors[key] = message
  else delete paymentErrors[key]
  return !message
}
const validatePayment = () => {
  let ok = true
  ;['wechatAppId', 'wechatMchId', 'wechatApiKey', 'wechatNotifyUrl',
    'alipayAppId', 'alipayPrivateKey', 'alipayNotifyUrl'].forEach((key) => {
    if (!validatePaymentField(key)) ok = false
  })
  return ok
}


const channelReadyText = (label, enabled, ready) => {
  if (enabled && ready) return `${label}已启用，必填凭证完整`
  if (enabled) return `${label}已开启，但必填凭证尚未填完整，暂时无法下单`
  if (ready) return `${label}凭证已填写，但渠道开关仍关闭`
  return `${label}未启用`
}
// 后端 ready = enabled + 必填凭证；前端根据已填值 / 已保存标记实时计算，开关或输入变化后提示不会滞后
const wechatCredentialsReady = computed(() => Boolean(
  paymentForm.wechat.appId && paymentForm.wechat.mchId
  && (paymentForm.wechat.apiKey || paymentForm.wechat.apiKeyFilled)))
const alipayCredentialsReady = computed(() => Boolean(
  paymentForm.alipay.appId && (paymentForm.alipay.privateKey || paymentForm.alipay.privateKeyFilled)))
const alipayPublicKeyReady = computed(() => Boolean(
  paymentForm.alipay.publicKey || paymentForm.alipay.publicKeyFilled))
const wechatStatusText = computed(() => channelReadyText(
  '微信支付', paymentForm.wechat.enabled, wechatCredentialsReady.value))
const alipayStatusText = computed(() => {
  const baseText = channelReadyText('支付宝', paymentForm.alipay.enabled, alipayCredentialsReady.value)
  return alipayPublicKeyReady.value ? baseText : `${baseText}；支付宝公钥未配置，回调无法验签`
})
const enabledChannelsReady = computed(() => [
  { enabled: paymentForm.wechat.enabled, ready: wechatCredentialsReady.value },
  { enabled: paymentForm.alipay.enabled, ready: alipayCredentialsReady.value }
])
const readyChannelCount = computed(() => enabledChannelsReady.value
  .filter((c) => c.enabled && c.ready).length)
const paymentIncomplete = computed(() => enabledChannelsReady.value.some((c) => c.enabled && !c.ready))
const paymentStatusText = computed(() => {
  if (!paymentLoaded.value) return '配置未读取'
  if (paymentIncomplete.value) return '有渠道待完善'
  if (readyChannelCount.value) return `${readyChannelCount.value} 个渠道可下单`
  return '在线支付未就绪'
})
const paymentStatusTone = computed(() => {
  if (paymentIncomplete.value) return 'tag-amber'
  return readyChannelCount.value ? 'tag-jade' : 'tag-plain'
})
// “谁在用、缺什么”：家长端只列当前启用渠道缺的必填凭证，不用用户自己猜
const paymentMissingText = computed(() => {
  if (!paymentLoaded.value) return '配置未读取，暂不能判断缺口'
  const missing = []
  if (paymentForm.wechat.enabled) {
    const items = []
    if (!paymentForm.wechat.appId) items.push('AppID')
    if (!paymentForm.wechat.mchId) items.push('商户号')
    if (!(paymentForm.wechat.apiKey || paymentForm.wechat.apiKeyFilled)) items.push('API 密钥')
    if (items.length) missing.push(`微信缺 ${items.join('、')}`)
  }
  if (paymentForm.alipay.enabled) {
    const items = []
    if (!paymentForm.alipay.appId) items.push('AppID')
    if (!(paymentForm.alipay.privateKey || paymentForm.alipay.privateKeyFilled)) items.push('应用私钥')
    if (!alipayPublicKeyReady.value) items.push('支付宝公钥（回调验签）')
    if (items.length) missing.push(`支付宝缺 ${items.join('、')}`)
  }
  if (!paymentForm.wechat.enabled && !paymentForm.alipay.enabled) {
    return '当前未启用任何家长端渠道；启用后会校验必填凭证，缺项将无法下单。'
  }
  if (!missing.length) return '已启用渠道的必填凭证完整；建议用一笔小额订单验证下单与回调。'
  return `启用中但暂不可用：${missing.join('；')}。补全并保存后才会开放下单。`
})
// 前台扫码按校区判断缺口，密钥类字段只认已保存标记
const v3MissingText = computed(() => {
  if (!v3Loaded.value) return '配置未读取，暂不能判断缺口'
  if (!v3Form.enabled) return '当前校区未启用前台扫码收款；启用前需先补齐商户参数。'
  const items = []
  if (!v3Form.appId) items.push('AppID')
  if (!v3Form.mchId) items.push('商户号')
  if (!v3Form.serialNo) items.push('证书序列号')
  if (!(v3Form.hasPrivateKey || v3Form.privateKey)) items.push('商户私钥')
  if (!(v3Form.hasApiV3Key || v3Form.apiV3Key)) items.push('APIv3 密钥')
  if (!(v3Form.platformCert || v3Form.platformCertFromEnv)) items.push('微信支付公钥（已保存的不回显，如已配置可忽略）')
  if (v3Form.publicKeyId && !(v3Form.platformCert || v3Form.platformCertFromEnv)) items.push('微信支付公钥内容（已填公钥 ID）')
  if (!v3Form.notifyUrl) items.push('支付回调地址')
  if (!items.length) return '当前校区必填参数完整；保存时会联网自检，失败会强制关闭入口。'
  return `当前校区缺：${items.join('、')}。补全并保存后才会通过自检并可收款。`
})

// 校区支付宝缺口：私钥只认已保存标记，支付宝公钥必填（回调验签）
const alipayMissingText = computed(() => {
  if (!alipayLoaded.value) return '配置未读取，暂不能判断缺口'
  if (!alipayForm.enabled) return '当前校区未启用支付宝收款；启用前需先补齐应用参数。'
  const items = []
  if (!alipayForm.appId) items.push('支付宝应用 AppID')
  if (!(alipayForm.hasPrivateKey || alipayForm.privateKey)) items.push('应用私钥')
  if (!alipayForm.publicKey) items.push('支付宝公钥（回调验签）')
  if (!items.length) return '当前校区支付宝必填参数完整；保存时会联网自检，失败会强制关闭入口。'
  return `当前校区缺：${items.join('、')}。补全并保存后才会通过自检并可收款。`
})

const callbackUrl = (channel) => {
  const saved = paymentForm[channel]?.notifyUrl
  if (saved) return saved
  const path = `${import.meta.env.BASE_URL}api/payments/notify/${channel.toUpperCase()}`
  try {
    return new URL(path, window.location.origin).toString()
  } catch (e) {
    return path
  }
}

const applyPaymentConfig = (data) => {
  const wechat = data?.wechat || {}
  Object.assign(paymentForm.wechat, emptyWechat(), {
    enabled: Boolean(wechat.enabled),
    ready: Boolean(wechat.ready),
    appId: wechat.appId || '',
    mchId: wechat.mchId || '',
    // 密钥永不回显；每次读取 / 保存成功后都清空输入框，避免把占位内容误当新密钥提交
    apiKey: '',
    apiKeyFilled: Boolean(wechat.apiKeyFilled),
    notifyUrl: wechat.notifyUrl || ''
  })
  const alipay = data?.alipay || {}
  Object.assign(paymentForm.alipay, emptyAlipay(), {
    enabled: Boolean(alipay.enabled),
    ready: Boolean(alipay.ready),
    appId: alipay.appId || '',
    privateKey: '',
    privateKeyFilled: Boolean(alipay.privateKeyFilled),
    publicKey: '',
    publicKeyFilled: Boolean(alipay.publicKeyFilled),
    notifyUrl: alipay.notifyUrl || ''
  })
  paymentLoaded.value = true
}

const loadPaymentConfig = async () => {
  paymentLoading.value = true
  try {
    applyPaymentConfig(await paymentAdminApi.getConfig())
    paymentError.value = ''
  } finally {
    paymentLoading.value = false
  }
}

const buildPaymentPayload = () => ({
  wechat: {
    enabled: Boolean(paymentForm.wechat.enabled),
    // 这些字段留空即清除；密钥留空不修改，清除需显式 clearApiKey
    appId: paymentForm.wechat.appId || '',
    mchId: paymentForm.wechat.mchId || '',
    apiKey: paymentForm.wechat.apiKey || '',
    clearApiKey: Boolean(paymentForm.wechat.clearApiKey),
    notifyUrl: paymentForm.wechat.notifyUrl || ''
  },
  alipay: {
    enabled: Boolean(paymentForm.alipay.enabled),
    appId: paymentForm.alipay.appId || '',
    privateKey: paymentForm.alipay.privateKey || '',
    clearPrivateKey: Boolean(paymentForm.alipay.clearPrivateKey),
    publicKey: paymentForm.alipay.publicKey || '',
    clearPublicKey: Boolean(paymentForm.alipay.clearPublicKey),
    notifyUrl: paymentForm.alipay.notifyUrl || ''
  }
})


// ===== 微信支付 APIv3：字段与 PayConfigService.view / save 严格对应（14 项，按校区独立保存） =====
const emptyV3 = () => ({
  campusId: 0, configured: false, campusName: '',
  enabled: false, appId: '', mchId: '', serialNo: '', privateKey: '', apiV3Key: '', platformCert: '', publicKeyId: '',
  notifyUrl: '', refundNotifyUrl: '', h5Domain: '', brandName: '',
  reconcileEnabled: true, reconcileCron: '0 0 10 * * ?', offlineEnabled: true, mockEnabled: false,
  hasPrivateKey: false, privateKeyMasked: '', privateKeyFromEnv: false,
  hasApiV3Key: false, apiV3KeyMasked: '', apiV3KeyFromEnv: false,
  platformCertFromEnv: false, mockAvailable: false, ready: false, selfCheck: { ok: true, message: '' }
})
const v3Form = reactive(emptyV3())
const v3CampusId = ref(0)
const v3Loading = ref(false)
const v3Saving = ref(false)
const v3Checking = ref(false)
const v3Copying = ref(false)
const v3Loaded = ref(false)
const v3Error = ref('')
const v3Errors = reactive({})
const v3Info = ref('')
const v3CheckResult = ref(null)
// APIv3 与合同模板属于低频高级配置，默认折叠；深链到对应分区时自动展开
const v3Collapsed = ref(true)
const contractCollapsed = ref(true)

// 回调地址与 H5 授权域名的前端格式校验：非法值不提交，避免保存后再被渠道拒单
const validateV3Field = (key) => {
  const value = String(v3Form[key] || '').trim()
  let message = ''
  if (key === 'notifyUrl' || key === 'refundNotifyUrl') {
    if (value && !isHttpUrl(value)) message = '需为 http(s) 开头的完整公网地址，例如 https://pay.example.com/api/pay/notify/wechat'
  } else if (key === 'h5Domain') {
    if (value && /^https?:\/\//i.test(value)) message = 'H5 授权域名只填域名，不要带 http(s):// 前缀'
  }
  if (message) v3Errors[key] = message
  else delete v3Errors[key]
  return !message
}
const validateV3 = () => ['notifyUrl', 'refundNotifyUrl', 'h5Domain']
  .map((key) => validateV3Field(key))
  .every(Boolean)

// ===== 外观主题：calm 默认，legacy 保留历史视觉；写 localStorage，刷新与跨页保持 =====
const theme = ref(document.documentElement.getAttribute('data-theme') === 'legacy' ? 'legacy' : 'calm')
const themeName = computed(() => THEMES.find((item) => item.id === theme.value)?.name || 'Calm 蓝')
// ===== 页签与深链：?tab=&section=，旧 #set-xxx 自动重定向（P1-1）=====
const TABS = [
  { id: 'rules', label: '业务规则', desc: '维护公海认领、转介绍、沉睡唤醒、考勤与学员积分的判定口径；保存后对后续业务生效，不影响已产生的记录。' },
  { id: 'pay', label: '收款与支付', desc: '维护家长端在线支付、前台扫码收款与合同模板；只改凭证和文本，不改动已生成的订单与合同。' },
  { id: 'access', label: '权限与角色', desc: '同一角色在一个页面维护菜单、字段与动作；菜单与字段下次登录生效，动作灰度单独保存。' },
  { id: 'display', label: '外观与集成', desc: '主题只影响当前浏览器，投屏链接在数据大屏页管理；这里只保留入口说明。' },
  { id: 'advanced', label: '高级与维护', desc: '低频诊断与一次性写库操作；执行前需二次确认。' }
]
const TAB_SECTIONS = {
  rules: [
    { id: 'lead', label: '线索公海' },
    { id: 'referral', label: '转介绍' },
    { id: 'points', label: '学员积分与礼品' },
    { id: 'attendance', label: '沉睡与唤醒' },
    { id: 'attendance-rules', label: '考勤' }
  ],
  pay: [
    { id: 'pay', label: '家长端在线支付' },
    { id: 'v3', label: '前台扫码收款' },
    { id: 'alipay', label: '校区支付宝' },
    { id: 'contract', label: '合同模板' }
  ],
  access: [
    { id: 'menus', label: '菜单与字段' },
    { id: 'actions', label: '动作权限' },
    { id: 'enforce', label: '机构级灰度' }
  ],
  display: [
    { id: 'appearance', label: '主题（仅本机）' },
    { id: 'tv', label: '投屏链接' },
    { id: 'login', label: '登录方式' },
    { id: 'login-logs', label: '登录日志' },
    { id: 'staff-bind', label: '员工绑定' }
  ],
  advanced: [
    { id: 'other', label: '语音连通诊断' },
    { id: 'links', label: '其他入口' },
    { id: 'repair', label: '数据修复' }
  ]
}
const SECTION_ELEMENT = {
  lead: 'set-lead', referral: 'set-referral', points: 'set-points',
  attendance: 'set-attendance', 'attendance-rules': 'set-attendance-rules',
  pay: 'set-pay', v3: 'set-v3', alipay: 'set-alipay', contract: 'set-contract',
  perm: 'set-perm', 'action-perm': 'set-action-perm',
  menus: 'set-perm', actions: 'set-action-perm', enforce: 'set-action-enforce',
  appearance: 'set-appearance', tv: 'set-tv', login: 'set-login',
  'login-logs': 'set-login-logs', 'staff-bind': 'set-staff-bind',
  other: 'set-other', links: 'set-links', repair: 'set-repair'
}
// 旧书签 #set-xxx → 新 tab/section；保留全部历史锚点，避免 404 或落空
const LEGACY_HASH = {
  'set-appearance': ['display', 'appearance'],
  'set-tv': ['display', 'tv'],
  'set-lead': ['rules', 'lead'],
  'set-referral': ['rules', 'referral'],
  'set-points': ['rules', 'points'],
  'set-attendance': ['rules', 'attendance'],
  'set-attendance-rules': ['rules', 'attendance-rules'],
  'set-pay': ['pay', 'pay'],
  'set-v3': ['pay', 'v3'],
  'set-alipay': ['pay', 'alipay'],
  'set-contract': ['pay', 'contract'],
  'set-perm': ['access', 'menus'],
  'set-action-perm': ['access', 'actions'],
  'set-action-enforce': ['access', 'enforce'],
  'set-other': ['advanced', 'other'],
  'set-links': ['advanced', 'links'],
  'set-repair': ['advanced', 'repair']
}
// 旧版左侧导航的分区名（没有对应 URL，但历史外链可能带 ?section=）
const LEGACY_SECTION_TAB = {
  appearance: 'display', tv: 'display', login: 'display', 'login-logs': 'display', 'staff-bind': 'display',
  lead: 'rules', referral: 'rules', points: 'rules',
  attendance: 'rules', 'attendance-rules': 'rules',
  pay: 'pay', v3: 'pay', alipay: 'pay', contract: 'pay',
  perm: 'access', 'action-perm': 'access', menus: 'access', actions: 'access', enforce: 'access',
  other: 'advanced', links: 'advanced', repair: 'advanced'
}
const UNIT_TAB = {
  'org-rules': 'rules', 'points-rules': 'rules',
  'payment-v2': 'pay', 'pay-v3': 'pay', 'pay-alipay': 'pay', contract: 'pay',
  'role-perm': 'access', 'action-perms': 'access', 'action-enforce': 'access'
}
const route = useRoute()
const activeTab = ref('rules')
const activeSection = ref('lead')
const tabDesc = computed(() => TABS.find((tab) => tab.id === activeTab.value)?.desc || '')
const currentSections = computed(() => TAB_SECTIONS[activeTab.value] || [])
const tabDirtyCount = (tab) => UNIT_IDS
  .filter((id) => UNIT_TAB[id] === tab)
  .reduce((sum, id) => sum + (unitDirty.value[id] || []).length, 0)
const sectionOfTab = (tab, section) => {
  const list = TAB_SECTIONS[tab] || []
  return list.some((item) => item.id === section) ? section : (list[0]?.id || '')
}
// ===== 定位：按“顶栏 + 吸顶页签 + 吸顶分区”实际高度留出偏移 =====
const stickyOffset = ref(84)
const pageStyle = computed(() => ({ '--settings-sticky-offset': `${stickyOffset.value}px` }))
const measureSticky = () => {
  const top = document.querySelector('.top')?.offsetHeight || 0
  const tabs = document.querySelector('.settings-tabs')?.offsetHeight || 0
  const sections = document.querySelector('.settings-sections')?.offsetHeight || 0
  stickyOffset.value = Math.round(top + tabs + sections + 10)
  const root = document.documentElement
  root.style.setProperty('--settings-topbar-h', `${top}px`)
  root.style.setProperty('--settings-tabs-h', `${tabs}px`)
}
const scrollToElement = (el, behavior = 'smooth') => {
  if (!el) return
  const top = window.scrollY + el.getBoundingClientRect().top - stickyOffset.value
  window.scrollTo({ top: Math.max(0, top), behavior })
}
const scrollToSection = (section, behavior = 'smooth') => {
  scrollToElement(document.getElementById(SECTION_ELEMENT[section] || ''), behavior)
}
// 390 下页签条横向滚动：当前页签自动进入视口，避免第 4/5 个看不到
const ensureTabVisible = (tab) => {
  const bar = document.querySelector('.settings-tabs')
  const btn = bar?.querySelector(`button[data-tab="${tab}"]`)
  if (!bar || !btn) return
  const left = btn.offsetLeft - (bar.clientWidth - btn.offsetWidth) / 2
  bar.scrollTo({ left: Math.max(0, left), behavior: 'smooth' })
}
// 只有显式 ?section=（或旧锚点）才滚动定位；?tab= 只切页签并回顶
const locationState = () => {
  const hash = String(route.hash || '').replace(/^#/, '')
  const querySection = String(route.query.section || '')
  const explicit = Boolean(hash && LEGACY_HASH[hash])
    || Boolean(querySection && (LEGACY_SECTION_TAB[querySection]
      || Object.values(TAB_SECTIONS).some((list) => list.some((item) => item.id === querySection))))
  return { hash, querySection, explicit }
}
const syncUrl = async (includeSection) => {
  const tab = activeTab.value
  const query = { tab }
  if (includeSection) query.section = activeSection.value
  const sameTab = String(route.query.tab || '') === tab
  const sameSection = includeSection
    ? String(route.query.section || '') === activeSection.value
    : !route.query.section
  if (sameTab && sameSection && !route.hash) return
  // 等路由滚动（scrollBehavior 回顶）结束再定位，避免被强行拉回顶部
  await router.replace({ path: '/pc/settings', query, hash: '' })
}
// 解析 URL：query 优先，其次旧 hash；未识别的 tab 回落到业务规则，不白屏
const applyLocation = () => {
  const { hash, explicit } = locationState()
  let tab = String(route.query.tab || '')
  let section = String(route.query.section || '')
  if (hash && LEGACY_HASH[hash]) {
    [tab, section] = LEGACY_HASH[hash]
  }
  if (!TABS.some((item) => item.id === tab)) {
    tab = LEGACY_SECTION_TAB[section] || LEGACY_SECTION_TAB[tab] || 'rules'
  }
  const nextSection = sectionOfTab(tab, section || (TAB_SECTIONS[tab] || [])[0]?.id)
  const changed = activeTab.value !== tab || activeSection.value !== nextSection
  activeTab.value = tab
  activeSection.value = nextSection
  return { changed, explicit }
}
const selectTab = async (tab) => {
  if (tab === activeTab.value) return
  activeTab.value = tab
  activeSection.value = (TAB_SECTIONS[tab] || [])[0]?.id || ''
  await syncUrl(false)
  await nextTick()
  ensureTabVisible(tab)
  window.scrollTo({ top: 0, behavior: 'smooth' })
}
const jumpTo = async (section) => {
  const owner = Object.keys(TAB_SECTIONS).find((tab) => TAB_SECTIONS[tab].some((item) => item.id === section))
  if (owner && owner !== activeTab.value) activeTab.value = owner
  activeSection.value = section
  await syncUrl(true)
  await nextTick()
  scrollToSection(section)
}
const UNIT_SECTION = {
  'org-rules': 'lead', 'points-rules': 'points',
  'payment-v2': 'pay', 'pay-v3': 'v3', 'pay-alipay': 'alipay', contract: 'contract',
  'role-perm': 'menus', 'action-perms': 'actions', 'action-enforce': 'enforce'
}
// 保存条 chip 只做定位，不直接保存，避免像状态徽标却触发写操作
const focusUnit = async (id) => {
  const tab = UNIT_TAB[id]
  if (!tab) return
  if (tab !== activeTab.value) {
    activeTab.value = tab
    await nextTick()
    ensureTabVisible(tab)
  }
  if (UNIT_SECTION[id]) activeSection.value = UNIT_SECTION[id]
  await nextTick()
  scrollToElement(document.getElementById(unitMeta[id].card))
}
const showSaveBar = computed(() => !(activeTab.value === 'display'
  && !dirtyUnitIds.value.length && !loadFailedUnits.value.length))
watch(() => route.fullPath, async () => {
  const loc = applyLocation()
  if (!loc.changed) return
  await nextTick()
  measureSticky()
  ensureTabVisible(activeTab.value)
  if (loc.explicit) scrollToSection(activeSection.value, 'auto')
  else window.scrollTo({ top: 0, behavior: 'auto' })
})
// 深链直接落在折叠卡时自动展开，避免“到了分区却看不到配置”
watch(activeSection, (section) => {
  if (section === 'v3') v3Collapsed.value = false
  if (section === 'alipay') alipayCollapsed.value = false
  if (section === 'contract') contractCollapsed.value = false
}, { immediate: true })
const onThemeChange = (event) => {
  theme.value = event.detail === 'legacy' ? 'legacy' : 'calm'
}

const loadV3Config = async () => {
  v3Loading.value = true
  v3Info.value = ''
  v3CheckResult.value = null
  try {
    applyV3Config(await paymentAdminApi.getV3Config(v3CampusId.value))
  } finally {
    v3Loading.value = false
  }
}

const applyV3Config = (data) => {
  Object.assign(v3Form, emptyV3(), {
    campusId: data?.campusId ?? v3CampusId.value,
    configured: data?.configured !== false,
    campusName: data?.campusName || '',
    enabled: Boolean(data?.enabled),
    appId: data?.appId || '',
    mchId: data?.mchId || '',
    serialNo: data?.serialNo || '',
    privateKey: '',
    apiV3Key: '',
    platformCert: data?.platformCert || '',
    publicKeyId: data?.publicKeyId || '',
    notifyUrl: data?.notifyUrl || '',
    refundNotifyUrl: data?.refundNotifyUrl || '',
    h5Domain: data?.h5Domain || '',
    brandName: data?.brandName || '',
    reconcileEnabled: data?.reconcileEnabled !== false,
    reconcileCron: data?.reconcileCron || '0 0 10 * * ?',
    offlineEnabled: data?.offlineEnabled !== false,
    mockEnabled: Boolean(data?.mockEnabled),
    hasPrivateKey: Boolean(data?.hasPrivateKey),
    privateKeyMasked: data?.privateKeyMasked || '',
    privateKeyFromEnv: Boolean(data?.privateKeyFromEnv),
    hasApiV3Key: Boolean(data?.hasApiV3Key),
    apiV3KeyMasked: data?.apiV3KeyMasked || '',
    apiV3KeyFromEnv: Boolean(data?.apiV3KeyFromEnv),
    platformCertFromEnv: Boolean(data?.platformCertFromEnv),
    mockAvailable: Boolean(data?.mockAvailable),
    ready: Boolean(data?.ready),
    selfCheck: data?.selfCheck || { ok: true, message: '' }
  })
  v3Info.value = data?.tip || (v3CampusId.value !== 0 && data?.configured === false
    ? '该校区尚未配置商户号，在线支付默认关闭；可点「从总部复制」后再改为本校区的商户号。' : '')
  v3Loaded.value = true
}

const buildV3Payload = () => ({
  campusId: v3CampusId.value,
  enabled: Boolean(v3Form.enabled),
  appId: v3Form.appId || '',
  mchId: v3Form.mchId || '',
  serialNo: v3Form.serialNo || '',
  // 留空表示保持原值，避免把掩码当成新密钥提交
  privateKey: v3Form.privateKey || '',
  apiV3Key: v3Form.apiV3Key || '',
  platformCert: v3Form.platformCert || '',
  publicKeyId: v3Form.publicKeyId || '',
  notifyUrl: v3Form.notifyUrl || '',
  refundNotifyUrl: v3Form.refundNotifyUrl || '',
  h5Domain: v3Form.h5Domain || '',
  brandName: v3Form.brandName || '',
  reconcileEnabled: Boolean(v3Form.reconcileEnabled),
  reconcileCron: v3Form.reconcileCron || '',
  offlineEnabled: Boolean(v3Form.offlineEnabled),
  mockEnabled: Boolean(v3Form.mockEnabled)
})

// 切换校区会覆盖 APIv3 表单：有未保存修改时先确认，且只在确认后改变选中值
const onV3CampusChange = async (event) => {
  const nextCampusId = Number(event.target.value) || 0
  if (nextCampusId === v3CampusId.value) return
  const canLeave = await confirmDiscardUnit('pay-v3', '切换校区')
  if (!canLeave) {
    event.target.value = v3CampusId.value
    return
  }
  v3CampusId.value = nextCampusId
  await reloadUnit('pay-v3', { force: true })
}

// 逐校区自检：不保存，只检查当前选中校区
const checkV3Config = async () => {
  v3Checking.value = true
  v3Error.value = ''
  try {
    v3CheckResult.value = await paymentAdminApi.selfCheckV3Config(v3CampusId.value)
    notify(`${v3CheckResult.value.campusName}自检：${v3CheckResult.value.ok ? '通过' : '未通过'}`)
  } catch (e) {
    v3Error.value = e.message || '自检失败'
  } finally {
    v3Checking.value = false
  }
}

// 从总部复制 14 项参数到当前校区（密钥只复制密文，不回显）
const copyV3FromHq = async () => {
  if (!v3CampusId.value) return
  const confirmed = await openDialog({
    title: '从总部复制 APIv3 配置',
    message: `将用总部的商户号、密钥与回调地址覆盖校区「${v3Form.campusName || v3CampusId.value}」当前已保存的 14 项配置。复制后请核对商户号是否为本校区独立商户号，再启用。`,
    confirmText: '覆盖并复制',
    danger: true
  })
  if (!confirmed) return
  v3Copying.value = true
  v3Error.value = ''
  try {
    const view = await paymentAdminApi.copyV3FromHq(v3CampusId.value)
    applyV3Config(view)
    markUnitReady('pay-v3')
    v3Info.value = '已从总部复制配置，请核对商户号是否为本校区独立商户号后再启用'
    notify('已从总部复制配置')
  } catch (e) {
    v3Error.value = e.message || '复制总部配置失败'
  } finally {
    v3Copying.value = false
  }
}

// ===== 校区支付宝（新版校区级支付体系）：字段与 AlipayConfigService.view / save 对应，按校区独立保存 =====
const emptyCampusAlipay = () => ({
  campusId: 0, configured: false, campusName: '',
  enabled: false, appId: '', privateKey: '', publicKey: '', notifyUrl: '', effectiveNotifyUrl: '', brandName: '',
  reconcileEnabled: true, reconcileCron: '0 0 10 * * ?', mockEnabled: false,
  hasPrivateKey: false, privateKeyMasked: '', hasPublicKey: false,
  mockAvailable: false, ready: false, selfCheck: { ok: true, message: '' }
})
const alipayForm = reactive(emptyCampusAlipay())
const alipayCampusId = ref(0)
const alipayLoading = ref(false)
const alipaySaving = ref(false)
const alipayChecking = ref(false)
const alipayCopying = ref(false)
const alipayLoaded = ref(false)
const alipayError = ref('')
const alipayErrors = reactive({})
const alipayInfo = ref('')
const alipayCheckResult = ref(null)
const alipayCollapsed = ref(true)

const validateAlipayField = (key) => {
  const value = String(alipayForm[key] || '').trim()
  let message = ''
  if (key === 'notifyUrl') {
    if (value && !isHttpUrl(value)) message = '需为 http(s) 开头的完整公网地址，例如 https://域名/api/pay/notify/alipay'
  }
  if (message) alipayErrors[key] = message
  else delete alipayErrors[key]
  return !message
}
const validateAlipay = () => ['notifyUrl']
  .map((key) => validateAlipayField(key))
  .every(Boolean)

const loadAlipayConfig = async () => {
  alipayLoading.value = true
  alipayInfo.value = ''
  alipayCheckResult.value = null
  try {
    applyAlipayConfig(await paymentAdminApi.getAlipayConfig(alipayCampusId.value))
  } finally {
    alipayLoading.value = false
  }
}

const applyAlipayConfig = (data) => {
  Object.assign(alipayForm, emptyCampusAlipay(), {
    campusId: data?.campusId ?? alipayCampusId.value,
    configured: data?.configured !== false,
    campusName: data?.campusName || '',
    enabled: Boolean(data?.enabled),
    appId: data?.appId || '',
    privateKey: '',
    publicKey: data?.publicKey || '',
    notifyUrl: data?.notifyUrl || '',
    effectiveNotifyUrl: data?.effectiveNotifyUrl || '',
    brandName: data?.brandName || '',
    reconcileEnabled: data?.reconcileEnabled !== false,
    reconcileCron: data?.reconcileCron || '0 0 10 * * ?',
    mockEnabled: Boolean(data?.mockEnabled),
    hasPrivateKey: Boolean(data?.hasPrivateKey),
    privateKeyMasked: data?.privateKeyMasked || '',
    hasPublicKey: Boolean(data?.hasPublicKey),
    mockAvailable: Boolean(data?.mockAvailable),
    ready: Boolean(data?.ready),
    selfCheck: data?.selfCheck || { ok: true, message: '' }
  })
  alipayInfo.value = data?.tip || (alipayCampusId.value !== 0 && data?.configured === false
    ? '该校区尚未配置支付宝，可点「从总部复制」后再改为本校区应用。' : '')
  alipayLoaded.value = true
}

const buildAlipayPayload = () => ({
  campusId: alipayCampusId.value,
  enabled: Boolean(alipayForm.enabled),
  appId: alipayForm.appId || '',
  privateKey: alipayForm.privateKey || '',
  publicKey: alipayForm.publicKey || '',
  notifyUrl: alipayForm.notifyUrl || '',
  brandName: alipayForm.brandName || '',
  reconcileEnabled: Boolean(alipayForm.reconcileEnabled),
  reconcileCron: alipayForm.reconcileCron || '',
  mockEnabled: Boolean(alipayForm.mockEnabled)
})

const onAlipayCampusChange = async (event) => {
  const nextCampusId = Number(event.target.value) || 0
  if (nextCampusId === alipayCampusId.value) return
  const canLeave = await confirmDiscardUnit('pay-alipay', '切换校区')
  if (!canLeave) {
    event.target.value = alipayCampusId.value
    return
  }
  alipayCampusId.value = nextCampusId
  await reloadUnit('pay-alipay', { force: true })
}

const checkAlipayConfig = async () => {
  alipayChecking.value = true
  alipayError.value = ''
  try {
    alipayCheckResult.value = await paymentAdminApi.selfCheckAlipayConfig(alipayCampusId.value)
    notify(`${alipayCheckResult.value.campusName}自检：${alipayCheckResult.value.ok ? '通过' : '未通过'}`)
  } catch (e) {
    alipayError.value = e.message || '自检失败'
  } finally {
    alipayChecking.value = false
  }
}

const copyAlipayFromHq = async () => {
  if (!alipayCampusId.value) return
  const confirmed = await openDialog({
    title: '从总部复制支付宝配置',
    message: `将用总部的支付宝应用、密钥与回调地址覆盖校区「${alipayForm.campusName || alipayCampusId.value}」当前已保存的支付宝配置。复制后请核对 AppID 是否为本校区独立应用，再启用。`,
    confirmText: '覆盖并复制',
    danger: true
  })
  if (!confirmed) return
  alipayCopying.value = true
  alipayError.value = ''
  try {
    const view = await paymentAdminApi.copyAlipayFromHq(alipayCampusId.value)
    applyAlipayConfig(view)
    markUnitReady('pay-alipay')
    alipayInfo.value = '已从总部复制支付宝配置，请核对 AppID 是否为本校区独立应用后再启用'
    notify('已从总部复制支付宝配置')
  } catch (e) {
    alipayError.value = e.message || '复制总部配置失败'
  } finally {
    alipayCopying.value = false
  }
}

// ===== 合同模板：仅维护 org_setting.contract_template，不改动合同生成逻辑 =====
const CONTRACT_MAX_LENGTH = 4000
const contractTokens = ['{{学生姓名}}', '{{家长姓名}}', '{{课程}}', '{{金额}}', '{{课时}}', '{{机构}}', '{{签署日期}}']
const contractForm = reactive({ content: '', configured: false })
const contractUnknown = computed(() => {
  const allowed = contractTokens.map((token) => token.replace(/[{}]/g, ''))
  const found = new Set()
  const matcher = /\{\{([^}]+)\}\}/g
  let match = matcher.exec(contractForm.content || '')
  while (match) {
    const key = match[1].trim()
    if (!allowed.includes(key)) found.add(key)
    match = matcher.exec(contractForm.content || '')
  }
  return [...found]
})
const contractUnknownText = computed(() => contractUnknown.value.map((t) => `{{${t}}}`).join('、'))
const contractLoading = ref(false)
const contractSaving = ref(false)
const contractError = ref('')
const contractErrors = reactive({})

const applyContractTemplate = (data) => {
  contractForm.content = data?.content || ''
  contractForm.configured = Boolean(data?.configured)
}

const loadContractTemplate = async () => {
  contractLoading.value = true
  try {
    applyContractTemplate(await contractApi.template())
    contractError.value = ''
  } finally {
    contractLoading.value = false
  }
}

const validateContract = () => {
  let message = ''
  if (contractUnknown.value.length > 0) {
    message = `模板包含未识别变量：${contractUnknownText.value}，请改用可用变量`
  } else if (contractForm.content.length > CONTRACT_MAX_LENGTH) {
    message = `合同模板内容过长（${contractForm.content.length}/${CONTRACT_MAX_LENGTH}），请精简后再保存`
  }
  if (message) contractErrors.content = message
  else delete contractErrors.content
  return !message
}

// 修正后立即清除错误，不必等到再次保存
watch(() => contractForm.content, () => {
  if (contractErrors.content) validateContract()
})

// ===== 学员积分与礼品：打卡 / 作业自动加分规则 + 礼品上下架与库存 =====
const pointsRules = reactive({ checkin: 5, homework: 3, activity: 10 })
const pointsErrors = reactive({})
const POINTS_RULE_LABELS = { checkin: '打卡完成分值', homework: '作业提交分值', activity: '活动奖励分值' }
const validatePointsField = (key) => {
  const raw = pointsRules[key]
  const value = Number(raw)
  let message = ''
  if (raw === '' || raw == null || !Number.isInteger(value)) {
    message = `${POINTS_RULE_LABELS[key]}需填写整数`
  } else if (value < 0 || value > 1000) {
    message = `${POINTS_RULE_LABELS[key]}需在 0–1000 之间，当前填了 ${value}`
  }
  if (message) pointsErrors[key] = message
  else delete pointsErrors[key]
  return !message
}
const validatePoints = () => Object.keys(POINTS_RULE_LABELS)
  .map((key) => validatePointsField(key))
  .every(Boolean)
const pointsSaving = ref(false)
const goodsList = ref([])
const goodsOpen = ref(false)
const goodsSaving = ref(false)
const goodsForm = reactive({ id: null, name: '', points: 10, stock: 10, type: 'GIFT', status: 'ON' })
const redemptions = ref([])
const redemptionStatus = ref('PENDING')
const redemptionLoading = ref(false)
const redemptionBusyId = ref(null)
const pendingRedemptionCount = ref(0)

const redemptionTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '—')

const loadRedemptions = async () => {
  redemptionLoading.value = true
  try {
    const status = redemptionStatus.value === 'ALL' ? '' : redemptionStatus.value
    const [rows, pending] = await Promise.all([
      pointsApi.redemptions(status),
      // 待办数字始终按 PENDING 统计，不随当前页签变化
      pointsApi.redemptions('PENDING')
    ])
    redemptions.value = rows || []
    pendingRedemptionCount.value = pending?.length || 0
  } catch (e) {
    redemptions.value = []
    notify(e.message)
  } finally {
    redemptionLoading.value = false
  }
}

const refreshRedemptions = async () => {
  const [rows, pending] = await Promise.all([
    pointsApi.redemptions(redemptionStatus.value === 'ALL' ? '' : redemptionStatus.value),
    pointsApi.redemptions('PENDING')
  ])
  redemptions.value = rows || []
  pendingRedemptionCount.value = pending?.length || 0
}

const fulfillRedemption = async (row) => {
  if (redemptionBusyId.value) return
  if (!window.confirm(`确认学员「${row.studentName}」已领取「${row.goodsName}」？`)) return
  redemptionBusyId.value = row.id
  try {
    await pointsApi.fulfillRedemption(row.id)
    notify('已标记领取')
    await refreshRedemptions()
  } catch (e) {
    notify(e.message)
  } finally {
    redemptionBusyId.value = null
  }
}

const cancelRedemption = async (row) => {
  if (redemptionBusyId.value) return
  if (!window.confirm(`取消「${row.studentName}」的「${row.goodsName}」兑换，并退回 ${row.points} 积分？`)) return
  redemptionBusyId.value = row.id
  try {
    await pointsApi.cancelRedemption(row.id)
    notify('已取消兑换并退回积分')
    await refreshRedemptions()
  } catch (e) {
    notify(e.message)
  } finally {
    redemptionBusyId.value = null
  }
}

const applyPointsRules = (rules) => {
  pointsRules.checkin = rules?.checkin ?? 5
  pointsRules.homework = rules?.homework ?? 3
  pointsRules.activity = rules?.activity ?? 10
}

const loadPointsRules = async () => {
  applyPointsRules(await pointsApi.rules())
}

const loadPoints = async () => {
  try {
    await loadPointsRules()
  } catch (e) { /* 读取失败由积分单元的 error 状态展示，禁止用默认分值保存 */ }
  try {
    goodsList.value = (await pointsApi.goods({ all: true })) || []
  } catch (e) {
    goodsList.value = []
  }
}

const openGoods = (goods) => {
  Object.assign(goodsForm, {
    id: goods?.id || null,
    name: goods?.name || '',
    points: goods?.points ?? 10,
    stock: goods?.stock ?? 10,
    type: goods?.type || 'GIFT',
    status: goods?.status || 'ON'
  })
  goodsOpen.value = true
}

const saveGoods = async () => {
  if (!goodsForm.name) {
    notify('请填写礼品名称')
    return
  }
  if (!Number(goodsForm.points)) {
    notify('兑换所需积分需大于 0')
    return
  }
  goodsSaving.value = true
  try {
    const payload = {
      name: goodsForm.name,
      points: Number(goodsForm.points),
      stock: Number(goodsForm.stock) || 0,
      type: goodsForm.type,
      status: goodsForm.status
    }
    if (goodsForm.id) {
      await pointsApi.updateGoods(goodsForm.id, payload)
    } else {
      await pointsApi.createGoods(payload)
    }
    goodsOpen.value = false
    notify('礼品已保存')
    goodsList.value = (await pointsApi.goods({ all: true })) || []
  } catch (e) {
    notify(e.message)
  } finally {
    goodsSaving.value = false
  }
}

const toggleGoods = async (goods) => {
  try {
    await pointsApi.updateGoods(goods.id, { status: goods.status === 'ON' ? 'OFF' : 'ON' })
    goodsList.value = (await pointsApi.goods({ all: true })) || []
    notify(goods.status === 'ON' ? '礼品已下架' : '礼品已上架')
  } catch (e) {
    notify(e.message)
  }
}

const removeGoods = async (goods) => {
  if (!window.confirm(`确认删除礼品「${goods.name}」？已被兑换过的礼品只能下架，不能删除。`)) return
  try {
    await pointsApi.removeGoods(goods.id)
    goodsList.value = (await pointsApi.goods({ all: true })) || []
    notify('礼品已删除')
  } catch (e) {
    notify(e.message)
  }
}

const applySettings = (data) => {
  form.claimDailyLimit = data.claimDailyLimit ?? 10
  form.releaseCooldownDays = data.releaseCooldownDays ?? 7
  form.referralRewardHours = data.referralRewardHours ?? 4
  form.referralRewardAmount = data.referralRewardAmount ?? 200
  form.dormantInactiveDays = data.dormantInactiveDays ?? 30
  form.dormantTrialDays = data.dormantTrialDays ?? 14
  form.dormantRecycleDays = data.dormantRecycleDays ?? 0
  form.wakeWecomEnabled = Boolean(data.wakeWecomEnabled)
  form.wakeSmsEnabled = Boolean(data.wakeSmsEnabled)
  form.attendanceLateToleranceMinutes = data.attendanceLateToleranceMinutes ?? 15
  form.attendanceAbsentNoticeEnabled = data.attendanceAbsentNoticeEnabled ?? true
  form.attendanceScanTime = data.attendanceScanTime || '20:30'
}

const loadOrgSettings = async () => {
  applySettings(await api.settings())
}

// ===== 登录方式开关：默认关闭；保存后登录页立即隐藏 / 显示企微、微信入口 =====
const loginConfigMeta = ref({})
const loginConfigForm = reactive({
  wecomLoginEnabled: false,
  wechatLoginEnabled: false,
  wechatOpenAppId: '',
  wechatOpenAppSecret: ''
})
const loginConfigSaved = ref({ wecomLoginEnabled: false, wechatLoginEnabled: false })
const loginConfigLoading = ref(false)
const loginConfigSaving = ref(false)
const loginConfigError = ref('')
const loginConfigDirty = computed(() => loginConfigForm.wecomLoginEnabled !== loginConfigSaved.value.wecomLoginEnabled
  || loginConfigForm.wechatLoginEnabled !== loginConfigSaved.value.wechatLoginEnabled
  || (loginConfigForm.wechatOpenAppId || '').trim() !== (loginConfigMeta.value.wechatOpenAppId || '')
  || Boolean((loginConfigForm.wechatOpenAppSecret || '').trim()))
const applyLoginConfig = (data) => {
  loginConfigMeta.value = data || {}
  const saved = {
    wecomLoginEnabled: Boolean(data?.wecomLoginEnabled),
    wechatLoginEnabled: Boolean(data?.wechatLoginEnabled)
  }
  loginConfigSaved.value = saved
  Object.assign(loginConfigForm, saved, {
    wechatOpenAppId: data?.wechatOpenAppId || '',
    wechatOpenAppSecret: ''
  })
}
const loadLoginConfig = async () => {
  loginConfigLoading.value = true
  loginConfigError.value = ''
  try {
    applyLoginConfig(await api.settingsLoginConfig())
  } catch (e) {
    loginConfigError.value = e.message || '读取失败'
  } finally {
    loginConfigLoading.value = false
  }
}
const resetLoginConfigForm = () => {
  Object.assign(loginConfigForm, loginConfigSaved.value, {
    wechatOpenAppId: loginConfigMeta.value.wechatOpenAppId || '',
    wechatOpenAppSecret: ''
  })
}
const saveLoginConfig = async () => {
  loginConfigSaving.value = true
  try {
    const payload = {
      wecomLoginEnabled: loginConfigForm.wecomLoginEnabled,
      wechatLoginEnabled: loginConfigForm.wechatLoginEnabled,
      wechatOpenAppId: (loginConfigForm.wechatOpenAppId || '').trim()
    }
    if ((loginConfigForm.wechatOpenAppSecret || '').trim()) {
      payload.wechatOpenAppSecret = loginConfigForm.wechatOpenAppSecret.trim()
    }
    const data = await api.saveSettingsLoginConfig(payload)
    applyLoginConfig(data)
    notify('登录方式已保存')
  } catch (e) {
    notify(e.message || '保存失败')
  } finally {
    loginConfigSaving.value = false
  }
}

// ===== 登录日志 =====
const loginLogs = ref([])
const loginLogsSummary = ref({})
const loginLogsLoading = ref(false)
const loginLogsError = ref('')
const formatLogTime = (value) => String(value || '').replace('T', ' ').slice(0, 19)
const loadLoginLogs = async () => {
  loginLogsLoading.value = true
  loginLogsError.value = ''
  try {
    const data = await api.loginLogs({ limit: 50 })
    loginLogs.value = data?.items || []
    loginLogsSummary.value = data?.summary || {}
  } catch (e) {
    loginLogsError.value = e.message || '读取登录日志失败'
  } finally {
    loginLogsLoading.value = false
  }
}
const exportLoginLogs = async () => {
  try {
    const stamp = new Date().toISOString().slice(0, 10)
    await downloadCsv('/settings/login-logs/export', `登录日志-${stamp}.csv`)
    notify('登录日志已导出')
  } catch (e) {
    notify(e.message || '导出失败')
  }
}

// ===== 员工绑定管理 =====
const staffBindings = ref([])
const staffBindKeyword = ref('')
const staffBindLoading = ref(false)
const staffBindSaving = ref(false)
const staffBindError = ref('')
const loadStaffBindings = async () => {
  staffBindLoading.value = true
  staffBindError.value = ''
  try {
    const data = await api.staffOAuthBindings({ keyword: staffBindKeyword.value || undefined })
    staffBindings.value = data?.items || []
  } catch (e) {
    staffBindError.value = e.message || '读取员工绑定失败'
  } finally {
    staffBindLoading.value = false
  }
}
const adminUnbind = async (item, provider) => {
  const label = provider === 'wecom' ? '企业微信' : '微信'
  if (!window.confirm(`确定强制解绑员工「${item.name || item.username}」的${label}吗？解绑后其旧登录凭证会失效。`)) return
  staffBindSaving.value = true
  try {
    await api.adminUnbindOAuth(item.userId, provider)
    notify(`已解绑${label}`)
    await loadStaffBindings()
  } catch (e) {
    notify(e.message || '解绑失败')
  } finally {
    staffBindSaving.value = false
  }
}

const load = async () => {
  try {
    stats.value = await api.leadStats()
  } catch (e) { /* 无权限时忽略 */ }
  await loadCampuses()
}

const loadCampuses = async () => {
  try {
    const data = await api.campuses()
    campuses.value = data.items || []
  } catch (e) { /* 校区未配置时忽略 */ }
}

const openCampus = (campus) => {
  Object.assign(campusForm, {
    id: campus?.id || null,
    name: campus?.name || '',
    address: campus?.address || '',
    phone: campus?.phone || '',
    principalId: campus?.principalId || null,
    sortNo: campus?.sortNo || campuses.value.length + 1
  })
  campusOpen.value = true
}

const saveCampus = async () => {
  campusSaving.value = true
  try {
    if (campusForm.id) {
      await api.updateCampus(campusForm.id, { ...campusForm })
    } else {
      await api.createCampus({ ...campusForm })
    }
    notify('校区已保存')
    campusOpen.value = false
    await loadCampuses()
  } catch (e) {
    notify(e.message)
  } finally {
    campusSaving.value = false
  }
}

const toggleCampus = async (campus) => {
  try {
    await api.updateCampus(campus.id, { status: campus.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE' })
    await loadCampuses()
    notify(campus.status === 'ACTIVE' ? '校区已停用' : '校区已启用')
  } catch (e) {
    notify(e.message)
  }
}

const removeCampus = async (campus) => {
  if (!window.confirm(`删除校区「${campus.name}」？该校区下已有学员、班级或线索时只能停用。`)) return
  try {
    await api.deleteCampus(campus.id)
    notify('校区已删除')
    await loadCampuses()
  } catch (e) {
    notify(e.message)
  }
}

const go = (path) => router.push(path)

const testAsr = async () => {
  asrLoading.value = true
  try {
    asr.value = await api.asrStatus()
  } catch (e) {
    asr.value = { ok: false, message: e.message }
  } finally {
    asrLoading.value = false
  }
}

let userScrolledSinceMount = false
const markUserScrolled = () => { userScrolledSinceMount = true }

onMounted(async () => {
  const loc = applyLocation()
  if (route.query.tab || route.query.section || route.hash) await syncUrl(loc.explicit)
  await nextTick()
  measureSticky()
  ensureTabVisible(activeTab.value)
  // 直接进入 / 仅 ?tab=：首屏保持顶部，页头与 5 个页签都可见
  if (!loc.explicit) window.scrollTo({ top: 0, behavior: 'auto' })
  window.addEventListener('wheel', markUserScrolled, { passive: true, once: true })
  window.addEventListener('touchstart', markUserScrolled, { passive: true, once: true })
  window.addEventListener('resize', measureSticky)
  // 每个保存单元独立读取：任一失败只影响该单元，且该单元保存会被禁用
  await Promise.all([
    reloadUnit('org-rules', { force: true }),
    reloadUnit('points-rules', { force: true }),
    reloadUnit('payment-v2', { force: true }),
    reloadUnit('pay-v3', { force: true }),
    reloadUnit('pay-alipay', { force: true }),
    reloadUnit('contract', { force: true }),
    reloadUnit('role-perm', { force: true }),
    reloadUnit('action-perms', { force: true })
  ])
  await loadPoints()
  await Promise.all([loadRedemptions(), load(), loadLoginConfig(), loadLoginLogs(), loadStaffBindings()])
  try {
    members.value = await api.members()
  } catch (e) { /* 成员列表加载失败时仍可保存校区 */ }
  // 数据加载完后按最终高度再定位一次；用户已滚动则不再打扰
  await nextTick()
  measureSticky()
  if (loc.explicit && !userScrolledSinceMount) scrollToSection(activeSection.value, 'auto')
  else if (!loc.explicit) window.scrollTo({ top: 0, behavior: 'auto' })
})

// ===== 角色与权限：菜单可见性、导出开关与家长手机号脱敏 =====
const permRoles = ref({})
const permMenus = ref([])
const permRole = ref('SALES')
// 菜单按业务分组展示，组头与全选支持半选状态；覆盖后端 MENU_CATALOG 全部菜单
const MENU_GROUP_RULES = [
  { title: '概览与消息', paths: ['/pc/dashboard', '/pc/todos', '/pc/message-center', '/pc/reports', '/pc/month-close', '/pc/pay-reconcile', '/pc/tv'] },
  { title: '招生与营销', paths: ['/pc/leads', '/pc/trials', '/pc/channels', '/pc/intake', '/pc/dormant', '/pc/wecom', '/pc/wecom-accounts', '/pc/wecom-ai-bot', '/pc/quality', '/pc/scripts', '/pc/referrals', '/pc/assets', '/pc/marketing', '/pc/marketing-data'] },
  { title: '教学教务', paths: ['/pc/courses', '/pc/materials', '/pc/coursewares', '/pc/lessons', '/pc/courseware-review', '/pc/courseware-logs', '/pc/classes', '/pc/schedule-board', '/pc/one-on-one'] },
  { title: '学员与家校', paths: ['/pc/students', '/pc/leave', '/pc/notices', '/pc/makeups', '/pc/student-changes', '/pc/checkin', '/pc/feedback', '/pc/homework', '/pc/album', '/pc/assessments', '/pc/assessment', '/pc/growth', '/pc/survey', '/pc/parent-meetings'] },
  { title: '财务与物资', paths: ['/pc/orders', '/pc/renewals', '/pc/promotions', '/pc/shop', '/pc/payroll', '/pc/inventory', '/pc/purchase'] },
  { title: '组织与系统', paths: ['/pc/campuses', '/pc/departments', '/pc/staff', '/pc/wechat-mp', '/pc/knowledge', '/pc/import', '/pc/credits', '/pc/settings', '/pc/platform'] }
]
const permMenuGroups = computed(() => {
  const groups = MENU_GROUP_RULES.map((rule) => ({
    title: rule.title,
    items: permMenus.value.filter((menu) => rule.paths.includes(menu.path))
  }))
  const used = new Set(MENU_GROUP_RULES.flatMap((rule) => rule.paths))
  const rest = permMenus.value.filter((menu) => !used.has(menu.path))
  if (rest.length) groups.push({ title: '其他', items: rest })
  return groups.filter((group) => group.items.length)
})
const menuSelected = (path) => permForm.menus.includes(path)
const menuGroupCount = (items) => items.filter((item) => menuSelected(item.path)).length
const menuGroupAll = (items) => items.length > 0 && menuGroupCount(items) === items.length
const menuGroupPart = (items) => {
  const count = menuGroupCount(items)
  return count > 0 && count < items.length
}
const permMenuAllSelected = computed(() => permMenus.value.length > 0
  && permMenus.value.every((menu) => permForm.menus.includes(menu.path)))
const permMenuPartSelected = computed(() => !permMenuAllSelected.value
  && permMenus.value.some((menu) => permForm.menus.includes(menu.path)))
const toggleAllMenusChecked = (checked) => {
  delete permErrors.menus
  permForm.menus = checked ? permMenus.value.map((menu) => menu.path) : ['/pc/dashboard']
}
const toggleMenuGroup = (items, checked) => {
  // 工作台是登录默认页，始终保留勾选，避免出现“看不到工作台”的配置
  const paths = items.map((item) => item.path).filter((path) => path !== '/pc/dashboard')
  if (checked) permForm.menus = [...new Set([...permForm.menus, ...paths])]
  else permForm.menus = permForm.menus.filter((path) => !paths.includes(path))
}
const newRole = ref('')
const permSaving = ref(false)
const permReason = ref('')
const permErrors = reactive({})
const permForm = reactive({ menus: [], export: true, studentPhone: true, builtin: false, custom: false })

const permHint = computed(() => {
  if (permForm.builtin) {
    return `菜单与字段全量 · 动作${actionRoleConfigurable.value ? '可调整' : '不适用'}`
  }
  return `已选 ${permForm.menus.length} 个菜单 · 导出${permForm.export ? '允许' : '禁止'} · 家长手机号${permForm.studentPhone ? '明文' : '脱敏'}`
})

// 切换角色时把表单同步成该角色已保存的配置
const applyRole = () => {
  const config = permRoles.value[permRole.value]
  if (!config) return
  // 菜单勾选哪些就生效哪些（allowlist）；工作台固定保留
  permForm.menus = [...new Set(['/pc/dashboard', ...(config.menus || [])])]
  permForm.export = config.export !== false
  permForm.studentPhone = (config.fields || {}).studentPhone !== false
  permForm.builtin = Boolean(config.builtin)
  permForm.custom = Boolean(config.custom)
}

watch(permRole, () => {
  applyRole()
  // 切换角色后两个单元的基线都对齐到新角色已保存的配置
  markUnitReady('role-perm')
  if (actionRole.value) {
    applyActionRole()
    markUnitReady('action-perms')
  }
  permReason.value = ''
  delete permErrors.reason
})

// 切换角色属于会覆盖表单的操作：菜单/字段与动作都有未保存修改时先确认
const onPermRoleChange = async (event) => {
  const nextRole = event.target.value
  if (nextRole === permRole.value) return
  const canSwitch = (await confirmDiscardUnit('role-perm', '切换角色'))
    && (await confirmDiscardUnit('action-perms', '切换角色'))
  if (!canSwitch) {
    event.target.value = permRole.value
    return
  }
  permRole.value = nextRole
}

// permission.edit 属于需原因动作：原因在页面内联填写（≥5 字），取消不发请求
const validatePermReason = () => {
  if (permReason.value.trim().length < 5) {
    permErrors.reason = '请填写本次修改权限的原因（不少于 5 个字），将记录到操作日志'
    return false
  }
  delete permErrors.reason
  return true
}
// 修正时实时清除该字段错误，不必等到下次保存
watch(permReason, () => {
  if (permErrors.reason) validatePermReason()
})

// 动作矩阵包含财务（FINANCE），但权限配置里可能还没有该角色的记录；
// 合并到角色中心后补一条默认配置（菜单不限、字段可见），保证财务的动作权限仍可维护
const ensureActionRoles = () => {
  for (const role of actionMatrix.value.roles || []) {
    if (permRoles.value[role]) continue
    permRoles.value = {
      ...permRoles.value,
      [role]: {
        role,
        label: (actionMatrix.value.roleLabels || {})[role] || role,
        builtin: false,
        custom: false,
        menus: [],
        export: true,
        fields: { studentPhone: true }
      }
    }
  }
}

const loadPermissions = async () => {
  const data = await permissionApi.get()
  if (!data || !data.roles) return
  permRoles.value = data.roles
  permMenus.value = data.menus || []
  if (!permRoles.value[permRole.value]) {
    permRole.value = Object.keys(permRoles.value)[0] || 'SALES'
  }
  applyRole()
  ensureActionRoles()
}

const addRole = async () => {
  const role = (newRole.value || '').trim().toUpperCase()
  if (!/^[A-Z][A-Z0-9_]{0,19}$/.test(role)) {
    notify('角色标识只能用字母、数字与下划线，并以字母开头（最多 20 位）')
    return
  }
  if (permRoles.value[role]) {
    notify('该角色已存在')
    return
  }
  if (!validatePermReason()) return
  permSaving.value = true
  try {
    const data = await permissionApi.save({
      role, label: role, menus: ['/pc/dashboard'], export: true, fields: { studentPhone: true }
    }, permReason.value.trim())
    permRoles.value = data.roles || permRoles.value
    permMenus.value = data.menus || permMenus.value
    // 后端返回的 roles 不含仅存在于动作矩阵的财务角色，先补齐再从下拉展示
    ensureActionRoles()
    permRole.value = role
    newRole.value = ''
    permReason.value = ''
    applyRole()
    markUnitReady('role-perm')
    notify('角色已新增，请勾选该角色可见菜单并保存；之后到「角色与员工」给员工分配该角色')
  } catch (e) {
    notify(e.message)
  } finally {
    permSaving.value = false
  }
}

const removeRole = async () => {
  const confirmed = await openDialog({
    title: '删除自建角色',
    message: `删除角色「${permRole.value}」？删除后该角色将从「角色与员工」的角色下拉中移除；若仍有员工使用该角色会先被拦截。`,
    confirmText: '删除角色',
    danger: true
  })
  if (!confirmed) return
  if (!validatePermReason()) return
  permSaving.value = true
  try {
    const data = await permissionApi.remove(permRole.value, permReason.value.trim())
    permRoles.value = data.roles || {}
    ensureActionRoles()
    permRole.value = 'SALES'
    permReason.value = ''
    applyRole()
    markUnitReady('role-perm')
    notify('角色已删除')
  } catch (e) {
    notify(e.message)
  } finally {
    permSaving.value = false
  }
}
// ===== 动作权限：与角色中心同页，按当前角色展示动作矩阵；灰度模式独立保存 =====
const actionMatrix = ref({ actions: [], roles: [], roleLabels: {}, enforce: 'LOG' })
const actionDraft = reactive({})
const actionSaving = ref(false)
const actionLogs = ref([])
const enforceReason = ref('')
const enforceErrors = reactive({})

// 动作权限只覆盖四个内置角色；自定义角色在角色中心给出说明
const actionRole = computed(() => ((actionMatrix.value.roles || []).includes(permRole.value) ? permRole.value : ''))
const actionRoleConfigurable = computed(() => Boolean(actionRole.value))
const actionRoleLabel = computed(() => (actionMatrix.value.roleLabels || {})[actionRole.value] || actionRole.value || '—')
// 防锁死前置：校长必须保留改权限与改角色，UI 直接禁用，后端仍会兜底 400
const isActionLocked = (action) => actionRole.value === 'BOSS'
  && ['permission.edit', 'staff.role'].includes(action.code)

const actionGroups = computed(() => {
  const groups = new Map()
  for (const action of actionMatrix.value.actions || []) {
    if (!groups.has(action.module)) groups.set(action.module, [])
    groups.get(action.module).push(action)
  }
  return [...groups.entries()].map(([module, items]) => ({ module, items }))
})

const riskLabel = (level) => ({ LOW: '低', MID: '中', HIGH: '高', CRITICAL: '极高' }[level] || level || '中')
const riskTone = (level) => (level === 'CRITICAL' ? 'tag-cinnabar' : (level === 'HIGH' ? 'tag-amber' : 'tag-plain'))

const applyActionRole = () => {
  for (const code of Object.keys(actionDraft)) delete actionDraft[code]
  if (!actionRole.value) return
  for (const action of actionMatrix.value.actions || []) {
    actionDraft[action.code] = Boolean((action.roles || {})[actionRole.value])
  }
}

const validateEnforceReason = () => {
  if (enforceReason.value.trim().length < 5) {
    enforceErrors.reason = '请填写切换灰度模式的原因（不少于 5 个字），将记录到操作日志'
    return false
  }
  delete enforceErrors.reason
  return true
}
watch(enforceReason, () => {
  if (enforceErrors.reason) validateEnforceReason()
})

const loadActionPerms = async () => {
  const data = await actionPermApi.get()
  if (!data || !data.actions) return
  actionMatrix.value = { ...actionMatrix.value, ...data }
  ensureActionRoles()
  applyActionRole()
}

const loadActionLogs = async () => {
  try {
    actionLogs.value = await actionPermApi.logs(20)
  } catch (e) {
    notify(e.message)
  }
}

// ===== 保存单元模型：基线 / 脏状态 / 加载状态 / 保存编排（P0-1 ~ P0-4）=====
// 保存单元 = 共用同一写入接口、同一生效范围、同一失败后果的一组字段，不是“一张卡片”
const unitMeta = {
  'org-rules': { label: '业务规则', scope: '认领上限 / 释放冷却 / 转介绍 / 沉睡 / 考勤', card: 'set-lead' },
  'points-rules': { label: '积分规则', scope: '打卡 / 作业 / 活动分值', card: 'set-points' },
  'payment-v2': { label: '家长端支付', scope: '微信 / 支付宝凭证与回调', card: 'set-pay' },
  'pay-v3': { label: '校区 APIv3', scope: '当前校区 14 项商户配置', card: 'set-v3' },
  'pay-alipay': { label: '校区支付宝', scope: '当前校区支付宝应用与密钥', card: 'set-alipay' },
  'contract': { label: '合同模板', scope: '未签合同模板内容', card: 'set-contract' },
  'role-perm': { label: '角色菜单与字段', scope: '当前角色菜单 / 导出 / 手机号', card: 'set-perm' },
  'action-perms': { label: '角色动作权限', scope: '当前角色动作矩阵', card: 'set-action-perm' },
  'action-enforce': { label: '机构级灰度', scope: 'LOG 只记录 / DENY 拦截（全机构）', card: 'set-action-enforce' }
}
const UNIT_IDS = Object.keys(unitMeta)
const unitStatus = reactive({})
const unitBaseline = reactive({})
const unitLoadError = reactive({})
const unitSaveError = reactive({})
const unitSavedAt = reactive({})
const unitSavedBy = reactive({})
const unitWarnings = reactive({})
const savingUnits = reactive({})
UNIT_IDS.forEach((id) => {
  unitStatus[id] = 'loading'
  unitBaseline[id] = null
  unitLoadError[id] = ''
  unitSaveError[id] = ''
  unitWarnings[id] = []
  savingUnits[id] = false
})

const snapshotOf = {
  'org-rules': () => ({ ...form }),
  'points-rules': () => ({
    checkin: pointsRules.checkin,
    homework: pointsRules.homework,
    activity: pointsRules.activity
  }),
  'payment-v2': () => ({
    wechatEnabled: Boolean(paymentForm.wechat.enabled),
    wechatAppId: paymentForm.wechat.appId || '',
    wechatMchId: paymentForm.wechat.mchId || '',
    wechatApiKey: paymentForm.wechat.apiKey || '',
    wechatClearApiKey: Boolean(paymentForm.wechat.clearApiKey),
    wechatNotifyUrl: paymentForm.wechat.notifyUrl || '',
    alipayEnabled: Boolean(paymentForm.alipay.enabled),
    alipayAppId: paymentForm.alipay.appId || '',
    alipayPrivateKey: paymentForm.alipay.privateKey || '',
    alipayClearPrivateKey: Boolean(paymentForm.alipay.clearPrivateKey),
    alipayPublicKey: paymentForm.alipay.publicKey || '',
    alipayClearPublicKey: Boolean(paymentForm.alipay.clearPublicKey),
    alipayNotifyUrl: paymentForm.alipay.notifyUrl || ''
  }),
  'pay-v3': () => ({
    campusId: v3CampusId.value,
    enabled: Boolean(v3Form.enabled),
    appId: v3Form.appId || '',
    mchId: v3Form.mchId || '',
    serialNo: v3Form.serialNo || '',
    privateKey: v3Form.privateKey || '',
    apiV3Key: v3Form.apiV3Key || '',
    platformCert: v3Form.platformCert || '',
    publicKeyId: v3Form.publicKeyId || '',
    notifyUrl: v3Form.notifyUrl || '',
    refundNotifyUrl: v3Form.refundNotifyUrl || '',
    h5Domain: v3Form.h5Domain || '',
    brandName: v3Form.brandName || '',
    reconcileEnabled: Boolean(v3Form.reconcileEnabled),
    reconcileCron: v3Form.reconcileCron || '',
    offlineEnabled: Boolean(v3Form.offlineEnabled),
    mockEnabled: Boolean(v3Form.mockEnabled)
  }),
  'pay-alipay': () => ({
    campusId: alipayCampusId.value,
    enabled: Boolean(alipayForm.enabled),
    appId: alipayForm.appId || '',
    privateKey: alipayForm.privateKey || '',
    publicKey: alipayForm.publicKey || '',
    notifyUrl: alipayForm.notifyUrl || '',
    brandName: alipayForm.brandName || '',
    reconcileEnabled: Boolean(alipayForm.reconcileEnabled),
    reconcileCron: alipayForm.reconcileCron || '',
    mockEnabled: Boolean(alipayForm.mockEnabled)
  }),
  'contract': () => ({ content: contractForm.content || '' }),
  'role-perm': () => ({
    role: permRole.value,
    menus: [...permForm.menus].sort().join('|'),
    export: Boolean(permForm.export),
    studentPhone: Boolean(permForm.studentPhone)
  }),
  'action-perms': () => {
    const map = {}
    for (const action of actionMatrix.value.actions || []) {
      map[`action:${action.code}`] = actionDraft[action.code] === true
    }
    return map
  },
  // 灰度是机构级开关，独立保存，不随角色动作提交
  'action-enforce': () => ({ enforce: actionMatrix.value.enforce })
}
// 角色 / 校区选择本身不属于“未保存修改”，切换后由基线重新对齐
const IGNORED_DIRTY_KEYS = { 'role-perm': ['role'], 'action-perms': ['role'] }
const normalizeDirty = (value) => {
  if (value === null || value === undefined) return ''
  if (typeof value === 'boolean') return value ? '1' : '0'
  return String(value)
}
const unitDirtyKeys = (id) => {
  const baseline = unitBaseline[id]
  if (!baseline) return []
  const draft = snapshotOf[id]()
  const ignore = IGNORED_DIRTY_KEYS[id] || []
  return Object.keys(draft).filter((key) => !ignore.includes(key)
    && normalizeDirty(draft[key]) !== normalizeDirty(baseline[key]))
}
const unitDirty = computed(() => {
  const map = {}
  UNIT_IDS.forEach((id) => { map[id] = unitDirtyKeys(id) })
  return map
})
const unitDirtyCount = (id) => (unitDirty.value[id] || []).length
const dirtyUnitIds = computed(() => UNIT_IDS.filter((id) => unitDirty.value[id].length > 0))
const dirtyTotal = computed(() => dirtyUnitIds.value
  .reduce((sum, id) => sum + unitDirty.value[id].length, 0))

const unitErrorMaps = {
  'org-rules': settingsErrors,
  'points-rules': pointsErrors,
  'payment-v2': paymentErrors,
  'pay-v3': v3Errors,
  'pay-alipay': alipayErrors,
  'contract': contractErrors,
  'role-perm': permErrors,
  'action-perms': permErrors,
  'action-enforce': enforceErrors
}
const unitErrorCount = (id) => Object.keys(unitErrorMaps[id] || {}).length

// 页级摘要：所有单元的字段错误，点击可定位并聚焦
const fieldTargets = {
  claimDailyLimit: 'f-claimDailyLimit',
  releaseCooldownDays: 'f-releaseCooldownDays',
  referralRewardHours: 'f-referralRewardHours',
  referralRewardAmount: 'f-referralRewardAmount',
  dormantInactiveDays: 'f-dormantInactiveDays',
  dormantTrialDays: 'f-dormantTrialDays',
  dormantRecycleDays: 'f-dormantRecycleDays',
  attendanceLateToleranceMinutes: 'f-attendanceLateToleranceMinutes',
  attendanceScanTime: 'f-attendanceScanTime',
  checkin: 'f-points-checkin',
  homework: 'f-points-homework',
  activity: 'f-points-activity',
  wechatAppId: 'f-wechatAppId',
  wechatMchId: 'f-wechatMchId',
  wechatApiKey: 'f-wechatApiKey',
  wechatNotifyUrl: 'f-wechatNotifyUrl',
  alipayAppId: 'f-alipayAppId',
  alipayPrivateKey: 'f-alipayPrivateKey',
  alipayNotifyUrl: 'f-alipayNotifyUrl',
  notifyUrl: 'f-v3-notifyUrl',
  refundNotifyUrl: 'f-v3-refundNotifyUrl',
  h5Domain: 'f-v3-h5Domain',
  content: 'f-contract-content'
}
const pageErrors = computed(() => {
  const list = []
  const seen = new Set()
  UNIT_IDS.forEach((id) => {
    const map = unitErrorMaps[id] || {}
    Object.keys(map).forEach((field) => {
      let targetId = fieldTargets[field]
      if (field === 'reason') {
        targetId = id === 'action-enforce' ? 'f-enforce-reason' : 'f-perm-reason'
      }
      targetId = targetId || unitMeta[id].card
      // 菜单/字段与动作共用同一原因输入：同一处错误只摘要一次
      const dedupeKey = `${targetId}|${map[field]}`
      if (seen.has(dedupeKey)) return
      seen.add(dedupeKey)
      list.push({
        key: `${id}:${field}`,
        unitId: id,
        unitLabel: unitMeta[id].label,
        message: map[field],
        targetId
      })
    })
  })
  return list
})
const focusField = (item) => {
  const el = document.getElementById(item.targetId)
  if (!el) return
  el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  if (typeof el.focus === 'function') setTimeout(() => el.focus({ preventScroll: true }), 320)
}

const loadFailedUnits = computed(() => UNIT_IDS
  .filter((id) => unitStatus[id] === 'error')
  .map((id) => ({ id, label: unitMeta[id].label, message: unitLoadError[id] })))

const markUnitLoading = (id) => {
  unitStatus[id] = 'loading'
  unitLoadError[id] = ''
}
const markUnitReady = (id) => {
  unitStatus[id] = 'ready'
  unitLoadError[id] = ''
  unitBaseline[id] = snapshotOf[id]()
}
const markUnitLoadError = (id, message) => {
  unitStatus[id] = 'error'
  unitLoadError[id] = message || '读取失败'
  // 保留上一次成功读取的基线：失败后用户的改动仍能被识别为未保存，但该单元保存已被禁用
}

const unitLoaders = {
  'org-rules': () => loadOrgSettings(),
  'points-rules': () => loadPointsRules(),
  'payment-v2': () => loadPaymentConfig(),
  'pay-v3': () => loadV3Config(),
  'pay-alipay': () => loadAlipayConfig(),
  'contract': () => loadContractTemplate(),
  'role-perm': () => loadPermissions(),
  'action-perms': () => loadActionPerms()
}

const dialog = reactive({
  open: false,
  title: '',
  message: '',
  confirmText: '确定',
  cancelText: '取消',
  danger: false,
  requireText: '',
  input: '',
  resolve: null
})
const openDialog = (options = {}) => new Promise((resolve) => {
  Object.assign(dialog, {
    open: true, title: '', message: '', confirmText: '确定',
    cancelText: '取消', danger: false, requireText: '', input: ''
  }, options)
  dialog.resolve = resolve
})
const dialogConfirmDisabled = computed(() => Boolean(dialog.requireText)
  && dialog.input.trim() !== dialog.requireText)
const closeDialog = (ok) => {
  if (ok && dialogConfirmDisabled.value) return
  const resolve = dialog.resolve
  dialog.open = false
  dialog.resolve = null
  if (resolve) resolve(Boolean(ok))
}

// 切换角色 / 校区、重新读取前的放弃确认
const confirmDiscardUnit = async (id, actionLabel) => {
  const count = (unitDirty.value[id] || []).length
  if (!count) return true
  return openDialog({
    title: `${actionLabel}会丢弃未保存修改`,
    message: `${unitMeta[id].label}中有 ${count} 项未保存的修改，${actionLabel}后会丢失。`,
    confirmText: '放弃并继续',
    cancelText: '继续编辑',
    danger: true
  })
}

const reloadUnit = async (id, options = {}) => {
  if (!options.force) {
    const canReload = await confirmDiscardUnit(id, '重新读取')
    if (!canReload) return false
  }
  markUnitLoading(id)
  if (id === 'action-perms') markUnitLoading('action-enforce')
  try {
    await unitLoaders[id]()
    markUnitReady(id)
    // 灰度与动作矩阵同一次读取：矩阵就绪即视为灰度基线就绪，避免保存条一直停在“读取中”
    if (id === 'action-perms') markUnitReady('action-enforce')
    unitSaveError[id] = ''
    return true
  } catch (e) {
    markUnitLoadError(id, e.message || '读取失败')
    if (id === 'action-perms') markUnitLoadError('action-enforce', e.message || '读取失败')
    return false
  }
}

const cancelSave = () => {
  const error = new Error('已取消保存')
  error.canceled = true
  return error
}

// 菜单为显式 allowlist：允许只保留工作台（相当于除了工作台看不到其他菜单）
const validateRolePerm = () => {
  const reasonOk = validatePermReason()
  delete permErrors.menus
  return reasonOk
}

const unitValidators = {
  'org-rules': () => validateSettings(),
  'points-rules': () => validatePoints(),
  'payment-v2': () => validatePayment(),
  'pay-v3': () => validateV3(),
  'pay-alipay': () => validateAlipay(),
  'contract': () => validateContract(),
  'role-perm': () => validateRolePerm(),
  'action-perms': () => validatePermReason(),
  'action-enforce': () => validateEnforceReason()
}

const unitSavers = {
  'org-rules': async () => {
    const data = await api.saveSettings({ ...form })
    // 以服务端返回的实际生效值回填，保证页面显示与真正落库一致
    applySettings(data)
    return Array.isArray(data.warnings) ? data.warnings : []
  },
  'points-rules': async () => {
    pointsSaving.value = true
    try {
      const data = await pointsApi.saveRules({ ...pointsRules })
      applyPointsRules(data)
      return []
    } finally {
      pointsSaving.value = false
    }
  },
  'payment-v2': async () => {
    paymentSaving.value = true
    try {
      applyPaymentConfig(await paymentAdminApi.saveConfig(buildPaymentPayload()))
      paymentError.value = ''
      return []
    } finally {
      paymentSaving.value = false
    }
  },
  'pay-v3': async () => {
    v3Saving.value = true
    try {
      const view = await paymentAdminApi.saveV3Config(buildV3Payload())
      applyV3Config(view)
      v3Error.value = ''
      const warnings = []
      if (view?.selfCheck && !view.selfCheck.ok) {
        warnings.push({ field: 'selfCheck', message: `自检未通过，已强制关闭支付入口：${view.selfCheck.message}` })
      }
      return warnings
    } finally {
      v3Saving.value = false
    }
  },
  'pay-alipay': async () => {
    alipaySaving.value = true
    try {
      const view = await paymentAdminApi.saveAlipayConfig(buildAlipayPayload())
      applyAlipayConfig(view)
      alipayError.value = ''
      const warnings = []
      if (view?.selfCheck && !view.selfCheck.ok) {
        warnings.push({ field: 'selfCheck', message: `自检未通过，已强制关闭支付宝入口：${view.selfCheck.message}` })
      }
      return warnings
    } finally {
      alipaySaving.value = false
    }
  },
  'contract': async () => {
    // 清空模板 = 恢复内置默认模板，属于覆盖性操作，必须二次确认
    if (!String(contractForm.content || '').trim() && contractForm.configured) {
      const confirmed = await openDialog({
        title: '恢复内置默认合同模板',
        message: '模板内容为空，保存后将用内置模板覆盖当前自定义合同模板；已签署合同不受影响。',
        confirmText: '确认恢复',
        danger: true,
        requireText: '恢复'
      })
      if (!confirmed) throw cancelSave()
    }
    contractSaving.value = true
    try {
      applyContractTemplate(await contractApi.saveTemplate(contractForm.content))
      contractError.value = ''
      return []
    } finally {
      contractSaving.value = false
    }
  },
  'role-perm': async () => {
    permSaving.value = true
    try {
      const current = permRoles.value[permRole.value] || {}
      const data = await permissionApi.save({
        role: permRole.value,
        label: current.label,
        menus: permForm.menus,
        export: permForm.export,
        fields: { studentPhone: permForm.studentPhone }
      }, permReason.value.trim())
      permRoles.value = data.roles || permRoles.value
      permMenus.value = data.menus || permMenus.value
      // 保存响应会覆盖角色列表：合并回财务等动作角色，避免 FINANCE 从下拉消失
      ensureActionRoles()
      applyRole()
      return []
    } finally {
      permSaving.value = false
    }
  },
  'action-perms': async () => {
    actionSaving.value = true
    try {
      const data = await actionPermApi.save({
        role: actionRole.value,
        actions: { ...actionDraft }
      }, permReason.value.trim())
      actionMatrix.value = { ...actionMatrix.value, ...data }
      applyActionRole()
      await auth.refresh()
      return []
    } finally {
      actionSaving.value = false
    }
  },
  'action-enforce': async () => {
    // 灰度是机构级开关：切到 DENY 前明确影响面并二次确认
    const baseline = unitBaseline['action-enforce'] || {}
    if (actionMatrix.value.enforce === 'DENY' && baseline.enforce !== 'DENY') {
      const blocked = Object.values(actionDraft).filter((value) => value !== true).length
      const confirmed = await openDialog({
        title: '切换为 DENY 拦截',
        message: `切换后本机构未授权的动作会立即被拒绝，当前角色有 ${blocked} 个动作未勾选。确定切换为 DENY？`,
        confirmText: '切换为 DENY',
        danger: true
      })
      if (!confirmed) throw cancelSave()
    }
    actionSaving.value = true
    try {
      const data = await actionPermApi.save({ enforce: actionMatrix.value.enforce }, enforceReason.value.trim())
      actionMatrix.value = { ...actionMatrix.value, ...data }
      applyActionRole()
      enforceReason.value = ''
      delete enforceErrors.reason
      await auth.refresh()
      return []
    } finally {
      actionSaving.value = false
    }
  }
}

const lastSavedInfo = ref('')
const allUnitsReady = computed(() => UNIT_IDS.every((id) => unitStatus[id] === 'ready'))
const saveResult = reactive({ text: '', tone: 'ok' })
const savingAny = computed(() => UNIT_IDS.some((id) => savingUnits[id]))
const saveableDirtyUnits = computed(() => dirtyUnitIds.value
  .filter((id) => unitStatus[id] === 'ready' && unitErrorCount(id) === 0))
const isBlocked = computed(() => dirtyUnitIds.value.length > 0 && saveableDirtyUnits.value.length === 0)
const mainSaveDisabled = computed(() => savingAny.value || saveableDirtyUnits.value.length === 0)
const mainSaveText = computed(() => {
  if (savingAny.value) return '保存中…'
  const ids = saveableDirtyUnits.value
  if (!dirtyUnitIds.value.length) return '保存本页'
  if (ids.length === 1) return `保存${unitMeta[ids[0]].label}`
  // 角色中心的菜单/字段与动作属于同一角色，一次点击一起保存
  const roleCenterIds = ids.filter((id) => id === 'role-perm' || id === 'action-perms')
  if (roleCenterIds.length === 2 && roleCenterIds.length === ids.length) return '保存本角色权限（菜单 / 字段 / 动作）'
  if (ids.length > 1) return `保存 ${ids.length} 个单元`
  return '修正后可保存'
})
const mainSaveTitle = computed(() => {
  if (savingAny.value) return '正在保存，请稍候'
  if (!dirtyUnitIds.value.length) return '没有未保存的修改'
  if (!saveableDirtyUnits.value.length) {
    if (dirtyUnitIds.value.every((id) => unitStatus[id] !== 'ready')) return '读取失败的单元不能保存，请先重试读取'
    return '有字段需要先修正，请查看页面顶部摘要'
  }
  return `将保存：${saveableDirtyUnits.value.map((id) => unitMeta[id].label).join('、')}`
})

const markUnitSaved = (id, warnings) => {
  unitBaseline[id] = snapshotOf[id]()
  unitSavedAt[id] = new Date().toLocaleString('zh-CN', { hour12: false })
  unitSavedBy[id] = auth.displayName
  unitWarnings[id] = warnings || []
  unitSaveError[id] = ''
  lastSavedInfo.value = `${unitSavedAt[id]} · ${unitSavedBy[id]}`
}

const saveUnit = async (id) => {
  if (unitStatus[id] === 'error') return { ok: false, message: '读取失败，保存已禁用' }
  if (unitStatus[id] === 'loading') return { ok: false, message: '仍在读取配置，暂不能保存' }
  if (savingUnits[id]) return { ok: false, message: '正在保存' }
  if (!unitDirty.value[id].length) return { ok: false, message: '没有未保存的修改' }
  if (!unitValidators[id]()) return { ok: false, message: '有字段需要先修正，见页面顶部摘要' }
  // 新一轮保存开始：上一次的常驻结果不再代表本次，避免误读
  saveResult.text = ''
  unitSaveError[id] = ''
  savingUnits[id] = true
  try {
    const warnings = await unitSavers[id]()
    markUnitSaved(id, warnings)
    return { ok: true, warnings: warnings || [] }
  } catch (e) {
    if (e && e.canceled) return { ok: false, canceled: true, message: '已取消保存' }
    unitSaveError[id] = e.message || '保存失败'
    return { ok: false, message: unitSaveError[id] }
  } finally {
    savingUnits[id] = false
  }
}

// 菜单/字段与动作共用同一个原因：两个单元都保存完才清空，避免第二个单元校验失败
const clearRoleReasonIfClean = () => {
  if (dirtyUnitIds.value.includes('role-perm') || dirtyUnitIds.value.includes('action-perms')) return
  permReason.value = ''
  delete permErrors.reason
}
const saveSingleUnit = async (id) => {
  const result = await saveUnit(id)
  if (result.canceled) return
  if (result.ok) {
    const warnings = (result.warnings || []).map((item) => item.message).filter(Boolean)
    saveResult.tone = warnings.length ? 'warn' : 'ok'
    saveResult.text = `${unitMeta[id].label}已保存 · ${unitSavedAt[id]} · ${unitSavedBy[id]}`
      + (warnings.length ? `；服务端调整：${warnings.join('；')}` : '')
    notify(`${unitMeta[id].label}已保存`)
  } else {
    saveResult.tone = 'error'
    saveResult.text = `${unitMeta[id].label}未保存：${result.message}。修改已保留。`
  }
  clearRoleReasonIfClean()
}

const saveAllDirty = async () => {
  const ids = saveableDirtyUnits.value.slice()
  if (!ids.length) return false
  const results = []
  // 顺序保存，逐单元独立结果：一个失败不能误报全部失败
  for (const id of ids) {
    results.push({ id, ...(await saveUnit(id)) })
  }
  const saved = results.filter((item) => item.ok)
  const failed = results.filter((item) => !item.ok && !item.canceled)
  const skipped = dirtyUnitIds.value.filter((id) => !ids.includes(id))
  if (!failed.length) {
    const warningList = saved.flatMap((item) => (item.warnings || [])
      .map((warning) => `${unitMeta[item.id].label}：${warning.message || warning.field}`))
    const savedAt = unitSavedAt[saved[saved.length - 1].id] || new Date().toLocaleString('zh-CN', { hour12: false })
    saveResult.tone = warningList.length ? 'warn' : 'ok'
    saveResult.text = `${saved.map((item) => unitMeta[item.id].label).join('、')}已保存 · ${savedAt} · ${auth.displayName}`
    if (warningList.length) saveResult.text += `；服务端调整：${warningList.join('；')}`
    notify(`${saved.length > 1 ? `${saved.length} 个单元` : unitMeta[saved[0].id].label}已保存`)
  } else {
    saveResult.tone = 'error'
    saveResult.text = `${saved.map((item) => unitMeta[item.id].label).join('、')}`
      + `${saved.length ? '已保存；' : ''}`
      + failed.map((item) => `${unitMeta[item.id].label}保存失败：${item.message}`).join('；')
      + '。修改已保留，可重试。'
  }
  if (skipped.length) {
    saveResult.text += `；${skipped.map((id) => `${unitMeta[id].label}（${unitStatus[id] === 'error' ? '读取失败' : '需先修正'}）`).join('、')}未提交`
  }
  clearRoleReasonIfClean()
  return failed.length === 0
}

const discardAll = async () => {
  const ids = dirtyUnitIds.value.slice()
  if (!ids.length) return
  const confirmed = await openDialog({
    title: '放弃未保存的修改',
    message: `将丢弃 ${ids.length} 个单元共 ${dirtyTotal.value} 项修改，并重新读取服务器上的配置。此操作不可撤销。`,
    confirmText: '放弃修改',
    danger: true
  })
  if (!confirmed) return
  saveResult.text = ''
  for (const id of ids) await reloadUnit(id, { force: true })
}

// ===== 离开拦截：路由离开 / 刷新 / 关标签页（P0-2）=====
const leavePrompt = reactive({ open: false })
let pendingLeaveNext = null
onBeforeRouteLeave((to, from, next) => {
  if (!dirtyUnitIds.value.length || savingAny.value) {
    next()
    return
  }
  pendingLeaveNext = next
  leavePrompt.open = true
})
const resolveLeave = async (action) => {
  const next = pendingLeaveNext
  if (action === 'cancel') {
    leavePrompt.open = false
    pendingLeaveNext = null
    if (next) next(false)
    return
  }
  if (action === 'discard') {
    leavePrompt.open = false
    pendingLeaveNext = null
    if (next) next()
    return
  }
  const saved = await saveAllDirty()
  if (!saved) return
  leavePrompt.open = false
  pendingLeaveNext = null
  if (next) next()
}

const handleBeforeUnload = (event) => {
  if (!dirtyUnitIds.value.length) return
  event.preventDefault()
  event.returnValue = ''
}
const handleKeydown = (event) => {
  if (event.key === 'Escape') {
    if (dialog.open) { closeDialog(false); return }
    if (leavePrompt.open) resolveLeave('cancel')
    return
  }
  if ((event.ctrlKey || event.metaKey) && String(event.key).toLowerCase() === 's') {
    event.preventDefault()
    if (!mainSaveDisabled.value) saveAllDirty()
  }
}
onMounted(() => {
  window.addEventListener('beforeunload', handleBeforeUnload)
  window.addEventListener('keydown', handleKeydown)
  window.addEventListener('qm-theme-change', onThemeChange)
})
onBeforeUnmount(() => {
  window.removeEventListener('beforeunload', handleBeforeUnload)
  window.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('qm-theme-change', onThemeChange)
})

</script>

<style scoped>
.settings-tabs { display: flex; flex-wrap: wrap; gap: 6px; margin: 0 0 10px; padding: 4px; border: 1px solid var(--line); border-radius: 12px; background: #fff; }
.settings-tabs { position: sticky; top: var(--settings-topbar-h, 74px); z-index: 18; display: flex; flex-wrap: wrap; gap: 6px; margin: 0 0 10px; padding: 6px; border: 1px solid var(--line); border-radius: 12px; background: rgba(255, 255, 255, .97); box-shadow: 0 6px 18px rgba(30, 50, 40, .06); backdrop-filter: blur(6px); }
.settings-tabs button { display: inline-flex; align-items: center; gap: 6px; padding: 8px 14px; border: 0; border-radius: 9px; background: transparent; color: var(--ink-2); font-size: 13px; cursor: pointer; }
.settings-tabs button:hover { background: var(--pine-soft, #EDF5F0); color: var(--pine-deep); }
.settings-tabs button.on { background: var(--pine); color: #fff; font-weight: 600; }
.tab-dirty { min-width: 18px; padding: 0 5px; border-radius: 999px; background: var(--amber-soft, #FDF6E7); color: var(--amber, #A97417); font-size: 11px; line-height: 18px; text-align: center; }
.settings-tabs button.on .tab-dirty { background: rgba(255, 255, 255, .22); color: #fff; }
.settings-sections { position: sticky; top: calc(var(--settings-topbar-h, 74px) + var(--settings-tabs-h, 48px)); z-index: 17; display: flex; flex-wrap: wrap; gap: 8px; margin: 0 0 14px; padding: 8px 6px; background: rgba(248, 246, 239, .97); backdrop-filter: blur(6px); border-bottom: 1px solid rgba(0, 0, 0, .04); }
.settings-sections button { padding: 5px 11px; border: 1px solid var(--line); border-radius: 999px; background: #fff; color: var(--ink-2); font-size: 12px; cursor: pointer; }
.settings-sections button:hover { border-color: var(--pine); color: var(--pine-deep); }
.settings-sections button.on { border-color: var(--pine); background: var(--pine-soft, #EDF5F0); color: var(--pine-deep); font-weight: 600; }
.settings-layout.has-tabs { display: block; }
.card[id^="set-"] { scroll-margin-top: var(--settings-sticky-offset, 84px); }
.page-summary { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin: 0 0 14px; padding: 10px 13px; border-radius: var(--r-sm); background: var(--amber-soft, #FDF6E7); border-left: 2px solid var(--amber, #A97417); color: var(--ink-1); font-size: 12.5px; }
.page-summary.is-error { background: var(--cinnabar-soft); border-left-color: var(--cinnabar); }
.page-summary b { color: var(--pine-deep); }
.summary-link { padding: 0; border: 0; background: transparent; color: var(--cinnabar); font-size: 12.5px; text-align: left; text-decoration: underline; cursor: pointer; }
.scope-tag { margin-left: 8px; color: var(--ink-3); font-size: 11.5px; font-weight: 400; }
.dirty-badge { margin-left: 8px; padding: 1px 7px; border-radius: 999px; background: var(--amber-soft, #FDF6E7); color: var(--amber, #A97417); font-size: 11.5px; font-weight: 500; }
.unit-error { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin-top: 10px; padding: 9px 12px; border-radius: var(--r-sm); background: var(--cinnabar-soft); color: #8B3A26; font-size: 12.5px; }
.settings-main { padding-bottom: 76px; }
.save-bar { position: sticky; bottom: 12px; z-index: 20; display: flex; align-items: flex-start; gap: 16px; margin-top: 18px; padding: 12px 16px; border: 1px solid var(--line); border-radius: 12px; background: rgba(255, 255, 255, .97); box-shadow: 0 10px 30px rgba(30, 50, 40, .14); backdrop-filter: blur(6px); }
.save-bar.is-dirty { border-color: var(--pine); }
.save-bar.is-blocked { border-color: var(--cinnabar); }
.save-bar-info { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 6px; }
.save-bar-status { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; color: var(--ink-1); font-size: 13px; }
.save-bar-status b { color: var(--pine-deep); font-size: 13px; }
.save-bar-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.save-chip { display: inline-flex; align-items: center; gap: 6px; padding: 3px 10px; border: 1px solid var(--line); border-radius: 999px; background: #fff; color: var(--ink-2); font-size: 11.5px; cursor: pointer; }
.save-chip:hover { border-color: var(--pine); color: var(--pine-deep); }
.chip-hint { color: var(--ink-3); font-size: 10.5px; }
.save-chip:hover .chip-hint { color: var(--pine-deep); }
.save-chip.is-blocked { border-color: var(--cinnabar); color: var(--cinnabar); }
.chip-warn { color: var(--cinnabar); font-size: 11px; }
.save-bar-result { display: flex; align-items: flex-start; gap: 8px; padding: 7px 10px; border-radius: var(--r-sm); background: var(--jade-soft, #EDF5F0); color: var(--ink-1); font-size: 12.5px; line-height: 1.6; }
.save-bar-result.is-warn { background: var(--amber-soft, #FDF6E7); }
.save-bar-result.is-error { background: var(--cinnabar-soft); color: #8B3A26; }
.save-bar-result span { flex: 1; min-width: 0; }
.save-bar-actions { display: flex; flex: none; align-items: center; gap: 8px; padding-top: 2px; }
.dialog-mask { position: fixed; inset: 0; z-index: 120; display: flex; align-items: center; justify-content: center; padding: 20px; background: rgba(18, 32, 26, .42); }
.dialog { width: min(460px, 100%); padding: 18px 20px; border-radius: 14px; background: #fff; box-shadow: 0 20px 50px rgba(0, 0, 0, .22); }
.dialog-title { color: var(--pine-deep); font-size: 15px; font-weight: 600; }
.dialog-message { margin-top: 8px; color: var(--ink-2); font-size: 13px; line-height: 1.7; }
.dialog-actions { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; margin-top: 16px; }
.dialog .btn-danger { border-color: var(--cinnabar); background: var(--cinnabar); color: #fff; }
.save-notice-close { flex: none; border: 0; background: transparent; color: var(--ink-3); font-size: 16px; line-height: 1; cursor: pointer; }
.field-error { margin-top: 4px; color: var(--cinnabar); font-size: 12px; }
.choice-static { display: flex; align-items: center; min-height: 38px; padding: 0 12px; border: 1px dashed var(--line); border-radius: var(--r-sm); background: #FBF8EF; color: var(--ink-2); font-size: 12.5px; }
.field-warning { margin-top: 4px; color: var(--amber, #A97417); font-size: 12px; }
.input-invalid { border-color: var(--cinnabar) !important; }
.clear-flag { display: inline-flex; align-items: center; gap: 6px; margin-top: 6px; color: var(--ink-2); font-size: 12px; }
.rule-preview { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; margin-top: 16px; }
.rule-item { background: #FBF8EF; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 12px 14px; display: flex; flex-direction: column; gap: 3px; }
.rule-item b { font-family: var(--num); font-size: 21px; color: var(--pine-deep); }
.rule-item span { font-size: 11.5px; color: var(--ink-3); }
.inline-link { padding: 0; border: 0; background: transparent; color: var(--pine-deep); font-size: inherit; text-decoration: underline; cursor: pointer; }
.asr-result { margin-top: 10px; background: var(--jade-soft); border-radius: var(--r-sm); padding: 10px 12px; display: flex; flex-direction: column; gap: 3px; }
.asr-result b { color: var(--pine-deep); line-height: 1.5; }
.asr-result.bad { background: var(--cinnabar-soft); }
.asr-result.bad b { color: #8B3A26; }
.role-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.pay-compare { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; margin-top: 12px; }
.info-tile { padding: 12px 14px; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--paper, #FAFAF7); }
.info-tile b { display: block; margin-bottom: 6px; color: var(--pine-deep); font-size: 13px; }
.info-tile p { margin: 0 0 6px; font-size: 12.5px; line-height: 1.6; color: var(--ink-2); }
.info-tile p:last-child { margin-bottom: 0; }
.perm-block { margin-top: 16px; padding-top: 14px; border-top: 1px dashed var(--line); }
.perm-block-title { margin-bottom: 2px; color: var(--pine-deep); font-size: 13.5px; font-weight: 600; }
.seg-toggle { padding: 5px 12px; border: 1px solid var(--line); border-radius: 999px; background: #fff; color: var(--ink-2); font-size: 12px; cursor: pointer; }
.seg-toggle:hover { border-color: var(--pine); color: var(--pine-deep); }
.seg-toggle.on { border-color: var(--pine); background: var(--pine-soft, #EDF5F0); color: var(--pine-deep); font-weight: 600; }
.perm-menus.is-disabled { opacity: .55; }
.perm-menu-item.is-locked { color: var(--ink-3); }
.perm-menu-item.is-locked input { cursor: not-allowed; }
.perm-switches { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.perm-menus { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 6px 10px; margin-top: 8px; }
.perm-menu-groups { margin-top: 12px; max-height: 360px; overflow-y: auto; padding-right: 4px; }
.perm-menu-group { margin-top: 12px; padding-top: 10px; border-top: 1px dashed var(--line); }
.perm-menu-group-head { display: flex; align-items: center; gap: 8px; color: var(--pine-deep); font-size: 12.5px; cursor: pointer; }
.perm-menu-all { padding: 7px 10px; border-radius: var(--r-sm); background: var(--pine-soft, #EDF5F0); color: var(--pine-deep); }
.perm-menu-item { display: flex; align-items: center; gap: 6px; font-size: 12.5px; color: var(--ink-2); }
.goods-form { margin-top: 12px; padding: 12px; border: 1px dashed var(--line); border-radius: 12px; background: #fff; }
.redemption-box { margin-top: 18px; padding-top: 16px; border-top: 1px solid var(--line); }
.pay-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.pay-channel { min-width: 0; padding: 14px; border: 1px solid var(--line); border-radius: 12px; background: #FCFAF4; }
.pay-error { margin-top: 10px; padding: 9px 12px; border-radius: var(--r-sm); background: var(--cinnabar-soft); color: #8B3A26; font-size: 12.5px; }
.callback-box { margin-top: 12px; padding: 10px 12px; border-radius: var(--r-sm); background: var(--pine-soft, #EDF5F0); display: flex; flex-direction: column; gap: 5px; }
.callback-url { overflow-wrap: anywhere; color: var(--pine-deep); font-family: var(--num); font-size: 12px; user-select: all; }
.placeholder-list { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.placeholder-list code { padding: 2px 7px; border: 1px solid var(--line); border-radius: 6px; background: #FBF8EF; color: var(--pine-deep); font-size: 11.5px; }
.contract-editor { min-height: 280px; font-family: ui-monospace, SFMono-Regular, Consolas, monospace; font-size: 12.5px; }
.stock-warn { margin-top: 2px; color: var(--cinnabar); font-size: 11.5px; }
/* 外观只读说明：与顶栏快捷按钮保持单一入口，不再渲染可点击主题卡 */
.theme-readonly { margin-top: 14px; padding: 12px 14px; display: flex; align-items: center; gap: 10px; flex-wrap: wrap; border: 1px solid var(--line); border-radius: var(--r-sm); background: var(--c-fill, #FBF8EF); }
.theme-readonly-label { font-size: 12px; color: var(--ink-3); }
.theme-readonly b { font-size: 13px; color: var(--pine-deep); }
.theme-readonly .small { flex: 1 1 260px; min-width: 0; }

@media (max-width: 860px) {
  .settings-tabs { flex-wrap: nowrap; overflow-x: auto; scrollbar-width: none; scroll-snap-type: x proximity; -webkit-overflow-scrolling: touch;
    mask-image: linear-gradient(90deg, transparent 0, #000 14px, #000 calc(100% - 20px), transparent 100%);
    -webkit-mask-image: linear-gradient(90deg, transparent 0, #000 14px, #000 calc(100% - 20px), transparent 100%); }
  .settings-tabs::-webkit-scrollbar { display: none; }
  .settings-tabs button { flex: none; min-height: 44px; scroll-snap-align: center; padding: 0 14px; }
  .settings-sections { flex-wrap: nowrap; overflow-x: auto; scrollbar-width: none; scroll-snap-type: x proximity; }
  .settings-sections::-webkit-scrollbar { display: none; }
  .settings-sections button { flex: none; min-height: 44px; scroll-snap-align: start; padding: 0 14px; }
  /* 触控命中区：视觉不放大，靠内边距与整行高度到 44px */
  .save-bar .btn, .save-chip, .seg button, .seg-toggle { min-height: 44px; }
  .save-chip { padding: 0 14px; }
  .save-chip .chip-hint { display: none; }
  .input, .select, textarea.input { min-height: 44px; }
  .switch-row, .perm-menu-item, .perm-menu-group-head, .clear-flag, .perm-menu-all { min-height: 44px; }
  .perm-menu-item, .perm-menu-group-head { display: flex; align-items: center; }
  .pay-compare { grid-template-columns: 1fr; }
  .rule-preview { grid-template-columns: 1fr; }
  .role-grid, .perm-switches { grid-template-columns: 1fr; }
  .perm-menus { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .pay-grid { grid-template-columns: 1fr; }
  .save-bar { bottom: 8px; flex-direction: column; align-items: stretch; gap: 10px; padding: 10px 12px; }
  .save-bar-actions { justify-content: flex-end; }
  .save-bar-actions .btn { flex: 1 1 auto; }
  .settings-main { padding-bottom: 96px; }
  .scope-tag { display: block; margin: 4px 0 0; }
  .dirty-badge { margin-left: 6px; }
}
.login-log-summary { font-size: 12.5px; color: var(--ink-2); }
.login-log-summary b { color: var(--pine-deep); }
.login-log-summary .text-danger { color: var(--cinnabar); }
.login-log-table-wrap { margin-top: 10px; overflow-x: auto; border: 1px solid var(--line); border-radius: 10px; background: var(--card); }
.login-log-table { width: 100%; border-collapse: collapse; font-size: 12px; min-width: 720px; }
.login-log-table th, .login-log-table td { padding: 8px 10px; text-align: left; border-bottom: 1px solid var(--line); vertical-align: top; }
.login-log-table th { color: var(--ink-3); font-weight: 600; background: var(--paper); white-space: nowrap; }
.login-log-table tbody tr:last-child td { border-bottom: 0; }
.login-log-table tr.is-alert { background: rgba(176, 58, 46, .08); }
.login-log-table tr.is-failed:not(.is-alert) { background: rgba(196, 140, 30, .06); }
.login-log-msg { max-width: 320px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>
