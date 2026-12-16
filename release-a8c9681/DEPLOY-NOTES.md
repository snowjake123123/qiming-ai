# 本轮发布说明：校区级多商户收款 + 微信支付 APIv3 / 日结对账 + 消息触达 + UI 复查修复

## 1. 提交与基线

| 项 | 值 |
|---|---|
| 分支 | `feature/edu-payment-messaging-2026-12` |
| 本轮目标 commit | `COMMIT_SHA` feat(pay): 支付配置改校区级多商户，下单/回调/退款/对账按校区分账 |
| 上一目标 commit | `a8c9681` fix(contract): 作废原因校验下放控制器以兼容 JSON body；改期备注替换全部座位片段 |
| 更早目标 commit | `83fcf31` fix(contract): 作废接口兼容 query/form 与 JSON 调用，商城改期同步备注座位 |
| 更早目标 commit | `ecbc80a` fix(ui): UI 复查 8 项（已在 bundle 内） |
| 基线 commit | `c75ab4e` fix(scope): 修复 P0/P1 评审问题（上一轮交付） |
| PR | #3 已合入 `master`（`9981016`）；本轮改动仍在同一分支，需另开 PR 复验 |
| 构建 | 后端 `mvn -DskipTests package` 通过；前端 `npm run build` 通过 |

分支内提交（自基线起）：

| commit | 内容 |
|---|---|
| `0cdd728` | feat(pay)：微信支付 APIv3 + 异步退款 + 日结对账（规格第一节） |
| `a1e0618` | fix(regression)：D-01/02/03/05/07 回归修复 |
| `7816b6e` | merge：合并整改分支回归修复 |
| `e140d3a` | feat(msg)：消息触达（规格第二节）阿里云短信 + 服务号模板消息 + 站内信 |
| `ecbc80a` | fix(ui)：UI 复查 8 项（7-1 / 13-1 / 4-2 / 月结 / 撤销审批人 / 商城余位 / 座位配色 / 学员口径） |
| `afb9f2a` | chore：工作区同步（仅验收截图，可忽略） |
| `83fcf31` | fix(contract)：作废接口兼容 query/form 与 JSON 调用；商城改期同步备注座位号（REG-01 / P3） |
| `c76dc87` | chore：工作区同步（仅验收截图，可忽略） |
| `a8c9681` | fix(contract)：作废原因校验下放控制器兼容 JSON body；改期备注替换全部座位片段（REG-01b / P3） |

`git bundle verify` 结果：`这个归档包记录一个完整历史`，含 `refs/heads/feature/edu-payment-messaging-2026-12` → `HEAD=afb9f2a`（其父为 `ecbc80a`）、`refs/heads/master` → `02f4680`、`refs/remotes/origin/master` → `c4a96c5`、`refs/remotes/origin/feature/edu-remediation-2026-12` → `2a313e5`。临时目录 `git clone` 验证通过：非 shallow，`ecbc80a`、基线 `02f4680`、`6d26f36` 对象齐全。

本次只提供增量补丁，不重打 bundle：
- `0002-reg01-p3.patch` = `git format-patch -1 83fcf31 --stdout`，基于 `afb9f2a`，`git am` 后得到 `83fcf31`；`sha256 5a51dc0416a00d9b76cb6fafbdbe2752cf04eef3b89c2bb9a1cb7d6fae700f2a`，大小 6544 字节。
- `0003-reg01b-p3.patch` = `git format-patch -1 a8c9681 --stdout`，基于 `83fcf31`（`c76dc87` 仅截图，源码树等价），`git apply --check` / `git am` 已在 `83fcf31` 上验证通过；`sha256 cfcd7480cfafe33908cf091db7075f29ec811d1d4bae83da525874dc197799ae`，大小 4991 字节。

## 2. 变更清单

### 支付与对账（0cdd728）

