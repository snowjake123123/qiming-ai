import http from './index'

// P2-16 学员积分 / 会员体系：复用统一 API 层，登录态、租户头、错误码与超时处理保持一致

export const pointsApi = {
  // 积分规则（校长 / 平台管理员）
  rules: () => http.get('/points/rules'),
  saveRules: (payload) => http.put('/points/rules', payload),

  // 学员积分：余额 + 最近明细
  student: (studentId, limit) => http.get(`/points/students/${studentId}`, { params: limit ? { limit } : {} }),
  // 老师 / 校长手动加减积分（活动奖励），原因必填
  adjust: (payload) => http.post('/points/adjust', payload),

  // 积分礼品：all=true 时返回含已下架的完整列表（校长管理用）
  goods: (params) => http.get('/points/goods', { params: params || {} }),
  createGoods: (payload) => http.post('/points/goods', payload),
  updateGoods: (id, payload) => http.put(`/points/goods/${id}`, payload),
  removeGoods: (id) => http.delete(`/points/goods/${id}`),
  // 老师 / 校长代学员兑换
  redeem: (payload) => http.post('/points/redeem', payload),

  // 实物礼品履约：status=PENDING / FULFILLED / CANCELED，空值返回全部
  redemptions: (status) => http.get('/points/redemptions', { params: status ? { status } : {} }),
  fulfillRedemption: (id) => http.post(`/points/redemptions/${id}/fulfill`),
  cancelRedemption: (id) => http.post(`/points/redemptions/${id}/cancel`),

  // 家长端：只能看自己孩子，兑换后返回剩余积分
  parentSummary: () => http.get('/parent/points'),
  parentRedeem: (goodsId) => http.post('/parent/points/redeem', { goodsId })
}
