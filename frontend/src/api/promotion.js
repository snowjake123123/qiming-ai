import http from './index'

// P0-5 优惠方案与价格策略：复用统一 API 层，登录态、租户头、错误码与超时处理保持一致

export const promotionApi = {
  // 方案列表：status 为 ALL / PENDING / APPROVED / REJECTED / EXPIRED
  list: (params) => http.get('/promotions', { params: params || {} }),
  detail: (id) => http.get(`/promotions/${id}`),
  create: (payload) => http.post('/promotions', payload),
  update: (id, payload) => http.put(`/promotions/${id}`, payload),
  remove: (id) => http.delete(`/promotions/${id}`),
  // 审批：status = APPROVED 通过 / REJECTED 驳回
  review: (id, payload) => http.post(`/promotions/${id}/review`, payload),
  // 停用：用过的方案只能停用，不能再用于新订单
  stop: (id) => http.post(`/promotions/${id}/stop`),
  // 下单页试算：给定学员 + 订单原价，返回可用优惠与折后应付
  preview: (payload) => http.post('/promotions/preview', payload),
  // 订单优惠明细：订单详情展示用了哪条优惠
  applies: (orderId) => http.get('/promotions/applies', { params: { orderId } })
}
