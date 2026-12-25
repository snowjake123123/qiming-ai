<template>
  <div class="page bot-page">
    <div class="page-head">
      <div>
        <div class="page-title">企微 AI 助理</div>
        <div class="page-sub">员工在企业微信里一句话查数据、查客户/学员、建待办、记跟进；写操作先出确认卡，确认后才执行</div>
      </div>
      <div class="page-actions">
        <span v-if="isManager && config" class="tag" :class="statusTagClass(config.status)">
          {{ config.botName || '启明小助' }} · {{ config.statusLabel || '未配置' }}
        </span>
        <button class="btn btn-sm" :disabled="loading" @click="loadAll">
          <Icon name="renew" :size="14" /> {{ loading ? '加载中…' : '刷新' }}
        </button>
      </div>
    </div>

    <ModuleTabs :items="moduleTabs" label="企微模块" />

    <div v-if="loading && !loaded" class="card empty">正在加载企微 AI 助理配置…</div>

    <template v-else>
      <div v-if="!overview.featureEnabled" class="card empty">
        <b>当前套餐未开通「企微 AI 助理」</b>
        请联系平台管理员在「AI 积分与套餐」中升级套餐或开通功能开关
      </div>

      <template v-else>
        <!-- 页签 -->
        <div class="bot-tabs">
          <button v-for="tab in visibleTabs" :key="tab.key" class="bot-tab" :class="{ on: activeTab === tab.key }" @click="switchTab(tab.key)">
            {{ tab.label }}
          </button>
        </div>

        <!-- ============ Tab 1 机器人配置 ============ -->
        <template v-if="activeTab === 'config' && isManager && config">
          <!-- 接入状态 -->
          <div class="card status-card">
            <div class="row" style="align-items: flex-start; gap: 16px">
              <div style="min-width: 0; flex: 1">
                <div class="eyebrow">接入状态</div>
                <div class="row" style="gap: 8px; margin-top: 4px; flex-wrap: wrap">
                  <b class="status-name">{{ config.botName || '启明小助' }}</b>
                  <span class="tag" :class="statusTagClass(config.status)">{{ config.statusLabel }}</span>
                  <span v-if="config.enabled" class="tag tag-plain">已启用</span>
                  <span v-else class="tag tag-plain">未启用</span>
                </div>
                <div class="small muted" style="margin-top: 6px">
                  Bot ID：<span class="mono">{{ config.botIdMasked || '未配置' }}</span>
                  · Secret：{{ config.botSecretConfigured ? '已配置（不回显）' : '未配置' }}
                  · 配置版本 v{{ config.version || 1 }}
                </div>
                <div class="small muted" style="margin-top: 4px">
                  最近连接：{{ formatTime(config.lastConnectedAt) || '—' }}
                  · 最近心跳：{{ formatTime(config.lastHeartbeatAt) || '—' }}
                  · 网关版本：{{ config.gatewayVersion || '—' }}
                </div>
                <div v-if="config.lastError" class="error-line">最近错误：{{ config.lastError }}</div>
              </div>
              <div class="row" style="gap: 8px; flex-wrap: wrap">
                <button class="btn btn-sm" :disabled="busy === 'test'" @click="testConnection">
                  {{ busy === 'test' ? '检测中…' : '测试连接' }}
                </button>
                <button class="btn btn-sm" :disabled="busy === 'reload'" @click="reloadGateway">
                  {{ busy === 'reload' ? '重载中…' : '重载网关' }}
                </button>
                <button class="btn btn-sm btn-primary" :disabled="busy === 'save' || !dirty" @click="saveConfig">
                  {{ busy === 'save' ? '保存中…' : (dirty ? '保存并重载' : '已保存') }}
                </button>
              </div>
            </div>
            <div v-if="testResult" class="test-box" :class="{ ok: testResult.connected }">
              <b>{{ testResult.connected ? '连接正常' : '尚未连接' }}</b>
              <span>{{ testResult.message }}</span>
              <span v-if="testResult.lastHeartbeatAt" class="muted">最近心跳：{{ formatTime(testResult.lastHeartbeatAt) }}</span>
            </div>
          </div>

          <!-- 基础配置 -->
          <div class="card">
            <div class="card-title">基础配置 <span class="spacer"></span><span class="card-hint">保存后网关约 15 秒内自动重载连接</span></div>
            <div class="form-grid">
              <div class="field">
                <label>启用机器人</label>
                <button class="switch" :class="{ on: form.enabled }" @click="form.enabled = !form.enabled"><i></i></button>
              </div>
              <div class="field">
                <label>机器人展示名</label>
                <input v-model.trim="form.botName" class="input" maxlength="64" placeholder="启明小助" />
              </div>
              <div class="field">
                <label>Bot ID（企微智能机器人 API 模式）</label>
                <input v-model.trim="form.botId" class="input mono" maxlength="128" placeholder="aib 开头的 Bot ID" />
              </div>
              <div class="field">
                <label>Bot Secret {{ config.botSecretConfigured ? '（已配置，留空不修改）' : '' }}</label>
                <input v-model.trim="form.botSecret" type="password" class="input mono" autocomplete="new-password"
                       :placeholder="config.botSecretConfigured ? '已配置（留空不改）' : '填写企微后台生成的 Secret'" />
                <div v-if="config.botSecretConfigured" class="row" style="gap: 6px; margin-top: 4px">
                  <label class="small muted"><input v-model="form.clearSecret" type="checkbox" /> 清除并要求重新填写</label>
                </div>
              </div>
              <div class="field">
                <label>默认校区（校长未指定校区时的默认范围，留空=全机构）</label>
                <select v-model="form.defaultCampusId" class="select">
                  <option :value="null">全机构</option>
                  <option v-for="c in overview.campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
                </select>
              </div>
              <div class="field">
                <label>每人每日写操作上限</label>
                <input v-model.number="form.dailyWriteLimit" type="number" min="1" max="500" class="input" />
              </div>
              <div class="field">
                <label>确认卡有效期（分钟）</label>
                <input v-model.number="form.confirmExpireMinutes" type="number" min="1" max="120" class="input" />
              </div>
              <div class="field span-2">
                <label>欢迎语（进入单聊自动回复）</label>
                <textarea v-model="form.welcomeMessage" class="textarea" rows="6" maxlength="1000"></textarea>
              </div>
              <div class="field span-2">
                <label>人设与补充要求（拼进系统提示词，可留空）</label>
                <textarea v-model="form.systemPrompt" class="textarea" rows="3" maxlength="2000"
                          placeholder="例如：本机构课程以少儿英语为主，回答时优先推荐到 PC 端对应页面查看"></textarea>
              </div>
            </div>
          </div>

          <!-- 角色 × 工具权限矩阵 -->
          <div class="card">
            <div class="card-title">
              角色 × 工具权限矩阵
              <span class="spacer"></span>
              <button class="btn-link" @click="resetToolPermissions">恢复默认矩阵</button>
            </div>
            <div class="card-hint" style="margin-bottom: 10px">修改后下一次对话立即生效；工具内部仍会按校区/负责人/菜单做二次校验，未授权一律拒绝。</div>
            <div class="role-grid">
              <div v-for="role in roleOptions" :key="role.role" class="role-card">
                <div class="row" style="margin-bottom: 8px">
                  <b>{{ role.label }}</b>
                  <span class="tag tag-plain mono">{{ role.role }}</span>
                  <span class="spacer"></span>
                  <span class="small muted">{{ (form.toolPermissions[role.role] || []).length }} / {{ toolCatalog.length }}</span>
                </div>
                <div class="tool-group-label">只读查询</div>
                <div class="chip-wrap">
                  <button v-for="tool in readTools" :key="tool.name" class="chip"
                          :class="{ on: hasTool(role.role, tool.name) }" :title="tool.description"
                          @click="toggleTool(role.role, tool.name)">
                    {{ tool.title }}
                  </button>
                </div>
                <div class="tool-group-label" style="margin-top: 10px">写操作（确认卡）</div>
                <div class="chip-wrap">
                  <button v-for="tool in writeTools" :key="tool.name" class="chip chip-write"
                          :class="{ on: hasTool(role.role, tool.name) }" :title="tool.description"
                          @click="toggleTool(role.role, tool.name)">
                    {{ tool.title }}
                  </button>
                </div>
              </div>
            </div>
          </div>

          <!-- 群聊策略 + 主动推送 -->
          <div class="grid grid-2">
            <div class="card">
              <div class="card-title">群聊策略</div>
              <div class="switch-list">
                <div class="switch-item">
                  <div><b>允许内部群使用</b><div class="small muted">仅响应 @机器人 的消息，按提问人身份鉴权</div></div>
                  <button class="switch" :class="{ on: form.groupPolicy.allowGroup }" @click="form.groupPolicy.allowGroup = !form.groupPolicy.allowGroup"><i></i></button>
                </div>
                <div class="switch-item">
                  <div><b>群内只返回汇总</b><div class="small muted">不展开学员姓名、家长手机号、收费明细等敏感信息</div></div>
                  <button class="switch" :class="{ on: form.groupPolicy.summaryOnly }" @click="form.groupPolicy.summaryOnly = !form.groupPolicy.summaryOnly"><i></i></button>
                </div>
                <div class="switch-item">
                  <div><b>群内允许写操作</b><div class="small muted">开启后确认卡仍只能由发起人点击确认</div></div>
                  <button class="switch" :class="{ on: form.groupPolicy.allowWrite }" @click="form.groupPolicy.allowWrite = !form.groupPolicy.allowWrite"><i></i></button>
                </div>
                <div class="switch-item">
                  <div><b>群内敏感数据仅 BOSS</b><div class="small muted">白名单群中仅校长可查敏感明细</div></div>
                  <button class="switch" :class="{ on: form.groupPolicy.sensitiveBossOnly }" @click="form.groupPolicy.sensitiveBossOnly = !form.groupPolicy.sensitiveBossOnly"><i></i></button>
                </div>
              </div>
              <div class="field" style="margin-top: 10px">
                <label>管理群白名单（每行一个 chatid，允许群内查敏感数据与写操作）</label>
                <textarea v-model="form.groupPolicy.whitelistText" class="textarea mono" rows="3" placeholder="wrxxxxxxxxxxxxxxxx"></textarea>
              </div>
            </div>

            <div class="card">
              <div class="card-title">主动推送</div>
              <div class="push-block">
                <div class="row"><b>校长早报</b><span class="spacer"></span>
                  <button class="switch" :class="{ on: form.pushConfig.morningBrief.enabled }" @click="form.pushConfig.morningBrief.enabled = !form.pushConfig.morningBrief.enabled"><i></i></button>
                </div>
                <div class="field-row" style="margin-top: 8px">
                  <div class="field"><label>发送时间</label><input v-model="form.pushConfig.morningBrief.time" type="time" class="input" /></div>
                  <div class="field"><label>接收角色</label>
                    <div class="chip-wrap">
                      <button v-for="r in roleOptions" :key="r.role" class="chip" :class="{ on: form.pushConfig.morningBrief.roles.includes(r.role) }" @click="toggleRole(form.pushConfig.morningBrief.roles, r.role)">{{ r.label }}</button>
                    </div>
                  </div>
                </div>
                <label class="small muted"><input v-model="form.pushConfig.morningBrief.weekend" type="checkbox" /> 周末也发送</label>
              </div>
              <div class="push-block">
                <div class="row"><b>每日待跟进提醒</b><span class="spacer"></span>
                  <button class="switch" :class="{ on: form.pushConfig.dailyFollowup.enabled }" @click="form.pushConfig.dailyFollowup.enabled = !form.pushConfig.dailyFollowup.enabled"><i></i></button>
                </div>
                <div class="field-row" style="margin-top: 8px">
                  <div class="field"><label>发送时间</label><input v-model="form.pushConfig.dailyFollowup.time" type="time" class="input" /></div>
                  <div class="field"><label>接收角色</label>
                    <div class="chip-wrap">
                      <button v-for="r in roleOptions" :key="r.role" class="chip" :class="{ on: form.pushConfig.dailyFollowup.roles.includes(r.role) }" @click="toggleRole(form.pushConfig.dailyFollowup.roles, r.role)">{{ r.label }}</button>
                    </div>
                  </div>
                </div>
              </div>
              <div class="push-block">
                <div class="row"><b>异常提醒</b><span class="spacer"></span>
                  <button class="switch" :class="{ on: form.pushConfig.alerts.enabled }" @click="form.pushConfig.alerts.enabled = !form.pushConfig.alerts.enabled"><i></i></button>
                </div>
                <div class="chip-wrap" style="margin-top: 8px">
                  <label class="small"><input v-model="form.pushConfig.alerts.highRiskRenewal" type="checkbox" /> 高风险续费</label>
                  <label class="small"><input v-model="form.pushConfig.alerts.qualityD" type="checkbox" /> D 级质检</label>
                  <label class="small"><input v-model="form.pushConfig.alerts.wecomUnclaimed" type="checkbox" /> 客服待认领超时</label>
                  <label class="small">超时 <input v-model.number="form.pushConfig.alerts.unclaimedMinutes" type="number" min="5" max="240" class="input mini-input" /> 分钟</label>
                </div>
              </div>
              <div class="small muted">企微限制：只能向最近与机器人有过会话的员工主动推送；未满足时自动降级为站内待办。</div>
            </div>
          </div>

          <!-- 自定义指令 / SOP（P2） -->
          <div class="card">
            <div class="card-title">自定义指令 / SOP
              <span class="spacer"></span>
              <button class="btn btn-sm" @click="addSop">新增指令</button>
            </div>
            <div class="card-hint" style="margin-bottom: 8px">当用户消息包含关键词时，自动把补充指令拼进系统提示词（例如「退费」「价格口径」固定话术）。</div>
            <div v-if="!form.sop.length" class="empty" style="padding: 14px 0">暂无自定义指令</div>
            <div v-for="(item, idx) in form.sop" :key="idx" class="sop-row">
              <input v-model.trim="item.name" class="input" placeholder="名称，如 退费口径" maxlength="40" />
              <input v-model.trim="item.keywords" class="input" placeholder="触发关键词，逗号分隔，如 退费,退款" maxlength="200" />
              <textarea v-model="item.instruction" class="textarea" rows="2" placeholder="补充指令内容" maxlength="1000"></textarea>
              <button class="btn btn-sm btn-ghost" @click="form.sop.splice(idx, 1)">删除</button>
            </div>
          </div>

          <!-- 配置说明 -->
          <details class="card guide-details">
            <summary>配置说明：如何在企业微信创建 API 模式机器人</summary>
            <ol class="guide-list">
              <li>企业微信管理后台 → 安全与管理 → 管理工具 → 智能机器人 → 创建机器人 → 选择「API 模式」。</li>
              <li>连接方式选择「使用长连接」，复制 Bot ID 与 Bot Secret，填入上方并保存。</li>
              <li>在企微后台把机器人「可使用方式 / 可见范围」设置为测试部门或全员；仅「个人使用」只适合联调。</li>
              <li>保存后 15 秒内网关自动建立长连接，状态变为「在线」；可点击「测试连接」确认。</li>
              <li>员工首次使用：在企微给机器人发消息，按提示发送 <span class="mono">/bind 6位配对码</span>（配对码在「员工绑定」或「我的绑定」生成）。</li>
              <li>若提示「被新连接顶下线」：同一机器人同一时刻只能有一条长连接，请确认没有重复启动网关或重复配置同一机器人。</li>
            </ol>
          </details>

          <div class="save-bar">
            <span class="small muted">{{ dirty ? '有未保存的修改' : '配置已是最新' }}</span>
            <button class="btn btn-primary" :disabled="busy === 'save' || !dirty" @click="saveConfig">{{ busy === 'save' ? '保存中…' : '保存并重载' }}</button>
          </div>
        </template>

        <!-- ============ Tab 2 员工绑定 ============ -->
        <template v-else-if="activeTab === 'bindings' && isManager">
          <div class="card">
            <div class="row" style="margin-bottom: 12px">
              <b>员工绑定</b>
              <span class="tag tag-jade">已绑定 {{ bindings.boundCount || 0 }}</span>
              <span class="tag tag-plain">未绑定 {{ Math.max(0, (bindings.total || 0) - (bindings.boundCount || 0)) }}</span>
              <span class="spacer"></span>
              <input v-model.trim="bindFilters.keyword" class="input" style="width: 180px" placeholder="姓名 / 账号 / 手机号" @keyup.enter="searchBindings" />
              <select v-model="bindFilters.role" class="select" style="width: 130px" @change="searchBindings">
                <option value="">全部角色</option>
                <option v-for="r in roleOptions" :key="r.role" :value="r.role">{{ r.label }}</option>
              </select>
              <button class="btn btn-sm" @click="searchBindings">查询</button>
            </div>
            <div v-if="bindCodeResult" class="bind-code-box">
              <div>
                <b>配对码：</b><span class="bind-code mono">{{ bindCodeResult.code }}</span>
                <span class="small muted" style="margin-left: 8px">{{ bindCodeResult.userName }} · {{ formatTime(bindCodeResult.expiresAt) }} 前有效（一次性）</span>
              </div>
              <div class="small" style="margin-top: 4px">
                请让员工在企业微信给机器人发送：<span class="mono">/bind {{ bindCodeResult.code }}</span>
                <button class="btn-link" style="margin-left: 8px" @click="copy('/bind ' + bindCodeResult.code)">复制指令</button>
              </div>
            </div>
            <div class="table-wrap">
              <table class="table">
                <thead>
                  <tr><th>员工</th><th>角色</th><th>校区</th><th>企微成员账号</th><th>绑定状态</th><th>最近对话</th><th>操作</th></tr>
                </thead>
                <tbody>
                  <tr v-for="item in bindings.items" :key="item.userId">
                    <td><span class="name">{{ item.name }}</span><span v-if="item.status !== 'ACTIVE'" class="tag tag-cinnabar" style="margin-left: 6px">已停用</span></td>
                    <td>{{ item.roleLabel }}</td>
                    <td>{{ item.campusName || '—' }}</td>
                    <td class="mono small">{{ item.wecomUserId || '—' }}</td>
                    <td><span class="tag" :class="item.bound ? 'tag-jade' : 'tag-amber'">{{ item.bound ? '已绑定' : '未绑定' }}</span></td>
                    <td class="small muted">{{ formatTime(item.lastMessageAt) || '—' }}</td>
                    <td>
                      <button v-if="!item.bound && item.status === 'ACTIVE'" class="btn btn-sm" @click="generateBindCode(item)">生成配对码</button>
                      <button v-if="item.bound" class="btn btn-sm btn-ghost" @click="unbindUser(item)">解绑</button>
                    </td>
                  </tr>
                  <tr v-if="!bindings.items.length"><td colspan="7">暂无员工数据</td></tr>
                </tbody>
              </table>
            </div>
            <div class="pager">
              <span class="small muted">共 {{ bindings.total || 0 }} 人</span>
              <span class="spacer"></span>
              <button class="btn btn-sm" :disabled="bindFilters.page <= 1" @click="bindPage(-1)">上一页</button>
              <span class="small">第 {{ bindFilters.page }} 页</span>
              <button class="btn btn-sm" :disabled="bindFilters.page * bindFilters.size >= (bindings.total || 0)" @click="bindPage(1)">下一页</button>
            </div>
          </div>
        </template>

        <!-- ============ Tab 3 对话与审计 ============ -->
        <template v-else-if="activeTab === 'messages' && isManager">
          <div class="card">
            <div class="row" style="margin-bottom: 12px; gap: 8px">
              <b>对话与审计</b>
              <span class="spacer"></span>
              <input v-model.trim="msgFilters.userId" class="input" style="width: 130px" placeholder="员工ID / 企微账号" @keyup.enter="searchMessages" />
              <select v-model="msgFilters.role" class="select" style="width: 120px" @change="searchMessages">
                <option value="">全部角色</option>
                <option v-for="r in roleOptions" :key="r.role" :value="r.role">{{ r.label }}</option>
              </select>
              <select v-model="msgFilters.chatType" class="select" style="width: 110px" @change="searchMessages">
                <option value="">单聊+群聊</option>
                <option value="single">单聊</option>
                <option value="group">群聊</option>
              </select>
              <input v-model="msgFilters.date" type="date" class="input" style="width: 140px" @change="searchMessages" />
              <label class="small"><input v-model="msgFilters.onlyFailed" type="checkbox" @change="searchMessages" /> 仅失败</label>
              <label class="small"><input v-model="msgFilters.onlyWrite" type="checkbox" @change="searchMessages" /> 仅写操作</label>
              <button class="btn btn-sm" @click="searchMessages">查询</button>
              <button class="btn btn-sm" @click="exportMessages">导出 CSV</button>
            </div>
            <div class="table-wrap">
              <table class="table">
                <thead>
                  <tr><th>时间</th><th>员工</th><th>会话</th><th>内容摘要</th><th>命中工具</th><th>耗时</th><th>来源</th><th>反馈</th><th>状态</th></tr>
                </thead>
                <tbody>
                  <tr v-for="m in messages.items" :key="m.id" @click="openMessage(m)">
                    <td class="small">{{ formatTime(m.createdAt) }}</td>
                    <td><span class="name">{{ m.userName || '未绑定' }}</span><div class="small muted">{{ m.roleLabel }}</div></td>
                    <td><span class="tag" :class="m.chatType === 'group' ? 'tag-amber' : 'tag-plain'">{{ m.chatType === 'group' ? '群聊' : '单聊' }}</span><span class="tag tag-plain" style="margin-left: 4px">{{ m.direction === 'IN' ? '提问' : '回复' }}</span></td>
                    <td class="msg-cell">{{ m.content }}</td>
                    <td>
                      <span v-for="name in m.toolNames" :key="name" class="tag" style="margin: 1px 3px 1px 0">{{ toolTitle(name) }}</span>
                      <span v-if="m.writeAction" class="tag tag-cinnabar">写操作</span>
                      <span v-if="!m.toolNames?.length" class="muted small">—</span>
                    </td>
                    <td class="small">{{ m.latencyMs ? (m.latencyMs / 1000).toFixed(1) + 's' : '—' }}</td>
                    <td class="small">{{ m.aiSource || '—' }}</td>
                    <td><span v-if="m.feedback === 'LIKE'" class="tag tag-jade">赞</span><span v-else-if="m.feedback === 'DISLIKE'" class="tag tag-cinnabar">踩</span><span v-else class="muted">—</span></td>
                    <td><span class="tag" :class="m.status === 'FAILED' ? 'tag-cinnabar' : 'tag-jade'">{{ m.status === 'FAILED' ? '失败' : '成功' }}</span></td>
                  </tr>
                  <tr v-if="!messages.items.length"><td colspan="9">暂无对话记录</td></tr>
                </tbody>
              </table>
            </div>
            <div class="pager">
              <span class="small muted">共 {{ messages.total || 0 }} 条</span>
              <span class="spacer"></span>
              <button class="btn btn-sm" :disabled="msgFilters.page <= 1" @click="msgPage(-1)">上一页</button>
              <span class="small">第 {{ msgFilters.page }} 页</span>
              <button class="btn btn-sm" :disabled="msgFilters.page * msgFilters.size >= (messages.total || 0)" @click="msgPage(1)">下一页</button>
            </div>
          </div>
        </template>

        <!-- ============ Tab 4 使用统计 ============ -->
        <template v-else-if="activeTab === 'stats' && isManager">
          <div v-if="stats">
            <div class="metric-grid">
              <div class="metric-card"><div class="metric-label">周活跃员工</div><div class="metric-value">{{ stats.weekActiveUsers }}</div><div class="small muted">近 7 天有提问的去重员工</div></div>
              <div class="metric-card"><div class="metric-label">对话数</div><div class="metric-value">{{ stats.conversations }}</div><div class="small muted">近 14 天用户提问数</div></div>
              <div class="metric-card"><div class="metric-label">工具调用</div><div class="metric-value">{{ stats.toolCalls }}</div><div class="small muted">成功率 {{ stats.toolSuccessRate }}%</div></div>
              <div class="metric-card"><div class="metric-label">写操作确认</div><div class="metric-value">{{ stats.writeExecuted }}<span class="metric-sub">/ {{ stats.writeActions }}</span></div><div class="small muted">确认执行率 {{ stats.writeConfirmRate }}%</div></div>
              <div class="metric-card"><div class="metric-label">回答满意度</div><div class="metric-value">{{ stats.satisfaction }}<span class="metric-sub">%</span></div><div class="small muted">赞 {{ stats.likeCount }} · 踩 {{ stats.dislikeCount }}</div></div>
              <div class="metric-card"><div class="metric-label">平均耗时</div><div class="metric-value">{{ (stats.avgLatencyMs / 1000).toFixed(1) }}<span class="metric-sub">s</span></div><div class="small muted">P90 {{ (stats.p90LatencyMs / 1000).toFixed(1) }}s</div></div>
              <div class="metric-card"><div class="metric-label">AI 积分消耗</div><div class="metric-value">{{ stats.credits }}</div><div class="small muted">近 14 天</div></div>
              <div class="metric-card"><div class="metric-label">失败率</div><div class="metric-value">{{ stats.failureRate }}<span class="metric-sub">%</span></div><div class="small muted">回复 {{ stats.outCount }} 条</div></div>
            </div>

            <div class="grid grid-2" style="margin-top: 14px">
              <div class="card">
                <div class="card-title">近 14 天对话趋势</div>
                <Chart :option="trendOption" :height="260" />
              </div>
              <div class="card">
                <div class="card-title">工具调用 Top 10</div>
                <div v-if="!stats.toolTop?.length" class="empty" style="padding: 24px 0">暂无工具调用</div>
                <div v-for="(t, i) in stats.toolTop" :key="t.name" class="rank-row">
                  <span class="rank-no">{{ i + 1 }}</span>
                  <span style="flex: 1">{{ t.title }} <span class="small muted mono">{{ t.name }}</span></span>
                  <b>{{ t.count }}</b>
                </div>
              </div>
            </div>

            <div class="grid grid-2" style="margin-top: 14px">
              <div class="card">
                <div class="card-title">角色分布</div>
                <div v-if="!stats.roleDistribution?.length" class="empty" style="padding: 24px 0">暂无数据</div>
                <div v-for="r in stats.roleDistribution" :key="r.role" class="rank-row">
                  <span class="tag tag-plain">{{ r.label }}</span>
                  <span style="flex: 1"></span>
                  <b>{{ r.count }}</b>
                </div>
              </div>
              <div class="card">
                <div class="card-title">知识缺口分析（近 30 天未命中/点踩问题）</div>
                <div v-if="!stats.knowledgeGaps?.length" class="empty" style="padding: 24px 0">暂无未命中问题</div>
                <div v-for="(g, i) in stats.knowledgeGaps" :key="i" class="gap-row">
                  <span style="flex: 1">{{ g.question }}</span>
                  <span class="tag tag-amber">×{{ g.count }}</span>
                </div>
              </div>
            </div>
          </div>
          <div v-else class="card empty">正在加载统计数据…</div>
        </template>

        <!-- ============ 我的绑定与使用指南 ============ -->
        <template v-else>
          <div class="grid grid-2">
            <div class="card">
              <div class="card-title">我的绑定</div>
              <div class="bind-info">
                <div><span class="muted">员工：</span><b>{{ myBinding.name }}</b> <span class="tag tag-plain">{{ myBinding.roleLabel }}</span></div>
                <div><span class="muted">校区：</span>{{ myBinding.campusName || '—' }}</div>
                <div><span class="muted">机器人：</span>{{ myBinding.botName }} <span class="tag" :class="statusTagClass(myBinding.botStatus)">{{ myBinding.botStatusLabel }}</span></div>
                <div>
                  <span class="muted">绑定状态：</span>
                  <span v-if="myBinding.bound" class="tag tag-jade">已绑定（{{ myBinding.wecomUserId }}）</span>
                  <span v-else class="tag tag-amber">未绑定</span>
                </div>
              </div>
              <div v-if="!myBinding.bound" class="bind-guide-box">
                <div class="small">还没有绑定企业微信？点击生成配对码，然后在企业微信给机器人发送：</div>
                <button class="btn btn-primary btn-sm" style="margin: 8px 0" :disabled="busy === 'myCode'" @click="generateMyCode">
                  {{ busy === 'myCode' ? '生成中…' : '生成配对码' }}
                </button>
                <div v-if="myCode" class="bind-code-box" style="margin-top: 6px">
                  <div><b>配对码：</b><span class="bind-code mono">{{ myCode.code }}</span></div>
                  <div class="small" style="margin-top: 4px">
                    {{ formatTime(myCode.expiresAt) }} 前有效（10 分钟，一次性）。发送：
                    <span class="mono">/bind {{ myCode.code }}</span>
                    <button class="btn-link" style="margin-left: 8px" @click="copy('/bind ' + myCode.code)">复制指令</button>
                  </div>
                </div>
              </div>
              <div v-else class="small muted" style="margin-top: 10px">
                已绑定员工可直接在企业微信里给机器人发消息；如换了企业微信账号，请联系校长在「员工绑定」中解绑后重新生成配对码。
              </div>
            </div>

            <div class="card">
              <div class="card-title">使用指南</div>
              <div class="guide-text">
                <p><b>能做什么：</b>查今天要跟进的线索/待办、查客户与学员详情、查课表、查经营概览与报表、查企微未读/待认领会话、查质检与触达摘要、查续费风险与沉睡客户、查知识库/话术、生成课后反馈草稿。</p>
                <p><b>写操作：</b>建待办、记跟进、新建线索、约试听、推送家长提醒、员工通知、触达草案、质检待办。都会先发确认卡片，点击「确认执行」后才会真正写入。</p>
                <p><b>群聊：</b>仅响应 @机器人 的消息，按提问人身份鉴权；群聊默认只返回汇总，涉及隐私请私聊。</p>
              </div>
              <div class="table-wrap" style="margin-top: 8px">
                <table class="table">
                  <thead><tr><th>指令</th><th>说明</th></tr></thead>
                  <tbody>
                    <tr v-for="c in commands" :key="c.command"><td class="mono">{{ c.command }}</td><td>{{ c.desc }}</td></tr>
                  </tbody>
                </table>
              </div>
            </div>
          </div>

          <div v-if="myBinding.recentMessages?.length" class="card" style="margin-top: 14px">
            <div class="card-title">我的最近对话</div>
            <div v-for="(m, i) in myBinding.recentMessages" :key="i" class="recent-msg">
              <span class="tag" :class="m.direction === 'IN' ? 'tag-plain' : 'tag-jade'">{{ m.direction === 'IN' ? '我' : '启明小助' }}</span>
              <span class="small muted">{{ formatTime(m.createdAt) }}</span>
              <span class="recent-content">{{ m.content }}</span>
            </div>
          </div>
        </template>
      </template>
    </template>

    <!-- 消息详情抽屉 -->
    <Drawer :open="detailOpen" title="对话详情" width="620px" @close="detailOpen = false">
      <div v-if="detail" class="detail-body">
        <div class="detail-meta">
          <span class="tag" :class="detail.direction === 'IN' ? 'tag-plain' : 'tag-jade'">{{ detail.direction === 'IN' ? '用户提问' : '助理回复' }}</span>
          <span class="tag tag-plain">{{ detail.chatType === 'group' ? '群聊' : '单聊' }}</span>
          <span class="small muted">{{ formatTime(detail.createdAt) }} · {{ detail.userName }} {{ detail.roleLabel }}</span>
        </div>
        <div class="detail-block">
          <div class="detail-label">消息内容</div>
          <div class="detail-content">{{ detail.content }}</div>
        </div>
        <div v-if="detail.toolCalls?.length" class="detail-block">
          <div class="detail-label">工具调用（{{ detail.toolCalls.length }}）</div>
          <div v-for="(t, i) in detail.toolCalls" :key="i" class="tool-call">
            <div class="row">
              <b>{{ t.title || t.name }}</b>
              <span class="tag" :class="t.readOnly ? 'tag-plain' : 'tag-cinnabar'">{{ t.readOnly ? '只读' : '写操作' }}</span>
              <span class="tag" :class="t.ok ? 'tag-jade' : 'tag-cinnabar'">{{ t.ok ? '成功' : '失败/拒绝' }}</span>
              <span class="small muted">{{ t.durationMs }}ms</span>
            </div>
            <div v-if="t.args && Object.keys(t.args).length" class="small muted mono" style="margin-top: 4px">入参：{{ JSON.stringify(t.args) }}</div>
            <div v-if="t.note" class="small" style="margin-top: 4px">结果：{{ t.note }}</div>
          </div>
        </div>
        <div v-if="detail.actions?.length" class="detail-block">
          <div class="detail-label">确认卡</div>
          <div v-for="a in detail.actions" :key="a.id" class="tool-call">
            <div class="row">
              <b>{{ toolTitle(a.toolName) }}</b>
              <span class="tag" :class="actionTagClass(a.status)">{{ actionStatusLabel(a.status) }}</span>
              <span class="small muted">{{ formatTime(a.createdAt) }}</span>
            </div>
            <div class="small" style="margin-top: 4px; white-space: pre-line">{{ a.previewText }}</div>
            <div v-if="a.resultJson" class="small muted mono" style="margin-top: 4px">结果：{{ a.resultJson }}</div>
            <div v-if="a.error" class="small" style="color: var(--c-danger); margin-top: 4px">失败：{{ a.error }}</div>
          </div>
        </div>
        <div class="detail-meta" style="margin-top: 10px">
          <span class="small muted">来源：{{ detail.aiSource || '—' }}</span>
          <span class="small muted">Tokens：{{ detail.promptTokens || 0 }} / {{ detail.completionTokens || 0 }}</span>
          <span class="small muted">积分：{{ detail.credits || 0 }}</span>
          <span class="small muted">耗时：{{ detail.latencyMs || 0 }}ms</span>
          <span v-if="detail.error" class="small" style="color: var(--c-danger)">错误：{{ detail.error }}</span>
        </div>
      </div>
    </Drawer>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { api, downloadCsv } from '../../api'
