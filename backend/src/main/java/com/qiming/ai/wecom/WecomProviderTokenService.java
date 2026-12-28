package com.qiming.ai.wecom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.WecomProviderAuth;
import com.qiming.ai.entity.WecomProviderConfig;
import com.qiming.ai.mapper.WecomProviderAuthMapper;
import com.qiming.ai.mapper.WecomProviderConfigMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 微信客服独立版服务商（kf.weixin.qq.com）凭证与 token 管理：
 * suite_ticket → suite_access_token → 预授权码 / 永久授权码 / 企业 access_token。
 * 本类不依赖 WecomService，避免循环依赖。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomProviderTokenService {

    private static final String API = "https://qyapi.weixin.qq.com/cgi-bin";
    /** 服务商授权状态 */
    public static final String AUTH_ACTIVE = "ACTIVE";
    public static final String AUTH_CANCELED = "CANCELED";
    /** 机构主动切回自营模式时本地停用授权（区别于企业在微信客服后台取消授权） */
    public static final String AUTH_DISABLED = "DISABLED";
    /** 权限被收回（如 change_auth 后无微信客服权限）需重新授权 */
    public static final String AUTH_REAUTH_REQUIRED = "REAUTH_REQUIRED";
    /** 取消授权后的数据处理策略 */
    public static final String POLICY_REDACT = "REDACT";
    public static final String POLICY_DELETE = "DELETE";
    public static final String POLICY_RETAIN = "RETAIN";

    private static final String CIPHER_PREFIX = "enc:v1:";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    @Value("${WECOM_PROVIDER_CRYPTO_KEY:}")
    private String cryptoKeyEnv;

    @Value("${qiming.jwt.secret:qiming-ai-education-2026-secret-key-please-change-in-production}")
    private String fallbackCryptoKey;

    private final WecomProviderConfigMapper configMapper;
    private final WecomProviderAuthMapper authMapper;
    private final ObjectMapper objectMapper;
    private final Object suiteTokenLock = new Object();
    private final Map<String, Object> corpTokenLocks = new ConcurrentHashMap<>();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public record PreAuth(String preAuthCode, int expiresIn) {
    }

    public record PermanentCodeResult(String permanentCode, String authorizedCorpId,
                                      String corpName, String state) {
    }

    public WecomProviderConfig config() {
        return configMapper.selectOne(new LambdaQueryWrapper<WecomProviderConfig>()
                .orderByAsc(WecomProviderConfig::getId).last("limit 1"));
    }

    public WecomProviderConfig requireConfig() {
        WecomProviderConfig config = config();
        if (config == null || !notBlank(config.getSuiteId()) || !notBlank(plainSecret(config))
                || !notBlank(plainToken(config)) || !notBlank(plainAesKey(config))) {
            throw new BizException("请先配置微信客服独立版服务商信息：服务ID（suite_id）、Secret、回调 Token 与 EncodingAESKey");
        }
        return config;
    }

    public WecomProviderConfig requireCallbackConfig() {
        WecomProviderConfig config = config();
        if (config == null || !notBlank(plainToken(config)) || !notBlank(plainAesKey(config))) {
            throw new BizException(403, "尚未配置微信客服服务商回调 Token / EncodingAESKey");
        }
        return config;
    }

    /** 读取解密后的字段（实体里保存的是密文，日志与接口不得输出明文） */
    public String plainSecret(WecomProviderConfig config) {
        return config == null ? "" : decryptValue(config.getSecret());
    }

    public String plainToken(WecomProviderConfig config) {
        return config == null ? "" : decryptValue(config.getToken());
    }

    public String plainAesKey(WecomProviderConfig config) {
        return config == null ? "" : decryptValue(config.getEncodingAesKey());
    }

    public String plainPermanentCode(WecomProviderAuth auth) {
        return auth == null ? "" : decryptValue(auth.getPermanentCode());
    }

    public String plainCorpAccessToken(WecomProviderAuth auth) {
        return auth == null ? "" : decryptValue(auth.getCorpAccessToken());
    }

    /** 写入数据库前的加密（供授权服务保存明文凭据时使用） */
    public String encryptForStore(String plain) {
        return encryptValue(plain);
    }

    public Map<String, Object> configView(String defaultDataUrl, String defaultCommandUrl) {
        WecomProviderConfig config = config();
        String secret = plainSecret(config);
        String token = plainToken(config);
        String aesKey = plainAesKey(config);
        Map<String, Object> view = new LinkedHashMap<>();
        boolean configured = config != null && notBlank(config.getSuiteId()) && notBlank(secret)
                && notBlank(token) && notBlank(aesKey);
        view.put("configured", configured);
        view.put("suiteId", config == null ? "" : safe(config.getSuiteId()));
        // Secret / Token / EncodingAESKey 只写不读：接口只返回脱敏值
        view.put("secret", notBlank(secret) ? mask(secret) : "");
        view.put("token", notBlank(token) ? mask(token) : "");
        view.put("encodingAesKey", notBlank(aesKey) ? mask(aesKey) : "");
        view.put("dataCallbackUrl", config == null || !notBlank(config.getDataCallbackUrl())
                ? defaultDataUrl : config.getDataCallbackUrl());
        view.put("commandCallbackUrl", config == null || !notBlank(config.getCommandCallbackUrl())
                ? defaultCommandUrl : config.getCommandCallbackUrl());
        view.put("defaultDataCallbackUrl", defaultDataUrl);
        view.put("defaultCommandCallbackUrl", defaultCommandUrl);
        view.put("suiteTicketReady", config != null && notBlank(config.getSuiteTicket()));
        view.put("suiteTicketAt", config == null ? null : config.getSuiteTicketAt());
        boolean suiteTokenReady = config != null && notBlank(config.getSuiteAccessToken())
                && config.getSuiteTokenExpireAt() != null
                && config.getSuiteTokenExpireAt().isAfter(LocalDateTime.now());
        view.put("suiteTokenReady", suiteTokenReady);
        view.put("suiteTokenState", suiteTokenState(config, suiteTokenReady));
        view.put("suiteTokenRefreshedAt", config == null ? null : config.getSuiteTokenRefreshedAt());
        view.put("suiteTokenLastErrorCode", config == null ? "" : safe(config.getSuiteTokenLastErrorCode()));
        view.put("suiteTokenLastErrorMsg", config == null ? "" : safe(config.getSuiteTokenLastErrorMsg()));
        view.put("suiteTokenLastErrorAt", config == null ? null : config.getSuiteTokenLastErrorAt());
        view.put("cancelDataPolicy", normalizePolicy(config == null ? null : config.getCancelDataPolicy()));
        view.put("alertWebhook", config == null || !notBlank(config.getAlertWebhook())
                ? "" : maskWebhook(config.getAlertWebhook()));
        view.put("updatedAt", config == null ? null : config.getUpdatedAt());
        return view;
    }

    public Map<String, Object> saveConfig(Map<String, Object> body) {
        WecomProviderConfig config = config();
        boolean isNew = config == null;
        if (isNew) {
            config = new WecomProviderConfig();
            config.setEnabled(1);
            config.setCreatedAt(LocalDateTime.now());
            config.setCancelDataPolicy(POLICY_DELETE);
        }
        boolean credentialChanged = false;
        if (body.get("suiteId") != null) {
            String suiteId = Objects.toString(body.get("suiteId"), "").trim();
            if (!Objects.equals(suiteId, safe(config.getSuiteId()))) {
                credentialChanged = true;
            }
            config.setSuiteId(suiteId);
        }
        if (body.get("secret") != null) {
            String secret = Objects.toString(body.get("secret"), "").trim();
            if (!secret.isEmpty() && !secret.contains("****")) {
                if (!Objects.equals(secret, plainSecret(config))) {
                    credentialChanged = true;
                }
                config.setSecret(encryptValue(secret));
            }
        }
        if (body.get("token") != null) {
            String token = Objects.toString(body.get("token"), "").trim();
            if (!token.isEmpty() && !token.contains("****")) {
                config.setToken(encryptValue(token));
            }
        }
        if (body.get("encodingAesKey") != null) {
            String aesKey = Objects.toString(body.get("encodingAesKey"), "").trim();
            if (!aesKey.isEmpty() && !aesKey.contains("****")) {
                config.setEncodingAesKey(encryptValue(aesKey));
            }
        }
        if (body.get("dataCallbackUrl") != null) {
            config.setDataCallbackUrl(validateCallbackUrl(Objects.toString(body.get("dataCallbackUrl"), "")));
        }
        if (body.get("commandCallbackUrl") != null) {
            config.setCommandCallbackUrl(validateCallbackUrl(Objects.toString(body.get("commandCallbackUrl"), "")));
        }
        if (body.get("cancelDataPolicy") != null) {
            String policy = Objects.toString(body.get("cancelDataPolicy"), "").trim().toUpperCase();
            if (!policy.isEmpty() && !POLICY_DELETE.equals(policy)) {
                throw new BizException("按微信客服官方要求，取消授权后必须删除该企业全部相关数据，仅支持 DELETE 策略");
            }
            config.setCancelDataPolicy(POLICY_DELETE);
        }
        if (body.get("clearAlertWebhook") != null
                && Boolean.parseBoolean(String.valueOf(body.get("clearAlertWebhook")))) {
            config.setAlertWebhook("");
        }
        if (body.get("alertWebhook") != null) {
            String webhook = Objects.toString(body.get("alertWebhook"), "").trim();
            // 留空表示不修改；需要清除时显式传 clearAlertWebhook=true
            if (!webhook.isEmpty() && !webhook.contains("****")) {
                if (webhook.length() > 500 || !webhook.matches("^https?://[^\\s]+$")) {
                    throw new BizException("告警 Webhook 必须是 http:// 或 https:// 开头的完整地址");
                }
                config.setAlertWebhook(webhook);
            }
        }
        if (credentialChanged) {
            // 服务ID 或 Secret 变更后旧 suite_access_token 不可再用
            config.setSuiteAccessToken(null);
            config.setSuiteTokenExpireAt(null);
        }
        config.setUpdatedAt(LocalDateTime.now());
        if (isNew) {
            configMapper.insert(config);
        } else {
            // 只更新允许修改的列，避免把解密值/缓存字段误写回数据库
            LambdaUpdateWrapper<WecomProviderConfig> update = new LambdaUpdateWrapper<WecomProviderConfig>()
                    .eq(WecomProviderConfig::getId, config.getId())
                    .set(WecomProviderConfig::getSuiteId, config.getSuiteId())
                    .set(WecomProviderConfig::getSecret, config.getSecret())
                    .set(WecomProviderConfig::getToken, config.getToken())
                    .set(WecomProviderConfig::getEncodingAesKey, config.getEncodingAesKey())
                    .set(WecomProviderConfig::getDataCallbackUrl, config.getDataCallbackUrl())
                    .set(WecomProviderConfig::getCommandCallbackUrl, config.getCommandCallbackUrl())
                    .set(WecomProviderConfig::getCancelDataPolicy, config.getCancelDataPolicy())
                    .set(WecomProviderConfig::getAlertWebhook, config.getAlertWebhook())
                    .set(WecomProviderConfig::getUpdatedAt, config.getUpdatedAt());
            if (credentialChanged) {
                update.set(WecomProviderConfig::getSuiteAccessToken, null)
                        .set(WecomProviderConfig::getSuiteTokenExpireAt, null)
                        .set(WecomProviderConfig::getSuiteTokenRefreshedAt, null)
                        .set(WecomProviderConfig::getSuiteTokenLastErrorCode, null)
                        .set(WecomProviderConfig::getSuiteTokenLastErrorMsg, null)
                        .set(WecomProviderConfig::getSuiteTokenLastErrorAt, null);
            }
            configMapper.update(null, update);
        }
        log.info("audit wecom provider config saved suiteId={} credChanged={} policy={}",
                safe(config.getSuiteId()), credentialChanged, normalizePolicy(config.getCancelDataPolicy()));
        return configView("", "");
    }

    private String validateCallbackUrl(String raw) {
        String url = raw == null ? "" : raw.trim();
        if (url.isEmpty()) {
            return "";
        }
        if (url.length() > 300) {
            throw new BizException("回调 URL 最多 300 个字符");
        }
        if (!url.matches("^https?://[^\\s]+$")) {
            throw new BizException("回调 URL 必须是 http:// 或 https:// 开头的完整地址");
        }
        return url;
    }

    /** 指令回调推送 suite_ticket：只更新票据，后续换 token 用最新 ticket */
    public void updateSuiteTicket(String ticket) {
        if (!notBlank(ticket)) {
            return;
        }
        WecomProviderConfig config = config();
        LocalDateTime now = LocalDateTime.now();
        if (config == null) {
            config = new WecomProviderConfig();
            config.setEnabled(1);
            config.setSuiteTicket(ticket.trim());
            config.setSuiteTicketAt(now);
            config.setCreatedAt(now);
            config.setUpdatedAt(now);
            configMapper.insert(config);
            return;
        }
        config.setSuiteTicket(ticket.trim());
        config.setSuiteTicketAt(now);
        config.setUpdatedAt(now);
        configMapper.update(null, new LambdaUpdateWrapper<WecomProviderConfig>()
                .eq(WecomProviderConfig::getId, config.getId())
                .set(WecomProviderConfig::getSuiteTicket, ticket.trim())
                .set(WecomProviderConfig::getSuiteTicketAt, now)
                .set(WecomProviderConfig::getUpdatedAt, now));
        log.info("wecom provider suite_ticket updated suiteId={}", safe(config.getSuiteId()));
    }

    /** 服务商凭证 suite_access_token（用最新 suite_ticket 换取并缓存，过期前 5 分钟刷新） */
    public String suiteAccessToken() {
        return suiteAccessToken(false);
    }

    /** 手动强制刷新服务商 suite_access_token（监控页「立即刷新 token」） */
    public String refreshSuiteAccessToken() {
        return suiteAccessToken(true);
    }

    private String suiteAccessToken(boolean force) {
        synchronized (suiteTokenLock) {
            WecomProviderConfig config = requireConfig();
            boolean cacheUsable = notBlank(config.getSuiteAccessToken()) && config.getSuiteTokenExpireAt() != null
                    && config.getSuiteTokenExpireAt().isAfter(LocalDateTime.now().plusMinutes(5));
            if (!force && cacheUsable) {
                return config.getSuiteAccessToken();
            }
            if (!notBlank(config.getSuiteTicket())) {
                String msg = "尚未收到微信客服服务商 suite_ticket，请先在微信客服后台保存指令回调 URL 并等待推送（每 10 分钟一次）";
                recordSuiteTokenError(config, "NO_TICKET", msg);
                throw new BizException(msg);
            }
            ObjectNode body = objectMapper.createObjectNode();
            body.put("suite_id", safe(config.getSuiteId()));
            body.put("suite_secret", safe(plainSecret(config)));
            body.put("suite_ticket", safe(config.getSuiteTicket()));
            JsonNode data;
            try {
                data = http(API + "/service/get_suite_token", body);
            } catch (BizException e) {
                recordSuiteTokenError(config, "NETWORK", e.getMessage());
                throw e;
            }
            int errcode = data.path("errcode").asInt(0);
            if (errcode != 0) {
                String errmsg = data.path("errmsg").asText("");
                String friendly = friendlyError(errcode, errmsg);
                recordSuiteTokenError(config, String.valueOf(errcode), friendly);
                throw new BizException(502, "获取服务商凭证(get_suite_token)失败：" + friendly);
            }
            String token = data.path("suite_access_token").asText("");
            if (!notBlank(token)) {
                recordSuiteTokenError(config, "EMPTY_TOKEN", "企微未返回 suite_access_token");
                throw new BizException(502, "企微未返回 suite_access_token");
            }
            long expiresIn = data.path("expires_in").asLong(7200);
            LocalDateTime now = LocalDateTime.now();
            // 存真实过期时间；缓存判断仍提前 5 分钟刷新，监控倒计时也才准确
            LocalDateTime expireAt = now.plusSeconds(Math.max(600, expiresIn));
            configMapper.update(null, new LambdaUpdateWrapper<WecomProviderConfig>()
                    .eq(WecomProviderConfig::getId, config.getId())
                    .set(WecomProviderConfig::getSuiteAccessToken, token)
                    .set(WecomProviderConfig::getSuiteTokenExpireAt, expireAt)
                    .set(WecomProviderConfig::getSuiteTokenRefreshedAt, now)
                    .set(WecomProviderConfig::getSuiteTokenLastErrorCode, null)
                    .set(WecomProviderConfig::getSuiteTokenLastErrorMsg, null)
                    .set(WecomProviderConfig::getSuiteTokenLastErrorAt, null)
                    .set(WecomProviderConfig::getUpdatedAt, now));
            log.info("wecom provider suite_access_token refreshed suiteId={} expireAt={}",
                    safe(config.getSuiteId()), expireAt);
            return token;
        }
    }

    /** 记录最近一次换取 suite_access_token 失败的错误码与原因，供运行监控展示 */
    private void recordSuiteTokenError(WecomProviderConfig config, String code, String message) {
        if (config == null || config.getId() == null) {
            return;
        }
        String text = message == null ? "" : message.trim();
        if (text.length() > 480) {
            text = text.substring(0, 480);
        }
        try {
            configMapper.update(null, new LambdaUpdateWrapper<WecomProviderConfig>()
                    .eq(WecomProviderConfig::getId, config.getId())
                    .set(WecomProviderConfig::getSuiteTokenLastErrorCode, safe(code))
                    .set(WecomProviderConfig::getSuiteTokenLastErrorMsg, text)
                    .set(WecomProviderConfig::getSuiteTokenLastErrorAt, LocalDateTime.now())
                    .set(WecomProviderConfig::getUpdatedAt, LocalDateTime.now()));
        } catch (Exception e) {
            log.warn("record suite token error failed: {}", e.getMessage());
        }
        log.warn("wecom provider suite_access_token error code={} message={}", code, text);
    }

    private String suiteTokenState(WecomProviderConfig config, boolean ready) {
        if (config == null || !notBlank(config.getSuiteAccessToken())) {
            return "NONE";
        }
        return ready ? "READY" : "EXPIRED";
    }

    /** 获取预授权码（1200 秒有效） */
    public PreAuth preAuthCode() {
        String token = suiteAccessToken();
        String url = API + "/service/get_pre_auth_code?suite_access_token=" + encode(token);
        JsonNode data = http(url, null);
        ensureOk(data, "获取预授权码(get_pre_auth_code)");
        String code = data.path("pre_auth_code").asText("");
        if (!notBlank(code)) {
            throw new BizException(502, "企微未返回预授权码 pre_auth_code");
        }
        int expiresIn = data.path("expires_in").asInt(1200);
        return new PreAuth(code, expiresIn);
    }

    /** 临时授权码换永久授权码及授权企业信息（临时授权码 10 分钟有效） */
    public PermanentCodeResult getPermanentCode(String authCode) {
        if (!notBlank(authCode)) {
            throw new BizException("缺少临时授权码 AuthCode");
        }
        String token = suiteAccessToken();
        ObjectNode body = objectMapper.createObjectNode();
        body.put("auth_code", authCode.trim());
        JsonNode data = http(API + "/service/get_permanent_code?suite_access_token=" + encode(token), body);
        ensureOk(data, "获取永久授权码(get_permanent_code)");
        String permanentCode = data.path("permanent_code").asText("");
        JsonNode corpInfo = data.path("auth_corp_info");
        String corpid = corpInfo.path("corpid").asText("");
        String corpName = corpInfo.path("corp_name").asText("");
        if (!notBlank(corpName)) {
            corpName = corpInfo.path("corp_full_name").asText("");
        }
        String state = data.path("state").asText("");
        if (!notBlank(permanentCode) || !notBlank(corpid)) {
            throw new BizException(502, "企微返回的永久授权码或授权企业 corpId 为空");
        }
        log.info("wecom provider get_permanent_code ok corp={} corpName={} statePresent={}",
                corpid, corpName, notBlank(state));
        return new PermanentCodeResult(permanentCode, corpid, corpName, state);
    }

    /** 获取授权企业最新授权信息（主要用于 change_auth 后刷新企业名称等信息） */
    public String getAuthInfoCorpName(WecomProviderAuth auth) {
        return getAuthInfo(auth).corpName();
    }

    public record AuthInfo(String corpName, JsonNode raw) {
    }

    /** 调 get_auth_info 读取授权企业信息与授权范围（change_auth 完整刷新用） */
    public AuthInfo getAuthInfo(WecomProviderAuth auth) {
        if (auth == null || !notBlank(auth.getAuthorizedCorpId()) || !notBlank(plainPermanentCode(auth))) {
            return new AuthInfo("", null);
        }
        String token = suiteAccessToken();
        ObjectNode body = objectMapper.createObjectNode();
        body.put("auth_corpid", auth.getAuthorizedCorpId());
        body.put("permanent_code", plainPermanentCode(auth));
        JsonNode data = http(API + "/service/get_auth_info?suite_access_token=" + encode(token), body);
        ensureOk(data, "获取企业授权信息(get_auth_info)");
        JsonNode corpInfo = data.path("auth_corp_info");
        String name = corpInfo.path("corp_name").asText("");
        if (!notBlank(name)) {
            name = corpInfo.path("corp_full_name").asText("");
        }
        return new AuthInfo(name == null ? "" : name, data);
    }

    public WecomProviderAuth activeAuthByOrg(Long orgId) {
        return authMapper.selectOne(new LambdaQueryWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getOrgId, orgId)
                .eq(WecomProviderAuth::getStatus, AUTH_ACTIVE)
                .orderByDesc(WecomProviderAuth::getId)
                .last("limit 1"));
    }

    /** 服务商登录是否具备基本配置（suite_id + secret）；真正换取 token 仍需 suite_ticket */
    public boolean loginConfigured() {
        WecomProviderConfig config = config();
        return config != null && notBlank(config.getSuiteId()) && notBlank(plainSecret(config));
    }

    public String suiteId() {
        WecomProviderConfig config = config();
        return config == null ? "" : safe(config.getSuiteId());
    }

    /** suite_ticket 是否已收到（服务商登录换取 suite_access_token 的前提） */
    public boolean suiteTicketReady() {
        WecomProviderConfig config = config();
        return config != null && notBlank(config.getSuiteTicket());
    }

    /** suite_access_token 是否处于可用缓存状态（未过期） */
    public boolean suiteTokenReady() {
        WecomProviderConfig config = config();
        return config != null && notBlank(config.getSuiteAccessToken())
                && config.getSuiteTokenExpireAt() != null
                && config.getSuiteTokenExpireAt().isAfter(LocalDateTime.now());
    }

    /**
     * 服务商代开发/第三方应用网页授权：code 换成员身份（userid + 所属企业 corpid）
     */
    public JsonNode userInfo3rd(String code) {
        String suiteToken = suiteAccessToken();
        String url = API + "/service/getuserinfo3rd?suite_access_token=" + encode(suiteToken)
                + "&code=" + encode(code == null ? "" : code);
        JsonNode data = http(url, null);
        ensureOk(data, "获取企业微信成员身份(getuserinfo3rd)");
        return data;
    }

    public WecomProviderAuth activeAuthByCorp(String authorizedCorpId) {
        if (!notBlank(authorizedCorpId)) {
            return null;
        }
        return authMapper.selectOne(new LambdaQueryWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getAuthorizedCorpId, authorizedCorpId.trim())
                .eq(WecomProviderAuth::getStatus, AUTH_ACTIVE)
                .last("limit 1"));
    }

    public WecomProviderAuth latestAuthByCorp(String authorizedCorpId) {
        if (!notBlank(authorizedCorpId)) {
            return null;
        }
        return authMapper.selectOne(new LambdaQueryWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getAuthorizedCorpId, authorizedCorpId.trim())
                .orderByDesc(WecomProviderAuth::getId)
                .last("limit 1"));
    }

    public boolean hasActiveAuth(Long orgId) {
        return orgId != null && activeAuthByOrg(orgId) != null;
    }

    /** 取被授权企业 access_token：优先用未过期缓存，否则用永久授权码换取 */
    public String corpAccessToken(WecomProviderAuth auth) {
        if (auth == null) {
            throw new BizException("尚未找到有效的服务商授权记录");
        }
        if (notBlank(plainCorpAccessToken(auth)) && auth.getCorpTokenExpireAt() != null
                && auth.getCorpTokenExpireAt().isAfter(LocalDateTime.now().plusMinutes(5))) {
            return plainCorpAccessToken(auth);
        }
        WecomProviderAuth fresh = refreshCorpToken(auth);
        return plainCorpAccessToken(fresh);
    }

    public String corpAccessTokenByOrg(Long orgId) {
        WecomProviderAuth auth = activeAuthByOrg(orgId);
        if (auth == null) {
            throw new BizException("当前机构尚未完成微信客服服务商授权，请先在「服务商配置」生成授权链接并完成授权");
        }
        return corpAccessToken(auth);
    }

    public WecomProviderAuth refreshCorpToken(WecomProviderAuth auth) {
        if (auth == null || !notBlank(auth.getAuthorizedCorpId()) || !notBlank(plainPermanentCode(auth))) {
            throw new BizException("授权记录缺少 corpId 或永久授权码，请重新授权");
        }
        Object lock = corpTokenLocks.computeIfAbsent(auth.getAuthorizedCorpId(), key -> new Object());
        synchronized (lock) {
            // 并发刷新保护：进入锁后重新读最新记录，已被其他线程刷新且未过期则直接使用
            WecomProviderAuth fresh = auth.getId() == null ? auth : authMapper.selectById(auth.getId());
            if (fresh == null) {
                fresh = auth;
            }
            if (notBlank(plainCorpAccessToken(fresh)) && fresh.getCorpTokenExpireAt() != null
                    && fresh.getCorpTokenExpireAt().isAfter(LocalDateTime.now().plusMinutes(5))) {
                return fresh;
            }
            String suiteToken = suiteAccessToken();
            ObjectNode body = objectMapper.createObjectNode();
            body.put("auth_corpid", fresh.getAuthorizedCorpId());
            body.put("permanent_code", plainPermanentCode(fresh));
            JsonNode data = http(API + "/service/get_corp_token?suite_access_token=" + encode(suiteToken), body);
            // 历史原因：get_corp_token 调用失败才返回 errcode，未返回 errcode 视为成功
            JsonNode errcode = data.get("errcode");
            if (errcode != null && errcode.asInt(0) != 0) {
                throw new BizException(502, friendlyError(errcode.asInt(), data.path("errmsg").asText("")));
            }
            String token = data.path("access_token").asText("");
            if (!notBlank(token)) {
                throw new BizException(502, "企微未返回企业 access_token");
            }
            long expiresIn = data.path("expires_in").asLong(7200);
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime expireAt = now.plusSeconds(Math.max(600, expiresIn - 300));
            String cipherToken = encryptValue(token);
            fresh.setCorpAccessToken(cipherToken);
            fresh.setCorpTokenExpireAt(expireAt);
            fresh.setLastRefreshAt(now);
            fresh.setUpdatedAt(now);
            if (fresh.getId() != null) {
                authMapper.update(null, new LambdaUpdateWrapper<WecomProviderAuth>()
                        .eq(WecomProviderAuth::getId, fresh.getId())
                        .set(WecomProviderAuth::getCorpAccessToken, cipherToken)
                        .set(WecomProviderAuth::getCorpTokenExpireAt, expireAt)
                        .set(WecomProviderAuth::getLastRefreshAt, now)
                        .set(WecomProviderAuth::getUpdatedAt, now));
            }
            return fresh;
        }
    }

    /**
     * 取消授权后的数据处理策略固定为彻底删除：
     * 企业微信官方要求服务商收到取消授权通知后删除该企业所有相关数据，历史 REDACT / RETAIN 一律收回。
     */
    public String normalizePolicy(String raw) {
        return POLICY_DELETE;
    }

    // ---------------- 凭据加密存储（AES-GCM，密钥来自 WECOM_PROVIDER_CRYPTO_KEY / JWT secret） ----------------

    private byte[] masterKey() {
        String raw = notBlank(cryptoKeyEnv) ? cryptoKeyEnv : fallbackCryptoKey;
        if (!notBlank(raw)) {
            return null;
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private String encryptValue(String plain) {
        if (!notBlank(plain) || plain.startsWith(CIPHER_PREFIX)) {
            return plain;
        }
        byte[] master = masterKey();
        if (master == null) {
            throw new BizException(500, "服务端未配置服务商凭据加密密钥，无法保存");
        }
        try {
            byte[] iv = new byte[12];
            SECURE_RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(master, "AES"), new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(encrypted, 0, all, iv.length, encrypted.length);
            return CIPHER_PREFIX + Base64.getEncoder().encodeToString(all);
        } catch (Exception e) {
            throw new BizException(500, "服务商凭据加密失败");
        }
    }

    private String decryptValue(String raw) {
        if (!notBlank(raw)) {
            return "";
        }
        if (!raw.startsWith(CIPHER_PREFIX)) {
            // 兼容历史明文数据（启动后会自动迁移为密文）
            return raw;
        }
        byte[] master = masterKey();
        if (master == null) {
            log.warn("wecom provider secret decrypt skipped: missing crypto key");
            return "";
        }
        try {
            byte[] all = Base64.getDecoder().decode(raw.substring(CIPHER_PREFIX.length()));
            byte[] iv = java.util.Arrays.copyOfRange(all, 0, 12);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(master, "AES"), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(java.util.Arrays.copyOfRange(all, 12, all.length)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("wecom provider secret decrypt failed");
            return "";
        }
    }

    /** 启动后把历史明文凭据迁移为密文存储（幂等） */
    @EventListener(ApplicationReadyEvent.class)
    public void encryptLegacySecrets() {
        try {
            WecomProviderConfig config = config();
            if (config != null) {
                LambdaUpdateWrapper<WecomProviderConfig> update = new LambdaUpdateWrapper<WecomProviderConfig>()
                        .eq(WecomProviderConfig::getId, config.getId());
                boolean changed = false;
                if (needsEncrypt(config.getSecret())) {
                    update.set(WecomProviderConfig::getSecret, encryptValue(config.getSecret()));
                    changed = true;
                }
                if (needsEncrypt(config.getToken())) {
                    update.set(WecomProviderConfig::getToken, encryptValue(config.getToken()));
                    changed = true;
                }
                if (needsEncrypt(config.getEncodingAesKey())) {
                    update.set(WecomProviderConfig::getEncodingAesKey, encryptValue(config.getEncodingAesKey()));
                    changed = true;
                }
                if (changed) {
                    configMapper.update(null, update);
                    log.info("wecom provider credentials encrypted at rest");
                }
            }
            int migrated = 0;
            for (WecomProviderAuth auth : authMapper.selectList(new LambdaQueryWrapper<>())) {
                LambdaUpdateWrapper<WecomProviderAuth> update = new LambdaUpdateWrapper<WecomProviderAuth>()
                        .eq(WecomProviderAuth::getId, auth.getId());
                boolean changed = false;
                if (needsEncrypt(auth.getPermanentCode())) {
                    update.set(WecomProviderAuth::getPermanentCode, encryptValue(auth.getPermanentCode()));
                    changed = true;
                }
                if (needsEncrypt(auth.getCorpAccessToken())) {
                    update.set(WecomProviderAuth::getCorpAccessToken, encryptValue(auth.getCorpAccessToken()));
                    changed = true;
                }
                if (changed) {
                    authMapper.update(null, update);
                    migrated++;
                }
            }
            if (migrated > 0) {
                log.info("wecom provider auth credentials encrypted at rest rows={}", migrated);
            }
        } catch (Exception e) {
            log.warn("wecom provider credentials encrypt migration failed: {}", e.getMessage());
        }
    }

    private boolean needsEncrypt(String value) {
        return notBlank(value) && !value.startsWith(CIPHER_PREFIX);
    }

    private JsonNode http(String url, ObjectNode body) {
        try {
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
            return objectMapper.readTree(response.body());
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(502, "企微服务商接口请求失败：" + e.getMessage());
        }
    }

    private void ensureOk(JsonNode data, String action) {
        int errcode = data.path("errcode").asInt(0);
        if (errcode != 0) {
            throw new BizException(502, action + "失败：" + friendlyError(errcode, data.path("errmsg").asText("")));
        }
    }

    private String friendlyError(int errcode, String errmsg) {
        return switch (errcode) {
            case 40001, 40014, 42001 -> "凭证无效或已过期（" + errcode + "），请检查服务商 Secret / suite_ticket";
            case 40082 -> "suite_ticket 无效或已过期（40082），请确认指令回调 URL 能正常接收推送";
            case 40013 -> "suite_id 不正确（40013），请检查服务ID";
            case 40078 -> "临时授权码无效或已过期（40078），请重新发起授权";
            case 60020 -> "服务器出口 IP 不在服务商可信 IP 白名单中（60020）";
            default -> "企微错误 " + errcode + "：" + errmsg;
        };
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String mask(String value) {
        if (!notBlank(value)) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.length() <= 8) {
            return "****";
        }
        return trimmed.substring(0, 4) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    private String maskWebhook(String value) {
        if (!notBlank(value)) {
            return "";
        }
        String trimmed = value.trim();
        int idx = trimmed.indexOf('?');
        String base = idx < 0 ? trimmed : trimmed.substring(0, idx);
        return base + (idx < 0 ? "" : "?key=****");
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
