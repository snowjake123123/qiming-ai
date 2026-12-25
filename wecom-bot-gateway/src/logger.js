/**
 * 结构化日志：不打印 Secret、完整消息内容；手机号打码
 */
const LEVELS = { debug: 10, info: 20, warn: 30, error: 40 };
const current = LEVELS[(process.env.LOG_LEVEL || 'info').toLowerCase()] || LEVELS.info;

function maskText(text) {
  if (typeof text !== 'string') return text;
  return text
    .replace(/(1[3-9]\d)\d{4}(\d{4})/g, '$1****$2')
    .replace(/(botSecret|secret|bot_secret|token|authorization)("?\s*[:=]\s*"?)[^"\s,}]+/gi, '$1$2***');
}

function emit(level, message, meta) {
  if (LEVELS[level] < current) return;
  const record = { t: new Date().toISOString(), level, msg: maskText(String(message)) };
  if (meta && typeof meta === 'object') {
    for (const [key, value] of Object.entries(meta)) {
      if (value === undefined) continue;
      if (typeof value === 'string') record[key] = maskText(value);
      else record[key] = value;
    }
  }
  const line = JSON.stringify(record);
  if (level === 'error') console.error(line);
  else if (level === 'warn') console.warn(line);
  else console.log(line);
}

module.exports = {
  debug: (msg, meta) => emit('debug', msg, meta),
  info: (msg, meta) => emit('info', msg, meta),
  warn: (msg, meta) => emit('warn', msg, meta),
  error: (msg, meta) => emit('error', msg, meta),
  maskText
};
