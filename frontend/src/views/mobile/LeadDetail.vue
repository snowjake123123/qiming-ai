<template>
  <div class="m-page detail-page">
    <div v-if="loading && !lead.id" class="empty">加载线索中…</div>
    <div v-else-if="!lead.id" class="empty">
      <b>线索不存在或已删除</b>
      <button class="btn btn-sm" style="margin-top: 10px" @click="back">返回线索列表</button>
    </div>

    <template v-else>
      <!-- 顶部：返回、孩子名、阶段、意向分（含近 7 天变化）、负责人 -->
      <div class="m-card head-card">
        <div class="row">
          <button class="back-btn" aria-label="返回线索列表" @click="back"><Icon name="arrow" :size="16" /></button>
          <div class="head-main">
            <b class="head-name">
              {{ lead.childName }}
              <span class="tag" :class="stageClass(lead.stage)">{{ stageName(lead.stage) }}</span>
              <span v-if="lead.inPool" class="tag tag-amber">公海</span>
              <!-- 等级与画像状态都取线索本身：画像为空时不显示「画像完整」，等级不读画像里的旧值 -->
              <span class="tag tag-plain">{{ levelText }}</span>
              <span v-if="profileComplete" class="tag tag-jade">画像完整</span>
              <span v-else-if="hasProfile" class="tag tag-amber">画像待补全</span>
            </b>
            <div class="head-sub">
              <span class="small muted head-meta">
                {{ lead.parentName || '未填家长称呼' }} · 负责人 {{ lead.ownerName || '公海未分配' }}
              </span>
              <!-- 更多菜单：释放到公海等低频动作收进菜单，避免首屏堆按钮 -->
              <div v-if="canRelease" class="more-wrap">
                <button class="btn btn-sm more-btn" :aria-expanded="moreOpen ? 'true' : 'false'" aria-haspopup="menu"
                        @click="moreOpen = !moreOpen">更多</button>
                <div v-if="moreOpen" class="more-backdrop" @click="moreOpen = false"></div>
                <div v-if="moreOpen" class="more-menu" role="menu">
                  <button type="button" role="menuitem" class="more-item" @click="openRelease">释放到公海</button>
                </div>
              </div>
            </div>
          </div>
          <div class="score">
            <b>{{ score }}</b>
            <span class="delta" :class="deltaClass">{{ deltaText }}</span>
          </div>
        </div>
      </div>

      <!-- 联系卡：压缩成两行信息 + 一行操作，把成交曲线提到首屏 -->
      <h2 class="m-sec">联系卡</h2>
      <div class="m-card contact-card">
        <div class="kv-line">
          <span>家长 / 电话</span>
          <b>
            {{ lead.parentName || '待补' }}
            <i v-if="lead.phone" class="mono phone">{{ lead.phone }}</i>
            <i v-else class="muted">未留电话</i>
          </b>
        </div>
        <div class="kv-line">
          <span>来源 / 标签</span>
          <b>{{ sourceName(lead.source) }} · {{ tags.length ? tags.join('、') : '未打标签' }}</b>
        </div>
        <div v-if="lead.phoneHistory && lead.phoneHistory.length" class="small muted" style="margin-top: 6px; line-height: 1.7">
          历史号码：
          <template v-for="(h, idx) in lead.phoneHistory" :key="idx">
            <a :href="'tel:' + h.phone" class="mono" style="color: var(--pine); text-decoration: underline">{{ h.phone }}</a>
            <span>（{{ h.changedAt || '时间未知' }} 更换为 {{ h.newPhone || '—' }}）</span>
            <span v-if="idx < lead.phoneHistory.length - 1">、</span>
          </template>
        </div>
        <div class="contact-actions">
          <button class="btn btn-sm tap-btn" :disabled="!lead.phone" @click="copyPhone">复制电话</button>
          <a v-if="lead.phone" :href="'tel:' + lead.phone" class="btn btn-pine btn-sm tap-btn"><Icon name="phone" :size="14" /> 拨号</a>
          <button v-else class="btn btn-sm tap-btn" disabled>无电话，无法拨号</button>
          <button class="btn btn-sm tap-btn" @click="openEditInfo">编辑资料</button>
        </div>
      </div>

      <!-- 成交曲线：阶段进度 + 近 30 天意向分折线（放在联系卡之后，保证首屏可见） -->
      <h2 class="m-sec">成交曲线</h2>
      <div class="m-card">
        <div class="stage-steps" :class="{ lost: stageIndex < 0 }">
          <div v-for="(s, i) in stageSteps" :key="s.key" class="step" :class="{ done: stageIndex >= i, now: stageIndex === i }">
            <i></i><span>{{ s.label }}</span>
          </div>
        </div>
        <div v-if="stageIndex < 0" class="small muted" style="margin-top: 8px">当前状态：流失，进度已停止</div>
        <!-- 已约试听之后需要有人推进到「已到店」：家长到店时点一下，阶段和曲线都会跟着更新 -->
        <div v-if="canMarkArrived" class="arrive-row">
          <span class="small muted">家长到店后点右侧，线索推进到「已到店」</span>
          <button class="btn btn-sm btn-pine tap-btn" :disabled="stageSaving" @click="markArrived">
            {{ stageSaving ? '更新中…' : '标记到店' }}
          </button>
        </div>

        <svg v-if="curveDots.length > 1" class="curve" viewBox="0 0 100 40" preserveAspectRatio="none"
             role="img" :aria-label="'近 30 天意向分折线，当前 ' + score + ' 分'">
          <polyline :points="curvePoints" fill="none" stroke="var(--cinnabar)" stroke-width="1.4" />
          <circle v-for="(p, i) in curveDots" :key="i" :cx="p.x" :cy="p.y" r="1.2" fill="#fff" stroke="var(--cinnabar)" stroke-width="0.8" />
        </svg>
        <div v-else class="small muted curve-empty">
          {{ curve30.length ? '近 30 天只有 1 个记录点，还画不出趋势' : '近 30 天还没有意向分变化' }}
        </div>
        <div v-if="curve30.length" class="curve-axis small muted">
          <span>{{ shortDate(curve30[0].createdAt) }}</span>
          <span>{{ curve30.length }} 个记录点</span>
          <span>{{ shortDate(curve30[curve30.length - 1].createdAt) }}</span>
        </div>

        <div class="kv-line" style="margin-top: 12px"><span>最近变化</span><b>{{ lastChangeText }}</b></div>
        <div class="kv-line">
          <span>下次跟进</span>
          <b :class="{ overdue: overdue }">{{ followTip }}</b>
        </div>
        <div v-if="lead.remark" class="small muted" style="margin-top: 8px">备注：{{ lead.remark }}</div>
      </div>

      <!-- 客户画像 -->
      <h2 class="m-sec">客户画像</h2>
      <div class="m-card">
        <template v-if="hasProfile">
          <div class="profile-grid">
            <div v-for="f in profileFields" :key="f.key">
              <span>{{ f.label }}</span>
              <b :class="{ muted: !f.value }">{{ f.value || '待补' }}</b>
            </div>
          </div>
          <button class="btn btn-sm tap-btn" style="margin-top: 10px" @click="openProfile">补录画像</button>
        </template>
        <div v-else class="empty-inline">
          <span class="muted">待补画像</span>
          <button class="btn btn-sm tap-btn" @click="openProfile">补录画像</button>
        </div>
      </div>

      <!-- AI 家长画像：与 PC 线索详情同一套六维雷达，数据都来自 /leads/{id}/profile/ai -->
      <h2 class="m-sec">AI 家长画像</h2>
      <div class="m-card">
        <div class="row">
          <b class="small">六维雷达</b>
          <span v-if="aiProfile" class="tag" :class="aiProfile.source === 'MODEL' ? 'tag-jade' : 'tag-plain'">
            {{ aiProfile.source === 'MODEL' ? '模型生成' : '规则生成' }}
          </span>
          <span class="spacer"></span>
          <button class="btn btn-sm btn-pine tap-btn" :disabled="aiLoading" @click="generateProfile">
            {{ aiLoading ? '生成中…' : (aiProfile ? '重新生成' : 'AI 生成画像') }}
          </button>
        </div>

        <div v-if="aiLoading" class="small muted" style="margin-top: 8px">AI 正在分析家长的沟通风格与决策习惯…</div>
        <template v-else-if="aiProfile">
          <svg class="radar" viewBox="0 0 300 260" role="img" aria-label="家长画像六维雷达">
            <polygon v-for="(ring, i) in radarRings" :key="'r' + i" :points="ring" class="radar-ring" />
            <line v-for="(axis, i) in radarAxes" :key="'a' + i" :x1="radarCenter.x" :y1="radarCenter.y"
                  :x2="axis[0]" :y2="axis[1]" class="radar-axis" />
            <polygon :points="radarData" class="radar-data" />
            <circle v-for="(p, i) in radarPoints" :key="'p' + i" :cx="p[0]" :cy="p[1]" r="3" class="radar-dot" />
            <text v-for="(label, i) in radarLabels" :key="'l' + i" :x="label.x" :y="label.y"
                  :text-anchor="label.anchor" class="radar-label">{{ label.name }}</text>
            <text v-for="(label, i) in radarLabels" :key="'s' + i" :x="label.x" :y="label.scoreY"
                  :text-anchor="label.anchor" class="radar-score">{{ label.score }}</text>
          </svg>
          <div class="radar-avg">
            <b class="mono">{{ aiProfile.average }}</b><span class="small muted">综合画像分</span>
          </div>
          <div v-if="aiProfile.tags?.length" class="evidence">
            <span v-for="t in aiProfile.tags" :key="t">{{ t }}</span>
          </div>
          <p class="small" style="margin-top: 8px">{{ aiProfile.summary }}</p>
          <div v-if="aiProfile.pushCourses?.length" class="kv-line">
            <span>推课建议</span><b>{{ aiProfile.pushCourses.join(' / ') }}</b>
          </div>
          <div v-if="aiProfile.talkTips?.length" class="kv-line">
            <span>沟通提醒</span><b>{{ aiProfile.talkTips.join(' / ') }}</b>
          </div>
        </template>
        <div v-else class="small muted" style="margin-top: 8px">
          还没有 AI 画像，点「AI 生成画像」会结合通话、阶段与画像字段生成六维雷达
        </div>
      </div>

      <!-- 试听记录：按线索维度拉试听，时间倒序 -->
      <h2 class="m-sec">试听记录<span class="small muted" style="margin-left: 6px">{{ trials.length }} 次</span></h2>
      <div class="m-list">
        <div v-for="t in trials" :key="t.id" class="m-card trial-item">
          <div class="row">
            <span class="tag" :class="trialTone(t.status)">{{ trialStatusName(t.status) }}</span>
            <span class="spacer"></span>
            <span class="small muted">{{ trialWhen(t) }}</span>
          </div>
          <div class="small muted" style="margin-top: 4px">
            老师 {{ t.teacherName || '待定' }} · {{ t.courseName || '未选课程' }}
          </div>
          <p class="small trial-feedback">{{ trialFeedback(t) }}</p>
        </div>
        <div v-if="!trials.length" class="empty">还没有试听</div>
      </div>

      <!-- 沟通记录 -->
      <h2 class="m-sec">沟通记录<span class="small muted" style="margin-left: 6px">{{ calls.length }} 条</span></h2>
      <div class="m-list">
        <div v-for="call in visibleCalls" :key="call.id" class="m-card call-item">
          <div class="row">
            <span class="tag tag-plain">{{ resultName(call.result) }}</span>
            <span class="spacer"></span>
            <span class="small muted">{{ formatTime(call.callAt) }}</span>
          </div>
          <p class="small" style="margin-top: 6px">{{ call.remarkRaw || '未填写备注' }}</p>
          <p v-if="call.aiNextAction" class="small ai-next">AI 建议：{{ call.aiNextAction }}</p>
        </div>
        <div v-if="!calls.length" class="empty">还没有沟通记录，先打电话或加微信</div>
      </div>
      <button v-if="calls.length > 3" class="btn btn-block btn-link" style="margin-top: 8px" @click="showAllCalls = !showAllCalls">
        {{ showAllCalls ? '收起沟通记录' : '展开全部 ' + calls.length + ' 条' }}
      </button>

      <div style="height: 8px"></div>
    </template>

    <!-- 吸底操作 -->
    <div v-if="lead.id" class="action-bar">
      <button v-if="lead.inPool" class="btn btn-pine" :disabled="claiming" @click="claim">
        {{ claiming ? '认领中…' : '认领' }}
      </button>
      <button v-else class="btn" @click="openFollow">记跟进</button>
      <button class="btn" @click="openTrial">约试听</button>
      <button v-if="showConvert" class="btn btn-primary" @click="convertOpen = true">报名转化</button>
    </div>

    <!-- 记跟进：沿用原跟进抽屉的 AI 话术 + 通话小结流程 -->
    <Teleport to="body">
      <div v-if="followOpen" class="sheet-mask" @click.self="followOpen = false">
        <div class="sheet" role="dialog" aria-modal="true" aria-labelledby="detail-follow-title">
          <div class="sheet-grip"></div>
          <div class="row">
            <b id="detail-follow-title" class="sheet-title">
              {{ lead.childName }}
              <span class="tag" :class="stageClass(lead.stage)">{{ stageName(lead.stage) }}</span>
              <span class="tag tag-plain">意向 {{ score }} 分</span>
            </b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" aria-label="关闭跟进面板" @click="followOpen = false"><Icon name="close" :size="15" /></button>
          </div>

          <div class="row" style="margin: 10px 0 8px">
            <b class="small">AI 首响话术</b>
            <span class="spacer"></span>
            <button class="btn btn-sm" @click="opening('warm')">亲切</button>
            <button class="btn btn-sm" @click="opening('pro')">专业</button>
          </div>
          <AiBlock :text="script" :evidences="evidences" :source="source" :loading="openingLoading" />

          <div class="m-sec">通话小结</div>
          <div class="result-grid">
            <button v-for="r in callResults" :key="r.value" class="result-btn" :class="{ on: callForm.result === r.value }"
                    @click="callForm.result = r.value">{{ r.label }}</button>
          </div>
          <div class="row" style="margin-top: 10px">
            <button v-for="f in followOptions" :key="f.label" class="btn btn-sm"
                    :class="{ 'btn-pine': callForm.followLabel === f.label }" @click="pickFollow(f)">{{ f.label }}</button>
          </div>
          <textarea v-model="callForm.remark" class="textarea" style="margin-top: 10px"
                    placeholder="备注（选填）：记录家长关注点、顾虑或约定事项"></textarea>
          <button class="btn btn-primary btn-block" style="margin-top: 10px" :disabled="!callForm.result || callSaving" @click="submitCall">
            {{ callSaving ? '保存中…' : '保存小结' }}
          </button>
          <div v-if="!callForm.result" class="disabled-reason">请先选择通话结果</div>
        </div>
      </div>
    </Teleport>

    <!-- 约试听 -->
    <Teleport to="body">
      <div v-if="trialOpen" class="sheet-mask" @click.self="trialOpen = false">
        <div class="sheet" role="dialog" aria-modal="true" aria-labelledby="trial-sheet-title">
          <div class="sheet-grip"></div>
          <div class="row">
            <b id="trial-sheet-title" style="font-size: 16px">预约试听</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" aria-label="关闭约试听" @click="trialOpen = false"><Icon name="close" :size="15" /></button>
          </div>
          <div class="field" style="margin-top: 12px">
            <label>学员 / 孩子</label>
            <input v-model="trialForm.childName" class="input" maxlength="20" placeholder="孩子姓名" />
          </div>
          <div class="field" style="margin-top: 10px">
            <label>家长电话</label>
            <input v-model="trialForm.phone" class="input" type="tel" maxlength="11" inputmode="numeric" placeholder="手机号" />
          </div>
          <div class="field" style="margin-top: 10px">
            <label>试听课程（可不选）</label>
            <select v-model="trialForm.courseId" class="select">
              <option :value="null">不指定课程</option>
              <option v-for="c in courses" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>试听日期</label>
            <input v-model="trialForm.trialDate" class="input" type="date" />
          </div>
          <div class="row" style="margin-top: 10px">
            <div class="field" style="flex: 1">
              <label>开始时间</label>
              <input v-model="trialForm.startTime" class="input" type="time" />
            </div>
            <div class="field" style="flex: 1">
              <label>结束时间</label>
              <input v-model="trialForm.endTime" class="input" type="time" />
            </div>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>备注（选填）</label>
            <textarea v-model="trialForm.remark" class="textarea" placeholder="例如：家长希望周末上午，孩子 5 岁"></textarea>
          </div>
          <button class="btn btn-primary btn-block" style="margin-top: 12px"
                  :disabled="trialSaving || !trialForm.childName.trim() || !trialForm.trialDate" @click="submitTrial">
            {{ trialSaving ? '保存中…' : '保存预约' }}
          </button>
          <div v-if="!trialForm.childName.trim()" class="disabled-reason">请先填写孩子姓名</div>
          <div v-else-if="!trialForm.trialDate" class="disabled-reason">请选择试听日期</div>
        </div>
      </div>
    </Teleport>

    <!-- 报名转化 -->
    <Teleport to="body">
      <div v-if="convertOpen" class="sheet-mask" @click.self="convertOpen = false">
        <div class="sheet" role="dialog" aria-modal="true" aria-labelledby="convert-sheet-title">
          <div class="sheet-grip"></div>
          <div class="row">
            <b id="convert-sheet-title" style="font-size: 16px">报名转化</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" aria-label="关闭报名转化" @click="convertOpen = false"><Icon name="close" :size="15" /></button>
          </div>
          <div class="small muted" style="margin-top: 4px">
            为「{{ lead.childName }}」建档并生成报名收费单，实收为 0 时先挂待收款
          </div>
          <div class="row" style="margin-top: 12px">
            <div class="field" style="flex: 1">
              <label>报名课时</label>
              <input v-model.number="convertForm.totalLessons" class="input" type="number" min="0" />
            </div>
            <div class="field" style="flex: 1">
              <label>应收金额</label>
              <input v-model.number="convertForm.amount" class="input" type="number" min="0" />
            </div>
          </div>
          <div class="row" style="margin-top: 10px">
            <div class="field" style="flex: 1">
              <label>本次实收</label>
              <input v-model.number="convertForm.paid" class="input" type="number" min="0" />
            </div>
            <div class="field" style="flex: 1">
              <label>支付方式</label>
              <select v-model="convertForm.payMethod" class="select">
                <option value="WECHAT">微信</option>
                <option value="ALIPAY">支付宝</option>
                <option value="CASH">现金</option>
                <option value="BANK">银行转账</option>
              </select>
            </div>
          </div>
          <button class="btn btn-primary btn-block" style="margin-top: 12px" :disabled="converting" @click="submitConvert">
            {{ converting ? '转换中…' : '确认报名转化' }}
          </button>
        </div>
      </div>
    </Teleport>

    <!-- 释放到公海：二次确认，原因必填 -->
    <Teleport to="body">
      <div v-if="releaseOpen" class="sheet-mask" @click.self="releaseOpen = false">
        <div class="sheet" role="dialog" aria-modal="true" aria-labelledby="detail-release-title">
          <div class="sheet-grip"></div>
          <div class="row">
            <b id="detail-release-title" style="font-size: 16px">释放到公海</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" aria-label="关闭释放确认" @click="releaseOpen = false"><Icon name="close" :size="15" /></button>
          </div>
          <div class="small muted" style="margin-top: 4px">
            「{{ lead.childName }}」回到公海后，其他顾问可以认领
          </div>
          <div class="m-sec" style="margin-top: 14px">释放原因（必填）</div>
          <div class="row" style="flex-wrap: wrap; gap: 6px; margin-top: 8px">
            <button v-for="r in releaseReasons" :key="r" class="btn btn-sm"
                    :class="{ 'btn-pine': releaseReason === r }"
                    @click="releaseReason = releaseReason === r ? '' : r">{{ r }}</button>
          </div>
          <textarea v-model="releaseNote" class="textarea" style="margin-top: 10px"
                    placeholder="补充说明，例如：家长最近忙，约好下个月再联系"></textarea>
          <div class="small muted" style="margin-top: 8px">释放后你在冷却期内不能再认领这条线索</div>
          <div class="row" style="margin-top: 12px">
            <button class="btn" style="flex: 1" :disabled="releasing" @click="releaseOpen = false">取消</button>
            <button class="btn btn-primary" style="flex: 1" :disabled="releasing || !releaseReasonText" @click="confirmRelease">
              {{ releasing ? '释放中…' : '确认释放' }}
            </button>
          </div>
          <div v-if="!releaseReasonText" class="disabled-reason">请先填写释放原因</div>
        </div>
      </div>
    </Teleport>

    <!-- 补录画像 -->
    <Teleport to="body">
      <div v-if="profileOpen" class="sheet-mask" @click.self="profileOpen = false">
        <div class="sheet" role="dialog" aria-modal="true" aria-labelledby="profile-sheet-title">
          <div class="sheet-grip"></div>
          <div class="row">
            <b id="profile-sheet-title" style="font-size: 16px">补录客户画像</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" aria-label="关闭画像补录" @click="profileOpen = false"><Icon name="close" :size="15" /></button>
          </div>
          <div class="row" style="margin-top: 12px">
            <div class="field" style="flex: 1">
              <label>年龄</label>
              <input v-model="profileForm.age" class="input" placeholder="如 5 岁" />
            </div>
            <div class="field" style="flex: 1">
              <label>年级</label>
              <input v-model="profileForm.grade" class="input" placeholder="如 中班" />
            </div>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>意向课程</label>
            <input v-model="profileForm.course" class="input" placeholder="如 少儿英语" />
          </div>
          <div class="field" style="margin-top: 10px">
            <label>家庭位置</label>
            <input v-model="profileForm.location" class="input" placeholder="如 城东片区" />
          </div>
          <div class="field" style="margin-top: 10px">
            <label>标签（用逗号分隔）</label>
            <input v-model="profileForm.tags" class="input" placeholder="如 重视口语,接送方便" />
          </div>
          <button class="btn btn-primary btn-block" style="margin-top: 12px" :disabled="profileSaving" @click="saveProfile">
            {{ profileSaving ? '保存中…' : '保存画像' }}
          </button>
        </div>
      </div>
    </Teleport>

    <!-- 编辑线索基本资料 -->
    <Teleport to="body">
      <div v-if="editInfoOpen" class="sheet-mask" @click.self="editInfoOpen = false">
        <div class="sheet" role="dialog" aria-modal="true" aria-labelledby="detail-edit-title">
          <div class="sheet-grip"></div>
          <div class="row">
            <b id="detail-edit-title" style="font-size: 16px">编辑线索资料</b>
            <span class="spacer"></span>
            <button class="btn btn-sm btn-ghost" aria-label="关闭编辑资料" @click="editInfoOpen = false"><Icon name="close" :size="15" /></button>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>孩子姓名<span class="req-mark" aria-hidden="true">*</span></label>
            <input v-model="editInfoForm.childName" class="input" :class="{ 'input-error': editInfoErrors.childName }"
                   maxlength="32" placeholder="如果果" @input="editInfoErrors.childName = ''" />
            <div v-if="editInfoErrors.childName" class="field-error" role="alert">{{ editInfoErrors.childName }}</div>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>家长称呼</label>
            <input v-model="editInfoForm.parentName" class="input" maxlength="32" placeholder="如果果妈妈" />
          </div>
          <div class="field" style="margin-top: 10px">
            <label>手机号</label>
            <input v-model="editInfoForm.phone" class="input" :class="{ 'input-error': editInfoErrors.phone }"
                   maxlength="11" inputmode="numeric" placeholder="11 位手机号，可留空" @input="editInfoErrors.phone = ''" />
            <div v-if="editInfoErrors.phone" class="field-error" role="alert">{{ editInfoErrors.phone }}</div>
            <div class="small muted">同一机构内不能与其他线索手机号重复。</div>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>备注</label>
            <textarea v-model="editInfoForm.remark" class="textarea" rows="2" placeholder="跟进备注、报名意向等"></textarea>
          </div>
          <div v-if="lead.studentId" class="small muted" style="margin-top: 8px">该线索已转学员，这里的修改只更新线索资料，不会改动学员档案。</div>
          <button class="btn btn-primary btn-block" style="margin-top: 12px" :disabled="editInfoSaving" @click="saveEditInfo">
            {{ editInfoSaving ? '保存中…' : '保存资料' }}
          </button>
        </div>
      </div>
    </Teleport>

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../../api'
import { useAuthStore } from '../../stores/auth'
import Icon from '../../components/Icon.vue'
import AiBlock from '../../components/AiBlock.vue'
import Toast from '../../components/Toast.vue'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()