- 新增 `WechatPayV3Client`（APIv3 签名、下单、查单、关单、退款、退款查询、下载账单、平台证书校验）。
- 新增 `PayOrderService` / `PayRefundService` / `PayReconcileService` / `PayAlertService` / `PayConfigService`。
- 新增 `PayController`（下单/查单/关单）、`PayNotifyController`（支付/退款回调，验签 + 幂等）、`PayReconcileController`（日结、差异处理、冲正）。
- 新增 `PayCompensateJob`（支付超时补偿）、`PayReconcileJob`（默认凌晨日结，cron 可配）。
- 新增 4 张表：`pay_order`（一次支付尝试一行，`out_trade_no` / `transaction_id` 唯一）、`pay_refund`（与 `edu_refund` 一对一）、`pay_reconcile_batch`（`org_id+bill_date+bill_type` 唯一）、`pay_reconcile_diff`（五类差异与处理留痕）；`edu_refund` 增加 `refund_time`、`refund_channel`。
- 新增页面 `views/pc/PayReconcile.vue`（对账差异处理与冲正）。

### 消息触达（e140d3a）

- 新增 `MessageService`：统一发送入口 `sendByBiz`，渠道链「服务号模板消息 → 阿里云短信 → 站内信」；12 条内置模板；一次性通知按 `refType+refId+templateCode` 24 小时幂等；短信按「手机号+模板」日 1 周 3、全局 60 条/分钟；静默时段 21:00–08:00 顺延至 08:30；失败退避重试 3 次；交易类通知（`strong=1`）不可退订。
- 新增 `MsgController`：模板管理、渠道配置（密钥 AES-GCM 落库、接口只回显掩码）、站内信收件箱/已读、退订。
- 新增 `MsgReminderJob`：待签到、续费到期、欠费、合同待签、未点名等提醒的定时生成。
- 新增 4 张表：`msg_template`（`org_id=0` 为平台内置）、`msg_send_log`（一次渠道尝试一行）、`msg_config`（`org_id+channel` 唯一）、`msg_optout`。
- 新增页面 `views/pc/MessageCenter.vue`（模板/渠道/发送日志）、`views/mobile/MobileMessages.vue`（家长站内信）。

### UI 复查修复（ecbc80a）

- 7-1 订单详情抽屉：代签登记 / 重签 / 作废 / 补发课时四个入口均可打开、可输入（复验无遮挡）。
- 13-1 续费行：`dueDate` 与剩余天数统一取学员当前报名有效期 `enrollEndDate`，任务快照仅在学员缺失时兜底。
- 4-2 待审批撤销：隐藏「补发课时」，独立展示「已有待审批撤销单，暂不能重复发起」。
- 月结页：已锁定月隐藏「锁定该月」；文案去掉“不可逆”；日志操作人显示姓名，快照 JSON 折叠。
- 赠课撤销记录：审批人显示姓名（后端补 `appliedByName` / `reviewedByName`）。
- 商城报名：提交成功（含线下待收款锁座）后立即刷新课程卡与班期余位。
- 座位图：已售灰 / 锁定琥珀 / 停用红+删除线，商城与后台均补图例。
- 学员列表：页头按状态分项计数（各分项之和等于总数），状态下拉新增续费风险 / 休学 / 结业。

### 作废接口与改期备注修复（83fcf31）

- `ContractController.voidPost`（REG-01）：去掉 `@RequestBody(required=false) Map`，不再要求解析请求体，修复前端 `application/x-www-form-urlencoded`、无 body 时作废返回 500 的问题。
  - 原因优先取 query `reason`（与 `@RequireAction` 动作权限拦截器同源，作废原因仍必填并写入合同与事件）。
  - 兼容历史调用：仅当 `Content-Type: application/json` 时兜底读取 body 中的 `reason`，读不到按未传处理。
  - 前端 `api/contract.js` 保持不变（`POST /contracts/{id}/void?reason=...`，无 body）。
- `ShopSeatService.changeSession`（P3）：改期成功后订单备注同步三段信息——班期标记 `#s{id}#`、班期名、末尾「座位 xxx」；新增 `replaceSeatText`，历史备注无座位文本时按报名格式补齐，不再残留原座位号。
  - 例：`商城选座报名 #c1# #s2# 班期「目标班期」座位 B01` → 改期后 `... #s1# 班期「原班期」座位 A01`。

### 作废原因校验下放与改期备注全量替换（a8c9681）

