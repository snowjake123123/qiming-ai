import axios from 'axios'

const base = import.meta.env.BASE_URL
const http = axios.create({ baseURL: `${base}api`, timeout: 90000 })

const orgHeader = () => {
  const selected = localStorage.getItem('qm_active_org')
  return selected ? { 'X-Org-Id': selected } : {}
}

// 多校区：校长选中的校区随请求发送，后端按校区过滤业务数据
const campusHeader = () => {
  const selected = localStorage.getItem('qm_campus_id')
  return selected ? { 'X-Campus-Id': selected } : {}
}

http.interceptors.request.use((config) => {
  const token = localStorage.getItem('qm_token')
  if (token) config.headers.Authorization = `Bearer ${token}`
  Object.entries({ ...orgHeader(), ...campusHeader() }).forEach(([key, value]) => {
    config.headers[key] = value
  })
  return config
})

const loginPath = `${base}login`
const isLoginPage = () => location.pathname === loginPath || location.pathname.startsWith(`${loginPath}/`)

// 登录失效统一处理：清凭证 + 带 redirect 回登录页，并暂存一次性提示
let redirecting = false
const handleUnauthorized = () => {
  localStorage.removeItem('qm_token')
  localStorage.removeItem('qm_user')
  // 登录页上的 401 是账号密码错误，由页面自己提示，不再重复跳转
  if (isLoginPage()) return
  if (redirecting) return
  redirecting = true
  localStorage.setItem('qm_login_notice', '登录已失效，请重新登录')
  const current = `${location.pathname}${location.search}`
  location.href = `${loginPath}?redirect=${encodeURIComponent(current)}`
}

http.interceptors.response.use(
  (response) => {
    if (response.config?.responseType === 'blob') return response.data
    const body = response.data
    if (body && typeof body.code === 'number' && body.code !== 0) {
      if (body.code === 401) handleUnauthorized()
      return Promise.reject(new Error(body.message || '请求失败'))
    }
    return body?.data
  },
  (error) => {
    if (error.response?.status === 401) handleUnauthorized()
    // 服务端给了明确文案时优先展示，保留后端业务校验原因
    const serverMessage = error.response?.data?.message
    if (serverMessage) return Promise.reject(new Error(serverMessage))
    // 超时：axios 主动中断（ECONNABORTED）或底层报 timeout
    if (error.code === 'ECONNABORTED' || String(error.message || '').toLowerCase().includes('timeout')) {
      return Promise.reject(new Error('请求超时，请稍后重试'))
    }
    // 无 response：网络中断、DNS 解析失败、跨域被拦截等，统一中文提示
    if (!error.response) {
      return Promise.reject(new Error('网络异常，请检查网络后重试'))
    }
    return Promise.reject(new Error(error.message || '网络异常，请检查网络后重试'))
  }
)

// 通用 CSV 下载：文件流不能被 axios 的 JSON 解包处理，改走原生 fetch
export const downloadCsv = async (path, fileName, params = {}) => {
  const headers = {}
  const token = localStorage.getItem('qm_token') || ''
  if (token) headers.Authorization = `Bearer ${token}`
  Object.entries({ ...orgHeader(), ...campusHeader() }).forEach(([key, value]) => {
    headers[key] = value
  })
  const query = new URLSearchParams(params).toString()
  const res = await fetch(`${base}api${path}${query ? `?${query}` : ''}`, { headers })
  if (!res.ok) {
    let message = '导出失败，请稍后重试'
    try {
      const body = await res.json()
      message = body.message || message
    } catch (e) {
      // 非 JSON 响应时保留默认文案
    }
    throw new Error(message)
  }
  const url = URL.createObjectURL(await res.blob())
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
}

