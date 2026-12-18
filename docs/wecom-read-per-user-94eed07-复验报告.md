# 企微「已读个人级水位」第二轮复验报告（94eed07）

- 仓库：qiming-ai，分支 `fix/wecom-read-per-user-2026-12`
- 复验对象：远端提交 `94eed07`（`bd8658b` + 2 个补丁：`ba4eb59` P1 修复、`94eed07` P2 修复）
- 复验方式：按指定流程 `git fetch` → `git checkout bd8658b` → `git am .../wecom-read-bd8658b..94eed07.patch`
- 复验时间：2026-12-18
- 前提：不改代码、不部署

## 一、打补丁与版本确认

| 项 | 结果 |
| --- | --- |
| `git fetch origin fix/wecom-read-per-user-2026-12` | 成功（远端该分支已指向 `94eed07`） |
| `git checkout bd8658b` | 成功 |
| `git am --committer-date-is-author-date wecom-read-bd8658b..94eed07.patch` | 两个补丁均干净应用，无冲突 |
| HEAD | `94eed07583f8ac8f1f6585e3b5a96f72cd715e80` = **94eed07** ✅ |
| `git diff --stat 94eed07 HEAD` | 空（工作树与该提交完全一致） |
| 后续操作 | 已在 `94eed07` 上新建本地分支 `verify/wecom-read-94eed07`，不留游离 HEAD |

## 二、结论

**Go（可合并/可灰度）。本轮无 P0、无 P1 遗留；上一轮的 P1-1 已修复并复验通过，其余 P2 处理符合预期。**

| 项 | 状态 | 说明 |
| --- | --- | --- |
| P0 | 无 | — |
| P1-1（PC 上翻历史误清未读） | **已修复，复验通过** | 见 4.1 |
| P1-2（打开长会话不落底） | 已修复，复验通过 | 43 条会话打开即贴底（`距底部=0px`） |
| P1-3（多客服号只看到单号历史） | 已修复，复验通过 | 见 4.2 |
| P2-2（`reply_status` 补列失败静默） | 已修复，复验通过 | 失败即 error + 启动失败，见 4.3 |
| P2-3（新账号/新分配全量历史未读） | 已修复，复验通过 | 按最后一条我方 OUT 补基线，见 4.4 |
| P2-4（唯一索引缺失/冲突） | 已修复，复验通过 | 缺索引自动重建；构造冲突则启动失败，见 4.5 |
| 遗留 P2 | 1 条观察项 | H2 本地会多建一个同列唯一索引（冗余无副作用，见 4.6） |

## 三、构建与启动

| 项 | 结果 |
| --- | --- |
| `mvn -DskipTests package` | BUILD SUCCESS（490 个源文件） |
| `npm ci` | 首次因沙箱 `EAGAIN` 失败，清理 `node_modules` 重试后成功（69 包） |
| `npm run build` | `✓ built in 10.65s` |
| 空库启动 | 4s 可用，`Column not found` = 0，`Application run failed` = 0 |
| 迁移日志 | 首次建库：`wecom conversation read unique index created`；正常重启无迁移动作（幂等） |
| 复验后再次正常启动 | 仍 0 报错，未读与水位行数（13 行）保持不变 |

## 四、复验点与证据

### 4.1 P1-1：1440 宽度中部滚动不清零，必须滑到底才推进

测试数据：客户 `wm_qa2_pc`（60 条消息，单客服号），会话列表可滚动。

| 检查点 | 结果 | 证据（Playwright 1440×900 实测） |
| --- | --- | --- |
| 消息容器自身可滚（不再靠页面滚动） | PASS | `.messages`：`scrollHeight=4348`、`clientHeight=698`、`scrollTop=3650`；页面可滚距离 = 0 |
| 打开会话落在最新一条 | PASS | 距底部 **0px** |
| 打开会话推进已读并清 0 | PASS | `POST /api/wecom/read`，列表 `unread=0` |
| 滚到中部（距底部 > 40px） | PASS | `scrollTop=1825`，距底部 `1825px` |
| **20 秒轮询不清零** | PASS | 静置 23s（覆盖一次轮询；期间新消息已渲染，距底部由 1825 变为 1969）→ `read` 请求增量 **0**，`unread=2` |
| **聚焦刷新不清零** | PASS | 派发 `focus` 后 `read` 增量仍 **0**，`unread=2` |
| 滑到底部后推进 | PASS | `read` 增量 2，`body={"externalUserId":"wm_qa2_pc","lastReadMessageId":122}`，`unread=0` |
| 43 条长会话打开即落底并清 0 | PASS | `scrollTop=2427 / scrollHeight=3122 / clientHeight=695`，距底部 **0px**；`lastReadMessageId=112`（会话最大 id），`unread=0` |

复现步骤（可复跑）：
1. 造 60 条消息的会话与 43 条消息的会话；
2. 1440×900 打开 `/pc/wecom`，点开 60 条会话 → 应直接停在最新一条且未读归零；
3. 把消息区滚到中部，让对方再发 2 条，等满 20 秒轮询，再在页面内点击/切走切回触发聚焦 → 未读必须仍为 2、不允许发出已读请求；
4. 手动滑到底部 → 未读立即归零；
5. 点开 43 条会话 → 应贴底且未读归零。

### 4.2 P1-3：同客户两个客服号的消息与未读

测试数据：客户 `wm_qa2_dual`，`kf_qa_a` 2 条 + `kf_qa_b` 2 条。