import Icon from '../../components/Icon.vue'
import Toast from '../../components/Toast.vue'
import Chart from '../../components/Chart.vue'
import Drawer from '../../components/Drawer.vue'
import ModuleTabs from '../../components/ModuleTabs.vue'

const moduleTabs = [
  { label: '微信客服会话', to: '/pc/wecom' },
  { label: '客服账号', to: '/pc/wecom-accounts', roles: ['BOSS', 'PLATFORM_ADMIN'] },
  { label: 'AI 助理', to: '/pc/wecom-ai-bot' }
]

const loading = ref(false)
const loaded = ref(false)
const busy = ref('')
const toast = ref('')
const overview = ref({ featureEnabled: true, canManage: false, config: null, myBinding: {}, toolCatalog: [], roleOptions: [], campuses: [], commands: [] })
const activeTab = ref('')
const dirty = ref(false)
const testResult = ref(null)

const notify = (text) => {
  toast.value = text
  setTimeout(() => { if (toast.value === text) toast.value = '' }, 2600)
}

const copy = async (text) => {
  try {
    await navigator.clipboard.writeText(text)
    notify('已复制')
  } catch (e) {
    const input = document.createElement('textarea')
    input.value = text
    document.body.appendChild(input)
    input.select()
    document.execCommand('copy')
    document.body.removeChild(input)
    notify('已复制')
  }
}

