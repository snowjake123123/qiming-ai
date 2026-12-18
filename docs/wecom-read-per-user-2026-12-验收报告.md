# 企微「已读改个人级水位」本地验收报告

- 仓库：qiming-ai
- 验收分支：`fix/wecom-read-per-user-2026-12`（提交 `8e9d965`，基线 `e2a5c0e`；中间另有 `e1f2f85`，仅新增一张截图，不含业务代码）
- 验收时间：2026-12-18
- 验收角色：测试工程师（不改代码、不部署）
- 变更范围：新增 `wecom_conversation_read`（个人已读水位）+ `wecom_conversation.reply_status`（待回复/AI 已回/已回复）；未读全部改为按登录人水位实时计算；消息接口改为「最新 200 条 + beforeId 翻页」

---

## 一、结论

**整体 No-Go（前端 PC 端需返工后复测）；后端可条件放行。**

| 范围 | 结论 | 依据 |
| --- | --- | --- |
| 后端构建 / 空库启动 / 迁移幂等 / 重启不丢未读 | 通过 | 见 3.1、3.2 |
| 个人水位核心逻辑（聚合、角色隔离、只增不减、重复与乱序） | 通过 | 见 3.3 |
| 长会话分页（200 条 + beforeId） | 通过 | 见 3.4 |
| 自动已读条件（移动端） | 通过 | 见 3.5 |
| 自动已读条件（**PC 桌面端上翻历史**） | **不通过（P1-1）** | 见 4.1 |
| 多标签页 / 20 秒轮询 / 聚焦刷新 / 刷新保留 | 通过 | 见 3.6 |
| 回归：旧未读列彻底失效、角标三处同口径、质检与学员档案口径 | 通过 | 见 3.7 |
| 回归：人工发送 / AI 自动回复的清未读行为 | 仅代码走查（环境缺真实企微租户） | 见 5.1 |

放行建议：
1. 后端、迁移、接口口径可先行合并/灰度；
2. PC 端「自动已读」判定在 P1-1 修复并复测通过前不建议对外发布（否则用户上翻历史阅读时，新消息会被静默标记已读）。

---

## 二、环境与构建

| 项 | 值 |
| --- | --- |
| OS / JDK / Node | Debian 13 / Temurin 21.0.13（target 17）/ Node 22.23.4 |
| 数据库 | 本地 H2 文件库（`MODE=MySQL`），空库启动 |
| 浏览器 | 系统 Chrome（Playwright 驱动，PC 1440×900、移动 390×844） |
| 企微租户 | 无（`/api/wecom/config` → `configured:false`） |

构建结果：

| 命令 | 结果 |
| --- | --- |
| `mvn -DskipTests package` | BUILD SUCCESS，490 个源文件，产出 `backend/target/qiming-ai-backend-1.0.0.jar`（52 MB） |
| `npm ci && npm run build` | 依赖安装成功，`✓ built in 12.82s` |
| `mvn test`（仅 1 个既有单测类） | Tests run: 2, Failures: 0, Errors: 0 |

---

## 三、用例与结果（全部为真实接口 / 真实浏览器 / 真实库）

测试数据统一前缀 `wm_qa_*`、`qa-*`、`QA `，验收结束已随本地 H2 数据目录一并删除。

### 3.1 空库启动与建表

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| 删除本地 H2 数据后空库启动 | 通过 | 启动约 6s 可用（`/api/wecom/config` → 401）；`grep -i "Column .* not found\|Unknown column"` = **0**；`APPLICATION FAILED` = 0 |
| 新表结构 | 通过 | `wecom_conversation_read`：(id, org_id, user_id, external_user_id, last_read_message_id, last_read_at, created_at, updated_at)；唯一索引 `uk_conv_read (org_id, user_id, external_user_id)` |
| `reply_status` 字段 | 通过 | 迁移执行 `ALTER TABLE wecom_conversation ADD COLUMN reply_status VARCHAR(16)`，实体可选值 PENDING / AI_REPLIED / REPLIED |
| 会话表唯一键 | 通过 | 运行时实际为 `uk_conv_kf (org_id, open_kf_id, external_user_id)`（既有迁移从 `uk_conv_user` 改来），因此「同一客户挂两个客服号会话」可以被真实构造 |
| 连续启动 3 次 | 通过 | 三次均 0 次 Column not found、0 次启动异常；日志均为 `h2 data already present, skip seeding`；SALES 未读 1 / BOSS 未读 240 **三次完全一致**（未重建、未重播、未读不丢） |
| 老库升级（生产同构：`--spring.sql.init.mode=never`，仅迁移类建表） | 通过 | 日志 `wecom conversation read table created` + `wecom read watermark seeded for 36 user-customer pairs`；行数 36 = 4 个账号 × 9 个客户；升级后各账号未读均为 0（历史消息不会一次性变红点）；二次启动不再播种，仍 36 行 |