- REG-01b `ActionPermissionService`：`contract.void` 从拦截器「强制原因」名单移除。原因：`@RequireAction` 拦截器只从 query 读 reason，JSON body 里的原因会在进入 Controller 前被判 `4001`，`jsonReason()` 兜底没有机会执行；而作废接口需要同时兼容 query 与 JSON body 两种历史调用。
- REG-01b `ContractController.voidPost`：原因校验下放到 Controller——先取 query `reason`，为空时再解析 JSON body，两者都没有或不足 5 字统一抛 `4001 请填写操作原因（不少于 5 个字）`；两种形态均返回 200，审计原因照常写入合同字段与合同事件。
- P3 `ShopSeatService.replaceSeatText`：正则由「仅末尾锚定」改为匹配全部「座位 xxx」片段，`replaceAll` 替换为新座位。含退款追加文案等第二段座位的历史单，改期后不再残留旧座位号（验证：`座位 A01；改期差额退费申请已提交，座位 A01 待审批` → 两段均变为 `B01`）。

### 校区级多商户收款（COMMIT_SHA）

背景：多校区共用总部商户号收款会被认定为「二清」。本轮把支付配置、支付单、退款与对账全部下沉到校区维度，每个校区独立商户号收款。

- 新增表 `pay_campus_config`（唯一键 `(org_id, campus_id)`，`campus_id = 0` 为总部），承载 14 项 APIv3 参数 + 线下收款 / 本地 mock 开关；私钥与 APIv3 密钥仍只写不读、掩码回显。
- `PayCampusConfigMigration`（@Order 74）：历史 `org_setting.pay.wechat.*` 原样迁到总部校区（幂等，已有总部记录不覆盖）；其他校区无记录即在线支付关闭；`pay_order` / `pay_refund` / `pay_reconcile_batch` / `pay_reconcile_diff` 增加 `campus_id`、`mch_id`，旧数据回填总部。
- 下单：按「订单 campus_id → 学员 campus_id → 总部」解析校区，用该校区配置预下单；校区未配置或未启用返回 `400 PAY_DISABLED`（线下收款不受影响）；`pay_order` 落 `campus_id` 与 `mch_id`。
- 回调：逐个校区配置验签解密，解密后的 `mchid` 必须与该校区配置一致才认领；与支付单 `mch_id` 不一致直接拒绝入账并记差异。
- 退款：取原支付单所属校区配置；原支付单 `mch_id` 与当前配置不一致时拒绝，禁止跨商户退款；`pay_refund` 落 `campus_id` / `mch_id`。
- 对账：批次唯一键改为 `(org_id, campus_id, bill_date, bill_type)`，账单按校区商户号分别下载；差异、补单、冲正、关批、CSV 导出均按校区隔离，补单目标订单校区不符直接拒绝；日结任务按校区 cron 分别执行。
- 配置页：校区下拉切换、逐校区「自检」、一键「从总部复制」；未配置校区显示提示并可单独保存。收银台按订单所属校区显示可用通道。对账页增加校区筛选与校区 / 商户号列，「立即对账」必须选定校区。
- mock：支持多校区多商户。`/api/pay/mock/notify` 可传 `mchid` 模拟商户号错配；账单注入可指定 `campusId`。

## 3. 构建与启动

```bash
# 后端（JDK 17 + Maven 3.9，离线仓库按环境替换）
export JAVA_HOME=/path/to/jdk-17
export PATH=$JAVA_HOME/bin:/path/to/maven/bin:$PATH
cd backend
mvn -q -o -Dmaven.repo.local=/path/to/m2repo -DskipTests package
# 生产必须设置 APP_SECRET_KEY（支付/短信密钥的 AES-GCM 主密钥，缺失时无法解密已保存密钥）
export APP_SECRET_KEY='<32 字节以上随机串>'
java -jar target/qiming-ai-backend-1.0.0.jar --spring.profiles.active=prod

# 前端
cd frontend
npm ci && npm run build      # 产物在 dist/，由网关或静态服务器托管
```

本地联调开关（只允许非生产 profile，代码内已限制 `localProfile()`）：

- `--qiming.payment.mock-enabled=true`：仅在本地/测试 profile 生效，生产包即使机构配置误开也无效。
- `--qiming.msg.mock-enabled=true`：消息模拟发送，不真正调用服务号/短信。

## 4. 迁移清单（到 @Order 74）

