# 企微 AI × 报名商城：知识源接入与自助报名链路方案

> 范围：在现有「企微客服 AI 自动接待」上新增 ①报名商城知识源 ②意向识别后自动发报名链接 ③知识源扩展评估。
> 依据：仓库 `qiming-ai` 现有实现（代码实测，标注【实测】）；不含竞品推断。
> 原则：默认关闭、存量行为不变、只读引用、隐私不出机构。

---

## 0. 结论摘要（可直接拍板）

1. **商城知识源放在「扩展知识源」区，不放进现有 `ai_scope`**。与 `includeScripts` / `includePromotions` 同级，新增 `includeShop`，默认 `false`，存 `wecom_kf.ai_config_json`。理由：【实测】`aiScope` 是「勾选即引用」的基础事实（`ORG/COURSE/CLASS/TRIAL/GIFT/FAQ/STUDENT/MEMORY`，见 `WecomService.defaultScope()`），商城含价格，风险等级与话术/优惠一致，必须默认关。
2. **家长端报名链接复用既有「试听邀约」链路，不新建报名页**。`/trial/{token}` 已实现免登录预约、日期/时间校验、教师冲突校验，提交后自动写 `edu_trial` + `crm_lead`（【实测】`TrialInviteController.book`）。本轮只补：来源标记、会话关联、归属规则、次数限制。
3. **意向判定不新增模型调用**。在现有 `wecomReplyMessages` 的 JSON 输出里加 `intent/intentScore` 两个字段（一次调用拿全），服务端再用关键词规则兜底；链接发送由服务端决定，提示词明确禁止模型自己输出 URL。
4. **默认值保守**：链接开关默认关；开启后同会话 24h 最多 1 次、7 天最多 2 次、30 天最多 3 次；试听链接有效期 7 天、最多使用 3 次；机构日上限 50 条。
5. **归属优先级**：会话绑定线索负责人 → 同手机号线索负责人 → 客服默认顾问 → 校区负责人 → 公海（`owner_id=null`，可被认领）。与现有 `lead.claim/assign` 不冲突。

---

## 1. 现状核对（代码实测）

### 1.1 现有 AI 知识源与开关

| key | 拼装位置【实测】 | 默认 | 可关 | 上限 |
| --- | --- | --- | --- | --- |
| ORG 机构与校区 | `WecomService.replyKnowledge` 机构名/联系人/电话 + 8 个启用校区地址电话 | 开 | 可通过 `aiScope` 取消勾选 | 8 校区 |
| COURSE 课程体系 | `edu_course` 中 `status=ACTIVE`：名称/分类/级别/适龄/课时/介绍 | 开 | 可 | 12 门 |
| CLASS 班级与课表 | `edu_class`：名称/课程/`schedule_text`/剩余名额 | 开 | 可 | 12 个 |
| TRIAL 试听政策 | `ai_config_json.trialInfo` 文本，空则用内置兜底话术 | 开 | 可 | 1 段 |
| GIFT 礼品与体验课 | `mkt_gift` `status=ACTIVE`：名称/面值/说明 | 开 | 可 | 8 条 |
| FAQ 知识库问答 | `ai_knowledge_item` 启用项（**强制注入，不受 `aiScope` 控制**） | 开 | 否 | 启用的全部 |
| STUDENT 学员档案 | 按 `student.wecom_external_user_id` 命中：姓名/家长/班级/剩余课时/有效期 | 开 | 可 | 1 条 |
| MEMORY 对话记忆 | `wecom_conversation.ai_summary/ai_stage/ai_tags/ai_next_action` | 开 | 可 | 1 条 |
| SCRIPT 销售话术库 | `ScriptService.aiReplyBlock`，受 `includeScripts` 控制 | **关** | 是 | 服务内限流 |
| PROMOTION 优惠方案 | `PromotionService.aiReplyBlock`（审批通过且在有效期），受 `includePromotions` 控制 | **关** | 是 | 服务内限流 |

补充【实测】：

- 知识文本收尾固定一句：`以上是唯一可参考的资料，未提供的信息不要编造；涉及价格、退费、孩子具体情况时只做安抚并邀约到店或转人工。` —— 与「引用商城价格」直接冲突，接入商城时必须改为条件式收尾。
- 生成提示词第 5 条：`quotePrice=false` 时「不报具体价格」。商城价格必须服从这个开关。
- 统计接口 `GET /api/wecom/ai-sources` 返回每类 `label/count/desc`；试聊接口 `POST /api/wecom/ai-preview` 返回 `sources/warnings`。新增商城源要同步这两处，否则配置页「0 条」会误导。

### 1.2 现有报名/试听链路（本轮复用）

| 能力 | 入口【实测】 | 落库 | 缺口 |
| --- | --- | --- | --- |
| 报名商城（正式课） | 家长页 `/shop/{shopCode}`；公开接口 `GET/POST /api/public/shop/{orgCode}/courses、/enroll、/sessions、/seat-enroll`；校方配置 `/pc/shop`，`org_setting.shop_courses` + `shop_code` | `edu_order`（未收款）、`edu_student`（复用或新建）、`crm_lead`（source=`网报商城`、stage=`SIGNED`）、座位/班期 | 无试听属性；链接**长期有效**、无归因参数；`enroll` 的 `channel` 是**支付方式**（WECHAT/ALIPAY/OFFLINE），不能当渠道归因用 |
| 试听邀约 | `/trial/{token}`；`GET/POST /api/public/trial-invite/{token}` | `edu_trial`（status=`BOOKED`）、`edu_trial_invite.used_count+1`、`crm_lead`（source=`试听邀约`、stage=`TRIAL`、intent B/60、owner=`invite.created_by`） | 线索**未写 `external_user_id`**（无法回连会话）；链接默认 30 天、无使用次数上限；无来源标记 |
| 意向与归属 | `crm_lead.stage/intent_level/intent_score/owner_id/campus_id`；公海认领 `POST /leads/{id}/claim`（要求 `owner_id` 为空）；分配 `POST /leads/{id}/assign` | 认领日志 `lead_claim_log`、交接基线 `WecomReadService.onOwnerChanged` | `wecom_conversation` 无校区、无归属字段；`wecom_message` 无发送人字段，无法判断「哪个顾问在跟」 |

