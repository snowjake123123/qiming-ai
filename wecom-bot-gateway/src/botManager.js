/**
 * 多机构 Bot 长连接管理：按配置创建 / 重载 / 断开 WSClient，监听消息与事件，上报心跳
 */
const sdk = require('@wecom/aibot-node-sdk');
const backend = require('./backendClient');
const streamRelay = require('./streamRelay');
const logger = require('./logger');
const VERSION = require('../package.json').version;

const WSClient = sdk.WSClient || (sdk.default && sdk.default.WSClient);

function maskId(value) {
  if (!value) return '';
  const text = String(value);
  if (text.length <= 8) return `${text.slice(0, 3)}****`;
  return `${text.slice(0, 4)}****${text.slice(-4)}`;
}

class BotManager {
  constructor() {
    this.bots = new Map();
    this.syncing = null;
    this.heartbeatTimer = null;
  }

  startHeartbeat() {
    if (this.heartbeatTimer) return;
    this.heartbeatTimer = setInterval(() => this.reportAll(), 30000);
  }

  stop() {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
    for (const key of Array.from(this.bots.keys())) {
      this.destroy(key);
    }
  }

  async syncConfigs() {
    if (this.syncing) return this.syncing;
    this.syncing = this.doSync().finally(() => { this.syncing = null; });
    return this.syncing;
  }

  async doSync() {
    const data = await backend.getConfigs();
    const configs = data.configs || [];
    const wanted = new Map();
    for (const cfg of configs) {
      if (cfg && cfg.orgId !== undefined && cfg.botId && cfg.botSecret) {
        wanted.set(String(cfg.orgId), cfg);
      }
    }
    for (const [key, entry] of Array.from(this.bots.entries())) {
      const want = wanted.get(key);
      if (!want || Number(want.version) !== Number(entry.version) || want.botId !== entry.botId) {
        logger.info('bot config changed or disabled, disconnect', { orgId: entry.orgId });
        this.destroy(key);
      }
    }
    for (const [key, cfg] of wanted.entries()) {
      if (!this.bots.has(key)) {
        this.create(cfg);
      }
    }
  }

