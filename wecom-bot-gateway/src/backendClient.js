/**
 * 后端内部接口客户端：HMAC 签名（timestamp + nonce + rawBody）、SSE 解析、心跳与事件
 */
const crypto = require('crypto');
const logger = require('./logger');

const BACKEND_BASE_URL = (process.env.BACKEND_BASE_URL || 'http://127.0.0.1:18080').replace(/\/$/, '');
const BOT_INTERNAL_SECRET = process.env.BOT_INTERNAL_SECRET || 'qiming-bot-internal-secret-2026';
const REQUEST_TIMEOUT_MS = Number(process.env.BACKEND_TIMEOUT_MS || 15000);
const CHAT_TIMEOUT_MS = Number(process.env.BACKEND_CHAT_TIMEOUT_MS || 90000);

function sign(timestamp, nonce, rawBody) {
  return crypto
    .createHmac('sha256', BOT_INTERNAL_SECRET)
    .update(`${timestamp}\n${nonce}\n${rawBody || ''}`, 'utf8')
    .digest('hex');
}

function signedHeaders(rawBody) {
  const timestamp = String(Date.now());
  const nonce = crypto.randomBytes(12).toString('hex');
  return {
    'X-Bot-Timestamp': timestamp,
    'X-Bot-Nonce': nonce,
    'X-Bot-Signature': sign(timestamp, nonce, rawBody)
  };
}

async function requestJson(method, path, payload, timeoutMs) {
  const rawBody = payload === undefined || payload === null ? '' : JSON.stringify(payload);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs || REQUEST_TIMEOUT_MS);
  try {
    const headers = { ...signedHeaders(rawBody), Accept: 'application/json' };
    if (rawBody) headers['Content-Type'] = 'application/json';
    const response = await fetch(`${BACKEND_BASE_URL}${path}`, {
      method,
      headers,
      body: rawBody || undefined,
      signal: controller.signal
    });
    const text = await response.text();
    if (!response.ok) {
      throw new Error(`backend ${path} HTTP ${response.status}: ${text.slice(0, 200)}`);
    }
    return text ? JSON.parse(text) : {};
  } finally {
    clearTimeout(timer);
  }
}

async function getConfigs() {
  const data = await requestJson('GET', '/api/internal/wecom-bot/configs');
  return data && Array.isArray(data.configs) ? data : { configs: [] };
}

async function postEvent(payload) {
  return requestJson('POST', '/api/internal/wecom-bot/event', payload, 12000);
}

async function heartbeat(payload) {
  return requestJson('POST', '/api/internal/wecom-bot/heartbeat', payload, 5000);
}

/**
 * 调用后端 /chat（SSE），按事件回调 onChunk / onCard / onDone
 */
async function chatStream(payload, handlers, signal) {
  const rawBody = JSON.stringify(payload);
  const controller = new AbortController();
  const onAbort = () => controller.abort();
  if (signal) {
    if (signal.aborted) controller.abort();
    else signal.addEventListener('abort', onAbort, { once: true });
  }
  const timer = setTimeout(() => controller.abort(), CHAT_TIMEOUT_MS);
  try {
    const response = await fetch(`${BACKEND_BASE_URL}/api/internal/wecom-bot/chat`, {
      method: 'POST',
      headers: {
        ...signedHeaders(rawBody),
        'Content-Type': 'application/json',
        Accept: 'text/event-stream'
      },
      body: rawBody,
      signal: controller.signal
    });
    if (!response.ok || !response.body) {
      const text = await response.text().catch(() => '');
      throw new Error(`backend chat HTTP ${response.status}: ${text.slice(0, 200)}`);
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder('utf-8');
    let buffer = '';
    let eventName = 'message';
    let dataLines = [];
    const dispatch = () => {
      if (!dataLines.length) {
        eventName = 'message';
        return;
      }
      const raw = dataLines.join('\n');
      dataLines = [];
      const name = eventName;
      eventName = 'message';
      let parsed = null;
      try {
        parsed = JSON.parse(raw);
      } catch (e) {
        parsed = { content: raw };
      }
      if (name === 'chunk' && handlers.onChunk) handlers.onChunk(parsed);
      else if (name === 'card' && handlers.onCard) handlers.onCard(parsed);
      else if (name === 'done' && handlers.onDone) handlers.onDone(parsed);
      else if (handlers.onOther) handlers.onOther(name, parsed);
    };
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      let idx;
      while ((idx = buffer.indexOf('\n')) >= 0) {
        const line = buffer.slice(0, idx).replace(/\r$/, '');
        buffer = buffer.slice(idx + 1);
        if (line === '') {
          dispatch();
        } else if (line.startsWith('event:')) {
          eventName = line.slice(6).trim();
        } else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5).trim());
        }
      }
    }
    if (buffer.trim()) {
      const line = buffer.trim();
      if (line.startsWith('data:')) dataLines.push(line.slice(5).trim());
    }
    dispatch();
  } catch (e) {
    if (e.name === 'AbortError') {
      logger.warn('backend chat aborted', { msgId: payload && payload.msgId });
      return;
    }
    throw e;
  } finally {
    clearTimeout(timer);
    if (signal) signal.removeEventListener('abort', onAbort);
  }
}

module.exports = { getConfigs, postEvent, heartbeat, chatStream, BACKEND_BASE_URL };