const formatTime = (value) => {
  if (!value) return ''
  const text = String(value)
  return text.length >= 16 ? text.slice(0, 16) : text
}

const isManager = computed(() => Boolean(overview.value.canManage))
const config = computed(() => overview.value.config)
const roleOptions = computed(() => overview.value.roleOptions || [])
const toolCatalog = computed(() => overview.value.toolCatalog || [])
const readTools = computed(() => toolCatalog.value.filter((t) => t.readOnly))
const writeTools = computed(() => toolCatalog.value.filter((t) => !t.readOnly))
const commands = computed(() => overview.value.commands || [])
const myBinding = computed(() => overview.value.myBinding || {})

const managerTabs = [
  { key: 'config', label: '机器人配置' },
  { key: 'bindings', label: '员工绑定' },
  { key: 'messages', label: '对话与审计' },
  { key: 'stats', label: '使用统计' }
]
const visibleTabs = computed(() => {
  if (!isManager.value) return [{ key: 'me', label: '我的绑定与使用指南' }]
  return [...managerTabs, { key: 'me', label: '我的绑定与指南' }]
})

const form = reactive({
  enabled: false,
  botId: '',
  botSecret: '',
  clearSecret: false,
  botName: '启明小助',
  welcomeMessage: '',
  systemPrompt: '',
  defaultCampusId: null,
  dailyWriteLimit: 30,
  confirmExpireMinutes: 10,
  toolPermissions: {},
  groupPolicy: { allowGroup: true, summaryOnly: true, allowWrite: false, sensitiveBossOnly: true, whitelistText: '' },
  pushConfig: {
    morningBrief: { enabled: true, time: '08:30', roles: ['BOSS'], weekend: false },
    dailyFollowup: { enabled: false, time: '09:00', roles: ['SALES', 'TEACHER'] },
    alerts: { enabled: false, highRiskRenewal: true, qualityD: true, wecomUnclaimed: true, unclaimedMinutes: 30 }
  },
  sop: []
})

