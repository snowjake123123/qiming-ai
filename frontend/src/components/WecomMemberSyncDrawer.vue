<template>
  <Drawer :open="open" title="企业微信组织架构同步" width="920px" @close="emit('close')">
    <div class="stack">
      <div class="seg org-tabs" role="tablist" aria-label="企业微信组织架构同步">
        <button type="button" role="tab" :aria-selected="activeTab === 'members'"
                :class="{ on: activeTab === 'members' }" @click="switchTab('members')">成员同步</button>
        <button type="button" role="tab" :aria-selected="activeTab === 'departments'"
                :class="{ on: activeTab === 'departments' }" @click="switchTab('departments')">部门与校区</button>
        <button type="button" role="tab" :aria-selected="activeTab === 'auto'"
                :class="{ on: activeTab === 'auto' }" @click="switchTab('auto')">自动同步</button>
        <button type="button" role="tab" :aria-selected="activeTab === 'inherit'"
                :class="{ on: activeTab === 'inherit' }" @click="switchTab('inherit')">客户继承</button>
      </div>

      <template v-if="activeTab === 'members'">
        <div v-if="preview?.configSource" class="info-line config-source-line">
          <div class="row" style="gap: 6px; flex-wrap: wrap; align-items: center">
            <b>当前读取配置：</b>
            <span>{{ preview.configSource.configLocation || '渠道设置 → 企业微信接入' }}</span>
            <span class="tag tag-plain mono">CorpID {{ preview.configSource.corpId || '未配置' }}</span>
            <span class="tag tag-plain">{{ preview.configSource.accessMode === 'PROVIDER' ? '服务商代管' : '自营' }}</span>
            <span class="tag tag-plain">{{ credentialTypeLabel(preview.configSource.credentialType) }}</span>
          </div>
          <div v-if="preview.configSource.mismatch" class="mismatch-line" role="alert">
            员工同步使用 CorpID：{{ preview.configSource.corpId || '未配置' }}；客户联系使用 CorpID：{{ preview.configSource.customerCorpId || '未配置' }}。
            两边不是同一企微主体，绑定后的成员可能无法用于客户联系、渠道活码或群发；保存前请确认。
          </div>
          <div class="small muted" style="margin-top: 4px">
            仅绑定已有平台员工，不会自动创建账号或同步部门架构。
          </div>
        </div>
        <div class="info-line">
          读取企业微信通讯录成员，按「手机号优先、姓名唯一兜底」匹配平台在职员工。
          仅自动填充未填写账号的员工；冲突、重名、已填写不一致的情况不会自动覆盖，请人工确认。
          <div v-if="summary" class="summary-row">
            <span class="tag tag-plain">通讯录 {{ summary.memberCount || 0 }} 人</span>
            <span class="tag tag-jade">自动匹配 {{ summary.autoCount || 0 }}</span>
            <span class="tag tag-plain">已一致 {{ summary.sameCount || 0 }}</span>
            <span class="tag tag-amber">冲突 {{ summary.conflictCount || 0 }}</span>
            <span class="tag tag-plain">未匹配 {{ summary.unmatchedCount || 0 }}</span>
            <span v-if="summary.invalidBindingCount" class="tag tag-cinnabar">失效绑定 {{ summary.invalidBindingCount }}</span>
            <span v-if="summary.keepCount" class="tag tag-plain">保留原值 {{ summary.keepCount }}</span>
            <span v-if="summary.inactiveCount" class="tag tag-cinnabar">成员已离职/禁用 {{ summary.inactiveCount }}</span>
          </div>
          <div v-if="preview && preview.mobileAvailable === false" class="small muted" style="margin-top: 6px">
            企业微信通讯录未返回成员手机号，本次主要按姓名唯一匹配；重名或姓名不一致时请在右侧手动选择成员。
          </div>
          <div class="small muted" style="margin-top: 6px">
            已同步过企微部门的机构每天 03:40 自动执行一次安全的成员匹配与校区同步（仅自动填充唯一匹配，不覆盖冲突项）。
          </div>
        </div>

        <div v-if="error" class="warn-panel danger" role="alert">
          <div class="warn-head">无法读取企业微信通讯录</div>
          <div class="small">{{ error }}</div>
          <button class="btn btn-sm" style="margin-top: 7px" :disabled="loading" @click="loadPreview">重试</button>
        </div>

        <template v-else>
          <div v-if="loading" class="empty" style="padding: 18px">正在读取企业微信通讯录并匹配员工…</div>
          <template v-else-if="preview">
            <div v-if="!items.length" class="empty" style="padding: 18px">当前没有在职员工需要同步</div>
            <div v-else class="sync-table-wrap">
              <table class="table sync-table">
                <thead>
                <tr>
                  <th>员工</th>
                  <th>手机号</th>
                  <th>当前企微账号</th>
                  <th>匹配结果</th>
                  <th style="width: 260px">处理方式</th>
                </tr>
                </thead>
                <tbody>
                <tr v-for="item in items" :key="item.staffId">
                  <td>
                    <b>{{ item.staffName }}</b>
                    <div class="small muted">{{ roleLabel(item.role) }}</div>
                  </td>
                  <td class="small mono">{{ item.phone || '—' }}</td>
                  <td class="small mono">{{ item.currentWecomUserId || '未填写' }}</td>
                  <td>
                    <span class="tag" :class="statusTag(item.status)">{{ statusLabel(item.status) }}</span>
                    <div class="small muted" style="margin-top: 4px">{{ item.reason }}</div>
                    <button v-if="item.status === 'INACTIVE'" class="btn btn-sm" style="margin-top: 6px" @click="gotoInherit(item)">
                      发起企微客户继承
                    </button>
                    <div v-if="item.status === 'AUTO' && item.suggestedWecomUserId" class="small match-tip">
                      将填充：{{ item.suggestedName || item.suggestedWecomUserId }}（{{ item.suggestedWecomUserId }}）
                    </div>
                    <div v-if="item.suggestedCampusName" class="small match-tip">
                      将归属校区：{{ item.suggestedCampusName }}
                      <template v-if="item.currentCampusName && item.currentCampusName !== item.suggestedCampusName">
                        （当前 {{ item.currentCampusName }}）
                      </template>
                    </div>
                    <div v-else-if="item.campusStatus === 'CONFLICT'" class="small" style="color: var(--amber); margin-top: 2px">
                      {{ item.campusReason }}
                    </div>
                  </td>
                  <td>
                    <select v-model="picks[item.staffId]" class="select">
                      <option value="">{{ pickDefaultLabel(item) }}</option>
                      <option v-if="item.status === 'INVALID_BINDING'" value="__CLEAR__">清除企微账号绑定</option>
                      <option v-for="m in members" :key="m.userId" :value="m.userId">
                        {{ m.name || m.userId }}（{{ m.userId }}）{{ m.mobile ? ' · ' + m.mobile : '' }}{{ m.departmentText ? ' · ' + m.departmentText : '' }}{{ m.campusName ? ' · ' + m.campusName : '' }}{{ m.boundStaffName && m.boundStaffId !== item.staffId ? ' · 已绑定 ' + m.boundStaffName : '' }}
                      </option>
                    </select>
                  </td>
                </tr>
                </tbody>
              </table>
            </div>
            <div class="row">
              <button class="btn btn-sm" :disabled="loading || syncing" @click="loadPreview">重新拉取通讯录</button>
              <span class="spacer"></span>
              <button class="btn btn-sm" :disabled="syncing" @click="emit('close')">关闭</button>
              <button class="btn btn-primary btn-sm" :disabled="loading || syncing || !canApply" @click="apply">
                {{ syncing ? '同步中…' : '应用并保存' }}
              </button>
            </div>
            <div class="small muted">
              点击「应用并保存」后，自动匹配项会写入员工档案；下拉框手动选择的成员也会一并保存；匹配到的成员若所属部门已映射校区，会同步更新员工校区。
            </div>
          </template>
        </template>
      </template>

      <template v-else-if="activeTab === 'departments'">
        <div class="info-line">
          从企业微信通讯录读取部门树，并把企微部门映射到平台校区。同步只更新部门名称、父级和排序，会保留已配置的校区映射。
          部门映射可用于后续按部门归属员工校区和数据范围；需要企微应用具备通讯录权限。
          <div v-if="deptSummary" class="summary-row">
            <span class="tag tag-plain">部门 {{ deptSummary.total || 0 }} 个</span>
            <span class="tag tag-jade">已映射 {{ deptSummary.mappedCount || 0 }}</span>
            <span class="tag tag-amber">未映射 {{ deptSummary.unmappedCount || 0 }}</span>
            <span v-if="deptSummary.lastSyncedAt" class="tag tag-plain">最近同步 {{ formatTime(deptSummary.lastSyncedAt) }}</span>
          </div>
        </div>

        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <button class="btn btn-sm btn-pine" :disabled="deptLoading || deptSyncing" @click="syncDepartments">
            {{ deptSyncing ? '同步中…' : '同步企微部门' }}
          </button>
          <button class="btn btn-sm" :disabled="deptLoading || deptSyncing || applyingCampus" @click="applyStaffCampus">
            {{ applyingCampus ? '同步校区中…' : '按部门映射更新员工校区' }}
          </button>
          <button class="btn btn-sm" :disabled="deptLoading || deptSyncing" @click="loadDepartments">刷新</button>
          <span class="spacer"></span>
          <span class="small muted">修改映射后立即保存；已同步过的部门每天 03:30 自动刷新</span>
        </div>

        <div v-if="campusApplyResult" class="campus-apply-result">
          <div class="row" style="gap: 6px; flex-wrap: wrap">
            <b class="small">员工校区更新结果</b>
            <span class="tag tag-jade">已更新 {{ campusApplyResult.updated || 0 }}</span>
            <span class="tag tag-plain">已一致 {{ campusApplyResult.unchanged || 0 }}</span>
            <span class="tag tag-plain">跳过 {{ campusApplyResult.skipped || 0 }}</span>
            <span v-if="campusApplyResult.conflict" class="tag tag-amber">多校区冲突 {{ campusApplyResult.conflict }}</span>
          </div>
          <div v-for="row in campusApplyResult.changed || []" :key="'c-' + row.staffId" class="small muted" style="margin-top: 4px">
            {{ row.staffName }}：{{ row.oldCampusName || '未分配' }} → {{ row.newCampusName }}（{{ row.reason }}）
          </div>
          <div v-for="row in campusApplyResult.conflicts || []" :key="'cf-' + row.staffId" class="small" style="margin-top: 4px; color: var(--amber)">
            {{ row.staffName }}：{{ row.reason }}
          </div>
        </div>

        <div v-if="deptError" class="warn-panel danger" role="alert">
          <div class="warn-head">无法读取企业微信部门</div>
          <div class="small">{{ deptError }}</div>
          <button class="btn btn-sm" style="margin-top: 7px" :disabled="deptLoading" @click="loadDepartments">重试</button>
        </div>

        <template v-else>
          <div v-if="deptLoading" class="empty" style="padding: 18px">正在加载部门…</div>
          <div v-else-if="!departments.length" class="empty" style="padding: 18px">
            <b>还没有同步企微部门</b>
            点击「同步企微部门」读取企业微信通讯录部门树
          </div>
          <div v-else class="sync-table-wrap">
            <table class="table sync-table dept-table">
              <thead>
              <tr>
                <th>企微部门</th>
                <th style="width: 260px">映射平台校区</th>
                <th style="width: 140px">状态</th>
              </tr>
              </thead>
              <tbody>
              <tr v-for="d in departments" :key="d.id">
                <td>
                  <div class="dept-name" :style="{ paddingLeft: (d.depth * 18) + 'px' }">
                    <span v-if="d.depth > 0" class="dept-branch">└</span>
                    <b>{{ d.name || ('部门 ' + d.deptId) }}</b>
                    <span class="small muted mono">ID {{ d.deptId }}</span>
                  </div>
                  <div v-if="d.path && d.depth > 0" class="small muted" style="margin-top: 3px">{{ d.path }}</div>
                </td>
                <td>
                  <select class="select" :value="d.campusId || ''" :disabled="deptSavingId === d.id"
                          @change="changeCampus(d, $event.target.value)">
                    <option value="">未映射</option>
                    <option v-for="c in campuses" :key="c.id" :value="c.id">
                      {{ c.name }}{{ c.status === 'DISABLED' ? '（已停用）' : '' }}
                    </option>
                  </select>
                </td>
                <td>
                  <span class="tag" :class="d.campusId ? 'tag-jade' : 'tag-plain'">{{ d.campusId ? '已映射' : '未映射' }}</span>
                  <div v-if="d.campusName" class="small muted" style="margin-top: 3px">{{ d.campusName }}</div>
                  <div v-if="deptSavingId === d.id" class="small muted" style="margin-top: 3px">保存中…</div>
                </td>
              </tr>
              </tbody>
            </table>
          </div>
          <div class="small muted">
            员工校区归属规则：优先取企微「主部门」映射的校区；主部门未映射时，如果所属部门只映射到一个校区则使用该校区；
            多个部门映射到不同校区时不会自动修改，会列为冲突待人工确认。员工同步成员时也会自动带出校区更新。
          </div>
        </template>
      </template>

      <template v-else-if="activeTab === 'auto'">
        <div class="info-line">
          自动同步会读取企业微信通讯录的部门与在职成员，自动创建平台部门、绑定已有员工并更新部门与校区；
          员工离职/被禁用时自动停用平台账号并生成交接待办。重名、手机号重复等冲突项不会覆盖，会列在预览中待人工处理。
          <div class="small muted" style="margin-top: 6px">
            默认仅自动创建部门，不自动创建员工账号；如需企微新增员工自动开通平台账号，请在下方开启「自动创建平台员工」。
            已开启策略的机构每天 03:50 自动同步一次，企微通讯录变更回调也会触发同步。
          </div>
        </div>

        <div v-if="orgConfigLoading" class="empty" style="padding: 16px">正在加载同步策略…</div>
        <template v-else>
          <div class="org-config-card">
            <div class="row" style="gap: 8px; flex-wrap: wrap">
              <b class="small">同步策略</b>
              <span class="spacer"></span>
              <span v-if="orgConfig?.departmentCount != null" class="tag tag-plain">平台部门 {{ orgConfig.departmentCount }} 个</span>
              <span v-if="orgConfig?.lastLog" class="tag tag-plain">上次同步 {{ formatTime(orgConfig.lastLog.createdAt) }}</span>
            </div>
            <div class="org-switch-grid">
              <label class="switch-row" :class="{ on: orgConfigForm.autoCreateDepartment }">
                <input type="checkbox" v-model="orgConfigForm.autoCreateDepartment"
                       style="width: 16px; height: 16px; flex: none; accent-color: var(--jade)" />
                <span class="switch-text">
                  <b>自动创建平台部门</b>
                  <em class="small muted">企微新增部门自动同步为平台部门，并继承父部门或默认校区</em>
                </span>
              </label>
              <label class="switch-row" :class="{ on: orgConfigForm.autoCreateStaff }">
                <input type="checkbox" v-model="orgConfigForm.autoCreateStaff"
                       style="width: 16px; height: 16px; flex: none; accent-color: var(--jade)" />
                <span class="switch-text">
                  <b>自动创建平台员工</b>
                  <em class="small muted">企微新增成员自动开通平台账号，初始密码 123456，角色与状态取下方默认值</em>
                </span>
              </label>
              <label class="switch-row" :class="{ on: orgConfigForm.autoAssignCampus }">
                <input type="checkbox" v-model="orgConfigForm.autoAssignCampus"
                       style="width: 16px; height: 16px; flex: none; accent-color: var(--jade)" />
                <span class="switch-text">
                  <b>自动更新员工校区</b>
                  <em class="small muted">按员工主部门映射的校区自动归属，未映射时使用默认校区</em>
                </span>
              </label>
              <label class="switch-row" :class="{ on: orgConfigForm.autoDisableOnLeave }">
                <input type="checkbox" v-model="orgConfigForm.autoDisableOnLeave"
                       style="width: 16px; height: 16px; flex: none; accent-color: var(--jade)" />
                <span class="switch-text">
                  <b>离职自动停用并生成交接待办</b>
                  <em class="small muted">企微成员禁用/退出企业时停用平台账号，并给校长生成离职交接待办</em>
                </span>
              </label>
              <label class="switch-row" :class="{ on: orgConfigForm.autoSyncPosition }">
                <input type="checkbox" v-model="orgConfigForm.autoSyncPosition"
                       style="width: 16px; height: 16px; flex: none; accent-color: var(--jade)" />
                <span class="switch-text">
                  <b>同步企微岗位到员工职位</b>
                  <em class="small muted">按企微通讯录中的「职务」更新平台员工职位（覆盖原职位，默认关闭）</em>
                </span>
              </label>
            </div>
            <div class="field-row" style="margin-top: 10px">
              <div class="field">
                <label>新员工默认角色</label>
                <select v-model="orgConfigForm.defaultRole" class="select">
                  <option value="SALES">招生顾问</option>
                  <option value="TEACHER">老师</option>
                  <option value="FINANCE">财务</option>
                  <option value="BOSS">校长</option>
                </select>
              </div>
              <div class="field">
                <label>新员工默认状态</label>
                <select v-model="orgConfigForm.defaultStatus" class="select">
                  <option value="ACTIVE">启用</option>
                  <option value="DISABLED">停用</option>
                </select>
              </div>
              <div class="field">
                <label>默认校区</label>
                <select v-model="orgConfigForm.defaultCampusId" class="select">
                  <option :value="null">未设置（部门未映射校区时不改校区）</option>
                  <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
                </select>
              </div>
            </div>
            <div class="row" style="margin-top: 10px; gap: 8px; flex-wrap: wrap">
              <button class="btn btn-sm" :disabled="orgConfigSaving" @click="saveOrgConfig">
                {{ orgConfigSaving ? '保存中…' : '保存策略' }}
              </button>
              <button class="btn btn-sm btn-pine" :disabled="orgPreviewLoading" @click="loadOrgPreview">
                {{ orgPreviewLoading ? '读取企微通讯录中…' : '差异预览' }}
              </button>
              <span class="spacer"></span>
              <button class="btn btn-primary btn-sm" :disabled="orgApplying || !orgPreview" @click="applyOrgSync">
                {{ orgApplying ? '同步中…' : '一键应用差异' }}
              </button>
            </div>
          </div>

          <div v-if="orgApplyResult" class="org-result-card">
            <div class="row" style="gap: 6px; flex-wrap: wrap">
              <b class="small">本次同步结果</b>
              <span class="tag tag-jade">新增部门 {{ orgApplyResult.deptCreated || 0 }}</span>
              <span class="tag tag-plain">更新部门 {{ orgApplyResult.deptUpdated || 0 }}</span>
              <span class="tag tag-jade">新增员工 {{ orgApplyResult.staffCreated || 0 }}</span>
              <span class="tag tag-plain">更新员工 {{ orgApplyResult.staffUpdated || 0 }}</span>
              <span class="tag tag-cinnabar">停用离职 {{ orgApplyResult.staffDisabled || 0 }}</span>
              <span v-if="orgApplyResult.conflictCount" class="tag tag-amber">冲突 {{ orgApplyResult.conflictCount }}</span>
            </div>
            <div v-if="orgApplyResult.initialPasswordNote" class="small" style="color: var(--amber); margin-top: 6px">
              {{ orgApplyResult.initialPasswordNote }}
            </div>
          </div>

          <template v-if="orgPreview">
            <div v-if="(orgPreview.warnings || []).length" class="warn-panel" style="margin-top: 8px">
              <div class="warn-head">同步提示</div>
              <div v-for="(w, idx) in orgPreview.warnings" :key="idx" class="small">{{ w }}</div>
            </div>
            <div class="summary-row">
              <span class="tag tag-plain">企微部门 {{ orgPreview.summary?.wecomDeptCount || 0 }} 个</span>
              <span class="tag tag-plain">企微在职成员 {{ orgPreview.summary?.wecomMemberCount || 0 }} 人</span>
              <span class="tag tag-jade">新增部门 {{ orgPreview.summary?.deptCreateCount || 0 }}</span>
              <span class="tag tag-plain">更新部门 {{ orgPreview.summary?.deptUpdateCount || 0 }}</span>
              <span class="tag tag-jade">新增员工 {{ orgPreview.summary?.staffCreateCount || 0 }}</span>
              <span class="tag tag-plain">绑定/更新员工 {{ orgPreview.summary?.staffBindUpdateCount || 0 }}</span>
              <span class="tag tag-cinnabar">离职停用 {{ orgPreview.summary?.staffLeaveCount || 0 }}</span>
              <span class="tag tag-amber">待创建 {{ orgPreview.summary?.staffPendingCount || 0 }}</span>
              <span class="tag tag-amber">冲突 {{ orgPreview.summary?.staffConflictCount || 0 }}</span>
              <span class="tag tag-plain">已一致 {{ orgPreview.summary?.staffSameCount || 0 }}</span>
            </div>

            <div v-if="(orgPreview.departments || []).length" class="org-block">
              <div class="small muted" style="margin-bottom: 6px">部门差异（{{ orgPreview.departments.length }}）</div>
              <div class="sync-table-wrap" style="max-height: 240px">
                <table class="table sync-table" style="min-width: 620px">
                  <thead>
                  <tr>
                    <th>企微部门</th>
                    <th>归属校区</th>
                    <th>动作</th>
                    <th>说明</th>
                  </tr>
                  </thead>
                  <tbody>
                  <tr v-for="d in orgPreview.departments" :key="d.wecomDeptId">
                    <td>
                      <b>{{ d.name || ('部门 ' + d.wecomDeptId) }}</b>
                      <div class="small muted mono">企微 ID {{ d.wecomDeptId }}</div>
                    </td>
                    <td class="small">{{ d.campusName || '未指定' }}</td>
                    <td><span class="tag" :class="orgActionTag(d.action)">{{ orgDeptActionLabel(d.action) }}</span></td>
                    <td class="small muted">{{ d.reason }}</td>
                  </tr>
                  </tbody>
                </table>
              </div>
            </div>

            <div v-if="(orgPreview.staff || []).length" class="org-block">
              <div class="small muted" style="margin-bottom: 6px">员工差异（{{ orgPreview.staff.length }}）</div>
              <div class="sync-table-wrap" style="max-height: 300px">
                <table class="table sync-table" style="min-width: 720px">
                  <thead>
                  <tr>
                    <th>员工 / 企微成员</th>
                    <th>企微账号</th>
                    <th>目标部门 / 校区</th>
                    <th>动作</th>
                    <th>说明</th>
                  </tr>
                  </thead>
                  <tbody>
                  <tr v-for="(s, idx) in orgPreview.staff" :key="(s.staffId || s.wecomUserId || idx) + '-' + idx">
                    <td>
                      <b>{{ s.staffName || s.memberName || s.wecomUserId }}</b>
                      <div class="small muted">
                        {{ s.username || '未开通账号' }}
                        <template v-if="s.phone"> · {{ s.phone }}</template>
                      </div>
                    </td>
                    <td class="small mono">{{ s.wecomUserId || '—' }}</td>
                    <td class="small">
                      {{ s.departmentName || '—' }}
                      <div v-if="s.campusName" class="small muted">{{ s.campusName }}</div>
                    </td>
                    <td><span class="tag" :class="orgActionTag(s.action)">{{ orgStaffActionLabel(s.action) }}</span></td>
                    <td class="small muted">{{ s.reason }}</td>
                  </tr>
                  </tbody>
                </table>
              </div>
            </div>
          </template>

          <div class="divider"></div>
          <div class="row">
            <b class="small">同步日志</b>
            <span class="spacer"></span>
            <button class="btn btn-sm" :disabled="orgLogsLoading" @click="loadOrgLogs">刷新</button>
          </div>
          <div v-if="!orgLogs.length" class="empty" style="padding: 16px">暂无同步记录</div>
          <div v-for="log in orgLogs" :key="log.id" class="org-log-row">
            <div class="row" style="gap: 6px; flex-wrap: wrap">
              <span class="tag tag-plain">{{ orgSyncTypeLabel(log.syncType) }}</span>
              <span class="small muted">{{ formatTime(log.createdAt) }}</span>
              <span class="spacer"></span>
              <span v-if="log.conflictCount" class="tag tag-amber">冲突 {{ log.conflictCount }}</span>
            </div>
            <div class="small" style="margin-top: 4px">{{ log.summary }}</div>
          </div>
        </template>
      </template>

      <template v-else-if="activeTab === 'inherit'">
        <div class="info-line">
          离职继承：原员工需已在企业微信离职/禁用，把其客户和客户群分配给接替员工；在职继承：员工仍在职但需转交客户，90 个自然日内每位客户最多被转接 2 次。
          客户会收到转接提醒，通常 24 小时内未拒绝会自动添加接替员工；客户拒绝时需接替员工重新添加。继承成功后平台会把客户关系、线索负责人切到接替员工，接替员工即可用企业微信群发这些客户。
          <div class="small muted" style="margin-top: 6px">
            注意：继承只统计企业微信「客户联系」里的外部联系人/客户群，不包含平台线索池里的线索或微信客服会话客户；原员工和接替员工必须绑定不同的企微成员账号。
          </div>
        </div>
        <div class="field-row">
          <div class="field">
            <label>原员工（需已绑定企微账号）</label>
            <select v-model="inheritForm.handoverStaffId" class="select" @change="onHandoverChange">
              <option value="">请选择原员工</option>
              <option v-for="s in inheritHandoverOptions" :key="s.id" :value="s.id">
                {{ s.name }}{{ s.status === 'DISABLED' ? '（已停用）' : '' }} · {{ s.wecomUserId }}
              </option>
            </select>
          </div>
          <div class="field" style="max-width: 220px">
            <label>继承类型</label>
            <select v-model="inheritForm.inheritType" class="select" @change="inheritPreview = null">
              <option value="RESIGNED">离职继承（原员工已从企微离职/禁用）</option>
              <option value="ON_JOB">在职继承（转岗/交接）</option>
            </select>
          </div>
          <div class="field">
            <label>接替员工（在职且有企微账号）</label>
            <select v-model="inheritForm.takeoverStaffId" class="select">
              <option value="">请选择接替员工</option>
              <option v-for="s in inheritTakeoverOptions" :key="s.id" :value="s.id">
                {{ s.name }} · {{ s.wecomUserId }}
              </option>
            </select>
          </div>
        </div>
        <div class="row" style="gap: 8px; flex-wrap: wrap">
          <button class="btn btn-sm btn-pine" :disabled="inheritPreviewLoading || !inheritForm.handoverStaffId" @click="loadInheritPreview">
            {{ inheritPreviewLoading ? '读取中…' : '预览待继承客户与客户群' }}
          </button>
          <span class="spacer"></span>
          <button class="btn btn-primary btn-sm" :disabled="inheritCreating || !inheritForm.takeoverStaffId || !inheritPreview || (!inheritPreview.counts?.customerCount && !inheritPreview.counts?.groupCount)" @click="createInherit">
            {{ inheritCreating ? '发起中…' : '发起企微继承' }}
          </button>
        </div>

        <div v-if="inheritPreview" class="inherit-preview">
          <div class="row" style="gap: 6px; flex-wrap: wrap">
            <span class="tag tag-jade">待继承客户 {{ inheritPreview.counts?.customerCount || 0 }} 位</span>
            <span class="tag tag-amber">待继承客户群 {{ inheritPreview.counts?.groupCount || 0 }} 个</span>
            <span class="tag tag-plain">{{ inheritTypeLabel(inheritPreview.inheritType) }}</span>
          </div>
          <div v-if="inheritPreview.groupError" class="small" style="color: var(--amber); margin-top: 6px">
            客户群读取失败：{{ inheritPreview.groupError }}
          </div>
          <div v-for="(w, idx) in inheritPreview.warnings || []" :key="idx" class="warn-line" style="margin-top: 6px">
            {{ w }}
          </div>
          <div class="small muted" style="margin-top: 6px">
            企微接口返回客户 {{ inheritPreview.apiCustomerCount || 0 }} 位 · 平台企微客户记录 {{ inheritPreview.platformCustomerCount || 0 }} 位
            <template v-if="inheritPreview.otherTypeCount"> · 另一继承类型可查客户 {{ inheritPreview.otherTypeCount }} 位</template>
          </div>
          <div v-if="(inheritPreview.customers || []).length" class="sync-table-wrap" style="margin-top: 8px; max-height: 260px">
            <table class="table sync-table" style="min-width: 640px">
              <thead><tr><th>客户</th><th>手机号</th><th>线索阶段</th><th>说明</th></tr></thead>
              <tbody>
              <tr v-for="c in inheritPreview.customers" :key="c.externalUserId">
                <td>
                  <b>{{ c.title }}</b>
                  <div class="small muted mono">{{ c.externalUserId }}</div>
                </td>
                <td class="small mono">{{ c.phone || '—' }}</td>
                <td class="small">{{ c.stage || '—' }}</td>
                <td class="small">
                  <span v-if="c.signed" class="tag tag-amber">已报名线索</span>
                  <span v-else-if="c.leadId" class="tag tag-plain">关联线索 #{{ c.leadId }}</span>
                  <span v-else class="tag tag-plain">未关联线索</span>
                </td>
              </tr>
              </tbody>
            </table>
          </div>
          <div v-if="(inheritPreview.groups || []).length" class="inherit-groups">
            <span class="small muted">客户群：</span>
            <span v-for="g in inheritPreview.groups" :key="g.chatId" class="tag tag-plain">{{ g.title }}</span>
          </div>
        </div>

        <div class="divider"></div>
        <div class="row">
          <b class="small">继承批次</b>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="inheritBatchesLoading" @click="loadInheritBatches">刷新</button>
        </div>
        <div v-if="!inheritBatches.length" class="empty" style="padding: 16px">暂无客户继承记录</div>
        <div v-for="b in inheritBatches" :key="b.id" class="inherit-batch-card">
          <div class="row" style="flex-wrap: wrap; gap: 6px">
            <b>{{ b.handoverName }} → {{ b.takeoverName }}</b>
            <span class="tag tag-plain">{{ inheritTypeLabel(b.inheritType) }}</span>
            <span class="tag" :class="inheritBatchStatusTag(b.status)">{{ inheritBatchStatusLabel(b.status) }}</span>
            <span class="spacer"></span>
            <button class="btn btn-sm" @click="viewInheritBatch(b)">详情</button>
            <button class="btn btn-sm" :disabled="inheritSyncingId === b.id" @click="syncInheritBatch(b)">
              {{ inheritSyncingId === b.id ? '同步中…' : '同步结果' }}
            </button>
          </div>
          <div class="small muted" style="margin-top: 4px">
            客户 {{ b.customerTotal || 0 }}：已继承 {{ b.customerSuccess || 0 }} · 待客户确认 {{ b.customerWaiting || 0 }} · 客户拒绝 {{ b.customerRefused || 0 }} · 失败 {{ b.customerFailed || 0 }}
            <template v-if="b.groupTotal"> · 客户群 {{ b.groupTotal }}：成功 {{ b.groupSuccess || 0 }} · 失败 {{ b.groupFailed || 0 }}</template>
            · 发起于 {{ formatTime(b.createdAt) }}
          </div>
          <div v-if="inheritDetail && inheritDetail.id === b.id" class="inherit-items">
            <table class="table sync-table" style="min-width: 640px">
              <thead><tr><th>类型</th><th>客户 / 客户群</th><th>状态</th><th>说明</th></tr></thead>
              <tbody>
              <tr v-for="it in inheritDetail.items || []" :key="it.id">
                <td class="small">{{ it.itemType === 'GROUP' ? '客户群' : '客户' }}</td>
                <td>
                  <b>{{ it.title || it.targetId }}</b>
                  <div class="small muted mono">{{ it.targetId }}</div>
                </td>
                <td><span class="tag" :class="inheritItemStatusTag(it.status)">{{ inheritItemStatusLabel(it.status) }}</span></td>
                <td class="small muted">
                  {{ it.failReason || (it.takeoverTime ? '接替时间 ' + formatTime(it.takeoverTime) : '—') }}
                </td>
              </tr>
              <tr v-if="!(inheritDetail.items || []).length"><td colspan="4"><div class="empty">暂无明细</div></td></tr>
              </tbody>
            </table>
          </div>
        </div>
      </template>

      <Toast :text="toast" />
    </div>
  </Drawer>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { api } from '../api'
