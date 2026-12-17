# 启明AI · 交付与部署说明（HEAD = `fab3052`）

- 生成时间：2026-12-17（更新）；初版 2026-12-16
- 分支：`feature/ui-fix-online-2026-12`
- base：`master` = `0c2102f`（Merge PR #5）
- 目标提交：**`fab3052`**（本次交付标识用它命名）；其父为 `a9bc181`（部署文档）、`b672b0c`（截图清单）
- 状态：**已推送并开 PR #6（未合并、未部署）**，本地完成构建、H2 空库启动与双主题 computed style 实测
- 关联说明：`pr-body.md`（同目录副本）、仓库内 `docs/待办与消息规则配置.md`

---

## 1. 交付物清单

| 文件 | 说明 |
|---|---|
| `qiming-ai-full-fab3052.bundle` | 含 `feature/ui-fix-online-2026-12`（HEAD `fab3052`）与 `master`（`0c2102f`）两个引用，`git bundle verify` 显示「记录一个完整历史」 |
| `0005-online-fix-fab3052.patch` | `git format-patch master..HEAD --stdout`，共 9 个补丁；在 `master` 上 `git am` 后树哈希与 `fab3052` 一致 |
| `DEPLOY-NOTES-1c76792.md` | 本文件 |
| `pr-body.md` | PR 说明副本（含 UI 22 项、功能回归 D-01~D-12、IA 合并 4.1~4.5） |

使用方式：

```bash
# 方式 A：从 bundle 克隆（推荐，能拿到两个分支）
git clone qiming-ai-full-fab3052.bundle qiming-ai
git -C qiming-ai checkout feature/ui-fix-online-2026-12

# 方式 B：在已有 master 仓库上应用补丁
git checkout master
git am 0005-online-fix-fab3052.patch
# 校验：git diff --stat fab3052  # 应为空；git rev-parse HEAD^{tree} 应等于 fab3052^{tree}
```

> 注意：如果本地是浅克隆（`git rev-parse --is-shallow-repository` 为 true，`git log` 里出现 `grafted`），会看不到 `658d5af` / `32de32a` / `1c76792` / `fab3052` 等提交，`format-patch master..HEAD` 也会退化成「整棵树」的巨大补丁。处理办法：
>
> ```bash
> git fetch --unshallow origin     # 公开仓库可直接拉全历史（本次导出前已执行）
> ```
>
> 本 bundle 是在补全历史之后导出的，含 `master` 起点以来的全部 54 个提交，`git bundle verify` 显示「记录一个完整历史」。

---

## 2. 提交清单（master..HEAD，共 9 个）

| 提交 | 类型 | 内容 |
|---|---|---|
| `658d5af` | fix(ui) | 线上 UI 走查 22 项：1440 操作列裁切、legacy 抽屉底栏、移动端企微正文换行、两套主题结构与组件形态统一、主题预览缩略图、加载/空/错误三态与计数口径 |
| `dc027d2` | feat | 工作区同步提交（构建产物/脚本等） |
| `32de32a` | fix(regression) | 功能回归 D-01~D-12：ActionInterceptor LOG 放行、审批退费补退款方式/流水号并默认线下、admin 账号补齐（`PlatformAdminInitializer`）、课酬 SUPERSEDED 版本冻结、合同作废关闭待办、CSP 内联脚本外置、原因入参 body/query 兼容、防锁死 400、续费风险口径、登录页 favicon/缓存、测试优惠清理与公网拦截 |
| `11aadc0` | docs | 功能修复 PR 说明 |
| `1c76792` | refactor(ia) | **IA 合并**：待办四 Tab（审批/教务/财务/合同）、`/pc/approvals` 302、`/api/workbench/summary` 统一计数、审批单同步成待办、`target.path` 统一跳转、消息拆「我的通知/发送记录」、移动底栏调整、移除「提醒中心」文案、`/api/workbench/rules` 只读规则 |
| `fa190d1` | docs | IA 说明、规则接口文档、验收截图（`docs/ia-evidence/`） |
| `b672b0c` | docs | 截图清单修正 |
| `a9bc181` | docs | 部署说明 `DEPLOY-NOTES-1c76792.md` |
| `fab3052` | fix(ui) | **本轮四项修复**：L-01 空库启动（初始化器顺序 + 基线 schema 列）、双主题只换色、移动续费卡重叠、课表角标重复计数（详见第 8 节） |


---

## 3. 迁移清单

### 3.1 本分支新增 / 变更的结构

