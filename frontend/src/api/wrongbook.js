import http from './index'

// 错题本：复用统一 API 层，登录态、租户头、错误码与超时处理保持一致

export const wrongbookApi = {
  // 老师 / 校长：错题列表（studentId、sourceType、mastered、分页）
  list: (params) => http.get('/wrongbook', { params: params || {} }),
  // 老师 / 校长：总错题数、待复习数与按知识点分组
  summary: (studentId) => http.get('/wrongbook/summary', { params: { studentId } }),
  // 老师 / 校长：标记已掌握 / 未掌握
  setMastered: (id, mastered) => http.put(`/wrongbook/${id}/mastered`, { mastered }),

  // 家长端：只能看自己孩子
  parentList: () => http.get('/parent/wrongbook'),
  parentSetMastered: (id, mastered) => http.put(`/parent/wrongbook/${id}/mastered`, { mastered })
}