### 1.3 必须知道的三个技术约束

1. **发送只支持文本**：`deliverAutoReply` 固定 `msgtype=text`（`WecomService` 第 1078 行）。企微客服 `send_msg` 支持 `link`，需新增分支；否则链接只能贴在文本里，点不开。
2. **频控现状只有「按人按天 AI 回复上限」**：`kf.aiMax`（空则 `wecom_config.auto_reply_max`，默认 15）。没有链接维度频控，必须新增。
3. **AI 自动回复的前置门**：会话 `reply_status=PENDING`；先判转人工关键词，再判服务时间，最后才走 AI。链接发送必须挂在同一串门的后面，不能绕过。

---

## 2. 知识源清单与优先级

### 2.1 第一批：报名商城（P0，key=`SHOP`）

#### 2.1.1 字段白名单

数据取自「商城上架配置 + 实时目录」两段【实测】：

- 上架配置：`org_setting.shop_courses` → `{notice, enrollEnabled, courses:[{courseId,title,subtitle,price,lessons,classIds}]}`
- 实时目录：`ShopService.catalog` 计算的班级余位、班期、教师、优惠

| 引用字段 | 数据来源 | 取用规则 | 上限 | 示例 |
| --- | --- | --- | --- | --- |
| 课程名称 | `item.title`，空则 `course.name` | 只取 `courses[].courseId` 命中且课程 `status=ACTIVE` 的 | 6 门 | 剑桥少儿英语一级 |
| 一句话卖点 | `item.subtitle`，空则 `course.description` | 去换行，截 60 字；不含承诺性表述（命中风险词整条丢弃） | 每门 1 条 | 中外教搭班，每周 2 次 |
| 适合年龄 | `course.ageRange` | 原样；为空不写「适合」 | — | 5-7 岁 |
| 级别 | `course.level` / `course.category` | 有则拼接，无则省略 | — | 启蒙 / 一级 |
| 课时 | `item.lessons`，空则 `course.totalLessons` | `>0` 才写 | — | 48 课时 |
| 价格 | `item.price` | **仅 `quotePrice=true` 时输出**；为空或 ≤0 输出「价格以校区确认为准」；`quotePrice=false` 输出「费用与课时、班型有关，试听后给方案」 | 每门 1 个 | ￥3,980（券后 ￥3,680） |
| 可报班级 | `catalog.classes[]`：`name`、`teacherName`、`scheduleText`、`remaining` | 只取未满班；`publicVisibleClass` 已过滤「测试/TEST/DEMO」；无白名单时已满班级自动不出现 | 每门 2 个班 | 周三班 · 王老师 · 周三 18:30-19:30 · 余 3 位 |
| 班期 | `classes[].sessions[]`：`name`、`startDate`、`endDate`、`remaining` | 有班期才写，最多 2 个 | 每班 2 个 | 2026 春季 · 余 5 位 |
| 校区 | `edu_class.campus_id` → `sys_campus.name`（目录未返回，需补 join） | 有则写；校区名不得为空 | — | 城东校区 |
| 报名须知 | `shop_courses.notice` | 截 120 字 | 1 段 | 报名后老师 24 小时内电话确认 |
| 试听安排 | `ai_config_json.trialInfo`（P0）；P1 接试听时段表 | P0 与 TRIAL 源共用，不重复注入 | 1 段 | 本周可约周三 18:00 / 周六 10:00 |
| 可用优惠 | `courseView.promotions[]`（对外方案） | 只写名称 + 规则，条数 ≤2；`quotePrice=false` 时不写金额 | 每门 2 条 | 新生立减 300 |
| 报名入口 | 不写 URL | 由链接消息单独发送 | — | — |

#### 2.1.2 明确不取

| 不取项 | 原因 |
| --- | --- |
| 座位号、座位图、锁定状态 | 内部运营细节，家长问不到，且实时变化易误导 |
| 订单号、支付单号、合同编号 | 越权/枚举风险 |
| 报名学员姓名、手机号、班级名单 | 其他学员隐私 |
| 已下架课程、已满班级、停用班期 | 家长点进去是空页，直接损伤信任 |
| 价格未配置的金额 | 商城本身按「待定价」处理，AI 不能替校区定价 |
| 支付方式配置、收款账号 | 与咨询无关 |
| 教师手机号、课酬 | 员工隐私 |

#### 2.1.3 注入格式（可直接照抄实现）

```text
【报名商城在售课程】
- 剑桥少儿英语一级（启蒙，适合 5-7 岁，48 课时）：中外教搭班，每周 2 次
  可报班：周三班 · 王老师 · 周三 18:30-19:30 · 城东校区 · 余 3 位
  价格：￥3,980（新生立减 300，券后 ￥3,680）
- 自然拼读启蒙（适合 4-6 岁，24 课时）：...
报名须知：报名后老师 24 小时内电话确认；名额以商城实时余位为准。
```

- 预算：整块 `≤1200` 字、`≤6` 门课、`≤2` 班/门；超出按「有班期 > 未满 > 有价格 > 上架顺序」截断。
- 位置：放在 `PROMOTION` 之后、`FAQ` 之前，保证价格/优惠相邻，避免「课程在上一段、优惠在下一段」被模型拆错。
- 与 `COURSE` 源去重：同一课程名只保留商城块（商城带价格与班期），`COURSE` 块跳过该课程。

#### 2.1.4 收尾约束改造（必须）

把固定收尾改为条件式，否则模型会一边引用价格一边说「不报价格」：

```text
（quotePrice=true）以上资料中的价格与优惠可直接引用，但不得承诺额外折扣；
（quotePrice=false）以上资料中的金额一律不外发，只说费用与课时、班型有关；
未提供的信息不要编造；涉及退费、投诉、孩子具体情况时先安抚，再转人工。
```