启动时自动执行（`ApplicationRunner`），幂等；无 Redis 依赖。升级顺序：先跑后端（自动建表/补列/播种模板）→ 再发布前端静态资源。

| 迁移 | 类型 | 说明 | 回滚 |
|---|---|---|---|
| `PayCampusConfigMigration`（@Order 74，本轮新增） | 建表 + 补列 + 数据 | 建 `pay_campus_config`；`pay_order` / `pay_refund` / `pay_reconcile_batch` / `pay_reconcile_diff` 增加 `campus_id`、`mch_id`；批次唯一键改 `(org_id, campus_id, bill_date, bill_type)`；历史 `org_setting.pay.*` 迁到总部校区，旧数据回填 `campus_id=0` | 见第 7 节 |
| `PayV3SchemaMigration`（@Order 72，本轮新增） | 建表 + 补列 | 建 `pay_order`、`pay_refund`、`pay_reconcile_batch`、`pay_reconcile_diff`；`edu_refund` 增加 `refund_time`、`refund_channel`；建唯一/普通索引（`uk_pay_out_trade_no`、`uk_pay_transaction_id`、`uk_pay_out_refund_no`、`uk_pay_reconcile` 等） | 见第 7 节 DROP 语句 |
| `MsgSchemaMigration`（@Order 73，本轮新增） | 建表 + 播种 | 建 `msg_template`、`msg_send_log`、`msg_config`、`msg_optout`；播种 12 条内置模板（`org_id=0`，按 code 判重不覆盖机构自定义） | 见第 7 节 DROP 语句 |
| `ReportScopeSchemaMigration`（@Order 71，已合并） | 数据 | 放开历史上未被人为保存过的 `SALES | order.export = 0`；管理员保存过的不覆盖 | `UPDATE sys_action_perm SET allowed=0 WHERE role='SALES' AND action_code='order.export'` |
| `ShopSeatSchemaMigration`（@Order 70，已合并） | 建表/补列 | 班期选座、锁座与停用座位 | 无需回滚（保留数据） |
| `ActionPermissionSchemaMigration`（@Order 66，已合并） | 字典 | 按 `action_code` upsert 动作字典与默认角色 | 无需回滚 |
| `GiftBackfillSchemaMigration`（@Order 68）、`ContractNumberSchemaMigration`（@Order 67）、`OrderPricingNoteSchemaMigration`（@Order 65）、`MonthCloseSchemaMigration`（@Order 64）、`ContractStateMachineMigration`（@Order 64）、`ZeroOrderClassificationMigration`（@Order 62）、`OrderPricingSchemaMigration`（@Order 60） | 已有 | 上一轮及更早交付，启动自动补齐 | 无需回滚 |

本轮新增动作权限码（灰度首周建议 `LOG`）：`pay.config`、`pay.reconcile`、`pay.reverse`、`msg.config`、`msg.template`、`msg.send`、`msg.view`；默认角色见权限矩阵。

## 5. 配置项

### 5.1 通用

| 配置 | 说明 |
|---|---|
| `APP_SECRET_KEY`（环境变量） | 支付私钥、APIv3 密钥、短信 AccessKeySecret 的 AES-GCM 主密钥；生产必填且不得入库/入仓 |
| `JWT_SECRET`、`DB_*`、`PUBLIC_BASE_URL` | 沿用既有配置 |

### 5.2 微信支付（校区级，落 `pay_campus_config`，唯一键 `(org_id, campus_id)`）

每个校区一行，`campus_id = 0` 为总部；`campus_id > 0` 对应 `sys_campus.id`。历史 `org_setting.pay.wechat.*` 由迁移自动搬到总部，其他校区默认未配置（在线支付关闭）。

