import axios from 'axios'
import authHttp from './index'

// 投屏请求使用独立实例：无效投屏码只在大屏内提示，
// 不走主实例的 401 清登录态 / 跳登录。普通登录大屏仍使用原主实例，保留原有登录失效处理。
const base = import.meta.env.BASE_URL
const shareHttp = axios.create({ baseURL: `${base}api`, timeout: 30000 })

shareHttp.interceptors.response.use(
  (response) => {
    const body = response.data
    if (body && typeof body.code === 'number' && body.code !== 0) {
      return Promise.reject(new Error(body.message || '请求失败'))
    }
    return body?.data
  },
  (error) => {
    const message = error.response?.data?.message
    if (message) return Promise.reject(new Error(message))
    if (error.code === 'ECONNABORTED' || String(error.message || '').toLowerCase().includes('timeout')) {
      return Promise.reject(new Error('请求超时，请稍后重试'))
    }
    return Promise.reject(new Error(error.response ? (error.message || '请求失败') : '网络异常，请检查网络后重试'))
  }
)

export const tvApi = {
  // days 缺省 7 天；投屏模式额外带 token，后端只放行该 GET 并强制全机构全部校区。
  // 带 token 时不附加 Authorization / X-Org-Id / X-Campus-Id，完全以 token 所属机构为准。
  overview: (params) => {
    if (params?.token) return shareHttp.get('/tv/overview', { params })
    return authHttp.get('/tv/overview', { params })
  }
}