### 2.2 其他模块评估（按可落地性排序）

| 编号 | 模块 | 可引用数据 | 优先级 | 价值 | 前置条件 | 风险 |
| --- | --- | --- | --- | --- | --- | --- |
| S1 | **报名商城** | 见 2.1 | **P0** | 直接回答「有什么课/多少钱/还有名额吗」，是转化的最后一跳 | 无（数据已齐） | 价格口径需 `quotePrice` 把关 |
| S2 | **试听时段** | 校区 + 可约星期/时间 + 剩余名额 | **P0（轻量）** | 把「什么时候能试听」从固定话术变成真实时段 | P0 可先用 `trialInfo`；P1 建 `edu_trial_slot` 表 | 与教师冲突校验必须同源 |
| S3 | **师资介绍** | `sys_user.name/title` + 新增 `teacher_profile`（教龄、证书、擅长、授课风格） | **P1** | 家长高频问「中教还是外教/老师怎么样」 | 需新增字段与维护界面 | 不得引用课酬、排班量 |
| S4 | **报名与退费政策** | 新增 `org_setting` 结构化文本：报名须知、退费规则、请假补课规则、转班规则 | **P1** | 统一口径，减少顾问重复解释与纠纷 | 需政策编辑页（可先放系统设置） | 必须校长审批后生效，禁止 AI 自由解释 |
| S5 | **教材与课程大纲** | `edu_material.name` + `analysisJson` 中的单元/词汇/句型摘要 | P1 | 回答「学什么、用什么教材」 | 只取摘要，不取全文 | 版权与超长注入 |
| S6 | **活动/公开课** | 活动名、时间、地点、报名方式、有效期 | P1 | 节日课、公开课是短周期转化抓手 | 需新增活动表或给 `notice` 加有效期 | 过期活动必须自动下架 |
| S7 | **转介绍奖励** | 奖励类型（课时/现金/礼品）、门槛、到账规则 | P2 | 老带新话术有依据 | 只取规则，不取推荐人信息 | 不得出现他人姓名/手机号 |
| S8 | **积分礼品** | `edu_points_goods.name/points/stock` | P2 | 与 GIFT 合并成「可兑换礼品」 | 需与 GIFT 去重 | 库存实时性 |
| S9 | **续费/课时包政策** | `edu_hour_package.name/total_hours/expire` 的**产品规则** | P2 | 续费场景 | 只取产品，不取学员余额 | 极易串到具体学员，必须限定 |
| S10 | **满意度口碑** | `edu_survey` 聚合星级 + 脱敏短评 | P2 | 社会证明 | 样本 ≥5 条才展示，评论去人名 | 小样本可被反推 |

> 已接入的 `STUDENT` 源建议同步收紧：只输出「本会话绑定学员」的班级与剩余课时，**默认不输出家长姓名与手机号**，`totalLessons/usedLessons` 改为区间（如「剩余约 10 节」），避免截图外泄。

### 2.3 禁止接入（黑名单）

| 数据 | 所在模块 | 原因 | 替代做法 |
| --- | --- | --- | --- |
| 学员成绩、测评原始分、雷达明细 | `edu_assessment_task` / `growth_metric` | 儿童隐私 + 易被比较、引发焦虑 | 只说「有阶段测评，到店可看报告」 |
| 作业、打卡原文/音频、教师点评 | `homework` / `checkin` / `feedback` | 属教学过程记录，需家长授权与场景 | 引导家长在家长端查看 |
| 家长手机号、微信、住址 | `student` / `lead` | 联系方式泄露 | 只输出「老师会电话联系您」 |
| 其他学员任何信息（名单、出勤、缴费） | 全局 | 严重隐私事故 | 一律不查、不拼 |
| 员工课酬、排班工时、绩效 | `edu_teacher_payroll` | 薪酬保密 | — |
| 成本、毛利、退费金额、欠费名单 | `edu_order` / `edu_refund` | 经营敏感 | 只说政策，不说个案 |
| 合同正文、身份证、银行卡 | `edu_contract` / `pay_*` | 合规风险 | 转人工 |
| 质检记录、内部备注、投诉原文 | `wecom_quality_check` / `lead.remark` | 内部评价外泄 | 转人工 |

### 2.4 注入预算与优先级（统一规则）

| 项 | 规则 |
| --- | --- |
| 总预算 | 单次注入 ≤ 4000 字（当前历史对话另限 3600 字） |
| 顺序 | ORG → COURSE → CLASS → TRIAL → SHOP → GIFT → PROMOTION → FAQ → SCRIPT → STUDENT → MEMORY |
| 截断 | 先按本条上限截，再按总预算从后往前丢（MEMORY/STUDENT 最后丢） |
| 去重 | 同名课程只留商城块；同一条优惠只留 PROMOTION 块；FAQ 与 SCRIPT 内容相似度 >0.9 只留 FAQ |
| 失败 | 任一源查询异常只跳过该源并记 WARN，不影响整条回复 |

---

## 3. 报名链路

### 3.1 触发条件

#### 3.1.1 硬门槛（全部满足才继续）

| 编号 | 条件 | 判定实现 | 不满足时 |
| --- | --- | --- | --- |
| G1 | 该客服 `aiLinkEnabled=true` | `ai_config_json` | 不进入链接分支 |
| G2 | 会话待回复 | `conversation.reply_status=PENDING`（沿用现有） | 不发 |
| G3 | 未命中转人工关键词 | `handoffKeywords`（沿用现有，先于 AI 执行） | 只发安抚 + 待办 |
| G4 | 在服务时间内 | `activeHours`（沿用现有） | 只发留言 |
| G5 | 今日未超 AI 上限 | `aiMax` / `autoReplyMax`（沿用现有） | 不发 |
| G6 | 家长未报名/未在读 | `lead.stage` 不在 `SIGNED/LOST`；且无 `student.parent_phone=phone AND status=ACTIVE` | 不发试听链接 |
| G7 | 频控未命中 | 见 3.3 | 不重发 |
| G8 | 有可发资源 | 试听：本机构存在启用中的试听邀约模板或允许即时创建；商城：`catalog` 至少 1 门有未满班级 | 降级为纯文字 |
| G9 | 客服归属本机构 | `wecom_kf.org_id = 会话 org_id` | 直接丢弃并告警 |

