import http from './index'

// 考勤异常手动补跑：只扫当前机构，date 缺省为今天，重复扫描不会产生重复待办
export const scanAttendanceException = (date) => http.post('/attendance/exception-scan', null, {
  params: date ? { date } : {}
})