const lead = ref({})
const curve = ref([])
const trials = ref([])
const loading = ref(true)
const toast = ref('')
const claiming = ref(false)
const showAllCalls = ref(false)

// 更多菜单 / 释放到公海
const moreOpen = ref(false)
const releaseOpen = ref(false)
const releasing = ref(false)
const releaseReason = ref('')
const releaseNote = ref('')
const releaseReasons = ['跟进不动', '家长暂无意向', '时间冲突', '负责顾问变更']

// 记跟进抽屉
const followOpen = ref(false)
const script = ref('')
const evidences = ref([])
const source = ref('')
const openingLoading = ref(false)
const callSaving = ref(false)
const callForm = reactive({ result: '', followLabel: '', nextFollow: '', remark: '' })

// 约试听
const trialOpen = ref(false)
const trialSaving = ref(false)
const courses = ref([])
const trialForm = reactive({ childName: '', phone: '', courseId: null, trialDate: '', startTime: '18:00', endTime: '19:00', remark: '' })

// 报名转化
const convertOpen = ref(false)
const converting = ref(false)
const convertForm = reactive({ totalLessons: 12, amount: 0, paid: 0, payMethod: 'WECHAT' })

// 补录画像
const profileOpen = ref(false)
const profileSaving = ref(false)
const profileForm = reactive({ age: '', grade: '', course: '', location: '', tags: '' })

