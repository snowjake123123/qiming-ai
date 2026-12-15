import http from './index'

// 投屏链接管理独立 api 文件：仅校长 / 平台管理员可读写，复用主实例的登录态与错误处理。
// 大屏公开只读请求仍走 api/tv.js 的独立实例，避免 401 时被统一拦截器清登录态并跳登录。
export const tvShareApi = {
  getLink: () => http.get('/tv/share-link'),
  resetLink: () => http.post('/tv/share-link/reset')
}