| 字段 / 环境变量 | 说明 |
|---|---|
| `enabled` | 该校区在线支付开关；关闭或未配置时下单返回 `PAY_DISABLED`，线下收款不受影响 |
| `app_id` / `mch_id` | 该校区公众号 AppID 与微信商户号；同一商户号只能绑定一个校区 |
| `serial_no` | 商户证书序列号 |
| `private_key`（AES-GCM 密文） | 商户 API 私钥，只写不读；仅总部支持 `PAY_WECHAT_PRIVATE_KEY` / `_PATH` 环境变量注入 |
| `api_v3_key`（AES-GCM 密文） | APIv3 密钥（32 字节），只写不读；仅总部支持 `PAY_WECHAT_API_V3_KEY` 环境变量注入 |
| `platform_cert` | 微信支付平台证书 / 公钥 PEM，回调验签用 |
| `notify_url` / `refund_notify_url` | 支付 / 退款回调公网地址（可各校区不同，也可共用同一入口） |
| `h5_domain` / `brand_name` | H5 授权域名与收银台商户简称 |
| `reconcile_enabled` / `reconcile_cron` | 该校区自动日结开关与执行时间（默认 `0 0 10 * * ?`） |
| `offline_enabled` | 线下收款开关（与在线支付独立） |
| `mock_enabled` | 仅本地 profile 生效的模拟支付开关 |

> 环境变量 `PAY_WECHAT_APP_ID` / `PAY_WECHAT_MCH_ID` / `PAY_WECHAT_SERIAL_NO` / `PAY_WECHAT_NOTIFY_URL` / `PAY_WECHAT_REFUND_NOTIFY_URL` 只对总部（campus_id=0）生效；多校区必须在前端逐校区保存各自的商户参数，避免共用同一把密钥。
>
> 页面保存时密钥留空 = 保持原值；「从总部复制」会把总部 14 项参数（含密钥密文）复制到目标校区，复制后请务必改成该校区自己的商户号再启用。

上线后需在「设置 → 微信支付 APIv3」逐校区确认「已配置 / 可下单」状态（接口只回显掩码），不要在前端日志/浏览器控制台打印密钥。

### 5.3 消息触达（消息中心 → 渠道配置，落 `msg_config.config_json`，密钥加密）

| 渠道 | 配置项 |
|---|---|
| 阿里云短信 `SMS` | `enabled`、`accessKeyId`、`accessKeySecret`（密文）、`signName`、模板 code 映射（12 条内置）、`quietStart=21:00`、`quietEnd=08:00`、`deferTo=08:30`、`ratePerMinute=60`、`mock` / `mockFail`（仅本地） |
| 服务号模板消息 `WECHAT_MP` | `enabled`、`appId`、`appSecret`（密文）、模板 ID 映射、跳转域名 |
| 站内信 `INBOX` | 无需第三方配置，默认可用 |

内置 12 条模板：`ENROLL_SUCCESS`、`LESSON_REMIND`、`RENEW_EXPIRE`、`REFUND_DONE`、`CONTRACT_SIGN`、`PAYROLL_PAID`、`GIFT_RECEIVED`、`ARREARS_REMIND`、`MAKEUP_NOTICE`、`LESSON_MISSED`、`REFUND_FAILED`、`RECONCILE_DIFF`。`strong=1` 为交易类（不可退订），`marketing=1` 为营销类（可退订）。

## 6. 上线自查 SQL

