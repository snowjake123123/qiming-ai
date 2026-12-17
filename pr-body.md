# 线上回归问题修复（UI + 功能，一个 PR）

- 分支：`feature/ui-fix-online-2026-12`
- base：`master`（`0c2102f`）
- 提交：
  - `658d5af` UI 走查 22 项修复（主题只换 token，结构两套主题一致）
  - `32de32a` 线上回归功能问题修复（本 PR 主体）
  - `1c76792` IA 合并：待办 / 消息两个一级入口（第四节）
  - `pr-body.md` 为单独文档提交
- 关联报告：
  - UI：`/trae/shared/agv2_403048c0bfe330bb7f4df6e51c8e4408b1955e13/ui/online-review/online-ui-review-2026-12-16.md`
  - 功能：`/trae/shared/agv2_403048c0bfe330bb7f4df6e51c8e4408b1955e13/online-regression/online-regression-2026-12-16.md`
- 构建：`frontend npm run build` 通过；`backend mvn -DskipTests package` 通过
- 说明：仓库当前没有前后端测试工程，本次用本地 H2 实例做接口级回归（见「验证记录」），未合并、未部署

---

## 一、必修项逐条结果

### 1. D-01【P1】权限 LOG 模式仍 403 —— 已修复

- 根因：`ActionPermissionService.passThroughLegacy()` 在 LOG 模式返回 `false`，旧角色判断继续生效，所以「矩阵只记录」的灰度语义没有落地。
- 修改：LOG 模式恒返回 `true`，`ActionInterceptor` 仍按矩阵写动作日志（`allowed=false`），但不再由旧角色判断抛 4031；DENY 模式保持「矩阵放行才跳过旧判断」。
- 验证：`enforce=LOG` 下 teacher 发起退费 → `200`，同时动作日志 `refund.apply / allowed=false / TEACHER`。
- **LOG 下仍会拒绝的旧逻辑（不属于动作矩阵，保留）**：
  1. 数据范围：老师查看收费/退费台账仍 `403 老师账号无权查看收费与退费数据`（`requireFeeViewRight`，同时决定可见学员范围）。
  2. 报表角色基线：`ScopeService.requireReportView()` 仍返回 `4031`「查看报表」，它同时决定报表数据范围，未纳入动作矩阵灰度。
  3. 报表 PDF 导出：`ReportPdfExportService.requireAction()` 仍返回 `4031`（异步任务没有请求上下文，无法写动作日志）。
  4. 认证 / 租户 / 校区切换：`401`、`4032` 不变；业务状态与参数校验的 `400` 系列不变。
  5. 差异说明：以上 2、3 属于「旧逻辑直接读角色基线」的历史实现，本次不扩大改造范围；如需 LOG 全放行，建议下个迭代把报表查看/导出也接入动作矩阵并补日志。

### 2. D-02【P2】审批中心退费必然 400 —— 已修复

- 后端：`ApprovalController.ReviewRequest` 增加 `refundMethod / refundNo / amount / refundLessons`，透传给 `ApprovalCenterService.reviewRefund`；审批中心通过时未选方式默认 `CASH`（线下），不再返回「请登记退款方式」。
- 前端 `/pc/approvals`：退费通过弹窗新增「实退金额、扣回课时、退款方式（线下现金 / 银行转账 / 微信原路）、退款流水号」；默认线下现金；非现金方式必填流水号；校验失败在弹窗内红字提示，后端报错也回填空格，不再只有一句 toast。
- 验证：审批中心对 PENDING 退费只传 `{approve:true, remark}` → `200 DONE`，退款单落库 `refundMethod=CASH`。

### 3. D-03【P2】admin 账号不可用 —— 已修复并给出替代方案