| 对象 | 变更 | 幂等/兼容说明 |
|---|---|---|
| `msg_send_log.sender_id` | 新增 `BIGINT NULL`，记录消息触发人（定时任务/回调为 NULL） | `MsgSchemaMigration.ensureColumn()`：`ALTER TABLE ... ADD COLUMN` 包在 try/catch 中，列已存在时只写 debug 日志，**可重复启动**；H2 与 MySQL 8 均支持该语法 |
| `sys_user.campus_id` | 基线 `schema.sql` 直接声明 `BIGINT NULL`（原先只由 `CampusSchemaMigration` 在运行期补列） | 空库建表即带该列；已有库仍由迁移补列（失败仅 debug），两条路径都不破坏启动 |
| `sys_user.handover_to_id` / `handover_at` | 基线 `schema.sql` 直接声明 `BIGINT NULL` / `DATETIME NULL`（原先只由 `P1DormantHandoverSchemaMigration` 补列） | 同上，空库与存量库均可启动 |
| `sys_user`（admin） | 种子数据新增 `id=4 / username=admin / PLATFORM_ADMIN`（`data.sql`、`data-h2.sql`） | 仅对**全新初始化的 H2/演示库**生效；已有库由 `PlatformAdminInitializer` 启动补齐（见 5.1） |
| 初始化器顺序 | `PlatformAdminInitializer` 由 `@Order(2)` 改为 `@Order(100)` | 必须晚于全部 `*SchemaMigration`（当前最大 `@Order(74)`），否则空库首次启动时实体查询会读到尚未补列的 `sys_user`；编号越大越晚执行 |
| 其余 schema | 无破坏性变更 | 所有 `*SchemaMigration` 均为 `ApplicationRunner`：`CREATE TABLE IF NOT EXISTS` + `ensureIndex`（失败仅告警），本次未新增表 |

**上线顺序建议**：先启动后端让迁移跑完（`sender_id` 自动补齐），再发布前端；旧前端在迁移后仍可用（新列可空）。

### 3.2 数据侧影响

- `sys_todo` 不迁移表结构，新增 `LEAVE_APPROVAL / REFUND_APPROVAL / STUDENT_CHANGE_APPROVAL` 三类记录（读取待办/汇总时由 `ApprovalTodoSyncService` 幂等生成，2 秒节流、按 `type+refType+refId` 判重）。
- 历史 PENDING 的请假/退费/异动在**首次有人打开待办或工作台**时自动进「审批」Tab；业务单通过/驳回后下一次读取会关闭对应待办。
- 如需清空本次生成的审批待办：

```sql
DELETE FROM sys_todo
 WHERE type IN ('LEAVE_APPROVAL','REFUND_APPROVAL','STUDENT_CHANGE_APPROVAL');
```

---

## 4. 构建与启动

### 4.1 后端（JDK 17 + Maven）

```bash
cd backend
mvn -DskipTests package            # 产物 target/qiming-ai-backend-1.0.0.jar
# 生产（MySQL 等，按现网 profile）
java -jar target/qiming-ai-backend-1.0.0.jar --spring.profiles.active=prod
# 本地验收（H2）
java -jar target/qiming-ai-backend-1.0.0.jar --spring.profiles.active=h2
```

- 健康检查：`GET /api/auth/me` 返回 401 即进程已就绪（未带登录态）。
- 本分支验证：`mvn -DskipTests package` 通过（JDK 17.0.21 / Maven 3.9.9）；H2 实测 `/api/workbench/summary`、`/api/todos`、`/api/msg/logs`、`/api/approvals/*/review`、`/api/refunds/{id}/review`。
- 空库启动实测（`fab3052`，见 4.3）：`Column not found` 0 次，`admin/123456` 登录 200。

### 4.2 前端（Node 20+）

```bash
cd frontend
npm ci
npm run build                      # 产物 frontend/dist
```

- 构建通过（`vite build`，Node 22.23.4，8.06s）。
- 部署：`dist` 静态托管 + SPA 回退（`try_files $uri $uri/ /index.html`），`/api` 反代到后端。
- 若部署在子路径（如 `/qiming/`），构建时设置 `BASE_URL`，`index.html` 中的 `%BASE_URL%theme-boot.js`、`%BASE_URL%favicon.svg` 会随之替换。

### 4.3 空库启动验证（L-01 验收）

步骤与结果（2026-12-17，本机 H2）：

```bash
rm -rf backend/data                                   # 删除本地 H2 数据目录
java -jar target/qiming-ai-backend-1.0.0.jar --spring.profiles.active=h2
```

| 检查项 | 结果 |
|---|---|
| 启动耗时 | `Started QimingApplication in 4.828 seconds` |
| `Column not found` / 建表异常 | 0 次（修复前基线 `sys_user` 缺 `campus_id` / `handover_to_id` 会在此处报错） |
| 种子导入 | `h2 seed data imported`（`H2DataSeeder @Order(1)`） |
| 迁移 | `campus schema ready`、`p1 dormant & handover schema ready` 等全部完成 |
| 初始化器顺序 | 删除 seed 里的 `admin` 后重启，日志 `platform admin created: admin / 123456`，证明其在全部迁移之后执行 |
| 登录 | `POST /api/auth/login admin/123456` → 200，`role=PLATFORM_ADMIN` |
| 关键接口 | `/api/workbench/summary`、`/api/todos?status=PENDING`、`/api/students`、`/api/orders`、`/api/mobile/badges`、`/api/workbench/rules` 均 200 |

