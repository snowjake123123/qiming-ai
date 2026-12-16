import http from './index'

// 历史 GIFT 补发：差异清单 / 预演 / 批量执行 / 单笔补发；执行与单笔必须带原因
export const giftBackfillApi = {
  diff: (params) => http.get('/admin/gift-backfill/diff', { params }),
  dryRun: (params) => http.post('/admin/gift-backfill/dry-run', null, { params }),
  execute: (payload, reason) => http.post('/admin/gift-backfill/execute', payload, { params: { reason } }),
  runs: (params) => http.get('/admin/gift-backfill/runs', { params }),
  single: (orderId, reason) => http.post(`/orders/${orderId}/gift-backfill`, { reason }, { params: { reason } })
}