// 编辑线索基本资料
const editInfoOpen = ref(false)
const editInfoSaving = ref(false)
const editInfoForm = reactive({ childName: '', parentName: '', phone: '', remark: '' })
const editInfoErrors = reactive({ childName: '', phone: '' })

// AI 家长画像
const aiProfile = ref(null)
const aiLoading = ref(false)
// 标记到店
const stageSaving = ref(false)

const callResults = [
  { value: 'connected_intent', label: '接通 · 有意向' },
  { value: 'connected_no_intent', label: '接通 · 暂无意向' },
  { value: 'no_answer', label: '未接通' },
  { value: 'wechat_added', label: '已加微信' }
]
const followOptions = [
  { label: '明天', days: 1 }, { label: '3 天后', days: 3 }, { label: '下周', days: 7 }, { label: '不跟了', days: null }
]
const stageSteps = [
  { key: 'NEW', label: '新线索' }, { key: 'CONTACTED', label: '已联系' },
  { key: 'BOOKED', label: '已约' }, { key: 'ARRIVED', label: '已到店' }, { key: 'SIGNED', label: '已报名' }
]

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 1800)
}

const todayStr = () => {
  const d = new Date()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return d.getFullYear() + '-' + m + '-' + day
}

// 时间统一按后端返回的 "2026-12-14T09:30:00" 截断展示，避免各浏览器时区解析差异
const formatTime = (v) => (v ? String(v).replace('T', ' ').slice(5, 16) : '')
const shortDate = (v) => (v ? String(v).slice(5, 10) : '')

