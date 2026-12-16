// 错题打印：纯前端新窗口输出，不新增后端接口。
// PC 可在点击后先开窗再异步取全量；家长端直接打印当前列表。

import { cssColor } from '../theme'

const escapeHtml = (value) => String(value ?? '')
  .replaceAll('&', '&amp;')
  .replaceAll('<', '&lt;')
  .replaceAll('>', '&gt;')
  .replaceAll('"', '&quot;')
  .replaceAll("'", '&#39;')
  .replace(/\r?\n/g, '<br>')

const localDate = () => {
  const d = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

const docHtml = ({ studentName, date, items, title }) => {
  const rows = (items || []).map((w, index) => `
    <article class="wrong">
      <h2>错题 ${index + 1}</h2>
      <div class="question">${escapeHtml(w.question || '—')}</div>
      <dl>
        <div><dt>孩子作答</dt><dd>${escapeHtml(w.studentAnswer || '未作答')}</dd></div>
        <div><dt>正确答案</dt><dd>${escapeHtml(w.correctAnswer || '—')}</dd></div>
        <div><dt>知识点</dt><dd>${escapeHtml(w.knowledgePoint || '未分类')}</dd></div>
        <div><dt>错误次数</dt><dd>${escapeHtml(w.wrongCount ?? 0)} 次</dd></div>
      </dl>
    </article>`).join('')
  return `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<title>${escapeHtml(title || '错题本打印')}</title>
<style>
  /* 新窗口拿不到主文档的 CSS 变量，打印前把当前主题值写进来 */
  :root { --pine: ${cssColor('--pine')}; --pine-deep: ${cssColor('--pine-deep')}; }
  @page { margin: 16mm; }
  * { box-sizing: border-box; }
  body { margin: 0; color: #1f2925; font: 14px/1.7 -apple-system, BlinkMacSystemFont, "Segoe UI", "Microsoft YaHei", sans-serif; }
  header { padding-bottom: 12px; border-bottom: 2px solid var(--pine); }
  h1 { margin: 0 0 6px; font-size: 22px; }
  .meta { color: #5d6b65; font-size: 13px; }
  .wrong { padding: 14px 0; border-bottom: 1px dashed #b9c4bf; break-inside: avoid; }
  .wrong h2 { margin: 0 0 6px; color: var(--pine); font-size: 15px; }
  .question { white-space: normal; word-break: break-word; font-weight: 600; }
  dl { display: grid; grid-template-columns: 1fr 1fr; gap: 4px 18px; margin: 10px 0 0; }
  dl div { display: flex; gap: 6px; min-width: 0; }
  dt { flex: none; color: #68766f; }
  dd { margin: 0; word-break: break-word; }
  .empty { padding: 30px 0; text-align: center; color: #68766f; }
  @media print { .no-print { display: none; } }
</style></head><body>
<header><h1>${escapeHtml(title || '错题本')}</h1>
<div class="meta">学员：${escapeHtml(studentName || '—')}　打印日期：${escapeHtml(date || localDate())}　共 ${(items || []).length} 题</div></header>
${rows || '<p class="empty">暂无错题</p>'}
<script>window.addEventListener('load', function () { setTimeout(function () { window.print(); }, 120); });<\/script>
</body></html>`
}

export const openPrintWindow = () => {
  const printWindow = window.open('', '_blank', 'width=900,height=700')
  if (!printWindow) return null
  try {
    printWindow.document.write('<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>正在准备打印</title></head><body style="font-family:sans-serif;padding:24px">正在整理错题，请稍候…</body></html>')
    printWindow.document.close()
  } catch (e) {
    // 窗口已打开但文档暂不可写时，仍允许后续 render 尝试
  }
  return printWindow
}

export const renderWrongbookPrint = (printWindow, options) => {
  if (!printWindow || printWindow.closed) return false
  printWindow.document.open()
  printWindow.document.write(docHtml({ ...options, date: options?.date || localDate() }))
  printWindow.document.close()
  printWindow.focus?.()
  return true
}

/** 未预开窗口时使用；返回 false 表示浏览器拦截了弹窗 */
export const printWrongbook = (options) => {
  const printWindow = openPrintWindow()
  if (!printWindow) return false
  return renderWrongbookPrint(printWindow, options)
}

export const printWrongItem = (item, studentName) => printWrongbook({
  title: '错题打印',
  studentName,
  items: [item]
})