let suppressDirty = false

const fillForm = (cfg) => {
  if (!cfg) return
  suppressDirty = true
  form.enabled = Boolean(cfg.enabled)
  form.botId = cfg.botId || ''
  form.botSecret = ''
  form.clearSecret = false
  form.botName = cfg.botName || '启明小助'
  form.welcomeMessage = cfg.welcomeMessage || ''
  form.systemPrompt = cfg.systemPrompt || ''
  form.defaultCampusId = cfg.defaultCampusId ?? null
  form.dailyWriteLimit = cfg.dailyWriteLimit ?? 30
  form.confirmExpireMinutes = cfg.confirmExpireMinutes ?? 10
  const perms = {}
  Object.entries(cfg.toolPermissions || {}).forEach(([role, tools]) => { perms[role] = [...(tools || [])] })
  form.toolPermissions = perms
  const gp = cfg.groupPolicy || {}
  form.groupPolicy = {
    allowGroup: gp.allowGroup !== false,
    summaryOnly: gp.summaryOnly !== false,
    allowWrite: gp.allowWrite === true,
    sensitiveBossOnly: gp.sensitiveBossOnly !== false,
    whitelistText: (gp.whitelist || []).join('\n')
  }
  const push = cfg.pushConfig || {}
  form.pushConfig = {
    morningBrief: { enabled: push.morningBrief?.enabled !== false, time: push.morningBrief?.time || '08:30', roles: [...(push.morningBrief?.roles || ['BOSS'])], weekend: push.morningBrief?.weekend === true },
    dailyFollowup: { enabled: push.dailyFollowup?.enabled === true, time: push.dailyFollowup?.time || '09:00', roles: [...(push.dailyFollowup?.roles || ['SALES', 'TEACHER'])], weekend: push.dailyFollowup?.weekend === true },
    alerts: { enabled: push.alerts?.enabled === true, highRiskRenewal: push.alerts?.highRiskRenewal !== false, qualityD: push.alerts?.qualityD !== false, wecomUnclaimed: push.alerts?.wecomUnclaimed !== false, unclaimedMinutes: push.alerts?.unclaimedMinutes ?? 30 }
  }
  form.sop = (cfg.sop || []).map((item) => ({ name: item.name || '', keywords: item.keywords || '', instruction: item.instruction || '' }))
  dirty.value = false
  setTimeout(() => { suppressDirty = false }, 0)
}