- 根因：旧 `PlatformAdminInitializer` 用「是否已有 PLATFORM_ADMIN」判断，线上若已存在其他平台账号就永远不创建 `admin`；且旧默认密码是 `admin888`，与登录页「初始密码 123456」不一致。
- 修改：
  - 改为按用户名 `admin` 幂等补齐；缺失时用 `123456` 创建（可用 `qiming.platform-admin.password` 覆盖）。
  - 仅在账号仍使用旧默认密码 `admin888` 时迁移为 `123456`，不覆盖已自定义的密码。
  - 提供显式重置开关 `qiming.platform-admin.reset-password=true`（默认关闭，避免每次启动改密）。
  - 种子数据 `data.sql / data-h2.sql` 补 `admin` 账号（密码 123456）；登录页快捷账号同步为 123456。
- 验证：空库场景日志 `platform admin created: admin / 123456`，`POST /auth/login admin/123456` → `200`；存量库 `admin888` 场景日志 `migrated from legacy admin888`，同样 `200`。
- 替代方案：若生产 `admin` 已被改成未知密码，部署时临时设置 `QIMING_PLATFORM_ADMIN_RESET_PASSWORD=true` 启动一次即可重置为 `123456`（用完移除）；仍不可用时用 `boss` 账号走平台侧功能，平台角色能力 `PLATFORM_ADMIN` 与 `BOSS` 在现有代码中基本重合。

### 4. D-04【P2】课酬重算改写 SUPERSEDED 历史金额 —— 已修复

- 根因：`generate()` 只把 `CONFIRMED` 当历史版本，`SUPERSEDED` 落到「就地更新」分支。
- 修改：`SUPERSEDED` 与 `CONFIRMED` 一样只新建版本；已是 `SUPERSEDED` 的旧记录不再改金额/课时/状态，仅创建 v+1 草稿，`superseded` 计数不重复累加。
- 验证：预置 `id=1 SUPERSEDED amount=700 version=1` → 重算后 `id=1` 仍为 `700`，新增 `id=2 DRAFT 200 version=2`，`created=1 superseded=0`。

### 5. D-05【P2】合同作废后待签待办未关闭 —— 已修复

- 修改：`ContractService.voidContract` / `voidByOrder` 在合同置 `VOID` 后关闭对应 `CONTRACT_SIGN_PENDING` 待办；`resign` 作废旧版本、补充协议被 `SUPERSEDED` 时同样关闭。无登录上下文时操作人留空，不阻断后台/回调流程。
- 验证：插入 `PENDING` 待签待办（refId=2）→ 合同作废 → 待办变 `DONE`（`done_by=1`），`/api/todos?status=PENDING` 不再返回。

### 6. D-06【P3】CSP 拦截内联主题脚本 —— 已修复

- 修改：`index.html` 的内联主题脚本外置为 `frontend/public/theme-boot.js`，通过 `%BASE_URL%theme-boot.js` 在 CSS 前加载；构建产物为同源固定路径，符合 `script-src 'self'`，首帧即写入 `data-theme`，消除每页 CSP error 与弱网闪屏。
- 验证：`dist/index.html` 已无内联 `<script>`，`dist/theme-boot.js` 存在且 dev server 返回 `200`。

### 7. D-07【P3】原因入参契约不一致 —— 已修复

- 修改：原因强制校验从 `ActionInterceptor`（只能读 query）下放到各 Controller，统一支持 query 或 JSON body：
  - 合同重签/代签、课酬冲正/发放、赠课撤销、订单取消、权限保存
  - 月结解锁继续由 `MonthCloseService` 校验（≥10 字），与页面文案一致；已去掉拦截器的 5 字口径
- 验证：`permission.edit` 原因只放 body → `200`；`month-close/2026-11/unlock` 原因只放 body → `200`；缺少原因时仍返回 4001/400 中文提示。
- 已知限制：动作日志的 `reason` 仍只取 query；body 原因会写入业务单据（退费/合同/课酬），但不重复写动作日志。

### 8. D-08【P3】未填原因点击无反馈 —— 已修复

