<template>
  <div class="shell" :class="{ 'platform-console': isPlatformConsole, 'side-collapsed': sideCollapsed }">
    <!-- 键盘用户首个焦点即可跳过侧栏直达正文 -->
    <a class="skip-link" href="#main-content">跳到主要内容</a>
    <!-- 全局提示的屏幕阅读器播报区（视觉隐藏但仍可被朗读） -->
    <div class="sr-only" role="status" aria-live="polite">{{ liveText }}</div>

    <header class="topbar">
      <div class="topbar-left">
        <button class="menu-btn" aria-label="打开菜单" @click="menuOpen = true">
          <i></i><i></i><i></i>
        </button>
        <router-link to="/pc/dashboard" class="brand topbar-brand" aria-label="启明AI 工作台">
          <div class="seal">启明</div>
          <div class="brand-copy">
            <b>启明AI</b>
            <span v-if="isPlatformConsole" class="platform-brand-sub">平台控制台</span>
          </div>
        </router-link>
        <button type="button" class="side-toggle" :class="{ collapsed: sideCollapsed }"
                :aria-label="sideCollapsed ? '展开左侧菜单' : '隐藏左侧菜单'"
                :aria-expanded="sideCollapsed ? 'false' : 'true'"
                :title="sideCollapsed ? '展开左侧菜单' : '隐藏左侧菜单'"
                @click="toggleSide">
          <Icon name="sidebar" :size="16" />
        </button>
        <nav class="board-tabs" aria-label="业务板块">
          <button v-for="group in visibleGroups" :key="group.title" type="button" class="board-tab"
                  :class="{ on: group.title === activeBoardTitle }"
                  :aria-current="group.title === activeBoardTitle ? 'page' : undefined"
                  @click="goBoard(group)">
            {{ group.title }}
          </button>
        </nav>
      </div>
      <div class="row topbar-actions">
        <router-link v-if="canSeeTodos" to="/pc/todos" class="top-action" title="待办">
          <Icon name="bell" :size="16" /><span class="top-action-text">待办</span>
          <i v-if="todoPending > 0" class="top-action-badge" aria-hidden="true">{{ todoPending > 99 ? '99+' : todoPending }}</i>
        </router-link>
        <router-link v-if="canSeeMessages" to="/pc/message-center" class="top-action" title="消息">
          <Icon name="chat" :size="16" /><span class="top-action-text">消息</span>
          <i v-if="messageUnread > 0" class="top-action-badge" aria-hidden="true">{{ messageUnread > 99 ? '99+' : messageUnread }}</i>
        </router-link>
        <span class="tag tag-plain today">{{ today }}</span>
        <select v-if="campusSwitcher && campuses.length > 1 && !isPlatformConsole" v-model="campusId" class="campus-select"
                title="切换校区，数据按校区过滤" @change="changeCampus">
          <option v-if="canViewAllReports" value="">全部校区</option>
          <option v-for="c in campuses" :key="c.id" :value="String(c.id)">{{ c.name }}</option>
        </select>
        <span v-if="isPlatformConsole" class="tag platform-console-chip">平台控制台 · 跨企业视图</span>
        <span v-else-if="orgContextName" class="tag org-context-tag" :class="{ 'tag-cinnabar': auth.user?.platformAdmin }"
              :title="auth.user?.platformAdmin ? '当前查看企业，仅影响业务页面，不代表微信客服授权托管' : '当前企业上下文'">
          {{ auth.user?.platformAdmin ? '当前查看企业' : '当前企业' }}：{{ orgContextName }}
        </span>
        <router-link v-if="wecomManage && !isPlatformConsole" to="/pc/wecom" class="status-pill" :class="wecomTone"
                     :title="wecomLoading ? '正在检测当前企业的企业微信接入状态' : '当前企业的企业微信接入状态'">
          <i></i>{{ wecomText }}
        </router-link>
        <router-link v-else-if="['SALES', 'TEACHER'].includes(auth.user?.role) && canSeePath('/pc/wecom')" to="/pc/wecom" class="status-pill pill-on"
                     :aria-label="wecomUnread > 0 ? `处理家长企微消息，${wecomUnread} 条未读` : '处理家长企微消息'">
          <i></i>处理家长企微消息
          <em v-if="wecomUnread > 0" class="pill-badge">{{ wecomUnread > 99 ? '99+' : wecomUnread }}</em>
        </router-link>
        <button type="button" class="top-action theme-toggle"
                :title="`当前主题：${themeName}，点击切换为${nextThemeName}`"
                :aria-label="`当前主题：${themeName}，点击切换为${nextThemeName}`"
                @click="toggleTheme">
          <Icon name="theme" :size="16" />
          <span class="top-action-text">{{ theme === LEGACY ? '经典松绿' : 'Calm' }}</span>
        </button>
      </div>
    </header>

    <div class="shell-body">
      <aside class="side">
        <div class="side-board">
          <span class="side-eyebrow">{{ isPlatformConsole ? '平台视图' : '当前板块' }}</span>
          <b>{{ activeBoard.title || '业务菜单' }}</b>
        </div>
        <div class="nav-search">
          <input v-model.trim="menuKeyword" class="input" placeholder="搜索全部菜单，如 学员 / 审批" />
        </div>
        <nav class="nav" aria-label="当前板块菜单">
          <div v-if="menuKeyword" class="nav-result-label">搜索结果 · {{ sideItems.length }} 项</div>
          <template v-for="section in navDisplaySections" :key="section.key">
            <div v-if="section.showTitle" class="nav-section-head">
              <button type="button" class="nav-section-btn" :disabled="!section.collapsible"
                      :aria-expanded="section.collapsed ? 'false' : 'true'"
                      @click="section.collapsible && toggleSection(section.key)">
                <span>{{ section.title }}</span>
                <i v-if="section.collapsible" class="nav-section-caret"
                   :class="{ collapsed: section.collapsed }" aria-hidden="true"></i>
              </button>
            </div>
            <template v-if="!section.collapsed">
              <div v-for="item in section.items" :key="item.path" class="nav-item-wrap"
                   :class="{ on: route.path === item.path }">
                <router-link :to="item.path" class="nav-item"
                             :class="{ on: route.path === item.path }" @click="menuKeyword = ''"
                             :aria-label="item.label
                               + (item.path === '/pc/checkin' && pending > 0 ? '，' + pending + ' 条待处理' : '')
                               + (item.path === '/pc/wecom' && wecomUnread > 0 ? '，' + wecomUnread + ' 条未读' : '')">
                  <Icon :name="item.icon" :size="17" />
                  <span>{{ item.label }}</span>
                  <span v-if="((menuKeyword || item.pinned) && item.boardTitle) || (item.path === '/pc/checkin' && pending > 0) || (item.path === '/pc/wecom' && wecomUnread > 0)"
                        class="nav-meta">
                    <em v-if="(menuKeyword || item.pinned) && item.boardTitle" class="nav-board-tag">
                      {{ item.boardTitle }}{{ item.sectionTitle ? ' · ' + item.sectionTitle : '' }}
                    </em>
                    <i v-if="item.path === '/pc/checkin' && pending > 0" class="nav-dot" aria-hidden="true">{{ pending }}</i>
                    <i v-else-if="item.path === '/pc/wecom' && wecomUnread > 0" class="nav-dot" aria-hidden="true">
                      {{ wecomUnread > 99 ? '99+' : wecomUnread }}
                    </i>
                  </span>
                </router-link>
                <button v-if="!menuKeyword" type="button" class="nav-pin" :class="{ active: isFavorite(item.path) }"
                        :aria-label="isFavorite(item.path) ? '取消置顶 ' + item.label : '置顶 ' + item.label"
                        :title="isFavorite(item.path) ? '取消置顶' : '置顶到我的收藏'"
                        @click.prevent.stop="toggleFavorite(item)">
                  {{ isFavorite(item.path) ? '★' : '☆' }}
                </button>
              </div>
            </template>
          </template>
          <div v-if="!sideItems.length" class="small muted nav-empty">没有匹配的菜单</div>
        </nav>

        <div class="side-foot">
          <div class="quota">
            <div class="row">
              <span class="small muted">AI 积分余额</span>
              <span class="spacer"></span>
              <span class="small mono">{{ quota.remaining ?? '--' }} / {{ quota.capacity ?? quota.total ?? '--' }}</span>
            </div>
            <div class="progress" style="margin-top: 6px">
              <i :style="{ width: usedPercent + '%', background: 'var(--cinnabar)' }"></i>
            </div>
            <div class="small muted" style="margin-top: 4px">
              {{ quota.packageName || '套餐' }} · 模型：{{ quota.modelConfigured ? quota.model : '未配置' }}
            </div>
            <div v-if="quota.alertLevel && quota.alertLevel !== 'NORMAL'" class="small" style="margin-top: 4px; color: var(--seal-accent)">
              {{ quota.alertLevel === 'EMPTY' ? '积分已用完，AI 功能暂停' : '积分不足，请及时充值' }}
            </div>
          </div>
          <router-link to="/m/home" class="btn btn-sm btn-block" style="margin-bottom: 8px">
            <Icon name="user" :size="14" /> 切换到手机端
          </router-link>
          <div class="user-card">
            <div class="user-row">
              <div class="avatar" :style="{ background: 'var(--pine)' }">{{ auth.user?.name?.slice(0, 1) || '启' }}</div>
              <div class="meta">
                <b :title="auth.user?.name">{{ auth.user?.name }}</b>
                <span :title="userMetaText">{{ userMetaText }}</span>
              </div>
            </div>
            <div class="user-actions">
              <router-link to="/account/bind" class="btn btn-sm btn-ghost" title="企业微信 / 微信绑定">绑定</router-link>
              <button type="button" class="btn btn-sm btn-ghost" title="修改密码" @click="pwdOpen = true">改密</button>
              <button type="button" class="btn btn-sm btn-ghost" aria-label="退出登录" title="退出登录" @click="logout">
                <Icon name="logout" :size="14" />退出
              </button>
            </div>
          </div>
        </div>
      </aside>

      <div id="main-content" class="main" tabindex="-1">
        <h1 class="sr-only">{{ route.meta.title }}</h1>
        <router-view />
      </div>
    </div>

    <Teleport to="body">
      <div v-if="menuOpen" class="nav-mask" @click.self="menuOpen = false">
        <aside class="nav-panel">
          <div class="nav-head">
            <div class="brand">
              <div class="seal">启明</div>
              <div>
                <b>启明AI</b>
                <span>{{ auth.user?.orgName || '教育机构' }}</span>
              </div>
            </div>
            <button class="btn btn-sm btn-ghost nav-close" aria-label="关闭菜单" @click="menuOpen = false">
              <Icon name="close" :size="15" />
            </button>
          </div>
          <div class="drawer-board-tabs" role="tablist" aria-label="业务板块">
            <button v-for="group in visibleGroups" :key="group.title" type="button" class="drawer-board-tab"
                    :class="{ on: group.title === activeBoardTitle }" role="tab"
                    :aria-selected="group.title === activeBoardTitle"
                    @click="selectDrawerBoard(group)">
              {{ group.title }}
            </button>
          </div>
          <div class="nav-search drawer-search">
            <input v-model.trim="menuKeyword" class="input" placeholder="搜索全部菜单，如 学员 / 审批" />
          </div>
          <div class="drawer-board-name">
            <span>{{ menuKeyword ? '搜索结果' : '当前板块' }}</span>
            <b>{{ menuKeyword ? sideItems.length + ' 项' : (activeBoard.title || '业务菜单') }}</b>
          </div>
          <nav class="nav" aria-label="当前板块菜单">
            <template v-for="section in navDisplaySections" :key="section.key">
              <div v-if="section.showTitle" class="nav-section-head">
                <button type="button" class="nav-section-btn" :disabled="!section.collapsible"
                        :aria-expanded="section.collapsed ? 'false' : 'true'"
                        @click="section.collapsible && toggleSection(section.key)">
                  <span>{{ section.title }}</span>
                  <i v-if="section.collapsible" class="nav-section-caret"
                     :class="{ collapsed: section.collapsed }" aria-hidden="true"></i>
                </button>
              </div>
              <template v-if="!section.collapsed">
                <div v-for="item in section.items" :key="item.path" class="nav-item-wrap"
                     :class="{ on: route.path === item.path }">
                  <router-link :to="item.path" class="nav-item"
                               :class="{ on: route.path === item.path }"
                               @click="menuOpen = false; menuKeyword = ''"
                               :aria-label="item.label
                                 + (item.path === '/pc/checkin' && pending > 0 ? '，' + pending + ' 条待处理' : '')
                                 + (item.path === '/pc/wecom' && wecomUnread > 0 ? '，' + wecomUnread + ' 条未读' : '')">
                    <Icon :name="item.icon" :size="17" />
                    <span>{{ item.label }}</span>
                    <span v-if="((menuKeyword || item.pinned) && item.boardTitle) || (item.path === '/pc/checkin' && pending > 0) || (item.path === '/pc/wecom' && wecomUnread > 0)"
                          class="nav-meta">
                      <em v-if="(menuKeyword || item.pinned) && item.boardTitle" class="nav-board-tag">
                        {{ item.boardTitle }}{{ item.sectionTitle ? ' · ' + item.sectionTitle : '' }}
                      </em>
                      <i v-if="item.path === '/pc/checkin' && pending > 0" class="nav-dot" aria-hidden="true">{{ pending }}</i>
                      <i v-else-if="item.path === '/pc/wecom' && wecomUnread > 0" class="nav-dot" aria-hidden="true">
                        {{ wecomUnread > 99 ? '99+' : wecomUnread }}
                      </i>
                    </span>
                  </router-link>
                  <button v-if="!menuKeyword" type="button" class="nav-pin" :class="{ active: isFavorite(item.path) }"
                          :aria-label="isFavorite(item.path) ? '取消置顶 ' + item.label : '置顶 ' + item.label"
                          :title="isFavorite(item.path) ? '取消置顶' : '置顶到我的收藏'"
                          @click.prevent.stop="toggleFavorite(item)">
                    {{ isFavorite(item.path) ? '★' : '☆' }}
                  </button>
                </div>
              </template>
            </template>
            <div v-if="!sideItems.length" class="small muted nav-empty">没有匹配的菜单</div>
          </nav>
          <div class="side-foot">
            <div class="quota">
              <div class="row">
                <span class="small muted">本月 AI 额度</span>
                <span class="spacer"></span>
                <span class="small mono">{{ quota.remaining ?? '--' }} / {{ quota.total ?? '--' }}</span>
              </div>
              <div class="progress" style="margin-top: 6px">
                <i :style="{ width: usedPercent + '%', background: 'var(--cinnabar)' }"></i>
              </div>
            </div>
            <router-link to="/m/home" class="btn btn-sm btn-block" style="margin-bottom: 8px" @click="menuOpen = false">
              <Icon name="user" :size="14" /> 切换到手机端
            </router-link>
            <div class="user-card">
              <div class="user-row">
                <div class="avatar" :style="{ background: 'var(--pine)' }">{{ auth.user?.name?.slice(0, 1) || '启' }}</div>
                <div class="meta">
                  <b :title="auth.user?.name">{{ auth.user?.name }}</b>
                  <span :title="userMetaText">{{ userMetaText }}</span>
                </div>
              </div>
              <div class="user-actions">
                <router-link to="/account/bind" class="btn btn-sm btn-ghost" @click="menuOpen = false">绑定</router-link>
                <button type="button" class="btn btn-sm btn-ghost" @click="menuOpen = false; pwdOpen = true">改密</button>
                <button type="button" class="btn btn-sm btn-ghost" aria-label="退出登录" title="退出登录" @click="logout">
                  <Icon name="logout" :size="14" />退出
                </button>
              </div>
            </div>
          </div>
        </aside>
      </div>
    </Teleport>

    <Drawer :open="pwdOpen" title="修改密码" @close="pwdOpen = false">
      <div class="stack">
        <div class="field"><label>原密码</label><input v-model="pwdForm.oldPassword" type="password" class="input" /></div>
        <div class="field"><label>新密码（至少 6 位）</label><input v-model="pwdForm.newPassword" type="password" class="input" /></div>
        <div class="field"><label>确认新密码</label><input v-model="pwdForm.confirm" type="password" class="input" /></div>
        <button class="btn btn-primary btn-block" :disabled="pwdSaving" @click="savePassword">
          {{ pwdSaving ? '保存中…' : '保存新密码' }}
        </button>
      </div>
    </Drawer>
    <Toast :text="toast" />
    <!-- 全局操作反馈（由 utils/feedback.js 派发 qm-notify 事件触发） -->
    <div v-if="toastText" class="toast toast-global" role="status" aria-live="polite">{{ toastText }}</div>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { permissionApi } from '../api/permission'