import Drawer from './Drawer.vue'
import Toast from './Toast.vue'

const props = defineProps({
  open: { type: Boolean, default: false },
  initialTab: { type: String, default: 'members' }
})
const emit = defineEmits(['close', 'synced'])

const activeTab = ref('members')
const loading = ref(false)
const syncing = ref(false)
const preview = ref(null)
const error = ref('')
const toast = ref('')
const picks = reactive({})

const departments = ref([])
const deptSummary = ref(null)
const campuses = ref([])
const deptLoading = ref(false)
const deptSyncing = ref(false)
const deptSavingId = ref(null)
const deptError = ref('')
const applyingCampus = ref(false)
const campusApplyResult = ref(null)

const inheritStaff = ref([])
const inheritForm = reactive({ handoverStaffId: '', takeoverStaffId: '', inheritType: 'RESIGNED' })
const inheritPreview = ref(null)
const inheritPreviewLoading = ref(false)
const inheritCreating = ref(false)
const inheritBatches = ref([])
const inheritBatchesLoading = ref(false)
const inheritDetail = ref(null)
const inheritSyncingId = ref(null)

const orgConfig = ref(null)
const orgConfigLoading = ref(false)
const orgConfigSaving = ref(false)
const orgConfigForm = reactive({
  autoCreateDepartment: true,
  autoCreateStaff: false,
  defaultRole: 'SALES',
  defaultStatus: 'ACTIVE',
  defaultCampusId: null,
  autoAssignCampus: true,
  autoDisableOnLeave: true,
  autoSyncPosition: false
})
const orgPreview = ref(null)
const orgPreviewLoading = ref(false)
const orgApplying = ref(false)
const orgApplyResult = ref(null)
const orgLogs = ref([])
const orgLogsLoading = ref(false)

