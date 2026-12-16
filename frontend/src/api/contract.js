import http from './index'

// P0-4 电子合同：按订单生成 HTML 合同、家长在线签署。
export const contractApi = {
  // 生成合同：已签的不能重新生成，未签的按最新模板刷新
  generate: (orderId) => http.post('/contracts/generate', null, { params: { orderId } }),
  // 订单下的合同列表
  byOrder: (orderId) => http.get('/contracts', { params: { orderId } }),
  // 合同详情：带 contentHtml，可直接内嵌展示
  detail: (id) => http.get(`/contracts/${id}`),
  // 家长签署：记录签署人、时间与 IP，已签署不可重复签
  sign: (id, payload) => http.post(`/contracts/${id}/sign`, payload || {}),
  // 校方代签：动作权限 contract.sign + 必填原因（query 供拦截器校验）
  counterSign: (id, payload, reason) => http.post(`/contracts/${id}/counter-sign`, payload || {},
    { params: { reason } }),
  // 提交签署：草稿 → 待签署
  submit: (id) => http.post(`/contracts/${id}/submit`),
  // 重签：旧版作废 + 新版 v+1，parentContractId 串版本链；reason 同步放 query 供动作权限校验
  resign: (id, reason) => http.post(`/contracts/${id}/resign`, { reason }, { params: { reason } }),
  // 作废：保留合同与审计字段，不物理删除；作废原因必填（动作权限 reason 校验）
  voidContract: (id, reason) => http.post(`/contracts/${id}/void`, null, { params: { reason } }),
  // 生成补充协议：部分退费 / 转班 / 改课包时主合同不动
  supplement: (orderId, reason) => http.post('/contracts/supplement', { reason },
    { params: { orderId, reason } }),
  // 物理删除仅草稿可用，其它状态后端返回 403
  deleteDraft: (id) => http.delete(`/contracts/${id}`),
  // 家长端：自己孩子的合同
  parentContracts: () => http.get('/parent/contracts'),
  // 合同操作时间线：生成 / 提交 / 签署 / 作废 / 重签 / 补充协议 / 删除 / 导出
  events: (id) => http.get(`/contracts/${id}/events`),
  // 导出留痕：打印或存 PDF 前记一条 EXPORT 事件
  exportRecord: (id) => http.post(`/contracts/${id}/export`),
  // 历史合同编号回填：dryRun=true 只出报告，false 真正写库
  backfill: (dryRun) => http.post('/contracts/backfill', null, { params: { dryRun } }),
  // 机构合同模板：仅 BOSS / PLATFORM_ADMIN，读写 org_setting.contract_template
  template: () => http.get('/contracts/template'),
  saveTemplate: (content) => http.put('/contracts/template', { content })
}

// P0-4 电子发票：家长 / 前台申请，校方开具或驳回。
export const invoiceApi = {
  apply: (payload) => http.post('/invoices/apply', payload),
  // 校方列表：status = ALL / APPLIED / ISSUED / REJECTED，可按订单过滤
  list: (params) => http.get('/invoices', { params: params || {} }),
  issue: (id, payload) => http.put(`/invoices/${id}/issue`, payload),
  reject: (id, remark) => http.put(`/invoices/${id}/reject`, { remark }),
  // 家长端：自己孩子的发票
  parentInvoices: () => http.get('/parent/invoices')
}

// 合同与发票都要「打印 / 另存 PDF」，PC 与家长端共用这一个新窗口打印入口
export const printHtmlDocument = (html, title) => {
  const win = window.open('', '_blank')
  if (!win) {
    throw new Error('浏览器拦截了弹窗，请允许弹窗后重试')
  }
  win.document.write(`<!doctype html><html><head><meta charset="utf-8" />
<title>${title || '电子合同'}</title>
<style>
  body { font-family: -apple-system, "PingFang SC", "Microsoft YaHei", sans-serif; color: #22302a; line-height: 1.9; padding: 32px 40px; }
  h2 { text-align: center; } h3 { margin-top: 18px; font-size: 15px; }
  p { margin: 6px 0; font-size: 14px; }
</style></head><body>${html || ''}</body></html>`)
  win.document.close()
  win.focus()
  win.print()
}