import { useAuthStore } from '../stores/auth'
import { CALM, LEGACY, THEMES, applyTheme } from '../theme'
import Icon from '../components/Icon.vue'
import Drawer from '../components/Drawer.vue'
import Toast from '../components/Toast.vue'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const quota = ref({})
const features = ref({})
const pending = ref(0)
const wecom = ref({})
const wecomLoading = ref(true)
const wecomLoadError = ref(false)
// 企微个人未读：与会话列表、移动端同一口径（/api/wecom/unread-summary）
const wecomUnread = ref(0)
let wecomTimer = null
// 菜单可见性唯一来源：角色与权限里勾选的菜单（校长 / 平台管理员始终全量）
const isFullAccessRole = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))
const permissionMenus = ref(Array.isArray(auth.user?.menus) ? [...auth.user.menus] : [])
// 待办 / 消息从「中心」收成两个一级入口：顶栏入口按菜单权限判断
const todoPending = ref(0)
const messageUnread = ref(0)
const canSeePath = (path) => {
  if (isFullAccessRole.value) return true
  if (path === '/pc/dashboard') return true
  return permissionMenus.value.includes(path)
}
const canSeeTodos = computed(() => canSeePath('/pc/todos'))
const canSeeMessages = computed(() => canSeePath('/pc/message-center'))
const campuses = ref([])
const campusId = ref(localStorage.getItem('qm_campus_id') || '')
// 跨校区看数：没有该动作时校区下拉不提供「全部校区」，默认锁定在本人校区（与报表数据范围同口径）
const canViewAllReports = computed(() => (auth.user?.actions || []).includes('report.viewAll'))