const score = computed(() => Number(lead.value.intentScore || 0))
// 等级只认线索自身的 intentLevel，画像里可能残留旧等级，不能拿来展示
const levelText = computed(() => `人工等级 ${lead.value.intentLevel || '未评级'}`)
// 与列表抽屉一致：自己的线索或校长 / 平台管理员才能释放
const canRelease = computed(() => !!lead.value.id && !lead.value.inPool
  && (lead.value.ownerId === auth.user?.id || ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role)))
const releaseReasonText = computed(() => [releaseReason.value, releaseNote.value.trim()].filter(Boolean).join('：'))
const calls = computed(() => lead.value.calls || [])
const visibleCalls = computed(() => (showAllCalls.value ? calls.value : calls.value.slice(0, 3)))

const stageIndex = computed(() => {
  const map = { NEW: 0, CONTACTED: 1, BOOKED: 2, ARRIVED: 3, TRIAL: 3, SIGNED: 4 }
  const index = map[lead.value.stage]
  return index === undefined ? -1 : index
})
// 已报名隐藏报名转化；公海线索优先展示认领
const showConvert = computed(() => !lead.value.inPool && !lead.value.studentId
  && lead.value.stage !== 'SIGNED' && lead.value.stage !== 'LOST')
// 家长到店谁接待谁点，公海线索也允许推进；已到店及之后的阶段不再显示
const canMarkArrived = computed(() => ['NEW', 'CONTACTED', 'BOOKED'].includes(lead.value.stage))

