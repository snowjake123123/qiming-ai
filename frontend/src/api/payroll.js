import http from './index'

const base = import.meta.env.BASE_URL

// 教师课酬：规则配置、月度生成、复核与列表。沿用 api/index.js 的 axios 实例，
// 自动带上登录 token 与机构 / 校区请求头
export const payrollApi = {
  // teacherId 为空时不带参数，避免后端把空串当老师编号解析
  rules: (teacherId) => http.get('/payroll/rules', { params: teacherId ? { teacherId } : {} }),
  saveRules: (teacherId, payload) => http.put('/payroll/rules', payload, { params: teacherId ? { teacherId } : {} }),
  list: (month) => http.get('/payroll', { params: { month } }),
  generate: (month) => http.post('/payroll/generate', null, { params: { month } }),
  update: (id, payload) => http.put(`/payroll/${id}`, payload),
  reset: (id) => http.post(`/payroll/${id}/reset`),
  pay: (id, reason) => http.post(`/payroll/${id}/pay`, null, { params: { reason } }),
  reverse: (id, reason) => http.post(`/payroll/${id}/reverse`, { reason }, { params: { reason } }),
  supplement: (payload) => http.post('/payroll/supplement', payload),
  mine: (month) => http.get('/payroll/me', { params: month ? { month } : {} }),
  detail: (id) => http.get(`/payroll/${id}`),
  remove: (id) => http.delete(`/payroll/${id}`)
}

// 导出 CSV 用原生 fetch：响应体是二进制文件，axios 实例会按 JSON 解包导致取不到内容
export const exportPayrollCsv = async (month) => {
  const token = localStorage.getItem('qm_token') || ''
  const res = await fetch(`${base}api/payroll/export?month=${encodeURIComponent(month || '')}`, {
    headers: token ? { Authorization: `Bearer ${token}` } : {}
  })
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
  link.href = url
  link.download = `teacher-payroll-${month || 'current'}.csv`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
}
