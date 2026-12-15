import http from './index'

// P0-6 网报 / 在线商城：公开接口与校方配置接口统一走共享 API 层，
// 登录态、租户头、错误码与超时处理保持一致
const base = import.meta.env.BASE_URL

const code = (value) => encodeURIComponent(String(value || ''))

export const shopApi = {
  // 公开课程目录：课程 + 班级余位 + 可用优惠提示（orgCode 可传机构 id 或商城编号）
  courses: (orgCode) => http.get(`/public/shop/${code(orgCode)}/courses`),
  // 自助报名：classId + 孩子/家长/手机 + 可选优惠方案 + 支付渠道
  enroll: (orgCode, payload) => http.post(`/public/shop/${code(orgCode)}/enroll`, payload),
  // 订单查询：订单号 / 支付单号 + 报名手机号（后端只校验后 4 位）
  order: (orgCode, tradeNo, phone) =>
    http.get(`/public/shop/${code(orgCode)}/orders/${code(tradeNo)}`, { params: { phone } }),
  // 校方配置：商城编号、展示文案、上架课程与班级
  config: () => http.get('/shop/config'),
  saveConfig: (payload) => http.put('/shop/config', payload)
}

// 商城分享二维码图片地址（后端按商城编号生成 PNG，可直接下载印刷）
export const shopQrUrl = (orgCode) =>
  `${`${base}api`.replace('//', '/')}/public/shop/${code(orgCode)}/qr.png`