| 检查点 | 结果 | 证据 |
| --- | --- | --- |
| 带 `openKfId=kf_qa_a` 的消息接口返回全部客服号消息 | PASS | 返回 4 条，`openKfId` 集合 = `kf_qa_a,kf_qa_b` |
| 消息正序 | PASS | id 升序 |
| 页面同时显示两个客服号消息 | PASS | 4 条文案（A1/A2/B1/B 最后）全部渲染 |
| 看到全部历史后才清 0 | PASS | `lastReadMessageId=116`（会话最大 id），`unread=0` |

### 4.3 P2-2：`reply_status` 补列失败不再静默

构造方式：把 `wecom_conversation` 重命名为备份表、用同名视图替代（视图无该列），使 `ALTER TABLE ... ADD COLUMN reply_status` 必失败；以 `--spring.sql.init.mode=never` 启动（模拟生产不执行 schema.sql）。

结果（PASS，进程 exit=1，8s 内失败退出）：
```
ERROR c.q.ai.config.WecomReadSchemaMigration : wecom conversation reply_status column migration failed, conversation queries would fail
java.lang.IllegalStateException: 企微会话 reply_status 字段迁移失败
o.s.boot.SpringApplication : Application run failed
```
对照：字段存在时启动无该日志、正常服务（正常路径不打 error）。

### 4.4 P2-3：新账号 / 新分配按「最后一条我方 OUT」补基线

数据：客户 `wm_qa2_base` 的消息为 IN(117) → **OUT(118)** → IN(119) → IN(120)；另造客户 `wm_qa2_assign` IN(123) → **OUT(124)** → IN(125) → IN(126)。

| 场景 | 结果 | 证据 |
| --- | --- | --- |
| 新建 SALES 账号（id=100）首次取角标 | PASS | `/api/wecom/unread-summary` = 114（若按全量历史会更大）；基线行：`wm_qa2_base→118`、`wm_demo_mother→2`、`wm_demo_father→5` |
| 新账号取列表 | PASS | `wm_qa2_base` 未读 **2**（只算 OUT 之后的 IN3/IN4） |
| 新分配（线索负责人改为新顾问 id=101）首次取列表 | PASS | 该客户未读 **2**，基线水位 = **124**（最后一条 OUT） |
| 校长 / 平台管理员跳过补基线 | PASS | BOSS 对同一客户未读 = 3（全部 IN）；`wecom_conversation_read` 中 `user_id=1` 且 `wm_qa2_*` 的行数 = **0** |
| 没有任何我方 OUT 的会话 | 记录当前行为 | 不写基线，按全部历史 IN 计未读（`wm_qa2_pc`=60、`wm_qa2_43`=43、`wm_qa2_dual`=4）；可视为「确实全未回复」，如需产品确认可另开议题 |

### 4.5 P2-4：唯一索引可重建 / 冲突即启动失败

| 场景 | 结果 | 证据 |
| --- | --- | --- |
| 删除 `uk_conv_read` 后重启 | PASS | 日志 `wecom conversation read unique index created`；`information_schema.indexes` 中 `uk_conv_read` 恢复 |
| 删约束+索引后插入重复水位再重启 | PASS（启动失败） | 连续两次 `unique index create attempt 1/2 failed: ... Unique index or primary key violation`；随后 `wecom conversation read unique index missing after retries, concurrent upsert is unsafe` → `java.lang.IllegalStateException: 企微已读水位唯一索引创建失败` → 进程 **exit=1**，`Application run failed` |
| 清理后正常重启 | PASS | 0 报错；未读与水位行数保持（SALES 未读 7、水位 13 行） |

### 4.6 遗留观察项（非阻塞）

- **P3-1（H2 冗余索引）**：本地 H2 由 `schema.sql` 建的 `UNIQUE KEY uk_conv_read` 其底层索引名为 `uk_conv_read_INDEX_8`，迁移类按名 `uk_conv_read` 查不到，于是又建了一个同列唯一索引。表现为 `information_schema.indexes` 同时存在两者；功能无影响（MySQL 生产由迁移建表，索引名一致，不会重复）。
- **既有行为（非本轮回归）**：SALES 访问 `/api/wecom/students/{id}/binding`（学员档案企微卡片）仍 403，`e2a5c0e` 时同样如此。
- 会话重新分配的产品语义仍待裁定，本轮只验证「基线按最后一条我方 OUT」这一实现口径。

## 五、覆盖范围与限制

1. 本轮按要求只复验指定 6 个点，**未重跑**上一轮的角色隔离、水位单调、角标四处同口径、质量列表等用例；这些在 `8e9d965` 上已通过，本补丁未触及对应代码（改动仅限迁移类、`WecomReadService`、消息接口与 PC/移动视图），风险低但不等于再次验证。
2. 移动端（390）本轮未重跑；本次样式改动全部位于 `@media (min-width: 561px)`，移动布局不受影响。
3. 仍无真实企微租户，人工发送 / AI 自动回复依旧只能代码走查；无 MySQL 实例，迁移用 H2 + `sql.init.mode=never` 模拟生产路径。
4. 浏览器为沙箱 Chrome，真实后台标签页仍无法产生 `visibility` 变化，本次未依赖该条件（P1-1 用轮询 + 聚焦 + 真实滚动位置验证）。

## 六、清理

- 本地 H2 数据（含 `wm_qa2_*`、`qa2-*` 测试消息、QA 测试账号 100/101、测试线索）已随 `backend/data` 目录删除；
- 临时脚本与日志目录 `.qa2/` 已删除；后端与前端开发服务已停止；
- 仓库无代码改动；工作区仅保留本轮新增的 4 张截图与本报告（未提交）。