const overdue = computed(() => {
  const date = lead.value.nextFollowDate
  return !!date && date < todayStr() && !['SIGNED', 'LOST'].includes(lead.value.stage)
})
const overdueDays = computed(() => {
  if (!overdue.value) return 0
  return Math.round((new Date(todayStr()) - new Date(lead.value.nextFollowDate)) / 86400000)
})
const followTip = computed(() => {
  if (!lead.value.nextFollowDate) return '还没排下次跟进'
  if (overdue.value) return `已逾期 ${overdueDays.value} 天，尽快联系`
  if (lead.value.nextFollowDate === todayStr()) return '今天该跟进'
  return `计划 ${lead.value.nextFollowDate} 跟进`
})

// 近 7 天变化：以 7 天窗口内第一个点之前的分数为基准，算到最新分
const delta7 = computed(() => {
  if (!curve.value.length) return null
  const windowStart = Date.now() - 7 * 86400000
  const index = curve.value.findIndex((p) => p.createdAt && new Date(p.createdAt).getTime() >= windowStart)
  if (index < 0) return null
  const base = index > 0 ? Number(curve.value[index - 1].score || 0) : Number(curve.value[index].score || 0)
  return Number(curve.value[curve.value.length - 1].score || 0) - base
})
const deltaText = computed(() => {
  if (delta7.value === null) return '近 7 天无变化'
  if (delta7.value === 0) return '近 7 天持平'
  return `近 7 天 ${delta7.value > 0 ? '+' : ''}${delta7.value}`
})
const deltaClass = computed(() => {
  if (!delta7.value) return 'flat'
  return delta7.value > 0 ? 'up' : 'down'
})

// 近 30 天曲线
const curve30 = computed(() => {
  const windowStart = Date.now() - 30 * 86400000
  return curve.value.filter((p) => p.createdAt && new Date(p.createdAt).getTime() >= windowStart)
})
// 固定 0-100 分刻度，和 PC 端的曲线口径一致
const curveDots = computed(() => {
  const list = curve30.value
  if (!list.length) return []
  return list.map((p, i) => ({
    x: (list.length === 1 ? 50 : (i * 100) / (list.length - 1)).toFixed(1),
    y: (38 - (Math.min(100, Number(p.score || 0)) / 100) * 34).toFixed(1)
  }))
})
const curvePoints = computed(() => curveDots.value.map((p) => `${p.x},${p.y}`).join(' '))

// 家长画像六维雷达：画法与 PC 线索详情、家长端成长雷达保持一致
const radarCenter = { x: 150, y: 126 }
const radarRadius = 66
const radarDims = computed(() => aiProfile.value?.dims || [])
const radarAngle = (index) => -Math.PI / 2 + (index * 2 * Math.PI) / Math.max(1, radarDims.value.length)
const radarPoint = (index, scale) => {
  const angle = radarAngle(index)
  return [radarCenter.x + radarRadius * scale * Math.cos(angle), radarCenter.y + radarRadius * scale * Math.sin(angle)]
}
const radarPolygon = (points) => points.map((p) => p.map((n) => n.toFixed(1)).join(',')).join(' ')
const radarRings = computed(() => [0.25, 0.5, 0.75, 1]
  .map((scale) => radarPolygon(radarDims.value.map((_, index) => radarPoint(index, scale)))))
