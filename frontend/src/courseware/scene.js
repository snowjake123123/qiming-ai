import { api } from '../api'

/**
 * 课件场景 v2 前端工具：主题、页面模板、学科工具、元素工厂与统一 URL 解析。
 * 与后端 CoursewareScene / CoursewareSceneRenderer 使用同一套字段约定：
 * 坐标百分比（0-100）、字号 cqw、颜色 #RRGGBB。
 */

export const THEMES = [
  { key: 'classroom', name: '课堂绿', bg: ['#F7F5EE', '#E8F0EC'], accent: '#2C6E5A', title: '#1F2D27', text: '#33413B', soft: '#FFFFFF' },
  { key: 'forest', name: '森林', bg: ['#F1F7F2', '#DDEBE1'], accent: '#2C6E5A', title: '#1F3A2E', text: '#33463C', soft: '#FFFFFF' },
  { key: 'ink', name: '书墨', bg: ['#F5F3EE', '#E8E2D6'], accent: '#9A3F2B', title: '#2A2520', text: '#4A423A', soft: '#FFFDF8' },
  { key: 'ocean', name: '海洋', bg: ['#F0F7FB', '#DCEBF5'], accent: '#2563EB', title: '#12304A', text: '#33506A', soft: '#FFFFFF' },
  { key: 'sunrise', name: '暖阳', bg: ['#FFF8EC', '#FDEBD0'], accent: '#D97706', title: '#4A2E12', text: '#5C4632', soft: '#FFFFFF' },
  { key: 'night', name: '夜读', bg: ['#141D24', '#1E2C36'], accent: '#5EEAD4', title: '#F2F7F4', text: '#CBD9D3', soft: '#1B2A33' }
]

export const THEME_MAP = Object.fromEntries(THEMES.map((t) => [t.key, t]))

export const themeOf = (key) => THEME_MAP[key] || THEMES[0]

export const uid = (prefix = 'el') => `${prefix}-${Math.random().toString(36).slice(2, 10)}`

export const clone = (value) => JSON.parse(JSON.stringify(value))

export const clamp = (value, min, max) => Math.max(min, Math.min(max, value))

export const round1 = (value) => Math.round((Number(value) || 0) * 10) / 10

export const ELEMENT_TYPE_NAME = {
  text: '文字', image: '图片', shape: '形状', line: '线条', highlight: '高亮', mask: '遮罩',
  audio: '音频', video: '视频', quiz: '测验'
}

export const SHAPE_OPTIONS = [
  { key: 'rect', name: '矩形' },
  { key: 'roundRect', name: '圆角矩形' },
  { key: 'ellipse', name: '椭圆' },
  { key: 'triangle', name: '三角形' },
  { key: 'diamond', name: '菱形' },
  { key: 'arrow', name: '箭头' },
  { key: 'star', name: '星形' },
  { key: 'bubble', name: '气泡' },
  { key: 'hexagon', name: '六边形' }
]

export const OVERLAY_PRESETS = [
  { name: '黑底白字', color: '#FFFFFF', bg: '#0F172A', bold: false },
  { name: '白底黑字', color: '#111827', bg: '#FFFFFF', bold: false },
  { name: '重点红字', color: '#DC2626', bg: '', bold: true },
  { name: '高亮黄底', color: '#111827', bg: '#FDE68A', bold: true },
  { name: '品牌绿底', color: '#FFFFFF', bg: '#2C6E5A', bold: false }
]

export function baseElement(type, patch = {}) {
  return {
    id: uid(),
    type,
    name: '',
    x: 10, y: 10, w: 30, h: 10,
    rotate: 0, opacity: 1, z: 10,
    locked: false, visible: true,
    text: '', fontSize: 3.2, color: '#1F2D27', bg: '',
    bold: false, italic: false, underline: false,
    align: 'left', valign: 'top', lineHeight: 1.35, fontFamily: '', shadow: false,
    shape: 'rect', fill: '#2C6E5A', stroke: '', strokeWidth: 0, radius: 0,
    assetId: null, mediaRef: null, fit: 'contain', mime: '', label: '',
    question: '', options: [], answer: 0, explain: '', multiple: false,
    ...patch
  }
}

