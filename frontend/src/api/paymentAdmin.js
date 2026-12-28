import http from './index'

// 校长 / 平台管理员的支付配置入口。
// 复用 api/index.js 的 axios 实例（登录态、机构 / 校区请求头与统一错误提示），
// 不改 api/index.js，也不影响家长端已有的 api/payment.js。
export const paymentAdminApi = {
  // 返回 wechat / alipay 的 enabled、ready、appId、mchId、notifyUrl，
  // 以及 apiKeyFilled / privateKeyFilled / publicKeyFilled；密钥不回传明文。
  getConfig: () => http.get('/payments/config'),
  // 严格按 PaymentController -> PaymentService.saveConfig 的结构提交：
  // {
  //   wechat: { enabled, appId, mchId, apiKey, notifyUrl },
  //   alipay: { enabled, appId, privateKey, publicKey, notifyUrl },
  //   mockEnabled
  // }
  // 密钥字段留空时后端保留原值；如需清空可额外传 clearApiKey / clearPrivateKey / clearPublicKey。
  saveConfig: (payload) => http.put('/payments/config', payload),

  // 微信支付 APIv3（规格 1.2，共 14 项，按校区独立保存）：密钥只写不读，返回掩码与 has 标记。
  // campusId 为真实校区 ID（机构还没建校区时才用 0 兜底）；保存时后端做格式 + 连通性自检，不通过会强制关闭该校区入口并回传 selfCheck。
  getV3Config: (campusId) => http.get('/pay/config', { params: { campusId } }),
  saveV3Config: (payload) => http.put('/pay/config', payload),
  // 逐校区自检：不保存配置，只回传该校区当前是否可用
  selfCheckV3Config: (campusId) => http.post('/pay/config/self-check', null, { params: { campusId } }),
  // 从总部复制 14 项参数到该校区
  copyV3FromHq: (campusId) => http.post('/pay/config/copy-hq', { campusId }),

  // 支付宝校区级配置（新版校区级支付体系，按校区独立保存）：私钥只写不读，返回掩码与 has 标记
  getAlipayConfig: (campusId) => http.get('/pay/alipay-config', { params: { campusId } }),
  saveAlipayConfig: (payload) => http.put('/pay/alipay-config', payload),
  selfCheckAlipayConfig: (campusId) => http.post('/pay/alipay-config/self-check', null, { params: { campusId } }),
  copyAlipayFromHq: (campusId) => http.post('/pay/alipay-config/copy-hq', { campusId })
}