```sql
-- 1) 支付四表与消息四表是否建好（应各 4 行）
SELECT table_name FROM information_schema.tables
 WHERE table_schema = DATABASE()
   AND table_name IN ('pay_order','pay_refund','pay_reconcile_batch','pay_reconcile_diff',
                      'msg_template','msg_send_log','msg_config','msg_optout');

-- 2) 支付单状态分布（上线后应看到 SUCCESS / NOTPAY / CLOSED 等）
SELECT status, COUNT(*) FROM pay_order GROUP BY status;
SELECT channel, status, COUNT(*) FROM pay_refund GROUP BY channel, status;

-- 3) 回调幂等：out_trade_no / transaction_id / out_refund_no 不应重复
SELECT out_trade_no, COUNT(*) c FROM pay_order GROUP BY out_trade_no HAVING c > 1;
SELECT transaction_id, COUNT(*) c FROM pay_order WHERE transaction_id IS NOT NULL
 GROUP BY transaction_id HAVING c > 1;
SELECT out_refund_no, COUNT(*) c FROM pay_refund GROUP BY out_refund_no HAVING c > 1;

-- 4) 日结对账批次与未处理差异（按校区）
SELECT campus_id, bill_date, bill_type, total_count, local_count, diff_count, status
  FROM pay_reconcile_batch ORDER BY bill_date DESC, campus_id LIMIT 14;
SELECT campus_id, diff_type, status, COUNT(*) FROM pay_reconcile_diff
 GROUP BY campus_id, diff_type, status;

-- 4.1) 校区支付配置总览：每个校区是否配置、是否启用、商户号是否重复
SELECT c.campus_id,
       CASE WHEN c.campus_id = 0 THEN '总部' ELSE IFNULL(s.name, CONCAT('校区#', c.campus_id)) END AS campus_name,
       c.enabled, c.reconcile_enabled, c.mch_id,
       CASE WHEN c.private_key IS NULL OR c.private_key = '' THEN 0 ELSE 1 END AS has_private_key,
       CASE WHEN c.api_v3_key IS NULL OR c.api_v3_key = '' THEN 0 ELSE 1 END AS has_api_v3_key
  FROM pay_campus_config c
  LEFT JOIN sys_campus s ON s.id = c.campus_id
 WHERE c.org_id = ?  -- 替换为实际机构 id
 ORDER BY c.campus_id;

-- 4.2) 按校区枚举「在线支付未配置 / 未启用」的校区（上线前必须为空，或确认该校区只走线下）
--     总部（campus_id=0）没有记录也视为未配置
SELECT s.id AS campus_id, s.name AS campus_name,
       CASE WHEN c.id IS NULL THEN '未配置' ELSE '已配置未启用' END AS problem
  FROM sys_campus s
  LEFT JOIN pay_campus_config c
         ON c.org_id = s.org_id AND c.campus_id = s.id
 WHERE s.org_id = ?  -- 替换为实际机构 id
   AND s.status = 'ACTIVE'
   AND (c.id IS NULL OR c.enabled <> '1');
-- 总部单独检查
SELECT CASE WHEN COUNT(*) = 0 THEN '总部未配置' ELSE '总部已配置' END AS hq_status
  FROM pay_campus_config WHERE org_id = ? AND campus_id = 0;

-- 4.3) 同一商户号被多个校区绑定（必须为空，否则会串商户）
SELECT mch_id, COUNT(*) c, GROUP_CONCAT(campus_id) campuses
  FROM pay_campus_config WHERE mch_id IS NOT NULL AND mch_id <> ''
 GROUP BY mch_id HAVING c > 1;

-- 4.4) 支付单 / 退款单校区与商户号分布（核对是否落到正确校区）
SELECT campus_id, mch_id, status, COUNT(*) FROM pay_order GROUP BY campus_id, mch_id, status;
SELECT campus_id, mch_id, status, COUNT(*) FROM pay_refund GROUP BY campus_id, mch_id, status;

-- 5) 消息模板：平台内置应 12 条，机构自定义另行统计
SELECT COUNT(*) AS builtin FROM msg_template WHERE org_id = 0;
SELECT code, channel, channels, enabled, strong, marketing FROM msg_template
 WHERE org_id = 0 ORDER BY id;

-- 6) 渠道配置是否启用（config_json 为密文，勿在工单/日志中展开）
SELECT org_id, channel, enabled, updated_at FROM msg_config ORDER BY org_id, channel;

-- 7) 发送日志：失败、重试与静默顺延观察
SELECT status, COUNT(*) FROM msg_send_log GROUP BY status;
SELECT id, template_code, channel, status, retry_count, error_code, next_retry_at, created_at
  FROM msg_send_log WHERE status IN ('FAILED','PENDING') ORDER BY id DESC LIMIT 30;
-- 交易类通知 24h 幂等：同一业务事件同一模板不应重复成功
SELECT ref_type, ref_id, template_code, COUNT(*) c FROM msg_send_log
 WHERE status = 'SENT' AND created_at >= NOW() - INTERVAL 1 DAY
 GROUP BY ref_type, ref_id, template_code HAVING c > 1;

-- 8) 退订与站内信未读
SELECT receiver_type, COUNT(*) FROM msg_optout GROUP BY receiver_type;
SELECT COUNT(*) FROM msg_send_log WHERE channel = 'INBOX' AND read_at IS NULL;

-- 9) 动作权限灰度（首周建议 LOG）
SELECT org_id, setting_key, setting_value FROM org_setting
 WHERE setting_key = 'security_action_enforce';
SELECT role, action_code, allowed FROM sys_action_perm
 WHERE action_code IN ('pay.config','pay.reconcile','pay.reverse','msg.config','msg.template','msg.send','msg.view')
 ORDER BY action_code, role;

-- 10) 退费表新增列（异步退款回写）
SELECT refund_time, refund_channel FROM edu_refund ORDER BY id DESC LIMIT 5;
```

