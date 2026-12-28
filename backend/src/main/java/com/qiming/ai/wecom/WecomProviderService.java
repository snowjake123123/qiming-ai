package com.qiming.ai.wecom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.WecomConfig;
import com.qiming.ai.entity.WecomKf;
import com.qiming.ai.entity.WecomProviderAuth;
import com.qiming.ai.entity.WecomProviderConfig;
import com.qiming.ai.entity.WecomProviderEvent;
import com.qiming.ai.entity.WecomProviderState;
import com.qiming.ai.mapper.WecomConfigMapper;
import com.qiming.ai.mapper.WecomKfMapper;
import com.qiming.ai.mapper.WecomProviderAuthMapper;
import com.qiming.ai.mapper.WecomProviderEventMapper;
import com.qiming.ai.mapper.WecomProviderStateMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 微信客服独立版服务商：配置、授权链接、指令回调/数据回调、事件异步处理。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomProviderService {

    private static final String API = "https://qyapi.weixin.qq.com/cgi-bin";
    private static final String AUTH_PAGE = "https://work.weixin.qq.com/kf/third/auth/page";
    private static final String EVENT_PENDING = "PENDING";
    private static final String EVENT_PROCESSING = "PROCESSING";
    private static final String EVENT_RETRY = "RETRY";
    private static final String EVENT_DONE = "DONE";
    private static final String EVENT_FAILED = "FAILED";

    private final WecomProviderTokenService tokenService;
    private final WecomProviderEventMapper eventMapper;
    private final WecomProviderStateMapper stateMapper;
    private final WecomProviderAuthMapper authMapper;
    private final WecomConfigMapper configMapper;
    private final WecomKfMapper kfMapper;
    private final com.qiming.ai.mapper.OrgMapper orgMapper;
    private final WecomService wecomService;
    private final WecomCustomerService wecomCustomerService;
    private final org.springframework.beans.factory.ObjectProvider<WecomAccessCenterService> accessCenterProvider;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ExecutorService eventExecutor = Executors.newFixedThreadPool(3, r -> {
        Thread thread = new Thread(r, "wecom-provider-event");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService dataExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "wecom-provider-data");
        thread.setDaemon(true);
        return thread;
    });
    /** 告警通知节流：同一告警 key 5 分钟内最多发一次 Webhook */
    private final Map<String, Long> alertThrottle = new ConcurrentHashMap<>();
    private final AtomicInteger callbackVerifyFailCount = new AtomicInteger();
    private final AtomicInteger callbackUnboundCorpCount = new AtomicInteger();
    private final AtomicInteger callbackInactiveAuthCount = new AtomicInteger();

    @PreDestroy
    public void shutdown() {
        eventExecutor.shutdownNow();
        dataExecutor.shutdownNow();
    }

    // ---------------- 服务商配置与状态 ----------------

    public Map<String, Object> configView(String defaultDataUrl, String defaultCommandUrl) {
        return tokenService.configView(defaultDataUrl, defaultCommandUrl);
    }

    /** 平台管理员手动强制刷新服务商 suite_access_token，返回刷新后的运行监控数据 */
    public Map<String, Object> refreshSuiteToken() {
        tokenService.refreshSuiteAccessToken();
        return monitor(null);
    }

    public Map<String, Object> saveConfig(Map<String, Object> body, String defaultDataUrl, String defaultCommandUrl) {
        tokenService.saveConfig(body);
        return tokenService.configView(defaultDataUrl, defaultCommandUrl);
    }

    public Map<String, Object> status(Long orgId) {
        WecomProviderConfig provider = tokenService.config();
        Map<String, Object> view = new LinkedHashMap<>();
        boolean providerConfigured = provider != null && notBlank(provider.getSuiteId())
                && notBlank(tokenService.plainSecret(provider)) && notBlank(tokenService.plainToken(provider))
                && notBlank(tokenService.plainAesKey(provider));
        view.put("providerConfigured", providerConfigured);
        view.put("suiteId", provider == null ? "" : safe(provider.getSuiteId()));
        view.put("suiteTicketReady", provider != null && notBlank(provider.getSuiteTicket()));
        view.put("suiteTicketAt", provider == null ? null : provider.getSuiteTicketAt());
        view.put("suiteTokenReady", provider != null && notBlank(provider.getSuiteAccessToken())
                && provider.getSuiteTokenExpireAt() != null
                && provider.getSuiteTokenExpireAt().isAfter(LocalDateTime.now()));
        view.put("cancelDataPolicy", tokenService.normalizePolicy(provider == null ? null : provider.getCancelDataPolicy()));
        WecomConfig orgConfig = orgId == null ? null : configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, orgId).last("limit 1"));
        view.put("accessMode", orgConfig == null ? "SELF" : wecomService.accessMode(orgConfig));
        WecomProviderAuth active = orgId == null ? null : tokenService.activeAuthByOrg(orgId);
        WecomProviderAuth latest = active;
        if (latest == null && orgId != null) {
            latest = authMapper.selectOne(new LambdaQueryWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getOrgId, orgId)
                    .orderByDesc(WecomProviderAuth::getId)
                    .last("limit 1"));
        }
        view.put("providerAuthorized", active != null);
        view.put("tokenValid", active != null && notBlank(tokenService.plainCorpAccessToken(active))
                && active.getCorpTokenExpireAt() != null
                && active.getCorpTokenExpireAt().isAfter(LocalDateTime.now()));
        view.put("corpTokenExpireAt", active == null ? null : active.getCorpTokenExpireAt());
        view.put("lastSyncAt", orgConfig == null ? null : orgConfig.getLastSyncAt());
        Long activeKfCount = orgId == null ? 0L : kfMapper.selectCount(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .and(w -> w.isNull(WecomKf::getDisabled).or().eq(WecomKf::getDisabled, 0)));
        view.put("authorizedKfCount", activeKfCount == null ? 0 : activeKfCount);
        view.put("authStatus", latest == null ? "NONE" : safe(latest.getStatus()));
        view.put("authorizedCorpId", latest == null ? "" : safe(latest.getAuthorizedCorpId()));
        view.put("authorizedCorpName", latest == null ? "" : safe(latest.getCorpName()));
        view.put("authorizedAt", latest == null ? null : latest.getAuthTime());
        view.put("enterpriseSidePending", latest != null && latest.getEnterpriseSidePending() != null
                && latest.getEnterpriseSidePending() == 1);
        view.put("cleanupStatus", latest == null ? "NONE" : safe(latest.getCleanupStatus()));
        view.put("cleanupAt", latest == null ? null : latest.getCleanupAt());
        view.put("dataPolicy", latest == null ? tokenService.normalizePolicy(
                provider == null ? null : provider.getCancelDataPolicy()) : tokenService.normalizePolicy(latest.getDataPolicy()));
        view.put("lastError", latest == null ? "" : safe(latest.getLastError()));
        return view;
    }

    /** 读取当前机构服务商授权范围（get_auth_info），用于授权范围可视化与权限排查 */
    public Map<String, Object> authInfo(Long orgId) {
        WecomProviderAuth auth = tokenService.activeAuthByOrg(orgId);
        if (auth == null) {
            throw new BizException("当前机构尚无有效的服务商授权，请先完成一键授权");
        }
        WecomProviderTokenService.AuthInfo info = tokenService.getAuthInfo(auth);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgId", orgId);
        view.put("corpId", safe(auth.getAuthorizedCorpId()));
        view.put("corpName", notBlank(info.corpName()) ? info.corpName() : safe(auth.getCorpName()));
        view.put("raw", info.raw());
        return view;
    }

    /** 生成带随机 state 的授权链接（state 服务端映射到机构，一次性使用） */
    public Map<String, Object> createAuthLink(Long orgId, Long userId) {
        if (orgId == null || orgId <= 0) {
            throw new BizException("缺少机构信息，无法生成授权链接");
        }
        WecomProviderConfig config = tokenService.requireConfig();
        WecomProviderTokenService.PreAuth preAuth = tokenService.preAuthCode();
        LocalDateTime now = LocalDateTime.now();
        int expiresIn = preAuth.expiresIn() > 0 ? preAuth.expiresIn() : 1200;
        // state 只允许 a-zA-Z0-9，用随机 32 位十六进制，不带任何机构痕迹
        String state = UUID.randomUUID().toString().replace("-", "");
        WecomProviderState row = new WecomProviderState();
        row.setState(state);
        row.setOrgId(orgId);
        row.setPreAuthCode(preAuth.preAuthCode());
        row.setPreAuthExpireAt(now.plusSeconds(expiresIn));
        row.setCreatedBy(userId);
        row.setCreatedAt(now);
        row.setExpiresAt(now.plusSeconds(expiresIn));
        stateMapper.insert(row);
        String url = AUTH_PAGE + "?suite_id=" + encode(safe(config.getSuiteId()))
                + "&pre_auth_code=" + encode(preAuth.preAuthCode())
                + "&state=" + encode(state);
        log.info("wecom provider auth link created org={} user={} expiresAt={}", orgId, userId, row.getExpiresAt());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("url", url);
        view.put("state", state);
        view.put("orgId", orgId);
        view.put("expiresAt", row.getExpiresAt());
        return view;
    }

    // ---------------- 回调验签与处理 ----------------

    public String verifyCallback(String signature, String timestamp, String nonce, String echostr) {
        WecomProviderConfig config = tokenService.requireCallbackConfig();
        if (!notBlank(echostr)) {
            return "ok";
        }
        if (!WecomCrypto.verify(tokenService.plainToken(config), timestamp, nonce, echostr, signature)) {
            callbackVerifyFailCount.incrementAndGet();
            log.warn("wecom provider callback url verify signature mismatch");
            notifyAlert("verify", "服务商回调 URL 验证签名失败，请核对 Token / EncodingAESKey");
            throw new BizException(403, "服务商回调签名校验失败");
        }
        String plain;
        try {
            plain = WecomCrypto.decrypt(tokenService.plainAesKey(config), echostr);
        } catch (Exception e) {
            throw new BizException(400, "服务商回调校验消息解密失败，请检查 EncodingAESKey");
        }
        log.info("wecom provider callback url verify success");
        return plain;
    }

    /** 指令回调：先快速落库/更新 ticket 并立即返回 success，授权事件异步处理 */
    public String handleCommandCallback(String signature, String timestamp, String nonce, String xml) {
        WecomProviderConfig config = tokenService.requireCallbackConfig();
        if (!WecomCrypto.isValidXml(xml)) {
            throw new BizException(400, "服务商指令回调 XML 格式不合法");
        }
        String encrypt = WecomCrypto.extract(xml, "Encrypt");
        if (!notBlank(encrypt)) {
            throw new BizException(400, "服务商指令回调 XML 缺少 Encrypt 节点");
        }
        if (!WecomCrypto.verify(tokenService.plainToken(config), timestamp, nonce, encrypt, signature)) {
            callbackVerifyFailCount.incrementAndGet();
            log.warn("wecom provider command callback signature mismatch");
            notifyAlert("verify", "服务商指令回调验签失败，请检查回调 Token / EncodingAESKey 配置");
            throw new BizException(403, "服务商指令回调签名校验失败");
        }
        String plain;
        try {
            plain = WecomCrypto.decrypt(tokenService.plainAesKey(config), encrypt);
        } catch (Exception e) {
            throw new BizException(400, "服务商指令回调消息解密失败，请检查 EncodingAESKey");
        }
        String infoType = WecomCrypto.extract(plain, "InfoType");
        if (!notBlank(infoType)) {
            throw new BizException(400, "服务商指令回调缺少 InfoType");
        }
        if (!"suite_ticket".equalsIgnoreCase(infoType)) {
            log.info("wecom provider command callback received type={}", infoType);
        }
        if ("suite_ticket".equalsIgnoreCase(infoType)) {
            String ticket = WecomCrypto.extract(plain, "SuiteTicket");
            if (!notBlank(ticket)) {
                throw new BizException(400, "服务商指令回调缺少 SuiteTicket");
            }
            tokenService.updateSuiteTicket(ticket);
            return "success";
        }
        try {
            enqueueEvent(infoType, plain, timestamp);
        } catch (Exception e) {
            log.warn("wecom provider command callback process failed type={}: {}", infoType, e.getMessage());
            throw new BizException(500, "服务商指令回调处理失败，请稍后重试");
        }
        return "success";
    }

    /** 数据回调：解密后按被授权企业 corpId（ToUserName）路由，异步拉取客服消息 */
    public String handleDataCallback(String signature, String timestamp, String nonce, String xml) {
        WecomProviderConfig config = tokenService.requireCallbackConfig();
        if (!WecomCrypto.isValidXml(xml)) {
            throw new BizException(400, "服务商数据回调 XML 格式不合法");
        }
        String encrypt = WecomCrypto.extract(xml, "Encrypt");
        if (!notBlank(encrypt)) {
            throw new BizException(400, "服务商数据回调 XML 缺少 Encrypt 节点");
        }
        if (!WecomCrypto.verify(tokenService.plainToken(config), timestamp, nonce, encrypt, signature)) {
            callbackVerifyFailCount.incrementAndGet();
            log.warn("wecom provider data callback signature mismatch");
            notifyAlert("verify", "服务商数据回调验签失败，请检查回调 Token / EncodingAESKey 配置");
            throw new BizException(403, "服务商数据回调签名校验失败");
        }
        String plain;
        try {
            plain = WecomCrypto.decrypt(tokenService.plainAesKey(config), encrypt);
        } catch (Exception e) {
            throw new BizException(400, "服务商数据回调消息解密失败，请检查 EncodingAESKey");
        }
        String event = WecomCrypto.extract(plain, "Event");
        if (!"kf_msg_or_event".equalsIgnoreCase(event)) {
            log.info("wecom provider data callback ignored event={}", event);
            return "success";
        }
        String openKfId = WecomCrypto.extract(plain, "OpenKfId");
        String callbackToken = WecomCrypto.extract(plain, "Token");
        if (!notBlank(openKfId)) {
            throw new BizException(400, "服务商数据回调缺少 OpenKfId");
        }
        String corpId = WecomCrypto.extract(plain, "ToUserName");
        if (!notBlank(corpId)) {
            corpId = WecomCrypto.extract(plain, "AuthCorpId");
        }
        if (!notBlank(corpId)) {
            corpId = WecomCrypto.receiveId(tokenService.plainAesKey(config), encrypt);
        }
        if (!notBlank(corpId)) {
            callbackUnboundCorpCount.incrementAndGet();
            log.warn("wecom provider data callback cannot resolve authorized corpId");
            notifyAlert("unbound", "收到无法识别被授权企业 corpId 的服务商数据回调，已忽略");
            return "success";
        }
        WecomProviderAuth auth = tokenService.activeAuthByCorp(corpId.trim());
        if (auth == null) {
            // 授权仍有效期间（企业侧还未取消第三方授权）切回自营/取消授权后回调仍会推来：
            // 明确忽略并记录，绝不兜底路由到其他机构
            WecomProviderAuth any = authMapper.selectOne(new LambdaQueryWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getAuthorizedCorpId, corpId.trim())
                    .orderByDesc(WecomProviderAuth::getId)
                    .last("limit 1"));
            if (any != null) {
                callbackInactiveAuthCount.incrementAndGet();
                log.warn("wecom provider data callback ignored: auth inactive corp={} status={} org={} kf={}",
                        corpId, any.getStatus(), any.getOrgId(), openKfId);
            } else {
                callbackUnboundCorpCount.incrementAndGet();
                log.warn("wecom provider data callback ignored: corp not bound corp={} kf={}", corpId, openKfId);
                notifyAlert("unbound", "收到未绑定机构的服务商数据回调 corp=" + corpId + "，已忽略");
            }
            return "success";
        }
        log.info("wecom provider data callback routed corp={} org={} kf={}", corpId, auth.getOrgId(), openKfId);
        final String kfId = openKfId;
        final String cbToken = callbackToken;
        final Long orgId = auth.getOrgId();
        final String authorizedCorpId = auth.getAuthorizedCorpId();
        try {
            dataExecutor.submit(() -> {
                LoginUser previous = UserContext.current();
                try {
                    if (previous == null) {
                        UserContext.set(new LoginUser(null, orgId, "微信客服服务商回调", "SYSTEM"));
                    }
                    String corpToken = tokenService.corpAccessTokenByOrg(orgId);
                    wecomService.syncProviderKf(orgId, kfId, cbToken, corpToken);
                } catch (Exception e) {
                    log.warn("wecom provider data sync failed org={} corp={} kf={}: {}",
                            orgId, authorizedCorpId, kfId, e.getMessage());
                } finally {
                    if (previous == null) {
                        UserContext.clear();
                    } else {
                        UserContext.set(previous);
                    }
                }
            });
        } catch (Exception e) {
            log.warn("wecom provider data callback dispatch failed org={} kf={}: {}", orgId, kfId, e.getMessage());
            throw new BizException(500, "服务商数据回调处理繁忙，请稍后重试");
        }
        return "success";
    }

    // ---------------- 指令事件队列 ----------------

    private void enqueueEvent(String infoType, String plain, String requestTimestamp) {
        String authCode = WecomCrypto.extract(plain, "AuthCode");
        String authCorpId = WecomCrypto.extract(plain, "AuthCorpId");
        String timeStamp = WecomCrypto.extract(plain, "TimeStamp");
        if (!notBlank(timeStamp)) {
            timeStamp = requestTimestamp;
        }
        String identifier = notBlank(authCode) ? authCode : (notBlank(authCorpId) ? authCorpId : plain);
        // 客户联系事件 XML 没有事件 ID，且同一企业同一秒可能多个客户加好友：按原始明文 hash 做幂等键
        String eventKey = "change_external_contact".equalsIgnoreCase(infoType)
                ? infoType + ":" + sha256(plain).substring(0, 48)
                : infoType + ":" + sha256(identifier + ":" + safe(timeStamp)).substring(0, 48);
        Long existing = eventMapper.selectCount(new LambdaQueryWrapper<WecomProviderEvent>()
                .eq(WecomProviderEvent::getEventKey, eventKey));
        if (existing != null && existing > 0) {
            log.info("wecom provider event duplicate ignored type={} key={}", infoType, eventKey);
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        WecomProviderEvent event = new WecomProviderEvent();
        event.setEventKey(eventKey);
        event.setEventType(infoType.toLowerCase());
        event.setPayload(plain);
        event.setStatus(EVENT_PENDING);
        event.setRetryCount(0);
        event.setCreatedAt(now);
        event.setUpdatedAt(now);
        try {
            eventMapper.insert(event);
        } catch (DuplicateKeyException e) {
            return;
        }
        final Long eventId = event.getId();
        if (eventId != null) {
            eventExecutor.submit(() -> processEvent(eventId));
        }
    }

    @Scheduled(fixedDelay = 10000)
    public void scanEventQueue() {
        try {
            LocalDateTime now = LocalDateTime.now();
            // 进程异常中断导致长时间 PROCESSING 的事件恢复为 PENDING
            eventMapper.update(null, new LambdaUpdateWrapper<WecomProviderEvent>()
                    .eq(WecomProviderEvent::getStatus, EVENT_PROCESSING)
                    .lt(WecomProviderEvent::getUpdatedAt, now.minusMinutes(5))
                    .set(WecomProviderEvent::getStatus, EVENT_PENDING)
                    .set(WecomProviderEvent::getNextRetryAt, now));
            List<WecomProviderEvent> due = eventMapper.selectList(new LambdaQueryWrapper<WecomProviderEvent>()
                    .in(WecomProviderEvent::getStatus, List.of(EVENT_PENDING, EVENT_RETRY))
                    .and(w -> w.isNull(WecomProviderEvent::getNextRetryAt)
                            .or().le(WecomProviderEvent::getNextRetryAt, now))
                    .orderByAsc(WecomProviderEvent::getId)
                    .last("limit 20"));
            for (WecomProviderEvent event : due) {
                processEvent(event.getId());
            }
        } catch (Exception e) {
            log.warn("wecom provider event scan failed: {}", e.getMessage());
        }
    }

    private void processEvent(Long eventId) {
        if (eventId == null) {
            return;
        }
        WecomProviderEvent event = eventMapper.selectById(eventId);
        if (event == null || (!EVENT_PENDING.equals(event.getStatus()) && !EVENT_RETRY.equals(event.getStatus()))) {
            return;
        }
        int claimed = eventMapper.update(null, new LambdaUpdateWrapper<WecomProviderEvent>()
                .eq(WecomProviderEvent::getId, eventId)
                .in(WecomProviderEvent::getStatus, List.of(EVENT_PENDING, EVENT_RETRY))
                .set(WecomProviderEvent::getStatus, EVENT_PROCESSING)
                .set(WecomProviderEvent::getUpdatedAt, LocalDateTime.now()));
        if (claimed <= 0) {
            return;
        }
        try {
            String type = safe(event.getEventType());
            switch (type) {
                case "create_auth" -> handleCreateAuth(event);
                case "change_auth" -> handleChangeAuth(event);
                case "cancel_auth" -> handleCancelAuth(event);
                case "change_external_contact" -> handleExternalContactEvent(event);
                default -> log.info("wecom provider event ignored type={}", type);
            }
            eventMapper.update(null, new LambdaUpdateWrapper<WecomProviderEvent>()
                    .eq(WecomProviderEvent::getId, eventId)
                    .set(WecomProviderEvent::getStatus, EVENT_DONE)
                    .set(WecomProviderEvent::getError, null)
                    .set(WecomProviderEvent::getNextRetryAt, null)
                    .set(WecomProviderEvent::getUpdatedAt, LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("wecom provider event failed id={} type={}: {}", eventId, event.getEventType(), e.getMessage());
            if ("create_auth".equalsIgnoreCase(safe(event.getEventType()))) {
                recordAuthFailureAudit(event, e.getMessage());
            }
            retryOrFail(event, e);
        }
    }

    /** 记录服务商授权失败审计，供接入页展示失败原因；仅在首次失败或不可重试的冲突时记录，避免重试刷屏 */
    private void recordAuthFailureAudit(WecomProviderEvent event, String message) {
        try {
            String detail = "服务商授权未完成：" + safe(message);
            boolean conflict = detail.contains("已绑定其他机构");
            int retryCount = event.getRetryCount() == null ? 0 : event.getRetryCount();
            if (!conflict && retryCount > 0) {
                return;
            }
            String stateValue = WecomCrypto.extract(event.getPayload(), "State");
            if (!notBlank(stateValue)) {
                return;
            }
            WecomProviderState state = stateMapper.selectOne(new LambdaQueryWrapper<WecomProviderState>()
                    .eq(WecomProviderState::getState, stateValue.trim()).last("limit 1"));
            if (state == null || state.getOrgId() == null) {
                return;
            }
            notifyAccessCenter(state.getOrgId(), "PROVIDER_AUTH_FAILED", detail, "服务商授权失败", false);
        } catch (Exception ignored) {
            // 审计失败不影响事件重试
        }
    }

    /**
     * 服务商代管机构的客户联系事件：第三方应用客户联系事件按指令回调推送（InfoType=change_external_contact），
     * 按 AuthCorpId 路由到有效授权机构后复用 WecomCustomerService 加好友入池 / 欢迎语逻辑
     */
    private void handleExternalContactEvent(WecomProviderEvent event) {
        String payload = event.getPayload();
        String corpId = WecomCrypto.extract(payload, "AuthCorpId");
        if (!notBlank(corpId)) {
            corpId = WecomCrypto.extract(payload, "ToUserName");
        }
        if (!notBlank(corpId)) {
            log.warn("wecom provider external contact event missing AuthCorpId eventId={}", event.getId());
            return;
        }
        WecomProviderAuth auth = tokenService.activeAuthByCorp(corpId.trim());
        if (auth == null || auth.getOrgId() == null) {
            log.warn("wecom provider external contact event ignored, auth not active corp={} eventId={}",
                    corpId, event.getId());
            return;
        }
        wecomCustomerService.handleProviderExternalEvent(auth.getOrgId(), payload);
    }

    private void handleCreateAuth(WecomProviderEvent event) throws Exception {
        String payload = event.getPayload();
        String authCode = WecomCrypto.extract(payload, "AuthCode");
        if (!notBlank(authCode)) {
            throw new BizException("授权成功回调缺少临时授权码 AuthCode");
        }
        LocalDateTime now = LocalDateTime.now();
        WecomProviderTokenService.PermanentCodeResult result = tokenService.getPermanentCode(authCode);
        String corpId = result.authorizedCorpId().trim();
        String stateValue = result.state();
        if (!notBlank(stateValue)) {
            stateValue = WecomCrypto.extract(payload, "State");
        }
        WecomProviderState state = null;
        Long orgId = null;
        if (notBlank(stateValue)) {
            state = stateMapper.selectOne(new LambdaQueryWrapper<WecomProviderState>()
                    .eq(WecomProviderState::getState, stateValue.trim()).last("limit 1"));
            if (state != null && state.getOrgId() != null) {
                boolean expired = state.getUsedAt() == null && state.getExpiresAt() != null
                        && state.getExpiresAt().isBefore(now);
                if (expired) {
                    log.warn("wecom provider create_auth state expired state={}", stateValue.trim());
                } else {
                    orgId = state.getOrgId();
                }
            } else {
                log.warn("wecom provider create_auth state not found state={}", stateValue.trim());
            }
        }
        // 同一授权企业可能因历史取消/停用留下多条记录：只有 ACTIVE / PENDING 记录才阻止改绑到其他机构，
        // 已取消（CANCELED）/已停用（DISABLED）的历史记录不应阻止企业重新授权到其他机构。
        List<WecomProviderAuth> corpAuths = authMapper.selectList(new LambdaQueryWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getAuthorizedCorpId, corpId)
                .orderByDesc(WecomProviderAuth::getId));
        WecomProviderAuth liveOtherOrg = null;
        WecomProviderAuth liveSameOrg = null;
        for (WecomProviderAuth item : corpAuths) {
            String st = safe(item.getStatus()).toUpperCase(Locale.ROOT);
            boolean live = WecomProviderTokenService.AUTH_ACTIVE.equals(st) || "PENDING".equals(st);
            if (!live) {
                continue;
            }
            if (item.getOrgId() == null) {
                if (liveSameOrg == null) {
                    liveSameOrg = item;
                }
            } else if (orgId == null || Objects.equals(item.getOrgId(), orgId)) {
                if (liveSameOrg == null) {
                    liveSameOrg = item;
                }
                if (orgId == null) {
                    // 测试服务授权可能不带 state：沿用当前有效授权绑定的机构
                    orgId = item.getOrgId();
                    log.info("wecom provider create_auth bound by existing auth org={} corp={}", orgId, corpId);
                }
            } else if (liveOtherOrg == null) {
                liveOtherOrg = item;
            }
        }
        if (liveOtherOrg != null && orgId != null && !Objects.equals(liveOtherOrg.getOrgId(), orgId)) {
            // 该 corp 当前仍有效绑定在其他机构：不自动改绑，记录告警并让事件失败进入监控
            log.error("wecom provider create_auth rejected: corp={} already bound org={} stateOrg={}",
                    corpId, liveOtherOrg.getOrgId(), orgId);
            notifyAlert("auth_conflict", "授权企业 " + corpId + " 已绑定其他机构，拒绝自动改绑");
            throw new BizException("授权企业 " + corpId + " 当前仍绑定其他机构（#" + liveOtherOrg.getOrgId()
                    + "），如需更换请先在平台管理员处停用旧授权");
        }
        if (orgId == null) {
            // 微信客服服务商后台「测试服务」直接授权时可能不携带我们生成的 state：
            // 若平台上只有一个有效的待授权机构 state，则归属到该机构（仍要求是最近生成的有效授权链接）。
            WecomProviderState pending = findSinglePendingState(now);
            if (pending != null && pending.getOrgId() != null) {
                state = pending;
                orgId = pending.getOrgId();
                log.info("wecom provider create_auth bound by single pending state org={} corp={}", orgId, corpId);
            }
        }
        WecomProviderAuth existing = null;
        if (orgId != null) {
            WecomProviderAuth pendingUnbound = null;
            WecomProviderAuth inactiveFallback = null;
            for (WecomProviderAuth item : corpAuths) {
                String st = safe(item.getStatus()).toUpperCase(Locale.ROOT);
                if (item.getOrgId() != null && Objects.equals(item.getOrgId(), orgId)) {
                    if (WecomProviderTokenService.AUTH_ACTIVE.equals(st) || "PENDING".equals(st)) {
                        existing = item;
                        break;
                    }
                    if (existing == null) {
                        existing = item;
                    }
                } else if (item.getOrgId() == null && "PENDING".equals(st) && pendingUnbound == null) {
                    pendingUnbound = item;
                } else if (inactiveFallback == null
                        && (WecomProviderTokenService.AUTH_CANCELED.equals(st)
                        || WecomProviderTokenService.AUTH_DISABLED.equals(st))) {
                    inactiveFallback = item;
                }
            }
            if (existing == null) {
                existing = pendingUnbound;
            }
            if (existing == null) {
                // authorized_corp_id 有唯一约束：历史上已取消/停用的授权记录不能另插新行，复用该记录改绑到当前机构
                existing = inactiveFallback;
            }
        } else {
            existing = liveSameOrg != null ? liveSameOrg : (corpAuths.isEmpty() ? null : corpAuths.get(0));
        }
        Long previousOrgId = existing == null ? null : existing.getOrgId();
        boolean rebindInactiveFromOtherOrg = existing != null && previousOrgId != null
                && !Objects.equals(previousOrgId, orgId);
        if (orgId == null) {
            // 无法确定机构归属时也要先保存永久授权码，避免临时授权码被消耗后再次重试报 40078；待人工绑定
            WecomProviderAuth pendingAuth = existing != null ? existing : new WecomProviderAuth();
            if (pendingAuth.getId() == null) {
                pendingAuth.setAuthorizedCorpId(corpId);
                pendingAuth.setCreatedAt(now);
            }
            if (notBlank(result.corpName())) {
                pendingAuth.setCorpName(result.corpName());
            }
            pendingAuth.setPermanentCode(tokenService.encryptForStore(result.permanentCode()));
            pendingAuth.setStatus("PENDING");
            pendingAuth.setUpdatedAt(now);
            if (pendingAuth.getId() == null) {
                authMapper.insert(pendingAuth);
            } else {
                authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                        .eq(WecomProviderAuth::getId, pendingAuth.getId())
                        .set(WecomProviderAuth::getCorpName, pendingAuth.getCorpName())
                        .set(WecomProviderAuth::getPermanentCode, pendingAuth.getPermanentCode())
                        .set(WecomProviderAuth::getStatus, "PENDING")
                        .set(WecomProviderAuth::getUpdatedAt, now));
            }
            log.warn("wecom provider create_auth unresolved org, saved pending auth corp={} corpName={}",
                    corpId, result.corpName());
            notifyAlert("auth_unbound", "收到未携带合法 state 的授权事件，企业 " + corpId
                    + " 已保存为待绑定（不会自动绑定机构），请重新通过授权链接发起");
            return;
        }
        boolean leftoverCanceledData = existing != null
                && WecomProviderTokenService.AUTH_CANCELED.equals(safe(existing.getStatus()).toUpperCase(Locale.ROOT))
                && (!"DONE".equals(existing.getCleanupStatus())
                || !WecomProviderTokenService.POLICY_DELETE.equals(tokenService.normalizePolicy(existing.getDataPolicy())));
        if (leftoverCanceledData) {
            // 上一次取消授权清理未完成或曾按旧策略脱敏保留：重新授权前先彻底删除残留数据，避免再次出现「已脱敏客户」
            // 若复用其他机构的历史取消记录，残留数据属于原机构，清理原机构而不是新机构
            Long leftoverOrgId = rebindInactiveFromOtherOrg ? previousOrgId : orgId;
            try {
                Map<String, Object> cleaned = wecomService.cleanupOrgData(leftoverOrgId, WecomProviderTokenService.POLICY_DELETE);
                log.info("audit wecom provider reauth cleanup leftover org={} corp={} result={}", leftoverOrgId, corpId, cleaned);
            } catch (Exception e) {
                log.error("wecom provider reauth cleanup leftover failed org={} corp={}: {}", leftoverOrgId, corpId, e.getMessage());
                throw new BizException("重新授权前清理历史取消授权数据失败，请稍后重试");
            }
        }
        if (rebindInactiveFromOtherOrg) {
            log.info("wecom provider create_auth rebind inactive auth id={} oldOrg={} newOrg={} corp={}",
                    existing.getId(), previousOrgId, orgId, corpId);
        }
        // 同一时刻一个机构只允许一个 ACTIVE 授权：重授权成另一家企业时先解绑旧企业并停用旧账号路由
        List<WecomProviderAuth> otherActive = authMapper.selectList(new LambdaQueryWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getOrgId, orgId)
                .eq(WecomProviderAuth::getStatus, WecomProviderTokenService.AUTH_ACTIVE)
                .ne(WecomProviderAuth::getAuthorizedCorpId, corpId));
        for (WecomProviderAuth old : otherActive) {
            authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getId, old.getId())
                    .set(WecomProviderAuth::getStatus, WecomProviderTokenService.AUTH_DISABLED)
                    .set(WecomProviderAuth::getPermanentCode, null)
                    .set(WecomProviderAuth::getCorpAccessToken, null)
                    .set(WecomProviderAuth::getCorpTokenExpireAt, null)
                    .set(WecomProviderAuth::getLastError, "已更换授权企业")
                    .set(WecomProviderAuth::getUpdatedAt, now));
            log.info("wecom provider reauth unbind old corp={} org={} newCorp={}", old.getAuthorizedCorpId(), orgId, corpId);
        }
        // 保存授权记录（永久授权码先落库，后续 token/账号同步失败也不会丢失）
        WecomProviderAuth auth = existing != null ? existing : new WecomProviderAuth();
        boolean codeChanged = existing != null
                && !Objects.equals(tokenService.plainPermanentCode(existing), result.permanentCode());
        if (auth.getId() == null) {
            auth.setAuthorizedCorpId(corpId);
            auth.setCreatedAt(now);
        }
        auth.setOrgId(orgId);
        if (notBlank(result.corpName())) {
            auth.setCorpName(result.corpName());
        }
        auth.setPermanentCode(result.permanentCode());
        auth.setStatus(WecomProviderTokenService.AUTH_ACTIVE);
        auth.setEnterpriseSidePending(0);
        auth.setCleanupStatus("NONE");
        auth.setCleanupAt(null);
        auth.setLastError(null);
        auth.setAuthTime(now);
        auth.setUpdatedAt(now);
        if (codeChanged) {
            auth.setCorpAccessToken(null);
            auth.setCorpTokenExpireAt(null);
        }
        if (auth.getId() == null) {
            auth.setPermanentCode(tokenService.encryptForStore(result.permanentCode()));
            authMapper.insert(auth);
        } else {
            authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getId, auth.getId())
                    .set(WecomProviderAuth::getOrgId, orgId)
                    .set(WecomProviderAuth::getCorpName, auth.getCorpName())
                    .set(WecomProviderAuth::getPermanentCode, tokenService.encryptForStore(result.permanentCode()))
                    .set(WecomProviderAuth::getStatus, WecomProviderTokenService.AUTH_ACTIVE)
                    .set(WecomProviderAuth::getEnterpriseSidePending, 0)
                    .set(WecomProviderAuth::getCleanupStatus, "NONE")
                    .set(WecomProviderAuth::getCleanupAt, null)
                    .set(WecomProviderAuth::getLastError, null)
                    .set(WecomProviderAuth::getAuthTime, now)
                    .set(WecomProviderAuth::getUpdatedAt, now)
                    .set(codeChanged, WecomProviderAuth::getCorpAccessToken, null)
                    .set(codeChanged, WecomProviderAuth::getCorpTokenExpireAt, null));
        }
        if (state != null && state.getId() != null && state.getUsedAt() == null && Objects.equals(state.getOrgId(), orgId)) {
            stateMapper.update(null, new LambdaUpdateWrapper<WecomProviderState>()
                    .eq(WecomProviderState::getId, state.getId())
                    .set(WecomProviderState::getUsedAt, now));
        }
        try {
            WecomProviderAuth refreshed = tokenService.refreshCorpToken(auth);
            String corpToken = tokenService.plainCorpAccessToken(refreshed);
            activateProviderMode(orgId);
            clearOrgKfRoutes(orgId);
            syncProviderKfAccounts(orgId, corpToken);
        } catch (Exception e) {
            // 永久授权码已落库，token 后续调用会自动重试获取；这里不让事件重试去重复消耗已用过的临时授权码
            log.warn("wecom provider post-auth setup failed org={} corp={}: {}", orgId, corpId, e.getMessage());
            authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getId, auth.getId())
                    .set(WecomProviderAuth::getLastError, e.getMessage() == null ? "授权后初始化失败"
                            : e.getMessage().substring(0, Math.min(280, e.getMessage().length())))
                    .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
            try {
                activateProviderMode(orgId);
            } catch (Exception ignored) {
                // ignore
            }
        }
        log.info("audit wecom provider authorized org={} corp={} corpName={}",
                orgId, corpId, safe(result.corpName()));
        notifyAccessCenter(orgId, "PROVIDER_AUTH_SUCCESS",
                "服务商一键授权成功：" + corpId + (notBlank(result.corpName()) ? " · " + result.corpName() : ""),
                "服务商授权成功", true);
    }

    private void notifyAccessCenter(Long orgId, String action, String detail, String reason, boolean recalc) {
        if (orgId == null) {
            return;
        }
        try {
            WecomAccessCenterService accessCenter = accessCenterProvider == null ? null : accessCenterProvider.getIfAvailable();
            if (accessCenter == null) {
                return;
            }
            accessCenter.recordAudit(orgId, action, detail, reason);
            if (recalc) {
                accessCenter.recalculateProviderCapabilities(orgId, reason, true);
            }
        } catch (Exception e) {
            log.warn("wecom access center hook failed org={} action={}: {}", orgId, action, e.getMessage());
        }
    }

    private Long findOrgIdByCorpId(String corpId) {
        if (!notBlank(corpId)) {
            return null;
        }
        WecomConfig config = configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getCorpId, corpId.trim())
                .orderByAsc(WecomConfig::getId)
                .last("limit 1"));
        return config == null ? null : config.getOrgId();
    }

    /** 找出平台最近生成且仍有效、尚未使用的 state；仅当只归属一个机构时才用于无 state 的测试服务授权兜底 */
    private WecomProviderState findSinglePendingState(LocalDateTime now) {
        List<WecomProviderState> pending = stateMapper.selectList(new LambdaQueryWrapper<WecomProviderState>()
                .isNull(WecomProviderState::getUsedAt)
                .gt(WecomProviderState::getExpiresAt, now)
                .orderByDesc(WecomProviderState::getId));
        if (pending.isEmpty()) {
            return null;
        }
        Long onlyOrgId = null;
        for (WecomProviderState item : pending) {
            if (item.getOrgId() == null) {
                continue;
            }
            if (onlyOrgId == null) {
                onlyOrgId = item.getOrgId();
            } else if (!Objects.equals(onlyOrgId, item.getOrgId())) {
                return null;
            }
        }
        return onlyOrgId == null ? null : pending.get(0);
    }

    private void handleChangeAuth(WecomProviderEvent event) throws Exception {
        String corpId = WecomCrypto.extract(event.getPayload(), "AuthCorpId");
        if (!notBlank(corpId)) {
            return;
        }
        WecomProviderAuth auth = tokenService.activeAuthByCorp(corpId.trim());
        if (auth == null) {
            log.warn("wecom provider change_auth unknown or inactive corp={}", corpId);
            return;
        }
        if (auth.getOrgId() != null) {
            wecomCustomerService.markProviderAuthChanged(auth.getOrgId());
        }
        String lastError = null;
        try {
            WecomProviderTokenService.AuthInfo info = tokenService.getAuthInfo(auth);
            if (info != null && notBlank(info.corpName()) && !Objects.equals(info.corpName(), auth.getCorpName())) {
                auth.setCorpName(info.corpName());
                authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                        .eq(WecomProviderAuth::getId, auth.getId())
                        .set(WecomProviderAuth::getCorpName, info.corpName())
                        .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
            }
        } catch (Exception e) {
            lastError = "刷新授权信息失败：" + e.getMessage();
            log.warn("wecom provider change_auth refresh auth info failed corp={}: {}", corpId, e.getMessage());
        }
        try {
            WecomProviderAuth refreshed = tokenService.refreshCorpToken(auth);
            String corpToken = tokenService.plainCorpAccessToken(refreshed);
            // 完整刷新：用企业 token 校验微信客服接口权限，权限被收回时停止同步并提示重新授权
            verifyKfPermission(corpToken);
            syncProviderKfAccounts(auth.getOrgId(), corpToken);
            authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getId, auth.getId())
                    .set(WecomProviderAuth::getLastError, lastError)
                    .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
            log.info("audit wecom provider change_auth refreshed org={} corp={} corpName={}",
                    auth.getOrgId(), corpId, safe(auth.getCorpName()));
            notifyAccessCenter(auth.getOrgId(), "PROVIDER_AUTH_CHANGE",
                    "服务商授权范围或权限发生变更：" + corpId, "授权变更自动重算", true);
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (isKfPermissionError(message)) {
                // 授权仍在但微信客服权限被收回：停止同步，标记需重新授权并触发监控告警
                authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                        .eq(WecomProviderAuth::getId, auth.getId())
                        .set(WecomProviderAuth::getStatus, WecomProviderTokenService.AUTH_REAUTH_REQUIRED)
                        .set(WecomProviderAuth::getCorpAccessToken, null)
                        .set(WecomProviderAuth::getCorpTokenExpireAt, null)
                        .set(WecomProviderAuth::getLastError, truncate(message, 280))
                        .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
                wecomService.clearOrgSyncState(auth.getOrgId());
                log.error("wecom provider change_auth kf permission revoked org={} corp={}: {}",
                        auth.getOrgId(), corpId, message);
                notifyAlert("reauth_" + auth.getId(), "授权企业 " + corpId + " 的微信客服权限可能已被收回，请重新授权");
                notifyAccessCenter(auth.getOrgId(), "PROVIDER_AUTH_CHANGE",
                        "授权权限被收回，需重新授权：" + message, "授权权限被收回", true);
            } else {
                authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                        .eq(WecomProviderAuth::getId, auth.getId())
                        .set(WecomProviderAuth::getLastError, truncate(message, 280))
                        .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
                log.warn("wecom provider change_auth refresh failed org={} corp={}: {}",
                        auth.getOrgId(), corpId, message);
                throw e;
            }
        }
    }

    private boolean isKfPermissionError(String message) {
        if (!notBlank(message)) {
            return false;
        }
        return message.contains("48001") || message.contains("48002") || message.contains("48007")
                || message.contains("60011") || message.contains("95012") || message.contains("95013");
    }

    private void verifyKfPermission(String corpToken) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("offset", 0);
        body.put("limit", 1);
        callKfApi(corpToken, "/kf/account/list", body);
    }

    private void handleCancelAuth(WecomProviderEvent event) throws Exception {
        String corpId = WecomCrypto.extract(event.getPayload(), "AuthCorpId");
        if (!notBlank(corpId)) {
            return;
        }
        List<WecomProviderAuth> list = authMapper.selectList(new LambdaQueryWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getAuthorizedCorpId, corpId.trim()));
        // 按微信客服官方要求：收到取消授权通知后必须删除该企业所有相关数据，固定 DELETE，不再脱敏保留
        String policy = WecomProviderTokenService.POLICY_DELETE;
        LocalDateTime now = LocalDateTime.now();
        for (WecomProviderAuth auth : list) {
            String authStatus = safe(auth.getStatus()).toUpperCase(Locale.ROOT);
            // 同一企业可能因历史改绑留有多条记录：只处理当前有效/待重新授权的记录，避免重复清理其他机构数据
            if (!WecomProviderTokenService.AUTH_ACTIVE.equals(authStatus)
                    && !WecomProviderTokenService.AUTH_REAUTH_REQUIRED.equals(authStatus)
                    && !"PENDING".equals(authStatus)) {
                log.info("wecom provider cancel_auth skip inactive auth id={} org={} status={}",
                        auth.getId(), auth.getOrgId(), authStatus);
                continue;
            }
            // 取消授权：立即删除授权信息与 token（永久授权码/企业 token 清空），按策略执行数据清理任务
            authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getId, auth.getId())
                    .set(WecomProviderAuth::getStatus, WecomProviderTokenService.AUTH_CANCELED)
                    .set(WecomProviderAuth::getPermanentCode, null)
                    .set(WecomProviderAuth::getCorpAccessToken, null)
                    .set(WecomProviderAuth::getCorpTokenExpireAt, null)
                    .set(WecomProviderAuth::getEnterpriseSidePending, 0)
                    .set(WecomProviderAuth::getDataPolicy, policy)
                    .set(WecomProviderAuth::getCleanupStatus, "PENDING")
                    .set(WecomProviderAuth::getCleanupAt, null)
                    .set(WecomProviderAuth::getUpdatedAt, now));
            if (auth.getOrgId() != null) {
                try {
                    Map<String, Object> result = executeOrgCleanup(auth.getId(), auth.getOrgId(), policy);
                    log.info("audit wecom provider canceled corp={} org={} policy={} cleanup={}",
                            corpId, auth.getOrgId(), policy, result);
                } catch (Exception e) {
                    log.error("wecom provider cancel cleanup failed auth={} org={} policy={}: {}",
                            auth.getId(), auth.getOrgId(), policy, e.getMessage());
                    notifyAlert("cleanup_" + auth.getId(),
                            "企业取消授权后数据清理失败 org=" + auth.getOrgId() + "：" + e.getMessage());
                }
                notifyAccessCenter(auth.getOrgId(), "PROVIDER_AUTH_CANCEL",
                        "企业取消服务商授权：" + corpId + "，策略 " + policy, "企业取消授权", true);
            }
        }
        notifyAlert("cancel_" + corpId, "授权企业 " + corpId + " 已取消授权，已停用同步并按策略 " + policy + " 处理数据");
    }

    private Map<String, Object> executeOrgCleanup(Long authId, Long orgId, String policy) {
        String normalized = tokenService.normalizePolicy(policy);
        try {
            Map<String, Object> result = wecomService.cleanupOrgData(orgId, normalized);
            authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getId, authId)
                    .set(WecomProviderAuth::getDataPolicy, normalized)
                    .set(WecomProviderAuth::getCleanupStatus, "DONE")
                    .set(WecomProviderAuth::getCleanupAt, LocalDateTime.now())
                    .set(WecomProviderAuth::getLastError, null)
                    .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
            return result;
        } catch (Exception e) {
            authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getId, authId)
                    .set(WecomProviderAuth::getDataPolicy, normalized)
                    .set(WecomProviderAuth::getCleanupStatus, "FAILED")
                    .set(WecomProviderAuth::getLastError, truncate(
                            e.getMessage() == null ? "清理失败" : e.getMessage(), 280))
                    .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
            throw e;
        }
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private void retryOrFail(WecomProviderEvent event, Exception e) {
        LocalDateTime now = LocalDateTime.now();
        int retry = (event.getRetryCount() == null ? 0 : event.getRetryCount()) + 1;
        boolean createAuth = "create_auth".equalsIgnoreCase(event.getEventType());
        boolean withinAuthWindow = !createAuth || (event.getCreatedAt() != null
                && event.getCreatedAt().plusMinutes(9).isAfter(now));
        String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        // 授权企业仍有效绑定在其他机构属于确定性冲突，重试只会重复消耗已失效的临时授权码，直接标记失败
        boolean permanentConflict = createAuth && error.contains("已绑定其他机构");
        boolean retryable = !permanentConflict && withinAuthWindow && retry <= (createAuth ? 20 : 3);
        if (error.length() > 480) {
            error = error.substring(0, 480);
        }
        LambdaUpdateWrapper<WecomProviderEvent> update = new LambdaUpdateWrapper<WecomProviderEvent>()
                .eq(WecomProviderEvent::getId, event.getId())
                .set(WecomProviderEvent::getRetryCount, retry)
                .set(WecomProviderEvent::getError, error)
                .set(WecomProviderEvent::getUpdatedAt, now);
        if (retryable) {
            // 指数退避：15s、30s、60s、120s、240s 封顶 300s，避免瞬时故障时高频重试
            long delay = Math.min(300L, 15L * (1L << Math.min(retry - 1, 4)));
            update.set(WecomProviderEvent::getStatus, EVENT_RETRY)
                    .set(WecomProviderEvent::getNextRetryAt, now.plusSeconds(delay));
        } else {
            update.set(WecomProviderEvent::getStatus, EVENT_FAILED)
                    .set(WecomProviderEvent::getNextRetryAt, null);
            notifyAlert("event_failed_" + event.getId(),
                    "指令回调事件处理失败（type=" + event.getEventType() + "）："
                            + (error.length() > 200 ? error.substring(0, 200) : error));
        }
        eventMapper.update(null, update);
    }

    // ---------------- 激活/账号同步 ----------------

    /** 切换机构为服务商代管模式：停用自营同步状态并清旧游标，由服务商 token 重新同步 */
    private void activateProviderMode(Long orgId) {
        WecomConfig config = configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, orgId).last("limit 1"));
        LocalDateTime now = LocalDateTime.now();
        if (config == null) {
            config = new WecomConfig();
            config.setOrgId(orgId);
            config.setMode(WecomService.MODE_STANDALONE);
            config.setAccessMode(WecomService.ACCESS_PROVIDER);
            config.setEnabled(1);
            config.setHandoffStrategy(WecomService.STRATEGY_LEAST_ACTIVE);
            config.setHandoffPrompt(1);
            config.setCardOnHandoff(0);
            config.setCardQrFallback(1);
            config.setAutoReply(1);
            config.setAutoReplyMax(15);
            config.setHumanDelay(1);
            config.setAiSuggest(1);
            config.setUpdatedAt(now);
            configMapper.insert(config);
        } else {
            configMapper.update(null, new LambdaUpdateWrapper<WecomConfig>()
                    .eq(WecomConfig::getId, config.getId())
                    .set(WecomConfig::getMode, WecomService.MODE_STANDALONE)
                    .set(WecomConfig::getAccessMode, WecomService.ACCESS_PROVIDER)
                    .set(WecomConfig::getEnabled, 1)
                    .set(WecomConfig::getUpdatedAt, now));
        }
        // 清理原先自营模式的 token 缓存与 sync_msg 游标，避免新旧消费者同时拉取
        wecomService.clearOrgSyncState(orgId);
    }

    public List<Map<String, Object>> syncKfAccountsForOrg(Long orgId) {
        WecomProviderAuth auth = tokenService.activeAuthByOrg(orgId);
        if (auth == null) {
            throw new BizException("当前机构尚未完成微信客服服务商授权，无法同步客服账号");
        }
        return syncProviderKfAccounts(orgId, tokenService.corpAccessToken(auth));
    }

    // ---------------- 二期：接入方式切换/授权运维 ----------------

    /** 显式切换机构接入方式：PROVIDER 服务商代管 / SELF 自营模式（切换时清旧同步状态并对齐客服账号） */
    public Map<String, Object> switchAccessMode(Long orgId, String targetMode) {
        if (orgId == null) {
            throw new BizException("缺少机构信息");
        }
        String target = "PROVIDER".equalsIgnoreCase(safe(targetMode)) ? WecomService.ACCESS_PROVIDER
                : ("SELF".equalsIgnoreCase(safe(targetMode)) ? WecomService.ACCESS_SELF : "");
        if (!notBlank(target)) {
            throw new BizException("接入方式只能是 PROVIDER 或 SELF");
        }
        LocalDateTime now = LocalDateTime.now();
        WecomConfig config = configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, orgId).last("limit 1"));
        if (WecomService.ACCESS_PROVIDER.equals(target)) {
            WecomProviderAuth auth = tokenService.activeAuthByOrg(orgId);
            if (auth == null) {
                throw new BizException("当前机构尚未完成微信客服服务商授权，请先生成授权链接并完成企业授权");
            }
            if (config == null) {
                config = new WecomConfig();
                config.setOrgId(orgId);
                config.setMode(WecomService.MODE_STANDALONE);
                config.setAccessMode(WecomService.ACCESS_PROVIDER);
                config.setEnabled(1);
                config.setHandoffStrategy(WecomService.STRATEGY_LEAST_ACTIVE);
                config.setHandoffPrompt(1);
                config.setCardOnHandoff(0);
                config.setCardQrFallback(1);
                config.setAutoReply(1);
                config.setAutoReplyMax(15);
                config.setHumanDelay(1);
                config.setAiSuggest(1);
                config.setUpdatedAt(now);
                configMapper.insert(config);
            } else {
                configMapper.update(null, new LambdaUpdateWrapper<WecomConfig>()
                        .eq(WecomConfig::getId, config.getId())
                        .set(WecomConfig::getMode, WecomService.MODE_STANDALONE)
                        .set(WecomConfig::getAccessMode, WecomService.ACCESS_PROVIDER)
                        .set(WecomConfig::getEnabled, 1)
                        .set(WecomConfig::getUpdatedAt, now));
            }
            // 切换冲突处理：停用自营同步状态、清空旧游标、停用旧账号路由后再按服务商 token 重新同步账号
            authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getId, auth.getId())
                    .set(WecomProviderAuth::getEnterpriseSidePending, 0)
                    .set(WecomProviderAuth::getUpdatedAt, now));
            wecomService.clearOrgSyncState(orgId);
            clearOrgKfRoutes(orgId);
            syncProviderKfAccounts(orgId, tokenService.corpAccessToken(auth));
            log.info("audit wecom provider switched org={} accessMode=PROVIDER corp={}", orgId, auth.getAuthorizedCorpId());
        } else {
            List<WecomProviderAuth> active = authMapper.selectList(new LambdaQueryWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getOrgId, orgId)
                    .eq(WecomProviderAuth::getStatus, WecomProviderTokenService.AUTH_ACTIVE));
            for (WecomProviderAuth auth : active) {
                authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                        .eq(WecomProviderAuth::getId, auth.getId())
                        .set(WecomProviderAuth::getStatus, WecomProviderTokenService.AUTH_DISABLED)
                        .set(WecomProviderAuth::getCorpAccessToken, null)
                        .set(WecomProviderAuth::getCorpTokenExpireAt, null)
                        // 本地停用 ≠ 企业侧已取消第三方授权：标记待企业侧处理
                        .set(WecomProviderAuth::getEnterpriseSidePending, 1)
                        .set(WecomProviderAuth::getUpdatedAt, now));
            }
            if (config != null) {
                configMapper.update(null, new LambdaUpdateWrapper<WecomConfig>()
                        .eq(WecomConfig::getId, config.getId())
                        .set(WecomConfig::getAccessMode, WecomService.ACCESS_SELF)
                        .set(WecomConfig::getEnabled, 1)
                        .set(WecomConfig::getUpdatedAt, now));
            }
            // 切回自营：清空服务商同步游标与旧 token 缓存，历史数据保留；企业侧需自行取消第三方授权并重新开启内部接入
            wecomService.clearOrgSyncState(orgId);
            log.info("audit wecom provider switched org={} accessMode=SELF disabledAuths={} enterpriseSidePending=true",
                    orgId, active.size());
        }
        notifyAccessCenter(orgId, "PROVIDER_SWITCH", "切换接入方式为 " + target + "（" + orgId + "）",
                "切换接入方式自动重算", true);
        return status(orgId);
    }

    /** 机构侧确认已完成企业侧（微信客服后台）取消第三方授权、重新开启内部接入并核对自营回调 */
    public Map<String, Object> markEnterpriseSideDone(Long orgId) {
        if (orgId == null) {
            throw new BizException("缺少机构信息");
        }
        authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getOrgId, orgId)
                .eq(WecomProviderAuth::getEnterpriseSidePending, 1)
                .set(WecomProviderAuth::getEnterpriseSidePending, 0)
                .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
        log.info("audit provider enterprise side done org={}", orgId);
        return status(orgId);
    }

    /** 停用机构下全部客服账号路由（重授权/切换代管时先清旧路由，再由同步结果恢复有效账号） */
    private void clearOrgKfRoutes(Long orgId) {
        kfMapper.update(null, new LambdaUpdateWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .set(WecomKf::getDisabled, 1)
                .set(WecomKf::getSyncCursor, null));
    }

    /** 平台管理员批量运维：查看全部服务商授权绑定 */
    public List<Map<String, Object>> listAuths() {
        List<WecomProviderAuth> list = authMapper.selectList(new LambdaQueryWrapper<WecomProviderAuth>()
                .orderByDesc(WecomProviderAuth::getUpdatedAt).orderByDesc(WecomProviderAuth::getId));
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> result = new ArrayList<>();
        for (WecomProviderAuth auth : list) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", auth.getId());
            item.put("orgId", auth.getOrgId());
            item.put("orgName", orgName(auth.getOrgId()));
            item.put("authorizedCorpId", safe(auth.getAuthorizedCorpId()));
            item.put("corpName", safe(auth.getCorpName()));
            item.put("status", safe(auth.getStatus()));
            item.put("authTime", auth.getAuthTime());
            item.put("corpTokenExpireAt", auth.getCorpTokenExpireAt());
            item.put("tokenValid", notBlank(tokenService.plainCorpAccessToken(auth))
                    && auth.getCorpTokenExpireAt() != null
                    && auth.getCorpTokenExpireAt().isAfter(now));
            item.put("enterpriseSidePending", auth.getEnterpriseSidePending() != null && auth.getEnterpriseSidePending() == 1);
            item.put("needsCleanup", needsCleanup(auth));
            item.put("dataPolicy", tokenService.normalizePolicy(auth.getDataPolicy()));
            item.put("cleanupStatus", safe(auth.getCleanupStatus()));
            item.put("cleanupAt", auth.getCleanupAt());
            item.put("lastError", safe(auth.getLastError()));
            item.put("updatedAt", auth.getUpdatedAt());
            result.add(item);
        }
        return result;
    }

    /** 是否仍有待执行的取消授权数据清理：已取消/停用/需重新授权且清理状态不是 DONE */
    private boolean needsCleanup(WecomProviderAuth auth) {
        if (auth == null) {
            return false;
        }
        String status = safe(auth.getStatus());
        if (!List.of("CANCELED", "DISABLED", WecomProviderTokenService.AUTH_REAUTH_REQUIRED).contains(status)) {
            return false;
        }
        return !"DONE".equalsIgnoreCase(safe(auth.getCleanupStatus()));
    }

    /** 平台管理员：按授权记录 ID 停用并切回自营（保留历史数据） */
    public Map<String, Object> adminDisableAuth(Long authId) {
        WecomProviderAuth auth = authId == null ? null : authMapper.selectById(authId);
        if (auth == null) {
            throw new BizException("授权记录不存在");
        }
        if (auth.getOrgId() != null && WecomProviderTokenService.AUTH_ACTIVE.equals(auth.getStatus())) {
            switchAccessMode(auth.getOrgId(), WecomService.ACCESS_SELF);
        }
        return status(auth.getOrgId());
    }

    /** 平台管理员：按授权记录 ID 重新同步客服账号 */
    public List<Map<String, Object>> adminSyncAccounts(Long authId) {
        WecomProviderAuth auth = authId == null ? null : authMapper.selectById(authId);
        if (auth == null) {
            throw new BizException("授权记录不存在");
        }
        if (!WecomProviderTokenService.AUTH_ACTIVE.equals(auth.getStatus()) || auth.getOrgId() == null) {
            throw new BizException("该授权记录未处于有效授权状态，无法同步客服账号");
        }
        return syncProviderKfAccounts(auth.getOrgId(), tokenService.corpAccessToken(auth));
    }

    /** 平台管理员：手动/重试执行取消授权后的数据清理任务 */
    public Map<String, Object> adminCleanupAuth(Long authId, String policy) {
        WecomProviderAuth auth = authId == null ? null : authMapper.selectById(authId);
        if (auth == null) {
            throw new BizException("授权记录不存在");
        }
        if (WecomProviderTokenService.AUTH_ACTIVE.equals(auth.getStatus())) {
            throw new BizException("该授权仍处于有效状态，不能执行取消授权数据清理；请先停用授权");
        }
        // 取消授权后的清理必须彻底删除该企业全部相关数据，忽略历史策略参数
        String targetPolicy = WecomProviderTokenService.POLICY_DELETE;
        // 清理前确保授权信息与 token 已删除
        authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getId, authId)
                .set(WecomProviderAuth::getPermanentCode, null)
                .set(WecomProviderAuth::getCorpAccessToken, null)
                .set(WecomProviderAuth::getCorpTokenExpireAt, null)
                .set(WecomProviderAuth::getCleanupStatus, "PENDING")
                .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
        Map<String, Object> result;
        if (auth.getOrgId() == null) {
            authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                    .eq(WecomProviderAuth::getId, authId)
                    .set(WecomProviderAuth::getDataPolicy, targetPolicy)
                    .set(WecomProviderAuth::getCleanupStatus, "DONE")
                    .set(WecomProviderAuth::getCleanupAt, LocalDateTime.now())
                    .set(WecomProviderAuth::getUpdatedAt, LocalDateTime.now()));
            result = new LinkedHashMap<>();
            result.put("authId", authId);
            result.put("policy", targetPolicy);
            result.put("message", "授权未绑定机构，已删除授权信息与 token");
        } else {
            result = executeOrgCleanup(authId, auth.getOrgId(), targetPolicy);
            result.put("authId", authId);
        }
        log.info("audit provider auth cleanup authId={} org={} policy={} result={}",
                authId, auth.getOrgId(), targetPolicy, result);
        return result;
    }

    /** 平台管理员：指令回调事件列表（含失败/忽略/死信，可重放） */
    public List<Map<String, Object>> listEvents(String status, Integer limit) {
        int size = limit == null || limit <= 0 ? 50 : Math.min(limit, 200);
        LambdaQueryWrapper<WecomProviderEvent> query = new LambdaQueryWrapper<WecomProviderEvent>()
                .orderByDesc(WecomProviderEvent::getId)
                .last("limit " + size);
        if (notBlank(status)) {
            query.eq(WecomProviderEvent::getStatus, status.trim().toUpperCase());
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (WecomProviderEvent event : eventMapper.selectList(query)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", event.getId());
            item.put("eventType", event.getEventType());
            item.put("status", event.getStatus());
            item.put("retryCount", event.getRetryCount());
            item.put("nextRetryAt", event.getNextRetryAt());
            item.put("error", event.getError());
            item.put("createdAt", event.getCreatedAt());
            item.put("updatedAt", event.getUpdatedAt());
            result.add(item);
        }
        return result;
    }

    /** 平台管理员：手动重放 FAILED / IGNORED 的指令回调事件（重置为 PENDING 并异步执行） */
    public Map<String, Object> replayEvent(Long eventId) {
        WecomProviderEvent event = eventId == null ? null : eventMapper.selectById(eventId);
        if (event == null) {
            throw new BizException("事件不存在");
        }
        String status = safe(event.getStatus());
        if (!EVENT_FAILED.equals(status) && !"IGNORED".equals(status)) {
            throw new BizException("只有失败或已忽略的事件可以重放，当前状态：" + status);
        }
        LocalDateTime now = LocalDateTime.now();
        eventMapper.update(null, new LambdaUpdateWrapper<WecomProviderEvent>()
                .eq(WecomProviderEvent::getId, eventId)
                .set(WecomProviderEvent::getStatus, EVENT_PENDING)
                .set(WecomProviderEvent::getRetryCount, 0)
                .set(WecomProviderEvent::getNextRetryAt, now)
                .set(WecomProviderEvent::getError, null)
                .set(WecomProviderEvent::getUpdatedAt, now));
        eventExecutor.submit(() -> processEvent(eventId));
        log.info("audit provider event replayed id={} type={} previousStatus={}", eventId, event.getEventType(), status);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", eventId);
        view.put("eventType", event.getEventType());
        view.put("status", EVENT_PENDING);
        view.put("replayedAt", now);
        return view;
    }

    private String orgName(Long orgId) {
        if (orgId == null) {
            return "";
        }
        try {
            com.qiming.ai.entity.Org org = orgMapper.selectById(orgId);
            return org == null ? "" : safe(org.getName());
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------- 三期：token / 回调监控告警 ----------------

    public Map<String, Object> monitor(Long orgId) {
        WecomProviderConfig provider = tokenService.config();
        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> view = new LinkedHashMap<>();
        boolean providerConfigured = provider != null && notBlank(provider.getSuiteId())
                && notBlank(tokenService.plainSecret(provider)) && notBlank(tokenService.plainToken(provider))
                && notBlank(tokenService.plainAesKey(provider));
        boolean suiteTicketReady = provider != null && notBlank(provider.getSuiteTicket());
        boolean ticketStale = provider != null && provider.getSuiteTicketAt() != null
                && provider.getSuiteTicketAt().isBefore(now.minusMinutes(20));
        boolean suiteTokenReady = provider != null && notBlank(provider.getSuiteAccessToken())
                && provider.getSuiteTokenExpireAt() != null
                && provider.getSuiteTokenExpireAt().isAfter(now);
        boolean suiteTokenExpiring = suiteTokenReady && provider.getSuiteTokenExpireAt() != null
                && provider.getSuiteTokenExpireAt().isBefore(now.plusMinutes(30));
        view.put("providerConfigured", providerConfigured);
        view.put("suiteTicketReady", suiteTicketReady);
        view.put("suiteTicketAt", provider == null ? null : provider.getSuiteTicketAt());
        view.put("suiteTokenReady", suiteTokenReady);
        view.put("suiteTokenState", provider == null || !notBlank(provider.getSuiteAccessToken())
                ? "NONE" : (suiteTokenReady ? "READY" : "EXPIRED"));
        view.put("suiteTokenExpireAt", provider == null ? null : provider.getSuiteTokenExpireAt());
        view.put("suiteTokenRefreshedAt", provider == null ? null : provider.getSuiteTokenRefreshedAt());
        view.put("suiteTokenLastErrorCode", provider == null ? "" : safe(provider.getSuiteTokenLastErrorCode()));
        view.put("suiteTokenLastErrorMsg", provider == null ? "" : safe(provider.getSuiteTokenLastErrorMsg()));
        view.put("suiteTokenLastErrorAt", provider == null ? null : provider.getSuiteTokenLastErrorAt());

        List<String> alerts = new ArrayList<>();
        List<String> notices = new ArrayList<>();
        if (provider != null && notBlank(provider.getSuiteId())) {
            if (!suiteTicketReady) {
                alerts.add("尚未收到 suite_ticket：请确认微信客服后台已保存指令回调URL并等待推送");
            } else if (ticketStale) {
                alerts.add("已超过 20 分钟未收到 suite_ticket 推送（30 分钟失效），请检查指令回调URL是否可达");
            }
            if (providerConfigured && !suiteTokenReady) {
                boolean expired = provider != null && notBlank(provider.getSuiteAccessToken());
                alerts.add("服务商 suite_access_token " + (expired ? "已过期" : "未获取")
                        + "，请查看下方最近刷新错误并点击「立即刷新 token」");
            } else if (suiteTokenExpiring) {
                // 自动刷新属于正常生命周期，作为中性提示展示，不计入告警数
                notices.add("服务商 suite_access_token 剩余不足 30 分钟，将在过期前自动刷新");
            }
        }
        if (orgId != null) {
            WecomProviderAuth auth = tokenService.activeAuthByOrg(orgId);
            view.put("orgId", orgId);
            view.put("providerAuthorized", auth != null);
            view.put("authorizedCorpId", auth == null ? "" : safe(auth.getAuthorizedCorpId()));
            view.put("authorizedCorpName", auth == null ? "" : safe(auth.getCorpName()));
            view.put("corpTokenExpireAt", auth == null ? null : auth.getCorpTokenExpireAt());
            if (auth != null && (auth.getCorpTokenExpireAt() == null
                    || auth.getCorpTokenExpireAt().isBefore(now))) {
                alerts.add("当前机构企业 access_token 已过期或缺失，将在下次调用时自动刷新");
            }
            if (auth == null) {
                WecomProviderAuth latest = authMapper.selectOne(new LambdaQueryWrapper<WecomProviderAuth>()
                        .eq(WecomProviderAuth::getOrgId, orgId).orderByDesc(WecomProviderAuth::getId).last("limit 1"));
                if (latest != null && WecomProviderTokenService.AUTH_REAUTH_REQUIRED.equals(latest.getStatus())) {
                    alerts.add("当前机构授权权限被收回，需重新生成授权链接完成授权");
                }
            }
        }
        // 待绑定 / 需重新授权 / 待清理的授权记录
        Long unbound = authMapper.selectCount(new LambdaQueryWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getStatus, "PENDING"));
        Long reauth = authMapper.selectCount(new LambdaQueryWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getStatus, WecomProviderTokenService.AUTH_REAUTH_REQUIRED));
        // 待清理：已取消/停用/需重新授权，但清理任务尚未完成（不含已清理 DONE 的记录）
        Long cleanupPending = authMapper.selectCount(new LambdaQueryWrapper<WecomProviderAuth>()
                .in(WecomProviderAuth::getStatus, List.of("CANCELED", "DISABLED",
                        WecomProviderTokenService.AUTH_REAUTH_REQUIRED))
                .and(w -> w.isNull(WecomProviderAuth::getCleanupStatus)
                        .or().ne(WecomProviderAuth::getCleanupStatus, "DONE")));
        if (unbound != null && unbound > 0) {
            alerts.add("存在 " + unbound + " 条待绑定机构的授权记录（未携带合法 state，不会自动绑定）");
        }
        if (reauth != null && reauth > 0) {
            alerts.add("存在 " + reauth + " 家机构授权权限被收回，需重新授权");
        }
        if (cleanupPending != null && cleanupPending > 0) {
            alerts.add("存在 " + cleanupPending + " 条取消授权数据清理任务待处理/失败，请到授权列表重试清理");
        }
        Long pending = eventMapper.selectCount(new LambdaQueryWrapper<WecomProviderEvent>()
                .in(WecomProviderEvent::getStatus, List.of(EVENT_PENDING, EVENT_PROCESSING, EVENT_RETRY)));
        Long failed = eventMapper.selectCount(new LambdaQueryWrapper<WecomProviderEvent>()
                .eq(WecomProviderEvent::getStatus, EVENT_FAILED));
        if (failed != null && failed > 0) {
            alerts.add("存在 " + failed + " 条失败的指令回调事件（死信），请检查事件明细并重放");
        }
        if (pending != null && pending > 0) {
            alerts.add("存在 " + pending + " 条待处理/重试中的指令回调事件");
            WecomProviderEvent oldest = eventMapper.selectOne(new LambdaQueryWrapper<WecomProviderEvent>()
                    .in(WecomProviderEvent::getStatus, List.of(EVENT_PENDING, EVENT_PROCESSING, EVENT_RETRY))
                    .orderByAsc(WecomProviderEvent::getId).last("limit 1"));
            if (oldest != null && oldest.getCreatedAt() != null
                    && oldest.getCreatedAt().isBefore(now.minusMinutes(1))) {
                alerts.add("最早一条待处理指令事件已积压超过 1 分钟（type=" + oldest.getEventType() + "）");
            }
        }
        List<Map<String, Object>> recentEvents = new ArrayList<>();
        List<WecomProviderEvent> events = eventMapper.selectList(new LambdaQueryWrapper<WecomProviderEvent>()
                .in(WecomProviderEvent::getStatus, List.of(EVENT_PENDING, EVENT_PROCESSING, EVENT_RETRY, EVENT_FAILED, "IGNORED"))
                .orderByDesc(WecomProviderEvent::getId)
                .last("limit 5"));
        for (WecomProviderEvent event : events) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", event.getId());
            item.put("eventType", event.getEventType());
            item.put("status", event.getStatus());
            item.put("retryCount", event.getRetryCount());
            item.put("error", event.getError());
            item.put("createdAt", event.getCreatedAt());
            recentEvents.add(item);
        }
        view.put("pendingEvents", pending == null ? 0 : pending);
        view.put("failedEvents", failed == null ? 0 : failed);
        view.put("pendingCleanup", cleanupPending == null ? 0 : cleanupPending);
        view.put("callbackVerifyFailCount", callbackVerifyFailCount.get());
        view.put("callbackUnboundCorpCount", callbackUnboundCorpCount.get());
        view.put("callbackInactiveAuthCount", callbackInactiveAuthCount.get());
        view.put("recentEvents", recentEvents);
        view.put("alerts", alerts);
        view.put("notices", notices);
        view.put("checkedAt", now);
        return view;
    }

    /** 定时健康检查：存在异常时输出 WARN 日志并推送告警 Webhook（同一告警 10 分钟节流） */
    @Scheduled(fixedDelay = 600000, initialDelay = 120000)
    public void monitorProviderHealth() {
        try {
            WecomProviderConfig provider = tokenService.config();
            if (provider == null || !notBlank(provider.getSuiteId())) {
                return;
            }
            // 临近过期或已过期时主动刷新，避免长时间无业务调用后 suite_access_token 过期报警
            boolean needRefresh = !notBlank(provider.getSuiteAccessToken())
                    || provider.getSuiteTokenExpireAt() == null
                    || provider.getSuiteTokenExpireAt().isBefore(LocalDateTime.now().plusMinutes(15));
            if (needRefresh && notBlank(provider.getSuiteTicket())) {
                try {
                    tokenService.refreshSuiteAccessToken();
                } catch (Exception e) {
                    log.warn("wecom provider scheduled suite token refresh failed: {}", e.getMessage());
                }
            }
            Map<String, Object> m = monitor(null);
            Object rawAlerts = m.get("alerts");
            if (rawAlerts instanceof List<?> list && !list.isEmpty()) {
                log.warn("wecom provider health alerts: {}", list);
                List<String> lines = new ArrayList<>();
                for (Object alert : list) {
                    lines.add(String.valueOf(alert));
                }
                sendWebhook(provider, "wecom_provider_health", "微信客服服务商监控告警", lines, 600_000L);
            }
        } catch (Exception e) {
            log.warn("wecom provider health check failed: {}", e.getMessage());
        }
    }

    /** 即时告警：写日志 + 按 Webhook 配置异步发送（同一 key 5 分钟节流） */
    private void notifyAlert(String key, String content) {
        log.warn("wecom provider alert key={} content={}", key, content);
        try {
            WecomProviderConfig config = tokenService.config();
            if (config == null) {
                return;
            }
            sendWebhook(config, key, "微信客服服务商告警", List.of(content), 300_000L);
        } catch (Exception e) {
            log.debug("wecom provider alert webhook skipped: {}", e.getMessage());
        }
    }

    private void sendWebhook(WecomProviderConfig config, String throttleKey, String title,
                             List<String> lines, long throttleMillis) {
        if (config == null || !notBlank(config.getAlertWebhook())) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = alertThrottle.get(throttleKey);
        if (last != null && now - last < throttleMillis) {
            return;
        }
        alertThrottle.put(throttleKey, now);
        final String webhook = config.getAlertWebhook().trim();
        dataExecutor.submit(() -> {
            try {
                StringBuilder text = new StringBuilder(title);
                for (String line : lines) {
                    text.append("\n· ").append(line);
                }
                ObjectNode payload = objectMapper.createObjectNode();
                payload.put("msgtype", "text");
                payload.putObject("text").put("content", text.toString());
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(webhook))
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload),
                                StandardCharsets.UTF_8))
                        .build();
                httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            } catch (Exception e) {
                log.warn("wecom provider alert webhook failed: {}", e.getMessage());
            }
        });
    }

    private List<Map<String, Object>> syncProviderKfAccounts(Long orgId, String corpAccessToken) {
        List<Map<String, Object>> synced = new ArrayList<>();
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("offset", 0);
            body.put("limit", 100);
            JsonNode data = callKfApi(corpAccessToken, "/kf/account/list", body);
            WecomConfig config = configMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                    .eq(WecomConfig::getOrgId, orgId).last("limit 1"));
            WecomProviderAuth activeAuth = tokenService.activeAuthByOrg(orgId);
            String currentCorp = activeAuth != null && notBlank(activeAuth.getAuthorizedCorpId())
                    ? activeAuth.getAuthorizedCorpId().trim()
                    : (config == null ? "" : safe(config.getCorpId()).trim());
            String firstKfId = null;
            int count = 0;
            Set<String> syncedIds = new LinkedHashSet<>();
            for (JsonNode node : data.path("account_list")) {
                String openKfId = node.path("open_kfid").asText("");
                String name = node.path("name").asText("");
                if (!notBlank(openKfId)) {
                    continue;
                }
                if (firstKfId == null) {
                    firstKfId = openKfId;
                }
                syncedIds.add(openKfId);
                count++;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("openKfId", openKfId);
                item.put("name", notBlank(name) ? name : openKfId);
                synced.add(item);
                WecomKf kf = kfMapper.selectOne(new LambdaQueryWrapper<WecomKf>()
                        .eq(WecomKf::getOrgId, orgId)
                        .eq(WecomKf::getOpenKfId, openKfId)
                        .last("limit 1"));
                if (kf == null) {
                    kf = new WecomKf();
                    kf.setOrgId(orgId);
                    kf.setCorpId(currentCorp);
                    kf.setAccessMode(WecomService.ACCESS_PROVIDER);
                    kf.setOpenKfId(openKfId);
                    kf.setName(notBlank(name) ? name : openKfId);
                    kf.setAiEnabled(1);
                    kf.setAiScope("ORG,COURSE");
                    kf.setDisabled(0);
                    kfMapper.insert(kf);
                } else {
                    boolean changed = false;
                    if (notBlank(name) && !Objects.equals(name, kf.getName())) {
                        kf.setName(name);
                        changed = true;
                    }
                    if (kf.getDisabled() != null && kf.getDisabled() == 1) {
                        // 重新出现在有效账号列表：恢复启用并清掉旧游标，避免用旧游标漏消息
                        kf.setDisabled(0);
                        kf.setSyncCursor(null);
                        changed = true;
                    }
                    if (notBlank(currentCorp) && !currentCorp.equalsIgnoreCase(safe(kf.getCorpId()))) {
                        kf.setCorpId(currentCorp);
                        kf.setAccessMode(WecomService.ACCESS_PROVIDER);
                        changed = true;
                    }
                    if (changed) {
                        kfMapper.updateById(kf);
                    }
                }
            }
            // 不在当前授权企业有效账号列表里的客服账号标记停用（不物理删除，保留 AI 配置与历史）
            List<WecomKf> existingKfs = kfMapper.selectList(new LambdaQueryWrapper<WecomKf>()
                    .eq(WecomKf::getOrgId, orgId));
            int disabledCount = 0;
            for (WecomKf kf : existingKfs) {
                if (!syncedIds.contains(kf.getOpenKfId())) {
                    boolean alreadyDisabled = kf.getDisabled() != null && kf.getDisabled() == 1;
                    if (!alreadyDisabled || notBlank(kf.getSyncCursor())) {
                        kfMapper.update(null, new LambdaUpdateWrapper<WecomKf>()
                                .eq(WecomKf::getId, kf.getId())
                                .set(WecomKf::getDisabled, 1)
                                .set(WecomKf::getSyncCursor, null));
                        disabledCount++;
                    }
                }
            }
            if (config != null && notBlank(firstKfId)
                    && (!notBlank(config.getOpenKfId()) || !syncedIds.contains(config.getOpenKfId()))) {
                configMapper.update(null, new LambdaUpdateWrapper<WecomConfig>()
                        .eq(WecomConfig::getId, config.getId())
                        .set(WecomConfig::getOpenKfId, firstKfId)
                        .set(WecomConfig::getUpdatedAt, LocalDateTime.now()));
                log.info("wecom provider default openKfId repaired org={} old={} new={}",
                        orgId, config.getOpenKfId(), firstKfId);
            }
            log.info("audit wecom provider kf accounts synced org={} active={} disabled={}",
                    orgId, count, disabledCount);
        } catch (Exception e) {
            // 拉账号失败不阻断授权激活，后续数据回调仍可按 open_kfid 同步
            log.warn("wecom provider sync kf accounts failed org={}: {}", orgId, e.getMessage());
        }
        return synced;
    }

    private JsonNode callKfApi(String token, String path, ObjectNode body) {
        try {
            String url = API + path + "?access_token=" + encode(token);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json");
            if (body == null) {
                builder.GET();
            } else {
                builder.POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(body), StandardCharsets.UTF_8));
            }
            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode data = objectMapper.readTree(response.body());
            int errcode = data.path("errcode").asInt(0);
            if (errcode != 0) {
                throw new BizException(502, "微信客服接口错误 " + errcode + "：" + data.path("errmsg").asText(""));
            }
            return data;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(502, "微信客服接口请求失败：" + e.getMessage());
        }
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(safe(text).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(safe(text).hashCode());
        }
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