watch(form, () => {
  if (!suppressDirty && loaded.value && activeTab.value === 'config') dirty.value = true
}, { deep: true })

const statusTagClass = (status) => {
  if (status === 'CONNECTED') return 'tag-jade'
  if (['AUTH_FAILED', 'KICKED', 'GATEWAY_DOWN'].includes(status)) return 'tag-cinnabar'
  if (status === 'DISCONNECTED') return 'tag-amber'
  return 'tag-plain'
}

const toolTitle = (name) => {
  const tool = toolCatalog.value.find((t) => t.name === name)
  return tool ? tool.title : name
}

const hasTool = (role, name) => (form.toolPermissions[role] || []).includes(name)
const toggleTool = (role, name) => {
  const list = [...(form.toolPermissions[role] || [])]
  const idx = list.indexOf(name)
  if (idx >= 0) list.splice(idx, 1)
  else list.push(name)
  form.toolPermissions = { ...form.toolPermissions, [role]: list }
}
const resetToolPermissions = () => {
  const perms = {}
  roleOptions.value.forEach((r) => {
    const names = []
    toolCatalog.value.forEach((t) => {
      if (!t.defaultRoles || !t.defaultRoles.length || t.defaultRoles.includes(r.role) || r.role === 'BOSS' || r.role === 'PLATFORM_ADMIN') {
        names.push(t.name)
      }
    })
    perms[r.role] = r.role === 'BOSS' || r.role === 'PLATFORM_ADMIN' ? toolCatalog.value.map((t) => t.name) : names
  })
  form.toolPermissions = perms
  notify('已恢复默认矩阵（保存后生效）')
}
const toggleRole = (list, role) => {
  const idx = list.indexOf(role)
  if (idx >= 0) list.splice(idx, 1)
  else list.push(role)
}
const addSop = () => {
  form.sop.push({ name: '', keywords: '', instruction: '' })
}

