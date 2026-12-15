import http from './index'

// P1-9 角色与权限矩阵：校长 / 平台管理员可读写全部角色配置，其他角色只读自己那一份（用于前端隐藏菜单）
export const permissionApi = {
  get: () => http.get('/permissions'),
  save: (payload) => http.put('/permissions', payload),
  remove: (role) => http.delete(`/permissions/roles/${encodeURIComponent(role)}`)
}
