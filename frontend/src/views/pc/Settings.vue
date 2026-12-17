<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="page-title">系统设置</div>
        <div class="page-sub">公海、转介绍、积分礼品、在线支付、合同模板与考勤规则对全机构生效，保存后立即生效</div>
      </div>
      <div class="page-actions">
        <button class="btn btn-primary btn-sm" :disabled="saving" @click="save">
          {{ saving ? '保存中…' : '保存设置' }}
        </button>
      </div>
    </div>

    <div v-if="saveNotice" class="save-notice" :class="{ 'is-warn': serverWarnings.length }" role="status">
      <span>{{ saveNotice }}</span>
      <button class="save-notice-close" type="button" aria-label="关闭提示" @click="clearSaveNotice">×</button>
    </div>

    <div class="settings-layout">
      <nav class="settings-nav" aria-label="设置分区">
        <div class="nav-group-label">外观</div>
        <button :class="{ on: activeSection === 'appearance' }" @click="jumpTo('appearance')">外观与主题</button>
        <div class="nav-group-label">业务规则</div>
        <button :class="{ on: activeSection === 'lead' }" @click="jumpTo('lead')">线索与转介绍</button>
        <button :class="{ on: activeSection === 'points' }" @click="jumpTo('points')">积分与投屏</button>
        <button :class="{ on: activeSection === 'attendance' }" @click="jumpTo('attendance')">唤醒与考勤</button>
        <div class="nav-group-label">收款与合同</div>
        <button :class="{ on: activeSection === 'pay' }" @click="jumpTo('pay')">在线支付与合同</button>
        <div class="nav-group-label">安全与工具</div>
        <button :class="{ on: activeSection === 'perm' }" @click="jumpTo('perm')">角色与权限</button>
        <button :class="{ on: activeSection === 'other' }" @click="jumpTo('other')">语音与其他入口</button>
        <button :class="{ on: activeSection === 'repair' }" @click="jumpTo('repair')">数据修复</button>
      </nav>

      <div class="settings-main">
        <div id="set-appearance" class="card">
          <div class="card-title">外观</div>
          <div class="small muted" style="margin-top: 4px">
            选择界面主题，点击即时生效并保存在本机（localStorage），刷新和跨页面保持；不影响业务数据与权限。
          </div>
          <div class="theme-grid">
            <button v-for="item in THEMES" :key="item.id" class="theme-card"
                    :class="{ on: theme === item.id }" :data-theme-preview="item.id"
                    :aria-pressed="theme === item.id" @click="chooseTheme(item.id)">
              <span class="theme-swatch" aria-hidden="true">
                <i class="sw-side"></i>
                <span class="sw-body"><i></i></span>
              </span>
              <span>
                <b>{{ item.name }}</b>
                <span>{{ item.desc }}</span>
                <span v-if="theme === item.id" class="theme-check">✓ 已选</span>
              </span>
            </button>
          </div>
          <div class="small muted" style="margin-top: 10px">
            当前主题：{{ themeName }}。经典松绿为主题的可选项，后续新增页面同样复用语义 token。
          </div>
        </div>

    <div class="card" id="set-lead">
      <div class="card-title">线索公海规则</div>
      <div class="small muted" style="margin-top: 4px">
        认领后线索进入我的私海；释放到公海后其他顾问可以认领；校长随时可以分配或接管。
      </div>

      <div class="field-row" style="margin-top: 16px">
        <div class="field">
          <label>每日认领上限（条 / 人 / 天）</label>
          <input v-model.number="form.claimDailyLimit" type="number" min="1" max="200" class="input"
                 :class="{ 'input-invalid': settingsErrors.claimDailyLimit }"
                 @blur="validateSettingsField('claimDailyLimit')" />
          <div v-if="settingsErrors.claimDailyLimit" class="field-error">{{ settingsErrors.claimDailyLimit }}</div>
          <div v-if="serverWarningText('claimDailyLimit')" class="field-warning">{{ serverWarningText('claimDailyLimit') }}</div>
          <div class="small muted" style="margin-top: 4px">销售每天从公海认领的线索数量上限（1–200），超出后需校长分配</div>
        </div>
        <div class="field">
          <label>释放后冷却天数（天）</label>
          <input v-model.number="form.releaseCooldownDays" type="number" min="0" max="3650" class="input"
                 :class="{ 'input-invalid': settingsErrors.releaseCooldownDays }"
                 @blur="validateSettingsField('releaseCooldownDays')" />
          <div v-if="settingsErrors.releaseCooldownDays" class="field-error">{{ settingsErrors.releaseCooldownDays }}</div>
          <div v-if="serverWarningText('releaseCooldownDays')" class="field-warning">{{ serverWarningText('releaseCooldownDays') }}</div>
          <div class="small muted" style="margin-top: 4px">
            同一顾问释放过的客户，多少天内不能再次认领（0–3650）；填 0 表示释放后永久不能再认领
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

    <div class="card" style="margin-top: 16px">
      <div class="card-title">转介绍奖励规则</div>
      <div class="small muted" style="margin-top: 4px">
        老带新发起推荐时带出默认奖励，校长在「转介绍奖励」页发放时可临时调整。
      </div>
      <div class="field-row" style="margin-top: 14px">
        <div class="field">
          <label>默认奖励课时（课时）</label>
          <input v-model.number="form.referralRewardHours" type="number" min="1" max="120" class="input"
                 :class="{ 'input-invalid': settingsErrors.referralRewardHours }"
                 @blur="validateSettingsField('referralRewardHours')" />
          <div v-if="settingsErrors.referralRewardHours" class="field-error">{{ settingsErrors.referralRewardHours }}</div>
          <div v-if="serverWarningText('referralRewardHours')" class="field-warning">{{ serverWarningText('referralRewardHours') }}</div>
          <div class="small muted" style="margin-top: 4px">朋友报名后给推荐学员账户加多少课时（1–120）</div>
        </div>
        <div class="field">
          <label>默认礼金金额（元）</label>
          <input v-model.number="form.referralRewardAmount" type="number" min="0" class="input"
                 :class="{ 'input-invalid': settingsErrors.referralRewardAmount }"
                 @blur="validateSettingsField('referralRewardAmount')" />
          <div v-if="settingsErrors.referralRewardAmount" class="field-error">{{ settingsErrors.referralRewardAmount }}</div>
          <div v-if="serverWarningText('referralRewardAmount')" class="field-warning">{{ serverWarningText('referralRewardAmount') }}</div>
          <div class="small muted" style="margin-top: 4px">选择现金红包时默认发放的金额，不能小于 0</div>
        </div>
      </div>
    </div>

    <div class="card" style="margin-top: 16px">
      <div class="row">
        <div>
          <div class="card-title">数据大屏投屏</div>
          <div class="small muted" style="margin-top: 4px">
            电视浏览器打开链接即可免登录查看；链接仅可只读访问本机构全部校区，不能切换或读取其他校区，也不能执行写操作。
          </div>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-sm" :disabled="tvShareLoading" @click="loadTvShareLink">
          {{ tvShareLoading ? '生成中…' : '刷新链接' }}
        </button>
      </div>
      <div class="field-row" style="margin-top: 12px">
        <div class="field" style="flex: 1">
          <label>投屏链接（包含机构只读凭证，请勿公开传播）</label>
          <input v-model="tvShareUrl" class="input mono" readonly placeholder="点击「生成 / 复制链接」获取" />
        </div>
      </div>
      <div class="row" style="margin-top: 8px; flex-wrap: wrap">
        <button class="btn btn-sm btn-primary" :disabled="tvShareLoading" @click="copyTvShareLink">复制投屏链接</button>
        <button class="btn btn-sm btn-ghost" :disabled="tvShareResetting" @click="resetTvShareToken">
          {{ tvShareResetting ? '重置中…' : '重置投屏码' }}
        </button>
        <span class="small muted">重置后旧链接立即失效；不影响正常账号登录与校区锁定。</span>
      </div>
    </div>

    <div class="card" style="margin-top: 16px" id="set-points">
      <div class="card-title">学员积分与礼品</div>
      <div class="small muted" style="margin-top: 4px">
        打卡、作业提交成功时按下面分值自动加分（同一条记录只加一次）；活动积分由老师在学员档案里手动发放。
      </div>
      <div class="field-row" style="margin-top: 16px">
        <div class="field">
          <label>打卡完成（分 / 次）</label>
          <input v-model.number="pointsRules.checkin" type="number" min="0" max="1000" class="input" />
        </div>
        <div class="field">
          <label>作业提交（分 / 次）</label>
          <input v-model.number="pointsRules.homework" type="number" min="0" max="1000" class="input" />
        </div>
        <div class="field">
          <label>活动奖励（分 / 次）</label>
          <input v-model.number="pointsRules.activity" type="number" min="0" max="1000" class="input" />
          <div class="small muted" style="margin-top: 4px">手动发放时的建议分值，老师可在档案里改</div>
        </div>
      </div>
      <div class="row" style="margin-top: 12px">
        <span class="small muted">保存后立即生效，已经产生的积分不受影响</span>
        <span class="spacer"></span>
        <button class="btn btn-sm btn-primary" :disabled="pointsSaving" @click="savePointsRules">
          {{ pointsSaving ? '保存中…' : '保存积分规则' }}
        </button>
      </div>

      <div class="row" style="margin-top: 18px">
        <b style="font-size: 13.5px">积分礼品</b>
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

    <div class="card" style="margin-top: 16px" id="set-pay">
      <div class="row">
        <div>
          <div class="card-title">在线支付</div>
          <div class="small muted" style="margin-top: 4px">
            配置微信 Native / H5、支付宝当面付 / 手机网站支付。AppID / 商户号 / 回调地址留空保存即清除（启用渠道时必填）；
            密钥留空表示不修改，勾选「清除」才会删除已保存的密钥。
          </div>
        </div>
        <span class="spacer"></span>
        <span v-if="paymentLoaded" class="tag" :class="paymentStatusTone">{{ paymentStatusText }}</span>
        <button class="btn btn-sm" :disabled="paymentLoading" @click="loadPaymentConfig">
          {{ paymentLoading ? '读取中…' : '重新读取' }}
        </button>
        <button class="btn btn-sm btn-primary" :disabled="paymentSaving" @click="savePaymentConfig">
          {{ paymentSaving ? '保存中…' : '保存支付配置' }}
        </button>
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
              <input v-model.trim="paymentForm.wechat.appId" class="input"
                     :class="{ 'input-invalid': paymentErrors.wechatAppId }"
                     @blur="validatePaymentField('wechatAppId')"
                     placeholder="公众号 / 开放平台 AppID" />
              <div v-if="paymentErrors.wechatAppId" class="field-error">{{ paymentErrors.wechatAppId }}</div>
              <div v-else class="small muted">可留空（保存即清除）；启用微信支付时必须填写</div>
            </div>
            <div class="field">
              <label>微信商户号（mchId）</label>
              <input v-model.trim="paymentForm.wechat.mchId" class="input"
                     :class="{ 'input-invalid': paymentErrors.wechatMchId }"
                     @blur="validatePaymentField('wechatMchId')"
                     placeholder="如 1600000000" />
              <div v-if="paymentErrors.wechatMchId" class="field-error">{{ paymentErrors.wechatMchId }}</div>
              <div v-else class="small muted">可留空（保存即清除）；启用时必须填写，6–32 位数字</div>
            </div>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>API 密钥（v2）</label>
            <input v-model="paymentForm.wechat.apiKey" type="password" class="input secret-input"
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
            <input v-model.trim="paymentForm.wechat.notifyUrl" class="input mono"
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
            <input v-model.trim="paymentForm.alipay.appId" class="input"
                   :class="{ 'input-invalid': paymentErrors.alipayAppId }"
                   @blur="validatePaymentField('alipayAppId')"
                   placeholder="如 2021000000000000" />
            <div v-if="paymentErrors.alipayAppId" class="field-error">{{ paymentErrors.alipayAppId }}</div>
            <div v-else class="small muted">可留空（保存即清除）；启用支付宝时必须填写</div>
          </div>
          <div class="field" style="margin-top: 10px">
            <label>应用私钥</label>
            <textarea v-model="paymentForm.alipay.privateKey" rows="2" class="textarea secret-input"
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
            <input v-model.trim="paymentForm.alipay.notifyUrl" class="input mono"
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

    <div class="card" style="margin-top: 16px">
      <div class="row">
        <div>
          <div class="card-title">微信支付 APIv3（校区级多商户 · JSAPI / H5 / Native / 退款 / 对账）</div>
          <div class="small muted" style="margin-top: 4px">
            每个校区独立一套商户号，共 14 项配置。私钥与 APIv3 密钥只写不读，页面仅回显掩码。
          </div>
        </div>
        <span class="spacer"></span>
        <select v-model.number="v3CampusId" class="select" style="width: 150px" @change="loadV3Config">
          <option :value="0">总部</option>
          <option v-for="c in campuses" :key="c.id" :value="c.id">{{ c.name }}</option>
        </select>
        <span v-if="v3Loaded" class="tag" :class="v3Form.ready ? 'tag-jade' : 'tag-plain'">
          {{ v3Form.configured ? (v3Form.ready ? '可下单' : '未就绪') : '未配置' }}
        </span>
        <button class="btn btn-sm" :disabled="v3Loading" @click="loadV3Config">
          {{ v3Loading ? '读取中…' : '重新读取' }}
        </button>
        <button class="btn btn-sm" :disabled="v3Checking" @click="checkV3Config">
          {{ v3Checking ? '自检中…' : '逐校区自检' }}
        </button>
        <button v-if="v3CampusId !== 0" class="btn btn-sm" :disabled="v3Copying" @click="copyV3FromHq">
          {{ v3Copying ? '复制中…' : '从总部复制' }}
        </button>
        <button class="btn btn-sm btn-primary" :disabled="v3Saving" @click="saveV3Config">
          {{ v3Saving ? '保存中…' : '保存 APIv3 配置' }}
        </button>
      </div>

      <div v-if="v3Info" class="info-line" style="margin-top: 10px">{{ v3Info }}</div>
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

      <div class="field" style="margin-top: 10px">
        <label>微信支付平台证书 / 公钥（验签用）</label>
        <textarea v-model="v3Form.platformCert" rows="3" class="textarea secret-input"
                  :placeholder="v3Form.platformCertFromEnv ? '由环境变量提供'
                    : '粘贴平台证书 PEM（BEGIN CERTIFICATE）或微信支付公钥 PEM'"></textarea>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>支付回调地址</label>
          <input v-model.trim="v3Form.notifyUrl" class="input" placeholder="https://域名/api/pay/notify/wechat" />
        </div>
        <div class="field">
          <label>退款回调地址</label>
          <input v-model.trim="v3Form.refundNotifyUrl" class="input" placeholder="https://域名/api/pay/notify/wechat/refund" />
        </div>
      </div>

      <div class="field-row" style="margin-top: 10px">
        <div class="field">
          <label>H5 支付授权域名</label>
          <input v-model.trim="v3Form.h5Domain" class="input" placeholder="如 pay.example.com" />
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

    <div class="card" style="margin-top: 16px">
      <div class="row">
        <div>
          <div class="card-title">合同模板</div>
          <div class="small muted" style="margin-top: 4px">
            对应机构设置 org_setting.contract_template；支持 HTML 与下列占位符，保存后新生成 / 刷新的未签合同使用最新模板。
          </div>
        </div>
        <span class="spacer"></span>
        <span class="tag" :class="contractForm.configured ? 'tag-jade' : 'tag-plain'">
          {{ contractLoading ? '读取中…' : (contractForm.configured ? '已自定义' : '使用内置默认模板') }}
        </span>
        <button class="btn btn-sm btn-primary" :disabled="contractSaving || contractLoading || contractUnknown.length > 0" @click="saveContractTemplate">
          {{ contractSaving ? '保存中…' : '保存合同模板' }}
        </button>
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
        <textarea v-model="contractForm.content" rows="14" class="textarea contract-editor"
                  spellcheck="false" placeholder="留空并保存可恢复系统内置合同模板"></textarea>
        <div class="small muted">
          留空保存即恢复内置默认模板；已签署合同不受模板修改影响。未识别的占位符生成合同时会显示为“—”。
          当前 {{ (contractForm.content || '').length }} / {{ CONTRACT_MAX_LENGTH }} 字符（受机构设置字段长度限制）。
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
          <input v-model.number="form.dormantInactiveDays" type="number" min="1" max="365" class="input"
                 :class="{ 'input-invalid': settingsErrors.dormantInactiveDays }"
                 @blur="validateSettingsField('dormantInactiveDays')" />
          <div v-if="settingsErrors.dormantInactiveDays" class="field-error">{{ settingsErrors.dormantInactiveDays }}</div>
          <div v-if="serverWarningText('dormantInactiveDays')" class="field-warning">{{ serverWarningText('dormantInactiveDays') }}</div>
          <div class="small muted" style="margin-top: 4px">超过这个天数没有跟进记录且尚未成交，判定为沉睡客户（1–365）</div>
        </div>
        <div class="field">
          <label>试听未转化（天）</label>
          <input v-model.number="form.dormantTrialDays" type="number" min="1" max="365" class="input"
                 :class="{ 'input-invalid': settingsErrors.dormantTrialDays }"
                 @blur="validateSettingsField('dormantTrialDays')" />
          <div v-if="settingsErrors.dormantTrialDays" class="field-error">{{ settingsErrors.dormantTrialDays }}</div>
          <div v-if="serverWarningText('dormantTrialDays')" class="field-warning">{{ serverWarningText('dormantTrialDays') }}</div>
          <div class="small muted" style="margin-top: 4px">试听结束后超过这个天数还没报名，判定为沉睡客户（1–365）</div>
        </div>
      </div>
      <div class="field" style="margin-top: 12px">
        <label>沉睡超期自动回收公海（天）</label>
        <input v-model.number="form.dormantRecycleDays" type="number" min="0" max="3650" class="input"
               :class="{ 'input-invalid': settingsErrors.dormantRecycleDays }"
               @blur="validateSettingsField('dormantRecycleDays')" />
        <div v-if="settingsErrors.dormantRecycleDays" class="field-error">{{ settingsErrors.dormantRecycleDays }}</div>
        <div v-if="serverWarningText('dormantRecycleDays')" class="field-warning">{{ serverWarningText('dormantRecycleDays') }}</div>
        <div class="small muted" style="margin-top: 4px">
          填 0–3650；填 0 表示只提醒不回收，填 30 表示沉睡 30 天仍无跟进，自动放回公海供其他顾问认领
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
        {{ Number(form.dormantRecycleDays) > 0 ? '沉睡满 ' + form.dormantRecycleDays + ' 天回收公海' : '回收天数为 0，不回收' }}
      </div>
      <div v-if="dormantOnlyRemind" class="info-line" style="margin-top: 8px">
        当前仅提醒，不会自动触达/回收
      </div>
    </div>


    <div class="card" style="margin-top: 16px">
      <div class="card-title">考勤规则</div>
      <div class="small muted" style="margin-top: 4px">
        点名时按下面的容差提示迟到异常；系统每天在设定时间扫一遍当天考勤，
        把「缺勤未请假」与「迟到超过容差」的记录生成老师待办。
      </div>
      <div class="field-row" style="margin-top: 16px">
        <div class="field">
          <label>迟到容差（分钟）</label>
          <input v-model.number="form.attendanceLateToleranceMinutes" type="number" min="0" max="240" class="input"
                 :class="{ 'input-invalid': settingsErrors.attendanceLateToleranceMinutes }"
                 @blur="validateSettingsField('attendanceLateToleranceMinutes')" />
          <div v-if="settingsErrors.attendanceLateToleranceMinutes" class="field-error">{{ settingsErrors.attendanceLateToleranceMinutes }}</div>
          <div v-if="serverWarningText('attendanceLateToleranceMinutes')" class="field-warning">{{ serverWarningText('attendanceLateToleranceMinutes') }}</div>
          <div class="small muted" style="margin-top: 4px">迟到超过这个分钟数才算异常（0–240）；填 0 表示只要有迟到就提醒</div>
        </div>
        <div class="field">
          <label>每日扫描时间</label>
          <input v-model="form.attendanceScanTime" type="time" class="input"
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

    <div class="card" style="margin-top: 16px" id="set-perm">
      <div class="row">
        <div class="card-title" style="margin: 0">角色与权限</div>
        <span class="spacer"></span>
        <span class="small muted">只影响菜单显示、导出与敏感字段，不改变登录账号的角色</span>
      </div>
      <div class="small muted" style="margin-top: 4px">
        校长与平台管理员始终拥有全部权限，不可编辑；自定义角色只用于权限配置，可新增或删除。
      </div>

      <div class="role-grid" style="margin-top: 14px">
        <div class="field">
          <label>选择角色</label>
          <select v-model="permRole" class="input">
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
        校长与平台管理员始终拥有全部菜单、导出与敏感字段权限，无需配置。
      </div>

      <template v-else>
        <div class="perm-switches" style="margin-top: 12px">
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

        <div class="small muted" style="margin-top: 14px">
          可见菜单（一个都不勾选表示不限制，按该角色的默认菜单展示）
        </div>
        <div class="perm-menus">
          <label v-for="menu in permMenus" :key="menu.path" class="perm-menu-item">
            <input v-model="permForm.menus" type="checkbox" :value="menu.path" />
            <span>{{ menu.label }}</span>
          </label>
        </div>

        <div class="row" style="margin-top: 14px; flex-wrap: wrap; gap: 8px">
          <span class="small muted">{{ permHint }}</span>
          <span class="spacer"></span>
          <button v-if="permForm.custom" class="btn btn-sm btn-ghost" :disabled="permSaving" @click="removeRole">
            删除该角色
          </button>
          <button class="btn btn-sm btn-primary" :disabled="permSaving" @click="savePermission">
            {{ permSaving ? '保存中…' : '保存角色权限' }}
          </button>
        </div>
      </template>
    </div>

    <div class="card" style="margin-top: 16px">
      <div class="row">
        <div class="card-title" style="margin: 0">操作权限（动作级）</div>
        <span class="spacer"></span>
        <span class="tag" :class="actionMatrix.enforce === 'DENY' ? 'tag-cinnabar' : 'tag-amber'">
          {{ actionMatrix.enforce === 'DENY' ? 'DENY 拦截中' : 'LOG 只记录' }}
        </span>
      </div>
      <div class="small muted" style="margin-top: 4px">
        按动作控制到角色：不勾选时按钮隐藏、接口返回 4031。校长与平台管理员默认豁免，可按动作关闭；
        「改权限配置」与「改角色」不能对校长关闭，避免把机构锁死。
      </div>

      <div class="seg" style="margin-top: 12px">
        <button v-for="role in actionMatrix.roles" :key="role"
                :class="{ on: actionRole === role }" @click="pickActionRole(role)">
          {{ (actionMatrix.roleLabels || {})[role] || role }}
        </button>
      </div>

      <div class="row" style="margin-top: 12px; gap: 8px; flex-wrap: wrap">
        <span class="small muted">灰度模式</span>
        <div class="seg">
          <button :class="{ on: actionMatrix.enforce === 'LOG' }" @click="actionMatrix.enforce = 'LOG'">LOG 只记录</button>
          <button :class="{ on: actionMatrix.enforce === 'DENY' }" @click="actionMatrix.enforce = 'DENY'">DENY 拦截</button>
        </div>
        <span class="spacer"></span>
        <button class="btn btn-sm btn-ghost" :disabled="actionSaving" @click="loadActionLogs">最近动作日志</button>
        <button class="btn btn-sm btn-primary" :disabled="actionSaving" @click="saveActionPerms">
          {{ actionSaving ? '保存中…' : '保存动作权限' }}
        </button>
      </div>

      <div v-for="group in actionGroups" :key="group.module" style="margin-top: 14px">
        <div class="small" style="font-weight: 600">{{ group.module }}</div>
        <div class="perm-menus">
          <label v-for="action in group.items" :key="action.code" class="perm-menu-item">
            <input type="checkbox" :checked="actionDraft[action.code] === true"
                   @change="actionDraft[action.code] = $event.target.checked" />
            <span>{{ action.name }}</span>
            <span class="tag" :class="riskTone(action.riskLevel)">{{ riskLabel(action.riskLevel) }}</span>
            <span v-if="action.needReason" class="tag tag-plain">需原因</span>
          </label>
        </div>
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

    <div class="card" style="margin-top: 16px">
      <div class="card-title">其他设置入口</div>
      <div class="link-grid">
        <button class="link-card" @click="go('/pc/staff')">
          <b>员工与岗位</b><span>按校区维护校长、招生顾问与老师</span>
        </button>
        <button class="link-card" @click="go('/pc/wecom-accounts')">
          <b>客服账号</b><span>企微客服、接待人员与会话分配</span>
        </button>
        <button class="link-card" @click="go('/pc/knowledge')">
          <b>机构知识库</b><span>家长常见问题与标准答复</span>
        </button>
        <button class="link-card" @click="go('/pc/marketing-data')">
          <b>营销数据</b><span>渠道、意向分布与顾问业绩</span>
        </button>
        <button class="link-card" @click="go('/pc/assets')">
          <b>礼品与体验课</b><span>可送礼品、体验课与按意向推荐</span>
        </button>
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
          <input v-model.trim="giftBackfill.reason" class="input" placeholder="如：历史赠课台账与课包对账修复" />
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

    <Toast :text="toast" />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../../api'