#### 3.1.2 意向判定（G8 之前的「有没有意向」）

三路取或，任一命中即 `intent=TRIAL`：

**A. 关键词（服务端，零成本，兜底）**

| 类型 | 词表 | 判定 |
| --- | --- | --- |
| 强意向 | 试听、试课、体验课、免费听、先上一节、约课、预约、报名、怎么报、想报、报个名、带孩子来、来看看、到店、校区在哪、地址、什么时候有班、最近有班、还有名额吗、还有位置吗 | 命中 ≥1 → 通过 |
| 弱意向 | 多少钱、价格、学费、收费、贵不贵、几岁、能上吗、合适吗、学多久、有效果吗 | 命中 ≥1 且本会话家长消息 ≥2 轮 → 通过 |
| 抑制词（一票否决） | 退费、退钱、退款、投诉、转班、休学、请假、补课、作业、成绩、发票、合同、密码、登录 | 命中 → 本次不发链接 |

**B. 模型信号（推荐，零额外调用）**

`wecomReplyMessages` 的 JSON 从 `{"messages":[...]}` 扩展为：

```json
{
  "messages": ["第一段", "第二段"],
  "intent": "TRIAL|PRICE|SCHEDULE|OTHER",
  "intentScore": 0,
  "linkHint": "TRIAL"
}
```

- 判定：`intent="TRIAL"` 且 `intentScore >= aiLinkIntentScore`（默认 70）。
- 解析失败：退回 A 关键词，不中断回复。
- 提示词新增：`不要输出任何网址或链接，链接由系统统一发送`。

**C. 会话记忆（已有数据）**

`wecom_conversation.ai_stage ∈ {待试听, 待报名}` 且 `ai_tags` 含 `高意向/价格敏感/时间待定` 之一 → 通过（作为加分项，仍需 A 或 B 之一成立，避免仅凭旧标签反复发链接）。

#### 3.1.3 不触发的典型场景（必须写进验收）

| 家长话术 | 结果 |
| --- | --- |
| 「退费怎么算」 | 抑制词命中，不发 |
| 「你们几点下班」 | 无意向词，不发 |
| 「多少钱」第一条 | 弱意向但仅 1 轮，不发；模型判 TRIAL 且 ≥70 时可发 |
| 「可以先试听吗」 | 强意向，发 |
| 「我们已经在学了」 | G6 命中（在读），不发 |
| 转人工关键词「找老师」 | G3 命中，不发 |

### 3.2 决策流程

```text
1. 现有流程：handoff 关键词 → 服务时间 → 知识拼装（含 SHOP）→ 生成回复
2. 若 aiLinkEnabled：
   a. 解析 intent（B → A → C）
   b. 若 intent≠TRIAL 或命中抑制词 → 只发文字
   c. 查重与频控（3.3）→ 命中则只发文字（必要时提示「上条链接仍有效」）
   d. 解析校区/归属（3.4.3 / 3.7）
   e. 生成或复用链接（试听邀请 token / 商城短码）
   f. 发文字（现有 deliverAutoReply）
   g. sleep 800~1200ms → 发 link 消息（msgtype=link）
   h. 落库 wecom_message(msg_type=link) + wecom_ai_link
   i. 若 aiLinkTodo=true → 建 2 小时待办；若 aiLinkAfterSendHandoff=true → 追加转人工待办
3. 任一环节异常：回滚链接步骤，保留文字回复，记 WARN + 告警计数
```

### 3.3 频控与去重

计数口径：`wecom_ai_link` 表中 `status='SENT'` 的记录（按 `org_id + external_user_id`）。

| 维度 | 默认 | 可配 | 命中处理 |
| --- | --- | --- | --- |
| 同会话 24 小时 | 1 次 | `aiLinkCooldownHours=24`（1-168） | 不重发；若家长明确索要，走「重发例外」 |
| 同会话 7 天 | 2 次 | `aiLinkMaxPer7Days=2`（1-5） | 不重发，提示「上一条链接还在有效期内」 |
| 同会话 30 天 | 3 次 | `aiLinkMaxPer30Days=3`（1-10） | 不重发，转人工 |
| 机构单日 | 50 条 | `aiLinkOrgDailyLimit=50`（1-200） | 全局停发，告警 |
| 重发例外 | 60 分钟内 1 次 | `aiLinkResendCooldownMinutes=60` | 仅「再发/没收到/打不开/链接过期」触发 |
| 同链接去重 | 同 token 24h 内不重发 | 固定 | 复用原 token |
| 同线索已约 | 已有 `BOOKED` 且试听日 ≥ 今天 | 固定 | 不发新链接，发「已帮您约在 X，需改期点这里（同一链接）」 |

去重键：

- 链接：`org_id + external_user_id + kind + token`，24 小时内存在即复用。
- 预约：`org_id + phone + trial_date + start_time + status=BOOKED` 且 24 小时内 → 视为重复提交，返回原记录 `duplicate=true`，不新建 `edu_trial`、不推待办、不加 `used_count`。

### 3.4 链接形式与参数

#### 3.4.1 试听报名链接（P0 主链路）

```text
https://www.doudouteng.com/qiming/trial/{token}
```

- `token`：32 位十六进制随机串（沿用 `UUID.randomUUID().replace("-","")`）。
- 机构/校区/课程/教师/顾问全部**服务端绑定**在 `edu_trial_invite` 行上，URL 不携带任何身份信息。
- 有效期：`now + aiLinkExpireDays`（默认 7 天），取当天 `LocalTime.MAX`；可配 1-30 天。
- 使用次数：新增 `used_limit`，AI 链接默认 3；用尽后页面提示「该链接已约满，请联系老师」。
- 来源标记：新增 `edu_trial_invite.source='AI_KF'`；**不复用 `channel_code`**（现有创建接口要求渠道码必须先在 `mkt_channel` 存在，AI 场景不应污染渠道报表）。
- 链接文案（link 消息）：