证据文件：`ui-evidence/online-fix-2026-12/empty-db-startup.txt`（启动日志摘录）。

---

## 5. 配置项

### 5.1 平台管理员（admin）账号

| 配置 | 默认 | 说明 |
|---|---|---|
| `qiming.platform-admin.password` | `123456` | 首次创建 / 重置时使用的初始密码 |
| `qiming.platform-admin.reset-password` | `false` | 置 `true` 重启一次即把已有 `admin` 密码重置为上面的值，**用完请改回 false** |

- 启动逻辑按用户名 `admin` 判断：不存在则创建；存在但角色不是 `PLATFORM_ADMIN` 只告警不覆盖；仍使用历史默认 `admin888` 的会自动迁移到当前默认密码。
- 生产若已有自定义密码，不会被静默改密。

### 5.2 首屏主题脚本 `theme-boot.js`

- 位置：`frontend/public/theme-boot.js` → 构建后为 `dist/theme-boot.js`（固定路径、不带 hash）。
- `index.html` 用 `<script src="%BASE_URL%theme-boot.js">` 引入，替代原内联脚本，满足 CSP `script-src 'self'`，同时消除主题闪屏。
- 部署要求：不要对该文件做长时间强缓存（建议 `no-cache` 或短 TTL）；不要给它加 hash 或改名，否则旧 `index.html` 引用会 404。
- 读取键：`localStorage.qm_theme`（`legacy` / 其它按 `calm`）。

### 5.3 消息角色与数据范围

| 能力 | 允许角色 |
|---|---|
| 渠道配置 / 模板管理 / 重发 / 测试发送 | `BOSS`、`FINANCE`、`PLATFORM_ADMIN`（`MsgController.requireManager`） |
| 「我的通知」（站内信） | 所有员工；家长走 `/api/msg/inbox` 仅看自己孩子 |
| 「发送记录」 | UI 仅 `BOSS`/`FINANCE`/`PLATFORM_ADMIN`；接口对 `SALES`/`TEACHER` 按 `sender_id = 当前用户` 收窄，家长 403 |

### 5.4 其它

- `GET /api/workbench/summary`：5 秒内存缓存（单实例），完成待办 / 新建待办 / 标记已读 / 审批会主动失效；多实例部署时各实例各自缓存，最多滞后 5 秒。
- `GET /api/workbench/rules`：阶段 3 只读规则协议（无配置 UI）。

### 5.5 `/pc/approvals` 的 nginx 302 规则

IA 合并后审批中心并入 `/pc/todos?tab=approval`，前端路由已做重定向；收藏夹、群公告里的旧链接若仍指向 `/pc/approvals`，建议在网关层再做一次 302，避免老用户落到空页或 404：

```nginx
# 旧审批中心地址 → 待办页「审批」Tab（保留原有 query，如 ?type=REFUND）
location = /pc/approvals {
    return 302 /pc/todos?tab=approval;
}
```

- 带 query 的旧链接（`/pc/approvals?type=refund`）如需保留参数，改用：
  `return 302 /pc/todos?tab=approval&$args;`（`$args` 为空时不会多出 `&`）。
- 该规则只影响 PC 端路由，`/api/approvals` 接口路径不变，无需改写。

---

## 6. 回滚方式

| 范围 | 操作 |
|---|---|
| 整个分支 | `git checkout master` 后重新构建部署即可；PR #6 未合并，合并前不影响远端 `master` |
| 仅 IA 合并 | `git revert 1c76792`（文档提交可保留）；`/pc/approvals` 路由会回到独立页面（`Approvals.vue` 在 `1c76792` 删除，revert 会恢复） |
| 本轮四项修复 | `git revert fab3052`；仅回滚前端也不会导致后端不可用（两侧改动互相独立） |
| 仅双主题统一 | 单独回滚 `frontend/src/styles/calm.css`、`global.css` 两文件即可恢复历史几何差异，无数据影响 |
| 数据库列 | `ALTER TABLE msg_send_log DROP COLUMN sender_id;`（旧代码不读该列，可先回滚代码再删列）。`sys_user.campus_id / handover_to_id / handover_at` 为新增可空列，**不建议删除**：迁移与实体仍会读取，删除会让旧版本启动报 `Column not found` |
| 审批待办数据 | 见 3.2 的 `DELETE` 语句 |
| admin 密码 | 把 `qiming.platform-admin.reset-password` 改回 `false`；如需再次重置临时置 `true` 并重启 |
| 前端缓存 | 回滚后 `theme-boot.js` 路径不变；`index.html` 建议 `no-cache`，避免旧 chunk 404（代码内已有 chunk 失败刷新提示） |

