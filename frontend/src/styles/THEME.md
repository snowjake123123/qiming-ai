# 主题 Token 说明（Calm / 经典松绿）

## 入口

- 主题写在 `<html data-theme="calm|legacy">`，默认 `calm`。
- 切换与持久化见 `frontend/src/theme.js`：
  - `localStorage` 键：`qm_theme`
  - 首屏在 `index.html` 内联脚本里先应用，避免闪屏
  - 同浏览器多标签通过 `storage` 事件同步
- 当前仓库没有用户偏好接口，因此只落本机；后续新增用户设置接口时，在 `setTheme` 成功后补一次保存即可。

## 语义变量（`--c-*`）

| 语义 | 用途 |
|---|---|
| `--c-bg` / `--c-surface` / `--c-surface-2` / `--c-surface-3` | 页面底、卡片、次级面、控件底 |
| `--c-border` / `--c-border-strong` | 分隔线与强调边框 |
| `--c-text` / `--c-text-2` / `--c-muted` | 主文字、次文字、辅助文字 |
| `--c-accent` / `--c-accent-hover` / `--c-accent-soft` | 品牌色，只用于主操作与选中态 |
| `--c-danger` / `--c-danger-soft` | 风险、欠费、作废 |
| `--c-warning` / `--c-warning-soft` | 待处理、到期提醒 |
| `--c-success` / `--c-success-soft` | 已完成、已收清 |

字体、圆角、阴影、动效同样走 token：`--font-sans`、`--font-mono`、`--r-sm`、`--r-lg`、`--shadow-1/2`、`--dur-fast/base`。

字体与几何两套主题完全一致：`--font-sans` 使用系统字体栈（`-apple-system / PingFang SC / Microsoft YaHei / Noto Sans SC`），`--font-mono` 使用系统等宽栈，不声明未随包发布的 Inter / JetBrains Mono；`--r-sm: 8px`、`--r-lg: 12px` 两套主题共用，主题只负责颜色、阴影与语义色。

结构性规则（设置分节导航、抽屉底部操作、表格吸顶、主题预览卡）放在 `global.css`，禁止在主题层用 `display:none` 或改布局来表达主题差异。

## 旧变量与 `--cinnabar` 拆分

`--paper / --card / --ink* / --pine* / --line* / --kai / --num` 作为旧变量别名保留，值指向语义 token，历史页面无需逐个改模板。

`--cinnabar` 必须拆成两个语义：

- 主操作、选中、价格强调 → `--c-accent`
- 风险、欠费、作废、删除 → `--c-danger`

为了兼容老代码，`--cinnabar` 别名指向 `--c-danger`；新代码禁止再用 `--cinnabar` 表达主操作。

## 主题覆盖层

- `global.css`：两套 token 定义 + 基础组件（按钮、输入、表格、卡片、抽屉、标签、空态、分页）。
- `calm.css`：Calm 主题的视觉覆盖层，全部选择器以 `[data-theme="calm"]` 作用域开头；`legacy` 不受影响，精确还原历史松绿 / 米色 / 朱砂视觉。

## 暗色主题 TODO

暗色 token 已在设计文档 `UI-DESIGN-SYSTEM-v1.md` 中给出（`html.calm-dark`），本轮只保证 Calm 亮色完整：

- 未启用第三主题，避免半成品暗色影响主流程。
- 后续实现方式：在 `global.css` 增加 `[data-theme="calm-dark"]` token 块，复用同一套语义变量与 `calm.css` 结构覆盖；ECharts 等 Canvas 图形通过 `cssColor()` 取实时值。
- 验收：暗色下正文对比度 ≥ 4.5:1、主操作唯一、13 页截图与亮色一一对应。

## 新增页面约束

1. 只用 `--c-*` 与字体 / 圆角 / 间距 token，不写死十六进制颜色。
2. 主操作每屏最多一个；风险操作使用 `--c-danger`，不得复用品牌色。
3. 数字使用 `--font-mono`，正文不超过 16px。