| 字段 | 值 |
| --- | --- |
| title | `{机构名} · {校区名} 免费试听课预约` |
| description | `{课程名}｜{老师名}｜选个方便的时间，老师电话确认`（课程/老师为空时整段省略） |
| url | 上面的试听链接 |
| pic_url | 暂不传（商城无课程封面字段） |

#### 3.4.2 商城链接（P1，配套知识源）

```text
https://www.doudouteng.com/qiming/shop/{shopCode}?src=AI_KF&aid={advisorId}&cid={campusId}
```

| 参数 | 取值 | 作用 | 是否参与鉴权 |
| --- | --- | --- | --- |
| `src` | 固定 `AI_KF` | 归因来源 | 否 |
| `aid` | 归属顾问 `sys_user.id` | 报名后归属 | 否（服务端再次校验同机构，失败则忽略） |
| `cid` | 校区 `sys_campus.id` | 展示与归属 | 否（同上） |

注意【实测】：`ShopService.enroll` 的 `channel` 字段是**支付方式**（WECHAT/ALIPAY/OFFLINE），不能用于归因；P1 需新增 `attrSrc/attrOwnerId` 入参，或在 `mkt_channel_scan` 落一条 `code=AIKF` 的扫码记录。P0 不做商城链接归因。

#### 3.4.3 校区解析顺序

1. `crm_lead.campus_id`（按 `external_user_id` 命中）
2. `crm_lead.campus_id`（按手机号命中，仅在已绑定手机号时）
3. `wecom_kf.campus_id`（新增字段，客服绑定校区）
4. `CampusService.defaultCampusId(orgId)`
5. 仍为空 → 不生成链接，转人工

#### 3.4.4 安全要求

- 只允许 `https`，域名取 `qiming.public-base-url`（现有 `ShopService` 已有该配置）。
- token 不可枚举、不写日志明文（日志只记前 6 位）。
- 公开接口只按 token 查机构，**不接受 org 参数**；归因参数与 token 机构不一致直接忽略。
- 链接消息同样过 `QualityService.isBlocked`（风险词），命中则不发明。

### 3.5 家长端报名页（复用 `/trial/{token}`）

| 字段 | 必填 | 校验 | 说明 |
| --- | --- | --- | --- |
| 孩子姓名 | 是 | 1-20 字 | 用于建档与去重 |
| 家长手机号 | 是 | `^1\d{10}$` | 用于联系与线索匹配 |
| 试听日期 | 是 | ≥ 今天 | 沿用快捷 7 天 |
| 试听时间 | 是 | `HH:mm`，默认 18:00 | 与教师排课冲突校验（已有） |
| 备注 | 否 | ≤200 字 | 写入 `trial.feedback` |
| 课程/老师/校区 | 否 | 只读 | 由邀请记录带出，家长不可改 |

- 顶部展示：机构名、校区名、成绩/需求无关信息一律不展示。
- 成功页：孩子姓名、试听时间、课程、老师、校区地址、咨询电话 + 「老师会尽快电话确认」。
- 新增：页面打开即上报 `wecom_ai_link.clicked_at`（按 token 反查，仅当来源为 `AI_KF`）。
- 新增：`used_count >= used_limit` 时返回中文提示「该预约链接已达使用上限，请联系老师重新获取」，不返回 500。

### 3.6 提交后记录成什么（字段映射）

| 目标 | 字段 | 值 / 规则 |
| --- | --- | --- |
| `edu_trial` | org_id / campus_id / created_by | 来自 invite；`created_by` = 归属顾问 |
| | lead_id | **新增回填**，指向本次线索 |
| | child_name / phone / course_id / course_name / teacher_id | 家长填写 + invite |
| | trial_date / start_time / end_time | 家长选择；`end = start + 1h` |
| | status | `BOOKED` |
| | feedback | `AI 企微自助预约：{会话摘要前 40 字}`（无摘要则「AI 企微自助预约」） |
| | source / wecom_external_user_id | **新增**：`AI_KF` / 会话 external_user_id |
| `crm_lead` | 新建条件 | 按 `external_user_id` 或手机号均未命中 |
| | source | **新增枚举** `企微AI试听`（不进 `网报商城`/`试听邀约`，便于单独看转化） |
| | stage / intent_level / intent_score | `TRIAL` / `B` / `70`（高于普通邀约的 60，因有对话意向证据） |
| | owner_id / campus_id | 见 3.7 |
| | external_user_id | **必须写入**，否则会话与线索断链（现有邀约链路缺这一步） |
| | next_follow_date | = 试听日期（今天之前则今天） |
| | remark | `AI 接待识别试听意向并发送报名链接；家长自助预约 {date} {time}；会话 {nickname}` |
| `wecom_ai_link` | 新增表 | `id/org_id/conversation_id/external_user_id/open_kf_id/lead_id/kind/token/url/title/trigger_reason/intent_score/status/sent_at/clicked_at/booked_at/trial_id/created_at` |
| `wecom_conversation` | ai_stage / ai_tags | 追加 `待试听` / `已发报名链接,已约试听`（去重追加，不覆盖） |
| `sys_todo` | 新建 | 类型 `AI_TRIAL_BOOKED`，标题「家长已自助预约试听」，到期 +2 小时，指派归属顾问 |
| `wecom_message` | 新增一条 | `direction=OUT`、`msg_type=link`、`content=url`、`auto_reply=1`，保证会话里能看到发过什么 |

### 3.7 与线索分配、顾问归属衔接

**归属优先级**（`aiLinkOwnerStrategy`）：