运行环境差异说明：本地 H2 打开 `spring.sql.init.mode=always`，`schema.sql` 会先把新表建好，导致迁移类 `fresh=false`、播种分支在本地**不会执行**。为覆盖生产路径（MySQL 不执行 `schema.sql`），额外用 `--spring.sql.init.mode=never` 复现并验证了播种逻辑，结论见上表最后一行。

### 3.2 场景 1：qurra（同一客户两个客服号会话）

构造：客户 `wm_qa_qurra_20261218` 两条会话（`kf_qa_a` 最后消息 -30min、`kf_qa_b` 最后消息 -3min），两条 IN 消息（id 10 / 11）。

| 检查点 | 结果 | 证据 |
| --- | --- | --- |
| 列表只 1 行 | 通过 | 该客户在 `/api/wecom/conversations` 中出现 1 次 |
| 显示最新客服号与最新消息 | 通过 | `openKfId=kf_qa_b`、`lastMessage=QA 最新消息（客服B）`、`lastMessageTime` 为客服 B 时间 |
| 未读聚合为一条 | 通过 | `unread=2`（客服 A 的 id10 + 客服 B 的 id11 都计入同一客户） |
| 招生顾问读一次后本人未读归零 | 通过 | `POST /api/wecom/read {"externalUserId":"wm_qa_qurra_20261218","lastReadMessageId":11}` → `{"unread":0,"total":217}`；列表 unread=0 |
| 两个客服行同时清 | 通过 | 水位表仅 1 行（user_id=2, 该客户, 11）；水位 11 同时覆盖客服 A（10）与客服 B（11）的消息，未读一次归零 |
| 校长/管理员保留自己的未读 | 通过 | 同一时刻 BOSS、ADMIN `unread-summary` 仍为 219 |

### 3.3 场景 2 / 3：角色隔离与水位只增不减

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| 招生顾问已读不影响校长 | 通过 | 上例 SALES 归零后 BOSS 仍 219 |
| `read-all` 只清本人 | 通过 | `POST /api/wecom/read-all` → `{"unread":0,"total":0,"cleared":7}`；水位表只有 `user_id=2` 的 8 行；BOSS 仍 219 |
| 老师调新接口 | 通过（预期拒绝） | TEACHER 调 `/api/wecom/unread-summary`、`/api/wecom/read-all` 均 403 |
| 重复/更小 `lastReadMessageId` 不回涨 | 通过 | 水位 222 时再传 221 → 响应 `unread=0`，库内仍 222；随后新增消息后传 221 → 未读仍 2（不回涨），库内仍 222 |
| 超大 `lastReadMessageId` 被截断 | 通过 | 传 999999999 → 被 `MIN(max(id))` 截断为 222 |
| `0` / 非法值（`"abc"`） | 通过 | 均按「整会话已读」处理，未读 0，不报错 |
| 时间乱序不重复计数 | 通过 | 插入 id 更大但 `send_time` 早 3 小时的 IN → 未读 +1（按消息 id 计算，不依赖时间） |
| 重复推送不重复计数 | 通过 | 同一 `msg_id` 再次插入被 `uk_wmsg_id` 唯一键拦截，未读不增加（仍 1） |
| 出站消息不计未读 | 通过 | 会话内 OUT 消息未计入（3 条 IN + 1 条 OUT → 未读 3） |

### 3.4 场景 4：长会话

构造 205 条 IN 消息（id 16–220）。

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| 默认返回最新 200 条、正序 | 通过 | 返回 200 条，id 21→220 升序，首条「第 6 条」、末条「第 205 条」 |
| `beforeId` 向前翻页 | 通过 | `beforeId=21` → 5 条，id 16–20 升序，内容为第 1–5 条 |
| 与 openKfId 组合 | 通过 | 带 `openKfId=kf_qa_a` 结果一致（200 条，21–220） |

### 3.5 场景 5：自动已读的触发条件（浏览器实测，PC 与移动各一次）

判定规则：`document.visibilityState==='visible'` 且 `document.hasFocus()` 且消息区在底部。