页面级自查：

1. 收费与课时：开单 → 扫码支付 → 订单状态变已支付、课时到账、商城座位由锁定转已售。
2. 对账页：手动触发日结 → 批次落库、差异分类正确、冲正需填原因且仅 BOSS/FINANCE。
3. 消息中心：12 条模板可见；关闭某渠道后发送自动降级到下一渠道；21:00 后提交短信应顺延，日志 `scheduled_at` 为次日 08:30。
4. 家长端：站内信可收可读；退订营销类后不再收到，交易类通知仍送达。
5. 商城：报名成功后课程卡余位立即刷新；座位图三色与图例一致。
6. 月结：锁定 2026-11 后顶部不再出现「锁定该月」，日志显示操作人姓名、快照默认折叠。

## 7. 回滚方式

```bash
# 代码回滚到本轮基线（不推送、不强制推远端）
git revert --no-edit COMMIT_SHA        # 仅回滚校区级多商户改造（回到机构级单商户）
git revert --no-edit a8c9681          # 仅回滚作废原因校验下放 / 改期备注全量替换
git revert --no-edit 83fcf31          # 仅回滚作废接口 / 改期备注修复
git revert --no-edit ecbc80a          # 仅回滚 UI 修复
git revert --no-edit e140d3a 0cdd728  # 如需连同消息/支付一起回退
# 或直接切回基线 c75ab4e 重新构建发布
```

配置级回滚（无需改代码，推荐优先使用）：

- 关闭某校区在线支付：`UPDATE pay_campus_config SET enabled='0' WHERE org_id=? AND campus_id=?`（线下收款 `offline_enabled` 不受影响）。
- 回退到机构级老配置：总部行 `campus_id=0` 保留着迁移来的历史参数，把其他校区 `enabled=0` 即可。
- 关闭日结：`UPDATE pay_campus_config SET reconcile_enabled='0' WHERE org_id=?`。
- 动作权限：`security_action_enforce` 切回 `LOG`。

数据回滚（确认不再使用支付/消息功能后人工执行，**会丢数据**）：

```sql
DROP TABLE IF EXISTS pay_campus_config;
ALTER TABLE pay_order DROP COLUMN mch_id, DROP COLUMN campus_id;
ALTER TABLE pay_refund DROP COLUMN mch_id, DROP COLUMN campus_id;
ALTER TABLE pay_reconcile_batch DROP COLUMN mch_id, DROP COLUMN campus_id;
ALTER TABLE pay_reconcile_diff DROP COLUMN mch_id, DROP COLUMN campus_id;
-- 恢复旧唯一键（如仍需按机构 + 日期 + 类型唯一）
DROP INDEX uk_pay_reconcile_campus ON pay_reconcile_batch;
CREATE UNIQUE INDEX uk_pay_reconcile ON pay_reconcile_batch (org_id, bill_date, bill_type);

DROP TABLE IF EXISTS pay_reconcile_diff;
DROP TABLE IF EXISTS pay_reconcile_batch;
DROP TABLE IF EXISTS pay_refund;
DROP TABLE IF EXISTS pay_order;
ALTER TABLE edu_refund DROP COLUMN refund_time, DROP COLUMN refund_channel;

DROP TABLE IF EXISTS msg_optout;
DROP TABLE IF EXISTS msg_config;
DROP TABLE IF EXISTS msg_send_log;
DROP TABLE IF EXISTS msg_template;
```

前端回滚：重新发布上一轮 `dist/` 即可；后端接口均为新增，无破坏性变更（旧前端不调用新接口不受影响）。

## 8. 本轮自测记录（H2 演示库）

