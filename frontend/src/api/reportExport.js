const base = import.meta.env.BASE_URL

/**
 * 导出报表 CSV（P1-8）：响应是 CSV 文件流，沿用原生 fetch 下载
 * （axios 实例会按 JSON 解包，取不到文件内容）
 * @param {{ type: string, from?: string, to?: string, campusId?: string|number }} options
 */
export const exportReportCsv = async ({ type, from, to, campusId }) => {
  const token = localStorage.getItem('qm_token') || ''
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  // 平台管理员切换企业时，导出也要跟着当前企业走
  const org = localStorage.getItem('qm_active_org')
  if (org) headers['X-Org-Id'] = org

  const reportType = type || 'overview'
  const params = new URLSearchParams({ type: reportType })
  if (from) params.set('from', from)
  if (to) params.set('to', to)
  if (campusId) params.set('campusId', String(campusId))

  const res = await fetch(`${base}api/reports/export?${params.toString()}`, { headers })
  if (!res.ok) {
    let message = '导出失败，请稍后重试'
    try {
      const body = await res.json()
      message = body.message || message
    } catch (e) {
      // 非 JSON 响应时保留默认文案
    }
    throw new Error(message)
  }
  const blob = await res.blob()
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  const stamp = new Date().toISOString().slice(0, 10).replace(/-/g, '')
  link.href = url
  link.download = `reports-${reportType}-${stamp}.csv`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
}