| 设备 | 用例 | 结果 | 证据 |
| --- | --- | --- | --- |
| PC | 打开会话（可见+聚焦+底部）→ 推进 | 通过 | 发出 `POST /api/wecom/read`，body `{"externalUserId":"wm_qa_browser_20261218","lastReadMessageId":228}`；随后 unread=0，水位=228 |
| PC | 页面可见但窗口无焦点（`document.hasFocus()=false`）→ 不推进 | 通过 | 无 read 请求，水位不变 |
| PC | 后台标签页（`visibilityState=hidden`）→ 不推进 | 通过 | 无 read 请求 |
| PC | **上翻历史 → 不推进** | **不通过（P1-1）** | 上翻到历史位置并触发聚焦刷新后，仍发出 read 请求，水位 239→241，未读被清零 |
| 移动 390×844 | 打开会话自动滚到底部 | 通过 | `.msg-scroll` `scrollTop=13873 / scrollHeight=14423 / clientHeight=550`，贴合底部 |
| 移动 | 打开会话自动已读 | 通过 | read 请求 1 次，未读归零 |
| 移动 | 上翻历史 + 聚焦刷新 → 不推进 | 通过 | read 增量 0，水位不变，未读仍为 2 |
| 移动 | 回到底部 → 推进 | 通过 | read 请求 +2，未读 0 |
| 移动 | 后台标签页（hidden）→ 不推进 | 通过 | 无 read 请求 |

说明：本沙箱 Chrome（有头/无头）在切换标签页时不产生真实的 `visibility` 变化（`bringToFront` 后 `visibilityState` 仍为 visible），因此「后台标签页」一项是通过覆写 `document.visibilityState`/`hidden` 并派发 `visibilitychange` 来验证守卫条件，属于条件级验证而非真实切页验证；PC 与移动结论一致。

### 3.6 场景 6：多标签页 / 轮询 / 聚焦 / 刷新

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| BroadcastChannel 跨标签页同步 | 通过 | 标签 A 已读后，标签 B 在未刷新情况下收到 `qm-wecom-unread` 事件（`detail=0`），角标同步 |
| 20 秒轮询 | 通过 | 静置 22s，`/api/wecom/unread-summary` 请求 +1 |
| 聚焦刷新 | 通过 | 派发 `focus` 后 2s 内 `unread-summary` 请求 +2（focus + visibilitychange 各一次） |
| 刷新后已读保留 | 通过 | 页面 reload 后水位 231→231 不回退，本人未读仍 0 |

### 3.7 场景 7：回归

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| 旧机构级 `wecom_conversation.unread` 不再参与 | 通过 | 把测试会话旧列改成 99 / 50 后，列表仍按水位返回：SALES 0/0，BOSS 3/2（若是旧列会变成 99/100） |
| 读操作不改会话状态 | 通过 | `/read`、`/read-all` 后 `reply_status` 仍为 PENDING，旧 `unread` 列仍为 99/50（未被改写） |
| 三处角标同口径 | 通过 | PC 侧栏 `2`、招生顾问顶栏 pill `2`、`/api/wecom/unread-summary` `2`；「全部已读」后三者同为 0、角标消失（截图 01/03） |
| 移动底栏角标同口径 | 通过 | 新增 1 条 IN 后 `mobile/badges.wecomUnread=3` 且底栏出现 `3`（截图 02） |
| 消息中心口径不叠加 | 通过 | `/api/mobile/badges` 中 `wecomUnread` 与 `messagesUnread` 独立返回（2 / 0），未合并重复计数 |
| 质量列表未读 | 通过 | `/api/wecom/quality/list`：SALES（长会话 0、水位客户 2）、BOSS（长会话 205、水位客户 4），与各自水位一致 |
| 学员档案企微卡片未读 | 通过（校长口径） | BOSS `GET /api/wecom/students/1/binding` → `unread:4`，与水位一致 |
| 学员档案卡片：SALES 访问 | 观察项 | SALES 访问同一接口返回 403（拦截器白名单未含 `/api/wecom/students/**`）。核对 `e2a5c0e` 的同一拦截器也无该路由，属**既有行为，非本分支回归** |
| 会话重新分配（换负责人） | 未判定 | 产品规则未定，按要求只记录：本轮未做语义判定，未纳入失败项 |

---

## 四、缺陷

### 4.1 P1-1（阻塞前端发布）PC 桌面端「上翻历史不推进已读」失效，会误清未读