| 顺序 | 规则 | 说明 |
| --- | --- | --- |
| 1 | `crm_lead(external_user_id).owner_id` | 会话已绑定线索且有负责人，保持不变 |
| 2 | `crm_lead(phone).owner_id` | 同手机号历史线索 |
| 3 | `aiLinkDefaultOwnerId`（客服默认顾问，新增配置） | 客服绑定固定承接人 |
| 4 | `campus.principal_id`（校区负责人） | 校区兜底 |
| 5 | `null` → 公海 | 只建线索不指派，校长收到「待分配」待办 |

补充规则：

- **不抢单**：已归属线索不因 AI 报名改负责人；只在 `owner_id` 为空时按上表补。
- **交接基线**：归属从空变为某人时，调用 `WecomReadService.onOwnerChanged(..., "AI_TRIAL_BOOKED", now)`，新负责人只承接此后消息（与现有 `claim/assign` 一致）。
- **改期**：家长用同一链接改期时，只更新 `edu_trial` 的日期时间、顺延 `next_follow_date`，不改负责人、不新建线索。
- **转报名**：后续顾问在「试听转化」点「一键转报名」，走现有 `POST /trials/{id}/convert`，AI 不参与。
- **冲突**：手机号命中的线索 A、`external_user_id` 命中的线索 B 不是同一条时，**以 B 为准**，只在 A 的 `remark` 追加一条「关联会话线索 B」，不做自动合并（合并有风险，留给顾问）。

---

## 4. 配置交互

### 4.1 位置与信息结构

页面：`/pc/wecom-accounts`（客服账号）→ 选中客服 → 右侧「AI 接待」抽屉。

```
AI 可以参考的知识源      ← 现有 8 张卡片，不动
扩展知识源（可选）        ← 现有 2 个开关，新增第 3 个「报名商城」
  ├─ 销售话术库
  ├─ 优惠方案
  └─ 报名商城            ← 新增
自助报名链接（新分区）     ← 新增，仅当「报名商城」开启后可编辑
  ├─ 意向识别后自动发送报名链接（开关）
  ├─ 链接类型：试听预约 / 报名商城 / 两者
  ├─ 有效期（天）
  ├─ 同会话冷却（小时）
  ├─ 7 天 / 30 天上限
  ├─ 意向阈值（分）
  ├─ 承接校区策略
  ├─ 默认归属顾问
  └─ 发送后建待办（开关）
```

### 4.2 控件、默认值与校验

| 配置 key | 控件 | 默认 | 范围 | 校验/联动 |
| --- | --- | --- | --- | --- |
| `includeShop` | 开关 | `false` | — | 商城未上架任何课程时置灰，提示「先到『报名商城』上架课程」 |
| `shopTopCourses` | 数字 | 6 | 1-12 | 仅影响知识注入 |
| `aiLinkEnabled` | 开关 | `false` | — | 依赖 `includeShop=true` 或 `TRIAL` 源勾选；否则置灰 |
| `aiLinkType` | 单选 | `TRIAL` | TRIAL/SHOP/BOTH | 选 SHOP 时提示「归因参数 P1 生效」 |
| `aiLinkExpireDays` | 数字 | 7 | 1-30 | 超范围自动夹紧 |
| `aiLinkMaxUses` | 数字 | 3 | 1-5 | — |
| `aiLinkCooldownHours` | 数字 | 24 | 1-168 | ≤ 7 天上限对应值 |
| `aiLinkMaxPer7Days` | 数字 | 2 | 1-5 | 必须 ≤ 30 天上限 |
| `aiLinkMaxPer30Days` | 数字 | 3 | 1-10 | — |
| `aiLinkOrgDailyLimit` | 数字 | 50 | 1-200 | 平台管理员可改，校长不可超 100 |
| `aiLinkIntentScore` | 滑杆 | 70 | 50-95 | — |
| `aiLinkOwnerStrategy` | 单选 | `LEAD_FIRST` | 4 档 | 选 KF_DEFAULT 时必须选人 |
| `aiLinkDefaultOwnerId` | 人员选择 | 空 | 本机构在职 | 仅 BOSS/SALES 可选 |
| `aiLinkTodo` | 开关 | `true` | — | — |
| `aiLinkPrefix` | 输入 | `我把试听预约链接发您，选个方便的时间就行～` | ≤60 字 | 过风险词校验 |
| `aiLinkAfterSendHandoff` | 开关 | `false` | — | — |

写入方式不变：`PUT /api/wecom/kf-accounts/ai` → `wecom_kf.ai_config_json`（现有 `saveKfAi` 整体 `putAll`，新增 key 天然兼容旧数据）。后端保存时对上述数值做 `clamp`，非法值回落默认，不报 500。

### 4.3 页面文案（可直接用）

- 开关标题：**报名商城**
- 开关副标题：`已上架课程、适龄、课时、价格与可报班级（来自『报名商城』）；价格受「允许引用价格口径」控制。`
- 计数：`当前可引用 5 门课程 · 9 个可报班级`
- 链接分区说明：`开启后，AI 识别到家长有试听意向时，会在文字回复后自动发一条报名链接；同一家长 24 小时内只发 1 次。`
- 数据来源：`课程与班期来自『报名商城』实时上架内容，余位实时统计；不会引用学员名单、成绩与联系方式。`
- 底注：`链接由系统生成，绑定当前校区与归属顾问；家长提交后自动进入「试听转化」与「线索」。`

### 4.4 权限

| 角色 | 查看配置页 | 修改知识源/链接开关 | 查看发送与预约记录 |
| --- | --- | --- | --- |
| 校长 BOSS | 是 | 是 | 是（本机构） |
| 平台管理员 PLATFORM_ADMIN | 是（可切租户） | 是 | 是（当前租户） |
| 招生顾问 SALES | 否（菜单不出现） | 否 | 是（本人线索，会话页可见） |
| 老师 TEACHER | 否 | 否 | 否 |
| 财务 FINANCE | 否 | 否 | 否（商城报名数据在商城页看） |

补齐项【实测风险】：`PUT /api/wecom/kf-accounts/ai` 目前**没有显式角色校验**，只靠前端路由 `roles:['BOSS','PLATFORM_ADMIN']` 拦截。建议后端补 `scopeService.isBoss() || isPlatformAdmin()`，并记操作日志「AI 报名链接配置：开启/关闭、类型、有效期」。