- 根因：`.toast` 的 `z-index: 90` 低于抽屉/弹窗（1000+、2000），提示被遮罩挡住，看起来「没反应」。
- 修改：全局 toast 提升到 `z-index: 4000`；退费审批抽屉的退款方式默认改为线下现金（避免默认微信导致流水号必填 400），原因不足 5 字仍就地提示。
- 验证：样式与逻辑检查；审批抽屉内校验提示现在可见。

### 9. D-09【P3】防锁死静默保留 —— 已修复

- 修改：`save()` 增加防锁死校验：关闭某角色 `permission.edit` / `staff.role` 后，若其余角色都不再拥有则整批 `400` 回滚（`@Transactional`），保留原有「校长不可关闭」校验。
- 验证：关闭 BOSS 的 `permission.edit` → `400`「至少保留一名校长可修改权限与角色…」，不再是 200。

### 10. D-10【P3】续费风险口径不一致 —— 已修复

- 根因：指标卡用实时课时/有效期重算 `HIGH`；AI 早报统计「非 DONE 续费任务」且只取前 3 条。
- 修改：新增 `common/RenewalRisk` 作为唯一口径（`有效期≤7 天 或 剩余课时≤2 = 高风险`）；`DashboardController` 与 `AiService.morningBrief` 共用；早报文案改为「续费高风险 N 个（口径：…），待跟进续费任务 M 个」。
- 验证：指标卡 `renewalRisk=0`，早报 headline「…0 个续费高风险…」，同屏一致。

### 11. D-11【P3】登录页偶发 404 —— 已处理并说明

- 未复现具体 URL，最可能是浏览器默认请求 `/favicon.ico`（此前无 favicon 声明）。
- 修改：新增 `frontend/public/favicon.svg` 并在 `index.html` 声明 `<link rel="icon">`；`deploy/nginx-qiming.conf` 补缓存策略：`index.html` 不缓存、`/qiming/assets/` 长期 immutable、`theme-boot.js` / `boot-guard.js` / `favicon.svg` 短缓存。
- 建议：上线后按 nginx access log 过滤 404 再复核一次具体路径。

### 12. D-12【P3】公网商城套用历史测试优惠 —— 已修复

- 修改：
  - `PromotionService` 新增 `publicPreview / publicResolve`：名称含 `【测试】/【闭环】/【线上回归】` 或以 `test`、`测试` 开头的方案不展示、不自动选优、即使手工传 `promotionId` 也拒绝；`ShopService` 课程目录、报名、选座报名全部走公网口径。
  - 新增启动清理 `PromotionTestDataCleanup`：把仍在 `APPROVED/PENDING` 的测试方案置为 `EXPIRED`（幂等，仅首次生效），清理历史测试券。
- 验证：测试券在内部试算仍返回 `599.90`；同课程公网目录 `promotions=[]`、`bestPromotionId=null`、`payable=600`；重启后日志 `expired 1 test promotions`，该方案状态变 `EXPIRED`。

---

## 二、其余 P2/P3 评估

| 报告项 | 结论 |
|---|---|
| §2 顾问/老师越权页面静默回工作台、无「无权访问」提示（未编号观察项） | 不改：属于数据范围策略，前端路由拦截在 `router` 中，补 toast 会涉及全局路由守卫，建议单列需求；不影响本次放行 |
| §9-4 上线配置复核（支付/消息关闭、permission.enforce） | 不在代码内改动；部署时确认 `pay.wechat.enabled=false`、`msg.*.enabled=false`，灰度建议先 `LOG` 观察动作日志再切 `DENY` |
| §7 遗留测试数据（学员/订单/合同等无删除接口） | 保持审计痕迹，不做物理删除；本次只自动清理了测试优惠方案 |
| §8 未覆盖（真实支付/短信/跨租户/FINANCE 实测） | 与本次修复无关，仍需商户号、渠道与 FINANCE 账号后补验 |

---

## 三、验证记录（本地 H2）