- 影响：桌面浏览器（宽度 ≥561px）用户在企微会话里上翻历史阅读时，只要有新消息到达（20s 轮询 / 聚焦刷新 / 切回前台），就会被判为「在底部」而推进已读水位，把用户没看到的新消息标记为已读 → 漏消息。移动端不受影响。
- 根因：`frontend/src/views/pc/Wecom.vue` 新增的 `isAtBottom()` 读取 `scrollBox`（`.messages`）的 `scrollHeight/scrollTop/clientHeight`。但桌面布局下 `.wecom-page .messages { min-height: 550px }` 且 `.wecom-page .chat-shell { height: auto }`（沿用 `e2a5c0e` 既有响应式样式），`.messages` 被内容撑开、**自身不产生滚动**，实际滚动的是整个页面；于是 `scrollHeight - scrollTop - clientHeight === 0`，`isAtBottom()` 恒为 `true`。
- 证据（Playwright 实测，1440×900，205 条消息会话）：
  - `.messages`：`scrollHeight=14441`、`clientHeight=14441`、`scrollTop=0` → 内部可滚动距离 `0`；
  - 页面滚动容器：`scrollHeight=14680`、`clientHeight=900` → 可滚 13780px；
  - `isAtBottom()` 判定结果：`true`（用户已把页面滚到顶部时仍为 true）；
  - 上翻历史 + 聚焦刷新后：`read` 请求 +1，水位 239→241，未读 2→0。
- 复现步骤：
  1. 用招生顾问登录 → 打开 `/pc/wecom`，选择一条消息较多（可撑满整页）的会话；
  2. 把页面滚到顶部（上翻历史），确认底部最新消息不在视口内；
  3. 期间让该客户新增 1–2 条消息，然后在页面内点击其它区域或切走再切回，触发聚焦刷新；
  4. 观察：会话未读被清零，`wecom_conversation_read.last_read_message_id` 推进到最新消息 id；此时用户并未看到最新消息。
- 期望：只有 `.messages`（或实际滚动容器）在底部时才推进；上翻历史时任何轮询/聚焦都不推进。
- 修复建议（供开发参考，本轮未改代码）：`isAtBottom()`/`scrollBottom()` 改为作用于真实滚动容器（桌面为页面滚动容器、移动为 `.msg-scroll`），或桌面布局下把 `.messages` 恢复成固定高度的内部滚动容器。

### 4.2 P2-1 PC 打开长会话不会定位到最新消息

- 影响：205 条消息的会话打开后，消息区从「第 6 条」开始渲染且页面停在顶部，最新一条在视口外（实测 `lastBubbleInViewport=false`），用户需滚过约 1.4 万像素才能看到最新消息；与提交说明中「长会话打开就能看到最新一条」的目标在 PC 端不符。
- 根因：同上，`scrollBottom()` 把 `scrollTop` 设给不可滚动的 `.messages`，对页面滚动无效（属于既有布局缺陷，被本次「最新 200 条」逻辑放大）。
- 复现：PC 打开任意 200 条以上的会话，观察落点不在最新消息。
- 建议：与 P1-1 一并修复（同一根因）。

### 4.3 P2-2 迁移 `ALTER ... reply_status` 失败被静默吞掉

- 位置：`backend/src/main/java/com/qiming/ai/config/WecomReadSchemaMigration.java`，`catch (Exception e) { log.debug(...) }`。
- 风险：生产 MySQL 不执行 `schema.sql`，`reply_status` 完全依赖这条 ALTER；若该 ALTER 因其它原因（权限、锁、字段名冲突等）失败，日志只在 debug 级别，而实体 `WecomConversation` 已声明 `replyStatus`，随后**所有会话查询都会因缺列报错**，表现为企微页整体 500，但启动阶段无任何告警。
- 建议：改为 `warn` 并在启动后做一次自检（缺列直接 fail-fast），或把真实原因打进日志。

### 4.4 P2-3 升级播种只覆盖「升级时刻已存在的账号」

- 位置：`seedExistingWatermarks()` 用 `sys_user` 全表 × 客户做笛卡尔播种。
- 风险：升级后**新建**的账号没有任何水位行，`COALESCE(last_read_message_id, 0)` 会把这些客户的全部历史 IN 消息都算成未读，新同事首登可能看到成百上千的未读。
- 建议：新增用户/首次访问时补种水位到「当前最新消息」，或产品明确接受该行为。
- 复现（可复现，无需企微）：新建一个招生顾问账号 → 调 `/api/wecom/unread-summary` → 返回值 = 该账号可见客户的全部历史 IN 消息数。

