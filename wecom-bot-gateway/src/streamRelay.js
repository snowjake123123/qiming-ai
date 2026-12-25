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

// SDK 的 reply ack 失败时 reject 的是回执帧 {errcode, errmsg} 而非 Error，这里统一提取可读错误
function errText(e) {
  if (!e) return 'unknown error';
  if (e.message) return e.message;
  if (e.errmsg) return `errcode=${e.errcode} ${e.errmsg}`;
  try {
    return JSON.stringify(e).slice(0, 200);
  } catch (err) {
    return String(e);
  }
}

function maskUser(userid) {
  if (!userid) return '';
  const text = String(userid);
  if (text.length <= 8) return `${text.slice(0, 2)}****`;
  return `${text.slice(0, 4)}****${text.slice(-4)}`;
}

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
    logger.warn('initial stream reply failed', { orgId, msgId, error: errText(e) });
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
    logger.error('relay chat failed', { orgId, msgId, error: errText(e) });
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
    logger.warn('final stream reply failed', { orgId, msgId, error: errText(e) });
  }
  if (templateCard) {
    try {
      await client.replyTemplateCard(frame, templateCard);
      logger.info('template card sent', { orgId, msgId, taskId: templateCard.task_id });
    } catch (e) {
      logger.warn('template card reply failed', { orgId, msgId, taskId: templateCard.task_id, error: errText(e) });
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
  // 不同版本企微回调把卡片/反馈字段放在 event 下、event.template_card_event 下或顶层，这里做兼容提取
  const nestedCard = event.template_card_event && typeof event.template_card_event === 'object' ? event.template_card_event : {};
  const nestedFeedback = event.feedback_event && typeof event.feedback_event === 'object' ? event.feedback_event : {};
  const orgId = entry.orgId;
  const type = event.eventtype || eventType;
  const fromUserId = (body.from && body.from.userid) || '';
  const pick = (...values) => values.find((v) => v !== undefined && v !== null && v !== '');
  const eventKey = pick(event.event_key, nestedCard.event_key, body.event_key, body.template_card_event && body.template_card_event.event_key) || '';
  const taskId = pick(event.task_id, nestedCard.task_id, body.task_id, body.template_card_event && body.template_card_event.task_id) || '';
  const feedbackRaw = pick(event.feedback, nestedFeedback.feedback, body.feedback, event.feedback_type, nestedFeedback.feedback_type);
  const payload = {
    orgId,
    botId: entry.botId,
    type,
    msgId: body.msgid || '',
    fromUserId,
    chatId: body.chatid || '',
    chatType: body.chattype || '',
    eventKey: String(eventKey),
    taskId: String(taskId),
    feedback: feedbackRaw !== undefined ? String(feedbackRaw) : null,
    raw: body
  };
  logger.info('event received', {
    orgId, type, from: maskUser(fromUserId), chatType: payload.chatType,
    eventKey: payload.eventKey || undefined, taskId: payload.taskId || undefined,
    feedback: payload.feedback || undefined
  });
  // 事件原始字段（截断）用于协议校准；不含 Secret / 手机号
  logger.info('event raw', { orgId, type, body: JSON.stringify(body).slice(0, 1200) });
  let resp = null;
  try {
    resp = await backend.postEvent(payload);
  } catch (e) {
    logger.warn('event forward failed', { orgId, type, error: errText(e) });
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
      logger.info('event reply sent', { orgId, type, replyType: 'welcome' });
    } else if (resp.type === 'text') {
      if (type === 'template_card_event') {
        // 卡片事件回调的 req_id 只能用于更新卡片，普通文本改用主动消息发送到会话
        const target = payload.chatType === 'group' && payload.chatId ? payload.chatId : fromUserId;
        if (target) {
          await client.sendMessage(target, { msgtype: 'markdown', markdown: { content: resp.content || '' } });
        }
        logger.info('event reply sent', { orgId, type, replyType: 'text_via_send', message: resp.content || '' });
      } else {
        await client.reply(frame, { msgtype: 'text', text: { content: resp.content || '' } });
        logger.info('event reply sent', { orgId, type, replyType: 'text', message: resp.content || '' });
      }
    } else if (resp.type === 'update_card' && resp.templateCard) {
      try {
        await client.updateTemplateCard(frame, resp.templateCard, Array.isArray(resp.userids) && resp.userids.length ? resp.userids : undefined);
        logger.info('event reply sent', {
          orgId, type, replyType: 'update_card', taskId: resp.templateCard.task_id,
          userids: resp.userids && resp.userids.length ? resp.userids.length : undefined,
          message: resp.message || ''
        });
      } catch (cardErr) {
        // 卡片更新失败时降级为主动消息，保证用户点击后一定有反馈
        logger.warn('update card failed, fallback to message', {
          orgId, type, taskId: resp.templateCard.task_id, error: errText(cardErr)
        });
        const target = (payload.chatType === 'group' && payload.chatId && !(resp.userids && resp.userids.length))
          ? payload.chatId : fromUserId;
        const content = resp.message || '操作已处理';
        if (target) {
          await client.sendMessage(target, { msgtype: 'markdown', markdown: { content } });
          logger.info('event reply sent', { orgId, type, replyType: 'fallback_send', message: content });
        }
      }
    }
  } catch (e) {
    logger.warn('event reply failed', { orgId, type, replyType: resp.type, error: errText(e) });
  }
}

/**
 * 企微回调里出现 SDK 未单独分发的事件类型（如表情 emotion / 位置 location 等）时，直接给用户友好提示
 */
async function handleUnsupported(entry, client, frame, msgType) {
  const body = frame.body || {};
  const orgId = entry.orgId;
  const msgId = body.msgid || '';
  const fromUserId = (body.from && body.from.userid) || '';
  const streamId = generateReqId('stream');
  const text = '暂不支持表情、贴纸、位置这类消息，请用文字或语音描述你的问题，例如「今天有哪些要跟进的线索？」';
  logger.info('unsupported message type', { orgId, msgId, msgType, from: maskUser(fromUserId), chatType: body.chattype || 'single' });
  try {
    if (!client.isConnected) return;
    await client.replyStreamNonBlocking(frame, streamId, text, true);
  } catch (e) {
    logger.warn('unsupported reply failed', { orgId, msgId, msgType, error: errText(e) });
  }
}

module.exports = { handleMessage, handleEvent, handleUnsupported };