const radarAxes = computed(() => radarDims.value.map((_, index) => radarPoint(index, 1)))
const radarPoints = computed(() => radarDims.value.map((dim, index) => radarPoint(index, Math.min(100, dim.score || 0) / 100)))
const radarData = computed(() => radarPolygon(radarPoints.value.length ? radarPoints.value : [radarPoint(0, 0)]))
const radarLabels = computed(() => radarDims.value.map((dim, index) => {
  const [x, y] = radarPoint(index, 1.42)
  let anchor = 'middle'
  if (x > radarCenter.x + 10) anchor = 'start'
  else if (x < radarCenter.x - 10) anchor = 'end'
  // y 必须是数字再计算，避免字符串拼接导致分数画到维度名称同一行
  const labelY = y + 4
  return {
    name: dim.label,
    score: dim.score,
    x: x.toFixed(1),
    y: labelY.toFixed(1),
    scoreY: (labelY + 16).toFixed(1),
    anchor
  }
}))
const lastChangeText = computed(() => {
  const log = curve.value[curve.value.length - 1]
  if (!log) return '暂无变化记录'
  let reason = String(log.reason || '意向分更新')
  // 历史评分记录里可能写着「画像完整」，但画像四项没填全时页面显示的是「待补画像」，
  // 展示时统一改口径，避免同一页出现两个互相矛盾的状态
  if (!profileComplete.value) reason = reason.replace(/画像完整/g, '含画像信息')
  return `${reason}${log.createdAt ? ' · ' + shortDate(log.createdAt) : ''}`
})

const text = (v) => {
  if (v === null || v === undefined) return ''
  if (Array.isArray(v)) return v.filter(Boolean).join('、')
  return String(v).trim()
}
const tags = computed(() => {
  const raw = lead.value.profile?.tags
  if (Array.isArray(raw)) return raw.filter(Boolean).map(String)
  const value = text(raw)
  return value ? value.split(/[,，、]/).map((t) => t.trim()).filter(Boolean) : []
})
const profileFields = computed(() => [
  { key: 'age', label: '年龄', value: text(lead.value.profile?.age) },
  { key: 'grade', label: '年级', value: text(lead.value.profile?.grade) },
  { key: 'course', label: '意向课程', value: text(lead.value.profile?.course) },
  { key: 'location', label: '家庭位置', value: text(lead.value.profile?.location) },
  { key: 'tags', label: '标签', value: tags.value.join('、') }
])
// 画像完整 = 年龄 / 年级 / 意向课程 / 家庭位置都有值；标签只看完整度，避免「画像完整」与字段「待补」同页出现
const hasProfile = computed(() => profileFields.value.some((f) => f.value))
const profileComplete = computed(() => profileFields.value
  .filter((f) => ['age', 'grade', 'course', 'location'].includes(f.key))
  .every((f) => !!f.value))

// 试听记录展示：状态、时间与反馈摘要都来自 /api/trials?leadId=
const trialStatusName = (s) => ({ BOOKED: '待试听', DONE: '已试听', CONVERTED: '已转化', CANCELED: '已取消' }[s] || s || '待试听')
const trialTone = (s) => ({ BOOKED: 'tag-jade', DONE: 'tag-amber', CONVERTED: 'tag-plain', CANCELED: 'tag-plain' }[s] || 'tag-plain')
const trialWhen = (t) => `${String(t.trialDate || '').slice(5)} ${t.startTime || '--:--'}-${t.endTime || '--:--'}`
const trialFeedback = (t) => {
  const value = String(t.feedback || '').trim()
  if (!value) return '还没有试听反馈'
  return value.length > 40 ? value.slice(0, 40) + '…' : value
}

const load = async () => {
  loading.value = true
  try {
    lead.value = await api.lead(route.params.id)
    // 画像 JSON 里已存过 AI 结果就直接展示，避免每次进来都要重新生成
    aiProfile.value = lead.value.profile?.ai || null
  } catch (e) {
    notify(e.message)
    lead.value = {}
  } finally {
    loading.value = false
  }
}
const loadCurve = async () => {
  try {
    curve.value = (await api.leadIntentCurve(route.params.id)) || []
  } catch (e) {
    curve.value = []
  }
}
// 试听记录：复用 /api/trials 列表，按 leadId 收窄，后端已按时间倒序
const loadTrials = async () => {
  try {
    trials.value = (await api.trials({ leadId: route.params.id })) || []
  } catch (e) {
    trials.value = []
  }
}

// AI 家长画像：生成后意向分会一起变化，所以顺手刷新线索与曲线
const generateProfile = async () => {
  if (!lead.value.id) return
  aiLoading.value = true
  try {
    const result = await api.generateLeadProfile(lead.value.id)
    aiProfile.value = result.aiProfile
    if (result.score != null) lead.value.intentScore = result.score
    if (result.level) lead.value.intentLevel = result.level
    notify('AI 家长画像已生成')
    await loadCurve()
  } catch (e) {
    notify(e.message)
  } finally {
    aiLoading.value = false
  }
}

// 标记到店：家长已经来店，阶段直接推进到「已到店」
const markArrived = async () => {
  stageSaving.value = true
  try {
    await api.updateLead(lead.value.id, { stage: 'ARRIVED' })
    notify('已标记到店')
    await Promise.all([load(), loadCurve()])
  } catch (e) {
    notify(e.message)
  } finally {
    stageSaving.value = false
  }
}

const back = () => {
  // 直接分享进来的详情页没有上一页，回退到线索列表
  if (window.history.length > 1) router.back()
  else router.replace('/m/leads')
}

const copyPhone = async () => {
  if (!lead.value.phone) return
  try {
    // 非 https / 旧 WebView 里 navigator.clipboard 可能不存在，直接按复制失败提示
    if (!navigator.clipboard || typeof navigator.clipboard.writeText !== 'function') {
      throw new Error('clipboard unavailable')
    }
    await navigator.clipboard.writeText(lead.value.phone)
    notify('已复制')
  } catch (e) {
    notify('复制失败，请长按选择')
  }
}

const openRelease = () => {
  moreOpen.value = false
  releaseReason.value = ''
  releaseNote.value = ''
  releaseOpen.value = true
}

const confirmRelease = async () => {
  if (!releaseReasonText.value) return
  releasing.value = true
  try {
    await api.releaseLead(lead.value.id, releaseReasonText.value)
    releaseOpen.value = false
    notify('已释放到公海')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    releasing.value = false
  }
}

const claim = async () => {
  claiming.value = true
  try {
    await api.claimLead(lead.value.id)
    notify('已认领到我的私海')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    claiming.value = false
  }
}

const openFollow = () => {
  script.value = ''
  evidences.value = []
  Object.assign(callForm, { result: '', followLabel: '', nextFollow: '', remark: '' })
  followOpen.value = true
}

const opening = async (tone) => {
  openingLoading.value = true
  try {
    const data = await api.salesOpening({ leadId: lead.value.id, tone })
    script.value = data.script
    evidences.value = data.evidences || []
    source.value = data.source
  } catch (e) {
    notify(e.message)
  } finally {
    openingLoading.value = false
  }
}

const pickFollow = (f) => {
  callForm.followLabel = f.label
  if (f.days === null) {
    callForm.nextFollow = ''
    return
  }
  const d = new Date()
  d.setDate(d.getDate() + f.days)
  callForm.nextFollow = d.toISOString().slice(0, 10)
}