### 4.5 P2-4 建表/建索引失败仅 warn，且唯一索引失败会让并发兜底失效

- 位置：`createReadTable()` 捕获取消异常只 `log.warn` 并返回 `false`（随后直接 return，不播种）。
- 风险：若表建好但 `uk_conv_read` 创建失败，`advance()` 依赖的 `DuplicateKeyException` 并发兜底不再生效；一旦出现同一 (org,user,客户) 多行，`unreadByCustomer` 的 LEFT JOIN 会把未读数翻倍。
- 建议：唯一索引失败视为致命，启动即失败；或改为先校验索引存在。

---

## 五、未覆盖项与所需输入

1. **人工发送 / AI 自动回复「只改状态、不清他人未读」的端到端验证**
   - 现状：本地无企微租户凭据，`POST /api/wecom/send` 直接返回 `{"code":400,"message":"尚未配置企业微信：请填写 CorpID 与应用 Secret"}`；回调入站也需要真实 Token/EncodingAESKey 才能触发 sync。
   - 已完成：代码走查确认两处出站（`sendMessage`/`sendMedia`）已移除 `unread=0` 写回，AI 自动回复改为 `touchReplyStatus(conversationId, "AI_REPLIED")`（只更新 `reply_status`），并按实测确认 `/read`、`/read-all` 不会改动 `reply_status` 或旧 `unread` 列。
   - 需要的输入：测试企微租户（CorpID/Secret/客服账号/回调 Token+EncodingAESKey），或允许联调环境代发。
2. **真实后台标签页/真实移动端**：沙箱 Chrome 切标签不触发 `visibility` 变化，移动端用 390×844 视口 + touch 模拟，未用真机。需要真实设备与真机浏览器才能覆盖「切后台」这一条。
3. **MySQL 生产库迁移**：本轮用 H2（MODE=MySQL）+ `spring.sql.init.mode=never` 模拟生产路径，未在真实 MySQL 上执行 `CREATE TABLE / CREATE UNIQUE INDEX / ALTER`。需要一台 MySQL 8 实例。
4. **会话重新分配（换负责人）**：产品规则未裁定，按要求未做判定，只记录当前行为（水位按 `org+user+客户` 存，换负责人不会迁移或重置水位，新负责人从 0 水位开始）。

---

## 六、可复用回归清单（下一轮照单执行）

1. 空库启动：无 `Column not found`；`wecom_conversation_read` 存在且 `uk_conv_read` 唯一索引在。
2. 连续重启 3 次：不重建表、不重播水位，两人未读数字三次一致。
3. 老库升级（`--spring.sql.init.mode=never`）：日志出现 `read table created` + `watermark seeded for N pairs`；升级后未读为 0；二次启动不播种。
4. 同客户双客服号：列表 1 行、取最新客服号与最新消息、未读不翻倍。
5. 一人已读：本人归零、他人不变；`read-all` 只动本人水位行。
6. 水位单调：更小 id、超大 id、0、非法值、乱序消息、重复 msg_id 六种输入逐一验证不回涨、不重复计数。
7. 长会话：最新 200 条升序；`beforeId` 逐页向前且升序。
8. 自动已读：PC 与移动各验证「可见+聚焦+底部→推进」「无焦点→不推进」「后台→不推进」「上翻历史→不推进」「回到底部→推进」（**PC 目前第 4 条不通过**）。
9. 多标签页广播、20s 轮询、聚焦刷新、刷新后水位保留。
10. 角标同口径：PC 侧栏 = 招生顾问顶栏 = `/api/wecom/unread-summary` = 移动底栏 `wecomUnread`；消息中心 `messagesUnread` 不叠加。
11. 质检列表、学员档案企微卡片的未读与个人水位一致；旧 `wecom_conversation.unread` 列不再影响任何展示。
12. 读操作不修改 `reply_status` / 旧 `unread` 列。

---

## 七、证据与清理

- 截图证据：`ui-evidence/wecom-read-per-user-2026-12/01-pc-sidebar-and-pill.png`（PC 侧栏+顶栏角标=2）、`02-mobile-tabbar-badge.png`（移动底栏角标）、`03-pc-after-read-all.png`（全部已读后角标消失）。
- 数据库证据：见第三、四节中的 SQL 结果与接口返回（均为实际执行输出）。
- 清理：本地 H2 数据目录（含全部 `wm_qa_*` / `qa-*` 测试数据）、临时脚本与日志已删除；仓库工作区无代码改动（`git status` 仅剩本次截图的未跟踪目录），后端/前端开发服务已停止。
