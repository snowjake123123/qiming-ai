/**
 * 启明AI 企微 AI 助理长连接网关
 * - 仅监听 127.0.0.1，内部接口使用 Bearer Token
 * - 每 CONFIG_POLL_MS 拉取一次启用的机构机器人配置，版本变化自动重连
 * - 暴露 /healthz、/internal/reload、/internal/send 供后端调用
 */
require('dotenv').config();
const express = require('express');
const { BotManager } = require('./botManager');
const logger = require('./logger');
const VERSION = require('../package.json').version;

const PORT = Number(process.env.GATEWAY_PORT || 18090);
const HOST = process.env.GATEWAY_HOST || '127.0.0.1';
const TOKEN = process.env.GATEWAY_INTERNAL_TOKEN || 'qiming-bot-gateway-token-2026';
const CONFIG_POLL_MS = Number(process.env.CONFIG_POLL_MS || 15000);

const manager = new BotManager();
const app = express();
app.disable('x-powered-by');
app.use(express.json({ limit: '2mb' }));

function requireToken(req, res, next) {
  const header = req.headers.authorization || '';
  if (header !== `Bearer ${TOKEN}`) {
    return res.status(401).json({ ok: false, message: 'unauthorized' });
  }
  return next();
}

app.get('/healthz', requireToken, (req, res) => {
  res.json({
    ok: true,
    version: VERSION,
    uptimeSeconds: Math.round(process.uptime()),
    bots: manager.status()
  });
});

app.post('/internal/reload', requireToken, async (req, res) => {
  try {
    await manager.syncConfigs();
    res.json({ ok: true, bots: manager.status() });
  } catch (e) {
    logger.warn('reload failed', { error: e.message });
    res.status(502).json({ ok: false, message: e.message });
  }
});

app.post('/internal/send', requireToken, async (req, res) => {
  const { orgId, targetId, chatType, content } = req.body || {};
  try {
    const result = await manager.send(orgId, targetId, chatType, content);
    res.json(result);
  } catch (e) {
    logger.warn('send failed', { orgId, error: e.message });
    res.status(502).json({ ok: false, errcode: -1, errmsg: e.message, message: e.message });
  }
});

app.use((req, res) => res.status(404).json({ ok: false, message: 'not found' }));

const server = app.listen(PORT, HOST, () => {
  logger.info('bot gateway listening', { host: HOST, port: PORT, version: VERSION, pollMs: CONFIG_POLL_MS });
  manager.startHeartbeat();
  manager.syncConfigs().catch((e) => logger.warn('initial sync failed', { error: e.message }));
});

const pollTimer = setInterval(() => {
  manager.syncConfigs().catch((e) => logger.warn('config poll failed', { error: e.message }));
}, CONFIG_POLL_MS);

function shutdown(signal) {
  logger.info('gateway shutting down', { signal });
  clearInterval(pollTimer);
  manager.stop();
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 3000).unref();
}

process.on('SIGINT', () => shutdown('SIGINT'));
process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('unhandledRejection', (reason) => {
  logger.error('unhandled rejection', { error: reason && reason.message ? reason.message : String(reason) });
});
process.on('uncaughtException', (err) => {
  logger.error('uncaught exception', { error: err && err.message ? err.message : String(err) });
});