// ---------- 加载 ----------
const loadAll = async () => {
  loading.value = true
  try {
    overview.value = await api.wecomAiBotOverview()
    loaded.value = true
    const tabs = visibleTabs.value
    if (!activeTab.value || !tabs.some((t) => t.key === activeTab.value)) {
      activeTab.value = tabs[0].key
    }
    if (isManager.value && overview.value.featureEnabled) {
      fillForm(overview.value.config)
      await Promise.all([loadBindings(), loadMessages(), loadStats()])
    }
  } catch (e) {
    notify(e.message || '加载失败')
  } finally {
    loading.value = false
  }
}

const refreshConfigSilently = async () => {
  if (!isManager.value || !overview.value.featureEnabled) return
  try {
    const data = await api.wecomAiBotConfig()
    if (data?.config) {
      const cfg = data.config
      const current = overview.value.config || {}
      overview.value.config = {
        ...current,
        status: cfg.status,
        statusLabel: cfg.statusLabel,
        lastConnectedAt: cfg.lastConnectedAt,
        lastHeartbeatAt: cfg.lastHeartbeatAt,
        lastError: cfg.lastError,
        gatewayVersion: cfg.gatewayVersion,
        version: cfg.version
      }
    }
  } catch (e) {
    // 静默轮询失败不打扰用户
  }
}

