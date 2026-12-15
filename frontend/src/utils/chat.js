/**
 * 企微聊天文本渲染：微信表情文本（[微笑]）转成 emoji，保留换行，避免 XSS
 */
const EMOJIS = [
  ['[微笑]', '😊'], ['[撇嘴]', '😒'], ['[色]', '😍'], ['[发呆]', '😳'],
  ['[得意]', '😎'], ['[流泪]', '😭'], ['[害羞]', '☺️'], ['[闭嘴]', '🤐'],
  ['[睡]', '😴'], ['[大哭]', '😭'], ['[尴尬]', '😅'], ['[发怒]', '😠'],
  ['[调皮]', '😜'], ['[呲牙]', '😁'], ['[惊讶]', '😲'], ['[难过]', '😞'],
  ['[酷]', '😎'], ['[囧]', '😖'], ['[抓狂]', '😫'], ['[吐]', '🤮'],
  ['[偷笑]', '🤭'], ['[愉快]', '🙂'], ['[白眼]', '🙄'], ['[傲慢]', '😤'],
  ['[困]', '😪'], ['[惊恐]', '😱'], ['[憨笑]', '😄'], ['[悠闲]', '😌'],
  ['[咒骂]', '🤬'], ['[疑问]', '❓'], ['[嘘]', '🤫'], ['[晕]', '😵'],
  ['[衰]', '😩'], ['[骷髅]', '💀'], ['[敲打]', '🔨'], ['[再见]', '👋'],
  ['[擦汗]', '😓'], ['[抠鼻]', '😑'], ['[鼓掌]', '👏'], ['[坏笑]', '😏'],
  ['[哈欠]', '🥱'], ['[鄙视]', '😒'], ['[委屈]', '🥺'], ['[快哭了]', '😢'],
  ['[阴险]', '😈'], ['[亲亲]', '😘'], ['[吓]', '😨'], ['[可怜]', '🥺'],
  ['[菜刀]', '🔪'], ['[西瓜]', '🍉'], ['[啤酒]', '🍺'], ['[咖啡]', '☕'],
  ['[蛋糕]', '🎂'], ['[爱心]', '❤️'], ['[心碎]', '💔'], ['[强]', '👍'],
  ['[弱]', '👎'], ['[握手]', '🤝'], ['[胜利]', '✌️'], ['[抱拳]', '🙏'],
  ['[OK]', '👌'], ['[红包]', '🧧'], ['[礼物]', '🎁'], ['[玫瑰]', '🌹'],
  ['[凋谢]', '🥀'], ['[太阳]', '☀️'], ['[月亮]', '🌙'], ['[庆祝]', '🎉'],
  ['[烟花]', '🎆'], ['[炸弹]', '💣'], ['[猪头]', '🐷'], ['[咖啡]', '☕']
]

export const QUICK_EMOJIS = ['😊', '😂', '😍', '😎', '😭', '😅', '😜', '😁',
  '👍', '👏', '🙏', '🤝', '💪', '🎉', '🎁', '❤️', '🌹', '☀️', '🌙', '✅', '❓', '👌']

export const escapeHtml = (text) => String(text == null ? '' : text)
  .replace(/&/g, '&amp;')
  .replace(/</g, '&lt;')
  .replace(/>/g, '&gt;')
  .replace(/"/g, '&quot;')

export const chatHtml = (content) => {
  let html = escapeHtml(content)
  EMOJIS.forEach(([token, emoji]) => {
    if (html.includes(token)) {
      html = html.split(token).join(emoji)
    }
  })
  return html.replace(/\r?\n/g, '<br>')
}

export const isImageMessage = (message) => message?.msgType === 'image' && message?.mediaPath
export const isVoiceMessage = (message) => message?.msgType === 'voice' && message?.mediaPath
export const isVideoMessage = (message) => message?.msgType === 'video' && message?.mediaPath
export const isFileMessage = (message) => message?.msgType === 'file' && message?.mediaPath

export const fileSizeText = (size) => {
  if (!size && size !== 0) return ''
  if (size < 1024) return size + ' B'
  if (size < 1024 * 1024) return (size / 1024).toFixed(1) + ' KB'
  return (size / 1024 / 1024).toFixed(1) + ' MB'
}
