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

  // 微信支付 APIv3（规格 1.2，共 14 项）：私钥 / APIv3 密钥只写不读，返回掩码与 has 标记。
  // 保存时后端做格式 + 连通性自检，不通过会强制关闭入口并回传 selfCheck。
  getV3Config: () => http.get('/pay/config'),
  saveV3Config: (payload) => http.put('/pay/config', payload)
}