```
# D-01
POST /api/orders/26/refund (teacher, enforce=LOG) -> 200
GET  /api/action-perms/logs -> refund.apply / allowed=false / TEACHER

# D-02
POST /api/approvals/REFUND/1/review {"approve":true,"remark":"..."} -> 200 DONE
GET  /api/refunds -> (id=1, DONE, refundMethod=CASH)

# D-03
PlatformAdminInitializer -> "platform admin created: admin / 123456"
POST /api/auth/login admin/123456 -> 200 (PLATFORM_ADMIN)
存量 admin888 -> 日志 "migrated from legacy admin888"，admin/123456 -> 200

# D-04
before: [(1, SUPERSEDED, 700.0, 1)]
POST /api/payroll/generate?month=2026-12 -> created=1 superseded=0
after:  [(1, SUPERSEDED, 700.0, 1), (2, DRAFT, 200.0, 2)]

# D-05
todo 4 CONTRACT_SIGN_PENDING refId=2 PENDING -> 合同作废 -> DONE (done_by=1)

# D-07
PUT /api/action-perms  (reason 仅 body) -> 200
POST /api/month-close/2026-11/unlock (reason 仅 body) -> 200

# D-09
PUT /api/action-perms BOSS.permission.edit=false -> 400
"至少保留一名校长可修改权限与角色，「改权限配置」与「改角色」不能关闭"

# D-10
metric renewalRisk = 0，hint 含「续费高风险（有效期剩余 ≤7 天或剩余课时 ≤2）」
morning brief headline = "今天有 3 条新线索、0 个续费高风险值得先看"

# D-12
internal preview 600 -> payable 599.90（测试券生效）
public /courses  -> promotions=[], bestPromotionId=null, payable=600
restart -> "expired 1 test promotions so they cannot be used on the public shop"
```

---

## 四、IA 合并：四个「中心」→ 两个一级入口（待办 / 消息）

- 方案：`/trae/shared/agv2_403048c0bfe330bb7f4df6e51c8e4408b1955e13/specs/启明AI_四中心重叠分析与IA决策_2026-12-16.md`
- 代码提交：`1c76792 refactor(ia): 待办与消息合并为两个一级入口`
- 目标：审批并入待办做 Tab，消息拆「我的通知 / 发送记录」，提醒不建页面、只作为待办生成规则与消息触发规则存在

### 4.1 逐条结果