const submitCall = async () => {
  callSaving.value = true
  try {
    await api.addCall(lead.value.id, { ...callForm })
    notify('通话小结已保存')
    followOpen.value = false
    await Promise.all([load(), loadCurve()])
  } catch (e) {
    notify(e.message)
  } finally {
    callSaving.value = false
  }
}

const openTrial = async () => {
  Object.assign(trialForm, {
    childName: lead.value.childName || '',
    phone: lead.value.phone || '',
    courseId: null,
    trialDate: todayStr(),
    startTime: '18:00',
    endTime: '19:00',
    remark: ''
  })
  trialOpen.value = true
  if (courses.value.length) return
  try {
    courses.value = (await api.courses()) || []
  } catch (e) {
    courses.value = []
  }
}

const submitTrial = async () => {
  trialSaving.value = true
  try {
    await api.createTrial({
      leadId: lead.value.id,
      childName: trialForm.childName.trim(),
      phone: trialForm.phone.trim(),
      courseId: trialForm.courseId || null,
      trialDate: trialForm.trialDate,
      startTime: trialForm.startTime,
      endTime: trialForm.endTime,
      // 后端试听只有 feedback 一个文本字段，备注先落到这里，试听后还能接着补
      feedback: trialForm.remark.trim()
    })
    trialOpen.value = false
    notify('试听已预约，线索已推进到「已约试听」')
    // 约试听后后端会把阶段从新线索/已联系推进到已约试听，这里要一起刷新阶段与试听记录
    await Promise.all([load(), loadTrials(), loadCurve()])
  } catch (e) {
    notify(e.message)
  } finally {
    trialSaving.value = false
  }
}

const submitConvert = async () => {
  converting.value = true
  try {
    const data = await api.convertLead(lead.value.id, {
      classId: null,
      totalLessons: Number(convertForm.totalLessons) || 0,
      amount: Number(convertForm.amount) || 0,
      discount: 0,
      paid: Number(convertForm.paid) || 0,
      payMethod: convertForm.payMethod
    })
    convertOpen.value = false
    notify(data?.orderNo ? `已转学员，报名单 ${data.orderNo}` : '已转为报名学员')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    converting.value = false
  }
}

const openProfile = () => {
  Object.assign(profileForm, {
    age: text(lead.value.profile?.age),
    grade: text(lead.value.profile?.grade),
    course: text(lead.value.profile?.course),
    location: text(lead.value.profile?.location),
    tags: tags.value.join('，')
  })
  profileOpen.value = true
}

const saveProfile = async () => {
  profileSaving.value = true
  try {
    const result = await api.saveLeadProfile(lead.value.id, {
      age: profileForm.age.trim(),
      grade: profileForm.grade.trim(),
      course: profileForm.course.trim(),
      location: profileForm.location.trim(),
      tags: profileForm.tags.split(/[,，、]/).map((t) => t.trim()).filter(Boolean)
    })
    // 保存画像后按接口返回刷新 lead 上的画像、等级与分数，顶部与画像卡始终读同一来源
    if (result?.profile) lead.value.profile = result.profile
    if (result?.score !== undefined) lead.value.intentScore = result.score
    if (result?.level) lead.value.intentLevel = result.level
    profileOpen.value = false
    notify('画像已保存')
    await loadCurve()
  } catch (e) {
    notify(e.message)
  } finally {
    profileSaving.value = false
  }
}

const openEditInfo = () => {
  Object.assign(editInfoForm, {
    childName: lead.value.childName || '',
    parentName: lead.value.parentName || '',
    phone: lead.value.phone || '',
    remark: lead.value.remark || ''
  })
  Object.assign(editInfoErrors, { childName: '', phone: '' })
  editInfoOpen.value = true
}

const saveEditInfo = async () => {
  if (editInfoSaving.value) return
  const childName = editInfoForm.childName.trim()
  const parentName = editInfoForm.parentName.trim()
  const phone = editInfoForm.phone.trim()
  editInfoErrors.childName = childName ? '' : '请填写孩子姓名'
  editInfoErrors.phone = phone && !/^1\d{10}$/.test(phone) ? '请输入 1 开头的 11 位手机号' : ''
  if (editInfoErrors.childName || editInfoErrors.phone) return
  editInfoSaving.value = true
  try {
    await api.updateLead(lead.value.id, { childName, parentName, phone, remark: editInfoForm.remark })
    editInfoOpen.value = false
    notify('线索资料已更新')
    await load()
  } catch (e) {
    notify(e.message)
  } finally {
    editInfoSaving.value = false
  }
}

const sourceName = (s) => ({ DOUYIN: '抖音', WECHAT: '微信', REFERRAL: '转介绍', WALKIN: '到店', MEITUAN: '美团' }[s] || s || '未填写')
const stageName = (s) => ({ NEW: '新线索', CONTACTED: '已联系', BOOKED: '已约试听', ARRIVED: '已到店', TRIAL: '试听', SIGNED: '已报名', LOST: '流失' }[s] || s)
const stageClass = (s) => ({ SIGNED: 'tag-jade', NEW: 'tag-cinnabar', LOST: 'tag-plain' }[s] || 'tag-amber')
const resultName = (r) => ({
  connected_intent: '接通 · 有意向', connected_no_intent: '接通 · 暂无意向',
  no_answer: '未接通', wechat_added: '已加微信'
}[r] || r || '未记录')

onMounted(async () => {
  window.addEventListener('keydown', onKeydown)
  await Promise.all([load(), loadCurve(), loadTrials()])
})

// Esc 关闭当前最上层的弹层，键盘用户不必只能点遮罩
const onKeydown = (e) => {
  if (e.key !== 'Escape') return
  if (followOpen.value) { followOpen.value = false; return }
  if (trialOpen.value) { trialOpen.value = false; return }
  if (convertOpen.value) { convertOpen.value = false; return }
  if (releaseOpen.value) { releaseOpen.value = false; return }
  if (profileOpen.value) { profileOpen.value = false; return }
  if (editInfoOpen.value) editInfoOpen.value = false
}

onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))

// 同一页面切换线索（如后续从短信/企微再打开）时重新拉数据
watch(() => route.params.id, async (id, old) => {
  if (!id || id === old) return
  showAllCalls.value = false
  await Promise.all([load(), loadCurve(), loadTrials()])
})
</script>

