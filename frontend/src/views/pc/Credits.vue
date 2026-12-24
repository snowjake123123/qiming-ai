<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">
          AI 积分与套餐
          <span v-if="currentOrgName" class="org-current">
            {{ isPlatformAdmin ? '当前企业：' : '本机构：' }}{{ currentOrgName }}
          </span>
        </div>
        <div class="page-sub">
          <template v-if="isPlatformAdmin && !selectedOrg">
            平台管理员请先选择企业，再查看和调整该企业的积分与套餐
          </template>
          <template v-else>
            AI 接待、质检、备课、改版、批改、出题、语音评测按规则扣积分；余额为 0 时只停 AI 功能，教务不受影响
          </template>
        </div>
      </div>
      <div class="page-actions">
        <button v-if="canLoad" class="btn btn-sm" :disabled="loading" @click="load">{{ loading ? '加载中…' : '刷新' }}</button>
      </div>
    </div>

    <!-- 平台管理员：先选企业，支持按名称 / 编码搜索；切换后立即重新加载 -->
    <div v-if="isPlatformAdmin" class="card org-picker">
      <div class="row" style="gap: 10px; flex-wrap: wrap; align-items: flex-start">
        <div>
          <b>选择企业</b>
          <div class="small muted">支持按企业名称或编码搜索；选中后页面展示该企业的积分、套餐和调整入口</div>
        </div>
        <span class="spacer"></span>
        <span v-if="selectedOrg" class="tag tag-cinnabar">当前企业：{{ selectedOrg.name }}（{{ selectedOrg.code }}）</span>
      </div>
      <div class="row" style="margin-top: 10px; gap: 10px; align-items: center">
        <input v-model.trim="orgKeyword" class="input" style="max-width: 340px" placeholder="输入企业名称或编码搜索" />
        <span class="small muted">{{ orgsLoading ? '加载中…' : filteredOrgs.length + ' 家企业' }}</span>
      </div>
      <div class="org-list">
        <button v-for="org in filteredOrgs" :key="org.id" type="button" class="org-option"
                :class="{ on: selectedOrg && selectedOrg.id === org.id }" @click="selectOrg(org)">
          <span class="org-option-name">
            <b>{{ org.name }}</b>
            <span class="small muted mono">{{ org.code }}</span>
          </span>
          <span class="tag" :class="selectedOrg && selectedOrg.id === org.id ? 'tag-jade' : 'tag-plain'">
            {{ selectedOrg && selectedOrg.id === org.id ? '当前选择' : '选择' }}
          </span>
        </button>
        <div v-if="!orgsLoading && !filteredOrgs.length" class="empty small">没有匹配的企业，请调整搜索关键词</div>
      </div>
    </div>

    <!-- 平台管理员未选企业：空态，不渲染任何调整入口 -->
    <div v-if="isPlatformAdmin && !selectedOrg" class="card empty-state">
      <div class="empty">
        <b>请先选择企业</b>
        <div class="small muted">选择企业后才能查看该企业的积分余额、套餐和扣分规则</div>
      </div>
    </div>

    <template v-else>
      <div class="grid grid-4">
        <div class="metric accent">
          <div class="m-label">当前积分余额</div>
          <div class="m-value">{{ overview.remaining ?? '--' }}<small>分</small></div>
          <div class="m-hint">{{ overview.packageName || '—' }} · {{ resetText }}</div>
        </div>
        <div class="metric">
          <div class="m-label">本月已用</div>
          <div class="m-value">{{ overview.used ?? 0 }}<small>分</small></div>
          <div class="m-hint">已用 {{ overview.used ?? 0 }} · 冻结 {{ overview.frozen ?? 0 }} · 占用 {{ overview.usedPercent ?? 0 }}%</div>
        </div>
        <div class="metric">
          <div class="m-label">充值 / 赠送余额</div>
          <div class="m-value">{{ overview.bonus ?? 0 }}<small>分</small></div>
          <div class="m-hint">月度重置不清零</div>
        </div>
        <div class="metric">
          <div class="m-label">套餐月额度</div>
          <div class="m-value">{{ overview.total ?? 0 }}<small>分</small></div>
          <div class="m-hint">每月自动重置</div>
        </div>
      </div>

      <div v-if="alertText" class="card pad-sm" style="margin-top: 12px; border-color: var(--cinnabar)">
        <b style="color: var(--cinnabar)">{{ alertText }}</b>
        <div class="small muted" style="margin-top: 4px">充值或升级套餐后立即恢复 AI 功能，历史教务数据不受影响。</div>
      </div>

      <div class="grid grid-2" style="margin-top: 14px">
        <div class="card">
          <div class="card-title">套餐与功能开关<span class="spacer"></span>
            <span class="tag tag-plain">{{ overview.packageName }}</span>
          </div>
          <div class="card-hint">后端按套餐校验接口，前端菜单按开通情况显示</div>
          <div class="stack" style="margin-top: 12px">
            <div v-for="plan in plans" :key="plan.code" class="plan-row" :class="{ on: plan.code === overview.packageCode }">
              <div class="plan-meta">
                <b>{{ plan.name }}</b>
                <span class="small muted">{{ plan.description }}</span>
                <div class="small muted">月额度 {{ plan.monthlyCredits }} 分 · {{ (plan.featureNames || []).join(' / ') }}</div>
              </div>
              <button v-if="canAdjust && plan.code !== overview.packageCode" class="btn btn-sm" :disabled="saving"
                      @click="activate(plan)">开通</button>
              <span v-else-if="plan.code === overview.packageCode" class="tag tag-jade">当前套餐</span>
              <span v-else-if="!isIncludedLowerPlan(plan)" class="tag tag-plain">未开通</span>
            </div>
          </div>
          <div class="feature-list" style="margin-top: 12px">
            <span v-for="feature in featureCatalog" :key="feature.code" class="tag"
                  :class="flags[feature.code] === false ? 'tag-plain' : 'tag-jade'">
              {{ feature.name }}{{ flags[feature.code] === false ? '（未开通）' : '' }}
            </span>
          </div>
        </div>

        <div v-if="canAdjust" class="card">
          <div class="card-title">充值 / 赠送积分<span class="spacer"></span>
            <span class="small muted">充值余额不随月度重置清零</span>
          </div>
          <div class="stack" style="margin-top: 12px">
            <div class="seg">
              <button :class="{ on: recharge.type === 'RECHARGE' }" @click="recharge.type = 'RECHARGE'">充值</button>
              <button :class="{ on: recharge.type === 'GIFT' }" @click="recharge.type = 'GIFT'">赠送</button>
            </div>
            <div class="field">
              <label>积分数量</label>
              <input v-model.number="recharge.credits" type="number" min="1" class="input" placeholder="如 10000" />
            </div>
            <div class="field">
              <label>金额（可选，仅记录）</label>
              <input v-model="recharge.amount" class="input" placeholder="如 990.00" />
            </div>
            <div class="field">
              <label>备注</label>
              <input v-model.trim="recharge.note" class="input" placeholder="如 旗舰版年费赠送 / 渠道充值" />
            </div>
            <button class="btn btn-primary" :disabled="saving" @click="submitRecharge">
              {{ saving ? '提交中…' : '确认入账' }}
            </button>
          </div>
          <div class="small muted" style="margin-top: 12px">
            余额低于 20% / 10% 会生成预警待办；用完后 AI 接待、质检、备课、测评暂停，排课收费不受影响。
          </div>
        </div>

        <div v-else class="card">
          <div class="card-title">充值 / 赠送积分</div>
          <div class="card-hint">充值、赠送与套餐调整仅平台管理员可操作，校长仅可查看本机构数据</div>
          <div class="stack" style="margin-top: 12px">
            <div class="small muted">
              本机构当前充值 / 赠送余额 {{ overview.bonus ?? 0 }} 分；历史记录可在下方「充值记录」查看。
              如需充值或调整套餐，请联系平台管理员。
            </div>
          </div>
        </div>
      </div>

      <div class="card" style="margin-top: 14px; padding: 0; overflow: hidden">
        <div class="row" style="padding: 12px 16px; border-bottom: 1px solid var(--line); flex-wrap: wrap; gap: 8px">
          <div class="seg">
            <button v-if="canManageQuota" :class="{ on: tab === 'quota' }" @click="tab = 'quota'">额度管控</button>
            <button :class="{ on: tab === 'rules' }" @click="tab = 'rules'">功能计费规则</button>
            <button :class="{ on: tab === 'logs' }" @click="tab = 'logs'">积分明细</button>
            <button :class="{ on: tab === 'recharges' }" @click="tab = 'recharges'">充值记录</button>
          </div>
          <span class="spacer"></span>
          <span class="small muted">
            {{ tab === 'quota' ? '四级额度：机构总 / 校区 / 岗位 / 个人；生成前冻结，成功后结算，失败退回，超额立即拦截' : (canAdjust ? '单价与计费方式可按企业单独调整，改完立即生效' : '单价与计费方式由平台管理员按企业统一维护') }}
          </span>
        </div>

        <div v-if="tab === 'rules'" class="table-wrap">
          <table class="table">
            <thead>
            <tr>
              <th>功能</th>
              <th>说明</th>
              <th style="width: 130px">计费方式</th>
              <th style="width: 170px">单价</th>
              <th style="width: 100px">状态</th>
              <th v-if="canAdjust" style="width: 90px; text-align: right">操作</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="rule in rules" :key="rule.action">
              <td>
                <b>{{ rule.name }}</b>
                <span v-if="rule.highCost" class="tag tag-amber" style="margin-left: 4px">高消耗</span>
                <div class="small muted mono">{{ rule.action }}</div>
              </td>
              <td class="small muted">{{ rule.description }}</td>
              <td>
                <select v-if="canAdjust" v-model="rule.billingMode" class="select" style="width: 110px">
                  <option value="PER_CALL">按次</option>
                  <option value="PER_SECOND">按秒</option>
                  <option value="PER_MINUTE">按分钟</option>
                  <option value="PER_TOKEN">按千 Token</option>
                </select>
                <span v-else>{{ rule.billingModeLabel || billingModeLabel(rule.billingMode) }}</span>
              </td>
              <td>
                <div class="row" style="gap: 4px; align-items: center">
                  <input v-if="canAdjust" v-model.number="rule.credits" type="number" min="0" class="input" style="width: 84px" />
                  <span v-else class="mono">{{ rule.credits }}</span>
                  <span class="small muted">积分/{{ rule.unitName || unitName(rule.billingMode) }}</span>
                </div>
              </td>
              <td>
                <button v-if="canAdjust" class="tag" :class="rule.enabled ? 'tag-jade' : 'tag-plain'"
                        @click="rule.enabled = !rule.enabled">
                  {{ rule.enabled ? '已启用' : '已停用' }}
                </button>
                <span v-else class="tag" :class="rule.enabled ? 'tag-jade' : 'tag-plain'">
                  {{ rule.enabled ? '已启用' : '已停用' }}
                </span>
              </td>
              <td v-if="canAdjust" style="text-align: right">
                <button class="btn btn-sm" @click="saveRule(rule)">保存</button>
              </td>
            </tr>
            </tbody>
          </table>
          <div v-if="!canAdjust" class="quota-tip small muted" style="padding: 10px 16px">
            单价与计费方式由平台管理员维护；岗位授权与开关请切到「额度管控 → 功能计费与授权」配置。
          </div>
        </div>

        <div v-else-if="tab === 'logs'" class="table-wrap">
          <table class="table">
            <thead>
            <tr>
              <th>时间</th>
              <th>动作</th>
              <th>业务</th>
              <th>模型</th>
              <th>Token</th>
              <th>扣分</th>
              <th>余额</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="row in logs" :key="row.id">
              <td class="small muted">{{ formatTime(row.createdAt) }}</td>
              <td><b :title="row.action">{{ actionName(row.action) }}</b></td>
              <td class="small">{{ bizLabel(row.bizType) }}</td>
              <td class="small muted">{{ row.model || '—' }}</td>
              <td class="mono">{{ row.tokens }}</td>
              <td><span class="tag" :class="row.credits > 0 ? 'tag-cinnabar' : 'tag-plain'">-{{ row.credits }}</span></td>
              <td class="mono">{{ row.balanceAfter }}</td>
            </tr>
            <tr v-if="!logs.length"><td colspan="7"><div class="empty">还没有积分明细</div></td></tr>
            </tbody>
          </table>
        </div>

        <div v-else-if="tab === 'recharges'" class="table-wrap">
          <table class="table">
            <thead>
            <tr>
              <th>时间</th>
              <th>类型</th>
              <th>积分</th>
              <th>金额</th>
              <th>入账后余额</th>
              <th>备注</th>
            </tr>
            </thead>
            <tbody>
            <tr v-for="row in recharges" :key="row.id">
              <td class="small muted">{{ formatTime(row.createdAt) }}</td>
              <td><span class="tag" :class="row.type === 'GIFT' ? 'tag-amber' : 'tag-jade'">{{ rechargeLabel(row.type) }}</span></td>
              <td><b class="mono">+{{ row.credits }}</b></td>
              <td class="mono">{{ row.amount || '—' }}</td>
              <td class="mono">{{ row.balanceAfter }}</td>
              <td class="small muted">{{ row.note || '—' }}</td>
            </tr>
            <tr v-if="!recharges.length"><td colspan="6"><div class="empty">还没有充值或赠送记录</div></td></tr>
            </tbody>
          </table>
        </div>

        <div v-else-if="tab === 'quota'" class="quota-wrap">
          <div class="quota-toolbar">
            <div class="seg">
              <button :class="{ on: quotaTab === 'features' }" @click="quotaTab = 'features'">功能计费与授权</button>
              <button :class="{ on: quotaTab === 'rules' }" @click="quotaTab = 'rules'">岗位 / 个人额度</button>
              <button :class="{ on: quotaTab === 'grants' }" @click="quotaTab = 'grants'">临时提额</button>
              <button :class="{ on: quotaTab === 'ledger' }" @click="quotaTab = 'ledger'">冻结与结算流水</button>
              <button :class="{ on: quotaTab === 'alerts' }" @click="quotaTab = 'alerts'">
                异常预警 <b v-if="quotaAlerts.length">({{ quotaAlerts.length }})</b>
              </button>
            </div>
            <span class="spacer"></span>
            <button class="btn btn-sm" :disabled="loading" @click="reloadQuota">{{ loading ? '刷新中…' : '刷新' }}</button>
          </div>

          <template v-if="quotaTab === 'features'">
            <div class="quota-tip">
              勾选哪些岗位可用对应功能；「克隆人视频」「录音识别」等高消耗功能默认只对授权岗位开放，关闭后调用会立即拦截。单价与计费方式由平台管理员维护。
            </div>
            <div class="table-wrap">
              <table class="table">
                <thead>
                <tr>
                  <th>功能</th>
                  <th style="width: 110px">计费方式</th>
                  <th style="width: 160px">单价</th>
                  <th>授权岗位</th>
                  <th style="width: 90px">状态</th>
                  <th style="width: 90px; text-align: right">操作</th>
                </tr>
                </thead>
                <tbody>
                <tr v-for="rule in quotaFeatures" :key="rule.action">
                  <td>
                    <b>{{ rule.name }}</b>
                    <span v-if="rule.highCost" class="tag tag-amber" style="margin-left: 4px">高消耗</span>
                    <div class="small muted mono">{{ rule.action }}</div>
                    <div class="small muted">{{ rule.description }}</div>
                  </td>
                  <td>{{ rule.billingModeLabel || billingModeLabel(rule.billingMode) }}</td>
                  <td class="mono">{{ rule.credits }} 积分/{{ rule.unitName || unitName(rule.billingMode) }}</td>
                  <td class="small">
                    <span v-if="rule.allRoles" class="tag tag-plain">全部角色</span>
                    <template v-else>
                      <span v-for="code in rule.authorizedRoles" :key="code" class="tag tag-jade quota-tag">{{ roleLabel(code) }}</span>
                    </template>
                  </td>
                  <td>
                    <span class="tag" :class="rule.enabled ? 'tag-jade' : 'tag-plain'">{{ rule.enabled ? '已启用' : '已关闭' }}</span>
                  </td>
                  <td style="text-align: right">
                    <button class="btn btn-sm" @click="openFeature(rule)">配置</button>
                  </td>
                </tr>
                </tbody>
              </table>
            </div>
          </template>

          <template v-else-if="quotaTab === 'rules'">
            <div class="quota-tip">
              四级额度：机构总（套餐月额度 + 充值余额）→ 校区/部门 → 岗位/角色 → 个人；规则按自然日或自然月限制，超出后对应范围生成前直接拦截。
              未配置个人/岗位规则时，默认单个非管理员员工月度上限为机构可用额度的 50%，防止单账号耗尽全机构额度；配置规则或临时提额后以配置为准。
            </div>
            <div class="quota-form">
              <div class="field">
                <label>额度范围</label>
                <select v-model="ruleForm.scopeType" class="select" @change="onRuleScopeChange">
                  <option value="ORG">机构总</option>
                  <option value="CAMPUS">校区 / 部门</option>
                  <option value="ROLE">岗位 / 角色</option>
                  <option value="USER">个人</option>
                </select>
              </div>
              <div v-if="ruleForm.scopeType !== 'ORG'" class="field">
                <label>对象</label>
                <select v-model="ruleForm.scopeKey" class="select">
                  <option value="">请选择</option>
                  <template v-if="ruleForm.scopeType === 'CAMPUS'">
                    <option v-for="c in quotaOptions.campuses || []" :key="c.id" :value="String(c.id)">{{ c.name }}</option>
                  </template>
                  <template v-else-if="ruleForm.scopeType === 'ROLE'">
                    <option v-for="r in quotaOptions.roles || []" :key="r.code" :value="r.code">{{ r.name }}（{{ r.code }}）</option>
                  </template>
                  <template v-else>
                    <option v-for="u in quotaOptions.users || []" :key="u.id" :value="String(u.id)">
                      {{ u.name }}（{{ u.username }} · {{ u.roleName }}）
                    </option>
                  </template>
                </select>
              </div>
              <div class="field">
                <label>周期</label>
                <select v-model="ruleForm.period" class="select">
                  <option value="DAY">日额度</option>
                  <option value="MONTH">月额度</option>
                </select>
              </div>
              <div class="field">
                <label>额度上限（积分）</label>
                <input v-model.number="ruleForm.limitCredits" type="number" min="0" class="input" placeholder="如 1000" />
              </div>
              <div class="field">
                <label>备注（可选）</label>
                <input v-model.trim="ruleForm.note" class="input" maxlength="200" placeholder="如 招生顾问月度上限" />
              </div>
              <div class="quota-form-actions">
                <button class="btn btn-primary btn-sm" :disabled="quotaSaving" @click="saveQuotaRule">
                  {{ ruleForm.id ? '保存修改' : '新增 / 更新规则' }}
                </button>
                <button v-if="ruleForm.id" class="btn btn-sm" @click="resetRuleForm">取消修改</button>
              </div>
            </div>
            <div class="table-wrap">
              <table class="table">
                <thead>
                <tr>
                  <th>范围</th>
                  <th>对象</th>
                  <th>周期</th>
                  <th>上限（含提额）</th>
                  <th>已用 / 冻结</th>
                  <th>剩余</th>
                  <th>使用率</th>
                  <th>状态</th>
                  <th style="text-align: right">操作</th>
                </tr>
                </thead>
                <tbody>
                <tr v-for="row in quotaRules" :key="row.id">
                  <td><span class="tag tag-plain">{{ row.scopeTypeLabel }}</span></td>
                  <td class="small"><b>{{ row.targetName }}</b><div v-if="row.note" class="small muted">{{ row.note }}</div></td>
                  <td><span class="tag" :class="row.period === 'DAY' ? 'tag-amber' : 'tag-jade'">{{ row.period === 'DAY' ? '日' : '月' }}</span></td>
                  <td class="mono">
                    {{ row.effectiveLimit }}
                    <div v-if="row.grantCredits > 0" class="small muted">基础 {{ row.limitCredits }} + 提额 {{ row.grantCredits }}</div>
                  </td>
                  <td class="mono">{{ row.used }}</td>
                  <td class="mono">{{ row.remaining }}</td>
                  <td>
                    <div class="quota-progress">
                      <i :style="{ width: row.usagePercent + '%', background: row.usagePercent >= 100 ? 'var(--cinnabar)' : row.usagePercent >= 80 ? '#C58B2A' : 'var(--jade)' }"></i>
                    </div>
                    <span class="small mono">{{ row.usagePercent }}%</span>
                  </td>
                  <td><span class="tag" :class="row.enabled ? 'tag-jade' : 'tag-plain'">{{ row.enabled ? '生效中' : '已停用' }}</span></td>
                  <td style="text-align: right">
                    <button class="btn btn-sm" @click="editQuotaRule(row)">修改</button>
                    <button class="btn btn-sm btn-ghost danger" @click="removeQuotaRule(row)">删除</button>
                  </td>
                </tr>
                <tr v-if="!quotaRules.length"><td colspan="9"><div class="empty">还没有配置额度规则；未配置范围只受机构总额度约束</div></td></tr>
                </tbody>
              </table>
            </div>
          </template>

          <template v-else-if="quotaTab === 'grants'">
            <div class="quota-tip">
              临时提额在有效期截止前叠加到对应范围的周期额度上，到期自动失效；可随时撤销。适用于活动冲刺、临时加班或特殊岗位放量。
            </div>
            <div class="quota-form">
              <div class="field">
                <label>提额范围</label>
                <select v-model="grantForm.scopeType" class="select" @change="grantForm.scopeKey = ''">
                  <option value="ROLE">岗位 / 角色</option>
                  <option value="USER">个人</option>
                  <option value="CAMPUS">校区 / 部门</option>
                  <option value="ORG">机构总</option>
                </select>
              </div>
              <div v-if="grantForm.scopeType !== 'ORG'" class="field">
                <label>对象</label>
                <select v-model="grantForm.scopeKey" class="select">
                  <option value="">请选择</option>
                  <template v-if="grantForm.scopeType === 'CAMPUS'">
                    <option v-for="c in quotaOptions.campuses || []" :key="c.id" :value="String(c.id)">{{ c.name }}</option>
                  </template>
                  <template v-else-if="grantForm.scopeType === 'ROLE'">
                    <option v-for="r in quotaOptions.roles || []" :key="r.code" :value="r.code">{{ r.name }}（{{ r.code }}）</option>
                  </template>
                  <template v-else>
                    <option v-for="u in quotaOptions.users || []" :key="u.id" :value="String(u.id)">{{ u.name }}（{{ u.username }}）</option>
                  </template>
                </select>
              </div>
              <div class="field">
                <label>增加积分</label>
                <input v-model.number="grantForm.credits" type="number" min="1" class="input" placeholder="如 5000" />
              </div>
              <div class="field">
                <label>有效期至</label>
                <input v-model="grantForm.expiresAt" type="datetime-local" class="input" />
              </div>
              <div class="field">
                <label>提额原因（必填）</label>
                <input v-model.trim="grantForm.reason" class="input" maxlength="200" placeholder="如 双十二活动临时放量" />
              </div>
              <div class="quota-form-actions">
                <button class="btn btn-primary btn-sm" :disabled="quotaSaving" @click="saveGrant">确认提额</button>
              </div>
            </div>
            <div class="table-wrap">
              <table class="table">
                <thead>
                <tr>
                  <th>范围 / 对象</th>
                  <th>增加积分</th>
                  <th>有效期至</th>
                  <th>原因</th>
                  <th>创建人 / 时间</th>
                  <th>状态</th>
                  <th style="text-align: right">操作</th>
                </tr>
                </thead>
                <tbody>
                <tr v-for="row in quotaGrants" :key="row.id">
                  <td><span class="tag tag-plain">{{ row.scopeTypeLabel }}</span> <b class="small">{{ row.targetName }}</b></td>
                  <td class="mono">+{{ row.credits }}</td>
                  <td class="small mono">{{ formatTime(row.expiresAt) }}</td>
                  <td class="small">{{ row.reason || '—' }}</td>
                  <td class="small muted">{{ row.createdByName || '管理员' }}<div>{{ formatTime(row.createdAt) }}</div></td>
                  <td><span class="tag" :class="row.active ? 'tag-jade' : 'tag-plain'">{{ row.statusLabel }}</span></td>
                  <td style="text-align: right">
                    <button v-if="row.active" class="btn btn-sm btn-ghost danger" @click="revokeGrant(row)">撤销</button>
                  </td>
                </tr>
                <tr v-if="!quotaGrants.length"><td colspan="7"><div class="empty">还没有临时提额记录</div></td></tr>
                </tbody>
              </table>
            </div>
          </template>

          <template v-else-if="quotaTab === 'ledger'">
            <div class="quota-tip">
              每笔使用从「生成前预估冻结 → 成功后按实际结算 → 失败/超时自动退回」全程留痕；超限或未授权调用记为「已拦截」。
            </div>
            <div class="row quota-filter">
              <select v-model="ledgerFilter.status" class="select" style="width: 130px" @change="searchLedger">
                <option value="ALL">全部状态</option>
                <option value="FROZEN">冻结中</option>
                <option value="SETTLED">已结算</option>
                <option value="RELEASED">已退回</option>
                <option value="DENIED">已拦截</option>
              </select>
              <input v-model.trim="ledgerFilter.keyword" class="input" style="width: 220px"
                     placeholder="搜索员工 / 功能 / 说明" @keyup.enter="searchLedger" />
              <button class="btn btn-sm" @click="searchLedger">查询</button>
              <button class="btn btn-sm" :disabled="ledgerExporting" @click="exportLedger">
                {{ ledgerExporting ? '导出中…' : '导出 CSV' }}
              </button>
              <span class="spacer"></span>
              <span class="small muted">共 {{ quotaLedgerTotal }} 条 · 第 {{ quotaLedgerPage }} 页</span>
            </div>
            <div class="table-wrap">
              <table class="table">
                <thead>
                <tr>
                  <th>时间</th>
                  <th>使用人 / 角色</th>
                  <th>功能</th>
                  <th>计费计算</th>
                  <th>预估冻结</th>
                  <th>实际结算</th>
                  <th>状态</th>
                  <th>说明</th>
                </tr>
                </thead>
                <tbody>
                <tr v-for="row in quotaLedgerRows" :key="row.id">
                  <td class="small muted">{{ formatTime(row.createdAt) }}</td>
                  <td class="small"><b>{{ row.userName }}</b><div class="small muted">{{ row.roleLabel || row.role }}</div></td>
                  <td class="small"><b>{{ row.actionName }}</b><div class="small muted mono">{{ row.action }}</div></td>
                  <td class="small">{{ row.billingModeLabel }} · {{ formatQty(row.quantity) }} {{ row.unitName }} × {{ row.unitPrice }}</td>
                  <td class="mono">{{ row.estimatedCredits ?? 0 }}</td>
                  <td class="mono">{{ row.status === 'SETTLED' ? (row.finalCredits ?? 0) : '—' }}</td>
                  <td><span class="tag" :class="ledgerTone(row.status)">{{ row.statusLabel }}</span></td>
                  <td class="small muted">
                    {{ row.note || '—' }}
                    <div v-if="row.reason" class="small" style="color: var(--cinnabar)">{{ row.reason }}</div>
                  </td>
                </tr>
                <tr v-if="!quotaLedgerRows.length"><td colspan="8"><div class="empty">还没有额度流水</div></td></tr>
                </tbody>
              </table>
            </div>
            <div class="row" style="justify-content: flex-end; gap: 8px; margin-top: 10px">
              <button class="btn btn-sm" :disabled="quotaLedgerPage <= 1" @click="changeLedgerPage(quotaLedgerPage - 1)">上一页</button>
              <button class="btn btn-sm" :disabled="quotaLedgerPage * 20 >= quotaLedgerTotal" @click="changeLedgerPage(quotaLedgerPage + 1)">下一页</button>
            </div>
          </template>

          <template v-else-if="quotaTab === 'alerts'">
            <div class="quota-tip">
              额度达到 80% 会生成预警待办并在此列出，达到 100% 后继续调用会被立即拦截；同时汇总近 7 天拦截记录与超时未结算冻结。
            </div>
            <div v-if="quotaAlerts.length" class="stack">
              <div v-for="(item, index) in quotaAlerts" :key="index" class="quota-alert" :class="item.level === 'DANGER' ? 'danger' : 'warn'">
                <span class="tag" :class="item.level === 'DANGER' ? 'tag-cinnabar' : 'tag-amber'">
                  {{ item.level === 'DANGER' ? '严重' : '预警' }}
                </span>
                <div style="flex: 1; min-width: 0">
                  <b>{{ item.title }}</b>
                  <div class="small muted" style="margin-top: 3px">{{ item.detail }}</div>
                </div>
              </div>
            </div>
            <div v-else class="empty">当前没有额度异常预警，所有额度仍在安全水位内</div>
          </template>
        </div>
      </div>
    </template>

    <Drawer :open="featureOpen" :title="'功能授权 · ' + (featureForm.name || '')" @close="featureOpen = false">
      <div class="stack">
        <div class="info-line">
          计费方式：{{ featureForm.billingModeLabel }} · 单价 {{ featureForm.credits }} 积分/{{ featureForm.unitName }}
          <span v-if="featureForm.highCost"> · 高消耗功能</span>
        </div>
        <div class="field">
          <label>启用状态</label>
          <label class="quota-check">
            <input type="checkbox" v-model="featureForm.enabled" />
            <span>{{ featureForm.enabled ? '已启用（授权岗位可调用）' : '已关闭（所有角色调用都会立即拦截）' }}</span>
          </label>
        </div>
        <div class="field">
          <label>授权岗位（一个都不勾选表示全部角色可用；高消耗功能建议只勾选需要的岗位）</label>
          <div class="quota-role-grid">
            <label v-for="role in quotaOptions.featureRoles || []" :key="role.code" class="quota-check">
              <input type="checkbox" :value="role.code" v-model="featureForm.roles" />
              <span>{{ role.name }}（{{ role.code }}）</span>
            </label>
          </div>
        </div>
        <div class="row">
          <button class="btn" @click="featureOpen = false">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="quotaSaving" @click="saveFeature">
            {{ quotaSaving ? '保存中…' : '保存授权与开关' }}
          </button>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api, downloadCsv } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Toast from '../../components/Toast.vue'