| # | 要求 | 结果 | 关键改动 |
|---|---|---|---|
| 1 | 待办为一级入口，Tab 审批/教务/财务/合同；审批中心并入；`/pc/approvals` 302 到 `/pc/todos?tab=approval`，旧深链不 404 | 完成 | `views/pc/Todos.vue` 四分类 Tab + 类型徽标；`router/index.js` 改为 redirect（保留 roles，避免深链被 catch-all 吞掉）；`ApprovalTodoSyncService` 把待审批业务单同步成待办；`routes` 里 `Approvals.vue` 已删除，`/api/approvals` 接口保留兼容 |
| 2 | 消息一级入口，分「我的通知 / 发送记录」；发送记录仅 BOSS/FINANCE/PLATFORM_ADMIN；按数据范围过滤；家长端结构不变 | 完成 | `views/pc/MessageCenter.vue` 默认「我的通知」，发送记录/渠道/模板仅管理员可见；`MsgController.logs` 非管理员按 `sender_id` 收窄（顾问直连接口只能看到自己触发的记录，不返回 403）；`msg_send_log` 新增 `sender_id` 由 `MessageService.insertLog` 写入触发人；家长路由与底栏未改 |
| 3 | 提醒中心不建页面：移除全站文案，能力落到工作台概览卡、待办规则、消息规则 | 完成 | 全站「提醒中心」文案清零（PC 菜单/顶栏、路由标题、移动「我的」、微信触达说明、后端提示语、权限菜单目录）；原页面保留为教务功能「上课提醒」（`/pc/notices`、`/m/notices`）；工作台新增「我的待办」概览卡；规则见 `GET /api/workbench/rules` |
| 4 | 移动底部 tab：首页/课表/待办/消息/我的；续费入口按文档调整，不丢功能 | 完成（有取舍） | `MobileLayout.vue` 四个员工角色统一为 首页/课表/待办/消息/我的；教务角色（BOSS/TEACHER/PLATFORM_ADMIN）用「课表」，SALES 用「线索」、FINANCE 用「报表」占第二位（课表对这两个角色无权限，保留各自主入口避免 403）；试听/企微/点评/反馈/月结/平台管理全部保留在「我的」；续费从 tab 移入「待办」顶部入口卡 + 「我的 · 续费方案」 |
| 5 | 统一计数：`/api/workbench/summary`，待办 badge、工作台卡、审批 Tab、消息未读同源 | 完成 | `WorkbenchSummaryService` + `WorkbenchController`；5 秒缓存，完成待办 / 新建待办 / 标记已读 / 审批主动失效；`PcLayout` 顶栏、`Dashboard` 概览卡、`Todos` 指标与 Tab、`MessageCenter` 未读、`MobileLayout` 底栏、`MobileController` badges 全部改读同一份 |
| 6 | 统一 target.path，从待办「去处理」落到对应页面或抽屉；退费落到字段完整的退费抽屉一次审批成功 | 完成 | `TodoTargetService` 统一映射；退费 → `/pc/orders?tab=refund&refundId=…`，`Orders.vue` 支持该参数直接打开退费审批抽屉（金额/扣回课时/退款方式/流水号/备注/原因齐全）；请假 → 请假审批页，异动 → 学员异动页，合同 → 订单页，对账 → 支付对账等 |
| 7 | 菜单、路由、权限同步；PC 菜单移除审批中心 | 完成 | 侧栏移除审批中心（原顶栏入口一并换为「待办 / 消息」），新增「消息」「待办」；`PermissionService.MENU_CATALOG` 去掉 `/pc/approvals`、补 `/pc/todos` 与 `/pc/message-center`；`/pc/message-center` roles 扩到全部员工（我的通知），管理视图页内再收窄 |
| 8 | 验收：合同作废 5 秒内待办关闭且 badge 减 1；同一合同待签四处一致；顾问只看自己触发的发送记录；全站无「提醒中心」 | 完成，证据见 4.2 | 待办关闭走原有 `closePendingByRef`，badge 读 summary（5 秒缓存 + 审批写操作失效）；发送记录按触发人过滤；构建产物无「提醒中心」 |
| 9 | 分阶段：0 止血、1 入口合并、2 移动 tab；第 3 步规则可配只留接口与文档 | 完成 | 阶段 0/1/2 全部落地；阶段 3 只提供 `GET /api/workbench/rules` 只读协议 + `docs/待办与消息规则配置.md`，不做配置 UI |

### 4.2 验收记录（本地 H2 + 接口实测）

1. **审批 Tab 计数 = 待办 APPROVAL 数 = summary**：提交一条请假后
   - `/api/workbench/summary` → `{total:4, byCategory:{APPROVAL:1,TEACHING:2,FINANCE:1,CONTRACT:0}}`
   - `/api/todos?status=PENDING&category=APPROVAL` → 1 条 `LEAVE_APPROVAL`，`target.path=/pc/leave`
   - 通过后 5 秒内：`APPROVAL` 归 0，待办变 `DONE`（同一次汇总读取时同步关闭）
2. **退费一次审批成功**：待办 `target.path=/pc/orders?tab=refund&refundId=2`；以退款方式 + 流水号 + 原因调用审批 → `200`，订单课时扣回、待办 5 秒内关闭
3. **顾问发送记录数据范围**：`sales` 账号 `/api/msg/logs` → `200 {items:[],total:0}`（只返回本人触发），`admin` 同接口 `total:4`（全机构，含系统触发 `senderId=null`）
4. **旧深链重定向**：直接打开 `/pc/approvals` → 落在 `/pc/todos?tab=approval`（截图 1）
5. **全站无「提醒中心」**：`grep -r "提醒中心" frontend/dist` 无匹配；页面/菜单改称「上课提醒」
6. **移动端**：底栏 首页/课表/待办/消息/我的，待办页顶部保留「续费方案」入口（截图 4）
7. **工作台概览卡**：新增「我的待办」四分类计数 + 待处理/逾期 + 消息未读，全部来自 summary