export const newText = (patch = {}) => baseElement('text', { name: '文字', text: '点击输入文字', w: 40, h: 10, ...patch })
export const newShape = (patch = {}) => baseElement('shape', { name: '形状', shape: 'roundRect', fill: '#2C6E5A', w: 22, h: 14, ...patch })
export const newLine = (patch = {}) => baseElement('line', { name: '线条', stroke: '#1F2D27', strokeWidth: 3, w: 26, h: 1, ...patch })
export const newHighlight = (patch = {}) => baseElement('highlight', { name: '高亮', fill: '#FDE68A', w: 26, h: 5, ...patch })
export const newMask = (patch = {}) => baseElement('mask', { name: '遮罩', fill: '#0B1114', opacity: 0.55, w: 40, h: 24, ...patch })
export const newImage = (patch = {}) => baseElement('image', { name: '图片', fit: 'contain', w: 34, h: 38, ...patch })
export const newMedia = (type, patch = {}) => baseElement(type, {
  name: type === 'audio' ? '音频' : '视频', label: '', w: type === 'audio' ? 34 : 42, h: type === 'audio' ? 9 : 34, ...patch
})
export const newQuiz = (patch = {}) => baseElement('quiz', {
  name: '互动测验',
  w: 84, h: 46, x: 8, y: 28,
  fontSize: 2.4,
  question: '下面哪一项最符合本页重点？',
  options: ['选项 A', '选项 B', '选项 C', '选项 D'],
  answer: 0,
  explain: '在课堂上请学生先独立思考，再点击选项验证。',
  ...patch
})

export function makePage(patch = {}) {
  return {
    id: uid('pg'),
    layout: 'blank',
    background: { type: 'gradient', color: '#F7F5EE', color2: '#E8F0EC', angle: '135' },
    elements: [],
    ...patch
  }
}

function gradientPage(theme) {
  return makePage({
    background: { type: 'gradient', color: theme.bg[0], color2: theme.bg[1], angle: '135' }
  })
}

function accentBar(theme, z = 1) {
  return newShape({ name: '装饰条', shape: 'rect', x: 0, y: 0, w: 1.4, h: 100, fill: theme.accent, z })
}

function pageTitle(text, theme, patch = {}) {
  return newText({ name: '标题', text, x: 8, y: 9, w: 84, h: 12, fontSize: 5.0, bold: true, color: theme.title, valign: 'middle', z: 3, ...patch })
}

function titleLine(theme) {
  return newShape({ name: '标题装饰线', shape: 'roundRect', x: 8, y: 23, w: 7, h: 0.9, fill: theme.accent, z: 3 })
}