const items = computed(() => preview.value?.items || [])
const members = computed(() => preview.value?.members || [])
const summary = computed(() => preview.value?.summary || null)
const canApply = computed(() => items.value.some((item) => {
  if (picks[item.staffId]) return true
  return item.status === 'AUTO'
}))
const inheritHandoverOptions = computed(() => inheritStaff.value.filter((s) => s.wecomUserId && s.id !== inheritForm.takeoverStaffId))
const inheritHandoverWecomUserId = computed(() => {
  const selected = inheritStaff.value.find((s) => s.id === inheritForm.handoverStaffId)
  return selected?.wecomUserId || ''
})
const inheritTakeoverOptions = computed(() => inheritStaff.value.filter((s) => s.wecomUserId
  && s.wecomUserId !== inheritHandoverWecomUserId.value
  && s.status !== 'DISABLED'
  && s.role !== 'PARENT'
  && s.role !== 'PLATFORM_ADMIN'
  && s.id !== inheritForm.handoverStaffId))

const inheritTypeLabel = (type) => (type === 'ON_JOB' ? '在职继承' : '离职继承')
const inheritBatchStatusLabel = (status) => ({
  PROCESSING: '进行中 / 待客户确认',
  DONE: '已全部完成',
  PARTIAL: '部分完成',
  FAILED: '失败'
}[status] || status || '-')
const inheritBatchStatusTag = (status) => ({
  PROCESSING: 'tag-amber',
  DONE: 'tag-jade',
  PARTIAL: 'tag-amber',
  FAILED: 'tag-cinnabar'
}[status] || 'tag-plain')
const inheritItemStatusLabel = (status) => ({
  WAITING: '待客户确认',
  SUCCESS: '已继承',
  REFUSED: '客户拒绝',
  FAILED: '失败'
}[status] || status || '-')
const inheritItemStatusTag = (status) => ({
  WAITING: 'tag-amber',
  SUCCESS: 'tag-jade',
  REFUSED: 'tag-cinnabar',
  FAILED: 'tag-cinnabar'
}[status] || 'tag-plain')