> 说明：合同待签待办的关闭逻辑在上一提交（`32de32a`，D-05）已修复并实测；本次未再构造商城支付链路，合同类计数通过同一 summary / 待办同步链路验证（合同类 Tab 与 badge 同源）。

### 4.3 关键截图

- 待办 · 审批 Tab（四分类 Tab + 计数同源）：`docs/ia-evidence/pc-todos-approval.png`
- 消息（我的通知 / 发送记录 / 渠道 / 模板）：`docs/ia-evidence/pc-message-center.png`
- 移动端底部 tab 与续费入口：`docs/ia-evidence/m-todos.png`
- 工作台「我的待办」概览卡：本轮未截到稳定图（本地后端工具链在收尾时被环境清理，无法重新登录取数），结构见 `Dashboard.vue` 的 `.todo-overview`，数据来自 `/api/workbench/summary`；4.2 第 7 条已用接口验证同源。

### 4.4 与文档不一致或需确认的点

1. **移动第二位 tab**：文档写「首页/课表/待办/消息/我的」，但课表只对 BOSS/TEACHER/PLATFORM_ADMIN 开放；为不让销售/财务点进 403，销售保留「线索」、财务保留「报表」。如需严格统一，需要先给这两个角色开课表权限。
2. **审批待办的同步方式**：没有新建审批表，改为读取待办时把 PENDING 的请假/退费/异动同步成待办（2 秒节流、按业务主键判重、审批后自动关闭），历史 PENDING 自动进 Tab；代价是首次打开待办有一次同步写库。
3. **发送记录可见性**：UI 对非管理员隐藏该视图；接口不返回 403，而是只返回本人触发的记录（兼顾验收「顾问只看自己触发的发送记录」与深链不报错）。
4. **缓存时长**：文档写 30 秒，这里取 5 秒（+ 写操作失效），以满足「合同作废 5 秒内 badge 减 1」的验收口径。
5. **上课提醒页保留**：提醒不建「中心」，但「按课表生成上课提醒 → 一键发送」是既有教务能力，保留页面并把文案改为「上课提醒」。
6. **招生类待办**（转人工 / 沉睡唤醒 / 试听未到 / 质检）文档未列入四 Tab，暂归「教务」；若需要第五个「招生」Tab，需再评审。

### 4.5 回滚

- 代码回滚：`git revert 1c76792`（`msg_send_log.sender_id` 为新增可空列，回滚代码后不影响旧逻辑；如需清列手工执行 `ALTER TABLE msg_send_log DROP COLUMN sender_id`）。
- 路由回滚：`/pc/approvals` 恢复为组件路由即可，`/api/approvals` 接口本次未删除。
- 数据回滚：本次只新增待办（`LEAVE_APPROVAL` / `REFUND_APPROVAL` / `STUDENT_CHANGE_APPROVAL`），可按 type 批量删除。

---

## 五、风险与后续

1. LOG 模式现在只记录不拦截，灰度期动作日志会快速累积（`sys_action_log`），建议观察 1 周后切 `DENY` 并清理历史日志。
2. 报表查看/导出仍沿用旧角色基线（见 D-01 清单），未接入 LOG 灰度。
3. D-12 的启动清理会停用名称带测试标记的方案；若机构有正式方案使用此类命名，需要在配置页改名后重新审批。
4. 线上 admin 若已被改成非 `admin888` 的自定义密码，本次不会自动重置，需按 D-03 的开关或由平台侧重置。