export const api = {
  login: (payload) => http.post('/auth/login', payload),
  me: () => http.get('/auth/me'),
  loginConfig: (orgCode) => http.get('/auth/login-config', { params: { orgCode: orgCode || undefined } }),
  oauthExchange: (ticket) => http.post('/auth/oauth/exchange', { ticket }),
  oauthBindings: () => http.get('/auth/oauth/bindings'),
  oauthBindWecomStart: (payload = {}) => http.post('/auth/oauth/bind/wecom/start', payload),
  oauthBindWechatStart: (payload = {}) => http.post('/auth/oauth/bind/wechat/start', payload),
  oauthUnbind: (provider) => http.post('/auth/oauth/unbind', { provider }),
  oauthWechatInviteInfo: (token) => http.get(`/auth/oauth/wechat/invite/${token}`),
  oauthWechatSignedBindInfo: (token) => http.get(`/auth/oauth/wechat/signed-bind/${token}`),
  settingsLoginConfig: () => http.get('/settings/login-config'),
  saveSettingsLoginConfig: (payload) => http.put('/settings/login-config', payload),
  loginLogs: (params) => http.get('/settings/login-logs', { params }),
  staffOAuthBindings: (params) => http.get('/settings/oauth-bindings', { params }),
  adminUnbindOAuth: (userId, provider) => http.post(`/settings/oauth-bindings/${userId}/unbind`, { provider }),
  classes: () => http.get('/classes'),

  dashboard: () => http.get('/dashboard/overview'),
  mobileBadges: () => http.get('/mobile/badges'),
  mobileHome: () => http.get('/dashboard/mobile-home'),
  mobileBrief: () => http.get('/dashboard/mobile/brief'),

  leads: (params) => http.get('/leads', { params }),
  lead: (id) => http.get(`/leads/${id}`),
  leadStats: () => http.get('/leads/stats'),
  claimLead: (id) => http.post(`/leads/${id}/claim`),
  assignLead: (id, ownerId) => http.post(`/leads/${id}/assign`, { ownerId }),
  releaseLead: (id, reason) => http.post(`/leads/${id}/release`, { reason }),
  saveLeadProfile: (id, payload) => http.put(`/leads/${id}/profile`, payload),
  generateLeadProfile: (id) => http.post(`/leads/${id}/profile/ai`),
  refreshLeadIntent: (id) => http.post(`/leads/${id}/intent`),
  leadIntentCurve: (id) => http.get(`/leads/${id}/intent-curve`),
  settings: () => http.get('/settings'),
  saveSettings: (payload) => http.put('/settings', payload),
  // 沉睡客户：识别、唤醒与忽略
  dormantLeads: (params) => http.get('/dormant/leads', { params }),
  dormantStats: () => http.get('/dormant/stats'),
  dormantPreview: () => http.get('/dormant/preview'),
  dormantScan: () => http.post('/dormant/scan'),
  dormantWake: (id, payload) => http.post(`/dormant/${id}/wake`, payload),
  dormantDismiss: (id) => http.post(`/dormant/${id}/dismiss`),
  // 沉睡客户主动触达（分层策略 + AI 文案 + 企微群发/短信 + H5 留资）
  outreachConfig: () => http.get('/outreach/config'),
  saveOutreachConfig: (payload) => http.put('/outreach/config', payload),
  outreachContacts: (params) => http.get('/outreach/contacts', { params }),
  updateOutreachContact: (id, payload) => http.put(`/outreach/contacts/${id}`, payload),
  outreachWecomFriends: (params) => http.get('/outreach/wecom-friends', { params }),
  bindOutreachWecomFriend: (leadId, contactId, force) => http.post(`/outreach/contacts/${leadId}/wecom-bind`, { contactId, force: !!force }),
  unbindOutreachWecomFriend: (leadId, contactId) => http.delete(`/outreach/contacts/${leadId}/wecom-bind/${contactId}`),
  outreachPreview: (payload) => http.post('/outreach/campaigns/preview', payload || {}),
  outreachCreate: (payload) => http.post('/outreach/campaigns', payload || {}),
  outreachCampaigns: () => http.get('/outreach/campaigns'),
  outreachCampaignDetail: (id) => http.get(`/outreach/campaigns/${id}`),
  outreachSyncCampaign: (id) => http.post(`/outreach/campaigns/${id}/sync`),
  outreachMarkReply: (id, payload) => http.post(`/outreach/attempts/${id}/reply`, payload || {}),
  outreachStats: () => http.get('/outreach/stats'),
  publicOutreach: (code) => http.get(`/public/outreach/${code}`),
  publicOutreachSubmit: (code, payload) => http.post(`/public/outreach/${code}/submit`, payload),
  publicOutreachOptOut: (code) => http.post(`/public/outreach/${code}/opt-out`),
  asrStatus: () => http.get('/asr/status'),
  leadSources: () => http.get('/lead-sources'),
  createLeadSource: (payload) => http.post('/lead-sources', payload),
  updateLeadSource: (id, payload) => http.put(`/lead-sources/${id}`, payload),
  deleteLeadSource: (id) => http.delete(`/lead-sources/${id}`),
  rotateLeadSource: (id) => http.post(`/lead-sources/${id}/rotate`),
  leadSourceLogs: (id, limit) => http.get(`/lead-sources/${id}/logs`, { params: { limit } }),
  leadSourceRaws: (id, limit) => http.get(`/lead-sources/${id}/raws`, { params: { limit } }),
  replayLeadSourceRaw: (rawId) => http.post(`/lead-sources/raws/${rawId}/replay`),
  createLead: (payload) => http.post('/leads', payload),
  updateLead: (id, payload) => http.put(`/leads/${id}`, payload),
  addCall: (id, payload) => http.post(`/leads/${id}/calls`, payload),
  salesOpening: (payload) => http.post('/ai/sales-opening', payload),
  noteStructure: (text) => http.post('/ai/note-structure', { text }),

  students: (params) => http.get('/students', { params }),
  student: (id) => http.get(`/students/${id}`),
  studentWechatBind: (id) => http.get(`/students/${id}/wechat-bind`),
  studentWechatInvite: (id) => http.post(`/students/${id}/wechat-bind/invite`),
  studentWechatRevoke: (id) => http.delete(`/students/${id}/wechat-bind/invite`),
  studentWechatUnbind: (id) => http.delete(`/students/${id}/wechat-bind`),
  growth: (id) => http.get(`/students/${id}/growth`),
  createStudent: (payload) => http.post('/students', payload),
  updateStudent: (id, payload) => http.put(`/students/${id}`, payload),
  // 只写班级的分班动作：待办中心与学员档案共用，成功后后端自动收掉「待分班」待办
  assignStudentClass: (id, classId) => http.put(`/students/${id}/class`, { classId }),
  removeStudentClass: (id) => http.delete(`/students/${id}/class`),
  members: () => http.get('/members'),
  courses: (params) => http.get('/courses', { params }),
  createCourse: (payload) => http.post('/courses', payload),
  updateCourse: (id, payload) => http.put(`/courses/${id}`, payload),
  deleteCourse: (id) => http.delete(`/courses/${id}`),
  importCourses: (rows) => http.post('/import/courses', { rows }),
  materials: (courseId) => http.get(`/courses/${courseId}/materials`),
  createMaterial: (courseId, payload) => http.post(`/courses/${courseId}/materials`, payload),
  updateMaterial: (courseId, id, payload) => http.put(`/courses/${courseId}/materials/${id}`, payload),
  deleteMaterial: (courseId, id) => http.delete(`/courses/${courseId}/materials/${id}`),
  contentPacks: (params) => http.get('/content-packs', { params }),
  contentPack: (id) => http.get(`/content-packs/${id}`),
  aiContentPack: (payload) => http.post('/ai/content-pack', payload),
  saveContentPack: (payload) => http.post('/content-packs', payload),
  updateContentPack: (id, payload) => http.put(`/content-packs/${id}`, payload),
  deleteContentPack: (id) => http.delete(`/content-packs/${id}`),
  quizzes: (params) => http.get('/quizzes', { params }),
  quiz: (id) => http.get(`/quizzes/${id}`),
  aiQuiz: (payload) => http.post('/ai/quiz', payload),
  saveQuiz: (payload) => http.post('/quizzes', payload),
  updateQuiz: (id, payload) => http.put(`/quizzes/${id}`, payload),
  deleteQuiz: (id) => http.delete(`/quizzes/${id}`),
  createClass: (payload) => http.post('/classes', payload),
  updateClass: (id, payload) => http.put(`/classes/${id}`, payload),
  deleteClass: (id) => http.delete(`/classes/${id}`),
  createLesson: (payload) => http.post('/lessons', payload),
  updateLesson: (id, payload) => http.put(`/lessons/${id}`, payload),
  deleteLesson: (id) => http.delete(`/lessons/${id}`),
  convertLead: (id, payload) => http.post(`/leads/${id}/convert`, payload),
  refreshRenewals: () => http.post('/renewals/refresh'),
  ensureParentAccount: (id) => http.post(`/students/${id}/parent-account`),
  backfillParentAccounts: () => http.post('/students/parent-accounts/backfill'),
  importStudents: (rows) => http.post('/import/students', { rows }),
  importClasses: (rows) => http.post('/import/classes', { rows }),
  importClassSchedules: (rows) => http.post('/import/class-schedules', { rows }),
  importUsers: (rows) => http.post('/import/users', { rows }),

  parentChild: () => http.get('/parent/child'),
  parentChildren: () => http.get('/parent/children'),
  switchParentChild: (studentId) => http.put('/parent/active-child', { studentId }),
  parentCheckins: () => http.get('/parent/checkins'),
  parentRecordCheckin: (payload) => http.post('/parent/checkins', payload),
  parentFeedbacks: () => http.get('/parent/feedbacks'),
  parentGrowth: () => http.get('/parent/growth'),
  parentContents: () => http.get('/parent/contents'),
  parentContent: (id) => http.get(`/parent/contents/${id}`),
  parentQuizzes: () => http.get('/parent/quizzes'),
  parentQuiz: (id) => http.get(`/parent/quizzes/${id}`),
  parentGenerateQuiz: (type) => http.post('/parent/quizzes/generate', { type }),
  parentSubmitQuiz: (id, answers, scores) => http.post(`/parent/quizzes/${id}/submit`, { answers, scores }),
  parentVoiceScore: (id, index, transcript) => http.post(`/parent/quizzes/${id}/voice-score`, { index, transcript }),
  parentVoiceScoreAudio: (id, index, file) => {
    const form = new FormData()
    form.append('file', file)
    form.append('index', index)
    return http.post(`/parent/quizzes/${id}/voice-score-audio`, form)
  },
  contentMetrics: (id, payload) => http.put(`/marketing/contents/${id}/metrics`, payload),
  changePassword: (payload) => http.post('/auth/password', payload),
  aiLogs: (limit) => http.get('/ai/logs', { params: { limit } }),
  publicCheckin: (token) => http.get(`/public/checkin/${token}`),
  publicFeedback: (token) => http.get(`/public/feedback/${token}`),
  shareUrl: (type, token) => `${base}share/${type}/${token}`,
  publicAudioUrl: (token) => `${base}api/public/checkin/${token}/audio`,

  checkins: (params) => http.get('/checkins', { params }),
  recordCheckin: (payload) => http.post('/checkins/record', payload),
  scoreCheckin: (id, score) => http.put(`/checkins/${id}/score`, { score }),
  aiCheckinComment: (checkinId) => http.post('/ai/checkin-comment', { checkinId }),
  confirmCheckin: (id, payload) => http.put(`/checkins/${id}/comment`, payload),

  uploadFile: (file) => {
    const form = new FormData()
    form.append('file', file, file.name || 'audio.webm')
    return http.post('/files/upload', form)
  },
  fileUrl: (url) => {
    if (!url) return ''
    if (/^https?:/i.test(url)) return url
    const token = localStorage.getItem('qm_token') || ''
    const path = url.replace(/^\/api/, '')
    return `${base}api${path}${path.includes('?') ? '&' : '?'}token=${encodeURIComponent(token)}`
  },
  // 朗读音频地址：后端合成 mp3（女生发音），手机浏览器用 audio 标签直接播放
  ttsUrl: (text, lang) => {
    const value = String(text || '').replace(/\s+/g, ' ').trim().slice(0, 240)
    if (!value) return ''
    const token = localStorage.getItem('qm_token') || ''
    return `${base}api/tts/audio?text=${encodeURIComponent(value)}`
      + `&lang=${encodeURIComponent(lang || '')}&token=${encodeURIComponent(token)}`
  },

  feedbacks: (params) => http.get('/feedbacks', { params }),
  feedbackDraft: (payload) => http.post('/ai/feedback-draft', payload),
  saveFeedback: (payload) => http.post('/feedbacks', payload),
  updateFeedback: (id, payload) => http.put(`/feedbacks/${id}`, payload),
  recallFeedback: (id) => http.post(`/feedbacks/${id}/recall`),
  parentReply: (payload) => http.post('/ai/parent-reply', payload),

  lessons: (params) => http.get('/lessons', { params }),
  lesson: (id) => http.get(`/lessons/${id}`),
  saveAttendance: (id, items) => http.post(`/lessons/${id}/attendance`, { items }),
  // 到校 / 签退：逐条记录时间并通知家长
  attendanceCheck: (id, payload) => http.post(`/lessons/${id}/attendance/check`, payload),
  finishLesson: (id, force) => http.put(`/lessons/${id}/finish`, null, { params: force ? { force: true } : {} }),

  lessonPlans: (params) => http.get('/lesson-plans', { params }),
  aiLessonPlan: (payload) => http.post('/ai/lesson-plan', payload),
  saveLessonPlan: (payload) => http.post('/lesson-plans', payload),
  updateLessonPlan: (id, payload) => http.put(`/lesson-plans/${id}`, payload),

  potentialAssessments: (params) => http.get('/potential-assessments', { params }),
  potentialAssessment: (id) => http.get(`/potential-assessments/${id}`),
  createPotentialAssessment: (payload) => http.post('/potential-assessments', payload),
  aiAssessmentReview: (payload) => http.post('/ai/assessment-review', payload),

  contents: (params) => http.get('/marketing/contents', { params }),
  aiMarketingScript: (payload) => http.post('/ai/marketing-script', payload),
  saveContent: (payload) => http.post('/marketing/contents', payload),
  updateContentStatus: (id, status, publishUrl) => http.put(`/marketing/contents/${id}/status`, { status, publishUrl }),
  cloneVideoTemplates: () => http.get('/marketing/clone-videos/templates'),
  cloneVideoOptions: () => http.get('/marketing/clone-videos/options'),
  cloneVideoEstimate: (payload) => http.post('/marketing/clone-videos/estimate', payload || {}),
  cloneVideoPhotoCheck: (payload) => http.post('/marketing/clone-videos/photo-check', payload || {}),
  cloneVideos: () => http.get('/marketing/clone-videos'),
  cloneVideo: (id) => http.get(`/marketing/clone-videos/${id}`),
  createCloneVideo: (payload) => http.post('/marketing/clone-videos', payload),
  deleteCloneVideo: (id) => http.delete(`/marketing/clone-videos/${id}`),

  renewals: (params) => http.get('/renewals', { params }),
  updateRenewal: (id, payload) => http.put(`/renewals/${id}`, payload),
  ignoreRenewal: (id, reason) => http.post(`/renewals/${id}/ignore`, { reason }),
  renewRenewal: (id, payload) => http.post(`/renewals/${id}/renew`, payload),
  aiRenewalPlan: (renewalId) => http.post('/ai/renewal-plan', { renewalId }),

  quota: () => http.get('/ai/quota'),
  aiAsk: (question) => http.post('/ai/ask', { question }),
  aiLeadInsight: (leadId) => http.post('/ai/lead-insight', { leadId }),
  aiBatchCheckinComment: (checkinIds) => http.post('/ai/checkin-comment/batch', { checkinIds }),
  aiStudentReport: (studentId) => http.post('/ai/student-report', { studentId }),
  aiRiskAlerts: () => http.get('/ai/risk-alerts'),
  aiAnnouncement: (payload) => http.post('/ai/announcement', payload),
  aiMinutes: (payload) => http.post('/ai/minutes', payload),

  knowledge: (params) => http.get('/knowledge', { params }),
  saveKnowledge: (payload) => http.post('/knowledge', payload),
  toggleKnowledge: (id) => http.post(`/knowledge/${id}/toggle`),
  deleteKnowledge: (id) => http.delete(`/knowledge/${id}`),

  orgs: () => http.get('/orgs'),
  createOrg: (payload) => http.post('/orgs', payload),
  updateOrg: (id, payload) => http.put(`/orgs/${id}`, payload),
  orgUsers: (id) => http.get(`/orgs/${id}/users`),
  createOrgUser: (id, payload) => http.post(`/orgs/${id}/users`, payload),
  updateOrgUser: (orgId, userId, payload) => http.put(`/orgs/${orgId}/users/${userId}`, payload),
  deleteOrgUser: (orgId, userId) => http.delete(`/orgs/${orgId}/users/${userId}`),
  switchableOrgs: () => http.get('/orgs/switchable'),
  // 代企业登录：必须带事由，后端写审计并通知该企业校长
  switchOrgAccess: (id, payload) => http.post(`/orgs/${id}/switch-access`, payload),
  orgAccessLogs: (limit) => http.get('/orgs/access-logs', { params: { limit } }),
  orgAi: (orgId) => http.get(`/orgs/${orgId}/ai`),
  saveOrgAi: (orgId, payload) => http.put(`/orgs/${orgId}/ai`, payload),
  resetOrgAiQuota: (orgId) => http.post(`/orgs/${orgId}/ai/quota/reset`),
  testOrgAi: (orgId) => http.post(`/orgs/${orgId}/ai/test`),

  // ---------- 教务经营闭环：课时 / 收费 / 请假 / 教师课表 / 报表 ----------
  lessonHours: (studentId) => http.get(`/lesson-hours/${studentId}`),
  adjustLessonHours: (payload) => http.post('/lesson-hours/adjust', payload),
  orders: (params) => http.get('/orders', { params }),
  createOrder: (payload) => http.post('/orders', payload),
  payOrder: (id, payload) => http.put(`/orders/${id}/pay`, payload),
  refundOrder: (id, payload) => http.post(`/orders/${id}/refund`, payload),
  refundQuote: (id) => http.get(`/orders/${id}/refund-quote`),
  refunds: (params) => http.get('/refunds', { params }),
  refundDetail: (id) => http.get(`/refunds/${id}`),
  reviewRefund: (id, payload) => http.put(`/refunds/${id}/review`, payload),
  backfillRefund: (id, payload) => http.put(`/refunds/${id}/backfill`, payload),
  updateOrder: (id, payload) => http.put(`/orders/${id}`, payload),
  applyGift: (id, payload) => http.post(`/orders/${id}/gift-apply`, payload),
  reviewGift: (id, payload) => http.post(`/orders/${id}/gift-review`, payload),
  // 赠课撤销：发起 / 审批 / 按订单查记录，撤销与退费链路完全独立
  // reason 同时放 body（业务留痕）与 query（动作权限的需原因校验）
  applyGiftRevoke: (orderId, payload) => http.post(`/orders/${orderId}/gift-revoke-apply`, payload,
    { params: { reason: payload?.reason || '' } }),
  giftRevokesOfOrder: (orderId) => http.get(`/orders/${orderId}/gift-revokes`),
  reviewGiftRevoke: (id, payload) => http.post(`/gift-revokes/${id}/review`, payload),
  giftRevokeList: (params) => http.get('/gift-revokes', { params }),
  giftCost: (params) => http.get('/reports/gift-cost', { params }),
  // 月结：列表 / 预检 / 锁定 / 解锁 / 日志（锁定解锁仅校长与平台管理员）
  monthCloseList: (params) => http.get('/month-close', { params }),
  monthClosePrecheck: (month) => http.get(`/month-close/${month}/precheck`),
  lockMonth: (month, payload) => http.post(`/month-close/${month}/lock`, payload),
  unlockMonth: (month, payload) => http.post(`/month-close/${month}/unlock`, payload,
    { params: { reason: payload?.reason || '' } }),
  monthCloseLogs: (month) => http.get(`/month-close/${month}/logs`),
  waiveOrder: (id, payload) => http.post(`/orders/${id}/waive`, payload),
  cancelOrder: (id, reason) => http.post(`/orders/${id}/cancel`, null, { params: { reason } }),
  leaves: (params) => http.get('/leaves', { params }),
  applyLeave: (payload) => http.post('/leaves', payload),
  reviewLeave: (id, payload) => http.put(`/leaves/${id}`, payload),
  // 请假未绑定课次时：拉取该学员当天/近期课次、补选来源课次
  leaveLessonOptions: (id) => http.get(`/leaves/${id}/lesson-options`),
  bindLeaveLesson: (id, lessonId) => http.put(`/leaves/${id}/lesson`, { lessonId }),
  makeups: (params) => http.get('/makeups', { params }),
  makeupLessonOptions: (studentId) => http.get('/makeups/lesson-options', { params: { studentId } }),
  createMakeup: (payload) => http.post('/makeups', payload),
  scheduleMakeup: (id, payload) => http.put(`/makeups/${id}/schedule`, payload),
  doneMakeup: (id) => http.post(`/makeups/${id}/done`),
  cancelMakeup: (id) => http.post(`/makeups/${id}/cancel`),
  studentChanges: (params) => http.get('/student-changes', { params }),
  applyStudentChange: (payload) => http.post('/student-changes', payload),
  reviewStudentChange: (id, payload) => http.put(`/student-changes/${id}/review`, payload),
  teacherSchedule: (params) => http.get('/teacher/schedule', { params }),
  academicReport: (params) => http.get('/reports/academic', { params }),
  parentSchedule: () => http.get('/parent/schedule'),
  parentLeaves: () => http.get('/parent/leaves'),
  parentApplyLeave: (payload) => http.post('/parent/leaves', payload),
  parentNotices: () => http.get('/parent/notices'),
  clickParentNotice: (id) => http.post(`/parent/notices/${id}/click`),
  parentMessages: (params) => http.get('/parent/messages', { params }),
  parentMessageRead: (id) => http.put(`/parent/messages/${id}/read`),
  parentMessageReadAll: () => http.put('/parent/messages/read-all'),
  todos: (params) => http.get('/todos', { params }),
  createTodo: (payload) => http.post('/todos', payload),
  todoDone: (id) => http.put(`/todos/${id}/done`),
  // 待办 / 消息计数的唯一出口：侧栏 badge、工作台卡、待办 Tab、消息未读都读它
  workbenchSummary: () => http.get('/workbench/summary'),
  workbenchRules: () => http.get('/workbench/rules'),
  parentAlbums: () => http.get('/parent/albums'),
  parentOrders: () => http.get('/parent/orders'),
  cancelParentOrder: (id) => http.post(`/parent/orders/${id}/cancel`),
  applyParentRefund: (id, payload) => http.post(`/parent/orders/${id}/refund`, payload),

  // ---------- 微信支付 APIv3 / 退款 / 日结对账（校区级多商户） ----------
  payConfig: (params) => http.get('/pay/config', { params }),
  savePayConfig: (payload) => http.put('/pay/config', payload),
  paySelfCheckConfig: (campusId) => http.post('/pay/config/self-check', null, { params: { campusId } }),
  payCopyHqConfig: (campusId) => http.post('/pay/config/copy-hq', { campusId }),
  // 支付宝校区级配置（新版校区级支付体系）：私钥只写不读，返回掩码与 has 标记
  payAlipayConfig: (params) => http.get('/pay/alipay-config', { params }),
  savePayAlipayConfig: (payload) => http.put('/pay/alipay-config', payload),
  payAlipaySelfCheck: (campusId) => http.post('/pay/alipay-config/self-check', null, { params: { campusId } }),
  payAlipayCopyHq: (campusId) => http.post('/pay/alipay-config/copy-hq', { campusId }),
  payChannels: (params) => http.get('/pay/channels', { params }),
  prepay: (payload) => http.post('/pay/prepay', payload),
  payStatus: (outTradeNo) => http.get(`/pay/orders/${outTradeNo}`),
  closePayOrder: (outTradeNo) => http.post(`/pay/orders/${outTradeNo}/close`),
  payOrdersOfOrder: (orderId) => http.get('/pay/orders', { params: { orderId } }),
  executeRefund: (refundId) => http.post(`/refunds/${refundId}/execute`),
  // 本地 mock：标记微信侧已付款 / 模拟回调 / 补偿 / 注入账单行，仅 mock 开关打开时可用
  mockPay: (payload) => http.post('/pay/mock/pay', payload),
  mockPayNotify: (payload) => http.post('/pay/mock/notify', payload),
  mockRefundNotify: (payload) => http.post('/pay/mock/refund-notify', payload),
  mockCompensate: () => http.post('/pay/mock/compensate'),

  refundPolicy: () => http.get('/settings/refund-policy'),
  saveRefundPolicy: (payload) => http.put('/settings/refund-policy', payload),

  msgConfig: () => http.get('/msg/config'),
  saveMsgConfig: (payload) => http.put('/msg/config', payload),
  msgTemplates: () => http.get('/msg/templates'),
  updateMsgTemplate: (id, payload) => http.put(`/msg/templates/${id}`, payload),
  msgLogs: (params) => http.get('/msg/logs', { params }),
  resendMsg: (id) => http.post(`/msg/logs/${id}/resend`),
  msgAlerts: () => http.get('/msg/alerts'),
  msgInbox: (params) => http.get('/msg/inbox', { params }),
  readMsg: (id) => http.put(`/msg/inbox/${id}/read`),
  msgInboxSetting: (params) => http.get('/msg/inbox/setting', { params }),
  saveMsgInboxSetting: (payload) => http.put('/msg/inbox/setting', payload),
  mockBill: (payload) => http.post('/pay/mock/reconcile/bill', payload),
  // 支付对账：批次 / 差异 / 补单 / 冲正 / 忽略 / 重跑 / 关批 / 导出
  payReconcileBatches: (params) => http.get('/pay/reconcile/batches', { params }),
  payReconcileRun: (payload) => http.post('/pay/reconcile/run', payload),
  payReconcileDiffs: (params) => http.get('/pay/reconcile/diffs', { params }),
  payReconcileSupplement: (id, payload) => http.post(`/pay/reconcile/diffs/${id}/supplement`, payload),
  payReconcileReverse: (id, payload) => http.post(`/pay/reconcile/diffs/${id}/reverse`, payload),
  payReconcileIgnore: (id, payload) => http.post(`/pay/reconcile/diffs/${id}/ignore`, payload),
  payReconcileResolve: (id, payload) => http.post(`/pay/reconcile/diffs/${id}/resolve`, payload),
  payReconcileConfirmRefund: (id, payload) => http.post(`/pay/reconcile/diffs/${id}/confirm-refund`, payload),
  payReconcileRerun: (id) => http.post(`/pay/reconcile/${id}/rerun`),
  payReconcileClose: (id) => http.post(`/pay/reconcile/${id}/close`),
  payReconcileExport: (batchId, campusId) => http.get('/pay/reconcile/diffs/export',
    { params: { ...(batchId ? { batchId } : {}), ...(campusId != null ? { campusId } : {}) }, responseType: 'blob' }),
  payReconcileSummary: (params) => http.get('/pay/reconcile/summary', { params }),

  // ---------- 作业拍照提交与批改 ----------
  parentHomeworks: () => http.get('/parent/homeworks'),
  parentHomework: (id) => http.get(`/parent/homeworks/${id}`),
  submitParentHomework: (payload) => http.post('/parent/homeworks', payload),
  homeworks: (params) => http.get('/homeworks', { params }),
  homework: (id) => http.get(`/homeworks/${id}`),
  reviewHomework: (id, payload) => http.put(`/homeworks/${id}/review`, payload),
  aiHomeworkReview: (id) => http.post(`/homeworks/${id}/ai-review`),

  // ---------- 多学科与 P2 教务 ----------
  subjects: () => http.get('/subjects'),
  subjectProfile: () => http.get('/subject-profile'),
  classrooms: () => http.get('/classrooms'),
  createClassroom: (payload) => http.post('/classrooms', payload),
  updateClassroom: (id, payload) => http.put(`/classrooms/${id}`, payload),
  deleteClassroom: (id) => http.delete(`/classrooms/${id}`),
  notices: (params) => http.get('/notices', { params }),
  noticeDetail: (id) => http.get(`/notices/${id}`),
  noticeChannels: () => http.get('/notices/channels'),
  generateNotices: (days) => http.post('/notices/generate', null, { params: { days } }),
  markNoticeSent: (id) => http.put(`/notices/${id}/sent`),
  sendNotices: (ids) => http.post('/notices/send', { ids: ids || null }),
  hourPackages: (params) => http.get('/hour-packages', { params }),
  createHourPackage: (payload) => http.post('/hour-packages', payload),
  expireHourPackage: (id) => http.put(`/hour-packages/${id}/expire`),
  trials: (params) => http.get('/trials', { params }),
  trialConflictCheck: (params) => http.get('/trials/conflict-check', { params }),
  trial: (id) => http.get(`/trials/${id}`),
  createTrial: (payload) => http.post('/trials', payload),
  updateTrial: (id, payload) => http.put(`/trials/${id}`, payload),
  convertTrial: (id, payload) => http.post(`/trials/${id}/convert`,
    payload && typeof payload === 'object' ? payload : (payload ? { classId: payload } : {})),
  trialInvites: () => http.get('/trial-invites'),
  createTrialInvite: (payload) => http.post('/trial-invites', payload),
  toggleTrialInvite: (id, enabled) => http.put(`/trial-invites/${id}`, { enabled }),
  publicTrialInvite: (token) => http.get(`/public/trial-invite/${token}`),
  bookTrialInvite: (token, payload) => http.post(`/public/trial-invite/${token}`, payload),

  leadCommunications: (id) => http.get(`/leads/${id}/communications`),
  addLeadCommunication: (id, payload) => http.post(`/leads/${id}/communications`, payload),
  syncLeadCommunications: (id) => http.post(`/leads/${id}/communications/sync`),
  deleteLeadCommunication: (id, commId) => http.delete(`/leads/${id}/communications/${commId}`),
  leadWecomCandidates: (id, keyword) => http.get(`/leads/${id}/wecom-candidates`, { params: { keyword } }),
  bindLeadWecom: (id, externalUserId) => http.post(`/leads/${id}/wecom-bind`, { externalUserId }),
  unbindLeadWecom: (id) => http.delete(`/leads/${id}/wecom-bind`),
  leadReplySuggestion: (id) => http.post(`/leads/${id}/reply-suggestion`),
  sendLeadReply: (id, payload) => http.post(`/leads/${id}/reply-send`, payload),
  studentCommunications: (id) => http.get(`/students/${id}/communications`),
  addStudentCommunication: (id, payload) => http.post(`/students/${id}/communications`, payload),
  syncStudentCommunications: (id) => http.post(`/students/${id}/communications/sync`),
  deleteStudentCommunication: (id, commId) => http.delete(`/students/${id}/communications/${commId}`),

  // 企业微信接入中心（统一主体 / 能力 / 回调 / 巡检 / 变更治理）
  wecomAccessOverview: () => http.get('/wecom/access/overview'),
  saveWecomAccessEntity: (payload) => http.put('/wecom/access/entity', payload || {}),
  saveWecomAccessCapability: (capability, payload) => http.put(`/wecom/access/capabilities/${capability}`, payload || {}),
  preflightWecomAccessCapability: (capability, payload) => http.post(`/wecom/access/capabilities/${capability}/preflight`, payload || {}),
  testWecomAccessCapability: (capability) => http.post(`/wecom/access/capabilities/${capability}/test`),
  toggleWecomAccessCapability: (capability, enabled) => http.post(`/wecom/access/capabilities/${capability}/toggle`, { enabled }),
  syncWecomAccess: (type) => http.post(`/wecom/access/sync/${type}`),
  wecomAccessSyncLogs: () => http.get('/wecom/access/sync-logs'),
  wecomAccessAudits: () => http.get('/wecom/access/audits'),
  saveWecomAccessCallbackUrl: (capability, payload) => http.put(`/wecom/access/callbacks/${capability}/url`, payload || {}),
  generateWecomAccessCallbackKey: (capability) => http.post(`/wecom/access/callbacks/${capability}/generate-key`),
  activateWecomAccessCallbackKey: (capability) => http.post(`/wecom/access/callbacks/${capability}/activate-key`),
  testWecomAccessCallback: (capability) => http.post(`/wecom/access/callbacks/${capability}/test`),
  wecomAccessHealthCheck: () => http.post('/wecom/access/health-check'),
  precheckWecomAccessSubject: (payload) => http.post('/wecom/access/subject/precheck', payload || {}),
  applyWecomAccessSubject: (payload) => http.post('/wecom/access/subject/apply', payload || {}),
  disconnectWecomAccess: (payload) => http.post('/wecom/access/disconnect', payload || {}),
  releaseWecomAccessCorp: (payload) => http.post('/wecom/access/release-corp', payload || {}),
  rollbackWecomAccessSnapshot: (id, payload) => http.post(`/wecom/access/snapshots/${id}/rollback`, payload || {}),
  wecomConfig: () => http.get('/wecom/config'),
  wecomKfAccounts: () => http.get('/wecom/kf-accounts'),
  wecomRemoteKf: () => http.get('/wecom/kf-accounts/remote'),
  addWecomKf: (payload) => http.post('/wecom/kf-accounts', payload),
  updateWecomKf: (payload) => http.put('/wecom/kf-accounts', payload),
  saveWecomKfAi: (payload) => http.put('/wecom/kf-accounts/ai', payload),
  wecomAiSources: () => http.get('/wecom/ai-sources'),
  wecomAiPreview: (payload) => http.post('/wecom/ai-preview', payload),
  wecomRefreshMemory: (externalUserId, payload) => http.post(`/wecom/conversations/${externalUserId}/memory`, payload),
  wecomAiSuggestions: (externalUserId, payload) => http.post(`/wecom/conversations/${externalUserId}/ai-suggestions`, payload),
  deleteWecomKf: (openKfId) => http.delete(`/wecom/kf-accounts/${openKfId}`),
  wecomKfLink: (payload) => http.post('/wecom/kf-accounts/link', payload),
  wecomKfLinkQr: (url) => {
    const token = localStorage.getItem('qm_token') || ''
    return `${base}api/wecom/kf-accounts/link/qrcode?url=${encodeURIComponent(url || '')}`
      + `&token=${encodeURIComponent(token)}`
  },
  wecomServicers: (openKfId) => http.get(`/wecom/kf-accounts/${openKfId}/servicers`),
  addWecomServicer: (openKfId, userIds) => http.post(`/wecom/kf-accounts/${openKfId}/servicers`, { userIds }),
  deleteWecomServicer: (openKfId, userIds) => http.delete(`/wecom/kf-accounts/${openKfId}/servicers`, { data: { userIds } }),
  wecomMembers: () => http.get('/wecom/members'),
  wecomMembersPreview: () => http.get('/wecom/members/preview'),
  syncWecomMembers: (payload) => http.post('/wecom/members/sync', payload || {}),
  wecomDepartments: () => http.get('/wecom/departments'),
  syncWecomDepartments: () => http.post('/wecom/departments/sync'),
  mapWecomDepartmentCampus: (id, campusId) => http.put(`/wecom/departments/${id}/campus`, { campusId: campusId || null }),
  applyWecomStaffCampus: () => http.post('/wecom/members/apply-campus'),
  wecomInheritPreview: (payload) => http.post('/wecom/inherit/preview', payload || {}),
  createWecomInherit: (payload) => http.post('/wecom/inherit/batches', payload || {}),
  wecomInheritBatches: () => http.get('/wecom/inherit/batches'),
  wecomInheritBatchDetail: (id) => http.get(`/wecom/inherit/batches/${id}`),
  syncWecomInheritBatch: (id) => http.post(`/wecom/inherit/batches/${id}/sync`),
  wecomServiceState: (payload) => http.post('/wecom/service-state', payload),
  wecomTransfer: (payload) => http.post('/wecom/transfer', payload),
  // 独立版：平台内转人工（坐席认领 / 分配转交 / 结束人工 / 交回 AI）
  wecomAgents: () => http.get('/wecom/agents'),
  wecomHandoffClaim: (externalUserId, payload) => http.post(`/wecom/conversations/${externalUserId}/handoff/claim`, payload),
  wecomHandoffAssign: (externalUserId, payload) => http.post(`/wecom/conversations/${externalUserId}/handoff/assign`, payload),
  wecomHandoffClose: (externalUserId, payload) => http.post(`/wecom/conversations/${externalUserId}/handoff/close`, payload),
  wecomHandoffResume: (externalUserId, payload) => http.post(`/wecom/conversations/${externalUserId}/handoff/resume`, payload),
  // 独立版：企业微信名片 / 员工二维码兜底
  wecomCardOptions: (externalUserId, params) => http.get(`/wecom/conversations/${externalUserId}/card-options`, { params }),
  sendWecomBusinessCard: (externalUserId, payload) => http.post(`/wecom/conversations/${externalUserId}/business-card`, payload),
  saveWecomConfig: (payload) => http.put('/wecom/config', payload),
  // 企业微信「客户联系 / 群发」
  wecomCustomerConfig: () => http.get('/wecom/customer/config'),
  saveWecomCustomerConfig: (payload) => http.put('/wecom/customer/config', payload),
  testWecomCustomerConfig: () => http.post('/wecom/customer/config/test'),
  wecomCustomerContacts: (params) => http.get('/wecom/customer/contacts', { params }),
  syncWecomCustomerContacts: () => http.post('/wecom/customer/contacts/sync'),
  resendWecomCustomerWelcome: (id) => http.post(`/wecom/customer/contacts/${id}/welcome/resend`),
  wecomCustomerGroupPreview: (payload) => http.post('/wecom/customer/group-send/preview', payload || {}),
  createWecomCustomerGroupSend: (payload) => http.post('/wecom/customer/group-send', payload),
  wecomGroupSendTasks: () => http.get('/wecom/customer/group-send/tasks'),
  wecomGroupSendTaskDetail: (id) => http.get(`/wecom/customer/group-send/tasks/${id}`),
  syncWecomGroupSendTask: (id) => http.post(`/wecom/customer/group-send/tasks/${id}/sync`),
  syncWecomGroupSendTasks: () => http.post('/wecom/customer/group-send/tasks/sync'),
  remindWecomGroupSendTask: (id) => http.post(`/wecom/customer/group-send/tasks/${id}/remind`),
  // 微信客服独立版服务商（帮助其他企业管理微信客服）
  wecomProviderConfig: () => http.get('/wecom/provider/config'),
  saveWecomProviderConfig: (payload) => http.put('/wecom/provider/config', payload),
  wecomProviderStatus: (orgId) => http.get('/wecom/provider/status', { params: orgId ? { orgId } : {} }),
  wecomProviderAuthLink: (payload) => http.post('/wecom/provider/auth-link', payload || {}),
  wecomProviderSyncAccounts: (payload) => http.post('/wecom/provider/sync-accounts', payload || {}),
  wecomProviderSwitch: (payload) => http.post('/wecom/provider/switch', payload || {}),
  wecomProviderRefreshSuiteToken: () => http.post('/wecom/provider/refresh-suite-token', {}),
  wecomProviderMonitor: (orgId) => http.get('/wecom/provider/monitor', { params: orgId ? { orgId } : {} }),
  wecomProviderEvents: (status, limit) => http.get('/wecom/provider/events', { params: { ...(status ? { status } : {}), ...(limit ? { limit } : {}) } }),
  wecomProviderReplayEvent: (id, payload) => http.post(`/wecom/provider/events/${id}/replay`, payload || {}),
  wecomProviderAuths: () => http.get('/wecom/provider/auths'),
  wecomProviderAuthDisable: (id, payload) => http.post(`/wecom/provider/auths/${id}/disable`, payload || {}),
  wecomProviderAuthSync: (id, payload) => http.post(`/wecom/provider/auths/${id}/sync-accounts`, payload || {}),
  wecomProviderAuthCleanup: (id, payload) => http.post(`/wecom/provider/auths/${id}/cleanup`, payload || {}),
  wecomProviderEnterpriseSideDone: (payload) => http.post('/wecom/provider/enterprise-side-done', payload || {}),
  testWecom: () => http.post('/wecom/test'),
  syncWecom: () => http.post('/wecom/sync'),
  wecomConversations: (scope) => http.get('/wecom/conversations', { params: scope ? { scope } : {} }),
  wecomUpdateConversationState: (payload) => http.post('/wecom/conversations/state', payload || {}),
  wecomBatchConversationState: (payload) => http.post('/wecom/conversations/state/batch', payload || {}),
  wecomLeadCandidates: (externalUserId, keyword) => http.get(`/wecom/conversations/${externalUserId}/lead-candidates`, { params: { keyword } }),
  bindWecomLead: (externalUserId, leadId) => http.post(`/wecom/conversations/${externalUserId}/bind`, { leadId }),
  // 学员家长 ↔ 企微客户
  wecomStudentBinding: (studentId) => http.get(`/wecom/students/${studentId}/binding`),
  wecomBindCandidates: (studentId, keyword) => http.get(`/wecom/students/${studentId}/candidates`, { params: { keyword } }),
  bindWecomStudent: (studentId, externalUserId) => http.post(`/wecom/students/${studentId}/bind`, { externalUserId }),
  unbindWecomStudent: (studentId) => http.delete(`/wecom/students/${studentId}/binding`),
  wecomStudentCandidates: (externalUserId, keyword) => http.get(`/wecom/conversations/${externalUserId}/student-candidates`, { params: { keyword } }),
  pushStudentReminder: (studentId, payload) => http.post(`/wecom/students/${studentId}/push-reminder`, payload),
  wecomMessages: (externalUserId, openKfId, beforeId, corpId) => http.get('/wecom/messages', { params: { externalUserId, openKfId, beforeId, corpId } }),
  wecomSearchMessages: (keyword, limit) => http.get('/wecom/messages/search', { params: { keyword, limit } }),
  sendWecom: (payload) => http.post('/wecom/send', payload),
  sendWecomMedia: (file, externalUserId, openKfId) => {
    const form = new FormData()
    form.append('file', file, file.name || 'file')
    form.append('externalUserId', externalUserId)
    if (openKfId) form.append('openKfId', openKfId)
    return http.post('/wecom/send-media', form)
  },

  // ---------- 多校区与老带新转介绍 ----------
  campuses: () => http.get('/campuses'),
  createCampus: (payload) => http.post('/campuses', payload),
  updateCampus: (id, payload) => http.put(`/campuses/${id}`, payload),
  deleteCampus: (id) => http.delete(`/campuses/${id}`),
  // 平台部门管理：校区下的部门树，支持本地维护与企微自动同步
  departments: (params) => http.get('/departments', { params }),
  createDepartment: (payload) => http.post('/departments', payload),
  updateDepartment: (id, payload) => http.put(`/departments/${id}`, payload),
  deleteDepartment: (id) => http.delete(`/departments/${id}`),
  // 企微组织自动同步：策略配置 / 差异预览 / 一键应用 / 日志
  wecomOrgSyncConfig: () => http.get('/wecom/org-sync/config'),
  saveWecomOrgSyncConfig: (payload) => http.put('/wecom/org-sync/config', payload),
  wecomOrgSyncPreview: () => http.post('/wecom/org-sync/preview'),
  wecomOrgSyncApply: (payload) => http.post('/wecom/org-sync/apply', payload || {}),
  wecomOrgSyncLogs: () => http.get('/wecom/org-sync/logs'),
  // 角色与员工：按校区维护员工账号与角色（内置角色 + 自定义角色）
  staff: (params) => http.get('/staff', { params }),
  createStaff: (payload) => http.post('/staff', payload),
  updateStaff: (id, payload) => http.put(`/staff/${id}`, payload),
  deleteStaff: (id) => http.delete(`/staff/${id}`),
  staffHandoverPreview: (id) => http.get(`/staff/${id}/handover-preview`),
  staffHandover: (id, payload) => http.post(`/staff/${id}/handover`, payload),
  staffHandovers: () => http.get('/staff/handovers'),
  referrals: (params) => http.get('/referrals', { params }),
  createReferral: (payload) => http.post('/referrals', payload),
  updateReferralStatus: (id, status) => http.put(`/referrals/${id}/status`, { status }),
  rewardReferral: (id, payload) => http.post(`/referrals/${id}/reward`, payload),

  // ---------- 营销子系统 ----------
  marketingChannels: () => http.get('/marketing/channels'),
  marketingWecomStaffOptions: () => http.get('/marketing/channels/wecom-staff-options'),
  createMarketingChannel: (payload) => http.post('/marketing/channels', payload),
  marketingChannelQr: (id) => http.post(`/marketing/channels/${id}/qrcode`),
  updateMarketingChannel: (id, payload) => http.put(`/marketing/channels/${id}`, payload),
  deleteMarketingChannel: (id) => http.delete(`/marketing/channels/${id}`),
  marketingGifts: () => http.get('/marketing/gifts'),
  createMarketingGift: (payload) => http.post('/marketing/gifts', payload),
  updateMarketingGift: (id, payload) => http.put(`/marketing/gifts/${id}`, payload),
  deleteMarketingGift: (id) => http.delete(`/marketing/gifts/${id}`),
  recommendGift: (leadId) => http.post('/marketing/gifts/recommend', { leadId }),
  marketingOverview: () => http.get('/marketing/overview'),
  analyzeWecom: (externalUserId, openKfId) => http.post('/wecom/analyze', { externalUserId, openKfId }),
  readWecom: (externalUserId, lastReadMessageId, openKfId) => http.post('/wecom/read',
    { externalUserId, lastReadMessageId, openKfId }),
  wecomUnreadSummary: () => http.get('/wecom/unread-summary'),
  wecomReadAll: () => http.post('/wecom/read-all'),

  // ---------- 家校触达：课堂相册 / 满意度调查 / 家长会 / 微信模板消息 ----------
  albums: (params) => http.get('/albums', { params }),
  createAlbum: (payload) => http.post('/albums', payload),
  deleteAlbum: (id) => http.delete(`/albums/${id}`),
  shareAlbum: (id) => http.post(`/albums/${id}/share`),
  publicAlbum: (token) => http.get(`/public/album/${token}`),
  albumUrl: (token) => `${base}album/${token}`,
  surveys: (params) => http.get('/surveys', { params }),
  createSurvey: (payload) => http.post('/surveys', payload),
  deleteSurvey: (id) => http.delete(`/surveys/${id}`),
  publicSurvey: (token) => http.get(`/public/survey/${token}`),
  submitSurvey: (token, payload) => http.post(`/public/survey/${token}`, payload),
  surveyUrl: (token) => `${base}survey/${token}`,
  publicChannel: (code, params) => http.get(`/public/channels/${code}`, { params }),
  publicChannelLead: (code, payload) => http.post(`/public/channels/${code}/leads`, payload),
  parentMeetings: (params) => http.get('/parent-meetings', { params }),
  createParentMeeting: (payload) => http.post('/parent-meetings', payload),
  updateParentMeeting: (id, payload) => http.put(`/parent-meetings/${id}`, payload),
  deleteParentMeeting: (id) => http.delete(`/parent-meetings/${id}`),
  wechatMpConfig: () => http.get('/wechat-mp/config'),
  saveWechatMpConfig: (payload) => http.put('/wechat-mp/config', payload),
  testWechatMp: () => http.post('/wechat-mp/test'),
  wechatMpLogs: (limit) => http.get('/wechat-mp/logs', { params: { limit } }),
  testWechatMpSms: (phone) => http.post('/wechat-mp/test-sms', { phone }),
  wechatMpSmsLogs: (limit) => http.get('/wechat-mp/sms-logs', { params: { limit } }),
  sendWechatMpNotices: (ids) => http.post('/wechat-mp/send-notices', { ids: ids || null }),

  // ---------- 经营报表 ----------
  campusCompare: (params) => http.get('/reports/campus-compare', { params }),
  channelRoi: (params) => http.get('/reports/channel-roi', { params }),
  channelTouch: (params) => http.get('/reports/channel-touch', { params }),
  teacherPerformance: (params) => http.get('/reports/teacher-performance', { params }),
  fillRate: () => http.get('/reports/fill-rate'),

  // ---------- 平台操作审计 ----------
  auditLogs: (params) => http.get('/platform/audit-logs', { params }),

  // ---------- 课件在线化：公海私海 / 版本迭代 / 教研审核 / 防下载水印播放 ----------
  coursewares: (params) => http.get('/coursewares', { params }),
  courseware: (id) => http.get(`/coursewares/${id}`),
  uploadCourseware: (file) => {
    const form = new FormData()
    form.append('file', file, file.name || 'courseware.pdf')
    return http.post('/coursewares/upload', form)
  },
  createCourseware: (payload) => http.post('/coursewares', payload),
  addCoursewareVersion: (id, payload) => http.post(`/coursewares/${id}/versions`, payload),
  deriveCourseware: (id, payload) => http.post(`/coursewares/${id}/derive`, payload),
  cloneCourseware: (id) => http.post(`/coursewares/${id}/clone`),
  rollbackCourseware: (id, versionId) => http.post(`/coursewares/${id}/rollback`, null, { params: { versionId } }),
  deleteCourseware: (id) => http.delete(`/coursewares/${id}`),
  saveCoursewareContent: (versionId, payload) => http.put(`/coursewares/versions/${versionId}/content`, payload),
  editCoursewareVersion: (versionId) => http.get(`/coursewares/versions/${versionId}/edit`),
  addCoursewareTextPage: (versionId, payload) => http.post(`/coursewares/versions/${versionId}/pages/text`, payload),
  uploadCoursewarePage: (versionId, file, index) => {
    const form = new FormData()
    form.append('file', file, file.name || 'page.jpg')
    return http.post(`/coursewares/versions/${versionId}/pages/image`, form, {
      params: index ? { index } : {}
    })
  },
  replaceCoursewarePage: (versionId, pageNo, file) => {
    const form = new FormData()
    form.append('file', file, file.name || 'page.jpg')
    return http.post(`/coursewares/versions/${versionId}/pages/${pageNo}/replace`, form)
  },
  deleteCoursewarePage: (versionId, pageNo) => http.delete(`/coursewares/versions/${versionId}/pages/${pageNo}`),
  moveCoursewarePage: (versionId, pageNo, direction) =>
    http.post(`/coursewares/versions/${versionId}/pages/${pageNo}/move`, { direction }),
  addCoursewareStructuredPage: (versionId, payload) =>
    http.post(`/coursewares/versions/${versionId}/pages/structured`, payload),
  reorderCoursewarePages: (versionId, order) =>
    http.post(`/coursewares/versions/${versionId}/pages/reorder`, { order }),
  duplicateCoursewarePage: (versionId, pageNo) =>
    http.post(`/coursewares/versions/${versionId}/pages/${pageNo}/duplicate`),
  coursewareVersionDiff: (versionId) => http.get(`/coursewares/versions/${versionId}/diff`),
  exportCoursewareVersion: (versionId, format) =>
    http.get(`/coursewares/versions/${versionId}/export`, {
      params: { format }, responseType: 'blob', timeout: 240000
    }),
  coursewareAssets: () => http.get('/coursewares/assets'),
  uploadCoursewareAsset: (file, coursewareId) => {
    const form = new FormData()
    form.append('file', file, file.name || 'asset')
    return http.post('/coursewares/assets', form, {
      params: coursewareId ? { coursewareId } : {},
      timeout: 240000
    })
  },
  deleteCoursewareAsset: (id) => http.delete(`/coursewares/assets/${id}`),
  coursewareAssetUrl: (id) =>
    `${base}api/coursewares/assets/${id}/file?token=${encodeURIComponent(localStorage.getItem('qm_token') || '')}`,
  coursewareComments: (versionId) => http.get(`/coursewares/versions/${versionId}/comments`),
  addCoursewareComment: (versionId, payload) => http.post(`/coursewares/versions/${versionId}/comments`, payload),
  resolveCoursewareComment: (versionId, commentId, resolved) =>
    http.post(`/coursewares/versions/${versionId}/comments/${commentId}/resolve`, { resolved }),
  deleteCoursewareComment: (versionId, commentId) =>
    http.delete(`/coursewares/versions/${versionId}/comments/${commentId}`),
  coursewareMentionUsers: (versionId) => http.get(`/coursewares/versions/${versionId}/mention-users`),
  submitCoursewareQuizResponse: (versionId, payload) =>
    http.post(`/coursewares/versions/${versionId}/quiz-response`, payload),
  coursewareQuizStats: (versionId) => http.get(`/coursewares/versions/${versionId}/quiz-stats`),
  aiGenerateCourseware: (versionId, payload) =>
    http.post(`/coursewares/versions/${versionId}/ai-generate`, payload, { timeout: 180000 }),
  aiBeautifyCourseware: (versionId, payload) =>
    http.post(`/coursewares/versions/${versionId}/ai-beautify`, payload),
  aiSuggestCourseware: (versionId) => http.post(`/coursewares/versions/${versionId}/ai-suggest`),
  aiApplyCourseware: (versionId, payload) => http.post(`/coursewares/versions/${versionId}/ai-apply`, payload),
  coursewareAnnotations: (versionId) => http.get(`/coursewares/versions/${versionId}/annotations`),
  saveCoursewareAnnotations: (versionId, pages) =>
    http.put(`/coursewares/versions/${versionId}/annotations`, { pages }),
  submitCourseware: (versionId) => http.post(`/coursewares/versions/${versionId}/submit`),
  reviewCourseware: (versionId, payload) => http.post(`/coursewares/versions/${versionId}/review`, payload),
  coursewareReviews: () => http.get('/coursewares/reviews'),
  coursewareReviewStats: () => http.get('/coursewares/review-stats'),
  coursewareReviewHistory: (days) => http.get('/coursewares/review-history', { params: { days } }),
  coursewareGrants: (id) => http.get(`/coursewares/${id}/grants`),
  addCoursewareGrant: (id, payload) => http.post(`/coursewares/${id}/grants`, payload),
  deleteCoursewareGrant: (grantId) => http.delete(`/coursewares/grants/${grantId}`),
  playCourseware: (id, versionId, preview) => http.post(`/coursewares/${id}/play`, null, {
    params: { ...(versionId ? { versionId } : {}), ...(preview ? { preview: true } : {}) }
  }),
  coursewareAccess: (versionId, pageNo, duration) =>
    http.post('/coursewares/access', { versionId, pageNo, duration }),
  coursewareLogs: (params) => http.get('/coursewares/logs', { params }),
  coursewareCoverUrl: (id) =>
    `${base}api/coursewares/${id}/cover?token=${encodeURIComponent(localStorage.getItem('qm_token') || '')}`,
  coursewarePageUrl: (url, playToken) => {
    const path = String(url || '').replace(/^\/api/, '')
    return `${base}api${path}?pt=${encodeURIComponent(playToken)}`
      + `&token=${encodeURIComponent(localStorage.getItem('qm_token') || '')}`
  },
  coursewarePreviewUrl: (url) =>
    `${base}api${String(url || '').replace(/^\/api/, '')}?token=${encodeURIComponent(localStorage.getItem('qm_token') || '')}`,

  // ---------- P3 商业化：积分、扣分规则、充值赠送、套餐与功能开关 ----------
  // 平台管理员必须传目标 orgId；校长不传时后端按登录企业只读返回
  creditsOverview: (orgId) => http.get('/credits/overview', { params: orgId ? { orgId } : {} }),
  creditLogs: (limit, orgId) => http.get('/credits/logs', { params: { limit, ...(orgId ? { orgId } : {}) } }),
  creditRecharges: (limit, orgId) => http.get('/credits/recharges', { params: { limit, ...(orgId ? { orgId } : {}) } }),
  updateCreditRule: (action, payload) => http.put(`/credits/rules/${action}`, payload),
  rechargeCredits: (payload) => http.post('/credits/recharge', payload),
  // ---------- AI 额度与成本管控：四级额度、临时提额、功能授权、冻结结算流水、异常预警 ----------
  quotaOverview: (orgId) => http.get('/quota/overview', { params: orgId ? { orgId } : {} }),
  saveQuotaRule: (payload, orgId) => http.put('/quota/rules', payload, { params: orgId ? { orgId } : {} }),
  deleteQuotaRule: (id, orgId) => http.delete(`/quota/rules/${id}`, { params: orgId ? { orgId } : {} }),
  createQuotaGrant: (payload, orgId) => http.post('/quota/grants', payload, { params: orgId ? { orgId } : {} }),
  revokeQuotaGrant: (id, orgId) => http.delete(`/quota/grants/${id}`, { params: orgId ? { orgId } : {} }),
  updateQuotaFeature: (action, payload, orgId) => http.put(`/quota/features/${action}`, payload,
    { params: orgId ? { orgId } : {} }),
  quotaLedger: (params) => http.get('/quota/ledger', { params }),
  quotaAlerts: (orgId) => http.get('/quota/alerts', { params: orgId ? { orgId } : {} }),
  packages: (orgId) => http.get('/packages', { params: orgId ? { orgId } : {} }),
  activatePackage: (payload) => http.post('/packages/activate', payload),
  features: (orgId) => http.get('/features', { params: orgId ? { orgId } : {} }),
  setFeature: (code, enabled, orgId) => http.put(`/features/${code}`, { enabled, orgId }),

  // ---------- P2 企微 AI 质检 / 风险词 / 话术库 / 线索接入预设 ----------
  qualityList: () => http.get('/wecom/quality/list'),
  qualityStats: () => http.get('/wecom/quality/stats'),
  qualityCheck: (payload) => http.post('/wecom/quality/check', payload),
  qualityBatchCheck: (payload) => http.post('/wecom/quality/batch-check', payload),
  qualityDetail: (id) => http.get(`/wecom/quality/${id}`),
  qualityPrecheck: (content) => http.post('/wecom/quality/precheck', { content }),
  qualityTodo: (id, content) => http.post(`/wecom/quality/${id}/todo`, { content }),
  qualitySuggestReplies: (id) => http.post(`/wecom/quality/${id}/suggest-replies`),
  riskWords: () => http.get('/wecom/quality/risk-words'),
  saveRiskWord: (payload) => http.post('/wecom/quality/risk-words', payload),
  deleteRiskWord: (id) => http.delete(`/wecom/quality/risk-words/${id}`),
  scripts: (params) => http.get('/scripts', { params }),
  saveScript: (payload) => http.post('/scripts', payload),
  updateScript: (id, payload) => http.put(`/scripts/${id}`, payload),
  deleteScript: (id) => http.delete(`/scripts/${id}`),
  useScript: (id) => http.post(`/scripts/${id}/use`),
  recommendScripts: (params) => http.get('/scripts/recommend', { params }),
  aiScript: (payload) => http.post('/scripts/ai-generate', payload),
  scriptCategories: () => http.get('/scripts/categories'),
  leadSourcePresets: () => http.get('/lead-sources/presets'),
  // 智能排课
  scheduleBoard: (params) => http.get('/schedule/board', { params }),
  autoPlanLessons: (payload) => http.post('/schedule/auto-plan', payload),
  moveLesson: (id, payload) => http.put(`/schedule/lessons/${id}/move`, payload),
  // 教具库存与调拨
  inventoryItems: (params) => http.get('/inventory/items', { params }),
  createInventoryItem: (payload) => http.post('/inventory/items', payload),
  updateInventoryItem: (id, payload) => http.put(`/inventory/items/${id}`, payload),
  deleteInventoryItem: (id) => http.delete(`/inventory/items/${id}`),
  inventoryInOut: (id, payload) => http.post(`/inventory/items/${id}/in-out`, payload),
  inventoryRecords: (params) => http.get('/inventory/records', { params }),
  inventoryTransfers: (params) => http.get('/inventory/transfers', { params }),
  createInventoryTransfer: (payload) => http.post('/inventory/transfers', payload),
  shipInventoryTransfer: (id) => http.post(`/inventory/transfers/${id}/ship`),
  confirmInventoryTransfer: (id) => http.post(`/inventory/transfers/${id}/done`),
  cancelInventoryTransfer: (id) => http.post(`/inventory/transfers/${id}/cancel`),
  inventoryStats: () => http.get('/inventory/stats'),
  // 统一审批中心
  approvals: (params) => http.get('/approvals', { params }),
  approvalStats: () => http.get('/approvals/stats'),
  reviewApproval: (type, id, payload) => http.post(`/approvals/${type}/${id}/review`, payload),

  // ---------- P4 课后动态测评与续费支撑 ----------
  assessments: (params) => http.get('/assessments', { params }),
  assessmentStats: () => http.get('/assessments/stats'),
  remindAssessments: (id) => http.post('/assessments/remind', id ? { id } : {}),
  generateAssessment: (payload) => http.post('/assessments/generate', payload),
  renewalSupport: (studentId) => http.post('/assessments/renewal-support', { studentId }),
  parentAssessments: () => http.get('/parent/assessments'),
  parentLearningReport: () => http.get('/parent/learning-report'),

  // ---------- 企微 AI 助理 ----------
  wecomAiBotOverview: () => http.get('/wecom/ai-bot/overview'),
  wecomAiBotMe: () => http.get('/wecom/ai-bot/me'),
  createMyWecomAiBotBindCode: () => http.post('/wecom/ai-bot/me/bind-code'),
  wecomAiBotConfig: () => http.get('/wecom/ai-bot/config'),
  saveWecomAiBotConfig: (payload) => http.put('/wecom/ai-bot/config', payload),
  testWecomAiBot: () => http.post('/wecom/ai-bot/test'),
  reloadWecomAiBot: () => http.post('/wecom/ai-bot/reload'),
  wecomAiBotBindings: (params) => http.get('/wecom/ai-bot/bindings', { params }),
  createWecomAiBotBindCode: (userId) => http.post('/wecom/ai-bot/bind-code', { userId }),
  unbindWecomAiBot: (userId) => http.post('/wecom/ai-bot/unbind', { userId }),
  wecomAiBotMessages: (params) => http.get('/wecom/ai-bot/messages', { params }),
  wecomAiBotMessageDetail: (id) => http.get(`/wecom/ai-bot/messages/${id}`),
  wecomAiBotStats: () => http.get('/wecom/ai-bot/stats')
}

export default http