<style scoped>
/* 底部留足吸底条 + 安全区的高度，成交曲线与沟通记录不会被遮住 */
.detail-page { padding-bottom: calc(190px + env(safe-area-inset-bottom)); }
.head-card { padding: 14px 15px; }
.head-sub { display: flex; align-items: center; gap: 6px; margin-top: 2px; }
.head-meta { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.more-wrap { position: relative; display: inline-flex; flex: none; }
/* 更多按钮与菜单项都按 44px 触控区 */
.more-btn { height: 44px; min-height: 44px; min-width: 44px; }
.more-backdrop { position: fixed; inset: 0; z-index: 1; }
.more-menu { position: absolute; right: 0; top: calc(100% + 6px); z-index: 32; min-width: 132px; padding: 4px; background: var(--card); border: 1px solid var(--line); border-radius: var(--r-sm); box-shadow: 0 12px 28px -18px rgba(0, 0, 0, .45); }
.more-item { width: 100%; min-height: 44px; display: flex; align-items: center; padding: 0 12px; border: none; background: none; border-radius: var(--r-sm); font-size: 13px; color: var(--cinnabar); text-align: left; }
.back-btn { width: 44px; height: 44px; flex: none; border-radius: 50%; border: 1px solid var(--line); background: var(--card); color: var(--ink-2); display: grid; place-items: center; }
.back-btn svg { transform: rotate(180deg); }
.head-main { flex: 1; min-width: 0; }
.head-name { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; font-size: 17px; }
.score { text-align: right; flex: none; }
.score b { display: block; font-family: var(--num); font-size: 22px; color: var(--pine-deep); line-height: 1.1; }
.delta { font-size: 10.5px; color: var(--ink-3); }
.delta.up { color: var(--c-success); }
.delta.down { color: var(--cinnabar); }
.kv-line { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; font-size: 13px; padding: 4px 0; }
.kv-line > span { color: var(--ink-3); flex: none; }
.kv-line > b { text-align: right; font-weight: 500; color: var(--ink); word-break: break-all; }
.kv-line > b.overdue { color: var(--cinnabar); font-weight: 600; }
.kv-line i { font-style: normal; }
.kv-line .phone { margin-left: 6px; }
/* 联系卡操作行：复制 / 拨号命中区不低于 44×44 */
.contact-actions { display: flex; gap: 8px; margin-top: 8px; }
.contact-actions .btn { flex: 1; min-width: 0; padding: 0 8px; }
.req-mark { color: var(--cinnabar); margin-left: 3px; }
.input-error { border-color: var(--cinnabar); }
.field-error { margin-top: 4px; color: var(--cinnabar); font-size: 12px; }
.tap-btn { min-height: 44px; min-width: 44px; }
.profile-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 8px 12px; }
.profile-grid > div { display: flex; flex-direction: column; gap: 1px; }
.profile-grid span { font-size: 11px; color: var(--ink-3); }
.profile-grid b { font-size: 13px; font-weight: 500; }
.empty-inline { display: flex; align-items: center; justify-content: space-between; gap: 10px; font-size: 13px; }
/* 阶段进度：五个节点用细线串起来，已完成节点填色 */
.stage-steps { display: flex; align-items: flex-start; }
.step { flex: 1; display: flex; flex-direction: column; align-items: center; gap: 5px; position: relative; font-size: 10px; color: var(--ink-3); }
.step::before { content: ""; position: absolute; top: 5px; left: 0; right: 50%; height: 2px; background: var(--line-2); }
.step::after { content: ""; position: absolute; top: 5px; left: 50%; right: 0; height: 2px; background: var(--line-2); }
.step:first-child::before, .step:last-child::after { display: none; }
.step i { width: 12px; height: 12px; border-radius: 50%; background: var(--line-2); border: 2px solid var(--paper); z-index: 1; }
.step.done { color: var(--pine-deep); }
.step.done i { background: var(--pine); }
.step.done::before, .step.done::after { background: var(--pine); }
.step.now span { font-weight: 600; }
.stage-steps.lost .step i { background: var(--line-2); }
.curve { width: 100%; height: 68px; margin-top: 12px; background: #FBF8EF; border-radius: var(--r-sm); }
.curve-empty { margin-top: 12px; background: #FBF8EF; border-radius: var(--r-sm); padding: 18px 12px; text-align: center; }
.curve-axis { display: flex; align-items: center; justify-content: space-between; margin-top: 5px; }
/* 标记到店：阶段条下方一行提示 + 按钮 */
.arrive-row { display: flex; align-items: center; gap: 10px; margin-top: 10px; }
.arrive-row .small { flex: 1; min-width: 0; }
/* AI 家长画像雷达 */
.radar { width: 100%; max-width: 320px; height: auto; margin: 6px auto 0; display: block; }
.radar-ring { fill: none; stroke: var(--line-2); stroke-width: .8; }
.radar-axis { stroke: var(--line-2); stroke-width: .8; }
.radar-data { fill: rgba(178, 74, 48, .18); stroke: var(--cinnabar); stroke-width: 1.6; }
.radar-dot { fill: var(--cinnabar); }
.radar-label { font-size: 10px; fill: var(--ink-3); }
.radar-score { font-size: 10px; fill: var(--pine-deep); font-weight: 600; }
.radar-avg { display: flex; align-items: baseline; justify-content: center; gap: 6px; margin-top: 2px; }
.radar-avg b { font-size: 22px; color: var(--pine-deep); }
.evidence { display: flex; flex-wrap: wrap; gap: 6px; justify-content: center; margin-top: 6px; }
.evidence span { font-size: 11px; color: var(--ink-2); background: var(--jade-soft); border-radius: 999px; padding: 3px 9px; }
.call-item { padding: 12px 14px; }
.trial-item { padding: 12px 14px; }
.trial-feedback { margin-top: 4px; color: var(--ink-2); }
.ai-next { margin-top: 4px; color: var(--cinnabar); }
/* 吸底条固定 60px 高，页面底部留白与它配合，不再遮挡成交曲线 */
.action-bar { position: fixed; left: 50%; transform: translateX(-50%); bottom: calc(56px + env(safe-area-inset-bottom)); width: min(560px, 100%); height: 60px; box-sizing: border-box; display: flex; align-items: center; gap: 8px; padding: 8px 14px; background: rgba(255, 253, 247, .97); border-top: 1px solid var(--line); z-index: 30; }
/* 吸底按钮统一 44px 触控高度 */
.action-bar .btn { flex: 1; height: 44px; }
.sheet-title { display: flex; align-items: center; gap: 5px; flex-wrap: wrap; font-size: 17px; }
.result-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
.result-btn { border: 1px solid var(--line-2); background: #fff; border-radius: var(--r-sm); padding: 11px 8px; font-size: 12px; min-height: 44px; }
.result-btn.on { border-color: var(--cinnabar); background: var(--cinnabar-soft); color: var(--cinnabar); font-weight: 600; }
.sheet .btn { min-height: 44px; }
.disabled-reason { margin-top: 6px; font-size: 12px; color: var(--cinnabar); text-align: center; }
</style>