const roleLabel = (role) => ({
  BOSS: '校长',
  SALES: '招生顾问',
  TEACHER: '老师',
  FINANCE: '财务'
}[role] || role || '员工')

const statusLabel = (status) => ({
  AUTO: '自动匹配',
  SAME: '已一致',
  CONFLICT: '冲突待确认',
  UNMATCHED: '未匹配',
  INVALID_BINDING: '失效绑定',
  KEEP: '保留原值',
  INACTIVE: '成员已离职/禁用'
}[status] || status || '-')

const statusTag = (status) => ({
  AUTO: 'tag-jade',
  SAME: 'tag-jade',
  CONFLICT: 'tag-amber',
  UNMATCHED: 'tag-plain',
  INVALID_BINDING: 'tag-cinnabar',
  KEEP: 'tag-plain',
  INACTIVE: 'tag-cinnabar'
}[status] || 'tag-plain')

const credentialTypeLabel = (type) => ({
  APP_SECRET: '通讯录应用 Secret',
  WECOM_SECRET: '微信客服联合版 Secret',
  STANDALONE_SECRET: '独立版 Secret',
  PROVIDER_AUTH: '服务商授权'
}[type] || '未配置')

const pickDefaultLabel = (item) => {
  if (item.status === 'AUTO') {
    return `自动填充 ${item.suggestedName || item.suggestedWecomUserId}（${item.suggestedWecomUserId}）`
  }
  if (item.status === 'SAME') return '保持不变（已一致）'
  if (item.status === 'INVALID_BINDING') return '保留当前账号（失效绑定）'
  if (item.status === 'KEEP') return '保留当前账号'
  if (item.status === 'INACTIVE') return '保留当前账号（成员已离职/禁用）'
  if (item.status === 'CONFLICT') return item.currentWecomUserId ? '保留当前账号，不修改' : '暂不处理'
  return '暂不处理'
}

