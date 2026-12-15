import http from './index'

// 采购单 → 入库 → 库存：入库后库存数量与流水由后端写 inv_item / inv_record
const base = '/purchase'

export const purchaseApi = {
  list: (params) => http.get(base, { params }),
  detail: (id) => http.get(`${base}/${id}`),
  create: (payload) => http.post(base, payload),
  update: (id, payload) => http.put(`${base}/${id}`, payload),
  submit: (id) => http.post(`${base}/${id}/submit`),
  receive: (id) => http.post(`${base}/${id}/receive`),
  cancel: (id) => http.post(`${base}/${id}/cancel`),
  pay: (id) => http.post(`${base}/${id}/pay`),
  voidOrder: (id) => http.post(`${base}/${id}/void`),
  suppliers: () => http.get(`${base}/suppliers`),
  saveSupplier: (payload) => http.post(`${base}/suppliers`, payload)
}

export default purchaseApi
