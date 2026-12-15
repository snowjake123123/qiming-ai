import http from './index'

// 家长端微信绑定：复用统一 API 层，登录态、租户头、错误码与超时处理保持一致

export const parentBindApi = {
  status: () => http.get('/parent/bind-status'),
  refresh: () => http.post('/parent/bind-refresh')
}
