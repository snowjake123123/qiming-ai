import http from './index'

// P1-9 角色与权限矩阵：校长 / 平台管理员可读写全部角色配置，其他角色只读自己那一份（用于前端隐藏菜单）
// reason 走 query：动作权限的需原因校验在拦截器里读取
export const permissionApi = {
  get: () => http.get('/permissions'),
  save: (payload, reason) => http.put('/permissions', payload, { params: { reason: reason || '' } }),
  remove: (role, reason) => http.delete(`/permissions/roles/${encodeURIComponent(role)}`,
    { params: { reason: reason || '' } })
}