const switchTab = (key) => {
  activeTab.value = key
  if (key === 'bindings') loadBindings()
  if (key === 'messages') loadMessages()
  if (key === 'stats') loadStats()
  if (key === 'me') loadMe()
}

const loadMe = async () => {
  try {
    const data = await api.wecomAiBotMe()
    overview.value.myBinding = data.myBinding || {}
    overview.value.commands = data.commands || overview.value.commands
  } catch (e) {
    notify(e.message || '加载失败')
  }
}

// ---------- 配置保存 / 测试 ----------
const saveConfig = async () => {
  if (form.enabled && !form.botId) return notify('启用前请填写 Bot ID')
  if (form.enabled && !config.value?.botSecretConfigured && !form.botSecret) return notify('启用前请填写 Bot Secret')
  busy.value = 'save'
  try {
    const payload = {
      enabled: form.enabled,
      botId: form.botId,
      botSecret: form.botSecret || undefined,
      clearSecret: form.clearSecret,
      botName: form.botName,
      welcomeMessage: form.welcomeMessage,
      systemPrompt: form.systemPrompt,
      defaultCampusId: form.defaultCampusId || null,
      dailyWriteLimit: Number(form.dailyWriteLimit) || 30,
      confirmExpireMinutes: Number(form.confirmExpireMinutes) || 10,
      toolPermissions: form.toolPermissions,
      groupPolicy: {
        allowGroup: form.groupPolicy.allowGroup,
        summaryOnly: form.groupPolicy.summaryOnly,
        allowWrite: form.groupPolicy.allowWrite,
        sensitiveBossOnly: form.groupPolicy.sensitiveBossOnly,
        whitelist: form.groupPolicy.whitelistText.split(/[\n,，]/).map((s) => s.trim()).filter(Boolean)
      },
      pushConfig: form.pushConfig,
      sop: form.sop.filter((item) => item.name || item.instruction)
    }
    const res = await api.saveWecomAiBotConfig(payload)
    if (res?.config) {
      overview.value.config = res.config
      fillForm(res.config)
    }
    notify(res?.reloaded ? '配置已保存，网关已重载' : '配置已保存；网关暂不可用，恢复后会自动拉取')
  } catch (e) {
    notify(e.message || '保存失败')
  } finally {
    busy.value = ''
  }
}

const testConnection = async () => {
  busy.value = 'test'
  try {
    testResult.value = await api.testWecomAiBot()
  } catch (e) {
    testResult.value = { connected: false, message: e.message || '检测失败' }
  } finally {
    busy.value = ''
  }
}

const reloadGateway = async () => {
  busy.value = 'reload'
  try {
    const res = await api.reloadWecomAiBot()
    notify(res.message || '已通知网关')
  } catch (e) {
    notify(e.message || '重载失败')
  } finally {
    busy.value = ''
  }
}

// ---------- 员工绑定 ----------
const bindFilters = reactive({ keyword: '', role: '', page: 1, size: 20 })
const bindings = ref({ total: 0, boundCount: 0, items: [] })
const bindCodeResult = ref(null)

const loadBindings = async () => {
  if (!isManager.value) return
  try {
    bindings.value = await api.wecomAiBotBindings({
      keyword: bindFilters.keyword || undefined,
      role: bindFilters.role || undefined,
      page: bindFilters.page,
      size: bindFilters.size
    })
  } catch (e) {
    notify(e.message || '加载员工绑定失败')
  }
}
const searchBindings = () => { bindFilters.page = 1; loadBindings() }
const bindPage = (delta) => { bindFilters.page = Math.max(1, bindFilters.page + delta); loadBindings() }
const generateBindCode = async (user) => {
  try {
    bindCodeResult.value = await api.createWecomAiBotBindCode(user.userId)
    notify('配对码已生成（10 分钟有效）')
  } catch (e) {
    notify(e.message || '生成配对码失败')
  }
}
const unbindUser = async (user) => {
  if (!window.confirm(`确认解绑 ${user.name} 的企业微信账号（${user.wecomUserId}）？解绑后该员工需要重新配对绑定。`)) return
  try {
    await api.unbindWecomAiBot(user.userId)
    notify('已解绑')
    loadBindings()
  } catch (e) {
    notify(e.message || '解绑失败')
  }
}

// ---------- 对话与审计 ----------
const msgFilters = reactive({ userId: '', role: '', chatType: '', date: '', onlyFailed: false, onlyWrite: false, page: 1, size: 20 })
const messages = ref({ total: 0, items: [] })
const detailOpen = ref(false)
const detail = ref(null)

const loadMessages = async () => {
  if (!isManager.value) return
  try {
    messages.value = await api.wecomAiBotMessages({
      userId: msgFilters.userId || undefined,
      role: msgFilters.role || undefined,
      chatType: msgFilters.chatType || undefined,
      date: msgFilters.date || undefined,
      onlyFailed: msgFilters.onlyFailed || undefined,
      onlyWrite: msgFilters.onlyWrite || undefined,
      page: msgFilters.page,
      size: msgFilters.size
    })
  } catch (e) {
    notify(e.message || '加载对话记录失败')
  }
}
const searchMessages = () => { msgFilters.page = 1; loadMessages() }
const exportMessages = async () => {
  try {
    const params = {}
    if (msgFilters.userId) params.userId = msgFilters.userId
    if (msgFilters.role) params.role = msgFilters.role
    if (msgFilters.chatType) params.chatType = msgFilters.chatType
    if (msgFilters.date) params.date = msgFilters.date
    if (msgFilters.onlyFailed) params.onlyFailed = true
    if (msgFilters.onlyWrite) params.onlyWrite = true
    await downloadCsv('/wecom/ai-bot/messages/export', '企微AI助理对话.csv', params)
    notify('已开始导出（最多 2000 条，手机号已脱敏）')
  } catch (e) {
    notify(e.message || '导出失败')
  }
}
const msgPage = (delta) => { msgFilters.page = Math.max(1, msgFilters.page + delta); loadMessages() }
const openMessage = async (row) => {
  try {
    detail.value = await api.wecomAiBotMessageDetail(row.id)
    detailOpen.value = true
  } catch (e) {
    notify(e.message || '加载详情失败')
  }
}
const actionStatusLabel = (status) => ({
  PENDING: '待确认', CONFIRMED: '执行中', EXECUTED: '已执行', FAILED: '执行失败', CANCELLED: '已取消', EXPIRED: '已过期'
}[status] || status)
const actionTagClass = (status) => {
  if (status === 'EXECUTED') return 'tag-jade'
  if (['FAILED', 'CANCELLED', 'EXPIRED'].includes(status)) return 'tag-cinnabar'
  return 'tag-amber'
}

// ---------- 统计 ----------
const stats = ref(null)
const loadStats = async () => {
  if (!isManager.value) return
  try {
    stats.value = await api.wecomAiBotStats()
  } catch (e) {
    notify(e.message || '加载统计失败')
  }
}
const trendOption = computed(() => {
  const trend = stats.value?.trend || []
  return {
    tooltip: { trigger: 'axis' },
    legend: { data: ['对话数', '活跃员工'], top: 0, textStyle: { fontSize: 11 } },
    grid: { left: 36, right: 16, top: 34, bottom: 24 },
    xAxis: { type: 'category', data: trend.map((t) => String(t.date).slice(5)), axisLabel: { fontSize: 10 } },
    yAxis: { type: 'value', minInterval: 1, axisLabel: { fontSize: 10 } },
    series: [
      { name: '对话数', type: 'line', smooth: true, data: trend.map((t) => t.conversations), itemStyle: { color: '#2f6b52' }, areaStyle: { opacity: 0.12 } },
      { name: '活跃员工', type: 'line', smooth: true, data: trend.map((t) => t.activeUsers), itemStyle: { color: '#c0603a' } }
    ]
  }
})

