import { defineStore } from 'pinia'
import { api } from '../api'

export const useAuthStore = defineStore('auth', {
  state: () => ({
    token: localStorage.getItem('qm_token') || '',
    user: JSON.parse(localStorage.getItem('qm_user') || 'null')
  }),
  getters: {
    loggedIn: (state) => Boolean(state.token),
    isBoss: (state) => state.user?.role === 'BOSS',
    displayName: (state) => state.user?.name || '未登录',
    // 操作级权限：后端 /auth/me 返回当前角色可执行的动作，前端只用于按钮显隐
    actions: (state) => state.user?.actions || [],
    hasAction: (state) => (code) => (state.user?.actions || []).includes(code)
  },
  actions: {
    applySession(data) {
      this.token = data.token
      this.user = data.user
      localStorage.setItem('qm_token', data.token)
      localStorage.setItem('qm_user', JSON.stringify(data.user))
      return data.user
    },
    async login(username, password) {
      const data = await api.login({ username, password })
      return this.applySession(data)
    },
    async exchangeTicket(ticket) {
      const data = await api.oauthExchange(ticket)
      return this.applySession(data)
    },
    updateToken(token) {
      if (!token) return
      this.token = token
      localStorage.setItem('qm_token', token)
    },
    async refresh() {
      if (!this.token) return null
      this.user = await api.me()
      localStorage.setItem('qm_user', JSON.stringify(this.user))
      return this.user
    },
    logout() {
      this.token = ''
      this.user = null
      localStorage.removeItem('qm_token')
      localStorage.removeItem('qm_user')
      localStorage.removeItem('qm_active_org')
      localStorage.removeItem('qm_active_org_name')
    }
  }
})
