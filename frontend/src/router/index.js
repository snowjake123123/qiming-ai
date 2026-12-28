import { createRouter, createWebHistory } from 'vue-router'

// 移动端路由复用的角色组合：与电脑端同名页面的 roles 保持一致，避免两端口径漂移
// FINANCE 也属于员工端：工作台 / 我的 / 待办是他们唯一可达的落脚页，不能漏
const STAFF_ROLES = ['BOSS', 'SALES', 'TEACHER', 'FINANCE', 'PLATFORM_ADMIN']
const TEACHING_ROLES = ['BOSS', 'TEACHER', 'PLATFORM_ADMIN']
const FINANCE_ROLES = ['BOSS', 'PLATFORM_ADMIN']

const routes = [
  { path: '/', redirect: '/login' },
  { path: '/login', name: 'login', component: () => import('../views/Login.vue') },
  // 账号绑定：员工与家长通用；不声明 auth 避免家长守卫直接跳回孩子首页，未登录时由接口 401 引导登录
  { path: '/account/bind', name: 'account-bind', component: () => import('../views/AccountBind.vue'), meta: { title: '账号绑定' } },
  { path: '/share/:type/:token', name: 'share', component: () => import('../views/Share.vue') },
  { path: '/trial/:token', name: 'trial-invite', component: () => import('../views/TrialInvite.vue') },
  { path: '/c/:code', name: 'channel-landing', component: () => import('../views/ChannelLanding.vue') },
  { path: '/o/:code', name: 'outreach-landing', component: () => import('../views/OutreachLanding.vue') },
  { path: '/shop/:orgCode', name: 'shop-public', component: () => import('../views/public/Shop.vue') },
  { path: '/tv', name: 'tv-share', component: () => import('../views/pc/TvBoard.vue') },
  { path: '/survey/:token', name: 'survey-public', component: () => import('../views/SurveyPublic.vue') },
  { path: '/album/:token', name: 'album-public', component: () => import('../views/AlbumPublic.vue') },
  {
    path: '/pc',
    component: () => import('../layouts/PcLayout.vue'),
    meta: { auth: true },
    children: [
      { path: '', redirect: '/pc/dashboard' },
      { path: 'dashboard', component: () => import('../views/pc/Dashboard.vue'), meta: { title: '工作台', sub: '今日经营概览与待办' } },
      { path: 'todos', component: () => import('../views/pc/Todos.vue'), meta: { title: '待办', sub: '审批 / 教务 / 财务 / 合同，需要我处理的事都在这里', roles: ['BOSS', 'SALES', 'TEACHER', 'FINANCE', 'PLATFORM_ADMIN'] } },
      { path: 'leads', component: () => import('../views/pc/Leads.vue'), meta: { title: '线索池', sub: '公海认领、私海跟进与意向曲线', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'dormant', component: () => import('../views/pc/Dormant.vue'), meta: { title: '沉睡客户', sub: '沉睡识别 · 待办话术 · 企微短信唤醒', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'outreach', component: () => import('../views/pc/Outreach.vue'), meta: { title: '主动触达', sub: '分层策略 · AI 文案 · 企微群发/短信触达与留资归因', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'quality', component: () => import('../views/pc/Quality.vue'), meta: { title: '企微 AI 质检', sub: '会话评分 · 风险词 · 问题跟进', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'scripts', component: () => import('../views/pc/Scripts.vue'), meta: { title: '销售话术库', sub: '场景话术沉淀 · AI 生成 · 使用统计', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'channels', component: () => import('../views/pc/Channels.vue'), meta: { title: '渠道活码', sub: '专属二维码、来源归因与渠道转化', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'intake', component: () => import('../views/pc/LeadIntake.vue'), meta: { title: '线索接入', sub: '抖音、百度、腾讯、官网线索自动进池', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'assets', component: () => import('../views/pc/MarketingAssets.vue'), meta: { title: '礼品与体验课', sub: '可送礼品、体验课与按意向推荐', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'marketing-data', component: () => import('../views/pc/MarketingData.vue'), meta: { title: '营销数据', sub: '渠道、意向分布与顾问业绩', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'students', component: () => import('../views/pc/Students.vue'), meta: { title: '学员档案', sub: '在读学员与学习记录', roles: ['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'courses', component: () => import('../views/pc/Courses.vue'), meta: { title: '课程与教材', sub: '课程体系、教材与测验', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'coursewares', component: () => import('../views/pc/Coursewares.vue'), meta: { title: '课件库', sub: '课件在线化 · 公海私海 · 版本迭代', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'courseware-review', component: () => import('../views/pc/CoursewareReview.vue'), meta: { title: '教研审核', sub: '并排对比改版 · 通过后设为基线', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'courseware-logs', component: () => import('../views/pc/CoursewareLogs.vue'), meta: { title: '课件访问日志', sub: '谁看过哪一版 · 看到第几页', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'campuses', component: () => import('../views/pc/Campuses.vue'), meta: { title: '校区管理', sub: '多校区、负责人与数据归属', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'departments', component: () => import('../views/pc/Departments.vue'), meta: { title: '部门管理', sub: '校区下的部门树 · 企微组织自动同步', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'classes', component: () => import('../views/pc/Classes.vue'), meta: { title: '班级与排课', sub: '班级、课表、点名与课时扣减', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'schedule-board', component: () => import('../views/pc/ScheduleBoard.vue'), meta: { title: '智能排课', sub: '固定时段批量排课 · 拖拽调课', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'one-on-one', component: () => import('../views/pc/OneOnOne.vue'), meta: { title: '1 对 1 排课', sub: '教师可用时间 · 空档排课 · 跨校区调度', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'inventory', component: () => import('../views/pc/Inventory.vue'), meta: { title: '物资与采购', sub: '教具库存、低库存预警、多校区调拨与采购单', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'purchase', component: () => import('../views/pc/Purchase.vue'), meta: { title: '采购单', sub: '采购单提交与入库，入库后自动增加库存', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      // 审批中心已并入待办（Tab=审批）：旧书签 / 外链 302 到待办，保留至少 2 个版本，不返回 404
      { path: 'approvals', redirect: (to) => ({ path: '/pc/todos', query: { ...to.query, tab: 'approval' } }), meta: { roles: ['BOSS', 'PLATFORM_ADMIN', 'TEACHER'] } },
      { path: 'orders', component: () => import('../views/pc/Orders.vue'), meta: { title: '收费与课时', sub: '开单收款、欠费退费与课时流水', roles: ['BOSS', 'SALES', 'FINANCE', 'PLATFORM_ADMIN'] } },
      { path: 'promotions', component: () => import('../views/pc/Promotions.vue'), meta: { title: '优惠方案', sub: '满减 / 满折 / 满赠 / 限时 · 审批后可用于开单', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'shop', component: () => import('../views/pc/ShopShare.vue'), meta: { title: '报名商城', sub: '分享报名链接与二维码、上架课程班级', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'renewals', component: () => import('../views/pc/Renewals.vue'), meta: { title: '续费管理', sub: '续费开单、收款发课时与跟进', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'assessments', component: () => import('../views/pc/Assessments.vue'), meta: { title: '课后测验成绩', sub: '结课自动出题 · 完成率 · 续费支撑', roles: ['BOSS', 'TEACHER', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'leave', component: () => import('../views/pc/Leave.vue'), meta: { title: '请假审批', sub: '家长请假审批与代请假', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'makeups', component: () => import('../views/pc/Makeups.vue'), meta: { title: '补课管理', sub: '请假自动建补课单 · 排课 · 核销', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'student-changes', component: () => import('../views/pc/StudentChanges.vue'), meta: { title: '学员异动', sub: '转班、退班、休学复学审批', roles: ['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'trials', component: () => import('../views/pc/Trial.vue'), meta: { title: '试听转化', sub: '试听预约、到店试听与一键转报名', roles: ['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'referrals', component: () => import('../views/pc/Referrals.vue'), meta: { title: '转介绍奖励', sub: '老带新推荐、签约回写与奖励发放', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'notices', component: () => import('../views/pc/Notices.vue'), meta: { title: '上课提醒', sub: '上课提醒生成、复制与发送', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'reports', component: () => import('../views/pc/Reports.vue'), meta: { title: '教务报表', sub: '营收、课耗、出勤与教师课时', roles: ['BOSS', 'FINANCE', 'PLATFORM_ADMIN'] } },
      // 月结：财务只读，锁定 / 解锁按钮在页面内按角色隐藏
      { path: 'month-close', component: () => import('../views/pc/MonthClose.vue'), meta: { title: '月结锁定', sub: '锁定月快照 · 调整期入账 · 操作日志', roles: ['BOSS', 'PLATFORM_ADMIN', 'FINANCE'] } },
      { path: 'pay-reconcile', component: () => import('../views/pc/PayReconcile.vue'), meta: { title: '支付对账', sub: 'T-1 微信账单 · 五类差异 · 补单冲正', roles: ['BOSS', 'FINANCE', 'PLATFORM_ADMIN'] } },
      { path: 'message-center', component: () => import('../views/pc/MessageCenter.vue'), meta: { title: '消息', sub: '我的通知 · 发送记录 · 渠道与模板', roles: ['BOSS', 'SALES', 'TEACHER', 'FINANCE', 'PLATFORM_ADMIN'] } },
      { path: 'payroll', component: () => import('../views/pc/Payroll.vue'), meta: { title: '教师课酬', sub: '课时 / 课消 / 人次规则 · 月度生成与复核', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'tv', component: () => import('../views/pc/TvBoard.vue'), meta: { title: '数据大屏', sub: '投屏用 · 多指标轮播', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'materials', component: () => import('../views/pc/Materials.vue'), meta: { title: '教材 · 图文课 · 测验', sub: 'AI 识别教材，生成图文课与课后测验', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'checkin', component: () => import('../views/pc/Checkin.vue'), meta: { title: '打卡纠音', sub: 'AI 评分与点评确认', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'feedback', component: () => import('../views/pc/Feedback.vue'), meta: { title: '课后反馈', sub: '10 秒生成家长反馈', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'homework', component: () => import('../views/pc/Homework.vue'), meta: { title: '作业批改', sub: '拍照作业 · AI 批改 · 老师复核', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'album', component: () => import('../views/pc/Album.vue'), meta: { title: '课堂相册', sub: '课堂照片与视频、家长分享', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'survey', component: () => import('../views/pc/Survey.vue'), meta: { title: '满意度调查', sub: '家长打分与留言汇总', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'parent-meetings', component: () => import('../views/pc/ParentMeetings.vue'), meta: { title: '家长会记录', sub: '面谈内容与后续待办', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'wechat-mp', component: () => import('../views/pc/WechatMp.vue'), meta: { title: '家校触达', sub: '服务号模板消息配置与家校通知推送', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'growth', component: () => import('../views/pc/Growth.vue'), meta: { title: '成长档案', sub: '学期能力变化可视化', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'lessons', component: () => import('../views/pc/Lessons.vue'), meta: { title: 'AI 助教备课', sub: '教学目标、流程与分层任务', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'assessment', component: () => import('../views/pc/Assessment.vue'), meta: { title: '新生潜能测评', sub: '六维雷达与 AI 解读', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'marketing', component: () => import('../views/pc/Marketing.vue'), meta: { title: '内容工厂', sub: '口播脚本、克隆人视频与发布队列', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      // alias：历史上外部入口/收藏用 /pc/data-import 访问该页，需与 /pc/import 共用同一组件与 roles，
      // 否则会被最后的 catch-all 吞掉并静默跳登录页；写成别名后同样命中下面的 roles 守卫
      { path: 'import', alias: 'data-import', component: () => import('../views/pc/Import.vue'), meta: { title: '数据导入', sub: '学员 / 班级 / 员工账号批量建档', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'wecom', component: () => import('../views/pc/Wecom.vue'), meta: { title: '微信客服会话', sub: '与家长微信直接沟通', roles: ['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'risk-alerts', component: () => import('../views/pc/RiskAlerts.vue'), meta: { title: '学员风险预警', sub: '打卡、评分、课时与到期风险名单', roles: ['BOSS', 'TEACHER', 'FINANCE', 'PLATFORM_ADMIN'] } },
      { path: 'wecom-accounts', component: () => import('../views/pc/WecomAccounts.vue'), meta: { title: '客服账号', sub: '客服账号、接待人员与会话分配', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'wecom-ai-bot', component: () => import('../views/pc/WecomAiBot.vue'), meta: { title: '企微 AI 助理', sub: '在企业微信里一句话查数据、建待办、记跟进', roles: ['BOSS', 'SALES', 'TEACHER', 'FINANCE', 'PLATFORM_ADMIN'] } },
      { path: 'wecom-access', component: () => import('../views/pc/WecomAccess.vue'), meta: { title: '企业微信接入', sub: '统一企业主体、能力凭据、回调、巡检与配置变更', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'knowledge', component: () => import('../views/pc/Knowledge.vue'), meta: { title: '机构知识库', sub: '家长常见问题与标准答复', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'settings', component: () => import('../views/pc/Settings.vue'), meta: { title: '系统设置', sub: '业务规则、收款支付、权限与维护', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'credits', component: () => import('../views/pc/Credits.vue'), meta: { title: 'AI 积分与套餐', sub: 'AI 积分扣减规则 · 充值赠送 · 套餐功能开关', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'staff', component: () => import('../views/pc/Staff.vue'), meta: { title: '角色与员工', sub: '按校区维护员工账号并分配角色', roles: ['BOSS', 'PLATFORM_ADMIN'] } },
      { path: 'platform', component: () => import('../views/pc/Platform.vue'), meta: { title: '平台管理', sub: '企业（租户）与账号管理', platform: true } }
    ]
  },
  {
    path: '/m',
    component: () => import('../layouts/MobileLayout.vue'),
    meta: { auth: true },
    children: [
      { path: '', redirect: '/m/home' },
      // 移动端每条页面都声明 roles，与电脑端同名页面保持一致：
      // 早期只在菜单和底栏按角色过滤，直接输入 URL 仍能打开无权限页面（如顾问打开课酬、采购），
      // 页面会渲染接口 403 的文案，看起来像业务故障
      { path: 'home', component: () => import('../views/mobile/Home.vue'), meta: { title: '早报', roles: STAFF_ROLES } },
      { path: 'leads', component: () => import('../views/mobile/Leads.vue'), meta: { title: '线索', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      // 线索详情独立成页：列表只负责找人，跟进动作收进详情页，避免点卡片就直接弹出跟进表单
      { path: 'leads/:id', component: () => import('../views/mobile/LeadDetail.vue'), meta: { title: '线索详情', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      { path: 'checkin', component: () => import('../views/mobile/Checkin.vue'), meta: { title: '打卡', roles: TEACHING_ROLES } },
      { path: 'review', component: () => import('../views/mobile/Review.vue'), meta: { title: '打卡点评', roles: TEACHING_ROLES } },
      { path: 'feedback', component: () => import('../views/mobile/Feedback.vue'), meta: { title: '反馈', roles: TEACHING_ROLES } },
      { path: 'renewal', component: () => import('../views/mobile/Renewal.vue'), meta: { title: '续费', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] } },
      // fill：整屏应用页，布局层用 flex 分配顶栏 / 内容 / 底栏高度，页面内部各自滚动
      { path: 'wecom', component: () => import('../views/mobile/Wecom.vue'), meta: { title: '微信客服会话', roles: ['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'], fill: true } },
      { path: 'teacher/courses', component: () => import('../views/mobile/teacher/TeacherCourses.vue'), meta: { title: '课程与测验', roles: TEACHING_ROLES } },
      { path: 'coursewares', component: () => import('../views/mobile/Coursewares.vue'), meta: { title: '课件库', roles: TEACHING_ROLES } },
      { path: 'more', component: () => import('../views/mobile/More.vue'), meta: { title: '我的', roles: STAFF_ROLES } },
      { path: 'todos', component: () => import('../views/mobile/Todos.vue'), meta: { title: '待办', roles: STAFF_ROLES } },
      { path: 'schedule', component: () => import('../views/mobile/Schedule.vue'), meta: { title: '我的课表', roles: TEACHING_ROLES } },
      { path: 'lesson/:id', component: () => import('../views/mobile/LessonDetail.vue'), meta: { title: '课堂点名', roles: TEACHING_ROLES } },
      { path: 'trials', component: () => import('../views/mobile/Trials.vue'), meta: { title: '试听跟进', roles: ['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'] } },
      { path: 'reports', component: () => import('../views/mobile/Reports.vue'), meta: { title: '经营报表', roles: ['BOSS', 'PLATFORM_ADMIN', 'FINANCE'] } },
      // 移动端月结只读：能看快照、预检与日志，锁定 / 解锁引导到电脑端
      { path: 'month-close', component: () => import('../views/mobile/MobileMonthClose.vue'), meta: { title: '月结快照', roles: ['BOSS', 'PLATFORM_ADMIN', 'FINANCE'] } },
      { path: 'notices', component: () => import('../views/mobile/Notices.vue'), meta: { title: '上课提醒', roles: TEACHING_ROLES } },
      { path: 'messages', component: () => import('../views/mobile/MobileMessages.vue'), meta: { title: '消息', roles: STAFF_ROLES } },
      { path: 'leaves', component: () => import('../views/mobile/Leaves.vue'), meta: { title: '请假审批', roles: TEACHING_ROLES } },
      { path: 'album', component: () => import('../views/mobile/Album.vue'), meta: { title: '课堂相册', roles: TEACHING_ROLES } },
      { path: 'homework', component: () => import('../views/mobile/Homework.vue'), meta: { title: '作业批改', roles: TEACHING_ROLES } },
      // 经营类功能在手机上是只读视图：能看金额、状态与当天课次，写操作仍引导到电脑端
      { path: 'payroll', component: () => import('../views/mobile/MobilePayroll.vue'), meta: { title: '教师课酬', roles: [...FINANCE_ROLES, 'TEACHER'] } },
      { path: 'purchase', component: () => import('../views/mobile/MobilePurchase.vue'), meta: { title: '采购单', roles: FINANCE_ROLES } },
      { path: 'promotions', component: () => import('../views/mobile/MobilePromotions.vue'), meta: { title: '优惠方案', roles: FINANCE_ROLES } },
      { path: 'one-on-one', component: () => import('../views/mobile/MobileOneOnOne.vue'), meta: { title: '1 对 1 排课', roles: TEACHING_ROLES } },
      { path: 'shop', component: () => import('../views/mobile/MobileShop.vue'), meta: { title: '报名商城', roles: FINANCE_ROLES } },
      // 数据大屏本身是全屏投屏页，移动端可直接打开同一组件，不再经过电脑版布局
      { path: 'tv', component: () => import('../views/pc/TvBoard.vue'), meta: { title: '数据大屏', roles: FINANCE_ROLES } },
      { path: 'platform', component: () => import('../views/mobile/Platform.vue'), meta: { title: '平台管理', platformOnly: true, roles: STAFF_ROLES } },
      { path: 'child', component: () => import('../views/mobile/child/ChildHome.vue'), meta: { title: '我的孩子', roles: ['PARENT'] } },
      { path: 'child/me', component: () => import('../views/mobile/child/ChildMe.vue'), meta: { title: '我的', roles: ['PARENT'] } },
      { path: 'child/messages', component: () => import('../views/mobile/MobileMessages.vue'), meta: { title: '站内信', roles: ['PARENT'] } },
      { path: 'child/checkin', component: () => import('../views/mobile/child/ChildCheckin.vue'), meta: { title: '打卡', roles: ['PARENT'] } },
      { path: 'child/schedule', component: () => import('../views/mobile/child/ChildSchedule.vue'), meta: { title: '课表与请假', roles: ['PARENT'] } },
      { path: 'child/courses', component: () => import('../views/mobile/child/ChildCourses.vue'), meta: { title: '图文课程', roles: ['PARENT'] } },
      { path: 'child/feedback', component: () => import('../views/mobile/child/ChildFeedback.vue'), meta: { title: '老师反馈', roles: ['PARENT'] } },
      { path: 'child/growth', component: () => import('../views/mobile/child/ChildGrowth.vue'), meta: { title: '成长档案', roles: ['PARENT'] } },
      { path: 'child/album', component: () => import('../views/mobile/child/ChildAlbum.vue'), meta: { title: '课堂相册', roles: ['PARENT'] } },
      { path: 'child/orders', component: () => import('../views/mobile/child/ChildOrders.vue'), meta: { title: '课时与账单', roles: ['PARENT'] } },
      { path: 'child/notices', component: () => import('../views/mobile/child/ChildNotices.vue'), meta: { title: '消息中心', roles: ['PARENT'] } },
      { path: 'child/homework', component: () => import('../views/mobile/child/ChildHomework.vue'), meta: { title: '作业提交', roles: ['PARENT'] } },
      { path: 'child/assessments', component: () => import('../views/mobile/child/ChildAssessments.vue'), meta: { title: '课后测评', roles: ['PARENT'] } }
    ]
  },
  { path: '/:pathMatch(.*)*', redirect: '/login' }
]

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior: () => ({ top: 0 })
})

// ===== 发版后旧标签页懒加载 chunk 404 的兜底 =====
// 场景：新版本部署后旧 index.html 仍引用已被删除的 assets/xxx-[hash].js，
// 服务器对缺失静态资源回退返回 index.html，浏览器按 JS 解析失败，
// 动态 import 的 Promise 被 reject → 路由中断、页面全白且没有任何提示。
// 策略：命中下列关键词时不跳转，只在最上层渲染一个全屏刷新提示。
const CHUNK_ERROR_KEYWORDS = [
  'Failed to fetch dynamically imported module',
  'Importing a module script failed',
  'Loading chunk',
  'dynamically imported module'
]

// 兼容 Error 实例、字符串以及带 message 的普通对象三种形态
export const isChunkLoadError = (error) => {
  if (!error) return false
  const text = typeof error === 'string' ? error : `${error.message || ''} ${error.name || ''}`
  return CHUNK_ERROR_KEYWORDS.some((keyword) => text.includes(keyword))
}

const CHUNK_OVERLAY_ID = 'qm-chunk-error-overlay'
const CHUNK_STYLE_ID = 'qm-chunk-error-style'

// 样式按需注入一次：不依赖项目全局 CSS，chunk 失败时全局样式表也可能没加载成功
const ensureChunkOverlayStyle = () => {
  if (document.getElementById(CHUNK_STYLE_ID)) return
  const style = document.createElement('style')
  style.id = CHUNK_STYLE_ID
  style.textContent = `
#${CHUNK_OVERLAY_ID}{position:fixed;top:0;right:0;bottom:0;left:0;z-index:9999;display:flex;align-items:center;justify-content:center;background:#fff;color:#232A23;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;}
#${CHUNK_OVERLAY_ID} .qm-chunk-card{max-width:360px;padding:32px 24px;text-align:center;}
#${CHUNK_OVERLAY_ID} .qm-chunk-text{margin:0 0 20px;font-size:16px;line-height:1.6;}
#${CHUNK_OVERLAY_ID} .qm-chunk-btn{cursor:pointer;height:36px;padding:0 20px;border:none;border-radius:6px;background:var(--pine);color:#fff;font-size:14px;line-height:36px;}
#${CHUNK_OVERLAY_ID} .qm-chunk-btn:hover{background:var(--pine-deep);}
#${CHUNK_OVERLAY_ID} .qm-chunk-btn:focus-visible{outline:2px solid var(--pine);outline-offset:2px;}
`
  document.head.appendChild(style)
}

// 供 router.onError 与 main.js 的 unhandledrejection 兜底复用同一段渲染逻辑。
// 幂等：已存在同 id 节点时直接返回，避免并发/多次错误叠加出多层提示。
export const showChunkLoadErrorOverlay = () => {
  if (typeof document === 'undefined' || !document.body) return
  if (document.getElementById(CHUNK_OVERLAY_ID)) return
  ensureChunkOverlayStyle()

  const overlay = document.createElement('div')
  overlay.id = CHUNK_OVERLAY_ID
  overlay.setAttribute('role', 'alert')
  overlay.setAttribute('aria-live', 'assertive')

  const card = document.createElement('div')
  card.className = 'qm-chunk-card'

  const text = document.createElement('p')
  text.className = 'qm-chunk-text'
  text.textContent = '系统已更新，请刷新页面后继续使用'

  const button = document.createElement('button')
  button.type = 'button'
  button.className = 'qm-chunk-btn'
  button.textContent = '刷新页面'
  button.addEventListener('click', () => {
    // 先移除提示，避免刷新被浏览器拦截（如未保存表单）时残留在页面上
    overlay.remove()
    window.location.reload()
  })

  card.appendChild(text)
  card.appendChild(button)
  overlay.appendChild(card)
  document.body.appendChild(overlay)
}

// chunk 类错误交给上面的提示处理，不做路由跳转（旧 chunk 已不存在，跳转只会继续失败）；
// 其他路由错误保持原有行为：vue-router 注册了 onError 后不再自动打印，这里补回 console.error
router.onError((error) => {
  if (isChunkLoadError(error)) {
    showChunkLoadErrorOverlay()
    return
  }
  console.error(error)
})

// 守卫全程同步：直接从 localStorage 读取 token 与角色，不 await 任何接口，
// 保证未授权页面在组件解析前就被拦截，不会先渲染再跳走
const readAuth = () => {
  let user = null
  try {
    user = JSON.parse(localStorage.getItem('qm_user') || 'null')
  } catch (e) {
    user = null
  }
  return { token: localStorage.getItem('qm_token') || '', user }
}

// PC 与移动端统一使用同一句越权提示，避免同一拦截场景文案不一致
const DENIED_MESSAGE = '当前账号无权访问该页面，已返回工作台'

// 无权限提示用非阻塞 toast，不用 window.alert：alert 会卡住渲染与自动化脚本。
// 这里直接建 DOM 是因为守卫在组件挂载前执行，但仍补上 role/aria-live 让读屏可播报。
const flashDenied = (text) => {
  if (typeof document === 'undefined') return
  document.querySelectorAll('.toast-guard').forEach((el) => el.remove())
  const tip = document.createElement('div')
  tip.className = 'toast toast-guard'
  tip.setAttribute('role', 'status')
  tip.setAttribute('aria-live', 'polite')
  tip.textContent = text
  document.body.appendChild(tip)
  // 4 秒，避免用户还没看清就消失、误以为自己点错
  setTimeout(() => tip.remove(), 4000)
}

router.beforeEach((to) => {
  const { token, user } = readAuth()
  const role = user?.role
  if (to.meta.auth && !token) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (role === 'PARENT') {
    if (to.path.startsWith('/pc') || (to.meta.auth && !to.path.startsWith('/m/child'))) {
      return { path: '/m/child' }
    }
  } else if (to.path.startsWith('/m/child')) {
    return { path: '/m/home' }
  }
  if (to.meta.platform && !user?.platformAdmin) {
    // 平台管理不是「静默没数据」，明确告知无权限，避免用户以为点错
    flashDenied(DENIED_MESSAGE)
    return { path: '/pc/dashboard' }
  }
  // 移动端平台管理只有平台管理员能进，其他角色静默回工作台，避免进去后满屏空数据
  if (to.meta.platformOnly && !user?.platformAdmin) {
    flashDenied(DENIED_MESSAGE)
    return { path: '/m/home' }
  }
  const knownStaffRoles = ['BOSS', 'SALES', 'TEACHER', 'FINANCE', 'PLATFORM_ADMIN']
  const fullAccess = ['BOSS', 'PLATFORM_ADMIN'].includes(role)
  const customRole = Boolean(role) && role !== 'PARENT' && !knownStaffRoles.includes(role)
  // 自定义角色（在「角色与权限」里新建）走 PC 菜单权限，移动端暂不提供入口，统一回电脑版工作台
  if (customRole && to.path.startsWith('/m')) {
    return { path: '/pc/dashboard' }
  }
  // 风险预警从工作台「查看全部」进入，教师/财务可直接访问，不强制要求菜单勾选
  const riskAllowed = to.path === '/pc/risk-alerts' && ['BOSS', 'PLATFORM_ADMIN', 'TEACHER', 'FINANCE'].includes(role)
  // PC 菜单可见性只认角色勾选的菜单：有 menus 时不再用路由 meta.roles 做第二层过滤
  if (!fullAccess && to.path.startsWith('/pc') && Array.isArray(user?.menus) && !riskAllowed) {
    if (to.path !== '/pc/dashboard' && !user.menus.includes(to.path)) {
      flashDenied(DENIED_MESSAGE)
      return { path: '/pc/dashboard' }
    }
  } else if (to.meta.roles && !to.meta.roles.includes(role)) {
    // 兼容尚未刷新 menus 的旧登录缓存，以及移动端按角色控制的路由
    flashDenied(DENIED_MESSAGE)
    const home = to.path.startsWith('/m') ? '/m/home' : '/pc/dashboard'
    // 兜底：角色连工作台都不可达时不再自我重定向（否则白屏），改去「我的」或明确无权限页
    if (to.path === home) {
      return { path: to.path.startsWith('/m') ? '/m/more' : '/pc/dashboard' }
    }
    return { path: home }
  }
  if (to.path === '/login' && token) {
    if (role === 'PARENT') return { path: '/m/child' }
    if (customRole) return { path: '/pc/dashboard' }
    return { path: window.innerWidth < 860 ? '/m/home' : '/pc/dashboard' }
  }
  return true
})

export default router
