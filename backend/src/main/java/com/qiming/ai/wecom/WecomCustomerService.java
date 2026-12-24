package com.qiming.ai.wecom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.LeadIntentLog;
import com.qiming.ai.entity.MktChannel;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomConfig;
import com.qiming.ai.entity.WecomCustomerConfig;
import com.qiming.ai.entity.WecomCustomerContact;
import com.qiming.ai.entity.WecomCustomerEvent;
import com.qiming.ai.entity.WecomGroupSendResult;
import com.qiming.ai.entity.WecomGroupSendTask;
import com.qiming.ai.entity.WecomProviderAuth;
import com.qiming.ai.mapper.LeadIntentLogMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.MktChannelMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomConfigMapper;
import com.qiming.ai.mapper.WecomCustomerConfigMapper;
import com.qiming.ai.mapper.WecomCustomerContactMapper;
import com.qiming.ai.mapper.WecomCustomerEventMapper;
import com.qiming.ai.mapper.WecomGroupSendResultMapper;
import com.qiming.ai.mapper.WecomGroupSendTaskMapper;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 企业微信「客户联系 / 群发」：
 * 渠道活码加好友 -> 回调入线索池 -> 自动欢迎语 -> 客户列表 -> 企业群发任务（成员企微客户端确认发送）与结果同步
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomCustomerService {

    private static final String API = "https://qyapi.weixin.qq.com/cgi-bin";
    /** 单个群发任务最多放多少客户，避免企微单次 external_userid 上限 */
    private static final int GROUP_SEND_BATCH_LIMIT = 100;
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_DELETED = "DELETED";
    private static final String STATUS_PENDING_VERIFY = "PENDING_VERIFY";

    private final WecomCustomerConfigMapper configMapper;
    private final WecomCustomerContactMapper contactMapper;
    private final WecomCustomerEventMapper eventMapper;
    private final WecomGroupSendTaskMapper groupTaskMapper;
    private final WecomGroupSendResultMapper groupResultMapper;
    private final WecomConfigMapper wecomConfigMapper;
    private final MktChannelMapper channelMapper;
    private final LeadMapper leadMapper;
    private final LeadIntentLogMapper intentLogMapper;
    private final SysUserMapper userMapper;
    private final TodoService todoService;
    private final WecomProviderTokenService providerTokenService;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final Map<String, CachedToken> tokenCache = new ConcurrentHashMap<>();
    private final Object[] contactLocks = createLocks(64);
    private final ExecutorService callbackExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "wecom-customer-callback");
        thread.setDaemon(true);
        return thread;
    });

    private record CachedToken(String token, long expireAt) {
    }

    private static Object[] createLocks(int size) {
        Object[] locks = new Object[size];
        for (int i = 0; i < size; i++) {
            locks[i] = new Object();
        }
        return locks;
    }

    @jakarta.annotation.PreDestroy
    public void shutdownCallbackExecutor() {
        callbackExecutor.shutdownNow();
    }

    // ==================== 配置 ====================

    public WecomCustomerConfig config(Long orgId) {
        if (orgId == null) {
            return null;
        }
        return configMapper.selectOne(new LambdaQueryWrapper<WecomCustomerConfig>()
                .eq(WecomCustomerConfig::getOrgId, orgId).last("limit 1"));
    }

    /** 当前机构微信客服接入方式：SELF 自营 / PROVIDER 服务商代管 */
    public String accessMode(Long orgId) {
        if (orgId == null) {
            return "SELF";
        }
        WecomConfig wecom = wecomConfigMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, orgId).last("limit 1"));
        return wecom != null && "PROVIDER".equalsIgnoreCase(safe(wecom.getAccessMode()))
                ? "PROVIDER" : "SELF";
    }

    private boolean providerManaged(Long orgId) {
        return "PROVIDER".equals(accessMode(orgId));
    }

    private String effectiveCorpId(Long orgId, WecomCustomerConfig config) {
        if (providerManaged(orgId)) {
            WecomProviderAuth auth = providerTokenService.activeAuthByOrg(orgId);
            if (auth != null && notBlank(auth.getAuthorizedCorpId())) {
                return auth.getAuthorizedCorpId().trim();
            }
        }
        if (config != null && notBlank(config.getCorpId())) {
            return config.getCorpId().trim();
        }
        WecomConfig wecom = wecomConfigMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, orgId).last("limit 1"));
        return wecom == null ? "" : safe(wecom.getCorpId()).trim();
    }

    public Map<String, Object> configView(Long orgId, String defaultCallbackUrl) {
        WecomCustomerConfig config = config(orgId);
        boolean provider = providerManaged(orgId);
        WecomProviderAuth providerAuth = provider ? providerTokenService.activeAuthByOrg(orgId) : null;
        boolean providerAuthorized = provider && providerAuth != null;
        String corpId = effectiveCorpId(orgId, config);
        String secret = config == null ? "" : safe(config.getContactSecret());
        boolean ready = provider ? providerAuthorized : (notBlank(corpId) && notBlank(secret));
        boolean callbackReady = provider ? providerAuthorized
                : (config != null && notBlank(config.getToken()) && notBlank(config.getEncodingAesKey()));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("configured", ready);
        view.put("ready", ready);
        view.put("accessMode", provider ? "PROVIDER" : "SELF");
        view.put("providerManaged", provider);
        view.put("providerAuthorized", providerAuthorized);
        view.put("providerCorpName", providerAuth == null ? "" : safe(providerAuth.getCorpName()));
        view.put("permissionStatus", config == null ? "" : safe(config.getPermissionStatus()));
        view.put("scopeStatus", config == null ? "" : safe(config.getScopeStatus()));
        view.put("lastError", config == null ? "" : safe(config.getLastError()));
        view.put("enabled", config == null || config.getEnabled() == null ? 0 : config.getEnabled());
        view.put("corpId", corpId);
        view.put("contactSecret", secret.isBlank() ? "" : mask(secret));
        view.put("token", config == null ? "" : safe(config.getToken()));
        view.put("encodingAesKey", config == null || !notBlank(config.getEncodingAesKey())
                ? "" : mask(config.getEncodingAesKey()));
        String custom = config == null ? "" : safe(config.getCallbackUrl()).trim();
        String effectiveCallback = provider ? safe(defaultCallbackUrl)
                : (notBlank(custom) ? custom : safe(defaultCallbackUrl));
        view.put("callbackUrl", effectiveCallback);
        view.put("defaultCallbackUrl", safe(defaultCallbackUrl));
        view.put("callbackReady", callbackReady);
        view.put("welcomeEnabled", config == null || config.getWelcomeEnabled() == null ? 1 : config.getWelcomeEnabled());
        view.put("welcomeText", config == null ? "" : safe(config.getWelcomeText()));
        view.put("welcomeLink", config == null ? "" : safe(config.getWelcomeLink()));
        view.put("lastSyncAt", config == null ? null : config.getLastSyncAt());
        view.put("contactCount", orgId == null ? 0 : contactMapper.selectCount(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getStatus, STATUS_ACTIVE)));
        view.put("staffOptions", staffOptions(orgId));
        return view;
    }

    public Map<String, Object> saveConfig(Long orgId, Map<String, Object> body) {
        boolean provider = providerManaged(orgId);
        WecomCustomerConfig config = config(orgId);
        boolean isNew = config == null;
        if (isNew) {
            config = new WecomCustomerConfig();
            config.setOrgId(orgId);
            config.setEnabled(0);
            config.setWelcomeEnabled(1);
            config.setCreatedAt(LocalDateTime.now());
        }
        config.setAccessMode(provider ? "PROVIDER" : "SELF");
        if (provider) {
            config.setCorpId(effectiveCorpId(orgId, null));
        } else {
            String corpId = text(body.get("corpId"));
            if (!corpId.isEmpty()) {
                config.setCorpId(corpId);
            } else if (!notBlank(config.getCorpId())) {
                config.setCorpId(effectiveCorpId(orgId, null));
            }
            String secret = text(body.get("contactSecret"));
            if (!secret.isEmpty() && !secret.contains("****")) {
                if (secret.length() > 160) {
                    throw new BizException("客户联系 Secret 过长");
                }
                config.setContactSecret(secret);
            }
            String token = text(body.get("token"));
            if (!token.isEmpty()) {
                config.setToken(token);
            }
            String aesKey = text(body.get("encodingAesKey"));
            if (!aesKey.isEmpty() && !aesKey.contains("****")) {
                config.setEncodingAesKey(aesKey);
            }
            if (body.containsKey("callbackUrl")) {
                String custom = text(body.get("callbackUrl"));
                if (!custom.isEmpty()) {
                    if (custom.length() > 300 || !custom.matches("^https?://[^\\s]+$")) {
                        throw new BizException("回调 URL 必须是 http:// 或 https:// 开头的完整地址");
                    }
                    config.setCallbackUrl(custom);
                } else {
                    config.setCallbackUrl("");
                }
            }
        }
        if (body.get("enabled") != null) {
            config.setEnabled(flag(body.get("enabled")) ? 1 : 0);
        }
        if (body.get("welcomeEnabled") != null) {
            config.setWelcomeEnabled(flag(body.get("welcomeEnabled")) ? 1 : 0);
        }
        if (body.containsKey("welcomeText")) {
            String welcomeText = text(body.get("welcomeText"));
            if (welcomeText.length() > 500) {
                throw new BizException("欢迎语最多 500 个字符");
            }
            config.setWelcomeText(welcomeText);
        }
        if (body.containsKey("welcomeLink")) {
            String welcomeLink = text(body.get("welcomeLink"));
            if (!welcomeLink.isEmpty() && !welcomeLink.matches("^https?://[^\\s]+$")) {
                throw new BizException("欢迎语链接必须是 http:// 或 https:// 开头的完整地址");
            }
            config.setWelcomeLink(welcomeLink);
        }
        config.setUpdatedAt(LocalDateTime.now());
        if (isNew) {
            configMapper.insert(config);
        } else {
            configMapper.updateById(config);
        }
        tokenCache.keySet().removeIf(key -> key.startsWith(orgId + ":"));
        return configView(orgId, "");
    }

    public Map<String, Object> test(Long orgId) {
        boolean provider = providerManaged(orgId);
        WecomCustomerConfig config = config(orgId);
        if (provider) {
            if (!providerTokenService.hasActiveAuth(orgId)) {
                throw new BizException("当前为服务商代管模式，请先完成服务商授权");
            }
        } else if (config == null || !notBlank(effectiveCorpId(orgId, config))
                || !notBlank(config.getContactSecret())) {
            throw new BizException("请先配置企业微信「客户联系」企业ID 与客户联系 Secret");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        String token;
        try {
            token = customerToken(config == null ? defaultConfigForToken(orgId, provider) : config);
        } catch (Exception e) {
            recordConfigStatus(orgId, "ERROR", null, e.getMessage());
            throw e;
        }
        result.put("tokenOk", true);
        try {
            JsonNode data = request(API + "/externalcontact/get_follow_user_list?access_token=" + encode(token), null);
            int followUsers = data.path("follow_user").size();
            result.put("apiOk", true);
            result.put("followUsers", followUsers);
            result.put("message", "客户联系接口连通正常");
            recordConfigStatus(orgId, "OK", followUsers > 0 ? "OK" : "EMPTY", "");
        } catch (Exception e) {
            result.put("apiOk", false);
            result.put("message", e.getMessage());
            recordConfigStatus(orgId, e.getMessage() != null && e.getMessage().contains("60011")
                    ? "NO_SCOPE" : "NO_PERMISSION", null, e.getMessage());
        }
        result.put("callbackReady", provider ? providerTokenService.hasActiveAuth(orgId)
                : (config != null && notBlank(config.getToken()) && notBlank(config.getEncodingAesKey())));
        return result;
    }

    /** 服务商授权权限发生变更（change_auth）时标记待重新检测权限与使用范围 */
    public void markProviderAuthChanged(Long orgId) {
        if (orgId == null) {
            return;
        }
        try {
            configMapper.update(null, new LambdaUpdateWrapper<WecomCustomerConfig>()
                    .eq(WecomCustomerConfig::getOrgId, orgId)
                    .set(WecomCustomerConfig::getPermissionStatus, "PENDING")
                    .set(WecomCustomerConfig::getScopeStatus, "PENDING")
                    .set(WecomCustomerConfig::getLastError, "服务商授权权限发生变更，请重新测试客户联系接口权限")
                    .set(WecomCustomerConfig::getUpdatedAt, LocalDateTime.now()));
        } catch (Exception ignored) {
            // 状态更新失败不影响授权变更处理
        }
    }

    private WecomCustomerConfig defaultConfigForToken(Long orgId, boolean provider) {
        WecomCustomerConfig config = new WecomCustomerConfig();
        config.setOrgId(orgId);
        config.setAccessMode(provider ? "PROVIDER" : "SELF");
        return config;
    }

    private void recordConfigStatus(Long orgId, String permissionStatus, String scopeStatus, String lastError) {
        try {
            LambdaUpdateWrapper<WecomCustomerConfig> update = new LambdaUpdateWrapper<WecomCustomerConfig>()
                    .eq(WecomCustomerConfig::getOrgId, orgId)
                    .set(WecomCustomerConfig::getPermissionStatus, permissionStatus)
                    .set(WecomCustomerConfig::getLastError,
                            lastError == null ? "" : (lastError.length() > 500 ? lastError.substring(0, 500) : lastError))
                    .set(WecomCustomerConfig::getUpdatedAt, LocalDateTime.now());
            if (scopeStatus != null) {
                update.set(WecomCustomerConfig::getScopeStatus, scopeStatus);
            }
            configMapper.update(null, update);
        } catch (Exception ignored) {
            // 状态回写失败不影响业务主流程
        }
    }

    private WecomCustomerConfig requireApiConfig(Long orgId) {
        boolean provider = providerManaged(orgId);
        WecomCustomerConfig config = config(orgId);
        if (provider) {
            if (!providerTokenService.hasActiveAuth(orgId)) {
                throw new BizException("当前机构为服务商代管模式，请先完成服务商授权");
            }
            if (config == null || config.getEnabled() == null || config.getEnabled() != 1) {
                throw new BizException("请先启用企业微信「客户联系」");
            }
            return config;
        }
        if (config == null || !notBlank(effectiveCorpId(orgId, config)) || !notBlank(config.getContactSecret())) {
            throw new BizException("请先配置企业微信「客户联系」企业ID 与客户联系 Secret");
        }
        if (config.getEnabled() == null || config.getEnabled() != 1) {
            throw new BizException("请先启用企业微信「客户联系」");
        }
        return config;
    }

    // ==================== 渠道活码 ====================

    /**
     * 为渠道物料创建企业微信「联系我」活码（加员工企微好友），返回 configId / qrCode
     */
    public Map<String, Object> createContactWay(Long orgId, String scene, List<String> staffUserIds, String remark) {
        WecomCustomerConfig config = requireApiConfig(orgId);
        if (staffUserIds == null || staffUserIds.isEmpty()) {
            throw new BizException("请选择至少一位有企业微信成员账号的接待员工");
        }
        if (!notBlank(scene)) {
            throw new BizException("渠道码不能为空");
        }
        String token = customerToken(config);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("type", staffUserIds.size() > 1 ? 2 : 1);
        body.put("scene", 2);
        body.put("style", 1);
        body.put("skip_verify", true);
        body.put("state", scene.trim());
        if (notBlank(remark)) {
            body.put("remark", remark.trim());
        }
        ArrayNode users = body.putArray("user");
        for (String userId : staffUserIds) {
            if (notBlank(userId)) {
                users.add(userId.trim());
            }
        }
        JsonNode data;
        try {
            data = callPost(token, "/externalcontact/add_contact_way", body);
            recordConfigStatus(orgId, "OK", null, "");
        } catch (BizException e) {
            recordConfigStatus(orgId, e.getMessage() != null && e.getMessage().contains("60011")
                    ? "NO_SCOPE" : "NO_PERMISSION", null, e.getMessage());
            throw e;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("configId", data.path("config_id").asText(""));
        result.put("qrCode", data.path("qr_code").asText(""));
        return result;
    }

    public void deleteContactWayBestEffort(Long orgId, String configId) {
        if (!notBlank(configId)) {
            return;
        }
        try {
            WecomCustomerConfig config = config(orgId);
            if (config == null || !notBlank(config.getContactSecret())) {
                return;
            }
            String token = customerToken(config);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("config_id", configId);
            callPost(token, "/externalcontact/del_contact_way", body);
        } catch (Exception e) {
            log.debug("wecom customer contact way delete skipped org={} configId={}: {}", orgId, configId, e.getMessage());
        }
    }

    /** 可选接待员工：本机构在职且填写了企业微信成员账号（wecom_userid）的员工 */
    public List<Map<String, Object>> staffOptions(Long orgId) {
        if (orgId == null) {
            return List.of();
        }
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getStatus, "ACTIVE")
                .in(SysUser::getRole, List.of("SALES", "BOSS", "TEACHER", "ADMIN", "PLATFORM_ADMIN"))
                .orderByAsc(SysUser::getId));
        List<Map<String, Object>> list = new ArrayList<>();
        for (SysUser user : users) {
            String wecomUserId = user.getWecomUserId() == null ? "" : user.getWecomUserId().trim();
            if (wecomUserId.isEmpty()) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", user.getId());
            item.put("name", safe(user.getName()));
            item.put("role", safe(user.getRole()));
            item.put("wecomUserId", wecomUserId);
            list.add(item);
        }
        return list;
    }

    // ==================== 回调：加好友入线索池 ====================

    public String verifyCallback(Long orgId, String signature, String timestamp, String nonce, String echostr) {
        WecomCustomerConfig config = resolveCallbackConfig(orgId, signature, timestamp, nonce, echostr);
        if (config == null || !notBlank(config.getToken()) || !notBlank(config.getEncodingAesKey())) {
            throw new BizException(403, "客户联系回调校验失败：请检查 Token 与 EncodingAESKey");
        }
        if (!notBlank(echostr)) {
            return "ok";
        }
        if (!WecomCrypto.verify(config.getToken(), timestamp, nonce, echostr, signature)) {
            throw new BizException(403, "客户联系回调签名校验失败");
        }
        return WecomCrypto.decrypt(config.getEncodingAesKey(), echostr);
    }

    public String handleCallback(Long orgId, String signature, String timestamp, String nonce, String xml) {
        String encrypt = WecomCrypto.extract(xml, "Encrypt");
        if (!notBlank(encrypt)) {
            return "success";
        }
        WecomCustomerConfig config = resolveCallbackConfig(orgId, signature, timestamp, nonce, encrypt);
        if (config == null) {
            log.warn("wecom customer callback cannot resolve tenant signature={}", signature);
            return "success";
        }
        if (notBlank(config.getToken()) && !WecomCrypto.verify(config.getToken(), timestamp, nonce, encrypt, signature)) {
            log.warn("wecom customer callback signature mismatch");
            return "success";
        }
        String plain = WecomCrypto.decrypt(config.getEncodingAesKey(), encrypt);
        String receiveId = WecomCrypto.receiveId(config.getEncodingAesKey(), encrypt);
        String corpId = effectiveCorpId(config.getOrgId(), config);
        if (notBlank(corpId) && notBlank(receiveId) && !receiveId.equals(corpId)) {
            log.warn("wecom customer callback receiveId mismatch org={} receiveId={}", config.getOrgId(), receiveId);
        }
        String eventType = WecomCrypto.extract(plain, "Event");
        if (!"change_external_contact".equalsIgnoreCase(eventType)) {
            log.debug("wecom customer callback ignored org={} event={}", config.getOrgId(), eventType);
            return "success";
        }
        String changeType = WecomCrypto.extract(plain, "ChangeType");
        String staffUserId = WecomCrypto.extract(plain, "UserID");
        String externalUserId = WecomCrypto.extract(plain, "ExternalUserID");
        String state = WecomCrypto.extract(plain, "State");
        String welcomeCode = WecomCrypto.extract(plain, "WelcomeCode");
        String createTime = WecomCrypto.extract(plain, "CreateTime");
        // 客户联系事件 XML 没有独立 event_id：用原始 XML 的 SHA-256 作为幂等键，重试内容一致即可去重
        String eventKey = "xml:" + sha256(plain);
        final Long tenantId = config.getOrgId();
        if (!recordEvent(tenantId, eventKey, eventType, changeType, externalUserId, staffUserId, state, plain)) {
            return "success";
        }
        callbackExecutor.submit(() -> processExternalEvent(tenantId, changeType, externalUserId,
                staffUserId, state, welcomeCode, createTime));
        return "success";
    }

    /**
     * 服务商代管模式：由 WecomProviderService 指令回调路由过来（InfoType=change_external_contact）
     * 同一套加好友 / 入线索池 / 欢迎语逻辑，token 通过服务商 corp_access_token 获取
     */
    public void handleProviderExternalEvent(Long orgId, String plain) {
        if (orgId == null || !notBlank(plain)) {
            return;
        }
        String infoType = WecomCrypto.extract(plain, "InfoType");
        if (notBlank(infoType) && !"change_external_contact".equalsIgnoreCase(infoType)) {
            return;
        }
        String changeType = WecomCrypto.extract(plain, "ChangeType");
        String staffUserId = WecomCrypto.extract(plain, "UserID");
        String externalUserId = WecomCrypto.extract(plain, "ExternalUserID");
        String state = WecomCrypto.extract(plain, "State");
        String welcomeCode = WecomCrypto.extract(plain, "WelcomeCode");
        String createTime = WecomCrypto.extract(plain, "CreateTime");
        if (!notBlank(createTime)) {
            createTime = WecomCrypto.extract(plain, "TimeStamp");
        }
        String eventKey = "provider:" + sha256(plain);
        if (!recordEvent(orgId, eventKey, "change_external_contact", changeType,
                externalUserId, staffUserId, state, plain)) {
            return;
        }
        processExternalEvent(orgId, changeType, externalUserId, staffUserId, state, welcomeCode, createTime);
    }

    private WecomCustomerConfig resolveCallbackConfig(Long orgId, String signature, String timestamp,
                                                      String nonce, String encrypt) {
        if (orgId != null) {
            if (providerManaged(orgId)) {
                // 服务商代管机构的客户联系事件走服务商指令回调，自营回调不消费
                return null;
            }
            WecomCustomerConfig config = config(orgId);
            return config != null && notBlank(config.getToken()) && notBlank(config.getEncodingAesKey()) ? config : null;
        }
        List<WecomCustomerConfig> all = configMapper.selectList(new LambdaQueryWrapper<WecomCustomerConfig>()
                        .eq(WecomCustomerConfig::getEnabled, 1).orderByAsc(WecomCustomerConfig::getId)).stream()
                .filter(item -> !providerManaged(item.getOrgId()))
                .filter(item -> notBlank(item.getToken()) && notBlank(item.getEncodingAesKey()))
                .toList();
        if (all.size() == 1) {
            return all.get(0);
        }
        for (WecomCustomerConfig candidate : all) {
            if (WecomCrypto.verify(candidate.getToken(), timestamp, nonce, encrypt, signature)) {
                return candidate;
            }
        }
        return null;
    }

    private boolean recordEvent(Long orgId, String eventKey, String eventType, String changeType,
                                String externalUserId, String staffUserId, String state, String payload) {
        Long exists = eventMapper.selectCount(new LambdaQueryWrapper<WecomCustomerEvent>()
                .eq(WecomCustomerEvent::getOrgId, orgId)
                .eq(WecomCustomerEvent::getEventKey, eventKey));
        if (exists != null && exists > 0) {
            return false;
        }
        WecomCustomerEvent event = new WecomCustomerEvent();
        event.setOrgId(orgId);
        event.setEventKey(eventKey);
        event.setEventType(eventType);
        event.setChangeType(changeType);
        event.setExternalUserId(externalUserId);
        event.setStaffUserId(staffUserId);
        event.setChannelCode(state);
        event.setPayload(payload != null && payload.length() > 60000 ? payload.substring(0, 60000) : payload);
        event.setCreatedAt(LocalDateTime.now());
        try {
            eventMapper.insert(event);
            return true;
        } catch (Exception e) {
            log.debug("wecom customer event duplicated org={} key={}", orgId, eventKey);
            return false;
        }
    }

    private void processExternalEvent(Long orgId, String changeType, String externalUserId,
                                      String staffUserId, String state, String welcomeCode, String createTime) {
        LoginUser previous = UserContext.current();
        try {
            if (previous == null) {
                UserContext.set(new LoginUser(null, orgId, "企微客户联系", "SYSTEM"));
            }
            if (!notBlank(changeType) || !notBlank(externalUserId)) {
                return;
            }
            String accessMode = accessMode(orgId);
            if ("del_external_contact".equalsIgnoreCase(changeType)
                    || "del_follow_user".equalsIgnoreCase(changeType)) {
                contactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                        .eq(WecomCustomerContact::getOrgId, orgId)
                        .eq(WecomCustomerContact::getAccessMode, accessMode)
                        .eq(WecomCustomerContact::getExternalUserId, externalUserId)
                        .eq(notBlank(staffUserId), WecomCustomerContact::getStaffUserId, staffUserId)
                        .set(WecomCustomerContact::getStatus, STATUS_DELETED)
                        .set(WecomCustomerContact::getUpdatedAt, LocalDateTime.now()));
                log.info("wecom customer deleted org={} external={} staff={} change={}",
                        orgId, externalUserId, staffUserId, changeType);
                return;
            }
            WecomCustomerConfig config = config(orgId);
            if (config == null) {
                return;
            }
            String token = null;
            try {
                token = customerToken(config);
            } catch (Exception e) {
                log.warn("wecom customer token failed during callback org={}: {}", orgId, e.getMessage());
            }
            if ("edit_external_contact".equalsIgnoreCase(changeType)) {
                if (token != null) {
                    ContactDetail detail = fetchExternalContact(token, externalUserId, staffUserId);
                    if (detail != null && notBlank(detail.name())) {
                        contactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                                .eq(WecomCustomerContact::getOrgId, orgId)
                                .eq(WecomCustomerContact::getAccessMode, accessMode)
                                .eq(WecomCustomerContact::getExternalUserId, externalUserId)
                                .eq(notBlank(staffUserId), WecomCustomerContact::getStaffUserId, staffUserId)
                                .set(WecomCustomerContact::getName, detail.name())
                                .set(WecomCustomerContact::getUpdatedAt, LocalDateTime.now()));
                    }
                }
                log.info("wecom customer edited org={} external={} staff={}", orgId, externalUserId, staffUserId);
                return;
            }
            if (!"add_external_contact".equalsIgnoreCase(changeType)
                    && !"add_half_external_contact".equalsIgnoreCase(changeType)) {
                return;
            }
            boolean active = "add_external_contact".equalsIgnoreCase(changeType);
            LocalDateTime addTime = parseEventTime(createTime);
            // 第一步：先快速落客户关系 / 线索并拿到 publicToken，不先调外部联系人详情接口
            WecomCustomerContact contact = upsertContactAndLead(orgId, config, externalUserId, staffUserId,
                    active, state, addTime, "", null, true);
            // 第二步：WelcomeCode 只有 20 秒有效且只能调用一次，立即发送预置欢迎语（不现调大模型）
            WelcomeResult welcome = WelcomeResult.skipped("未启用加好友欢迎语");
            if (active) {
                if (notBlank(welcomeCode) && token != null) {
                    welcome = sendWelcomeMessage(config, token, orgId, state, welcomeCode, contact);
                } else if (!notBlank(welcomeCode)) {
                    // 企业微信管理端已配置欢迎语或非首个接收应用时不会返回 WelcomeCode，不能假设可以补发
                    welcome = WelcomeResult.skipped("未返回 WelcomeCode（可能已在企微管理端配置欢迎语或非首个接收应用）");
                    log.info("wecom customer welcome skipped, no welcome_code org={} external={} staff={}",
                            orgId, externalUserId, staffUserId);
                }
            }
            markWelcome(orgId, accessMode, externalUserId, staffUserId, welcome);
            // 第三步：欢迎语已发出后再拉客户详情补全昵称 / 添加方式，失败不影响入池
            if (token != null) {
                ContactDetail detail = fetchExternalContact(token, externalUserId, staffUserId);
                String stateValue = notBlank(state) ? state : (detail == null ? "" : detail.state());
                upsertContactAndLead(orgId, config, externalUserId, staffUserId, active, stateValue,
                        addTime, detail == null ? "" : detail.name(), detail, false);
            }
        } catch (Exception e) {
            log.warn("wecom customer callback process failed org={} changeType={} external={}: {}",
                    orgId, changeType, externalUserId, e.getMessage(), e);
        } finally {
            if (previous == null) {
                UserContext.clear();
            } else {
                UserContext.set(previous);
            }
        }
    }

    private ContactDetail fetchExternalContact(String token, String externalUserId, String staffUserId) {
        try {
            String url = API + "/externalcontact/get?access_token=" + encode(token)
                    + "&external_userid=" + encode(externalUserId);
            JsonNode data = request(url, null);
            String name = data.path("external_contact").path("name").asText("");
            String state = "";
            String remark = "";
            int addWay = 0;
            long addTimeEpoch = 0;
            for (JsonNode item : data.path("follow_user")) {
                if (!notBlank(staffUserId) || staffUserId.equals(item.path("userid").asText(""))) {
                    if (!notBlank(staffUserId) && item.path("userid").asText("").isBlank()) {
                        continue;
                    }
                    state = item.path("state").asText("");
                    remark = item.path("remark").asText("");
                    addWay = item.path("add_way").asInt(0);
                    addTimeEpoch = item.path("createtime").asLong(0);
                    break;
                }
            }
            if (!notBlank(name) && notBlank(remark)) {
                name = remark;
            }
            LocalDateTime addTime = addTimeEpoch > 0
                    ? LocalDateTime.ofInstant(Instant.ofEpochSecond(addTimeEpoch), ZoneId.systemDefault()) : null;
            return new ContactDetail(name, state, addWay, addTime);
        } catch (Exception e) {
            log.debug("wecom external contact detail failed external={}: {}", externalUserId, e.getMessage());
            return null;
        }
    }

    private record ContactDetail(String name, String state, int addWay, LocalDateTime addTime) {
    }

    private WecomCustomerContact upsertContactAndLead(Long orgId, WecomCustomerConfig config, String externalUserId,
                                                      String staffUserId, boolean active, String state, LocalDateTime addTime,
                                                      String name, ContactDetail detail, boolean fromCallback) {
        String mode = accessMode(orgId);
        String lockKey = orgId + ":" + mode + ":" + safe(externalUserId) + ":" + safe(staffUserId);
        synchronized (contactLocks[(lockKey.hashCode() & Integer.MAX_VALUE) % contactLocks.length]) {
            SysUser staff = findStaffByWecomUserId(orgId, staffUserId);
            MktChannel channel = null;
            if (notBlank(state)) {
                channel = channelMapper.selectOne(new LambdaQueryWrapper<MktChannel>()
                        .eq(MktChannel::getOrgId, orgId)
                        .eq(MktChannel::getCode, state.trim())
                        .last("limit 1"));
                if (channel == null) {
                    channel = channelMapper.selectOne(new LambdaQueryWrapper<MktChannel>()
                            .eq(MktChannel::getOrgId, orgId)
                            .eq(MktChannel::getCode, state.trim().toUpperCase())
                            .last("limit 1"));
                }
            }
            WecomCustomerContact contact = contactMapper.selectOne(new LambdaQueryWrapper<WecomCustomerContact>()
                    .eq(WecomCustomerContact::getOrgId, orgId)
                    .eq(WecomCustomerContact::getAccessMode, mode)
                    .eq(WecomCustomerContact::getExternalUserId, externalUserId)
                    .eq(WecomCustomerContact::getStaffUserId, staffUserId)
                    .last("limit 1"));
            boolean contactNew = contact == null;
            boolean newlyAdded = contactNew || !STATUS_ACTIVE.equals(contact.getStatus());
            LocalDateTime now = LocalDateTime.now();
            if (contact == null) {
                contact = new WecomCustomerContact();
                contact.setOrgId(orgId);
                contact.setAccessMode(mode);
                contact.setExternalUserId(externalUserId);
                contact.setStaffUserId(staffUserId);
                contact.setCreatedAt(now);
            }
            if (!notBlank(contact.getPublicToken())) {
                contact.setPublicToken(UUID.randomUUID().toString().replace("-", ""));
            }
            contact.setStatus(active ? STATUS_ACTIVE : STATUS_PENDING_VERIFY);
            contact.setStaffId(staff == null ? null : staff.getId());
            if (channel != null) {
                contact.setChannelId(channel.getId());
                contact.setChannelCode(channel.getCode());
            } else if (!notBlank(contact.getChannelCode()) && notBlank(state)) {
                contact.setChannelCode(state);
            }
            if (notBlank(state)) {
                contact.setState(state);
            }
            if (notBlank(name)) {
                contact.setName(name);
            }
            if (detail != null) {
                contact.setAddWay(detail.addWay());
                if (detail.addTime() != null) {
                    contact.setAddTime(detail.addTime());
                }
            }
            if (contact.getAddTime() == null && addTime != null) {
                contact.setAddTime(addTime);
            }
            if (fromCallback && active) {
                contact.setLastInteractionAt(now);
            }
            contact.setLastSyncAt(now);
            contact.setUpdatedAt(now);

            Lead lead = contact.getLeadId() == null ? null : leadMapper.selectById(contact.getLeadId());
            boolean leadNew = false;
            if (lead == null && contact.getLeadId() == null) {
                lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, orgId)
                        .eq(Lead::getExternalUserId, externalUserId)
                        .eq(Lead::getDeleted, 0)
                        .orderByDesc(Lead::getId)
                        .last("limit 1"));
            }
            if (lead == null) {
                lead = new Lead();
                lead.setOrgId(orgId);
                lead.setCampusId(channel == null ? null : channel.getCampusId());
                lead.setChildName("微信客户" + tail(externalUserId));
                lead.setParentName(notBlank(contact.getName()) ? contact.getName() : "待补充");
                lead.setSource("企微客户");
                lead.setChannelCode(channel == null ? (notBlank(state) ? state : null) : channel.getCode());
                String remark = channel == null ? "扫码添加企微好友" : "扫码添加企微好友，渠道：" + channel.getName();
                if (staff != null) {
                    remark = remark + "，接待员工：" + safe(staff.getName());
                }
                lead.setRemark(remark);
                lead.setExternalUserId(externalUserId);
                lead.setOwnerId(staff != null ? staff.getId() : (channel == null ? null : channel.getOwnerId()));
                lead.setStage("NEW");
                lead.setIntentLevel("C");
                lead.setIntentScore(45);
                lead.setDeleted(0);
                lead.setCreatedAt(now);
                lead.setUpdatedAt(now);
                leadMapper.insert(lead);
                leadNew = true;
                LeadIntentLog intent = new LeadIntentLog();
                intent.setOrgId(orgId);
                intent.setLeadId(lead.getId());
                intent.setScore(45);
                intent.setLevel("C");
                intent.setReason("扫码添加企业微信客户" + (channel == null ? "" : "，渠道：" + channel.getName()));
                intent.setSource("CHANNEL");
                intent.setCreatedAt(now);
                intentLogMapper.insert(intent);
            } else {
                boolean dirty = false;
                if (channel != null && !notBlank(lead.getChannelCode())) {
                    lead.setChannelCode(channel.getCode());
                    dirty = true;
                }
                if (lead.getOwnerId() == null && staff != null) {
                    lead.setOwnerId(staff.getId());
                    dirty = true;
                }
                if (lead.getCampusId() == null && channel != null && channel.getCampusId() != null) {
                    lead.setCampusId(channel.getCampusId());
                    dirty = true;
                }
                if (notBlank(contact.getName())
                        && (!notBlank(lead.getParentName()) || "待补充".equals(lead.getParentName().trim()))) {
                    lead.setParentName(contact.getName());
                    dirty = true;
                }
                if (dirty) {
                    lead.setUpdatedAt(now);
                    leadMapper.updateById(lead);
                }
            }
            if (!notBlank(contact.getPhone()) && notBlank(lead.getPhone())) {
                contact.setPhone(lead.getPhone());
            }
            contact.setLeadId(lead.getId());
            if (contactNew) {
                contactMapper.insert(contact);
            } else {
                contactMapper.updateById(contact);
            }
            if (channel != null && (leadNew || newlyAdded)) {
                if (leadNew) {
                    channel.setLeadCount((channel.getLeadCount() == null ? 0 : channel.getLeadCount()) + 1);
                }
                if (fromCallback) {
                    channel.setScanCount((channel.getScanCount() == null ? 0 : channel.getScanCount()) + 1);
                }
                channelMapper.updateById(channel);
            }
            log.info("wecom customer contact saved org={} mode={} external={} staff={} lead={} newLead={} active={}",
                    orgId, mode, externalUserId, staffUserId, lead.getId(), leadNew, active);
            return contact;
        }
    }

    private record WelcomeResult(String status, String error) {
        static WelcomeResult skipped(String reason) {
            return new WelcomeResult("SKIPPED", reason == null ? "" : reason);
        }

        static WelcomeResult failed(String error) {
            return new WelcomeResult("FAILED", error == null ? "" : error);
        }

        static WelcomeResult success() {
            return new WelcomeResult("SUCCESS", "");
        }
    }

    private void markWelcome(Long orgId, String accessMode, String externalUserId, String staffUserId,
                             WelcomeResult result) {
        if (!notBlank(externalUserId) || result == null) {
            return;
        }
        String error = safe(result.error());
        if (error.length() > 300) {
            error = error.substring(0, 300);
        }
        try {
            contactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                    .eq(WecomCustomerContact::getOrgId, orgId)
                    .eq(WecomCustomerContact::getAccessMode, accessMode)
                    .eq(WecomCustomerContact::getExternalUserId, externalUserId)
                    .eq(notBlank(staffUserId), WecomCustomerContact::getStaffUserId, staffUserId)
                    .set(WecomCustomerContact::getWelcomeStatus, result.status())
                    .set(WecomCustomerContact::getWelcomeError, error)
                    .set(WecomCustomerContact::getWelcomeAt, LocalDateTime.now())
                    .set(WecomCustomerContact::getUpdatedAt, LocalDateTime.now()));
        } catch (Exception e) {
            log.debug("wecom customer welcome status update failed org={} external={}: {}",
                    orgId, externalUserId, e.getMessage());
        }
    }

    /**
     * 自动欢迎语：必须在收到事件后 20 秒内调用且 WelcomeCode 只能调用一次；
     * 这里只使用预置欢迎语配置（不现调大模型），失败只记录状态，不能依赖再次调用 WelcomeCode。
     */
    private WelcomeResult sendWelcomeMessage(WecomCustomerConfig config, String token, Long orgId,
                                             String state, String welcomeCode, WecomCustomerContact contact) {
        try {
            if (config.getWelcomeEnabled() != null && config.getWelcomeEnabled() == 0) {
                return WelcomeResult.skipped("未开启自动欢迎语");
            }
            MktChannel channel = null;
            if (notBlank(state)) {
                channel = channelMapper.selectOne(new LambdaQueryWrapper<MktChannel>()
                        .eq(MktChannel::getOrgId, orgId)
                        .eq(MktChannel::getCode, state.trim())
                        .last("limit 1"));
            }
            String text = channel != null && notBlank(channel.getWelcomeText())
                    ? channel.getWelcomeText() : safe(config.getWelcomeText());
            String link = channel != null && notBlank(channel.getWelcomeLink())
                    ? channel.getWelcomeLink() : safe(config.getWelcomeLink());
            if (!notBlank(text) && !notBlank(link)) {
                return WelcomeResult.skipped("未配置欢迎语");
            }
            if (!notBlank(text)) {
                text = "您好，欢迎添加企业微信，后续由我为您服务～";
            }
            if (!notBlank(link) && channel != null && notBlank(channel.getCode())) {
                link = trimSlash(publicBaseUrl) + "/c/" + channel.getCode();
            }
            link = appendContactToken(link, contact == null ? "" : contact.getPublicToken(), channel);
            ObjectNode body = objectMapper.createObjectNode();
            body.put("welcome_code", welcomeCode);
            body.putObject("text").put("content", text);
            if (notBlank(link)) {
                ArrayNode attachments = body.putArray("attachments");
                ObjectNode linkNode = attachments.addObject();
                linkNode.put("msgtype", "link");
                ObjectNode linkObj = linkNode.putObject("link");
                linkObj.put("title", "点击查看详情");
                linkObj.put("url", link.trim());
            }
            callPost(token, "/externalcontact/send_welcome_msg", body);
            log.info("wecom customer welcome sent org={} external={} staff={}",
                    orgId, contact == null ? "" : contact.getExternalUserId(),
                    contact == null ? "" : contact.getStaffUserId());
            return WelcomeResult.success();
        } catch (Exception e) {
            log.warn("wecom customer welcome message failed org={}: {}", orgId, e.getMessage());
            return WelcomeResult.failed(e.getMessage());
        }
    }

    private String appendContactToken(String link, String publicToken, MktChannel channel) {
        if (!notBlank(link) || !notBlank(publicToken)) {
            return link;
        }
        boolean landingLink = channel != null && link.contains("/c/" + safe(channel.getCode()));
        if (!landingLink) {
            return link;
        }
        String trimmed = link.trim();
        if (trimmed.matches(".*[?&]cc=.*")) {
            return trimmed;
        }
        return trimmed + (trimmed.contains("?") ? "&" : "?") + "cc=" + encode(publicToken);
    }

    private String trimSlash(String value) {
        String v = safe(value).trim();
        while (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        return v;
    }

    private java.util.Collection<String> singleStaffSet(String staffUserId) {
        return notBlank(staffUserId) ? List.of(staffUserId) : List.of();
    }

    private SysUser findStaffByWecomUserId(Long orgId, String wecomUserId) {
        if (!notBlank(wecomUserId)) {
            return null;
        }
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getWecomUserId, wecomUserId.trim()));
        for (SysUser user : users) {
            if ("ACTIVE".equalsIgnoreCase(safe(user.getStatus()))) {
                return user;
            }
        }
        return users.isEmpty() ? null : users.get(0);
    }

    // ==================== 同步与客户列表 ====================

    public Map<String, Object> syncContacts(Long orgId) {
        WecomCustomerConfig config = requireApiConfig(orgId);
        String token = customerToken(config);
        List<SysUser> staffList = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getStatus, "ACTIVE"));
        int synced = 0;
        int leadsCreated = 0;
        int errors = 0;
        String lastError = "";
        for (SysUser staff : staffList) {
            String wecomUserId = staff.getWecomUserId() == null ? "" : staff.getWecomUserId().trim();
            if (wecomUserId.isEmpty()) {
                continue;
            }
            List<String> externalIds = new ArrayList<>();
            try {
                JsonNode data = request(API + "/externalcontact/list?access_token=" + encode(token)
                        + "&userid=" + encode(wecomUserId), null);
                for (JsonNode item : data.path("external_userid")) {
                    String id = item.asText("");
                    if (notBlank(id)) {
                        externalIds.add(id);
                    }
                }
            } catch (Exception e) {
                errors++;
                lastError = e.getMessage();
                log.warn("wecom customer list failed org={} staff={}: {}", orgId, wecomUserId, e.getMessage());
                continue;
            }
            for (String externalId : externalIds) {
                try {
                    ContactDetail detail = fetchExternalContact(token, externalId, wecomUserId);
                    Long before = leadMapper.selectCount(new LambdaQueryWrapper<Lead>()
                            .eq(Lead::getOrgId, orgId)
                            .eq(Lead::getExternalUserId, externalId)
                            .eq(Lead::getDeleted, 0));
                    upsertContactAndLead(orgId, config, externalId, wecomUserId, true,
                            detail == null ? "" : detail.state(),
                            detail == null ? null : detail.addTime(),
                            detail == null ? "" : detail.name(), detail, false);
                    if (before == null || before == 0) {
                        leadsCreated++;
                    }
                    synced++;
                } catch (Exception e) {
                    errors++;
                    lastError = e.getMessage();
                    log.warn("wecom customer sync contact failed org={} external={}: {}",
                            orgId, externalId, e.getMessage());
                }
            }
        }
        config.setLastSyncAt(LocalDateTime.now());
        configMapper.updateById(config);
        if (synced == 0 && errors > 0 && notBlank(lastError)) {
            recordConfigStatus(orgId, lastError.contains("60011") ? "NO_SCOPE" : "NO_PERMISSION", null, lastError);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("synced", synced);
        result.put("leadsCreated", leadsCreated);
        result.put("errors", errors);
        result.put("lastSyncAt", config.getLastSyncAt());
        return result;
    }

    public List<Map<String, Object>> listContacts(Long orgId, String keyword, Long staffId, String status) {
        List<WecomCustomerContact> contacts = contactMapper.selectList(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(notBlank(status), WecomCustomerContact::getStatus, status)
                .eq(staffId != null, WecomCustomerContact::getStaffId, staffId)
                .orderByDesc(WecomCustomerContact::getId)
                .last("limit 500"));
        Map<Long, Lead> leads = new LinkedHashMap<>();
        List<Long> leadIds = contacts.stream().map(WecomCustomerContact::getLeadId)
                .filter(Objects::nonNull).distinct().toList();
        if (!leadIds.isEmpty()) {
            for (Lead lead : leadMapper.selectBatchIds(leadIds)) {
                leads.put(lead.getId(), lead);
            }
        }
        Map<Long, MktChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<MktChannel>()
                        .eq(MktChannel::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(MktChannel::getId, Function.identity(), (a, b) -> a));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        String kw = text(keyword).toLowerCase();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WecomCustomerContact contact : contacts) {
            Lead lead = contact.getLeadId() == null ? null : leads.get(contact.getLeadId());
            String haystack = (safe(contact.getName()) + " " + safe(contact.getExternalUserId()) + " "
                    + (lead == null ? "" : safe(lead.getParentName()) + " " + safe(lead.getChildName()) + " " + safe(lead.getPhone())))
                    .toLowerCase();
            if (!kw.isEmpty() && !haystack.contains(kw)) {
                continue;
            }
            rows.add(contactView(contact, lead, channels, users));
        }
        return rows;
    }

    private Map<String, Object> contactView(WecomCustomerContact contact, Lead lead,
                                            Map<Long, MktChannel> channels, Map<Long, SysUser> users) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", contact.getId());
        view.put("externalUserId", contact.getExternalUserId());
        view.put("staffUserId", contact.getStaffUserId());
        view.put("staffId", contact.getStaffId());
        SysUser staff = contact.getStaffId() == null ? null : users.get(contact.getStaffId());
        view.put("staffName", staff == null ? safe(contact.getStaffUserId()) : safe(staff.getName()));
        view.put("leadId", contact.getLeadId());
        view.put("name", safe(contact.getName()));
        view.put("phone", notBlank(contact.getPhone()) ? contact.getPhone() : (lead == null ? "" : safe(lead.getPhone())));
        view.put("accessMode", safe(contact.getAccessMode()));
        view.put("welcomeStatus", safe(contact.getWelcomeStatus()));
        view.put("welcomeError", safe(contact.getWelcomeError()));
        view.put("status", contact.getStatus());
        view.put("channelId", contact.getChannelId());
        view.put("channelCode", safe(contact.getChannelCode()));
        MktChannel channel = contact.getChannelId() == null ? null : channels.get(contact.getChannelId());
        view.put("channelName", channel == null ? safe(contact.getChannelCode()) : safe(channel.getName()));
        view.put("addTime", contact.getAddTime());
        view.put("lastGroupSendAt", contact.getLastGroupSendAt());
        view.put("createdAt", contact.getCreatedAt());
        if (lead != null) {
            view.put("parentName", safe(lead.getParentName()));
            view.put("childName", safe(lead.getChildName()));
            view.put("phone", notBlank(contact.getPhone()) ? contact.getPhone() : safe(lead.getPhone()));
            view.put("stage", safe(lead.getStage()));
            view.put("intentLevel", safe(lead.getIntentLevel()));
            view.put("ownerId", lead.getOwnerId());
            SysUser owner = lead.getOwnerId() == null ? null : users.get(lead.getOwnerId());
            view.put("ownerName", owner == null ? "" : safe(owner.getName()));
        } else {
            view.put("parentName", "");
            view.put("childName", "");
            view.put("phone", "");
            view.put("stage", "");
            view.put("intentLevel", "");
            view.put("ownerId", null);
            view.put("ownerName", "");
        }
        return view;
    }

    // ==================== 企业群发 ====================

    public Map<String, Object> groupSendPreview(Long orgId, Map<String, Object> body) {
        List<WecomCustomerContact> contacts = eligibleContacts(orgId, body);
        Map<String, Long> byStaff = contacts.stream()
                .collect(Collectors.groupingBy(WecomCustomerContact::getStaffUserId, LinkedHashMap::new, Collectors.counting()));
        Map<String, SysUser> staffMap = staffByWecomUserIds(orgId, byStaff.keySet());
        List<Map<String, Object>> groups = new ArrayList<>();
        byStaff.forEach((staffUserId, count) -> {
            SysUser staff = staffMap.get(staffUserId);
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("staffUserId", staffUserId);
            group.put("staffId", staff == null ? null : staff.getId());
            group.put("staffName", staff == null ? staffUserId : safe(staff.getName()));
            group.put("count", count);
            groups.add(group);
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contactCount", contacts.size());
        result.put("staffGroups", groups);
        result.put("staffCount", groups.size());
        return result;
    }

    private List<WecomCustomerContact> eligibleContacts(Long orgId, Map<String, Object> body) {
        LambdaQueryWrapper<WecomCustomerContact> query = new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getStatus, STATUS_ACTIVE)
                .isNotNull(WecomCustomerContact::getLeadId)
                .orderByDesc(WecomCustomerContact::getId);
        Object channelId = body == null ? null : body.get("channelId");
        if (channelId != null && !String.valueOf(channelId).isBlank() && !"null".equals(String.valueOf(channelId))) {
            query.eq(WecomCustomerContact::getChannelId, Long.valueOf(String.valueOf(channelId)));
        }
        Object staffId = body == null ? null : body.get("staffId");
        if (staffId != null && !String.valueOf(staffId).isBlank() && !"null".equals(String.valueOf(staffId))) {
            query.eq(WecomCustomerContact::getStaffId, Long.valueOf(String.valueOf(staffId)));
        }
        Object externalIds = body == null ? null : body.get("externalUserIds");
        if (externalIds instanceof List<?> list && !list.isEmpty()) {
            query.in(WecomCustomerContact::getExternalUserId,
                    list.stream().map(String::valueOf).filter(WecomCustomerService::notBlank).toList());
        }
        List<WecomCustomerContact> contacts = contactMapper.selectList(query);
        // 排除已成交/无效线索，避免已报名家长继续收到营销群发
        List<Long> leadIds = contacts.stream().map(WecomCustomerContact::getLeadId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, Lead> leads = new LinkedHashMap<>();
        if (!leadIds.isEmpty()) {
            for (Lead lead : leadMapper.selectBatchIds(leadIds)) {
                leads.put(lead.getId(), lead);
            }
        }
        String kw = body == null ? "" : text(body.get("keyword")).toLowerCase();
        List<WecomCustomerContact> result = new ArrayList<>();
        for (WecomCustomerContact contact : contacts) {
            Lead lead = leads.get(contact.getLeadId());
            if (lead == null || lead.getDeleted() != null && lead.getDeleted() != 0
                    || "SIGNED".equalsIgnoreCase(lead.getStage())) {
                continue;
            }
            if (!kw.isEmpty()) {
                String hay = (safe(contact.getName()) + " " + safe(lead.getParentName()) + " "
                        + safe(lead.getChildName()) + " " + safe(lead.getPhone())).toLowerCase();
                if (!hay.contains(kw)) {
                    continue;
                }
            }
            result.add(contact);
        }
        // 同一客户可能被多个员工添加：群发必须选定唯一发送员工，避免同一客户被多个群发任务重复命中
        Map<String, WecomCustomerContact> primaryByExternal = new LinkedHashMap<>();
        for (WecomCustomerContact contact : result) {
            WecomCustomerContact current = primaryByExternal.get(contact.getExternalUserId());
            if (current == null || isMoreRecentInteraction(contact, current)) {
                primaryByExternal.put(contact.getExternalUserId(), contact);
            }
        }
        return new ArrayList<>(primaryByExternal.values());
    }

    /** 同一 external_userid 多员工关系时，优先取最近互动 / 最近添加 / 最新记录的一位作为唯一发送员工 */
    private boolean isMoreRecentInteraction(WecomCustomerContact left, WecomCustomerContact right) {
        LocalDateTime leftTime = left.getLastInteractionAt() != null ? left.getLastInteractionAt() : left.getAddTime();
        LocalDateTime rightTime = right.getLastInteractionAt() != null ? right.getLastInteractionAt() : right.getAddTime();
        if (leftTime != null && rightTime != null && !leftTime.equals(rightTime)) {
            return leftTime.isAfter(rightTime);
        }
        if (leftTime != null && rightTime == null) {
            return true;
        }
        if (leftTime == null && rightTime != null) {
            return false;
        }
        return left.getId() != null && (right.getId() == null || left.getId() > right.getId());
    }

    public Map<String, Object> createGroupSend(Long orgId, Long userId, Map<String, Object> body) {
        WecomCustomerConfig config = requireApiConfig(orgId);
        String token = customerToken(config);
        String title = text(body.get("title"));
        if (title.isEmpty()) {
            title = "客户群发";
        }
        String content = text(body.get("content"));
        if (content.isEmpty()) {
            throw new BizException("请填写群发文本内容");
        }
        if (content.length() > 900) {
            throw new BizException("群发文本内容最多 900 个字符");
        }
        String linkUrl = text(body.get("linkUrl"));
        if (!linkUrl.isEmpty() && (!linkUrl.matches("^https?://[^\\s]+$") || linkUrl.length() > 500)) {
            throw new BizException("群发链接必须是 http:// 或 https:// 开头的完整地址");
        }
        String linkTitle = text(body.get("linkTitle"));
        if (linkTitle.isEmpty()) {
            linkTitle = title;
        }
        String picUrl = text(body.get("picUrl"));
        if (!picUrl.isEmpty() && !picUrl.matches("^https?://[^\\s]+$")) {
            throw new BizException("链接封面图必须是 http(s) 地址");
        }
        List<WecomCustomerContact> contacts = eligibleContacts(orgId, body);
        if (contacts.isEmpty()) {
            throw new BizException("没有符合条件的企微客户（已成交或已删除好友的客户不会发送）");
        }
        Map<Long, Lead> leadMap = new LinkedHashMap<>();
        List<Long> leadIds = contacts.stream().map(WecomCustomerContact::getLeadId)
                .filter(Objects::nonNull).distinct().toList();
        if (!leadIds.isEmpty()) {
            for (Lead lead : leadMapper.selectBatchIds(leadIds)) {
                leadMap.put(lead.getId(), lead);
            }
        }
        Map<String, List<WecomCustomerContact>> byStaff = contacts.stream()
                .collect(Collectors.groupingBy(WecomCustomerContact::getStaffUserId, LinkedHashMap::new, Collectors.toList()));
        Map<String, SysUser> staffMap = staffByWecomUserIds(orgId, byStaff.keySet());
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> created = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (Map.Entry<String, List<WecomCustomerContact>> entry : byStaff.entrySet()) {
            String staffUserId = entry.getKey();
            List<WecomCustomerContact> staffContacts = entry.getValue();
            SysUser staff = staffMap.get(staffUserId);
            for (int from = 0; from < staffContacts.size(); from += GROUP_SEND_BATCH_LIMIT) {
                List<WecomCustomerContact> chunk = staffContacts.subList(from,
                        Math.min(staffContacts.size(), from + GROUP_SEND_BATCH_LIMIT));
                try {
                    ObjectNode req = objectMapper.createObjectNode();
                    req.put("chat_type", "single");
                    req.put("sender", staffUserId);
                    ArrayNode externalIds = req.putArray("external_userid");
                    for (WecomCustomerContact contact : chunk) {
                        externalIds.add(contact.getExternalUserId());
                    }
                    req.putObject("text").put("content", content);
                    if (notBlank(linkUrl)) {
                        ArrayNode attachments = req.putArray("attachments");
                        ObjectNode linkNode = attachments.addObject();
                        linkNode.put("msgtype", "link");
                        ObjectNode link = linkNode.putObject("link");
                        link.put("title", linkTitle);
                        if (notBlank(picUrl)) {
                            link.put("picurl", picUrl);
                        }
                        link.put("url", linkUrl);
                    }
                    JsonNode data = callPost(token, "/externalcontact/add_msg_template", req);
                    String msgId = data.path("msgid").asText("");
                    List<String> failExternal = new ArrayList<>();
                    for (JsonNode fail : data.path("fail_list")) {
                        String id = fail.isTextual() ? fail.asText("") : fail.path("external_userid").asText("");
                        if (notBlank(id)) {
                            failExternal.add(id);
                        }
                    }
                    WecomGroupSendTask task = new WecomGroupSendTask();
                    task.setOrgId(orgId);
                    task.setMsgId(msgId);
                    task.setSenderUserId(staffUserId);
                    task.setSenderId(staff == null ? null : staff.getId());
                    task.setTitle(title);
                    task.setContent(content);
                    task.setLinkUrl(linkUrl);
                    task.setLinkTitle(linkTitle);
                    task.setPicUrl(picUrl);
                    task.setStatus("WAITING_STAFF_CONFIRM");
                    task.setTotalCount(chunk.size());
                    task.setSentCount(0);
                    task.setFailedCount(failExternal.size());
                    task.setPendingCount(Math.max(0, chunk.size() - failExternal.size()));
                    task.setFailListJson(objectMapper.writeValueAsString(failExternal));
                    task.setExpireAt(now.plusDays(7));
                    task.setCreatedBy(userId);
                    task.setCreatedAt(now);
                    task.setUpdatedAt(now);
                    groupTaskMapper.insert(task);
                    for (WecomCustomerContact contact : chunk) {
                        WecomGroupSendResult result = new WecomGroupSendResult();
                        result.setOrgId(orgId);
                        result.setTaskId(task.getId());
                        result.setExternalUserId(contact.getExternalUserId());
                        result.setLeadId(contact.getLeadId());
                        result.setStaffUserId(staffUserId);
                        boolean failed = failExternal.contains(contact.getExternalUserId());
                        result.setSendStatus(failed ? "FAILED" : "PENDING");
                        result.setFailReason(failed ? "企业微信创建群发任务时返回失败" : "");
                        result.setCreatedAt(now);
                        result.setUpdatedAt(now);
                        groupResultMapper.insert(result);
                    }
                    remindStaff(orgId, task, staff);
                    created.add(groupSendTaskView(task, staffMap));
                } catch (Exception e) {
                    errors.add(staffUserId + "：" + e.getMessage());
                    log.warn("wecom group send create failed org={} staff={}: {}",
                            orgId, staffUserId, e.getMessage());
                }
            }
        }
        if (created.isEmpty()) {
            throw new BizException(errors.isEmpty() ? "创建群发任务失败"
                    : "创建群发任务失败：" + String.join("；", errors));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tasks", created);
        result.put("taskCount", created.size());
        result.put("contactCount", contacts.size());
        result.put("errors", errors);
        result.put("message", "已创建 " + created.size() + " 个群发任务，请对应员工在企业微信客户端「群发助手」确认发送");
        return result;
    }

    private void remindStaff(Long orgId, WecomGroupSendTask task, SysUser staff) {
        if (task == null || task.getId() == null) {
            return;
        }
        Long senderId = task.getSenderId() != null ? task.getSenderId() : (staff == null ? null : staff.getId());
        if (senderId == null) {
            return;
        }
        todoService.upsertPending(orgId, null, "WECOM_GROUP_SEND",
                "请在企业微信确认发送群发消息",
                "群发任务《" + safe(task.getTitle()) + "》已创建，共 " + (task.getTotalCount() == null ? 0 : task.getTotalCount())
                        + " 位客户，请打开企业微信「群发助手」确认发送。",
                "WECOM_GROUP_SEND", task.getId(), senderId, LocalDateTime.now().plusHours(24));
    }

    public List<Map<String, Object>> listGroupSendTasks(Long orgId) {
        List<WecomGroupSendTask> tasks = groupTaskMapper.selectList(new LambdaQueryWrapper<WecomGroupSendTask>()
                .eq(WecomGroupSendTask::getOrgId, orgId)
                .orderByDesc(WecomGroupSendTask::getId)
                .last("limit 100"));
        Map<String, SysUser> staffMap = staffByWecomUserIds(orgId,
                tasks.stream().map(WecomGroupSendTask::getSenderUserId).filter(Objects::nonNull).collect(Collectors.toSet()));
        return tasks.stream().map(task -> groupSendTaskView(task, staffMap)).toList();
    }

    public Map<String, Object> groupSendTaskDetail(Long orgId, Long taskId) {
        WecomGroupSendTask task = groupTaskMapper.selectOne(new LambdaQueryWrapper<WecomGroupSendTask>()
                .eq(WecomGroupSendTask::getOrgId, orgId)
                .eq(WecomGroupSendTask::getId, taskId).last("limit 1"));
        if (task == null) {
            throw new BizException("群发任务不存在");
        }
        Map<String, SysUser> staffMap = staffByWecomUserIds(orgId, singleStaffSet(task.getSenderUserId()));
        Map<String, Object> view = groupSendTaskView(task, staffMap);
        List<WecomGroupSendResult> results = groupResultMapper.selectList(new LambdaQueryWrapper<WecomGroupSendResult>()
                .eq(WecomGroupSendResult::getOrgId, orgId)
                .eq(WecomGroupSendResult::getTaskId, taskId)
                .orderByDesc(WecomGroupSendResult::getId));
        List<Long> leadIds = results.stream().map(WecomGroupSendResult::getLeadId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, Lead> leads = new LinkedHashMap<>();
        if (!leadIds.isEmpty()) {
            for (Lead lead : leadMapper.selectBatchIds(leadIds)) {
                leads.put(lead.getId(), lead);
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WecomGroupSendResult item : results) {
            Lead lead = item.getLeadId() == null ? null : leads.get(item.getLeadId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.getId());
            row.put("externalUserId", item.getExternalUserId());
            row.put("leadId", item.getLeadId());
            row.put("parentName", lead == null ? "" : safe(lead.getParentName()));
            row.put("childName", lead == null ? "" : safe(lead.getChildName()));
            row.put("phone", lead == null ? "" : safe(lead.getPhone()));
            row.put("sendStatus", item.getSendStatus());
            row.put("providerStatus", item.getProviderStatus());
            row.put("failReason", safe(item.getFailReason()));
            row.put("sentAt", item.getSentAt());
            rows.add(row);
        }
        view.put("results", rows);
        return view;
    }

    public Map<String, Object> syncGroupSendTask(Long orgId, Long taskId) {
        WecomCustomerConfig config = requireApiConfig(orgId);
        String token = customerToken(config);
        WecomGroupSendTask task = groupTaskMapper.selectOne(new LambdaQueryWrapper<WecomGroupSendTask>()
                .eq(WecomGroupSendTask::getOrgId, orgId)
                .eq(WecomGroupSendTask::getId, taskId).last("limit 1"));
        if (task == null) {
            throw new BizException("群发任务不存在");
        }
        if (!notBlank(task.getMsgId())) {
            throw new BizException("该群发任务没有企业微信 msgid，无法同步结果");
        }
        LocalDateTime now = LocalDateTime.now();
        // 先用官方「获取群发成员发送任务列表」判断执行员工是否已在企微客户端确认（task_list：0 未发送 / 1 已发送）
        boolean confirmed = querySenderConfirmed(token, task.getMsgId(), task.getSenderUserId());
        task.setConfirmedCount(confirmed ? 1 : 0);
        List<WecomGroupSendResult> results = groupResultMapper.selectList(new LambdaQueryWrapper<WecomGroupSendResult>()
                .eq(WecomGroupSendResult::getOrgId, orgId)
                .eq(WecomGroupSendResult::getTaskId, taskId));
        Map<String, WecomGroupSendResult> byExternal = results.stream()
                .collect(Collectors.toMap(WecomGroupSendResult::getExternalUserId, Function.identity(), (a, b) -> a));
        if (confirmed) {
            // 员工确认后，再用官方「获取企业群发成员执行结果」按 msgid 拉取每个客户的发送回执
            fetchGroupSendResults(token, task, byExternal, now);
        }
        List<WecomGroupSendResult> latest = new ArrayList<>(byExternal.values());
        int sent = (int) latest.stream().filter(r -> "SENT".equals(r.getSendStatus())).count();
        int failed = (int) latest.stream().filter(r -> "FAILED".equals(r.getSendStatus())).count();
        int pending = latest.size() - sent - failed;
        task.setSentCount(sent);
        task.setFailedCount(failed);
        task.setPendingCount(pending);
        task.setTotalCount(latest.size());
        if (latest.size() > 0 && sent == latest.size()) {
            task.setStatus("SENT");
        } else if (latest.size() > 0 && failed == latest.size()) {
            task.setStatus("FAILED");
        } else if (sent > 0) {
            task.setStatus("PARTIAL");
        } else if (confirmed) {
            task.setStatus("SENDING");
        } else if (task.getExpireAt() != null && now.isAfter(task.getExpireAt())) {
            task.setStatus("EXPIRED");
        } else {
            task.setStatus("WAITING_STAFF_CONFIRM");
        }
        task.setUpdatedAt(now);
        groupTaskMapper.updateById(task);
        if (sent > 0) {
            for (WecomGroupSendResult result : latest) {
                if ("SENT".equals(result.getSendStatus())) {
                    contactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                            .eq(WecomCustomerContact::getOrgId, orgId)
                            .eq(WecomCustomerContact::getStaffUserId, task.getSenderUserId())
                            .eq(WecomCustomerContact::getExternalUserId, result.getExternalUserId())
                            .set(WecomCustomerContact::getLastGroupSendAt, now));
                }
            }
        }
        return groupSendTaskDetail(orgId, taskId);
    }

    /** 员工是否已确认群发：官方 get_groupmsg_task 返回 task_list，status=1（已发送）或 send_time>0 视为已确认 */
    private boolean querySenderConfirmed(String token, String msgId, String senderUserId) {
        String cursor = "";
        for (int page = 0; page < 50; page++) {
            ObjectNode req = objectMapper.createObjectNode();
            req.put("msgid", msgId);
            req.put("limit", 1000);
            if (notBlank(cursor)) {
                req.put("cursor", cursor);
            }
            JsonNode data = callPost(token, "/externalcontact/get_groupmsg_task", req);
            for (JsonNode item : data.path("task_list")) {
                String userid = item.path("userid").asText("");
                if (notBlank(senderUserId) && !senderUserId.equals(userid)) {
                    continue;
                }
                if (item.path("status").asInt(0) == 1 || item.path("send_time").asLong(0) > 0) {
                    return true;
                }
            }
            cursor = data.path("next_cursor").asText("");
            if (!notBlank(cursor)) {
                break;
            }
        }
        return false;
    }

    /**
     * 官方「获取企业群发成员执行结果」get_groupmsg_send_result：
     * 返回 send_list（external_userid/userid/status/send_time），status：0 未发送、1 已发送、2 客户不是好友、3 客户已收到其他群发消息
     */
    private void fetchGroupSendResults(String token, WecomGroupSendTask task,
                                       Map<String, WecomGroupSendResult> byExternal, LocalDateTime now) {
        String cursor = "";
        for (int page = 0; page < 50; page++) {
            ObjectNode req = objectMapper.createObjectNode();
            req.put("msgid", task.getMsgId());
            if (notBlank(task.getSenderUserId())) {
                req.put("userid", task.getSenderUserId());
            }
            req.put("limit", 1000);
            if (notBlank(cursor)) {
                req.put("cursor", cursor);
            }
            JsonNode data = callPost(token, "/externalcontact/get_groupmsg_send_result", req);
            for (JsonNode item : data.path("send_list")) {
                String externalId = item.path("external_userid").asText("");
                if (!notBlank(externalId)) {
                    continue;
                }
                WecomGroupSendResult result = byExternal.get(externalId);
                if (result == null) {
                    result = new WecomGroupSendResult();
                    result.setOrgId(task.getOrgId());
                    result.setTaskId(task.getId());
                    result.setExternalUserId(externalId);
                    result.setStaffUserId(task.getSenderUserId());
                    result.setCreatedAt(now);
                    byExternal.put(externalId, result);
                }
                int providerStatus = item.path("status").asInt(0);
                long sendTime = item.path("send_time").asLong(0);
                LocalDateTime sentAt = sendTime > 0
                        ? LocalDateTime.ofInstant(Instant.ofEpochSecond(sendTime), ZoneId.systemDefault()) : null;
                String failReason = item.path("fail_reason").asText("");
                if (!notBlank(failReason)) {
                    if (providerStatus == 2) {
                        failReason = "客户不是好友，发送失败";
                    } else if (providerStatus == 3) {
                        failReason = "客户已收到其他群发消息，发送失败";
                    }
                }
                String sendStatus;
                if (providerStatus == 2 || providerStatus == 3 || notBlank(failReason)) {
                    sendStatus = "FAILED";
                } else if (providerStatus == 1 || sentAt != null) {
                    sendStatus = "SENT";
                } else {
                    sendStatus = "PENDING";
                }
                result.setProviderStatus(providerStatus);
                result.setFailReason(failReason.length() > 300 ? failReason.substring(0, 300) : failReason);
                result.setSentAt(sentAt);
                result.setSendStatus(sendStatus);
                result.setRawJson(item.toString());
                result.setUpdatedAt(now);
                if (result.getId() == null) {
                    groupResultMapper.insert(result);
                } else {
                    groupResultMapper.updateById(result);
                }
            }
            cursor = data.path("next_cursor").asText("");
            if (!notBlank(cursor)) {
                break;
            }
        }
    }

    public Map<String, Object> syncAllGroupSendTasks(Long orgId) {
        List<WecomGroupSendTask> tasks = groupTaskMapper.selectList(new LambdaQueryWrapper<WecomGroupSendTask>()
                .eq(WecomGroupSendTask::getOrgId, orgId)
                .in(WecomGroupSendTask::getStatus, List.of("WAITING_STAFF_CONFIRM", "SENDING", "PARTIAL"))
                .orderByDesc(WecomGroupSendTask::getId)
                .last("limit 50"));
        int synced = 0;
        int errors = 0;
        for (WecomGroupSendTask task : tasks) {
            try {
                syncGroupSendTask(orgId, task.getId());
                synced++;
            } catch (Exception e) {
                errors++;
                log.warn("wecom group send task sync failed org={} task={}: {}", orgId, task.getId(), e.getMessage());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("synced", synced);
        result.put("errors", errors);
        return result;
    }

    public Map<String, Object> remindGroupSendTask(Long orgId, Long taskId) {
        WecomGroupSendTask task = groupTaskMapper.selectOne(new LambdaQueryWrapper<WecomGroupSendTask>()
                .eq(WecomGroupSendTask::getOrgId, orgId)
                .eq(WecomGroupSendTask::getId, taskId).last("limit 1"));
        if (task == null) {
            throw new BizException("群发任务不存在");
        }
        if (!"WAITING_STAFF_CONFIRM".equals(task.getStatus()) && !"PARTIAL".equals(task.getStatus())) {
            throw new BizException("该任务当前无需提醒员工确认");
        }
        Map<String, SysUser> staffMap = staffByWecomUserIds(orgId, singleStaffSet(task.getSenderUserId()));
        remindStaff(orgId, task, staffMap.get(task.getSenderUserId()));
        return Map.of("reminded", true, "message", "已提醒执行员工在企业微信客户端确认发送");
    }

    private Map<String, Object> groupSendTaskView(WecomGroupSendTask task, Map<String, SysUser> staffMap) {
        SysUser staff = task.getSenderUserId() == null ? null : staffMap.get(task.getSenderUserId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", task.getId());
        view.put("msgId", safe(task.getMsgId()));
        view.put("senderUserId", safe(task.getSenderUserId()));
        view.put("senderId", task.getSenderId());
        view.put("senderName", staff == null ? (task.getSenderId() == null ? safe(task.getSenderUserId()) : "员工 #" + task.getSenderId())
                : safe(staff.getName()));
        view.put("title", safe(task.getTitle()));
        view.put("content", safe(task.getContent()));
        view.put("linkUrl", safe(task.getLinkUrl()));
        view.put("linkTitle", safe(task.getLinkTitle()));
        view.put("status", task.getStatus());
        view.put("totalCount", task.getTotalCount() == null ? 0 : task.getTotalCount());
        view.put("confirmedCount", task.getConfirmedCount() == null ? 0 : task.getConfirmedCount());
        view.put("sentCount", task.getSentCount() == null ? 0 : task.getSentCount());
        view.put("failedCount", task.getFailedCount() == null ? 0 : task.getFailedCount());
        view.put("pendingCount", task.getPendingCount() == null ? 0 : task.getPendingCount());
        view.put("expireAt", task.getExpireAt());
        view.put("createdAt", task.getCreatedAt());
        view.put("updatedAt", task.getUpdatedAt());
        return view;
    }

    private Map<String, SysUser> staffByWecomUserIds(Long orgId, java.util.Collection<String> staffUserIds) {
        Map<String, SysUser> result = new LinkedHashMap<>();
        if (staffUserIds == null || staffUserIds.isEmpty()) {
            return result;
        }
        List<String> ids = staffUserIds.stream().filter(Objects::nonNull).filter(s -> !s.isBlank()).toList();
        if (ids.isEmpty()) {
            return result;
        }
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .in(SysUser::getWecomUserId, ids));
        for (SysUser user : users) {
            result.put(user.getWecomUserId(), user);
        }
        return result;
    }

    // ==================== 企微 API ====================

    private String customerToken(WecomCustomerConfig config) {
        if (providerManaged(config.getOrgId())) {
            // 服务商代管：复用 suite 授权换取的被授权企业 access_token
            return providerTokenService.corpAccessTokenByOrg(config.getOrgId());
        }
        String corpId = effectiveCorpId(config.getOrgId(), config);
        String secret = safe(config.getContactSecret());
        String fingerprint = Integer.toHexString((safe(corpId) + "|" + secret).hashCode());
        String cacheKey = config.getOrgId() + ":customer:" + fingerprint;
        CachedToken cached = tokenCache.get(cacheKey);
        if (cached != null && cached.expireAt() > System.currentTimeMillis()) {
            return cached.token();
        }
        String url = API + "/gettoken?corpid=" + encode(corpId) + "&corpsecret=" + encode(secret);
        JsonNode data = request(url, null);
        String token = data.path("access_token").asText("");
        if (!notBlank(token)) {
            throw new BizException(502, "客户联系 gettoken 未返回 access_token");
        }
        long expiresIn = data.path("expires_in").asLong(7200);
        tokenCache.put(cacheKey, new CachedToken(token, System.currentTimeMillis() + (expiresIn - 300) * 1000));
        return token;
    }

    private JsonNode callPost(String token, String path, ObjectNode body) {
        String url = API + path + "?access_token=" + encode(token);
        JsonNode data = request(url, body);
        int errcode = data.path("errcode").asInt(0);
        if (errcode != 0) {
            throw new BizException(502, customerError(errcode, data.path("errmsg").asText("")));
        }
        return data;
    }

    private JsonNode request(String url, ObjectNode body) {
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
            JsonNode data = objectMapper.readTree(response.body());
            int errcode = data.path("errcode").asInt(0);
            if (errcode != 0) {
                String errmsg = data.path("errmsg").asText("");
                log.warn("wecom customer api error api={} errcode={} errmsg={}", apiPathOf(url), errcode, errmsg);
                throw new BizException(502, customerError(errcode, errmsg));
            }
            return data;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("wecom customer api request failed api={} error={}", apiPathOf(url), e.getMessage());
            throw new BizException(502, "企业微信客户联系接口请求失败：" + e.getMessage());
        }
    }

    private String customerError(int errcode, String errmsg) {
        String suffix = errmsg == null || errmsg.isBlank() ? "" : "（" + errcode + "：" + errmsg + "）";
        return switch (errcode) {
            case 48001 -> "应用未授权「客户联系」接口权限，请在企微后台「客户与上下游 → 客户联系 → 可调用接口的应用」中配置本应用" + suffix;
            case 48002 -> "当前应用无权限调用「客户联系」接口（48002），请检查可调用应用与成员使用范围" + suffix;
            case 60011 -> "无权限访问该成员或客户（60011），请确认员工在企业微信客户联系使用范围内" + suffix;
            case 84061 -> "企业未开通客户联系能力或客户联系 Secret 不正确（84061）" + suffix;
            case 301002 -> "客户联系 Secret 无效（301002）" + suffix;
            default -> "企业微信客户联系接口错误" + suffix;
        };
    }

    private String apiPathOf(String url) {
        int idx = url.indexOf("/cgi-bin");
        String path = idx < 0 ? url : url.substring(idx + 8);
        int query = path.indexOf('?');
        return query < 0 ? path : path.substring(0, query);
    }

    // ==================== 工具 ====================

    private static boolean notBlank(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static boolean flag(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        String raw = text(value);
        return "true".equalsIgnoreCase(raw) || "1".equals(raw) || "on".equalsIgnoreCase(raw);
    }

    private static String mask(String value) {
        if (!notBlank(value)) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.length() <= 6) {
            return "******";
        }
        return trimmed.substring(0, 3) + "******" + trimmed.substring(trimmed.length() - 3);
    }

    private static String tail(String value) {
        String v = safe(value);
        return v.length() <= 6 ? v : v.substring(v.length() - 6);
    }

    private static LocalDateTime parseEventTime(String createTime) {
        try {
            if (notBlank(createTime)) {
                long epoch = Long.parseLong(createTime.trim());
                if (epoch > 0) {
                    return LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch), ZoneId.systemDefault());
                }
            }
        } catch (NumberFormatException ignored) {
            // 非时间戳忽略
        }
        return LocalDateTime.now();
    }

    private static String encode(String value) {
        return URLEncoder.encode(safe(value), StandardCharsets.UTF_8);
    }

    private static String sha256(String text) {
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
}