import Drawer from '../../components/Drawer.vue'

const auth = useAuthStore()
const loading = ref(false)
const saving = ref(false)
const initialQuotaManager = ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role)
const tab = ref(initialQuotaManager ? 'quota' : 'rules')
const overview = ref({})
const logs = ref([])
const recharges = ref([])
const plans = ref([])
const rules = ref([])
const flags = ref({})
const featureCatalog = ref([])
const toast = ref('')
const recharge = reactive({ type: 'RECHARGE', credits: 10000, amount: '', note: '' })

// ---------- AI 额度与成本管控 ----------
const quotaData = ref({})
const quotaLoading = ref(false)
const quotaSaving = ref(false)
const quotaTab = ref('features')
const quotaLedgerRows = ref([])
const quotaLedgerTotal = ref(0)
const quotaLedgerPage = ref(1)
const ledgerExporting = ref(false)
const ledgerFilter = reactive({ status: 'ALL', keyword: '' })
const featureOpen = ref(false)
const featureForm = reactive({
  action: '', name: '', enabled: true, roles: [], credits: 0,
  billingModeLabel: '', unitName: '', highCost: false
})

function defaultGrantExpiry() {
  const d = new Date(Date.now() + 7 * 24 * 3600 * 1000)
  const pad = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`
}

const ruleForm = reactive({
  id: null, scopeType: 'ROLE', scopeKey: '', period: 'MONTH', limitCredits: 1000, enabled: true, note: ''
})
const grantForm = reactive({
  scopeType: 'ROLE', scopeKey: '', credits: 1000, expiresAt: defaultGrantExpiry(), reason: ''
})
const quotaOptions = computed(() => quotaData.value.options || {})
const quotaFeatures = computed(() => quotaData.value.features || [])
const quotaRules = computed(() => quotaData.value.quotaRules || [])
const quotaGrants = computed(() => quotaData.value.grants || [])
const quotaAlerts = computed(() => quotaData.value.alerts || [])

// 平台管理员必须先选企业；校长只读本机构
const orgs = ref([])
const orgsLoading = ref(false)
const orgKeyword = ref('')
const selectedOrg = ref(null)
// 企业切换时的请求序号，保证只展示最后一次选择的企业数据
let loadSeq = 0
const isPlatformAdmin = computed(() => auth.user?.role === 'PLATFORM_ADMIN')
const canAdjust = computed(() => isPlatformAdmin.value)
// 机构额度 / 功能授权由校长管理本机构，平台管理员按所选企业管理
const canManageQuota = computed(() => isPlatformAdmin.value || auth.user?.role === 'BOSS')
const canLoad = computed(() => !isPlatformAdmin.value || Boolean(selectedOrg.value))
const currentOrgName = computed(() => isPlatformAdmin.value
  ? (selectedOrg.value?.name || '')
  : (auth.user?.orgName || ''))
const targetOrgId = () => (isPlatformAdmin.value ? selectedOrg.value?.id : undefined)
// 已开通更高版本套餐时，低版本套餐属于已包含能力，不再显示「未开通」
const PLAN_LEVEL = { BASIC: 1, STANDARD: 2, FLAGSHIP: 3 }
const isIncludedLowerPlan = (plan) => {
  const currentLevel = PLAN_LEVEL[overview.value.packageCode] || 0
  const planLevel = PLAN_LEVEL[plan?.code] || 0
  return currentLevel > 0 && planLevel > 0 && planLevel < currentLevel
}

const filteredOrgs = computed(() => {
  const keyword = orgKeyword.value.trim().toLowerCase()
  if (!keyword) return orgs.value
  return orgs.value.filter((org) => String(org.name || '').toLowerCase().includes(keyword)
    || String(org.code || '').toLowerCase().includes(keyword))
})

const resetText = computed(() => (overview.value.resetDate ? `${overview.value.resetDate} 重置` : '—'))
const alertText = computed(() => {
  const level = overview.value.alertLevel
  if (level === 'EMPTY') return 'AI 额度已用完：AI 接待、质检、备课、测评等已暂停'
  if (level === 'WARN') return 'AI 额度已使用超过 80%，建议提前充值或调整额度上限'
  if (level === 'CRITICAL') return 'AI 额度即将用完，建议立即充值'
  return ''
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2200)
}
const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '—')
// 动作中文名兜底：即使旧机构还没同步到最新规则，积分明细也不会直接显示英文 action
const ACTION_LABELS = {
  quality_reply: '质检推荐话术',
  checkin_comment_image: '打卡图片点评',
  checkin_audio: '打卡语音点评',
  sales_opening: '首响话术',
  parent_reply: '家长回复建议',
  note_structure: '通话备注整理',
  assessment_review: '测评解读',
  morning_brief: '校长早报',
  lead_reply: '线索回复建议',
  minutes: '沟通纪要',
  wecom_memory: '客户记忆',
  parent_profile: '家长画像',
  announcement: '通知公告生成',
  material_ocr: '教材图片识别',
  quiz_comment: '测验点评'
}
const actionName = (action) => rules.value.find((rule) => rule.action === action)?.name
  || ACTION_LABELS[action] || '其他 AI 调用'
const rechargeLabel = (type) => ({ RECHARGE: '充值', GIFT: '赠送', ADJUST: '调整' }[type] || type)
const bizLabel = (biz) => ({
  RECEPTION: '接待', LESSON_PLAN: '备课', COURSEWARE: '课件', HOMEWORK: '作业',
  ASSESSMENT: '测评', TEACHING: '教学', OPERATION: '经营', AI: 'AI 调用'
}[biz] || '其他')

const loadOrgs = async () => {
  if (!isPlatformAdmin.value) return
  orgsLoading.value = true
  try {
    orgs.value = (await api.switchableOrgs()) || []
  } catch (e) {
    notify(e.message)
  } finally {
    orgsLoading.value = false
  }
}

const selectOrg = (org) => {
  if (selectedOrg.value?.id === org.id) return
  selectedOrg.value = org
  orgKeyword.value = ''
  load()
}

const clearData = () => {
  overview.value = {}
  rules.value = []
  logs.value = []
  recharges.value = []
  plans.value = []
  flags.value = {}
  featureCatalog.value = []
  quotaData.value = {}
  quotaLedgerRows.value = []
  quotaLedgerTotal.value = 0
  quotaLedgerPage.value = 1
}

const load = async () => {
  // 切换企业时若上一次请求还没回来，用序号丢弃旧响应，避免把 A 的数据显示到 B 上
  const seq = ++loadSeq
  // 平台管理员未选企业：保持空态，不去读取任意企业数据
  if (isPlatformAdmin.value && !selectedOrg.value) {
    clearData()
    loading.value = false
    return
  }
  loading.value = true
  try {
    const orgId = targetOrgId()
    const [summary, plansData, featureData, logData, rechargeData] = await Promise.all([
      api.creditsOverview(orgId), api.packages(orgId), api.features(orgId),
      api.creditLogs(50, orgId), api.creditRecharges(30, orgId)
    ])
    if (seq !== loadSeq) return
    overview.value = summary || {}
    rules.value = (summary?.rules || []).map((rule) => ({ ...rule }))
    logs.value = logData || []
    recharges.value = rechargeData || []
    plans.value = plansData?.items || []
    flags.value = featureData?.flags || {}
    featureCatalog.value = featureData?.catalog || []
    if (!recharge.credits) recharge.credits = summary?.monthlyCredits || 10000
    if (canManageQuota.value) {
      const [quotaOverviewData, ledgerData] = await Promise.all([
        api.quotaOverview(orgId),
        api.quotaLedger({ ...ledgerParams(), page: 1, size: 20 })
      ])
      if (seq !== loadSeq) return
      quotaData.value = quotaOverviewData || {}
      quotaLedgerRows.value = ledgerData?.items || []
      quotaLedgerTotal.value = Number(ledgerData?.total || 0)
      quotaLedgerPage.value = 1
    }
  } catch (e) {
    if (seq === loadSeq) notify(e.message)
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

// 所有调整动作统一校验：仅平台管理员，且必须已选企业
const ensureWritable = () => {
  if (!canAdjust.value) {
    notify('仅平台管理员可调整积分与套餐')
    return false
  }
  if (isPlatformAdmin.value && !selectedOrg.value) {
    notify('请先选择企业')
    return false
  }
  return true
}

const billingModeLabel = (mode) => ({ PER_CALL: '按次', PER_SECOND: '按秒', PER_MINUTE: '按分钟', PER_TOKEN: '按千 Token' }[mode] || '按次')
const unitName = (mode) => ({ PER_CALL: '次', PER_SECOND: '秒', PER_MINUTE: '分钟', PER_TOKEN: '千 Token' }[mode] || '次')
const formatQty = (value) => {
  if (value === null || value === undefined || value === '') return '0'
  const num = Number(value)
  return Math.abs(num - Math.round(num)) < 0.0001 ? String(Math.round(num)) : num.toFixed(2)
}
const ledgerTone = (status) => ({ FROZEN: 'tag-amber', SETTLED: 'tag-jade', RELEASED: 'tag-plain', DENIED: 'tag-cinnabar' }[status] || 'tag-plain')
const roleLabel = (code) => (quotaOptions.value.featureRoles || []).find((r) => r.code === code)?.name
  || ({ BOSS: '校长', SALES: '招生顾问', TEACHER: '老师', FINANCE: '财务', PARENT: '家长', PLATFORM_ADMIN: '平台管理员' }[code] || code)

const ensureQuotaWritable = () => {
  if (!canManageQuota.value) {
    notify('仅校长或平台管理员可管理 AI 额度与成本')
    return false
  }
  if (isPlatformAdmin.value && !selectedOrg.value) {
    notify('请先选择企业')
    return false
  }
  return true
}

const ledgerParams = () => {
  const params = {}
  const orgId = targetOrgId()
  if (orgId) params.orgId = orgId
  if (ledgerFilter.status && ledgerFilter.status !== 'ALL') params.status = ledgerFilter.status
  if (ledgerFilter.keyword) params.keyword = ledgerFilter.keyword
  return params
}

const fetchLedger = async (page) => {
  if (!canManageQuota.value) return
  if (page) quotaLedgerPage.value = page
  try {
    const data = await api.quotaLedger({ ...ledgerParams(), page: quotaLedgerPage.value, size: 20 })
    quotaLedgerRows.value = data?.items || []
    quotaLedgerTotal.value = Number(data?.total || 0)
    quotaLedgerPage.value = Number(data?.page || quotaLedgerPage.value)
  } catch (e) {
    notify(e.message)
  }
}

const searchLedger = () => {
  quotaLedgerPage.value = 1
  fetchLedger()
}

const changeLedgerPage = (page) => {
  if (page < 1) return
  fetchLedger(page)
}

const reloadQuota = async () => {
  await load()
}

const exportLedger = async () => {
  if (!ensureQuotaWritable()) return
  ledgerExporting.value = true
  try {
    const params = { ...ledgerParams() }
    delete params.page
    delete params.size
    await downloadCsv('/quota/ledger/export', `ai-quota-ledger-${new Date().toISOString().slice(0, 10)}.csv`, params)
    notify('额度流水已导出')
  } catch (e) {
    notify(e.message)
  } finally {
    ledgerExporting.value = false
  }
}

const openFeature = (rule) => {
  Object.assign(featureForm, {
    action: rule.action,
    name: rule.name,
    enabled: rule.enabled !== false,
    roles: [...(rule.authorizedRoles || [])],
    credits: rule.credits,
    billingModeLabel: rule.billingModeLabel || billingModeLabel(rule.billingMode),
    unitName: rule.unitName || unitName(rule.billingMode),
    highCost: Boolean(rule.highCost)
  })
  featureOpen.value = true
}

const saveFeature = async () => {
  if (!ensureQuotaWritable()) return
  quotaSaving.value = true
  try {
    await api.updateQuotaFeature(featureForm.action, {
      enabled: featureForm.enabled,
      authorizedRoles: featureForm.roles
    }, targetOrgId())
    notify(`「${featureForm.name}」授权与开关已更新`)
    featureOpen.value = false
    await reloadQuota()
  } catch (e) {
    notify(e.message)
  } finally {
    quotaSaving.value = false
  }
}

const onRuleScopeChange = () => {
  ruleForm.scopeKey = ruleForm.scopeType === 'ORG' ? 'ORG' : ''
}

const resetRuleForm = () => {
  Object.assign(ruleForm, {
    id: null, scopeType: 'ROLE', scopeKey: '', period: 'MONTH', limitCredits: 1000, enabled: true, note: ''
  })
}

const editQuotaRule = (row) => {
  Object.assign(ruleForm, {
    id: row.id,
    scopeType: row.scopeType,
    scopeKey: row.scopeKey,
    period: row.period,
    limitCredits: row.limitCredits,
    enabled: row.enabled !== false,
    note: row.note || ''
  })
}

const saveQuotaRule = async () => {
  if (!ensureQuotaWritable()) return
  if (ruleForm.scopeType !== 'ORG' && !ruleForm.scopeKey) {
    notify('请选择额度对象')
    return
  }
  if (ruleForm.limitCredits === '' || ruleForm.limitCredits === null || Number(ruleForm.limitCredits) < 0) {
    notify('请填写不小于 0 的额度上限')
    return
  }
  quotaSaving.value = true
  try {
    await api.saveQuotaRule({
      scopeType: ruleForm.scopeType,
      scopeKey: ruleForm.scopeType === 'ORG' ? 'ORG' : String(ruleForm.scopeKey),
      period: ruleForm.period,
      limitCredits: Number(ruleForm.limitCredits),
      enabled: ruleForm.enabled !== false,
      note: ruleForm.note || ''
    }, targetOrgId())
    notify('额度规则已保存')
    resetRuleForm()
    await reloadQuota()
  } catch (e) {
    notify(e.message)
  } finally {
    quotaSaving.value = false
  }
}

const removeQuotaRule = async (row) => {
  if (!ensureQuotaWritable()) return
  if (!window.confirm(`确认删除「${row.scopeTypeLabel} · ${row.targetName}」的${row.periodLabel}规则？`)) return
  try {
    await api.deleteQuotaRule(row.id, targetOrgId())
    notify('额度规则已删除')
    await reloadQuota()
  } catch (e) {
    notify(e.message)
  }
}

const saveGrant = async () => {
  if (!ensureQuotaWritable()) return
  if (grantForm.scopeType !== 'ORG' && !grantForm.scopeKey) {
    notify('请选择提额对象')
    return
  }
  if (!grantForm.credits || Number(grantForm.credits) <= 0) {
    notify('请填写大于 0 的提额积分')
    return
  }
  if (!grantForm.expiresAt) {
    notify('请选择有效期')
    return
  }
  if ((grantForm.reason || '').trim().length < 2) {
    notify('请填写提额原因（不少于 2 个字）')
    return
  }
  quotaSaving.value = true
  try {
    const expiresAt = grantForm.expiresAt.length === 16 ? `${grantForm.expiresAt}:00` : grantForm.expiresAt
    await api.createQuotaGrant({
      scopeType: grantForm.scopeType,
      scopeKey: grantForm.scopeType === 'ORG' ? 'ORG' : String(grantForm.scopeKey),
      credits: Number(grantForm.credits),
      reason: grantForm.reason.trim(),
      expiresAt
    }, targetOrgId())
    notify('临时提额已生效')
    Object.assign(grantForm, { scopeKey: '', credits: 1000, reason: '', expiresAt: defaultGrantExpiry() })
    await reloadQuota()
  } catch (e) {
    notify(e.message)
  } finally {
    quotaSaving.value = false
  }
}

const revokeGrant = async (row) => {
  if (!ensureQuotaWritable()) return
  if (!window.confirm(`确认撤销「${row.targetName}」的临时提额 +${row.credits} 分？`)) return
  try {
    await api.revokeQuotaGrant(row.id, targetOrgId())
    notify('临时提额已撤销')
    await reloadQuota()
  } catch (e) {
    notify(e.message)
  }
}

const saveRule = async (rule) => {
  if (!ensureWritable()) return
  try {
    await api.updateCreditRule(rule.action, {
      name: rule.name, credits: Number(rule.credits), enabled: rule.enabled, description: rule.description,
      billingMode: rule.billingMode || 'PER_CALL', orgId: targetOrgId()
    })
    notify(`「${rule.name}」已按 ${rule.credits} 积分/${unitName(rule.billingMode)} 执行`)
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const submitRecharge = async () => {
  if (!ensureWritable()) return
  if (!recharge.credits || Number(recharge.credits) <= 0) {
    notify('请填写要充值的积分数量')
    return
  }
  saving.value = true
  try {
    const result = await api.rechargeCredits({
      type: recharge.type,
      credits: Number(recharge.credits),
      amount: recharge.amount ? Number(recharge.amount) : null,
      note: recharge.note,
      orgId: targetOrgId()
    })
    notify(`已入账，当前余额 ${result.balance} 分`)
    recharge.note = ''
    recharge.amount = ''
    await load()
    tab.value = 'recharges'
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

const activate = async (plan) => {
  if (!ensureWritable()) return
  saving.value = true
  try {
    const result = await api.activatePackage({ code: plan.code, orgId: targetOrgId() })
    const impact = result && result.impact
    if (impact && impact.disabledFeatures && impact.disabledFeatures.length) {
      const detail = impact.disabledFeatures.map((item) => `${item.name}${item.dataCount ? '(' + item.dataCount + ')' : ''}`).join('、')
      notify(`已切换到${result.packageName || plan.name}，${impact.message || '历史数据保留'}：${detail}`)
    } else {
      notify(`已开通${plan.name}`)
    }
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  await loadOrgs()
  await load()
})
</script>

<style scoped>
.grid-2 { display: grid; grid-template-columns: 1.15fr 1fr; gap: 14px; }
.plan-row { display: flex; align-items: center; gap: 12px; border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; background: #fff; }
.plan-row.on { border-color: var(--jade); background: var(--jade-soft); }
.plan-meta { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.plan-meta b { font-size: 14px; color: var(--pine-deep); }
.feature-list { display: flex; flex-wrap: wrap; gap: 6px; }
.org-current { margin-left: 10px; font-size: 13px; color: var(--cinnabar); font-weight: 500; }
.org-picker { margin-bottom: 14px; }
.org-list { display: flex; flex-direction: column; gap: 8px; margin-top: 10px; max-height: 240px; overflow: auto; }
.org-option { display: flex; align-items: center; justify-content: space-between; gap: 12px; width: 100%; text-align: left; border: 1px solid var(--line); background: #fff; border-radius: 10px; padding: 10px 12px; cursor: pointer; }
.org-option:hover { border-color: var(--jade); }
.org-option.on { border-color: var(--jade); background: var(--jade-soft); }
.org-option-name { display: flex; align-items: baseline; gap: 8px; min-width: 0; }
.empty-state { margin-top: 14px; }
.quota-wrap { padding: 14px 16px; }
.quota-toolbar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 10px; }
.quota-tip { margin-bottom: 10px; padding: 8px 10px; border: 1px dashed var(--line); border-radius: 8px; background: #FBF8EF; line-height: 1.6; }
.quota-form { display: flex; flex-wrap: wrap; gap: 10px; align-items: flex-end; padding: 10px 12px; margin-bottom: 10px; border: 1px solid var(--line); border-radius: 10px; background: #FCFAF4; }
.quota-form .field { min-width: 150px; flex: 1 1 150px; }
.quota-form-actions { display: flex; gap: 8px; align-items: center; padding-bottom: 2px; }
.quota-role-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; margin-top: 8px; }
.quota-check { display: flex; align-items: center; gap: 6px; font-size: 13px; color: var(--ink-2); cursor: pointer; }
.quota-tag { margin: 2px 4px 2px 0; }
.quota-progress { height: 6px; border-radius: 4px; background: #EFE9DC; overflow: hidden; width: 110px; display: inline-block; vertical-align: middle; margin-right: 6px; }
.quota-progress i { display: block; height: 100%; border-radius: 4px; transition: width .2s; }
.quota-filter { gap: 8px; flex-wrap: wrap; margin-bottom: 10px; }
.quota-alert { display: flex; align-items: flex-start; gap: 10px; padding: 10px 12px; border: 1px solid var(--line); border-left: 4px solid #C58B2A; border-radius: 8px; background: #FCFAF4; }
.quota-alert.danger { border-left-color: var(--cinnabar); background: #FDF5F3; }
@media (max-width: 1100px) { .grid-2 { grid-template-columns: 1fr; } }
</style>