const formatTime = (value) => (value ? String(value).replace('T', ' ').slice(0, 16) : '')

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2400)
}

const loadPreview = async () => {
  loading.value = true
  error.value = ''
  try {
    preview.value = (await api.wecomMembersPreview()) || {}
    Object.keys(picks).forEach((key) => delete picks[key])
  } catch (e) {
    preview.value = null
    error.value = e.message || '读取企业微信通讯录失败'
  } finally {
    loading.value = false
  }
}

const loadCampuses = async () => {
  try {
    const data = await api.campuses()
    campuses.value = data?.items || []
  } catch (e) {
    campuses.value = []
  }
}

const loadDepartments = async () => {
  deptLoading.value = true
  deptError.value = ''
  try {
    const data = await api.wecomDepartments()
    departments.value = data?.items || []
    deptSummary.value = data?.summary || null
  } catch (e) {
    departments.value = []
    deptSummary.value = null
    deptError.value = e.message || '读取企业微信部门失败'
  } finally {
    deptLoading.value = false
  }
}

const syncDepartments = async () => {
  deptSyncing.value = true
  deptError.value = ''
  try {
    const data = await api.syncWecomDepartments()
    departments.value = data?.items || []
    deptSummary.value = data?.summary || null
    notify(data?.message || '部门同步完成')
  } catch (e) {
    deptError.value = e.message || '同步企业微信部门失败'
    notify(deptError.value)
  } finally {
    deptSyncing.value = false
  }
}

