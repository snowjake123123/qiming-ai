<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="row" style="gap: 8px; align-items: center; flex-wrap: wrap">
          <div class="page-title">平台管理</div>
          <span class="tag platform-head-tag">平台控制台</span>
        </div>
        <div class="page-sub">跨企业平台控制台：企业（租户）、审计与微信客服服务商管理，数据按企业完全隔离</div>
      </div>
      <div class="page-actions">
        <button v-if="currentOrgId !== auth.user?.orgId" class="btn btn-sm" @click="resetOrgView">回到我的企业</button>
        <button class="btn btn-sm" :disabled="loading" @click="load">
          <Icon name="renew" :size="14" /> {{ loading ? '加载中…' : '刷新' }}
        </button>
        <button class="btn btn-primary btn-sm" @click="openCreateOrg">
          <Icon name="plus" :size="14" /> 新建企业
        </button>
      </div>
    </div>

    <div class="seg" style="margin-bottom: 16px">
      <button :class="{ on: tab === 'orgs' }" @click="switchTab('orgs')">企业与账号</button>
      <button :class="{ on: tab === 'audit' }" @click="switchTab('audit')">操作审计日志</button>
      <button :class="{ on: tab === 'access' }" @click="switchTab('access')">代登录记录</button>
      <button :class="{ on: tab === 'provider' }" @click="switchTab('provider')">微信客服服务商</button>
    </div>

    <template v-if="tab === 'orgs'">
    <div class="grid grid-3 plat-metrics" style="margin-bottom: 16px">
      <div class="metric">
        <div class="m-label">企业数</div>
        <div class="m-value"><template v-if="orgsLoaded">{{ orgs.length }}<small>家</small></template><small v-else class="m-loading">检测中…</small></div>
        <div class="m-hint">每个企业独立数据</div>
      </div>
      <div class="metric">
        <div class="m-label">账号数</div>
        <div class="m-value"><template v-if="orgsLoaded">{{ totalUsers }}<small>个</small></template><small v-else class="m-loading">检测中…</small></div>
        <div class="m-hint">含各企业校长/顾问/老师</div>
      </div>
      <div class="metric">
        <div class="m-label">已接入微信客服</div>
        <div class="m-value"><template v-if="orgsLoaded">{{ wecomCount }}<small>家</small></template><small v-else class="m-loading">检测中…</small></div>
        <div class="m-hint">含自营与服务商代管</div>
      </div>
    </div>

    <div v-if="!orgsLoaded" class="card" aria-busy="true">
      <div class="empty">正在检测各企业的企微接入状态…</div>
    </div>
    <div v-else class="stack">
      <div v-for="org in orgs" :key="org.id" class="card org-card" :class="{ current: org.id === currentOrgId }">
        <div class="row org-head">
          <div class="avatar lg" style="background: var(--pine)">{{ (org.name || '企').slice(0, 1) }}</div>
          <div class="org-info">
            <div class="row">
              <b style="font-size: 16px">{{ org.name }}</b>
              <span class="tag tag-plain mono">{{ org.code }}</span>
              <span class="tag" :class="org.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
                {{ org.status === 'ACTIVE' ? '正常' : '已停用' }}
              </span>
              <span v-if="org.wecomConfigured" class="tag tag-cinnabar">微信客服已接入</span>
              <span class="tag" :class="org.accessMode === 'PROVIDER' ? 'tag-jade' : 'tag-plain'">
                接入方式：{{ org.accessLabel || (org.accessMode === 'PROVIDER' ? '服务商代管' : '自营') }}
              </span>
              <span class="tag" :class="authStatusClass(org.providerAuthStatus)">
                授权状态：{{ org.providerAuthStatusLabel || '未授权' }}
              </span>
            </div>
            <div class="small muted" style="margin-top: 2px">
              {{ org.categoryName || '少儿英语' }} · 联系人：{{ org.contactName || '联系人待补充' }} {{ org.contactPhone || '' }} · 创建于 {{ (org.createdAt || '').slice(0, 10) }}
              <template v-if="org.providerAuthStatus && org.providerAuthStatus !== 'NONE'">
                · 授权企业：{{ org.authorizedCorpName || org.authorizedCorpId || '—' }}
              </template>
            </div>
          </div>
          <div class="row org-actions">
            <button class="btn btn-sm" @click="openAi(org)">AI 配置</button>
            <button class="btn btn-sm" @click="openUsers(org)">成员管理（{{ org.userCount }}）</button>
            <button class="btn btn-sm" @click="openProviderAuth(org)">查看授权</button>
            <button class="btn btn-sm" :disabled="org.id === currentOrgId" @click="openSwitch(org)">
              {{ org.id === currentOrgId ? '当前企业' : '切换到该企业' }}
            </button>
            <button class="btn btn-sm" @click="openEditOrg(org)">编辑</button>
          </div>
        </div>

        <div class="org-stats">
          <div><b class="mono">{{ org.studentCount }}</b><span>学员</span></div>
          <div><b class="mono">{{ org.leadCount }}</b><span>线索</span></div>
          <div><b class="mono">{{ org.conversationCount }}</b><span>微信客服会话</span></div>
          <div><b class="mono">{{ org.aiUsed }}<small>/{{ org.aiTotal }}</small></b><span>AI 额度</span></div>
        </div>
      </div>
      <div v-if="!orgs.length && !loading" class="card"><div class="empty"><b>还没有企业</b>点击右上角「新建企业」开始</div></div>
    </div>
    </template>

    <template v-if="tab === 'audit'">
      <div class="grid grid-4" style="margin-bottom: 14px">
        <div class="metric">
          <div class="m-label">筛选结果</div>
          <div class="m-value">{{ auditSummary.total || 0 }}<small>条</small></div>
          <div class="m-hint muted">默认隐藏标记已读、AI 建议等高频调用</div>
        </div>
        <div class="metric">
          <div class="m-label">失败操作</div>
          <div class="m-value">{{ auditSummary.failed || 0 }}<small>条</small></div>
          <div class="m-hint muted">含权限不足与参数错误</div>
        </div>
        <div class="metric accent">
          <div class="m-label">今日失败</div>
          <div class="m-value">{{ auditSummary.todayFailed || 0 }}<small>条</small></div>
        </div>
        <div class="metric">
          <div class="m-label">范围</div>
          <div class="m-value" style="font-size: 18px">{{ auditSummary.platform ? '全平台' : '本企业' }}</div>
        </div>
      </div>

      <div class="card pad-sm">
        <div class="row" style="gap: 10px; flex-wrap: wrap; margin-bottom: 8px">
          <input v-model="auditFilter.keyword" class="input" style="width: 200px" placeholder="搜索账号 / 动作 / 路径"
                 @keyup.enter="queryAudit" />
          <select v-model="auditFilter.method" class="select" style="width: 120px">
            <option value="ALL">全部方式</option>
            <option value="POST">POST</option>
            <option value="PUT">PUT</option>
            <option value="DELETE">DELETE</option>
          </select>
          <select v-model="auditFilter.scope" class="select" style="width: 170px" aria-label="日志范围" @change="queryAudit">
            <option value="KEY">关键操作（默认）</option>
            <option value="ALL">全部日志（含高频）</option>
            <option value="NOISE">仅高频自动调用</option>
          </select>
          <select v-model="auditFilter.status" class="select" style="width: 120px">
            <option value="ALL">全部结果</option>
            <option value="SUCCESS">成功</option>
            <option value="FAILED">失败</option>
          </select>
          <input v-model="auditFilter.from" type="date" class="input" style="width: 148px" />
          <input v-model="auditFilter.to" type="date" class="input" style="width: 148px" />
          <button class="btn btn-sm btn-primary" @click="queryAudit">查询</button>
        </div>
        <div v-if="auditRows.length" class="table-wrap">
          <table class="table">
            <thead>
              <tr><th>时间</th><th>账号</th><th>动作</th><th>方式</th><th>路径</th><th>结果</th><th>耗时</th><th>IP</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in auditRows" :key="row.id">
                <td class="small muted">{{ (row.createdAt || '').slice(0, 19).replace('T', ' ') }}</td>
                <td>
                  <b class="small">{{ row.userName || '匿名' }}</b>
                  <span class="small muted"> · {{ row.role || '—' }}</span>
                  <div v-if="row.orgName" class="small muted">{{ row.orgName }}</div>
                </td>
                <td>{{ row.action || '操作' }}</td>
                <td class="mono small">{{ row.method }}</td>
                <td class="mono small audit-path">{{ row.path }}</td>
                <td>
                  <span class="tag" :class="row.status === 0 ? 'tag-jade' : 'tag-cinnabar'">
                    {{ row.status === 0 ? '成功' : '失败' }}
                  </span>
                  <div v-if="row.detail && row.detail !== '成功'" class="small muted">{{ row.detail }}</div>
                </td>
                <td class="mono small">{{ row.durationMs || 0 }}ms</td>
                <td class="mono small">{{ row.ip }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">还没有审计记录，登录或做一次新增 / 修改后就会出现在这里</div>
        <!-- 分页与导出：总数来自后端筛选结果统计 -->
        <div class="row" style="gap: 10px; flex-wrap: wrap; margin-top: 10px">
          <span class="small muted">共 {{ auditTotal }} 条 · 第 {{ auditPage }}/{{ auditTotalPages }} 页</span>
          <span class="spacer"></span>
          <select v-model.number="auditSize" class="select" style="width: 110px" @change="changeAuditSize">
            <option :value="20">每页 20</option>
            <option :value="50">每页 50</option>
            <option :value="100">每页 100</option>
          </select>
          <button class="btn btn-sm" :disabled="auditPage <= 1" @click="changeAuditPage(auditPage - 1)">上一页</button>
          <button class="btn btn-sm" :disabled="auditPage >= auditTotalPages" @click="changeAuditPage(auditPage + 1)">下一页</button>
          <button class="btn btn-sm" :disabled="exportingAudit || !auditTotal" @click="exportAuditCsv">
            {{ exportingAudit ? '导出中…' : '导出 CSV' }}
          </button>
        </div>
      </div>
    </template>

    <template v-if="tab === 'access'">
      <div class="card pad-sm">
        <div class="row" style="margin-bottom: 8px">
          <b class="small">最近 20 条代企业登录记录</b>
          <span class="small muted" style="margin-left: 8px">进入企业会写入审计，并通知该企业校长</span>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="accessLoading" @click="loadAccessLogs">
            {{ accessLoading ? '加载中…' : '刷新' }}
          </button>
        </div>
        <div v-if="accessRows.length" class="table-wrap">
          <table class="table">
            <thead>
              <tr><th>时间</th><th>企业</th><th>管理员</th><th>事由</th></tr>
            </thead>
            <tbody>
              <tr v-for="row in accessRows" :key="row.id">
                <td class="small muted">{{ (row.createdAt || '').slice(0, 19).replace('T', ' ') }}</td>
                <td><b class="small">{{ row.orgName }}</b></td>
                <td class="small">{{ row.adminName || '平台管理员' }}</td>
                <td class="small">{{ row.reason }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div v-else class="empty">还没有代登录记录，切换企业时需要填写事由</div>
      </div>
    </template>

    <template v-if="tab === 'provider'">
      <WecomProviderAdmin :focus-org-id="providerFocusOrgId" />
    </template>

    <!-- 代企业登录：二次确认 + 事由 -->
    <Drawer :open="switchOpen" :title="'代企业登录 · ' + (switchTarget?.name || '')" @close="cancelSwitch">
      <div class="stack">
        <div class="info-line">
          将以平台管理员身份进入「{{ switchTarget?.name }}」查看该企业数据。本次进入会写入代登录记录与操作审计，
          并给该企业校长生成一条站内待办（含进入时间与事由）。
        </div>
        <div class="field">
          <label>进入事由（必填，不少于 5 个字）</label>
          <textarea v-model="switchReason" class="textarea" rows="3"
                    placeholder="例如：客户反馈课时数据异常，协助排查"></textarea>
          <div class="small muted" style="margin-top: 4px">
            已填写 {{ switchReason.trim().length }} 字{{ switchReason.trim().length < 5 ? '，至少 5 个字' : '' }}
          </div>
        </div>
        <div class="row">
          <button class="btn" @click="cancelSwitch">取消</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" :disabled="switchReason.trim().length < 5 || switching" @click="confirmSwitch">
            {{ switching ? '进入中…' : '确认进入' }}
          </button>
        </div>
      </div>
    </Drawer>

    <!-- 新建企业 -->
    <Drawer :open="createOpen" title="新建企业" @close="createOpen = false">
      <div class="stack">
        <div class="info-line">
          新企业会独立拥有自己的学员、线索、企微客服与会话，互不可见。创建后可用下方管理员账号登录并配置企微。
        </div>
        <div class="field-row">
          <div class="field"><label>企业名称</label><input v-model="orgForm.name" class="input" placeholder="例如：豆豆藤少儿英语 · 城西校区" /></div>
          <div class="field"><label>企业编码（可选）</label><input v-model="orgForm.code" class="input" placeholder="DDT-CX" /></div>
        </div>
        <div class="field-row">
          <div class="field"><label>联系人</label><input v-model="orgForm.contactName" class="input" /></div>
          <div class="field"><label>联系电话</label><input v-model="orgForm.contactPhone" class="input" /></div>
        </div>
        <div class="field">
          <label>培训品类（决定教材解析、图文课、测验与成长维度）</label>
          <select v-model="orgForm.category" class="select">
            <option v-for="s in subjects" :key="s.code" :value="s.code">{{ s.name }}</option>
          </select>
        </div>
        <div class="divider"></div>
        <b class="small">企业管理员账号</b>
        <div class="field-row">
          <div class="field"><label>姓名</label><input v-model="orgForm.adminName" class="input" placeholder="校长姓名" /></div>
          <div class="field"><label>登录账号</label><input v-model="orgForm.adminUsername" class="input" placeholder="全局唯一" /></div>
          <div class="field"><label>初始密码</label><input v-model="orgForm.adminPassword" class="input" placeholder="默认 123456" /></div>
        </div>
        <button class="btn btn-primary btn-block" :disabled="!orgForm.name.trim() || !orgForm.adminUsername.trim() || creating"
                @click="createOrg">
          {{ creating ? '创建中…' : '创建企业并开通管理员' }}
        </button>
      </div>
    </Drawer>

    <!-- 编辑企业 -->
    <Drawer :open="editOpen" title="编辑企业" @close="editOpen = false">
      <div class="stack">
        <div class="field"><label>企业名称</label><input v-model="editForm.name" class="input" /></div>
        <div class="field-row">
          <div class="field"><label>联系人（必填）</label><input v-model.trim="editForm.contactName" class="input" /></div>
          <div class="field"><label>联系电话</label><input v-model="editForm.contactPhone" class="input" /></div>
        </div>
        <div class="field">
          <label>培训品类</label>
          <select v-model="editForm.category" class="select">
            <option v-for="s in subjects" :key="s.code" :value="s.code">{{ s.name }}</option>
          </select>
        </div>
        <div class="field">
          <label>状态</label>
          <select v-model="editForm.status" class="select">
            <option value="ACTIVE">正常</option>
            <option value="DISABLED">停用（该企业所有人无法登录）</option>
          </select>
        </div>
        <button class="btn btn-primary btn-block" @click="saveOrg">保存</button>
      </div>
    </Drawer>

    <!-- 成员管理 -->
    <Drawer :open="usersOpen" :title="'成员管理 · ' + (activeOrg?.name || '')" width="720px" @close="usersOpen = false">
      <div class="stack">
        <div class="row">
          <span class="small muted">共 {{ users.length }} 个账号</span>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-primary" @click="openCreateUser"><Icon name="plus" :size="13" /> 新增成员</button>
        </div>

        <div class="stack" style="gap: 8px">
          <div v-for="user in users" :key="user.id" class="member-row">
            <div class="avatar sm" :style="{ background: roleColor(user.role) }">{{ (user.name || '员').slice(0, 1) }}</div>
            <div style="flex: 1; min-width: 0">
              <div class="row">
                <b class="small">{{ user.name }}</b>
                <span class="tag tag-plain">{{ user.roleName || roleName(user.role) }}</span>
                <span class="tag tag-plain">{{ user.campusName || '总部' }}</span>
                <span class="tag" :class="user.status === 'ACTIVE' ? 'tag-jade' : 'tag-plain'">
                  {{ user.status === 'ACTIVE' ? '启用' : '停用' }}
                </span>
              </div>
              <div class="small muted mono">{{ user.username }} · {{ user.phone || '未填手机' }}</div>
            </div>
            <button class="btn btn-sm" @click="openEditUser(user)">编辑</button>
            <button class="btn btn-sm btn-ghost danger" @click="removeUser(user)">删除</button>
          </div>
          <div v-if="!users.length" class="empty" style="padding: 16px">还没有成员</div>
        </div>
      </div>
    </Drawer>

    <!-- 新增/编辑成员 -->
    <Drawer :open="userFormOpen" :title="userForm.id ? '编辑成员' : '新增成员'" @close="userFormOpen = false">
      <div class="stack">
        <div class="field-row">
          <div class="field"><label>姓名</label><input v-model="userForm.name" class="input" /></div>
          <div class="field"><label>登录账号</label><input v-model="userForm.username" class="input" :disabled="Boolean(userForm.id)" /></div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>角色</label>
            <select v-model="userForm.role" class="select">
              <option v-for="r in orgRoles" :key="r.code" :value="r.code">
                {{ r.name }}{{ r.custom ? '（自定义）' : '' }}
              </option>
            </select>
          </div>
          <div class="field"><label>职位</label><input v-model="userForm.title" class="input" placeholder="如：教学主管" /></div>
          <div class="field"><label>手机号</label><input v-model="userForm.phone" class="input" /></div>
        </div>
        <div class="field">
          <label>所属校区（人员必须归属校区，未选默认总部）</label>
          <select v-model="userForm.campusId" class="select">
            <option :value="null">总部（默认）</option>
            <option v-for="c in orgCampuses" :key="c.id" :value="c.id">{{ c.name }}</option>
          </select>
        </div>
        <div class="field-row">
          <div class="field">
            <label>{{ userForm.id ? '重置密码（留空不改）' : '初始密码' }}</label>
            <input v-model="userForm.password" class="input" placeholder="默认 123456" />
          </div>
          <div class="field" v-if="userForm.id">
            <label>状态</label>
            <select v-model="userForm.status" class="select">
              <option value="ACTIVE">启用</option>
              <option value="DISABLED">停用</option>
            </select>
          </div>
        </div>
        <button class="btn btn-primary btn-block" :disabled="!userForm.name.trim() || (!userForm.id && !userForm.username.trim())" @click="saveUser">
          保存
        </button>
      </div>
    </Drawer>

    <!-- AI 模型与积分 -->
    <Drawer :open="aiOpen" :title="'AI 模型与积分 · ' + (aiOrg?.name || '')" width="620px" @close="aiOpen = false">
      <div class="stack">
        <div class="row">
          <b class="small">模型来源</b>
          <span class="spacer"></span>
          <div class="chip-tabs">
            <button :class="{ on: aiForm.mode === 'PLATFORM' }" @click="aiForm.mode = 'PLATFORM'">平台默认</button>
            <button :class="{ on: aiForm.mode === 'ORG' }" @click="aiForm.mode = 'ORG'">企业自有</button>
          </div>
        </div>
        <div class="info-line" v-if="aiForm.mode === 'PLATFORM'">
          使用平台默认模型：{{ ai.platformModel }}（{{ ai.platformBaseUrl }}）。
          该模式下企业不需要单独的密钥，消耗计入本企业积分。
        </div>
        <template v-else>
          <div class="field">
            <label>模型接口地址（OpenAI 兼容）</label>
            <input v-model="aiForm.baseUrl" class="input mono" placeholder="https://ark.cn-beijing.volces.com/api/v3" />
          </div>
          <div class="field-row">
            <div class="field">
              <label>模型名称</label>
              <input v-model="aiForm.model" class="input mono" placeholder="deepseek-v4-1-flash-261017" />
            </div>
            <div class="field">
              <label>API Key</label>
              <input v-model="aiForm.apiKey" class="input" :placeholder="ai.apiKey || '填入该企业的模型密钥'" />
            </div>
          </div>
          <div class="field-row">
            <div class="field"><label>温度（0-1）</label><input v-model.number="aiForm.temperature" type="number" step="0.1" class="input" /></div>
            <div class="field"><label>最大输出 tokens</label><input v-model.number="aiForm.maxTokens" type="number" class="input" /></div>
          </div>
        </template>

        <div class="divider"></div>

        <div class="row">
          <b class="small">AI 积分</b>
          <span class="spacer"></span>
          <span class="small muted">已用 {{ ai.quotaUsed }} / 总量 {{ ai.quotaTotal }}，剩余 {{ ai.quotaRemaining }}</span>
        </div>
        <div class="progress"><i :style="{ width: quotaPercent + '%', background: 'var(--cinnabar)' }"></i></div>
        <div class="info-line">
          计费规则：每调用一次模型扣 1 积分，未配置模型走基础文案不扣分；积分用完后该企业的 AI 调用会被拦截。
          可在这里增减积分，或把本月已用归零。下次自动重置日期：{{ ai.resetDate || '未设置' }}
        </div>

        <div class="field-row">
          <div class="field">
            <label>快速增减</label>
            <div class="row">
              <button class="btn btn-sm" @click="adjustQuota(1000)">+1000</button>
              <button class="btn btn-sm" @click="adjustQuota(5000)">+5000</button>
              <button class="btn btn-sm" @click="adjustQuota(-1000)">-1000</button>
            </div>
          </div>
          <div class="field">
            <label>直接设定总量</label>
            <div class="row" style="flex-wrap: nowrap">
              <input v-model.number="aiForm.quotaTotal" type="number" class="input" />
              <button class="btn btn-sm" @click="setQuota">设定</button>
            </div>
          </div>
        </div>
        <div class="row">
          <button class="btn btn-sm" @click="resetQuota">重置本月已用（归零）</button>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="testing" @click="testAi">{{ testing ? '测试中…' : '测试企业模型' }}</button>
        </div>

        <div v-if="testResult" class="ai-block">
          <div class="ai-head"><span class="ai-label">连通性测试</span></div>
          <p class="ai-text small">
            模型：{{ testResult.model }}（{{ testResult.origin === 'ORG' ? '企业自有' : '平台默认' }}）<br>
            返回：{{ testResult.reply }}
          </p>
        </div>

        <div class="divider"></div>
        <div class="row">
          <b class="small">最近 AI 调用</b>
          <span class="spacer"></span>
          <span class="small muted">最近 15 次，含失败记录</span>
        </div>
        <div v-if="!(ai.logs || []).length" class="empty" style="padding: 12px">还没有调用记录</div>
        <div v-else class="log-list">
          <div v-for="log in ai.logs" :key="log.id" class="log-row">
            <span class="small mono">{{ (log.createdAt || '').replace('T', ' ').slice(5, 16) }}</span>
            <span class="tag tag-plain">{{ log.scene }}</span>
            <span class="small muted" style="min-width: 0; overflow: hidden; text-overflow: ellipsis">{{ log.model }}</span>
            <span class="spacer"></span>
            <span class="small muted">{{ log.tokens }} tok</span>
            <span class="tag" :class="log.success ? 'tag-jade' : 'tag-cinnabar'">{{ log.success ? '成功' : '失败' }}</span>
          </div>
        </div>

        <button class="btn btn-primary btn-block" :disabled="savingAi" @click="saveAi">
          {{ savingAi ? '保存中…' : '保存配置' }}
        </button>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>
<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import Drawer from '../../components/Drawer.vue'
import Toast from '../../components/Toast.vue'
import WecomProviderAdmin from '../../components/WecomProviderAdmin.vue'

const auth = useAuthStore()
const orgs = ref([])
const users = ref([])
const orgCampuses = ref([])
const orgRoles = ref([])
const loading = ref(false)
const orgsLoaded = ref(false)
const toast = ref('')

const currentOrgId = computed(() => Number(localStorage.getItem('qm_active_org') || auth.user?.orgId || 0))
const totalUsers = computed(() => orgs.value.reduce((sum, o) => sum + Number(o.userCount || 0), 0))
const wecomCount = computed(() => orgs.value.filter((o) => o.wecomConfigured).length)

const createOpen = ref(false)
const creating = ref(false)
const orgForm = reactive({ name: '', code: '', contactName: '', contactPhone: '', category: 'ENGLISH', adminName: '', adminUsername: '', adminPassword: '' })

const editOpen = ref(false)
const editForm = reactive({ id: null, name: '', contactName: '', contactPhone: '', status: 'ACTIVE', category: 'ENGLISH' })
const subjects = ref([])

const tab = ref('orgs')
// 从企业卡片「查看授权」跳到服务商授权列表时定位到对应机构
const providerFocusOrgId = ref(null)
const authStatusClass = (status) => {
  if (status === 'ACTIVE') return 'tag-jade'
  if (status === 'CANCELED' || status === 'REAUTH_REQUIRED') return 'tag-cinnabar'
  if (status === 'PENDING') return 'tag-amber'
  return 'tag-plain'
}
const openProviderAuth = (org) => {
  switchTab('provider')
  providerFocusOrgId.value = org.id
  window.scrollTo({ top: 0, behavior: 'smooth' })
}
const accessRows = ref([])
const accessLoading = ref(false)
// 代企业登录：先选目标企业，再填事由，确认后才真正切换
const switchOpen = ref(false)
const switchTarget = ref(null)
const switchReason = ref('')
const switching = ref(false)
const auditRows = ref([])
const auditSummary = ref({})
const auditFilter = reactive({ keyword: '', method: 'ALL', status: 'ALL', scope: 'KEY', from: '', to: '' })
// 分页状态：默认每页 20，总数以后端筛选结果为准
const auditPage = ref(1)
const auditSize = ref(20)
const auditTotal = ref(0)
const exportingAudit = ref(false)
const auditTotalPages = computed(() => Math.max(1, Math.ceil(auditTotal.value / auditSize.value)))

// 审计查询参数：筛选条件 + 分页
const auditParams = (extra = {}) => ({
  keyword: auditFilter.keyword || undefined,
  method: auditFilter.method,
  status: auditFilter.status,
  scope: auditFilter.scope || 'KEY',
  from: auditFilter.from || undefined,
  to: auditFilter.to || undefined,
  page: auditPage.value,
  size: auditSize.value,
  ...extra
})

const loadAudit = async () => {
  try {
    const data = await api.auditLogs(auditParams())
    auditSummary.value = data.summary || {}
    auditRows.value = data.items || []
    auditTotal.value = Number(data.total ?? auditSummary.value.total ?? 0)
    auditPage.value = Number(data.page || auditPage.value)
    auditSize.value = Number(data.size || auditSize.value)
  } catch (e) {
    notify(e.message)
  }
}

// 点「查询」或回车时筛选条件变化，回到第 1 页
const queryAudit = () => {
  auditPage.value = 1
  loadAudit()
}

const changeAuditPage = (next) => {
  const target = Math.min(Math.max(1, next), auditTotalPages.value)
  if (target === auditPage.value) return
  auditPage.value = target
  loadAudit()
}

// 切换每页条数后同样从第 1 页看起
const changeAuditSize = () => {
  auditPage.value = 1
  loadAudit()
}

// CSV 单元格转义：含逗号、引号、换行时用双引号包裹，内部引号翻倍
const auditCsvCell = (value) => {
  const text = value === null || value === undefined ? '' : String(value)
  return /[",\n\r]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
}

// 导出当前筛选条件下的全部数据：按每页 100 条循环取，最多 2000 条
const exportAuditCsv = async () => {
  if (exportingAudit.value) return
  exportingAudit.value = true
  try {
    const maxRows = 2000
    const exportSize = 100
    const rows = []
    let current = 1
    while (rows.length < maxRows) {
      const data = await api.auditLogs(auditParams({ page: current, size: exportSize }))
      const items = data.items || []
      rows.push(...items)
      const total = Number(data.total ?? 0)
      if (!items.length || items.length < exportSize || rows.length >= total) break
      current += 1
    }
    const list = rows.slice(0, maxRows)
    if (!list.length) {
      notify('当前筛选条件下没有可导出的记录')
      return
    }
    const header = ['时间', '账号', '角色', '企业', '动作', '方式', '路径', '结果', '耗时(ms)', 'IP', '详情']
    const lines = [header.join(',')]
    list.forEach((row) => {
      lines.push([
        (row.createdAt || '').slice(0, 19).replace('T', ' '),
        row.userName || '',
        row.role || '',
        row.orgName || '',
        row.action || '',
        row.method || '',
        row.path || '',
        row.status === 0 ? '成功' : '失败',
        row.durationMs ?? 0,
        row.ip || '',
        row.detail || ''
      ].map(auditCsvCell).join(','))
    })
    const now = new Date()
    const stamp = `${now.getFullYear()}${String(now.getMonth() + 1).padStart(2, '0')}${String(now.getDate()).padStart(2, '0')}`
    // 加 UTF-8 BOM，避免 Excel 直接打开中文乱码
    const blob = new Blob(['\ufeff' + lines.join('\r\n')], { type: 'text/csv;charset=utf-8;' })
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = `audit-logs-${stamp}.csv`
    document.body.appendChild(link)
    link.click()
    document.body.removeChild(link)
    URL.revokeObjectURL(url)
    notify(`已导出 ${list.length} 条审计记录`)
  } catch (e) {
    notify(e.message)
  } finally {
    exportingAudit.value = false
  }
}

const switchTab = (next) => {
  tab.value = next
  if (next !== 'provider') providerFocusOrgId.value = null
  else providerFocusOrgId.value = null
  if (next === 'audit') loadAudit()
  if (next === 'access') loadAccessLogs()
}

const loadAccessLogs = async () => {
  accessLoading.value = true
  try {
    accessRows.value = await api.orgAccessLogs(20)
  } catch (e) {
    notify(e.message)
  } finally {
    accessLoading.value = false
  }
}

const usersOpen = ref(false)
const activeOrg = ref(null)

const userFormOpen = ref(false)
const userForm = reactive({ id: null, name: '', username: '', role: 'SALES', title: '', phone: '', password: '', status: 'ACTIVE', campusId: null })

const aiOpen = ref(false)
const aiOrg = ref(null)
const ai = ref({})
const aiForm = reactive({ mode: 'PLATFORM', baseUrl: '', model: '', apiKey: '', temperature: 0.6, maxTokens: 1200, quotaTotal: 10000 })
const savingAi = ref(false)
const testing = ref(false)
const testResult = ref(null)

const quotaPercent = computed(() => {
  if (!ai.value.quotaTotal) return 0
  return Math.min(100, Math.round((ai.value.quotaUsed / ai.value.quotaTotal) * 100))
})

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

const load = async () => {
  loading.value = true
  try {
    orgs.value = await api.orgs()
  } catch (e) {
    notify(e.message)
  } finally {
    loading.value = false
    orgsLoaded.value = true
  }
}

const openCreateOrg = () => {
  Object.assign(orgForm, { name: '', code: '', contactName: '', contactPhone: '', category: 'ENGLISH', adminName: '', adminUsername: '', adminPassword: '' })
  createOpen.value = true
}

const createOrg = async () => {
  creating.value = true
  try {
    await api.createOrg({ ...orgForm })
    notify('企业已创建')
    createOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    creating.value = false
  }
}

const openEditOrg = (org) => {
  Object.assign(editForm, {
    id: org.id, name: org.name,
    contactName: org.contactName || '', contactPhone: org.contactPhone || '',
    status: org.status || 'ACTIVE', category: org.category || 'ENGLISH'
  })
  editOpen.value = true
}

const saveOrg = async () => {
  if (!editForm.name) {
    notify('请填写企业名称')
    return
  }
  // 平台管理里的机构联系人不能为空：合同 / 通知需要能联系到机构负责人
  if (!editForm.contactName) {
    notify('请填写机构联系人')
    return
  }
  try {
    await api.updateOrg(editForm.id, { ...editForm })
    notify('已保存')
    editOpen.value = false
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const openSwitch = (org) => {
  switchTarget.value = org
  switchReason.value = ''
  switchOpen.value = true
}

const cancelSwitch = () => {
  switchOpen.value = false
  switchTarget.value = null
  switchReason.value = ''
}

const confirmSwitch = async () => {
  const org = switchTarget.value
  if (!org) return
  const reason = switchReason.value.trim()
  if (reason.length < 5) {
    notify('请填写不少于 5 个字的进入事由')
    return
  }
  switching.value = true
  try {
    const data = await api.switchOrgAccess(org.id, { reason })
    localStorage.setItem('qm_active_org', String(org.id))
    localStorage.setItem('qm_active_org_name', org.name || '')
    notify(`已进入 ${org.name}${data?.notified ? '，已通知企业校长' : ''}，即将刷新`)
    setTimeout(() => location.reload(), 700)
  } catch (e) {
    notify(e.message)
  } finally {
    switching.value = false
  }
}

const resetOrgView = () => {
  localStorage.removeItem('qm_active_org')
  localStorage.removeItem('qm_active_org_name')
  notify('已回到我的企业，即将刷新')
  setTimeout(() => location.reload(), 600)
}

const openUsers = async (org) => {
  activeOrg.value = org
  usersOpen.value = true
  try {
    const data = await api.orgUsers(org.id)
    users.value = data.items || []
    orgCampuses.value = data.campuses || []
    orgRoles.value = data.roles || []
  } catch (e) {
    notify(e.message)
  }
}

const openCreateUser = () => {
  Object.assign(userForm, {
    id: null, name: '', username: '', role: 'SALES', title: '', phone: '',
    password: '', status: 'ACTIVE', campusId: null
  })
  userFormOpen.value = true
}

const openEditUser = (user) => {
  Object.assign(userForm, {
    id: user.id, name: user.name, username: user.username, role: user.role,
    title: user.title || '', phone: user.phone || '', password: '', status: user.status || 'ACTIVE',
    campusId: user.campusId ?? null
  })
  userFormOpen.value = true
}

const saveUser = async () => {
  try {
    if (userForm.id) {
      await api.updateOrgUser(activeOrg.value.id, userForm.id, {
        name: userForm.name, role: userForm.role, title: userForm.title,
        phone: userForm.phone, password: userForm.password || null, status: userForm.status,
        campusId: userForm.campusId
      })
      notify('成员已更新')
    } else {
      await api.createOrgUser(activeOrg.value.id, {
        name: userForm.name, username: userForm.username, role: userForm.role,
        title: userForm.title, phone: userForm.phone, password: userForm.password,
        campusId: userForm.campusId
      })
      notify('成员已创建')
    }
    userFormOpen.value = false
    await openUsers(activeOrg.value)
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const removeUser = async (user) => {
  if (!confirm(`确认删除账号「${user.name}（${user.username}）」？`)) return
  try {
    await api.deleteOrgUser(activeOrg.value.id, user.id)
    notify('已删除')
    await openUsers(activeOrg.value)
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const roleName = (role) => orgRoles.value.find((r) => r.code === role)?.name
  || ({ BOSS: '校长', SALES: '招生顾问', TEACHER: '老师', FINANCE: '财务', PLATFORM_ADMIN: '平台管理员' }[role] || role)
const roleColor = (role) => ({ BOSS: 'var(--cinnabar)', SALES: 'var(--pine)', TEACHER: 'var(--jade)' }[role] || 'var(--ink-3)')

const openAi = async (org) => {
  aiOrg.value = org
  aiOpen.value = true
  testResult.value = null
  await loadAi()
}

const loadAi = async () => {
  try {
    ai.value = await api.orgAi(aiOrg.value.id)
    Object.assign(aiForm, {
      mode: ai.value.mode || 'PLATFORM',
      baseUrl: ai.value.baseUrl || '',
      model: ai.value.model || '',
      apiKey: '',
      temperature: ai.value.temperature ?? 0.6,
      maxTokens: ai.value.maxTokens ?? 1200,
      quotaTotal: ai.value.quotaTotal ?? 10000
    })
  } catch (e) {
    notify(e.message)
  }
}

const saveAi = async () => {
  savingAi.value = true
  try {
    ai.value = await api.saveOrgAi(aiOrg.value.id, {
      mode: aiForm.mode,
      baseUrl: aiForm.baseUrl,
      model: aiForm.model,
      apiKey: aiForm.apiKey,
      temperature: aiForm.temperature,
      maxTokens: aiForm.maxTokens,
      quotaTotal: aiForm.quotaTotal
    })
    aiForm.apiKey = ''
    notify('AI 配置已保存')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    savingAi.value = false
  }
}

const adjustQuota = async (delta) => {
  try {
    ai.value = await api.saveOrgAi(aiOrg.value.id, { mode: aiForm.mode, quotaDelta: delta })
    aiForm.quotaTotal = ai.value.quotaTotal
    notify(delta > 0 ? `已增加 ${delta} 积分` : `已扣减 ${-delta} 积分`)
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const setQuota = async () => {
  try {
    ai.value = await api.saveOrgAi(aiOrg.value.id, { mode: aiForm.mode, quotaTotal: aiForm.quotaTotal })
    notify('积分总量已设定')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const resetQuota = async () => {
  if (!confirm('确认把本月已用积分归零？')) return
  try {
    ai.value = await api.resetOrgAiQuota(aiOrg.value.id)
    notify('已重置本月用量')
    await load()
  } catch (e) {
    notify(e.message)
  }
}

const testAi = async () => {
  testing.value = true
  testResult.value = null
  try {
    testResult.value = await api.testOrgAi(aiOrg.value.id)
    notify('连接正常')
    await loadAi()
  } catch (e) {
    notify(e.message)
  } finally {
    testing.value = false
  }
}

onMounted(async () => {
  await load()
  try {
    subjects.value = await api.subjects()
  } catch (e) { /* ignore */ }
})
</script>

<style scoped>
.platform-head-tag { background: #3b2a12; color: #F5D79B; border: 1px solid #8a6a2f; }
.m-loading { font-size: 14px; color: var(--ink-3); font-weight: 400; }
.org-card.current { border-color: var(--pine); box-shadow: 0 0 0 2px var(--pine-soft); }
.audit-path { max-width: 240px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.org-head { flex-wrap: nowrap; }
.org-info { flex: 1; min-width: 0; }
.org-stats { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin-top: 12px; padding-top: 12px; border-top: 1px dashed var(--line-2); text-align: center; }
.org-stats b { display: block; font-size: 18px; color: var(--pine-deep); }
.org-stats b small { font-size: 10px; color: var(--ink-3); }
.org-stats span { font-size: 10.5px; color: var(--ink-3); }
.member-row { display: flex; align-items: center; gap: 9px; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 9px 11px; background: #fff; }
.danger { color: var(--cinnabar); }
.divider { height: 1px; background: var(--line); }
.log-list { display: flex; flex-direction: column; gap: 4px; }
.log-row { display: flex; align-items: center; gap: 8px; padding: 5px 0; border-bottom: 1px dashed var(--line); }
.log-row:last-child { border-bottom: none; }

@media (max-width: 860px) {
  .plat-metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .plat-metrics .metric:last-child { grid-column: 1 / -1; }
  .page-actions { width: 100%; }
  .page-actions .btn { flex: 1; }
  .org-head { flex-wrap: wrap; gap: 10px; }
  .org-info { flex: 1 1 100%; order: 2; }
  .org-head > .avatar { order: 1; }
  .org-actions { order: 3; width: 100%; display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
  .org-actions .btn { width: 100%; }
  .org-stats { grid-template-columns: repeat(2, 1fr); gap: 12px; }
  .member-row { flex-wrap: wrap; }
  .member-row > div { flex: 1 1 100%; order: 2; }
  .member-row > .avatar { order: 1; }
  .member-row > .btn { order: 3; flex: 1; }
  .log-row { flex-wrap: wrap; }
}
</style>
