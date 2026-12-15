import http from './index'

// P1-15 1对1 排课与教师调度：课次维护 + 老师当天可用时段。
// 沿用 api/index.js 的 axios 实例，自动带上登录 token 与机构 / 校区请求头
export const oneOnOneApi = {
  // 课次列表：date 或 from/to，另可传 teacherId / studentId / campusId
  lessons: (params) => http.get('/one-on-one/lessons', { params }),
  create: (payload) => http.post('/one-on-one/lessons', payload),
  update: (id, payload) => http.put(`/one-on-one/lessons/${id}`, payload),
  cancel: (id) => http.delete(`/one-on-one/lessons/${id}`),
  finish: (id, force = false) => http.put(`/one-on-one/lessons/${id}/finish`, null, { params: { force } }),
  // 老师当天占用时段、可排空档与可调度教室
  availability: (params) => http.get('/one-on-one/availability', { params })
}

export default oneOnOneApi