### 4.5 试聊窗口与统计

- 试聊里触发链接时，气泡下方展示**不可点击的预览条**：`报名链接（预览）：/trial/****** · 有效期 7 天`，不真实发送、不写 `wecom_ai_link`。
- `GET /api/wecom/ai-sources` 新增 `SHOP`：`count = 上架课程数`，`desc = 已上架课程与可报班级：名称、适龄、课时、价格、上课时间、余位`。
- `POST /api/wecom/ai-preview` 新增 `linkPreview` 与 `warnings`：
  - `已开启报名链接，但本机构没有可报班级（全部满班/未上架）`
  - `已开启报名链接，但未配置默认归属顾问，新家长将进入公海`
  - `已开启商城知识源，但价格口径未开放，家长问价时只会给区间说明`

---

## 5. 异常兜底

| # | 场景 | 判定 | 系统处理 | 家长可见 | 顾问/后台可见 |
| --- | --- | --- | --- | --- | --- |
| E1 | 无课程/全部满班 | `catalog` 为空 | 跳过 SHOP 块；不发链接；仍发文字 | 正常推荐 + 「让老师帮您看最近班」 | 配置页「0 门可引用」+ 试聊 warning |
| E2 | 商城暂停报名 | `enrollEnabled=false` | 知识块保留「展示」语义；不发商城链接 | 「目前可先看课程，报名请联系老师」 | 配置页提示暂停中 |
| E3 | 链接生成失败 | 建 invite 抛异常 | 只发文字；重试 1 次；仍失败记 `FAILED` | 无感知（有文字回复） | 告警计数 +1，`wecom_ai_link.status=FAILED` |
| E4 | 链接过期 | `expire_at < now` | 页面拒绝；后台不自动重发（除家长明确索要） | 「链接已过期，请联系老师重新获取」 | 会话页可一键重发（P1） |
| E5 | 链接停用/达使用上限 | `enabled=0` 或 `used_count>=used_limit` | 同上 | 「链接已失效/已达上限」 | 同上 |
| E6 | 重复发送 | 频控/去重命中 | 不发新链接；必要时提示上条有效 | 「上一条链接还在有效期，直接点开就行」 | `wecom_ai_link` 不新增行 |
| E7 | 跨机构 | token 机构 ≠ 客服机构；归因参数机构不符 | 公开接口 404；归因参数直接忽略；不发 | 「链接不可用」 | 告警（可能是转发/攻击） |
| E8 | 家长已报名/在读 | `lead.stage=SIGNED` 或有 ACTIVE 学员 | 不发试听链接；改发「已为您登记，老师联系您」或商城链接 | 合理 | 线索详情可见 |
| E9 | 家长已约未到 | 存在 `BOOKED` 且试听日 ≥ 今天 | 不发新链接，发同链接「改期用这个」 | 「已约在 X，需要改期点这里」 | 试听列表可见 |
| E10 | 非服务时间 | `activeHours` 外 | 只发留言，不发链接 | 「老师上线后回复」 | 无 |
| E11 | 风险词命中 | `QualityService.isBlocked` | 丢弃该条（含链接文案） | 不发送 | WARN 日志 |
| E12 | 企微发送失败 | `send_msg` 非 0 | 不落库为成功；重试 1 次；文字回复不受影响 | 无 | `FAILED` + 告警 |
| E13 | 家长手机号已存在多个孩子 | 同 phone 不同 childName | 允许新建/复用对应学员，不合并 | 正常 | 学员档案可见 |
| E14 | 一家长多会话/多客服 | 同 external_user 不同 open_kfid | 频控按 `external_user_id` 汇总，不按客服拆分 | 不重复收到 | 归属以线索为准 |

---

## 6. 验收标准

### 6.1 知识源

| 编号 | 操作 | 预期 |
| --- | --- | --- |
| K1 | 开启「报名商城」，试聊「你们有什么课」 | 回复含至少 1 门已上架课程名；引用面板出现「报名商城 N 条」，preview 含课程名 |
| K2 | 试聊「5 岁能上什么」 | 回复按 `ageRange` 命中课程，不出现不适龄课程 |
| K3 | `quotePrice=false`，问「多少钱」 | 不出现具体金额；出现「与课时、班型有关」类表述 |
| K4 | `quotePrice=true`，问「多少钱」 | 金额与商城 `priceText` 一致；有优惠时能说出券后价 |
| K5 | 下架一门课程后重试 | 该课程不再出现 |
| K6 | 班级满班后重试 | 该班不出现，或标「已满」但不再推荐 |
| K7 | 商城无上架课程 | 开关置灰；试聊返回 warning「本机构没有可报班级」 |
| K8 | 关闭「报名商城」 | 回复与改造前完全一致（回归） |

### 6.2 报名链路

| 编号 | 操作 | 预期 |
| --- | --- | --- |
| L1 | 家长发「可以先试听吗」 | 文字回复后 1 条 link 消息；`wecom_message.msg_type=link`；`wecom_ai_link` 新增 1 行 `status=SENT` |
| L2 | 家长发「退费怎么算」 | 不发链接 |
| L3 | 同会话 2 小时内再问「再发个链接」 | 允许 1 次重发（走重发例外）；同日第三次不发，提示上条有效 |
| L4 | 打开链接 | `clicked_at` 有值；页面展示机构/校区/课程/老师 |
| L5 | 提交预约 | `edu_trial` 新增 `source=AI_KF`、`lead_id` 有值；`crm_lead` stage=`TRIAL`、`owner_id`=会话顾问、`next_follow_date`=试听日、`external_user_id` 有值；`wecom_ai_link.booked_at` 有值；顾问收到 2 小时待办 |
| L6 | 同一手机号同日期同时间再提交 | 返回原记录，`duplicate=true`，不新增 `edu_trial`，不重复建待办，`used_count` 不变 |
| L7 | 已报名家长（stage=SIGNED）问试听 | 不发链接 |
| L8 | 无归属线索家长预约 | `owner_id` 为空，进入公海；校长收到「待分配」待办；`claim` 可正常认领 |
| L9 | 用过期/停用/超次数链接打开 | 中文提示，HTTP 4xx，无 500 |
| L10 | 用 A 机构 token 在 B 机构客服会话中发送 | 不发送；公开页 404；告警 |
| L11 | 家长用链接改期 | 更新时间，不新建 trial/lead，负责人不变 |
| L12 | 商城关闭报名 | 不发商城链接；文字仍正常 |