export const TEMPLATES = [
  {
    key: 'title', name: '封面页', desc: '大标题 + 副标题',
    build: (theme) => {
      const page = gradientPage(theme)
      page.layout = 'title'
      page.elements = [
        accentBar(theme),
        newShape({ name: '封面圆环', shape: 'ellipse', x: 72, y: 12, w: 22, h: 38, fill: theme.accent, opacity: 0.12, z: 1 }),
        newText({ name: '标题', text: '在这里输入课件标题', x: 8, y: 27, w: 84, h: 17, fontSize: 6.2, bold: true, color: theme.title, valign: 'middle', z: 3 }),
        newText({ name: '副标题', text: '副标题 · 学科 · 班级', x: 8, y: 47, w: 72, h: 8, fontSize: 2.9, color: theme.text, z: 3 }),
        newShape({ name: '装饰短线', shape: 'roundRect', x: 8, y: 61, w: 11, h: 0.9, fill: theme.accent, z: 3 }),
        newText({ name: '落款', text: '启明AI · 课堂课件', x: 8, y: 82, w: 50, h: 6, fontSize: 2.1, color: theme.text, opacity: 0.7, z: 3 })
      ]
      return page
    }
  },
  {
    key: 'bullets', name: '要点讲解', desc: '标题 + 分条要点',
    build: (theme) => {
      const page = gradientPage(theme)
      page.layout = 'bullets'
      page.elements = [
        accentBar(theme),
        pageTitle('本页标题', theme),
        titleLine(theme),
        newText({
          name: '要点', x: 8, y: 29, w: 84, h: 60, fontSize: 3.1, color: theme.text, lineHeight: 1.8, z: 3,
          text: '1. 输入第一个讲解要点\n2. 输入第二个讲解要点\n3. 输入第三个讲解要点\n4. 留一条互动提问'
        })
      ]
      return page
    }
  },
  {
    key: 'two-col', name: '双栏对比', desc: '左右两块内容对照',
    build: (theme) => {
      const page = gradientPage(theme)
      page.layout = 'two-col'
      page.elements = [
        accentBar(theme),
        pageTitle('双栏对比', theme),
        titleLine(theme),
        newShape({ name: '左卡片', shape: 'roundRect', x: 6, y: 28, w: 42, h: 62, fill: theme.soft, opacity: 0.82, z: 2 }),
        newShape({ name: '右卡片', shape: 'roundRect', x: 52, y: 28, w: 42, h: 62, fill: theme.soft, opacity: 0.82, z: 2 }),
        newText({ name: '左栏标题', text: '左边观点', x: 10, y: 32, w: 34, h: 8, fontSize: 3.3, bold: true, color: theme.accent, z: 3 }),
        newText({ name: '左栏内容', text: '在这里输入左侧要点\n• 要点一\n• 要点二', x: 10, y: 42, w: 34, h: 42, fontSize: 2.7, color: theme.text, lineHeight: 1.7, z: 3 }),
        newText({ name: '右栏标题', text: '右边观点', x: 56, y: 32, w: 34, h: 8, fontSize: 3.3, bold: true, color: theme.accent, z: 3 }),
        newText({ name: '右栏内容', text: '在这里输入右侧要点\n• 要点一\n• 要点二', x: 56, y: 42, w: 34, h: 42, fontSize: 2.7, color: theme.text, lineHeight: 1.7, z: 3 })
      ]
      return page
    }
  },
  {
    key: 'image-text', name: '图文页', desc: '左图右文 / 可替换图片',
    build: (theme) => {
      const page = gradientPage(theme)
      page.layout = 'image-text'
      page.elements = [
        accentBar(theme),
        pageTitle('图文讲解', theme),
        titleLine(theme),
        newShape({ name: '图片占位', shape: 'roundRect', x: 6, y: 29, w: 42, h: 60, fill: theme.soft, stroke: theme.accent, strokeWidth: 2, opacity: 0.9, z: 2 }),
        newText({ name: '占位提示', text: '从右侧「素材」插入图片\n并调整到本区域', x: 10, y: 52, w: 34, h: 12, fontSize: 2.2, color: theme.text, align: 'center', valign: 'middle', z: 3 }),
        newText({ name: '右侧要点', text: '1. 输入观察要点\n2. 输入知识讲解\n3. 输入课堂提问', x: 53, y: 31, w: 41, h: 56, fontSize: 2.9, color: theme.text, lineHeight: 1.75, z: 3 })
      ]
      return page
    }
  },
  {
    key: 'quiz', name: '互动练习', desc: '单选测验 + 即时反馈',
    build: (theme) => {
      const page = gradientPage(theme)
      page.layout = 'quiz'
      page.elements = [
        accentBar(theme),
        pageTitle('随堂练习', theme),
        newQuiz({
          x: 6, y: 27, w: 88, h: 66, fontSize: 2.5,
          question: '下面哪一项最符合本页重点？',
          options: ['选项 A：输入第一个备选答案', '选项 B：输入第二个备选答案', '选项 C：输入第三个备选答案', '选项 D：输入第四个备选答案'],
          answer: 0,
          explain: '输入答案解析，学生作答后显示。'
        })
      ]
      return page
    }
  },
  {
    key: 'section', name: '章节过渡', desc: '大序号 + 章节标题',
    build: (theme) => {
      const page = gradientPage(theme)
      page.layout = 'section'
      page.elements = [
        accentBar(theme),
        newText({ name: '章节序号', text: '01', x: 7, y: 15, w: 36, h: 28, fontSize: 13, bold: true, color: theme.accent, opacity: 0.28, valign: 'middle', z: 2 }),
        newText({ name: '章节标题', text: '章节标题', x: 8, y: 43, w: 84, h: 14, fontSize: 6.0, bold: true, color: theme.title, valign: 'middle', z: 3 }),
        newText({ name: '章节说明', text: '用一句话说明本章节要解决的问题', x: 8, y: 60, w: 74, h: 8, fontSize: 2.7, color: theme.text, z: 3 }),
        newShape({ name: '装饰短线', shape: 'roundRect', x: 8, y: 72, w: 12, h: 0.9, fill: theme.accent, z: 3 })
      ]
      return page
    }
  },
  {
    key: 'summary', name: '课堂小结', desc: '回顾重点 + 课后任务',
    build: (theme) => {
      const page = gradientPage(theme)
      page.layout = 'summary'
      page.elements = [
        accentBar(theme),
        pageTitle('课堂小结', theme),
        titleLine(theme),
        newText({
          name: '小结内容', x: 8, y: 29, w: 84, h: 44, fontSize: 3.0, color: theme.text, lineHeight: 1.85, z: 3,
          text: '今天我们学习了：……\n重点要记住：……\n容易出错的地方：……'
        }),
        newShape({ name: '作业条', shape: 'roundRect', x: 8, y: 77, w: 84, h: 11, fill: theme.accent, opacity: 0.92, z: 2 }),
        newText({ name: '课后任务', text: '课后任务：完成练习并复习本课重点', x: 11, y: 77, w: 78, h: 11, fontSize: 2.5, bold: true, color: '#FFFFFF', valign: 'middle', z: 3 })
      ]
      return page
    }
  },
  {
    key: 'blank', name: '空白页', desc: '自由排版，从零开始',
    build: (theme) => {
      const page = gradientPage(theme)
      page.layout = 'blank'
      page.elements = [accentBar(theme)]
      return page
    }
  }
]