// 顶部板块 + 左侧当前板块菜单：搜索时跨板块展示匹配项
const menuKeyword = ref('')
const activeBoardTitle = ref('')
const campusSwitcher = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

// 左侧菜单按业务板块 → 子分组组织；用户可通过菜单右侧星标自行置顶到「我的置顶」
const navGroups = [
  {
    title: '概览',
    sections: [
      {
        title: '经营看板',
        items: [
          { path: '/pc/dashboard', label: '经营工作台', icon: 'dashboard' },
          { path: '/pc/risk-alerts', label: '学员风险预警', icon: 'bell', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/reports', label: '教务报表', icon: 'chart', roles: ['BOSS', 'FINANCE', 'PLATFORM_ADMIN'] },
          { path: '/pc/tv', label: '数据大屏', icon: 'chart', roles: ['BOSS', 'PLATFORM_ADMIN'] }
        ]
      },
      {
        title: '财务核对',
        items: [
          { path: '/pc/month-close', label: '月结锁定', icon: 'chart', roles: ['BOSS', 'PLATFORM_ADMIN', 'FINANCE'] },
          { path: '/pc/pay-reconcile', label: '支付对账', icon: 'chart', roles: ['BOSS', 'FINANCE', 'PLATFORM_ADMIN'] }
        ]
      }
    ]
  },
  {
    title: '招生与营销',
    sections: [
      {
        title: '线索与跟进',
        items: [
          { path: '/pc/leads', label: '线索池', icon: 'leads', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] },
          { path: '/pc/trials', label: '试听转化', icon: 'target', roles: ['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/dormant', label: '沉睡客户', icon: 'bell', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] },
          { path: '/pc/outreach', label: '主动触达', icon: 'send', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] },
          { path: '/pc/wecom', label: '微信客服会话', icon: 'chat', roles: ['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/wecom-ai-bot', label: '企微 AI 助理', icon: 'spark', roles: ['BOSS', 'SALES', 'TEACHER', 'FINANCE', 'PLATFORM_ADMIN'], feature: 'wecom_ai_bot' },
          { path: '/pc/wecom-access', label: '企业微信接入', icon: 'work', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/quality', label: '企微 AI 质检', icon: 'check', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'], feature: 'ai_quality' },
          { path: '/pc/scripts', label: '销售话术库', icon: 'chat', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'], feature: 'script_library' }
        ]
      },
      {
        title: '渠道与营销',
        items: [
          { path: '/pc/channels', label: '渠道活码', icon: 'channel', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] },
          { path: '/pc/intake', label: '线索接入', icon: 'data', roles: ['BOSS', 'PLATFORM_ADMIN'], feature: 'multi_intake' },
          { path: '/pc/referrals', label: '转介绍奖励', icon: 'gift', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] },
          { path: '/pc/assets', label: '礼品与体验课', icon: 'gift', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] },
          { path: '/pc/marketing', label: '内容工厂', icon: 'marketing', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] },
          { path: '/pc/marketing-data', label: '营销数据', icon: 'data', roles: ['BOSS', 'SALES', 'PLATFORM_ADMIN'] }
        ]
      }
    ]
  },
  {
    title: '教学教务',
    sections: [
      {
        title: '课程与排课',
        items: [
          { path: '/pc/courses', label: '课程与教材', icon: 'book', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/coursewares', label: '课件库', icon: 'book', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'], feature: 'courseware' },
          { path: '/pc/lessons', label: 'AI 助教备课', icon: 'lessons', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/classes', label: '班级与排课', icon: 'clock', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/schedule-board', label: '智能排课', icon: 'clock', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/one-on-one', label: '1 对 1 排课', icon: 'clock', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] }
        ]
      },
      {
        title: '学员与教务',
        items: [
          { path: '/pc/students', label: '学员档案', icon: 'students', roles: ['BOSS', 'SALES', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/leave', label: '请假审批', icon: 'check', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/notices', label: '上课提醒', icon: 'bell', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/makeups', label: '补课管理', icon: 'check', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] }
        ]
      }
    ]
  },
  {
    title: '家校服务',
    sections: [
      {
        title: '日常互动',
        items: [
          { path: '/pc/checkin', label: '打卡纠音', icon: 'checkin', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/feedback', label: '课后反馈', icon: 'feedback', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/homework', label: '作业批改', icon: 'check', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/album', label: '课堂相册', icon: 'image', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] }
        ]
      },
      {
        title: '评估与沟通',
        items: [
          { path: '/pc/assessments', label: '课后测验成绩', icon: 'check', roles: ['BOSS', 'TEACHER', 'SALES', 'PLATFORM_ADMIN'], feature: 'post_assessment' },
          { path: '/pc/assessment', label: '新生潜能测评', icon: 'assessment', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/growth', label: '成长档案', icon: 'growth', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/survey', label: '满意度调查', icon: 'check', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] },
          { path: '/pc/parent-meetings', label: '家长会记录', icon: 'chat', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] }
        ]
      }
    ]
  },
  {
    title: '财务与经营',
    sections: [
      {
        title: '收入与收费',
        items: [
          { path: '/pc/orders', label: '收费与课时', icon: 'work', roles: ['BOSS', 'SALES', 'FINANCE', 'PLATFORM_ADMIN'] },
          { path: '/pc/promotions', label: '优惠方案', icon: 'renew', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/shop', label: '报名商城', icon: 'channel', roles: ['BOSS', 'PLATFORM_ADMIN'] }
        ]
      },
      {
        title: '成本与物资',
        items: [
          { path: '/pc/payroll', label: '教师课酬', icon: 'wallet', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/inventory', label: '物资与采购', icon: 'work', roles: ['BOSS', 'TEACHER', 'PLATFORM_ADMIN'] }
        ]
      }
    ]
  },
  {
    title: '校区与系统',
    sections: [
      {
        title: '校区与权限',
        items: [
          { path: '/pc/campuses', label: '校区管理', icon: 'work', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/departments', label: '部门管理', icon: 'grid', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/staff', label: '角色与员工', icon: 'students', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/settings', label: '系统设置', icon: 'work', roles: ['BOSS', 'PLATFORM_ADMIN'] }
        ]
      },
      {
        title: '数据与工具',
        items: [
          { path: '/pc/wechat-mp', label: '家校触达', icon: 'bell', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/knowledge', label: '机构知识库', icon: 'book', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/import', label: '数据导入', icon: 'work', roles: ['BOSS', 'PLATFORM_ADMIN'] },
          { path: '/pc/credits', label: 'AI 积分与套餐', icon: 'wallet', roles: ['BOSS', 'PLATFORM_ADMIN'] }
        ]
      }
    ]
  },
  {
    title: '平台控制台',
    platformOnly: true,
    sections: [
      {
        title: '平台运营',
        items: [
          { path: '/pc/platform', label: '平台管理', icon: 'work', platform: true }
        ]
      }
    ]
  }
]

// 菜单可见性不再做第二层角色过滤：校长/平台管理员全量，其余角色严格按「角色与权限」勾选的菜单展示
const visibleGroups = computed(() => navGroups
  .filter((group) => !group.platformOnly || auth.user?.platformAdmin)
  .map((group) => {
    const sections = (group.sections || []).map((section) => ({
      title: section.title || '',
      items: section.items.filter((item) => {
        if (item.platform && !auth.user?.platformAdmin) return false
        // 套餐未开通的功能不显示入口；后端同样会校验，避免直接调用接口绕过
        if (item.feature && features.value[item.feature] === false) return false
        if (!isFullAccessRole.value && item.path !== '/pc/dashboard' && !permissionMenus.value.includes(item.path)) {
          return false
        }
        return true
      })
    })).filter((section) => section.items.length > 0)
    return {
      title: group.title,
      sections,
      items: sections.flatMap((section) => section.items)
    }
  })
  .filter((group) => group.items.length > 0))

// 子分组折叠状态（记住用户选择；当前路由所在分组强制展开）
const collapsedSectionKeys = ref((() => {
  try {
    const raw = JSON.parse(localStorage.getItem('qm_nav_collapsed_sections') || '[]')
    return Array.isArray(raw) ? raw : []
  } catch (e) {
    return []
  }
})())
const toggleSection = (key) => {
  const next = collapsedSectionKeys.value.includes(key)
    ? collapsedSectionKeys.value.filter((item) => item !== key)
    : [...collapsedSectionKeys.value, key]
  collapsedSectionKeys.value = next
  try {
    localStorage.setItem('qm_nav_collapsed_sections', JSON.stringify(next))
  } catch (e) { /* 隐私模式下忽略存储失败 */ }
}
// 用户自定义置顶：不预设“重点”，由用户自己收藏常用菜单
const FAVORITES_KEY = 'qm_nav_favorites'
const favoritePaths = ref((() => {
  try {
    const raw = JSON.parse(localStorage.getItem(FAVORITES_KEY) || '[]')
    return Array.isArray(raw) ? raw.filter((path) => typeof path === 'string') : []
  } catch (e) {
    return []
  }
})())
const isFavorite = (path) => favoritePaths.value.includes(path)
const toggleFavorite = (item) => {
  const path = typeof item === 'string' ? item : item?.path
  if (!path) return
  const pinned = !favoritePaths.value.includes(path)
  const next = pinned ? [...favoritePaths.value, path] : favoritePaths.value.filter((p) => p !== path)
  favoritePaths.value = next
  try {
    localStorage.setItem(FAVORITES_KEY, JSON.stringify(next))
  } catch (e) { /* 隐私模式下忽略存储失败 */ }
  notify(pinned ? `已置顶「${item.label || path}」` : `已取消置顶「${item.label || path}」`)
}
const pinnedItems = computed(() => {
  const visible = new Map()
  visibleGroups.value.forEach((group) => (group.sections || []).forEach((section) => section.items.forEach((item) => {
    visible.set(item.path, { ...item, boardTitle: group.title, sectionTitle: section.title, pinned: true })
  })))
  return favoritePaths.value.map((path) => visible.get(path)).filter(Boolean)
})
const navDisplaySections = computed(() => {
  const keyword = menuKeyword.value.trim()
  if (keyword) {
    return [{ key: 'search', title: '', showTitle: false, collapsed: false, collapsible: false, items: sideItems.value }]
  }
  const board = activeBoard.value || { title: '', sections: [] }
  const sections = board.sections || []
  const multiple = sections.length > 1
  const mapped = sections.map((section) => {
    const key = `${board.title}::${section.title}`
    const hasActive = section.items.some((item) => item.path === route.path)
    const collapsed = !!section.title && !hasActive && collapsedSectionKeys.value.includes(key)
    return {
      ...section,
      key,
      showTitle: multiple && !!section.title,
      collapsed,
      collapsible: !hasActive
    }
  })
  if (!pinnedItems.value.length) return mapped
  return [{
    key: 'pinned',
    title: '我的置顶',
    showTitle: true,
    collapsed: false,
    collapsible: false,
    items: pinnedItems.value
  }, ...mapped]
})

// 隐藏子页面（不在菜单里但属于某个板块）也要让顶部板块高亮正确
const boardAliases = {
  '/pc/wecom-accounts': '招生与营销',
  '/pc/courseware-review': '教学教务',
  '/pc/courseware-logs': '教学教务',
  '/pc/student-changes': '教学教务',
  '/pc/materials': '教学教务',
  '/pc/renewals': '财务与经营',
  '/pc/purchase': '财务与经营'
}
const activeBoard = computed(() => visibleGroups.value.find((group) => group.title === activeBoardTitle.value)
  || visibleGroups.value[0] || { title: '', items: [] })
// 默认只渲染当前板块的菜单；搜索时跨板块展示匹配项，并标出所属板块
const sideItems = computed(() => {
  const keyword = menuKeyword.value.trim().toLowerCase()
  if (!keyword) return activeBoard.value.items
  const matched = []
  visibleGroups.value.forEach((group) => {
    const groupMatch = group.title.toLowerCase().includes(keyword)
    ;(group.sections || []).forEach((section) => {
      const sectionMatch = section.title.toLowerCase().includes(keyword)
      section.items.forEach((item) => {
        if (groupMatch || sectionMatch || item.label.toLowerCase().includes(keyword)) {
          matched.push({ ...item, boardTitle: group.title, sectionTitle: section.title })
        }
      })
    })
  })
  return matched
})
const goBoard = (group) => {
  menuKeyword.value = ''
  activeBoardTitle.value = group.title
  const first = group.items[0]?.path
  if (first && route.path !== first) router.push(first)
}
const selectDrawerBoard = (group) => {
  menuKeyword.value = ''
  activeBoardTitle.value = group.title
}
const boardTitleForPath = (path) => {
  const direct = visibleGroups.value.find((group) => group.items.some((item) => item.path === path))
  if (direct) return direct.title
  const alias = boardAliases[path]
  if (alias && visibleGroups.value.some((group) => group.title === alias)) return alias
  return ''
}
// 平台管理是跨企业控制台，与机构视图做明显区分
const isPlatformConsole = computed(() => route.path === '/pc/platform')
const orgContextName = computed(() => {
  if (auth.user?.platformAdmin) {
    const activeId = localStorage.getItem('qm_active_org')
    if (activeId && String(activeId) !== String(auth.user?.orgId)) {
      return localStorage.getItem('qm_active_org_name') || `企业 #${activeId}`
    }
    return auth.user?.orgName || ''
  }
  return auth.user?.orgName || ''
})
const wecomManage = computed(() => ['BOSS', 'PLATFORM_ADMIN'].includes(auth.user?.role))

const today = new Date().toLocaleDateString('zh-CN', { month: 'long', day: 'numeric', weekday: 'long' })
// 顶栏快捷换肤：与主题模块共用 data-theme + localStorage，设置页不再提供第二个切换入口
const theme = ref(document.documentElement.getAttribute('data-theme') === LEGACY ? LEGACY : CALM)
const themeName = computed(() => THEMES.find((item) => item.id === theme.value)?.name || 'Calm 蓝')
const nextThemeName = computed(() => (theme.value === LEGACY ? 'Calm 蓝' : '经典松绿'))
const onThemeChange = (event) => {
  theme.value = event.detail === LEGACY ? LEGACY : CALM
}
const toggleTheme = () => {
  const next = theme.value === LEGACY ? CALM : LEGACY
  theme.value = applyTheme(next)
  notify(next === LEGACY ? '已切换到经典松绿' : '已切换到 Calm 蓝')
}
const SIDE_COLLAPSE_KEY = 'qm_side_collapsed'
const sideCollapsed = ref(localStorage.getItem(SIDE_COLLAPSE_KEY) === '1')
const toggleSide = async () => {
  sideCollapsed.value = !sideCollapsed.value
  localStorage.setItem(SIDE_COLLAPSE_KEY, sideCollapsed.value ? '1' : '0')
  notify(sideCollapsed.value ? '左侧菜单已隐藏' : '左侧菜单已展开')
  await nextTick()
  window.dispatchEvent(new Event('resize'))
}
const userMetaText = computed(() => {
  const role = auth.user?.roleLabel || roleName(auth.user?.role) || ''
  const title = auth.user?.title || ''
  return title ? `${role} · ${title}` : role
})
const menuOpen = ref(false)
const pwdOpen = ref(false)
const pwdSaving = ref(false)
const toast = ref('')
const pwdForm = reactive({ oldPassword: '', newPassword: '', confirm: '' })

const notify = (text) => {
  toast.value = text
  setTimeout(() => (toast.value = ''), 2000)
}

// 全局提示：sr-only 状态区负责朗读，可见 toast 负责视觉反馈
const liveText = ref('')
const toastText = ref('')
let toastTimer = null
const onGlobalNotify = (event) => {
  const text = String(event.detail || '')
  liveText.value = text
  toastText.value = text
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toastText.value = '' }, 2400)
}

// 页面内 Toast 触发的纯播报通道：只更新读屏状态区，不再弹可见 toast，避免视觉重复
const onAnnounce = (event) => {
  const text = String(event.detail || '').trim()
  if (text) liveText.value = text
}

const savePassword = async () => {
  if (pwdForm.newPassword.length < 6) {
    notify('新密码至少 6 位')
    return
  }
  if (pwdForm.newPassword !== pwdForm.confirm) {
    notify('两次输入的新密码不一致')
    return
  }
  pwdSaving.value = true
  try {
    const data = await api.changePassword({ oldPassword: pwdForm.oldPassword, newPassword: pwdForm.newPassword })
    auth.updateToken(data?.token)
    notify('密码已修改')
    pwdOpen.value = false
    Object.assign(pwdForm, { oldPassword: '', newPassword: '', confirm: '' })
  } catch (e) {
    notify(e.message)
  } finally {
    pwdSaving.value = false
  }
}
const usedPercent = computed(() => {
  const capacity = quota.value.capacity ?? quota.value.total
  if (!capacity) return 0
  return Math.min(100, Math.round(((quota.value.used || 0) / capacity) * 100))
})
const wecomText = computed(() => {
  if (wecomLoading.value) return '本企业：企微状态检测中…'
  if (wecomLoadError.value) return '本企业：企微状态获取失败'
  if (!wecom.value.configured) return '本企业：企业微信未接入'
  if (wecom.value.autoReply === 0) return '本企业：已接入 · 人工接待'
  if (!quota.value.modelConfigured) return '本企业：已接入 · AI模板接待'
  return '本企业：已接入 · AI接待中'
})
const wecomTone = computed(() => {
  if (wecomLoading.value) return 'pill-loading'
  if (wecomLoadError.value) return 'pill-warn'
  if (!wecom.value.configured) return 'pill-off'
  return wecom.value.autoReply === 0 ? 'pill-warn' : 'pill-on'
})

const roleName = (role) => auth.user?.roleLabel
  || ({ BOSS: '校长', FINANCE: '财务', SALES: '招生顾问', TEACHER: '老师', PARENT: '家长' }[role] || role)

const loadCampuses = async () => {
  try {
    const data = await api.campuses()
    campuses.value = data.items || []
    if (campusId.value && !campuses.value.some((c) => String(c.id) === campusId.value)) {
      campusId.value = ''
      localStorage.removeItem('qm_campus_id')
    }
    // 没有跨校区看数时把校区下拉默认值锁到本人校区，避免下拉停在「全部校区」但后端只给本校区
    if (!canViewAllReports.value && !campusId.value && auth.user?.campusId
        && campuses.value.some((c) => String(c.id) === String(auth.user.campusId))) {
      campusId.value = String(auth.user.campusId)
      localStorage.setItem('qm_campus_id', campusId.value)
    }
  } catch (e) { /* 校区未配置时忽略 */ }
}

const changeCampus = () => {
  if (campusId.value) localStorage.setItem('qm_campus_id', campusId.value)
  else localStorage.removeItem('qm_campus_id')
  location.reload()
}

const logout = () => {
  menuOpen.value = false
  localStorage.removeItem('qm_campus_id')
  auth.logout()
  router.push('/login')
}

// 路由变化时同步顶部板块高亮：菜单内页面直接归属；隐藏子页按别名归属；顶部待办/消息等不切板块
watch([() => route.path, () => visibleGroups.value.map((group) => group.title).join('|')], ([path]) => {
  menuOpen.value = false
  const title = boardTitleForPath(path)
  if (title) {
    activeBoardTitle.value = title
    return
  }
  if (!visibleGroups.value.some((group) => group.title === activeBoardTitle.value)) {
    activeBoardTitle.value = visibleGroups.value[0]?.title || ''
  }
}, { immediate: true })

// 角色与权限：普通角色 / 自定义角色读取自己那份菜单配置；校长 / 平台管理员全量
const loadPermissionMenus = async () => {
  if (isFullAccessRole.value) {
    permissionMenus.value = []
    return
  }
  try {
    const data = await permissionApi.get()
    const menus = Array.isArray(data?.menus) ? data.menus : []
    permissionMenus.value = menus
    // 同步到本地登录信息，路由守卫按同一份菜单判断直达链接
    if (auth.user) {
      auth.user = { ...auth.user, menus }
      localStorage.setItem('qm_user', JSON.stringify(auth.user))
    }
  } catch (e) {
    permissionMenus.value = Array.isArray(auth.user?.menus) ? [...auth.user.menus] : []
  }
}

// 企微未读：侧栏入口与招生顾问顶栏共用 /api/wecom/unread-summary，
// 20 秒轮询 + 聚焦刷新；同标签页内由企微页事件即时同步，跨标签页由企微页 BroadcastChannel 广播
const loadWecomUnread = async () => {
  if (!canSeePath('/pc/wecom')) {
    wecomUnread.value = 0
    return
  }
  try {
    const data = await api.wecomUnreadSummary()
    wecomUnread.value = Number(data?.total || 0)
  } catch (e) {
    /* 企微未接入时忽略 */
  }
}
const onWecomUnread = (event) => {
  const total = Number(event.detail)
  if (!Number.isNaN(total)) wecomUnread.value = total
}
const onWecomFocus = () => {
  if (document.visibilityState === 'visible') loadWecomUnread()
}

onMounted(async () => {
  window.addEventListener('qm-notify', onGlobalNotify)
  window.addEventListener('qm-announce', onAnnounce)
  window.addEventListener('qm-theme-change', onThemeChange)
  try {
    await auth.refresh()
  } catch (e) { /* 忽略身份刷新失败 */ }
  await loadPermissionMenus()
  if (campusSwitcher.value) {
    await loadCampuses()
  }
  try {
    quota.value = await api.quota()
    const dashboard = await api.dashboard()
    pending.value = dashboard.checkin?.pending || 0
  } catch (e) {
    /* 忽略顶部信息加载失败 */
  }
  try {
    if (canSeeTodos.value) {
      // 待办与消息共用 /api/workbench/summary，与待办 Tab、工作台卡、移动底栏同一份数字
      const summary = await api.workbenchSummary()
      todoPending.value = summary?.todo?.total || 0
      messageUnread.value = summary?.message?.unread || 0
    }
  } catch (e) {
    /* 汇总加载失败时只隐藏角标 */
  }
  try {
    const featureData = await api.features()
    features.value = featureData?.flags || {}
  } catch (e) {
    /* 套餐开关加载失败时按全部显示，避免误藏菜单 */
  }
  if (wecomManage.value) {
    try {
      wecom.value = (await api.wecomConfig()) || {}
    } catch (e) {
      wecomLoadError.value = true
    }
  }
  wecomLoading.value = false
  await loadWecomUnread()
  window.addEventListener('qm-wecom-unread', onWecomUnread)
  window.addEventListener('focus', onWecomFocus)
  document.addEventListener('visibilitychange', onWecomFocus)
  wecomTimer = setInterval(loadWecomUnread, 20000)
})

// 从待办 / 审批 / 消息页回到其它页时刷新顶栏角标，避免数字停在旧值
watch(() => route.path, async (path) => {
  if (!canSeeTodos.value) return
  if (['/pc/todos', '/pc/approvals', '/pc/message-center'].includes(path)) {
    try {
      const summary = await api.workbenchSummary()
      todoPending.value = summary?.todo?.total || 0
      messageUnread.value = summary?.message?.unread || 0
    } catch (e) {
      /* 忽略汇总刷新失败 */
    }
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('qm-notify', onGlobalNotify)
  window.removeEventListener('qm-announce', onAnnounce)
  window.removeEventListener('qm-theme-change', onThemeChange)
  window.removeEventListener('qm-wecom-unread', onWecomUnread)
  window.removeEventListener('focus', onWecomFocus)
  document.removeEventListener('visibilitychange', onWecomFocus)
  if (wecomTimer) clearInterval(wecomTimer)
  clearTimeout(toastTimer)
})
</script>

<style scoped>
.shell { display: flex; flex-direction: column; min-height: 100vh; }
.topbar { position: sticky; top: 0; z-index: 50; display: flex; align-items: center; justify-content: space-between; gap: 14px; flex-wrap: wrap; row-gap: 8px; min-height: 58px; padding: 8px 20px; background: var(--c-surface); border-bottom: 1px solid var(--c-border); }
.topbar-left { display: flex; align-items: center; gap: 14px; min-width: 0; flex: 1 1 560px; }
.topbar-brand { flex: none; padding: 0 !important; border: 0 !important; gap: 9px !important; }
.topbar .brand { padding: 0 !important; border: 0 !important; margin: 0 !important; }
.brand { display: flex; align-items: center; gap: 11px; padding: 0 4px 18px; border-bottom: 1px solid rgba(255,255,255,.09); }
.seal { width: 38px; height: 38px; border: 1.4px solid var(--seal-border); color: var(--seal-accent); border-radius: var(--r-sm); display: grid; place-items: center; font-family: var(--kai); font-size: 15px; letter-spacing: 2px; transform: rotate(-4deg); }
.brand b { display: block; font-family: var(--kai); font-size: 18px; letter-spacing: 2px; color: var(--on-dark); }
.brand span { font-size: 10.5px; color: var(--sidebar-muted); }
.brand-copy { display: flex; flex-direction: column; line-height: 1.25; min-width: 0; }
.topbar .brand b { font-family: var(--kai); font-size: 16px; letter-spacing: 1px; color: var(--c-text); }
.topbar .brand-copy span { font-size: 10.5px; color: var(--c-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 150px; }
.board-tabs { display: flex; align-items: center; gap: 3px; padding: 3px; border-radius: 10px; background: var(--c-surface-2); min-width: 0; overflow-x: auto; scrollbar-width: none; }
.board-tabs::-webkit-scrollbar { display: none; }
.board-tab { border: 0; background: transparent; padding: 6px 11px; border-radius: 8px; font-size: 12.5px; font-weight: 500; color: var(--c-text-2); white-space: nowrap; cursor: pointer; transition: background .16s, color .16s; }
.board-tab:hover { color: var(--c-text); background: var(--c-surface); }
.board-tab.on { background: var(--c-surface); color: var(--c-accent); font-weight: 600; box-shadow: var(--shadow-1); }
.board-tab:focus-visible { outline: 2px solid var(--c-accent); outline-offset: 2px; }
.topbar-actions { flex-wrap: wrap; justify-content: flex-end; min-width: 0; row-gap: 8px; align-items: center; }
.shell-body { display: flex; flex: 1; min-height: 0; }
.side { width: 240px; flex: none; background: var(--pine-deep); color: var(--sidebar-text); padding: 16px 14px 18px; display: flex; flex-direction: column; position: sticky; top: 58px; height: calc(100vh - 58px); align-self: flex-start; }
.side-board { padding: 2px 6px 12px; border-bottom: 1px solid var(--sidebar-border); margin-bottom: 4px; }
.side-eyebrow { display: block; font-size: 10px; letter-spacing: .08em; color: var(--sidebar-muted); margin-bottom: 3px; }
.side-board b { display: block; font-family: var(--kai); font-size: 18px; letter-spacing: 1px; color: var(--sidebar-text); line-height: 1.4; }
.nav { margin-top: 8px; display: flex; flex-direction: column; gap: 2px; flex: 1; overflow-y: auto; }
.nav-search { padding: 10px 2px 6px; }
.nav-search .input { height: 32px; font-size: 12px; background: var(--sidebar-input-bg); border-color: var(--sidebar-input-border); color: var(--sidebar-text); }
.nav-search .input::placeholder { color: var(--sidebar-muted); }
.nav-result-label { padding: 6px 8px 8px; font-size: 10.5px; color: var(--sidebar-muted); }
.nav-empty { padding: 12px 10px; color: var(--sidebar-muted) !important; }
.nav-item-wrap { position: relative; }
.nav-item-wrap .nav-item { padding-right: 30px; }
.nav-item-wrap .nav-item > span:not(.nav-meta) { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.nav-item { display: flex; align-items: center; gap: 10px; min-height: 34px; padding: 9px 11px; border-radius: var(--r-sm); font-size: 13.5px; color: var(--sidebar-item); transition: .16s; position: relative; }
.nav-item:hover { background: rgba(255,255,255,.06); color: #fff; }
.nav-item.on { background: var(--pine-hover); color: #fff; font-weight: 600; }
/* 用户自行置顶：悬停/聚焦/已置顶时显示星标按钮 */
.nav-pin { position: absolute; right: 4px; top: 50%; transform: translateY(-50%); width: 24px; height: 24px; display: grid; place-items: center; padding: 0; border: 0; border-radius: 6px; background: transparent; color: var(--sidebar-muted); font-size: 13px; line-height: 1; cursor: pointer; opacity: .45; transition: .16s; }
.nav-item-wrap:hover .nav-pin, .nav-item-wrap:focus-within .nav-pin, .nav-pin.active { opacity: 1; }
.nav-pin:hover { background: rgba(255,255,255,.1); color: #F5D79B; }
.nav-pin.active { color: #F5D79B; }
.nav-pin:focus-visible { outline: 2px solid #F5D79B; outline-offset: 1px; }
.nav-board-tag { margin-left: auto; font-style: normal; font-size: 10px; padding: 1px 6px; border-radius: 999px; background: var(--sidebar-input-bg); color: var(--sidebar-muted); white-space: nowrap; max-width: 132px; overflow: hidden; text-overflow: ellipsis; }
.nav-dot { margin-left: auto; background: var(--cinnabar); color: #fff; font-size: 10px; border-radius: 999px; padding: 0 6px; font-style: normal; }
.nav-item .nav-board-tag + .nav-dot { margin-left: 4px; }
.nav-meta { margin-left: auto; display: inline-flex; align-items: center; gap: 4px; flex: 0 1 auto; min-width: 0; max-width: 112px; }
.nav-meta .nav-board-tag, .nav-meta .nav-dot { margin-left: 0; }
.nav-meta .nav-board-tag { max-width: 100%; }
/* 左侧二级分组头：弱化展示，可折叠；当前路由所在分组强制展开 */
.nav-section-head { margin-top: 8px; }
.nav-section-head:first-child { margin-top: 0; }
.nav-section-btn {
  width: 100%; display: flex; align-items: center; justify-content: space-between; gap: 6px;
  border: 0; background: transparent; padding: 5px 8px; border-radius: 6px;
  font-size: 10.5px; letter-spacing: .06em; color: inherit; opacity: .62; cursor: pointer;
}
.nav-section-btn:hover { opacity: .9; background: rgba(128, 128, 128, .08); }
.nav-section-btn:disabled { cursor: default; }
.nav-section-btn:disabled:hover { background: transparent; opacity: .62; }
.nav-section-caret {
  width: 6px; height: 6px; flex: none; border-right: 1.5px solid currentColor; border-bottom: 1.5px solid currentColor;
  transform: rotate(45deg); transition: transform .16s ease; margin-right: 2px;
}
.nav-section-caret.collapsed { transform: rotate(-45deg); }
/* 招生顾问顶栏的企微未读数：跟在文案后面，不改变 pill 高度 */
.pill-badge { font-style: normal; background: var(--cinnabar); color: #fff; font-size: 10px; line-height: 15px; border-radius: 999px; padding: 0 5px; }
.side-foot { border-top: 1px solid rgba(255,255,255,.09); padding-top: 14px; }
.quota { background: rgba(255,255,255,.05); border-radius: var(--r-sm); padding: 10px 12px; margin-bottom: 12px; }
/* 深松绿底上提高积分说明文字对比度（var(--sidebar-muted) 对比度 ≥ 4.5:1），字号同步提到 12.5px */
.quota .small { color: var(--sidebar-muted); font-size: 12.5px; }
.quota .progress { background: rgba(255,255,255,.12); }
.user-card { display: flex; flex-direction: column; gap: 8px; }
.user-row { display: flex; align-items: center; gap: 9px; min-width: 0; }
.user-row .meta { flex: 1; min-width: 0; }
.user-row .meta b { display: block; font-size: 13px; line-height: 1.45; color: var(--on-dark); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.user-row .meta span { font-size: 10.5px; line-height: 1.45; color: var(--sidebar-muted); display: block; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.user-actions { display: flex; gap: 6px; }
.user-actions .btn { flex: 1; min-width: 0; justify-content: center; gap: 4px; padding: 0 6px; color: var(--sidebar-item); border-color: rgba(255,255,255,.18); background: transparent; }
.side-toggle { display: inline-flex; align-items: center; justify-content: center; width: 32px; height: 32px; flex: none; border: 1px solid var(--line-2); border-radius: 8px; background: #fff; color: var(--ink-2); cursor: pointer; transition: .16s; }
.side-toggle:hover { border-color: var(--pine); color: var(--pine-deep); background: #F7FBF8; }
.side-toggle:focus-visible { outline: 2px solid var(--pine); outline-offset: 2px; }
.side-toggle.collapsed svg { transform: scaleX(-1); }
.shell.side-collapsed .side { display: none; }
.main { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.org-context-tag, .platform-console-chip { max-width: 22vw; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.platform-console-chip { background: #3b2a12; color: #F5D79B; border: 1px solid #8a6a2f; font-weight: 600; }
.platform-brand-sub { color: #B8862F !important; font-weight: 600; }
/* 平台控制台使用独立视觉皮肤：与机构视图明显区分，避免误以为在修改当前机构 */
.shell.platform-console .topbar { background: #FBF4E2; border-bottom-color: #C99A3E; box-shadow: inset 0 -3px 0 #C99A3E; }
.shell.platform-console .side { background: #2b2114; }
.shell.platform-console .side-board { border-bottom-color: rgba(245, 215, 155, .25); }
.shell.platform-console .main { background: #FDFBF6; }
.status-pill { display: inline-flex; align-items: center; gap: 7px; min-height: 32px; padding: 0 14px; border-radius: 999px; font-size: 12.5px; border: 1px solid var(--line-2); background: #fff; color: var(--ink-2); white-space: nowrap; transition: .16s; }
.status-pill i { width: 7px; height: 7px; border-radius: 50%; background: var(--ink-3); flex: none; }
.status-pill.pill-on { border-color: #CFE0D6; background: #F7FBF8; color: var(--pine); }
.status-pill.pill-on i { background: var(--jade); box-shadow: 0 0 0 3px rgba(46,125,91,.16); }
.status-pill.pill-warn { border-color: var(--info-border); background: #FDF9F0; color: var(--amber); }
.status-pill.pill-warn i { background: var(--amber); }
.status-pill.pill-off i { background: var(--ink-3); }
.status-pill.pill-loading { border-style: dashed; background: #F7F7F4; color: var(--ink-3); }
.status-pill.pill-loading i { background: var(--ink-3); animation: pillPulse 1.1s ease-in-out infinite; }
@keyframes pillPulse { 0%, 100% { opacity: .35; } 50% { opacity: 1; } }
@media (prefers-reduced-motion: reduce) { .status-pill.pill-loading i { animation: none; } }
.status-pill:hover { border-color: var(--pine); }
/* 顶栏固定入口：待办 / 消息（唯一入口，不再重复出现在左侧菜单） */
.top-action { position: relative; display: inline-flex; align-items: center; gap: 6px; height: 32px; padding: 0 11px; border-radius: 8px; border: 1px solid var(--line-2); background: #fff; color: var(--ink-2); font-size: 12.5px; white-space: nowrap; transition: .16s; }
.top-action:hover { border-color: var(--pine); color: var(--pine-deep); background: #F7FBF8; }
/* 顶栏换肤按钮沿用 top-action 的尺寸与 hover，仅补齐 button 的字体与焦点样式 */
.theme-toggle { font-family: inherit; cursor: pointer; }
.theme-toggle:focus-visible { outline: 2px solid var(--pine); outline-offset: 2px; }
.top-action-badge { position: absolute; top: -7px; right: -7px; min-width: 17px; height: 17px; padding: 0 4px; border-radius: var(--r-sm); background: var(--cinnabar); color: #fff; font-size: 10.5px; font-style: normal; line-height: 17px; text-align: center; }
.menu-btn { display: none; flex-direction: column; align-items: center; justify-content: center; gap: 4px; width: 36px; height: 34px; border: 1px solid var(--line-2); background: #fff; border-radius: var(--r-sm); flex: none; cursor: pointer; }
.campus-select { height: 30px; border-radius: 999px; border: 1px solid var(--line-2); background: #fff; font-size: 12.5px; color: var(--pine-deep); padding: 0 8px; max-width: 160px; }
.menu-btn i { width: 15px; height: 1.6px; background: var(--pine-deep); border-radius: 2px; }
.nav-mask { position: fixed; inset: 0; background: rgba(18, 36, 32, .42); z-index: 80; display: flex; }
.nav-panel { width: min(310px, 86vw); height: 100%; background: var(--pine-deep); padding: 18px 16px 22px; display: flex; flex-direction: column; overflow-y: auto; }
.nav-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; border-bottom: 1px solid rgba(255,255,255,.09); padding-bottom: 14px; }
.nav-close { color: var(--sidebar-item); border-color: rgba(255,255,255,.18); background: transparent; }
.drawer-board-tabs { display: flex; flex-wrap: wrap; gap: 5px; padding: 12px 0 2px; }
.drawer-board-tab { border: 0; border-radius: 8px; padding: 6px 10px; background: var(--sidebar-input-bg); color: var(--sidebar-item); font-size: 12px; cursor: pointer; }
.drawer-board-tab.on { background: var(--sidebar-active-bg); color: var(--sidebar-text); font-weight: 600; box-shadow: inset 0 0 0 1px var(--sidebar-btn-border); }
.drawer-search { padding: 6px 0 2px; }
.drawer-board-name { display: flex; align-items: baseline; justify-content: space-between; padding: 10px 4px 4px; font-size: 10.5px; color: var(--sidebar-muted); }
.drawer-board-name b { font-family: var(--kai); font-size: 16px; color: var(--sidebar-text); }
.nav-panel .nav { margin-top: 4px; }
@media (max-width: 1180px) {
  .topbar-left { flex: 1 1 100%; }
  .topbar-actions { width: 100%; justify-content: flex-start; }
}
@media (max-width: 980px) {
  .top-action-text { display: none; }
  .top-action { padding: 0 9px; }
  .side { display: none; }
  .side-toggle { display: none; }
  .menu-btn { display: inline-flex; }
  .topbar { padding: 8px 14px; gap: 10px; flex-wrap: nowrap; }
  .topbar-left { flex: 1 1 auto; flex-wrap: nowrap; gap: 10px; }
  .board-tabs { display: none; }
  .topbar-actions { width: auto; flex-wrap: nowrap; justify-content: flex-end; min-width: 0; }
  .org-context-tag, .platform-console-chip { max-width: 36vw; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
}
@media (max-width: 700px) {
  .today, .status-pill, .org-context-tag { display: none; }
  .platform-console-chip { font-size: 10.5px; padding: 0 6px; max-width: 40vw; }
  .topbar { padding: 8px 12px; }
  .topbar .brand-copy span { display: none; }
  .campus-select { max-width: 110px; }
}
</style>