---

## 7. 已知限制 / 验收提醒

1. **移动底栏**：教务类角色为「首页/课表/待办/消息/我的」；销售第二位保留「线索」、财务保留「报表」（课表对这两个角色无权限，避免 403）；试听、企微、点评、反馈、月结、平台管理均在「我的」。
2. **审批并入待办的方式**：读取时同步业务单为待办，不是独立审批表；首次打开待办有一次同步写库，可接受但需知悉。
3. **合同待签待办关闭**：逻辑在 `32de32a`（D-05）修复，合同作废/重签调用 `closePendingByRef` 关闭；badge 读 summary，5 秒内反映。
4. **招生类待办**（转人工/沉睡唤醒/试听未到/质检）暂归「教务」Tab；要单独「招生」Tab 需再评审。
5. 仓库无前后端自动化测试工程，本分支用 H2 + 接口/浏览器截图验收，证据在 `docs/ia-evidence/` 与 `ui-evidence/online-fix-2026-12/`。

---

## 8. `fab3052` 四项修复说明

### 8.1 L-01【P1】空库 H2 无法启动

- 根因：`PlatformAdminInitializer` 原为 `@Order(2)`，早于 `CampusSchemaMigration(@Order 11)` 与 `P1DormantHandoverSchemaMigration(@Order 32)`；基线 `schema.sql` 的 `sys_user` 缺少 `campus_id`、`handover_to_id`，初始化器用实体做 `selectOne` 时把实体全部列带进 SQL，空库首次启动即报列不存在。
- 修改：
  1. 初始化器移到 `@Order(100)`，晚于当前最大迁移编号（74）；
  2. 基线 `backend/src/main/resources/db/schema.sql` 的 `sys_user` 补齐 `campus_id`、`handover_to_id`、`handover_at`。
- 兼容性：三列均为可空新增列，存量 MySQL 由既有迁移幂等补列，空库建表即带列。

### 8.2【P2】双主题非同构 → 只换颜色

- 根因：`calm.css` 同时承担颜色与几何/字体覆层（侧栏 240↔232、标题 22/600 无衬线↔25/400、按钮 30↔32、头像 26↔30、订单行 47↔79.8、移动指标两列↔一列、底栏 61↔64）。
- 修改：把尺寸/字体/圆角/间距/布局全部移入 `global.css` 的「结构统一层」（`[data-theme]` 作用域，两套主题共用）；`calm.css` 只保留颜色声明；字体/圆角/动效 token 统一到共用 `:root`，并新增 `--sidebar-hover-bg` 等颜色 token 承接 legacy 深色侧栏。
- 约束：今后新增主题只允许覆盖颜色 token，禁止在主题层改尺寸/字体/圆角或用 `display:none` 表达主题差异。

### 8.3【P2】移动待办续费卡重叠

- 根因：顶部「续费方案」是 `router-link`（行内元素），`.m-card` 未声明 `display`，卡片高度塌陷，与下方状态筛选重叠 39px。
- 修改：`frontend/src/views/mobile/Todos.vue` 的 `.renew-entry` 增加 `display: block`。
- 验证：390 宽下卡片底 161.2、筛选顶 171.2，间距 10px，重叠 0。

### 8.4【P2】移动课表角标重复计数

- 根因：课表 Tab 角标把 `checkinPending + homeworkTodo + leavesTodo` 相加，待审请假同时出现在「待办」角标里，出现 5 对 3 的重复计数。
- 修改：`frontend/src/layouts/MobileLayout.vue` 的 `bossTodo` 只取 `checkinPending`（课表自身的待点评论次）；请假/作业等审批类事项仍归「待办」。
- 验证：造出 `checkinPending=4 / leavesTodo=1 / todos=3` 的场景，课表角标 4、待办 3（修复前为 5）。

### 8.5 双主题一致性实测（1440×900）

| 元素 | calm | legacy |
|---|---|---|
| 侧栏宽 | 240px | 240px |
| 页面标题 字号/字重/字体 | 22px / 600 / 系统无衬线 | 相同 |
| 按钮高 / 圆角 | 30px / 8px | 相同 |
| 表格头像 | 26×26 | 相同 |
| 订单行高 / td 内边距 | 47px / 10px 8px（nowrap） | 相同 |
| 卡片圆角 / 内边距 | 12px / 20px | 相同 |
| 移动指标列 / 底栏高 | 2 列 / 61px | 2 列 / 61px |

唯一差异为颜色（如标题 `rgb(23,25,27)` vs `rgb(15,59,53)`）。原始数据见 `ui-evidence/online-fix-2026-12/computed-styles.json`，截图同名目录 `pc-students-*.png`、`m-*-390-*.png`。