export const TEMPLATE_MAP = Object.fromEntries(TEMPLATES.map((t) => [t.key, t]))

export function buildTemplatePage(key, themeKey) {
  const template = TEMPLATE_MAP[key] || TEMPLATE_MAP.bullets
  return template.build(themeOf(themeKey))
}

function toolText(text, patch = {}) {
  return newText({ text, fontSize: 2.8, ...patch })
}

/**
 * 学科工具：返回要插入当前页的元素数组，覆盖常用学科板书场景。
 */
export const SUBJECT_TOOLS = [
  {
    key: 'tianzige', name: '田字格', desc: '语文 / 书法书写练习',
    build: (theme) => {
      const els = [
        toolText('田字格 · 书写练习', { x: 10, y: 9, w: 60, h: 8, fontSize: 3.6, bold: true, color: theme.title, z: 20 })
      ]
      const squares = [{ x: 12, y: 24 }, { x: 34, y: 24 }, { x: 56, y: 24 }]
      squares.forEach((pos, idx) => {
        const w = 17
        const h = w * (16 / 9)
        els.push(newShape({ name: `田字格${idx + 1}`, shape: 'rect', x: pos.x, y: pos.y, w, h, fill: '', stroke: '#9A3F2B', strokeWidth: 3, z: 21 }))
        els.push(newLine({ name: '田字格竖线', x: pos.x + w / 2, y: pos.y, w: h, h: 0.8, stroke: '#C0846F', strokeWidth: 1.5, rotate: 90, z: 22 }))
        els.push(newLine({ name: '田字格横线', x: pos.x, y: pos.y + h / 2, w, h: 0.8, stroke: '#C0846F', strokeWidth: 1.5, z: 22 }))
      })
      return els
    }
  },
  {
    key: 'fourline', name: '四线三格', desc: '英语字母 / 单词书写',
    build: (theme) => {
      const els = [
        toolText('四线三格 · 英文书写', { x: 10, y: 9, w: 60, h: 8, fontSize: 3.6, bold: true, color: theme.title, z: 20 })
      ]
      ;[32, 42, 52, 62].forEach((y, idx) => {
        els.push(newLine({ name: `四线格${idx + 1}`, x: 10, y, w: 80, h: 0.8, stroke: idx === 0 || idx === 3 ? '#2563EB' : '#93C5FD', strokeWidth: 1.6, z: 21 }))
      })
      els.push(toolText('Aa  Bb  Cc', { x: 12, y: 35, w: 60, h: 16, fontSize: 5.4, bold: true, color: '#2563EB', z: 22 }))
      return els
    }
  },
  {
    key: 'coordinate', name: '平面坐标系', desc: '数学函数 / 几何作图',
    build: (theme) => {
      const els = [
        toolText('平面直角坐标系', { x: 10, y: 9, w: 60, h: 8, fontSize: 3.6, bold: true, color: theme.title, z: 20 }),
        newLine({ name: 'x轴', x: 12, y: 68, w: 76, h: 0.8, stroke: '#1F2D27', strokeWidth: 2.4, z: 21 }),
        newLine({ name: 'y轴', x: 34.5, y: 40, w: 29, h: 0.8, stroke: '#1F2D27', strokeWidth: 2.4, rotate: 90, z: 21 }),
        toolText('x', { x: 86, y: 65, w: 5, h: 6, fontSize: 2.8, italic: true, color: '#1F2D27', z: 22 }),
        toolText('y', { x: 48, y: 15, w: 5, h: 6, fontSize: 2.8, italic: true, color: '#1F2D27', z: 22 }),
        toolText('O', { x: 46, y: 69, w: 5, h: 6, fontSize: 2.4, color: '#1F2D27', z: 22 })
      ]
      for (let i = 1; i <= 3; i++) {
        els.push(toolText(String(i), { x: 50 + i * 8, y: 69, w: 5, h: 6, fontSize: 2.0, color: '#64748B', z: 22 }))
        els.push(toolText(String(i), { x: 45, y: 68 - i * 10, w: 5, h: 6, fontSize: 2.0, color: '#64748B', align: 'right', z: 22 }))
      }
      return els
    }
  },
  {
    key: 'fraction', name: '分数 / 公式条', desc: '数学算式与公式展示',
    build: (theme) => {
      return [
        toolText('分数与公式', { x: 10, y: 9, w: 60, h: 8, fontSize: 3.6, bold: true, color: theme.title, z: 20 }),
        toolText('1/2 + 1/3 = ?', { x: 14, y: 28, w: 60, h: 16, fontSize: 5.2, bold: true, color: theme.accent, z: 22 }),
        newShape({ name: '分数条', shape: 'roundRect', x: 14, y: 48, w: 48, h: 6, fill: '#FFFFFF', stroke: theme.accent, strokeWidth: 2, z: 21 }),
        newShape({ name: '已填分数', shape: 'roundRect', x: 14, y: 48, w: 24, h: 6, fill: theme.accent, opacity: 0.85, z: 22 }),
        toolText('通分 → 计算 → 约分 → 检查', { x: 14, y: 60, w: 72, h: 8, fontSize: 2.8, color: theme.text, z: 22 })
      ]
    }
  },
  {
    key: 'wordcard', name: '单词卡', desc: '英语词汇 / 双语卡片',
    build: (theme) => {
      const words = [
        { en: 'apple', cn: '苹果' },
        { en: 'banana', cn: '香蕉' },
        { en: 'orange', cn: '橙子' }
      ]
      const els = [toolText('单词卡 · Word Cards', { x: 10, y: 9, w: 70, h: 8, fontSize: 3.6, bold: true, color: theme.title, z: 20 })]
      words.forEach((w, idx) => {
        const x = 10 + idx * 28
        els.push(newShape({ name: `单词卡${idx + 1}`, shape: 'roundRect', x, y: 28, w: 24, h: 40, fill: theme.soft, stroke: theme.accent, strokeWidth: 2, opacity: 0.95, z: 21 }))
        els.push(toolText(w.en, { x, y: 36, w: 24, h: 10, fontSize: 4.0, bold: true, color: theme.accent, align: 'center', valign: 'middle', z: 22 }))
        els.push(toolText(w.cn, { x, y: 48, w: 24, h: 8, fontSize: 2.8, color: theme.text, align: 'center', valign: 'middle', z: 22 }))
      })
      return els
    }
  },
  {
    key: 'timer', name: '课堂计时', desc: '活动倒计时 / 限时练习',
    build: (theme) => {
      return [
        newShape({ name: '计时圆环', shape: 'ellipse', x: 34, y: 20, w: 30, h: 30 * (16 / 9) * 0.56, fill: theme.soft, stroke: theme.accent, strokeWidth: 3, opacity: 0.95, z: 20 }),
        toolText('03:00', { x: 36, y: 36, w: 26, h: 14, fontSize: 6.4, bold: true, color: theme.accent, align: 'center', valign: 'middle', z: 22 }),
        toolText('课堂活动计时', { x: 30, y: 64, w: 40, h: 8, fontSize: 2.8, color: theme.text, align: 'center', z: 22 })
      ]
    }
  }
]