### 6.3 配置与权限

| 编号 | 操作 | 预期 |
| --- | --- | --- |
| C1 | 存量机构升级后不配置 | 不发链接、不引用商城（默认关，行为零变化） |
| C2 | 校长保存所有新字段 | 保存成功；刷新后回显一致；数值越界被夹紧 |
| C3 | 顾问直接调 `PUT /api/wecom/kf-accounts/ai` | 403 |
| C4 | 保存配置 | 操作日志含「AI 报名链接配置」与关键值 |
| C5 | 修改配置 | 1 分钟内生效，无需重启（按请求实时读 `ai_config_json`） |

### 6.4 指标（上线后看）

| 指标 | 口径 | 目标 |
| --- | --- | --- |
| 链接发送率 | 发送链接会话 / 识别到试听意向会话 | 70%-85%（过低说明门槛过严） |
| 链接打开率 | `clicked_at` 非空 / 发送数 | ≥60% |
| 预约转化率 | `booked_at` 非空 / 打开数 | ≥25% |
| AI 会话→试听转化 | 新 `source=企微AI试听` 的 trial / AI 会话数 | 基线对比 +30% |
| 误触发率 | 顾问标记「不相关」/ 发送数 | ≤5% |
| 投诉/退订 | 因链接引发的投诉 | 0 |

---

## 7. 改动点清单（供排期，不改代码）

| 层 | 文件 | 改动 |
| --- | --- | --- |
| 后端 | `wecom/WecomService.java` | `replyKnowledge` 增加 SHOP 块与条件式收尾；`aiPolicy` 增加 15 个新 key 默认值；`autoReply` 增加意向门与频控；`deliverAutoReply` 增加 `link` 分支；`previewAi` 返回链接预览与 warning；`aiSourceStats` 增加 SHOP；`saveKfAi` 数值夹紧 |
| 后端 | `service/ShopService.java` | 新增 `aiKnowledgeBlock(orgId, quotePrice, maxCourses)` 与 `aiKnowledgeCount(orgId)`；班级视图补校区名 |
| 后端 | `controller/TrialInviteController.java` | 抽 `createAiInvite(...)`（机构/校区/负责人/课程/有效期/次数/来源）；`publicInfo` 记点击；`book` 增加 `used_limit`、重复提交、`lead.external_user_id`、`source`、待办 |
| 后端 | `config/WecomAiSchemaMigration.java`（或新迁移类） | `wecom_kf.campus_id`；`edu_trial_invite.source/used_limit/wecom_external_user_id/owner_id`；`edu_trial.source/lead_id/wecom_external_user_id`；新表 `wecom_ai_link` + 索引 |
| 后端 | `resources/db/schema.sql` / `data*.sql` | 新装机 DDL 同步；无演示数据变更 |
| 前端 | `views/pc/WecomAccounts.vue` | 新增第 3 个开关、链接配置分区、默认值、校验、warning 展示 |
| 前端 | `views/pc/ShopShare.vue` | P1：`?cid=` 展示指定校区（P0 不做） |
| 前端 | `views/TrialInvite.vue` | 达上限/停用文案；成功页保持现状 |
| 前端 | `views/pc/Wecom.vue` | P1：会话页「发报名链接」按钮（人工发送，跳频控但走去重） |
| 文档 | `docs/` | 本方案 + 配置说明 |

依赖检查【实测】：`WecomService → ShopService` 不构成循环（`ShopService` 依赖 `Setting/Promotion/Enrollment/ParentAccount/Payment/ShopSeat/ZeroOrder`，均不反依赖 `WecomService`）。

---

## 8. 风险与待确认

| # | 事项 | 影响 | 建议 |
| --- | --- | --- | --- |
| R1 | `STUDENT` 源默认开启且输出家长姓名与剩余课时 | 隐私外泄 | 本轮一并收紧：默认不输出手机号/家长名，课时改区间 |
| R2 | 商城链接长期有效，AI 转发后无法区分来源 | 归因不准 | P0 只发试听链接；商城链接 P1 加 `attr` 入参 |
| R3 | 试听日期/时间为自由选择，可能与真实开班不匹配 | 无效预约 | P1 增加「试听时段」配置，报名页只展示可约时段 |
| R4 | 模型可能自行编造课程/价格 | 合规风险 | 提示词强约束 + 注入末尾「资料外不编造」+ 风险词拦截 |
| R5 | 一家长多孩子、多客服会话 | 重复触达 | 频控按 `external_user_id` 汇总，不按客服拆分 |
| R6 | 手机号线索与会话线索不一致 | 归属错乱 | 以 `external_user_id` 为准，不自动合并，顾问手动处理 |
| R7 | `PUT /api/wecom/kf-accounts/ai` 无后端角色校验 | 越权改配置 | 补 `isBoss/isPlatformAdmin` + 审计 |
| R8 | 平台管理员跨租户编辑 | 配置串租户 | 只允许在选定租户上下文内编辑，接口强制取 `UserContext.orgId()` |

**待确认（需业务拍板）**

1. AI 链接默认有效期 7 天是否合适（当前人工邀约默认 30 天）。
2. 家长自助预约后，是否立即把负责人从「客服默认顾问」改为「实际接待顾问」。
3. 是否允许 AI 在 `quotePrice=true` 时直接说券后价（涉及优惠审批口径）。
4. 平台管理员是否需要「全局关闭 AI 链接」的租户级总闸。