import { permissionApi } from '../../api/permission'
import { actionPermApi } from '../../api/actionPermission'
import { useAuthStore } from '../../stores/auth'
import { pointsApi } from '../../api/points'
import { tvShareApi } from '../../api/tvShare'
import { paymentAdminApi } from '../../api/paymentAdmin'
import { contractApi } from '../../api/contract'
import { giftBackfillApi } from '../../api/giftBackfill'
import { THEMES, applyTheme } from '../../theme'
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
const saving = ref(false)
const toast = ref('')
// 保存结果常驻提示：服务端做了范围修正时明确写出“已按 X 保存”，不再只依赖 1.8s toast
const saveNotice = ref('')
const serverWarnings = ref([])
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
  if (raw === '' || raw == null || !Number.isFinite(value) || (!rule.decimal && !Number.isInteger(value))) {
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
const serverWarningText = (field) => (serverWarnings.value.find((item) => item.field === field) || {}).message || ''
const clearSaveNotice = () => {
  saveNotice.value = ''
  serverWarnings.value = []
}

// 历史赠课补发：差异清单 / 预演 / 执行共用一份结果列表
const backfillLoading = ref(false)
const giftBackfill = reactive({ reason: '', batchNo: '', items: [], summaryText: '', mode: '', lastResult: '' })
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
    notify('请填写执行原因（不少于 5 个字）')
    return
  }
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
  paymentError.value = ''
  try {
    applyPaymentConfig(await paymentAdminApi.getConfig())
  } catch (e) {
    paymentError.value = e.message || '支付配置读取失败'
  } finally {
    paymentLoading.value = false
  }
}