export function buildSubjectTool(key, themeKey) {
  const tool = SUBJECT_TOOLS.find((t) => t.key === key)
  return tool ? tool.build(themeOf(themeKey)) : []
}

// ---------------- 渲染辅助 ----------------

export function resolveElementSrc(el, ctx) {
  if (!el) return ''
  if (el.assetId) return api.coursewareAssetUrl(el.assetId)
  if (el.mediaRef && ctx?.versionId) {
    return api.coursewarePageUrl(`/api/coursewares/pages/${ctx.versionId}/media/${el.mediaRef}`, ctx?.playToken || '')
  }
  return el.src || ''
}

export function pageBackgroundStyle(page, pageIndex, ctx) {
  const bg = page?.background || { type: 'color', color: '#F7F5EE' }
  if (bg.type === 'image') {
    if (!ctx?.versionId) return { background: '#F7F5EE' }
    const url = api.coursewarePageUrl(`/api/coursewares/pages/${ctx.versionId}/${pageIndex + 1}`, ctx.playToken || '')
    return { backgroundImage: `url("${url}")`, backgroundSize: '100% 100%', backgroundRepeat: 'no-repeat' }
  }
  if (bg.type === 'gradient') {
    return { background: `linear-gradient(${Number(bg.angle) || 135}deg, ${bg.color || '#F7F5EE'}, ${bg.color2 || '#E8F0EC'})` }
  }
  return { background: bg.color || '#F7F5EE' }
}