const applyStaffCampus = async () => {
  applyingCampus.value = true
  try {
    const result = await api.applyWecomStaffCampus()
    campusApplyResult.value = result || null
    notify(result?.message || '员工校区已按部门映射更新')
    emit('synced')
  } catch (e) {
    notify(e.message)
  } finally {
    applyingCampus.value = false
  }
}

const changeCampus = async (department, rawValue) => {
  const campusId = rawValue ? Number(rawValue) : null
  deptSavingId.value = department.id
  try {
    const data = await api.mapWecomDepartmentCampus(department.id, campusId)
    departments.value = data?.items || []
    deptSummary.value = data?.summary || null
    notify(campusId ? '校区映射已保存' : '已取消校区映射')
  } catch (e) {
    notify(e.message)
    await loadDepartments()
  } finally {
    deptSavingId.value = null
  }
}

const loadInheritStaff = async () => {
  try {
    const data = await api.staff()
    inheritStaff.value = data?.items || []
  } catch (e) {
    inheritStaff.value = []
  }
}

const loadInheritBatches = async () => {
  inheritBatchesLoading.value = true
  try {
    inheritBatches.value = (await api.wecomInheritBatches()) || []
  } catch (e) {
    notify(e.message)
  } finally {
    inheritBatchesLoading.value = false
  }
}