const savePaymentConfig = async () => {
  paymentError.value = ''
  // 启用渠道时必填项不允许留空；非法回调地址就地拦截，避免服务端静默修正
  if (!validatePayment()) {
    paymentError.value = '有字段需要先修正，请检查标红的输入项'
    return
  }
  paymentSaving.value = true
  try {
    const payload = {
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
    }
    applyPaymentConfig(await paymentAdminApi.saveConfig(payload))
    notify('支付配置已保存')
  } catch (e) {
    paymentError.value = e.message || '支付配置保存失败'
    notify(paymentError.value)
  } finally {
    paymentSaving.value = false
  }
}

// ===== 微信支付 APIv3：字段与 PayConfigService.view / save 严格对应（14 项，按校区独立保存） =====
const emptyV3 = () => ({
  campusId: 0, configured: false, campusName: '',
  enabled: false, appId: '', mchId: '', serialNo: '', privateKey: '', apiV3Key: '', platformCert: '',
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
const v3Info = ref('')
const v3CheckResult = ref(null)

// ===== 外观主题：calm 默认，legacy 保留历史视觉；写 localStorage，刷新与跨页保持 =====
const theme = ref(document.documentElement.getAttribute('data-theme') === 'legacy' ? 'legacy' : 'calm')
const themeName = computed(() => THEMES.find((item) => item.id === theme.value)?.name || 'Calm 蓝')
const activeSection = ref('appearance')
const settingsSections = ['appearance', 'lead', 'points', 'attendance', 'pay', 'perm', 'other', 'repair']
const chooseTheme = (id) => {
  theme.value = applyTheme(id)
  notify(theme.value === 'legacy' ? '已切换到经典松绿' : '已切换到 Calm 蓝')
}
const jumpTo = (id) => {
  activeSection.value = id
  document.getElementById('set-' + id)?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}
let settingsObserver = null
onMounted(() => {
  settingsObserver = new IntersectionObserver((entries) => {
    const visible = entries.filter((entry) => entry.isIntersecting)
      .sort((a, b) => b.intersectionRatio - a.intersectionRatio)[0]
    if (visible) {
      activeSection.value = visible.target.id.replace('set-', '')
    }
  }, { rootMargin: '-96px 0px -60% 0px', threshold: [0.05, 0.3, 0.6] })
  settingsSections.forEach((id) => {
    const el = document.getElementById('set-' + id)
    if (el) settingsObserver.observe(el)
  })
})
onBeforeUnmount(() => settingsObserver?.disconnect())

const loadV3Config = async () => {
  v3Loading.value = true
  v3Error.value = ''
  v3Info.value = ''
  v3CheckResult.value = null
  try {
    applyV3Config(await paymentAdminApi.getV3Config(v3CampusId.value))
  } catch (e) {
    v3Error.value = e.message || 'APIv3 配置读取失败'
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

const saveV3Config = async () => {
  v3Saving.value = true
  v3Error.value = ''
  try {
    const view = await paymentAdminApi.saveV3Config({
      campusId: v3CampusId.value,
      enabled: Boolean(v3Form.enabled),
      appId: v3Form.appId || '',
      mchId: v3Form.mchId || '',
      serialNo: v3Form.serialNo || '',
      // 留空表示保持原值，避免把掩码当成新密钥提交
      privateKey: v3Form.privateKey || '',
      apiV3Key: v3Form.apiV3Key || '',
      platformCert: v3Form.platformCert || '',
      notifyUrl: v3Form.notifyUrl || '',
      refundNotifyUrl: v3Form.refundNotifyUrl || '',
      h5Domain: v3Form.h5Domain || '',
      brandName: v3Form.brandName || '',
      reconcileEnabled: Boolean(v3Form.reconcileEnabled),
      reconcileCron: v3Form.reconcileCron || '',
      offlineEnabled: Boolean(v3Form.offlineEnabled),
      mockEnabled: Boolean(v3Form.mockEnabled)
    })
    applyV3Config(view)
    if (view?.selfCheck && !view.selfCheck.ok) {
      notify('自检未通过：' + view.selfCheck.message)
    } else {
      notify(`${v3Form.campusName || '当前校区'}配置已保存`)
    }
  } catch (e) {
    v3Error.value = e.message || 'APIv3 配置保存失败'
    notify(v3Error.value)
  } finally {
    v3Saving.value = false
  }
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
  if (!window.confirm('将从总部复制商户号、密钥与回调地址到当前校区，覆盖本校区已保存的值？')) return
  v3Copying.value = true
  v3Error.value = ''
  try {
    const view = await paymentAdminApi.copyV3FromHq(v3CampusId.value)
    applyV3Config(view)
    v3Info.value = '已从总部复制配置，请核对商户号是否为本校区独立商户号后再启用'
    notify('已从总部复制配置')
  } catch (e) {
    v3Error.value = e.message || '复制总部配置失败'
  } finally {
    v3Copying.value = false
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

const applyContractTemplate = (data) => {
  contractForm.content = data?.content || ''
  contractForm.configured = Boolean(data?.configured)
}

const loadContractTemplate = async () => {
  contractLoading.value = true
  contractError.value = ''
  try {
    applyContractTemplate(await contractApi.template())
  } catch (e) {
    contractError.value = e.message || '合同模板读取失败'
  } finally {
    contractLoading.value = false
  }
}

const saveContractTemplate = async () => {
  if (contractUnknown.value.length > 0) {
    contractError.value = `模板包含未识别变量：${contractUnknownText.value}，请改用可用变量`
    notify(contractError.value)
    return
  }
  if (contractForm.content.length > CONTRACT_MAX_LENGTH) {
    contractError.value = `合同模板内容过长，请控制在 ${CONTRACT_MAX_LENGTH} 个字符以内`
    notify(contractError.value)
    return
  }
  contractSaving.value = true
  contractError.value = ''
  try {
    applyContractTemplate(await contractApi.saveTemplate(contractForm.content))
    notify(contractForm.configured ? '合同模板已保存' : '已恢复内置默认合同模板')
  } catch (e) {
    contractError.value = e.message || '合同模板保存失败'
    notify(contractError.value)
  } finally {
    contractSaving.value = false
  }
}

// ===== 学员积分与礼品：打卡 / 作业自动加分规则 + 礼品上下架与库存 =====
const pointsRules = reactive({ checkin: 5, homework: 3, activity: 10 })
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

// ===== 大屏投屏链接：首次读取自动生成 32 位随机 token，重置后旧链接立即失效 =====
const tvShareUrl = ref('')
const tvShareLoading = ref(false)
const tvShareResetting = ref(false)

const loadTvShareLink = async () => {
  tvShareLoading.value = true
  try {
    const data = await tvShareApi.getLink()
    tvShareUrl.value = data?.shareUrl || ''
  } catch (e) {
    notify(e.message)
  } finally {
    tvShareLoading.value = false
  }
}

const fallbackCopy = (text) => {
  const input = document.createElement('textarea')
  input.value = text
  input.style.position = 'fixed'
  input.style.opacity = '0'
  document.body.appendChild(input)
  input.select()
  const ok = document.execCommand('copy')
  document.body.removeChild(input)
  if (!ok) throw new Error('copy failed')
}

const copyTvShareLink = async () => {
  if (!tvShareUrl.value) {
    await loadTvShareLink()
  }
  if (!tvShareUrl.value) return
  try {
    if (navigator.clipboard && window.isSecureContext) await navigator.clipboard.writeText(tvShareUrl.value)
    else fallbackCopy(tvShareUrl.value)
    notify('投屏链接已复制，可在电视浏览器直接打开')
  } catch (e) {
    // 复制失败时保留输入框完整链接，便于手动选择，不静默假装成功
    notify('自动复制失败，请选中输入框中的链接手动复制')
  }
}

const resetTvShareToken = async () => {
  if (tvShareResetting.value) return
  if (!window.confirm('重置后旧投屏链接立即失效，电视需要重新打开新链接。确认重置？')) return
  tvShareResetting.value = true
  try {
    const data = await tvShareApi.resetLink()
    tvShareUrl.value = data?.shareUrl || ''
    notify('投屏码已重置，请复制新链接')
  } catch (e) {
    notify(e.message)
  } finally {
    tvShareResetting.value = false
  }
}

const loadPoints = async () => {
  try {
    const rules = await pointsApi.rules()
    pointsRules.checkin = rules?.checkin ?? 5
    pointsRules.homework = rules?.homework ?? 3
    pointsRules.activity = rules?.activity ?? 10
  } catch (e) { /* 无权限时忽略，积分卡片按默认值展示 */ }
  try {
    goodsList.value = (await pointsApi.goods({ all: true })) || []
  } catch (e) {
    goodsList.value = []
  }
}

const savePointsRules = async () => {
  pointsSaving.value = true
  try {
    const data = await pointsApi.saveRules({ ...pointsRules })
    pointsRules.checkin = data.checkin
    pointsRules.homework = data.homework
    pointsRules.activity = data.activity
    notify('积分规则已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    pointsSaving.value = false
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

const load = async () => {
  try {
    applySettings(await api.settings())
  } catch (e) {
    notify(e.message)
  }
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

const save = async () => {
  // 前端先做范围校验：非法值不发请求，就地提示，避免服务端静默夹取后再“保存成功”
  if (!validateSettings()) {
    notify('有字段超出允许范围，请先修正标红项')
    return
  }
  saving.value = true
  saveNotice.value = ''
  serverWarnings.value = []
  try {
    const data = await api.saveSettings({ ...form })
    // 以服务端返回的实际生效值回填，保证页面显示与真正落库一致
    applySettings(data)
    serverWarnings.value = Array.isArray(data.warnings) ? data.warnings : []
    const now = new Date().toLocaleString('zh-CN', { hour12: false })
    if (serverWarnings.value.length) {
      // 服务端仍做了修正时必须写明“已按 X 保存”，不能只提示成功
      saveNotice.value = `设置已保存 · ${now}；其中 ${serverWarnings.value.length} 项按服务端规则调整：`
        + serverWarnings.value.map((item) => item.message).join('；')
    } else {
      saveNotice.value = `设置已保存 · ${now}`
    }
    notify(serverWarnings.value.length ? '设置已保存（含服务端调整）' : '设置已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    saving.value = false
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

onMounted(async () => {
  await load()
  await loadPoints()
  await Promise.all([loadRedemptions(), loadTvShareLink()])
  // 支付 / 合同模板是独立卡片：读取失败只在本卡片提示，不阻塞其他设置
  await Promise.all([loadPaymentConfig(), loadV3Config(), loadContractTemplate()])
  try {
    members.value = await api.members()
  } catch (e) { /* 成员列表加载失败时仍可保存校区 */ }
  await loadPermissions()
  await loadActionPerms()
})

// ===== 角色与权限：菜单可见性、导出开关与家长手机号脱敏 =====
const permRoles = ref({})
const permMenus = ref([])
const permRole = ref('SALES')
const newRole = ref('')
const permSaving = ref(false)
const permForm = reactive({ menus: [], export: true, studentPhone: true, builtin: false, custom: false })

const permHint = computed(() => {
  if (permForm.builtin) {
    return '校长 / 平台管理员不可编辑'
  }
  const menuText = permForm.menus.length ? `限定 ${permForm.menus.length} 个菜单` : '菜单不限制'
  return `${menuText} · 导出${permForm.export ? '允许' : '禁止'} · 家长手机号${permForm.studentPhone ? '明文' : '脱敏'}`
})

// 切换角色时把表单同步成该角色已保存的配置
const applyRole = () => {
  const config = permRoles.value[permRole.value]
  if (!config) return
  permForm.menus = [...(config.menus || [])]
  permForm.export = config.export !== false
  permForm.studentPhone = (config.fields || {}).studentPhone !== false
  permForm.builtin = Boolean(config.builtin)
  permForm.custom = Boolean(config.custom)
}

watch(permRole, applyRole)

// permission.edit 属于需原因动作：保存 / 删除角色前统一收集，取消则中止
const askPermissionReason = (defaultText) => {
  const value = window.prompt('请填写本次修改权限的原因（不少于 5 个字）', defaultText)
  if (value == null) return null
  if (value.trim().length < 5) {
    notify('修改权限的原因不少于 5 个字')
    return null
  }
  return value.trim()
}

const loadPermissions = async () => {
  try {
    const data = await permissionApi.get()
    if (!data || !data.roles) return
    permRoles.value = data.roles
    permMenus.value = data.menus || []
    if (!permRoles.value[permRole.value]) {
      permRole.value = Object.keys(permRoles.value)[0] || 'SALES'
    }
    applyRole()
  } catch (e) { /* 权限接口异常时不影响其他设置项 */ }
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
  const reason = askPermissionReason('新增自建角色')
  if (!reason) return
  permSaving.value = true
  try {
    const data = await permissionApi.save({
      role, label: role, menus: [], export: true, fields: { studentPhone: true }
    }, reason)
    permRoles.value = data.roles || permRoles.value
    permMenus.value = data.menus || permMenus.value
    permRole.value = role
    newRole.value = ''
    applyRole()
    notify('角色已新增，勾选菜单后保存即可生效')
  } catch (e) {
    notify(e.message)
  } finally {
    permSaving.value = false
  }
}

const savePermission = async () => {
  if (permForm.builtin) {
    notify('校长与平台管理员始终全量，无需保存')
    return
  }
  const reason = askPermissionReason('调整角色菜单与字段权限')
  if (!reason) return
  permSaving.value = true
  try {
    const current = permRoles.value[permRole.value] || {}
    const data = await permissionApi.save({
      role: permRole.value,
      label: current.label,
      menus: permForm.menus,
      export: permForm.export,
      fields: { studentPhone: permForm.studentPhone }
    }, reason)
    permRoles.value = data.roles || permRoles.value
    permMenus.value = data.menus || permMenus.value
    applyRole()
    notify('角色权限已保存')
  } catch (e) {
    notify(e.message)
  } finally {
    permSaving.value = false
  }
}

const removeRole = async () => {
  if (!window.confirm(`删除角色「${permRole.value}」的权限配置？删除后该角色恢复默认权限。`)) return
  const reason = askPermissionReason('删除自建角色权限配置')
  if (!reason) return
  permSaving.value = true
  try {
    const data = await permissionApi.remove(permRole.value, reason)
    permRoles.value = data.roles || {}
    permRole.value = 'SALES'
    applyRole()
    notify('角色已删除')
  } catch (e) {
    notify(e.message)
  } finally {
    permSaving.value = false
  }
}
// ===== 操作权限（动作级）：按模块分组的动作矩阵 + LOG/DENY 灰度 =====
const actionMatrix = ref({ actions: [], roles: [], roleLabels: {}, enforce: 'LOG' })
const actionRole = ref('SALES')
const actionDraft = reactive({})
const actionSaving = ref(false)
const actionLogs = ref([])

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
  for (const action of actionMatrix.value.actions || []) {
    actionDraft[action.code] = Boolean((action.roles || {})[actionRole.value])
  }
}

const pickActionRole = (role) => {
  actionRole.value = role
  applyActionRole()
}

const loadActionPerms = async () => {
  try {
    const data = await actionPermApi.get()
    if (!data || !data.actions) return
    actionMatrix.value = { ...actionMatrix.value, ...data }
    const roles = data.roles || []
    if (!roles.includes(actionRole.value)) actionRole.value = roles[0] || 'SALES'
    applyActionRole()
  } catch (e) { /* 动作权限接口异常时不影响其他设置项 */ }
}

const saveActionPerms = async () => {
  const reason = askPermissionReason('调整动作权限矩阵')
  if (!reason) return
  actionSaving.value = true
  try {
    const data = await actionPermApi.save({
      role: actionRole.value,
      enforce: actionMatrix.value.enforce,
      actions: { ...actionDraft }
    }, reason)
    actionMatrix.value = { ...actionMatrix.value, ...data }
    applyActionRole()
    await auth.refresh()
    notify(`动作权限已保存（${actionMatrix.value.enforce === 'DENY' ? 'DENY 拦截' : 'LOG 只记录'}），刷新后按钮显隐同步`)
  } catch (e) {
    notify(e.message)
  } finally {
    actionSaving.value = false
  }
}

const loadActionLogs = async () => {
  try {
    actionLogs.value = await actionPermApi.logs(20)
  } catch (e) {
    notify(e.message)
  }
}
</script>

<style scoped>
.save-notice { display: flex; align-items: flex-start; gap: 10px; margin: 12px 0 0; padding: 10px 13px; border-radius: var(--r-sm); background: var(--jade-soft, #EDF5F0); border-left: 2px solid var(--pine); color: var(--ink-1); font-size: 12.5px; line-height: 1.6; }
.save-notice.is-warn { background: var(--amber-soft, #FDF6E7); border-left-color: var(--amber, #A97417); }
.save-notice span { flex: 1; min-width: 0; }
.save-notice-close { flex: none; border: 0; background: transparent; color: var(--ink-3); font-size: 16px; line-height: 1; cursor: pointer; }
.field-error { margin-top: 4px; color: var(--cinnabar); font-size: 12px; }
.field-warning { margin-top: 4px; color: var(--amber, #A97417); font-size: 12px; }
.input-invalid { border-color: var(--cinnabar) !important; }
.clear-flag { display: inline-flex; align-items: center; gap: 6px; margin-top: 6px; color: var(--ink-2); font-size: 12px; }
.rule-preview { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; margin-top: 16px; }
.rule-item { background: #FBF8EF; border: 1px solid var(--line); border-radius: var(--r-sm); padding: 12px 14px; display: flex; flex-direction: column; gap: 3px; }
.rule-item b { font-family: var(--num); font-size: 21px; color: var(--pine-deep); }
.rule-item span { font-size: 11.5px; color: var(--ink-3); }
.link-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 10px; margin-top: 12px; }
.link-card { text-align: left; border: 1px solid var(--line); background: #fff; border-radius: var(--r-sm); padding: 12px 13px; display: flex; flex-direction: column; gap: 4px; }
.link-card:hover { border-color: var(--pine); }
.link-card b { font-size: 13px; color: var(--pine-deep); }
.link-card span { font-size: 11.5px; color: var(--ink-3); }
.asr-result { margin-top: 10px; background: var(--jade-soft); border-radius: var(--r-sm); padding: 10px 12px; display: flex; flex-direction: column; gap: 3px; }
.asr-result b { color: var(--pine-deep); line-height: 1.5; }
.asr-result.bad { background: var(--cinnabar-soft); }
.asr-result.bad b { color: #8B3A26; }
.role-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.perm-switches { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.perm-menus { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 6px 10px; margin-top: 10px; max-height: 320px; overflow-y: auto; }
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

@media (max-width: 860px) {
  .rule-preview { grid-template-columns: 1fr; }
  .link-grid { grid-template-columns: 1fr; }
  .role-grid, .perm-switches { grid-template-columns: 1fr; }
  .perm-menus { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .pay-grid { grid-template-columns: 1fr; }
}
</style>
