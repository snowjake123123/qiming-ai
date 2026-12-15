import http from './index'

// P0-4 家长端在线支付：下单、查单、渠道能力与模拟支付。
// 沿用 api/index.js 的 axios 实例，自动带上登录 token 与机构 / 校区请求头。
export const paymentApi = {
  // 可选支付方式：只返回渠道是否配置好，不含任何密钥
  channels: () => http.get('/payments/channels'),
  // 发起支付：channel = WECHAT / ALIPAY / OFFLINE，clientType = H5 / PC
  create: (payload) => http.post('/payments/create', payload),
  // 查询支付状态：家长端支付后轮询
  query: (outTradeNo) => http.get(`/payments/${outTradeNo}`),
  // 订单支付记录：PC 订单详情展示
  byOrder: (orderId) => http.get('/payments', { params: { orderId } }),
  // 支付配置：仅校长 / 平台管理员可读写，密钥只回显是否已填
  config: () => http.get('/payments/config'),
  saveConfig: (payload) => http.put('/payments/config', payload)
}