const onHandoverChange = () => {
  inheritPreview.value = null
  const handover = inheritStaff.value.find((s) => s.id === inheritForm.handoverStaffId)
  const takeover = inheritStaff.value.find((s) => s.id === inheritForm.takeoverStaffId)
  if (handover && takeover && handover.wecomUserId && handover.wecomUserId === takeover.wecomUserId) {
    inheritForm.takeoverStaffId = ''
  }
}

const loadInheritPreview = async () => {
  if (!inheritForm.handoverStaffId) {
    notify('请先选择原员工')
    return
  }
  inheritPreviewLoading.value = true
  try {
    inheritPreview.value = (await api.wecomInheritPreview({
      handoverStaffId: Number(inheritForm.handoverStaffId),
      inheritType: inheritForm.inheritType
    })) || null
  } catch (e) {
    inheritPreview.value = null
    notify(e.message)
  } finally {
    inheritPreviewLoading.value = false
  }
}

const createInherit = async () => {
  if (!inheritForm.handoverStaffId || !inheritForm.takeoverStaffId) {
    notify('请选择原员工和接替员工')
    return
  }
  inheritCreating.value = true
  try {
    const result = await api.createWecomInherit({
      handoverStaffId: Number(inheritForm.handoverStaffId),
      takeoverStaffId: Number(inheritForm.takeoverStaffId),
      inheritType: inheritForm.inheritType
    })
    notify(result?.message || '已发起企微继承')
    inheritPreview.value = null
    inheritDetail.value = result || null
    await loadInheritBatches()
    emit('synced')
  } catch (e) {
    notify(e.message)
  } finally {
    inheritCreating.value = false
  }
}

const viewInheritBatch = async (batch) => {
  try {
    inheritDetail.value = await api.wecomInheritBatchDetail(batch.id)
  } catch (e) {
    notify(e.message)
  }
}

const syncInheritBatch = async (batch) => {
  inheritSyncingId.value = batch.id
  try {
    const result = await api.syncWecomInheritBatch(batch.id)
    inheritDetail.value = result || null
    notify('继承结果已同步')
    await loadInheritBatches()
    emit('synced')
  } catch (e) {
    notify(e.message)
  } finally {
    inheritSyncingId.value = null
  }
}

const orgDeptActionLabel = (action) => ({
  CREATE: '自动创建',
  UPDATE: '更新',
  SAME: '已一致',
  NEED_MAP: '待人工映射'
}[action] || action || '-')

const orgStaffActionLabel = (action) => ({
  CREATE: '自动创建账号',
  PENDING: '待人工创建',
  BIND: '绑定企微账号',
  UPDATE: '更新部门/校区',
  SAME: '已一致',
  CONFLICT: '冲突待确认',
  LEAVE: '离职停用',
  KEEP: '保留原账号'
}[action] || action || '-')

const orgActionTag = (action) => ({
  CREATE: 'tag-jade',
  BIND: 'tag-jade',
  UPDATE: 'tag-jade',
  SAME: 'tag-plain',
  KEEP: 'tag-plain',
  PENDING: 'tag-amber',
  NEED_MAP: 'tag-amber',
  CONFLICT: 'tag-amber',
  LEAVE: 'tag-cinnabar'
}[action] || 'tag-plain')

const orgSyncTypeLabel = (type) => ({
  MANUAL: '手动同步',
  SCHEDULED: '定时同步',
  CALLBACK: '通讯录回调'
}[type] || type || '手动同步')

const loadOrgConfig = async () => {
  orgConfigLoading.value = true
  try {
    const data = (await api.wecomOrgSyncConfig()) || {}
    orgConfig.value = data
    orgConfigForm.autoCreateDepartment = data.autoCreateDepartment !== false
    orgConfigForm.autoCreateStaff = data.autoCreateStaff === true
    orgConfigForm.defaultRole = data.defaultRole || 'SALES'
    orgConfigForm.defaultStatus = data.defaultStatus || 'ACTIVE'
    orgConfigForm.defaultCampusId = data.defaultCampusId ?? null
    orgConfigForm.autoAssignCampus = data.autoAssignCampus !== false
    orgConfigForm.autoDisableOnLeave = data.autoDisableOnLeave !== false
    orgConfigForm.autoSyncPosition = data.autoSyncPosition === true
  } catch (e) {
    notify(e.message || '读取同步策略失败')
  } finally {
    orgConfigLoading.value = false
  }
}

const loadOrgLogs = async () => {
  orgLogsLoading.value = true
  try {
    orgLogs.value = (await api.wecomOrgSyncLogs()) || []
  } catch (e) {
    orgLogs.value = []
  } finally {
    orgLogsLoading.value = false
  }
}