// ---------- 我的绑定 ----------
const myCode = ref(null)
const generateMyCode = async () => {
  busy.value = 'myCode'
  try {
    myCode.value = await api.createMyWecomAiBotBindCode()
    notify('配对码已生成（10 分钟有效）')
  } catch (e) {
    notify(e.message || '生成配对码失败')
  } finally {
    busy.value = ''
  }
}

let pollTimer = null
onMounted(async () => {
  await loadAll()
  pollTimer = setInterval(() => {
    if (activeTab.value === 'config') refreshConfigSilently()
  }, 30000)
})
onBeforeUnmount(() => {
  if (pollTimer) clearInterval(pollTimer)
})
</script>

<style scoped>
.bot-tabs {
  display: flex;
  gap: 4px;
  margin-bottom: 14px;
  padding: 4px;
  background: #fff;
  border: 1px solid var(--line);
  border-radius: var(--r-sm);
  width: fit-content;
  max-width: 100%;
  overflow-x: auto;
}
.bot-tab {
  padding: 7px 16px;
  border: none;
  background: transparent;
  border-radius: var(--r-sm);
  font-size: 13px;
  color: var(--ink-2);
  white-space: nowrap;
  cursor: pointer;
}
.bot-tab:hover { background: #F5F1E8; }
.bot-tab.on { background: var(--pine); color: #fff; }

.status-card { margin-bottom: 14px; }
.status-name { font-size: 18px; color: var(--pine-deep); font-family: var(--kai); }
.eyebrow { font-size: 11px; letter-spacing: 1px; color: var(--ink-3); text-transform: uppercase; }
.error-line { margin-top: 6px; font-size: 12px; color: var(--c-danger); }
.test-box {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: var(--r-sm);
  background: var(--amber-soft);
  color: var(--amber);
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  align-items: center;
  font-size: 12.5px;
}
.test-box.ok { background: var(--jade-soft); color: var(--c-success); }

.form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px 16px; margin-top: 12px; }
.form-grid .span-2 { grid-column: span 2; }
@media (max-width: 860px) {
  .form-grid { grid-template-columns: 1fr; }
  .form-grid .span-2 { grid-column: span 1; }
}

.role-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
@media (max-width: 980px) { .role-grid { grid-template-columns: 1fr; } }
.role-card { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 12px; background: #fff; }
.tool-group-label { font-size: 11px; color: var(--ink-3); margin-bottom: 6px; }
.chip-wrap { display: flex; flex-wrap: wrap; gap: 6px; }
.chip {
  border: 1px solid var(--line-2);
  background: #fff;
  color: var(--ink-2);
  border-radius: 999px;
  padding: 3px 10px;
  font-size: 12px;
  cursor: pointer;
  transition: .15s;
}
.chip:hover { border-color: var(--pine); color: var(--pine); }
.chip.on { background: var(--pine-soft); border-color: var(--pine); color: var(--pine); }
.chip-write.on { background: var(--c-danger-soft); border-color: var(--c-danger); color: var(--c-danger); }

.switch-list { display: flex; flex-direction: column; gap: 8px; margin-top: 10px; }
.switch-item { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 8px 10px; border: 1px solid var(--line); border-radius: var(--r-sm); }
.push-block { padding: 10px 0; border-bottom: 1px dashed var(--line); }
.push-block:last-of-type { border-bottom: none; }
.mini-input { width: 64px; padding: 3px 6px; display: inline-block; }

.sop-row { display: grid; grid-template-columns: 160px 1fr 2fr auto; gap: 8px; align-items: start; margin-top: 8px; }
@media (max-width: 980px) { .sop-row { grid-template-columns: 1fr; } }

.guide-details { margin-top: 14px; }
.guide-details summary { cursor: pointer; font-size: 13px; color: var(--pine-deep); font-weight: 600; }
.guide-list { margin: 10px 0 0 18px; font-size: 12.5px; color: var(--ink-2); line-height: 1.9; }

.save-bar { display: flex; justify-content: flex-end; align-items: center; gap: 12px; margin-top: 14px; }

.bind-code-box { margin-bottom: 10px; padding: 10px 12px; border-radius: var(--r-sm); background: var(--jade-soft); border: 1px solid var(--line); }
.bind-code { font-size: 22px; letter-spacing: 3px; color: var(--pine-deep); font-weight: 700; }
.pager { display: flex; align-items: center; gap: 10px; margin-top: 12px; }
.msg-cell { max-width: 320px; font-size: 12.5px; line-height: 1.6; word-break: break-word; }

.metric-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
@media (max-width: 980px) { .metric-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
.metric-card { background: #fff; border: 1px solid var(--line); border-radius: var(--r-lg); padding: 14px 16px; box-shadow: var(--shadow); }
.metric-label { font-size: 12px; color: var(--ink-3); }
.metric-value { font-family: var(--num); font-size: 24px; color: var(--pine-deep); margin: 4px 0 2px; }
.metric-sub { font-size: 12px; color: var(--ink-3); margin-left: 4px; }
.rank-row { display: flex; align-items: center; gap: 10px; padding: 8px 0; border-bottom: 1px dashed var(--line); font-size: 13px; }
.rank-row:last-child { border-bottom: none; }
.rank-no { width: 20px; height: 20px; border-radius: 50%; background: var(--pine-soft); color: var(--pine); font-size: 11px; display: inline-flex; align-items: center; justify-content: center; }
.gap-row { display: flex; align-items: center; gap: 10px; padding: 8px 0; border-bottom: 1px dashed var(--line); font-size: 13px; }
.gap-row:last-child { border-bottom: none; }

.bind-info { display: flex; flex-direction: column; gap: 8px; margin-top: 10px; font-size: 13px; }
.bind-guide-box { margin-top: 12px; padding: 10px 12px; border: 1px dashed var(--line-2); border-radius: var(--r-sm); }
.guide-text { font-size: 12.5px; line-height: 1.9; color: var(--ink-2); margin-top: 8px; }
.guide-text p { margin: 0 0 6px; }
.recent-msg { display: flex; align-items: baseline; gap: 8px; padding: 8px 0; border-bottom: 1px dashed var(--line); font-size: 12.5px; }
.recent-msg:last-child { border-bottom: none; }
.recent-content { flex: 1; color: var(--ink-2); word-break: break-word; }

.detail-body { display: flex; flex-direction: column; gap: 12px; }
.detail-meta { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.detail-label { font-size: 12px; color: var(--ink-3); margin-bottom: 4px; }
.detail-content { white-space: pre-wrap; font-size: 13px; line-height: 1.8; background: var(--c-surface-2); border-radius: var(--r-sm); padding: 10px 12px; word-break: break-word; }
.tool-call { border: 1px solid var(--line); border-radius: var(--r-sm); padding: 8px 10px; margin-bottom: 8px; }
</style>
