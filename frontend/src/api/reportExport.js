const base = import.meta.env.BASE_URL

// 报表 PDF 与 CSV 都走原生 fetch：文件流不能被 axios 的 JSON 解包处理
const authHeaders = () => {
  const headers = {}
  const token = localStorage.getItem('qm_token') || ''
  if (token) headers.Authorization = `Bearer ${token}`
  // 平台管理员切换企业、校长切换校区时，导出跟着当前上下文走
  const org = localStorage.getItem('qm_active_org')
  if (org) headers['X-Org-Id'] = org
  const campus = localStorage.getItem('qm_campus_id')
  if (campus) headers['X-Campus-Id'] = campus
  return headers
}

const triggerDownload = (blob, fileName) => {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
}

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
  const stamp = new Date().toISOString().slice(0, 10).replace(/-/g, '')
  triggerDownload(blob, `reports-${reportType}-${stamp}.csv`)
}

/**
 * 导出报表 PDF（规格第五节）：
 * - ≤2000 行：直接返回 PDF 文件流，浏览器立即下载；
 * - >2000 行：返回 202 + taskId，页面提示“已加入下载中心”，到下载中心取文件。
 * @returns {Promise<{ async: boolean, taskId?: string, rowCount?: number, fileName?: string }>}
 */
export const exportReportPdf = async ({ code, from, to, campusId, filters }) => {
  const res = await fetch(`${base}api/reports/${code}/export/pdf`, {
    method: 'POST',
    headers: { ...authHeaders(), 'Content-Type': 'application/json' },
    body: JSON.stringify({ from, to, campusId: campusId || null, filters: filters || {} })
  })
  if (res.status === 202) {
    const body = await res.json()
    if (body.code !== 0) throw new Error(body.message || '导出失败')
    return { async: true, ...body.data }
  }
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
  const disposition = res.headers.get('Content-Disposition') || ''
  const match = /filename\*=UTF-8''([^;]+)/i.exec(disposition)
  const fileName = match ? decodeURIComponent(match[1]) : `report-${code}.pdf`
  triggerDownload(await res.blob(), fileName)
  return { async: false, fileName, rowCount: Number(res.headers.get('X-Report-Rows') || 0) }
}

/** 下载中心列表（默认只看自己的任务） */
export const listReportExportTasks = async (mine = '1') => {
  const res = await fetch(`${base}api/reports/export/tasks?mine=${encodeURIComponent(mine)}`, {
    headers: authHeaders()
  })
  const body = await res.json()
  if (!res.ok || body.code !== 0) throw new Error(body.message || '下载中心加载失败')
  return body.data || []
}

/** 按任务下载已生成的 PDF（过期会返回 410 文案） */
export const downloadReportExportFile = async (taskId, fileName) => {
  const res = await fetch(`${base}api/reports/export/tasks/${taskId}/file`, { headers: authHeaders() })
  if (!res.ok) {
    let message = '下载失败，请稍后重试'
    try {
      const body = await res.json()
      message = body.message || message
    } catch (e) {
      // 保留默认文案
    }
    throw new Error(message)
  }
  triggerDownload(await res.blob(), fileName || `report-${taskId}.pdf`)
}

