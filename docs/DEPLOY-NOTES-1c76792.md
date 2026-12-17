# 启明AI · 交付与部署说明（HEAD = b672b0c / 代码提交 1c76792）

- 生成时间：2026-12-16
- 分支：`feature/ui-fix-online-2026-12`
- base：`master` = `0c2102f`（Merge PR #5）
- 代码提交：`1c76792`（本交付标识用它命名）；文档提交：`fa190d1`、`b672b0c`
- 状态：**未推送、未合并、未部署**，仅本地构建与 H2 实测
- 关联说明：`pr-body.md`（同目录副本）、仓库内 `docs/待办与消息规则配置.md`

---

## 1. 交付物清单

| 文件 | 说明 |
|---|---|
| `qiming-ai-full-1c76792.bundle` | 含 `feature/ui-fix-online-2026-12`（HEAD `b672b0c`）与 `master`（`0c2102f`）两个引用，`git bundle verify` 显示「记录一个完整历史」 |
| `0004-online-ia.patch` | `git format-patch master..HEAD --stdout`，共 7 个补丁；在 `master` 上 `git am` 后工作树与 HEAD 一致（含 `docs/ia-evidence` 截图二进制补丁，体积偏大属正常） |
| `DEPLOY-NOTES-1c76792.md` | 本文件 |
| `pr-body.md` | PR 说明副本（含 UI 22 项、功能回归 D-01~D-12、IA 合并 4.1~4.5） |

使用方式：

```bash
# 方式 A：从 bundle 克隆（推荐，能拿到两个分支）
git clone qiming-ai-full-1c76792.bundle qiming-ai
git -C qiming-ai checkout feature/ui-fix-online-2026-12

# 方式 B：在已有 master 仓库上应用补丁
git checkout master
git am 0004-online-ia.patch
# 校验：git diff --stat feature/ui-fix-online-2026-12  # 应为空
```

> 注意：如果本地是浅克隆（`git rev-parse --is-shallow-repository` 为 true，`git log` 里出现 `grafted`），会看不到 `658d5af` / `32de32a` / `1c76792` 等提交，`format-patch master..HEAD` 也会退化成「整棵树」的巨大补丁。处理办法：
>
> ```bash
> git fetch --unshallow origin     # 公开仓库可直接拉全历史（本次导出前已执行）
> ```
>
> 本 bundle 是在补全历史之后导出的，含 `master` 起点以来的全部 52 个提交，`git bundle verify` 显示「记录一个完整历史」。

---

## 2. 提交清单（master..HEAD，共 7 个）

| 提交 | 类型 | 内容 |
|---|---|---|
| `658d5af` | fix(ui) | 线上 UI 走查 22 项：1440 操作列裁切、legacy 抽屉底栏、移动端企微正文换行、两套主题结构与组件形态统一、主题预览缩略图、加载/空/错误三态与计数口径 |
| `dc027d2` | feat | 工作区同步提交（构建产物/脚本等） |
| `32de32a` | fix(regression) | 功能回归 D-01~D-12：ActionInterceptor LOG 放行、审批退费补退款方式/流水号并默认线下、admin 账号补齐（`PlatformAdminInitializer`）、课酬 SUPERSEDED 版本冻结、合同作废关闭待办、CSP 内联脚本外置、原因入参 body/query 兼容、防锁死 400、续费风险口径、登录页 favicon/缓存、测试优惠清理与公网拦截 |
| `11aadc0` | docs | 功能修复 PR 说明 |
| `1c76792` | refactor(ia) | **本次 IA 合并**：待办四 Tab（审批/教务/财务/合同）、`/pc/approvals` 302、`/api/workbench/summary` 统一计数、审批单同步成待办、`target.path` 统一跳转、消息拆「我的通知/发送记录」、移动底栏调整、移除「提醒中心」文案、`/api/workbench/rules` 只读规则 |
| `fa190d1` | docs | IA 说明、规则接口文档、验收截图（`docs/ia-evidence/`） |
| `b672b0c` | docs | 截图清单修正 |

---

## 3. 迁移清单

### 3.1 本分支新增 / 变更的结构

| 对象 | 变更 | 幂等/兼容说明 |
|---|---|---|
| `msg_send_log.sender_id` | 新增 `BIGINT NULL`，记录消息触发人（定时任务/回调为 NULL） | `MsgSchemaMigration.ensureColumn()`：`ALTER TABLE ... ADD COLUMN` 包在 try/catch 中，列已存在时只写 debug 日志，**可重复启动**；H2 与 MySQL 8 均支持该语法 |
| `sys_user`（admin） | 种子数据新增 `id=4 / username=admin / PLATFORM_ADMIN`（`data.sql`、`data-h2.sql`） | 仅对**全新初始化的 H2/演示库**生效；已有库由 `PlatformAdminInitializer` 启动补齐（见 5.1） |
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

- 健康检查：`GET /api/auth/login` 返回 401 即进程已就绪（需要登录态）。
- 本分支验证：`mvn -DskipTests package` 通过；H2 实测 `/api/workbench/summary`、`/api/todos`、`/api/msg/logs`、`/api/approvals/*/review`、`/api/refunds/{id}/review`。

### 4.2 前端（Node 20+）

```bash
cd frontend
npm ci
npm run build                      # 产物 frontend/dist
```

- 构建通过（最终源码重建）。
- 部署：`dist` 静态托管 + SPA 回退（`try_files $uri $uri/ /index.html`），`/api` 反代到后端。
- 若部署在子路径（如 `/qiming/`），构建时设置 `BASE_URL`，`index.html` 中的 `%BASE_URL%theme-boot.js`、`%BASE_URL%favicon.svg` 会随之替换。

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
| 整个分支 | `git checkout master` 后重新构建部署即可；本分支未推送，不影响远端 |
| 仅 IA 合并 | `git revert 1c76792`（文档提交可保留）；`/pc/approvals` 路由会回到独立页面（`Approvals.vue` 在 `1c76792` 删除，revert 会恢复） |
| 数据库列 | `ALTER TABLE msg_send_log DROP COLUMN sender_id;`（旧代码不读该列，可先回滚代码再删列） |
| 审批待办数据 | 见 3.2 的 `DELETE` 语句 |
| admin 密码 | 把 `qiming.platform-admin.reset-password` 改回 `false`；如需再次重置临时置 `true` 并重启 |
| 前端缓存 | 回滚后 `theme-boot.js` 路径不变；`index.html` 建议 `no-cache`，避免旧 chunk 404（代码内已有 chunk 失败刷新提示） |

---

## 7. 已知限制 / 验收提醒

1. **移动底栏**：教务类角色为「首页/课表/待办/消息/我的」；销售第二位保留「线索」、财务保留「报表」（课表对这两个角色无权限，避免 403）；试听、企微、点评、反馈、月结、平台管理均在「我的」。
2. **审批并入待办的方式**：读取时同步业务单为待办，不是独立审批表；首次打开待办有一次同步写库，可接受但需知悉。
3. **合同待签待办关闭**：逻辑在 `32de32a`（D-05）修复，合同作废/重签调用 `closePendingByRef` 关闭；badge 读 summary，5 秒内反映。
4. **招生类待办**（转人工/沉睡唤醒/试听未到/质检）暂归「教务」Tab；要单独「招生」Tab 需再评审。
5. 仓库无前后端自动化测试工程，本分支用 H2 + 接口/浏览器截图验收，证据在 `docs/ia-evidence/`。
