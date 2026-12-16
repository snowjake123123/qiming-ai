import http from './index'

// 操作级权限（动作权限）：矩阵读取 / 保存 / 动作日志
// 保存时 role + actions 为必填，enforce 可选（LOG 只记录 / DENY 拦截）
// reason 走 query：permission.edit 属于需原因动作
export const actionPermApi = {
  get: () => http.get('/action-perms'),
  save: (payload, reason) => http.put('/action-perms', payload, { params: { reason: reason || '' } }),
  logs: (limit = 20) => http.get('/action-perms/logs', { params: { limit } }),
  me: () => http.get('/action-perms/me')
}