| 用例 | 结果 |
|---|---|
| 支付下单/回调/查单 | 通过（mock 渠道），`pay_order` 状态流转与幂等键正确 |
| 异步退款 | 通过，`edu_refund.refund_time/refund_channel` 回写 |
| 日结对账 | 通过，五类差异可识别、可处理、可冲正（需原因） |
| 消息 12 模板 / 渠道链 | 通过，服务号→短信→站内信降级；24h 幂等、日 1 周 3、60 条/分钟、21:00–08:00 顺延验证通过 |
| 7-1 抽屉四入口 | 通过（真实点击，弹层可输入无遮挡） |
| 13-1 续费口径 | 通过（到期日/剩余天数/报名到期天数同源） |
| 4-2 待审批撤销 | 通过（隐藏补发按钮 + 提示可见） |
| 月结页 | 通过（已锁定月无锁定按钮、日志姓名、快照折叠） |
| 商城余位 / 座位配色 | 通过（余 12→11；三色 + 图例） |
| 学员列表口径 | 通过（分状态计数可加总，风险可筛选） |
| REG-01 合同作废 | 通过：订单详情点「作废」成功，合同变 VOID，时间线记录原因；接口 form-urlencoded 空 body 与 JSON body 两种形态均 200 |
| REG-01b 双形态复验 | 通过：JSON body 与 query/form 两种形态均 200 且原因落库；都不带原因均 4001；UI 作废路径不回归 |
| P3 改期备注座位 | 通过：后台改期后订单备注班期与座位同步为新值（B01 → A01），无旧座位残留 |
| P3 历史多段座位 | 通过：备注含两段「座位 A01」（含退款追加文案）的历史单改期后两段均为 B01，A01 不残留 |
| 校区级迁移幂等 | 通过：预置 `org_setting.pay.*` → 启动后生成 `pay_campus_config` 总部行（mchId 1900000000）；再次启动不重复插入，其他校区无记录 |
| 两校区支付隔离 | 通过：城东 1900000001 / 西城 1900000002 各自下单→mock 回调 SUCCESS；`pay_order` 的 campus_id、mch_id、金额互不串 |
| 未配置校区 PAY_DISABLED | 通过：北城校区未配置，下单返回 `400 PAY_DISABLED`；线下收款不受影响 |
| 商户号错配回调 | 通过：用西城 mchid 回调城东支付单，返回 400「回调商户号与支付单商户号不一致，已拒绝」，订单未入账并记差异 |
| 退款走原商户 | 通过：两校区退款分别落 `pay_refund.campus_id/mch_id`；把西城支付单 mch_id 篡改为城东后执行退款返回 400「禁止跨商户退款」 |
| 对账分校统计 | 通过：两校区各生成独立批次（mchid 不同）；给西城注入长款后重跑，差异只出现在西城；用城东订单给西城差异补单返回 400「不属于该校区」；城东可关批、西城因未处理差异拒绝关批 |
| 课时 / 金额隔离 | 通过：两校区订单金额分别 1000 / 800，退款 200 / 100 后学员课时包按各自学员独立，未跨学员串账；座位表无跨校区绑定记录 |
| 前端校区切换 | 通过（真实点击）：设置页校区下拉切换 总部/西城/南城/北城，切换后加载对应商户号；「逐校区自检」返回「模拟模式：格式校验通过」 |
| 构建 | 后端 `mvn package` 通过；前端 `npm run build` 通过 |

## 9. 历史交付物

- `0003-reg01b-p3.patch`：`83fcf31 → a8c9681` 增量（REG-01b 作废原因校验下放 + P3 改期备注全量替换），4991 字节，`sha256 cfcd7480cfafe33908cf091db7075f29ec811d1d4bae83da525874dc197799ae`。
- `0002-reg01-p3.patch`：`afb9f2a → 83fcf31` 增量（REG-01 作废接口 + P3 改期备注座位），6544 字节，`sha256 5a51dc0416a00d9b76cb6fafbdbe2752cf04eef3b89c2bb9a1cb7d6fae700f2a`。
- `qiming-ai-feature-edu-remediation-2026-12.bundle`：整改分支 `2a313e5`（report.viewAll 与数据范围收敛），说明见该包对应历史版本。
- `0001-report-viewall-data-scope.patch`、`0001-edu-remediation.patch`：历史增量补丁。