  create(cfg) {
    const orgId = Number(cfg.orgId);
    const key = String(cfg.orgId);
    let client;
    try {
      client = new WSClient({
        botId: cfg.botId,
        secret: cfg.botSecret,
        reconnectInterval: 1000,
        maxReconnectAttempts: -1,
        heartbeatInterval: 30000,
        logger: {
          debug: (message) => logger.debug(message),
          info: (message) => logger.info(message),
          warn: (message) => logger.warn(message),
          error: (message) => logger.error(message)
        }
      });
    } catch (e) {
      logger.error('create bot client failed', { orgId, error: e.message });
      return;
    }
    const entry = {
      orgId,
      botId: cfg.botId,
      version: Number(cfg.version) || 1,
      client,
      connected: false,
      kicked: false,
      status: 'DISCONNECTED',
      lastConnectedAt: null,
      lastHeartbeatAt: null,
      error: null
    };
    this.bots.set(key, entry);
    logger.info('bot client created', { orgId, botId: maskId(cfg.botId), version: entry.version });

    client.on('connected', () => {
      logger.info('bot ws connected', { orgId });
      if (!entry.kicked) entry.status = 'DISCONNECTED';
    });
    client.on('authenticated', () => {
      entry.connected = true;
      entry.kicked = false;
      entry.status = 'CONNECTED';
      entry.error = null;
      entry.lastConnectedAt = new Date().toISOString();
      entry.lastHeartbeatAt = new Date().toISOString();
      logger.info('bot authenticated', { orgId, botId: maskId(entry.botId) });
      this.reportHeartbeat(entry);
    });
    client.on('disconnected', (reason) => {
      entry.connected = false;
      if (!entry.kicked) entry.status = 'DISCONNECTED';
      entry.error = reason ? String(reason).slice(0, 200) : null;
      logger.warn('bot ws disconnected', { orgId, reason: entry.error, kicked: entry.kicked });
      this.reportHeartbeat(entry);
    });
    client.on('reconnecting', (attempt) => {
      entry.connected = false;
      if (!entry.kicked) {
        entry.status = 'DISCONNECTED';
        entry.error = `reconnecting #${attempt}`;
      }
      logger.info('bot reconnecting', { orgId, attempt });
    });
    client.on('error', (err) => {
      const message = err && err.message ? err.message : String(err);
      entry.error = message.slice(0, 200);
      if (!entry.connected && /auth|secret|credential|invalid|401|403|认证|凭据/i.test(message)) {
        entry.status = 'AUTH_FAILED';
      }
      logger.warn('bot client error', { orgId, error: entry.error, status: entry.status });
      this.reportHeartbeat(entry);
    });

    const onMessage = (msgType) => (frame) => {
      streamRelay.handleMessage(entry, client, frame, msgType).catch((e) => {
        logger.error('handle message failed', { orgId, msgType, error: e.message });
      });
    };
    // SDK 只对 text/voice/image/mixed/file/video 分发具体事件；表情、位置等未知类型只触发通用 message
    const HANDLED_TYPES = new Set(['text', 'voice', 'image', 'mixed', 'file', 'video']);
    client.on('message', (frame) => {
      const body = (frame && frame.body) || {};
      const msgType = String(body.msgtype || '');
      logger.info('message frame', {
        orgId, msgId: body.msgid || '', msgType: msgType || 'unknown',
        chatType: body.chattype || '', chatId: body.chatid || undefined
      });
      if (HANDLED_TYPES.has(msgType)) return;
      streamRelay.handleUnsupported(entry, client, frame, msgType || 'unknown').catch((e) => {
        logger.warn('handle unsupported message failed', { orgId, msgType, error: e.message });
      });
    });
    client.on('message.text', onMessage('text'));
    client.on('message.voice', onMessage('voice'));
    client.on('message.image', onMessage('image'));
    client.on('message.mixed', onMessage('mixed'));
    client.on('message.file', onMessage('file'));
    client.on('message.video', onMessage('video'));

    const onEvent = (eventType) => (frame) => {
      streamRelay.handleEvent(entry, client, frame, eventType).catch((e) => {
        logger.error('handle event failed', { orgId, eventType, error: e.message });
      });
    };
    client.on('event.enter_chat', onEvent('enter_chat'));
    client.on('event.template_card_event', onEvent('template_card_event'));
    client.on('event.feedback_event', onEvent('feedback_event'));
    client.on('event.disconnected_event', (frame) => {
      entry.kicked = true;
      entry.connected = false;
      entry.status = 'KICKED';
      entry.error = '被新连接顶下线（另一个进程/机器连接了同一机器人）';
      logger.warn('bot kicked by new connection', { orgId, botId: maskId(entry.botId) });
      this.reportHeartbeat(entry);
      streamRelay.handleEvent(entry, client, frame, 'disconnected_event').catch(() => {});
    });

    try {
      client.connect();
    } catch (e) {
      entry.error = e.message;
      logger.error('bot connect failed', { orgId, error: e.message });
      this.reportHeartbeat(entry);
    }
  }

  destroy(key) {
    const entry = this.bots.get(key);
    if (!entry) return;
    this.bots.delete(key);
    try {
      entry.client.disconnect();
    } catch (e) {
      logger.debug('bot disconnect failed', { orgId: entry.orgId, error: e.message });
    }
  }

  async reportHeartbeat(entry) {
    try {
      await backend.heartbeat({
        orgId: entry.orgId,
        botId: entry.botId,
        status: entry.status,
        error: entry.error,
        gatewayVersion: VERSION
      });
    } catch (e) {
      logger.debug('heartbeat report failed', { orgId: entry.orgId, error: e.message });
    }
  }

  reportAll() {
    for (const entry of this.bots.values()) {
      if (entry.connected) entry.lastHeartbeatAt = new Date().toISOString();
      this.reportHeartbeat(entry);
    }
  }

  status() {
    return Array.from(this.bots.values()).map((entry) => ({
      orgId: entry.orgId,
      botId: maskId(entry.botId),
      status: entry.status,
      connected: entry.connected,
      lastConnectedAt: entry.lastConnectedAt,
      lastHeartbeatAt: entry.lastHeartbeatAt,
      error: entry.error,
      version: entry.version
    }));
  }

  async send(orgId, targetId, chatType, content) {
    const entry = this.bots.get(String(orgId));
    if (!entry) throw new Error('该机构机器人未配置或未启用');
    if (!entry.connected) throw new Error(`机器人未连接（${entry.status}）`);
    if (!targetId) throw new Error('缺少接收人');
    if (!content) throw new Error('消息内容为空');
    const frame = await entry.client.sendMessage(targetId, {
      msgtype: 'markdown',
      markdown: { content }
    });
    const errcode = frame && typeof frame.errcode === 'number' ? frame.errcode : 0;
    const errmsg = frame && frame.errmsg ? frame.errmsg : 'ok';
    if (errcode !== 0) {
      throw new Error(`errcode=${errcode} ${errmsg}`);
    }
    return { ok: true, errcode, errmsg, chatType: chatType || 'single' };
  }
}

module.exports = { BotManager };
