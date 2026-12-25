/**
 * 消息 / 事件转发：企微回调 → 后端 SSE → 流式回复 / 模板卡片
 */
const sdk = require('@wecom/aibot-node-sdk');
const backend = require('./backendClient');
const logger = require('./logger');

const generateReqId = sdk.generateReqId || (sdk.default && sdk.default.generateReqId) || ((prefix) => `${prefix || 'req'}_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`);

const MAX_IMAGE_BYTES = 5 * 1024 * 1024;
const THROTTLE_MS = 350;
const activeStreams = new Map();

function keyOf(orgId, fromUserId, chatId) {
  return `${orgId}:${fromUserId}:${chatId || 'single'}`;
}

function normalizeContent(frame, msgType) {
  const body = frame.body || {};
  if (msgType === 'text') return (body.text && body.text.content) || '';
  if (msgType === 'voice') return (body.voice && body.voice.content) || '';
  if (msgType === 'mixed') {
    const items = (body.mixed && body.mixed.msg_item) || [];
    return items.map((item) => (item.text && item.text.content) || '').filter(Boolean).join('\n');
  }
  return '';
}

async function downloadImage(client, image) {
  if (!image || !image.url) return null;
  try {
    const { buffer, filename } = await client.downloadFile(image.url, image.aeskey);
    if (!buffer || buffer.length === 0 || buffer.length > MAX_IMAGE_BYTES) return null;
    const lower = String(filename || '').toLowerCase();
    const mime = lower.endsWith('.jpg') || lower.endsWith('.jpeg') ? 'image/jpeg' : 'image/png';
    return { base64: buffer.toString('base64'), mime };
  } catch (e) {
    logger.warn('download image failed', { error: e.message });
    return null;
  }
}

async function handleMessage(entry, client, frame, msgType) {
  const body = frame.body || {};
  const orgId = entry.orgId;
  const fromUserId = (body.from && body.from.userid) || '';
  const chatType = body.chattype === 'group' ? 'group' : 'single';
  const chatId = body.chatid || '';
  const msgId = body.msgid || `local-${Date.now()}`;
  const streamId = generateReqId('stream');
  const startedAt = Date.now();

  const sendStream = (content, finish) => {
    if (!client.isConnected) return Promise.resolve();
    return client.replyStreamNonBlocking
      ? client.replyStreamNonBlocking(frame, streamId, content, finish)
      : client.replyStream(frame, streamId, content, finish);
  };

  // 5 秒内必须先给出流式状态回复
  try {
    await sendStream('正在处理…', false);
  } catch (e) {
    logger.warn('initial stream reply failed', { orgId, msgId, error: e.message });
  }

  const streamKey = keyOf(orgId, fromUserId, chatId);
  const previous = activeStreams.get(streamKey);
  if (previous) previous.abort();
  const controller = new AbortController();
  activeStreams.set(streamKey, controller);

  let image = null;
  if (msgType === 'image') {
    image = await downloadImage(client, body.image);
  } else if (msgType === 'mixed') {
    const items = (body.mixed && body.mixed.msg_item) || [];
    const imageItem = items.find((item) => item.msgtype === 'image' && item.image && item.image.url);
    if (imageItem) image = await downloadImage(client, imageItem.image);
  }

  const payload = {
    orgId,
    botId: entry.botId,
    msgId,
    reqId: (frame.headers && frame.headers.req_id) || '',
    chatId,
    chatType,
    fromUserId,
    msgType,
    content: normalizeContent(frame, msgType),
    imageBase64: image ? image.base64 : null,
    imageMime: image ? image.mime : null,
    receivedAt: Date.now()
  };

  let latestContent = '';
  let templateCard = null;
  let lastSentAt = 0;
  let lastSentContent = '';
  try {
    await backend.chatStream(payload, {
      onChunk: (data) => {
        if (!data || typeof data.content !== 'string') return;
        latestContent = data.content;
        const now = Date.now();
        if (now - lastSentAt >= THROTTLE_MS && latestContent !== lastSentContent) {
          lastSentAt = now;
          lastSentContent = latestContent;
          sendStream(latestContent, false).catch(() => {});
        }
      },
      onCard: (data) => {
        if (data && data.templateCard) templateCard = data.templateCard;
      },
      onDone: (data) => {
        if (data && typeof data.content === 'string' && !latestContent) latestContent = data.content;
      }
    }, controller.signal);
  } catch (e) {
    logger.error('relay chat failed', { orgId, msgId, error: e.message });
    if (!latestContent) {
      latestContent = '这次没能完成查询，请稍后再试。也可以直接到 PC 端查看对应页面。';
    }
    templateCard = null;
  } finally {
    if (activeStreams.get(streamKey) === controller) activeStreams.delete(streamKey);
  }

  if (controller.signal.aborted) {
    logger.info('stream superseded by newer message', { orgId, msgId });
    return;
  }

  const finalText = latestContent || (templateCard ? '请确认以下操作：' : '这次没能完成查询，请稍后再试。');
  try {
    await sendStream(finalText, true);
  } catch (e) {
    logger.warn('final stream reply failed', { orgId, msgId, error: e.message });
  }
  if (templateCard) {
    try {
      await client.replyTemplateCard(frame, templateCard);
    } catch (e) {
      logger.warn('template card reply failed', { orgId, msgId, error: e.message });
    }
  }
  logger.info('message handled', {
    orgId, msgId, chatType, msgType,
    durationMs: Date.now() - startedAt,
    hasCard: !!templateCard
  });
}

async function handleEvent(entry, client, frame, eventType) {
  const body = frame.body || {};
  const event = body.event || {};
  const orgId = entry.orgId;
  const type = event.eventtype || eventType;
  const fromUserId = (body.from && body.from.userid) || '';
  const payload = {
    orgId,
    botId: entry.botId,
    type,
    msgId: body.msgid || '',
    fromUserId,
    chatId: body.chatid || '',
    chatType: body.chattype || '',
    eventKey: event.event_key || '',
    taskId: event.task_id || '',
    feedback: event.feedback !== undefined ? String(event.feedback) : null,
    raw: body
  };
  let resp = null;
  try {
    resp = await backend.postEvent(payload);
  } catch (e) {
    logger.warn('event forward failed', { orgId, type, error: e.message });
    if (type === 'enter_chat') {
      resp = { type: 'welcome', content: '你好，我是启明小助 👋 输入 /help 查看使用指南。' };
    } else {
      return;
    }
  }
  if (!resp || resp.type === 'none') return;
  try {
    if (resp.type === 'welcome') {
      await client.replyWelcome(frame, { msgtype: 'text', text: { content: resp.content || '你好' } });
    } else if (resp.type === 'text') {
      await client.reply(frame, { msgtype: 'text', text: { content: resp.content || '' } });
    } else if (resp.type === 'update_card' && resp.templateCard) {
      await client.updateTemplateCard(frame, resp.templateCard);
    }
  } catch (e) {
    logger.warn('event reply failed', { orgId, type, error: e.message });
  }
}

module.exports = { handleMessage, handleEvent };