export function elementOuterStyle(el) {
  return {
    position: 'absolute',
    left: `${el.x}%`,
    top: `${el.y}%`,
    width: `${el.w}%`,
    height: `${el.h}%`,
    transform: `rotate(${el.rotate || 0}deg)`,
    transformOrigin: 'center center',
    opacity: el.opacity ?? 1,
    zIndex: el.z || 1,
    display: el.visible === false ? 'none' : 'block',
    boxSizing: 'border-box'
  }
}

export function textBoxStyle(el) {
  const align = el.align || 'left'
  const valign = el.valign || 'top'
  return {
    width: '100%', height: '100%', boxSizing: 'border-box',
    display: 'flex',
    alignItems: valign === 'middle' ? 'center' : (valign === 'bottom' ? 'flex-end' : 'flex-start'),
    justifyContent: align === 'center' ? 'center' : (align === 'right' ? 'flex-end' : 'flex-start'),
    padding: el.bg ? '0.45em 0.65em' : '0.08em 0.16em',
    background: el.bg || 'transparent',
    borderRadius: el.bg ? '0.32em' : 0,
    boxShadow: el.shadow ? '0 0.25cqw 0.8cqw rgba(0,0,0,.28)' : 'none',
    overflow: 'visible'
  }
}

export function textInnerStyle(el) {
  return {
    width: '100%',
    fontSize: `${el.fontSize || 3.2}cqw`,
    color: el.color || '#1F2D27',
    fontWeight: el.bold ? 700 : 400,
    fontStyle: el.italic ? 'italic' : 'normal',
    textDecoration: el.underline ? 'underline' : 'none',
    textAlign: el.align || 'left',
    lineHeight: el.lineHeight || 1.35,
    fontFamily: el.fontFamily || 'inherit',
    whiteSpace: 'pre-wrap',
    wordBreak: 'break-word',
    overflowWrap: 'anywhere'
  }
}

export function shapeSvgPoints(shape) {
  switch (shape) {
    case 'triangle': return '50,3 97,97 3,97'
    case 'diamond': return '50,3 97,50 50,97 3,50'
    case 'arrow': return '3,32 62,32 62,4 97,50 62,96 62,68 3,68'
    case 'hexagon': return '25,3 75,3 97,50 75,97 25,97 3,50'
    case 'star': {
      const pts = []
      for (let i = 0; i < 10; i++) {
        const angle = -Math.PI / 2 + (i * Math.PI) / 5
        const r = i % 2 === 0 ? 48 : 21
        pts.push(`${(50 + Math.cos(angle) * r).toFixed(1)},${(50 + Math.sin(angle) * r).toFixed(1)}`)
      }
      return pts.join(' ')
    }
    default: return ''
  }
}

export function shapeStrokeWidth(el) {
  return Math.max(0.35, (Number(el.strokeWidth) || 2) * 0.085)
}

export function plainPageTitle(page) {
  const text = page?.elements?.find((el) => el.type === 'text' && el.text && el.text.trim())
  return text ? text.text.trim().slice(0, 24) : '新增页面'
}

export function pageBullets(page) {
  const list = []
  ;(page?.elements || []).forEach((el) => {
    if (el.type === 'text' && el.text) {
      el.text.split(/\r?\n/).forEach((line) => {
        const t = line.trim()
        if (t && list.length < 8 && t !== plainPageTitle(page)) list.push(t.slice(0, 80))
      })
    } else if (el.type === 'quiz' && el.question) {
      list.push(el.question.slice(0, 80))
    }
  })
  return list.slice(0, 8)
}

export function normalizeScene(scene) {
  if (!scene || !Array.isArray(scene.pages)) return null
  return {
    schemaVersion: scene.schemaVersion || 2,
    width: scene.width || 1280,
    height: scene.height || 720,
    theme: scene.theme || 'classroom',
    pages: scene.pages
  }
}