const saveOrgConfig = async () => {
  orgConfigSaving.value = true
  try {
    const data = (await api.saveWecomOrgSyncConfig({ ...orgConfigForm })) || {}
    orgConfig.value = data
    orgConfigForm.autoCreateDepartment = data.autoCreateDepartment !== false
    orgConfigForm.autoCreateStaff = data.autoCreateStaff === true
    orgConfigForm.defaultRole = data.defaultRole || 'SALES'
    orgConfigForm.defaultStatus = data.defaultStatus || 'ACTIVE'
    orgConfigForm.defaultCampusId = data.defaultCampusId ?? null
    orgConfigForm.autoAssignCampus = data.autoAssignCampus !== false
    orgConfigForm.autoDisableOnLeave = data.autoDisableOnLeave !== false
    orgConfigForm.autoSyncPosition = data.autoSyncPosition === true
    orgPreview.value = null
    notify('同步策略已保存，请重新做差异预览')
  } catch (e) {
    notify(e.message)
  } finally {
    orgConfigSaving.value = false
  }
}

const loadOrgPreview = async () => {
  orgPreviewLoading.value = true
  orgApplyResult.value = null
  try {
    orgPreview.value = (await api.wecomOrgSyncPreview()) || null
  } catch (e) {
    orgPreview.value = null
    notify(e.message)
  } finally {
    orgPreviewLoading.value = false
  }
}

const applyOrgSync = async () => {
  if (!orgPreview.value) {
    notify('请先做差异预览')
    return
  }
  const summary = orgPreview.value.summary || {}
  const tip = `确认应用同步？将新增部门 ${summary.deptCreateCount || 0} 个、更新部门 ${summary.deptUpdateCount || 0} 个、`
    + `新增员工 ${summary.staffCreateCount || 0} 人、绑定/更新员工 ${summary.staffBindUpdateCount || 0} 人、`
    + `离职停用 ${summary.staffLeaveCount || 0} 人。`
  if (!window.confirm(tip)) return
  orgApplying.value = true
  try {
    const data = (await api.wecomOrgSyncApply({ syncType: 'MANUAL' })) || {}
    orgApplyResult.value = data.applied || null
    orgPreview.value = data
    notify(data.applied?.message || '组织同步完成')
    emit('synced')
    await Promise.all([loadOrgConfig(), loadOrgLogs()])
  } catch (e) {
    notify(e.message)
  } finally {
    orgApplying.value = false
  }
}

const gotoInherit = (item) => {
  activeTab.value = 'inherit'
  inheritForm.handoverStaffId = item.staffId
  inheritForm.takeoverStaffId = ''
  inheritForm.inheritType = 'RESIGNED'
  inheritPreview.value = null
  if (!inheritStaff.value.length) loadInheritStaff()
  loadInheritBatches()
}

const openTab = (tab) => {
  if (tab === 'departments') {
    if (!campuses.value.length) loadCampuses()
    loadDepartments()
  } else if (tab === 'auto') {
    if (!campuses.value.length) loadCampuses()
    loadOrgConfig()
    loadOrgLogs()
  } else if (tab === 'inherit') {
    if (!inheritStaff.value.length) loadInheritStaff()
    loadInheritBatches()
  } else {
    loadPreview()
  }
}

const switchTab = (tab) => {
  activeTab.value = tab
  openTab(tab)
}

watch(() => props.open, (open) => {
  if (open) {
    const allowed = ['members', 'departments', 'auto', 'inherit']
    activeTab.value = allowed.includes(props.initialTab) ? props.initialTab : 'members'
    campusApplyResult.value = null
    inheritPreview.value = null
    inheritDetail.value = null
    orgPreview.value = null
    orgApplyResult.value = null
    openTab(activeTab.value)
  }
})

const apply = async () => {
  if (preview.value?.configSource?.mismatch) {
    const ok = window.confirm('当前员工同步与客户联系使用的 CorpID 不一致，绑定后的成员可能无法用于客户联系、渠道活码或群发。是否仍继续保存？')
    if (!ok) return
  }
  syncing.value = true
  try {
    const overrides = []
    items.value.forEach((item) => {
      const chosen = picks[item.staffId]
      if (chosen === '__CLEAR__') {
        overrides.push({ staffId: item.staffId, wecomUserId: '' })
      } else if (chosen) {
        overrides.push({ staffId: item.staffId, wecomUserId: chosen })
      }
    })
    const result = await api.syncWecomMembers({ overrides })
    notify(result?.message || '同步完成')
    emit('synced')
    await loadPreview()
  } catch (e) {
    notify(e.message)
  } finally {
    syncing.value = false
  }
}

</script>

<style scoped>
.org-tabs { flex-wrap: wrap; }
.config-source-line { line-height: 1.7; }
.mismatch-line {
  margin-top: 6px;
  padding: 7px 9px;
  border-radius: 8px;
  background: #fff5f3;
  border: 1px solid #f2d4cf;
  color: var(--cinnabar);
  font-size: 12.5px;
  line-height: 1.6;
}
.summary-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}
.match-tip {
  color: var(--jade);
  margin-top: 2px;
}
.sync-table-wrap {
  max-height: 52vh;
  overflow: auto;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--card);
}
.sync-table {
  min-width: 720px;
}
.dept-table {
  min-width: 620px;
}
.sync-table thead th {
  position: sticky;
  top: 0;
  z-index: 2;
  background: var(--card);
}
.sync-table tbody tr {
  cursor: default;
}
.sync-table td {
  vertical-align: top;
}
.sync-table .select {
  min-width: 200px;
  padding: 7px 9px;
  font-size: 12.5px;
}
.dept-name {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.dept-name b {
  font-size: 13px;
  color: var(--ink);
}
.dept-branch {
  color: var(--ink-3);
  font-size: 11px;
}
.dept-table .select {
  min-width: 190px;
}
.campus-apply-result {
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #FBFAF5;
  max-height: 180px;
  overflow: auto;
}
.inherit-preview {
  padding: 12px;
  border: 1px solid var(--line);
  border-radius: 12px;
  background: #FBFCFA;
}
.inherit-groups {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  margin-top: 8px;
}
.inherit-batch-card {
  margin-top: 8px;
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--card);
}
.inherit-items {
  margin-top: 8px;
  max-height: 280px;
  overflow: auto;
  border: 1px solid var(--line);
  border-radius: 8px;
}
.org-config-card {
  padding: 12px;
  border: 1px solid var(--line);
  border-radius: 12px;
  background: #FBFCFA;
}
.org-switch-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin-top: 10px;
}
.org-switch-grid .switch-row {
  min-height: 0;
  padding: 10px 12px;
  align-items: flex-start;
}
.org-switch-grid .switch-row input {
  margin-top: 2px;
}
.org-result-card {
  padding: 10px 12px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: #FBFAF5;
}
.org-block {
  margin-top: 8px;
}
.org-log-row {
  padding: 8px 10px;
  border: 1px solid var(--line);
  border-radius: 10px;
  background: var(--card);
  margin-top: 6px;
}
@media (max-width: 720px) {
  .org-switch-grid {
    grid-template-columns: 1fr;
  }
}
</style>
